package tw.jackle.sayit.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import tw.jackle.sayit.core.sync.SliceAssembler
import tw.jackle.sayit.core.sync.SyncBundle
import tw.jackle.sayit.core.sync.SyncHeader
import tw.jackle.sayit.core.sync.base64Url
import tw.jackle.sayit.core.sync.readSyncLan
import tw.jackle.sayit.core.sync.LanReply
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketException
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.time.measureTime

class SyncLanTest {
    private val vector = JSONObject(javaClass.getResource("/sync-v2/vector-multi.json")!!.readText())
    private val frames = List(vector.getInt("n")) { vector.getJSONArray("slices").getString(it) }
    private val header = vector.getString("header")
    private val bytes = SliceAssembler().run {
        frames.forEach { accept(it) }
        accept(this@SyncLanTest.header)!!
    }
    private val imports = mutableListOf<SyncBundle>()
    private val scanThread = Thread.currentThread()

    private val v3 = JSONObject(java.io.File("../../tests/fixtures/sync-v3.json").readText())
    private fun message(type: String) = base64Url.decode(v3.getString(type))

    @Test fun v3IgnoresSlices() {
        val assembler = SliceAssembler()
        val code = v3.getString("header")
        val piece = JSONObject(javaClass.getResource("/sync-v2/vector-1.json")!!.readText()).getJSONArray("slices").getString(0)
        assembler.accept(piece)
        assertNull(assembler.accept(code))
        assertNull(assembler.accept(piece))
        assertEquals("0abc0001", assembler.header?.sid)
        frames.forEach { assertNull(assembler.accept(it)) }
        assertEquals(0, assembler.received)
        assertThrows(IllegalArgumentException::class.java) { SyncHeader.parse(header.replace("SAYIT2", "SAYIT3")) }
    }

    @Test fun v3VectorsAndRetry() = runBlocking {
        val hello = Source(message("P"))
        val wrong = Source(message("X"))
        val good = Source(message("O"))
        val sockets = ArrayDeque(listOf(hello, wrong, good))
        val scan = scanner { sockets.removeFirst() }
        val code = v3.getString("header")
        feed(scan, code)
        withTimeout(2000) { while (!scan.enteringPin) yield() }
        assertArrayEquals(message("H"), hello.sent.toByteArray())
        assertTrue(hello.closed.isCompleted)
        feed(scan, code)
        scan.submitPin("123", this) { fail() }
        scan.submitPin("a123", this) { fail() }
        assertTrue(scan.enteringPin)
        assertEquals("請輸入電腦上的 4 位數確認碼", scan.hint)
        scan.submitPin("1111", this) { fail() }
        assertFalse(scan.enteringPin)
        withTimeout(2000) { while (!scan.enteringPin) yield() }
        assertEquals("確認碼錯誤，還剩 2 次。", scan.hint)
        scan.submitPin("0073", this) { imports.add(it) }
        withTimeout(2000) { while (imports.isEmpty()) yield() }
        assertArrayEquals(message("V"), good.sent.toByteArray())
        assertArrayEquals(message("mac"), good.sent.toByteArray().copyOfRange(15, 47))
        assertEquals(4, imports.single().keys.size)
        assertFalse(scan.enteringPin)
        assertTrue(coroutineContext[kotlinx.coroutines.Job]!!.children.none { it.isActive })
    }

    @Test fun v3ClosedAndDisconnected() = runBlocking {
        for (reply in listOf<() -> Socket>(
            { Source(message("C")) }, { Source(message("O").copyOf(15)) },
            { Source(message("O").also { it[11] = (it[11].toInt() xor 1).toByte() }) },
            { Source(message("P")) },
            { throw ConnectException() }, { throw SocketTimeoutException() },
        )) {
            var hello = true
            val scan = scanner { if (hello) Source(message("P")) else reply() }
            feed(scan, v3.getString("header"))
            withTimeout(2000) { while (!scan.enteringPin) yield() }
            hello = false
            scan.submitPin("0073", this) { fail() }
            withTimeout(2000) { while (!scan.hint.contains("顯示同步碼")) yield() }
            assertEquals("請在電腦按「顯示同步碼」重掃；碼還在畫面上就先關閉", scan.hint)
            assertFalse(scan.enteringPin)
            assertFalse(scan.canRetryLan)
        }
    }

