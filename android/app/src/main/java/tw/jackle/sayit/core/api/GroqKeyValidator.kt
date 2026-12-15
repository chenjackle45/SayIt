package tw.jackle.sayit.core.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

internal const val INVALID_KEY_MESSAGE = "金鑰格式不對，請重新複製"

internal fun String.isVisibleApiKey() = isNotEmpty() && all { it in '!'..'~' }

sealed class KeyValidationResult {
    data object Verified : KeyValidationResult()
    data class SavedUnverified(val message: String) : KeyValidationResult()
    data class Failed(val reason: String) : KeyValidationResult()
}

/**
 * 驗證 Groq API Key（只查詢 /models，不傳送錄音或文字）。
 */
class GroqKeyValidator(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .build()
) {
    suspend fun validate(rawKey: String): KeyValidationResult = withContext(Dispatchers.IO) {
        val key = rawKey.trim()
        if (key.isEmpty()) {
            return@withContext KeyValidationResult.Failed("請先貼上 Groq 金鑰")
        }
        if (!key.isVisibleApiKey()) return@withContext KeyValidationResult.Failed(INVALID_KEY_MESSAGE)
        val request = Request.Builder()
            .url("https://api.groq.com/openai/v1/models")
            .header("Authorization", "Bearer $key")
            .get()
            .build()
        try {
            client.newCall(request).execute().use { response ->
                classifyStatus(response.code)
            }
        } catch (_: SocketTimeoutException) {
            KeyValidationResult.Failed("連線 Groq 逾時，請稍後再試")
        } catch (_: UnknownHostException) {
            KeyValidationResult.Failed("目前沒有網路連線，無法驗證金鑰")
        } catch (_: IOException) {
            KeyValidationResult.Failed("無法連線至 Groq，請檢查網路")
        }
    }

    companion object {
        const val RATE_LIMITED_MESSAGE = "已儲存金鑰；Groq 目前限流（429），稍後錄音時會自動生效"

        fun classifyStatus(statusCode: Int): KeyValidationResult {
            return when (statusCode) {
                in 200..299 -> KeyValidationResult.Verified
                401, 403 -> KeyValidationResult.Failed("這把 Groq 金鑰無效（HTTP $statusCode），請確認是否複製完整")
                429 -> KeyValidationResult.SavedUnverified(RATE_LIMITED_MESSAGE)
                in 500..599 -> KeyValidationResult.Failed("Groq 服務暫時異常（HTTP $statusCode），請稍後再試")
                else -> KeyValidationResult.Failed("驗證失敗（HTTP $statusCode）")
            }
        }
    }
}
