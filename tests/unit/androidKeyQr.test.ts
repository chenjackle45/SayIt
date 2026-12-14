import { describe, expect, it } from "vitest";
import { ANDROID_KEY_QR_PREFIX, buildAndroidKeyQrText, isTransferableKey } from "../../src/lib/androidKeyQr";

function decode(text: string): unknown {
  const body = text.slice(ANDROID_KEY_QR_PREFIX.length).replace(/-/g, "+").replace(/_/g, "/");
  return JSON.parse(atob(body));
}

describe("buildAndroidKeyQrText", () => {
  it("只放有值的服務，並去掉前後空白", () => {
    const text = buildAndroidKeyQrText({ groq: " gsk_a ", openai: "sk-b", anthropic: "", gemini: "   " });
    expect(text?.startsWith(ANDROID_KEY_QR_PREFIX)).toBe(true);
    expect(decode(text!)).toEqual({ groq: "gsk_a", openai: "sk-b" });
  });

  it("用 Base64URL、不帶補齊等號", () => {
    const text = buildAndroidKeyQrText({ groq: "gsk_??>>~" })!;
    expect(text.slice(ANDROID_KEY_QR_PREFIX.length)).toMatch(/^[A-Za-z0-9_-]+$/);
  });

  it("沒有 Groq 金鑰時不產生", () => {
    expect(buildAndroidKeyQrText({ openai: "sk-b" })).toBeNull();
    expect(buildAndroidKeyQrText({ groq: "  " })).toBeNull();
  });
});

describe("isTransferableKey", () => {
  it("只收 1–512 個可見 ASCII 字元，和 Android 端規則一致", () => {
    expect(isTransferableKey("gsk_" + "a".repeat(508))).toBe(true);
    expect(isTransferableKey("gsk_" + "a".repeat(509))).toBe(false);
    expect(isTransferableKey("gsk_a中b")).toBe(false);
    expect(isTransferableKey("sk a")).toBe(false);
    expect(isTransferableKey("")).toBe(false);
  });
});
