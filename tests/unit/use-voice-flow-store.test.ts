import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { createPinia, setActivePinia } from "pinia";
import screenContextFixture from "../fixtures/screen-context-expected-messages.json";
import screenContextActiveFixture from "../fixtures/screen-context-expected-messages-active.json";
// "errors.apiKeyMissing" removed — now uses i18n key
import { HOTKEY_ERROR_CODES } from "@/types/events";

const {
  mockListen,
  mockEmit,
  mockInvoke,
  mockEnhanceText,
  mockGetCurrentWindow,
  mockWebviewWindowGetByLabel,
  mockMainWindowShow,
  mockMainWindowSetFocus,
  mockLoadSettings,
  mockReadApiKeyForRequest,
  mockSettingsState,
  mockVocabularyState,
  mockAddTranscription,
  mockUpdateTranscriptionOnRetrySuccess,
  mockAddApiUsage,
  mockUpdateTranscriptionFailure,
  listenerCallbackMap,
  unlistenFunctionList,
} = vi.hoisted(() => {
  type EventCallback = (event: { payload: unknown }) => void;
  const listenerCallbackMap = new Map<string, EventCallback>();
  const unlistenFunctionList: Array<ReturnType<typeof vi.fn>> = [];

  const mockListen = vi.fn(
    async (eventName: string, callback: EventCallback) => {
      listenerCallbackMap.set(eventName, callback);
      const unlisten = vi.fn();
      unlistenFunctionList.push(unlisten);
      return unlisten;
    },
  );
  const mockMainWindowShow = vi.fn().mockResolvedValue(undefined);
  const mockMainWindowSetFocus = vi.fn().mockResolvedValue(undefined);
  const mockWebviewWindowGetByLabel = vi.fn(async (label: string) => {
    if (label !== "main-window") return null;
    return {
      show: mockMainWindowShow,
      setFocus: mockMainWindowSetFocus,
    };
  });

  return {
    mockListen,
    mockEmit: vi.fn().mockResolvedValue(undefined),
    mockInvoke: vi.fn(async (cmd: string) => {
      switch (cmd) {
        case "start_recording":
          return undefined;
        case "stop_recording":
          return {
            recordingDurationMs: 2500,
            peakEnergyLevel: 0.3,
            rmsEnergyLevel: 0.1,
          };
        case "transcribe_audio":
          return {
            rawText: "測試轉錄",
            transcriptionDurationMs: 320,
            noSpeechProbability: 0.01,
          };
        case "get_hud_target_position":
          return { monitorKey: "test", x: 100, y: 0 };
        default:
          return undefined;
      }
    }),
    mockEnhanceText: vi
      .fn()
      .mockResolvedValue({ text: "AI 整理後的書面語文字", usage: null }),
    mockGetCurrentWindow: vi.fn(() => ({
      show: vi.fn().mockResolvedValue(undefined),
      hide: vi.fn().mockResolvedValue(undefined),
      setIgnoreCursorEvents: vi.fn().mockResolvedValue(undefined),
    })),
    mockMainWindowShow,
    mockMainWindowSetFocus,
    mockWebviewWindowGetByLabel,
    mockLoadSettings: vi.fn().mockResolvedValue(undefined),
    mockReadApiKeyForRequest: vi.fn(),
    mockSettingsState: {
      apiKey: "test-api-key-123",
      aiPrompt: "自訂 prompt 內容",
      aiPromptLocale: "ja" as string,
      triggerMode: "hold" as string,
      isEnhancementThresholdEnabled: true,
      enhancementThresholdCharCount: 10,
      selectedLlmModelId: "llama-3.3-70b-versatile",
      selectedWhisperModelId: "whisper-large-v3",
      isMuteOnRecordingEnabled: false,
      isSoundEffectsEnabled: true,
      isSmartDictionaryEnabled: false,
      isScreenContextEnabled: false,
      promptMode: "minimal" as string,
      isCopyTranscriptionToClipboardEnabled: true,
      whisperLanguageCode: "zh" as string | null,
      selectedTranscriptionLocale: "auto" as string,
      selectedLocale: "zh-TW" as string,
    },
    mockVocabularyState: {
      termList: [] as Array<{
        id: string;
        term: string;
        weight: number;
        source: string;
        createdAt: string;
      }>,
      getWhisperTermList: vi.fn().mockResolvedValue([]),
      getAiTermList: vi.fn().mockResolvedValue([]),
      recordCorrections: vi.fn().mockResolvedValue([]),
      batchIncrementWeights: vi.fn().mockResolvedValue(undefined),
    },
    mockAddTranscription: vi.fn().mockResolvedValue(undefined),
    mockUpdateTranscriptionOnRetrySuccess: vi.fn().mockResolvedValue(undefined),
    mockAddApiUsage: vi.fn().mockResolvedValue(undefined),
    mockUpdateTranscriptionFailure: vi.fn().mockResolvedValue(undefined),
    listenerCallbackMap,
    unlistenFunctionList,
  };
});

const { mockDatabaseExecute } = vi.hoisted(() => ({
  mockDatabaseExecute: vi.fn(async (_sql: string, _params?: unknown[]) => ({ rowsAffected: 1 })),
}));
vi.mock("../../src/lib/database", () => ({ getDatabase: () => ({ execute: mockDatabaseExecute }) }));
const { mockEmitTo } = vi.hoisted(() => ({ mockEmitTo: vi.fn(async (_target: string, _event: string, _payload: unknown) => undefined) }));
vi.mock("@tauri-apps/api/event", () => ({
  listen: mockListen,
  emit: mockEmit,
  emitTo: mockEmitTo,
}));

vi.mock("@tauri-apps/api/core", () => ({
  invoke: mockInvoke,
}));

vi.mock("@tauri-apps/api/window", () => ({
  getCurrentWindow: mockGetCurrentWindow,
  Window: {
    getByLabel: mockWebviewWindowGetByLabel,
  },
}));

// AC 2 入口測試讓 enhanceText 走正式實作時，在 HTTP 邊界攔截
const { mockHttpFetch, mockPluginLog } = vi.hoisted(() => ({
  mockHttpFetch: vi.fn(),
  mockPluginLog: {
    debug: vi.fn(async () => {}),
    info: vi.fn(async () => {}),
    warn: vi.fn(async () => {}),
    error: vi.fn(async () => {}),
  },
}));
vi.mock("@tauri-apps/plugin-http", () => ({ fetch: mockHttpFetch }));
// AC 7：正式 console 轉送器（installConsoleForwarding）寫到 plugin-log 的最終字串在這裡攔
vi.mock("@tauri-apps/plugin-log", () => mockPluginLog);

vi.mock("../../src/lib/enhancer", () => {
  class EnhancerApiError extends Error {
    constructor(
      public statusCode: number,
      statusText: string,
      public body: string,
      public groqQuota: { retryAfterSecs: number | null } | null = null,
    ) {
      super(`Enhancement API error: ${statusCode} ${statusText}`);
      this.name = "EnhancerApiError";
    }
  }
  return {
    enhanceText: mockEnhanceText,
    buildSystemPrompt: (basePrompt: string) => basePrompt,
    EnhancerApiError,
  };
});

vi.mock("../../src/i18n", () => ({
  default: {
    global: {
      locale: { value: "zh-TW" },
      t: (key: string, params?: Record<string, unknown>) => key === "voiceFlow.saveFailed" ? `${key}: ${params?.reason}` : key,
    },
  },
}));

vi.mock("../../src/lib/apiPricing", () => ({
  calculateWhisperCostCeiling: vi.fn(() => 0.000308),
  calculateChatCostCeiling: vi.fn(() => 0.000118),
}));

vi.mock("../../src/lib/vocabularyAnalyzer", () => ({
  analyzeCorrections: vi.fn().mockResolvedValue({
    suggestedTermList: [],
    usage: null,
  }),
}));

vi.mock("../../src/lib/sentry", () => ({
  captureError: vi.fn(),
}));

vi.mock("../../src/lib/logger", () => ({
  logInfoLine: vi.fn(),
  logErrorLine: vi.fn(),
}));

vi.mock("../../src/stores/useSettingsStore", () => ({
  useSettingsStore: () => ({
    loadSettings: mockLoadSettings,
    getApiKey: () => mockSettingsState.apiKey,
    readApiKeyForRequest: mockReadApiKeyForRequest,
    selectedLlmProviderId: "groq",
    getLlmApiKey: () => mockSettingsState.apiKey,
    getAiPrompt: () => mockSettingsState.aiPrompt,
    getAiPromptLocale: () => mockSettingsState.aiPromptLocale,
    refreshApiKey: vi.fn().mockResolvedValue(undefined),
    refreshLlmApiKey: vi.fn().mockResolvedValue(undefined),
    hasLlmApiKey: true,
    refreshEnhancementThreshold: vi.fn().mockResolvedValue(undefined),
    triggerMode: mockSettingsState.triggerMode,
    get promptMode() {
      return mockSettingsState.promptMode;
    },
    set promptMode(mode: string) {
      mockSettingsState.promptMode = mode;
    },
    get isScreenContextEnabled() {
      return mockSettingsState.isScreenContextEnabled;
    },
    savePromptMode: vi.fn().mockResolvedValue(undefined),
    get isEnhancementThresholdEnabled() {
      return mockSettingsState.isEnhancementThresholdEnabled;
    },
    get enhancementThresholdCharCount() {
      return mockSettingsState.enhancementThresholdCharCount;
    },
    get selectedLlmModelId() {
      return mockSettingsState.selectedLlmModelId;
    },
    get selectedWhisperModelId() {
      return mockSettingsState.selectedWhisperModelId;
    },
    get isMuteOnRecordingEnabled() {
      return mockSettingsState.isMuteOnRecordingEnabled;
    },
    get isSoundEffectsEnabled() {
      return mockSettingsState.isSoundEffectsEnabled;
    },
    get isSmartDictionaryEnabled() {
      return mockSettingsState.isSmartDictionaryEnabled;
    },
    get isCopyTranscriptionToClipboardEnabled() {
      return mockSettingsState.isCopyTranscriptionToClipboardEnabled;
    },
    getWhisperLanguageCode: () => mockSettingsState.whisperLanguageCode,
    get selectedTranscriptionLocale() {
      return mockSettingsState.selectedTranscriptionLocale;
    },
    get selectedLocale() {
      return mockSettingsState.selectedLocale;
    },
    selectedAudioInputDeviceName: "",
  }),
}));

vi.mock("../../src/stores/useVocabularyStore", () => ({
  useVocabularyStore: () => ({
    termList: mockVocabularyState.termList,
    getWhisperTermList: mockVocabularyState.getWhisperTermList,
    getAiTermList: mockVocabularyState.getAiTermList,
    recordCorrections: mockVocabularyState.recordCorrections,
    batchIncrementWeights: mockVocabularyState.batchIncrementWeights,
    isDuplicateTerm: () => false,
    addAiSuggestedTerm: vi.fn().mockResolvedValue(undefined),
  }),
}));

vi.mock("../../src/stores/useHistoryStore", () => ({
  useHistoryStore: () => ({
    addTranscription: mockAddTranscription,
    updateTranscriptionOnRetrySuccess: mockUpdateTranscriptionOnRetrySuccess,
    addApiUsage: mockAddApiUsage,
    updateTranscriptionFailure: mockUpdateTranscriptionFailure,
  }),
}));

import { useVoiceFlowStore } from "../../src/stores/useVoiceFlowStore";
import { analyzeCorrections } from "../../src/lib/vocabularyAnalyzer";
import { logInfoLine, logErrorLine } from "../../src/lib/logger";

function triggerHotkeyEvent(eventName: string, payload: unknown = undefined) {
  const callback = listenerCallbackMap.get(eventName);
  if (!callback) {
    throw new Error(`找不到事件監聽器: ${eventName}`);
  }
  callback({ payload });
}

function createDeferredPromise<T>() {
  let resolvePromise!: (value: T) => void;
  let rejectPromise!: (error?: unknown) => void;
  const promise = new Promise<T>((resolve, reject) => {
    resolvePromise = resolve;
    rejectPromise = reject;
  });
  return { promise, resolvePromise, rejectPromise };
}

const DEFAULT_TRANSCRIBE_RESULT = {
  rawText: "測試轉錄",
  transcriptionDurationMs: 320,
  noSpeechProbability: 0.01,
};

function createMockInvokeHandler(options?: {
  transcribeResult?: unknown;
  transcribeError?: Error;
  retranscribeResult?: unknown;
  retranscribeError?: Error;
  stopRecordingResult?: {
    recordingDurationMs: number;
  };
}): any {
  return async (cmd: string) => {
    switch (cmd) {
      case "start_recording":
        return undefined;
      case "stop_recording":
        return (
          options?.stopRecordingResult ?? {
            recordingDurationMs: 2500,
            peakEnergyLevel: 0.3,
            rmsEnergyLevel: 0.1,
          }
        );
      case "save_recording_file":
        return "/mock/recordings/test.wav";
      case "transcribe_audio":
        if (options?.transcribeError) throw options.transcribeError;
        if (options?.transcribeResult !== undefined) {
          return options.transcribeResult instanceof Promise
            ? await options.transcribeResult
            : options.transcribeResult;
        }
        return DEFAULT_TRANSCRIBE_RESULT;
      case "retranscribe_from_file":
        if (options?.retranscribeError) throw options.retranscribeError;
        if (options?.retranscribeResult !== undefined) {
          return options.retranscribeResult instanceof Promise
            ? await options.retranscribeResult
            : options.retranscribeResult;
        }
        return DEFAULT_TRANSCRIBE_RESULT;
      case "get_hud_target_position":
        return { monitorKey: "test", x: 100, y: 0 };
      default:
        return undefined;
    }
  };
}

