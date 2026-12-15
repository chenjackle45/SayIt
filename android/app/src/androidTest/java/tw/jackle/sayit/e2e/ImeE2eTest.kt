package tw.jackle.sayit.e2e

import android.Manifest
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import tw.jackle.sayit.SayItApplication
import tw.jackle.sayit.core.api.GroqTranscriptionClient
import tw.jackle.sayit.core.audio.AudioRecorder
import tw.jackle.sayit.core.text.EnhancementProvider
import tw.jackle.sayit.testhost.ImeTestHostActivity
import java.io.FileInputStream
import java.util.concurrent.CountDownLatch

/**
 * 端到端：真的鍵盤服務、真的輸入框、真的按鈕；只有麥克風與 Groq 換成假的。
 * 計畫：docs/plan-android-e2e.md
 */
@RunWith(AndroidJUnit4::class)
class ImeE2eTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val app = instrumentation.targetContext.applicationContext as SayItApplication
    private lateinit var scenario: ActivityScenario<ImeTestHostActivity>
    private var originalIme: String = ""

    @Before
    fun setUp() {
        instrumentation.uiAutomation.grantRuntimePermission(PACKAGE, Manifest.permission.RECORD_AUDIO)
        originalIme = shell("settings get secure default_input_method").trim()

        // 先停用 SayIt，讓鍵盤服務重建，才會拿到假的錄音器、也不帶上一案的狀態
        shell("ime disable $IME_ID")
        awaitImeServiceGone()

        FakeRecorder.reset()
        FakeGroq.reset()
        app.recorderFactory = { FakeRecorder }
        app.groqClient = GroqTranscriptionClient(FakeGroq.client)
        app.preferences.groqAudioConsent = true
        app.preferences.enhancementEnabled = false
        app.vault.saveKey(EnhancementProvider.GROQ, TEST_KEY)
        app.recordingsDir.deleteRecursively()
    }

    private fun openKeyboard() {
        shell("settings put secure show_ime_with_hard_keyboard 1")
        shell("ime enable $IME_ID")
        shell("ime set $IME_ID")
        waitUntil("SayIt 要成為目前輸入法") { shell("settings get secure default_input_method").trim() == IME_ID }

        scenario = ActivityScenario.launch(ImeTestHostActivity::class.java)
        host { it.showKeyboard() }
        key(MIC)
    }

    @After
    fun tearDown() {
        if (::scenario.isInitialized) scenario.close()
        // 先讓鍵盤服務結束，再清錄音、還原注入值，避免服務帶著上一案的狀態
        shell("ime disable $IME_ID")
        try {
            awaitImeServiceGone()
            app.recordingsDir.deleteRecursively()
        } finally {
            app.recorderFactory = { AudioRecorder() }
            app.groqClient = GroqTranscriptionClient()
            if (originalIme == IME_ID) shell("ime enable $IME_ID")
            if (originalIme.isNotEmpty() && originalIme != "null") shell("ime set $originalIme")
        }
    }

    private fun awaitImeServiceGone() {
        val deadline = SystemClock.uptimeMillis() + TIMEOUT_MS
        var last = ""
        while (SystemClock.uptimeMillis() < deadline) {
            last = shell("dumpsys activity services $IME_ID")
            // 輸出要真的是服務清單，空字串或錯誤訊息不算「已結束」
            if (last.contains("ACTIVITY MANAGER SERVICES") && !last.contains("ServiceRecord")) return
            SystemClock.sleep(100)
        }
        fail("鍵盤服務沒有結束，dumpsys：\n${last.take(2000)}")
    }

    @Test
    fun interruptedSyncVisibleBeforeOpeningAppAndDoesNotBlockRecording() {
        check(app.syncFiles.pendingServices.value == emptySet<EnhancementProvider>())
        val originalTutorial = app.preferences.syncTutorialSeen
        app.preferences.syncTutorialSeen = false
        app.testScanFrames = emptyList()
        try {
            app.syncFiles.writeMarker(setOf(EnhancementProvider.GROQ, EnhancementProvider.OPENAI))
            openKeyboard()
            key("上次同步沒有完成，請重新掃碼\nGroq、OpenAI")
            key("保留手機上的金鑰").click()
            key("Groq").click()
            val reminder = "上次同步沒有完成，請重新掃碼\nOpenAI"
            key(reminder)
            key(TYPING).click()
            assertTrue(device.wait(Until.gone(By.text(reminder)), TIMEOUT_MS))
            key("語音").click()
            key(reminder)
            recordOnce(FakeGroq.B_BYTE)
            waitUntil("提醒不應阻擋錄音") { text() == "bravo" }
            key(reminder).click()
            key("開始掃碼")
            device.pressBack()
            device.pressBack()
        } finally {
            app.testScanFrames = null
            app.preferences.syncTutorialSeen = originalTutorial
            app.syncFiles.writeMarker(emptySet())
        }
    }

    // 1. 普通口述：自動插入一次、錄音檔清掉
    @Test
    fun ordinaryDictationInsertsOnce() {
        openKeyboard()
        setText("", 0, 0)
        recordOnce(FakeGroq.B_BYTE)
        waitUntil("輸入框要出現 bravo") { text() == "bravo" }
        assertEquals(listOf("bravo"), commits())
        waitUntil("插入後錄音檔要清掉") { pcmCount() == 0 }
    }

    // 2. 錄音中游標被移走：不自動插入，點了才插在新位置
    @Test
    fun cursorMovedDuringRecordingWaitsForTap() {
        openKeyboard()
        setText("hello world", 11, 11)
        key(MIC).click()
        val run = awaitRun(1)
        run.emit(bytes(FakeGroq.B_BYTE))
        host { it.editor.setSelection(5) }
        key(STOP).click()
        val insert = key(INSERT_PREFIX, prefix = true)
        assertEquals("hello world", text())
        assertEquals(emptyList<String>(), commits())
        insert.click()
        waitUntil("點了才插在新位置") { text() == "hellobravo world" }
        assertEquals(listOf("bravo"), commits())
    }

    // 3. 有選取時按普通麥克風：選取的字不被蓋掉
    @Test
    fun selectionNotOverwrittenByOrdinaryDictation() {
        openKeyboard()
        setText("hello world", 0, 5)
        recordOnce(FakeGroq.B_BYTE)
        key(INSERT_PREFIX, prefix = true)
        assertEquals("hello world", text())
        assertEquals(0 to 5, selection())
        assertEquals(emptyList<String>(), commits())
    }

    // 4. 重講選取：結果出來不會自己取代，點了才取代
    @Test
    fun respeakSelectionReplacesOnlyAfterTap() {
        openKeyboard()
        setText("hello world", 0, 5)
        openCorrectionPage()
        key(RESPEAK).click()
        val run = awaitRun(1)
        run.emit(bytes(FakeGroq.B_BYTE))
        key(STOP).click()
        val insert = key(INSERT_PREFIX, prefix = true)
        assertEquals("hello world", text())
        assertEquals(emptyList<String>(), commits())
        insert.click()
        waitUntil("點了才取代選取") { text() == "bravo world" }
        assertEquals(listOf("bravo"), commits())
    }

    // 4b. 重講選取、轉錄中改選別段：只取代點擊當下選的字
    @Test
    fun respeakWithSelectionChangedDuringTranscriptionReplacesSelectionAtTap() {
        openKeyboard()
        setText("hello world", 0, 5)
        openCorrectionPage()
        key(RESPEAK).click()
        val run = awaitRun(1)
        run.emit(bytes(FakeGroq.B_BYTE))
        val hold = CountDownLatch(1)
        FakeGroq.holdResponse = hold
        key(STOP).click()
        waitUntil("轉錄請求要送出") { FakeGroq.uploadedPcm.size == 1 }
        host { it.editor.setSelection(6, 11) }
        hold.countDown()
        val insert = key(INSERT_PREFIX, prefix = true)
        assertEquals("hello world", text())
        assertEquals(emptyList<String>(), commits())
        insert.click()
        waitUntil("取代的是點擊當下選的 world") { text() == "hello bravo" }
        assertEquals(listOf("bravo"), commits())
    }

    // 5. 修正頁：確定在修正頁，舊的兩個按鈕不存在
    @Test
    fun correctionPageHasNoUndoOrRespeakLast() {
        openKeyboard()
        openCorrectionPage()
        assertNull(device.findObject(By.textContains("撤銷")))
        assertNull(device.findObject(By.textContains("剛才那段")))
    }

    // 6. 取消 A 後立刻錄 B：A 的晚到聲音與停止回呼都不影響 B，上傳的只有 B
    @Test
    fun cancelThenRecordAgainKeepsOnlySecondRun() {
        openKeyboard()
        setText("", 0, 0)
        FakeRecorder.reportStopAutomatically = false
        key(MIC).click()
        val runA = awaitRun(1)
        runA.emit(bytes(FakeGroq.A_BYTE))
        key(CANCEL).click()
        waitUntil("取消要停止 A 的錄音器（真的錄音器沒停會拒絕開始 B）") { runA.stopRequested }
        key(MIC).click()
        val runB = awaitRun(2)

        // A 的最後一塊與停止回呼在 B 開始後才到
        runA.emit(bytes(FakeGroq.A_BYTE))
        runA.reportStopped()
        instrumentation.waitForIdleSync()
        key(STOP) // B 要還在錄音

        val bBytes = bytes(FakeGroq.B_BYTE)
        runB.emit(bBytes)
        key(STOP).click()
        waitUntil("輸入框要出現 bravo") { text() == "bravo" }
        assertEquals(1, FakeGroq.uploadedPcm.size)
        assertArrayEquals(bBytes, FakeGroq.uploadedPcm.single())
        assertEquals(listOf("bravo"), commits())
    }

    // 7. 錄音中收起鍵盤：保留錄音、不送出；打開後重送，點了才插入一次
    @Test
    fun hiddenKeyboardKeepsPendingAndRetryInsertsOnce() {
        openKeyboard()
        setText("", 0, 0)
        key(MIC).click()
        val run = awaitRun(1)
        val pcm = bytes(FakeGroq.B_BYTE)
        run.emit(pcm)
        host { it.hideKeyboard() }
        assertTrue("鍵盤要收起", device.wait(Until.gone(By.text(STOP)), TIMEOUT_MS))
        waitUntil("錄音要留著") { pcmCount() == 1 }
        assertEquals(0, FakeGroq.uploadedPcm.size)

        host { it.showKeyboard() }
        key(RETRY).click()
        val insert = key(INSERT_PREFIX, prefix = true)
        assertEquals(emptyList<String>(), commits())
        assertArrayEquals(pcm, FakeGroq.uploadedPcm.single())
        insert.click()
        waitUntil("點了才插入") { text() == "bravo" }
        assertEquals(listOf("bravo"), commits())
        waitUntil("插入後錄音檔要清掉") { pcmCount() == 0 }
    }

    @Test
    fun unreadableSnapshotStopsUploadAndKeepsRecordingForRetry() {
        val snapshot = app.filesDir.resolve("desktop-vocab.json")
        val original = if (snapshot.exists()) snapshot.readBytes() else null
        openKeyboard()
        try {
            snapshot.writeText("{}")
            recordOnce(FakeGroq.B_BYTE)
            key("電腦詞庫讀取失敗，請重新同步")
            key(RETRY)
            assertTrue(FakeGroq.uploadedPcm.isEmpty())
            assertTrue(commits().isEmpty())
        } finally {
            if (original == null) snapshot.delete() else snapshot.writeBytes(original)
        }
        key(RETRY).click()
        key(INSERT_PREFIX, prefix = true).click()
        waitUntil("修復詞庫後可重送插入") { text() == "bravo" }
        assertEquals(1, FakeGroq.uploadedPcm.size)
    }

    // 8. 轉錄失敗：錄音留著；重送上傳同一段聲音，成功後點了才插入
    @Test
    fun transcriptionFailureKeepsAudioAndRetrySucceeds() {
        openKeyboard()
        setText("", 0, 0)
        FakeGroq.statusQueue += 503
        recordOnce(FakeGroq.B_BYTE)
        key(RETRY).click()
        val insert = key(INSERT_PREFIX, prefix = true)
        assertEquals(2, FakeGroq.uploadedPcm.size)
        assertArrayEquals(FakeGroq.uploadedPcm[0], FakeGroq.uploadedPcm[1])
        assertEquals("", text())
        insert.click()
        waitUntil("點了才插入") { text() == "bravo" }
        assertEquals(listOf("bravo"), commits())
    }

    // ── helpers ──

    private fun recordOnce(fill: Byte) {
        key(MIC).click()
        val run = awaitRun(1)
        run.emit(bytes(fill))
        key(STOP).click()
    }

    private fun openCorrectionPage() {
        key(TYPING).click()
        key(FIX_TAB).click()
        key(DELETE_WORD) // 修正頁才有的鍵，證明真的切到了
    }

    private fun awaitRun(count: Int): FakeRecorder.Run {
        waitUntil("錄音器要開始第 $count 輪") { FakeRecorder.runs.size >= count }
        return FakeRecorder.runs[count - 1]
    }

    private fun key(text: String, prefix: Boolean = false): UiObject2 {
        val selector = if (prefix) By.textStartsWith(text) else By.text(text)
        return device.wait(Until.findObject(selector), TIMEOUT_MS)
            ?: fail("找不到鍵盤上的「$text」\n${windowDump()}") as Nothing
    }

    private fun bytes(fill: Byte) = ByteArray(3200) { fill }

    private fun setText(value: String, start: Int, end: Int) = host {
        it.editor.setText(value)
        it.editor.setSelection(start, end)
        it.editor.commits.clear()
    }

    private fun text(): String = host { it.editor.text.toString() }
    private fun selection(): Pair<Int, Int> = host { it.editor.selectionStart to it.editor.selectionEnd }
    private fun commits(): List<String> = host { it.editor.commits.toList() }
    private fun pcmCount(): Int = app.recordingsDir.listFiles()?.count { it.isFile } ?: 0

    private fun <T> host(block: (ImeTestHostActivity) -> T): T {
        var result: Result<T>? = null
        scenario.onActivity { result = runCatching { block(it) } }
        return result!!.getOrThrow()
    }

    private fun waitUntil(message: String, timeoutMs: Long = TIMEOUT_MS, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(50)
        }
        fail("$message（等了 $timeoutMs ms）\n${windowDump()}")
    }

    private fun windowDump(): String = try {
        val out = java.io.ByteArrayOutputStream()
        device.dumpWindowHierarchy(out)
        out.toString().lines().filter { "text=\"\"" !in it }.joinToString("\n").take(4000)
    } catch (e: Exception) {
        "（無法輸出畫面：${e.message}）"
    }

    private fun shell(command: String): String {
        val pfd: ParcelFileDescriptor = instrumentation.uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { (it as FileInputStream).readBytes().toString(Charsets.UTF_8) }
    }

    companion object {
        private const val PACKAGE = "tw.jackle.sayit"
        private const val IME_ID = "tw.jackle.sayit/.ime.SayItInputMethodService"
        private const val TEST_KEY = "gsk_e2e_fake_key_never_sent"
        private const val TIMEOUT_MS = 10_000L

        private const val MIC = "🎙 開始說話"
        private const val STOP = "停止"
        private const val CANCEL = "取消"
        private const val RETRY = "重送"
        private const val INSERT_PREFIX = "點此插入："
        private const val TYPING = "打字"
        private const val FIX_TAB = "修正"
        private const val DELETE_WORD = "刪前一詞"
        private const val RESPEAK = "🎙 重講選取文字"
    }
}
