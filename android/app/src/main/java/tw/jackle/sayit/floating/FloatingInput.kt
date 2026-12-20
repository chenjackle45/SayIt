package tw.jackle.sayit.floating

import android.text.InputType.*
import tw.jackle.sayit.core.session.RecordingSession
import java.util.UUID

/** 只留輸入類型與選取狀態。網頁換欄位可能只送重新開始，不能靠欄位 ID。 */
internal class FloatingInput {
    private var generation = 0L
    private var type = TYPE_NULL
    private var hasSelection = true
    private var cursor = -1
    private var undoLength = 0
    private var undoFrom = 0
    /** 游標正好停在剛插入的文字後面，往前刪同樣長度就是復原。不必讀輸入框。 */
    var canUndo = false
        private set
    val token get() = generation.toString()

    fun change(type: Int, start: Int, end: Int) {
        generation++
        this.type = type
        forgetUndo()
        select(start, end)
    }

    /** composing：鍵盤正在組字。這時往前刪會跳過組字中的字，刪到更前面。 */
    fun select(start: Int, end: Int, composing: Boolean = false) {
        hasSelection = start < 0 || start != end
        cursor = if (hasSelection) -1 else start
        if (undoLength == 0) return
        if (composing) forgetUndo()
        else if (cursor == undoFrom + undoLength) canUndo = true
        else if (canUndo || cursor != undoFrom) forgetUndo() // 使用者動過了，那段可能已經不在游標前面
    }

    /** 寫進輸入框之前呼叫。取代選取內容時不提供復原，因為原本的字救不回來；
     *  數字、電話、日期欄會自動補逗號之類的字，光看游標算不準。 */
    fun willInsert(text: String) {
        if (cursor < 0 || type and TYPE_MASK_CLASS != TYPE_CLASS_TEXT) return
        undoFrom = cursor
        undoLength = text.length
    }

    fun forgetUndo() {
        undoLength = 0
        undoFrom = 0
        canUndo = false
    }

    fun takeUndo(): Int = (if (canUndo) undoLength else 0).also { forgetUndo() }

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
