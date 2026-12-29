package tw.jackle.sayit.core.api

import android.content.SharedPreferences
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import okhttp3.Call
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException

data class LastError(val step: String, val code: String, val at: Long)

/**
 * 最近一次連線錯誤，給「回報問題」用。只存步驟、代碼和時間；
 * 服務回傳的原文、請求內容和金鑰都不經過這裡。
 */
class LastErrorLog(private val prefs: SharedPreferences, private val now: () -> Long = System::currentTimeMillis) {
    val latest: LastError?
        get() {
            val (at, step, code) = prefs.getString("last_error", null)?.split('\n') ?: return null
            return LastError(step, code, at.toLong())
        }

    fun record(step: String, code: String) {
        // 三樣寫成一個值：主 App 和鍵盤可能同時讀寫，分開存會讀到兩次錯誤各一半
        prefs.edit().putString("last_error", "${now()}\n$step\n$code").apply()
    }
}

/** 執行請求，失敗時記下代碼。使用者自己取消不算錯誤。 */
internal suspend fun <T> Call.executeRecording(log: LastErrorLog?, step: String, read: (Response) -> T): T {
    var status: Int? = null
    return try {
        executeCancellable { response ->
            status = response.code
            if (!response.isSuccessful) log?.record(step, "HTTP ${response.code}")
            read(response)
        }
    } catch (e: IOException) {
        // 已經拿到錯誤狀態碼時，讀內容途中斷線不能蓋掉它
        if (currentCoroutineContext().isActive && status.let { it == null || it in 200..299 }) {
            log?.record(step, if (e is InterruptedIOException) "逾時" else "連線失敗（${e.javaClass.simpleName}）")
        }
        throw e
    }
}
