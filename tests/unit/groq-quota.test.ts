// @vitest-environment node
import { DatabaseSync, type SQLInputValue } from "node:sqlite";
import { createPinia, setActivePinia } from "pinia";
import { effectScope, reactive } from "vue";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const state = vi.hoisted(() => ({
  connection: null as unknown as DatabaseSync,
  failOn: null as string | null,
  holdOnce: null as Promise<void> | null,
}));
vi.mock("@tauri-apps/plugin-sql", () => {
  const bind = (params: SQLInputValue[]) => Object.fromEntries(params.map((value, index) => [`$${index + 1}`, value]));
  const adapter = {
    execute: async (sql: string, params: SQLInputValue[] = []) => {
      if (state.failOn && sql.includes(state.failOn)) {
        state.failOn = null;
        throw new Error("升級中斷");
      }
      if (!params.length) { state.connection.exec(sql); return { rowsAffected: 0 }; }
      return { rowsAffected: Number(state.connection.prepare(sql).run(bind(params)).changes) };
    },
    select: async (sql: string, params: SQLInputValue[] = []) => {
      const statement = state.connection.prepare(sql);
      const rows = params.length ? statement.all(bind(params)) : statement.all();
      if (sql.includes("FROM groq_quota") && state.holdOnce) {
        const hold = state.holdOnce;
        state.holdOnce = null;
        await hold;
      }
      return rows;
    },
  };
  return { default: { load: async () => adapter, get: () => adapter } };
});
vi.mock("@tauri-apps/api/event", () => ({
  emit: vi.fn().mockResolvedValue(undefined),
  emitTo: vi.fn().mockResolvedValue(undefined),
  listen: vi.fn().mockResolvedValue(vi.fn()),
}));
vi.mock("../../src/lib/sentry", () => ({ captureError: vi.fn() }));
const settings = vi.hoisted(() => ({ state: {} as Record<string, unknown> }));
vi.mock("../../src/stores/useSettingsStore", () => ({ useSettingsStore: () => settings.state }));

// 只有元件 setup 裡才能用 useI18n；換成同一份全域翻譯
vi.mock("vue-i18n", async (importOriginal) => ({
  ...(await importOriginal<typeof import("vue-i18n")>()),
  useI18n: () => ({ t: (key: string, params: Record<string, unknown> = {}) => translate(key, params) }),
}));
let translate: (key: string, params: Record<string, unknown>) => string;

const MODEL = "whisper-large-v3";
const LLM = "openai/gpt-oss-120b";
const NOW = new Date("2026-12-31T03:00:00Z").getTime();

async function load() {
  const [{ initializeDatabase }, quota, history, summary] = await Promise.all([
    import("../../src/lib/database"),
    import("../../src/lib/groqQuota"),
    import("../../src/stores/useHistoryStore"),
    import("../../src/composables/useQuotaSummary"),
  ]);
  const i18n = (await import("../../src/i18n")).default;
  i18n.global.locale.value = "zh-TW";
  translate = (key, params) => i18n.global.t(key, params);
  await initializeDatabase();
  return { quota, history: history.useHistoryStore(), useQuotaSummary: summary.useQuotaSummary };
}
function quotaRow(model = MODEL) {
  return state.connection.prepare("SELECT * FROM groq_quota WHERE model = ?").get(model);
}
function insertUsage(model: string, apiType: string, secondsAgo: number, audioMs: number | null, tokens: number | null = null) {
  const id = crypto.randomUUID();
  state.connection.prepare("INSERT INTO transcriptions (id,timestamp,raw_text,recording_duration_ms,transcription_duration_ms,char_count,trigger_mode) VALUES (?,1,'',1,1,0,'hold')").run(id);
  state.connection.prepare(`INSERT INTO api_usage (id,transcription_id,api_type,model,audio_duration_ms,total_tokens,created_at)
    VALUES (?,?,?,?,?,?,datetime('now', ?))`).run(crypto.randomUUID(), id, apiType, model, audioMs, tokens, `-${secondsAgo} seconds`);
}

beforeEach(() => {
  vi.resetModules();
  state.connection = new DatabaseSync(":memory:");
  state.failOn = null;
  setActivePinia(createPinia());
  settings.state = reactive({ selectedWhisperModelId: MODEL, selectedLlmModelId: LLM, selectedLlmProviderId: "groq" });
});
afterEach(() => {
  vi.useRealTimers();
  state.connection.close();
});

