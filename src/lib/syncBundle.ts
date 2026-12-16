/**
 * §4.3 同步欄位 ← useSettingsStore
 * uiLocale ← selectedLocale（已解析的介面語言）
 * whisperModel ← selectedWhisperModelId
 * transcriptionLocale ← selectedTranscriptionLocale（保留 auto）
 * llmProvider / llmModel ← selectedLlmProviderId / selectedLlmModelId
 * promptMode / customPrompt ← promptMode / aiPrompt（保留未啟用的自訂內容）
 * shortText.enabled / chars ← isEnhancementThresholdEnabled / enhancementThresholdCharCount
 * theme ← themeMode
 */
import type { VocabularyEntry } from "../types/vocabulary";
import type { LlmProviderId } from "./modelRegistry";
import { selectWhisperVocabulary } from "./vocabularySelection";

export const SYNC_PROVIDERS: readonly LlmProviderId[] = ["groq", "openai", "anthropic", "gemini"];
const TRANSFERABLE_KEY = /^[\x21-\x7E]{1,512}$/;

export interface SyncBundleInput {
  // null 表示讀取失敗，未設定的服務則是空字串或省略。
  keys: Partial<Record<LlmProviderId, string | null>>;
  settings: {
    selectedLocale: string;
    selectedWhisperModelId: string;
    selectedTranscriptionLocale: string;
    selectedLlmProviderId: LlmProviderId;
    selectedLlmModelId: string;
    promptMode: string;
    aiPrompt: string;
    isEnhancementThresholdEnabled: boolean;
    enhancementThresholdCharCount: number;
    themeMode: string;
    isSmartDictionaryEnabled: boolean;
  };
  vocabulary: {
    entries: VocabularyEntry[];
    applied: { vocabularyId: string; misheard: string }[];
    recentRawTexts: string[];
  } | null;
  now: number;
}

export function buildSyncBundle(input: SyncBundleInput) {
  const { settings: source, vocabulary } = input;
  if (!vocabulary) return { error: "VOCAB_UNREADABLE" } as const;
  if (vocabulary.entries.length > 20_000) return { error: "TOO_MANY_TERMS" } as const;
  if (Array.from(source.aiPrompt).length > 20_000) return { error: "PROMPT_TOO_LONG" } as const;

  const keys: Partial<Record<LlmProviderId, string>> = {};
  const skipped: LlmProviderId[] = [];
  for (const provider of SYNC_PROVIDERS) {
    const raw = input.keys[provider];
    const value = raw?.trim();
    if (value && TRANSFERABLE_KEY.test(value)) keys[provider] = value;
    else if (provider === "groq") {
      if (raw === null) return { error: "GROQ_UNREADABLE" } as const;
      if (!value) return { error: "NO_GROQ" } as const;
      return { error: "GROQ_INVALID" } as const;
    } else if (raw === null || value) skipped.push(provider);
  }

  const settings = {
    uiLocale: source.selectedLocale,
    whisperModel: source.selectedWhisperModelId,
    transcriptionLocale: source.selectedTranscriptionLocale,
    llmProvider: source.selectedLlmProviderId,
    llmModel: source.selectedLlmModelId,
    promptMode: source.promptMode,
    customPrompt: source.aiPrompt,
    shortText: { enabled: source.isEnhancementThresholdEnabled, chars: source.enhancementThresholdCharCount },
    theme: source.themeMode,
  };

  // fetchTermList 已依 weight DESC, created_at DESC 排好，同分沿用原順序。
  const { entries, applied, recentRawTexts } = vocabulary;
  const selected = selectWhisperVocabulary(entries, recentRawTexts, source.isSmartDictionaryEnabled, input.now);
  const ranks = new Map(selected.map((term, index) => [term, index + 1]));
  const replacements = new Map<string, string[]>();
  for (const { vocabularyId, misheard } of applied) {
    const list = replacements.get(vocabularyId) ?? [];
    list.push(misheard);
    replacements.set(vocabularyId, list);
  }
  const vocab = entries.map((entry) => ({
    t: entry.term, w: entry.weight, s: entry.source, c: entry.correctionCount,
    wr: ranks.get(entry.term) ?? null, r: replacements.get(entry.id) ?? [],
  }));
  const providers = Object.keys(keys);
  return {
    json: JSON.stringify({ v: 2, keys, settings, vocab }),
    summary: {
      keyCount: providers.length, providers, skipped,
      // 服務和模型算一項。
      settingsCount: Object.keys(settings).length - 1,
      vocabCount: vocab.length,
    },
  };
}
