package tw.jackle.sayit.testhost

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import java.util.concurrent.CopyOnWriteArrayList

/** 自動化測試的輸入框宿主：記下鍵盤每次 commitText 寫了什麼。 */
class ImeTestHostActivity : Activity() {
    lateinit var editor: RecordingEditText
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        editor = RecordingEditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            minLines = 3
        }
        setContentView(FrameLayout(this).apply {
            setPadding(32, 200, 32, 32)
            addView(editor)
        })
        editor.requestFocus()
    }

    fun showKeyboard() {
        editor.requestFocus()
        getSystemService(InputMethodManager::class.java).showSoftInput(editor, 0)
    }

    fun restartInput() = getSystemService(InputMethodManager::class.java).restartInput(editor)

    /** 選取不變，組字範圍放在第 4、5 個字。 */
    fun composeElsewhere() {
        editor.connection!!.setComposingRegion(3, 5)
    }

    fun usePasswordInput() {
        editor.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
    }

    fun hideKeyboard() {
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(editor.windowToken, 0)
    }
}

class RecordingEditText(context: Context) : EditText(context) {
    val commits = CopyOnWriteArrayList<String>()
    /** 模擬只交出一部分選取內容的輸入框。 */
    @Volatile var selectedTextLimit = Int.MAX_VALUE
    /** 模擬只收下前幾個字的輸入框；0 代表拒絕寫入。 */
    @Volatile var commitLimit = Int.MAX_VALUE
    /** 模擬只讓鍵盤讀回游標前幾個字的輸入框；負數代表不給讀。 */
    @Volatile var textBeforeLimit = Int.MAX_VALUE
    @Volatile var ignoresSelectAll = false
    /** 模擬寫入後把游標移到全文最後的輸入框。 */
    @Volatile var jumpsToEndAfterCommit = false
    /** 模擬使用者在鍵盤讀選取的空檔改選：讀完第幾次後執行。 */
    @Volatile var selectionReadsBeforeChange = 0
    @Volatile var changeSelection: (() -> Unit)? = null
    var connection: InputConnection? = null
        private set

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val base = super.onCreateInputConnection(outAttrs) ?: return null
        connection = base
        return object : InputConnectionWrapper(base, true) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                commits += text?.toString().orEmpty()
                if (commitLimit == 0) return false
                return super.commitText(text?.take(commitLimit), newCursorPosition)
                    .also { if (jumpsToEndAfterCommit) setSelection(length()) }
            }

            override fun getSelectedText(flags: Int): CharSequence? =
                super.getSelectedText(flags)?.take(selectedTextLimit)?.toString().also {
                    if (changeSelection != null && --selectionReadsBeforeChange == 0) changeSelection?.invoke()
                }

            override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence? =
                if (textBeforeLimit < 0) null else super.getTextBeforeCursor(n, flags)?.takeLast(textBeforeLimit)

            override fun performContextMenuAction(id: Int): Boolean =
                !(ignoresSelectAll && id == android.R.id.selectAll) && super.performContextMenuAction(id)
        }
    }
}