    @Test fun v3ExpiryAndReplacement() = runBlocking {
        val scan = scanner { Source(message("P")) }
        feed(scan, v3.getString("header"))
        withTimeout(2000) { while (!scan.enteringPin) yield() }
        val next = scanner { Source(message("P").also { ByteBuffer.wrap(it).putInt(7, 1000) }) }
        feed(next, v3.getString("header"))
        withTimeout(2000) { while (!next.enteringPin) yield() }
        feed(next, header)
        assertFalse(next.enteringPin)
        next.submitPin("0073", this) { fail() }
        assertEquals("", next.hint)
        withTimeout(6000) { while (scan.enteringPin) yield() }
        assertTrue(scan.hint.contains("顯示同步碼"))
        assertFalse(next.hint.contains("顯示同步碼"))
    }

    @Test fun v3LateFailureOfOldRoundKeepsNewInput() = runBlocking {
        val closing = java.util.concurrent.CountDownLatch(1)
        val waiting = java.util.concurrent.CountDownLatch(1)
        val old = object : Socket() {
            override fun connect(endpoint: java.net.SocketAddress?, timeout: Int) = Unit
            override fun getOutputStream() = java.io.ByteArrayOutputStream()
            override fun getInputStream() = object : java.io.InputStream() {
                override fun read(): Int {
                    waiting.countDown()
                    while (closing.count > 0) runCatching { closing.await() }
                    throw java.io.IOException("closed")
                }
            }
            override fun close() = closing.countDown()
        }
        val sockets = ArrayDeque(listOf<Socket>(Source(message("P")), old, Source(message("P"))))
        val scan = scanner { sockets.removeFirst() }
        val code = v3.getString("header")
        feed(scan, code)
        withTimeout(2000) { while (!scan.enteringPin) yield() }
        val round = scan.round
        scan.submitPin("0073", this) { fail() }
        withTimeout(2000) { while (waiting.count > 0) yield() }
        val json = String(java.util.Base64.getUrlDecoder().decode(code.removePrefix("SAYIT3H:")))
        feed(scan, "SAYIT3H:" + java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString(json.replace("0abc0001", "0abc0002").toByteArray()))
        withTimeout(2000) { while (!scan.enteringPin) yield() }
        kotlinx.coroutines.delay(300)
        assertTrue(scan.enteringPin)
        assertFalse(round == scan.round)
        scan.cancelTransfers()
    }

    @Test fun v3PinClockAndResumeWiring() {
        val ui = java.io.File("src/main/java/tw/jackle/sayit/ui")
        assertTrue(ui.resolve("SyncScan.kt").readText().contains("SystemClock::elapsedRealtime"))
        assertTrue(ui.resolve("SyncScreen.kt").readText().contains(
            "LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { scan.resumePin(session.viewModelScope) }"
        ))
    }

    @Test fun v3SleepCountsOnResumeAndSubmit() = runBlocking {
        for (action in listOf("resume", "submit", "partial")) {
            var now = 10000L
            val scan = SyncScan(true, true, 0, null, { Source(message("P")) }, { now })
            feed(scan, v3.getString("header"))
            withTimeout(2000) { while (!scan.enteringPin) yield() }
            now += if (action == "partial") 4990 else 5000
            if (action == "submit") scan.submitPin("0073", this) { fail() }
            else scan.resumePin(this)
            if (action == "partial") {
                assertTrue(scan.enteringPin)
                assertEquals(1, coroutineContext[kotlinx.coroutines.Job]!!.children.count { it.isActive })
                withTimeout(1000) { while (scan.enteringPin) yield() }
            }
            assertFalse(scan.enteringPin)
            assertEquals("請在電腦按「顯示同步碼」重掃；碼還在畫面上就先關閉", scan.hint)
        }
    }

