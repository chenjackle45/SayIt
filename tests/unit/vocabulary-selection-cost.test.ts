import { describe, expect, it, vi } from "vitest";
import type { VocabularyEntry } from "../../src/types/vocabulary";

const findTermOccurrences = vi.hoisted(() => vi.fn<(text: string, term: string) => number[]>());
vi.mock("../../src/lib/vocabularyMatching", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../src/lib/vocabularyMatching")>();
  findTermOccurrences.mockImplementation(actual.findTermOccurrences);
  return { ...actual, findTermOccurrences };
});

const { selectWhisperVocabulary } = await import("../../src/lib/vocabularySelection");

describe("Whisper 選詞成本", () => {
  it("每個詞對最近300筆只掃一次（排序比較不重掃）", () => {
    const vocabulary: VocabularyEntry[] = Array.from({ length: 200 }, (_, i) => ({
      id: `詞${i}`, term: `詞${i}`, weight: 1, source: "ai", isReviewed: true,
      correctionCount: 1, lastCorrectedAt: null, createdAt: "2026-01-01 00:00:00",
    }));
    const texts = Array(300).fill("沒有命中的句子");
    findTermOccurrences.mockClear();
    selectWhisperVocabulary(vocabulary, texts, true, Date.parse("2026-11-27T00:00:00Z"));
    expect(findTermOccurrences.mock.calls.length).toBeLessThanOrEqual(200 * 300);
  });
});
