import { beforeEach, expect, it, vi } from "vitest";
const { invoke, fetch } = vi.hoisted(() => ({ invoke: vi.fn(), fetch: vi.fn() }));
vi.mock("@tauri-apps/api/core", () => ({ invoke }));
vi.mock("@tauri-apps/plugin-http", () => ({ fetch }));
import { testWhisperConnection, testLlmConnection } from "../../src/lib/connectionTest";
import { ApiKeyReadError } from "../../src/lib/apiKeyError";
beforeEach(() => { invoke.mockReset().mockResolvedValue(undefined); fetch.mockReset(); });
it("設定頁連線測試先重讀後才送出，錯誤會顯示而不送出", async () => {
  const source = vi.fn().mockResolvedValueOnce("fresh").mockRejectedValueOnce(new ApiKeyReadError("-25308"));
  expect((await testWhisperConnection("whisper-large-v3", source)).ok).toBe(true);
  expect(invoke).toHaveBeenCalledExactlyOnceWith("test_whisper_connection", { apiKey: "fresh", modelId: "whisper-large-v3" });
  const failed = await testWhisperConnection("whisper-large-v3", source);
  expect(failed).toMatchObject({ ok: false, errorMessage: "無法讀取鑰匙圈" });
  expect(invoke).toHaveBeenCalledTimes(1);
  const llmFailed = await testLlmConnection("llama-3.3-70b-versatile", async () => { throw new ApiKeyReadError("-34018"); });
  expect(llmFailed).toMatchObject({ ok: false, errorMessage: "無法讀取鑰匙圈" });
  expect(fetch).not.toHaveBeenCalled();
});
