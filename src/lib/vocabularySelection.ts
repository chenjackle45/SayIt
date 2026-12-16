import type { VocabularyEntry, VocabularyReplacementEntry } from "../types/vocabulary";
import { findTermOccurrences } from "./vocabularyMatching";

export interface AiVocabularyCandidate {
  term: string;
  replacements: string[];
}

/** 最近 300 筆原始辨識出現達此次數的 AI 詞，視為 Whisper 已會寫 */
const RECOGNIZED_RAW_HIT_THRESHOLD = 3;

function timestamp(value: string): number {
  return Date.parse(value.includes("T") ? value : value.replace(" ", "T") + "Z");
}

export function selectWhisperVocabulary(
  vocabulary: VocabularyEntry[],
  recentRawTexts: string[],
  smartLearningEnabled: boolean,
  now: number,
): string[] {
  const recentTexts = recentRawTexts.slice(0, 300);
  const rawHitCounts = new Map<string, number>();
  const countRawHits = (term: string): number => {
    let count = rawHitCounts.get(term);
    if (count === undefined) {
      count = recentTexts.filter((text) => findTermOccurrences(text, term).length > 0).length;
      rawHitCounts.set(term, count);
    }
    return count;
  };
  // 原始辨識已常寫對的 AI 詞排到其他 AI 詞之後，名額讓給 Whisper 還不會的詞（v0.18）。
  const isRecognized = (entry: VocabularyEntry): boolean =>
    smartLearningEnabled && entry.source === "ai" && countRawHits(entry.term) >= RECOGNIZED_RAW_HIT_THRESHOLD;
  return vocabulary.filter((entry) => {
    if (entry.source === "manual") return true;
    if (entry.correctionCount < 1) return false;
    if (!smartLearningEnabled) return true;
    if (entry.lastCorrectedAt && now - timestamp(entry.lastCorrectedAt) < 30 * 86400000) return true;
    return countRawHits(entry.term) < 8;
  }).sort((a, b) => {
    if (a.source !== b.source) return a.source === "manual" ? -1 : 1;
    if (a.source === "manual") return timestamp(b.createdAt) - timestamp(a.createdAt);
    // 先比改正次數：降序後若又被聽錯，改正一次就回到前面（自癒）。
    return b.correctionCount - a.correctionCount ||
      Number(isRecognized(a)) - Number(isRecognized(b)) ||
      (b.lastCorrectedAt ? timestamp(b.lastCorrectedAt) : 0) - (a.lastCorrectedAt ? timestamp(a.lastCorrectedAt) : 0);
  }).map((entry) => entry.term);
}

function editDistance(left: string[], right: string[]): number {
  let previous = Array.from({ length: right.length + 1 }, (_, i) => i);
  for (let i = 0; i < left.length; i++) {
    const current = [i + 1];
    for (let j = 0; j < right.length; j++) {
      current.push(Math.min(current[j] + 1, previous[j + 1] + 1, previous[j] + (left[i] === right[j] ? 0 : 1)));
    }
    previous = current;
  }
  return previous[right.length];
}

function matchingRatio(term: string, rawText: string): number | null {
  const characters = Array.from(term.toLowerCase());
  if (/[\p{Script=Han}\p{Script=Hiragana}\p{Script=Katakana}\p{Script=Hangul}]/u.test(term)) {
    const raw = Array.from(rawText.toLowerCase());
    let best: number | null = null;
    for (let i = 0; i <= raw.length - characters.length; i++) {
      const matches = characters.filter((character, j) => character === raw[i + j]).length;
      if (matches >= Math.ceil(characters.length / 2)) best = Math.max(best ?? 0, matches / characters.length);
    }
    return best;
  }
  if (findTermOccurrences(rawText, term).length > 0) return 1;
  let best: number | null = null;
  for (const word of rawText.toLowerCase().match(/[\p{Script=Latin}\p{M}\p{N}_]+(?:[.+#-]+[\p{Script=Latin}\p{M}\p{N}_]*)*/gu) ?? []) {
    const distance = editDistance(characters, Array.from(word));
    if (distance <= Math.floor(characters.length / 3)) {
      const wordCharacters = Array.from(word);
      const matches = characters.filter((character, index) => character === wordCharacters[index]).length;
      best = Math.max(best ?? 0, matches / characters.length);
    }
  }
  return best;
}

/** 只送使用者在收件匣確認過（applied）的聽錯配對：自動學到的配對先當建議，避免回推出錯時悄悄污染整理 */
export function selectAiVocabulary(
  vocabulary: Pick<VocabularyEntry, "id" | "term" | "source" | "correctionCount">[],
  replacements: Pick<VocabularyReplacementEntry, "vocabularyId" | "status" | "misheard">[],
  rawText: string,
): AiVocabularyCandidate[] {
  return vocabulary.map((entry) => ({
    entry,
    replacements: replacements.filter((pair) => pair.vocabularyId === entry.id && pair.status === "applied" && findTermOccurrences(rawText, pair.misheard).length > 0).map((pair) => pair.misheard),
    ratio: matchingRatio(entry.term, rawText),
  })).filter((candidate) => candidate.replacements.length > 0 || candidate.ratio !== null)
    .sort((a, b) => Number(b.replacements.length > 0) - Number(a.replacements.length > 0) ||
      (b.ratio ?? 0) - (a.ratio ?? 0) || Number(b.entry.source === "manual") - Number(a.entry.source === "manual") ||
      b.entry.correctionCount - a.entry.correctionCount)
    .slice(0, 20)
    .map(({ entry, replacements }) => ({ term: entry.term, replacements }));
}

export function formatAiVocabularyCandidate({ term, replacements }: AiVocabularyCandidate): string {
  return replacements.length === 0 ? term :
    `${term} (${replacements.map((misheard) => `${misheard} → ${term}`).join("; ")})`;
}
