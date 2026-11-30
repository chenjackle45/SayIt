import { beforeEach, afterEach, describe, expect, it, vi } from "vitest";
import { createPinia, setActivePinia } from "pinia";
import { nextTick, reactive } from "vue";

const h = vi.hoisted(() => ({
  invoke: vi.fn(), select: vi.fn(), fetch: vi.fn(), listeners: new Map<string, () => void>(),
  settings: {
    isLoaded: true, usesICloudKeychain: true, selectedWhisperModelId: "whisper-large-v3-turbo",
    getWhisperLanguageCode: () => null, selectedTranscriptionLocale: "auto", selectedLocale: "zh-TW",
    selectedLlmProviderId: "anthropic", selectedLlmModelId: "claude", promptMode: "minimal",
    isEnhancementThresholdEnabled: true, enhancementThresholdCharCount: 12, isSmartDictionaryEnabled: true,
    getAiPrompt: () => "整理內容",
  },
  terms: [
    { id: "1", term: "手動", source: "manual", createdAt: "2026-11-29", weight: 1, correctionCount: 0, lastCorrectedAt: null, isReviewed: true },
    { id: "2", term: "自動", source: "ai", createdAt: "2026-11-30", weight: 1, correctionCount: 1, lastCorrectedAt: null, isReviewed: true },
  ],
}));
vi.mock("@tauri-apps/api/core", () => ({ invoke: h.invoke }));
vi.mock("../../src/lib/database", () => ({ getDatabase: () => ({ select: h.select }) }));
let settingsProxy: typeof h.settings;
vi.mock("../../src/stores/useSettingsStore", () => ({ useSettingsStore: () => settingsProxy }));
vi.mock("../../src/stores/useVocabularyStore", () => ({ useVocabularyStore: () => ({ termList: h.terms, fetchTermList: h.fetch }) }));
vi.mock("../../src/composables/useTauriEvents", () => ({
  SETTINGS_UPDATED: "settings:updated", VOCABULARY_CHANGED: "vocabulary:changed", HISTORY_CHANGED: "history:changed",
  listenToEvent: vi.fn(async (event: string, callback: () => void) => { h.listeners.set(event, callback); return () => {}; }),
}));
import { useIosSnapshotStore } from "../../src/stores/useIosSnapshotStore";
const success = (snapshot = "snapshot", dictionary = "dictionary") => ({ snapshot: { identity: snapshot, error: null }, dictionary: { identity: dictionary, error: null } });
const flush = async () => { for (let i = 0; i < 12; i++) await Promise.resolve(); };

beforeEach(() => {
  setActivePinia(createPinia()); vi.useFakeTimers(); h.listeners.clear();
  h.settings.isLoaded = true; h.settings.usesICloudKeychain = true;
  h.settings.isEnhancementThresholdEnabled = true;
  h.settings.selectedWhisperModelId = "whisper-large-v3-turbo";
  h.settings.selectedTranscriptionLocale = "auto";
  h.settings.promptMode = "minimal";
  h.select.mockReset().mockResolvedValue([]); h.fetch.mockReset().mockResolvedValue(undefined);
  h.invoke.mockReset().mockResolvedValue(success());
  settingsProxy = reactive({ ...h.settings });
});
afterEach(() => vi.useRealTimers());