describe("解析 Groq 標頭", () => {
  it("時間長度與次數；格式不對就當沒有", async () => {
    const { quota } = await load();
    expect(quota.parseGroqDurationMs("2m59.56s")).toBe(179_560);
    expect(quota.parseGroqDurationMs("1h2m3s")).toBe(3_723_000);
    expect(quota.parseGroqDurationMs("120ms")).toBe(120);
    expect(quota.parseGroqDurationMs("soon")).toBeNull();
    const parse = (limitRequests: string, remainingRequests: string, resetRequests = "1m") => quota.parseGroqQuota({ limitRequests, remainingRequests, resetRequests });
    expect(parse("100", "0", "soon")).toMatchObject({ limitRequests: 100, remainingRequests: null });
    expect(parse("100", "87")).toMatchObject({ limitRequests: 100, remainingRequests: 87 });
    expect(parse("100", "101").remainingRequests).toBeNull();
    expect(parse("0", "0")).toMatchObject({ limitRequests: null, remainingRequests: null });
    expect(parse("abc", "5")).toMatchObject({ limitRequests: null, remainingRequests: null });
  });
});

describe("額度狀態（真 SQLite）", () => {
  const info = (over = {}) => ({ limitRequests: 100, remainingRequests: 50, resetRequestsMs: 1000, retryAfterSecs: null, ...over });

  it("較早送出、較晚回來的成功，不會解除後來的 429", async () => {
    const { quota } = await load();
    await quota.recordGroqQuota({ model: MODEL, sentAt: 200, isRateLimited: true, info: info({ remainingRequests: 0, retryAfterSecs: 864 }) });
    await quota.recordGroqQuota({ model: MODEL, sentAt: 100, isRateLimited: false, info: info() });
    expect(quotaRow()).toMatchObject({ remaining_requests: 0, is_wait_known: 1 });
    expect(quotaRow()?.blocked_until).not.toBeNull();
    await quota.recordGroqQuota({ model: MODEL, sentAt: 300, isRateLimited: false, info: info() });
    expect(quotaRow()).toMatchObject({ remaining_requests: 50, blocked_until: null });
  });

  it("付費上限在之後缺標頭時保留；換金鑰後作廢，舊金鑰晚到的回應也蓋不回來", async () => {
    const { quota } = await load();
    await quota.recordGroqQuota({ model: MODEL, sentAt: 100, isRateLimited: false, info: info({ limitRequests: 200_000 }) });
    await quota.recordGroqQuota({ model: MODEL, sentAt: 200, isRateLimited: false, info: info({ limitRequests: null, remainingRequests: null }) });
    expect(quotaRow()).toMatchObject({ limit_requests: 200_000, remaining_requests: null });
    await quota.clearGroqQuota();
    expect(quotaRow()).toBeUndefined();
    await quota.recordGroqQuota({ model: MODEL, sentAt: 300, isRateLimited: false, info: info({ limitRequests: 200_000 }) });
    // 這個模型以前沒有紀錄時也一樣
    await quota.recordGroqQuota({ model: LLM, sentAt: 300, isRateLimited: true, info: info({ retryAfterSecs: 900 }) });
    expect(quotaRow()).toBeUndefined();
    expect(quotaRow(LLM)).toBeUndefined();
    await quota.recordGroqQuota({ model: MODEL, sentAt: Date.now() + 1000, isRateLimited: false, info: info() });
    expect(quotaRow()).toMatchObject({ limit_requests: 100 });
  });

  it("轉錄包裝：成功與 429 都記，結果與錯誤原樣傳出；沒送出不記", async () => {
    const { quota } = await load();
    await quota.withGroqQuota(MODEL, async () => ({ rateLimit: null }));
    expect(quotaRow()).toBeUndefined();
    const result = { rateLimit: { limitRequests: "100", remainingRequests: "42", resetRequests: "1m" } };
    expect(await quota.withGroqQuota(MODEL, async () => result)).toBe(result);
    await vi.waitFor(() => expect(quotaRow()).toMatchObject({ remaining_requests: 42 }));
    const error = 'Groq API returned error (429): {"limitRequests":"100","remainingRequests":"0","resetRequests":"1m","retryAfter":"864"}';
    await expect(quota.withGroqQuota(MODEL, () => Promise.reject(error))).rejects.toBe(error);
    await vi.waitFor(() => expect(quotaRow()).toMatchObject({ remaining_requests: 0, is_wait_known: 1 }));
  });

  it("只有 Groq 的成功與 429 會記；其他服務與其他錯誤不記", async () => {
    const { quota } = await load();
    const headers = new Headers({ "x-ratelimit-limit-requests": "100", "x-ratelimit-remaining-requests": "9", "x-ratelimit-reset-requests": "1m" });
    expect(quota.recordGroqResponse("openai", LLM, 1, { ok: true, status: 200, headers })).toBeNull();
    expect(quota.recordGroqResponse("groq", LLM, 1, { ok: false, status: 500, headers })).toBeNull();
    expect(quotaRow(LLM)).toBeUndefined();
    quota.recordGroqResponse("groq", LLM, 1, { ok: true, status: 200, headers });
    await vi.waitFor(() => expect(quotaRow(LLM)).toMatchObject({ remaining_requests: 9 }));
  });
});

