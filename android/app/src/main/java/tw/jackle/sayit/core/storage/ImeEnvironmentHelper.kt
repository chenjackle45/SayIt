package tw.jackle.sayit.core.storage

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.core.content.ContextCompat

enum class EnvironmentIssue(
    val title: String,
    val detail: String,
    val actionLabel: String,
) {
    MICROPHONE_DENIED(
        title = "尚未允許麥克風權限",
        detail = "SayIt 需要麥克風才能聽你說話；不開也能先切換打字模式。",
        actionLabel = "開啟設定",
    ),
    KEY_MISSING(
        title = "尚未設定 Groq 金鑰",
        detail = "打開 SayIt App → 設定 → 轉錄與整理，貼上你的 Groq 金鑰。",
        actionLabel = "開啟 SayIt",
    ),
    KEY_READ_FAILED(
        title = "無法讀取金鑰",
        detail = "請打開 SayIt App 重新儲存 Groq 金鑰。",
        actionLabel = "開啟 SayIt",
    ),
    OFFLINE(
        title = "目前沒有網路連線",
        detail = "連上網路後即可語音轉文字；也可以先切換到打字模式。",
        actionLabel = "重試",
    );
}

object ImeEnvironmentHelper {
    private const val IME_SERVICE_SUFFIX = "tw.jackle.sayit/.ime.SayItInputMethodService"

    fun isKeyboardEnabled(context: Context): Boolean {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            ?: return false
        return imm.enabledInputMethodList.any {
            it.packageName == context.packageName
        }
    }

    fun isKeyboardSelected(context: Context): Boolean {
        val current = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.DEFAULT_INPUT_METHOD,
        ) ?: return false
        return current == IME_SERVICE_SUFFIX || current.startsWith("${context.packageName}/")
    }

    fun hasMicrophonePermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun isOnline(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return true
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun openImeSettings(context: Context) {
        val intent = Intent(Settings.ACTION_INPUT_METHOD_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    fun showInputMethodPicker(context: Context) {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showInputMethodPicker()
    }

    /** 依優先順序回傳第一個阻擋語音錄音的環境問題，全部正常回傳 null。 */
    fun firstIssue(
        hasMic: Boolean,
        keyResult: KeyReadResult,
        isOnline: Boolean,
    ): EnvironmentIssue? {
        if (!hasMic) return EnvironmentIssue.MICROPHONE_DENIED
        when (keyResult) {
            is KeyReadResult.NotFound -> return EnvironmentIssue.KEY_MISSING
            is KeyReadResult.Failure -> return EnvironmentIssue.KEY_READ_FAILED
            is KeyReadResult.Present -> Unit
        }
        if (!isOnline) return EnvironmentIssue.OFFLINE
        return null
    }
}
