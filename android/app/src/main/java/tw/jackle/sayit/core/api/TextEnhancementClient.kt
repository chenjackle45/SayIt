package tw.jackle.sayit.core.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import tw.jackle.sayit.core.storage.LocalRecord
import tw.jackle.sayit.core.text.EnhancementProvider
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit

data class EnhancementRequestConfig(
    val provider: EnhancementProvider,
    val model: String,
    val systemPrompt: (String) -> String,
    val convertTranscript: Boolean,
    val wrapTranscript: Boolean = true,
    val threshold: Int = 8,
    val forceTraditionalChinese: Boolean = false,
    val timeoutSeconds: Long = provider.timeoutSeconds,
)

data class EnhancementOutcome(
    val text: String,
    val rawText: String,
    val wasEnhanced: Boolean,
    val fallbackReason: String? = null,
    val enhanceMs: Long? = null,
)

data class PreparedHttpRequest(
    val url: String,
    val headers: Map<String, String>,
    val bodyJson: String,
    val timeoutSeconds: Long,
)

class EnhancementError(val userMessage: String) : Exception(userMessage)

/**
 * 四家 AI 文字整理契約（Groq / OpenAI / Anthropic / Google Gemini），
 * 與 Mac / iOS 版保持相同請求格式、清理規則、長度防爆守衛與降級回原文語意。
 */