describe("migration v11", () => {
  it.each(["ADD COLUMN failure_kind", "ADD COLUMN failure_status", "CREATE TABLE IF NOT EXISTS groq_quota"])(
    "在「%s」中斷後重開可以接著升級，舊記錄還在",
    async (failOn) => {
      state.failOn = failOn;
      await load().catch(() => undefined);
      expect(state.failOn).toBeNull();
      const version = () => state.connection.prepare("SELECT MAX(version) AS v FROM schema_version").get();
      expect(version()).toMatchObject({ v: 10 });
      state.connection.exec("INSERT INTO transcriptions (id,timestamp,raw_text,recording_duration_ms,transcription_duration_ms,char_count,trigger_mode) VALUES ('old',1,'舊',1,1,1,'hold')");
      vi.resetModules();
      await load();
      expect(version()).toMatchObject({ v: 11 });
      expect(state.connection.prepare("SELECT raw_text, failure_kind FROM transcriptions WHERE id='old'").get()).toMatchObject({ raw_text: "舊", failure_kind: null });
      expect(quotaRow()).toBeUndefined();
    },
  );
});

describe("額度摘要", () => {
  async function summarize() {
    const loaded = await load();
    const scope = effectScope();
    const summary = scope.run(() => loaded.useQuotaSummary())!;
    return { ...loaded, summary, stop: () => scope.stop() };
  }

  it("用這台最近 1 小時與 24 小時估算，每筆至少 10 秒，模型分開算", async () => {
    const { history, summary, stop } = await summarize();
    insertUsage(MODEL, "whisper", 60, 2_000);
    insertUsage(MODEL, "whisper", 3_500, 890_000);
    insertUsage(MODEL, "whisper", 3_700, 100_000);
    insertUsage(MODEL, "whisper", 86_300, 100_000);
    insertUsage(MODEL, "whisper", 86_500, 5_000_000);
    insertUsage("whisper-large-v3-turbo", "whisper", 60, 5_000_000);
    await history.refreshDashboard();
    expect(history.dashboardStats.recentUsageByModel[MODEL]).toMatchObject({
      requestCount: 4, lastHourBilledAudioMs: 900_000, billedAudioMs: 1_100_000,
    });
    // 一小時上限 1,800 秒用掉 900 秒，是最少的一項
    expect(summary.quotaLeftLabel.value).toBe("免費額度 剩 50%（這台估算）");
    stop();
  });

  it("沒有標頭時，次數用這台的記錄對免費上限每天 100 次計算", async () => {
    const { history, summary, stop } = await summarize();
    for (let i = 0; i < 30; i++) insertUsage(MODEL, "whisper", 7_200, 1_000);
    for (let i = 0; i < 40; i++) insertUsage(LLM, "chat", 60, null, 1);
    await history.refreshDashboard();
    const labels = summary.quotaDimensionList.value.map((d) => `${d.remainingPercent}% ${d.label}`);
    expect(labels[0]).toBe("70% Whisper 30/100 次（這台估算）");
    expect(labels[3]).toBe("60% LLM 40/100 次（這台估算）");
    stop();
  });

  it("整理用量也計入同模型的次數與 tokens", async () => {
    const { history, summary, stop } = await summarize();
    insertUsage(LLM, "chat", 60, null, 150_000);
    insertUsage(LLM, "vocabulary_analysis", 60, null, 30_000);
    await history.refreshDashboard();
    expect(history.dashboardStats.recentUsageByModel[LLM]).toMatchObject({ requestCount: 2, totalTokens: 180_000 });
    expect(summary.quotaLeftLabel.value).toBe("免費額度 剩 10%（這台估算）");
    stop();
  });

  it("429 後顯示用完與等待時間，時間到自己恢復；沒給秒數就不寫時間", async () => {
    vi.useFakeTimers({ now: NOW, toFake: ["Date", "setInterval", "clearInterval"] });
    const { quota, history, summary, stop } = await summarize();
    const blocked = (sentAt: number, retryAfterSecs: number | null) => quota.recordGroqQuota({
      model: MODEL, sentAt, isRateLimited: true,
      info: { limitRequests: null, remainingRequests: null, resetRequestsMs: null, retryAfterSecs },
    });
    await blocked(1, 864);
    await history.refreshDashboard();
    expect(summary.quotaBlockedLabel.value).toBe("Groq 額度用完，約 15 分鐘後可再試");
    vi.advanceTimersByTime(853_000);
    expect(summary.quotaBlockedLabel.value).toBe("Groq 額度用完，約 14 秒後可再試");
    vi.advanceTimersByTime(20_000);
    expect(summary.isQuotaBlocked.value).toBe(false);
    await blocked(2, null);
    await history.refreshDashboard();
    expect(summary.quotaBlockedLabel.value).toBe("Groq 額度用完");
    stop();
  });

  it("付費帳號不套免費上限；被 429 擋住時仍顯示用完", async () => {
    const { quota, history, summary, stop } = await summarize();
    const send = (model: string, sentAt: number, isRateLimited: boolean) => quota.recordGroqQuota({
      model, sentAt, isRateLimited,
      info: { limitRequests: 200_000, remainingRequests: 199_000, resetRequestsMs: 1, retryAfterSecs: isRateLimited ? 30 : null },
    });
    await send(MODEL, 1, false);
    await send(LLM, 1, false);
    await history.refreshDashboard();
    expect(summary.hasFreeQuota.value).toBe(false);
    expect(summary.hasAnyPaidProvider.value).toBe(true);
    await send(MODEL, 2, true);
    await history.refreshDashboard();
    expect(summary.isQuotaBlocked.value).toBe(true);
    stop();
  });

  it("只有語音回報過付費上限時，整理也當付費，不顯示免費百分比", async () => {
    const { quota, history, summary, stop } = await summarize();
    await quota.recordGroqQuota({
      model: MODEL, sentAt: 1, isRateLimited: false,
      info: { limitRequests: 200_000, remainingRequests: 1, resetRequestsMs: 1, retryAfterSecs: null },
    });
    await history.refreshDashboard();
    expect(summary.hasFreeQuota.value).toBe(false);
    stop();
  });

  it("計時器跳動前收到 429，等待時間不多算；百分比不因浮點數少 1", async () => {
    vi.useFakeTimers({ now: NOW, toFake: ["Date", "setInterval", "clearInterval"] });
    const { quota, history, summary, stop } = await summarize();
    vi.advanceTimersByTime(9_000);
    await quota.recordGroqQuota({
      model: MODEL, sentAt: 1, isRateLimited: true,
      info: { limitRequests: 100, remainingRequests: 29, resetRequestsMs: 3_600_000, retryAfterSecs: 60 },
    });
    await history.refreshDashboard();
    expect(summary.quotaBlockedLabel.value).toBe("Groq 額度用完，約 1 分鐘後可再試");
    expect(summary.quotaLeftLabel.value).toBe("免費額度 剩 29%");
    stop();
  });

  it("較早開始的查詢較晚回來，不蓋掉新的額度", async () => {
    const { quota, history, summary, stop } = await summarize();
    let release = () => {};
    state.holdOnce = new Promise<void>((resolve) => { release = resolve; });
    const stale = history.refreshDashboard();
    await quota.recordGroqQuota({
      model: MODEL, sentAt: 1, isRateLimited: true,
      info: { limitRequests: null, remainingRequests: null, resetRequestsMs: null, retryAfterSecs: 864 },
    });
    await history.refreshDashboard();
    release();
    await stale;
    expect(summary.isQuotaBlocked.value).toBe(true);
    stop();
  });

  it("標頭的重置時間過了，次數回到滿格", async () => {
    vi.useFakeTimers({ now: NOW, toFake: ["Date", "setInterval", "clearInterval"] });
    const { quota, history, summary, stop } = await summarize();
    await quota.recordGroqQuota({
      model: MODEL, sentAt: 1, isRateLimited: false,
      info: { limitRequests: 100, remainingRequests: 10, resetRequestsMs: 60_000, retryAfterSecs: null },
    });
    await history.refreshDashboard();
    expect(summary.quotaLeftLabel.value).toBe("免費額度 剩 10%");
    vi.advanceTimersByTime(60_000);
    expect(summary.quotaLeftLabel.value).toBe("免費額度 剩 100%");
    stop();
  });
});

