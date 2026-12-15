import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { createPinia, setActivePinia } from "pinia";

const { data, invoke, emit, save, set } = vi.hoisted(() => ({
  data: new Map<string, unknown>(), invoke: vi.fn(), emit: vi.fn(), save: vi.fn(), set: vi.fn(),
}));
vi.mock("@tauri-apps/api/core", () => ({ invoke }));
vi.mock("@tauri-apps/api/event", () => ({ emit }));
vi.mock("@tauri-apps/plugin-store", () => ({ load: vi.fn(async () => ({
  get: vi.fn(async (key: string) => data.get(key)),
  set,
  delete: vi.fn(async (key: string) => data.delete(key)),
  save,
})) }));
vi.mock("../../src/lib/sentry", () => ({ captureError: vi.fn() }));

beforeEach(() => {
  vi.resetModules();
  setActivePinia(createPinia());
  vi.spyOn(navigator, "userAgent", "get").mockReturnValue("Mac");
  data.clear();
  invoke.mockReset().mockResolvedValue({ status: "missing" });
  emit.mockReset().mockResolvedValue(undefined);
  save.mockReset().mockResolvedValue(undefined);
  set.mockReset().mockImplementation(async (key, value) => { data.set(key, value); });
});
afterEach(() => vi.restoreAllMocks());

async function settings() { return (await import("../../src/stores/useSettingsStore")).useSettingsStore(); }

describe("macOS 的逐服務金鑰來源與即時重讀", () => {
  it.each(["groq", "openai", "anthropic", "gemini"] as const)("%s 每次請求讀 command，遠端更換與刪除不沿用快取", async (provider) => {
    const s = await settings();
    invoke.mockResolvedValueOnce({ status: "available", value: "first" })
      .mockResolvedValueOnce({ status: "available", value: "changed-on-other-mac" })
      .mockResolvedValueOnce({ status: "missing" });
    expect(await s.readApiKeyForRequest(provider)).toBe("first");
    expect(await s.readApiKeyForRequest(provider)).toBe("changed-on-other-mac");
    expect(await s.readApiKeyForRequest(provider)).toBe("");
    expect(invoke.mock.calls).toEqual(Array(3).fill(["get_api_key", { provider }]));
    expect(set).not.toHaveBeenCalled();
  });

  it("三態與 IPC 失敗保持區別，錯誤後清除記憶體舊值", async () => {
    const s = await settings();
    invoke.mockResolvedValueOnce({ status: "available", value: "old" });
    await s.readApiKeyForRequest();
    invoke.mockResolvedValueOnce({ status: "error", code: -25308 });
    await expect(s.readApiKeyForRequest()).rejects.toMatchObject({ name: "ApiKeyReadError", code: "-25308", message: "無法讀取鑰匙圈" });
    expect(s.getApiKey()).toBe("");
    expect(s.keychainReadErrors.groq).toBe("-25308");
    invoke.mockResolvedValueOnce({ status: "available", value: "restored-before-bridge-failure" });
    await s.readApiKeyForRequest();
    invoke.mockRejectedValueOnce(new Error("bridge down"));
    await expect(s.readApiKeyForRequest()).rejects.toMatchObject({ code: "IPC" });
    expect(s.getApiKey()).toBe("");
    invoke.mockResolvedValueOnce({ status: "missing" });
    expect(await s.readApiKeyForRequest()).toBe("");
    expect(s.keychainReadErrors.groq).toBeUndefined();
  });

  it("同時不同服務的成功與失敗互不影響", async () => {
    const s = await settings();
    invoke.mockImplementation(async (_command, { provider }) => provider === "openai" ? { status: "error", code: -34018 } : { status: "available", value: `${provider}-key` });
    await s.refreshAllApiKeys();
    expect(s.getApiKey()).toBe("groq-key");
    expect(s.openaiApiKey).toBe("");
    expect(s.anthropicApiKey).toBe("anthropic-key");
    expect(s.keychainReadErrors).toEqual({ openai: "-34018" });
  });

  it("所有儲存與刪除走 command，不把鑰匙圈值寫成明文或事件值", async () => {
    const s = await settings();
    invoke.mockResolvedValue(undefined);
    for (const [provider, saveKey, deleteKey] of [
      ["groq", s.saveApiKey, s.deleteApiKey],
      ["openai", s.saveOpenaiApiKey, s.deleteOpenaiApiKey],
      ["anthropic", s.saveAnthropicApiKey, s.deleteAnthropicApiKey],
      ["gemini", s.saveGeminiApiKey, s.deleteGeminiApiKey],
    ] as const) {
      await saveKey(" secret ");
      expect(invoke).toHaveBeenLastCalledWith("set_api_key", { provider, value: "secret" });
      await deleteKey();
      expect(invoke).toHaveBeenLastCalledWith("delete_api_key", { provider });
    }
    expect(set).not.toHaveBeenCalled();
    expect(JSON.stringify(emit.mock.calls)).not.toContain("secret");
  });

  it("寫入失敗不更新畫面為已儲存，衝突提示跨重開保留直到消費成功", async () => {
    const s = await settings();
    invoke.mockRejectedValueOnce("KEYCHAIN_WRITE_ERROR (-34018)");
    await expect(s.saveApiKey("new")).rejects.toBe("KEYCHAIN_WRITE_ERROR (-34018)");
    expect(s.hasApiKey).toBe(false);
    data.set("keychainConflictNoticePending", true);
    await s.refreshAllApiKeys();
    expect(s.keychainConflictNoticePending).toBe(true);
    save.mockRejectedValueOnce(new Error("disk full"));
    await expect(s.consumeKeychainConflictNotice()).rejects.toThrow("disk full");
    expect(data.get("keychainConflictNoticePending")).toBe(true);
    await s.consumeKeychainConflictNotice();
    await s.refreshAllApiKeys();
    expect(s.keychainConflictNoticePending).toBe(false);
  });

  it("Windows 維持 JSON，不呼叫鑰匙圈 command", async () => {
    vi.spyOn(navigator, "userAgent", "get").mockReturnValue("Windows");
    const s = await settings();
    expect(s.usesICloudKeychain).toBe(false);
    await s.saveApiKey("windows-local");
    expect(data.get("groqApiKey")).toBe("windows-local");
    expect(await s.readApiKeyForRequest()).toBe("windows-local");
    await s.deleteApiKey();
    expect(data.has("groqApiKey")).toBe(false);
    expect(invoke).not.toHaveBeenCalled();
  });
});

