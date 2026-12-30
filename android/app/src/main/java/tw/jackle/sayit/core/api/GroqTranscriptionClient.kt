package tw.jackle.sayit.core.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import org.json.JSONObject
import tw.jackle.sayit.core.audio.TranscriptionException
import tw.jackle.sayit.core.audio.WavMultipartBuilder
import tw.jackle.sayit.core.session.SessionFailure
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

data class TranscriptionResult(
    val text: String,
    val transcribeMs: Long,
)

class GroqHttpException(
    val statusCode: Int,
    val failure: SessionFailure,
    val userMessage: String,
) : Exception(userMessage)

class GroqTranscriptionClient(
    private val client: OkHttpClient = defaultClient(),
    private val errors: LastErrorLog? = null,
) {
    suspend fun transcribe(
        pcmFile: File,
        apiKey: String,
        whisperModel: String = "whisper-large-v3",
        whisperPrompt: String? = null,
        languageCode: String? = null,
    ): TranscriptionResult = withContext(Dispatchers.IO) {
        val key = apiKey.trim()
        if (!key.isVisibleApiKey()) throw GroqHttpException(0, SessionFailure.UNAUTHORIZED, INVALID_KEY_MESSAGE)
        val spec = WavMultipartBuilder.buildUploadFile(
            pcmFile = pcmFile,
            whisperModel = whisperModel,
            whisperPrompt = whisperPrompt,
            languageCode = languageCode,
        )
        val startedAt = System.currentTimeMillis()
        try {
            val contentType = "multipart/form-data; boundary=${spec.boundary}".toMediaType()
            val request = Request.Builder()
                .url(ENDPOINT)
                .header("Authorization", "Bearer $key")
                .post(spec.file.asRequestBody(contentType))
                .build()

            client.newCall(request).executeRecording(errors, "語音轉文字") { response ->
                val body = response.body?.string().orEmpty()
                val text = parseResponse(body, response.code, response.header("retry-after"))
                TranscriptionResult(
                    text = text,
                    transcribeMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(1L),
                )
            }
        } catch (e: GroqHttpException) {
            throw e
        } catch (e: TranscriptionException) {
            throw GroqHttpException(0, SessionFailure.UNKNOWN, e.userMessage)
        } catch (e: SocketTimeoutException) {
            throw GroqHttpException(0, SessionFailure.TIMEOUT, "Groq 轉文字逾時（120 秒），可重送同一段錄音")
        } catch (e: UnknownHostException) {
            throw GroqHttpException(0, SessionFailure.OFFLINE, "目前離線，請連上網路後重送")
        } catch (e: IOException) {
            throw GroqHttpException(0, SessionFailure.OFFLINE, "網路連線失敗，請檢查連線後重送")
        } finally {
            spec.file.delete()
        }
    }

    companion object {
        const val ENDPOINT = "https://api.groq.com/openai/v1/audio/transcriptions"

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .callTimeout(120, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()

        /** 429 的說明，三端同一句。Groq 沒給可用的等待秒數就不寫時間；時間一律進位，不叫人太早重試。 */
        fun quotaMessage(retryAfter: String?): String {
            val seconds = retryAfter?.trim()?.toLongOrNull()?.takeIf { it >= 0 } ?: return SessionFailure.RATE_LIMITED.message
            val minutes = seconds / 60 + if (seconds % 60 > 0) 1 else 0
            val wait = when {
                seconds < 60 -> "${seconds.coerceAtLeast(1)} 秒"
                minutes < 60 -> "$minutes 分鐘"
                minutes % 60 == 0L -> "${minutes / 60} 小時"
                else -> "${minutes / 60} 小時 ${minutes % 60} 分鐘"
            }
            return "Groq 額度用完，約 ${wait}後可再試"
        }

        fun parseResponse(body: String, statusCode: Int, retryAfter: String? = null): String {
            when (statusCode) {
                in 200..299 -> Unit
                401 -> throw GroqHttpException(401, SessionFailure.UNAUTHORIZED, "金鑰無效（401），請在主 App 重新設定")
                429 -> throw GroqHttpException(429, SessionFailure.RATE_LIMITED, quotaMessage(retryAfter))
                in 500..599 -> throw GroqHttpException(statusCode, SessionFailure.SERVER_ERROR, "Groq 服務暫時異常（$statusCode），請稍後再試")
                else -> throw GroqHttpException(statusCode, SessionFailure.UNKNOWN, "Groq 請求失敗（HTTP $statusCode）")
            }
            val parsed = try {
                JSONObject(body)
            } catch (_: Exception) {
                throw GroqHttpException(statusCode, SessionFailure.UNKNOWN, "Groq 回應格式錯誤，未取得文字")
            }
            val text = parsed.optString("text", "")
            if (text.trim().isEmpty()) {
                throw GroqHttpException(statusCode, SessionFailure.NO_SPEECH, "未辨識到文字，請重新錄音")
            }
            return text
        }
    }
}
