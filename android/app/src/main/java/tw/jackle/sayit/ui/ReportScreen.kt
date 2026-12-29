package tw.jackle.sayit.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import tw.jackle.sayit.BuildConfig
import tw.jackle.sayit.SayItApplication
import tw.jackle.sayit.core.api.LastError
import tw.jackle.sayit.core.storage.ImeEnvironmentHelper
import tw.jackle.sayit.ui.theme.AppFieldShape
import tw.jackle.sayit.ui.theme.AppPanel
import tw.jackle.sayit.ui.theme.AppPrimaryButton
import tw.jackle.sayit.ui.theme.AppRow
import tw.jackle.sayit.ui.theme.LocalSayItColors
import tw.jackle.sayit.ui.theme.appFieldColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal const val SUPPORT_EMAIL = "sayit-support@googlegroups.com"

/** 再長就不交給郵件 App：六萬字會讓系統的視窗管理連續出錯。 */
private const val MAX_MAIL_LENGTH = 10_000

internal data class ReportField(val title: String, val value: String) : java.io.Serializable

internal fun LastError.toReportValue(): String =
    "$step，$code，${SimpleDateFormat("M/d HH:mm", Locale.TAIWAN).format(Date(at))}"

internal fun reportBody(message: String, fields: List<ReportField>): String =
    (listOf(message, "") + fields.map { "${it.title}：${it.value}" }).joinToString("\n")

/** 只讀得到、而且用得上的才列；頁面打開時讀一次，信裡寫的就是頁面上看到的。 */
internal fun SayItApplication.reportFields(floatingEnabled: Boolean): List<ReportField> {
    val connectivity = getSystemService(ConnectivityManager::class.java)
    val network = connectivity.getNetworkCapabilities(connectivity.activeNetwork)
    val keyboard = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD).orEmpty()
    val keyboardName = getSystemService(InputMethodManager::class.java).enabledInputMethodList
        .firstOrNull { it.id == keyboard }?.loadLabel(packageManager)?.toString() ?: "不知道"
    val dragged = getSharedPreferences("floating_position", Context.MODE_PRIVATE).contains("right")
    return listOfNotNull(
        ReportField("SayIt", "Android 版 ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"),
        ReportField("手機", "${Build.MANUFACTURER} ${Build.MODEL}，Android ${Build.VERSION.RELEASE}"),
        lastErrors.latest?.let { ReportField("最近一次錯誤", it.toReportValue()) },
        ReportField("VPN", when (network?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
            true -> "開著"
            false -> "沒開"
            null -> "不知道"
        }),
        ReportField("SayIt 鍵盤", if (ImeEnvironmentHelper.isKeyboardEnabled(this)) "已加入" else "還沒加入"),
        ReportField("正在用的鍵盤", keyboardName),
        if (floatingEnabled) ReportField("浮動麥克風位置", if (dragged) "拖過" else "在預設位置") else null,
    )
}

@Composable
internal fun ReportScreen(state: AppUiState, onBack: () -> Unit) {
    val c = LocalSayItColors.current
    val context = LocalContext.current
    // 轉螢幕也不重讀，信裡才會是使用者看過的那一份
    val fields = rememberSaveable { ArrayList((context.applicationContext as SayItApplication).reportFields(state.floatingEnabled)) }
    var message by rememberSaveable { mutableStateOf("") }
    var removed by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var needsManualMail by rememberSaveable { mutableStateOf(false) }
    val body = reportBody(message, fields.filter { it.title !in removed })
    val tooLong = body.length > MAX_MAIL_LENGTH

    SettingsPageShell(title = "回報問題", backLabel = "關於", onBack = onBack) {
        OutlinedTextField(
            value = message,
            onValueChange = { message = it },
            shape = AppFieldShape,
            colors = appFieldColors(),
            placeholder = { Text("發生什麼事？在哪個 App、做了什麼之後出現？") },
            minLines = 4,
            maxLines = 8,
            modifier = Modifier.fillMaxWidth(),
        )
        SectionHeader("會一起附上這些資料")
        AppPanel {
            fields.forEachIndexed { index, field ->
                if (index > 0) HorizontalDivider(Modifier.padding(start = 16.dp), color = c.line)
                AppRow(title = field.title, subtitle = field.value, trailing = {
                    Switch(
                        checked = field.title !in removed,
                        onCheckedChange = { removed = if (it) removed - field.title else removed + field.title },
                        modifier = Modifier.semantics { contentDescription = "附上${field.title}" },
                    )
                })
            }
        }
        Spacer(Modifier.height(10.dp))
        Text("不會附上你說的話、金鑰和詞庫。\n我們會看到你的寄件信箱。", color = c.secondary, fontSize = 14.sp)
        Spacer(Modifier.height(18.dp))
        AppPrimaryButton("看完整內容並寄出") {
            if (tooLong) {
                needsManualMail = true
                return@AppPrimaryButton
            }
            // 有的郵件 App 只讀網址、有的只讀附加欄位，所以兩邊都放
            val subject = "SayIt 問題回報"
            val uri = Uri.parse("mailto:$SUPPORT_EMAIL?subject=${Uri.encode(subject)}&body=${Uri.encode(body)}")
            val intent = Intent(Intent.ACTION_SENDTO, uri)
                .putExtra(Intent.EXTRA_SUBJECT, subject)
                .putExtra(Intent.EXTRA_TEXT, body)
            try {
                context.startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                needsManualMail = true
            }
        }
        TextButton(onClick = onBack, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text("取消", color = c.ink, fontSize = 16.sp)
        }
    }

    if (needsManualMail) {
        AlertDialog(
            onDismissRequest = { needsManualMail = false },
            title = { Text(if (tooLong) "內容太長，郵件 App 收不下" else "打不開郵件 App") },
            text = { Text("請把內容寄到 $SUPPORT_EMAIL。你寫的字還在這一頁。") },
            confirmButton = {
                TextButton(onClick = {
                    context.getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText("SayIt", "$SUPPORT_EMAIL\n\n$body"))
                    needsManualMail = false
                }) { Text("複製信箱和內容") }
            },
            dismissButton = { TextButton(onClick = { needsManualMail = false }) { Text("好") } },
        )
    }
}
