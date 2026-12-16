package tw.jackle.sayit.core.text

import java.text.BreakIterator

/**
 * 計算「刪前一詞」需向游標前刪除的 UTF-16 char 數。
 * 規則與 iOS PreviousWordDeletion 一致：
 * - 尾端空白（含換行、全形空白）整段獨立刪
 * - ASCII 英數連續整詞刪
 * - 中文、標點（含底線／撇號）、emoji 與其他字元每次刪一個字素簇（grapheme cluster）
 * - null 或空字串回傳 0
 */
object PreviousWordDeletion {
    fun utf16DeleteCount(context: String?): Int {
        if (context.isNullOrEmpty()) return 0
        val lastCodePoint = Character.codePointBefore(context, context.length)
        if (isWhitespace(lastCodePoint)) {
            var index = context.length
            while (index > 0) {
                val cp = Character.codePointBefore(context, index)
                if (!isWhitespace(cp)) break
                index -= Character.charCount(cp)
            }
            return context.length - index
        }
        if (isAsciiAlphanumeric(lastCodePoint)) {
            var index = context.length
            while (index > 0) {
                val cp = Character.codePointBefore(context, index)
                if (!isAsciiAlphanumeric(cp)) break
                index -= Character.charCount(cp)
            }
            return context.length - index
        }
        val iterator = BreakIterator.getCharacterInstance()
        iterator.setText(context)
        val end = iterator.last()
        val prev = iterator.previous()
        return if (prev != BreakIterator.DONE && end > prev) {
            end - prev
        } else {
            Character.charCount(lastCodePoint)
        }
    }

    private fun isWhitespace(cp: Int): Boolean {
        return Character.isWhitespace(cp) || cp == 0x00A0 || cp == 0x2007 || cp == 0x202F || cp == 0x3000
    }

    private fun isAsciiAlphanumeric(cp: Int): Boolean {
        return (cp in 'A'.code..'Z'.code) ||
            (cp in 'a'.code..'z'.code) ||
            (cp in '0'.code..'9'.code)
    }
}