    @Test fun v3DeadlineWhileMainThreadBusy() = runBlocking {
        val scan = scanner { Source(message("P").also { ByteBuffer.wrap(it).putInt(7, 100) }) }
        feed(scan, v3.getString("header"))
        withTimeout(2000) { while (!scan.enteringPin) yield() }
        Thread.sleep(120)
        scan.submitPin("0073", this) { fail() }
        assertEquals("請在電腦按「顯示同步碼」重掃；碼還在畫面上就先關閉", scan.hint)
    }

    @Test fun v3WrongStageNeverImports() = runBlocking {
        for (frame in listOf("X", "O", "C")) {
            val scan = scanner { Source(message(frame)) }
            coroutineScope { feed(scan, v3.getString("header")) }
            assertFalse(scan.enteringPin)
            assertTrue(scan.hint.contains("顯示同步碼"))
            if (frame == "C") assertEquals("請在電腦按「顯示同步碼」重掃；碼還在畫面上就先關閉", scan.hint)
            assertTrue(imports.isEmpty())
        }
    }

    @Test fun v3NoNetwork() = runBlocking {
        for (n in listOf(0, frames.size)) {
            val scan = scanner { throw ConnectException() }
            coroutineScope { feed(scan, lanHeader(n).replace("SAYIT2", "SAYIT3")) }
            feed(scan, lanHeader(n).replace("SAYIT2", "SAYIT3"))
            assertTrue(scan.hint.contains(if (n == 0) "換到同一個 Wi-Fi 後，在電腦關閉同步碼，再按「顯示同步碼」重新掃" else "改用多張碼"))
            assertFalse(scan.canRetryLan)
        }
    }

    private fun lanHeader(n: Int = frames.size): String {
        val json = JSONObject(base64Url.decode(header.substringAfter(':')).decodeToString())
            .put("n", n).put("lan", JSONObject().put("host", "192.168.1.2").put("port", 54321))
        return SyncHeader.PREFIX + base64Url.encode(json.toString().toByteArray())
    }

    private fun packet(body: ByteArray = bytes, length: Int = body.size) =
        ByteBuffer.allocate(4 + body.size).putInt(length).put(body).array()