class TextEnhancementClient(
    private val baseClient: OkHttpClient = OkHttpClient(),
    private val errors: LastErrorLog? = null,
) {
    /**
     * 從記錄重新整理：使用者主動按的，不看字數門檻和自動整理開關；
     * 一律等 30 秒，因為逾時的記錄正是最需要重新整理的。失敗時丟 [EnhancementError]，記錄不變。
     */
    suspend fun reprocess(
        record: LocalRecord,
        config: EnhancementRequestConfig,
        hasConsent: Boolean?,
        apiKey: String?,
        convertToTraditional: suspend (String) -> String,
        executor: (suspend (PreparedHttpRequest) -> Pair<Int, String>)? = null,
    ): LocalRecord {
        val outcome = process(
            rawTranscript = record.rawText,
            config = config.copy(threshold = 0, timeoutSeconds = 30L),
            enhancementEnabled = true,
            hasConsent = hasConsent,
            apiKey = apiKey,
            convertToTraditional = convertToTraditional,
            executor = executor,
        )
        if (!outcome.wasEnhanced) throw EnhancementError(outcome.fallbackReason.orEmpty())
        return record.copy(finalText = outcome.text, wasEnhanced = true, enhanceMs = outcome.enhanceMs)
    }

    suspend fun process(
        rawTranscript: String,
        config: EnhancementRequestConfig,
        enhancementEnabled: Boolean,
        hasConsent: Boolean?,
        apiKey: String?,
        isStillCurrent: () -> Boolean = { true },
        convertToTraditional: suspend (String) -> String = { it },
        executor: (suspend (PreparedHttpRequest) -> Pair<Int, String>)? = null,
    ): EnhancementOutcome = withContext(Dispatchers.IO) {
        var original = rawTranscript
        if (config.convertTranscript || config.forceTraditionalChinese) {
            original = try {
                convertToTraditional(rawTranscript)
            } catch (e: Exception) {
                return@withContext EnhancementOutcome(
                    text = rawTranscript,
                    rawText = rawTranscript,
                    wasEnhanced = false,
                    fallbackReason = e.message ?: "繁中轉換失敗",
                )
            }
        }

        if (!enhancementEnabled) {
            return@withContext EnhancementOutcome(
                text = original,
                rawText = original,
                wasEnhanced = false,
                fallbackReason = null,
            )
        }
        if (original.length < config.threshold) {
            return@withContext EnhancementOutcome(
                text = original,
                rawText = original,
                wasEnhanced = false,
                fallbackReason = "字數未達門檻",
            )
        }
        if (hasConsent != true) {
            val reason = if (hasConsent == false) "已選擇只轉文字" else "整理同意未提供或已撤回"
            return@withContext EnhancementOutcome(
                text = original,
                rawText = original,
                wasEnhanced = false,
                fallbackReason = reason,
            )
        }
        val trimmedKey = apiKey?.trim().orEmpty()
        if (trimmedKey.isEmpty()) {
            return@withContext EnhancementOutcome(
                text = original,
                rawText = original,
                wasEnhanced = false,
                fallbackReason = "未設定 ${config.provider.displayName} 金鑰",
            )
        }
        if (!isStillCurrent()) {
            return@withContext EnhancementOutcome(
                text = original,
                rawText = original,
                wasEnhanced = false,
                fallbackReason = "錄音已取消",
            )
        }

        val startedAt = System.currentTimeMillis()
        try {
            // 本地強制轉繁只影響輸出（含退回原文），不影響送給模型的逐字稿與選詞。
            val prepared = buildRequest(if (config.convertTranscript) original else rawTranscript, config, trimmedKey)
            val (status, body) = if (executor != null) {
                executor(prepared)
            } else {
                execute(prepared, "AI 整理（${config.provider.displayName}）")
            }
            val parsed = parseResponse(body, status, config.provider)
            var cleaned = cleanOutput(parsed, config.wrapTranscript)
            if (cleaned.isEmpty()) {
                return@withContext EnhancementOutcome(
                    text = original,
                    rawText = original,
                    wasEnhanced = false,
                    fallbackReason = "整理結果空白",
                )
            }
            if (config.convertTranscript || config.forceTraditionalChinese) {
                cleaned = convertToTraditional(cleaned)
            }
            if (isLengthExplosion(original, cleaned)) {
                return@withContext EnhancementOutcome(
                    text = original,
                    rawText = original,
                    wasEnhanced = false,
                    fallbackReason = "整理結果過長",
                )
            }
            EnhancementOutcome(
                text = cleaned,
                rawText = original,
                wasEnhanced = true,
                fallbackReason = null,
                enhanceMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(1L),
            )
        } catch (e: EnhancementError) {
            EnhancementOutcome(original, original, false, e.userMessage)
        } catch (_: InterruptedIOException) { // 整體時限到了丟這個；單段逾時的 SocketTimeoutException 是它的子類別
            EnhancementOutcome(original, original, false, "整理逾時")
        } catch (_: IOException) {
            EnhancementOutcome(original, original, false, "整理連線失敗")
        } catch (_: Exception) {
            EnhancementOutcome(original, original, false, "整理失敗")
        }
    }

    /**
     * 照說出的指令修改選取的字。結果會直接蓋掉原文，所以沒寫完、空白或任何錯誤都丟 [EnhancementError]。
     * 翻譯可能比原文長很多，不套長度防護；輸出語言由指令決定，不轉繁體。
     */
    suspend fun edit(
        selected: String,
        systemPrompt: String,
        provider: EnhancementProvider,
        model: String,
        apiKey: String,
        executor: (suspend (PreparedHttpRequest) -> Pair<Int, String>)? = null,
    ): String = withContext(Dispatchers.IO) {
        val config = EnhancementRequestConfig(
            provider, model, { systemPrompt }, convertTranscript = false, wrapTranscript = false, timeoutSeconds = 30L,
        )
        try {
            val prepared = buildRequest(selected, config, apiKey.trim())
            val (status, body) = if (executor != null) executor(prepared) else execute(prepared, "用說的改字（${provider.displayName}）")
            val text = cleanOutput(parseResponse(body, status, provider), wrapTranscript = false)
            if (!isFinished(body, provider)) throw EnhancementError("服務沒有寫完")
            text.ifEmpty { throw EnhancementError("修改結果空白") }
        } catch (_: InterruptedIOException) {
            throw EnhancementError("修改逾時")
        } catch (_: IOException) {
            throw EnhancementError("連線失敗")
        }
    }

    private suspend fun execute(prepared: PreparedHttpRequest, step: String): Pair<Int, String> {
        val client = baseClient.newBuilder()
            .connectTimeout(prepared.timeoutSeconds, TimeUnit.SECONDS)
            .readTimeout(prepared.timeoutSeconds, TimeUnit.SECONDS)
            .writeTimeout(prepared.timeoutSeconds, TimeUnit.SECONDS)
            .callTimeout(prepared.timeoutSeconds, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
        val builder = Request.Builder()
            .url(prepared.url)
            .post(prepared.bodyJson.toRequestBody(JSON_MEDIA_TYPE))
        for ((k, v) in prepared.headers) {
            builder.header(k, v)
        }
        return client.newCall(builder.build()).executeRecording(errors, step) { response ->
            response.code to (response.body?.string().orEmpty())
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val THINK_REGEX = Regex("<think>[\\s\\S]*?</think>")
        private val TRANSCRIPT_TAG_REGEX = Regex("</?transcript>")
        private val JS_WHITESPACE_CHARS = charArrayOf(
            '\u0009', '\u000A', '\u000B', '\u000C', '\u000D', ' ',
            '\u00A0', '\u1680', '\u2000', '\u2001', '\u2002', '\u2003',
            '\u2004', '\u2005', '\u2006', '\u2007', '\u2008', '\u2009',
            '\u200A', '\u2028', '\u2029', '\u202F', '\u205F', '\u3000', '\uFEFF',
        )

        fun buildRequest(
            raw: String,
            config: EnhancementRequestConfig,
            apiKey: String,
        ): PreparedHttpRequest {
            if (!apiKey.isVisibleApiKey()) throw EnhancementError(INVALID_KEY_MESSAGE)
            val systemPrompt = config.systemPrompt(raw)
            val userText = if (config.wrapTranscript) "<transcript>\n$raw\n</transcript>" else raw
            val headers = linkedMapOf("Content-Type" to "application/json")
            val body = JSONObject()
            val url: String

            when (config.provider) {
                EnhancementProvider.GROQ, EnhancementProvider.OPENAI -> {
                    url = if (config.provider == EnhancementProvider.GROQ) {
                        "https://api.groq.com/openai/v1/chat/completions"
                    } else {
                        "https://api.openai.com/v1/chat/completions"
                    }
                    headers["Authorization"] = "Bearer $apiKey"
                    body.put("model", config.model)
                    body.put(
                        "messages",
                        JSONArray()
                            .put(JSONObject().put("role", "system").put("content", systemPrompt))
                            .put(JSONObject().put("role", "user").put("content", userText))
                    )
                    if (config.provider == EnhancementProvider.OPENAI) {
                        body.put("reasoning_effort", "none")
                        body.put("max_completion_tokens", 16384)
                    } else {
                        body.put("temperature", 0.1)
                        body.put("max_tokens", 8192)
                        if (config.model.startsWith("openai/gpt-oss")) {
                            body.put("include_reasoning", false)
                            body.put("reasoning_effort", "low")
                        } else if (config.model.startsWith("qwen/")) {
                            body.put("reasoning_effort", "none")
                        }
                    }
                }
                EnhancementProvider.ANTHROPIC -> {
                    url = "https://api.anthropic.com/v1/messages"
                    headers["x-api-key"] = apiKey
                    headers["anthropic-version"] = "2023-06-01"
                    body.put("model", config.model)
                    body.put(
                        "messages",
                        JSONArray().put(JSONObject().put("role", "user").put("content", userText))
                    )
                    body.put("max_tokens", 8192)
                    if (systemPrompt.isNotEmpty()) {
                        body.put("system", systemPrompt)
                    }
                    if (config.model.startsWith("claude-haiku-5")) {
                        body.put("thinking", JSONObject().put("type", "disabled"))
                    } else {
                        body.put("temperature", 0.1)
                    }
                }
                EnhancementProvider.GEMINI -> {
                    url = "https://generativelanguage.googleapis.com/v1beta/models/${config.model}:generateContent"
                    headers["x-goog-api-key"] = apiKey
                    body.put(
                        "contents",
                        JSONArray().put(
                            JSONObject()
                                .put("role", "user")
                                .put("parts", JSONArray().put(JSONObject().put("text", userText)))
                        )
                    )
                    if (systemPrompt.isNotEmpty()) {
                        body.put(
                            "system_instruction",
                            JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
                        )
                    }
                    val gen = JSONObject().put("maxOutputTokens", 16384)
                    if (config.model.startsWith("gemini-3.8")) {
                        gen.put("thinkingConfig", JSONObject().put("thinkingLevel", "LOW"))
                    } else if (config.model.startsWith("gemini-3")) {
                        gen.put("thinkingConfig", JSONObject().put("thinkingLevel", "MINIMAL"))
                    }
                    body.put("generationConfig", gen)
                }
            }
            return PreparedHttpRequest(
                url = url,
                headers = headers,
                bodyJson = body.toString(),
                timeoutSeconds = config.timeoutSeconds,
            )
        }

        fun parseResponse(body: String, statusCode: Int, provider: EnhancementProvider): String {
            if (statusCode == 429 && provider == EnhancementProvider.GROQ) {
                throw EnhancementError(GroqTranscriptionClient.quotaMessage(null))
            }
            if (statusCode !in 200..299) {
                throw EnhancementError("服務錯誤（HTTP $statusCode）")
            }
            val json = try {
                JSONObject(body)
            } catch (_: Exception) {
                throw EnhancementError("回應格式錯誤")
            }
            if (json.has("error") || json.optString("type") == "error") {
                throw EnhancementError("服務回報錯誤")
            }
            val text = when (provider) {
                EnhancementProvider.GROQ, EnhancementProvider.OPENAI -> {
                    val choices = json.optJSONArray("choices")
                    val first = choices?.optJSONObject(0)
                    first?.optJSONObject("message")?.optString("content", "")
                }
                EnhancementProvider.ANTHROPIC -> {
                    val content = json.optJSONArray("content")
                    var found: String? = null
                    if (content != null) {
                        for (i in 0 until content.length()) {
                            val item = content.optJSONObject(i)
                            if (item?.optString("type") == "text") {
                                found = item.optString("text", "")
                                break
                            }
                        }
                    }
                    found
                }
                EnhancementProvider.GEMINI -> {
                    val candidate = json.optJSONArray("candidates")?.optJSONObject(0)
                    val finish = candidate?.optString("finishReason", "")
                    if (!finish.isNullOrEmpty() && finish != "STOP" && finish != "MAX_TOKENS") {
                        throw EnhancementError("服務未完成整理")
                    }
                    // 長回答可能分成好幾段，只拿第一段會少字
                    val parts = candidate?.optJSONObject("content")?.optJSONArray("parts")
                    (0 until (parts?.length() ?: 0)).mapNotNull { parts?.optJSONObject(it) }
                        .filterNot { it.optBoolean("thought") }
                        .joinToString("") { it.optString("text", "") }
                }
            }
            return jsTrim(text.orEmpty())
        }

        /** 四家各自用不同欄位說明有沒有寫完；到達長度上限時文字只有前半段。 */
        private fun isFinished(body: String, provider: EnhancementProvider): Boolean {
            val json = JSONObject(body)
            val reason = when (provider) {
                EnhancementProvider.GROQ, EnhancementProvider.OPENAI ->
                    json.optJSONArray("choices")?.optJSONObject(0)?.optString("finish_reason")
                EnhancementProvider.ANTHROPIC -> json.optString("stop_reason")
                EnhancementProvider.GEMINI -> json.optJSONArray("candidates")?.optJSONObject(0)?.optString("finishReason")
            }
            return reason in setOf("stop", "end_turn", "STOP")
        }

        fun jsTrim(text: String): String = text.trim(*JS_WHITESPACE_CHARS)

        fun cleanOutput(text: String, wrapTranscript: Boolean): String {
            var result = THINK_REGEX.replace(text, "")
            if (wrapTranscript) {
                result = TRANSCRIPT_TAG_REGEX.replace(result, "")
            }
            return jsTrim(result)
        }

        fun isLengthExplosion(raw: String, enhanced: String): Boolean {
            val rawLen = jsTrim(raw).length
            return rawLen > 0 && jsTrim(enhanced).length >= rawLen * 2
        }
    }
}