vi.mock("../../src/stores/useVocabularyStore", () => ({
  useVocabularyStore: () => ({ fetchTermList: vi.fn(), termList: [] }),
}));
vi.mock("../../src/lib/database", () => ({ getDatabase: () => ({ select: async () => [] }) }));

describe("同步到手機：prepareSyncSession", () => {
  async function syncStore() {
    const s = await settings();
    s.isLoaded = true;
    return (await import("../../src/stores/useSyncStore")).useSyncStore();
  }

  it("送出即時讀到且格式可傳的金鑰，其他的列為略過", async () => {
    const store = await syncStore();
    invoke.mockResolvedValueOnce({ status: "available", value: " gsk_ok " })
      .mockResolvedValueOnce({ status: "error", code: -25308 })
      .mockResolvedValueOnce({ status: "available", value: "sk-ant 有空白" })
      .mockResolvedValueOnce({ status: "available", value: "AIza-ok" });
    expect(await store.prepareSyncSession({ isCurrent: () => true })).toMatchObject({
      summary: { providers: ["groq", "gemini"], skipped: ["openai", "anthropic"] },
    });
    const [, args] = invoke.mock.calls.find(([command]) => command === "create_sync_session")!;
    expect(JSON.parse(args.json).keys).toEqual({ groq: "gsk_ok", gemini: "AIza-ok" });
  });

  it("Groq 沒有、讀不到、格式不可傳時不建立同步碼，各回不同原因", async () => {
    const store = await syncStore();
    expect(await store.prepareSyncSession()).toEqual({ error: "NO_GROQ" });
    invoke.mockResolvedValueOnce({ status: "error", code: -25308 });
    expect(await store.prepareSyncSession()).toEqual({ error: "GROQ_UNREADABLE" });
    invoke.mockResolvedValueOnce({ status: "available", value: "gsk_" + "a".repeat(600) });
    expect(await store.prepareSyncSession()).toEqual({ error: "GROQ_INVALID" });
    expect(invoke.mock.calls.some(([command]) => command === "create_sync_session")).toBe(false);
  });
});
