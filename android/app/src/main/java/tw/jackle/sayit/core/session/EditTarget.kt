package tw.jackle.sayit.core.session

import android.text.InputType.*

/** 按下麥克風那一刻選起來、要用說的修改的字。[range] 是文件絕對位置。只留在記憶體，不寫檔。 */
class EditTarget(val text: String, val range: IntRange) {
    val characters: Int get() = text.codePointCount(0, text.length)
}

sealed class SelectionReading {
    data object None : SelectionReading()
    /** 有選字，但讀到的可能比實際少。拿去取代會刪掉沒讀到的字。 */
    data object Incomplete : SelectionReading()
    class Complete(val target: EditTarget) : SelectionReading()

    companion object {
        fun of(text: String?, range: IntRange?): SelectionReading {
            val length = range?.let { it.last - it.first }
            return when {
                text.isNullOrEmpty() && (length ?: 0) == 0 -> None
                text.isNullOrEmpty() || length != text.length -> Incomplete
                else -> Complete(EditTarget(text, range))
            }
        }
    }
}

internal fun isPasswordInput(inputType: Int): Boolean {
    val variation = inputType and TYPE_MASK_VARIATION
    return when (inputType and TYPE_MASK_CLASS) {
        TYPE_CLASS_TEXT -> variation == TYPE_TEXT_VARIATION_PASSWORD ||
            variation == TYPE_TEXT_VARIATION_VISIBLE_PASSWORD || variation == TYPE_TEXT_VARIATION_WEB_PASSWORD
        TYPE_CLASS_NUMBER -> variation == TYPE_NUMBER_VARIATION_PASSWORD
        else -> false
    }
}
