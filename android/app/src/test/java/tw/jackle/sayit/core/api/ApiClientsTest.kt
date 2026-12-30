package tw.jackle.sayit.core.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jackle.sayit.core.session.SessionFailure
import tw.jackle.sayit.core.storage.LocalRecord
import tw.jackle.sayit.core.text.EnhancementProvider
import java.net.InetAddress
import java.net.ServerSocket

class ApiClientsTest {
    private val offline = okhttp3.OkHttpClient.Builder().addInterceptor {
        throw AssertionError("不應發送請求")
    }.build()
    private val invalidMessage = "金鑰格式不對，請重新複製"

    /** 伺服器收了連線卻不回應時，取消要馬上中斷連線，而不是等逾時。 */
    @Test fun cancellingStopsTheUpload() = runBlocking {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            val call = OkHttpClient().newCall(Request.Builder().url("http://127.0.0.1:${server.localPort}").build())
            val job = launch(Dispatchers.IO) { runCatching { call.executeCancellable { it.code } } }
            withContext(Dispatchers.IO) { server.accept() }.use { socket ->
                socket.soTimeout = 3000
                val input = socket.getInputStream()
                while (input.read() != '\n'.code) Unit
                withTimeout(3000) { job.cancelAndJoin() }
                assertTrue(call.isCanceled())
                while (input.read() != -1) Unit // 連線真的關閉；沒關會逾時失敗
            }
        }
    }

    @Test fun validationRejectsMalformedKeysBeforeBuildingHeaders() = runTest {
        assertTrue("!~".isVisibleApiKey())
        assertFalse("".isVisibleApiKey())
        for (key in listOf("gsk_Ａ", "gsk_中文", "a\u200Bb", "a b", "a\tb", "a\nb", "a\u007f")) {
            assertEquals(KeyValidationResult.Failed(invalidMessage), GroqKeyValidator(offline).validate(key))
        }
    }

    @Test fun transcriptionRejectsInvalidStoredKey() = runTest {
        val audio = java.io.File.createTempFile("test", ".pcm")
        try {
            audio.writeBytes(ByteArray(32))
            val error = runCatching { GroqTranscriptionClient(offline).transcribe(audio, "test\u200B") }
                .exceptionOrNull() as GroqHttpException
            assertEquals(SessionFailure.UNAUTHORIZED, error.failure)
            assertEquals(invalidMessage, error.userMessage)
        } finally {
            audio.delete()
        }
    }

    @Test fun enhancementNeverEchoesHeaderErrors() = runTest {
        val client = TextEnhancementClient(offline)
        for (provider in EnhancementProvider.entries) {
            val config = EnhancementRequestConfig(provider, "test", { "" }, false, threshold = 1)
            val failed = client.process("原文", config, true, true, "test中", executor = { throw AssertionError() })
            assertEquals("原文", failed.text)
            assertEquals(invalidMessage, failed.fallbackReason)
            val unexpected = client.process("原文", config, true, true, " test ", executor = { error("header: test") })
            assertEquals("整理失敗", unexpected.fallbackReason)
        }
    }

    private val record = LocalRecord("r1", 1L, "短句", null, false, recordMs = 1200, transcribeMs = 300, enhanceMs = null)

    @Test
    fun reprocessIgnoresThresholdWaitsLongerAndKeepsOriginal() = runTest {
        val config = EnhancementRequestConfig(EnhancementProvider.GROQ, "test", { "" }, false, threshold = 99)
        val updated = TextEnhancementClient(offline).reprocess(record, config, true, "k", { it }) { request ->
            assertEquals(30L, request.timeoutSeconds)
            assertTrue("短句" in request.bodyJson)
            200 to """{"choices":[{"message":{"content":"新結果"}}]}"""
        }
        assertEquals(record.copy(finalText = "新結果", wasEnhanced = true, enhanceMs = updated.enhanceMs), updated)
        assertTrue(updated.enhanceMs!! > 0)
    }

    @Test
    fun reprocessFailuresGiveReasonAndNeverSendWithoutConsentOrKey() = runTest {
        val config = EnhancementRequestConfig(EnhancementProvider.GROQ, "test", { "" }, false)
        val client = TextEnhancementClient(offline)
        suspend fun reason(consent: Boolean?, key: String?, reply: Pair<Int, String>? = null) = runCatching {
            client.reprocess(record, config, consent, key, { it }) { reply ?: throw AssertionError("不得送出") }
        }.exceptionOrNull().let { (it as EnhancementError).userMessage }
        assertEquals("整理同意未提供或已撤回", reason(null, "k"))
        assertEquals("已選擇只轉文字", reason(false, "k"))
        assertEquals("未設定 Groq 金鑰", reason(true, null))
        assertEquals("服務錯誤（HTTP 500）", reason(true, "k", 500 to ""))
    }

    @Test
    fun wholeRequestTimeoutIsReportedAsTimeout() = runBlocking {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            // 每 100 毫秒擠一個字：單次讀取都不逾時，只有整體時限會到
            val drip = kotlin.concurrent.thread {
                runCatching {
                    server.accept().use { socket ->
                        val out = socket.getOutputStream()
                        out.write("HTTP/1.1 200 OK\r\nContent-Length: 1000\r\n\r\n".toByteArray())
                        while (true) { out.write(' '.code); out.flush(); Thread.sleep(100) }
                    }
                }
            }
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder().url("http://127.0.0.1:${server.localPort}/").build())
            }.dns(object : Dns {
                override fun lookup(hostname: String): Nothing = error("測試不得連外：$hostname")
            }).build()
            val config = EnhancementRequestConfig(EnhancementProvider.GROQ, "test", { "" }, false, threshold = 0, timeoutSeconds = 1L)
            assertEquals("整理逾時", TextEnhancementClient(client).process("原文", config, true, true, "k").fallbackReason)
            drip.join(2000)
        }
    }

    @Test
    fun groqTranscriptionParsesSuccessAndErrors() {
        assertEquals("你好世界", GroqTranscriptionClient.parseResponse("""{"text":"你好世界"}""", 200))

        val err401 = runCatching { GroqTranscriptionClient.parseResponse("", 401) }.exceptionOrNull() as GroqHttpException
        assertEquals(SessionFailure.UNAUTHORIZED, err401.failure)

        val err429 = runCatching { GroqTranscriptionClient.parseResponse("", 429) }.exceptionOrNull() as GroqHttpException
        assertEquals(SessionFailure.RATE_LIMITED, err429.failure)
        assertEquals("Groq 額度用完，請稍後再試", err429.userMessage)
        val waiting = runCatching { GroqTranscriptionClient.parseResponse("", 429, "864") }.exceptionOrNull() as GroqHttpException
        assertEquals("Groq 額度用完，約 15 分鐘後可再試", waiting.userMessage)
        mapOf(
            "45" to "Groq 額度用完，約 45 秒後可再試", "0" to "Groq 額度用完，約 1 秒後可再試",
            "3541" to "Groq 額度用完，約 1 小時後可再試", "3900" to "Groq 額度用完，約 1 小時 5 分鐘後可再試",
            "" to "Groq 額度用完，請稍後再試", "soon" to "Groq 額度用完，請稍後再試", "-5" to "Groq 額度用完，請稍後再試",
        ).forEach { (header, message) -> assertEquals(message, GroqTranscriptionClient.quotaMessage(header)) }
        mapOf(EnhancementProvider.GROQ to "Groq 額度用完，請稍後再試", EnhancementProvider.OPENAI to "服務錯誤（HTTP 429）").forEach { (provider, message) ->
            val error = runCatching { TextEnhancementClient.parseResponse("", 429, provider) }.exceptionOrNull() as EnhancementError
            assertEquals(message, error.userMessage)
        }

        val errBlank = runCatching { GroqTranscriptionClient.parseResponse("""{"text":"   "}""", 200) }.exceptionOrNull() as GroqHttpException
        assertEquals(SessionFailure.NO_SPEECH, errBlank.failure)
    }

    @Test
    fun groqKeyValidatorClassifiesStatusCodes() {
        assertEquals(KeyValidationResult.Verified, GroqKeyValidator.classifyStatus(200))
        assertEquals(
            KeyValidationResult.Failed("這把 Groq 金鑰無效（HTTP 401），請確認是否複製完整"),
            GroqKeyValidator.classifyStatus(401),
        )
        assertEquals(
            KeyValidationResult.SavedUnverified("已儲存金鑰；Groq 目前限流（429），稍後錄音時會自動生效"),
            GroqKeyValidator.classifyStatus(429),
        )
        assertEquals(KeyValidationResult.Failed("Groq 服務暫時異常（HTTP 503），請稍後再試"), GroqKeyValidator.classifyStatus(503))
    }

    @Test
    fun buildsRequestsAndParsesResponsesForAllFourProviders() {
        // Groq
        val groqReq = TextEnhancementClient.buildRequest(
            raw = "測試一下",
            config = EnhancementRequestConfig(EnhancementProvider.GROQ, "qwen/qwen3.8-27b", { "SYS" }, convertTranscript = false),
            apiKey = "gsk_test",
        )
        assertEquals("https://api.groq.com/openai/v1/chat/completions", groqReq.url)
        assertEquals("Bearer gsk_test", groqReq.headers["Authorization"])
        assertEquals("none", JSONObject(groqReq.bodyJson).getString("reasoning_effort"))
        assertEquals(
            "整理後",
            TextEnhancementClient.parseResponse(
                """{"choices":[{"message":{"content":"<think>abc</think>整理後"}}]}""",
                200,
                EnhancementProvider.GROQ,
            ).let { TextEnhancementClient.cleanOutput(it, true) }
        )

        // OpenAI
        val openaiReq = TextEnhancementClient.buildRequest(
            raw = "測試",
            config = EnhancementRequestConfig(EnhancementProvider.OPENAI, "gpt-6-luna", { "SYS" }, convertTranscript = false),
            apiKey = "sk-test",
        )
        assertEquals("https://api.openai.com/v1/chat/completions", openaiReq.url)
        assertEquals(16384, JSONObject(openaiReq.bodyJson).getInt("max_completion_tokens"))

        // Anthropic
        val claudeReq = TextEnhancementClient.buildRequest(
            raw = "測試",
            config = EnhancementRequestConfig(EnhancementProvider.ANTHROPIC, "claude-haiku-5-5", { "SYS" }, convertTranscript = false),
            apiKey = "sk-ant",
        )
        assertEquals("https://api.anthropic.com/v1/messages", claudeReq.url)
        assertEquals("sk-ant", claudeReq.headers["x-api-key"])
        assertEquals(
            "Claude結果",
            TextEnhancementClient.parseResponse(
                """{"content":[{"type":"text","text":"Claude結果"}]}""",
                200,
                EnhancementProvider.ANTHROPIC,
            )
        )

        // Gemini
        val geminiReq = TextEnhancementClient.buildRequest(
            raw = "測試",
            config = EnhancementRequestConfig(EnhancementProvider.GEMINI, "gemini-3.6-flash", { "SYS" }, convertTranscript = false),
            apiKey = "AIza",
        )
        assertTrue(geminiReq.url.contains("gemini-3.6-flash:generateContent"))
        assertEquals("AIza", geminiReq.headers["x-goog-api-key"])
        assertEquals(
            "Gemini結果",
            TextEnhancementClient.parseResponse(
                """{"candidates":[{"finishReason":"STOP","content":{"parts":[{"text":"Gemini結果"}]}}]}""",
                200,
                EnhancementProvider.GEMINI,
            )
        )
    }

    @Test
    fun fallsBackGracefullyOnThresholdConsentAndLengthExplosion() = runTest {
        val client = TextEnhancementClient()
        val config = EnhancementRequestConfig(
            provider = EnhancementProvider.GROQ,
            model = "qwen/qwen3.8-27b",
            systemPrompt = { "SYS" },
            convertTranscript = false,
            threshold = 8,
            forceTraditionalChinese = true,
        )

        // Short text still gets Traditional Chinese conversion before early exit
        val shortRes = client.process(
            rawTranscript = "软件测试",
            config = config,
            enhancementEnabled = true,
            hasConsent = true,
            apiKey = "gsk_123",
            convertToTraditional = { it.replace("软件", "軟體") },
        )
        assertEquals("軟體测试", shortRes.text)
        assertFalse(shortRes.wasEnhanced)
        assertEquals("字數未達門檻", shortRes.fallbackReason)

        // Declined consent
        val declinedRes = client.process(
            rawTranscript = "這是一段超過八個字的語音轉錄內容",
            config = config,
            enhancementEnabled = true,
            hasConsent = false,
            apiKey = "gsk_123",
        )
        assertFalse(declinedRes.wasEnhanced)
        assertEquals("已選擇只轉文字", declinedRes.fallbackReason)

        // Length explosion guard
        val exploded = client.process(
            rawTranscript = "這是一段十個字的測試",
            config = config,
            enhancementEnabled = true,
            hasConsent = true,
            apiKey = "gsk_123",
            executor = { 200 to """{"choices":[{"message":{"content":"這是一段被模型莫名其妙膨脹成超級長超過原本兩倍以上字數的輸出內容喔喔喔"}}]}""" },
        )
        assertFalse(exploded.wasEnhanced)
        assertEquals("整理結果過長", exploded.fallbackReason)
        assertEquals("這是一段十個字的測試", exploded.text)

        // Happy path
        val ok = client.process(
            rawTranscript = "嗯那個這是一段超過八個字的語音",
            config = config,
            enhancementEnabled = true,
            hasConsent = true,
            apiKey = "gsk_123",
            executor = { 200 to """{"choices":[{"message":{"content":"<transcript>這是一段超過八個字的語音</transcript>"}}]}""" },
        )
        assertTrue(ok.wasEnhanced)
        assertNull(ok.fallbackReason)
        assertEquals("這是一段超過八個字的語音", ok.text)
    }

    @Test
    fun groqForbiddenExplainsConnectionInsteadOfBlamingKey() = runBlocking {
        val blocked = "Groq 拒絕了這次連線（HTTP 403）。金鑰本身可能沒問題，請關掉 VPN 或換一個網路再試。"
        fun answer(body: String, padding: Long = 0) = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            // 真的走一次連線；padding > 0 時宣告的長度比實際多，讀到一半就斷線
            val reply = kotlin.concurrent.thread {
                server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    while (reader.readLine().isNotEmpty()) Unit
                    val bytes = body.toByteArray()
                    socket.getOutputStream().write("HTTP/1.1 403 Forbidden\r\nContent-Length: ${bytes.size + padding}\r\n\r\n".toByteArray() + bytes)
                }
            }
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder().url("http://127.0.0.1:${server.localPort}/").build())
            }.dns(object : Dns {
                override fun lookup(hostname: String): Nothing = error("測試不得連外：$hostname")
            }).build()
            runBlocking { GroqKeyValidator(client).validate("gsk_fake") }.also { reply.join(2000) } as KeyValidationResult.Failed
        }

        assertEquals(
            KeyValidationResult.Failed("$blocked\nGroq 的說明：Access denied. Check your network settings.", isConnectionBlocked = true),
            answer("""{"error":{"message":" Access denied. Check your network settings. "}}"""),
        )
        assertEquals("$blocked\nGroq 的說明：${"長".repeat(200)}…", answer("""{"error":{"message":"${"長".repeat(201)}"}}""").reason)
        listOf(
            "", "<html>blocked</html>", "[]", """{"error":"no"}""", """{"error":{}}""",
            """{"error":{"message":403}}""", """{"error":{"message":null}}""", """{"error":{"message":"  "}}""",
            """{"error":{"message":"太大不讀"},"x":"${"x".repeat(9000)}"}""",
        ).forEach { assertEquals(it.take(60), KeyValidationResult.Failed(blocked, isConnectionBlocked = true), answer(it)) }
        assertEquals("讀到一半斷線", KeyValidationResult.Failed(blocked, isConnectionBlocked = true), answer("""{"error":{"mess""", padding = 50))
    }
}
