import type { LlmProviderId } from "./modelRegistry";

/** 和 Android `DesktopKeyQr.PREFIX` 一致；改格式要兩邊一起升版號。 */
export const ANDROID_KEY_QR_PREFIX = "SAYITKEYS1:";

export const ANDROID_KEY_QR_PROVIDERS: readonly LlmProviderId[] = ["groq", "openai", "anthropic", "gemini"];

const TRANSFERABLE_KEY = /^[\x21-\x7E]{1,512}$/;

/** 手機端只收 1–512 個可見 ASCII 字元（金鑰會放進 HTTP 標頭）；和 Android `DesktopKeyQr` 同規則。 */
export function isTransferableKey(value: string): boolean {
  return TRANSFERABLE_KEY.test(value);
}

/**
 * 組成給 Android 掃的 QR 文字：`SAYITKEYS1:` ＋ Base64URL(JSON)，只放有值的服務。
 * 沒有 Groq 金鑰時回 null：手機的首次設定一定要 Groq 才能轉文字。
 */
export function buildAndroidKeyQrText(keys: Partial<Record<LlmProviderId, string>>): string | null {
  const payload: Partial<Record<LlmProviderId, string>> = {};
  for (const provider of ANDROID_KEY_QR_PROVIDERS) {
    const value = keys[provider]?.trim();
    if (value) payload[provider] = value;
  }
  if (!payload.groq) return null;
  // 呼叫端只放 isTransferableKey 通過的 ASCII 金鑰，btoa 可直接編碼
  const base64Url = btoa(JSON.stringify(payload)).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
  return ANDROID_KEY_QR_PREFIX + base64Url;
}
