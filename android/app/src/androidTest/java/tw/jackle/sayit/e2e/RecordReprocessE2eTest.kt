package tw.jackle.sayit.e2e

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import okhttp3.Dns
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import tw.jackle.sayit.MainActivity
import tw.jackle.sayit.SayItApplication
import tw.jackle.sayit.core.api.TextEnhancementClient
import tw.jackle.sayit.core.storage.LocalRecord
import tw.jackle.sayit.core.storage.LocalRecordStore
import tw.jackle.sayit.core.storage.RecordRetention
import tw.jackle.sayit.core.text.EnhancementProvider
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** 從記錄重新整理：畫面與儲存是真的，整理服務換成假的 HTTP 回應。僅在乾淨的測試模擬器執行。 */
@RunWith(AndroidJUnit4::class)
class RecordReprocessE2eTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val app = instrumentation.targetContext.applicationContext as SayItApplication
    private val prefs = app.getSharedPreferences("sayit_preferences", 0)
    private val fields = listOf("onboarding_completed", "floating_intro_seen", "enhancement_consent_map", "enhancement_enabled", "enhancement_provider")
    private var original: Map<String, Any?>? = null

    private val requests = AtomicInteger()
    @Volatile private var status = 200
    @Volatile private var reply = "新結果"
    @Volatile private var hold: CountDownLatch? = null
    private val fakeService = Interceptor { chain ->
        requests.incrementAndGet()
        val fails = "壞掉的" in Buffer().also { chain.request().body!!.writeTo(it) }.readUtf8()
        if (!fails) hold?.let { check(it.await(15, TimeUnit.SECONDS)) }
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(if (fails) 500 else status).message("fake")
            .body("""{"choices":[{"message":{"content":"$reply"}}]}""".toResponseBody("application/json".toMediaType()))
            .build()
    }
    // 比字數門檻短，自動整理會跳過
    private val record = LocalRecord(rawText = "短句", finalText = null, wasEnhanced = false, recordMs = 1200, transcribeMs = 300, enhanceMs = null)

    @Before
    fun setUp() {
        OnboardingKeyImportE2eTest.checkOnlyTestKeys(app)
        original = prefs.all.filterKeys { it in fields }
        app.preferences.onboardingCompleted = true
        app.preferences.floatingIntroSeen = true
        app.preferences.clearAllEnhancementConsents()
        app.vault.saveKey(EnhancementProvider.GROQ, "gsk_e2e_fake_never_sent")
        app.enhancementClient = TextEnhancementClient(
            // 假服務沒接上時，查網址就失敗，不會連到真的服務
            OkHttpClient.Builder().addInterceptor(fakeService).dns(object : Dns {
                override fun lookup(hostname: String): Nothing = error("測試不得連外：$hostname")
            }).build(),
        )
        app.recordStore.append(record, true, RecordRetention.FOREVER)
    }

    @After
    fun tearDown() {
        val saved = original ?: return
        hold?.countDown()
        app.enhancementClient = TextEnhancementClient()
        app.vault.deleteKey(EnhancementProvider.GROQ)
        app.recordStore.delete(record.id)
        prefs.edit().apply {
            fields.forEach { remove(it) }
            saved.forEach { (key, value) -> if (value is Boolean) putBoolean(key, value) else putString(key, value as String) }
        }.commit()
        instrumentation.runOnMainSync { app.controller.refresh() }
    }

    private fun find(text: String): UiObject2 =
        device.wait(Until.findObject(By.text(text)), 5000) ?: error("畫面上找不到「$text」")

    private fun stored() = app.recordStore.list(RecordRetention.FOREVER).firstOrNull { it.id == record.id }

    private fun shot(name: String) {
        device.waitForIdle()
        device.takeScreenshot(app.getExternalFilesDir(null)!!.resolve("reprocess-$name.png"))
    }

    private fun onRecordPage(block: () -> Unit) = ActivityScenario.launch(MainActivity::class.java).use {
        find("短句").click()
        find("整理這段文字")
        block()
    }

    @Test
    fun refusingConsentSendsNothing() = onRecordPage {
        shot("before")
        find("整理這段文字").click()
        find("傳送文字至 Groq 整理？")
        // 按同意也算同意送出選來修改的文字，所以這裡要寫明
        assertTrue(device.hasObject(By.textContains("以及你選來修改的文字")))
        shot("consent")
        find("不同意").click()
        find("整理這段文字")
        assertEquals(0, requests.get())
        assertEquals(record, stored())
        assertEquals(null, app.preferences.enhancementConsentFor(EnhancementProvider.GROQ))
    }

    @Test
    fun agreeingReplacesResultOnceAndKeepsOriginal() = onRecordPage {
        hold = CountDownLatch(1)
        find("整理這段文字").click()
        find("同意並整理").click()
        val busy = find("整理中…")
        shot("busy")
        busy.click()
        instrumentation.runOnMainSync { app.controller.reprocess(record) }
        hold!!.countDown()
        find("新結果")
        find("重新整理")
        shot("after")
        assertEquals(1, requests.get())
        val saved = stored()!!
        assertEquals(record.copy(finalText = "新結果", wasEnhanced = true, enhanceMs = saved.enhanceMs), saved)
        find("原文").click()
        find("短句")
    }

    @Test
    fun failureKeepsRecordAndShowsReason() = onRecordPage {
        app.preferences.setEnhancementConsent(EnhancementProvider.GROQ, true)
        status = 500
        find("整理這段文字").click()
        find("沒有整理：服務錯誤（HTTP 500）")
        shot("failed")
        assertEquals(record, stored())
        status = 200
        find("整理這段文字").click()
        find("新結果")
        assertFalse(device.hasObject(By.textStartsWith("沒有整理：")))
        // 正在看原文時重新整理，完成後要切回整理後的新內容
        find("原文").click()
        find("短句")
        reply = "第二次"
        find("重新整理").click()
        find("第二次")
    }

    // 修改的記錄，原文是說出的指令；重新整理會拿指令蓋掉改好的字
    @Test
    fun editRecordCannotBeReprocessed() {
        app.recordStore.update(record.copy(rawText = "翻成英文", finalText = "Good morning", wasEnhanced = true, isEdit = true), RecordRetention.FOREVER)
        ActivityScenario.launch(MainActivity::class.java).use {
            find("Good morning").click()
            find("說的指令")
            assertFalse(device.hasObject(By.text("重新整理")))
        }
    }

    // 打開最舊的第 50 筆，整理途中用鍵盤新增一筆：清單只載入 50 筆，詳情頁不能變空白
    @Test
    fun recordPushedOutOfListStaysOpen() {
        val fillers = (1..49).map { LocalRecord(createdAtMs = record.createdAtMs + it, rawText = "填充 $it", finalText = null, wasEnhanced = false, recordMs = 1, transcribeMs = 1, enhanceMs = null) }
        val extra = record.copy(id = "extra", createdAtMs = record.createdAtMs + 100, rawText = "新的一筆")
        try {
            fillers.forEach { app.recordStore.append(it, true, RecordRetention.FOREVER) }
            app.preferences.setEnhancementConsent(EnhancementProvider.GROQ, true)
            ActivityScenario.launch(MainActivity::class.java).use {
                find("詞庫")
                repeat(40) {
                    if (device.findObject(By.text("短句")) == null) {
                        device.swipe(device.displayWidth / 2, device.displayHeight * 3 / 4, device.displayWidth / 2, device.displayHeight / 4, 10)
                        device.waitForIdle()
                    }
                }
                find("短句").click()
                hold = CountDownLatch(1)
                find("整理這段文字").click()
                find("整理中…")
                app.recordStore.append(extra, true, RecordRetention.FOREVER)
                instrumentation.runOnMainSync { app.controller.refresh() }
                val deadline = System.currentTimeMillis() + 5000
                while (app.controller.state.value.records.none { it.id == "extra" } && System.currentTimeMillis() < deadline) Thread.sleep(50)
                assertTrue(app.controller.state.value.records.none { it.id == record.id })
                find("整理中…")
                hold!!.countDown()
                find("新結果")
                find("重新整理")
            }
        } finally {
            (fillers + extra).forEach { app.recordStore.delete(it.id) }
        }
    }

    // 整理前開始的載入比較晚完成，不能把清單蓋回舊內容
    @Test
    fun lateReloadDoesNotRestoreOldText() {
        app.preferences.setEnhancementConsent(EnhancementProvider.GROQ, true)
        val state = app.controller.state
        val blockOnce = AtomicBoolean(true)
        val listed = CountDownLatch(1)
        val release = CountDownLatch(1)
        val realStore = app.recordStore
        // 清單讀完、算統計時才取時間：在這裡停住，手上就是整理前的清單
        app.recordStore = LocalRecordStore(app.filesDir) {
            if (Thread.currentThread().stackTrace.any { it.methodName == "statistics" } && blockOnce.getAndSet(false)) {
                listed.countDown()
                release.await(15, TimeUnit.SECONDS)
            }
            System.currentTimeMillis()
        }
        try {
            instrumentation.runOnMainSync { app.controller.reloadDataAsync() }
            assertTrue(listed.await(5, TimeUnit.SECONDS))
            instrumentation.runOnMainSync { app.controller.reprocess(record) }
            fun shown() = state.value.records.firstOrNull { it.id == record.id }?.finalText
            val deadline = System.currentTimeMillis() + 5000
            while (shown() != "新結果" && System.currentTimeMillis() < deadline) Thread.sleep(50)
            assertEquals("新結果", shown())
            release.countDown()
            Thread.sleep(500)
            assertEquals("新結果", shown())
        } finally {
            release.countDown()
            app.recordStore = realStore
        }
    }

    // 先整理的那筆比較晚完成，不能把另一筆的失敗原因清掉
    @Test
    fun errorsBelongToTheirOwnRecord() {
        app.preferences.setEnhancementConsent(EnhancementProvider.GROQ, true)
        hold = CountDownLatch(1)
        val other = record.copy(id = "other", rawText = "壞掉的")
        val state = app.controller.state
        fun waitFor(done: () -> Boolean) {
            val deadline = System.currentTimeMillis() + 5000
            while (!done() && System.currentTimeMillis() < deadline) Thread.sleep(50)
            assertTrue(done())
        }
        instrumentation.runOnMainSync {
            app.controller.reprocess(record)
            app.controller.reprocess(other)
        }
        waitFor { state.value.reprocessing == setOf(record.id) }
        hold!!.countDown()
        waitFor { state.value.reprocessing.isEmpty() }
        assertEquals(mapOf("other" to "服務錯誤（HTTP 500）"), state.value.reprocessErrors)
    }

    @Test
    fun deletingWhileWaitingDoesNotBringItBack() = onRecordPage {
        app.preferences.setEnhancementConsent(EnhancementProvider.GROQ, true)
        hold = CountDownLatch(1)
        find("整理這段文字").click()
        find("整理中…")
        find("刪除這筆記錄").click()
        find("刪除").click()
        assertTrue(device.wait(Until.gone(By.text("短句")), 5000))
        hold!!.countDown()
        val deadline = System.currentTimeMillis() + 5000
        while (record.id in app.controller.state.value.reprocessing && System.currentTimeMillis() < deadline) Thread.sleep(50)
        assertFalse(record.id in app.controller.state.value.reprocessing)
        assertEquals(1, requests.get())
        assertEquals(null, stored())
        assertFalse(device.hasObject(By.text("新結果")))
    }
}
