package tw.jackle.sayit.core.text

// 三端同規則（src/lib/repeatedSentence.ts），共用案例 tests/fixtures/repeated-sentence.json。

/** 整段＝同一段文字連寫兩遍；標點也要相同，只放過兩份結尾一個逗號或句號的差別；半形逗號句點後面要接空白或漢字才算結尾，免得吃掉 .5 的小數點。 */
private val TWO_COPIES = Regex("\\A[ \\n\\u3000]*([\\s\\S]*?(?:[^,.]|[,.](?=[ \\n\\u3000]|\\p{sc=Han})))(?:[，。]|[,.](?=[ \\n\\u3000]|\\p{sc=Han}))?[ \\n\\u3000]*(\\1[，。,.]?)[ \\n\\u3000]*\\z")

/** 算語速用：漢字一字算一個，其他文字連續一段算一個。 */
private val UNIT = Regex("\\p{sc=Han}|[\\p{L}\\p{N}](?:(?!\\p{sc=Han})[\\p{L}\\p{M}\\p{N}])*")
private const val MIN_UNITS_PER_COPY = 6

/** 慢於這個語速就可能真的講了兩次，不動。 */
private const val MAX_NATURAL_UNITS_PER_SECOND = 4.5

/** Whisper 偶爾把整句寫成兩遍（#103）：前後兩份一字不差、且語速不合理時只留後一份。 */
fun dropRepeatedSentence(text: String, recordingDurationMs: Long): String {
    val copy = TWO_COPIES.find(text)?.groupValues?.get(2)
    if (copy == null || recordingDurationMs <= 0) return text
    val units = UNIT.findAll(copy).count()
    val isTooFast = units * 2 * 1000 > MAX_NATURAL_UNITS_PER_SECOND * recordingDurationMs
    return if (units >= MIN_UNITS_PER_COPY && isTooFast) copy else text
}
