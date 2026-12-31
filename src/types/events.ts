import type { HudStatus, TriggerMode } from "./index";
import type { TranscriptionRecord } from "./transcription";

export type MainWindowVisibilityPayload = boolean;

export interface VoiceFlowStateChangedPayload {
  status: HudStatus;
  message: string;
}

export interface VoiceFlowProgressRequestPayload {
  requestId: number;
}

export interface VoiceFlowProgressReplyPayload {
  requestId: number;
  /** recording＝還在錄；processing＝轉錄、整理、貼上或寫記錄中；unsaved＝錄音存檔失敗，等使用者重存或放棄 */
  phase: "idle" | "recording" | "processing" | "unsaved";
  /** 第幾輪錄音 */
  round: number;
}

export type TranscriptionCompletedPayload = Pick<
  TranscriptionRecord,
  | "id"
  | "rawText"
  | "processedText"
  | "recordingDurationMs"
  | "transcriptionDurationMs"
  | "enhancementDurationMs"
  | "charCount"
  | "wasEnhanced"
>;

export type SettingsKey =
  | "hotkey"
  | "apiKey"
  | "aiPrompt"
  | "enhancementThreshold"
  | "llmModel"
  | "llmProvider"
  | "whisperModel"
  | "muteOnRecording"
  | "smartDictionaryEnabled"
  | "screenContextEnabled"
  | "locale"
  | "transcriptionLocale"
  | "soundEffectsEnabled"
  | "promptMode"
  | "audioInputDevice"
  | "copyTranscriptionToClipboard"
  | "hideDockIcon"
  | "startHidden"
  | "theme"
  | "providerApiKey"
  | "recordingAutoCleanup"
  | "debugLog";

export interface SettingsUpdatedPayload {
  key: SettingsKey;
  value: unknown;
}

export interface VocabularyChangedPayload {
  action: "added" | "removed";
  term: string;
}

export interface HotkeyEventPayload {
  mode: TriggerMode;
  action: "start" | "stop";
}

export const HOTKEY_ERROR_CODES = {
  ACCESSIBILITY_PERMISSION: "accessibility_permission",
  HOOK_INSTALL_FAILED: "hook_install_failed",
} as const;

export type HotkeyErrorCode =
  (typeof HOTKEY_ERROR_CODES)[keyof typeof HOTKEY_ERROR_CODES];

export interface HotkeyErrorPayload {
  error: HotkeyErrorCode;
  message: string;
}

export interface QualityMonitorResultPayload {
  wasModified: boolean;
}

export interface CorrectionMonitorResultPayload {
  anyKeyPressed: boolean;
  enterPressed: boolean;
  idleTimeout: boolean;
}

export interface VocabularyLearnedPayload {
  termList: string[];
}

export interface RecordingCapturedPayload {
  keycode: number;
  modifiers: import("./settings").ModifierFlag[];
  /** gh-30：≥2 顆時為純修飾鍵和弦（平台鍵碼）；否則為空陣列 */
  chordKeycodes: number[];
}

export interface RecordingRejectedPayload {
  reason: string;
}

export interface SyncSentPayload {
  sid: string;
}

export interface SyncProgressPayload {
  sid: string;
  state: "pin" | "sending" | "closed";
  pin: string | null;
}
