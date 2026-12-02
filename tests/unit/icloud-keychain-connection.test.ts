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

it.each([401, 429, 500])("保留 Rust HTTP %s 狀態（字串與 Error）", async (status) => {
  for (const error of [`Groq API returned error (${status}): rate limited`, new Error(`Groq API returned error (${status}): network`)]) {
    invoke.mockRejectedValueOnce(error);
    expect(await testWhisperConnection("whisper-large-v3", "key")).toMatchObject({ ok: false, status });
  }
});
it.each(["Groq API request failed: offline (429)", "unexpected (401)", "Groq API returned error (4290): body"])("不從非狀態錯誤解析 HTTP：%s", async (error) => {
  invoke.mockRejectedValueOnce(error);
  expect(await testWhisperConnection("whisper-large-v3", "key")).toMatchObject({ ok: false, status: undefined });
});
