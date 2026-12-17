package tw.jackle.sayit.ime

/** 游標使用文件內 UTF-16 位置，允許宿主稍後才通知本次插入造成的移動。 */
internal class VoiceComma(private val editor: Any, val text: String, val cursor: Int) {
    fun matches(editor: Any?, before: String?, selection: IntRange?, composing: Boolean) =
        this.editor === editor && !composing && selection == cursor..cursor && before == text
}

internal fun createVoiceComma(editor: Any?, text: String, selection: IntRange?, accepted: Boolean): VoiceComma? =
    if (accepted && editor != null && selection != null && text.endsWith("，")) {
        VoiceComma(editor, text, selection.first + text.length)
    } else null

internal val punctuation = listOf("。", "？", "！", "、")

internal fun candidateAt(x: Float, y: Float, width: Int, height: Int, onKey: Boolean): String? =
    if (onKey) "。"
    else if (x >= 0 && x < width && y >= 0 && y < height) punctuation[(x * punctuation.size / width).toInt()]
    else null

internal fun fitsCaption(width: Int, icon: Int, gap: Int, text: Int) = icon + gap + text <= width

internal data class RecordingFit(val bars: Int, val arrow: Boolean)

// 扣除文字、內距與波形右側間距後，先保留箭頭，最後才移除。
internal fun recordingFit(remaining: Int, arrowWidth: Int, density: Float): RecordingFit {
    val withArrow = ((remaining - arrowWidth) / density + 2) / 5
    return RecordingFit((withArrow.toInt() - 1).coerceIn(5, 14), withArrow >= 5)
}

/**
 * 只比對刪後游標前後的文字，不比游標數字：系統會分批、延後送出游標通知（Compose 輸入框等整組編輯結束才套用），
 * 比數字會把自己刪字造成的通知當成使用者移動。全刪後游標前是空的，游標一動前後文就會變。
 */
internal class ClearUndo(
    val text: String,
    private val before: String?,
    private val after: String?,
    private val started: Long,
) {
    fun matches(before: String?, after: String?, now: Long) =
        now - started < DURATION_MS && this.before == before && this.after == after

    companion object {
        const val DURATION_MS = 5000L

        /** 沒清空就不給復原：游標前還有字時，別處可能有一模一樣的前後文，復原會插錯位置。 */
        fun afterClear(text: String, before: String?, after: String?, now: Long) =
            if (before.isNullOrEmpty()) ClearUndo(text, before, after, now) else null
    }
}

/** 每批按宿主回傳的 UTF-16 長度刪除，復原時保留原文順序。 */
internal fun clearBeforeCursor(read: (Int) -> String?, delete: (Int) -> Unit, selection: IntRange?): String {
    if (selection?.first != selection?.last) return ""
    var removed = ""
    var previous = ""
    for (batch in 0 until 8) {
        val context = read(10_000)
        if (context.isNullOrEmpty() || context == previous) break
        delete(context.length)
        removed = context + removed
        previous = context
    }
    return removed
}
