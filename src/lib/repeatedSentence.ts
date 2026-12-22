/** 三端同規則（ios RepeatedSentence.swift／android RepeatedSentence.kt），共用案例 tests/fixtures/repeated-sentence.json。 */
/** 整段＝同一段文字連寫兩遍；標點也要相同，只放過兩份結尾一個逗號或句號的差別；半形逗號句點後面要接空白或漢字才算結尾，免得吃掉 .5 的小數點。 */
const TWO_COPIES = /^[ \n\u3000]*([\s\S]*?(?:[^,.]|[,.](?=[ \n\u3000]|\p{sc=Han})))(?:[，。]|[,.](?=[ \n\u3000]|\p{sc=Han}))?[ \n\u3000]*(\1[，。,.]?)[ \n\u3000]*$/u;
/** 算語速用：漢字一字算一個，其他文字連續一段算一個。 */
const UNIT = /\p{sc=Han}|[\p{L}\p{N}](?:(?!\p{sc=Han})[\p{L}\p{M}\p{N}])*/gu;
const MIN_UNITS_PER_COPY = 6;
/** 實際紀錄九成錄音不超過這個語速；慢於它就可能真的講了兩次，不動。 */
const MAX_NATURAL_UNITS_PER_SECOND = 4.5;

/** Whisper 偶爾把整句寫成兩遍（#103）：前後兩份一字不差、且語速不合理時只留後一份。 */
export function dropRepeatedSentence(text: string, recordingDurationMs: number): string {
  const copy = TWO_COPIES.exec(text)?.[2];
  if (!copy || recordingDurationMs <= 0) return text;
  const units = copy.match(UNIT)?.length ?? 0;
  const isTooFast = units * 2 * 1000 > MAX_NATURAL_UNITS_PER_SECOND * recordingDurationMs;
  return units >= MIN_UNITS_PER_COPY && isTooFast ? copy : text;
}
