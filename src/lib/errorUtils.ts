import i18n from "../i18n";
import type { TranscriptionFailure } from "../types/transcription";
import { ApiKeyReadError } from "./apiKeyError";
import { EnhancerApiError } from "./enhancer";
import { extractErrorMessage } from "./errorText";
import { readGroqQuotaFromError } from "./groqQuota";
import { formatWaitTime } from "./formatUtils";

function t(key: string, params?: Record<string, unknown>): string {
  return i18n.global.t(key, params ?? {});
}

export { extractErrorMessage };

export function getMicrophoneErrorMessage(error: unknown): string {
  // Rust AudioRecorderError 字串匹配（透過 Tauri invoke 傳來的字串錯誤）
  const message = extractErrorMessage(error);
  if (message.includes("No input device")) {
    return t("errors.mic.notFound");
  }
  if (message.includes("Failed to build audio stream")) {
    return t("errors.mic.busy");
  }
  if (message.includes("Failed to get input config")) {
    return t("errors.mic.configFailed");
  }

  // 瀏覽器 DOMException（備用）
  if (error instanceof DOMException) {
    switch (error.name) {
      case "NotAllowedError":
        return t("errors.mic.permission");
      case "NotFoundError":
        return t("errors.mic.notFound");
      case "NotReadableError":
        return t("errors.mic.busy");
      default:
        return t("errors.mic.default");
    }
  }

  return t("errors.mic.default");
}

const NETWORK_ERROR_PATTERN =
  /network|connect|dns|resolve|offline|timed?\s*out|ECONNREFUSED|ENOTFOUND|os error/i;

/** Groq 額度用完的說明；Groq 有給等待秒數才寫時間。 */
function getGroqQuotaMessage(retryAfterSecs: number | null): string {
  return retryAfterSecs === null
    ? t("errors.transcription.rateLimited")
    : t("errors.transcription.rateLimitedWait", { wait: formatWaitTime(retryAfterSecs * 1000) });
}

/** 失敗記錄只存固定代碼與 HTTP 狀態，不存回應原文。 */
export function classifyTranscriptionFailure(error: unknown): TranscriptionFailure {
  const message = extractErrorMessage(error);
  const status = Number(message.match(/Groq API (?:returned )?error \((\d{3})\)/i)?.[1]) || null;
  if (status === 429) return { kind: "rate_limited", status };
  if (status === 401) return { kind: "invalid_key", status };
  if (status === 400) return { kind: "invalid_audio", status };
  if (status !== null) return { kind: status >= 500 ? "server_error" : "http_error", status };
  if (error instanceof ApiKeyReadError || message.includes("KEYCHAIN_READ_ERROR")) return { kind: "keychain", status };
  if (message === "API_KEY_MISSING") return { kind: "missing_key", status };
  if (message.includes("Audio file too large")) return { kind: "too_large", status };
  if (
    error instanceof TypeError ||
    message.includes("Groq API request failed") ||
    NETWORK_ERROR_PATTERN.test(message)
  ) {
    return { kind: "network", status };
  }
  return { kind: "unknown", status };
}

export function getTranscriptionErrorMessage(error: unknown): string {
  if (error instanceof ApiKeyReadError || extractErrorMessage(error).includes("KEYCHAIN_READ_ERROR")) return t("errors.keychainReadFailed");
  if (error instanceof TypeError) {
    return t("errors.network");
  }

  // Rust TranscriptionError 透過 Tauri invoke 以「字串」reject（serialize_str），
  // 不能依賴 error instanceof Error；一律用 extractErrorMessage 取訊息字串比對。
  const message = extractErrorMessage(error);
  if (message === "API_KEY_MISSING") return t("errors.apiKeyMissing");

  // ApiError 的 Display 為 "Groq API returned error ({status}): {body}"
  //（同時相容舊字串 "Groq API error"）
  const isApiStatusError = /Groq API (?:returned )?error/i.test(message);

  if (message.includes("Audio file too large")) {
    return t("errors.transcription.fileTooLarge");
  }

  // 先判 API 狀態碼（避免 body 含 network 字眼被誤判為網路錯誤）
  if (isApiStatusError) {
    const statusMatch = message.match(/\((\d+)\)/);
    if (statusMatch) {
      const status = parseInt(statusMatch[1], 10);
      if (status === 400) return t("errors.transcription.invalidAudio");
      if (status === 401) return t("errors.transcription.invalidApiKey");
      if (status === 429) return getGroqQuotaMessage(readGroqQuotaFromError(message)?.retryAfterSecs ?? null);
      if (status >= 500) return t("errors.transcription.serviceUnavailable");
    }
    return t("errors.transcription.failed");
  }

  // 網路/傳輸層失敗：RequestFailed 的 Display 為 "Groq API request failed: ..."，
  // 或含一般網路關鍵字（connect/dns/timeout/os error…）
  if (
    message.includes("Groq API request failed") ||
    NETWORK_ERROR_PATTERN.test(message)
  ) {
    return t("errors.network");
  }

  if (message.includes("MediaRecorder")) {
    return t("errors.transcription.recorderError");
  }

  return t("errors.transcription.operationFailed");
}

export function getEnhancementErrorMessage(error: unknown): string {
  if (error instanceof ApiKeyReadError) return t("errors.keychainReadFailed");
  if (error instanceof TypeError) {
    return t("errors.network");
  }

  if (error instanceof EnhancerApiError) {
    if (error.body.includes("model_decommissioned")) {
      return t("errors.enhancement.modelDecommissioned");
    }
    const status = error.statusCode;
    if (status === 401) return t("errors.enhancement.invalidApiKey");
    if (status === 429) {
      return error.groqQuota
        ? getGroqQuotaMessage(error.groqQuota.retryAfterSecs)
        : t("errors.enhancement.rateLimited");
    }
    if (status === 400) return t("errors.enhancement.badRequest");
    if (status >= 500) return t("errors.enhancement.serviceUnavailable");
  }

  if (error instanceof Error) {
    if (NETWORK_ERROR_PATTERN.test(error.message)) {
      return t("errors.network");
    }

    if ((error as Error & { code?: string }).code === "ENHANCEMENT_TIMEOUT") {
      return t("errors.enhancement.timeout");
    }
  }

  return t("errors.enhancement.failed");
}

const HOTKEY_ERROR_KEY_MAP: Record<string, string> = {
  accessibility_permission: "errors.hotkey.accessibilityPermission",
  hook_install_failed: "errors.hotkey.hookInstallFailed",
};

export function getHotkeyErrorMessage(errorCode: string): string {
  const key = HOTKEY_ERROR_KEY_MAP[errorCode];
  return key ? t(key) : t("errors.hotkey.default");
}

export function getHotkeyConflictWarning(displayName: string): string {
  return t("errors.hotkey.conflictWarning", { displayName });
}

export function getHotkeyCapslockWarning(): string {
  return t("errors.hotkey.capslockWarning");
}

export function getHotkeyPresetHint(): string {
  return t("errors.hotkey.presetHint");
}

export function getHotkeyRecordingTimeoutMessage(): string {
  return t("errors.hotkey.recordingTimeout");
}

export function getHotkeyUnsupportedKeyMessage(): string {
  return t("errors.hotkey.unsupportedKey");
}
