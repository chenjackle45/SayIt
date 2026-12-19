// @vitest-environment node
import { createDecipheriv } from "node:crypto";
import { DatabaseSync } from "node:sqlite";
import { inflateSync } from "node:zlib";
import { createPinia, setActivePinia } from "pinia";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { buildSyncBundle, type SyncBundleInput } from "../../src/lib/syncBundle";
import * as selection from "../../src/lib/vocabularySelection";
import { useSyncStore } from "../../src/stores/useSyncStore";
import single from "../fixtures/sync-v2/vector-1.json";
import multi from "../fixtures/sync-v2/vector-multi.json";

const settings = {
  selectedLocale: "ja", selectedWhisperModelId: "whisper-large-v3", selectedTranscriptionLocale: "auto",
  selectedLlmProviderId: "openai" as const, selectedLlmModelId: "gpt-6-luna", promptMode: "minimal",
  aiPrompt: "保留自訂", isEnhancementThresholdEnabled: false, enhancementThresholdCharCount: 12,
  themeMode: "dark", isSmartDictionaryEnabled: true,
};
const entry = {
  id: "a", term: "中文", weight: 3, source: "ai" as const, isReviewed: true,
  createdAt: "2026-01-01", correctionCount: 2, lastCorrectedAt: null,
};
const input: SyncBundleInput = {
  keys: { groq: " gsk_TEST " }, settings, now: Date.parse("2026-12-01"),
  vocabulary: { entries: [], applied: [], recentRawTexts: [] },
};

describe("buildSyncBundle", () => {
  it.each([
    [undefined, "NO_GROQ"], ["  ", "NO_GROQ"], [null, "GROQ_UNREADABLE"],
    ["a".repeat(513), "GROQ_INVALID"], ["a b", "GROQ_INVALID"], ["中文", "GROQ_INVALID"],
  ])("Groq 缺少、讀不到或格式不符 %#", (groq, error) => {
    expect(buildSyncBundle({ ...input, keys: { groq } })).toEqual({ error });
  });

  it("只略過讀不到或格式不符的其他服務，空值不列名", () => {
    const result = buildSyncBundle({ ...input, keys: { ...input.keys, openai: null, gemini: "a b", anthropic: " " } });
    expect(JSON.parse(result.json!)).toEqual({
      v: 2, keys: { groq: "gsk_TEST" }, vocab: [],
      settings: {
        uiLocale: "ja", whisperModel: "whisper-large-v3", transcriptionLocale: "auto",
        llmProvider: "openai", llmModel: "gpt-6-luna", promptMode: "minimal", customPrompt: "保留自訂",
        shortText: { enabled: false, chars: 12 }, theme: "dark",
      },
    });
    expect(result.summary).toEqual({ keyCount: 1, providers: ["groq"], skipped: ["openai", "gemini"], settingsCount: 8, vocabCount: 0 });
  });


  it("詞庫讀不到不能送空陣列", () => {
    expect(buildSyncBundle({ ...input, vocabulary: null })).toEqual({ error: "VOCAB_UNREADABLE" });
  });

  it("四把 512 字元金鑰、20,000 個 Unicode 碼點與 20,000 詞不截斷，超過就拒絕", () => {
    const key = "!~".repeat(256);
    const big = {
      ...input, keys: { groq: key, openai: key, anthropic: key, gemini: key },
      settings: { ...settings, aiPrompt: "𠮷".repeat(20_000) },
      vocabulary: { entries: Array.from({ length: 20_000 }, (_, i) => ({ ...entry, id: String(i), term: String(i) })),
        applied: [], recentRawTexts: [] },
    };
    const result = buildSyncBundle(big);
    expect(result.summary).toMatchObject({ keyCount: 4, vocabCount: 20_000 });
    const sent = JSON.parse(result.json!);
    expect(sent.keys).toEqual(big.keys);
    expect(sent.vocab[19999].wr).toBe(20_000);
    expect(sent.settings.customPrompt).toBe(big.settings.aiPrompt);
    big.vocabulary.entries.push(entry);
    expect(buildSyncBundle(big)).toEqual({ error: "TOO_MANY_TERMS" });
    big.vocabulary.entries.pop();
    big.settings.aiPrompt += "字";
    expect(buildSyncBundle(big)).toEqual({ error: "PROMPT_TOO_LONG" });
  });

  it("排名與聽錯配對各掃一次，詞數增加時不逐詞重掃", () => {
    const entries = Array.from({ length: 200 }, (_, i) => ({ ...entry, id: String(i), term: String(i) }));
    let rankReads = 0;
    let pairReads = 0;
    const selected = entries.map(({ term }) => term);
    selected.forEach((term, index) => {
      Object.defineProperty(selected, index, { get() { rankReads++; return term; } });
    });
    const applied = entries.map(({ id }) => ({
      get vocabularyId() { pairReads++; return id; }, misheard: "別名",
    }));
    const spy = vi.spyOn(selection, "selectWhisperVocabulary").mockReturnValueOnce(selected);
    try {
      buildSyncBundle({ ...input, vocabulary: { entries, applied, recentRawTexts: [] } });
      expect(rankReads).toBe(entries.length);
      expect(pairReads).toBe(entries.length);
    } finally {
      spy.mockRestore();
    }
  });

  it("保留同分順序，手動依時間、AI 依改正與命中，八次排除有三十天例外", () => {
    const vocabulary = {
      entries: [
        entry,
        { ...entry, id: "b", term: "近期", lastCorrectedAt: "2026-11-29" },
        { ...entry, id: "c", term: "少見" },
        { ...entry, id: "d", term: "優先", correctionCount: 3 },
        { ...entry, id: "e", term: "舊", source: "manual" as const },
        { ...entry, id: "f", term: "新", source: "manual" as const, createdAt: "2026-02-01" },
      ],
      applied: [{ vocabularyId: "a", misheard: "中聞" }, { vocabularyId: "a", misheard: "忠文" }],
      recentRawTexts: Array(8).fill("中文近期"),
    };
    const result = buildSyncBundle({ ...input, vocabulary });
    const vocab = JSON.parse(result.json!).vocab;
    expect(vocab[0]).toEqual({ t: "中文", w: 3, s: "ai", c: 2, wr: null, r: ["中聞", "忠文"] });
    expect(vocab.map((row: { wr: number | null }) => row.wr)).toEqual([null, 5, 4, 3, 2, 1]);
    const expired = buildSyncBundle({ ...input, vocabulary, now: Date.parse("2026-12-29") });
    expect(JSON.parse(expired.json!).vocab[1].wr).toBeNull();
    const off = buildSyncBundle({ ...input, vocabulary, settings: { ...settings, isSmartDictionaryEnabled: false } });
    expect(JSON.parse(off.json!).vocab[0].wr).toBe(5);
  });
});