describe("記錄與用量", () => {
  const record = (over = {}) => ({
    id: "r1", timestamp: 1, rawText: "", processedText: null, recordingDurationMs: 1, transcriptionDurationMs: 0,
    enhancementDurationMs: null, charCount: 0, triggerMode: "hold" as const, wasEnhanced: false, wasModified: null,
    createdAt: "", audioFilePath: null, status: "failed" as const, isEditMode: false, editSourceText: null, ...over,
  });
  const usage = (transcriptionId: string) => ({
    id: crypto.randomUUID(), transcriptionId, apiType: "whisper" as const, model: MODEL, promptTokens: null, completionTokens: null,
    totalTokens: null, promptTimeMs: null, completionTimeMs: null, totalTimeMs: null, audioDurationMs: 1, estimatedCostCeiling: 0,
  });

  it("失敗原因存得進、讀得回；成功後清掉，成功記錄不會被標成失敗", async () => {
    const { history } = await load();
    await history.addTranscription(record({ failure: { kind: "rate_limited", status: 429 } }));
    await history.fetchTranscriptionList();
    expect(history.transcriptionList[0].failure).toEqual({ kind: "rate_limited", status: 429 });
    await history.updateTranscriptionFailure("r1", { kind: "network", status: null });
    expect(history.transcriptionList[0].failure).toEqual({ kind: "network", status: null });
    await history.updateTranscriptionOnRetrySuccess({
      id: "r1", rawText: "好", processedText: null, transcriptionDurationMs: 1, enhancementDurationMs: null, wasEnhanced: false, charCount: 1,
    });
    await history.updateTranscriptionFailure("r1", { kind: "network", status: null });
    expect(state.connection.prepare("SELECT status, failure_kind, failure_status FROM transcriptions").get())
      .toMatchObject({ status: "success", failure_kind: null, failure_status: null });
  });

  it("用量寫入後通知記錄頁重算", async () => {
    const { history } = await load();
    const { emitTo } = await import("@tauri-apps/api/event");
    await history.addTranscription(record());
    vi.mocked(emitTo).mockClear();
    await history.addApiUsage(usage("r1"));
    expect(emitTo).toHaveBeenCalledWith("main-window", "quota:changed");
  });

  it("從另一個視窗更新失敗原因時，請記錄頁重抓", async () => {
    const { history } = await load();
    const { emitTo } = await import("@tauri-apps/api/event");
    await history.addTranscription(record());
    vi.mocked(emitTo).mockClear();
    await history.updateTranscriptionFailure("r1", { kind: "rate_limited", status: 429 });
    expect(emitTo).toHaveBeenCalledWith("main-window", "transcription:completed", { id: "r1" });
  });

  it("記錄先被刪掉時，晚到的用量不寫入也不報錯", async () => {
    const { history } = await load();
    await history.addTranscription(record());
    await history.deleteTranscription("r1");
    await history.addApiUsage(usage("r1"));
    expect(state.connection.prepare("SELECT COUNT(*) AS n FROM api_usage").get()).toMatchObject({ n: 0 });
  });
});

describe("換金鑰", () => {
  it("儲存或刪除 Groq 金鑰後，舊帳號的額度作廢", async () => {
    const { quota } = await load();
    vi.doUnmock("../../src/stores/useSettingsStore");
    vi.doMock("@tauri-apps/api/core", () => ({ invoke: vi.fn().mockResolvedValue(undefined) }));
    vi.doMock("@tauri-apps/plugin-store", () => ({
      load: async () => ({ get: vi.fn(), set: vi.fn(), delete: vi.fn(), save: vi.fn() }),
    }));
    const { useSettingsStore } = await import("../../src/stores/useSettingsStore");
    const settingsStore = useSettingsStore();
    const block = (sentAt: number) => quota.recordGroqQuota({
      model: MODEL, sentAt, isRateLimited: true,
      info: { limitRequests: 100, remainingRequests: 0, resetRequestsMs: 1, retryAfterSecs: 60 },
    });
    for (const change of [() => settingsStore.saveApiKey("test-key"), () => settingsStore.deleteApiKey()]) {
      await block(Date.now() + 10_000);
      expect(quotaRow()).toBeDefined();
      await change();
      expect(quotaRow()).toBeUndefined();
    }
  });
});
