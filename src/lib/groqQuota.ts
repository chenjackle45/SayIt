import { getDatabase } from "./database";
import { extractErrorMessage } from "./errorText";

/** Groq 每個回應帶的額度資訊；標頭缺漏或格式不對時該欄是 null。 */
export interface GroqQuotaInfo {
  /** 每天次數上限（官方：這組標頭永遠是每天次數） */
  limitRequests: number | null;
  remainingRequests: number | null;
  resetRequestsMs: number | null;
  /** 只有 429 會帶 */
  retryAfterSecs: number | null;
}

/** 某個模型最近一次的額度狀態（資料庫 groq_quota 的一列）。 */
export interface GroqQuotaState {
  limitRequests: number | null;
  remainingRequests: number | null;
  resetAt: number | null;
  blockedUntil: number | null;
  /** false＝Groq 沒給等待秒數，blockedUntil 是我們自己估的，不能顯示成時間 */
  isWaitKnown: boolean;
}

/** Groq 沒給等待秒數時先當作擋 60 秒（每分鐘上限最久就是一分鐘）。 */
const UNKNOWN_WAIT_MS = 60_000;

const DURATION_UNIT_MS: Record<string, number> = { d: 86_400_000, h: 3_600_000, m: 60_000, s: 1_000, ms: 1 };

function parseCount(value: string | null | undefined): number | null {
  return value && /^\d+$/.test(value.trim()) ? Number(value) : null;
}

/** 解析 Groq 的時間長度，例：「2m59.56s」「7.66s」「120ms」。 */
export function parseGroqDurationMs(value: string | null | undefined): number | null {
  const text = value?.trim() ?? "";
  if (!/^(?:\d+(?:\.\d+)?(?:ms|d|h|m|s))+$/.test(text)) return null;
  let total = 0;
  for (const [, amount, unit] of text.matchAll(/(\d+(?:\.\d+)?)(ms|d|h|m|s)/g)) {
    total += Number(amount) * DURATION_UNIT_MS[unit];
  }
  return Math.round(total);
}

/** Rust 傳回來的原始標頭文字；欄位對應 `transcription.rs` 的 GroqRateLimit。 */
export interface RawGroqRateLimit {
  limitRequests?: string | null;
  remainingRequests?: string | null;
  resetRequests?: string | null;
  retryAfter?: string | null;
}

export function parseGroqQuota(raw: RawGroqRateLimit | null | undefined): GroqQuotaInfo {
  const limit = parseCount(raw?.limitRequests);
  const limitRequests = limit ? limit : null;
  const remaining = parseCount(raw?.remainingRequests);
  // 不知道何時回滿的剩餘次數會一直停在舊數字，寧可不用
  const resetRequestsMs = parseGroqDurationMs(raw?.resetRequests);
  return {
    limitRequests,
    remainingRequests:
      limitRequests !== null && resetRequestsMs !== null && remaining !== null && remaining <= limitRequests
        ? remaining
        : null,
    resetRequestsMs,
    retryAfterSecs: parseCount(raw?.retryAfter),
  };
}

export function readGroqQuotaHeaders(headers: Headers | undefined): GroqQuotaInfo {
  return parseGroqQuota({
    limitRequests: headers?.get("x-ratelimit-limit-requests"),
    remainingRequests: headers?.get("x-ratelimit-remaining-requests"),
    resetRequests: headers?.get("x-ratelimit-reset-requests"),
    retryAfter: headers?.get("retry-after"),
  });
}

/** 轉錄錯誤是 429 時取出額度資訊；不是 429 回 null。Rust 端格式：`… error (429): {JSON}`。 */
export function readGroqQuotaFromError(error: unknown): GroqQuotaInfo | null {
  const match = extractErrorMessage(error).match(/Groq API (?:returned )?error \(429\):?\s*(.*)$/s);
  if (!match) return null;
  try {
    return parseGroqQuota(JSON.parse(match[1]) as RawGroqRateLimit);
  } catch {
    return parseGroqQuota(null);
  }
}

// 換金鑰的時間存成一列；在那之前送出的請求屬於舊帳號，晚回來也不寫
const KEY_CHANGED_ROW = "";

