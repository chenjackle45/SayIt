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
