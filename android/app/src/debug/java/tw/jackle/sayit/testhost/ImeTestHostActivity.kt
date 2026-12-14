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

    fun hideKeyboard() {
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(editor.windowToken, 0)
    }
}

class RecordingEditText(context: Context) : EditText(context) {
    val commits = CopyOnWriteArrayList<String>()

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val base = super.onCreateInputConnection(outAttrs) ?: return null
        return object : InputConnectionWrapper(base, true) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                commits += text?.toString().orEmpty()
                return super.commitText(text, newCursorPosition)
            }
        }
    }
}