// 兩個視窗都會寫：用「送出時間」決定新舊，單一語句完成，不先查再寫。
// 上限只在這次有拿到時才換，付費帳號偶爾缺標頭不會退回免費上限。
const UPSERT_QUOTA_SQL = `
  INSERT INTO groq_quota (model, limit_requests, remaining_requests, reset_at, blocked_until, is_wait_known, sent_at)
  SELECT $1, $2, $3, $4, $5, $6, $7
  WHERE $7 > COALESCE((SELECT sent_at FROM groq_quota WHERE model = '${KEY_CHANGED_ROW}'), 0)
  ON CONFLICT(model) DO UPDATE SET
    limit_requests = COALESCE(excluded.limit_requests, limit_requests),
    remaining_requests = excluded.remaining_requests,
    reset_at = excluded.reset_at,
    blocked_until = excluded.blocked_until,
    is_wait_known = excluded.is_wait_known,
    sent_at = excluded.sent_at
  WHERE excluded.sent_at >= sent_at
`;

let notifyQuotaChanged: () => void = () => {};

/** 額度寫入後要通知誰由 store 決定；lib 不直接碰 Tauri 事件。 */
export function setGroqQuotaChangedNotifier(notify: () => void): void {
  notifyQuotaChanged = notify;
}

/** 記下一次 Groq 回應的額度。記不成只寫日誌，絕不影響轉錄、整理與貼上。 */
export async function recordGroqQuota(params: {
  model: string;
  sentAt: number;
  isRateLimited: boolean;
  info: GroqQuotaInfo;
}): Promise<void> {
  const { model, sentAt, isRateLimited, info } = params;
  const now = Date.now();
  const waitMs = info.retryAfterSecs !== null ? info.retryAfterSecs * 1000 : UNKNOWN_WAIT_MS;
  try {
    await getDatabase().execute(UPSERT_QUOTA_SQL, [
      model,
      info.limitRequests,
      info.remainingRequests,
      info.resetRequestsMs !== null ? now + info.resetRequestsMs : null,
      isRateLimited ? now + waitMs : null,
      isRateLimited && info.retryAfterSecs !== null ? 1 : 0,
      sentAt,
    ]);
    notifyQuotaChanged();
  } catch (error) {
    console.error(`[groqQuota] record failed: ${extractErrorMessage(error)}`);
  }
}

/** 包住一次語音轉錄：成功或 429 都記下額度，結果與錯誤原樣往外傳。沒送出的不記。 */
export async function withGroqQuota<T extends { rateLimit?: RawGroqRateLimit | null }>(
  model: string,
  send: () => Promise<T>,
): Promise<T> {
  const sentAt = Date.now();
  try {
    const result = await send();
    if (result?.rateLimit) {
      void recordGroqQuota({ model, sentAt, isRateLimited: false, info: parseGroqQuota(result.rateLimit) });
    }
    return result;
  } catch (error) {
    const info = readGroqQuotaFromError(error);
    if (info) void recordGroqQuota({ model, sentAt, isRateLimited: true, info });
    throw error;
  }
}

/** 用 Groq 送出的文字請求收到回應後呼叫；其他服務、其他錯誤狀態不記。 */
export function recordGroqResponse(
  providerId: string,
  model: string,
  sentAt: number,
  response: Pick<Response, "ok" | "status" | "headers">,
): GroqQuotaInfo | null {
  const isRateLimited = response.status === 429;
  if (providerId !== "groq" || !(response.ok || isRateLimited)) return null;
  const info = readGroqQuotaHeaders(response.headers);
  void recordGroqQuota({ model, sentAt, isRateLimited, info });
  return info;
}

/** 換金鑰可能換了帳號：舊帳號的額度狀態作廢，還沒回來的舊請求也不能再寫。 */
export async function clearGroqQuota(): Promise<void> {
  try {
    const db = getDatabase();
    await db.execute(
      `INSERT INTO groq_quota (model, sent_at) VALUES ($1, $2)
       ON CONFLICT(model) DO UPDATE SET sent_at = excluded.sent_at`,
      [KEY_CHANGED_ROW, Date.now()],
    );
    await db.execute("DELETE FROM groq_quota WHERE model <> $1", [KEY_CHANGED_ROW]);
    notifyQuotaChanged();
  } catch (error) {
    console.error(`[groqQuota] clear failed: ${extractErrorMessage(error)}`);
  }
}