describe("useVoiceFlowStore", () => {
  let performanceNowCounter = 0;

  beforeEach(() => {
    performanceNowCounter = 0;
    vi.spyOn(performance, "now").mockImplementation(() => {
      performanceNowCounter += 500;
      return performanceNowCounter;
    });
    setActivePinia(createPinia());
    mockSettingsState.promptMode = "minimal";
    listenerCallbackMap.clear();
    unlistenFunctionList.length = 0;
    mockListen.mockClear();
    mockEmit.mockClear().mockResolvedValue(undefined);
    mockInvoke.mockClear().mockImplementation(createMockInvokeHandler());
    mockDatabaseExecute.mockClear();
    mockUpdateTranscriptionFailure.mockClear();
    mockEnhanceText
      .mockClear()
      .mockResolvedValue({ text: "AI 整理後的書面語文字", usage: null });
    mockLoadSettings.mockClear().mockResolvedValue(undefined);
    mockSettingsState.apiKey = "test-api-key-123";
    mockReadApiKeyForRequest.mockReset().mockImplementation(async () => mockSettingsState.apiKey);
    mockSettingsState.aiPrompt = "自訂 prompt 內容";
    mockSettingsState.triggerMode = "hold";
    mockSettingsState.isEnhancementThresholdEnabled = true;
    mockSettingsState.enhancementThresholdCharCount = 10;
    mockSettingsState.selectedLlmModelId = "llama-3.3-70b-versatile";
    mockSettingsState.selectedWhisperModelId = "whisper-large-v3";
    mockSettingsState.isMuteOnRecordingEnabled = false;
    mockSettingsState.isSoundEffectsEnabled = true;
    mockSettingsState.isSmartDictionaryEnabled = false;
    mockSettingsState.whisperLanguageCode = "zh";
    mockSettingsState.aiPromptLocale = "ja";
    mockSettingsState.aiPrompt = "自訂 prompt 內容";
    mockSettingsState.selectedTranscriptionLocale = "auto";
    mockSettingsState.selectedLocale = "zh-TW";
    mockVocabularyState.termList = [];
    mockVocabularyState.getWhisperTermList
      .mockClear()
      .mockResolvedValue([]);
    mockVocabularyState.getAiTermList.mockReset().mockResolvedValue([]);
    mockVocabularyState.recordCorrections.mockReset().mockResolvedValue([]);
    vi.mocked(analyzeCorrections).mockReset().mockResolvedValue({ suggestedTermList: [], usage: null, rawResponse: "[]" });
    vi.mocked(logInfoLine).mockClear();
    vi.mocked(logErrorLine).mockClear();
    mockVocabularyState.batchIncrementWeights
      .mockClear()
      .mockResolvedValue(undefined);
    mockAddTranscription.mockClear().mockResolvedValue(undefined);
    mockUpdateTranscriptionOnRetrySuccess
      .mockClear()
      .mockResolvedValue(undefined);
    mockAddApiUsage.mockClear().mockResolvedValue(undefined);
    mockGetCurrentWindow.mockClear();
    mockWebviewWindowGetByLabel.mockClear();
    mockMainWindowShow.mockClear().mockResolvedValue(undefined);
    mockMainWindowSetFocus.mockClear().mockResolvedValue(undefined);
  });

  it.each([
    ["first", "success"], ["first", "failure"], ["retry", "success"], ["retry", "failure"],
  ])("%s 存檔等待時 ESC，晚到 %s 不送出且結束後可新錄", async (attempt, result) => {
    const save = createDeferredPromise<string>();
    const base = createMockInvokeHandler();
    let saveCount = 0;
    mockInvoke.mockImplementation(async (cmd: string) => {
      if (cmd === "save_recording_file") {
        saveCount++;
        if (attempt === "retry" && saveCount === 1) throw Error("disk full");
        return save.promise;
      }
      return base(cmd);
    });
    const store = useVoiceFlowStore(); await store.initialize();
    triggerHotkeyEvent("hotkey:pressed"); await vi.waitFor(() => expect(store.status).toBe("recording"));
    triggerHotkeyEvent("hotkey:released");
    let retry: Promise<void> | undefined;
    if (attempt === "retry") {
      await vi.waitFor(() => expect(store.hasUnsavedRecording).toBe(true));
      retry = store.retrySaveRecording();
    }
    await vi.waitFor(() => expect(store.isSavingRecording).toBe(true));
    triggerHotkeyEvent("escape:pressed");
    expect(store.status).toBe("cancelled");
    expect(store.hasUnsavedRecording).toBe(false);
    expect(store.isSavingRecording).toBe(true);
    triggerHotkeyEvent("hotkey:pressed");
    triggerHotkeyEvent("hotkey:toggled", { action: "start" });
    triggerHotkeyEvent("hotkey:mode-toggle");
    expect(store.modeSwitchLabel).toBe("");
    expect(mockInvoke.mock.calls.filter(([cmd]) => cmd === "start_recording")).toHaveLength(1);
    expect(mockInvoke.mock.calls.filter(([cmd]) => cmd === "stop_recording")).toHaveLength(1);
    if (result === "success") save.resolvePromise("/mock/A.wav");
    else save.rejectPromise(Error("disk still full"));
    await retry;
    await vi.waitFor(() => expect(store.isSavingRecording).toBe(false));
    expect(store.hasUnsavedRecording).toBe(false);
    expect(store.status).toBe("cancelled");
    await store.retrySaveRecording();
    expect(saveCount).toBe(attempt === "retry" ? 2 : 1);
    expect(mockInvoke.mock.calls.some(([cmd]) => cmd === "transcribe_audio" || cmd === "paste_text")).toBe(false);
    expect(mockAddTranscription).not.toHaveBeenCalled();
    triggerHotkeyEvent("hotkey:pressed");
    await vi.waitFor(() => expect(store.status).toBe("recording"));
    expect(mockInvoke.mock.calls.filter(([cmd]) => cmd === "start_recording")).toHaveLength(2);
    store.cleanup();
  });

  it.each(["stop_recording", "restore_system_audio"])("取消 A 時 %s 回覆晚於 B 開始，不得接著保存或停止 B", async (deferredCommand) => {
    const pending = createDeferredPromise<unknown>();
    const base = createMockInvokeHandler();
    let didDefer = false;
    mockInvoke.mockImplementation(async (cmd: string) => {
      if (cmd === deferredCommand && !didDefer) { didDefer = true; return pending.promise; }
      return base(cmd);
    });
    const store = useVoiceFlowStore(); await store.initialize();
    triggerHotkeyEvent("hotkey:pressed"); await vi.waitFor(() => expect(store.status).toBe("recording"));
    triggerHotkeyEvent("hotkey:released"); await vi.waitFor(() => expect(didDefer).toBe(true));
    triggerHotkeyEvent("escape:pressed"); triggerHotkeyEvent("hotkey:pressed");
    await vi.waitFor(() => expect(mockInvoke.mock.calls.filter(([cmd]) => cmd === "start_recording")).toHaveLength(2));
    pending.resolvePromise({ recordingDurationMs: 2500, peakEnergyLevel: 0.3, rmsEnergyLevel: 0.1 });
    await new Promise(resolve => setTimeout(resolve, 10));
    expect(store.status).toBe("recording");
    expect(mockInvoke.mock.calls.some(([cmd]) => cmd === "save_recording_file")).toBe(false);
    expect(mockInvoke.mock.calls.filter(([cmd]) => cmd === "stop_recording")).toHaveLength(deferredCommand === "stop_recording" ? 2 : 1);
    triggerHotkeyEvent("hotkey:released");
    await vi.waitFor(() => expect(store.status).toBe("success"));
    expect(mockInvoke.mock.calls.filter(([cmd]) => cmd === "save_recording_file")).toHaveLength(1);
    store.cleanup();
  });

  it.each(["time-first", "release-first"])("R3 真實事件 %s：第一次 stop 未完成時第二事件不重複結束", async (order) => {
    const stop = createDeferredPromise<unknown>();
    const transcribe = createDeferredPromise<unknown>();
    const base = createMockInvokeHandler({ transcribeResult: transcribe.promise });
    mockInvoke.mockImplementation(async (cmd: string) => cmd === "stop_recording" ? stop.promise : base(cmd));
    const store = useVoiceFlowStore();
    await store.initialize();
    triggerHotkeyEvent("hotkey:pressed");
    await vi.waitFor(() => expect(store.status).toBe("recording"));
    const events = order === "time-first" ? ["recording:time-limit", "hotkey:released"] : ["hotkey:released", "recording:time-limit"];
    triggerHotkeyEvent(events[0]!);
    await vi.waitFor(() => expect(mockInvoke.mock.calls.filter(([cmd]) => cmd === "stop_recording")).toHaveLength(1));
    triggerHotkeyEvent(events[1]!);
    stop.resolvePromise({ recordingDurationMs: 600000, peakEnergyLevel: 0.3, rmsEnergyLevel: 0.1 });
    await vi.waitFor(() => expect(mockInvoke.mock.calls.filter(([cmd]) => cmd === "transcribe_audio")).toHaveLength(1));
    expect(mockInvoke.mock.calls.filter(([cmd]) => cmd === "stop_recording")).toHaveLength(1);
    expect(mockInvoke.mock.calls.filter(([cmd]) => cmd === "save_recording_file")).toHaveLength(1);
    expect(store.message).toBe("voiceFlow.timeLimit");
    expect(store.isTimeLimitReached).toBe(true);
    transcribe.resolvePromise(DEFAULT_TRANSCRIBE_RESULT);
    await vi.waitFor(() => expect(store.status).toBe("success"));
    expect(store.isTimeLimitReached).toBe(false);
    store.cleanup();
  });

  it("錄滿但缺 key：保留失敗歷史且不宣稱送出", async () => {
    mockInvoke.mockImplementation(createMockInvokeHandler({ stopRecordingResult: { recordingDurationMs: 600000 } }));
    const store = useVoiceFlowStore(); await store.initialize();
    triggerHotkeyEvent("hotkey:pressed");
    await vi.waitFor(() => expect(store.status).toBe("recording"));
    mockSettingsState.apiKey = "";
    triggerHotkeyEvent("recording:time-limit");
    await vi.waitFor(() => expect(store.status).toBe("error"));
    expect(mockAddTranscription).toHaveBeenCalledWith(expect.objectContaining({ status: "failed", audioFilePath: "/mock/recordings/test.wav" }));
    expect(mockInvoke.mock.calls.some(([cmd]) => cmd === "transcribe_audio")).toBe(false);
    expect(mockEmit.mock.calls.some(([, payload]) => payload?.message === "voiceFlow.timeLimit")).toBe(false);
    store.cleanup();
  });

  it.each(["hold", "toggle"])("存檔失敗 A 可互動重存且 %s 不能覆蓋 A，重存後到終態仍鎖住", async (mode) => {
    vi.useFakeTimers();
    mockSettingsState.triggerMode = mode;
    const vocab = createDeferredPromise<string[]>();
    const saving = createDeferredPromise<string>();
    const base = createMockInvokeHandler();
    let saveCount = 0;
    let wavSlot = "A";
    const sent: string[] = [];
    mockInvoke.mockImplementation(async (cmd: string) => {
      if (cmd === "start_recording") { if (mockInvoke.mock.calls.filter(([c]) => c === cmd).length > 1) wavSlot = "B"; }
      if (cmd === "save_recording_file") { if (++saveCount === 1) throw new Error("disk full"); return saving.promise; }
      if (cmd === "transcribe_audio") sent.push(wavSlot);
      return base(cmd);
    });
    const store = useVoiceFlowStore(); await store.initialize();
    const start = () => triggerHotkeyEvent(mode === "hold" ? "hotkey:pressed" : "hotkey:toggled", { action: "start" });
    const stop = () => triggerHotkeyEvent(mode === "hold" ? "hotkey:released" : "hotkey:toggled", { action: "stop" });
    start(); await vi.waitFor(() => expect(store.status).toBe("recording")); stop();
    await vi.waitFor(() => expect(store.hasUnsavedRecording).toBe(true));
    expect(store.message).toBe("voiceFlow.saveFailed: disk full");
    expect(mockGetCurrentWindow.mock.results.at(-1)?.value.setIgnoreCursorEvents).toHaveBeenLastCalledWith(false);
    expect(sent).toEqual([]);
    const hudWindow = mockGetCurrentWindow.mock.results.at(-1)!.value;
    hudWindow.hide.mockClear();
    triggerHotkeyEvent("hotkey:error", { error: "ACCESSIBILITY_PERMISSION", message: "tap failed" });
    await vi.advanceTimersByTimeAsync(10000);
    expect(store.message).toBe("voiceFlow.saveFailed: disk full");
    expect(hudWindow.hide).not.toHaveBeenCalled();
    expect(store.hasUnsavedRecording).toBe(true);
    start(); stop(); triggerHotkeyEvent("hotkey:mode-toggle"); triggerHotkeyEvent("escape:pressed");
    await vi.advanceTimersByTimeAsync(10000);
    expect(store.status).toBe("error"); expect(store.hasUnsavedRecording).toBe(true);
    expect(store.modeSwitchLabel).toBe("");
    mockVocabularyState.getWhisperTermList.mockReturnValueOnce(vocab.promise);
    const retry = store.retrySaveRecording();
    await store.retrySaveRecording();
    store.discardUnsavedRecording();
    expect(store.hasUnsavedRecording).toBe(true); expect(saveCount).toBe(2);
    saving.resolvePromise("/mock/recordings/A.wav"); await retry;
    await vi.waitFor(() => expect(store.status).toBe("transcribing"));
    start(); stop(); triggerHotkeyEvent("hotkey:mode-toggle");
    expect(store.modeSwitchLabel).toBe("");
    expect(mockInvoke.mock.calls.filter(([cmd]) => cmd === "start_recording")).toHaveLength(1);
    expect(mockInvoke.mock.calls.filter(([cmd]) => cmd === "stop_recording")).toHaveLength(1);
    vocab.resolvePromise([]);
    await vi.waitFor(() => expect(store.status).toBe("success"));
    expect(sent).toEqual(["A"]);
    expect(mockAddTranscription).toHaveBeenCalledWith(expect.objectContaining({ audioFilePath: "/mock/recordings/A.wav", status: "success" }));
    start(); await vi.waitFor(() => expect(mockInvoke.mock.calls.filter(([cmd]) => cmd === "start_recording")).toHaveLength(2));
    store.cleanup(); vi.useRealTimers();
  });

  it("放棄僅存記憶體的錄音後不送出，並解除下一次開始的鎖", async () => {
    const base = createMockInvokeHandler();
    mockInvoke.mockImplementation(async (cmd: string) => { if (cmd === "save_recording_file") throw Error("disk"); return base(cmd); });
    const store = useVoiceFlowStore(); await store.initialize();
    triggerHotkeyEvent("hotkey:pressed"); await vi.waitFor(() => expect(store.status).toBe("recording"));
    triggerHotkeyEvent("hotkey:released"); await vi.waitFor(() => expect(store.hasUnsavedRecording).toBe(true));
    store.discardUnsavedRecording();
    expect(store.status).toBe("idle"); expect(store.hasUnsavedRecording).toBe(false);
    triggerHotkeyEvent("hotkey:pressed"); await vi.waitFor(() => expect(store.status).toBe("recording"));
    expect(mockInvoke.mock.calls.some(([cmd]) => cmd === "transcribe_audio")).toBe(false);
    store.cleanup();
  });

  describe("更新前回答：還有沒處理完的錄音嗎", () => {
    let requestId = 0;
    function ask() {
      triggerHotkeyEvent("voice-flow:progress-request", { requestId: ++requestId });
      const [target, event, payload] = mockEmitTo.mock.calls.at(-1)!;
      expect([target, event]).toEqual(["main-window", "voice-flow:progress-reply"]);
      expect(payload).toMatchObject({ requestId });
      return payload as { phase: string; round: number };
    }
    /** 讓流程停在指定的呼叫，回傳放行用的 promise。 */
    function holdCommand(command: string, options: Parameters<typeof createMockInvokeHandler>[0] = {}) {
      const held = createDeferredPromise<unknown>();
      const base = createMockInvokeHandler(options);
      mockInvoke.mockImplementation(async (cmd: string) => (cmd === command ? held.promise : base(cmd)));
      return held;
    }
    async function record(store: ReturnType<typeof useVoiceFlowStore>) {
      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => expect(store.status).toBe("recording"));
      triggerHotkeyEvent("hotkey:released");
    }
    const called = (command: string) => vi.waitFor(() => expect(mockInvoke.mock.calls.some(([cmd]) => cmd === command)).toBe(true));

    it("沒錄音是 idle；麥克風還在啟動就算錄音中；新的一輪編號不同", async () => {
      const store = useVoiceFlowStore(); await store.initialize();
      const before = ask();
      expect(before.phase).toBe("idle");
      const microphone = holdCommand("start_recording");
      triggerHotkeyEvent("hotkey:pressed");
      const started = ask();
      expect(started.phase).toBe("recording");
      expect(started.round).not.toBe(before.round);
      microphone.resolvePromise(undefined);
      await vi.waitFor(() => expect(store.status).toBe("recording"));
      expect(ask().phase).toBe("recording");
      triggerHotkeyEvent("escape:pressed");
      expect(ask().phase).toBe("idle");
      store.cleanup();
    });

    it.each(["save_recording_file", "transcribe_audio", "paste_text"])("停在 %s 時是處理中，寫完記錄才是 idle", async (command) => {
      const store = useVoiceFlowStore(); await store.initialize();
      const held = holdCommand(command);
      const saving = createDeferredPromise<undefined>();
      mockAddTranscription.mockReturnValueOnce(saving.promise);
      await record(store); await called(command);
      expect(ask().phase).toBe("processing");
      held.resolvePromise(command === "transcribe_audio" ? DEFAULT_TRANSCRIBE_RESULT : command === "save_recording_file" ? "/mock/a.wav" : undefined);
      await vi.waitFor(() => expect(mockAddTranscription).toHaveBeenCalled());
      expect(store.status).toBe("success");
      expect(ask().phase).toBe("processing");
      saving.resolvePromise(undefined);
      await vi.waitFor(() => expect(ask().phase).toBe("idle"));
      store.cleanup();
    });

    it.each(["整理", "語音編輯"])("%s途中是處理中", async (stage) => {
      const isEdit = stage === "語音編輯";
      const base = createMockInvokeHandler({ transcribeResult: { rawText: "這是一段超過十個字的口述內容", transcriptionDurationMs: 1, noSpeechProbability: 0.01 } });
      mockInvoke.mockImplementation(async (cmd: string) => (cmd === "read_selection_state" && isEdit ? { kind: "selection", text: "原文" } : base(cmd)));
      const enhancement = createDeferredPromise<{ text: string; usage: null }>();
      mockEnhanceText.mockImplementationOnce(() => enhancement.promise);
      const store = useVoiceFlowStore(); await store.initialize();
      await record(store);
      await vi.waitFor(() => expect(mockEnhanceText).toHaveBeenCalled());
      expect(store.status).toBe(isEdit ? "editing" : "enhancing");
      expect(ask().phase).toBe("processing");
      enhancement.resolvePromise({ text: "AI 整理後的書面語文字", usage: null });
      await vi.waitFor(() => expect(ask().phase).toBe("idle"));
      store.cleanup();
    });

    it.each(["成功", "失敗"])("貼上途中按 ESC：貼上%s後記錄寫完，才是 idle", async (result) => {
      const store = useVoiceFlowStore(); await store.initialize();
      const paste = holdCommand("paste_text");
      const saving = createDeferredPromise<undefined>();
      mockAddTranscription.mockReturnValueOnce(saving.promise);
      await record(store); await called("paste_text");
      triggerHotkeyEvent("escape:pressed");
      expect(ask().phase).toBe("processing");
      if (result === "成功") paste.resolvePromise(undefined); else paste.rejectPromise(new Error("paste failed"));
      await vi.waitFor(() => expect(mockAddTranscription).toHaveBeenCalled());
      expect(ask().phase).toBe("processing");
      saving.rejectPromise(new Error("database is locked"));
      await vi.waitFor(() => expect(ask().phase).toBe("idle"));
      store.cleanup();
    });

    it("兩筆記錄重疊寫入，第一筆寫完仍是處理中", async () => {
      const store = useVoiceFlowStore(); await store.initialize();
      const savingList = [createDeferredPromise<undefined>(), createDeferredPromise<undefined>()];
      savingList.forEach(({ promise }) => mockAddTranscription.mockReturnValueOnce(promise));
      for (const count of [1, 2]) {
        await record(store);
        await vi.waitFor(() => expect(mockAddTranscription).toHaveBeenCalledTimes(count));
      }
      savingList[0].resolvePromise(undefined);
      await new Promise((resolve) => setTimeout(resolve, 0));
      expect(ask().phase).toBe("processing");
      savingList[1].resolvePromise(undefined);
      await vi.waitFor(() => expect(ask().phase).toBe("idle"));
      store.cleanup();
    });

    it("轉錄失敗後是 idle；從提示框重送時是處理中", async () => {
      const store = useVoiceFlowStore(); await store.initialize();
      const again = holdCommand("retranscribe_from_file", { transcribeResult: { rawText: "", transcriptionDurationMs: 1, noSpeechProbability: 0.9 } });
      await record(store);
      await vi.waitFor(() => expect(store.status).toBe("error"));
      await vi.waitFor(() => expect(ask().phase).toBe("idle"));
      const retry = store.handleRetryTranscription();
      await called("retranscribe_from_file");
      expect(ask().phase).toBe("processing");
      const enhancement = createDeferredPromise<{ text: string; usage: null }>();
      mockEnhanceText.mockClear().mockImplementationOnce(() => enhancement.promise);
      again.resolvePromise({ rawText: "這是一段超過十個字的口述內容", transcriptionDurationMs: 1, noSpeechProbability: 0.01 });
      await vi.waitFor(() => expect(mockEnhanceText).toHaveBeenCalled());
      expect(ask().phase).toBe("processing");
      enhancement.resolvePromise({ text: "AI 整理後的書面語文字", usage: null }); await retry;
      expect(ask().phase).toBe("idle");
      store.cleanup();
    });

    it("存檔失敗要等使用者決定；重存途中是處理中；放棄後是 idle", async () => {
      const store = useVoiceFlowStore(); await store.initialize();
      const base = createMockInvokeHandler();
      const saving = createDeferredPromise<string>();
      let saveCount = 0;
      mockInvoke.mockImplementation(async (cmd: string) => {
        if (cmd !== "save_recording_file") return base(cmd);
        if (++saveCount === 1) throw new Error("disk full");
        return saving.promise;
      });
      await record(store);
      await vi.waitFor(() => expect(store.hasUnsavedRecording).toBe(true));
      expect(ask().phase).toBe("unsaved");
      const retry = store.retrySaveRecording();
      expect(ask().phase).toBe("processing");
      saving.rejectPromise(new Error("disk full")); await retry;
      expect(ask().phase).toBe("unsaved");
      store.discardUnsavedRecording();
      expect(ask().phase).toBe("idle");
      store.cleanup();
    });

    it("前一筆記錄還在寫，這一段存檔失敗：先告訴使用者有錄音沒存好", async () => {
      const store = useVoiceFlowStore(); await store.initialize();
      const saving = createDeferredPromise<undefined>();
      mockAddTranscription.mockReturnValueOnce(saving.promise);
      await record(store);
      await vi.waitFor(() => expect(mockAddTranscription).toHaveBeenCalled());
      const base = createMockInvokeHandler();
      mockInvoke.mockImplementation(async (cmd: string) => { if (cmd === "save_recording_file") throw new Error("disk full"); return base(cmd); });
      await record(store);
      await vi.waitFor(() => expect(store.hasUnsavedRecording).toBe(true));
      expect(ask().phase).toBe("unsaved");
      saving.resolvePromise(undefined);
      store.cleanup();
    });

    it("按兩下取消後麥克風才啟動完，仍是 idle", async () => {
      vi.useFakeTimers();
      const store = useVoiceFlowStore(); await store.initialize();
      const microphone = holdCommand("start_recording");
      triggerHotkeyEvent("hotkey:pressed"); await vi.advanceTimersByTimeAsync(100);
      triggerHotkeyEvent("hotkey:released"); await vi.advanceTimersByTimeAsync(150);
      triggerHotkeyEvent("hotkey:mode-toggle"); await vi.advanceTimersByTimeAsync(100);
      microphone.resolvePromise(undefined); await vi.advanceTimersByTimeAsync(100);
      expect(ask().phase).toBe("idle");
      store.cleanup(); vi.useRealTimers();
    });
  });

  it.each(["enhance", "paste"])("R2 語音編輯 %s 失敗保留原錄音與失敗歷史", async (failure) => {
    const base = createMockInvokeHandler();
    mockInvoke.mockImplementation(async (cmd: string) => {
      if (cmd === "read_selection_state") return { kind: "selection", text: "原選取文字" };
      if (cmd === "paste_text" && failure === "paste") throw Error("paste failed");
      return base(cmd);
    });
    if (failure === "enhance") mockEnhanceText.mockRejectedValueOnce(Error("edit failed"));
    const store = useVoiceFlowStore(); await store.initialize();
    triggerHotkeyEvent("hotkey:pressed"); await vi.waitFor(() => expect(store.status).toBe("recording"));
    triggerHotkeyEvent("hotkey:released"); await vi.waitFor(() => expect(store.status).toBe("error"));
    expect(mockAddTranscription).toHaveBeenCalledWith(expect.objectContaining({ status: "failed", isEditMode: true, editSourceText: "原選取文字", audioFilePath: "/mock/recordings/test.wav" }));
    if (failure === "enhance") expect(mockInvoke.mock.calls.some(([cmd]) => cmd === "paste_text")).toBe(false);
    // 語音請求已經送出，用量照記
    await vi.waitFor(() => expect(mockAddApiUsage.mock.calls.filter(([u]) => u.apiType === "whisper")).toHaveLength(1));
    store.cleanup();
  });

  it("語音編輯遇到 Groq 額度用完：說原因，不叫人到記錄重試", async () => {
    const { EnhancerApiError } = await import("../../src/lib/enhancer");
    const base = createMockInvokeHandler();
    mockInvoke.mockImplementation(async (cmd: string) =>
      cmd === "read_selection_state" ? { kind: "selection", text: "原選取文字" } : base(cmd));
    mockEnhanceText.mockRejectedValueOnce(new EnhancerApiError(429, "x", "", { retryAfterSecs: 864 } as never));
    const store = useVoiceFlowStore(); await store.initialize();
    triggerHotkeyEvent("hotkey:pressed"); await vi.waitFor(() => expect(store.status).toBe("recording"));
    triggerHotkeyEvent("hotkey:released"); await vi.waitFor(() => expect(store.status).toBe("error"));
    await vi.waitFor(() => expect(mockAddApiUsage).toHaveBeenCalled());
    expect(store.message).toBe("errors.transcription.rateLimitedWait");
    expect(store.isRetryInRecordsHintVisible).toBe(false);
    expect(mockAddTranscription.mock.calls[0][0].failure).toEqual({ kind: "edit_failed", status: 429 });
    store.cleanup();
  });

  it("[P1] 按兩下切換模式：HUD 收到「已切換至〇〇模式」整句（C3）", async () => {
    const store = useVoiceFlowStore();
    await store.initialize();
    listenerCallbackMap.get("hotkey:mode-toggle")?.({ payload: undefined } as never);
    // 本檔 i18n 回傳 key：送出的是整句 key，不是只有模式名稱
    expect(store.modeSwitchLabel).toBe("voiceFlow.modeSwitched");
  });

  it("[P0] initialize 應載入設定並註冊所有熱鍵事件", async () => {
    const store = useVoiceFlowStore();

    await store.initialize();

    expect(mockLoadSettings).toHaveBeenCalledTimes(1);
    expect(mockListen).toHaveBeenCalledWith(
      "hotkey:pressed",
      expect.any(Function),
    );
    expect(mockListen).toHaveBeenCalledWith(
      "hotkey:released",
      expect.any(Function),
    );
    expect(mockListen).toHaveBeenCalledWith(
      "hotkey:toggled",
      expect.any(Function),
    );
    expect(mockListen).toHaveBeenCalledWith(
      "hotkey:error",
      expect.any(Function),
    );
    expect(mockListen).not.toHaveBeenCalledWith(
      "cancel:requested",
      expect.any(Function),
    );
  });

  it("[P0] transitionTo 應處理 HUD 顯示與 success/error 自動收合", async () => {
    vi.useFakeTimers();
    const store = useVoiceFlowStore();

    store.transitionTo("recording", "voiceFlow.recording");
    expect(store.status).toBe("recording");
    expect(store.message).toBe("voiceFlow.recording");

    store.transitionTo("success", "voiceFlow.pasteSuccess");
    expect(store.status).toBe("success");
    vi.advanceTimersByTime(1000);
    await Promise.resolve();
    expect(store.status).toBe("idle");

    store.transitionTo("error", "網路異常");
    expect(store.status).toBe("error");
    vi.advanceTimersByTime(3000);
    await Promise.resolve();
    expect(store.status).toBe("idle");

    vi.useRealTimers();
  });

  it("[P0] HOTKEY_PRESSED 只會在未錄音時啟動錄音並廣播 recording", async () => {
    const store = useVoiceFlowStore();
    await store.initialize();

    triggerHotkeyEvent("hotkey:pressed");
    await vi.waitFor(() => {
      expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
        deviceName: "",
      });
    });

    triggerHotkeyEvent("hotkey:pressed");
    await Promise.resolve();

    const startRecordingCallCount = mockInvoke.mock.calls.filter(
      (call) => call[0] === "start_recording",
    ).length;
    expect(startRecordingCallCount).toBe(1);
    expect(store.status).toBe("recording");
    expect(mockEmit).toHaveBeenCalledWith("voice-flow:state-changed", {
      status: "recording",
      message: "voiceFlow.recording",
    });
  });

  it("[P0] HOTKEY_RELEASED 應完成 錄音→轉錄→貼上→success 並廣播事件", async () => {
    const store = useVoiceFlowStore();
    await store.initialize();

    triggerHotkeyEvent("hotkey:pressed");
    await vi.waitFor(() => {
      expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
        deviceName: "",
      });
    });

    triggerHotkeyEvent("hotkey:released");
    await vi.waitFor(() => {
      expect(mockInvoke).toHaveBeenCalledWith("paste_text", {
        text: "測試轉錄",
        restoreClipboard: false,
      });
    });

    expect(mockInvoke).toHaveBeenCalledWith("stop_recording");
    expect(mockInvoke).toHaveBeenCalledWith("transcribe_audio", {
      apiKey: "test-api-key-123",
      vocabularyTermList: null,
      modelId: "whisper-large-v3",
      language: "zh",
    });
    expect(store.status).toBe("success");
    expect(store.message).toBe("voiceFlow.pasteSuccess");
    expect(mockEmit).toHaveBeenCalledWith("voice-flow:state-changed", {
      status: "success",
      message: "voiceFlow.pasteSuccess",
    });
  });

  describe("選取偵測三態（#24/#25 編輯模式判定）", () => {
    function withSelectionState(
      state: { kind: string; text: string | null },
      clipboardText: string | null = null,
    ) {
      const base = createMockInvokeHandler();
      mockInvoke.mockImplementation(async (cmd: string, args?: unknown) => {
        if (cmd === "read_selection_state") return state;
        if (cmd === "read_selected_text") return clipboardText;
        return base(cmd, args);
      });
    }

    it("[P0] AX 回報 selection 應直接進編輯模式、不呼叫剪貼簿擷取", async () => {
      withSelectionState({ kind: "selection", text: "選取的文字" });
      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(store.isEditMode).toBe(true);
      });

      expect(mockInvoke).not.toHaveBeenCalledWith("read_selected_text");
    });

    it("[P0] AX 回報 noSelection 應走一般聽寫、全程不模擬 Cmd+C", async () => {
      withSelectionState({ kind: "noSelection", text: null });
      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });

      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("paste_text", {
          text: "測試轉錄",
          restoreClipboard: false,
        });
      });

      expect(store.isEditMode).toBe(false);
      expect(mockInvoke).not.toHaveBeenCalledWith("read_selected_text");
    });

    it("[P0] AX 回報 unavailable 應在停止錄音後走剪貼簿後備並進編輯模式", async () => {
      withSelectionState({ kind: "unavailable", text: null }, "後備選取的文字");
      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });
      // 錄音開始階段不可有任何按鍵模擬（#25：按鍵還壓著）
      expect(mockInvoke).not.toHaveBeenCalledWith("read_selected_text");

      triggerHotkeyEvent("hotkey:released");
      // 後備有 250ms 等按鍵放開的延遲；轉錄先完成時模式判定必須等它
      await vi.waitFor(
        () => {
          expect(mockEnhanceText).toHaveBeenCalledWith(
            "後備選取的文字",
            expect.anything(),
            expect.anything(),
          );
        },
        { timeout: 3000 },
      );
      expect(mockInvoke).toHaveBeenCalledWith("read_selected_text");
    });
  });

  // #79/#80：Windows 改用 UIA 讀選取，任何情況都不得退回模擬 Ctrl+C（read_selected_text）
  describe("Windows 選取偵測：不模擬複製、有界等待、拒收晚到", () => {
    const WINDOWS_UA =
      "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36 Edg/130.0.0.0";

    beforeEach(() => {
      Object.defineProperty(navigator, "userAgent", {
        value: WINDOWS_UA,
        configurable: true,
      });
      // 期限判定靠 Date.now 與 setTimeout：用假時鐘讓時序固定，CI 排程延遲不會讓正確的程式變紅。
      // 本組不用 vi.waitFor（它的期限是真實時間，機器一卡就可能在假時鐘走到位之前放棄），
      // 一律明確推進假時鐘後直接斷言。
      vi.useFakeTimers();
    });

    afterEach(() => {
      vi.useRealTimers();
      // 移除實例上的覆寫，回到 jsdom 原型上的預設值
      delete (navigator as unknown as { userAgent?: string }).userAgent;
    });

    function withSelectionProbe(
      probe: () => Promise<unknown>,
      transcribe?: () => Promise<unknown>,
    ) {
      const base = createMockInvokeHandler();
      mockInvoke.mockImplementation(async (cmd: string, args?: unknown) => {
        if (cmd === "read_selection_state") return probe();
        if (cmd === "read_selected_text") return "不該被讀到的剪貼簿";
        if (cmd === "transcribe_audio" && transcribe) return transcribe();
        return base(cmd, args);
      });
    }

    // 放開後走完整段流程所需的假時間：短按的雙擊判定 400ms、判定期限 500ms、
    // 慢轉錄 1000ms 都在這之內
    const FLOW_SETTLE_MS = 2000;

    // 按下後同步就會發出探測並呼叫 start_recording，不推進假時鐘：
    // 探測發出到放開之間固定為 0ms，各案例的延遲才都從同一起點算
    function pressUntilRecording() {
      triggerHotkeyEvent("hotkey:pressed");
      expect(mockInvoke).toHaveBeenCalledWith("start_recording", { deviceName: "" });
    }

    function recordOnce() {
      pressUntilRecording();
      triggerHotkeyEvent("hotkey:released");
    }

    it("[AC3] 探測回報 selection → 進編輯模式、不呼叫剪貼簿擷取", async () => {
      withSelectionProbe(async () => ({ kind: "selection", text: "選取的文字" }));
      const store = useVoiceFlowStore();
      await store.initialize();

      recordOnce();
      await vi.advanceTimersByTimeAsync(FLOW_SETTLE_MS);
      expect(mockEnhanceText).toHaveBeenCalledWith(
        "選取的文字",
        expect.anything(),
        expect.anything(),
      );
      // #83：編輯模式可能要求「翻成簡體」，不可帶 transcriptLocale 強轉繁體
      expect(mockEnhanceText.mock.calls[0][2]).not.toHaveProperty(
        "transcriptLocale",
      );
      expect(mockInvoke).not.toHaveBeenCalledWith("read_selected_text");
    });

    it("[AC3] 探測在期限內、但比轉錄晚回報 selection → 判定前等它，仍進編輯模式", async () => {
      // 轉錄比探測快：探測在轉錄完成、判定點開始等待後才落地（仍在 500ms 期限內），
      // 判定點若不等就會漏掉使用者的選取
      let resolveProbe: (value: unknown) => void = () => {};
      withSelectionProbe(
        () =>
          new Promise((resolve) => {
            resolveProbe = resolve;
          }),
        async () => {
          setTimeout(() => resolveProbe({ kind: "selection", text: "稍慢的選取" }), 1);
          return DEFAULT_TRANSCRIBE_RESULT;
        },
      );
      const store = useVoiceFlowStore();
      await store.initialize();

      recordOnce();
      await vi.advanceTimersByTimeAsync(FLOW_SETTLE_MS);
      expect(mockEnhanceText).toHaveBeenCalledWith(
        "稍慢的選取",
        expect.anything(),
        expect.anything(),
      );
      expect(mockInvoke).not.toHaveBeenCalledWith("read_selected_text");
    });

    const delayedSelection = (text: string, ms: number) => () =>
      new Promise((resolve) => setTimeout(() => resolve({ kind: "selection", text }), ms));

    it("[AC3] 轉錄慢、探測超過期限才回報 selection（尚未判定）→ 不寫入、一般聽寫", async () => {
      // 探測 700ms 才回來（超過 500ms 期限），但轉錄從呼叫起 1000ms 才完成、還沒輪到判定
      withSelectionProbe(
        delayedSelection("超時的選取", 700),
        () =>
          new Promise((resolve) =>
            setTimeout(() => resolve(DEFAULT_TRANSCRIBE_RESULT), 1000),
          ),
      );
      const store = useVoiceFlowStore();
      await store.initialize();

      recordOnce();
      await vi.advanceTimersByTimeAsync(FLOW_SETTLE_MS);
      expect(mockInvoke).toHaveBeenCalledWith("paste_text", {
        text: "測試轉錄",
        restoreClipboard: false,
      });
      expect(store.isEditMode).toBe(false);
      expect(mockEnhanceText).not.toHaveBeenCalledWith(
        "超時的選取",
        expect.anything(),
        expect.anything(),
      );
      expect(mockInvoke).not.toHaveBeenCalledWith("read_selected_text");
    });

    it("[AC3] 錄音中探測超過期限才回報 selection → 放開後不進編輯模式", async () => {
      withSelectionProbe(delayedSelection("錄音中超時的選取", 700));
      const store = useVoiceFlowStore();
      await store.initialize();

      pressUntilRecording();
      // 按著講 900ms：探測在 700ms 落地時已超過期限
      await vi.advanceTimersByTimeAsync(900);
      expect(store.isEditMode).toBe(false);
      triggerHotkeyEvent("hotkey:released");

      await vi.advanceTimersByTimeAsync(FLOW_SETTLE_MS);
      expect(mockInvoke).toHaveBeenCalledWith("paste_text", {
        text: "測試轉錄",
        restoreClipboard: false,
      });
      expect(store.isEditMode).toBe(false);
      expect(mockInvoke).not.toHaveBeenCalledWith("read_selected_text");
    });

    it("[AC2] 探測回報 noSelection → 一般聽寫、全程不呼叫剪貼簿擷取", async () => {
      withSelectionProbe(async () => ({ kind: "noSelection", text: null }));
      const store = useVoiceFlowStore();
      await store.initialize();

      recordOnce();
      await vi.advanceTimersByTimeAsync(FLOW_SETTLE_MS);
      expect(mockInvoke).toHaveBeenCalledWith("paste_text", {
        text: "測試轉錄",
        restoreClipboard: false,
      });
      expect(store.isEditMode).toBe(false);
      expect(mockInvoke).not.toHaveBeenCalledWith("read_selected_text");
    });

    it("[AC2] 探測失敗 → 一般聽寫、不呼叫剪貼簿擷取", async () => {
      withSelectionProbe(async () => {
        throw new Error("uia failed");
      });
      const store = useVoiceFlowStore();
      await store.initialize();

      recordOnce();
      await vi.advanceTimersByTimeAsync(FLOW_SETTLE_MS);
      expect(mockInvoke).toHaveBeenCalledWith("paste_text", {
        text: "測試轉錄",
        restoreClipboard: false,
      });
      expect(store.isEditMode).toBe(false);
      expect(mockInvoke).not.toHaveBeenCalledWith("read_selected_text");
    });

    it("[AC2][AC3] 探測逾時後才回報 selection → 期限內一般聽寫，晚到結果不改模式、不排剪貼簿後備", async () => {
      let resolveProbe: (value: unknown) => void = () => {};
      withSelectionProbe(
        () =>
          new Promise((resolve) => {
            resolveProbe = resolve;
          }),
      );
      const store = useVoiceFlowStore();
      await store.initialize();

      const probeIssuedAt = Date.now(); // 按下到探測發出不推進假時鐘，兩者同刻
      recordOnce();
      // 停止時主探測還沒回覆：macOS 會排 250ms 剪貼簿後備，Windows 不可以
      await vi.advanceTimersByTimeAsync(FLOW_SETTLE_MS);
      expect(mockInvoke).toHaveBeenCalledWith("paste_text", {
        text: "測試轉錄",
        restoreClipboard: false,
      });
      expect(store.isEditMode).toBe(false);

      // 模式判定後才落地的選取：不得改寫已判定的模式。把牆鐘撥回探測發出時
      // （例：系統校時），期限條件看起來仍未逾時，只能靠「已判定」這道鎖擋下
      vi.setSystemTime(probeIssuedAt);
      resolveProbe({ kind: "selection", text: "晚到的選取" });
      await vi.advanceTimersByTimeAsync(50);
      expect(store.isEditMode).toBe(false);
      expect(mockEnhanceText).not.toHaveBeenCalledWith(
        "晚到的選取",
        expect.anything(),
        expect.anything(),
      );

      // 等過原本 250ms 後備會觸發的時間點，確認從未模擬複製
      await vi.advanceTimersByTimeAsync(300);
      expect(mockInvoke).not.toHaveBeenCalledWith("read_selected_text");
    });
  });

  it("[P0] stop_recording 回報短時長時應顯示「錄音時間太短」並跳過轉錄", async () => {
    mockInvoke.mockImplementation(
      createMockInvokeHandler({
        stopRecordingResult: { recordingDurationMs: 150 },
      }),
    );

    const store = useVoiceFlowStore();
    await store.initialize();

    triggerHotkeyEvent("hotkey:pressed");
    await vi.waitFor(() => {
      expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
        deviceName: "",
      });
    });

    triggerHotkeyEvent("hotkey:released");
    await vi.waitFor(() => {
      expect(store.status).toBe("error");
    });

    expect(store.message).toBe("voiceFlow.recordingTooShort");
    expect(mockInvoke).not.toHaveBeenCalledWith(
      "transcribe_audio",
      expect.anything(),
    );
  });

  it("[P0] API Key 缺失時應進入 error 且不執行轉錄", async () => {
    const store = useVoiceFlowStore();
    await store.initialize();

    triggerHotkeyEvent("hotkey:pressed");
    await vi.waitFor(() => {
      expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
        deviceName: "",
      });
    });

    mockSettingsState.apiKey = "";
    triggerHotkeyEvent("hotkey:released");

    await vi.waitFor(() => {
      expect(store.status).toBe("error");
    });

    expect(store.message).toBe("errors.apiKeyMissing");
    expect(mockInvoke).not.toHaveBeenCalledWith(
      "transcribe_audio",
      expect.anything(),
    );
    expect(mockEmit).toHaveBeenCalledWith("voice-flow:state-changed", {
      status: "error",
      message: "errors.apiKeyMissing",
    });
  });

  it.each(["denied", "granted", "unknown", "restricted", "ipcError"])("權限 %s：開始錄音失敗與無聲分支只在 denied 換訊息", async permission => {
    const base = createMockInvokeHandler({ transcribeResult: { rawText: "", transcriptionDurationMs: 280, noSpeechProbability: 1 } });
    for (const branch of ["start", "silent"]) {
      setActivePinia(createPinia());
      mockInvoke.mockImplementation(async (command: string) => {
        if (command === "get_permission_status") {
          if (permission === "ipcError") throw Error("permission IPC failed");
          return { accessibility: "granted", inputMonitoring: "granted", microphone: permission, monitorsReady: true };
        }
        if (branch === "start" && command === "start_recording") throw Error("microphone busy");
        return base(command);
      });
      const store = useVoiceFlowStore(); await store.initialize();
      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => expect(mockInvoke).toHaveBeenCalledWith("start_recording", { deviceName: "" }));
      if (branch === "silent") triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => expect(store.status).toBe("error"));
      expect(mockInvoke).toHaveBeenCalledWith("get_permission_status");
      if (permission === "denied") expect(store.message).toBe(navigator.userAgent.includes("Windows") ? "permissionHealth.windowsMicrophone" : "permissionHealth.microphoneDenied");
      else if (branch === "silent") expect(store.message).toBe("voiceFlow.noSpeechDetected");
      else expect(store.message).not.toContain("permissionHealth");
      store.cleanup(); mockInvoke.mockClear();
    }
  });

  it.each([["toggle", 1], ["hold", 0]] as const)("%s 開始錄音失敗，重設後端按鍵狀態 %i 次", async (mode, times) => {
    const original = mockSettingsState.triggerMode;
    mockSettingsState.triggerMode = mode;
    try {
      const base = createMockInvokeHandler({});
      mockInvoke.mockImplementation(async (command: string) => {
        if (command === "start_recording") throw Error("microphone busy");
        return base(command);
      });
      const store = useVoiceFlowStore(); await store.initialize();
      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => expect(store.status).toBe("error"));
      expect(mockInvoke.mock.calls.filter(([cmd]) => cmd === "reset_hotkey_state")).toHaveLength(times);
      store.cleanup();
    } finally {
      mockSettingsState.triggerMode = original;
    }
  });

  it.each(["start", "silent", "hallucination"])("%s 權限查詢晚回，不可破壞 ESC 後的新錄音", async branch => {
    const pending = createDeferredPromise<unknown>();
    const base = createMockInvokeHandler({ transcribeResult: { rawText: branch === "hallucination" ? "測試文字" : "", transcriptionDurationMs: 280, noSpeechProbability: 1 } });
    let starts = 0;
    mockInvoke.mockImplementation(async (command: string) => {
      if (command === "get_permission_status") return pending.promise;
      if (command === "start_recording" && ++starts === 1 && branch === "start") throw Error("microphone busy");
      if (command === "stop_recording" && branch === "hallucination") return { recordingDurationMs: 2500, peakEnergyLevel: 0, rmsEnergyLevel: 0 };
      return base(command);
    });
    const store = useVoiceFlowStore(); await store.initialize();
    // 新的開始失敗時，HUD 可能仍保留前一輪 transcribing 階段。
    if (branch === "start") store.transitionTo("transcribing", "voiceFlow.transcribing");
    triggerHotkeyEvent("hotkey:pressed");
    if (branch !== "start") {
      await vi.waitFor(() => expect(store.status).toBe("recording"));
      triggerHotkeyEvent("hotkey:released");
    }
    await vi.waitFor(() => expect(mockInvoke).toHaveBeenCalledWith("get_permission_status"));
    triggerHotkeyEvent("escape:pressed"); expect(store.status).toBe("cancelled");
    triggerHotkeyEvent("hotkey:pressed"); await vi.waitFor(() => expect(store.status).toBe("recording"));
    pending.resolvePromise({ microphone: "denied" });
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(store.status).toBe("recording");
    mockInvoke.mockClear(); triggerHotkeyEvent("hotkey:released");
    await vi.waitFor(() => expect(mockInvoke).toHaveBeenCalledWith("stop_recording"));
    store.cleanup();
  });

  it("[P0] 空白轉錄結果時應回報「未偵測到語音」", async () => {
    mockInvoke.mockImplementation(
      createMockInvokeHandler({
        transcribeResult: {
          rawText: "",
          transcriptionDurationMs: 280,
          noSpeechProbability: 1.0,
        },
      }),
    );

    const store = useVoiceFlowStore();
    await store.initialize();

    triggerHotkeyEvent("hotkey:pressed");
    await vi.waitFor(() => {
      expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
        deviceName: "",
      });
    });

    triggerHotkeyEvent("hotkey:released");
    await vi.waitFor(() => {
      expect(store.status).toBe("error");
    });

    expect(store.message).toBe("voiceFlow.noSpeechDetected");
    expect(mockInvoke).not.toHaveBeenCalledWith(
      "paste_text",
      expect.anything(),
    );
  });

  it("[P0] 高 noSpeechProbability 但有文字時應正常貼上（不攔截幻聽）", async () => {
    mockInvoke.mockImplementation(
      createMockInvokeHandler({
        transcribeResult: {
          rawText: "谢谢大家",
          transcriptionDurationMs: 280,
          noSpeechProbability: 0.95,
        },
      }),
    );

    const store = useVoiceFlowStore();
    await store.initialize();

    triggerHotkeyEvent("hotkey:pressed");
    await vi.waitFor(() => {
      expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
        deviceName: "",
      });
    });

    triggerHotkeyEvent("hotkey:released");
    await vi.waitFor(() => {
      expect(mockInvoke).toHaveBeenCalledWith("paste_text", expect.anything());
    });

    expect(store.status).toBe("success");
  });

  it("[P0] 已知幻覺短語有文字時應正常貼上（讓使用者自行判斷）", async () => {
    mockInvoke.mockImplementation(
      createMockInvokeHandler({
        transcribeResult: {
          rawText: "谢谢大家",
          transcriptionDurationMs: 280,
          noSpeechProbability: 0.5,
        },
      }),
    );

    const store = useVoiceFlowStore();
    await store.initialize();

    triggerHotkeyEvent("hotkey:pressed");
    await vi.waitFor(() => {
      expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
        deviceName: "",
      });
    });

    triggerHotkeyEvent("hotkey:released");
    await vi.waitFor(() => {
      expect(mockInvoke).toHaveBeenCalledWith("paste_text", expect.anything());
    });

    expect(store.status).toBe("success");
  });

  // 24 個字錄 2.9 秒，約每秒 8.3 個字：一般人盡量講快做得到的速度。
  // 依據 Cheng & Xu（Interspeech 2009）：四位台灣華語使用者盡量講快，平均每秒 9.3 個音節；另算按鍵前後約 0.3 秒。
  // 「文字相同、語速超過某個門檻就刪一句」這類規則，門檻低於這個語速時，這條要紅。
  it("#103 同一句真的講兩次（盡量講快，24 個字 2.9 秒）時，兩句都貼出去，而且只貼一次", async () => {
    const saidTwice = "今天下午三點要跟客戶開會今天下午三點要跟客戶開會";
    // 不讓 AI 整理參與：這條只驗辨識到的兩句有沒有原樣貼出去。
    mockSettingsState.enhancementThresholdCharCount = saidTwice.length + 1;
    mockInvoke.mockImplementation(
      createMockInvokeHandler({
        transcribeResult: {
          rawText: saidTwice,
          transcriptionDurationMs: 280,
          noSpeechProbability: 0.05,
        },
        stopRecordingResult: {
          recordingDurationMs: 2900,
          peakEnergyLevel: 0.5,
          rmsEnergyLevel: 0.1,
        },
      }),
    );

    const store = useVoiceFlowStore();
    await store.initialize();

    triggerHotkeyEvent("hotkey:pressed");
    await vi.waitFor(() => {
      expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
        deviceName: "",
      });
    });

    triggerHotkeyEvent("hotkey:released");
    await vi.waitFor(() => {
      expect(store.status).toBe("success");
    });

    const pasteRequests = mockInvoke.mock.calls.filter(
      ([command]) => command === "paste_text",
    );
    expect(pasteRequests).toHaveLength(1);
    expect(pasteRequests[0][1]).toEqual(
      expect.objectContaining({ text: saidTwice }),
    );
  });

  it("[P0] 正常語音應正常貼上", async () => {
    mockInvoke.mockImplementation(
      createMockInvokeHandler({
        transcribeResult: {
          rawText: "你好",
          transcriptionDurationMs: 280,
          noSpeechProbability: 0.05,
        },
      }),
    );

    const store = useVoiceFlowStore();
    await store.initialize();

    triggerHotkeyEvent("hotkey:pressed");
    await vi.waitFor(() => {
      expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
        deviceName: "",
      });
    });

    triggerHotkeyEvent("hotkey:released");
    await vi.waitFor(() => {
      expect(mockInvoke).toHaveBeenCalledWith("paste_text", {
        text: "你好",
        restoreClipboard: false,
      });
    });

    expect(store.status).toBe("success");
  });

  it("[P1] 純空白字串應視為空轉錄，觸發「未偵測到語音」", async () => {
    mockInvoke.mockImplementation(
      createMockInvokeHandler({
        transcribeResult: {
          rawText: "   ",
          transcriptionDurationMs: 280,
          noSpeechProbability: 0.8,
        },
      }),
    );

    const store = useVoiceFlowStore();
    await store.initialize();

    triggerHotkeyEvent("hotkey:pressed");
    await vi.waitFor(() => {
      expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
        deviceName: "",
      });
    });

    triggerHotkeyEvent("hotkey:released");
    await vi.waitFor(() => {
      expect(store.status).toBe("error");
    });

    expect(store.message).toBe("voiceFlow.noSpeechDetected");
    expect(mockInvoke).not.toHaveBeenCalledWith(
      "paste_text",
      expect.anything(),
    );
  });

  it("[P0] 轉錄失敗時應回報中文錯誤訊息", async () => {
    mockInvoke.mockImplementation(
      createMockInvokeHandler({
        transcribeError: new Error("Groq API error (500)"),
      }),
    );

    const store = useVoiceFlowStore();
    await store.initialize();

    triggerHotkeyEvent("hotkey:pressed");
    await vi.waitFor(() => {
      expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
        deviceName: "",
      });
    });

    triggerHotkeyEvent("hotkey:released");
    await vi.waitFor(() => {
      expect(store.status).toBe("error");
    });

    expect(store.message).toBe("errors.transcription.serviceUnavailable");
    expect(mockEmit).toHaveBeenCalledWith("voice-flow:state-changed", {
      status: "error",
      message: "errors.transcription.serviceUnavailable",
    });
  });

  it("[P0] 轉錄中再次觸發 HOTKEY_PRESSED 應被忽略（race condition 防護）", async () => {
    const deferredTranscription = createDeferredPromise<{
      rawText: string;
      transcriptionDurationMs: number;
      noSpeechProbability: number;
    }>();
    mockInvoke.mockImplementation(
      createMockInvokeHandler({
        transcribeResult: deferredTranscription.promise,
      }),
    );

    const store = useVoiceFlowStore();
    await store.initialize();

    triggerHotkeyEvent("hotkey:pressed");
    await vi.waitFor(() => {
      expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
        deviceName: "",
      });
    });

    triggerHotkeyEvent("hotkey:released");
    triggerHotkeyEvent("hotkey:pressed");
    await Promise.resolve();

    const startRecordingCallCount = mockInvoke.mock.calls.filter(
      (call) => call[0] === "start_recording",
    ).length;
    expect(startRecordingCallCount).toBe(1);

    deferredTranscription.resolvePromise({
      rawText: "完成轉錄",
      transcriptionDurationMs: 100,
      noSpeechProbability: 0.01,
    });

    await vi.waitFor(() => {
      expect(store.status).toBe("success");
    });
  });

  it("[P1] HOTKEY_TOGGLED 應依 action 分別觸發 start 與 stop", async () => {
    const store = useVoiceFlowStore();
    await store.initialize();

    triggerHotkeyEvent("hotkey:toggled", { mode: "toggle", action: "start" });
    await vi.waitFor(() => {
      expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
        deviceName: "",
      });
    });

    triggerHotkeyEvent("hotkey:toggled", { mode: "toggle", action: "stop" });
    await vi.waitFor(() => {
      expect(mockInvoke).toHaveBeenCalledWith("stop_recording");
    });
  });

  it("[P0] HOTKEY_ERROR 應轉為 error 狀態並顯示中文 HUD 訊息", async () => {
    const store = useVoiceFlowStore();
    await store.initialize();

    triggerHotkeyEvent("hotkey:error", {
      error: "ACCESSIBILITY_DENIED",
      message: "CGEventTap creation failed",
    });

    expect(store.status).toBe("error");
    expect(store.message).toBe("errors.hotkey.default");
    expect(mockEmit).toHaveBeenCalledWith("voice-flow:state-changed", {
      status: "error",
      message: "errors.hotkey.default",
    });
  });

  it("[P0] HOTKEY_ERROR 為 accessibility_permission 時應開啟 main-window 並顯示權限訊息", async () => {
    const store = useVoiceFlowStore();
    await store.initialize();

    triggerHotkeyEvent("hotkey:error", {
      error: HOTKEY_ERROR_CODES.ACCESSIBILITY_PERMISSION,
      message: "CGEventTap creation failed. Grant Accessibility permission.",
    });
    await vi.waitFor(() => {
      expect(mockMainWindowSetFocus).toHaveBeenCalledTimes(1);
    });

    expect(mockWebviewWindowGetByLabel).toHaveBeenCalledWith("main-window");
    expect(mockMainWindowShow).toHaveBeenCalledTimes(1);
    expect(store.status).toBe("error");
    expect(store.message).toBe("errors.hotkey.accessibilityPermission");
  });

  it("[P1] 「到記錄重試」提示只給剛存失敗記錄的那次錯誤；停留期間的權限錯誤照原文案", async () => {
    mockInvoke.mockImplementation(
      createMockInvokeHandler({
        transcribeResult: { rawText: "", transcriptionDurationMs: 280, noSpeechProbability: 0.95 },
      }),
    );
    const store = useVoiceFlowStore();
    await store.initialize();
    triggerHotkeyEvent("hotkey:pressed");
    await vi.waitFor(() => expect(mockInvoke).toHaveBeenCalledWith("start_recording", { deviceName: "" }));
    triggerHotkeyEvent("hotkey:released");
    await vi.waitFor(() => expect(store.status).toBe("error"));
    await vi.waitFor(() => expect(store.isRetryInRecordsHintVisible).toBe(true));

    listenerCallbackMap.get("hotkey:error")?.({
      payload: { error: HOTKEY_ERROR_CODES.ACCESSIBILITY_PERMISSION, message: "accessibility permission revoked" },
    } as never);
    expect(store.status).toBe("error");
    expect(store.canRetry).toBe(true);
    expect(store.isRetryInRecordsHintVisible).toBe(false);
    store.cleanup();
  });

  it("[P1] 失敗記錄沒存進 DB → 不說「到記錄重試」，照具體錯誤文案", async () => {
    mockInvoke.mockImplementation(
      createMockInvokeHandler({
        transcribeResult: { rawText: "", transcriptionDurationMs: 280, noSpeechProbability: 0.95 },
      }),
    );
    mockAddTranscription.mockRejectedValue(new Error("database is locked"));
    const store = useVoiceFlowStore();
    await store.initialize();
    triggerHotkeyEvent("hotkey:pressed");
    await vi.waitFor(() => expect(mockInvoke).toHaveBeenCalledWith("start_recording", { deviceName: "" }));
    triggerHotkeyEvent("hotkey:released");
    await vi.waitFor(() => expect(store.status).toBe("error"));
    await vi.waitFor(() => expect(mockAddTranscription).toHaveBeenCalled());
    await new Promise((r) => setTimeout(r, 0));
    expect(store.isRetryInRecordsHintVisible).toBe(false);
    expect(store.message).toBe("voiceFlow.noSpeechDetected");
    store.cleanup();
  });

  it("[P1] 存檔較慢、期間又來別的錯誤 → 存好後也不把提示掛到後來那個錯誤上", async () => {
    mockInvoke.mockImplementation(
      createMockInvokeHandler({
        transcribeResult: { rawText: "", transcriptionDurationMs: 280, noSpeechProbability: 0.95 },
      }),
    );
    const pendingSaves: Array<() => void> = [];
    mockAddTranscription.mockImplementation(() => new Promise<void>((resolve) => { pendingSaves.push(resolve); }));
    const finishSave = () => pendingSaves.forEach((resolve) => resolve());
    const store = useVoiceFlowStore();
    await store.initialize();
    triggerHotkeyEvent("hotkey:pressed");
    await vi.waitFor(() => expect(mockInvoke).toHaveBeenCalledWith("start_recording", { deviceName: "" }));
    triggerHotkeyEvent("hotkey:released");
    await vi.waitFor(() => expect(store.status).toBe("error"));
    await vi.waitFor(() => expect(mockAddTranscription).toHaveBeenCalled());

    listenerCallbackMap.get("hotkey:error")?.({
      payload: { error: HOTKEY_ERROR_CODES.ACCESSIBILITY_PERMISSION, message: "accessibility permission revoked" },
    } as never);
    await vi.waitFor(() => expect(store.message).toBe("errors.hotkey.accessibilityPermission"));
    finishSave();
    await new Promise((r) => setTimeout(r, 0));
    expect(store.isRetryInRecordsHintVisible).toBe(false);
    store.cleanup();
  });

  it("[P1] success auto-hide 應廣播 idle 事件", async () => {
    vi.useFakeTimers();
    const store = useVoiceFlowStore();

    store.transitionTo("success", "voiceFlow.pasteSuccess");
    mockEmit.mockClear();

    vi.advanceTimersByTime(1000);
    await Promise.resolve();

    expect(store.status).toBe("idle");
    expect(mockEmit).toHaveBeenCalledWith("voice-flow:state-changed", {
      status: "idle",
      message: "",
    });

    vi.useRealTimers();
  });

  it("[P0] cleanup 應清除 timer 並解除所有事件監聽", async () => {
    vi.useFakeTimers();
    const store = useVoiceFlowStore();
    await store.initialize();

    store.transitionTo("success", "voiceFlow.pasteSuccess");
    store.cleanup();
    vi.advanceTimersByTime(1000);

    expect(store.status).toBe("success");
    unlistenFunctionList.forEach((unlisten) => {
      expect(unlisten).toHaveBeenCalledTimes(1);
    });
    vi.useRealTimers();
  });

  // ==========================================================================
  // AI 文字整理 (Story 2.1)
  // ==========================================================================

  describe("AI 文字整理", () => {
    it.each([
      ["auto", "zh-TW", "zh-TW"],
      ["en", "zh-TW", "en"],
    ])(
      "[P1] #83 辨識語言 %s、介面 %s → 整理選項帶有效語言 %s",
      async (transcriptionLocale, uiLocale, expected) => {
        mockSettingsState.selectedTranscriptionLocale = transcriptionLocale;
        mockSettingsState.selectedLocale = uiLocale;
        const longText = "這是一段超過十個字的測試轉錄文字內容";
        mockInvoke.mockImplementation(
          createMockInvokeHandler({
            transcribeResult: {
              rawText: longText,
              transcriptionDurationMs: 400,
              noSpeechProbability: 0.01,
            },
          }),
        );

        const store = useVoiceFlowStore();
        await store.initialize();

        triggerHotkeyEvent("hotkey:pressed");
        await vi.waitFor(() => {
          expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
            deviceName: "",
          });
        });
        triggerHotkeyEvent("hotkey:released");
        await vi.waitFor(() => {
          expect(mockEnhanceText).toHaveBeenCalledTimes(1);
        });

        expect(mockEnhanceText).toHaveBeenCalledWith(
          longText,
          expect.any(Function),
          expect.objectContaining({
            transcriptLocale: expected,
            promptLocale: "ja",
            isRevisedBuiltinPrompt: true,
          }),
        );
      },
    );

    it("[P0] >= 10 字應走 AI 整理流程：recording → transcribing → enhancing → success", async () => {
      const longText = "這是一段超過十個字的測試轉錄文字內容";
      mockInvoke.mockImplementation(
        createMockInvokeHandler({
          transcribeResult: {
            rawText: longText,
            transcriptionDurationMs: 400,
            noSpeechProbability: 0.01,
          },
        }),
      );
      mockEnhanceText.mockResolvedValueOnce({
        text: "這是一段超過十個字的測試轉錄文字內容。",
        usage: null,
      });

      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });

      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("paste_text", {
          text: "這是一段超過十個字的測試轉錄文字內容。",
          restoreClipboard: false,
        });
      });

      expect(mockEnhanceText).toHaveBeenCalledWith(
        longText,
        expect.any(Function),
        expect.objectContaining({
          systemPrompt: "自訂 prompt 內容",
        }),
      );
      expect(store.status).toBe("success");
      expect(store.message).toBe("voiceFlow.pasteSuccess");
      // HUD「已貼上・N 字」取實際貼上的整理後文字（多一個句號），不是原文長度
      expect(store.pastedCharacterCount).toBe("這是一段超過十個字的測試轉錄文字內容。".length);
      expect(store.pastedCharacterCount).not.toBe(longText.length);

      expect(mockEmit).toHaveBeenCalledWith("voice-flow:state-changed", {
        status: "enhancing",
        message: "voiceFlow.enhancing",
      });
      expect(mockEmit).toHaveBeenCalledWith("voice-flow:state-changed", {
        status: "success",
        message: "voiceFlow.pasteSuccess",
      });
    });

    it("[P0] < 10 字應跳過 AI 整理，直接貼上原始文字", async () => {
      mockInvoke.mockImplementation(
        createMockInvokeHandler({
          transcribeResult: {
            rawText: "短文字",
            transcriptionDurationMs: 200,
            noSpeechProbability: 0.01,
          },
        }),
      );

      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });

      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("paste_text", {
          text: "短文字",
          restoreClipboard: false,
        });
      });

      expect(mockEnhanceText).not.toHaveBeenCalled();
      expect(store.status).toBe("success");
      expect(store.message).toBe("voiceFlow.pasteSuccess");

      const enhancingCalls = mockEmit.mock.calls.filter(
        (call: unknown[]) =>
          call[0] === "voice-flow:state-changed" &&
          (call[1] as { status: string }).status === "enhancing",
      );
      expect(enhancingCalls).toHaveLength(0);
    });

    it("[P0] AI 整理 timeout 應 fallback 貼原始文字並顯示「已貼上（未整理）」", async () => {
      const longText = "這是一段超過十個字的測試轉錄文字內容";
      mockInvoke.mockImplementation(
        createMockInvokeHandler({
          transcribeResult: {
            rawText: longText,
            transcriptionDurationMs: 400,
            noSpeechProbability: 0.01,
          },
        }),
      );
      mockEnhanceText.mockRejectedValueOnce(
        Object.assign(new Error("Enhancement timeout"), { code: "ENHANCEMENT_TIMEOUT" }),
      );

      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });

      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("paste_text", {
          text: longText,
          restoreClipboard: false,
        });
      });

      expect(store.status).toBe("success");
      expect(store.message).toBe("voiceFlow.pasteSuccessUnenhanced");
      expect(store.pasteUnenhancedReason).toBe("voiceFlow.hud.unenhanced.timeout");
    });

    it("[P0] AI 整理 API 錯誤應 fallback 貼原始文字並顯示「已貼上（未整理）」", async () => {
      const longText = "這是一段超過十個字的測試轉錄文字內容";
      mockInvoke.mockImplementation(
        createMockInvokeHandler({
          transcribeResult: {
            rawText: longText,
            transcriptionDurationMs: 400,
            noSpeechProbability: 0.01,
          },
        }),
      );
      mockEnhanceText.mockRejectedValueOnce(new Error("AI 整理失敗：500"));

      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });

      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("paste_text", {
          text: longText,
          restoreClipboard: false,
        });
      });

      expect(store.status).toBe("success");
      expect(store.message).toBe("voiceFlow.pasteSuccessUnenhanced");
      expect(mockEmit).toHaveBeenCalledWith("voice-flow:state-changed", {
        status: "success",
        message: "voiceFlow.pasteSuccessUnenhanced",
      });
    });

    it("[P0] 恰好 10 字應走 AI 整理流程", async () => {
      const exactTenChars = "一二三四五六七八九十";
      mockInvoke.mockImplementation(
        createMockInvokeHandler({
          transcribeResult: {
            rawText: exactTenChars,
            transcriptionDurationMs: 300,
            noSpeechProbability: 0.01,
          },
        }),
      );
      mockEnhanceText.mockResolvedValueOnce({
        text: "一二三四五六七八九十。",
        usage: null,
      });

      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });

      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("paste_text", {
          text: "一二三四五六七八九十。",
          restoreClipboard: false,
        });
      });

      expect(mockEnhanceText).toHaveBeenCalledTimes(1);
    });

    it("[P0] 9 字應跳過 AI 整理", async () => {
      const nineChars = "一二三四五六七八九";
      mockInvoke.mockImplementation(
        createMockInvokeHandler({
          transcribeResult: {
            rawText: nineChars,
            transcriptionDurationMs: 300,
            noSpeechProbability: 0.01,
          },
        }),
      );

      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });

      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("paste_text", {
          text: nineChars,
          restoreClipboard: false,
        });
      });

      expect(mockEnhanceText).not.toHaveBeenCalled();
    });

    it("[P0] 門檻停用時，短文字仍走 AI 整理", async () => {
      mockSettingsState.isEnhancementThresholdEnabled = false;
      const shortText = "這是短文字測試";
      mockInvoke.mockImplementation(
        createMockInvokeHandler({
          transcribeResult: {
            rawText: shortText,
            transcriptionDurationMs: 200,
            noSpeechProbability: 0.01,
          },
        }),
      );
      mockEnhanceText.mockResolvedValueOnce({
        text: "這是 AI 整理過的短文字",
        usage: null,
      });

      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });

      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("paste_text", {
          text: "這是 AI 整理過的短文字",
          restoreClipboard: false,
        });
      });

      expect(mockEnhanceText).toHaveBeenCalledTimes(1);
    });

    // ========================================================================
    // Story 2.2: Prompt 自訂與上下文注入
    // ========================================================================

    it("[P0] AI 整理應傳遞 systemPrompt 參數", async () => {
      const longText = "這是一段超過十個字的測試轉錄文字內容";
      mockInvoke.mockImplementation(
        createMockInvokeHandler({
          transcribeResult: {
            rawText: longText,
            transcriptionDurationMs: 400,
            noSpeechProbability: 0.01,
          },
        }),
      );
      mockEnhanceText.mockResolvedValueOnce({
        text: "整理後文字",
        usage: null,
      });

      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });

      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => {
        expect(mockEnhanceText).toHaveBeenCalledTimes(1);
      });

      expect(mockEnhanceText).toHaveBeenCalledWith(
        longText,
        expect.any(Function),
        expect.objectContaining({
          systemPrompt: "自訂 prompt 內容",
        }),
      );
    });

    it("[P0] AI 整理應注入詞彙清單", async () => {
      const longText = "這是一段超過十個字的測試轉錄文字內容";
      mockInvoke.mockImplementation(
        createMockInvokeHandler({
          transcribeResult: {
            rawText: longText,
            transcriptionDurationMs: 400,
            noSpeechProbability: 0.01,
          },
        }),
      );
      mockEnhanceText.mockResolvedValueOnce({
        text: "整理後文字",
        usage: null,
      });

      mockVocabularyState.termList = [
        {
          id: "1",
          term: "TypeScript",
          weight: 1,
          source: "manual",
          createdAt: "2026-01-01",
        },
        {
          id: "2",
          term: "Vue.js",
          weight: 1,
          source: "manual",
          createdAt: "2026-01-01",
        },
      ];
      mockVocabularyState.getWhisperTermList.mockResolvedValue([
        "TypeScript",
        "Vue.js",
      ]);
      mockVocabularyState.getAiTermList.mockResolvedValue([
        "TypeScript",
        "Vue.js",
      ]);

      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });

      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => {
        expect(mockEnhanceText).toHaveBeenCalledTimes(1);
      });

      expect(mockEnhanceText).toHaveBeenCalledWith(
        longText,
        expect.any(Function),
        expect.objectContaining({
          vocabularyTermList: ["TypeScript", "Vue.js"],
        }),
      );
    });

    it("[P0] 空詞彙清單不應傳遞 vocabularyTermList (Story 2.2)", async () => {
      const longText = "這是一段超過十個字的測試轉錄文字內容";
      mockInvoke.mockImplementation(
        createMockInvokeHandler({
          transcribeResult: {
            rawText: longText,
            transcriptionDurationMs: 400,
            noSpeechProbability: 0.01,
          },
        }),
      );
      mockEnhanceText.mockResolvedValueOnce({
        text: "整理後文字",
        usage: null,
      });

      mockVocabularyState.termList = [];

      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });

      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => {
        expect(mockEnhanceText).toHaveBeenCalledTimes(1);
      });

      expect(mockEnhanceText).toHaveBeenCalledWith(
        longText,
        expect.any(Function),
        expect.objectContaining({
          vocabularyTermList: undefined,
        }),
      );
    });
  });

  // ==========================================================================
  // 詞彙注入 Whisper (Story 3.2)
  // ==========================================================================

  async function recordOnce(store: ReturnType<typeof useVoiceFlowStore>, pasteCount: number) {
    triggerHotkeyEvent("hotkey:pressed");
    await vi.waitFor(() => expect(store.status).toBe("recording"));
    triggerHotkeyEvent("hotkey:released");
    await vi.waitFor(() =>
      expect(mockInvoke.mock.calls.filter(([cmd]) => cmd === "paste_text")).toHaveLength(pasteCount),
    );
    await vi.waitFor(() => expect(store.status).toBe("success"));
  }

  describe("畫面情境（v0.22）", () => {
    const RAW = "這是一段超過十個字的測試轉錄文字內容";
    const SCREEN = "SCREEN-MARK RabbitMQ Kafka";

    function screenInvoke(options: {
      screen?: Promise<string | null> | string | null;
      selection?: { kind: string; text: string | null };
    }) {
      const base = createMockInvokeHandler({
        transcribeResult: { rawText: RAW, transcriptionDurationMs: 400, noSpeechProbability: 0.01 },
      });
      return async (cmd: string, args?: unknown) => {
        if (cmd === "read_window_context") return await (options.screen ?? null);
        if (cmd === "read_selection_state") return options.selection ?? { kind: "noSelection", text: null };
        return base(cmd, args);
      };
    }

    function screenContextsSent(): unknown[] {
      return mockEnhanceText.mock.calls.map((call) => (call[2] as { screenContext?: string })?.screenContext);
    }

    beforeEach(() => {
      mockSettingsState.isScreenContextEnabled = true;
      mockSettingsState.promptMode = "minimal";
    });

    afterEach(() => {
      mockSettingsState.isScreenContextEnabled = false;
      mockSettingsState.promptMode = "minimal";
    });

    // HUD 會把 console 全部轉存到日誌檔（main.ts 的 installConsoleForwarding）：
    // 這組測試裝上正式轉送器，原始 console 先換成靜音，全部跑完再還原
    const CONSOLE_LEVELS = ["log", "info", "warn", "error", "debug"] as const;
    const originalConsole = CONSOLE_LEVELS.map((level) => console[level]);
    beforeAll(async () => {
      CONSOLE_LEVELS.forEach((level) => {
        console[level] = () => {};
      });
      const { installConsoleForwarding } =
        await vi.importActual<typeof import("../../src/lib/logger")>("../../src/lib/logger");
      installConsoleForwarding();
    });
    afterAll(() => {
      CONSOLE_LEVELS.forEach((level, index) => {
        console[level] = originalConsole[index]!;
      });
    });

    it("開關開、精簡模式：帶入讀到的畫面文字；長度異常重試用同一份", async () => {
      mockInvoke.mockImplementation(screenInvoke({ screen: SCREEN }));
      mockEnhanceText
        .mockResolvedValueOnce({ text: RAW.repeat(4), usage: null })
        .mockResolvedValueOnce({ text: "整理後", usage: null });
      const store = useVoiceFlowStore();
      await store.initialize();
      await recordOnce(store, 1);
      expect(screenContextsSent()).toEqual([SCREEN, SCREEN]);
      store.cleanup();
    });

    it("開關關：不讀也不帶", async () => {
      mockSettingsState.isScreenContextEnabled = false;
      mockInvoke.mockImplementation(screenInvoke({ screen: SCREEN }));
      const store = useVoiceFlowStore();
      await store.initialize();
      await recordOnce(store, 1);
      expect(mockInvoke.mock.calls.some(([cmd]) => cmd === "read_window_context")).toBe(false);
      expect(screenContextsSent()).toEqual([undefined]);
      store.cleanup();
    });

    it("自訂指示：開關開也不帶", async () => {
      mockSettingsState.promptMode = "custom";
      mockInvoke.mockImplementation(screenInvoke({ screen: SCREEN }));
      const store = useVoiceFlowStore();
      await store.initialize();
      await recordOnce(store, 1);
      expect(screenContextsSent()).toEqual([undefined]);
      store.cleanup();
    });

    it("編輯模式：開關開也不帶", async () => {
      mockInvoke.mockImplementation(
        screenInvoke({ screen: SCREEN, selection: { kind: "selection", text: "被選取的一段文字" } }),
      );
      mockEnhanceText.mockResolvedValue({ text: "改寫後", usage: null });
      const store = useVoiceFlowStore();
      await store.initialize();
      await recordOnce(store, 1);
      expect(mockEnhanceText).toHaveBeenCalled();
      expect(screenContextsSent().every((v) => v === undefined)).toBe(true);
      store.cleanup();
    });

    it("整理開始後才回來的結果不使用，也不留給下一輪", async () => {
      let resolveScreen: (value: string) => void = () => {};
      const late = new Promise<string>((resolve) => {
        resolveScreen = resolve;
      });
      mockInvoke.mockImplementation(screenInvoke({ screen: late }));
      const store = useVoiceFlowStore();
      await store.initialize();
      await recordOnce(store, 1);
      resolveScreen(SCREEN);
      await late;
      mockInvoke.mockImplementation(screenInvoke({ screen: null }));
      await recordOnce(store, 2);
      expect(screenContextsSent()).toEqual([undefined, undefined]);
      store.cleanup();
    });

    it("上一輪的讀取在下一輪錄音中才回來：不用在下一輪", async () => {
      let resolveFirst: (value: string) => void = () => {};
      const first = new Promise<string>((resolve) => {
        resolveFirst = resolve;
      });
      mockInvoke.mockImplementation(screenInvoke({ screen: first }));
      const store = useVoiceFlowStore();
      await store.initialize();
      await recordOnce(store, 1);
      mockInvoke.mockImplementation(screenInvoke({ screen: new Promise<string | null>(() => {}) }));
      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => expect(store.status).toBe("recording"));
      resolveFirst("OLD-SCREEN-MARK");
      await first;
      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() =>
        expect(mockInvoke.mock.calls.filter(([cmd]) => cmd === "paste_text")).toHaveLength(2),
      );
      expect(screenContextsSent()).toEqual([undefined, undefined]);
      store.cleanup();
    });

    it("讀取結果在整理開始後（等詞庫期間）才回來：不使用", async () => {
      let resolveScreen: (value: string) => void = () => {};
      const late = new Promise<string>((resolve) => {
        resolveScreen = resolve;
      });
      mockInvoke.mockImplementation(screenInvoke({ screen: late }));
      mockVocabularyState.getAiTermList.mockImplementation(async () => {
        resolveScreen(SCREEN);
        await late;
        await Promise.resolve();
        return [];
      });
      const store = useVoiceFlowStore();
      await store.initialize();
      await recordOnce(store, 1);
      expect(mockVocabularyState.getAiTermList).toHaveBeenCalled();
      expect(screenContextsSent()).toEqual([undefined]);
      store.cleanup();
    });

    it("ESC 後立刻錄下一輪、上一輪轉錄才回來：上一輪拿不到新一輪的畫面文字", async () => {
      const firstTranscription = createDeferredPromise<unknown>();
      let transcribeCount = 0;
      let screen: string | null = "OLD-SCREEN-MARK";
      const base = screenInvoke({});
      mockInvoke.mockImplementation(async (cmd: string, args?: unknown) => {
        if (cmd === "read_window_context") return screen;
        if (cmd === "transcribe_audio" && transcribeCount++ === 0) return firstTranscription.promise;
        return base(cmd, args);
      });
      const store = useVoiceFlowStore();
      await store.initialize();
      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => expect(store.status).toBe("recording"));
      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => expect(transcribeCount).toBe(1));
      triggerHotkeyEvent("escape:pressed");
      screen = "NEW-SCREEN-MARK";
      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => expect(store.status).toBe("recording"));
      await vi.waitFor(() =>
        expect(mockInvoke.mock.calls.filter(([cmd]) => cmd === "read_window_context")).toHaveLength(2),
      );
      firstTranscription.resolvePromise({ rawText: RAW, transcriptionDurationMs: 400, noSpeechProbability: 0.01 });
      await new Promise((resolve) => setTimeout(resolve, 20));
      expect(screenContextsSent()).not.toContain("NEW-SCREEN-MARK");
      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => expect(screenContextsSent()).toContain("NEW-SCREEN-MARK"));
      store.cleanup();
    });

    it("等詞庫期間按 ESC 並開始下一輪：上一輪不送出整理", async () => {
      const vocab = createDeferredPromise<string[]>();
      mockVocabularyState.getAiTermList.mockReturnValueOnce(vocab.promise);
      mockInvoke.mockImplementation(screenInvoke({ screen: SCREEN }));
      const store = useVoiceFlowStore();
      await store.initialize();
      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => expect(store.status).toBe("recording"));
      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => expect(mockVocabularyState.getAiTermList).toHaveBeenCalledTimes(1));
      triggerHotkeyEvent("escape:pressed");
      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => expect(store.status).toBe("recording"));
      vocab.resolvePromise([]);
      await new Promise((resolve) => setTimeout(resolve, 20));
      expect(mockEnhanceText).not.toHaveBeenCalled();
      store.cleanup();
    });

    it("ESC 後開始下一輪、上一輪轉錄才失敗：不打斷下一輪", async () => {
      const firstTranscription = createDeferredPromise<unknown>();
      let transcribeCount = 0;
      const base = screenInvoke({ screen: SCREEN });
      mockInvoke.mockImplementation(async (cmd: string, args?: unknown) => {
        if (cmd === "transcribe_audio" && transcribeCount++ === 0) return firstTranscription.promise;
        return base(cmd, args);
      });
      const store = useVoiceFlowStore();
      await store.initialize();
      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => expect(store.status).toBe("recording"));
      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => expect(transcribeCount).toBe(1));
      triggerHotkeyEvent("escape:pressed");
      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => expect(store.status).toBe("recording"));
      firstTranscription.rejectPromise(new Error("network"));
      await new Promise((resolve) => setTimeout(resolve, 20));
      expect(store.status).toBe("recording");
      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => expect(store.status).toBe("success"));
      expect(screenContextsSent()).toEqual([SCREEN]);
      store.cleanup();
    });

    it("首次請求沒趕上、讀取在首次請求期間才回來：同輪重試也不帶，整輪只讀一次", async () => {
      const screen = createDeferredPromise<string | null>();
      mockInvoke.mockImplementation(screenInvoke({ screen: screen.promise }));
      mockEnhanceText
        .mockImplementationOnce(async () => {
          screen.resolvePromise(SCREEN);
          await screen.promise;
          await Promise.resolve();
          return { text: RAW.repeat(4), usage: null };
        })
        .mockResolvedValueOnce({ text: "整理後", usage: null });
      const store = useVoiceFlowStore();
      await store.initialize();
      await recordOnce(store, 1);
      expect(screenContextsSent()).toEqual([undefined, undefined]);
      expect(mockInvoke.mock.calls.filter(([cmd]) => cmd === "read_window_context")).toHaveLength(1);
      store.cleanup();
    });

    it("首次整理請求期間關掉開關：長度異常重試不再帶畫面文字", async () => {
      mockInvoke.mockImplementation(screenInvoke({ screen: SCREEN }));
      mockEnhanceText
        .mockImplementationOnce(async () => {
          mockSettingsState.isScreenContextEnabled = false;
          return { text: RAW.repeat(4), usage: null };
        })
        .mockResolvedValueOnce({ text: "整理後", usage: null });
      const store = useVoiceFlowStore();
      await store.initialize();
      await recordOnce(store, 1);
      expect(screenContextsSent()).toEqual([SCREEN, undefined]);
      // 傳給整理函式的「組請求前再查一次」反映開關當下狀態
      const canSend = (mockEnhanceText.mock.calls[0][2] as { canSendScreenContext?: () => boolean }).canSendScreenContext;
      expect(canSend?.()).toBe(false);
      mockSettingsState.isScreenContextEnabled = true;
      expect(canSend?.()).toBe(true);
      store.cleanup();
    });

    it("等詞庫期間收到關閉事件：第一次請求就不帶", async () => {
      mockInvoke.mockImplementation(screenInvoke({ screen: SCREEN }));
      mockVocabularyState.getAiTermList.mockImplementationOnce(async () => {
        mockSettingsState.isScreenContextEnabled = false;
        return [];
      });
      const store = useVoiceFlowStore();
      await store.initialize();
      await recordOnce(store, 1);
      expect(screenContextsSent()).toEqual([undefined]);
      store.cleanup();
    });

    it("上一輪的剪貼簿後備晚回：不得清掉新一輪的後備，新一輪照常進編輯模式", async () => {
      const firstRead = createDeferredPromise<string | null>();
      const secondTranscription = createDeferredPromise<unknown>();
      let readCount = 0;
      let transcribeCount = 0;
      const base = screenInvoke({ screen: SCREEN, selection: { kind: "unavailable", text: null } });
      mockInvoke.mockImplementation(async (cmd: string, args?: unknown) => {
        if (cmd === "read_selected_text") return readCount++ === 0 ? firstRead.promise : "新一輪選取的文字";
        if (cmd === "transcribe_audio" && transcribeCount++ === 1) return secondTranscription.promise;
        return base(cmd, args);
      });
      mockEnhanceText.mockResolvedValue({ text: "改寫後", usage: null });
      const store = useVoiceFlowStore();
      await store.initialize();
      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => expect(store.status).toBe("recording"));
      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => expect(readCount).toBe(1));
      triggerHotkeyEvent("escape:pressed");
      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => expect(store.status).toBe("recording"));
      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => expect(transcribeCount).toBe(2));
      firstRead.resolvePromise(null);
      await new Promise((resolve) => setTimeout(resolve, 20));
      secondTranscription.resolvePromise({ rawText: RAW, transcriptionDurationMs: 400, noSpeechProbability: 0.01 });
      await vi.waitFor(() => expect(store.status).toBe("success"));
      expect(mockEnhanceText).toHaveBeenCalled();
      // 新一輪保有自己的後備：帶選取文字進編輯模式（不是一般整理）
      expect(JSON.stringify(mockEnhanceText.mock.calls)).toContain("新一輪選取的文字");
      expect(screenContextsSent()).not.toContain(SCREEN);
      store.cleanup();
    });

    it("錄音中關掉開關：已讀到的也不帶", async () => {
      mockInvoke.mockImplementation(screenInvoke({ screen: SCREEN }));
      const store = useVoiceFlowStore();
      await store.initialize();
      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => expect(store.status).toBe("recording"));
      await vi.waitFor(() =>
        expect(mockInvoke.mock.calls.some(([cmd]) => cmd === "read_window_context")).toBe(true),
      );
      mockSettingsState.isScreenContextEnabled = false;
      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() =>
        expect(mockInvoke.mock.calls.filter(([cmd]) => cmd === "paste_text")).toHaveLength(1),
      );
      expect(screenContextsSent()).toEqual([undefined]);
      store.cleanup();
    });

    it.each([
      ...screenContextFixture.cases.map((c) => ({ ...c, mode: "minimal" as const })),
      ...screenContextActiveFixture.cases.map((c) => ({ ...c, mode: "active" as const })),
    ])(
      "$mode $id：從錄音入口走正式整理函式，送出的 HTTP messages 逐字等於凍結檔，畫面原文不進日誌與歷史（AC 2、AC 7）",
      async (testCase) => {
        const { getPromptForModeAndLocale } =
          await vi.importActual<typeof import("../../src/i18n/prompts")>("../../src/i18n/prompts");
        const actualEnhancer =
          await vi.importActual<typeof import("../../src/lib/enhancer")>("../../src/lib/enhancer");
        const { DEFAULT_LLM_MODEL_ID } =
          await vi.importActual<typeof import("../../src/lib/modelRegistry")>("../../src/lib/modelRegistry");
        const locale = testCase.promptLocale as import("../../src/i18n/prompts").PromptLocale;
        mockSettingsState.aiPromptLocale = locale;
        mockSettingsState.promptMode = testCase.mode;
        mockSettingsState.aiPrompt = getPromptForModeAndLocale(testCase.mode, locale);
        mockSettingsState.selectedLocale = locale;
        // 凍結時用的是指定語言的指示：辨識語言要對應設定（auto 會選另一份）
        mockSettingsState.selectedTranscriptionLocale = locale;
        const base = createMockInvokeHandler({
          transcribeResult: { rawText: testCase.transcript, transcriptionDurationMs: 400, noSpeechProbability: 0.01 },
        });
        mockInvoke.mockImplementation(async (cmd: string, args?: unknown) => {
          if (cmd === "read_window_context") return testCase.screenContext;
          if (cmd === "read_selection_state") return { kind: "noSelection", text: null };
          return base(cmd, args);
        });
        const previousModelId = mockSettingsState.selectedLlmModelId;
        mockSettingsState.selectedLlmModelId = DEFAULT_LLM_MODEL_ID;
        mockHttpFetch.mockReset().mockResolvedValue({
          ok: true,
          status: 200,
          json: async () => ({ choices: [{ message: { content: testCase.transcript } }], usage: null }),
        });
        mockEnhanceText.mockImplementation(actualEnhancer.enhanceText);
        Object.values(mockPluginLog).forEach((fn) => fn.mockClear());
        // 轉送器確實有在工作（否則下面的斷言看不到任何東西）
        console.info("FORWARDING-CANARY");
        expect(mockPluginLog.info).toHaveBeenCalledWith("FORWARDING-CANARY");
        mockPluginLog.info.mockClear();
        try {
          const store = useVoiceFlowStore();
          await store.initialize();
          await recordOnce(store, 1);
          expect(mockHttpFetch).toHaveBeenCalledTimes(1);
          const body = JSON.parse(mockHttpFetch.mock.calls[0][1].body as string);
          expect(body.messages).toEqual(testCase.messages);
          const leaked = [
            ...Object.values(mockPluginLog).flatMap((fn) => fn.mock.calls),
            ...vi.mocked(logInfoLine).mock.calls,
            ...vi.mocked(logErrorLine).mock.calls,
          ]
            .flat()
            .map(String)
            .join("\n")
            .concat(JSON.stringify(mockAddTranscription.mock.calls));
          const firstLine = testCase.screenContext.split("\n").find((line) => line.trim().length >= 8)!;
          expect(leaked).not.toContain(firstLine);
          expect(leaked).not.toContain(JSON.stringify(firstLine).slice(1, -1));
          store.cleanup();
        } finally {
          mockSettingsState.selectedLlmModelId = previousModelId;
        }
      },
    );

    it("畫面文字不進日誌與歷史", async () => {
      mockInvoke.mockImplementation(screenInvoke({ screen: SCREEN }));
      mockEnhanceText.mockResolvedValue({ text: "整理後的文字內容", usage: null });
      const store = useVoiceFlowStore();
      await store.initialize();
      await recordOnce(store, 1);
      expect(screenContextsSent()).toEqual([SCREEN]);
      const logged = JSON.stringify([
        vi.mocked(logInfoLine).mock.calls,
        vi.mocked(logErrorLine).mock.calls,
      ]);
      expect(logged).not.toContain("SCREEN-MARK");
      expect(JSON.stringify(mockAddTranscription.mock.calls)).not.toContain("SCREEN-MARK");
      store.cleanup();
    });
  });

  describe("未整理原因（#94）", () => {
    const RAW = "這是一段超過十個字的測試轉錄文字內容";
    const USAGE = {
      promptTokens: 100, completionTokens: 0, totalTokens: 100,
      promptTimeMs: 200, completionTimeMs: 0, totalTimeMs: 200,
    };

    async function setupStore() {
      mockInvoke.mockImplementation(createMockInvokeHandler({
        transcribeResult: { rawText: RAW, transcriptionDurationMs: 400, noSpeechProbability: 0.01 },
      }));
      const store = useVoiceFlowStore();
      await store.initialize();
      return store;
    }

    it("Groq 429 → 原因＝AI 額度用完", async () => {
      const { EnhancerApiError } = await import("../../src/lib/enhancer");
      mockEnhanceText.mockRejectedValueOnce(new EnhancerApiError(429, "x", "", { retryAfterSecs: 864 } as never));
      const store = await setupStore();
      await recordOnce(store, 1);
      expect(store.pasteUnenhancedReason).toBe("voiceFlow.hud.unenhanced.quotaExhausted");
      store.cleanup();
    });

    it("429 → 原因＝請求過多", async () => {
      const { EnhancerApiError } = await import("../../src/lib/enhancer");
      mockEnhanceText.mockRejectedValueOnce(new EnhancerApiError(429, "Too Many Requests", ""));
      const store = await setupStore();
      await recordOnce(store, 1);
      expect(store.pasteUnenhancedReason).toBe("voiceFlow.hud.unenhanced.rateLimited");
      store.cleanup();
    });

    it("其他錯誤 → 原因＝未整理", async () => {
      mockEnhanceText.mockRejectedValueOnce(new Error("AI 整理失敗：500"));
      const store = await setupStore();
      await recordOnce(store, 1);
      expect(store.pasteUnenhancedReason).toBe("voiceFlow.hud.unenhanced.failed");
      store.cleanup();
    });

    it("讀金鑰失敗 → 原文已貼上、原因＝金鑰讀取失敗譯文", async () => {
      const { ApiKeyReadError } = await import("../../src/lib/apiKeyError");
      mockEnhanceText.mockRejectedValueOnce(new ApiKeyReadError("KEYCHAIN_READ_ERROR"));
      const store = await setupStore();
      await recordOnce(store, 1);
      expect(mockInvoke).toHaveBeenCalledWith("paste_text", { text: RAW, restoreClipboard: false });
      expect(store.pasteUnenhancedReason).toBe("voiceFlow.hud.unenhanced.keychain");
      store.cleanup();
    });

    it("空回應 → 不記成已整理、processedText=null、仍記用量、原因＝空回應", async () => {
      mockEnhanceText.mockResolvedValueOnce({ text: RAW, usage: USAGE, isRawFallback: true });
      const store = await setupStore();
      await recordOnce(store, 1);
      expect(mockInvoke).toHaveBeenCalledWith("paste_text", { text: RAW, restoreClipboard: false });
      await vi.waitFor(() => expect(mockAddApiUsage).toHaveBeenCalledTimes(2));
      expect(mockAddTranscription.mock.calls[0][0]).toMatchObject({ wasEnhanced: false, processedText: null });
      expect(mockAddApiUsage.mock.calls.map((c) => c[0].apiType)).toEqual(["whisper", "chat"]);
      expect(store.pasteUnenhancedReason).toBe("voiceFlow.hud.unenhanced.emptyResponse");
      store.cleanup();
    });

    it("第一次長度異常、重試回空 → 同空回應", async () => {
      mockEnhanceText
        .mockResolvedValueOnce({ text: RAW.repeat(4), usage: null })
        .mockResolvedValueOnce({ text: RAW, usage: USAGE, isRawFallback: true });
      const store = await setupStore();
      await recordOnce(store, 1);
      expect(mockEnhanceText).toHaveBeenCalledTimes(2);
      expect(mockInvoke).toHaveBeenCalledWith("paste_text", { text: RAW, restoreClipboard: false });
      await vi.waitFor(() => expect(mockAddApiUsage).toHaveBeenCalledTimes(2));
      expect(mockAddApiUsage.mock.calls.map((c) => c[0].apiType)).toEqual(["whisper", "chat"]);
      expect(mockAddApiUsage.mock.calls[1][0]).toMatchObject({ totalTokens: 100 });
      expect(mockAddTranscription.mock.calls[0][0]).toMatchObject({ wasEnhanced: false, processedText: null });
      expect(store.pasteUnenhancedReason).toBe("voiceFlow.hud.unenhanced.emptyResponse");
      store.cleanup();
    });

    it("守衛擋下 → 原因＝改動過大；下一次正常貼上不殘留原因", async () => {
      const exploded = { text: RAW.repeat(4), usage: null };
      mockEnhanceText
        .mockResolvedValueOnce(exploded).mockResolvedValueOnce(exploded)
        .mockResolvedValueOnce(exploded).mockResolvedValueOnce(exploded)
        .mockResolvedValueOnce({ text: `${RAW}。`, usage: null });
      const store = await setupStore();
      await recordOnce(store, 1);
      expect(mockAddTranscription.mock.calls[0][0]).toMatchObject({ wasEnhanced: false, processedText: RAW });
      expect(store.pasteUnenhancedReason).toBe("voiceFlow.hud.unenhanced.rejected");

      await recordOnce(store, 2);
      expect(mockInvoke.mock.calls.filter(([cmd]) => cmd === "paste_text").at(-1)?.[1]).toEqual({ text: `${RAW}。`, restoreClipboard: false });
      expect(store.pasteUnenhancedReason).toBeNull();
      store.cleanup();
    });

    describe("重送", () => {
      async function setupRetry() {
        mockInvoke.mockImplementation(createMockInvokeHandler({
          transcribeResult: { rawText: "", transcriptionDurationMs: 280, noSpeechProbability: 0.95 },
        }));
        const store = useVoiceFlowStore();
        await store.initialize();
        triggerHotkeyEvent("hotkey:pressed");
        await vi.waitFor(() => expect(store.status).toBe("recording"));
        triggerHotkeyEvent("hotkey:released");
        await vi.waitFor(() => expect(store.status).toBe("error"));
        mockInvoke.mockImplementation(createMockInvokeHandler({
          retranscribeResult: { rawText: RAW, transcriptionDurationMs: 350, noSpeechProbability: 0.02 },
        }));
        return store;
      }

      it("空回應 → DB 更新 wasEnhanced=false、processedText=null，並記用量", async () => {
        mockEnhanceText.mockResolvedValueOnce({ text: RAW, usage: USAGE, isRawFallback: true });
        const store = await setupRetry();
        const usageBefore = mockAddApiUsage.mock.calls.length;
        await store.handleRetryTranscription();
        await vi.waitFor(() => expect(mockUpdateTranscriptionOnRetrySuccess).toHaveBeenCalled());
        expect(mockInvoke).toHaveBeenCalledWith("paste_text", { text: RAW, restoreClipboard: false });
        expect(mockUpdateTranscriptionOnRetrySuccess.mock.calls[0][0]).toMatchObject({
          wasEnhanced: false, processedText: null,
        });
        await vi.waitFor(() => expect(mockAddApiUsage.mock.calls.length - usageBefore).toBe(2));
        expect(mockAddApiUsage.mock.calls.slice(usageBefore).map((c) => c[0].apiType).sort()).toEqual(["chat", "whisper"]);
        expect(store.pasteUnenhancedReason).toBe("voiceFlow.hud.unenhanced.emptyResponse");
        store.cleanup();
      });

      it("守衛擋下 → DB 更新 wasEnhanced=false、原因＝改動過大", async () => {
        mockEnhanceText.mockResolvedValueOnce({ text: RAW.repeat(4), usage: null });
        const store = await setupRetry();
        await store.handleRetryTranscription();
        await vi.waitFor(() => expect(mockUpdateTranscriptionOnRetrySuccess).toHaveBeenCalled());
        expect(mockInvoke).toHaveBeenCalledWith("paste_text", { text: RAW, restoreClipboard: false });
        expect(mockUpdateTranscriptionOnRetrySuccess.mock.calls[0][0]).toMatchObject({
          wasEnhanced: false, processedText: RAW,
        });
        expect(store.pasteUnenhancedReason).toBe("voiceFlow.hud.unenhanced.rejected");
        store.cleanup();
      });

      it("讀金鑰失敗 → 原文已貼上、原因看得到", async () => {
        const { ApiKeyReadError } = await import("../../src/lib/apiKeyError");
        mockEnhanceText.mockRejectedValueOnce(new ApiKeyReadError("KEYCHAIN_READ_ERROR"));
        const store = await setupRetry();
        await store.handleRetryTranscription();
        await vi.waitFor(() =>
          expect(mockInvoke).toHaveBeenCalledWith("paste_text", { text: RAW, restoreClipboard: false }),
        );
        expect(store.pasteUnenhancedReason).toBe("voiceFlow.hud.unenhanced.keychain");
        store.cleanup();
      });
    });

    it("編輯模式：帶用量的空回應 → 不貼上、存 failed、語音與模型用量各記一次", async () => {
      const base = createMockInvokeHandler({ transcribeResult: {
        rawText: "改成正式語氣", sentAudioDurationMs: 1200, transcriptionDurationMs: 200, noSpeechProbability: 0.01,
      }});
      mockInvoke.mockImplementation(async (cmd: string, args?: unknown) => {
        if (cmd === "read_selection_state") return { kind: "selection", text: "原選取文字" };
        return base(cmd, args);
      });
      mockEnhanceText.mockResolvedValueOnce({ text: "原選取文字", usage: USAGE, isRawFallback: true });
      const store = useVoiceFlowStore();
      await store.initialize();
      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => expect(store.isEditMode).toBe(true));
      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => expect(store.status).toBe("error"));
      expect(store.message).toBe("voiceFlow.editFailed");
      expect(mockInvoke.mock.calls.some(([cmd]) => cmd === "paste_text")).toBe(false);
      expect(mockAddTranscription).toHaveBeenCalledWith(expect.objectContaining({
        status: "failed", isEditMode: true, editSourceText: "原選取文字", wasEnhanced: false, processedText: null,
      }));
      await vi.waitFor(() => expect(mockAddApiUsage).toHaveBeenCalledTimes(2));
      expect(mockAddApiUsage.mock.calls.map((c) => c[0].apiType)).toEqual(["whisper", "chat"]);
      expect(mockAddApiUsage.mock.calls[0][0]).toMatchObject({ audioDurationMs: 1200 });
      // 存檔完成後不得改成「到記錄重試」：歷史頁對編輯記錄停用重試
      expect(store.isRetryInRecordsHintVisible).toBe(false);
      expect(store.message).toBe("voiceFlow.editFailed");
      store.cleanup();
    });

    it("編輯模式：空回應存檔失敗時不記用量", async () => {
      const base = createMockInvokeHandler({ transcribeResult: {
        rawText: "改成正式語氣", sentAudioDurationMs: 1200, transcriptionDurationMs: 200, noSpeechProbability: 0.01,
      }});
      mockInvoke.mockImplementation(async (cmd: string, args?: unknown) => {
        if (cmd === "read_selection_state") return { kind: "selection", text: "原選取文字" };
        return base(cmd, args);
      });
      let rejectSave: (err: Error) => void = () => {};
      mockAddTranscription.mockImplementationOnce(() => new Promise((_, reject) => { rejectSave = reject; }));
      mockEnhanceText.mockResolvedValueOnce({ text: "原選取文字", usage: USAGE, isRawFallback: true });
      const store = useVoiceFlowStore();
      await store.initialize();
      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => expect(store.isEditMode).toBe(true));
      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => expect(store.status).toBe("error"));
      expect(mockAddApiUsage).not.toHaveBeenCalled();
      rejectSave(new Error("db"));
      await new Promise((r) => setTimeout(r, 20));
      expect(mockAddApiUsage).not.toHaveBeenCalled();
      store.cleanup();
    });
  });

  describe("詞彙注入 Whisper", () => {
    it("[P0] 有詞彙時應將詞彙清單傳入 transcribe_audio", async () => {
      mockVocabularyState.termList = [
        {
          id: "1",
          term: "TypeScript",
          weight: 1,
          source: "manual",
          createdAt: "2026-01-01",
        },
        {
          id: "2",
          term: "Tauri",
          weight: 1,
          source: "manual",
          createdAt: "2026-01-01",
        },
      ];
      mockVocabularyState.getWhisperTermList.mockResolvedValue([
        "TypeScript",
        "Tauri",
      ]);

      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });

      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith(
          "transcribe_audio",
          expect.anything(),
        );
      });

      expect(mockInvoke).toHaveBeenCalledWith("transcribe_audio", {
        apiKey: "test-api-key-123",
        vocabularyTermList: ["TypeScript", "Tauri"],
        modelId: "whisper-large-v3",
        language: "zh",
      });
    });

    it("[P0] 空詞彙時應傳 null 給 transcribe_audio", async () => {
      mockVocabularyState.termList = [];

      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });

      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith(
          "transcribe_audio",
          expect.anything(),
        );
      });

      expect(mockInvoke).toHaveBeenCalledWith("transcribe_audio", {
        apiKey: "test-api-key-123",
        vocabularyTermList: null,
        modelId: "whisper-large-v3",
        language: "zh",
      });
    });

    it("[P0] Whisper 與 AI 清單分開，AI 按這次原始辨識取詞", async () => {
      const longText = "這是一段超過十個字的測試轉錄文字內容";
      mockInvoke.mockImplementation(
        createMockInvokeHandler({
          transcribeResult: {
            rawText: longText,
            transcriptionDurationMs: 400,
            noSpeechProbability: 0.01,
          },
        }),
      );
      mockEnhanceText.mockResolvedValueOnce({
        text: "整理後文字",
        usage: null,
      });

      mockVocabularyState.termList = [
        {
          id: "1",
          term: "Pinia",
          weight: 1,
          source: "manual",
          createdAt: "2026-01-01",
        },
        {
          id: "2",
          term: "Vitest",
          weight: 1,
          source: "manual",
          createdAt: "2026-01-01",
        },
      ];
      mockVocabularyState.getWhisperTermList.mockResolvedValue([
        "Pinia",
        "Vitest",
      ]);

      mockVocabularyState.getAiTermList.mockResolvedValue(["Vitest"]);
      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });

      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => {
        expect(mockEnhanceText).toHaveBeenCalledTimes(1);
      });

      // transcriber 收到詞彙
      expect(mockInvoke).toHaveBeenCalledWith("transcribe_audio", {
        apiKey: "test-api-key-123",
        vocabularyTermList: ["Pinia", "Vitest"],
        modelId: "whisper-large-v3",
        language: "zh",
      });

      // enhancer 取得與 Whisper 不同的相關詞
      expect(mockVocabularyState.getWhisperTermList).toHaveBeenCalledWith(false);
      expect(mockVocabularyState.getAiTermList).toHaveBeenCalledWith(longText);
      expect(mockEnhanceText).toHaveBeenCalledWith(
        longText,
        expect.any(Function),
        expect.objectContaining({
          vocabularyTermList: ["Vitest"],
          modelId: "llama-3.3-70b-versatile",
        }),
      );
    });
  });

  describe("B 改正監聽接線", () => {
    it.each([
      ["純空白", "請找 李明哲開會", " \t\n   ", false],
      ["含換行無關摘錄", "請找李明哲開會", "\n\n明天開會討論預算\n\n", false],
      ["含換行正常改字", "請用陶里打包專案", "\n請用 Tauri 打包專案\n", true],
      ["原文含空格且換欄讀到無關縮排", "請找 李明哲開會", "        財務密件預算資料        ", false],
      ["原文含換行且換欄讀到無關空行", "請找\n李明哲開會", "\n\n\n\n\n\n\n\n財務密件預算資料\n\n\n\n\n\n\n\n", false],
    ])("審查追加：%s", async (_label, pasted, fieldText, shouldAnalyze) => {
      mockSettingsState.selectedLocale = "ja";
      mockSettingsState.isSmartDictionaryEnabled = true;
      mockSettingsState.enhancementThresholdCharCount = 1000;
      const base = createMockInvokeHandler({ transcribeResult: { ...DEFAULT_TRANSCRIBE_RESULT, rawText: pasted } });
      mockInvoke.mockImplementation(async (command: string, args?: unknown) =>
        command === "read_focused_text_field" ? fieldText : base(command, args));
      const store = useVoiceFlowStore();
      try {
        await store.initialize();
        triggerHotkeyEvent("hotkey:pressed");
        await vi.waitFor(() => expect(store.status).toBe("recording"));
        triggerHotkeyEvent("hotkey:released");
        await vi.waitFor(() => expect(listenerCallbackMap.has("correction-monitor:result")).toBe(true));
        expect(mockInvoke).toHaveBeenCalledWith("paste_text", expect.objectContaining({ text: pasted }));
        if (shouldAnalyze) mockSettingsState.apiKey = "changed-after-paste";
        triggerHotkeyEvent("correction-monitor:result", { anyKeyPressed: true, enterPressed: false });
        await vi.waitFor(() => expect(logInfoLine).toHaveBeenCalledWith(expect.stringMatching(/略過分析|skipping analysis|AI raw:/)));
        if (shouldAnalyze) {
          expect(analyzeCorrections).toHaveBeenCalledExactlyOnceWith(pasted, fieldText, "changed-after-paste", expect.any(Object));
        } else {
          expect.soft(analyzeCorrections).not.toHaveBeenCalled();
          expect.soft(mockVocabularyState.recordCorrections).not.toHaveBeenCalled();
          if (fieldText.includes("財務密件")) {
            expect.soft(JSON.stringify(vi.mocked(logInfoLine).mock.calls)).not.toContain("財務密件");
          }
        }
      } finally {
        store.cleanup();
      }
    });

    it("審查重現：含首尾空白的無關區段仍以完整 Unicode 字元數計算重疊率", async () => {
      const pasted = "請找李明哲開會";
      const fieldText = "        明天開會討論預算        ";
      const count = Array.from(fieldText).filter((ch) => pasted.includes(ch)).length;
      expect(count / Array.from(fieldText).length).toBeLessThan(0.3);
      expect(count / Array.from(fieldText.trim()).length).toBeGreaterThanOrEqual(0.3);
      mockSettingsState.isSmartDictionaryEnabled = true;
      mockSettingsState.enhancementThresholdCharCount = 1000;
      const base = createMockInvokeHandler({ transcribeResult: { ...DEFAULT_TRANSCRIBE_RESULT, rawText: pasted } });
      mockInvoke.mockImplementation(async (command: string, args?: unknown) =>
        command === "read_focused_text_field" ? fieldText : base(command, args));
      const store = useVoiceFlowStore();
      try {
        await store.initialize();
        triggerHotkeyEvent("hotkey:pressed");
        await vi.waitFor(() => expect(store.status).toBe("recording"));
        triggerHotkeyEvent("hotkey:released");
        await vi.waitFor(() => expect(listenerCallbackMap.has("correction-monitor:result")).toBe(true));
        triggerHotkeyEvent("correction-monitor:result", { anyKeyPressed: true, enterPressed: false });
        await vi.waitFor(() => expect(logInfoLine).toHaveBeenCalledWith(expect.stringMatching(/略過分析|AI raw:/)));
        expect.soft(analyzeCorrections).not.toHaveBeenCalled();
        expect.soft(mockVocabularyState.recordCorrections).not.toHaveBeenCalled();
        expect.soft(JSON.stringify(vi.mocked(logInfoLine).mock.calls)).not.toContain("明天開會討論預算");
      } finally {
        store.cleanup();
      }
    });
    it.each([
      ["用陶里打包", "用 Tauri 打包", ["Tauri"], [{ term: "Tauri", misheard: "陶里" }], true],
      ["用陶里", "用 Tauri 和 React", ["Tauri", "React"], [], false],
      ["前面原文不變後面", "原文不變", ["原文"], [], false],
      ["請找李明哲開會", "今天不想開電腦，只想吃飯", ["電腦"], [], false],
      // A 欄貼上後，滑鼠換到 B 欄打字停手：有效游標仍可能讀到無關內容。
      ["請找李明哲開會", "他明天晚上要吃火鍋", ["火鍋"], [], false],
      ["扣伯涅提斯", "Kubernetes", ["Kubernetes"], [], false],
      // 3/10 恰為 30%；emoji 必須按 Unicode 字元計數，不能用 UTF-16 長度。
      ["😀😃😄扣伯涅提斯", "😀😃😄abcdefg", ["abcdefg"], [], true],
      ["abc扣伯涅提斯", "abc😀😃😄😆😅😂🤣", ["abc😀😃😄😆😅😂🤣"], [], true],
    ])("%s → %s", async (pasted, corrected, suggestions, pairs, shouldAnalyze) => {
      mockSettingsState.isSmartDictionaryEnabled = true;
      mockSettingsState.enhancementThresholdCharCount = 1000;
      mockSettingsState.selectedLocale = "ja";
      const base = createMockInvokeHandler({ transcribeResult: { ...DEFAULT_TRANSCRIBE_RESULT, rawText: pasted } });
      mockInvoke.mockImplementation(async (command: string, args?: unknown) =>
        command === "read_focused_text_field" ? corrected : base(command, args));
      vi.mocked(analyzeCorrections).mockResolvedValue({ suggestedTermList: suggestions, usage: null, rawResponse: JSON.stringify(suggestions) });
      const store = useVoiceFlowStore();
      await store.initialize();
      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => expect(store.status).toBe("recording"));
      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => expect(listenerCallbackMap.has("correction-monitor:result")).toBe(true));
      triggerHotkeyEvent("correction-monitor:result", { anyKeyPressed: true, enterPressed: false });
      await vi.waitFor(() => expect(mockInvoke).toHaveBeenCalledWith("read_focused_text_field"));
      if (shouldAnalyze) {
        await vi.waitFor(() => expect(mockVocabularyState.recordCorrections).toHaveBeenCalledWith(pairs));
        expect(analyzeCorrections).toHaveBeenCalledTimes(1);
        expect(analyzeCorrections).toHaveBeenCalledWith(pasted, corrected, "test-api-key-123", expect.objectContaining({ locale: "ja" }));
      } else {
        await vi.waitFor(() => expect(logInfoLine).toHaveBeenCalledWith(
          expect.stringMatching(/略過分析|AI raw:/),
        ));
        expect(analyzeCorrections).not.toHaveBeenCalled();
        await vi.waitFor(() => expect(logInfoLine).toHaveBeenCalledWith(
          expect.stringMatching(/重疊=\d+%|沒有內部改正/),
        ));
        expect(mockVocabularyState.recordCorrections).not.toHaveBeenCalled();
      }
      store.cleanup();
    });

    it("讀回區段外的哨兵不進 AI、日誌與配對", async () => {
      const pasted = "用陶里打包";
      const corrected = "用 Tauri 打包";
      const surroundingText = `PRIVATE_BEFORE${"前".repeat(60)}${corrected}${"後".repeat(60)}PRIVATE_AFTER`;
      // IPC 邊界已是本機游標摘錄，前端不得改用其它畫面文字。
      const start = surroundingText.indexOf(corrected);
      const excerpt = surroundingText.slice(start, start + corrected.length);
      mockSettingsState.isSmartDictionaryEnabled = true;
      mockSettingsState.selectedLocale = "ja";
      const base = createMockInvokeHandler({ transcribeResult: { ...DEFAULT_TRANSCRIBE_RESULT, rawText: pasted } });
      mockInvoke.mockImplementation(async (command: string, args?: unknown) =>
        command === "read_focused_text_field" ? excerpt : base(command, args));
      vi.mocked(analyzeCorrections).mockResolvedValue({ suggestedTermList: ["Tauri"], usage: null, rawResponse: '["Tauri"]' });
      const store = useVoiceFlowStore();
      await store.initialize();
      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => expect(store.status).toBe("recording"));
      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => expect(listenerCallbackMap.has("correction-monitor:result")).toBe(true));
      triggerHotkeyEvent("correction-monitor:result", { anyKeyPressed: true, enterPressed: false });
      await vi.waitFor(() => expect(mockVocabularyState.recordCorrections).toHaveBeenCalledWith([{ term: "Tauri", misheard: "陶里" }]));
      expect(analyzeCorrections).toHaveBeenCalledExactlyOnceWith(pasted, excerpt, "test-api-key-123", expect.any(Object));
      expect(logInfoLine).toHaveBeenCalledWith(expect.stringContaining(`改後: ${excerpt}`));
      const captured = JSON.stringify([
        vi.mocked(analyzeCorrections).mock.calls,
        vi.mocked(logInfoLine).mock.calls,
        vi.mocked(logErrorLine).mock.calls,
        mockVocabularyState.recordCorrections.mock.calls,
      ]);
      expect(captured).not.toContain("PRIVATE_BEFORE");
      expect(captured).not.toContain("PRIVATE_AFTER");
      store.cleanup();
    });
  });

  // ==========================================================================
  // 貼上後品質監控 (Story 2.3)
  // ==========================================================================

  describe("貼上後品質監控", () => {
    it("[P0] AI 整理成功貼上後應呼叫 start_quality_monitor", async () => {
      const longText = "這是一段超過十個字的測試轉錄文字內容";
      mockInvoke.mockImplementation(
        createMockInvokeHandler({
          transcribeResult: {
            rawText: longText,
            transcriptionDurationMs: 400,
            noSpeechProbability: 0.01,
          },
        }),
      );
      mockEnhanceText.mockResolvedValueOnce({
        text: "這是一段超過十個字的測試轉錄文字內容。",
        usage: null,
      });

      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });

      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("paste_text", {
          text: "這是一段超過十個字的測試轉錄文字內容。",
          restoreClipboard: false,
        });
      });

      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_quality_monitor");
      });
    });

    it("[P0] AI 整理失敗 fallback 後仍應啟動品質監控", async () => {
      const longText = "這是一段超過十個字的測試轉錄文字內容";
      mockInvoke.mockImplementation(
        createMockInvokeHandler({
          transcribeResult: {
            rawText: longText,
            transcriptionDurationMs: 400,
            noSpeechProbability: 0.01,
          },
        }),
      );
      mockEnhanceText.mockRejectedValueOnce(new Error("AI 整理逾時"));

      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });

      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("paste_text", {
          text: longText,
          restoreClipboard: false,
        });
      });

      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_quality_monitor");
      });
    });

    it("[P0] 跳過 AI 直接貼上後應呼叫 start_quality_monitor", async () => {
      mockInvoke.mockImplementation(
        createMockInvokeHandler({
          transcribeResult: {
            rawText: "短文字",
            transcriptionDurationMs: 200,
            noSpeechProbability: 0.01,
          },
        }),
      );

      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });

      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("paste_text", {
          text: "短文字",
          restoreClipboard: false,
        });
      });

      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_quality_monitor");
      });
    });

    it("[P0] 收到 quality-monitor:result 事件應更新 lastWasModified", async () => {
      const store = useVoiceFlowStore();
      await store.initialize();

      expect(store.lastWasModified).toBeNull();

      triggerHotkeyEvent("quality-monitor:result", { wasModified: true });
      expect(store.lastWasModified).toBe(true);

      triggerHotkeyEvent("quality-monitor:result", { wasModified: false });
      expect(store.lastWasModified).toBe(false);
    });

    it("[P0] 開始錄音時應重置 lastWasModified 為 null", async () => {
      const store = useVoiceFlowStore();
      await store.initialize();

      // 先模擬收到品質監控結果
      triggerHotkeyEvent("quality-monitor:result", { wasModified: true });
      expect(store.lastWasModified).toBe(true);

      // 開始新一輪錄音
      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });

      expect(store.lastWasModified).toBeNull();
    });

    it("[P0] initialize 應註冊 quality-monitor:result 事件監聽", async () => {
      const store = useVoiceFlowStore();
      await store.initialize();

      expect(mockListen).toHaveBeenCalledWith(
        "quality-monitor:result",
        expect.any(Function),
      );
    });

    it("[P0] 轉錄失敗時不應呼叫 start_quality_monitor", async () => {
      mockInvoke.mockImplementation(
        createMockInvokeHandler({
          transcribeError: new Error("Groq API error (500)"),
        }),
      );

      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });

      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => {
        expect(store.status).toBe("error");
      });

      expect(mockInvoke).not.toHaveBeenCalledWith("start_quality_monitor");
    });
  });

  // ==========================================================================
  // 轉錄記錄自動儲存 (Story 4.1)
  // ==========================================================================

  describe("轉錄記錄自動儲存", () => {
    it("[P0] AI 整理成功路徑應呼叫 addTranscription（wasEnhanced=true, processedText 有值）", async () => {
      const longText = "這是一段超過十個字的測試轉錄文字內容";
      mockInvoke.mockImplementation(
        createMockInvokeHandler({
          transcribeResult: {
            rawText: longText,
            transcriptionDurationMs: 400,
            noSpeechProbability: 0.01,
          },
        }),
      );
      mockEnhanceText.mockResolvedValueOnce({
        text: "這是一段超過十個字的測試轉錄文字內容。",
        usage: null,
      });

      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });

      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("paste_text", {
          text: "這是一段超過十個字的測試轉錄文字內容。",
          restoreClipboard: false,
        });
      });

      await vi.waitFor(() => {
        expect(mockAddTranscription).toHaveBeenCalledTimes(1);
      });

      const record = mockAddTranscription.mock.calls[0][0];
      expect(record.rawText).toBe(longText);
      expect(record.processedText).toBe("這是一段超過十個字的測試轉錄文字內容。");
      expect(record.wasEnhanced).toBe(true);
      expect(record.enhancementDurationMs).toBeGreaterThanOrEqual(0);
      expect(record.charCount).toBe(longText.length);
      expect(record.triggerMode).toBe("hold");
      expect(record.wasModified).toBeNull();
      expect(record.id).toBeTruthy();
      expect(record.timestamp).toBeGreaterThan(0);
    });

    it("[P0] AI 整理失敗路徑應呼叫 addTranscription（wasEnhanced=false, processedText=null, enhancementDurationMs 有值）", async () => {
      const longText = "這是一段超過十個字的測試轉錄文字內容";
      mockInvoke.mockImplementation(
        createMockInvokeHandler({
          transcribeResult: {
            rawText: longText,
            transcriptionDurationMs: 400,
            noSpeechProbability: 0.01,
          },
        }),
      );
      mockEnhanceText.mockRejectedValueOnce(new Error("AI 整理逾時"));

      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });

      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("paste_text", {
          text: longText,
          restoreClipboard: false,
        });
      });

      await vi.waitFor(() => {
        expect(mockAddTranscription).toHaveBeenCalledTimes(1);
      });

      const record = mockAddTranscription.mock.calls[0][0];
      expect(record.rawText).toBe(longText);
      expect(record.processedText).toBeNull();
      expect(record.wasEnhanced).toBe(false);
      expect(record.enhancementDurationMs).toBeGreaterThanOrEqual(0);
      expect(record.charCount).toBe(longText.length);
      expect(record.wasModified).toBeNull();
    });

    it("[P0] 跳過 AI 路徑應呼叫 addTranscription（wasEnhanced=false, processedText=null, enhancementDurationMs=null）", async () => {
      mockInvoke.mockImplementation(
        createMockInvokeHandler({
          transcribeResult: {
            rawText: "短文字",
            transcriptionDurationMs: 200,
            noSpeechProbability: 0.01,
          },
        }),
      );

      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });

      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("paste_text", {
          text: "短文字",
          restoreClipboard: false,
        });
      });

      await vi.waitFor(() => {
        expect(mockAddTranscription).toHaveBeenCalledTimes(1);
      });

      const record = mockAddTranscription.mock.calls[0][0];
      expect(record.rawText).toBe("短文字");
      expect(record.processedText).toBeNull();
      expect(record.wasEnhanced).toBe(false);
      expect(record.enhancementDurationMs).toBeNull();
      expect(record.charCount).toBe("短文字".length);
      expect(record.wasModified).toBeNull();
    });

    it("[P0] AC2: 轉錄 API 失敗時應寫入 failed 記錄（有 audioFilePath）", async () => {
      mockInvoke.mockImplementation(
        createMockInvokeHandler({
          transcribeError: new Error("Groq API error (500)"),
        }),
      );

      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });

      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => {
        expect(store.status).toBe("error");
      });

      // AC2: API 錯誤時仍寫入 failed 記錄（audioFilePath 非 null）
      expect(mockAddTranscription).toHaveBeenCalledTimes(1);
      const record = mockAddTranscription.mock.calls[0][0];
      expect(record.status).toBe("failed");
      expect(record.audioFilePath).toBe("/mock/recordings/test.wav");
      expect(record.rawText).toBe("");
    });

    it("[P0] 空白轉錄結果應寫入 failed 記錄", async () => {
      mockInvoke.mockImplementation(
        createMockInvokeHandler({
          transcribeResult: {
            rawText: "",
            transcriptionDurationMs: 280,
            noSpeechProbability: 0.01,
          },
        }),
      );

      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });

      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => {
        expect(store.status).toBe("error");
      });

      // AC2: 空轉錄仍寫入 failed 記錄
      expect(mockAddTranscription).toHaveBeenCalledTimes(1);
      const record = mockAddTranscription.mock.calls[0][0];
      expect(record.status).toBe("failed");
      expect(record.rawText).toBe("");
    });

    it("[P0] addTranscription 失敗不應影響主流程（fire-and-forget）", async () => {
      mockAddTranscription.mockRejectedValueOnce(
        new Error("SQLite write failed"),
      );
      mockInvoke.mockImplementation(
        createMockInvokeHandler({
          transcribeResult: {
            rawText: "短文字",
            transcriptionDurationMs: 200,
            noSpeechProbability: 0.01,
          },
        }),
      );

      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });

      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("paste_text", {
          text: "短文字",
          restoreClipboard: false,
        });
      });

      // 主流程仍然成功
      expect(store.status).toBe("success");
      expect(mockAddTranscription).toHaveBeenCalledTimes(1);
    });
  });

  // ==========================================================================
  // API Usage 記錄 (saveApiUsageRecordList)
  // ==========================================================================

  describe("API Usage 記錄", () => {
    it("Rust 回傳小數毫秒時，用量四捨五入為整數", async () => {
      mockInvoke.mockImplementation(
        createMockInvokeHandler({
          transcribeResult: {
            rawText: "短文字",
            sentAudioDurationMs: 1234.5625,
            transcriptionDurationMs: 200,
            noSpeechProbability: 0.01,
          },
        }),
      );
      const store = useVoiceFlowStore();
      await store.initialize();
      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() =>
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", { deviceName: "" }),
      );
      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => expect(mockAddApiUsage).toHaveBeenCalledTimes(1));
      expect(mockAddApiUsage.mock.calls[0][0].audioDurationMs).toBe(1235);
      store.cleanup();
    });

    it("VAD 無人聲保留原錄音並可重送，不寫用量", async () => {
      mockInvoke.mockImplementation(createMockInvokeHandler({ transcribeResult: {
        rawText: "", sentAudioDurationMs: 0, transcriptionDurationMs: 25, noSpeechProbability: 1,
      }}));
      const store = useVoiceFlowStore();
      await store.initialize();
      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => expect(mockInvoke).toHaveBeenCalledWith("start_recording", { deviceName: "" }));
      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => expect(mockAddTranscription).toHaveBeenCalledTimes(1));
      expect(mockAddTranscription.mock.calls[0][0]).toMatchObject({
        status: "failed", audioFilePath: "/mock/recordings/test.wav", recordingDurationMs: 2500,
      });
      await vi.waitFor(() => expect(store.canRetry).toBe(true));
      expect(mockAddApiUsage).not.toHaveBeenCalled();
    });

    it("編輯模式用量記送出長度，歷史保留原錄音長度", async () => {
      const base = createMockInvokeHandler({ transcribeResult: {
        rawText: "改成正式語氣", sentAudioDurationMs: 1200, transcriptionDurationMs: 200, noSpeechProbability: 0.01,
      }});
      mockInvoke.mockImplementation(async (cmd: string, args?: unknown) => {
        if (cmd === "read_selection_state") return { kind: "selection", text: "原選取文字" };
        return base(cmd, args);
      });
      const store = useVoiceFlowStore();
      await store.initialize();
      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => expect(store.isEditMode).toBe(true));
      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => expect(mockAddApiUsage).toHaveBeenCalledTimes(1));
      expect(store.status).toBe("success");
      expect(mockAddTranscription.mock.calls[0][0]).toMatchObject({
        isEditMode: true, recordingDurationMs: 2500, status: "success",
      });
      expect(mockAddApiUsage.mock.calls[0][0]).toMatchObject({
        apiType: "whisper", audioDurationMs: 1200,
      });
      store.cleanup();
    });

    it("[P0] 跳過 AI 路徑應只呼叫 addApiUsage 一次（Whisper）", async () => {
      mockInvoke.mockImplementation(
        createMockInvokeHandler({
          transcribeResult: {
            rawText: "短文字",
            sentAudioDurationMs: 1200,
            transcriptionDurationMs: 200,
            noSpeechProbability: 0.01,
          },
        }),
      );

      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });

      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("paste_text", {
          text: "短文字",
          restoreClipboard: false,
        });
      });

      await vi.waitFor(() => {
        expect(mockAddApiUsage).toHaveBeenCalledTimes(1);
      });

      const whisperRecord = mockAddApiUsage.mock.calls[0][0];
      expect(whisperRecord.apiType).toBe("whisper");
      expect(whisperRecord.model).toBe("whisper-large-v3");
      expect(whisperRecord.audioDurationMs).toBe(1200);
      expect(mockAddTranscription.mock.calls[0][0].recordingDurationMs).toBe(2500);
      expect(whisperRecord.estimatedCostCeiling).toBe(0.000308);
    });

    it("[P0] AI 整理成功應呼叫 addApiUsage 兩次（Whisper + Chat）", async () => {
      const longText = "這是一段超過十個字的測試轉錄文字內容";
      mockInvoke.mockImplementation(
        createMockInvokeHandler({
          transcribeResult: {
            rawText: longText,
            sentAudioDurationMs: 1200,
            transcriptionDurationMs: 400,
            noSpeechProbability: 0.01,
          },
        }),
      );
      mockEnhanceText.mockResolvedValueOnce({
        text: "這是一段超過十個字的測試轉錄文字內容。",
        usage: {
          promptTokens: 100,
          completionTokens: 50,
          totalTokens: 150,
          promptTimeMs: 200,
          completionTimeMs: 300,
          totalTimeMs: 500,
        },
      });

      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });

      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("paste_text", {
          text: "這是一段超過十個字的測試轉錄文字內容。",
          restoreClipboard: false,
        });
      });

      await vi.waitFor(() => {
        expect(mockAddApiUsage).toHaveBeenCalledTimes(2);
      });

      const whisperRecord = mockAddApiUsage.mock.calls[0][0];
      expect(whisperRecord.apiType).toBe("whisper");
      expect(whisperRecord.audioDurationMs).toBe(1200);
      expect(mockAddTranscription.mock.calls[0][0].recordingDurationMs).toBe(2500);

      const chatRecord = mockAddApiUsage.mock.calls[1][0];
      expect(chatRecord.apiType).toBe("chat");
      expect(chatRecord.model).toBe("llama-3.3-70b-versatile");
      expect(chatRecord.promptTokens).toBe(100);
      expect(chatRecord.completionTokens).toBe(50);
      expect(chatRecord.totalTokens).toBe(150);
      expect(chatRecord.estimatedCostCeiling).toBe(0.000118);
    });

    it("[P0] AI 整理失敗 fallback 應只呼叫 addApiUsage 一次（Whisper）", async () => {
      const longText = "這是一段超過十個字的測試轉錄文字內容";
      mockInvoke.mockImplementation(
        createMockInvokeHandler({
          transcribeResult: {
            rawText: longText,
            sentAudioDurationMs: 1200,
            transcriptionDurationMs: 400,
            noSpeechProbability: 0.01,
          },
        }),
      );
      mockEnhanceText.mockRejectedValueOnce(new Error("AI 整理逾時"));

      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });

      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("paste_text", {
          text: longText,
          restoreClipboard: false,
        });
      });

      await vi.waitFor(() => {
        expect(mockAddApiUsage).toHaveBeenCalledTimes(1);
      });

      const whisperRecord = mockAddApiUsage.mock.calls[0][0];
      expect(whisperRecord.apiType).toBe("whisper");
      expect(whisperRecord.audioDurationMs).toBe(1200);
      expect(mockAddTranscription.mock.calls[0][0].recordingDurationMs).toBe(2500);
    });
  });

  // ==========================================================================
  // 重送轉錄 (Story 4.5)
  // ==========================================================================

  it.each(["金鑰", "詞庫"])("等%s時按 ESC 並錄完新一輪，舊的一輪不可取走新一輪的錄音", async (waiting) => {
    // 後端只有一格錄音：stop_recording 放進去，transcribe_audio 取走就空了
    let slot: string | null = null;
    let round = 0;
    const base = createMockInvokeHandler();
    mockInvoke.mockImplementation(async (cmd: string) => {
      if (cmd === "stop_recording") slot = `第 ${++round} 輪的文字`;
      if (cmd === "transcribe_audio") {
        const rawText = slot;
        slot = null;
        if (!rawText) throw new Error("No audio data available");
        return { rawText, transcriptionDurationMs: 320, noSpeechProbability: 0.01 };
      }
      return base(cmd);
    });
    const oldWait = createDeferredPromise<void>();
    const newWait = createDeferredPromise<void>();
    const waits = [oldWait, newWait];
    if (waiting === "金鑰") {
      mockReadApiKeyForRequest.mockImplementation(async () => { await waits.shift()?.promise; return "test-api-key-123"; });
    } else {
      mockVocabularyState.getWhisperTermList.mockImplementation(async () => { await waits.shift()?.promise; return []; });
    }
    vi.useFakeTimers();
    const store = useVoiceFlowStore();
    await store.initialize();
    // 每個動作之間隔 1 秒，讓該跑的都跑到只剩等待中的那一步
    const act = async (eventName: string) => {
      triggerHotkeyEvent(eventName);
      await vi.advanceTimersByTimeAsync(1000);
    };
    await act("hotkey:pressed");
    await act("hotkey:released");
    expect(store.status).toBe("transcribing");
    await act("escape:pressed");
    await act("hotkey:pressed");
    await act("hotkey:released");
    expect(store.status).toBe("transcribing");

    oldWait.resolvePromise();
    await vi.advanceTimersByTimeAsync(1000);
    newWait.resolvePromise();
    await vi.advanceTimersByTimeAsync(500);

    expect(store.status).toBe("success");
    expect(mockInvoke.mock.calls.filter(([cmd]) => cmd === "paste_text").map(([, args]) => (args as { text: string }).text))
      .toEqual(["第 2 輪的文字"]);
    store.cleanup();
    vi.useRealTimers();
  });

  // AI 請求還在讀金鑰時按 ESC，要等金鑰讀完才會失敗；這段時間可能已開始下一輪
  it.each([
    ["整理", "成功"], ["整理", "失敗"], ["過長重試", "成功"], ["編輯", "成功"], ["編輯", "失敗"],
  ])("%s途中按 ESC 並開始新一輪，舊的一輪晚到%s不貼上、不影響新一輪", async (stage, late) => {
    const rawText = "這是上一輪講的一整句話要整理";
    const old = createDeferredPromise<{ text: string; usage: null }>();
    if (stage === "過長重試") mockEnhanceText.mockResolvedValueOnce({ text: rawText.repeat(5), usage: null });
    mockEnhanceText.mockImplementationOnce(() => old.promise);
    const base = createMockInvokeHandler({ transcribeResult: { rawText, transcriptionDurationMs: 320, noSpeechProbability: 0.01 } });
    mockInvoke.mockImplementation(async (cmd: string) =>
      cmd === "read_selection_state" && stage === "編輯" ? { kind: "selection", text: "選取的文字" } : base(cmd));
    vi.useFakeTimers();
    const store = useVoiceFlowStore();
    await store.initialize();
    const act = async (eventName: string) => {
      triggerHotkeyEvent(eventName);
      await vi.advanceTimersByTimeAsync(1000);
    };
    await act("hotkey:pressed");
    await act("hotkey:released");
    expect(store.status).toBe(stage === "編輯" ? "editing" : "enhancing");
    await act("escape:pressed");
    await act("hotkey:pressed");
    expect(store.status).toBe("recording");
    expect(store.isEditMode).toBe(stage === "編輯");

    if (late === "成功") old.resolvePromise({ text: "上一輪講的一整句話要整理", usage: null });
    else old.rejectPromise(new Error("aborted"));
    await vi.advanceTimersByTimeAsync(1000);

    expect(mockInvoke.mock.calls.filter(([cmd]) => cmd === "paste_text")).toEqual([]);
    expect(store.status).toBe("recording");
    expect(store.isEditMode).toBe(stage === "編輯");
    store.cleanup();
    vi.useRealTimers();
  });

  it("貼上失敗且沒有開始新一輪，照舊提示「到記錄重試」", async () => {
    const base = createMockInvokeHandler();
    mockInvoke.mockImplementation(async (cmd: string) => {
      if (cmd === "paste_text") throw new Error("paste failed");
      return base(cmd);
    });
    const store = useVoiceFlowStore();
    await store.initialize();
    triggerHotkeyEvent("hotkey:pressed");
    await vi.waitFor(() => expect(store.status).toBe("recording"));
    triggerHotkeyEvent("hotkey:released");
    await vi.waitFor(() => expect(store.status).toBe("error"));
    await vi.waitFor(() => expect(store.isRetryInRecordsHintVisible).toBe(true));
    store.cleanup();
  });

  it("舊的一輪貼上失敗後，新一輪麥克風打不開，不可提示「到記錄重試」", async () => {
    const paste = createDeferredPromise<undefined>();
    const microphone = createDeferredPromise<undefined>();
    const base = createMockInvokeHandler();
    let startCount = 0;
    mockInvoke.mockImplementation(async (cmd: string) => {
      if (cmd === "paste_text") return paste.promise;
      if (cmd === "start_recording" && ++startCount === 2) return microphone.promise;
      return base(cmd);
    });
    vi.useFakeTimers();
    const store = useVoiceFlowStore();
    await store.initialize();
    const act = async (eventName: string) => {
      triggerHotkeyEvent(eventName);
      await vi.advanceTimersByTimeAsync(1000);
    };
    await act("hotkey:pressed");
    await act("hotkey:released");
    await act("escape:pressed");
    await act("hotkey:pressed");
    paste.rejectPromise(new Error("paste failed"));
    await vi.advanceTimersByTimeAsync(100);
    expect(mockAddTranscription).toHaveBeenCalledWith(expect.objectContaining({ status: "failed", failure: { kind: "paste_failed", status: null } }));
    expect(store.status).not.toBe("error");
    microphone.rejectPromise(new Error("no microphone"));
    await vi.advanceTimersByTimeAsync(100);
    expect(store.status).toBe("error");
    expect(store.isRetryInRecordsHintVisible).toBe(false);
    store.cleanup();
    vi.useRealTimers();
  });

  describe("重送轉錄", () => {
    async function setupFailedTranscription(
      store: ReturnType<typeof useVoiceFlowStore>,
    ) {
      // 模擬空轉錄結果觸發失敗
      mockInvoke.mockImplementation(
        createMockInvokeHandler({
          transcribeResult: {
            rawText: "",
            transcriptionDurationMs: 280,
            noSpeechProbability: 0.95,
          },
        }),
      );

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });

      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => {
        expect(store.status).toBe("error");
      });
    }

    it("[P0] 空轉錄失敗後 canRetry 應為 true", async () => {
      const store = useVoiceFlowStore();
      await store.initialize();

      await setupFailedTranscription(store);

      expect(store.canRetry).toBe(true);
    });

    // 整理中按 ESC 會立刻中斷 AI 請求；整理階段的實際走法是不按 ESC、直接按快捷鍵錄下一段
    it.each([["ESC 後", "轉錄成功"], ["ESC 後", "轉錄失敗"], ["直接", "轉錄成功"], ["直接", "整理成功"], ["直接", "整理失敗"]])(
      "重送時%s錄新一輪，舊重送晚到的%s不貼上、不打斷新錄音",
      async (how, late) => {
        const store = useVoiceFlowStore();
        await store.initialize();
        await setupFailedTranscription(store);
        const oldTranscription = createDeferredPromise<unknown>();
        const oldUsage = { promptTokens: 1, completionTokens: 1, totalTokens: 2, promptTimeMs: 1, completionTimeMs: 1, totalTimeMs: 2 };
        const oldEnhancement = createDeferredPromise<{ text: string; usage: typeof oldUsage }>();
        const oldResult = { rawText: "這是上一輪重送才回來的舊文字", transcriptionDurationMs: 350, noSpeechProbability: 0.02 };
        const isEnhancing = late.startsWith("整理");
        mockInvoke.mockImplementation(createMockInvokeHandler({
          retranscribeResult: isEnhancing ? oldResult : oldTranscription.promise,
        }));
        if (isEnhancing) mockEnhanceText.mockImplementationOnce(() => oldEnhancement.promise);

        const retry = store.handleRetryTranscription();
        await vi.waitFor(() => expect(store.status).toBe(isEnhancing ? "enhancing" : "transcribing"));
        if (isEnhancing) await vi.waitFor(() => expect(mockEnhanceText).toHaveBeenCalled());
        else await vi.waitFor(() => expect(mockInvoke).toHaveBeenCalledWith("retranscribe_from_file", expect.anything()));
        if (how === "ESC 後") triggerHotkeyEvent("escape:pressed");
        triggerHotkeyEvent("hotkey:pressed");
        await vi.waitFor(() => expect(store.status).toBe("recording"));
        mockSettingsState.selectedWhisperModelId = "whisper-large-v3-turbo";
        mockSettingsState.selectedLlmModelId = "openai/gpt-oss-120b";

        if (late === "轉錄成功") oldTranscription.resolvePromise(oldResult);
        if (late === "轉錄失敗") oldTranscription.rejectPromise("Groq API returned error (429): {}");
        if (late === "整理成功") oldEnhancement.resolvePromise({ text: "上一輪的舊整理結果", usage: oldUsage });
        if (late === "整理失敗") oldEnhancement.rejectPromise(new Error("network"));
        await retry;

        expect(mockInvoke.mock.calls.filter(([cmd]) => cmd === "paste_text")).toEqual([]);
        expect(store.status).toBe("recording");
        // 結果不要了，但請求已經送出：用量照記在送出時的模型（第一筆是原本那次）
        const countUsage = (apiType: string) => mockAddApiUsage.mock.calls.filter(([usage]) => usage.apiType === apiType).length;
        await vi.waitFor(() => expect(countUsage("whisper")).toBe(late === "轉錄失敗" ? 1 : 2));
        expect(countUsage("chat")).toBe(late === "整理成功" ? 1 : 0);
        // 取消後可能已從記錄頁重試過：晚到的失敗不蓋掉較新的原因
        expect(mockUpdateTranscriptionFailure).not.toHaveBeenCalled();
        const lateUsage = mockAddApiUsage.mock.calls.slice(1).map(([usage]) => usage.model);
        expect(lateUsage).toEqual(late === "轉錄失敗" ? [] : late === "整理成功" ? ["whisper-large-v3", "llama-3.3-70b-versatile"] : ["whisper-large-v3"]);
        store.cleanup();
      },
    );

    it("第一次轉錄與重送都記下 Groq 回報的額度，記在各自送出的模型", async () => {
      const store = useVoiceFlowStore();
      await store.initialize();
      const answer = (rawText: string, remaining: string) => ({
        rawText, transcriptionDurationMs: 280, noSpeechProbability: 0.02,
        rateLimit: { limitRequests: "2000", remainingRequests: remaining, resetRequests: "1m" },
      });
      mockInvoke.mockImplementation(createMockInvokeHandler({ transcribeResult: answer("", "1999"), retranscribeResult: answer("重送成功", "1998") }));
      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => expect(store.status).toBe("recording"));
      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => expect(store.status).toBe("error"));
      const readQuota = () => mockDatabaseExecute.mock.calls
        .filter(([sql]) => sql.includes("groq_quota")).map(([, params]) => params?.slice(0, 3));
      await vi.waitFor(() => expect(readQuota()).toEqual([["whisper-large-v3", 2000, 1999]]));
      mockSettingsState.selectedWhisperModelId = "whisper-large-v3-turbo";
      await store.handleRetryTranscription();
      await vi.waitFor(() => expect(readQuota()).toEqual([["whisper-large-v3", 2000, 1999], ["whisper-large-v3-turbo", 2000, 1998]]));
      store.cleanup();
    });

    it("重送途中長按切換整理模式，重送結果照樣貼上", async () => {
      const store = useVoiceFlowStore();
      await store.initialize();
      await setupFailedTranscription(store);
      const transcription = createDeferredPromise<unknown>();
      mockInvoke.mockImplementation(createMockInvokeHandler({ retranscribeResult: transcription.promise }));
      const retry = store.handleRetryTranscription();
      triggerHotkeyEvent("hotkey:mode-toggle");
      transcription.resolvePromise({ rawText: "重送成功", transcriptionDurationMs: 350, noSpeechProbability: 0.02 });
      await retry;
      expect(mockInvoke).toHaveBeenCalledWith("paste_text", expect.objectContaining({ text: "重送成功" }));
      store.cleanup();
    });

    it("重送途中長按切換整理模式，提示消失後按 ESC 仍能取消，舊結果不貼出", async () => {
      const store = useVoiceFlowStore();
      await store.initialize();
      await setupFailedTranscription(store);
      const transcription = createDeferredPromise<unknown>();
      mockInvoke.mockImplementation(createMockInvokeHandler({ retranscribeResult: transcription.promise }));
      vi.useFakeTimers();
      const retry = store.handleRetryTranscription();
      await vi.advanceTimersByTimeAsync(0);
      triggerHotkeyEvent("hotkey:mode-toggle");
      await vi.advanceTimersByTimeAsync(3500);
      expect(store.modeSwitchLabel).toBe("");
      expect(store.status).toBe("transcribing");
      triggerHotkeyEvent("escape:pressed");
      expect(store.status).toBe("cancelled");
      transcription.resolvePromise({ rawText: "重送成功", transcriptionDurationMs: 350, noSpeechProbability: 0.02 });
      await retry;
      expect(mockInvoke.mock.calls.filter(([cmd]) => cmd === "paste_text")).toEqual([]);
      store.cleanup();
      vi.useRealTimers();
    });

    it("重送在切換提示期間失敗，提示到期不提早收掉錯誤畫面", async () => {
      const store = useVoiceFlowStore();
      await store.initialize();
      await setupFailedTranscription(store);
      const transcription = createDeferredPromise<unknown>();
      mockInvoke.mockImplementation(createMockInvokeHandler({ retranscribeResult: transcription.promise }));
      vi.useFakeTimers();
      const retry = store.handleRetryTranscription();
      await vi.advanceTimersByTimeAsync(0);
      triggerHotkeyEvent("hotkey:mode-toggle");
      await vi.advanceTimersByTimeAsync(2500);
      transcription.rejectPromise(new Error("network"));
      await retry;
      expect(store.status).toBe("error");
      await vi.advanceTimersByTimeAsync(1000);
      expect(store.modeSwitchLabel).toBe("");
      expect(store.status).toBe("error");
      store.cleanup();
      vi.useRealTimers();
    });

    it("切換模式：錄音中長按切換整理模式，錄音照常進行，再短按就停止並貼出", async () => {
      vi.useFakeTimers();
      const store = useVoiceFlowStore();
      await store.initialize();
      triggerHotkeyEvent("hotkey:toggled", { mode: "toggle", action: "start" });
      await vi.advanceTimersByTimeAsync(500);
      triggerHotkeyEvent("hotkey:mode-toggle");
      expect(store.modeSwitchLabel).toBe("voiceFlow.modeSwitched");
      await vi.advanceTimersByTimeAsync(3500);
      expect(store.modeSwitchLabel).toBe("");
      expect(store.status).toBe("recording");
      triggerHotkeyEvent("hotkey:toggled", { mode: "toggle", action: "stop" });
      await vi.advanceTimersByTimeAsync(800);
      expect(store.status).toBe("success");
      expect(mockInvoke.mock.calls.filter(([cmd]) => cmd === "stop_recording")).toHaveLength(1);
      expect(mockInvoke.mock.calls.filter(([cmd]) => cmd === "paste_text")).toHaveLength(1);
      store.cleanup();
      vi.useRealTimers();
    });

    it("重送整理中長按切換整理模式，提示到期時狀態仍是整理中", async () => {
      const store = useVoiceFlowStore();
      await store.initialize();
      await setupFailedTranscription(store);
      const enhancement = createDeferredPromise<{ text: string; usage: null }>();
      mockEnhanceText.mockReturnValueOnce(enhancement.promise);
      mockInvoke.mockImplementation(createMockInvokeHandler({
        retranscribeResult: { rawText: "這是一段要送去整理的重送文字內容", transcriptionDurationMs: 350, noSpeechProbability: 0.02 },
      }));
      vi.useFakeTimers();
      const retry = store.handleRetryTranscription();
      await vi.advanceTimersByTimeAsync(0);
      expect(store.status).toBe("enhancing");
      triggerHotkeyEvent("hotkey:mode-toggle");
      await vi.advanceTimersByTimeAsync(3500);
      expect(store.status).toBe("enhancing");
      enhancement.resolvePromise({ text: "整理好的重送文字", usage: null });
      await retry;
      store.cleanup();
      vi.useRealTimers();
    });

    it("按住模式：按兩下切換整理模式取消這輪後，馬上可以再錄", async () => {
      vi.useFakeTimers();
      const store = useVoiceFlowStore();
      await store.initialize();
      const starts = () => mockInvoke.mock.calls.filter(([cmd]) => cmd === "start_recording").length;
      triggerHotkeyEvent("hotkey:pressed");
      await vi.advanceTimersByTimeAsync(100);
      triggerHotkeyEvent("hotkey:released");
      await vi.advanceTimersByTimeAsync(50);
      triggerHotkeyEvent("hotkey:mode-toggle");
      await vi.advanceTimersByTimeAsync(100);
      expect(store.modeSwitchLabel).toBe("voiceFlow.modeSwitched");
      expect(mockInvoke.mock.calls.some(([cmd]) => cmd === "transcribe_audio")).toBe(false);
      triggerHotkeyEvent("hotkey:pressed");
      await vi.advanceTimersByTimeAsync(3500);
      expect(starts()).toBe(2);
      expect(store.status).toBe("recording");
      store.cleanup();
      vi.useRealTimers();
    });

    it("按住模式：按兩下取消後麥克風才啟動完，不會停在錄音中，之後照樣能錄", async () => {
      vi.useFakeTimers();
      const store = useVoiceFlowStore();
      await store.initialize();
      const microphone = createDeferredPromise<undefined>();
      const base = createMockInvokeHandler({});
      let startCount = 0;
      mockInvoke.mockImplementation(async (cmd: string) => (cmd === "start_recording" && startCount++ === 0 ? microphone.promise : base(cmd)));
      triggerHotkeyEvent("hotkey:pressed");
      await vi.advanceTimersByTimeAsync(100);
      triggerHotkeyEvent("hotkey:released");
      await vi.advanceTimersByTimeAsync(150);
      triggerHotkeyEvent("hotkey:mode-toggle");
      await vi.advanceTimersByTimeAsync(100);
      microphone.resolvePromise(undefined);
      await vi.advanceTimersByTimeAsync(5000);
      expect(store.status).toBe("idle");

      triggerHotkeyEvent("hotkey:pressed");
      await vi.advanceTimersByTimeAsync(100);
      expect(store.status).toBe("recording");
      store.cleanup();
      vi.useRealTimers();
    });

    /** 重送還沒回來時按住錄新一輪，麥克風也還沒啟動完。 */
    async function recordDuringRetryWithSlowMicrophone(store: ReturnType<typeof useVoiceFlowStore>) {
      await setupFailedTranscription(store);
      vi.useFakeTimers();
      const microphone = createDeferredPromise<undefined>();
      const retryResult = createDeferredPromise<unknown>();
      const base = createMockInvokeHandler({});
      mockInvoke.mockClear();
      mockInvoke.mockImplementation(async (cmd: string) => {
        if (cmd === "start_recording") return microphone.promise;
        if (cmd === "retranscribe_from_file") return retryResult.promise;
        return base(cmd);
      });
      const retry = store.handleRetryTranscription();
      await vi.advanceTimersByTimeAsync(0);
      triggerHotkeyEvent("hotkey:pressed");
      await vi.advanceTimersByTimeAsync(100);
      const finishRetry = async () => {
        retryResult.resolvePromise({ rawText: "舊的重送", transcriptionDurationMs: 300, noSpeechProbability: 0.01 });
        await retry;
      };
      return { microphone, finishRetry };
    }

    it.each(["還按著", "剛放開"])("重送途中錄新一輪，麥克風還沒啟動完、快捷鍵%s就按 ESC：要關掉麥克風", async (key) => {
      const store = useVoiceFlowStore();
      await store.initialize();
      const { microphone, finishRetry } = await recordDuringRetryWithSlowMicrophone(store);
      if (key === "剛放開") triggerHotkeyEvent("hotkey:released");
      triggerHotkeyEvent("escape:pressed");
      microphone.resolvePromise(undefined);
      await finishRetry();
      await vi.advanceTimersByTimeAsync(5000);
      expect(mockInvoke).toHaveBeenCalledWith("stop_recording");
      expect(mockInvoke).not.toHaveBeenCalledWith("paste_text", expect.anything());
      expect(store.status).toBe("idle");
      store.cleanup();
      vi.useRealTimers();
    });

    it.each(["成功", "失敗"])("重送途中按兩下切換模式，麥克風晚到的%s不會讓畫面停在轉錄中", async (late) => {
      const store = useVoiceFlowStore();
      await store.initialize();
      const { microphone, finishRetry } = await recordDuringRetryWithSlowMicrophone(store);
      triggerHotkeyEvent("hotkey:released");
      await vi.advanceTimersByTimeAsync(150);
      triggerHotkeyEvent("hotkey:mode-toggle");
      await vi.advanceTimersByTimeAsync(100);
      if (late === "成功") microphone.resolvePromise(undefined);
      else microphone.rejectPromise(new Error("microphone failed"));
      await finishRetry();
      await vi.advanceTimersByTimeAsync(7000);
      expect(store.status).toBe("idle");
      expect(store.modeSwitchLabel).toBe("");
      store.cleanup();
      vi.useRealTimers();
    });

    it("切換模式後馬上錄音，提示到期時狀態仍是錄音中", async () => {
      vi.useFakeTimers();
      const store = useVoiceFlowStore();
      await store.initialize();
      triggerHotkeyEvent("hotkey:mode-toggle");
      await vi.advanceTimersByTimeAsync(1000);
      triggerHotkeyEvent("hotkey:toggled", { mode: "toggle", action: "start" });
      await vi.advanceTimersByTimeAsync(2500);
      expect(store.modeSwitchLabel).toBe("");
      expect(store.status).toBe("recording");
      store.cleanup();
      vi.useRealTimers();
    });

    it.each(["成功", "失敗"])("重送文字貼到一半就錄新一輪，舊貼上%s後新一輪仍在錄、放開照樣停得下來", async (late) => {
      mockSettingsState.isSmartDictionaryEnabled = true;
      const store = useVoiceFlowStore();
      await store.initialize();
      await setupFailedTranscription(store);
      const paste = createDeferredPromise<undefined>();
      const base = createMockInvokeHandler({
        retranscribeResult: { rawText: "重送成功", transcriptionDurationMs: 350, noSpeechProbability: 0.02 },
      });
      let pasteCount = 0;
      mockInvoke.mockImplementation(async (cmd: string) => (cmd === "paste_text" && pasteCount++ === 0 ? paste.promise : base(cmd)));
      const retry = store.handleRetryTranscription();
      await vi.waitFor(() => expect(pasteCount).toBe(1));
      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => expect(store.status).toBe("recording"));
      if (late === "成功") paste.resolvePromise(undefined);
      else paste.rejectPromise(new Error("paste failed"));
      await retry;
      expect(store.status).toBe("recording");
      expect(mockInvoke).not.toHaveBeenCalledWith("start_correction_monitor");

      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => expect(store.status).toBe("success"));
      expect(pasteCount).toBe(2);
      store.cleanup();
    });

    it("重送等金鑰時錄新一輪，舊的讀到空金鑰不打斷新錄音", async () => {
      const store = useVoiceFlowStore();
      await store.initialize();
      await setupFailedTranscription(store);
      const key = createDeferredPromise<string>();
      mockReadApiKeyForRequest.mockImplementationOnce(() => key.promise);
      const retry = store.handleRetryTranscription();
      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => expect(store.status).toBe("recording"));
      key.resolvePromise("");
      await retry;
      expect(store.status).toBe("recording");
      store.cleanup();
    });

    it("[P0] 重送成功應呼叫 retranscribe_from_file、paste_text，並更新 DB", async () => {
      const store = useVoiceFlowStore();
      await store.initialize();

      await setupFailedTranscription(store);
      expect(store.canRetry).toBe(true);

      // 重新設定 mock 讓重送成功
      mockInvoke.mockImplementation(
        createMockInvokeHandler({
          retranscribeResult: {
            rawText: "重送成功的文字",
            transcriptionDurationMs: 350,
            noSpeechProbability: 0.02,
          },
        }),
      );

      await store.handleRetryTranscription();

      expect(mockInvoke).toHaveBeenCalledWith(
        "retranscribe_from_file",
        expect.objectContaining({
          filePath: "/mock/recordings/test.wav",
          apiKey: "test-api-key-123",
        }),
      );

      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("paste_text", {
          text: "重送成功的文字",
          restoreClipboard: false,
        });
      });

      expect(store.status).toBe("success");
      expect(store.canRetry).toBe(false);

      // DB 應被 UPDATE
      await vi.waitFor(() => {
        expect(mockUpdateTranscriptionOnRetrySuccess).toHaveBeenCalledTimes(1);
      });
      const updateParams =
        mockUpdateTranscriptionOnRetrySuccess.mock.calls[0][0];
      expect(updateParams.rawText).toBe("重送成功的文字");
      expect(updateParams.processedText).toBeNull();
    });

    it("[P1] #83 重送成功進 AI 整理 → 整理選項帶有效語言", async () => {
      mockSettingsState.selectedTranscriptionLocale = "en";
      const store = useVoiceFlowStore();
      await store.initialize();

      await setupFailedTranscription(store);

      mockVocabularyState.getWhisperTermList.mockResolvedValue(["WhisperOnly"]);
      mockVocabularyState.getAiTermList.mockResolvedValue(["AiOnly"]);
      const longText = "這是一段超過十個字的重送轉錄文字內容";
      mockInvoke.mockImplementation(
        createMockInvokeHandler({
          retranscribeResult: {
            rawText: longText,
            transcriptionDurationMs: 350,
            noSpeechProbability: 0.02,
          },
        }),
      );

      await store.handleRetryTranscription();

      await vi.waitFor(() => {
        expect(mockEnhanceText).toHaveBeenCalledWith(
          longText,
          expect.any(Function),
          expect.objectContaining({ transcriptLocale: "en", promptLocale: "ja" }),
        );
      });
      expect(mockVocabularyState.getWhisperTermList).toHaveBeenCalledWith(false);
      expect(mockVocabularyState.getAiTermList).toHaveBeenCalledWith(longText);
      expect(mockInvoke).toHaveBeenCalledWith("retranscribe_from_file", expect.objectContaining({ vocabularyTermList: ["WhisperOnly"] }));
      expect(mockEnhanceText).toHaveBeenCalledWith(longText, expect.any(Function), expect.objectContaining({ vocabularyTermList: ["AiOnly"] }));
    });

    it("重送進 AI 整理：開關開也不讀畫面、不帶畫面文字（v0.22 AC 4）", async () => {
      mockSettingsState.isScreenContextEnabled = true;
      try {
        const store = useVoiceFlowStore();
        await store.initialize();
        await setupFailedTranscription(store);
        const longText = "這是一段超過十個字的重送轉錄文字內容";
        const base = createMockInvokeHandler({
          retranscribeResult: { rawText: longText, transcriptionDurationMs: 350, noSpeechProbability: 0.02 },
        });
        mockInvoke.mockImplementation(async (cmd: string, args?: unknown) => {
          if (cmd === "read_window_context") return "SCREEN-MARK";
          return base(cmd, args);
        });
        mockInvoke.mockClear();
        await store.handleRetryTranscription();
        await vi.waitFor(() => expect(mockEnhanceText).toHaveBeenCalled());
        expect(mockInvoke.mock.calls.some(([cmd]) => cmd === "read_window_context")).toBe(false);
        const options = mockEnhanceText.mock.calls.at(-1)![2] as { screenContext?: string };
        expect(options.screenContext).toBeUndefined();
      } finally {
        mockSettingsState.isScreenContextEnabled = false;
      }
    });

    it("[P0] 重送失敗（空轉錄）不再提供重送按鈕", async () => {
      const store = useVoiceFlowStore();
      await store.initialize();

      await setupFailedTranscription(store);
      expect(store.canRetry).toBe(true);

      // 重送也回傳空白
      mockInvoke.mockImplementation(
        createMockInvokeHandler({
          retranscribeResult: {
            rawText: "",
            transcriptionDurationMs: 300,
            noSpeechProbability: 0.98,
          },
        }),
      );

      await store.handleRetryTranscription();

      expect(store.status).toBe("error");
      expect(store.message).toBe("voiceFlow.retryFailed");
      expect(store.canRetry).toBe(false);
    });

    it("[P0] 錄音太短不啟用重送", async () => {
      mockInvoke.mockImplementation(
        createMockInvokeHandler({
          stopRecordingResult: { recordingDurationMs: 100 },
        }),
      );

      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });

      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => {
        expect(store.status).toBe("error");
      });

      expect(store.canRetry).toBe(false);
    });

    it("[P0] canRetry 在非 error 狀態下應為 false", async () => {
      const store = useVoiceFlowStore();
      await store.initialize();

      // idle 狀態
      expect(store.canRetry).toBe(false);

      // recording 狀態
      store.transitionTo("recording");
      expect(store.canRetry).toBe(false);
    });

    it("[P0] 新錄音開始時應重置重送狀態", async () => {
      const store = useVoiceFlowStore();
      await store.initialize();

      await setupFailedTranscription(store);
      expect(store.canRetry).toBe(true);

      // 重新設定 mock 讓新錄音正常
      mockInvoke.mockImplementation(createMockInvokeHandler());

      // 開始新錄音
      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(store.status).toBe("recording");
      });

      // canRetry 應被重置
      expect(store.canRetry).toBe(false);
    });

    it("[P0] API 錯誤失敗後 canRetry 應為 true", async () => {
      mockInvoke.mockImplementation(
        createMockInvokeHandler({
          transcribeError: new Error("Groq API error (500)"),
        }),
      );

      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });

      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => {
        expect(store.status).toBe("error");
      });

      expect(store.canRetry).toBe(true);
    });

    it("[P0] 重送 API 錯誤不再提供重送按鈕", async () => {
      const store = useVoiceFlowStore();
      await store.initialize();

      await setupFailedTranscription(store);
      expect(store.canRetry).toBe(true);

      // 重送也拋出錯誤
      mockInvoke.mockImplementation(
        createMockInvokeHandler({
          retranscribeError: new Error("Groq API error (503)"),
        }),
      );

      await store.handleRetryTranscription();

      expect(store.status).toBe("error");
      expect(store.message).toBe("voiceFlow.retryFailed");
      expect(store.canRetry).toBe(false);
    });

    it("重送遇到 429：說明額度用完，並更新那筆記錄的失敗原因", async () => {
      const store = useVoiceFlowStore();
      await store.initialize();
      await setupFailedTranscription(store);
      mockInvoke.mockImplementation(createMockInvokeHandler({
        retranscribeError: 'Groq API returned error (429): {"retryAfter":"864"}' as unknown as Error,
      }));
      await store.handleRetryTranscription();
      expect(store.message).toBe("errors.transcription.rateLimitedWait");
      expect(mockUpdateTranscriptionFailure).toHaveBeenCalledWith(expect.any(String), { kind: "rate_limited", status: 429 });
    });

    it("重送有送出但還是空白：再記一筆語音用量", async () => {
      const store = useVoiceFlowStore();
      await store.initialize();
      await setupFailedTranscription(store);
      await vi.waitFor(() => expect(mockAddApiUsage).toHaveBeenCalledTimes(1));
      mockInvoke.mockImplementation(createMockInvokeHandler({
        retranscribeResult: { rawText: "", transcriptionDurationMs: 280, noSpeechProbability: 1, sentAudioDurationMs: 4200 },
      }));
      await store.handleRetryTranscription();
      expect(mockAddApiUsage).toHaveBeenCalledTimes(2);
    });
  });

  describe("Groq 額度用完", () => {
    const RATE_LIMITED = 'Groq API returned error (429): {"limitRequests":"100","remainingRequests":"0","retryAfter":"864"}';

    async function failWith(message: string) {
      const store = useVoiceFlowStore();
      await store.initialize();
      mockInvoke.mockImplementation(createMockInvokeHandler({ transcribeError: message as unknown as Error }));
      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => expect(mockInvoke).toHaveBeenCalledWith("start_recording", { deviceName: "" }));
      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => expect(store.status).toBe("error"));
      await vi.waitFor(() => expect(mockAddTranscription).toHaveBeenCalled());
      await Promise.resolve();
      await Promise.resolve();
      return store;
    }

    it("[P0] 失敗記錄存好後，提示框仍顯示額度原因，不換成「到記錄重試」", async () => {
      const store = await failWith(RATE_LIMITED);
      expect(store.message).toBe("errors.transcription.rateLimitedWait");
      expect(store.isRetryInRecordsHintVisible).toBe(false);
    });

    it("[P0] 其他錯誤照舊提示到記錄重試（對照）", async () => {
      const store = await failWith("Groq API returned error (503): x");
      await vi.waitFor(() => expect(store.isRetryInRecordsHintVisible).toBe(true));
    });

    it("[P0] 失敗記錄只存種類與 HTTP 狀態", async () => {
      await failWith(RATE_LIMITED);
      const record = mockAddTranscription.mock.calls[0][0];
      expect(record.failure).toEqual({ kind: "rate_limited", status: 429 });
      expect(JSON.stringify(record)).not.toContain("remainingRequests");
    });

    it("[P0] 請求有送出但沒聽到聲音，仍記一筆語音用量；本機判定沒聲音則不記", async () => {
      for (const [sentAudioDurationMs, expected] of [[4200, 1], [0, 0]]) {
        mockAddApiUsage.mockClear();
        mockAddTranscription.mockClear();
        setActivePinia(createPinia());
        const store = useVoiceFlowStore();
        await store.initialize();
        mockInvoke.mockImplementation(createMockInvokeHandler({
          transcribeResult: { rawText: "", transcriptionDurationMs: 280, noSpeechProbability: 1, sentAudioDurationMs },
        }));
        triggerHotkeyEvent("hotkey:pressed");
        await vi.waitFor(() => expect(mockInvoke).toHaveBeenCalledWith("start_recording", { deviceName: "" }));
        triggerHotkeyEvent("hotkey:released");
        await vi.waitFor(() => expect(store.status).toBe("error"));
        await vi.waitFor(() => expect(mockAddTranscription).toHaveBeenCalled());
        await new Promise((resolve) => setTimeout(resolve, 0));
        expect(mockAddApiUsage.mock.calls.filter(([u]) => u.apiType === "whisper")).toHaveLength(expected);
      }
    });
  });

  describe("音效回饋", () => {
    it("開始錄音時應呼叫 play_start_sound", async () => {
      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });
      expect(mockInvoke).toHaveBeenCalledWith("play_start_sound");
    });

    it("結束錄音時應呼叫 play_stop_sound", async () => {
      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });

      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("play_stop_sound");
      });
    });

    it("play_start_sound 失敗不應影響錄音流程", async () => {
      mockInvoke.mockImplementation(async (cmd: string) => {
        if (cmd === "play_start_sound")
          throw new Error("sound playback failed");
        return createMockInvokeHandler()(cmd);
      });

      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(store.status).toBe("recording");
      });

      expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
        deviceName: "",
      });
    });

    it("play_stop_sound 失敗不應影響轉錄流程", async () => {
      mockInvoke.mockImplementation(async (cmd: string) => {
        if (cmd === "play_stop_sound") throw new Error("sound playback failed");
        return createMockInvokeHandler()(cmd);
      });

      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });

      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("paste_text", {
          text: "測試轉錄",
          restoreClipboard: false,
        });
      });

      // 選取偵測後備（250ms）拉長了貼上→success 的時序，改用 waitFor 斷言終態
      await vi.waitFor(() => {
        expect(store.status).toBe("success");
      });
    });

    it("音效停用時不應呼叫 play_start_sound", async () => {
      mockSettingsState.isSoundEffectsEnabled = false;
      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });
      expect(mockInvoke).not.toHaveBeenCalledWith("play_start_sound");
    });

    it("音效停用時不應呼叫 play_stop_sound", async () => {
      mockSettingsState.isSoundEffectsEnabled = false;
      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });

      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("paste_text", {
          text: "測試轉錄",
          restoreClipboard: false,
        });
      });
      expect(mockInvoke).not.toHaveBeenCalledWith("play_stop_sound");
    });
  });
  // gh-88／gh-70：Windows HUD 每次顯示後重新拉到最上層（show 之後、失敗不擋錄音、非 Windows 不呼叫）
  describe("Windows HUD 最上層重設", () => {
    const WINDOWS_UA =
      "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36 Edg/130.0.0.0";
    let order: string[];
    let hud: {
      show: ReturnType<typeof vi.fn>;
      hide: ReturnType<typeof vi.fn>;
      setIgnoreCursorEvents: ReturnType<typeof vi.fn>;
    };
    const defaultWindowImpl = mockGetCurrentWindow.getMockImplementation();

    function useWindows() {
      Object.defineProperty(navigator, "userAgent", {
        value: WINDOWS_UA,
        configurable: true,
      });
    }

    function stubTopmost(result: () => Promise<unknown>) {
      const base = createMockInvokeHandler();
      mockInvoke.mockImplementation(async (cmd: string, args?: unknown) => {
        if (cmd === "reassert_hud_topmost") {
          order.push("reassert");
          return result();
        }
        return base(cmd, args);
      });
    }

    // 下一次 show 卡住直到 release()：用來確認重設是在 show 完成之後才呼叫
    function holdNextShow(): () => void {
      let release!: () => void;
      const gate = new Promise<void>((r) => (release = r));
      hud.show.mockImplementationOnce(async () => {
        order.push("show-start");
        await gate;
        order.push("show");
      });
      return release;
    }

    const settle = () => new Promise((r) => setTimeout(r, 20));
    const reassertCount = () => order.filter((e) => e === "reassert").length;

    beforeEach(() => {
      order = [];
      hud = {
        show: vi.fn(async () => {
          order.push("show");
        }),
        hide: vi.fn().mockResolvedValue(undefined),
        setIgnoreCursorEvents: vi.fn(async () => {
          order.push("ignore");
        }),
      };
      mockGetCurrentWindow.mockImplementation(() => hud);
    });

    afterEach(() => {
      mockGetCurrentWindow.mockImplementation(defaultWindowImpl!);
      delete (navigator as unknown as { userAgent?: string }).userAgent;
    });

    it("[P1] Windows：開始錄音顯示 HUD → show 之後重設最上層", async () => {
      useWindows();
      stubTopmost(async () => undefined);
      const store = useVoiceFlowStore();
      await store.initialize();
      const releaseShow = holdNextShow();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(order).toContain("show-start");
      });
      await settle();
      expect(reassertCount()).toBe(0);

      releaseShow();
      await vi.waitFor(() => {
        expect(order).toContain("ignore");
      });
      expect(order).toEqual(["show-start", "show", "reassert", "ignore"]);
    });

    it("[P1] 非 Windows：不呼叫重設", async () => {
      stubTopmost(async () => undefined);
      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });

      await vi.waitFor(() => {
        expect(order).toContain("ignore");
      });
      expect(order).not.toContain("reassert");
    });

    it("[P1] Windows：重設失敗 → 錄音照常", async () => {
      useWindows();
      stubTopmost(async () => {
        throw new Error("SetWindowPos failed");
      });
      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });

      await vi.waitFor(() => {
        expect(order).toContain("ignore");
      });
      expect(order).toContain("reassert");
      expect(store.status).toBe("recording");
    });

    it("[P1] Windows：學到新詞重新顯示 HUD → show 之後重設最上層", async () => {
      useWindows();
      mockSettingsState.isSmartDictionaryEnabled = true;
      stubTopmost(async () => undefined);
      vi.mocked(analyzeCorrections).mockResolvedValueOnce({
        suggestedTermList: ["測試專錄"],
        usage: null,
      } as never);
      mockVocabularyState.recordCorrections.mockResolvedValueOnce(["測試專錄"]);
      const store = useVoiceFlowStore();
      await store.initialize();

      triggerHotkeyEvent("hotkey:pressed");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_recording", {
          deviceName: "",
        });
      });
      triggerHotkeyEvent("hotkey:released");
      await vi.waitFor(() => {
        expect(mockInvoke).toHaveBeenCalledWith("start_correction_monitor");
        expect(listenerCallbackMap.has("correction-monitor:result")).toBe(true);
      });

      const base = createMockInvokeHandler();
      mockInvoke.mockImplementation(async (cmd: string, args?: unknown) => {
        if (cmd === "reassert_hud_topmost") {
          order.push("reassert");
          return undefined;
        }
        if (cmd === "read_focused_text_field") return "測試專錄";
        return base(cmd, args);
      });
      order.length = 0;
      const releaseShow = holdNextShow();
      triggerHotkeyEvent("correction-monitor:result", {
        anyKeyPressed: true,
        enterPressed: false,
      });

      await vi.waitFor(() => {
        expect(order).toContain("show-start");
      });
      await settle();
      expect(reassertCount()).toBe(0);

      releaseShow();
      await vi.waitFor(() => {
        expect(order).toContain("ignore");
      });
      expect(order).toEqual(["show-start", "show", "reassert", "ignore"]);
      expect(hud.setIgnoreCursorEvents).toHaveBeenLastCalledWith(true);
    });

    it.each(["存檔失敗", "轉錄失敗"])("上一段學到新詞的通知晚到時，這一段%s的按鈕仍按得到", async (failure) => {
      mockSettingsState.isSmartDictionaryEnabled = true;
      const analysis = createDeferredPromise<never>();
      vi.mocked(analyzeCorrections).mockReturnValueOnce(analysis.promise);
      mockVocabularyState.recordCorrections.mockResolvedValueOnce(["測試專錄"]);
      const store = useVoiceFlowStore();
      await store.initialize();
      const record = async () => {
        triggerHotkeyEvent("hotkey:pressed");
        await vi.waitFor(() => expect(store.status).toBe("recording"));
        triggerHotkeyEvent("hotkey:released");
      };
      const base = createMockInvokeHandler();
      mockInvoke.mockImplementation(async (cmd: string) => (cmd === "read_focused_text_field" ? "測試專錄" : base(cmd)));
      await record();
      await vi.waitFor(() => expect(listenerCallbackMap.has("correction-monitor:result")).toBe(true));
      triggerHotkeyEvent("correction-monitor:result", { anyKeyPressed: true, enterPressed: false });
      await vi.waitFor(() => expect(analyzeCorrections).toHaveBeenCalled());

      const failedCommand = failure === "存檔失敗" ? "save_recording_file" : "transcribe_audio";
      mockInvoke.mockImplementation(async (cmd: string) => { if (cmd === failedCommand) throw new Error("failed"); return base(cmd); });
      await record();
      await vi.waitFor(() => expect(store.status).toBe("error"));
      await vi.waitFor(() => expect(hud.setIgnoreCursorEvents).toHaveBeenLastCalledWith(false));

      analysis.resolvePromise({ suggestedTermList: ["測試專錄"], usage: null } as never);
      await vi.waitFor(() => expect(mockEmit).toHaveBeenCalledWith("vocabulary:learned", expect.anything()));
      await settle();
      expect(store.status).toBe("error");
      expect(hud.setIgnoreCursorEvents).toHaveBeenLastCalledWith(false);
      store.cleanup();
    });
  });
});