describe("Mac iPhone 快照發布", () => {
  it("主視窗首次成功讀取後發布正確設定、詞庫；重複啟動不增監聽與發布", async () => {
    const store = useIosSnapshotStore(); await store.start(); await store.start();
    expect(h.invoke).toHaveBeenCalledTimes(1);
    expect(h.invoke).toHaveBeenCalledWith("build_ios_snapshot", expect.objectContaining({
      input: { vocabularyTermList: ["手動", "自動"], whisperModel: "whisper-large-v3-turbo", language: null,
        transcriptLocale: "zh-TW", provider: "anthropic", model: "claude", systemPrompt: "整理內容", wrapTranscript: true, threshold: 12 },
      terms: [{ term: "手動", source: "manual", createdAt: "2026-11-29" }, { term: "自動", source: "auto", createdAt: "2026-11-30" }],
      updatedAt: expect.any(String), previousSnapshot: null, previousDictionary: null,
    }));
    expect(h.select).toHaveBeenCalledWith("SELECT raw_text FROM transcriptions ORDER BY timestamp DESC LIMIT 300");
    expect([...h.listeners.keys()]).toEqual(["settings:updated", "vocabulary:changed", "history:changed"]);
  });

  it("三類變更合併2秒 debounce；將兩項成功identity分別交Rust去重", async () => {
    await useIosSnapshotStore().start();
    for (const callback of h.listeners.values()) callback();
    await vi.advanceTimersByTimeAsync(1999); expect(h.invoke).toHaveBeenCalledTimes(1);
    h.listeners.get("history:changed")!();
    await vi.advanceTimersByTimeAsync(1999); expect(h.invoke).toHaveBeenCalledTimes(1);
    await vi.advanceTimersByTimeAsync(1); expect(h.invoke).toHaveBeenCalledTimes(2);
    expect(h.invoke.mock.calls[1][1]).toMatchObject({ previousSnapshot: "snapshot", previousDictionary: "dictionary" });
  });

  it("非Mac不讀DB、不註冊、不呼叫command；設定尚未載入不發布", async () => {
    settingsProxy.usesICloudKeychain = false; await useIosSnapshotStore().start();
    expect(h.invoke).not.toHaveBeenCalled(); expect(h.fetch).not.toHaveBeenCalled(); expect(h.listeners.size).toBe(0);
    setActivePinia(createPinia()); settingsProxy.usesICloudKeychain = true; settingsProxy.isLoaded = false;
    await useIosSnapshotStore().start(); expect(h.invoke).not.toHaveBeenCalled(); expect(h.fetch).not.toHaveBeenCalled();
  });

  it("資料讀取失敗不發空快照；下次變更可恢復", async () => {
    h.fetch.mockRejectedValueOnce(new Error("fixture-read"));
    const store = useIosSnapshotStore(); await store.start();
    expect(h.invoke).not.toHaveBeenCalled(); expect(store.snapshotError).toBe("fixture-read"); expect(store.dictionaryError).toBe("fixture-read");
    h.listeners.get("history:changed")!(); await vi.advanceTimersByTimeAsync(2000);
    expect(h.invoke).toHaveBeenCalledTimes(1); expect(store.snapshotError).toBeNull(); expect(store.dictionaryError).toBeNull();
  });

  it("快照與字典只記各自成功、失敗項目保留之前identity供下次重試", async () => {
    const store = useIosSnapshotStore(); await store.start();
    h.invoke.mockResolvedValueOnce({ snapshot: { identity: null, error: "IOS_SNAPSHOT_TOO_LARGE" }, dictionary: { identity: "dict2", error: null } });
    h.listeners.get("settings:updated")!(); await vi.advanceTimersByTimeAsync(2000);
    expect(store.snapshotError).toBe("IOS_SNAPSHOT_TOO_LARGE"); expect(store.dictionaryError).toBeNull();
    h.invoke.mockResolvedValueOnce({ snapshot: { identity: "snapshot2", error: null }, dictionary: { identity: null, error: "write-error" } });
    h.listeners.get("vocabulary:changed")!(); await vi.advanceTimersByTimeAsync(2000);
    expect(h.invoke.mock.lastCall![1]).toMatchObject({ previousSnapshot: "snapshot", previousDictionary: "dict2" });
    expect(store.snapshotError).toBeNull(); expect(store.dictionaryError).toBe("write-error");
    h.listeners.get("history:changed")!(); await vi.advanceTimersByTimeAsync(2000);
    expect(h.invoke.mock.lastCall![1]).toMatchObject({ previousSnapshot: "snapshot2", previousDictionary: "dict2" });
  });

  it("可控promise：慢發布期間多次改設定不併發；尾跑讀取最新設定", async () => {
    let resolve!: (value: ReturnType<typeof success>) => void;
    h.invoke.mockImplementationOnce(() => new Promise((done) => { resolve = done; }));
    const starting = useIosSnapshotStore().start(); await flush(); expect(h.invoke).toHaveBeenCalledTimes(1);
    settingsProxy.selectedWhisperModelId = "new-model";
    h.listeners.get("settings:updated")!(); await vi.advanceTimersByTimeAsync(2000);
    settingsProxy.selectedWhisperModelId = "newest-model";
    h.listeners.get("history:changed")!(); await vi.advanceTimersByTimeAsync(2000);
    expect(h.invoke).toHaveBeenCalledTimes(1);
    resolve(success("first", "first-dict")); await starting;
    expect(h.invoke).toHaveBeenCalledTimes(2);
    expect(h.invoke.mock.calls[1][1]).toMatchObject({ input: { whisperModel: "newest-model" }, previousSnapshot: "first", previousDictionary: "first-dict" });
  });

  it("跨視窗載入完成的reactive變更會排程；非minimal與關門檻照快照送出", async () => {
    await useIosSnapshotStore().start();
    const settings = settingsProxy; settings.promptMode = "custom"; settings.isEnhancementThresholdEnabled = false;
    settings.selectedTranscriptionLocale = "ja";
    await nextTick(); await vi.advanceTimersByTimeAsync(2000);
    expect(h.invoke).toHaveBeenCalledTimes(2);
    expect(h.invoke.mock.lastCall![1]).toMatchObject({ input: { threshold: 0, wrapTranscript: false, transcriptLocale: "ja" } });
  });

  it("只有最近原文新增/刪除/改寫跨過3次辨識門檻，Whisper順序改變並重新發布", async () => {
    const original = [...h.terms];
    const ai = h.terms[1];
    h.terms.splice(0, h.terms.length, ai, { ...ai, id: "3", term: "競爭詞" });
    try {
      h.select.mockResolvedValue([{ raw_text: "自動" }, { raw_text: "自動" }]);
      await useIosSnapshotStore().start();
      expect(h.invoke.mock.lastCall![1].input.vocabularyTermList).toEqual(["自動", "競爭詞"]);
      for (const recent of [
        ["自動", "自動", "自動"], // 新增第三筆，達辨識門檻。
        ["自動", "自動"], // 刪除第三筆，降回門檻下。
        ["自動", "自動", "自動"], // 改寫原文，同樣只影響最近原文集合。
      ]) {
        h.select.mockResolvedValue(recent.map((raw_text) => ({ raw_text })));
        h.listeners.get("history:changed")!(); await vi.advanceTimersByTimeAsync(2000);
        expect(h.invoke.mock.lastCall![1].input.vocabularyTermList).toEqual(recent.length === 3 ? ["競爭詞", "自動"] : ["自動", "競爭詞"]);
      }
      expect(h.invoke).toHaveBeenCalledTimes(4);
    } finally { h.terms.splice(0, h.terms.length, ...original); }
  });

  it("IPC失敗兩項都不前進；下次變更重試", async () => {
    const store = useIosSnapshotStore(); await store.start(); h.invoke.mockRejectedValueOnce(new Error("ipc-fixture"));
    h.listeners.get("settings:updated")!(); await vi.advanceTimersByTimeAsync(2000);
    expect(store.snapshotError).toBe("ipc-fixture"); expect(store.dictionaryError).toBe("ipc-fixture");
    h.listeners.get("settings:updated")!(); await vi.advanceTimersByTimeAsync(2000);
    expect(h.invoke.mock.lastCall![1]).toMatchObject({ previousSnapshot: "snapshot", previousDictionary: "dictionary" });
  });
});
