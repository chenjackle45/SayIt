package tw.jackle.sayit.core.text

import tw.jackle.sayit.core.storage.MergedVocabulary
import tw.jackle.sayit.core.sync.SyncBundle.Term
import kotlin.math.abs

private const val LIMIT = 20
private const val LATIN = """\p{sc=Latin}\p{M}\p{N}_"""
private val latinCharacter = Regex("[$LATIN]")
private val latinWord = Regex("[$LATIN][$LATIN.+#-]*")
private val eastAsian = Regex("""[\p{sc=Han}\p{sc=Hiragana}\p{sc=Katakana}\p{sc=Hangul}]""")

// 對齊 vocabularyMatching：左界看首字，右界看整個詞是否含拉丁詞字元。
private fun occurs(text: String, term: String): Boolean {
    val needle = term.lowercase()
    var start = text.indexOf(needle)
    while (start >= 0) {
        val end = start + needle.length
        val left = start > 0 && latinCharacter.matchesAt(term, 0) &&
            latinCharacter.matchesAt(text, text.offsetByCodePoints(start, -1))
        val right = end < text.length && latinCharacter.containsMatchIn(term) && latinCharacter.matchesAt(text, end)
        if (!left && !right) return true
        start = text.indexOf(needle, start + 1)
    }
    return false
}

private fun editDistance(a: IntArray, b: IntArray): Int {
    val row = IntArray(b.size + 1) { it }
    for (i in a.indices) {
        var diagonal = row[0]
        row[0] = i + 1
        for (j in b.indices) {
            val above = row[j + 1]
            row[j + 1] = minOf(row[j] + 1, above + 1, diagonal + if (a[i] == b[j]) 0 else 1)
            diagonal = above
        }
    }
    return row.last()
}

private class Candidate(val entry: Term, val pairs: List<String>, val ratio: Double)

internal fun MergedVocabulary.selectEnhancementTerms(transcript: String): List<String> {
    val text = transcript.lowercase()
    val raw = text.codePoints().toArray()
    val words = latinWord.findAll(text).map { it.value.codePoints().toArray() }.toList()

    fun matchingRatio(term: String): Double? {
        val chars = term.lowercase().codePoints().toArray()
        if (eastAsian.containsMatchIn(term)) {
            val best = (0..raw.size - chars.size).maxOfOrNull { start ->
                chars.indices.count { chars[it] == raw[start + it] }
            } ?: return null
            return if (best * 2 >= chars.size) best.toDouble() / chars.size else null
        }
        if (occurs(text, term)) return 1.0
        val limit = chars.size / 3
        return words.maxOfOrNull { word ->
            if (abs(chars.size - word.size) > limit || editDistance(chars, word) > limit) -1
            else (0 until minOf(chars.size, word.size)).count { chars[it] == word[it] }
        }?.takeIf { it >= 0 }?.toDouble()?.div(chars.size)
    }

    fun select(entries: List<Term>, slots: Int) = entries.mapNotNull { entry ->
        val pairs = entry.r.filter { occurs(text, it) }
        val ratio = matchingRatio(entry.t)
        if (pairs.isEmpty() && ratio == null) null else Candidate(entry, pairs, ratio ?: 0.0)
    }.sortedWith(
        compareByDescending<Candidate> { it.pairs.isNotEmpty() }
            .thenByDescending { it.ratio }
            .thenByDescending { it.entry.s == "manual" }
            .thenByDescending { it.entry.c }
    ).take(slots).map { candidate ->
        val term = candidate.entry.t
        if (candidate.pairs.isEmpty()) term
        else candidate.pairs.joinToString("; ", "$term (", ")") { "$it → $term" }
    }

    val selected = select(desktop, LIMIT)
    if (selected.size == LIMIT) return selected
    // 手機詞未記錄改正次數與聽錯配對，沿用合併時的穩定順序。
    return selected + select(local.map { Term(it.term, it.weight, it.source.id, 0, null, emptyList()) }, LIMIT - selected.size)
}