const mocks = vi.hoisted(() => ({ invoke: vi.fn(), read: vi.fn(), loaded: true, db: null as unknown as DatabaseSync }));
vi.mock("@tauri-apps/api/core", () => ({ invoke: mocks.invoke }));
vi.mock("../../src/stores/useSettingsStore", () => ({
  useSettingsStore: () => ({ ...settings, isLoaded: mocks.loaded, readApiKeyForRequest: mocks.read }),
}));
vi.mock("../../src/lib/database", () => ({
  getDatabase: () => ({ select: async (sql: string) => mocks.db.prepare(sql).all() }),
}));
vi.mock("../../src/lib/sentry", () => ({ captureError: vi.fn() }));
vi.mock("../../src/i18n", () => ({ default: {} }));

describe("prepareSyncSession", () => {
  beforeEach(() => {
    setActivePinia(createPinia());
    mocks.loaded = true;
    mocks.invoke.mockReset().mockResolvedValue({ header: "fake" });
    mocks.read.mockReset().mockImplementation(async (provider) => {
      if (provider === "openai") throw new Error("讀取失敗");
      return provider === "groq" ? "gsk_TEST" : "";
    });
    mocks.db = new DatabaseSync(":memory:");
    mocks.db.exec(`CREATE TABLE vocabulary(id, term, weight, source, created_at, is_reviewed, correction_count, last_corrected_at);
      CREATE TABLE vocabulary_replacements(id, vocabulary_id, misheard, hit_count, status, created_at, updated_at);
      CREATE TABLE transcriptions(raw_text, timestamp);
      INSERT INTO vocabulary VALUES ('a','中文',2,'ai','2026-01-01',1,2,'2026-01-01'),
        ('b','新詞',2,'manual','2026-01-02',1,0,NULL), ('c','重詞',3,'manual','2025-01-01',1,0,NULL);
      INSERT INTO vocabulary_replacements VALUES ('2','a','乙',1,'applied',1,1), ('1','a','甲',1,'applied',1,1),
        ('3','a','丙',1,'suggested',1,1), ('4','a','丁',1,'dismissed',1,1);
      INSERT INTO transcriptions VALUES ('中文',1),('中文',2),('中文',3),('中文',4),('中文',5),('中文',6),('中文',7),('中文',8);`);
  });
  afterEach(() => mocks.db.close());

  it("多張碼模式明確傳給 Rust", async () => {
    await useSyncStore().prepareSyncSession({ isCurrent: () => true, multi: true });
    expect(mocks.invoke).toHaveBeenCalledWith("create_sync_session", expect.objectContaining({ multi: true }));
  });

  it("重讀四家，依權重與建立時間送完整詞庫，只帶已確認配對", async () => {
    const store = useSyncStore();
    expect(await store.prepareSyncSession({ isCurrent: () => true, preferred: "10.1.2.3" })).toMatchObject({
      session: { header: "fake" }, summary: { skipped: ["openai"], vocabCount: 3 },
    });
    expect(mocks.read.mock.calls.flat()).toEqual(["groq", "openai", "anthropic", "gemini"]);
    expect(mocks.invoke).toHaveBeenCalledWith("create_sync_session", { json: expect.any(String), preferred: "10.1.2.3", multi: false });
    const payload = JSON.parse(mocks.invoke.mock.calls[0][1].json);
    expect(payload.keys).toEqual({ groq: "gsk_TEST" });
    expect(payload.vocab).toEqual([
      { t: "重詞", w: 3, s: "manual", c: 0, wr: 2, r: [] },
      { t: "新詞", w: 2, s: "manual", c: 0, wr: 1, r: [] },
      { t: "中文", w: 2, s: "ai", c: 2, wr: null, r: ["甲", "乙"] },
    ]);
    mocks.read.mockRejectedValueOnce(new Error("讀不到"));
    expect(await store.prepareSyncSession()).toEqual({ error: "GROQ_UNREADABLE" });
    expect(mocks.invoke).toHaveBeenCalledTimes(1);
  });

  it("摘要只估片數、關閉指定 sid", async () => {
    const store = useSyncStore();
    mocks.invoke.mockResolvedValueOnce(61);
    expect(await store.prepareSyncSession()).toMatchObject({ n: 61 });
    expect(mocks.invoke).toHaveBeenCalledExactlyOnceWith("estimate_sync_session", { json: expect.any(String) });
    mocks.invoke.mockRejectedValueOnce("IPC 中斷");
    await store.closeSyncSession("12345678");
    expect(mocks.invoke).toHaveBeenLastCalledWith("close_sync_session", { sid: "12345678" });
  });

  it("建立依序執行，前一輪失敗不卡住後一輪，排隊中取消的舊世代不開入口", async () => {
    const store = useSyncStore();
    const first = Promise.withResolvers<unknown>();
    mocks.invoke.mockReturnValueOnce(first.promise);
    const a = store.prepareSyncSession({ isCurrent: () => true });
    await vi.waitFor(() => expect(mocks.invoke).toHaveBeenCalledTimes(1));
    let current = true;
    const b = store.prepareSyncSession({ isCurrent: () => current });
    const c = store.prepareSyncSession({ isCurrent: () => true });
    await new Promise(resolve => setTimeout(resolve, 0));
    expect(mocks.invoke).toHaveBeenCalledTimes(1);
    current = false;
    first.reject("失敗");
    await Promise.all([a,b]);
    expect(await c).toMatchObject({ session: { header: "fake" } });
    expect(mocks.invoke).toHaveBeenCalledTimes(2);
  });

  it("只從資料庫取最新 300 筆原文，舊命中不排除詞條", async () => {
    mocks.db.exec(`WITH RECURSIVE seq(i) AS (VALUES(9) UNION ALL SELECT i+1 FROM seq WHERE i<308)
      INSERT INTO transcriptions SELECT '其他', i FROM seq;`);
    const spy = vi.spyOn(selection, "selectWhisperVocabulary");
    try {
      await useSyncStore().prepareSyncSession();
      expect(spy.mock.calls[0][1]).toEqual(Array(300).fill("其他"));
      expect(JSON.parse(mocks.invoke.mock.calls[0][1].json).vocab[2].wr).toBe(3);
    } finally {
      spy.mockRestore();
    }
  });

  it("設定未載入或詞庫查詢失敗時不出碼", async () => {
    const store = useSyncStore();
    mocks.loaded = false;
    expect(await store.prepareSyncSession()).toEqual({ error: "SETTINGS_UNREADABLE" });
    mocks.loaded = true;
    mocks.db.exec("DROP TABLE transcriptions");
    expect(await store.prepareSyncSession()).toEqual({ error: "VOCAB_UNREADABLE" });
    mocks.db.exec("CREATE TABLE transcriptions(raw_text, timestamp); DROP TABLE vocabulary");
    expect(await store.prepareSyncSession()).toEqual({ error: "VOCAB_UNREADABLE" });
    expect(mocks.invoke).not.toHaveBeenCalled();
  });

  it("回傳密文長度與原因碼，IPC 失敗不回傳原始訊息", async () => {
    mocks.invoke.mockRejectedValueOnce({ code: "TOO_MANY_SLICES_NO_LAN", len: 42001 }).mockRejectedValueOnce("原始訊息");
    const store = useSyncStore();
    expect(await store.prepareSyncSession({ isCurrent: () => true })).toEqual({ error: "TOO_MANY_SLICES_NO_LAN", len: 42001 });
    expect(mocks.invoke).toHaveBeenCalledWith("create_sync_session", expect.objectContaining({ json: expect.any(String) }));
    expect(await store.prepareSyncSession()).toEqual({ error: "SESSION_FAILED" });
  });
});

