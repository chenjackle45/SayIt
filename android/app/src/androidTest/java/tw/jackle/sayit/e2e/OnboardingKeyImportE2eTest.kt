package tw.jackle.sayit.e2e

import android.Manifest
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import tw.jackle.sayit.MainActivity
import tw.jackle.sayit.SayItApplication
import tw.jackle.sayit.core.api.GroqKeyValidator
import tw.jackle.sayit.core.storage.KeyReadResult
import tw.jackle.sayit.core.sync.SyncRunState
import tw.jackle.sayit.core.text.EnhancementProvider
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.DeflaterOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random

/**
 * 端到端：首次設定的金鑰頁「從電腦同步（推薦）」。
 * 相機換成假的掃碼結果、Groq 驗證換成假的 HTTP 狀態；畫面、儲存、跳頁都是真的。
 * 規格：docs/plan-android-full-sync.md §13
 */
@RunWith(AndroidJUnit4::class)
class OnboardingKeyImportE2eTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val app = instrumentation.targetContext.applicationContext as SayItApplication
    private var scenario: ActivityScenario<MainActivity>? = null
    private var originalOnboarding = false
    /** setUp 走完才算準備好：拒跑時 JUnit 仍會呼叫 tearDown，沒準備好就不能刪金鑰、改設定。 */
    private var prepared = false

    @Volatile private var groqStatus = 200
    private var originalTutorialSeen = false

    private val fakeGroqModels = Interceptor { chain ->
        Response.Builder()
            .request(chain.request())
            .protocol(Protocol.HTTP_1_1)
            .code(groqStatus)
            .message("fake")
            .body("{}".toResponseBody("application/json".toMediaType()))
            .build()
    }

    @Before
    fun setUp() {
        // 這組測試會刪掉四家金鑰：裝置上有不是測試假值的金鑰就拒絕執行，免得刪掉開發者自己的金鑰
        // 要在改任何裝置狀態（含授權）之前檢查
        checkOnlyTestKeys(app)
        instrumentation.uiAutomation.grantRuntimePermission(PACKAGE, Manifest.permission.RECORD_AUDIO)
        instrumentation.uiAutomation.grantRuntimePermission(PACKAGE, Manifest.permission.CAMERA)
        originalTutorialSeen = app.preferences.syncTutorialSeen
        app.preferences.syncTutorialSeen = false
        originalOnboarding = app.preferences.onboardingCompleted
        app.preferences.onboardingCompleted = false
        EnhancementProvider.entries.forEach { app.vault.deleteKey(it) }
        app.keyValidator = GroqKeyValidator(OkHttpClient.Builder().addInterceptor(fakeGroqModels).build())
        app.testScanFrames = emptyList()
        prepared = true
    }

    @After
    fun tearDown() {
        scenario?.close()
        if (!prepared) return
        EnhancementProvider.entries.forEach { app.vault.deleteKey(it) }
        app.keyValidator = GroqKeyValidator()
        app.testScanFrames = null
        app.preferences.syncTutorialSeen = originalTutorialSeen
        app.preferences.onboardingCompleted = originalOnboarding
    }

    // 1. Groq 驗證失敗：什麼都不存，顯示原因並允許重掃
    @Test
    fun groqRejectedSavesNothing() {
        groqStatus = 401
        val revision = app.vault.revision
        scanFromKeyStep(FOUR_KEYS)
        assertNotNull(device.wait(Until.findObject(By.textContains("這把 Groq 金鑰無效")), TIMEOUT_MS))
        find("重新掃碼")
        scenario!!.recreate()
        find("重新掃碼")
        assertNothingSaved()
        assertEquals(revision + 1, app.vault.revision)
        assertEquals(0, (app.controller.sync.runState.value as SyncRunState.Done).result.keyCount)
        groqStatus = 200
        find("重新掃碼").click()
        find("繼續首次設定")
        assertSaved(FOUR_KEYS)
        assertEquals(4, (app.controller.sync.runState.value as SyncRunState.Done).result.keyCount)
        assertEquals("已設定", app.controller.state.value.keyStatuses[EnhancementProvider.GROQ])
    }

    // 2. Groq 429：四家都存，按「繼續首次設定」前進
    @Test
    fun groqRateLimitedSavesAllFour() {
        groqStatus = 429
        scanFromKeyStep(FOUR_KEYS)
        assertNotNull(device.wait(Until.findObject(By.textContains("429")), TIMEOUT_MS))
        assertSaved(FOUR_KEYS)
        find("繼續首次設定").click()
        assertNotNull(device.wait(Until.findObject(By.textContains("點中間麥克風說話")), TIMEOUT_MS))
    }

    // 3. Groq 通過：四家都存，按繼續後到試說頁，並列出另外帶入的服務與詞庫提示
    @Test
    fun groqVerifiedSavesAllAndAdvances() {
        groqStatus = 200
        scanFromKeyStep(FOUR_KEYS)
        assertNotNull(device.wait(Until.findObject(By.textContains("已帶入金鑰 4 把")), TIMEOUT_MS))
        find("繼續首次設定").click()
        assertNotNull(device.wait(Until.findObject(By.textContains("點中間麥克風說話")), TIMEOUT_MS))
        assertNotNull(device.findObject(By.textContains("另外帶入：")))
        assertNotNull(device.findObject(By.textContains("匯入桌面版 JSON")))
        assertSaved(FOUR_KEYS)
    }

    // 4. 取消掃碼：回金鑰頁可再掃或手動貼上，不存任何東西
    @Test
    fun canceledScanShowsReason() {
        openKeyStep()
        startScan()
        find("取消").click()
        find("手動輸入金鑰")
        find(SCAN_BUTTON).click()
        find("掃描同步碼")
        assertNothingSaved()
    }

    // 5. 不是 SayIt 的 QR：顯示原因、不存
    @Test
    fun foreignQrRejected() {
        openKeyStep()
        app.testScanFrames = listOf("https://example.com")
        startScan()
        assertNotNull(device.wait(Until.findObject(By.textContains("不是 SayIt 電腦版")), TIMEOUT_MS))
        assertNothingSaved()
    }

    // 6. 掃碼 429 後改手動貼另一把：掃碼的提示清掉，改走手動「驗證並儲存」
    @Test
    fun manualInputAfterScanClearsScanResult() {
        groqStatus = 429
        scanFromKeyStep(FOUR_KEYS)
        assertNotNull(device.wait(Until.findObject(By.textContains("429")), TIMEOUT_MS))
        find("手動貼上金鑰").click()
        scrollToBottom()
        (device.wait(Until.findObject(By.clazz("android.widget.EditText")), TIMEOUT_MS) ?: error("找不到貼上欄")).text = "gsk_manual_e2e_fake"
        assertNotNull(device.wait(Until.findObject(By.text("驗證並儲存")), TIMEOUT_MS))
        assertNotNull(device.wait(Until.gone(By.textContains("429")), TIMEOUT_MS))
    }

    // 7. 掃碼 429 後按「從剪貼簿貼上」另一把：同樣要回到「驗證並儲存」，驗證後存的是新那把
    @Test
    fun clipboardPasteAfterScanRequiresValidation() {
        groqStatus = 429
        scanFromKeyStep(FOUR_KEYS)
        assertNotNull(device.wait(Until.findObject(By.textContains("429")), TIMEOUT_MS))
        instrumentation.runOnMainSync {
            val cm = app.getSystemService(android.content.ClipboardManager::class.java)
            cm.setPrimaryClip(android.content.ClipData.newPlainText("key", "gsk_clipboard_e2e_fake"))
        }
        find("手動貼上金鑰").click()
        scrollToBottom()
        find("從剪貼簿貼上").click()
        groqStatus = 200
        find("驗證並儲存").click()
        assertNotNull(device.wait(Until.findObject(By.textContains("點中間麥克風說話")), TIMEOUT_MS))
        assertEquals(KeyReadResult.Present("gsk_clipboard_e2e_fake"), app.vault.readKey(EnhancementProvider.GROQ))
    }

    private fun scanFromKeyStep(keys: Map<EnhancementProvider, String>) {
        openKeyStep()
        app.testScanFrames = syncFrames(keys)
        startScan()
    }

    private fun startScan() {
        find(SCAN_BUTTON).click()
        find("開始掃碼").click()
    }

    @Test
    fun updateFromSettingsSkipsViewedTutorial() {
        app.preferences.onboardingCompleted = true
        app.preferences.syncTutorialSeen = true
        app.testScanFrames = syncFrames(FOUR_KEYS)
        scenario = ActivityScenario.launch(MainActivity::class.java)
        (device.wait(Until.findObject(By.desc("設定")), TIMEOUT_MS) ?: error("找不到設定")).click()
        val resume = CountDownLatch(1)
        app.keyValidator = GroqKeyValidator(OkHttpClient.Builder().addInterceptor {
            check(resume.await(30, TimeUnit.SECONDS))
            fakeGroqModels.intercept(it)
        }.build())
        try {
            find("從電腦更新").click()
            find("正在寫入")
            app.testScanFrames = emptyList()
            scenario!!.recreate()
            find("正在寫入")
        } finally {
            resume.countDown()
        }
        find("回到設定").click()
        find("從電腦更新").click()
        find("掃描同步碼")
        assertSaved(FOUR_KEYS)
    }

    private fun syncFrames(keys: Map<EnhancementProvider, String>): List<String> {
        fun encode(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        val json = keys.entries.joinToString(",", "{", "}") { "\"${it.key.id}\":\"${it.value}\"" }
        val padding = encode(Random(42).nextBytes(1400))
        val bundle = """{"v":2,"keys":$json,"padding":"$padding"}"""
        val compressed = ByteArrayOutputStream()
        DeflaterOutputStream(compressed).use { it.write(bundle.toByteArray()) }
        val key = Random.nextBytes(32)
        val nonce = Random.nextBytes(12)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD("SAYIT2".toByteArray())
        val bytes = cipher.doFinal(compressed.toByteArray())
        val n = (bytes.size + 699) / 700
        check(n > 1)
        val header = """{"sid":"cafefeed","n":$n,"len":${bytes.size},"k":"${encode(key)}","nonce":"${encode(nonce)}"}"""
        val slices = List(n) { i ->
            val piece = bytes.copyOfRange(i * 700, minOf(bytes.size, (i + 1) * 700))
            "SAYIT2D:cafefeed:$i/$n:${encode(piece)}"
        }
        return listOf(slices.last(), "SAYIT2H:" + encode(header.toByteArray())) + slices
    }

    private fun openKeyStep() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        find("開始設定（約 1 分鐘）").click()
        // 第 1 步：鍵盤已啟用時是「下一步」，沒啟用時是「先略過」
        val step1 = device.wait(Until.findObject(By.text("下一步")), 3_000L) ?: find("先略過")
        step1.click()
        // 第 2 步：麥克風已授權，只有「下一步」
        device.waitForIdle()
        find("下一步").click()
        find(SCAN_BUTTON)
    }

    private fun assertSaved(keys: Map<EnhancementProvider, String>) {
        keys.forEach { (provider, key) -> assertEquals(provider.displayName, KeyReadResult.Present(key), app.vault.readKey(provider)) }
    }

    private fun assertNothingSaved() {
        EnhancementProvider.entries.forEach { assertEquals(it.displayName, KeyReadResult.NotFound, app.vault.readKey(it)) }
    }

    private fun scrollToBottom() {
        device.findObject(By.scrollable(true))?.scroll(androidx.test.uiautomator.Direction.DOWN, 1f)
        device.waitForIdle()
    }

    private fun find(text: String): UiObject2 =
        device.wait(Until.findObject(By.text(text)), TIMEOUT_MS) ?: error("畫面上找不到「$text」")

    companion object {
        /** 所有 E2E 會寫進裝置的假金鑰；只有這些可以被測試刪掉。 */
        private val TEST_KEY_VALUES = setOf(
            "gsk_e2e_fake_key_never_sent",
            "gsk_e2e_fake_never_sent",
            "sk-e2e-fake",
            "sk-ant-e2e-fake",
            "AIza-e2e-fake",
            "gsk_manual_e2e_fake",
            "gsk_clipboard_e2e_fake",
        )

        /** 每家都是「沒有」或「精確等於測試假值」才放行；讀取失敗也拒跑（可能是讀不到的真實金鑰）。 */
        fun checkOnlyTestKeys(app: SayItApplication) {
            EnhancementProvider.entries.forEach {
                val existing = app.vault.readKey(it)
                check(existing is KeyReadResult.NotFound || (existing is KeyReadResult.Present && existing.value in TEST_KEY_VALUES)) {
                    "裝置上有 ${it.displayName} 的金鑰不是測試假值（或讀取失敗），拒絕執行；請改用專用模擬器 sayit-api36"
                }
            }
        }

        private const val PACKAGE = "tw.jackle.sayit"
        private const val TIMEOUT_MS = 10_000L
        private const val SCAN_BUTTON = "從電腦同步（推薦）"
        private val FOUR_KEYS = mapOf(
            EnhancementProvider.GROQ to "gsk_e2e_fake_never_sent",
            EnhancementProvider.OPENAI to "sk-e2e-fake",
            EnhancementProvider.ANTHROPIC to "sk-ant-e2e-fake",
            EnhancementProvider.GEMINI to "AIza-e2e-fake",
        )
    }
}
