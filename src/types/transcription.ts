import type { GroqQuotaState } from "../lib/groqQuota";
import type { TriggerMode } from "./index";

export type TranscriptionStatus = "success" | "failed";

export type TranscriptionFailureKind =
  | "rate_limited"
  | "invalid_key"
  | "missing_key"
  | "keychain"
  | "invalid_audio"
  | "too_large"
  | "server_error"
  | "http_error"
  | "network"
  | "too_short"
  | "no_speech"
  | "paste_failed"
  | "edit_failed"
  | "unknown";

export interface TranscriptionFailure {
  kind: TranscriptionFailureKind;
  /** HTTP 狀態碼；不是 HTTP 錯誤時為 null */
  status: number | null;
}

export interface TranscriptionRecord {
  id: string;
  timestamp: number;
  rawText: string;
  processedText: string | null;
  recordingDurationMs: number;
  transcriptionDurationMs: number;
  enhancementDurationMs: number | null;
  charCount: number;
  triggerMode: TriggerMode;
  wasEnhanced: boolean;
  wasModified: boolean | null;
  createdAt: string;
  audioFilePath: string | null;
  status: TranscriptionStatus;
  isEditMode: boolean;
  editSourceText: string | null;
  /** 失敗原因；成功記錄與 v11 以前的舊記錄沒有 */
  failure?: TranscriptionFailure | null;
}

export interface DailyQuotaUsage {
  whisperRequestCount: number;
  whisperBilledAudioMs: number;
  llmRequestCount: number;
  llmTotalTokens: number;
  vocabularyAnalysisRequestCount: number;
  vocabularyAnalysisTotalTokens: number;
}

/** 這台電腦最近 24 小時對某個模型送出的量（滾動計算，不在午夜歸零）。 */
export interface GroqModelUsage {
  requestCount: number;
  totalTokens: number;
  billedAudioMs: number;
  lastHourBilledAudioMs: number;
}

export interface DashboardStats {
  totalTranscriptions: number;
  totalCharacters: number;
  totalRecordingDurationMs: number;
  todayTranscriptions: number;
  todayCharacters: number;
  weekCharacters: number;
  estimatedTimeSavedMs: number;
  dailyQuotaUsage: DailyQuotaUsage;
  recentUsageByModel: Record<string, GroqModelUsage>;
  groqQuotaByModel: Record<string, GroqQuotaState>;
}

export type ApiType = "whisper" | "chat" | "vocabulary_analysis";

export interface ChatUsageData {
  promptTokens: number;
  completionTokens: number;
  totalTokens: number;
  promptTimeMs?: number;
  completionTimeMs?: number;
  totalTimeMs?: number;
}

export interface EnhanceResult {
  text: string;
  usage: ChatUsageData | null;
  /** true 表示 LLM 回了空內容、text 是退回的原文（不是真正的整理結果）。 */
  isRawFallback?: boolean;
}

export interface ApiUsageRecord {
  id: string;
  transcriptionId: string;
  apiType: ApiType;
  model: string;
  promptTokens: number | null;
  completionTokens: number | null;
  totalTokens: number | null;
  promptTimeMs: number | null;
  completionTimeMs: number | null;
  totalTimeMs: number | null;
  audioDurationMs: number | null;
  estimatedCostCeiling: number;
}

