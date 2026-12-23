package tw.jackle.sayit.e2e

import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import tw.jackle.sayit.core.audio.PcmRecorder
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** 假錄音器：每一輪記下回呼，由測試決定什麼時候送聲音、什麼時候回報停止。 */
object FakeRecorder : PcmRecorder {
    class Run(
        val onChunk: (ByteArray, Int, Double) -> Boolean,
        val onStopped: (String?) -> Unit,
    ) {
        @Volatile var stopRequested = false
        fun emit(bytes: ByteArray): Boolean = onChunk(bytes, bytes.size, 0.2)
        fun reportStopped() = onStopped(null)
    }

    val runs = CopyOnWriteArrayList<Run>()
    /** true：stop() 後像真的錄音器一樣在背景回報停止；false：留給測試手動送（模擬晚到）。 */
    @Volatile var reportStopAutomatically = true

    fun reset() {
        runs.clear()
        reportStopAutomatically = true
    }

    override fun start(
        onStarted: () -> Unit,
        onChunk: (pcmBytes: ByteArray, length: Int, rms: Double) -> Boolean,
        onStopped: (error: String?) -> Unit,
    ) {
        val run = Run(onChunk, onStopped)
        onStarted()
        runs += run // 測試等的是這一筆，所以要先通知開始
    }

    override fun stop() {
        val run = runs.lastOrNull() ?: return
        if (run.stopRequested) return
        run.stopRequested = true
        if (reportStopAutomatically) thread { run.reportStopped() }
    }
}

/** 假整理服務：不連網，記下每次請求內容，依序回設定的答案。 */
object FakeEnhancement : Interceptor {
    val requests = CopyOnWriteArrayList<String>()
    /** 依序要回的內容；用完回 [text]。空字串代表 HTTP 500。 */
    val bodies = ConcurrentLinkedQueue<String>()
    @Volatile var text = "Hello"
    @Volatile var hold: CountDownLatch? = null

    val client: OkHttpClient = OkHttpClient.Builder().addInterceptor(this).build()

    fun reset() {
        requests.clear()
        bodies.clear()
        text = "Hello"
        hold = null
    }

    fun answer(text: String, finish: String = "stop"): String = org.json.JSONObject().put("choices", org.json.JSONArray().put(
        org.json.JSONObject().put("finish_reason", finish).put("message", org.json.JSONObject().put("content", text)))).toString()

    override fun intercept(chain: Interceptor.Chain): Response {
        requests += Buffer().also { chain.request().body!!.writeTo(it) }.readUtf8()
        hold?.let { check(it.await(15, TimeUnit.SECONDS)) { "測試沒在 15 秒內放行整理回應" } }
        val body = bodies.poll() ?: answer(text)
        return Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
            .code(if (body.isEmpty()) 500 else 200).message("fake")
            .body(body.toResponseBody("application/json".toMediaType())).build()
    }
}

/** 假 Groq 轉錄：不連網，記下每次上傳的 PCM，依內容回固定文字。 */
object FakeGroq : Interceptor {
    val uploadedPcm = CopyOnWriteArrayList<ByteArray>()
    /** 依序要回的 HTTP 狀態碼；用完回 200。 */
    val statusQueue = ConcurrentLinkedQueue<Int>()
    /** 設了就在回應前等它放行，用來模擬「轉錄中」。 */
    @Volatile var holdResponse: CountDownLatch? = null
    /** 設了就固定回這段文字，不看聲音內容。 */
    @Volatile var fixedText: String? = null

    val client: OkHttpClient = OkHttpClient.Builder().addInterceptor(this).build()

    fun reset() {
        uploadedPcm.clear()
        statusQueue.clear()
        holdResponse = null
        fixedText = null
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val body = Buffer().also { request.body!!.writeTo(it) }.readByteArray()
        val pcm = extractWavData(body)
        uploadedPcm += pcm
        holdResponse?.let { check(it.await(15, TimeUnit.SECONDS)) { "測試沒在 15 秒內放行轉錄回應" } }
        val status = statusQueue.poll() ?: 200
        val json = if (status == 200) """{"text":"${fixedText ?: textFor(pcm)}"}""" else """{"error":{"message":"fake"}}"""
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(status)
            .message("fake")
            .body(json.toResponseBody("application/json".toMediaType()))
            .build()
    }

    /** A 輪的聲音全是 1、B 輪全是 2；混到就回 mixed，讓錯誤直接看得到。 */
    fun textFor(pcm: ByteArray): String = when {
        pcm.isNotEmpty() && pcm.all { it == B_BYTE } -> "bravo"
        pcm.isNotEmpty() && pcm.all { it == A_BYTE } -> "alpha"
        else -> "mixed"
    }

    private fun extractWavData(multipart: ByteArray): ByteArray {
        val riff = indexOf(multipart, "RIFF".toByteArray())
        require(riff >= 0) { "上傳內容沒有 WAV" }
        var offset = riff + 12
        while (offset + 8 <= multipart.size) {
            val id = String(multipart, offset, 4, Charsets.US_ASCII)
            val size = (multipart[offset + 4].toInt() and 0xff) or
                ((multipart[offset + 5].toInt() and 0xff) shl 8) or
                ((multipart[offset + 6].toInt() and 0xff) shl 16) or
                ((multipart[offset + 7].toInt() and 0xff) shl 24)
            if (id == "data") return multipart.copyOfRange(offset + 8, offset + 8 + size)
            offset += 8 + size
        }
        error("WAV 沒有 data 區塊")
    }

    private fun indexOf(haystack: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }

    const val A_BYTE: Byte = 1
    const val B_BYTE: Byte = 2
}
