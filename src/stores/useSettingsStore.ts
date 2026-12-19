import { toast } from "vue-sonner";
import { defineStore } from "pinia";
import { ref, computed } from "vue";
import { invoke } from "@tauri-apps/api/core";
import { load } from "@tauri-apps/plugin-store";
import { getDatabase } from "../lib/database";
import { ApiKeyReadError } from "../lib/apiKeyError";
import type { TriggerMode } from "../types";
import {
  type HotkeyConfig,
  type TriggerKey,
  type CustomTriggerKey,
  type ComboTriggerKey,
  type ChordTriggerKey,
  type PromptMode,
  PROMPT_MODE_VALUES,
  type ThemeMode,
  isCustomTriggerKey,
  isComboTriggerKey,
  isChordTriggerKey,
  isRecordedTriggerKey,
  isPresetTriggerKey,
} from "../types/settings";
import {
  getKeyDisplayName,
  getComboTriggerKeyDisplayName,
  getChordTriggerKeyDisplayName,
  getDomCodeByKeycode,
  getPlatformKeycode,
  isPresetEquivalentKey,
  getDangerousKeyWarning,
  getEscapeReservedMessage,
} from "../lib/keycodeMap";
import {
  extractErrorMessage,
  getHotkeyRecordingTimeoutMessage,
  getHotkeyUnsupportedKeyMessage,
  getHotkeyPresetHint,
} from "../lib/errorUtils";
import { captureError } from "../lib/sentry";
import { openLogFolder, setFileLoggingEnabled } from "../lib/logger";
import { getDefaultSystemPrompt } from "../lib/enhancer";
import { LLM_PROVIDER_LIST } from "../lib/llmProvider";
import {
  type PromptLocale,
  getAutoLanguagePrompt,
  getMinimalPromptForLocale,
  getPromptForModeAndLocale,
  isKnownDefaultPrompt,
} from "../i18n/prompts";
import i18n from "../i18n";
import {
  type SupportedLocale,
  type TranscriptionLocale,
  FALLBACK_LOCALE,
  detectSystemLocale,
  getHtmlLangForLocale,
  getWhisperCodeForTranscriptionLocale,
} from "../i18n/languageConfig";
import { emitEvent, SETTINGS_UPDATED } from "../composables/useTauriEvents";
import type { SettingsKey, SettingsUpdatedPayload } from "../types/events";
import { applyTheme, DEFAULT_THEME_MODE, isThemeMode } from "../lib/theme";
import {
  DEFAULT_LLM_MODEL_ID,
  DEFAULT_LLM_PROVIDER_ID,
  DEFAULT_WHISPER_MODEL_ID,
  getEffectiveLlmModelId,
  getEffectiveWhisperModelId,
  getDefaultModelIdForProvider,
  findLlmModelConfig,
  type LlmModelId,
  type LlmProviderId,
  type WhisperModelId,
} from "../lib/modelRegistry";

declare const __APP_VERSION__: string;

const STORE_NAME = "settings.json";

export const DEFAULT_ENHANCEMENT_THRESHOLD_ENABLED = false;
export const DEFAULT_ENHANCEMENT_THRESHOLD_CHAR_COUNT = 10;
export const DEFAULT_MUTE_ON_RECORDING = true;
const DEFAULT_SCREEN_CONTEXT_ENABLED = false; // v0.22：參考前景視窗文字，預設關（只在 Mac 提供）
const DEFAULT_SMART_DICTIONARY_ENABLED = navigator.userAgent.includes("Mac"); // macOS only — Windows 尚未支援 text field 讀取
const DEFAULT_SOUND_EFFECTS_ENABLED = true;
const DEFAULT_PROMPT_MODE: PromptMode = "minimal";
const DEFAULT_RECORDING_AUTO_CLEANUP_ENABLED = false;
const DEFAULT_RECORDING_AUTO_CLEANUP_DAYS = 7;
const DEFAULT_DEBUG_LOG_ENABLED = false;
const DEFAULT_COPY_TRANSCRIPTION_TO_CLIPBOARD = true;
const DEFAULT_HIDE_DOCK_ICON = false;
const DEFAULT_START_HIDDEN = false;
const IS_MACOS = navigator.userAgent.includes("Mac");

type CancelKey = ComboTriggerKey["combo"];
const DEFAULT_CANCEL_KEY: CancelKey = { keycode: getPlatformKeycode("Escape")!, modifiers: [] };

function getPrimaryKey(key: TriggerKey) {
  if (isCustomTriggerKey(key)) return key.custom.keycode;
  if (isComboTriggerKey(key)) return key.combo.keycode;
}

function showCancelReset() {
  toast.warning(i18n.global.t("settings.hotkey.cancelReset"), { duration: Infinity, closeButton: true });
}

function getDefaultTriggerKey(): TriggerKey {
  const isMac = navigator.userAgent.includes("Mac");
  return isMac ? "fn" : "rightAlt";
}

const PRESET_KEY_DISPLAY_NAMES: Record<string, string> = {
  fn: "Fn",
  option: "Option (⌥)",
  rightOption: "Right Option (⌥)",
  command: "Command (⌘)",
  rightAlt: "Right Alt",
  leftAlt: "Left Alt",
  control: "Control (⌃)",
  rightControl: "Right Control",
  shift: "Shift (⇧)",
};

