package tw.jackle.sayit.core.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import tw.jackle.sayit.core.sync.MemoryPreferences
import tw.jackle.sayit.core.text.EnhancementProvider
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class LastErrorLogTest {
    private val prefs = MemoryPreferences().prefs
    private val log = LastErrorLog(prefs) { 1000L }

    private fun client(answer: (Interceptor.Chain) -> Response) = OkHttpClient.Builder().addInterceptor(Interceptor(answer)).build()

    private fun answering(status: Int, body: String) = client { chain ->
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status).message("")
            .body(body.toResponseBody()).build()
    }

    private val config = EnhancementRequestConfig(EnhancementProvider.GEMINI, "gemini-3.6-flash", { "指示" },
        convertTranscript = false, threshold = 0)

    private suspend fun enhance(client: OkHttpClient) = TextEnhancementClient(client, log)
        .process("祕密的聽寫內容", config, enhancementEnabled = true, hasConsent = true, apiKey = "key-secret")

    @Test fun rejectedKeyCheckKeepsOnlyStepCodeAndTime() = runBlocking {
        val result = GroqKeyValidator(answering(403, """{"error":{"message":"org_secret@example.com"}}"""), log).validate("gsk_secret")
        assertEquals(true, (result as KeyValidationResult.Failed).isConnectionBlocked)
        assertEquals(LastError("檢查 Groq 金鑰", "HTTP 403", 1000), log.latest)
        assertEquals(mapOf<String, Any>("last_error" to "1000\n檢查 Groq 金鑰\nHTTP 403"), prefs.all)
    }

    @Test fun failedEnhancementNamesTheServiceAndNothingElse() = runBlocking {
        enhance(answering(503, "祕密的聽寫內容 key-secret"))
        assertEquals(LastError("AI 整理（Google Gemini）", "HTTP 503", 1000), log.latest)
        assertEquals(1, prefs.all.size)
    }

    @Test fun successKeepsThePreviousErrorAndEmptyLogHasNone() = runBlocking {
        assertNull(log.latest)
        GroqKeyValidator(answering(200, "{}"), log).validate("gsk_x")
        assertNull(log.latest)
        log.record("語音轉文字", "HTTP 429")
        GroqKeyValidator(answering(200, "{}"), log).validate("gsk_x")
        assertEquals("HTTP 429", log.latest?.code)
    }

    @Test fun timeoutAndBrokenConnectionAreToldApart() = runBlocking {
        enhance(client { throw InterruptedIOException("timeout") })
        assertEquals("逾時", log.latest?.code)
        enhance(client { throw IOException("unexpected end of stream on https://secret") })
        assertEquals("連線失敗（IOException）", log.latest?.code)
    }

    @Test fun brokenBodyDoesNotHideTheStatusCode() = runBlocking {
        enhance(client { chain ->
            val broken = object : ForwardingSource(Buffer()) {
                override fun read(sink: Buffer, byteCount: Long): Long = throw IOException("斷線")
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(500).message("")
                .body(broken.buffer().asResponseBody()).build()
        })
        assertEquals("HTTP 500", log.latest?.code)
    }

    @Test fun cancellingIsNotAnErrorEvenIfAnAnswerArrivesLate() = runBlocking {
        log.record("檢查 Groq 金鑰", "HTTP 403")
        for (answersLate in listOf(false, true)) {
            val started = CountDownLatch(1)
            val waiting = client { chain ->
                started.countDown()
                while (!chain.call().isCanceled()) Thread.sleep(5)
                if (!answersLate) throw IOException("Canceled")
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(500).message("")
                    .body("".toResponseBody()).build()
            }
            val job = launch(Dispatchers.IO) {
                runCatching {
                    waiting.newCall(Request.Builder().url("http://localhost/").build()).executeRecording(log, "語音轉文字") { it.code }
                }
            }
            check(started.await(10, TimeUnit.SECONDS))
            job.cancelAndJoin()
            assertEquals("HTTP 403", log.latest?.code)
        }
    }
}
