package tw.jackle.sayit.floating

import android.text.InputType.*
import tw.jackle.sayit.core.session.RecordingSession
import java.util.UUID

/** 只留輸入類型與選取狀態。網頁換欄位可能只送重新開始，不能靠欄位 ID。 */
internal class FloatingInput {
    private var generation = 0L
    private var type = TYPE_NULL
    private var hasSelection = true
    val token get() = generation.toString()

    fun change(type: Int, start: Int, end: Int) {
        generation++
        this.type = type
        select(start, end)
    }

    fun select(start: Int, end: Int) {
        hasSelection = start < 0 || start != end
    }

    fun canShow(consent: Boolean, sayItSelected: Boolean, keyboardVisible: () -> Boolean): Boolean {
        if (!consent || sayItSelected) return false
        val variation = type and TYPE_MASK_VARIATION
        val editable = when (type and TYPE_MASK_CLASS) {
            TYPE_CLASS_TEXT -> variation != TYPE_TEXT_VARIATION_PASSWORD &&
                variation != TYPE_TEXT_VARIATION_VISIBLE_PASSWORD && variation != TYPE_TEXT_VARIATION_WEB_PASSWORD
            TYPE_CLASS_NUMBER -> variation != TYPE_NUMBER_VARIATION_PASSWORD
            TYPE_CLASS_PHONE, TYPE_CLASS_DATETIME -> true
            else -> false
        }
        return editable && keyboardVisible()
    }

    fun receive(session: RecordingSession, id: UUID, text: String) =
        session.receive(id, text, token, hasSelection, requireUnmovedCursor = false)
}
