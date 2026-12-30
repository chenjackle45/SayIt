import type { RawGroqRateLimit } from "../lib/groqQuota";

export interface AudioInputDeviceInfo {
  name: string;
}

export interface WaveformPayload {
  levels: number[];
}

export interface AudioPreviewLevelPayload {
  level: number;
}

export interface StopRecordingResult {
  recordingDurationMs: number;
  peakEnergyLevel: number;
  rmsEnergyLevel: number;
}

export interface TranscriptionResult {
  rawText: string;
  /** 實際送出 WAV 的音訊毫秒數；本機無人聲未送出為 0。 */
  sentAudioDurationMs: number;
  transcriptionDurationMs: number;
  noSpeechProbability: number;
  /** Peak energy 0.0..=1.0 of the source audio. 0 for the live path (energy comes
   *  from StopRecordingResult); populated by retranscribe_from_file for history retries. */
  peakEnergyLevel: number;
  /** RMS energy 0.0..=1.0 of the source audio. See peakEnergyLevel. */
  rmsEnergyLevel: number;
  /** Groq 回應標頭的原始文字；本機判定沒人聲而沒送出時為 null */
  rateLimit?: RawGroqRateLimit | null;
}
