import { invoke } from "@tauri-apps/api/core";
import { enhanceText, type ApiKeySource } from "./enhancer";
import {
  extractErrorMessage,
  getEnhancementErrorMessage,
  getTranscriptionErrorMessage,
} from "./errorUtils";
import type { LlmModelId, WhisperModelId } from "./modelRegistry";

export interface TestSuccess {
  ok: true;
  durationMs: number;
}

export interface TestFailure {
  ok: false;
  durationMs: number;
  errorMessage: string;
  status?: number;
}

export type TestResult = TestSuccess | TestFailure;

export async function testLlmConnection(
  modelId: LlmModelId,
  apiKey: ApiKeySource,
): Promise<TestResult> {
  const start = performance.now();
  try {
    await enhanceText("ping", apiKey, {
      modelId,
      systemPrompt: "Reply with the word OK only.",
      maxTokens: 50,
    });
    return { ok: true, durationMs: elapsed(start) };
  } catch (err) {
    return {
      ok: false,
      durationMs: elapsed(start),
      errorMessage: getEnhancementErrorMessage(err),
    };
  }
}

export async function testWhisperConnection(
  modelId: WhisperModelId,
  apiKey: ApiKeySource,
): Promise<TestResult> {
  const start = performance.now();
  try {
    const value = typeof apiKey === "function" ? await apiKey() : apiKey;
    await invoke("test_whisper_connection", { apiKey: value, modelId });
    return { ok: true, durationMs: elapsed(start) };
  } catch (err) {
    return {
      ok: false,
      durationMs: elapsed(start),
      errorMessage: getTranscriptionErrorMessage(err),
      status: Number(extractErrorMessage(err).match(/Groq API returned error \((\d{3})\)/)?.[1]) || undefined,
    };
  }
}

function elapsed(start: number): number {
  return Math.round(performance.now() - start);
}
