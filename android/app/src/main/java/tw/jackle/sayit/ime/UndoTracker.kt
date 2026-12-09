package tw.jackle.sayit.ime

/**
 * 追蹤剛才透過 SayIt 語音插入的那段文字，確保「撤銷剛才那段」與「重講剛才那段」不會誤刪。
 * 安全條件（與 iOS 2c R1/R2 規格一致）：
 * 1. documentToken 未變
 * 2. 插入後本鍵盤未做任何打字／游標移動／刪除
 * 3. 目前沒有反白選取
 * 4. 游標前文字（textBeforeCursor）尾端逐字等於剛才插入的那段
 */
class UndoTracker {
    var lastInsertedText: String? = null
        private set
    private var documentToken: String? = null
    private var invalidated: Boolean = true

    fun recordInsertion(text: String, documentToken: String?) {
        if (text.isEmpty() || documentToken == null) {
            invalidate()
            return
        }
        this.lastInsertedText = text
        this.documentToken = documentToken
        this.invalidated = false
    }

    fun invalidate() {
        lastInsertedText = null
        documentToken = null
        invalidated = true
    }

    fun canUndo(
        currentDocumentToken: String?,
        textBeforeCursor: String?,
        hasSelection: Boolean,
    ): Boolean {
        if (invalidated || hasSelection) return false
        val expected = lastInsertedText ?: return false
        if (documentToken == null || currentDocumentToken != documentToken) return false
        if (textBeforeCursor == null || textBeforeCursor.length < expected.length) return false
        return textBeforeCursor.endsWith(expected)
    }

    fun consumeUndoLength(
        currentDocumentToken: String?,
        textBeforeCursor: String?,
        hasSelection: Boolean,
    ): Int {
        if (!canUndo(currentDocumentToken, textBeforeCursor, hasSelection)) return 0
        val length = lastInsertedText!!.length
        invalidate()
        return length
    }
}