it.each([single, multi])("獨立解開 Rust 向量 $sid，逐 byte 比對原文", (vector) => {
  expect(vector.header).toMatch(/^SAYIT2H:[\w-]+$/);
  const h = JSON.parse(Buffer.from(vector.header.slice(8), "base64url").toString());
  expect(h).toEqual({ sid: vector.sid, n: vector.n, len: vector.len, k: vector.k, nonce: vector.nonce });
  expect(h.sid).toMatch(/^[0-9a-f]{8}$/);
  expect(h.n).toBe(Math.ceil(h.len / 700));
  const bytes = Buffer.concat(vector.slices.map((text, i) => {
    const prefix = `SAYIT2D:${h.sid}:${i}/${h.n}:`;
    expect(text.startsWith(prefix)).toBe(true);
    const body = text.slice(prefix.length);
    const chunk = Buffer.from(body, "base64url");
    expect(chunk.toString("base64url")).toBe(body);
    expect(chunk.length).toBe(Math.min(700, h.len - i * 700));
    return chunk;
  }));
  expect(bytes.length).toBe(h.len);
  const decipher = createDecipheriv("aes-256-gcm", Buffer.from(h.k, "base64url"), Buffer.from(h.nonce, "base64url"));
  decipher.setAAD(Buffer.from("SAYIT2"));
  decipher.setAuthTag(bytes.subarray(-16));
  const compressed = Buffer.concat([decipher.update(bytes.subarray(0, -16)), decipher.final()]);
  expect(compressed.length).toBe(vector.compressedBytes);
  expect(inflateSync(compressed).equals(Buffer.from(vector.json))).toBe(true);
});