    // 可固定停在讀取，讓掃碼在這時換輪、驗證或取消。即使被關閉仍回傳資料以模擬晚到結果。
    private inner class Source(
        data: ByteArray = packet(),
        val gate: CountDownLatch = CountDownLatch(0),
    ) : Socket() {
        val sent = java.io.ByteArrayOutputStream()
        override fun getOutputStream() = sent
        private var connected = false
        val reading = CompletableDeferred<Unit>()
        val closed = CompletableDeferred<Unit>()
        val input = object : ByteArrayInputStream(data) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                reading.complete(Unit)
                check(gate.await(8, TimeUnit.SECONDS))
                return super.read(b, off, minOf(37, len))
            }
        }

        override fun connect(endpoint: SocketAddress, timeout: Int) {
            assertNotSame(scanThread, Thread.currentThread())
            assertTrue(endpoint in listOf(InetSocketAddress("192.168.1.2", 54321), InetSocketAddress("172.16.0.1", 1234)))
            assertEquals(1500, timeout)
            connected = true
        }

        override fun getInputStream(): InputStream {
            check(connected)
            return input
        }

        override fun close() {
            closed.complete(Unit)
            gate.countDown()
        }
    }

    private fun scanner(socket: () -> Socket) = SyncScan(
        true, true, 0, null, socket, elapsedMillis = { System.nanoTime() / 1_000_000 },
    )

    private fun CoroutineScope.feed(scan: SyncScan, text: String) {
        scan.receive(text, this) {
            assertSame(scanThread, Thread.currentThread())
            assertEquals(ScanPage.Verifying, scan.page)
            imports.add(it)
        }
    }

    @Test fun newScanBindsOnlyWifiAndRechecksOnRetry() = runBlocking {
        var available = arrayOf("mobile")
        val bound = mutableListOf<Socket>()
        val first = Source(packet(length = -1))
        val second = Source()
        val sockets = ArrayDeque(listOf(first, second))
        val networks = SyncNetworks({ available }, { it == "wifi" }) { network, socket ->
            assertEquals("wifi", network)
            bound.add(socket)
        }
        val scan = newSyncScan(true, true, 0, null, networks) { sockets.removeFirst() }
        coroutineScope { feed(scan, lanHeader(0)) }
        assertTrue(bound.isEmpty())
        assertTrue(first.closed.isCompleted)
        assertTrue(scan.canRetryLan)
        available += "wifi"
        coroutineScope { scan.retryLan(this) { imports.add(it) } }
        assertSame(second, bound.single())
        assertTrue(second.closed.isCompleted)
        assertEquals(4, imports.single().keys.size)
    }

    @Test fun bindingFailureClosesBeforeDefaultSocketReads() = runBlocking {
        val failed = Source()
        val fallback = Source()
        val networks = SyncNetworks({ arrayOf("wifi") }, { true }) { _, socket ->
            assertSame(failed, socket)
            throw SocketException("EPERM")
        }
        var attempts = 0
        val scan = newSyncScan(true, true, 0, null, networks) {
            if (++attempts == 1) failed else {
                assertTrue(failed.closed.isCompleted)
                fallback
            }
        }
        coroutineScope { feed(scan, lanHeader(0)) }
        assertEquals(2, attempts)
        assertTrue(fallback.closed.isCompleted)
        assertEquals(4, imports.single().keys.size)
    }

    @Test fun connectFailureClosesBeforeOneDefaultAttempt() = runBlocking {
        val head = SyncHeader.parse(lanHeader(0))
        val failed = object : Socket() {
            override fun connect(endpoint: SocketAddress, timeout: Int) {
                assertEquals(1500, timeout)
                throw SocketException("EPERM")
            }
        }
        val fallback = Source()
        assertArrayEquals(bytes, (readSyncLan(head, { failed }) {
            assertTrue(failed.isClosed)
            fallback
        } as LanReply.Body).bytes)
        assertTrue(fallback.closed.isCompleted)
        var attempts = 0
        assertNull(readSyncLan(head, { throw SocketException() }) {
            attempts++
            throw ConnectException()
        })
        assertEquals(1, attempts)
        assertNull(readSyncLan(head, { throw SocketTimeoutException() }) { error("逾時不可重連") })
    }

    @Test fun readFailureDoesNotRetryOnDefaultNetwork() = runBlocking {
        val broken = object : Socket() {
            override fun connect(endpoint: SocketAddress, timeout: Int) = Unit
            override fun getInputStream(): InputStream = throw SocketException()
        }
        assertNull(readSyncLan(SyncHeader.parse(lanHeader(0)), { broken }) { error("讀取失敗不可重連") })
        assertTrue(broken.isClosed)
    }

    @Test fun rejectWrongLengthBeforeReadingBodyAndRejectTruncation() = runBlocking {
        val head = SyncHeader.parse(lanHeader())
        for (length in listOf(Int.MAX_VALUE, -1, head.len - 1)) {
            val source = Source(packet(length = length))
            assertNull(readSyncLan(head) { source })
            assertEquals(bytes.size, source.input.available())
            assertTrue(source.closed.isCompleted)
        }
        assertNull(readSyncLan(head) { Source(packet().dropLast(1).toByteArray()) })
        assertArrayEquals(bytes, (readSyncLan(head) { Source() } as LanReply.Body).bytes)
    }

    @Test fun overallReadTimeoutThenManualRetry() = runBlocking {
        val blocked = Source(gate = CountDownLatch(1))
        val sources = ArrayDeque(listOf(blocked, Source()))
        val scan = scanner { sources.removeFirst() }
        val elapsed = measureTime {
            coroutineScope {
                feed(scan, lanHeader(0))
                withTimeout(2000) { blocked.reading.await() }
                assertEquals("正在連線到電腦…", scan.hint)
                feed(scan, lanHeader(0))
            }
        }
        assertTrue(elapsed.toString(), elapsed.inWholeMilliseconds in 4900..7000)
        assertTrue(blocked.closed.isCompleted)
        assertTrue(imports.isEmpty())
        assertTrue(scan.canRetryLan)
        coroutineScope {
            feed(scan, lanHeader(0))
            assertTrue(scan.canRetryLan)
            scan.retryLan(this) { imports.add(it) }
            assertFalse(scan.canRetryLan)
            scan.retryLan(this) { fail() }
        }
        assertEquals(4, imports.single().keys.size)
        assertEquals(ScanPage.Verifying, scan.page)
    }

    @Test fun lanFailureRetriesWifiOnlyOrContinuesScanning() = runBlocking {
        for (factory in listOf<() -> Socket>(
            { throw ConnectException() },
            { throw SocketTimeoutException() },
            { Source(packet(length = Int.MAX_VALUE)) },
            { Source(packet(ByteArray(bytes.size))) },
        )) {
            val scan = scanner(factory)
            coroutineScope {
                feed(scan, lanHeader())
                assertTrue(scan.legacyLan)
                assertEquals("正在從電腦取得資料", scan.hint)
                assertNull(scan.progressText)
            }
            assertEquals(ScanPage.Scanning, scan.page)
            assertFalse(scan.canRetryLan)
            assertEquals("連不上電腦，請在電腦按「改用多張碼」。", scan.hint)
            assertNull(scan.progressText)
            feed(scan, frames.first())
            assertEquals("", scan.hint)
            assertEquals("已收到 1／${frames.size}", scan.progressText)
            coroutineScope { frames.drop(1).forEach { feed(scan, it) } }
            assertEquals(4, imports.single().keys.size)
            imports.clear()

            val wifi = scanner(factory)
            coroutineScope { feed(wifi, lanHeader(0)) }
            assertTrue(wifi.canRetryLan)
            assertFalse(wifi.hint.contains("改用多張碼"))
            feed(wifi, headerWithNewId())
            assertFalse(wifi.canRetryLan)
            assertEquals("", wifi.hint)

            val dual = scanner(factory)
            coroutineScope {
                feed(dual, lanHeader())
                feed(dual, frames.first())
                assertEquals("", dual.hint)
            }
            assertFalse(dual.canRetryLan)
            assertEquals(1, dual.received)
            assertEquals("", dual.hint)
            coroutineScope { frames.drop(1).forEach { feed(dual, it) } }
            assertEquals(4, imports.single().keys.size)
            imports.clear()
        }
    }

    @Test fun badQrBeforeLateHeaderDoesNotCancelLan() = runBlocking {
        val source = Source(gate = CountDownLatch(1))
        val scan = scanner { source }
        coroutineScope {
            feed(scan, frames.first().substringBeforeLast(':') + ":" + base64Url.encode(ByteArray(700)))
            frames.drop(1).forEach { feed(scan, it) }
            feed(scan, lanHeader())
            withTimeout(2000) {
                source.reading.await()
                while (scan.received != 0) yield()
            }
            assertEquals(ScanPage.Scanning, scan.page)
            assertFalse(source.closed.isCompleted)
            source.gate.countDown()
        }
        assertEquals(4, imports.single().keys.size)
    }

    @Test fun validQrClosesBlockedReadAndWinsOnlyOnce() = runBlocking {
        val source = Source(gate = CountDownLatch(1))
        val scan = scanner { source }
        withTimeout(2000) {
            feed(scan, lanHeader())
            source.reading.await()
            frames.forEach { feed(scan, it) }
            yield() // 讓 QR 工作啟動，主執行緒不等解密就能繼續收碼。
            assertEquals(ScanPage.Scanning, scan.page)
            source.closed.await()
        }
        assertEquals(1, imports.size)
    }

    @Test fun bothVerifiedResultsQueuedOnMainOnlyFirstWins() {
        // 主執行緒先扣住兩份已驗證結果，再依指定順序交回。
        val tasks = LinkedBlockingQueue<Runnable>()
        val failures = mutableListOf<Throwable>()
        // 不接在 runBlocking 底下：等不到工作時，它會永遠等沒人執行的佇列。工作拋的錯改由這裡接住。
        val scope = CoroutineScope(Executor { tasks.add(it) }.asCoroutineDispatcher() +
            CoroutineExceptionHandler { _, e -> failures.add(e) })
        fun next() = checkNotNull(tasks.poll(2, TimeUnit.SECONDS))
        for (wifiFirst in listOf(true, false)) {
            val scan = scanner { Source() }
            scope.feed(scan, lanHeader())
            frames.forEach { scope.feed(scan, it) }
            val startLan = next()
            val startQr = next()
            startLan.run()
            val lanResult = next()
            startQr.run()
            val qrResult = next()
            if (wifiFirst) {
                lanResult.run()
                qrResult.run()
            } else {
                qrResult.run()
                lanResult.run()
            }
            failures.firstOrNull()?.let { throw it }
            assertEquals(1, imports.size)
            assertEquals(if (wifiFirst) "已透過 Wi-Fi 取得" else "已透過掃碼取得", scan.receipt)
            imports.clear()
        }
    }

    @Test fun conflictingAndRepeatedQrDuringVerificationImportOnce() = runBlocking {
        val scan = scanner { error("沒有區網位址") }
        coroutineScope {
            feed(scan, header)
            frames.forEach { feed(scan, it) }
            feed(scan, header)
            assertEquals("", scan.hint)
            feed(scan, frames.first().substringBeforeLast(':') + ":" + base64Url.encode(ByteArray(700)))
            frames.forEach { feed(scan, it) }
        }
        assertEquals(1, imports.size)
    }

    private fun headerWithNewId(): String {
        val json = JSONObject(base64Url.decode(header.substringAfter(':')).decodeToString()).put("sid", "abcdef01")
        return SyncHeader.PREFIX + base64Url.encode(json.toString().toByteArray())
    }

    @Test fun authenticatedBrokenContentStopsBlockedLan() = runBlocking {
        val head = SyncHeader.parse(header)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(head.k, "AES"), GCMParameterSpec(128, head.nonce))
        cipher.updateAAD("SAYIT2".toByteArray())
        val broken = cipher.doFinal(ByteArray(head.len - 16))
        val source = Source(gate = CountDownLatch(1))
        val scan = scanner { source }
        withTimeout(2000) {
            feed(scan, lanHeader())
            source.reading.await()
            frames.forEachIndexed { i, frame ->
                val piece = broken.copyOfRange(i * 700, minOf((i + 1) * 700, broken.size))
                feed(scan, frame.substringBeforeLast(':') + ":" + base64Url.encode(piece))
            }
            source.closed.await()
        }
        assertEquals(ScanPage.Failed, scan.page)
        assertEquals("同步包內容損毀", scan.hint)
        assertTrue(imports.isEmpty())
    }

    @Test fun newSessionDiscardsBothLateResults() = runBlocking {
        val source = Source(gate = CountDownLatch(1))
        val scan = scanner { source }
        withTimeout(2000) {
            feed(scan, lanHeader())
            source.reading.await()
            frames.forEach { feed(scan, it) }
            feed(scan, headerWithNewId())
            source.closed.await()
        }
        assertTrue(imports.isEmpty())
        assertEquals(ScanPage.Scanning, scan.page)
        assertEquals(0, scan.received)
        coroutineScope {
            frames.forEach { feed(scan, it.replace(vector.getString("sid"), "abcdef01")) }
        }
        assertEquals(1, imports.size)
    }

    @Test fun cancelDuringConnectClosesSocketImmediately() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val closed = CountDownLatch(1)
        val scan = scanner {
            object : Socket() {
                override fun connect(endpoint: SocketAddress, timeout: Int) {
                    started.complete(Unit)
                    check(closed.await(3, TimeUnit.SECONDS))
                    throw ConnectException()
                }
                override fun close() = closed.countDown()
            }
        }
        withTimeout(1500) {
            val active = launch { feed(scan, lanHeader(0)) }
            started.await()
            active.cancelAndJoin()
        }
        assertFalse(scan.canRetryLan)
    }

    @Test fun leavingScanOrReadingLegacyClosesSocket() = runBlocking {
        for (legacy in listOf(false, true)) {
            val source = Source(gate = CountDownLatch(1))
            val scan = scanner { source }
            withTimeout(2000) {
                val active = launch { feed(scan, lanHeader(0)) }
                source.reading.await()
                if (legacy) feed(scan, "SAYITKEYS1:eyJncm9xIjoidGVzdCJ9") else active.cancelAndJoin()
                source.closed.await()
            }
            if (legacy) assertTrue(imports.single().isLegacy) else assertTrue(imports.isEmpty())
        }
    }
}
