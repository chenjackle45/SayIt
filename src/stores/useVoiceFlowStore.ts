import { ApiKeyReadError } from "../lib/apiKeyError";
import { microphonePermissionMessage } from "../lib/microphonePermission";
import { getProviderIdForModel } from "../lib/llmProvider";
import { invoke } from "@tauri-apps/api/core";
import { LogicalPosition } from "@tauri-apps/api/dpi";
import type { UnlistenFn } from "@tauri-apps/api/event";
import { Window, getCurrentWindow } from "@tauri-apps/api/window";
import { defineStore } from "pinia";
import { computed, ref } from "vue";
import {
  extractErrorMessage,
  getEnhancementErrorMessage,
  getHotkeyErrorMessage,
  getMicrophoneErrorMessage,
  classifyTranscriptionFailure,
  getTranscriptionErrorMessage,
} from "../lib/errorUtils";
import { captureError } from "../lib/sentry";
import { logInfoLine, logErrorLine } from "../lib/logger";
import { enhanceText, buildSystemPrompt, EnhancerApiError } from "../lib/enhancer";
import { getEditModePromptForLocale } from "../i18n/prompts";
import type { SupportedLocale } from "../i18n/languageConfig";
import { hasInternalCorrection, learnVocabularyCorrections } from "../lib/vocabularyLearning";
import { analyzeCorrections } from "../lib/vocabularyAnalyzer";
import { applyTranscriptTextTransforms as applySharedTranscriptTextTransforms } from "../lib/transcriptTextTransforms";
import i18n from "../i18n";
import { useVocabularyStore } from "./useVocabularyStore";
import { useHistoryStore } from "./useHistoryStore";
import type {
  TranscriptionFailure,
  TranscriptionRecord,
  ChatUsageData,
  ApiUsageRecord,
} from "../types/transcription";
import {
  calculateWhisperCostCeiling,
  calculateChatCostCeiling,
} from "../lib/apiPricing";
import type { StopRecordingResult, TranscriptionResult } from "../types/audio";
import {
  RECORDING_TIME_LIMIT,
  HOTKEY_ERROR,
  HOTKEY_PRESSED,
  HOTKEY_RELEASED,
  HOTKEY_TOGGLED,
  HOTKEY_MODE_TOGGLE,
  QUALITY_MONITOR_RESULT,
  VOICE_FLOW_PROGRESS_REPLY,
  VOICE_FLOW_PROGRESS_REQUEST,
  VOICE_FLOW_STATE_CHANGED,
  CORRECTION_MONITOR_RESULT,
  VOCABULARY_LEARNED,
  ESCAPE_PRESSED,
  emitEvent,
  emitToWindow,
  listenToEvent,
} from "../composables/useTauriEvents";
import {
  HOTKEY_ERROR_CODES,
  type HotkeyErrorPayload,
  type HotkeyEventPayload,
  type QualityMonitorResultPayload,
  type CorrectionMonitorResultPayload,
  type VocabularyLearnedPayload,
} from "../types/events";
import { withGroqQuota } from "../lib/groqQuota";
import {
  detectHallucination,
  detectEnhancementAnomaly,
  detectSemanticDrift,
} from "../lib/hallucinationDetector";
import type { HudStatus, HudTargetPosition } from "../types";
import type { VoiceFlowProgressReplyPayload, VoiceFlowProgressRequestPayload, VoiceFlowStateChangedPayload } from "../types/events";
import { useSettingsStore } from "./useSettingsStore";

const SUCCESS_DISPLAY_DURATION_MS = 1000;
const ERROR_DISPLAY_DURATION_MS = 3000;
const MAX_ENHANCEMENT_RETRY_COUNT = 3;
const ERROR_WITH_RETRY_DISPLAY_DURATION_MS = 6000;
const START_SOUND_DURATION_MS = 400;
const CANCELLED_DISPLAY_DURATION_MS = 1000;
const EDIT_MODE_MAX_TOKENS = 4096;

/**
 * 判斷轉錄結果是否為空（無內容可貼上）。
 *
 * 設計決策：只攔截「完全沒有文字」的情況。
 * Whisper 幻聽（如「谢谢大家」、重複片語）不攔截，直接貼上讓使用者自行判斷。
 * 理由：攔截 + 顯示「未偵測到語音」會讓使用者以為麥克風或系統有問題；
 * 直接貼上則讓使用者看到是模型的輸出品質問題，可自行 Cmd+Z 重來。
 */
function isEmptyTranscription(rawText: string): boolean {
  return !rawText || !rawText.trim();
}
function t(key: string, params?: Record<string, unknown>): string {
  return i18n.global.t(key, params ?? {});
}

/**
 * 轉錄原文落地前的文字轉換。
 * 解析有效轉譯語言（auto 回退到介面語言）後，委派給共用的 applyTranscriptTextTransforms。
 * 目前只做：繁中（zh-TW）時把 Whisper 的簡體輸出轉成繁體（#39）。
 */
export function applyTranscriptTextTransforms(rawText: string): string {
  if (!rawText) return rawText;
  return applySharedTranscriptTextTransforms(
    rawText,
    getEffectiveTranscriptLocale(),
  );
}

export function getEnhancementPromptOptions() {
  const settings = useSettingsStore();
  return {
    systemPrompt: settings.getAiPrompt(),
    promptLocale: settings.getAiPromptLocale(),
    isRevisedBuiltinPrompt: settings.promptMode === "minimal",
  };
}

/** 有效轉譯語言：auto 回退到介面語言。原文轉換與整理結果轉換（#83）共用。 */
function getEffectiveTranscriptLocale(): string {
  const settingsStore = useSettingsStore();
  const transcriptionLocale = settingsStore.selectedTranscriptionLocale;
  return transcriptionLocale === "auto"
    ? settingsStore.selectedLocale
    : transcriptionLocale;
}

const MONITOR_POLL_INTERVAL_MS = 250;

// 呼叫當下才讀：測試以 stub userAgent 切換平台。WebView2 的 UA 含「Windows NT」
function isWindowsPlatform(): boolean {
  return navigator.userAgent.includes("Windows");
}

