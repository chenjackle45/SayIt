import { describe, expect, it } from "vitest";
import { dropRepeatedSentence } from "../../src/lib/repeatedSentence";
import cases from "../fixtures/repeated-sentence.json";

describe("dropRepeatedSentence（三端共用案例，#103）", () => {
  it.each(cases)("$name", ({ text, durationMs, expected }) => {
    expect(dropRepeatedSentence(text, durationMs)).toBe(expected);
  });
});
