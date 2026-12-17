package tw.jackle.sayit.testhost

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.LaunchedEffect

/** 自動化測試用的 Compose 輸入框宿主：Compose 要等整組編輯結束才套用，行為和原生 EditText 不同。 */
class ComposeImeTestHostActivity : ComponentActivity() {
    var value by mutableStateOf(TextFieldValue(""))

    fun setText(text: String) {
        value = TextFieldValue(text, TextRange(text.length))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val focus = FocusRequester()
            BasicTextField(
                value = value,
                onValueChange = { value = it },
                modifier = Modifier.padding(top = 120.dp, start = 16.dp, end = 16.dp).fillMaxWidth()
                    .focusRequester(focus),
            )
            LaunchedEffect(Unit) { focus.requestFocus() }
        }
    }
}