export const useVoiceFlowStore = defineStore("voice-flow", () => {
  const status = ref<HudStatus>("idle");
  const message = ref("");
  const isRecording = ref<boolean>(false);
  const recordingElapsedSeconds = ref<number>(0);
  let elapsedTimer: ReturnType<typeof setInterval> | null = null;
  let cachedAppWindow: ReturnType<typeof getCurrentWindow> | null = null;
  const unlistenFunctions: UnlistenFn[] = [];
  let autoHideTimer: ReturnType<typeof setTimeout> | null = null;
  let collapseHideTimer: ReturnType<typeof setTimeout> | null = null;
  const COLLAPSE_HIDE_DELAY_MS = 400;
  const lastWasModified = ref<boolean | null>(null);
  let monitorPollTimer: ReturnType<typeof setInterval> | null = null;
  let delayedMuteTimer: ReturnType<typeof setTimeout> | null = null;
  let learnedHideTimer: ReturnType<typeof setTimeout> | null = null;
  const LEARNED_NOTIFICATION_TOTAL_DURATION_MS = 2800; // 2000 display + 400 collapse + 400 buffer
  const lastFailedTranscriptionId = ref<string | null>(null);
  const lastFailedAudioFilePath = ref<string | null>(null);
  const lastFailedRecordingDurationMs = ref<number>(0);
  const lastFailedPeakEnergyLevel = ref<number>(0);
  const lastFailedRmsEnergyLevel = ref<number>(0);
  const isAborted = ref<boolean>(false);
  let abortController: AbortController | null = null;
  const editSourceText = ref<string | null>(null);
  const isEditMode = computed<boolean>(() => editSourceText.value !== null);
  // AX 不可見 App（read_selection_state 回 unavailable）的剪貼簿後備旗標：
  // 錄音停止、按鍵放開後才執行 read_selected_text
  let pendingClipboardSelectionCheck = false;
  let pendingSelectionCapture: Promise<void> | null = null;
  // 錄音世代編號：AX 判定（最長 600ms）與剪貼簿後備（250ms 計時器）都是
  // 非同步回呼，可能在「下一輪錄音已開始」後才落地——寫入前必須比對世代，
  // 過期回呼直接失效（含 ESC 取消 / 雙擊切換後立刻重錄的情境）
  let recordingEpoch = 0;
  // 本世代的 AX 判定是否已有結論：停止錄音時若 AX 還沒回覆，
  // 保守走剪貼簿後備（等同舊行為），避免慢速 AX 讓編輯模式靜默消失
  let selectionProbeSettledEpoch = -1;
  // 等按鍵完全放開的緩衝：toggle 模式的「停止」由第二次按下觸發，
  // 該瞬間按鍵仍壓著，立刻模擬 Cmd+C 會重演 #25 的字元污染
  const CLIPBOARD_FALLBACK_KEY_RELEASE_DELAY_MS = 250;
  // Windows 選取探測（UIA，#79/#80）：自發出起的總期限，逾時就不進編輯模式。
  // 後端本身 250ms（含首次初始化），多留 IPC 餘裕
  const WINDOWS_SELECTION_PROBE_BUDGET_MS = 500;
  let windowsSelectionProbe: Promise<void> | null = null;
  let windowsSelectionProbeIssuedAt = 0;
  // 本世代的編輯模式已判定：之後才落地的探測結果不得再改寫（拒收晚到）
  let windowsSelectionDecidedEpoch = -1;
  // 畫面情境（v0.22）：錄音開始時讀前景視窗可見文字，只存在記憶體、不寫日誌與歷史。
  // 只接收本輪的結果；轉錄完成取用一次、取消或失敗時丟掉，之後才回來的結果一律不收
  let screenContextSnapshot: string | null = null;
  let screenContextAcceptEpoch = -1;

  function discardScreenContext() {
    screenContextSnapshot = null;
    screenContextAcceptEpoch = -1;
  }

  /** 呼叫端已比對過錄音世代（轉錄與剪貼簿後備返回處） */
  function takeScreenContext(): string | undefined {
    const snapshot = screenContextSnapshot;
    discardScreenContext();
    // 錄音中關掉開關：已讀到的也不送
    return snapshot && useSettingsStore().isScreenContextEnabled ? snapshot : undefined;
  }
  const isRetryAttempt = ref<boolean>(false);
  // HUD「已貼上・N 字」：實際貼上文字的字數（record.charCount 是原文長度，不可沿用）
  const pastedCharacterCount = ref<number>(0);
  /** 這次貼上沒經 AI 整理的原因（已翻譯）；HUD 成功列接在字數後面顯示（#94）。 */
  const pasteUnenhancedReason = ref<string | null>(null);
  // HUD「辨識失敗・到記錄重試」：只給「剛存了失敗記錄且有錄音」的那一次錯誤，且等記錄真的存進 DB 才顯示
  // （先顯示具體錯誤）。不能用 canRetry 判斷——錯誤停留期間收到的其他錯誤會沿用舊的重送狀態
  let retryHintRecordSave: Promise<boolean> | null = null;
  let stoppedEpoch = -1;
  // 還沒完成的貼上與記錄寫入。按 ESC 只取消畫面，貼上失敗後仍要寫記錄，所以不能只看錄音狀態
  let unfinishedSaveCount = 0;
  // 已要求啟動麥克風、還沒走到正常停止。重送途中錄新一輪時 status 仍是 transcribing，ESC 不能只看 status。
  // 取消時不歸零：頂多多送一次停止，後端沒在錄就忽略
  let isMicrophoneOpen = false;
  const hasUnsavedRecording = ref(false);
  const isTimeLimitReached = ref(false);
  const isSavingRecording = ref(false);
  let pendingSave: (() => Promise<void>) | null = null;
  let hudTransitionCount = 0;
  const isRetryInRecordsHintVisible = ref<boolean>(false);
  const canRetry = computed<boolean>(
    () =>
      status.value === "error" &&
      lastFailedAudioFilePath.value !== null &&
      !isRetryAttempt.value,
  );

  // Double-tap mode toggle state
  let recordingStartTimestamp = 0;
  let doubleTapResolve: ((isDoubleTap: boolean) => void) | null = null;
  let doubleTapDelayTimer: ReturnType<typeof setTimeout> | null = null;
  const modeSwitchLabel = ref<string>("");
  let modeSwitchLabelTimer: ReturnType<typeof setTimeout> | null = null;
  const MODE_SWITCH_LABEL_DURATION_MS = 3000;

  let lastMonitorKey = "";
  let isRepositioning = false;

  function getAppWindow() {
    if (!cachedAppWindow) cachedAppWindow = getCurrentWindow();
    return cachedAppWindow;
  }

  function writeInfoLog(logMessage: string) {
    logInfoLine(logMessage);
  }

  function writeErrorLog(logMessage: string) {
    logErrorLine(logMessage);
  }

  function clearAutoHideTimer() {
    if (autoHideTimer) {
      clearTimeout(autoHideTimer);
      autoHideTimer = null;
    }
  }

  function clearCollapseHideTimer() {
    if (collapseHideTimer) {
      clearTimeout(collapseHideTimer);
      collapseHideTimer = null;
    }
  }

  function startElapsedTimer() {
    recordingElapsedSeconds.value = 0;
    elapsedTimer = setInterval(() => {
      recordingElapsedSeconds.value += 1;
    }, 1000);
  }

  function stopElapsedTimer() {
    if (elapsedTimer) {
      clearInterval(elapsedTimer);
      elapsedTimer = null;
    }
    recordingElapsedSeconds.value = 0;
  }

  function emitVoiceFlowStateChanged(
    nextStatus: HudStatus,
    nextMessage = "",
  ): void {
    const payload: VoiceFlowStateChangedPayload = {
      status: nextStatus,
      message: nextMessage,
    };
    void emitEvent(VOICE_FLOW_STATE_CHANGED, payload);
  }

  async function repositionHudToCurrentMonitor() {
    if (isRepositioning) return;
    isRepositioning = true;
    try {
      const position = await invoke<HudTargetPosition>(
        "get_hud_target_position",
      );
      if (position.monitorKey !== lastMonitorKey) {
        lastMonitorKey = position.monitorKey;
        await getAppWindow().setPosition(
          new LogicalPosition(position.x, position.y),
        );
      }
    } catch {
      // 螢幕監控重定位失敗為低優先級，不 log 避免洗版
    } finally {
      isRepositioning = false;
    }
  }

  function startMonitorPolling() {
    stopMonitorPolling();
    monitorPollTimer = setInterval(() => {
      void repositionHudToCurrentMonitor();
    }, MONITOR_POLL_INTERVAL_MS);
  }

  function stopMonitorPolling() {
    if (monitorPollTimer) {
      clearInterval(monitorPollTimer);
      monitorPollTimer = null;
    }
    lastMonitorKey = "";
    isRepositioning = false;
  }

  // gh-88／gh-70：Windows 最上層只在啟動時設一次、被其他程式蓋過就不補回，每次顯示後重設；失敗不擋錄音
  async function reassertHudTopmost() {
    if (!isWindowsPlatform()) return;
    try {
      await invoke("reassert_hud_topmost");
    } catch (err) {
      writeErrorLog(
        `useVoiceFlowStore: reassert_hud_topmost failed (non-blocking): ${extractErrorMessage(err)}`,
      );
    }
  }

  async function showHud() {
    clearLearnedHideTimer();
    const window = getAppWindow();
    lastMonitorKey = "";
    await repositionHudToCurrentMonitor();
    await window.show();
    await reassertHudTopmost();
    await window.setIgnoreCursorEvents(true);
    startMonitorPolling();
  }

  async function hideHud() {
    await getAppWindow().hide();
  }

  function clearDelayedMuteTimer() {
    if (delayedMuteTimer) {
      clearTimeout(delayedMuteTimer);
      delayedMuteTimer = null;
    }
  }

  function clearLearnedHideTimer() {
    if (learnedHideTimer) {
      clearTimeout(learnedHideTimer);
      learnedHideTimer = null;
    }
  }

  async function muteSystemAudioIfEnabled() {
    const settingsStore = useSettingsStore();
    if (!settingsStore.isMuteOnRecordingEnabled) return;
    try {
      await invoke("mute_system_audio");
    } catch (err) {
      writeErrorLog(
        `useVoiceFlowStore: mute_system_audio failed (non-blocking): ${extractErrorMessage(err)}`,
      );
      captureError(err, { source: "voice-flow", step: "mute-audio" });
    }
  }

  async function restoreSystemAudio() {
    try {
      await invoke("restore_system_audio");
    } catch (err) {
      writeErrorLog(
        `useVoiceFlowStore: restore_system_audio failed: ${extractErrorMessage(err)}`,
      );
      captureError(err, { source: "voice-flow", step: "restore-audio" });
    }
  }

  function startQualityMonitorAfterPaste() {
    void invoke("start_quality_monitor").catch((err) => {
      writeErrorLog(
        `useVoiceFlowStore: start_quality_monitor failed: ${extractErrorMessage(err)}`,
      );
      captureError(err, { source: "voice-flow", step: "quality-monitor" });
    });
  }

  async function saveTranscriptionRecord(
    record: TranscriptionRecord,
  ): Promise<boolean> {
    const historyStore = useHistoryStore();
    unfinishedSaveCount += 1;
    try {
      await historyStore.addTranscription(record);
      return true;
    } catch (err) {
      writeErrorLog(
        `useVoiceFlowStore: addTranscription failed: ${extractErrorMessage(err)}`,
      );
      captureError(err, { source: "voice-flow", step: "save-transcription" });
      return false;
    } finally {
      unfinishedSaveCount -= 1;
    }
  }

  function buildTranscriptionRecord(params: {
    id: string;
    rawText: string;
    processedText: string | null;
    recordingDurationMs: number;
    transcriptionDurationMs: number;
    enhancementDurationMs: number | null;
    wasEnhanced: boolean;
    audioFilePath: string | null;
    status: "success" | "failed";
    isEditMode?: boolean;
    editSourceText?: string | null;
    failure?: TranscriptionFailure;
  }): TranscriptionRecord {
    const settingsStore = useSettingsStore();
    return {
      id: params.id,
      timestamp: Date.now(),
      rawText: params.rawText,
      processedText: params.processedText,
      recordingDurationMs: Math.round(params.recordingDurationMs),
      transcriptionDurationMs: Math.round(params.transcriptionDurationMs),
      enhancementDurationMs:
        params.enhancementDurationMs !== null
          ? Math.round(params.enhancementDurationMs)
          : null,
      charCount: params.rawText.length,
      triggerMode: settingsStore.triggerMode,
      wasEnhanced: params.wasEnhanced,
      wasModified: null,
      createdAt: "",
      audioFilePath: params.audioFilePath,
      status: params.status,
      isEditMode: params.isEditMode ?? false,
      editSourceText: params.editSourceText ?? null,
      failure: params.failure ?? null,
    };
  }

  function transitionTo(nextStatus: HudStatus, nextMessage = "") {
    clearAutoHideTimer();
    clearCollapseHideTimer();
    if (nextStatus !== "transcribing") isTimeLimitReached.value = false;
    status.value = nextStatus;
    message.value = nextMessage;
    const recordSave = nextStatus === "error" ? retryHintRecordSave : null;
    retryHintRecordSave = null;
    isRetryInRecordsHintVisible.value = false;
    const transitionId = ++hudTransitionCount;
    if (recordSave) {
      void recordSave.then((isSaved) => {
        if (isSaved && hudTransitionCount === transitionId) isRetryInRecordsHintVisible.value = true;
      });
    }
    emitVoiceFlowStateChanged(nextStatus, nextMessage);

    if (nextStatus === "idle") {
      stopMonitorPolling();
      collapseHideTimer = setTimeout(() => {
        hideHud().catch((err) => {
          writeErrorLog(
            `useVoiceFlowStore: hideHud failed: ${extractErrorMessage(err)}`,
          );
          captureError(err, { source: "voice-flow", step: "hideHud" });
        });
      }, COLLAPSE_HIDE_DELAY_MS);
      return;
    }

    if (
      nextStatus === "recording" ||
      nextStatus === "transcribing" ||
      nextStatus === "enhancing"
    ) {
      showHud().catch((err) => {
        writeErrorLog(
          `useVoiceFlowStore: showHud failed: ${extractErrorMessage(err)}`,
        );
        captureError(err, { source: "voice-flow", step: "showHud" });
      });
      return;
    }

    if (nextStatus === "success") {
      showHud().catch((err) => {
        writeErrorLog(
          `useVoiceFlowStore: showHud failed: ${extractErrorMessage(err)}`,
        );
        captureError(err, { source: "voice-flow", step: "showHud" });
      });
      autoHideTimer = setTimeout(() => {
        transitionTo("idle");
      }, SUCCESS_DISPLAY_DURATION_MS);
      return;
    }

    if (nextStatus === "cancelled") {
      showHud().catch((err) => {
        writeErrorLog(
          `useVoiceFlowStore: showHud failed: ${extractErrorMessage(err)}`,
        );
        captureError(err, { source: "voice-flow", step: "showHud" });
      });
      autoHideTimer = setTimeout(() => {
        transitionTo("idle");
      }, CANCELLED_DISPLAY_DURATION_MS);
      return;
    }

    if (nextStatus === "error") {
      showHud()
        .then(async () => {
          await getAppWindow().setIgnoreCursorEvents(false);
        })
        .catch((err) => {
          writeErrorLog(
            `useVoiceFlowStore: showHud/enableCursor failed: ${extractErrorMessage(err)}`,
          );
          captureError(err, {
            source: "voice-flow",
            step: "showHud-enableCursor",
          });
        });
      const errorDuration = canRetry.value
        ? ERROR_WITH_RETRY_DISPLAY_DURATION_MS
        : ERROR_DISPLAY_DURATION_MS;
      autoHideTimer = setTimeout(() => {
        transitionTo("idle");
      }, errorDuration);
    }
  }

  function failRecordingFlow(
    errorMessage: string,
    logMessage: string,
    error?: unknown,
  ) {
    clearDelayedMuteTimer();
    restoreSystemAudio();
    discardScreenContext();
    isRecording.value = false;
    transitionTo("error", errorMessage);
    playSoundIfEnabled("play_error_sound");
    writeErrorLog(logMessage);
    if (error) {
      captureError(error, { userMessage: errorMessage, source: "voice-flow" });
    }
  }

  function playSoundIfEnabled(command: string) {
    if (useSettingsStore().isSoundEffectsEnabled) {
      void invoke(command).catch(() => {});
    }
  }

  function escapeRegex(str: string): string {
    return str.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  }

  function updateVocabularyWeightsAfterPaste(finalText: string) {
    void (async () => {
      try {
        const vocabularyStore = useVocabularyStore();
        const matchedIdList: string[] = [];

        for (const entry of vocabularyStore.termList) {
          const isEnglish = /^[a-zA-Z]/.test(entry.term);
          if (isEnglish) {
            const regex = new RegExp(
              "\\b" + escapeRegex(entry.term) + "\\b",
              "i",
            );
            if (regex.test(finalText)) {
              matchedIdList.push(entry.id);
            }
          } else {
            if (finalText.includes(entry.term)) {
              matchedIdList.push(entry.id);
            }
          }
        }

        if (matchedIdList.length > 0) {
          await vocabularyStore.batchIncrementWeights(matchedIdList);
          writeInfoLog(
            `useVoiceFlowStore: vocabulary weights updated for ${matchedIdList.length} terms`,
          );
        }
      } catch (err) {
        writeErrorLog(
          `useVoiceFlowStore: vocabulary weight update failed: ${extractErrorMessage(err)}`,
        );
        captureError(err, {
          source: "voice-flow",
          step: "vocabulary-weight-update",
        });
      }
    })();
  }

  const SNAPSHOT_POLL_INTERVAL_MS = 500;
  let correctionSnapshotTimer: ReturnType<typeof setInterval> | null = null;
  let correctionMonitorUnlisten: UnlistenFn | null = null;

  function stopCorrectionSnapshotPolling() {
    if (correctionSnapshotTimer) {
      clearInterval(correctionSnapshotTimer);
      correctionSnapshotTimer = null;
    }
  }

  function cleanupCorrectionMonitorListener() {
    if (correctionMonitorUnlisten) {
      correctionMonitorUnlisten();
      correctionMonitorUnlisten = null;
    }
  }

  function startCorrectionDetectionFlow(
    pastedText: string,
    transcriptionId: string,
  ) {
    void (async () => {
      try {
        const settingsStore = useSettingsStore();
        if (!settingsStore.isSmartDictionaryEnabled) return;

        // 清除前一次的 listener，避免重複累積
        cleanupCorrectionMonitorListener();

        // 啟動修正監控
        await invoke("start_correction_monitor");

        // Phase 2 snapshot polling
        let latestSnapshot: string | null = null;
        stopCorrectionSnapshotPolling();

        correctionSnapshotTimer = setInterval(() => {
          void (async () => {
            try {
              const text = await invoke<string | null>(
                "read_focused_text_field",
              );
              if (text) {
                latestSnapshot = text;
              }
            } catch {
              // AX 讀取失敗靜默處理
            }
          })();
        }, SNAPSHOT_POLL_INTERVAL_MS);

        // 一次性監聽 correction-monitor:result
        correctionMonitorUnlisten =
          await listenToEvent<CorrectionMonitorResultPayload>(
            CORRECTION_MONITOR_RESULT,
            (event) => {
              cleanupCorrectionMonitorListener();
              stopCorrectionSnapshotPolling();

              void (async () => {
                try {
                  const result = event.payload;

                  if (!result.anyKeyPressed) {
                    writeInfoLog(
                      "[correction] no key pressed — skipping analysis",
                    );
                    return;
                  }

                  writeInfoLog(
                    `[correction] keys detected (enter=${result.enterPressed}) — reading field text`,
                  );

                  let fieldText: string | null = null;

                  if (result.enterPressed) {
                    // Enter 觸發：先嘗試即時讀取（IME 確認後文字可能已更新）
                    // 讀不到（如 LINE 按 Enter 送出後已清空）才 fallback 到 snapshot
                    try {
                      const freshText = await invoke<string | null>(
                        "read_focused_text_field",
                      );
                      if (freshText && freshText.trim()) {
                        fieldText = freshText;
                      } else {
                        fieldText = latestSnapshot;
                      }
                    } catch {
                      fieldText = latestSnapshot;
                    }
                  } else {
                    // Idle timeout 或硬上限：做最後一次讀取
                    try {
                      fieldText = await invoke<string | null>(
                        "read_focused_text_field",
                      );
                    } catch {
                      // fallback to snapshot
                      fieldText = latestSnapshot;
                    }
                  }

                  if (!fieldText || !fieldText.trim()) {
                    writeInfoLog(
                      "[correction] field text is null or empty — skipping analysis",
                    );
                    return;
                  }
                  // 摘錄多數字元應來自貼上區段；換欄位或讀到別行時不送 AI。
                  // 分母用完整讀回區段（含首尾空白），trim 會讓無關內容的重疊率被高估而放行
                  const fieldCharacters = Array.from(fieldText);
                  // 空白只進分母、永不算重疊：原文含空白時，縮排很多的無關區段才不會被空白撐過門檻
                  const overlapCharCount = fieldCharacters.filter(
                    (ch) => !/\s/.test(ch) && pastedText.includes(ch),
                  ).length;
                  const overlapRatio = overlapCharCount / fieldCharacters.length;
                  if (overlapRatio < 0.3) {
                    writeInfoLog(
                      `[correction] 讀回區段與原文無關（重疊=${Math.round(overlapRatio * 100)}%），略過分析`,
                    );
                    return;
                  }
                  if (!hasInternalCorrection(pastedText, fieldText)) {
                    writeInfoLog("[correction] 沒有內部改正，略過分析");
                    return;
                  }

                  writeInfoLog(
                    `[correction] 文字已修改，送交 AI 分析\n  原文: ${pastedText.slice(0, 80)}\n  改後: ${fieldText.slice(0, 80)}`,
                  );

                  const modelId = settingsStore.selectedLlmModelId;
                  const analysisKey = await settingsStore.readApiKeyForRequest(getProviderIdForModel(modelId));
                  if (!analysisKey) return;
                  const analysisResult = await analyzeCorrections(
                    pastedText,
                    fieldText,
                    analysisKey,
                    {
                      modelId,
                      locale: settingsStore.selectedLocale,
                    },
                  );

                  writeInfoLog(
                    `[correction] AI raw: ${analysisResult.rawResponse}`,
                  );
                  writeInfoLog(
                    `[correction] AI result: ${JSON.stringify(analysisResult.suggestedTermList)} (tokens: ${analysisResult.usage?.totalTokens ?? "??"})`,
                  );

                  if (analysisResult.suggestedTermList.length === 0) return;

                  const vocabularyStore = useVocabularyStore();
                  const pairs = learnVocabularyCorrections(pastedText, fieldText, analysisResult.suggestedTermList);
                  const newTermList = await vocabularyStore.recordCorrections(pairs);

                  // 記錄 API 用量
                  if (analysisResult.usage) {
                    const historyStore = useHistoryStore();
                    void historyStore
                      .addApiUsage({
                        id: crypto.randomUUID(),
                        transcriptionId,
                        apiType: "vocabulary_analysis",
                        model: settingsStore.selectedLlmModelId,
                        promptTokens: analysisResult.usage.promptTokens,
                        completionTokens: analysisResult.usage.completionTokens,
                        totalTokens: analysisResult.usage.totalTokens,
                        promptTimeMs: analysisResult.usage.promptTimeMs ?? null,
                        completionTimeMs: analysisResult.usage.completionTimeMs ?? null,
                        totalTimeMs: analysisResult.usage.totalTimeMs ?? null,
                        audioDurationMs: null,
                        estimatedCostCeiling: calculateChatCostCeiling(
                          analysisResult.usage.totalTokens,
                          settingsStore.selectedLlmModelId,
                        ),
                      })
                      .catch((err) =>
                        writeErrorLog(
                          `useVoiceFlowStore: addApiUsage(vocabulary_analysis) failed: ${extractErrorMessage(err)}`,
                        ),
                      );
                  }

                  // 通知 HUD 新學習的詞（只包含新增的，不包含已存在的）
                  if (newTermList.length > 0) {
                    writeInfoLog(
                      `useVoiceFlowStore: emitting VOCABULARY_LEARNED: ${newTermList.join(", ")}`,
                    );
                    try {
                      await emitEvent(VOCABULARY_LEARNED, {
                        termList: newTermList,
                      } satisfies VocabularyLearnedPayload);
                      writeInfoLog(
                        "useVoiceFlowStore: VOCABULARY_LEARNED emitted successfully",
                      );

                      // HUD 視窗在 idle 後已被 hideHud() 隱藏，需重新顯示才看得到通知
                      clearLearnedHideTimer();
                      const appWindow = getAppWindow();
                      await appWindow.show();
                      await reassertHudTopmost();
                      // 這時若停在下一段的錯誤畫面，要留著滑鼠，否則「重試」「放棄」按不到
                      await appWindow.setIgnoreCursorEvents(status.value !== "error");
                      learnedHideTimer = setTimeout(() => {
                        learnedHideTimer = null;
                        if (status.value === "idle") {
                          hideHud().catch((err) =>
                            writeErrorLog(
                              `useVoiceFlowStore: learned hideHud failed: ${extractErrorMessage(err)}`,
                            ),
                          );
                        }
                      }, LEARNED_NOTIFICATION_TOTAL_DURATION_MS);
                    } catch (emitErr) {
                      writeErrorLog(
                        `useVoiceFlowStore: VOCABULARY_LEARNED emit failed: ${extractErrorMessage(emitErr)}`,
                      );
                    }
                  }
                } catch (err) {
                  writeErrorLog(
                    `useVoiceFlowStore: correction analysis failed: ${extractErrorMessage(err)}`,
                  );
                  captureError(err, {
                    source: "voice-flow",
                    step: "correction-analysis",
                  });
                }
              })();
            },
          );
      } catch (err) {
        stopCorrectionSnapshotPolling();
        cleanupCorrectionMonitorListener();
        writeErrorLog(
          `useVoiceFlowStore: correction detection failed: ${extractErrorMessage(err)}`,
        );
        captureError(err, {
          source: "voice-flow",
          step: "correction-detection",
        });
      }
    })();
  }

  /** AI 整理丟例外、改貼原文時，HUD 要顯示的原因（#94）。 */
  function getUnenhancedReasonForError(error: unknown): string {
    if (error instanceof ApiKeyReadError) return t("voiceFlow.hud.unenhanced.keychain");
    if ((error as { code?: string } | null)?.code === "ENHANCEMENT_TIMEOUT") {
      return t("voiceFlow.hud.unenhanced.timeout");
    }
    if (error instanceof EnhancerApiError && error.statusCode === 429) {
      return t(error.groqQuota ? "voiceFlow.hud.unenhanced.quotaExhausted" : "voiceFlow.hud.unenhanced.rateLimited");
    }
    return t("voiceFlow.hud.unenhanced.failed");
  }

  async function completePasteFlow(params: {
    text: string;
    successMessage: string;
    record: TranscriptionRecord;
    chatUsage: ChatUsageData | null;
    skipRecordSaving?: boolean;
    sentAudioDurationMs?: number;
    unenhancedReason?: string;
  }) {
    // 等貼上回覆時可能已開始新一輪：文字照記，但不得改新一輪的錄音狀態與畫面
    const pasteEpoch = recordingEpoch;
    unfinishedSaveCount += 1;
    try {
      const settingsStore = useSettingsStore();
      await invoke("paste_text", {
        text: params.text,
        restoreClipboard: !settingsStore.isCopyTranscriptionToClipboardEnabled,
      });
      if (pasteEpoch === recordingEpoch) {
        isRecording.value = false;
        pastedCharacterCount.value = params.text.length;
        pasteUnenhancedReason.value = params.unenhancedReason ?? null;
        transitionTo("success", params.successMessage);
        startQualityMonitorAfterPaste();
      }
      // api_usage FK 依賴 transcriptions — 必須等 transcription 寫入後才存 usage
      // retry 路徑使用 updateTranscriptionOnRetrySuccess，不走 INSERT
      if (!params.skipRecordSaving) {
        void saveTranscriptionRecord(params.record).then(() => {
          saveApiUsageRecordList(params.record, params.chatUsage, params.sentAudioDurationMs);
        });
      }

      // 權重更新（fire-and-forget）
      const finalText = params.record.processedText ?? params.record.rawText;
      updateVocabularyWeightsAfterPaste(finalText);

      // 修正偵測（fire-and-forget，需 LLM API key）
      if (pasteEpoch === recordingEpoch) startCorrectionDetectionFlow(params.text, params.record.id);
    } catch (pasteError) {
      let failedRecordSave: Promise<boolean> | null = null;
      if (!params.skipRecordSaving) {
        const failedRecord: TranscriptionRecord = {
          ...params.record,
          status: "failed",
          failure: { kind: "paste_failed", status: null },
        };
        failedRecordSave = saveTranscriptionRecord(failedRecord);
        saveUsageAfterRecord(failedRecordSave, failedRecord, params.chatUsage, params.sentAudioDurationMs);
      }
      if (pasteEpoch !== recordingEpoch) return;
      retryHintRecordSave = failedRecordSave;
      isRecording.value = false;
      failRecordingFlow(
        t("voiceFlow.pasteFailed"),
        `useVoiceFlowStore: paste_text failed: ${extractErrorMessage(pasteError)}`,
        pasteError,
      );
    } finally {
      unfinishedSaveCount -= 1;
    }
  }

  /** 請求已經送出、但這一輪以失敗收尾：記錄存好後照樣補記用量。 */
  function saveUsageAfterRecord(
    recordSave: Promise<boolean>,
    record: TranscriptionRecord,
    chatUsage: ChatUsageData | null,
    sentAudioDurationMs?: number,
  ) {
    void recordSave.then((isSaved) => {
      if (isSaved) saveApiUsageRecordList(record, chatUsage, sentAudioDurationMs);
    });
  }

  function saveApiUsageRecordList(
    record: Pick<TranscriptionRecord, "id" | "recordingDurationMs">,
    chatUsage: ChatUsageData | null,
    sentAudioDurationMs?: number,
    // 重送取消後可能已換模型才收到回應：用量要記在送出時的模型
    sentModels: { whisper?: string; llm?: string } = {},
  ) {
    const { whisper = useSettingsStore().selectedWhisperModelId, llm = useSettingsStore().selectedLlmModelId } = sentModels;
    const historyStore = useHistoryStore();
    const roundedAudioMs = Math.round(sentAudioDurationMs ?? record.recordingDurationMs);

    function fireAndForget(usageRecord: ApiUsageRecord) {
      historyStore
        .addApiUsage(usageRecord)
        .catch((err) =>
          writeErrorLog(
            `useVoiceFlowStore: addApiUsage(${usageRecord.apiType}) failed: ${extractErrorMessage(err)}`,
          ),
        );
    }

    // 本機判定沒人聲就沒有送出，不算用量
    if (sentAudioDurationMs !== 0) fireAndForget({
      id: crypto.randomUUID(),
      transcriptionId: record.id,
      apiType: "whisper",
      model: whisper,
      promptTokens: null,
      completionTokens: null,
      totalTokens: null,
      promptTimeMs: null,
      completionTimeMs: null,
      totalTimeMs: null,
      audioDurationMs: roundedAudioMs,
      estimatedCostCeiling: calculateWhisperCostCeiling(
        roundedAudioMs,
        whisper,
      ),
    });

    if (chatUsage) {
      fireAndForget({
        id: crypto.randomUUID(),
        transcriptionId: record.id,
        apiType: "chat",
        model: llm,
        promptTokens: chatUsage.promptTokens,
        completionTokens: chatUsage.completionTokens,
        totalTokens: chatUsage.totalTokens,
        promptTimeMs: chatUsage.promptTimeMs ?? null,
        completionTimeMs: chatUsage.completionTimeMs ?? null,
        totalTimeMs: chatUsage.totalTimeMs ?? null,
        audioDurationMs: null,
        estimatedCostCeiling: calculateChatCostCeiling(
          chatUsage.totalTokens,
          llm,
        ),
      });
    }
  }

  function clearDoubleTapTimer() {
    if (doubleTapDelayTimer) {
      clearTimeout(doubleTapDelayTimer);
      doubleTapDelayTimer = null;
    }
  }

  function clearModeSwitchLabelTimer() {
    if (modeSwitchLabelTimer) {
      clearTimeout(modeSwitchLabelTimer);
      modeSwitchLabelTimer = null;
    }
  }

  /**
   * Wait for double-tap resolution: returns true if mode-toggle event arrives
   * within 400ms, false if timer expires (not a double-tap).
   */
  function waitForDoubleTapResolution(): Promise<boolean> {
    return new Promise<boolean>((resolve) => {
      doubleTapResolve = resolve;
      clearDoubleTapTimer();
      doubleTapDelayTimer = setTimeout(() => {
        doubleTapDelayTimer = null;
        doubleTapResolve = null;
        resolve(false);
      }, 400);
    });
  }

  function handleDoubleTapModeToggle() {
    if (hasUnsavedRecording.value || isSavingRecording.value || (isRecording.value && stoppedEpoch === recordingEpoch && !doubleTapResolve)) return;
    if (doubleTapResolve) {
      // Hold mode double-tap: resolve the waiting promise
      clearDoubleTapTimer();
      const resolve = doubleTapResolve;
      doubleTapResolve = null;
      resolve(true);
    } else {
      // Toggle mode long-press: directly apply mode switch
      applyDoubleTapModeSwitch();
    }
  }

  function applyDoubleTapModeSwitch() {
    // Toggle prompt mode: minimal ↔ active
    const settingsStore = useSettingsStore();
    const currentMode = settingsStore.promptMode;
    const nextMode = currentMode === "minimal" ? "active" : "minimal";
    settingsStore.promptMode = nextMode;
    void settingsStore.savePromptMode(nextMode).catch((err) => {
      writeErrorLog(
        `useVoiceFlowStore: savePromptMode failed: ${extractErrorMessage(err)}`,
      );
    });

    // Flash mode label on HUD — follow the same pattern as transitionTo("success"):
    // show for N seconds, then transitionTo("idle") which triggers collapse animation.
    const modeLabel =
      nextMode === "minimal"
        ? t("settings.prompt.modeMinimal")
        : t("settings.prompt.modeActive");
    // C3：HUD 說「已切換至〇〇模式」（第二行顯示）
    modeSwitchLabel.value = t("voiceFlow.modeSwitched", { mode: modeLabel });
    clearModeSwitchLabelTimer();

    // Show HUD with mode-switch visual
    showHud().catch((err) => {
      writeErrorLog(
        `useVoiceFlowStore: showHud failed: ${extractErrorMessage(err)}`,
      );
    });

    // 到期收提示。錄音或重送還在進行、或這段期間已換過狀態時，不動狀態，由那一輪自己收尾
    const transitionId = hudTransitionCount;
    modeSwitchLabelTimer = setTimeout(() => {
      modeSwitchLabel.value = "";
      modeSwitchLabelTimer = null;
      const isBusy =
        isRecording.value ||
        status.value === "transcribing" ||
        status.value === "enhancing";
      if (!isBusy && hudTransitionCount === transitionId) transitionTo("idle");
    }, MODE_SWITCH_LABEL_DURATION_MS);

    writeInfoLog(
      `useVoiceFlowStore: double-tap mode toggle → ${nextMode}`,
    );
  }

  function handleEscapeAbort() {
    const currentStatus = status.value;
    if (
      currentStatus === "idle" ||
      currentStatus === "success" ||
      (currentStatus === "error" && !isSavingRecording.value) ||
      currentStatus === "cancelled"
    )
      return;

    writeInfoLog(`useVoiceFlowStore: ESC abort from ${currentStatus}`);
    isAborted.value = true;
    discardScreenContext();
    if (isSavingRecording.value) {
      hasUnsavedRecording.value = false;
      pendingSave = null;
    }
    abortController?.abort();
    editSourceText.value = null;

    // 無條件重置 isRecording，避免永久鎖死
    isRecording.value = false;

    if (isMicrophoneOpen || (currentStatus === "recording" && !isSavingRecording.value)) {
      void invoke("stop_recording").catch(() => {});
      stopElapsedTimer();
    }

    // Resolve pending double-tap Promise (prevents handleStopRecording from hanging)
    if (doubleTapResolve) {
      clearDoubleTapTimer();
      const resolve = doubleTapResolve;
      doubleTapResolve = null;
      resolve(false);
    }
    clearModeSwitchLabelTimer();
    modeSwitchLabel.value = "";

    // 完整清理所有進行中的資源
    clearDelayedMuteTimer();
    stopMonitorPolling();
    stopCorrectionSnapshotPolling();
    cleanupCorrectionMonitorListener();
    void restoreSystemAudio();
    // 世代 +1：讓仍在途的 AX 判定 / 剪貼簿後備回呼全部過期失效
    recordingEpoch += 1;
    pendingClipboardSelectionCheck = false;
    pendingSelectionCapture = null;

    // 重置 toggle 模式狀態
    void invoke("reset_hotkey_state").catch(() => {});

    transitionTo("cancelled", t("voiceFlow.cancelled"));
  }

  async function handleStartRecording() {
    if (isRecording.value || hasUnsavedRecording.value || isSavingRecording.value) return;
    isRecording.value = true;
    recordingStartTimestamp = performance.now();
    isAborted.value = false;
    abortController = new AbortController();
    lastWasModified.value = null;

    // 重置重送狀態（新錄音開始時清除上次失敗的重送資訊）
    lastFailedTranscriptionId.value = null;
    lastFailedAudioFilePath.value = null;
    lastFailedRecordingDurationMs.value = 0;
    lastFailedPeakEnergyLevel.value = 0;
    lastFailedRmsEnergyLevel.value = 0;
    isRetryAttempt.value = false;

    // 捕獲當前前景視窗（Windows: HUD show 前記住目標，貼上前恢復焦點）
    void invoke("capture_target_window").catch(() => {});

    // 偵測選取文字（非阻塞）：AX 被動查詢，零按鍵模擬（#24/#25）。
    // AX 不可見的 App 標記剪貼簿後備，延後到錄音停止、按鍵放開後執行
    editSourceText.value = null;
    pendingClipboardSelectionCheck = false;
    pendingSelectionCapture = null;
    recordingEpoch += 1;
    const probeEpoch = recordingEpoch;
    const probeIssuedAt = Date.now();
    windowsSelectionProbeIssuedAt = probeIssuedAt;
    windowsSelectionProbe = invoke<{ kind: string; text: string | null }>(
      "read_selection_state",
    )
      .then((state) => {
        // 過期回呼（下一輪錄音已開始）直接失效，防止跨錄音狀態污染
        if (probeEpoch !== recordingEpoch || !state) return;
        // Windows：超過總期限、或編輯模式已判定後才落地的結果，一律不寫入（拒收晚到）
        if (
          isWindowsPlatform() &&
          (windowsSelectionDecidedEpoch === probeEpoch ||
            Date.now() - probeIssuedAt > WINDOWS_SELECTION_PROBE_BUDGET_MS)
        )
          return;
        selectionProbeSettledEpoch = probeEpoch;
        if (state.kind === "selection" && state.text && state.text.trim().length > 0) {
          editSourceText.value = state.text;
          writeInfoLog(
            `useVoiceFlowStore: edit mode activated (ax), selectedText length=${state.text.length}`,
          );
        } else if (state.kind === "noSelection") {
          // AX 的明確否定是權威答案：若慢速後備已誤寫（整行複製），以此為準清掉
          editSourceText.value = null;
        } else if (state.kind === "unavailable") {
          pendingClipboardSelectionCheck = true;
        }
      })
      .catch(() => {});

    discardScreenContext();
    if (useSettingsStore().isScreenContextEnabled && !isWindowsPlatform()) {
      const contextEpoch = probeEpoch;
      screenContextAcceptEpoch = contextEpoch;
      void invoke<string | null>("read_window_context")
        .then((text) => {
          // 本輪已取用／取消／下一輪已開始：不收
          if (contextEpoch !== screenContextAcceptEpoch) return;
          screenContextSnapshot = text;
        })
        .catch(() => {});
    }

    try {
      playSoundIfEnabled("play_start_sound");
      delayedMuteTimer = setTimeout(() => {
        delayedMuteTimer = null;
        void muteSystemAudioIfEnabled();
      }, START_SOUND_DURATION_MS);
      isMicrophoneOpen = true;
      await invoke("start_recording", {
        deviceName: useSettingsStore().selectedAudioInputDeviceName,
      });
      if (isAborted.value || probeEpoch !== recordingEpoch) return;
      startElapsedTimer();
      transitionTo("recording", t("voiceFlow.recording"));
      writeInfoLog("useVoiceFlowStore: recording started");
    } catch (error) {
      const errorMessage = await microphonePermissionMessage(getMicrophoneErrorMessage(error), t(isWindowsPlatform() ? "permissionHealth.windowsMicrophone" : "permissionHealth.microphoneDenied"));
      if (probeEpoch !== recordingEpoch) return;
      // Toggle 沒錄成要歸零，否則後端仍當作錄音中。Hold 可能還按著鍵，歸零會被連發重新觸發。
      if (useSettingsStore().triggerMode === "toggle") void invoke("reset_hotkey_state").catch(() => {});
      const technicalErrorMessage = extractErrorMessage(error);
      failRecordingFlow(
        errorMessage,
        `useVoiceFlowStore: start recording failed: ${technicalErrorMessage}`,
        error,
      );
    }
  }

  async function handleStopRecording() {
    const stopEpoch = recordingEpoch;
    if (!isRecording.value) return;
    if (isAborted.value || stoppedEpoch === stopEpoch) return;
    stoppedEpoch = stopEpoch;

    // Pre-estimate duration for double-tap detection (before any async work).
    // Use precise timestamp — recordingElapsedSeconds has 1s resolution, too coarse for 300ms threshold.
    // Rust double-tap max hold is 300ms; 350ms here adds 50ms buffer for IPC latency.
    const estimatedDurationMs = performance.now() - recordingStartTimestamp;
    if (estimatedDurationMs < 350) {
      const isDoubleTap = await waitForDoubleTapResolution();
      if (isAborted.value) return;
      if (isDoubleTap) {
        // Double-tap confirmed: silently cancel, apply mode switch
        stopElapsedTimer();
        clearDelayedMuteTimer();
        void restoreSystemAudio();
        void invoke("stop_recording").catch(() => {});
        // 被這輪取代的重送不會再收尾，先把狀態放回待機
        status.value = "idle";
        // 世代 +1：這輪錄音被雙擊靜默取消，途中的選取偵測回呼全部失效
        recordingEpoch += 1;
        isRecording.value = false;
        pendingClipboardSelectionCheck = false;
        pendingSelectionCapture = null;
        discardScreenContext();
        applyDoubleTapModeSwitch();
        return;
      }
      // Not a double-tap — fall through to normal stop flow
    }

    clearDelayedMuteTimer();
    await restoreSystemAudio();
    if (stopEpoch !== recordingEpoch) return;
    playSoundIfEnabled("play_stop_sound");
    stopElapsedTimer();

    // AX 不可見 App 的剪貼簿後備：延遲等按鍵完全放開後才模擬 Cmd+C。
    // 包成 Promise：轉錄若比後備先完成，編輯模式判定前要能 await 它。
    // AX 到停止時還沒回覆（慢速 App）也保守走後備——等同舊行為，
    // 避免編輯模式在這種時序下靜默消失。
    // Windows 不走後備（#79/#80）：後備就是模擬 Ctrl+C，改由判定前有界等待 UIA 探測
    if (
      !isWindowsPlatform() &&
      (pendingClipboardSelectionCheck ||
        selectionProbeSettledEpoch !== recordingEpoch)
    ) {
      pendingClipboardSelectionCheck = false;
      const fallbackEpoch = recordingEpoch;
      pendingSelectionCapture = new Promise<void>((resolve) => {
        setTimeout(() => {
          if (fallbackEpoch !== recordingEpoch) {
            resolve();
            return;
          }
          invoke<string | null>("read_selected_text")
            .then((selectedText) => {
              if (fallbackEpoch !== recordingEpoch) return;
              if (selectedText && selectedText.trim().length > 0 && !editSourceText.value) {
                editSourceText.value = selectedText;
                writeInfoLog(
                  `useVoiceFlowStore: edit mode activated (clipboard fallback), selectedText length=${selectedText.length}`,
                );
              }
            })
            .catch(() => {})
            .finally(resolve);
        }, CLIPBOARD_FALLBACK_KEY_RELEASE_DELAY_MS);
      });
    }

    // 生成 transcriptionId 貫穿整個流程
    const transcriptionId = crypto.randomUUID();
    // 提升到 try 外層，讓 catch 也能存取（AC2: API 錯誤時仍寫入 failed 記錄）
    let audioFilePath: string | null = null;
    let recordingDurationMs = 0;
    let peakEnergyLevel = 0;
    let rmsEnergyLevel = 0;

    try {
      isMicrophoneOpen = false;
      const stopResult = await invoke<StopRecordingResult>("stop_recording");
      if (isAborted.value || stopEpoch !== recordingEpoch) return;
      recordingDurationMs = stopResult.recordingDurationMs;
      peakEnergyLevel = stopResult.peakEnergyLevel;
      rmsEnergyLevel = stopResult.rmsEnergyLevel;

      // 存檔成功前不得消耗唯一的 WAV 槽；重存沿用同一段流程與 ID。
      await new Promise<void>((resolve) => {
        pendingSave = async () => {
          if (isSavingRecording.value) return;
          isSavingRecording.value = true;
          try {
            const savedPath = await invoke<string>("save_recording_file", { id: transcriptionId });
            if (stopEpoch !== recordingEpoch) return;
            audioFilePath = savedPath;
            isRecording.value = true;
            hasUnsavedRecording.value = false;
            pendingSave = null;
            resolve();
          } catch (saveErr) {
            if (stopEpoch !== recordingEpoch) return;
            hasUnsavedRecording.value = true;
            failRecordingFlow(t("voiceFlow.saveFailed", { reason: extractErrorMessage(saveErr) }),
              "useVoiceFlowStore: recording remains in memory");
            clearAutoHideTimer();
          } finally {
            isSavingRecording.value = false;
          }
        };
        void pendingSave();
      });
      if (isAborted.value) return;

      const MINIMUM_RECORDING_DURATION_MS = 300;
      if (recordingDurationMs < MINIMUM_RECORDING_DURATION_MS) {
        // 錄音太短 → 寫入 failed 記錄，保留錄音檔
        const failedRecord = buildTranscriptionRecord({
          id: transcriptionId,
          rawText: "",
          processedText: null,
          recordingDurationMs,
          transcriptionDurationMs: 0,
          enhancementDurationMs: null,
          wasEnhanced: false,
          audioFilePath,
          status: "failed",
          failure: { kind: "too_short", status: null },
        });
        void saveTranscriptionRecord(failedRecord);

        failRecordingFlow(
          t("voiceFlow.recordingTooShort"),
          `useVoiceFlowStore: recording too short (${Math.round(recordingDurationMs)}ms)`,
        );
        return;
      }

      transitionTo("transcribing", t("voiceFlow.transcribing"));
      const settingsStore = useSettingsStore();
      const apiKey = await settingsStore.readApiKeyForRequest();

      if (!apiKey) throw new Error("API_KEY_MISSING");

      const vocabularyStore = useVocabularyStore();
      const whisperTermList = await vocabularyStore.getWhisperTermList(settingsStore.isSmartDictionaryEnabled);
      const hasVocabulary = whisperTermList.length > 0;

      // 後端只有一格錄音：等金鑰／詞庫時已換新一輪的話，送出會取走新一輪的錄音
      if (stopEpoch !== recordingEpoch) return;
      const modelId = settingsStore.selectedWhisperModelId;
      const transcription = withGroqQuota(modelId, () =>
        invoke<TranscriptionResult>("transcribe_audio", {
          apiKey,
          vocabularyTermList: hasVocabulary ? whisperTermList : null,
          modelId,
          language: settingsStore.getWhisperLanguageCode(),
        }),
      );
      if (recordingDurationMs >= 600000) {
        isTimeLimitReached.value = true;
        transitionTo("transcribing", t("voiceFlow.timeLimit"));
      }
      const result = await transcription;
      // ESC 後已開始新一輪時 isAborted 會被重設，要另比世代
      if (isAborted.value || stopEpoch !== recordingEpoch) return;

      // #39：轉譯語言為繁中時，把 Whisper 的簡體輸出轉成繁體（落地前一次到位）
      result.rawText = applyTranscriptTextTransforms(result.rawText);

      writeInfoLog(`轉錄原文: "${result.rawText}"`);

      if (isEmptyTranscription(result.rawText)) {
        // 空轉錄 → 寫入 failed 記錄，保留錄音檔
        const failedRecord = buildTranscriptionRecord({
          id: transcriptionId,
          rawText: result.rawText || "",
          processedText: null,
          recordingDurationMs,
          transcriptionDurationMs: result.transcriptionDurationMs,
          enhancementDurationMs: null,
          wasEnhanced: false,
          audioFilePath,
          status: "failed",
          failure: { kind: "no_speech", status: null },
        });
        const failedRecordSave = saveTranscriptionRecord(failedRecord);
        saveUsageAfterRecord(failedRecordSave, failedRecord, null, result.sentAudioDurationMs);

        // 設定重送狀態（空轉錄：主要重送目標）
        if (audioFilePath) {
          lastFailedTranscriptionId.value = transcriptionId;
          lastFailedAudioFilePath.value = audioFilePath;
          retryHintRecordSave = failedRecordSave;
          lastFailedRecordingDurationMs.value = recordingDurationMs;
          lastFailedPeakEnergyLevel.value = peakEnergyLevel;
          lastFailedRmsEnergyLevel.value = rmsEnergyLevel;
        }

        const permissionMessage = await microphonePermissionMessage(t("voiceFlow.noSpeechDetected"), t(isWindowsPlatform() ? "permissionHealth.windowsMicrophone" : "permissionHealth.microphoneDenied"));
        if (stopEpoch !== recordingEpoch) return;
        failRecordingFlow(
          permissionMessage,
          `useVoiceFlowStore: empty transcription (noSpeechProb=${result.noSpeechProbability.toFixed(3)})`,
        );
        return;
      }

      // ── 幻覺偵測（純物理信號：語速異常 + 無人聲）──
      writeInfoLog(
        `useVoiceFlowStore: hallucination detection input: peakEnergy=${peakEnergyLevel.toFixed(4)}, rmsEnergy=${rmsEnergyLevel.toFixed(4)}, nsp=${result.noSpeechProbability.toFixed(3)}, rawText="${result.rawText}", durationMs=${Math.round(recordingDurationMs)}`,
      );

      const hallucinationDetectionResult = detectHallucination({
        rawText: result.rawText,
        recordingDurationMs,
        peakEnergyLevel,
        rmsEnergyLevel,
        noSpeechProbability: result.noSpeechProbability,
      });

      writeInfoLog(
        `useVoiceFlowStore: hallucination detection result: isHallucination=${hallucinationDetectionResult.isHallucination}, reason=${hallucinationDetectionResult.reason}`,
      );

      if (hallucinationDetectionResult.isHallucination) {
        // 寫入 failed 記錄
        const failedRecord = buildTranscriptionRecord({
          id: transcriptionId,
          rawText: result.rawText,
          processedText: null,
          recordingDurationMs,
          transcriptionDurationMs: result.transcriptionDurationMs,
          enhancementDurationMs: null,
          wasEnhanced: false,
          audioFilePath,
          status: "failed",
          failure: { kind: "no_speech", status: null },
        });
        const failedRecordSave = saveTranscriptionRecord(failedRecord);
        saveUsageAfterRecord(failedRecordSave, failedRecord, null, result.sentAudioDurationMs);

        // 設定重送狀態
        if (audioFilePath) {
          lastFailedTranscriptionId.value = transcriptionId;
          lastFailedAudioFilePath.value = audioFilePath;
          retryHintRecordSave = failedRecordSave;
          lastFailedRecordingDurationMs.value = recordingDurationMs;
          lastFailedPeakEnergyLevel.value = peakEnergyLevel;
          lastFailedRmsEnergyLevel.value = rmsEnergyLevel;
        }

        const permissionMessage = await microphonePermissionMessage(t("voiceFlow.noSpeechDetected"), t(isWindowsPlatform() ? "permissionHealth.windowsMicrophone" : "permissionHealth.microphoneDenied"));
        if (stopEpoch !== recordingEpoch) return;
        failRecordingFlow(
          permissionMessage,
          `useVoiceFlowStore: hallucination intercepted (reason=${hallucinationDetectionResult.reason})`,
        );
        return;
      }

      // 剪貼簿後備可能還在等按鍵放開（轉錄比後備快時）：判定模式前先等它完成
      if (pendingSelectionCapture) {
        await pendingSelectionCapture;
        // 新一輪已開始：欄位已屬於新一輪，不得清掉它的後備
        if (isAborted.value || stopEpoch !== recordingEpoch) return;
        pendingSelectionCapture = null;
      }

      // Windows：探測還沒落地就等到總期限用完為止（自發出起算，通常早已用完＝不等）；
      // 逾時即不進編輯模式，並鎖定本世代，之後落地的結果不得再改寫
      if (isWindowsPlatform()) {
        const decisionEpoch = recordingEpoch;
        if (selectionProbeSettledEpoch !== decisionEpoch && windowsSelectionProbe) {
          const remainingMs = Math.max(
            0,
            WINDOWS_SELECTION_PROBE_BUDGET_MS -
              (Date.now() - windowsSelectionProbeIssuedAt),
          );
          await Promise.race([
            windowsSelectionProbe,
            new Promise<void>((resolve) => setTimeout(resolve, remainingMs)),
          ]);
          if (isAborted.value || decisionEpoch !== recordingEpoch) return;
        }
        windowsSelectionDecidedEpoch = decisionEpoch;
      }

      // 本輪畫面文字在決定模式前取用：之後的 await（詞庫）期間才回來的結果不收；
      // 編輯模式與未達整理門檻也在這裡一併丟掉
      const screenContext = takeScreenContext();

      // 編輯模式：語音是指令，選取文字是待處理內容
      if (isEditMode.value && editSourceText.value) {
        await handleEditModeFlow({
          voiceInstruction: result.rawText,
          selectedText: editSourceText.value,
          transcriptionId,
          recordingDurationMs,
          transcriptionDurationMs: result.transcriptionDurationMs,
          sentAudioDurationMs: result.sentAudioDurationMs,
          audioFilePath,
        });
        return;
      }

      if (
        !settingsStore.isEnhancementThresholdEnabled ||
        result.rawText.length >= settingsStore.enhancementThresholdCharCount
      ) {
        transitionTo("enhancing", t("voiceFlow.enhancing"));
        const enhancementStartTime = performance.now();

        try {
          const modelId = settingsStore.selectedLlmModelId;
      const provider = getProviderIdForModel(modelId);
          const llmApiKey = () => settingsStore.readApiKeyForRequest(provider);

          const enhancementTermList =
            await vocabularyStore.getAiTermList(result.rawText);
          // ESC 後已開始新一輪：本輪不得再送出（會用到新一輪的 signal）
          if (isAborted.value || stopEpoch !== recordingEpoch) return;
          const enhanceOptions = {
            ...getEnhancementPromptOptions(),
            vocabularyTermList:
              enhancementTermList.length > 0 ? enhancementTermList : undefined,
            modelId,
            signal: abortController?.signal,
            transcriptLocale: getEffectiveTranscriptLocale(),
            // 內建指示（精簡、積極）才帶，兩種都經實驗驗過；自訂指示不帶；等詞庫期間收到關閉事件也不帶
            screenContext:
              settingsStore.promptMode !== "custom" &&
              settingsStore.isScreenContextEnabled
                ? screenContext
                : undefined,
            canSendScreenContext: () => settingsStore.isScreenContextEnabled,
          };

          let enhanceResult = await enhanceText(
            result.rawText,
            llmApiKey,
            enhanceOptions,
          );
          if (stopEpoch !== recordingEpoch) return;

          // 增強後長度爆炸偵測（含重試機制）
          let retryCount = 0;
          while (
            retryCount < MAX_ENHANCEMENT_RETRY_COUNT &&
            detectEnhancementAnomaly({
              rawText: result.rawText,
              enhancedText: enhanceResult.text,
            }).isAnomaly
          ) {
            retryCount++;
            writeInfoLog(
              `useVoiceFlowStore: enhancement anomaly detected (attempt ${retryCount}/${MAX_ENHANCEMENT_RETRY_COUNT}), retrying`,
            );
            enhanceResult = await enhanceText(
              result.rawText,
              llmApiKey,
              // 首次請求期間關掉開關：重試不再帶畫面文字
              settingsStore.isScreenContextEnabled
                ? enhanceOptions
                : { ...enhanceOptions, screenContext: undefined },
            );
            if (stopEpoch !== recordingEpoch) return;
          }

          // 空回應：enhanceText 已退回原文，守衛看不出來，不能記成已整理（#94）
          const isEmptyResponse = enhanceResult.isRawFallback === true;
          // 重試後仍異常（長度爆炸）或語意飄走（#43）→ fallback 到 rawText
          const finalAnomaly = detectEnhancementAnomaly({
            rawText: result.rawText,
            enhancedText: enhanceResult.text,
          });
          const drift = detectSemanticDrift(
            result.rawText,
            enhanceResult.text,
          );
          const isRejected = finalAnomaly.isAnomaly || drift.isDrift;
          const shouldFallbackToRaw = isEmptyResponse || isRejected;
          if (isEmptyResponse) {
            writeErrorLog("useVoiceFlowStore: enhancement returned empty content, falling back to raw text");
          } else if (isRejected) {
            writeErrorLog(
              `useVoiceFlowStore: enhancement rejected (anomaly=${finalAnomaly.reason ?? "none"}, drift=${drift.isDrift}, overlap=${drift.overlapRatio.toFixed(2)}), falling back to raw text`,
            );
          }
          if (shouldFallbackToRaw) {
            enhanceResult = { ...enhanceResult, text: result.rawText };
          }

          const enhancementDurationMs =
            performance.now() - enhancementStartTime;

          const record = buildTranscriptionRecord({
            id: transcriptionId,
            rawText: result.rawText,
            processedText: isEmptyResponse ? null : enhanceResult.text,
            recordingDurationMs,
            transcriptionDurationMs: result.transcriptionDurationMs,
            enhancementDurationMs,
            wasEnhanced: !shouldFallbackToRaw,
            audioFilePath,
            status: "success",
          });

          writeInfoLog(`AI 整理: "${enhanceResult.text}"`);

          await completePasteFlow({
            text: enhanceResult.text,
            successMessage: t("voiceFlow.pasteSuccess"),
            record,
            chatUsage: enhanceResult.usage,
            sentAudioDurationMs: result.sentAudioDurationMs,
            unenhancedReason: isEmptyResponse
              ? t("voiceFlow.hud.unenhanced.emptyResponse")
              : isRejected
                ? t("voiceFlow.hud.unenhanced.rejected")
                : undefined,
          });

          writeInfoLog(
            `useVoiceFlowStore: pasted enhanced text, recordingDurationMs=${Math.round(
              recordingDurationMs,
            )}, transcriptionDurationMs=${Math.round(
              result.transcriptionDurationMs,
            )}, enhancementDurationMs=${Math.round(enhancementDurationMs)}${retryCount > 0 ? `, enhancementRetryCount=${retryCount}` : ""}`,
          );
        } catch (enhanceError) {
          if (stopEpoch !== recordingEpoch) return;
          const fallbackEnhancementDurationMs =
            performance.now() - enhancementStartTime;
          const enhanceErrorDetail = getEnhancementErrorMessage(enhanceError);
          writeErrorLog(
            `useVoiceFlowStore: AI enhancement failed: ${enhanceErrorDetail}`,
          );
          captureError(enhanceError, {
            source: "voice-flow",
            step: "enhancement",
          });

          const fallbackRecord = buildTranscriptionRecord({
            id: transcriptionId,
            rawText: result.rawText,
            processedText: null,
            recordingDurationMs,
            transcriptionDurationMs: result.transcriptionDurationMs,
            enhancementDurationMs: fallbackEnhancementDurationMs,
            wasEnhanced: false,
            audioFilePath,
            status: "success",
          });

          await completePasteFlow({
            text: result.rawText,
            successMessage: enhanceError instanceof ApiKeyReadError ? enhanceError.message : t("voiceFlow.pasteSuccessUnenhanced"),
            record: fallbackRecord,
            chatUsage: null,
            sentAudioDurationMs: result.sentAudioDurationMs,
            unenhancedReason: getUnenhancedReasonForError(enhanceError),
          });
        }
      } else {
        const record = buildTranscriptionRecord({
          id: transcriptionId,
          rawText: result.rawText,
          processedText: null,
          recordingDurationMs,
          transcriptionDurationMs: result.transcriptionDurationMs,
          enhancementDurationMs: null,
          wasEnhanced: false,
          audioFilePath,
          status: "success",
        });

        await completePasteFlow({
          text: result.rawText,
          successMessage: t("voiceFlow.pasteSuccess"),
          record,
          chatUsage: null,
          sentAudioDurationMs: result.sentAudioDurationMs,
        });

        writeInfoLog(
          `useVoiceFlowStore: pasted text (skipped enhancement, length=${result.rawText.length}), recordingDurationMs=${Math.round(
            recordingDurationMs,
          )}, transcriptionDurationMs=${Math.round(result.transcriptionDurationMs)}`,
        );
      }
    } catch (error) {
      // ESC 後已開始新一輪時 isAborted 會被重設：舊輪的失敗不得打斷新一輪
      if (isAborted.value || stopEpoch !== recordingEpoch) return;
      const failure = classifyTranscriptionFailure(error);
      // AC2: API 錯誤時仍寫入 failed 記錄（如果有 audioFilePath）
      if (audioFilePath) {
        const failedRecord = buildTranscriptionRecord({
          id: transcriptionId,
          rawText: "",
          processedText: null,
          recordingDurationMs,
          transcriptionDurationMs: 0,
          enhancementDurationMs: null,
          wasEnhanced: false,
          audioFilePath,
          status: "failed",
          failure,
        });
        const failedRecordSave = saveTranscriptionRecord(failedRecord);

        // 設定重送狀態（API 錯誤：暫時性問題，重送有意義）
        lastFailedTranscriptionId.value = transcriptionId;
        lastFailedAudioFilePath.value = audioFilePath;
        // 額度用完時留著原因與等待時間，不換成「辨識失敗・到記錄重試」（重試也沒用）
        if (failure.kind !== "rate_limited") retryHintRecordSave = failedRecordSave;
        lastFailedRecordingDurationMs.value = recordingDurationMs;
        lastFailedPeakEnergyLevel.value = peakEnergyLevel;
        lastFailedRmsEnergyLevel.value = rmsEnergyLevel;
      }

      const userMessage = getTranscriptionErrorMessage(error);
      const technicalMessage = extractErrorMessage(error);
      failRecordingFlow(
        userMessage,
        `useVoiceFlowStore: stop recording failed: ${technicalMessage}`,
        error,
      );
    }
  }

  async function handleEditModeFlow(params: {
    voiceInstruction: string;
    selectedText: string;
    transcriptionId: string;
    recordingDurationMs: number;
    transcriptionDurationMs: number;
    sentAudioDurationMs?: number;
    audioFilePath: string | null;
  }) {
    const editEpoch = recordingEpoch;
    transitionTo("editing", t("voiceFlow.editing"));
    const editStartTime = performance.now();

    try {
      const settingsStore = useSettingsStore();
      const modelId = settingsStore.selectedLlmModelId;
      const provider = getProviderIdForModel(modelId);
      const llmApiKey = () => settingsStore.readApiKeyForRequest(provider);

      const locale = i18n.global.locale.value as SupportedLocale;
      const basePrompt = getEditModePromptForLocale(locale);
      const systemPrompt = buildSystemPrompt(
        `${basePrompt}\n\n<instruction>\n${params.voiceInstruction}\n</instruction>`,
      );

      const editResult = await enhanceText(params.selectedText, llmApiKey, {
        systemPrompt,
        modelId,
        signal: abortController?.signal,
        maxTokens: EDIT_MODE_MAX_TOKENS,
      });
      if (editEpoch !== recordingEpoch) return;
      if (editResult.isRawFallback) {
        // 空回應：選取文字原封不動，不能當成編輯成功貼回去（#94）
        const failedRecord = buildTranscriptionRecord({
          id: params.transcriptionId, rawText: params.voiceInstruction, processedText: null,
          recordingDurationMs: params.recordingDurationMs,
          transcriptionDurationMs: params.transcriptionDurationMs,
          enhancementDurationMs: null, wasEnhanced: false, audioFilePath: params.audioFilePath,
          status: "failed", isEditMode: true, editSourceText: params.selectedText,
          failure: { kind: "edit_failed", status: null },
        });
        // 不登記「到記錄重試」：歷史頁對編輯記錄停用重試
        saveUsageAfterRecord(
          saveTranscriptionRecord(failedRecord), failedRecord, editResult.usage, params.sentAudioDurationMs,
        );
        failRecordingFlow(
          t("voiceFlow.editFailed"),
          "useVoiceFlowStore: edit mode returned empty content",
        );
        return;
      }

      const editDurationMs = performance.now() - editStartTime;

      const record = buildTranscriptionRecord({
        id: params.transcriptionId,
        rawText: params.voiceInstruction,
        processedText: editResult.text,
        recordingDurationMs: params.recordingDurationMs,
        transcriptionDurationMs: params.transcriptionDurationMs,
        enhancementDurationMs: editDurationMs,
        wasEnhanced: true,
        audioFilePath: params.audioFilePath,
        status: "success",
        isEditMode: true,
        editSourceText: params.selectedText,
      });

      writeInfoLog(`Edit mode result: "${editResult.text}"`);

      await completePasteFlow({
        text: editResult.text,
        successMessage: t("voiceFlow.editSuccess"),
        record,
        chatUsage: editResult.usage,
        sentAudioDurationMs: params.sentAudioDurationMs,
      });

      writeInfoLog(
        `useVoiceFlowStore: edit mode completed, instruction="${params.voiceInstruction}", editDurationMs=${Math.round(editDurationMs)}`,
      );
    } catch (editError) {
      if (editEpoch !== recordingEpoch) return;
      writeErrorLog(
        `useVoiceFlowStore: edit mode failed: ${extractErrorMessage(editError)}`,
      );
      captureError(editError, { source: "voice-flow", step: "edit-mode" });

      const failedRecord = buildTranscriptionRecord({
        id: params.transcriptionId, rawText: params.voiceInstruction, processedText: null,
        recordingDurationMs: params.recordingDurationMs,
        transcriptionDurationMs: params.transcriptionDurationMs,
        enhancementDurationMs: null, wasEnhanced: false, audioFilePath: params.audioFilePath,
        status: "failed", isEditMode: true, editSourceText: params.selectedText,
        failure: { kind: "edit_failed", status: editError instanceof EnhancerApiError ? editError.statusCode : null },
      });
      const isQuotaExhausted = editError instanceof EnhancerApiError && !!editError.groqQuota;
      const failedRecordSave = saveTranscriptionRecord(failedRecord);
      // 額度用完時留著原因與等待時間
      if (!isQuotaExhausted) retryHintRecordSave = failedRecordSave;
      saveUsageAfterRecord(failedRecordSave, failedRecord, null, params.sentAudioDurationMs);
      // 編輯失敗不貼上任何東西（避免語音指令覆蓋選取文字）
      failRecordingFlow(
        isQuotaExhausted
          ? getEnhancementErrorMessage(editError)
          : editError instanceof ApiKeyReadError ? editError.message : t("voiceFlow.editFailed"),
        `useVoiceFlowStore: edit mode LLM call failed`,
        editError,
      );
    } finally {
      if (editEpoch === recordingEpoch) editSourceText.value = null;
    }
  }

  async function retrySaveRecording() { await pendingSave?.(); }
  function discardUnsavedRecording() {
    if (isSavingRecording.value) return;
    hasUnsavedRecording.value = false;
    pendingSave = null;
    transitionTo("idle");
  }

  async function handleRetryTranscription() {
    if (!lastFailedAudioFilePath.value || !lastFailedTranscriptionId.value) {
      return;
    }

    isAborted.value = false;
    // ESC、開始新一輪都會讓世代 +1；重送途中可直接按快捷鍵錄新一輪，isAborted 看不出來
    const retryEpoch = recordingEpoch;
    abortController = new AbortController();
    isRetryAttempt.value = true;
    clearAutoHideTimer();
    transitionTo("transcribing", t("voiceFlow.transcribing"));

    const filePath = lastFailedAudioFilePath.value;
    const transcriptionId = lastFailedTranscriptionId.value;
    const recordingDurationMs = lastFailedRecordingDurationMs.value;

    try {
      const settingsStore = useSettingsStore();
      const apiKey = await settingsStore.readApiKeyForRequest();
      if (retryEpoch !== recordingEpoch) return;

      if (!apiKey) {
        transitionTo("error", t("errors.apiKeyMissing"));
        playSoundIfEnabled("play_error_sound");
        lastFailedAudioFilePath.value = null;
        isRetryAttempt.value = false;
        return;
      }

      const vocabularyStore = useVocabularyStore();
      const whisperTermList = await vocabularyStore.getWhisperTermList(settingsStore.isSmartDictionaryEnabled);
      const hasVocabulary = whisperTermList.length > 0;

      const whisperModelId = settingsStore.selectedWhisperModelId;
      const result = await withGroqQuota(whisperModelId, () =>
        invoke<TranscriptionResult>("retranscribe_from_file", {
          filePath,
          apiKey,
          vocabularyTermList: hasVocabulary ? whisperTermList : null,
          modelId: whisperModelId,
          language: settingsStore.getWhisperLanguageCode(),
        }),
      );
      // 結果不要了，但請求已經送出，用量照記
      if (retryEpoch !== recordingEpoch) {
        saveApiUsageRecordList({ id: transcriptionId, recordingDurationMs }, null, result.sentAudioDurationMs, { whisper: whisperModelId });
        return;
      }

      // #39：同主路徑，重送轉錄後也套用簡→繁
      result.rawText = applyTranscriptTextTransforms(result.rawText);

      writeInfoLog(`重送轉錄原文: "${result.rawText}"`);

      if (isEmptyTranscription(result.rawText)) {
        saveApiUsageRecordList({ id: transcriptionId, recordingDurationMs }, null, result.sentAudioDurationMs, { whisper: whisperModelId });
        // 重送也失敗 → 不再提供重送
        transitionTo("error", t("voiceFlow.retryFailed"));
        playSoundIfEnabled("play_error_sound");
        lastFailedAudioFilePath.value = null;
        isRetryAttempt.value = false;
        return;
      }

      // ── 重送也需幻覺偵測（使用原始錄音的 energy levels）──
      const retryHallucinationResult = detectHallucination({
        rawText: result.rawText,
        recordingDurationMs,
        peakEnergyLevel: lastFailedPeakEnergyLevel.value,
        rmsEnergyLevel: lastFailedRmsEnergyLevel.value,
        noSpeechProbability: result.noSpeechProbability,
      });

      if (retryHallucinationResult.isHallucination) {
        writeInfoLog(
          `useVoiceFlowStore: retry hallucination detected (reason=${retryHallucinationResult.reason})`,
        );
        saveApiUsageRecordList({ id: transcriptionId, recordingDurationMs }, null, result.sentAudioDurationMs, { whisper: whisperModelId });
        transitionTo("error", t("voiceFlow.retryFailed"));
        playSoundIfEnabled("play_error_sound");
        lastFailedAudioFilePath.value = null;
        isRetryAttempt.value = false;
        return;
      }

      // 重送成功 → 進入 AI 整理 → 貼上流程
      if (
        !settingsStore.isEnhancementThresholdEnabled ||
        result.rawText.length >= settingsStore.enhancementThresholdCharCount
      ) {
        transitionTo("enhancing", t("voiceFlow.enhancing"));
        const enhancementStartTime = performance.now();

        try {
          const modelId = settingsStore.selectedLlmModelId;
      const provider = getProviderIdForModel(modelId);
          const llmApiKey = () => settingsStore.readApiKeyForRequest(provider);

          const enhancementTermList =
            await vocabularyStore.getAiTermList(result.rawText);
          let enhanceResult = await enhanceText(result.rawText, llmApiKey, {
            systemPrompt: settingsStore.getAiPrompt(),
            vocabularyTermList:
              enhancementTermList.length > 0 ? enhancementTermList : undefined,
            modelId,
            signal: abortController?.signal,
            transcriptLocale: getEffectiveTranscriptLocale(),
            promptLocale: settingsStore.getAiPromptLocale(),
            isRevisedBuiltinPrompt: settingsStore.promptMode === "minimal",
          });
          if (retryEpoch !== recordingEpoch) {
            saveApiUsageRecordList({ id: transcriptionId, recordingDurationMs }, enhanceResult.usage, result.sentAudioDurationMs, { whisper: whisperModelId, llm: modelId });
            return;
          }

          // 重送路徑同樣套用守衛（長度爆炸 / 語意飄走 #43）→ fallback 到 rawText
          const resendAnomaly = detectEnhancementAnomaly({
            rawText: result.rawText,
            enhancedText: enhanceResult.text,
          });
          const resendDrift = detectSemanticDrift(
            result.rawText,
            enhanceResult.text,
          );
          // 空回應同即時流程：不能記成已整理（#94）
          const isEmptyResponse = enhanceResult.isRawFallback === true;
          const isRejected = resendAnomaly.isAnomaly || resendDrift.isDrift;
          const shouldFallbackToRaw = isEmptyResponse || isRejected;
          if (isEmptyResponse) {
            writeErrorLog("useVoiceFlowStore: resend enhancement returned empty content, falling back to raw text");
          } else if (isRejected) {
            writeErrorLog(
              `useVoiceFlowStore: resend enhancement rejected (anomaly=${resendAnomaly.reason ?? "none"}, drift=${resendDrift.isDrift}, overlap=${resendDrift.overlapRatio.toFixed(2)}), falling back to raw text`,
            );
          }
          if (shouldFallbackToRaw) {
            enhanceResult = { ...enhanceResult, text: result.rawText };
          }
          const resendProcessedText = isEmptyResponse ? null : enhanceResult.text;

          const enhancementDurationMs =
            performance.now() - enhancementStartTime;

          const record = buildTranscriptionRecord({
            id: transcriptionId,
            rawText: result.rawText,
            processedText: resendProcessedText,
            recordingDurationMs,
            transcriptionDurationMs: result.transcriptionDurationMs,
            enhancementDurationMs,
            wasEnhanced: !shouldFallbackToRaw,
            audioFilePath: filePath,
            status: "success",
          });

          writeInfoLog(`重送 AI 整理: "${enhanceResult.text}"`);

          await completePasteFlow({
            text: enhanceResult.text,
            successMessage: t("voiceFlow.pasteSuccess"),
            record,
            chatUsage: enhanceResult.usage,
            skipRecordSaving: true,
            unenhancedReason: isEmptyResponse
              ? t("voiceFlow.hud.unenhanced.emptyResponse")
              : isRejected
                ? t("voiceFlow.hud.unenhanced.rejected")
                : undefined,
          });

          // 更新 DB status（UPDATE 而非 INSERT）→ 完成後記錄 API 用量（FK 依賴）
          const historyStore = useHistoryStore();
          void historyStore
            .updateTranscriptionOnRetrySuccess({
              id: transcriptionId,
              rawText: result.rawText,
              processedText: resendProcessedText,
              transcriptionDurationMs: Math.round(
                result.transcriptionDurationMs,
              ),
              enhancementDurationMs: Math.round(enhancementDurationMs),
              wasEnhanced: !shouldFallbackToRaw,
              charCount: result.rawText.length,
            })
            .then(() => {
              saveApiUsageRecordList(record, enhanceResult.usage);
            })
            .catch((err) =>
              writeErrorLog(
                `useVoiceFlowStore: updateTranscriptionOnRetrySuccess failed: ${extractErrorMessage(err)}`,
              ),
            );
        } catch (enhanceError) {
          if (retryEpoch !== recordingEpoch) {
            saveApiUsageRecordList({ id: transcriptionId, recordingDurationMs }, null, result.sentAudioDurationMs, { whisper: whisperModelId });
            return;
          }
          const fallbackEnhancementDurationMs =
            performance.now() - enhancementStartTime;
          writeErrorLog(
            `useVoiceFlowStore: retry AI enhancement failed: ${getEnhancementErrorMessage(enhanceError)}`,
          );
          captureError(enhanceError, {
            source: "voice-flow",
            step: "retry-enhancement",
          });

          const fallbackRecord = buildTranscriptionRecord({
            id: transcriptionId,
            rawText: result.rawText,
            processedText: null,
            recordingDurationMs,
            transcriptionDurationMs: result.transcriptionDurationMs,
            enhancementDurationMs: fallbackEnhancementDurationMs,
            wasEnhanced: false,
            audioFilePath: filePath,
            status: "success",
          });

          await completePasteFlow({
            text: result.rawText,
            successMessage: enhanceError instanceof ApiKeyReadError ? enhanceError.message : t("voiceFlow.pasteSuccessUnenhanced"),
            record: fallbackRecord,
            chatUsage: null,
            skipRecordSaving: true,
            unenhancedReason: getUnenhancedReasonForError(enhanceError),
          });

          const historyStore = useHistoryStore();
          void historyStore
            .updateTranscriptionOnRetrySuccess({
              id: transcriptionId,
              rawText: result.rawText,
              processedText: null,
              transcriptionDurationMs: Math.round(
                result.transcriptionDurationMs,
              ),
              enhancementDurationMs: Math.round(fallbackEnhancementDurationMs),
              wasEnhanced: false,
              charCount: result.rawText.length,
            })
            .then(() => {
              saveApiUsageRecordList(fallbackRecord, null);
            })
            .catch((err) =>
              writeErrorLog(
                `useVoiceFlowStore: updateTranscriptionOnRetrySuccess failed: ${extractErrorMessage(err)}`,
              ),
            );
        }
      } else {
        // 不需要 AI 整理
        const record = buildTranscriptionRecord({
          id: transcriptionId,
          rawText: result.rawText,
          processedText: null,
          recordingDurationMs,
          transcriptionDurationMs: result.transcriptionDurationMs,
          enhancementDurationMs: null,
          wasEnhanced: false,
          audioFilePath: filePath,
          status: "success",
        });

        await completePasteFlow({
          text: result.rawText,
          successMessage: t("voiceFlow.pasteSuccess"),
          record,
          chatUsage: null,
          skipRecordSaving: true,
        });

        const historyStore = useHistoryStore();
        void historyStore
          .updateTranscriptionOnRetrySuccess({
            id: transcriptionId,
            rawText: result.rawText,
            processedText: null,
            transcriptionDurationMs: Math.round(result.transcriptionDurationMs),
            enhancementDurationMs: null,
            wasEnhanced: false,
            charCount: result.rawText.length,
          })
          .then(() => {
            saveApiUsageRecordList(record, null);
          })
          .catch((err) =>
            writeErrorLog(
              `useVoiceFlowStore: updateTranscriptionOnRetrySuccess failed: ${extractErrorMessage(err)}`,
            ),
          );
      }

      // 重送成功 → 重置所有重送狀態
      lastFailedTranscriptionId.value = null;
      lastFailedAudioFilePath.value = null;
      lastFailedRecordingDurationMs.value = 0;
      isRetryAttempt.value = false;
    } catch (error) {
      if (retryEpoch !== recordingEpoch) return;
      // 重送也失敗（API 錯誤等）→ 不再提供重送
      const failure = classifyTranscriptionFailure(error);
      void useHistoryStore().updateTranscriptionFailure(transcriptionId, failure);
      transitionTo("error", failure.kind === "keychain" || failure.kind === "rate_limited" ? getTranscriptionErrorMessage(error) : t("voiceFlow.retryFailed"));
      playSoundIfEnabled("play_error_sound");
      lastFailedAudioFilePath.value = null;
      isRetryAttempt.value = false;
      writeErrorLog(
        `useVoiceFlowStore: retry transcription failed: ${extractErrorMessage(error)}`,
      );
      captureError(error, {
        source: "voice-flow",
        step: "retry-transcription",
      });
    }
  }

  /** 重啟 App 會不會弄丟東西。不看畫面的「錄音中」：它可能晚到，isRecording 才是準的。 */
  function getProgressPhase(): VoiceFlowProgressReplyPayload["phase"] {
    if (isRecording.value && stoppedEpoch !== recordingEpoch) return "recording";
    // 要使用者動手的先講，不被前一筆還在寫的記錄擋住
    if (hasUnsavedRecording.value && !isSavingRecording.value) return "unsaved";
    // 從提示框重送時 isRecording 是 false，要另看轉錄與整理
    if (
      isRecording.value || isSavingRecording.value || unfinishedSaveCount > 0 ||
      status.value === "transcribing" || status.value === "enhancing"
    ) return "processing";
    return "idle";
  }

  async function initialize() {
    const settingsStore = useSettingsStore();
    writeInfoLog("useVoiceFlowStore: initializing");

    await settingsStore.loadSettings();

    const listeners = await Promise.all([
      listenToEvent(RECORDING_TIME_LIMIT, () => {
        if (isRecording.value && stoppedEpoch !== recordingEpoch) {
          void handleStopRecording();
        }
      }),
      listenToEvent<VoiceFlowProgressRequestPayload>(VOICE_FLOW_PROGRESS_REQUEST, ({ payload }) => {
        void emitToWindow("main-window", VOICE_FLOW_PROGRESS_REPLY, {
          requestId: payload.requestId,
          phase: getProgressPhase(),
          round: recordingEpoch,
        } satisfies VoiceFlowProgressReplyPayload);
      }),
      listenToEvent(ESCAPE_PRESSED, () => {
        handleEscapeAbort();
      }),
      listenToEvent(HOTKEY_PRESSED, () => {
        void handleStartRecording();
      }),
      listenToEvent(HOTKEY_RELEASED, () => {
        void handleStopRecording();
      }),
      listenToEvent<HotkeyEventPayload>(HOTKEY_TOGGLED, (event) => {
        if (event.payload.action === "start") {
          void handleStartRecording();
          return;
        }

        if (event.payload.action === "stop") {
          void handleStopRecording();
        }
      }),
      listenToEvent<QualityMonitorResultPayload>(
        QUALITY_MONITOR_RESULT,
        (event) => {
          lastWasModified.value = event.payload.wasModified;
          writeInfoLog(
            `useVoiceFlowStore: quality monitor result: wasModified=${event.payload.wasModified}`,
          );
        },
      ),
      listenToEvent(HOTKEY_MODE_TOGGLE, () => {
        handleDoubleTapModeToggle();
      }),
      listenToEvent<HotkeyErrorPayload>(HOTKEY_ERROR, (event) => {
        const hudMessage = getHotkeyErrorMessage(event.payload.error);
        if (
          event.payload.error === HOTKEY_ERROR_CODES.ACCESSIBILITY_PERMISSION
        ) {
          void (async () => {
            try {
              const mainWindow = await Window.getByLabel("main-window");
              if (!mainWindow) return;
              await mainWindow.show();
              await mainWindow.setFocus();
            } catch (err) {
              writeErrorLog(
                `useVoiceFlowStore: show/focus main-window failed: ${extractErrorMessage(err)}`,
              );
            }
          })();
        }
        if (!hasUnsavedRecording.value) transitionTo("error", hudMessage);
        playSoundIfEnabled("play_error_sound");
        writeErrorLog(
          `useVoiceFlowStore: hotkey error: ${event.payload.message}`,
        );
      }),
    ]);
    unlistenFunctions.push(...listeners);
  }

  function cleanup() {
    clearAutoHideTimer();
    clearCollapseHideTimer();
    clearDelayedMuteTimer();
    clearLearnedHideTimer();
    clearDoubleTapTimer();
    clearModeSwitchLabelTimer();
    stopMonitorPolling();
    stopElapsedTimer();
    stopCorrectionSnapshotPolling();
    cleanupCorrectionMonitorListener();

    for (const unlisten of unlistenFunctions) {
      unlisten();
    }
    unlistenFunctions.length = 0;
  }

  return {
    status,
    message,
    recordingElapsedSeconds,
    isTimeLimitReached, hasUnsavedRecording, isSavingRecording, retrySaveRecording, discardUnsavedRecording,
    lastWasModified,
    canRetry,
    pastedCharacterCount,
    pasteUnenhancedReason,
    isRetryInRecordsHintVisible,
    modeSwitchLabel,
    isEditMode,
    initialize,
    cleanup,
    handleRetryTranscription,
    transitionTo,
  };
});