it("五語系都有各種失敗原因，大包說明大小與網路限制", () => {
  const locales = import.meta.glob("../../src/i18n/locales/*.json", { eager: true, import: "default" });
  expect(Object.keys(locales)).toHaveLength(5);
  for (const locale of Object.values(locales)) {
    const { errors, sent, wifiOnly, changeNetwork } = (locale as { sync: typeof import("../../src/i18n/locales/zh-TW.json").sync }).sync;
    for (const code of ["NO_GROQ", "GROQ_UNREADABLE", "GROQ_INVALID"] as const) expect(errors[code]).toContain("Groq");
    for (const code of ["SETTINGS_UNREADABLE", "VOCAB_UNREADABLE", "SESSION_FAILED"] as const) expect(errors[code]).toMatch(/\S/);
    expect(errors.TOO_MANY_TERMS).toContain("20,000");
    expect(errors.PROMPT_TOO_LONG).toContain("20,000");
    expect(errors.TOO_LARGE_PLAINTEXT).toContain("8 MiB");
    expect(errors.TOO_LARGE_CIPHERTEXT).toContain("1 MiB");
    expect(errors.TOO_MANY_SLICES_NO_LAN).toContain("{bytes}");
    expect(errors.TOO_MANY_SLICES_NO_LAN).toContain("Wi-Fi");
    expect(wifiOnly).toContain("Wi-Fi");
    expect(sent).toMatch(/\S/);
    expect(changeNetwork).toMatch(/\S/);
  }
});