export const useSettingsStore = defineStore("settings", () => {
  const cancelKey = ref<CancelKey>(DEFAULT_CANCEL_KEY);
  const hotkeyConfig = ref<HotkeyConfig | null>(null);
  const triggerMode = computed<TriggerMode>(
    () => hotkeyConfig.value?.triggerMode ?? "hold",
  );
  const apiKey = ref<string>("");
  const hasApiKey = computed(() => apiKey.value !== "");
  const aiPrompt = ref<string>(getDefaultSystemPrompt());
  const promptMode = ref<PromptMode>(DEFAULT_PROMPT_MODE);
  const showPromptUpgradeNotice = ref(false);
  const migrationNoticePending = ref(false);
  const onboardingState = ref("pending");
  const isAutoStartEnabled = ref(false);
  const autoStartHint = ref("");
  const isEnhancementThresholdEnabled = ref(
    DEFAULT_ENHANCEMENT_THRESHOLD_ENABLED,
  );
  const enhancementThresholdCharCount = ref(
    DEFAULT_ENHANCEMENT_THRESHOLD_CHAR_COUNT,
  );
  const selectedLlmProviderId = ref<LlmProviderId>(DEFAULT_LLM_PROVIDER_ID);
  // 側欄狀態區顯示目前整理服務（views 不可直接 import lib）
  const llmProviderDisplayName = computed(
    () =>
      LLM_PROVIDER_LIST.find((p) => p.id === selectedLlmProviderId.value)
        ?.displayName ?? selectedLlmProviderId.value,
  );
  const selectedLlmModelId = ref<LlmModelId>(DEFAULT_LLM_MODEL_ID);
  const selectedWhisperModelId = ref<WhisperModelId>(DEFAULT_WHISPER_MODEL_ID);
  const openaiApiKey = ref<string>("");
  const anthropicApiKey = ref<string>("");
  const geminiApiKey = ref<string>("");
  const providerKeyRefs = { groq: apiKey, openai: openaiApiKey, anthropic: anthropicApiKey, gemini: geminiApiKey };
  const keychainReadErrors = ref<Partial<Record<LlmProviderId, string>>>({});
  const keychainConflictNoticePending = ref(false);
  const usesICloudKeychain = IS_MACOS;

  async function refreshProviderKey(provider: LlmProviderId) {
    if (!IS_MACOS) {
      const store = await load(STORE_NAME);
      providerKeyRefs[provider].value = (await store.get<string>(`${provider}ApiKey`))?.trim() ?? "";
      return;
    }
    try {
      const result = await invoke<
        { status: "available"; value: string } | { status: "missing" } | { status: "error"; code: number }
      >("get_api_key", { provider });
      providerKeyRefs[provider].value = result.status === "available" ? result.value : "";
      if (result.status === "error") {
        keychainReadErrors.value[provider] = String(result.code);
      } else {
        delete keychainReadErrors.value[provider];
      }
    } catch {
      // IPC 失敗也不能沿用上一次讀取的金鑰。
      providerKeyRefs[provider].value = "";
      keychainReadErrors.value[provider] = "IPC";
    }
  }

  async function refreshAllApiKeys() {
    for (const provider of Object.keys(providerKeyRefs) as LlmProviderId[]) {
      await refreshProviderKey(provider);
    }
    if (IS_MACOS) {
      const store = await load(STORE_NAME);
      keychainConflictNoticePending.value = await store.get<boolean>("keychainConflictNoticePending") === true;
    }
  }

  async function consumeKeychainConflictNotice() {
    const store = await load(STORE_NAME);
    await store.delete("keychainConflictNoticePending");
    try {
      await store.save();
      keychainConflictNoticePending.value = false;
    } catch (error) {
      await store.set("keychainConflictNoticePending", true);
      throw error;
    }
  }

  async function readApiKeyForRequest(provider: LlmProviderId = "groq"): Promise<string> {
    await refreshProviderKey(provider);
    if (keychainReadErrors.value[provider]) {
      throw new ApiKeyReadError(keychainReadErrors.value[provider]);
    }
    return providerKeyRefs[provider].value;
  }

  const hasLlmApiKey = computed(() => {
    switch (selectedLlmProviderId.value) {
      case "groq":
        return apiKey.value !== "";
      case "openai":
        return openaiApiKey.value !== "";
      case "anthropic":
        return anthropicApiKey.value !== "";
      case "gemini":
        return geminiApiKey.value !== "";
      default:
        // exhaustiveness：若 LlmProviderId 新增成員，這行會 type error
        selectedLlmProviderId.value satisfies never;
        return false;
    }
  });
  const customTriggerKey = ref<CustomTriggerKey | ComboTriggerKey | ChordTriggerKey | null>(null);
  const isMuteOnRecordingEnabled = ref<boolean>(DEFAULT_MUTE_ON_RECORDING);
  const isSmartDictionaryEnabled = ref<boolean>(
    DEFAULT_SMART_DICTIONARY_ENABLED,
  );
  const isScreenContextEnabled = ref<boolean>(DEFAULT_SCREEN_CONTEXT_ENABLED);
  const customTriggerKeyDomCode = ref<string>("");
  const selectedLocale = ref<SupportedLocale>(FALLBACK_LOCALE);
  const selectedTranscriptionLocale = ref<TranscriptionLocale>(FALLBACK_LOCALE);
  const themeMode = ref<ThemeMode>(DEFAULT_THEME_MODE);
  const isSoundEffectsEnabled = ref<boolean>(DEFAULT_SOUND_EFFECTS_ENABLED);
  const isHideDockIconEnabled = ref<boolean>(DEFAULT_HIDE_DOCK_ICON);
  // gh-76：啟動時隱藏主視窗（HUD 讀此值決定是否 show main-window）
  const isStartHiddenEnabled = ref<boolean>(DEFAULT_START_HIDDEN);
  const isRecordingAutoCleanupEnabled = ref<boolean>(
    DEFAULT_RECORDING_AUTO_CLEANUP_ENABLED,
  );
  const recordingAutoCleanupDays = ref<number>(
    DEFAULT_RECORDING_AUTO_CLEANUP_DAYS,
  );
  // 除錯記錄（Debug Log）— 與錄音清理完全獨立的設定
  const isDebugLogEnabled = ref<boolean>(DEFAULT_DEBUG_LOG_ENABLED);
  const selectedAudioInputDeviceName = ref<string>("");
  const isCopyTranscriptionToClipboardEnabled = ref<boolean>(
    DEFAULT_COPY_TRANSCRIPTION_TO_CLIPBOARD,
  );
  const isLoaded = ref(false);

  /** Resolve which prompt locale to use for prompt default (shared logic); 廣東話直接透傳（gh-74）. */
  function getEffectivePromptLocale(): PromptLocale {
    return selectedTranscriptionLocale.value === "auto"
      ? selectedLocale.value
      : selectedTranscriptionLocale.value;
  }

  function getApiKey(): string {
    return apiKey.value;
  }

  function getLlmApiKey(): string {
    switch (selectedLlmProviderId.value) {
      case "groq":
        return apiKey.value;
      case "openai":
        return openaiApiKey.value;
      case "anthropic":
        return anthropicApiKey.value;
      case "gemini":
        return geminiApiKey.value;
    }
  }

  async function syncHotkeyConfigToRust(key: TriggerKey, mode: TriggerMode) {
    try {
      await invoke("update_hotkey_config", {
        triggerKey: key,
        triggerMode: mode,
        cancelKey: cancelKey.value,
      });
    } catch (err) {
      console.error(
        "[useSettingsStore] Failed to sync hotkey config:",
        extractErrorMessage(err),
      );
      captureError(err, { source: "settings", step: "sync-hotkey" });
    }
  }

  /** 只通知「哪一類設定變了」，其他視窗收到後自己從 store 檔重讀（不經事件傳設定值）。 */
  async function emitSettingsChanged(key: SettingsKey) {
    const payload: SettingsUpdatedPayload = { key, value: null };
    await emitEvent(SETTINGS_UPDATED, payload);
  }

  async function loadSettings(isMainWindow = false) {
    if (isLoaded.value) return;

    try {
      const store = await load(STORE_NAME);
      migrationNoticePending.value = navigator.userAgent.includes("Mac") && await store.get<boolean>("migrationNoticePending") === true;
      const savedKey = await store.get<TriggerKey>("hotkeyTriggerKey");
      const savedMode = await store.get<TriggerMode>("hotkeyTriggerMode");

      // Backward-compatible key parsing: string → PresetTriggerKey, object → CustomTriggerKey
      const key = savedKey ?? getDefaultTriggerKey();
      const mode = savedMode ?? "hold";

      hotkeyConfig.value = { triggerKey: key, triggerMode: mode };

      // Load independently persisted custom/combo key
      const savedCustomKey =
        await store.get<TriggerKey>("customTriggerKey");
      const savedCustomDomCode = await store.get<string>(
        "customTriggerKeyDomCode",
      );
      if (
        savedCustomKey &&
        typeof savedCustomKey === "object" &&
        isRecordedTriggerKey(savedCustomKey)
      ) {
        customTriggerKey.value = savedCustomKey;
        customTriggerKeyDomCode.value = savedCustomDomCode ?? "";
      }

      // Load locale (first launch: detect system language, upgrade: fallback to zh-TW)
      const savedLocale = await store.get<SupportedLocale>("selectedLocale");
      if (savedLocale) {
        selectedLocale.value = savedLocale;
      } else {
        const detected = detectSystemLocale();
        selectedLocale.value = detected;
        await store.set("selectedLocale", detected);
        await store.save();
      }
      i18n.global.locale.value = selectedLocale.value;
      document.documentElement.lang = getHtmlLangForLocale(
        selectedLocale.value,
      );

      // Load transcription locale (migration: default to UI locale if missing)
      const savedTranscriptionLocale = await store.get<TranscriptionLocale>(
        "selectedTranscriptionLocale",
      );
      if (savedTranscriptionLocale) {
        selectedTranscriptionLocale.value = savedTranscriptionLocale;
      } else {
        selectedTranscriptionLocale.value = selectedLocale.value;
        await store.set("selectedTranscriptionLocale", selectedLocale.value);
        await store.save();
      }

      // Load theme mode (default: follow system)
      const savedThemeMode = await store.get<ThemeMode>("themeMode");
      themeMode.value = isThemeMode(savedThemeMode)
        ? savedThemeMode
        : DEFAULT_THEME_MODE;
      applyTheme(themeMode.value);

      // Load aiPrompt once (used by both migration and normal flow)
      const savedPrompt = await store.get<string>("aiPrompt");
      const trimmedSavedPrompt = savedPrompt?.trim() ?? "";

      // Prompt mode migration
      const savedPromptMode = await store.get<string>("promptMode");
      if (
        savedPromptMode &&
        (PROMPT_MODE_VALUES as readonly string[]).includes(savedPromptMode)
      ) {
        promptMode.value = savedPromptMode as PromptMode;
      } else if (!savedPromptMode) {
        // 舊版升級遷移
        if (!trimmedSavedPrompt || isKnownDefaultPrompt(trimmedSavedPrompt)) {
          promptMode.value = "minimal";
        } else {
          promptMode.value = "custom";
        }
        await store.set("promptMode", promptMode.value);
        await store.save();
      }

      aiPrompt.value =
        trimmedSavedPrompt ||
        getMinimalPromptForLocale(getEffectivePromptLocale());

      const savedThresholdEnabled = await store.get<boolean>(
        "enhancementThresholdEnabled",
      );
      isEnhancementThresholdEnabled.value =
        savedThresholdEnabled ?? DEFAULT_ENHANCEMENT_THRESHOLD_ENABLED;

      const savedThresholdCharCount = await store.get<number>(
        "enhancementThresholdCharCount",
      );
      enhancementThresholdCharCount.value =
        savedThresholdCharCount ?? DEFAULT_ENHANCEMENT_THRESHOLD_CHAR_COUNT;

      // LLM Provider
      const savedLlmProviderId =
        await store.get<LlmProviderId>("llmProviderId");
      selectedLlmProviderId.value = savedLlmProviderId ?? DEFAULT_LLM_PROVIDER_ID;

      // OpenAI / Anthropic API keys

      await refreshAllApiKeys();

      // LLM Model ID（含 Kimi K2 遷移）
      const savedLlmModelId = await store.get<string>("llmModelId");
      const llmMigratedFromKimiK2 = await store.get<boolean>(
        "llmMigratedFromKimiK2",
      );
      if (
        !llmMigratedFromKimiK2 &&
        savedLlmModelId === "moonshotai/kimi-k2-instruct"
      ) {
        selectedLlmModelId.value = DEFAULT_LLM_MODEL_ID;
        selectedLlmProviderId.value = "groq";
        await store.set("llmModelId", DEFAULT_LLM_MODEL_ID);
        await store.set("llmProviderId", "groq");
        await store.set("llmMigratedFromKimiK2", true);
        await store.save();
      } else {
        const effectiveLlmModelId = getEffectiveLlmModelId(
          savedLlmModelId ?? null,
        );
        selectedLlmModelId.value = effectiveLlmModelId;
      }

      // model-provider 交叉驗證：防止 key 洩漏到錯誤 provider
      const modelConfig = findLlmModelConfig(selectedLlmModelId.value);
      if (modelConfig && modelConfig.providerId !== selectedLlmProviderId.value) {
        selectedLlmModelId.value = getDefaultModelIdForProvider(
          selectedLlmProviderId.value,
        );
        await store.set("llmModelId", selectedLlmModelId.value);
        await store.save();
      }

      const savedWhisperModelId = await store.get<string>("whisperModelId");
      selectedWhisperModelId.value = getEffectiveWhisperModelId(
        savedWhisperModelId ?? null,
      );

      const savedMuteOnRecording = await store.get<boolean>("muteOnRecording");
      isMuteOnRecordingEnabled.value =
        savedMuteOnRecording ?? DEFAULT_MUTE_ON_RECORDING;

      const savedSoundEffects = await store.get<boolean>("soundEffectsEnabled");
      isSoundEffectsEnabled.value =
        savedSoundEffects ?? DEFAULT_SOUND_EFFECTS_ENABLED;

      const savedHideDockIcon = await store.get<boolean>("hideDockIcon");
      isHideDockIconEnabled.value = savedHideDockIcon ?? DEFAULT_HIDE_DOCK_ICON;

      const savedStartHidden = await store.get<boolean>("startHidden");
      isStartHiddenEnabled.value = savedStartHidden ?? DEFAULT_START_HIDDEN;

      const savedSmartDictionary = await store.get<boolean>(
        "smartDictionaryEnabled",
      );
      isSmartDictionaryEnabled.value =
        savedSmartDictionary ?? DEFAULT_SMART_DICTIONARY_ENABLED;

      isScreenContextEnabled.value =
        (await store.get<boolean>("screenContextEnabled")) ??
        DEFAULT_SCREEN_CONTEXT_ENABLED;

      const savedRecordingAutoCleanup = await store.get<boolean>(
        "recordingAutoCleanupEnabled",
      );
      isRecordingAutoCleanupEnabled.value =
        savedRecordingAutoCleanup ?? DEFAULT_RECORDING_AUTO_CLEANUP_ENABLED;

      const savedRecordingAutoCleanupDays = await store.get<number>(
        "recordingAutoCleanupDays",
      );
      recordingAutoCleanupDays.value =
        savedRecordingAutoCleanupDays ?? DEFAULT_RECORDING_AUTO_CLEANUP_DAYS;

      const savedDebugLogEnabled = await store.get<boolean>("debugLogEnabled");
      isDebugLogEnabled.value = savedDebugLogEnabled ?? DEFAULT_DEBUG_LOG_ENABLED;

      const savedAudioInputDeviceName = await store.get<string>(
        "audioInputDeviceName",
      );
      selectedAudioInputDeviceName.value = savedAudioInputDeviceName ?? "";

      const savedCopyTranscriptionToClipboard = await store.get<boolean>(
        "copyTranscriptionToClipboard",
      );
      isCopyTranscriptionToClipboardEnabled.value =
        savedCopyTranscriptionToClipboard ??
        DEFAULT_COPY_TRANSCRIPTION_TO_CLIPBOARD;

      const savedCancel = await store.get<CancelKey>("hotkeyCancelKey") ?? DEFAULT_CANCEL_KEY;
      const conflict = getPrimaryKey(key) === savedCancel.keycode;
      cancelKey.value = conflict ? DEFAULT_CANCEL_KEY : savedCancel;
      // HUD 也載入設定，只有主視窗寫回並提示。
      if (conflict && isMainWindow) {
        await store.set("hotkeyCancelKey", DEFAULT_CANCEL_KEY);
        await store.save();
        showCancelReset();
      }

      // Sync saved (or default) config to Rust on startup
      await syncHotkeyConfigToRust(key, mode);
      isLoaded.value = true;
      console.log(
        `[useSettingsStore] Settings loaded: key=${JSON.stringify(key)}, mode=${mode}`,
      );
    } catch (err) {
      console.error(
        "[useSettingsStore] loadSettings failed:",
        extractErrorMessage(err),
      );
      captureError(err, { source: "settings", step: "load" });

      // Fallback to platform defaults
      const key = getDefaultTriggerKey();
      hotkeyConfig.value = { triggerKey: key, triggerMode: "hold" };
      isEnhancementThresholdEnabled.value =
        DEFAULT_ENHANCEMENT_THRESHOLD_ENABLED;
      enhancementThresholdCharCount.value =
        DEFAULT_ENHANCEMENT_THRESHOLD_CHAR_COUNT;
      isMuteOnRecordingEnabled.value = DEFAULT_MUTE_ON_RECORDING;
      isSoundEffectsEnabled.value = DEFAULT_SOUND_EFFECTS_ENABLED;
      isHideDockIconEnabled.value = DEFAULT_HIDE_DOCK_ICON;
      isStartHiddenEnabled.value = DEFAULT_START_HIDDEN;
      isCopyTranscriptionToClipboardEnabled.value =
        DEFAULT_COPY_TRANSCRIPTION_TO_CLIPBOARD;
    }
  }

  async function clearMigrationNotice() {
    const store = await load(STORE_NAME);
    await store.set("migrationNoticePending", false);
    await store.save();
    migrationNoticePending.value = false;
  }

  function checkRecordingConflict(keycode: number | undefined, cancelCode: number) {
    if (keycode === cancelCode) {
      throw new Error(i18n.global.t("settings.hotkey.keyConflict"));
    }
  }

  async function saveCancelKey({ keycode, modifiers }: CancelKey) {
    const code = getDomCodeByKeycode(keycode);
    if (code === "Fn" || (code && isPresetEquivalentKey(code))) {
      throw new Error(i18n.global.t("settings.hotkey.primaryRequired"));
    }
    const key = hotkeyConfig.value?.triggerKey ?? getDefaultTriggerKey();
    checkRecordingConflict(getPrimaryKey(key), keycode);
    await saveHotkeyConfig(key, triggerMode.value, { keycode, modifiers });
  }

  async function saveHotkeyConfig(key: TriggerKey, mode: TriggerMode, cancel = cancelKey.value) {
    try {
      const store = await load(STORE_NAME);
      const conflict = getPrimaryKey(key) === cancel.keycode;
      const nextCancel = conflict ? DEFAULT_CANCEL_KEY : cancel;
      await store.set("hotkeyCancelKey", nextCancel);
      await store.set("hotkeyTriggerKey", key);
      await store.set("hotkeyTriggerMode", mode);
      await store.save();

      hotkeyConfig.value = { triggerKey: key, triggerMode: mode };

      cancelKey.value = nextCancel;
      if (conflict) showCancelReset();

      // Sync to Rust immediately
      await syncHotkeyConfigToRust(key, mode);

      // Broadcast settings change to all windows
      const payload: SettingsUpdatedPayload = {
        key: "hotkey",
        value: { triggerKey: key, triggerMode: mode },
      };
      await emitEvent(SETTINGS_UPDATED, payload);

      console.log(
        `[useSettingsStore] Hotkey config saved: key=${JSON.stringify(key)}, mode=${mode}`,
      );
    } catch (err) {
      console.error(
        "[useSettingsStore] saveHotkeyConfig failed:",
        extractErrorMessage(err),
      );
      captureError(err, { source: "settings", step: "save-hotkey" });
      throw err;
    }
  }

  async function saveCustomTriggerKey(
    keycode: number,
    domCode: string,
    mode: TriggerMode,
  ) {
    checkRecordingConflict(keycode, cancelKey.value.keycode);
    const customKey: CustomTriggerKey = { custom: { keycode } };
    try {
      // Persist custom key independently (survives mode switching)
      const store = await load(STORE_NAME);
      await store.set("customTriggerKey", customKey);
      await store.set("customTriggerKeyDomCode", domCode);
      await store.save();

      customTriggerKey.value = customKey;
      customTriggerKeyDomCode.value = domCode;

      // Reuse shared logic for active key + Rust sync + event broadcast
      await saveHotkeyConfig(customKey, mode);

      console.log(
        `[useSettingsStore] Custom trigger key saved: keycode=${keycode}, domCode=${domCode}, mode=${mode}`,
      );
    } catch (err) {
      console.error(
        "[useSettingsStore] saveCustomTriggerKey failed:",
        extractErrorMessage(err),
      );
      throw err;
    }
  }

  /** Combo（修飾鍵＋主鍵）與 Chord（純修飾鍵和弦，gh-30）共用同一儲存入口 */
  async function saveComboTriggerKey(
    comboKey: ComboTriggerKey | ChordTriggerKey,
    domCode: string,
    mode: TriggerMode,
  ) {
    checkRecordingConflict(getPrimaryKey(comboKey), cancelKey.value.keycode);
    try {
      const store = await load(STORE_NAME);
      await store.set("customTriggerKey", comboKey);
      await store.set("customTriggerKeyDomCode", domCode);
      await store.save();

      customTriggerKey.value = comboKey;
      customTriggerKeyDomCode.value = domCode;

      await saveHotkeyConfig(comboKey, mode);

      console.log(
        `[useSettingsStore] Combo/Chord trigger key saved: ${JSON.stringify(comboKey)}, domCode=${domCode}, mode=${mode}`,
      );
    } catch (err) {
      console.error(
        "[useSettingsStore] saveComboTriggerKey failed:",
        extractErrorMessage(err),
      );
      throw err;
    }
  }

  async function switchToPresetMode(presetKey: TriggerKey, mode: TriggerMode) {
    // Only update active key; keep customTriggerKey intact
    await saveHotkeyConfig(presetKey, mode);
  }

  async function switchToCustomMode(mode: TriggerMode) {
    if (!customTriggerKey.value) return;
    // Restore custom key as active key
    await saveHotkeyConfig(customTriggerKey.value, mode);
  }

  function getTriggerKeyDisplayName(key: TriggerKey): string {
    if (isPresetTriggerKey(key)) {
      return PRESET_KEY_DISPLAY_NAMES[key] ?? key;
    }
    if (isComboTriggerKey(key)) {
      return getComboTriggerKeyDisplayName(key);
    }
    if (isChordTriggerKey(key)) {
      return getChordTriggerKeyDisplayName(key);
    }
    if (isCustomTriggerKey(key)) {
      // For custom keys, use saved DOM code to look up display name
      if (customTriggerKeyDomCode.value) {
        return getKeyDisplayName(customTriggerKeyDomCode.value);
      }
      return i18n.global.t("settings.hotkey.customKeyDisplay", {
        keycode: key.custom.keycode,
      });
    }
    return String(key);
  }

  async function saveApiKey(key: string) {
    const trimmedKey = key.trim();
    if (trimmedKey === "") {
      throw new Error(i18n.global.t("errors.apiKeyEmpty"));
    }

    try {
      if (IS_MACOS) {
        await invoke("set_api_key", { provider: "groq", value: trimmedKey });
        delete keychainReadErrors.value.groq;
      } else {
        const store = await load(STORE_NAME);
        await store.set("groqApiKey", trimmedKey);
        await store.save();
      }
      apiKey.value = trimmedKey;

      const payload: SettingsUpdatedPayload = {
        key: "apiKey",
        value: IS_MACOS ? null : trimmedKey,
      };
      await emitEvent(SETTINGS_UPDATED, payload);

      console.log("[useSettingsStore] API Key saved");
    } catch (err) {
      console.error(
        "[useSettingsStore] saveApiKey failed:",
        extractErrorMessage(err),
      );
      captureError(err, { source: "settings", step: "save-api-key" });
      throw err;
    }
  }

  async function refreshApiKey() {
    await refreshProviderKey("groq");
  }

  async function deleteApiKey() {
    try {
      if (IS_MACOS) {
        await invoke("delete_api_key", { provider: "groq" });
        delete keychainReadErrors.value.groq;
      } else {
        const store = await load(STORE_NAME);
        await store.delete("groqApiKey");
        await store.save();
      }
      apiKey.value = "";

      const payload: SettingsUpdatedPayload = { key: "apiKey", value: "" };
      await emitEvent(SETTINGS_UPDATED, payload);

      console.log("[useSettingsStore] API Key deleted");
    } catch (err) {
      console.error(
        "[useSettingsStore] deleteApiKey failed:",
        extractErrorMessage(err),
      );
      throw err;
    }
  }

  function getAiPrompt(): string {
    if (promptMode.value === "custom") return aiPrompt.value;
    // #83：辨識語言「自動」時不再退回介面語言的輸出要求（那會把整理變成翻譯）
    if (selectedTranscriptionLocale.value === "auto") {
      return getAutoLanguagePrompt(promptMode.value, selectedLocale.value);
    }
    return getPromptForModeAndLocale(
      promptMode.value,
      getEffectivePromptLocale(),
    );
  }

  /** getAiPrompt() 回傳指示的語言（#84 字典說明句用）；自訂指示無從得知，以介面語言當後備 */
  function getAiPromptLocale(): PromptLocale {
    return promptMode.value === "custom"
      ? selectedLocale.value
      : getEffectivePromptLocale();
  }

  async function savePromptMode(mode: PromptMode) {
    const previousMode = promptMode.value;
    promptMode.value = mode;
    try {
      const store = await load(STORE_NAME);
      await store.set("promptMode", mode);
      await store.save();

      const payload: SettingsUpdatedPayload = {
        key: "promptMode",
        value: mode,
      };
      await emitEvent(SETTINGS_UPDATED, payload);
      console.log(`[useSettingsStore] Prompt mode saved: ${mode}`);
    } catch (err) {
      promptMode.value = previousMode;
      console.error(
        "[useSettingsStore] savePromptMode failed:",
        extractErrorMessage(err),
      );
      captureError(err, { source: "settings", step: "save-prompt-mode" });
      throw err;
    }
  }

  /** 在 consumeUpgradeNotice 寫版本前判斷；此函式不寫設定。 */
  /** null＝判不出來（例：DB 讀取失敗），本次不顯示但也不寫完成旗標 */
  async function shouldShowOnboarding(): Promise<boolean | null> {
    try {
      const store = await load(STORE_NAME);
      if (await store.get<boolean>("onboardingCompleted")) return false;
      const lastSeenVersion = await store.get<string>("lastSeenVersion");
      const existingKey = IS_MACOS ? await readApiKeyForRequest() : await store.get<string>("groqApiKey");
      // 設定就能判定是舊使用者時不讀 DB；DB 只用來區分「全新」與「無設定但有歷史」
      if (lastSeenVersion != null || existingKey?.trim()) return false;
      const rows = await getDatabase().select<{ count: number }[]>(
        "SELECT COUNT(*) AS count FROM transcriptions",
      );
      return rows[0].count === 0;
    } catch (err) {
      console.error("[useSettingsStore] Onboarding eligibility failed:", extractErrorMessage(err));
      return null;
    }
  }


  async function completeOnboarding() {
    const store = await load(STORE_NAME);
    await store.set("onboardingCompleted", true);
    await store.save();
    onboardingState.value = "done";
  }

  function reopenOnboarding() {
    onboardingState.value = "showing";
  }

  async function prepareOnboarding() {
    try {
      const shouldShow = await shouldShowOnboarding();
      if (shouldShow) {
        const store = await load(STORE_NAME);
        // 必須早於引導儲存金鑰：新安裝不顯示本版摘要。
        await store.set("lastSeenVersion", __APP_VERSION__);
        await store.save();
        onboardingState.value = "showing";
      } else if (shouldShow === null) {
        // 疑似新安裝但 DB 判不出：本次不顯示，也不寫任何旗標或版本（摘要流程會寫版本，下次就被當成升級），留給下次啟動重判
        onboardingState.value = "done";
      } else {
        await completeOnboarding();
        await consumeUpgradeNotice();
      }
    } catch (err) {
      onboardingState.value = "done";
      console.error("[useSettingsStore] Prepare onboarding failed:", extractErrorMessage(err));
      captureError(err, { source: "settings", step: "prepare-onboarding" });
    }
  }

  /** 只由 Dashboard (main-window.ts) 呼叫，比對版本號決定是否顯示升級提示 */
  async function consumeUpgradeNotice() {
    try {
      const store = await load(STORE_NAME);
      const lastSeenVersion = await store.get<string>("lastSeenVersion");

      if (lastSeenVersion === null || lastSeenVersion === undefined) {
        // 區分首次安裝 vs 舊版升級：有 API key = 老使用者
        const existingApiKey = IS_MACOS ? await readApiKeyForRequest() : await store.get<string>("groqApiKey");
        if (existingApiKey) {
          showPromptUpgradeNotice.value = true;
        }
        await store.set("lastSeenVersion", __APP_VERSION__);
        await store.save();
        return;
      }

      if (lastSeenVersion !== __APP_VERSION__) {
        showPromptUpgradeNotice.value = true;
        await store.set("lastSeenVersion", __APP_VERSION__);
        await store.save();
      }
    } catch (err) {
      console.error(
        "[useSettingsStore] consumeUpgradeNotice failed:",
        extractErrorMessage(err),
      );
    }
  }

  async function saveAiPrompt(prompt: string) {
    const trimmedPrompt = prompt.trim();
    if (trimmedPrompt === "") {
      throw new Error(i18n.global.t("errors.promptEmpty"));
    }

    try {
      const store = await load(STORE_NAME);
      await store.set("aiPrompt", trimmedPrompt);
      await store.save();
      aiPrompt.value = trimmedPrompt;

      const payload: SettingsUpdatedPayload = {
        key: "aiPrompt",
        value: trimmedPrompt,
      };
      await emitEvent(SETTINGS_UPDATED, payload);

      console.log("[useSettingsStore] AI Prompt saved");
    } catch (err) {
      console.error(
        "[useSettingsStore] saveAiPrompt failed:",
        extractErrorMessage(err),
      );
      throw err;
    }
  }

  async function resetAiPrompt() {
    try {
      const store = await load(STORE_NAME);
      const defaultPrompt = getMinimalPromptForLocale(
        getEffectivePromptLocale(),
      );
      promptMode.value = "minimal";
      aiPrompt.value = defaultPrompt;
      await store.set("promptMode", "minimal");
      await store.set("aiPrompt", defaultPrompt);
      await store.save();

      const payload: SettingsUpdatedPayload = {
        key: "promptMode",
        value: "minimal",
      };
      await emitEvent(SETTINGS_UPDATED, payload);

      console.log("[useSettingsStore] AI Prompt reset to minimal");
    } catch (err) {
      console.error(
        "[useSettingsStore] resetAiPrompt failed:",
        extractErrorMessage(err),
      );
      throw err;
    }
  }

  async function saveEnhancementThreshold(enabled: boolean, charCount: number) {
    const validatedCharCount =
      !Number.isInteger(charCount) || charCount < 1
        ? DEFAULT_ENHANCEMENT_THRESHOLD_CHAR_COUNT
        : charCount;

    try {
      const store = await load(STORE_NAME);
      await store.set("enhancementThresholdEnabled", enabled);
      await store.set("enhancementThresholdCharCount", validatedCharCount);
      await store.save();

      isEnhancementThresholdEnabled.value = enabled;
      enhancementThresholdCharCount.value = validatedCharCount;

      // Broadcast settings change to all windows
      const payload: SettingsUpdatedPayload = {
        key: "enhancementThreshold",
        value: { enabled, charCount: validatedCharCount },
      };
      await emitEvent(SETTINGS_UPDATED, payload);

      console.log(
        `[useSettingsStore] Enhancement threshold saved: enabled=${enabled}, charCount=${validatedCharCount}`,
      );
    } catch (err) {
      console.error(
        "[useSettingsStore] saveEnhancementThreshold failed:",
        extractErrorMessage(err),
      );
      throw err;
    }
  }

  async function saveLlmModel(id: LlmModelId) {
    try {
      const store = await load(STORE_NAME);
      await store.set("llmModelId", id);
      await store.save();
      selectedLlmModelId.value = id;

      const payload: SettingsUpdatedPayload = {
        key: "llmModel",
        value: id,
      };
      await emitEvent(SETTINGS_UPDATED, payload);
      console.log(`[useSettingsStore] LLM model saved: ${id}`);
    } catch (err) {
      console.error(
        "[useSettingsStore] saveLlmModel failed:",
        extractErrorMessage(err),
      );
      throw err;
    }
  }

  async function saveLlmProvider(providerId: LlmProviderId) {
    try {
      const store = await load(STORE_NAME);
      await store.set("llmProviderId", providerId);

      // 切換 provider 時重設為該 provider 預設模型
      const defaultModelId = getDefaultModelIdForProvider(providerId);
      await store.set("llmModelId", defaultModelId);
      await store.save();

      selectedLlmProviderId.value = providerId;
      selectedLlmModelId.value = defaultModelId;

      const payload: SettingsUpdatedPayload = {
        key: "llmProvider",
        value: providerId,
      };
      await emitEvent(SETTINGS_UPDATED, payload);
      console.log(
        `[useSettingsStore] LLM provider saved: ${providerId}, model reset to: ${defaultModelId}`,
      );
    } catch (err) {
      console.error(
        "[useSettingsStore] saveLlmProvider failed:",
        extractErrorMessage(err),
      );
      captureError(err, { source: "settings", step: "save-llm-provider" });
      throw err;
    }
  }

  async function saveOpenaiApiKey(key: string) {
    const trimmedKey = key.trim();
    if (trimmedKey === "") {
      throw new Error(i18n.global.t("errors.apiKeyEmpty"));
    }
    try {
      if (IS_MACOS) {
        await invoke("set_api_key", { provider: "openai", value: trimmedKey });
        delete keychainReadErrors.value.openai;
      } else {
        const store = await load(STORE_NAME);
        await store.set("openaiApiKey", trimmedKey);
        await store.save();
      }
      openaiApiKey.value = trimmedKey;
      await emitSettingsChanged("providerApiKey");
      console.log("[useSettingsStore] OpenAI API Key saved");
    } catch (err) {
      console.error(
        "[useSettingsStore] saveOpenaiApiKey failed:",
        extractErrorMessage(err),
      );
      captureError(err, { source: "settings", step: "save-openai-api-key" });
      throw err;
    }
  }

  async function deleteOpenaiApiKey() {
    try {
      if (IS_MACOS) {
        await invoke("delete_api_key", { provider: "openai" });
        delete keychainReadErrors.value.openai;
      } else {
        const store = await load(STORE_NAME);
        await store.delete("openaiApiKey");
        await store.save();
      }
      openaiApiKey.value = "";
      await emitSettingsChanged("providerApiKey");
      console.log("[useSettingsStore] OpenAI API Key deleted");
    } catch (err) {
      console.error(
        "[useSettingsStore] deleteOpenaiApiKey failed:",
        extractErrorMessage(err),
      );
      throw err;
    }
  }

  async function saveAnthropicApiKey(key: string) {
    const trimmedKey = key.trim();
    if (trimmedKey === "") {
      throw new Error(i18n.global.t("errors.apiKeyEmpty"));
    }
    try {
      if (IS_MACOS) {
        await invoke("set_api_key", { provider: "anthropic", value: trimmedKey });
        delete keychainReadErrors.value.anthropic;
      } else {
        const store = await load(STORE_NAME);
        await store.set("anthropicApiKey", trimmedKey);
        await store.save();
      }
      anthropicApiKey.value = trimmedKey;
      await emitSettingsChanged("providerApiKey");
      console.log("[useSettingsStore] Anthropic API Key saved");
    } catch (err) {
      console.error(
        "[useSettingsStore] saveAnthropicApiKey failed:",
        extractErrorMessage(err),
      );
      captureError(err, {
        source: "settings",
        step: "save-anthropic-api-key",
      });
      throw err;
    }
  }

  async function deleteAnthropicApiKey() {
    try {
      if (IS_MACOS) {
        await invoke("delete_api_key", { provider: "anthropic" });
        delete keychainReadErrors.value.anthropic;
      } else {
        const store = await load(STORE_NAME);
        await store.delete("anthropicApiKey");
        await store.save();
      }
      anthropicApiKey.value = "";
      await emitSettingsChanged("providerApiKey");
      console.log("[useSettingsStore] Anthropic API Key deleted");
    } catch (err) {
      console.error(
        "[useSettingsStore] deleteAnthropicApiKey failed:",
        extractErrorMessage(err),
      );
      throw err;
    }
  }

  async function saveGeminiApiKey(key: string) {
    const trimmedKey = key.trim();
    if (trimmedKey === "") {
      throw new Error(i18n.global.t("errors.apiKeyEmpty"));
    }
    try {
      if (IS_MACOS) {
        await invoke("set_api_key", { provider: "gemini", value: trimmedKey });
        delete keychainReadErrors.value.gemini;
      } else {
        const store = await load(STORE_NAME);
        await store.set("geminiApiKey", trimmedKey);
        await store.save();
      }
      geminiApiKey.value = trimmedKey;
      await emitSettingsChanged("providerApiKey");
      console.log("[useSettingsStore] Gemini API Key saved");
    } catch (err) {
      console.error(
        "[useSettingsStore] saveGeminiApiKey failed:",
        extractErrorMessage(err),
      );
      captureError(err, {
        source: "settings",
        step: "save-gemini-api-key",
      });
      throw err;
    }
  }

  async function deleteGeminiApiKey() {
    try {
      if (IS_MACOS) {
        await invoke("delete_api_key", { provider: "gemini" });
        delete keychainReadErrors.value.gemini;
      } else {
        const store = await load(STORE_NAME);
        await store.delete("geminiApiKey");
        await store.save();
      }
      geminiApiKey.value = "";
      await emitSettingsChanged("providerApiKey");
      console.log("[useSettingsStore] Gemini API Key deleted");
    } catch (err) {
      console.error(
        "[useSettingsStore] deleteGeminiApiKey failed:",
        extractErrorMessage(err),
      );
      throw err;
    }
  }

  async function refreshLlmApiKey() {
    await refreshProviderKey(selectedLlmProviderId.value);
  }

  async function saveWhisperModel(id: WhisperModelId) {
    try {
      const store = await load(STORE_NAME);
      await store.set("whisperModelId", id);
      await store.save();
      selectedWhisperModelId.value = id;

      const payload: SettingsUpdatedPayload = {
        key: "whisperModel",
        value: id,
      };
      await emitEvent(SETTINGS_UPDATED, payload);
      console.log(`[useSettingsStore] Whisper model saved: ${id}`);
    } catch (err) {
      console.error(
        "[useSettingsStore] saveWhisperModel failed:",
        extractErrorMessage(err),
      );
      throw err;
    }
  }

  function handleAutoStartStatus(err: unknown) {
    const status = err as { code: string; legacyEnabled: boolean };
    if (typeof status.legacyEnabled !== "boolean") return false;
    isAutoStartEnabled.value = status.legacyEnabled;
    autoStartHint.value = status.code;
    return true;
  }

  async function loadAutoStartStatus(initialize = false) {
    try {
      isAutoStartEnabled.value = initialize
        ? await invoke<boolean>("get_auto_start_enabled", { initialize })
        : await invoke<boolean>("get_auto_start_enabled");
      autoStartHint.value = "";
    } catch (err) {
      if (handleAutoStartStatus(err)) return;
      console.error(
        "[useSettingsStore] loadAutoStartStatus failed:",
        extractErrorMessage(err),
      );
    }
  }

  async function toggleAutoStart() {
    try {
      const nextEnabled = !isAutoStartEnabled.value;
      await invoke("set_auto_start_enabled", { enabled: nextEnabled });
      isAutoStartEnabled.value = nextEnabled;
      autoStartHint.value = "";
    } catch (err) {
      if (handleAutoStartStatus(err)) return;
      console.error(
        "[useSettingsStore] toggleAutoStart failed:",
        extractErrorMessage(err),
      );
      throw err;
    }
  }

  async function saveTheme(mode: ThemeMode) {
    try {
      const store = await load(STORE_NAME);
      await store.set("themeMode", mode);
      themeMode.value = mode;
      applyTheme(mode);
      await store.save();

      const payload: SettingsUpdatedPayload = { key: "theme", value: mode };
      await emitEvent(SETTINGS_UPDATED, payload);
      console.log(`[useSettingsStore] Theme saved: ${mode}`);
    } catch (err) {
      console.error(
        "[useSettingsStore] saveTheme failed:",
        extractErrorMessage(err),
      );
      captureError(err, { source: "settings", step: "save-theme" });
      throw err;
    }
  }

  async function saveLocale(locale: SupportedLocale) {
    try {
      const store = await load(STORE_NAME);

      await store.set("selectedLocale", locale);
      selectedLocale.value = locale;
      i18n.global.locale.value = locale;
      document.documentElement.lang = getHtmlLangForLocale(locale);

      await store.save();

      const payload: SettingsUpdatedPayload = {
        key: "locale",
        value: locale,
      };
      await emitEvent(SETTINGS_UPDATED, payload);
      console.log(`[useSettingsStore] Locale saved: ${locale}`);
    } catch (err) {
      console.error(
        "[useSettingsStore] saveLocale failed:",
        extractErrorMessage(err),
      );
      captureError(err, { source: "settings", step: "save-locale" });
      throw err;
    }
  }

  async function saveTranscriptionLocale(locale: TranscriptionLocale) {
    try {
      const store = await load(STORE_NAME);

      await store.set("selectedTranscriptionLocale", locale);
      selectedTranscriptionLocale.value = locale;

      await store.save();

      const payload: SettingsUpdatedPayload = {
        key: "transcriptionLocale",
        value: locale,
      };
      await emitEvent(SETTINGS_UPDATED, payload);
      console.log(`[useSettingsStore] Transcription locale saved: ${locale}`);
    } catch (err) {
      console.error(
        "[useSettingsStore] saveTranscriptionLocale failed:",
        extractErrorMessage(err),
      );
      captureError(err, {
        source: "settings",
        step: "save-transcription-locale",
      });
      throw err;
    }
  }

  function getWhisperLanguageCode(): string | null {
    return getWhisperCodeForTranscriptionLocale(
      selectedTranscriptionLocale.value,
    );
  }

  async function saveMuteOnRecording(enabled: boolean) {
    try {
      const store = await load(STORE_NAME);
      await store.set("muteOnRecording", enabled);
      await store.save();
      isMuteOnRecordingEnabled.value = enabled;

      const payload: SettingsUpdatedPayload = {
        key: "muteOnRecording",
        value: enabled,
      };
      await emitEvent(SETTINGS_UPDATED, payload);
      console.log(`[useSettingsStore] muteOnRecording saved: ${enabled}`);
    } catch (err) {
      console.error(
        "[useSettingsStore] saveMuteOnRecording failed:",
        extractErrorMessage(err),
      );
      captureError(err, { source: "settings", step: "save-mute" });
      throw err;
    }
  }

  async function saveSoundEffectsEnabled(enabled: boolean) {
    try {
      const store = await load(STORE_NAME);
      await store.set("soundEffectsEnabled", enabled);
      await store.save();
      isSoundEffectsEnabled.value = enabled;

      const payload: SettingsUpdatedPayload = {
        key: "soundEffectsEnabled",
        value: enabled,
      };
      await emitEvent(SETTINGS_UPDATED, payload);
      console.log(`[useSettingsStore] soundEffectsEnabled saved: ${enabled}`);
    } catch (err) {
      console.error(
        "[useSettingsStore] saveSoundEffectsEnabled failed:",
        extractErrorMessage(err),
      );
      captureError(err, { source: "settings", step: "save-sound-effects" });
      throw err;
    }
  }

  // 僅 macOS 生效；失敗不影響已持久化的設定，重啟後由 Rust 端套用。
  // 走 Rust 的啟用策略指令而非前端 setDockVisibility：後者在叫出主視窗時圖示會回來（gh-82）
  async function applyDockVisibility(hidden: boolean) {
    if (!IS_MACOS) return;
    try {
      await invoke("set_dock_icon_hidden", { hidden });
    } catch (applyErr) {
      console.error(
        "[useSettingsStore] set_dock_icon_hidden failed:",
        extractErrorMessage(applyErr),
      );
    }
  }

  async function saveHideDockIcon(enabled: boolean) {
    try {
      const store = await load(STORE_NAME);
      await store.set("hideDockIcon", enabled);
      await store.save();
      isHideDockIconEnabled.value = enabled;

      await applyDockVisibility(enabled);

      const payload: SettingsUpdatedPayload = {
        key: "hideDockIcon",
        value: enabled,
      };
      await emitEvent(SETTINGS_UPDATED, payload);
      console.log(`[useSettingsStore] hideDockIcon saved: ${enabled}`);
    } catch (err) {
      console.error(
        "[useSettingsStore] saveHideDockIcon failed:",
        extractErrorMessage(err),
      );
      captureError(err, { source: "settings", step: "save-hide-dock-icon" });
      throw err;
    }
  }

  async function saveStartHidden(enabled: boolean) {
    try {
      const store = await load(STORE_NAME);
      await store.set("startHidden", enabled);
      await store.save();
      isStartHiddenEnabled.value = enabled;

      const payload: SettingsUpdatedPayload = {
        key: "startHidden",
        value: enabled,
      };
      await emitEvent(SETTINGS_UPDATED, payload);
    } catch (err) {
      console.error(
        "[useSettingsStore] saveStartHidden failed:",
        extractErrorMessage(err),
      );
      captureError(err, { source: "settings", step: "save-start-hidden" });
      throw err;
    }
  }

  async function saveScreenContextEnabled(enabled: boolean) {
    try {
      const store = await load(STORE_NAME);
      await store.set("screenContextEnabled", enabled);
      await store.save();
      isScreenContextEnabled.value = enabled;
      const payload: SettingsUpdatedPayload = {
        key: "screenContextEnabled",
        value: enabled,
      };
      await emitEvent(SETTINGS_UPDATED, payload);
    } catch (err) {
      captureError(err, { source: "settings", step: "save-screen-context" });
      throw err;
    }
  }

  async function saveSmartDictionaryEnabled(enabled: boolean) {
    try {
      const store = await load(STORE_NAME);
      await store.set("smartDictionaryEnabled", enabled);
      await store.save();
      isSmartDictionaryEnabled.value = enabled;

      const payload: SettingsUpdatedPayload = {
        key: "smartDictionaryEnabled",
        value: enabled,
      };
      await emitEvent(SETTINGS_UPDATED, payload);
      console.log(
        `[useSettingsStore] smartDictionaryEnabled saved: ${enabled}`,
      );
    } catch (err) {
      console.error(
        "[useSettingsStore] saveSmartDictionaryEnabled failed:",
        extractErrorMessage(err),
      );
      captureError(err, {
        source: "settings",
        step: "save-smart-dictionary",
      });
      throw err;
    }
  }

  async function saveRecordingAutoCleanup(enabled: boolean, days: number) {
    const validatedDays =
      !Number.isInteger(days) || days < 1
        ? DEFAULT_RECORDING_AUTO_CLEANUP_DAYS
        : days;

    try {
      const store = await load(STORE_NAME);
      await store.set("recordingAutoCleanupEnabled", enabled);
      await store.set("recordingAutoCleanupDays", validatedDays);
      await store.save();

      isRecordingAutoCleanupEnabled.value = enabled;
      recordingAutoCleanupDays.value = validatedDays;

      await emitSettingsChanged("recordingAutoCleanup");
      console.log(
        `[useSettingsStore] Recording auto cleanup saved: enabled=${enabled}, days=${validatedDays}`,
      );
    } catch (err) {
      console.error(
        "[useSettingsStore] saveRecordingAutoCleanup failed:",
        extractErrorMessage(err),
      );
      captureError(err, {
        source: "settings",
        step: "save-recording-auto-cleanup",
      });
      throw err;
    }
  }

  async function saveDebugLog(enabled: boolean) {
    try {
      const store = await load(STORE_NAME);
      await store.set("debugLogEnabled", enabled);
      await store.save();

      isDebugLogEnabled.value = enabled;

      // 即時通知 Rust 切換檔案 Log 開關（關閉時 Rust 會順手清掉記錄檔）
      await setFileLoggingEnabled(enabled);

      await emitSettingsChanged("debugLog");
      console.log(`[useSettingsStore] Debug log saved: enabled=${enabled}`);
    } catch (err) {
      console.error(
        "[useSettingsStore] saveDebugLog failed:",
        extractErrorMessage(err),
      );
      captureError(err, {
        source: "settings",
        step: "save-debug-log",
      });
      throw err;
    }
  }

  /** 以系統檔案管理員開啟記錄資料夾（view 經 store 呼叫，不直接碰 lib）。 */
  async function openDebugLogFolder() {
    await openLogFolder();
  }

  async function saveAudioInputDevice(deviceName: string) {
    try {
      const store = await load(STORE_NAME);
      await store.set("audioInputDeviceName", deviceName);
      await store.save();

      selectedAudioInputDeviceName.value = deviceName;

      const payload: SettingsUpdatedPayload = {
        key: "audioInputDevice",
        value: deviceName,
      };
      await emitEvent(SETTINGS_UPDATED, payload);

      console.log(
        `[useSettingsStore] Audio input device saved: "${deviceName || "(system default)"}"`,
      );
    } catch (err) {
      console.error(
        "[useSettingsStore] saveAudioInputDevice failed:",
        extractErrorMessage(err),
      );
      captureError(err, {
        source: "settings",
        step: "save-audio-input-device",
      });
      throw err;
    }
  }

  async function saveCopyTranscriptionToClipboard(enabled: boolean) {
    try {
      const store = await load(STORE_NAME);
      await store.set("copyTranscriptionToClipboard", enabled);
      await store.save();
      isCopyTranscriptionToClipboardEnabled.value = enabled;

      const payload: SettingsUpdatedPayload = {
        key: "copyTranscriptionToClipboard",
        value: enabled,
      };
      await emitEvent(SETTINGS_UPDATED, payload);

      console.log(
        `[useSettingsStore] copyTranscriptionToClipboard saved: ${enabled}`,
      );
    } catch (err) {
      console.error(
        "[useSettingsStore] saveCopyTranscriptionToClipboard failed:",
        extractErrorMessage(err),
      );
      captureError(err, {
        source: "settings",
        step: "save-copy-transcription-to-clipboard",
      });
      throw err;
    }
  }

  async function refreshCrossWindowSettings() {
    try {
      const store = await load(STORE_NAME);
      const savedKey = await store.get<TriggerKey>("hotkeyTriggerKey");
      const savedMode = await store.get<TriggerMode>("hotkeyTriggerMode");
      const savedCustomKey =
        await store.get<TriggerKey>("customTriggerKey");
      const savedCustomDomCode = await store.get<string>(
        "customTriggerKeyDomCode",
      );
      const savedPrompt = await store.get<string>("aiPrompt");
      const savedThresholdEnabled = await store.get<boolean>(
        "enhancementThresholdEnabled",
      );
      const savedThresholdCharCount = await store.get<number>(
        "enhancementThresholdCharCount",
      );
      const savedLlmProviderId =
        await store.get<LlmProviderId>("llmProviderId");
      const savedLlmModelId = await store.get<string>("llmModelId");
      const savedWhisperModelId = await store.get<string>("whisperModelId");
      const savedMuteOnRecording = await store.get<boolean>("muteOnRecording");
      const savedSoundEffects = await store.get<boolean>("soundEffectsEnabled");
      const savedHideDockIcon = await store.get<boolean>("hideDockIcon");
      const savedStartHidden = await store.get<boolean>("startHidden");
      const savedSmartDictionary = await store.get<boolean>(
        "smartDictionaryEnabled",
      );

      cancelKey.value = await store.get<CancelKey>("hotkeyCancelKey") ?? DEFAULT_CANCEL_KEY;
      hotkeyConfig.value = {
        triggerKey: savedKey ?? getDefaultTriggerKey(),
        triggerMode: savedMode ?? "hold",
      };
      const isValidCustomOrCombo =
        savedCustomKey &&
        typeof savedCustomKey === "object" &&
        isRecordedTriggerKey(savedCustomKey);
      customTriggerKey.value = isValidCustomOrCombo ? savedCustomKey : null;
      customTriggerKeyDomCode.value = isValidCustomOrCombo
        ? (savedCustomDomCode ?? "")
        : "";
      // Locale + transcription locale must be synced first — aiPrompt fallback depends on them
      const savedLocale = await store.get<SupportedLocale>("selectedLocale");
      selectedLocale.value = savedLocale ?? FALLBACK_LOCALE;
      i18n.global.locale.value = selectedLocale.value;
      document.documentElement.lang = getHtmlLangForLocale(
        selectedLocale.value,
      );

      const savedTranscriptionLocale = await store.get<TranscriptionLocale>(
        "selectedTranscriptionLocale",
      );
      selectedTranscriptionLocale.value =
        savedTranscriptionLocale ?? selectedLocale.value;

      // Theme: sync persisted value back to reactive + apply (cross-window)
      const savedThemeMode = await store.get<ThemeMode>("themeMode");
      themeMode.value = isThemeMode(savedThemeMode)
        ? savedThemeMode
        : DEFAULT_THEME_MODE;
      applyTheme(themeMode.value);

      // Prompt mode (with runtime validation)
      const savedPromptMode = await store.get<string>("promptMode");
      promptMode.value =
        savedPromptMode &&
        (PROMPT_MODE_VALUES as readonly string[]).includes(savedPromptMode)
          ? (savedPromptMode as PromptMode)
          : DEFAULT_PROMPT_MODE;

      aiPrompt.value =
        savedPrompt?.trim() ||
        getMinimalPromptForLocale(getEffectivePromptLocale());
      isEnhancementThresholdEnabled.value =
        savedThresholdEnabled ?? DEFAULT_ENHANCEMENT_THRESHOLD_ENABLED;
      enhancementThresholdCharCount.value =
        savedThresholdCharCount ?? DEFAULT_ENHANCEMENT_THRESHOLD_CHAR_COUNT;
      selectedLlmProviderId.value =
        savedLlmProviderId ?? DEFAULT_LLM_PROVIDER_ID;
      const effectiveCrossWindowModelId = getEffectiveLlmModelId(
        savedLlmModelId ?? null,
      );
      const crossWindowModelConfig = findLlmModelConfig(effectiveCrossWindowModelId);
      selectedLlmModelId.value =
        crossWindowModelConfig?.providerId === selectedLlmProviderId.value
          ? effectiveCrossWindowModelId
          : getDefaultModelIdForProvider(selectedLlmProviderId.value);
      await refreshAllApiKeys();
      selectedWhisperModelId.value = getEffectiveWhisperModelId(
        savedWhisperModelId ?? null,
      );
      isMuteOnRecordingEnabled.value =
        savedMuteOnRecording ?? DEFAULT_MUTE_ON_RECORDING;
      isSoundEffectsEnabled.value =
        savedSoundEffects ?? DEFAULT_SOUND_EFFECTS_ENABLED;
      const nextHideDockIcon = savedHideDockIcon ?? DEFAULT_HIDE_DOCK_ICON;
      if (nextHideDockIcon !== isHideDockIconEnabled.value) {
        void applyDockVisibility(nextHideDockIcon);
      }
      isHideDockIconEnabled.value = nextHideDockIcon;
      isStartHiddenEnabled.value = savedStartHidden ?? DEFAULT_START_HIDDEN;
      isSmartDictionaryEnabled.value =
        savedSmartDictionary ?? DEFAULT_SMART_DICTIONARY_ENABLED;
      isScreenContextEnabled.value =
        (await store.get<boolean>("screenContextEnabled")) ??
        DEFAULT_SCREEN_CONTEXT_ENABLED;

      const savedRecCleanup = await store.get<boolean>(
        "recordingAutoCleanupEnabled",
      );
      isRecordingAutoCleanupEnabled.value =
        savedRecCleanup ?? DEFAULT_RECORDING_AUTO_CLEANUP_ENABLED;
      const savedRecCleanupDays = await store.get<number>(
        "recordingAutoCleanupDays",
      );
      recordingAutoCleanupDays.value =
        savedRecCleanupDays ?? DEFAULT_RECORDING_AUTO_CLEANUP_DAYS;

      const savedDebugLogEnabledX = await store.get<boolean>("debugLogEnabled");
      isDebugLogEnabled.value =
        savedDebugLogEnabledX ?? DEFAULT_DEBUG_LOG_ENABLED;

      const savedAudioDevice = await store.get<string>("audioInputDeviceName");
      selectedAudioInputDeviceName.value = savedAudioDevice ?? "";

      const savedCopyTranscriptionToClipboard = await store.get<boolean>(
        "copyTranscriptionToClipboard",
      );
      isCopyTranscriptionToClipboardEnabled.value =
        savedCopyTranscriptionToClipboard ??
        DEFAULT_COPY_TRANSCRIPTION_TO_CLIPBOARD;
    } catch (err) {
      console.error(
        "[useSettingsStore] refreshCrossWindowSettings failed:",
        extractErrorMessage(err),
      );
      captureError(err, { source: "settings", step: "refresh-cross-window" });
    }
  }

  async function initializeAutoStart() {
    try {
      const store = await load(STORE_NAME);
      const hasInitAutoStart = await store.get<boolean>("hasInitAutoStart");

      if (!hasInitAutoStart && IS_MACOS) {
        // Rust 依實際使用的啟動機制決定何時保存首次初始化紀錄。
        await loadAutoStartStatus(true);
      } else if (!hasInitAutoStart) {
        await invoke("set_auto_start_enabled", { enabled: true });
        await store.set("hasInitAutoStart", true);
        await store.save();
        isAutoStartEnabled.value = true;
        console.log("[useSettingsStore] Auto-start enabled on first launch");
      } else {
        await loadAutoStartStatus();
      }
    } catch (err) {
      console.error(
        "[useSettingsStore] initializeAutoStart failed:",
        extractErrorMessage(err),
      );
    }
  }

  return {
    isLoaded,
    usesICloudKeychain,
    keychainReadErrors,
    keychainConflictNoticePending,
    consumeKeychainConflictNotice,
    refreshAllApiKeys,
    readApiKeyForRequest,
    hotkeyConfig,
    cancelKey,
    saveCancelKey,
    triggerMode,
    hasApiKey,
    aiPrompt,
    promptMode,
    showPromptUpgradeNotice,
    migrationNoticePending,
    clearMigrationNotice,
    onboardingState,
    shouldShowOnboarding,
    prepareOnboarding,
    completeOnboarding,
    reopenOnboarding,
    isAutoStartEnabled,
    autoStartHint,
    isEnhancementThresholdEnabled,
    enhancementThresholdCharCount,
    selectedLlmProviderId,
    selectedLlmModelId,
    selectedWhisperModelId,
    hasLlmApiKey,
    openaiApiKey: computed(() => openaiApiKey.value),
    anthropicApiKey: computed(() => anthropicApiKey.value),
    geminiApiKey: computed(() => geminiApiKey.value),
    getApiKey,
    getLlmApiKey,
    getAiPrompt,
    getAiPromptLocale,
    savePromptMode,
    consumeUpgradeNotice,
    saveAiPrompt,
    resetAiPrompt,
    refreshApiKey,
    loadSettings,
    saveHotkeyConfig,
    saveCustomTriggerKey,
    saveComboTriggerKey,
    switchToPresetMode,
    switchToCustomMode,
    getTriggerKeyDisplayName,
    llmProviderDisplayName,
    customTriggerKey,
    customTriggerKeyDomCode,
    // Hotkey recording helpers (proxied from lib/ for views)
    getPlatformKeycode,
    getKeyDisplayName,
    isPresetEquivalentKey,
    getDangerousKeyWarning,
    getEscapeReservedMessage,
    getHotkeyRecordingTimeoutMessage,
    getHotkeyUnsupportedKeyMessage,
    getHotkeyPresetHint,
    saveApiKey,
    deleteApiKey,
    saveEnhancementThreshold,
    saveLlmModel,
    saveLlmProvider,
    saveOpenaiApiKey,
    deleteOpenaiApiKey,
    saveAnthropicApiKey,
    deleteAnthropicApiKey,
    saveGeminiApiKey,
    deleteGeminiApiKey,
    refreshLlmApiKey,
    saveWhisperModel,
    isMuteOnRecordingEnabled,
    saveMuteOnRecording,
    isSoundEffectsEnabled,
    saveSoundEffectsEnabled,
    isHideDockIconEnabled,
    saveHideDockIcon,
    isStartHiddenEnabled,
    saveStartHidden,
    isSmartDictionaryEnabled,
    saveSmartDictionaryEnabled,
    isScreenContextEnabled,
    saveScreenContextEnabled,
    isRecordingAutoCleanupEnabled,
    recordingAutoCleanupDays,
    saveRecordingAutoCleanup,
    isDebugLogEnabled,
    saveDebugLog,
    openDebugLogFolder,
    selectedAudioInputDeviceName,
    saveAudioInputDevice,
    isCopyTranscriptionToClipboardEnabled,
    saveCopyTranscriptionToClipboard,
    selectedLocale,
    saveLocale,
    selectedTranscriptionLocale,
    saveTranscriptionLocale,
    themeMode,
    saveTheme,
    getWhisperLanguageCode,
    refreshCrossWindowSettings,
    loadAutoStartStatus,
    toggleAutoStart,
    initializeAutoStart,
  };
});
