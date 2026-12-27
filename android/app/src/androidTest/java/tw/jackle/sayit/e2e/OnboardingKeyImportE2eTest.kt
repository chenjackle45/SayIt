package tw.jackle.sayit.e2e

import android.Manifest
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.core.view.descendants
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import tw.jackle.sayit.ui.AppUiState
import tw.jackle.sayit.ui.HomeScreen
import tw.jackle.sayit.ui.KeyboardSettingsScreen
import tw.jackle.sayit.ui.theme.SayItTheme
import tw.jackle.sayit.MainActivity
import tw.jackle.sayit.SayItApplication
import tw.jackle.sayit.core.api.GroqKeyValidator
import tw.jackle.sayit.core.storage.KeyReadResult
import tw.jackle.sayit.core.sync.SyncBundle
import tw.jackle.sayit.core.sync.SyncRunState
import tw.jackle.sayit.core.sync.DesktopVocabularySnapshot
import tw.jackle.sayit.core.text.EnhancementProvider
import tw.jackle.sayit.core.text.ModelCatalog
import tw.jackle.sayit.ui.syncNetworks
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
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

    private val prefs = app.getSharedPreferences("sayit_preferences", 0)
    private var originalLocale: String? = null
    private val snapshot = app.filesDir.resolve("desktop-vocab.json")

    @Volatile private var groqStatus = 200
    @Volatile private var groqBody = "{}"
    private var originalTutorialSeen = false
    private var originalFloatingIntroSeen = false

    private val fakeGroqModels = Interceptor { chain ->
        Response.Builder()
            .request(chain.request())
            .protocol(Protocol.HTTP_1_1)
            .code(groqStatus)
            .message("fake")
            .body(groqBody.toResponseBody("application/json".toMediaType()))
            .build()
    }

    @Before
    fun setUp() {
        // 這組測試會刪掉四家金鑰：裝置上有不是測試假值的金鑰就拒絕執行，免得刪掉開發者自己的金鑰
        // 要在改任何裝置狀態（含授權）之前檢查
        checkOnlyTestKeys(app)
        check(!snapshot.exists() && app.syncFiles.pendingServices.value == emptySet<EnhancementProvider>()) {
            "已有電腦詞庫或未完成的同步，請改用乾淨的測試模擬器"
        }
        originalLocale = prefs.getString("ui_locale", null)
        instrumentation.uiAutomation.grantRuntimePermission(PACKAGE, Manifest.permission.RECORD_AUDIO)
        instrumentation.uiAutomation.grantRuntimePermission(PACKAGE, Manifest.permission.CAMERA)
        originalTutorialSeen = app.preferences.syncTutorialSeen
        app.preferences.syncTutorialSeen = false
        originalOnboarding = app.preferences.onboardingCompleted
        app.preferences.onboardingCompleted = false
        originalFloatingIntroSeen = app.preferences.floatingIntroSeen
        app.preferences.floatingIntroSeen = false
        EnhancementProvider.entries.forEach { app.vault.deleteKey(it) }
        app.keyValidator = GroqKeyValidator(OkHttpClient.Builder().addInterceptor(fakeGroqModels).build())
        app.testScanFrames = emptyList()
        prepared = true
    }

    @After
    fun tearDown() {
        scenario?.close()
        if (!prepared) return
        app.controller.clearMessage() // 沒關的確認訊息會蓋住下一條測試的畫面
        EnhancementProvider.entries.forEach { app.vault.deleteKey(it) }
        app.keyValidator = GroqKeyValidator()
        app.testScanFrames = null
        app.controller.saveSyncKey = app.vault::saveKey
        app.syncFiles.writeMarker(emptySet())
        snapshot.delete()
        app.filesDir.resolve("desktop-vocab.json.tmp").delete()
        prefs.edit().putString("ui_locale", originalLocale).apply()
        app.preferences.syncTutorialSeen = originalTutorialSeen
        app.preferences.onboardingCompleted = originalOnboarding
        app.preferences.floatingIntroSeen = originalFloatingIntroSeen
    }

    // 浮動麥克風推薦：引導最後一頁跳過後，首頁也不再推薦
    @Test
    fun onboardingSuggestsFloatingOnceThenSkips() {
        assumeFloatingSuggestable()
        openFloatingSuggestion()
        find("先跳過").click()
        find("詞庫")
        assertTrue(app.preferences.floatingIntroSeen)
        assertFalse(device.hasObject(By.text(FLOATING_CARD)))
    }

    // 試說後按完成也會到推薦頁；畫面重建後仍在推薦頁；選設定才完成引導並打開說明頁，返回是首頁。全程不改無障礙同意
    @Test
    fun onboardingSuggestionOpensFloatingPage() {
        assumeFloatingSuggestable()
        val consent = app.preferences.floatingMicConsent
        openKeyStep()
        find("手動輸入金鑰").click()
        find("稍後再設").click()
        find("試著說一句話") // 上一頁也有輸入框，等到這一頁才找，不然會抓到即將消失的那個
        assertTrue(device.wait(Until.hasObject(By.clazz("android.widget.EditText")), TIMEOUT_MS))
        device.waitForIdle()
        device.findObject(By.clazz("android.widget.EditText")).text = "試說"
        find("完成").click()
        find("先跳過")
        scenario!!.recreate()
        find("先跳過")
        assertFalse(app.preferences.onboardingCompleted)
        find("設定浮動麥克風").click()
        find("等一下在系統設定這樣按")
        assertTrue(app.preferences.onboardingCompleted)
        assertTrue(app.preferences.floatingIntroSeen)
        device.pressBack()
        find("詞庫")
        assertFalse(device.hasObject(By.text(FLOATING_CARD)))
        assertEquals(consent, app.preferences.floatingMicConsent)
    }

    // 看過推薦或已經開著浮動麥克風：引導直接完成，首頁沒有卡片
    @Test
    fun noSuggestionWhenSeenOrAlreadyOn() {
        assumeFloatingSuggestable()
        app.preferences.floatingIntroSeen = true
        openKeyStep()
        find("手動輸入金鑰").click()
        find("稍後再設").click()
        find("略過，直接進入主畫面").click()
        find("詞庫")
        assertTrue(app.preferences.onboardingCompleted)
        assertFalse(device.hasObject(By.text(FLOATING_CARD)))
        scenario!!.close()

        val service = "${app.packageName}/tw.jackle.sayit.floating.FloatingMicService"
        val originalServices = device.executeShellCommand("settings get secure enabled_accessibility_services").trim()
        val originalConsent = app.preferences.floatingMicConsent
        try {
            app.preferences.floatingIntroSeen = false
            app.preferences.floatingMicConsent = true
            device.executeShellCommand("settings put secure enabled_accessibility_services $service")
            app.controller.refresh()
            assertTrue(app.controller.state.value.floatingEnabled)
            scenario = ActivityScenario.launch(MainActivity::class.java)
            find("詞庫")
            device.waitForIdle()
            assertFalse(device.hasObject(By.text(FLOATING_CARD)))
        } finally {
            scenario?.close()
            app.preferences.floatingMicConsent = originalConsent
            if (originalServices == "null" || originalServices.isEmpty()) device.executeShellCommand("settings delete secure enabled_accessibility_services")
            else device.executeShellCommand("settings put secure enabled_accessibility_services $originalServices")
        }
    }

    // 舊使用者更新後：首頁卡片按關閉就不再出現；點卡片會打開說明頁，之後也不再出現
    @Test
    fun homeCardSuggestsFloatingUntilOpenedOrDismissed() {
        assumeFloatingSuggestable()
        app.preferences.onboardingCompleted = true
        scenario = ActivityScenario.launch(MainActivity::class.java)
        find(FLOATING_CARD)
        device.findObject(By.desc("不再顯示")).click()
        assertTrue(device.wait(Until.gone(By.text(FLOATING_CARD)), TIMEOUT_MS))
        assertTrue(app.preferences.floatingIntroSeen)
        find("詞庫")
        assertFalse(device.hasObject(By.text("等一下在系統設定這樣按")))
        scenario!!.close()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        find("詞庫")
        device.waitForIdle()
        assertFalse(device.hasObject(By.text(FLOATING_CARD)))
        scenario!!.close()

        app.preferences.floatingIntroSeen = false
        val consent = app.preferences.floatingMicConsent
        scenario = ActivityScenario.launch(MainActivity::class.java)
        find(FLOATING_CARD).click()
        find("等一下在系統設定這樣按")
        assertTrue(app.preferences.floatingIntroSeen)
        assertEquals(consent, app.preferences.floatingMicConsent)
        device.pressBack()
        find("詞庫")
        assertFalse(device.hasObject(By.text(FLOATING_CARD)))
    }

    // 1. Groq 驗證失敗：什麼都不存，顯示原因並允許重掃
    @Test
    fun groqRejectedSavesNothing() {
        groqStatus = 401
        val revision = app.vault.revision
        scanFromKeyStep(FOUR_KEYS)
        assertNotNull(device.wait(Until.findObject(By.textContains("這把 Groq 金鑰無效")), TIMEOUT_MS))
        find("Groq 金鑰驗證失敗")
        find("手動貼上金鑰")
        find("重新掃碼")
        scenario!!.recreate()
        find("重新掃碼")
        assertNothingSaved()
        assertEquals(originalLocale, prefs.getString("ui_locale", null))
        assertTrue(!snapshot.exists())
        assertEquals(revision + 1, app.vault.revision)
        assertEquals(0, (app.controller.sync.runState.value as SyncRunState.Done).result.keyCount)
        groqStatus = 200
        find("重新掃碼").click()
        find("繼續首次設定").click()
        find("試著說一句話")
        assertSaved(FOUR_KEYS)
        assertEquals(4, (app.controller.sync.runState.value as SyncRunState.Done).result.keyCount)
        assertEquals("已設定", app.controller.state.value.keyStatuses[EnhancementProvider.GROQ])
    }

    // 1b. Groq 403：是連線被拒絕，不能叫人去檢查金鑰；一樣什麼都不存、可以重掃
    @Test
    fun groqForbiddenBlamesConnectionAndSavesNothing() {
        groqStatus = 403
        groqBody = LONG_403
        scanFromKeyStep(FOUR_KEYS)
        val shown = device.wait(Until.findObject(By.textContains("請關掉 VPN 或換一個網路再試")), TIMEOUT_MS)?.text ?: error("沒有顯示 403 的說明")
        assertTrue(shown, shown.contains("Groq 的說明：Access denied.") && shown.endsWith("這次沒有儲存任何資料。換好網路後，再重新掃碼。"))
        find("同步沒有完成")
        assertFalse(device.hasObject(By.textContains("金鑰無效")) || device.hasObject(By.text("Groq 金鑰驗證失敗")))
        assertNothingSaved()
        assertEquals(originalLocale, prefs.getString("ui_locale", null))
        assertTrue(!snapshot.exists())
        groqStatus = 200
        find("重新掃碼").click()
        find("繼續首次設定").click()
        assertSaved(FOUR_KEYS)
    }

    // 2. Groq 429：四家都存，按「繼續首次設定」前進
    @Test
    fun groqRateLimitedSavesAllFour() {
        groqStatus = 429
        scanFromKeyStep(FOUR_KEYS)
        assertNotNull(device.wait(Until.findObject(By.textContains("已儲存但未驗證")), TIMEOUT_MS))
        assertSaved(FOUR_KEYS)
        find("繼續首次設定").click()
        assertNotNull(device.wait(Until.findObject(By.textContains("點中間麥克風說話")), TIMEOUT_MS))
    }

    // 3. Groq 通過：四家都存，按繼續後到試說頁，並列出另外帶入的服務
    @Test
    fun groqVerifiedSavesAllAndAdvances() {
        groqStatus = 200
        scanFromKeyStep(FOUR_KEYS)
        assertNotNull(device.wait(Until.findObject(By.textContains(FULL_RESULT)), TIMEOUT_MS))
        find("繼續首次設定").click()
        assertNotNull(device.wait(Until.findObject(By.textContains("點中間麥克風說話")), TIMEOUT_MS))
        assertNotNull(device.findObject(By.textContains("另外帶入：")))
        assertEquals("ja", app.preferences.uiLocale)
        assertEquals("語音", DesktopVocabularySnapshot(app.filesDir).read().single().t)
        scenario!!.recreate()
        find("試著說一句話")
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

    @Test
    fun recreateWithPartialScanNeedsOnlyRemainingFrames() {
        openKeyStep()
        val frames = syncFrames(FOUR_KEYS)
        val previousLogs = syncLogs().size
        // 第一批只有尾片與頭碼，重建後不再餵這兩張。
        app.testScanFrames = frames.take(2)
        startScan()
        find("已收到 1／${frames.size - 2}")
        app.testScanFrames = emptyList()
        scenario!!.recreate()
        find("已收到 1／${frames.size - 2}")
        app.testScanFrames = frames.drop(2).dropLast(1)
        scenario!!.recreate()
        find("繼續首次設定")
        assertSaved(FOUR_KEYS)
        val line = syncLogs().drop(previousLogs).single()
        assertTrue(line.matches(Regex("已透過掃碼取得 elapsedMs=[1-9][0-9]*")))
    }

    private fun syncLogs() = device.executeShellCommand(
        "logcat -d --pid=${android.os.Process.myPid()} -v raw -s SayItSync:I"
    ).lineSequence().filterNot { it.isBlank() || it.startsWith("---------") }.toList()

    @Test
    fun keyboardStartsFreshScanEvenWhenCameraWasOpen() {
        openKeyStep()
        val frames = syncFrames(FOUR_KEYS)
        app.testScanFrames = frames.take(2)
        startScan()
        find("已收到 1／${frames.size - 2}")
        requestKeyboardRescan(frames.drop(2).dropLast(1))
        find("已收到 ${frames.size - 3}／${frames.size - 2}")
        assertNothingSaved()
        app.testScanFrames = frames.take(2)
        scenario!!.recreate()
        find("繼續首次設定")
        assertSaved(FOUR_KEYS)
    }

    @Test
    fun keyboardCanReopenGroqSettingsDuringSetup() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        find("開始設定（約 1 分鐘）")
        repeat(2) {
            scenario!!.onActivity { activity ->
                activity.startActivity(Intent(activity, MainActivity::class.java).apply {
                    action = MainActivity.ACTION_GROQ_SETTINGS
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                })
            }
            find("轉錄與整理")
            find("未設定")
            find("驗證並儲存 Groq 金鑰")
            find("切換服務商").click()
            find("OpenAI · 未設定").click()
            find("儲存 OpenAI 金鑰")
            device.pressBack()
            find("開始設定（約 1 分鐘）")
        }
    }

    @Test
    fun manualModeSurvivesRecreationAndKeyboardClearsValidation() {
        openKeyStep()
        val introTop = find("步驟 3／3").visibleBounds.top
        find("手動輸入金鑰").click()
        find("貼上 Groq 金鑰")
        assertEquals(introTop, find("步驟 3／3").visibleBounds.top)
        find("返回從電腦同步")
        device.waitForIdle()
        scenario!!.onActivity { activity ->
            val root = activity.findViewById<ViewGroup>(android.R.id.content).descendants
                .filterIsInstance<RootForTest>().first()
            val nodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
            val scroll = nodes.single { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) }
            val bottom = scroll.boundsInRoot.bottom
            val labels = nodes.filter { it.config.contains(SemanticsProperties.Text) }
            assertTrue(labels.isNotEmpty())
            for (label in labels) {
                // boundsInRoot 已裁切，改用原始座標和高度，底部固定操作也在界線以下。
                val top = label.positionInRoot.y
                assertTrue("首屏文字遭截斷：${label.config[SemanticsProperties.Text]}",
                    top >= bottom || top + label.size.height <= bottom)
            }
        }
        scenario!!.recreate()
        find("貼上 Groq 金鑰")
        val keyField = By.clazz("android.widget.EditText")
        val field = device.findObject(keyField)
        val invalidKey = "gsk_全形"
        field.text = invalidKey
        // 密碼欄只讀得到遮罩，等完整字數出現再按，避免點到尚未更新的按鈕。
        assertTrue("金鑰欄未收到完整輸入", field.wait(Until.textMatches(".{${invalidKey.length}}"), TIMEOUT_MS))
        find("驗證並儲存").click()
        device.waitForIdle()
        find("金鑰格式不對，請重新複製")
        assertNothingSaved()
        app.preferences.syncTutorialSeen = true
        requestKeyboardRescan()
        find("取消").click()
        find("貼上 Groq 金鑰")
        find("從剪貼簿貼上")
        assertTrue(!device.hasObject(By.text("金鑰格式不對，請重新複製")))
        assertTrue(device.findObject(keyField).text.isNullOrEmpty())
        find("驗證並儲存").click()
        device.waitForIdle()
        find("驗證並儲存")
        find("從剪貼簿貼上")
        assertTrue(!device.hasObject(By.text("請先貼上 Groq 金鑰")))
        scrollToBottom()
        find("到 Groq 申請")
        find("看圖文教學")
        scenario!!.onActivity { activity ->
            val root = activity.findViewById<ViewGroup>(android.R.id.content).descendants
                .filterIsInstance<RootForTest>().first()
            val label = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false).single {
                it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == "到 Groq 申請"
            }
            val results = mutableListOf<TextLayoutResult>()
            assertTrue(label.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results))
            assertEquals(1, results.single().lineCount)
            // hasVisualOverflow 在這版 Compose 的語意版面會誤報寬度溢出，改看高度與行數
            assertFalse("申請連結被擠扁", results.single().didOverflowHeight)
        }
        assertNothingSaved()
    }

    @Test
    fun rejectsMalformedProviderKeyAtStorageBoundary() {
        app.controller.saveApiKey(EnhancementProvider.OPENAI, "test中")
        assertEquals("金鑰格式不對，請重新複製", app.controller.state.value.message)
        app.controller.clearMessage()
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
        assertNotNull(device.wait(Until.findObject(By.textContains("已儲存但未驗證")), TIMEOUT_MS))
        find("手動貼上金鑰").click()
        find("Groq 金鑰")
        find("已儲存 Groq 金鑰")
        assertFalse(device.hasObject(By.clazz("android.widget.EditText")))
        scenario!!.onActivity { activity ->
            val root = activity.findViewById<ViewGroup>(android.R.id.content).descendants.filterIsInstance<RootForTest>().first()
            val action = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true).single {
                it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == "更換金鑰"
            }
            val density = app.resources.displayMetrics.density
            assertTrue(action.size.height >= 48 * density && action.size.width >= 240 * density)
        }
        find("更換金鑰").click()
        find("貼上 Groq 金鑰")
        (device.wait(Until.findObject(By.clazz("android.widget.EditText")), TIMEOUT_MS) ?: error("找不到貼上欄")).text = "gsk_manual_e2e_fake"
        assertNotNull(device.wait(Until.findObject(By.text("驗證並儲存")), TIMEOUT_MS))
        assertNotNull(device.wait(Until.gone(By.textContains("429")), TIMEOUT_MS))
    }

    // 7. 掃碼 429 後按「從剪貼簿貼上」另一把：同樣要回到「驗證並儲存」，驗證後存的是新那把
    @Test
    fun clipboardPasteAfterScanRequiresValidation() {
        groqStatus = 429
        // 先放剪貼簿：Android 13+ 寫入剪貼簿會在底部跳出系統預覽小窗，會蓋住結果頁最底下的按鈕。
        instrumentation.runOnMainSync {
            val cm = app.getSystemService(android.content.ClipboardManager::class.java)
            cm.setPrimaryClip(android.content.ClipData.newPlainText("key", "gsk_clipboard_e2e_fake"))
        }
        scanFromKeyStep(FOUR_KEYS)
        assertNotNull(device.wait(Until.findObject(By.textContains("已儲存但未驗證")), TIMEOUT_MS))
        device.wait(Until.gone(By.pkg("com.android.systemui").res(java.util.regex.Pattern.compile(".*clipboard.*"))), TIMEOUT_MS)
        find("手動貼上金鑰").click()
        find("Groq 金鑰")
        find("已儲存 Groq 金鑰")
        assertFalse(device.hasObject(By.clazz("android.widget.EditText")))
        find("更換金鑰").click()
        find("貼上 Groq 金鑰")
        find("從剪貼簿貼上").click()
        groqStatus = 200
        find("驗證並儲存").click()
        assertNotNull(device.wait(Until.findObject(By.textContains("點中間麥克風說話")), TIMEOUT_MS))
        assertEquals(KeyReadResult.Present("gsk_clipboard_e2e_fake"), app.vault.readKey(EnhancementProvider.GROQ))
    }

    @Test
    fun secondKeyFailureRescansAndReturnsToTrial() {
        app.controller.saveSyncKey = { provider, key ->
            check(provider != EnhancementProvider.OPENAI)
            app.vault.saveKey(provider, key)
        }
        scanFromKeyStep(FOUR_KEYS)
        val failure = "同步沒有完成：金鑰結果不確定；設定沒執行；詞庫沒執行。請重新掃碼同步一次。"
        assertNotNull(device.wait(Until.findObject(By.textContains(failure)), TIMEOUT_MS))
        assertEquals(FOUR_KEYS.keys, app.syncFiles.pendingServices.value)
        assertEquals(KeyReadResult.Present(FOUR_KEYS.getValue(EnhancementProvider.GROQ)), app.vault.readKey(EnhancementProvider.GROQ))
        assertEquals(KeyReadResult.NotFound, app.vault.readKey(EnhancementProvider.OPENAI))
        assertTrue(!snapshot.exists())
        app.controller.saveSyncKey = app.vault::saveKey
        find("重新掃碼").click()
        find("同步完成")
        find("已透過掃碼取得\n$FULL_RESULT")
        find("繼續首次設定").click()
        find("試著說一句話")
        assertTrue(device.wait(Until.gone(By.textContains(REMINDER)), TIMEOUT_MS))
        assertEquals(emptySet<EnhancementProvider>(), app.syncFiles.pendingServices.value)
        assertSaved(FOUR_KEYS)
    }

    @Test
    fun incompleteOnboardingShowsReminderAndLegacyKeepsIt() {
        app.syncFiles.writeMarker(setOf(EnhancementProvider.OPENAI))
        scenario = ActivityScenario.launch(MainActivity::class.java)
        find("$REMINDER\nOpenAI")
        scenario!!.recreate()
        find("$REMINDER\nOpenAI")
        val json = """{"groq":"gsk_e2e_fake_never_sent"}"""
        app.testScanFrames = listOf("SAYITKEYS1:" + Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray()))
        find("重新掃碼").click()
        find("開始掃碼").click()
        assertNotNull(device.wait(Until.findObject(By.textContains("舊版碼只帶入金鑰")), TIMEOUT_MS))
        find("繼續首次設定").click()
        find("$REMINDER\nOpenAI")
        find("保留手機上的金鑰").click()
        find("OpenAI").click()
        assertTrue(device.wait(Until.gone(By.textContains(REMINDER)), TIMEOUT_MS))
        assertTrue(!app.filesDir.resolve("sync-incomplete").exists())
    }

    @Test
    fun thresholdInputAndStepsPreserveLargeValues() {
        val fields = listOf("short_text_enabled", "short_text_threshold", "short_text_clamped", "enhancement_enabled")
        val original = prefs.all.filterKeys { it in fields }
        try {
            app.preferences.onboardingCompleted = true
            app.preferences.enhancementEnabled = true
            val bundle = SyncBundle.parse("""{"v":2,"keys":{"groq":"test"},
                "settings":{"shortText":{"enabled":true,"chars":2147483648}}}""")
            app.preferences.saveSyncedSettings(requireNotNull(bundle.settings))
            scenario = ActivityScenario.launch(MainActivity::class.java)
            (device.wait(Until.findObject(By.desc("設定")), TIMEOUT_MS) ?: error("找不到設定")).click()
            find("短文字門檻同步值超過上限，已調整為 2147483647 字")
            find("需要設定金鑰")
            assertNotNull(device.wait(Until.findObject(By.textContains("整理尚不可用")), TIMEOUT_MS))
            find("轉錄與整理").click()
            find("API 金鑰（AndroidKeyStore 加密儲存）")
            // 設定頁很長，固定捲三次到不了最下面的門檻區；往上滑直到標題出現（最多 20 次）。
            val title = "短文字門檻：未滿 2147483647 字不送 AI 整理"
            repeat(20) {
                if (device.findObject(By.text(title)) == null) {
                    device.swipe(device.displayWidth / 2, device.displayHeight * 3 / 4, device.displayWidth / 2, device.displayHeight / 4, 20)
                    device.waitForIdle()
                }
            }
            find("短文字門檻：未滿 2147483647 字不送 AI 整理")
            assertEquals(Int.MAX_VALUE, app.preferences.effectiveThreshold)
            scrollToBottom()
            val input = device.findObject(By.clazz("android.widget.EditText").text(Int.MAX_VALUE.toString()))
            device.findObject(By.desc("增加字數")).click()
            assertEquals(Int.MAX_VALUE.toString(), input.text)
            device.findObject(By.desc("減少字數")).click()
            assertTrue(input.wait(Until.textEquals((Int.MAX_VALUE - 1).toString()), TIMEOUT_MS))
            find("儲存門檻").click()
            find("短文字門檻：未滿 2147483646 字不送 AI 整理")
            assertEquals(Int.MAX_VALUE - 1, app.preferences.effectiveThreshold)
            input.text = "0"
            assertTrue(input.wait(Until.textEquals("0"), TIMEOUT_MS))
            scrollToBottom()
            find("請輸入 1 到 2147483647 的整數")
            find("儲存門檻").click()
            device.waitForIdle()
            assertEquals(Int.MAX_VALUE - 1, app.preferences.effectiveThreshold)
            device.findObject(By.desc("增加字數")).click()
            assertEquals("0", input.text)
            device.findObject(By.desc("減少字數")).click()
            assertEquals("0", input.text)
            input.text = "1"
            assertTrue(input.wait(Until.textEquals("1"), TIMEOUT_MS))
            device.findObject(By.desc("減少字數")).click()
            assertEquals("1", input.text)
            input.text = "179"
            assertTrue(input.wait(Until.textEquals("179"), TIMEOUT_MS))
            device.findObject(By.desc("增加字數")).click()
            assertTrue(input.wait(Until.textEquals("180"), TIMEOUT_MS))
            find("儲存門檻").click()
            find("短文字門檻：未滿 180 字不送 AI 整理")
            assertEquals(180, app.preferences.effectiveThreshold)
            assertTrue(!app.preferences.shortTextClamped)
            // Compose 的 Switch 以可勾選狀態呈現，門檻是這頁最後一個開關。
            val thresholdSwitch = device.findObjects(By.checkable(true)).last()
            thresholdSwitch.click()
            find("短文字門檻：全部送 AI 整理")
            assertEquals(0, app.preferences.effectiveThreshold)
            thresholdSwitch.click()
            find("短文字門檻：未滿 180 字不送 AI 整理")
        } finally {
            val edit = prefs.edit()
            fields.forEach { field ->
                when (val value = original[field]) {
                    is Boolean -> edit.putBoolean(field, value)
                    is Int -> edit.putInt(field, value)
                    null -> edit.remove(field)
                }
            }
            edit.apply()
        }
    }

    @Test
    fun rejectedKeyStaysOpenUntilReplacementSucceeds() = keepEnhancementPrefs {
        // 整理用 OpenAI 時，Groq 被拒仍要先顯示 Groq；換好 Groq 後整理服務不變
        app.preferences.enhancementProvider = EnhancementProvider.OPENAI
        app.vault.saveKey(EnhancementProvider.GROQ, FOUR_KEYS.getValue(EnhancementProvider.GROQ))
        scenario = ActivityScenario.launch(Intent(app, MainActivity::class.java).apply {
            action = MainActivity.ACTION_GROQ_SETTINGS
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
        val warning = "目前金鑰驗證失敗，請更換"
        find(warning)
        val input = By.clazz("android.widget.EditText")
        val replacement = "gsk_manual_e2e_fake"
        val field = device.findObject(input)
        field.text = replacement
        assertTrue(field.wait(Until.textMatches(".{${replacement.length}}"), TIMEOUT_MS))
        groqStatus = 401
        find("驗證並儲存 Groq 金鑰").click()
        find("這把 Groq 金鑰無效（HTTP 401），請確認是否複製完整")
        find("好").click()
        find(warning)
        groqStatus = 403
        groqBody = LONG_403
        find("驗證並儲存 Groq 金鑰").click()
        val shown = device.wait(Until.findObject(By.textContains("請關掉 VPN 或換一個網路再試")), TIMEOUT_MS)?.text ?: error("沒有顯示 403 的說明")
        assertTrue(shown, shown.contains("Groq 的說明：Access denied."))
        find("好").click()
        find(warning)
        assertSaved(mapOf(EnhancementProvider.GROQ to FOUR_KEYS.getValue(EnhancementProvider.GROQ)))
        val release = CountDownLatch(1)
        app.keyValidator = GroqKeyValidator(OkHttpClient.Builder().addInterceptor {
            release.await(15, TimeUnit.SECONDS)
            it.proceed(it.request())
        }.addInterceptor(fakeGroqModels).build())
        groqStatus = 200
        try {
            find("驗證並儲存 Groq 金鑰").click()
            find("驗證中…")
            assertFalse(device.hasObject(By.clazz("android.widget.EditText").enabled(true)))
            assertFalse(device.hasObject(By.text("刪除 Groq 金鑰")))
            find("切換服務商").click()
            assertFalse(device.hasObject(By.text("OpenAI · 未設定")))
        } finally {
            release.countDown()
        }
        find("Groq 金鑰驗證通過並已儲存")
        find("好").click()
        find("更換金鑰")
        assertFalse(device.hasObject(By.text(warning)))
        assertSaved(mapOf(EnhancementProvider.GROQ to replacement))
        assertEquals(EnhancementProvider.OPENAI, app.preferences.enhancementProvider)
    }

    @Test
    fun savedKeyStaysCollapsedUntilReplacement() = keepEnhancementPrefs {
        app.preferences.enhancementProvider = EnhancementProvider.GROQ
        app.preferences.onboardingCompleted = true
        app.vault.saveKey(EnhancementProvider.GROQ, FOUR_KEYS.getValue(EnhancementProvider.GROQ))
        scenario = ActivityScenario.launch(MainActivity::class.java)
        device.wait(Until.findObject(By.desc("設定")), TIMEOUT_MS)!!.click()
        find("轉錄與整理").click()
        find("已設定")
        val replace = find("更換金鑰").visibleBounds
        val delete = find("刪除 Groq 金鑰")
        assertTrue(delete.visibleBounds.centerY() - replace.centerY() <= 60 * app.resources.displayMetrics.density)
        delete.click()
        find("刪除 Groq 金鑰？")
        find("取消").click()
        assertSaved(mapOf(EnhancementProvider.GROQ to FOUR_KEYS.getValue(EnhancementProvider.GROQ)))
        assertFalse(device.hasObject(By.text("貼上 Groq 金鑰")))
        find("更換金鑰").click()
        find("驗證並儲存 Groq 金鑰")
        device.findObject(By.clazz("android.widget.EditText")).text = "gsk_manual_e2e_fake"
        find("切換服務商").click()
        find("OpenAI · 未設定").click()
        find("儲存 OpenAI 金鑰")
        assertTrue(device.findObject(By.clazz("android.widget.EditText")).text.isNullOrEmpty())
        find("切換服務商").click()
        find("Groq · 已設定").click()
        find("更換金鑰")
    }

    @Test
    fun savingKeyFromServicePickerUsesItAndKeyCardShowsItAgain() {
        keepEnhancementPrefs {
            app.preferences.onboardingCompleted = true
            app.preferences.enhancementEnabled = true
            app.preferences.enhancementProvider = EnhancementProvider.GROQ
            app.vault.saveKey(EnhancementProvider.GROQ, FOUR_KEYS.getValue(EnhancementProvider.GROQ))
            scenario = ActivityScenario.launch(MainActivity::class.java)
            device.wait(Until.findObject(By.desc("設定")), TIMEOUT_MS)!!.click()
            find("轉錄與整理").click()
            find("刪除 Groq 金鑰")
            device.findObject(By.scrollable(true))
                .scrollUntil(androidx.test.uiautomator.Direction.DOWN, Until.findObject(By.text("整理服務商")))
            find("整理服務商")
            find("OpenAI").click()
            find("儲存 OpenAI 金鑰")
            device.findObject(By.clazz("android.widget.EditText")).text = FOUR_KEYS.getValue(EnhancementProvider.OPENAI)
            find("儲存 OpenAI 金鑰").click()
            assertTrue(device.wait(Until.gone(By.text("儲存 OpenAI 金鑰")), TIMEOUT_MS))
            assertEquals(EnhancementProvider.OPENAI, app.preferences.enhancementProvider)
            repeat(3) { if (!device.wait(Until.hasObject(By.text("從電腦更新")), 1500)) device.pressBack() }
            find("轉錄與整理").click()
            find("刪除 OpenAI 金鑰")
            assertEquals(EnhancementProvider.OPENAI, app.preferences.enhancementProvider)
        }
    }

    @Test
    fun savingKeyFromKeyCardUsesItAndFailedSaveKeepsCurrentService() {
        keepEnhancementPrefs {
            app.preferences.onboardingCompleted = true
            app.preferences.enhancementEnabled = true
            app.preferences.enhancementProvider = EnhancementProvider.GROQ
            app.vault.saveKey(EnhancementProvider.GROQ, FOUR_KEYS.getValue(EnhancementProvider.GROQ))
            scenario = ActivityScenario.launch(MainActivity::class.java)
            device.wait(Until.findObject(By.desc("設定")), TIMEOUT_MS)!!.click()
            find("轉錄與整理").click()
            find("切換服務商").click()
            find("OpenAI · 未設定").click()
            find("儲存 OpenAI 金鑰")
            device.findObject(By.clazz("android.widget.EditText")).text = "test中"
            find("儲存 OpenAI 金鑰").click()
            find("好").click()
            assertEquals(EnhancementProvider.GROQ, app.preferences.enhancementProvider)
            assertTrue(find("儲存 OpenAI 金鑰").isEnabled)
            device.findObject(By.clazz("android.widget.EditText")).text = FOUR_KEYS.getValue(EnhancementProvider.OPENAI)
            find("儲存 OpenAI 金鑰").click()
            assertTrue(device.wait(Until.gone(By.text("儲存 OpenAI 金鑰")), TIMEOUT_MS))
            assertEquals(EnhancementProvider.OPENAI, app.preferences.enhancementProvider)
            repeat(3) { if (!device.wait(Until.hasObject(By.text("從電腦更新")), 1500)) device.pressBack() }
            find("轉錄與整理").click()
            find("刪除 OpenAI 金鑰")
        }
    }

    @Test
    fun keyCardShowsGroqFirstAndSameServiceKeyKeepsFollowingComputer() {
        keepEnhancementPrefs {
            app.preferences.onboardingCompleted = true
            app.preferences.enhancementEnabled = true
            prefs.edit().remove("local_enhancement_provider").remove("local_enhancement_model")
                .putString("enhancement_provider", EnhancementProvider.OPENAI.id)
                .putString("enhancement_model", ModelCatalog.defaultModelFor(EnhancementProvider.OPENAI).id).commit()
            scenario = ActivityScenario.launch(MainActivity::class.java)
            device.wait(Until.findObject(By.desc("設定")), TIMEOUT_MS)!!.click()
            find("轉錄與整理").click()
            find("驗證並儲存 Groq 金鑰")
            find("切換服務商").click()
            find("OpenAI · 未設定").click()
            find("儲存 OpenAI 金鑰")
            device.findObject(By.clazz("android.widget.EditText")).text = FOUR_KEYS.getValue(EnhancementProvider.OPENAI)
            find("儲存 OpenAI 金鑰").click()
            assertTrue(device.wait(Until.gone(By.text("儲存 OpenAI 金鑰")), TIMEOUT_MS))
            assertEquals(EnhancementProvider.OPENAI, app.preferences.enhancementProvider)
            assertFalse(prefs.contains("local_enhancement_provider"))
        }
    }

    @Test
    fun openingKeyboardSettingsNormallyKeepsPermissionRowsVisible() {
        app.preferences.onboardingCompleted = true
        scenario = ActivityScenario.launch(MainActivity::class.java)
        device.wait(Until.findObject(By.desc("設定")), TIMEOUT_MS)!!.click()
        find("鍵盤").click()
        find("系統鍵盤啟用狀態")
        device.waitForIdle()
        find("系統鍵盤啟用狀態")
        assertFalse(device.hasObject(By.clazz("android.widget.EditText").focused(true)))
    }

    @Test
    fun emptyHomeFocusesOnFirstDictationAndAddingWords() {
        // 直接給空畫面，不清除裝置既有的記錄或詞條。
        val trial = mutableStateOf(false)
        scenario = ActivityScenario.launch(MainActivity::class.java)
        scenario!!.onActivity { activity ->
            activity.setContent {
                val empty = AppUiState(keyboardEnabled = true, hasMicPermission = true, enhancementEnabled = false,
                    keyStatuses = mapOf(EnhancementProvider.GROQ to "已設定"))
                SayItTheme(empty.appearance) {
                    if (trial.value) {
                        KeyboardSettingsScreen(true, empty, app.controller, onOpenFloating = {}) { trial.value = false }
                    } else {
                        HomeScreen(empty, app.controller, {}, {}, { trial.value = it }, {}, {}, {})
                    }
                }
            }
        }
        find("說出第一句話")
        assertFalse(device.hasObject(By.desc("累計統計")))
        find("前往鍵盤測試區").click()
        val focused = By.clazz("android.widget.EditText").focused(true)
        assertTrue(device.wait(Until.hasObject(focused), TIMEOUT_MS))
        device.waitForIdle()
        assertTrue(device.findObject(focused).visibleBounds.height() >= 44 * app.resources.displayMetrics.density)
        scenario!!.onActivity { trial.value = false }
        find("詞庫").click()
        val importBounds = find("匯入桌面版 JSON").visibleBounds
        val add = By.desc("新增詞條")
        assertTrue(device.hasObject(add))
        val gap = importBounds.top - device.findObject(add).visibleBounds.bottom
        assertTrue("匯入與新增距離 $gap px，上限 ${32 * app.resources.displayMetrics.density}（含 48dp 觸控區上緣留白）", gap <= 32 * app.resources.displayMetrics.density)
        // UiAutomator 的 isEnabled 在這版 Compose 不可靠，改看行為：空白時按新增，詞庫仍是空的
        device.findObject(add).click()
        device.waitForIdle()
        find("先加入一個常用詞")
        val field = device.findObject(By.clazz("android.widget.EditText"))
        field.text = "   "
        device.waitForIdle()
        device.findObject(add).click()
        device.waitForIdle()
        find("先加入一個常用詞")
        assertEquals("   ", field.text)
        // 只在沒有詞庫檔的測試裝置建立測試資料，避免覆寫既有檔案。
        val fixture = app.filesDir.resolve("vocabulary.json")
        check(!fixture.exists() && !app.filesDir.resolve("vocabulary.json.tmp").exists())
        val term = "SayItE2e"
        try {
            field.text = term
            assertTrue(field.wait(Until.textEquals(term), TIMEOUT_MS))
            device.findObject(add).click()
            find("新增人名或術語…")
            runBlocking {
                withTimeout(TIMEOUT_MS) { app.controller.state.first { state -> state.vocabulary.any { it.term == term } } }
            }
        } finally {
            if (app.vocabularyStore.list().singleOrNull()?.term == term) fixture.delete()
            app.controller.reloadDataAsync()
        }
        assertFalse(device.hasObject(By.textContains("搜尋詞庫")))
        assertFalse(device.hasObject(By.text("自動學的")))
        assertFalse(device.hasObject(By.text("匯出 JSON")))
    }

    @Test
    fun homeAndSettingsShowReminderUntilRescan() {
        app.preferences.onboardingCompleted = true
        app.preferences.syncTutorialSeen = true
        app.syncFiles.writeMarker(setOf(EnhancementProvider.GROQ))
        app.testScanFrames = syncFrames(FOUR_KEYS)
        scenario = ActivityScenario.launch(MainActivity::class.java)
        find("$REMINDER\nGroq")
        (device.wait(Until.findObject(By.desc("設定")), TIMEOUT_MS) ?: error("找不到設定")).click()
        find("從電腦更新")
        find("$REMINDER\nGroq")
        device.pressBack()
        assertNotNull(device.wait(Until.findObject(By.desc("設定")), TIMEOUT_MS))
        find("重新掃碼").click()
        find("回到設定").click()
        find("從電腦更新")
        assertTrue(device.wait(Until.gone(By.textContains(REMINDER)), TIMEOUT_MS))

        // App 已在前景時，鍵盤的重掃請求也必須開到掃描畫面，不能重現上一次的 Done。
        requestKeyboardRescan()
        find("掃描同步碼")
    }

    @Test
    fun welcomeTextFitsWithoutClipping() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        find("開始設定（約 1 分鐘）")
        scenario!!.onActivity { activity ->
            val root = activity.findViewById<ViewGroup>(android.R.id.content).descendants
                .filterIsInstance<RootForTest>().first()
            val nodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
            for (text in listOf(
                "在任何 App 開口說話，\nSayIt 就幫你打字。",
                "你說的話不會傳給我們，\n只用來轉成文字。",
                "說好話，\n打好字",
            )) {
                val label = nodes.single {
                    it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == text
                }
                val results = mutableListOf<TextLayoutResult>()
                assertTrue(label.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results))
                val layout = results.single()
                // 語意重建可能誤報寬度溢位，分別檢查文字框高度與可見範圍。
                assertFalse("文字被擠扁：$text", layout.didOverflowHeight)
                assertEquals("首屏裁切：$text", layout.size.height, label.boundsInRoot.height.toInt())
            }
        }
    }

    @Test
    fun historyDoesNotRestartKeyboardSync() {
        val history = Intent(app, MainActivity::class.java).apply {
            action = MainActivity.ACTION_SYNC
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        }
        scenario = ActivityScenario.launch(history)
        find("開始設定（約 1 分鐘）")
        scenario!!.onActivity { instrumentation.callActivityOnNewIntent(it, history) }
        device.waitForIdle()
        find("開始設定（約 1 分鐘）")
        requestKeyboardRescan()
        find("開始掃碼")
    }

    @Test
    fun keyboardRescanWhileShowingDoneStartsNewScan() {
        app.preferences.onboardingCompleted = true
        app.preferences.syncTutorialSeen = true
        app.testScanFrames = syncFrames(FOUR_KEYS)
        scenario = ActivityScenario.launch(MainActivity::class.java)
        (device.wait(Until.findObject(By.desc("設定")), TIMEOUT_MS) ?: error("找不到設定")).click()
        find("從電腦更新").click()
        find("回到設定")
        assertTrue(app.controller.sync.runState.value is SyncRunState.Done)
        requestKeyboardRescan()
        find("掃描同步碼")
        find("取消")
        assertTrue(!device.hasObject(By.textContains("正在驗證 Groq 金鑰")))
    }

    @Test
    fun keyboardRescanWhileShowingOnboardingDoneStartsNewScan() {
        scanFromKeyStep(FOUR_KEYS)
        find("繼續首次設定")
        requestKeyboardRescan()
        find("掃描同步碼")
        find("取消")
    }

    private fun requestKeyboardRescan(frames: List<String> = emptyList()) {
        app.testScanFrames = frames
        scenario!!.onActivity { activity ->
            activity.startActivity(Intent(activity, MainActivity::class.java).apply {
                action = MainActivity.ACTION_SYNC
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            })
        }
    }

    private fun scanFromKeyStep(keys: Map<EnhancementProvider, String>) {
        openKeyStep()
        app.testScanFrames = syncFrames(keys)
        startScan()
    }

    @Test
    fun tutorialRestartsAndRespondsToMotionScale() {
        val setting = "global animator_duration_scale"
        val original = device.executeShellCommand("settings get $setting").trim()
        val steps = tw.jackle.sayit.ui.syncSteps
        val first = steps.lines().take(2).joinToString("\n")
        fun expectCaption(expected: String, timeout: Long) {
            val deadline = SystemClock.uptimeMillis() + timeout
            do {
                var found = false
                scenario!!.onActivity { activity ->
                    val root = activity.findViewById<ViewGroup>(android.R.id.content).descendants
                        .filterIsInstance<RootForTest>().firstOrNull() ?: return@onActivity
                    val nodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
                    val caption = nodes.singleOrNull {
                        it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == expected
                    } ?: return@onActivity
                    val results = mutableListOf<TextLayoutResult>()
                    assertTrue(caption.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results))
                    assertEquals(expected.lines().size, results.single().lineCount)
                    assertTrue(nodes.any {
                        it.config.getOrNull(SemanticsProperties.ContentDescription)?.singleOrNull() == "教學示意。$steps"
                    })
                    found = true
                }
                if (found) return
                SystemClock.sleep(50)
            } while (SystemClock.uptimeMillis() < deadline)
            error("等待字幕逾時：$expected")
        }
        try {
            device.executeShellCommand("settings put $setting 1")
            openKeyStep()
            find(SCAN_BUTTON).click()
            find("重播教學").click()
            expectCaption(first, 1500)
            expectCaption(steps.lines().slice(2..3).joinToString("\n"), 4000)
            find("返回").click()
            find(SCAN_BUTTON).click()
            find("重播教學")
            expectCaption(first, 1500)
            device.executeShellCommand("settings put $setting 0")
            assertTrue(device.wait(Until.gone(By.text("重播教學")), TIMEOUT_MS))
            expectCaption(steps, TIMEOUT_MS)
            assertFalse(device.wait(Until.hasObject(By.text("重播教學")), 2300))
            expectCaption(steps, 1500)
            device.executeShellCommand("settings put $setting 1")
            find("重播教學")
            expectCaption(first, 1500)
            find("開始掃碼").click()
            find("掃描同步碼")
            assertFalse(device.hasObject(By.descContains("教學示意")))
        } finally {
            device.executeShellCommand(if (original == "null") "settings delete $setting" else "settings put $setting $original")
        }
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
            device.pressBack()
            device.waitForIdle()
            find("正在寫入")
            requestKeyboardRescan()
            find("已透過掃碼取得，可以移開手機了。")
            scenario!!.recreate()
            find("正在寫入")
            find("已透過掃碼取得，可以移開手機了。")
        } finally {
            resume.countDown()
        }
        assertNotNull(device.wait(Until.findObject(By.textContains("已更新：設定 1 項、詞庫 1 筆")), TIMEOUT_MS))
        find("回到設定").click()
        find("從電腦更新").click()
        find("掃描同步碼")
        assertSaved(FOUR_KEYS)
    }

    @Test
    fun wifiOnlyImportsFullBundle() = importOverWifi()

    private fun importOverWifi() {
        openKeyStep()
        val address = privateAddress()
        ServerSocket(0, 1, address).use { server ->
            val (header, bytes) = syncPacket(FOUR_KEYS, InetSocketAddress(address, server.localPort))
            app.testScanFrames = listOf(header)
            startScan()
            sendPacket(server, bytes)
        }
        assertNotNull(device.wait(Until.findObject(By.textContains(FULL_RESULT)), TIMEOUT_MS))
        assertNotNull(device.findObject(By.textContains("已透過 Wi-Fi 取得")))
        assertSaved(FOUR_KEYS)
        assertEquals("ja", app.preferences.uiLocale)
        assertEquals("語音", DesktopVocabularySnapshot(app.filesDir).read().single().t)
    }

    @Test
    fun wifiOnlyRetriesSameHeaderAfterRefusal() {
        openKeyStep()
        val address = privateAddress()
        val port = ServerSocket(0, 1, address).use { it.localPort }
        val (header, bytes) = syncPacket(FOUR_KEYS, InetSocketAddress(address, port))
        app.testScanFrames = listOf(header)
        startScan()
        find("連不上電腦")
        find("請手機與電腦連同一個 Wi-Fi，電腦同步頁可換網路。")
        assertNothingSaved()
        ServerSocket(port, 1, address).use { server ->
            find("重試連線").click()
            sendPacket(server, bytes)
        }
        find("繼續首次設定")
        assertSaved(FOUR_KEYS)
    }

    @Test
    @Suppress("DEPRECATION")
    fun selectsWifiEvenWhenAnotherNetworkIsDefault() {
        val manager = app.getSystemService(ConnectivityManager::class.java)
        val active = manager.getNetworkCapabilities(manager.activeNetwork)
        assumeTrue("需要行動數據為預設網路", active?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true)
        val available = manager.allNetworks.filter {
            manager.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
        assumeTrue("需要同時連上 Wi-Fi", available.isNotEmpty())
        assertTrue(manager.syncNetworks().wifiNetwork() in available)
        importOverWifi()
    }

    private fun privateAddress(): java.net.InetAddress {
        val manager = app.getSystemService(ConnectivityManager::class.java)
        val wifi = manager.syncNetworks().wifiNetwork()
        if (wifi != null) return manager.getLinkProperties(wifi)!!.linkAddresses.map { it.address }
            .first { it is Inet4Address && it.isSiteLocalAddress }
        return NetworkInterface.getNetworkInterfaces().toList()
            .flatMap { it.inetAddresses.toList() }.first { it is Inet4Address && it.isSiteLocalAddress }
    }

    private fun sendPacket(server: ServerSocket, bytes: ByteArray) {
        server.soTimeout = TIMEOUT_MS.toInt()
        server.accept().use { client ->
            val output = DataOutputStream(client.getOutputStream())
            output.writeInt(bytes.size)
            output.write(bytes)
        }
    }

    private fun syncPacket(
        keys: Map<EnhancementProvider, String>,
        address: InetSocketAddress? = null,
    ): Pair<String, ByteArray> {
        fun encode(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        val json = keys.entries.joinToString(",", "{", "}") { "\"${it.key.id}\":\"${it.value}\"" }
        val padding = encode(Random(42).nextBytes(if (address == null) 1400 else 43000))
        val bundle = """{"v":2,"keys":$json,"padding":"$padding","settings":{"uiLocale":"ja"},
            "vocab":[{"t":"語音","s":"ai","c":2,"w":1001,"wr":1,"r":["魚音"]}]}"""
        val compressed = ByteArrayOutputStream()
        DeflaterOutputStream(compressed).use { it.write(bundle.toByteArray()) }
        val key = Random.nextBytes(32)
        val nonce = Random.nextBytes(12)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD("SAYIT2".toByteArray())
        val bytes = cipher.doFinal(compressed.toByteArray())
        val n = if (address == null) (bytes.size + 699) / 700 else 0
        val lan = if (address == null) "" else ""","lan":{"host":"${address.address.hostAddress}","port":${address.port}}"""
        val header = """{"sid":"cafefeed","n":$n,"len":${bytes.size},"k":"${encode(key)}","nonce":"${encode(nonce)}"$lan}"""
        return "SAYIT2H:" + encode(header.toByteArray()) to bytes
    }

    private fun syncFrames(keys: Map<EnhancementProvider, String>): List<String> {
        val (header, bytes) = syncPacket(keys)
        val n = (bytes.size + 699) / 700
        check(n > 1)
        val slices = List(n) { i ->
            val piece = bytes.copyOfRange(i * 700, minOf(bytes.size, (i + 1) * 700))
            "SAYIT2D:cafefeed:$i/$n:${Base64.getUrlEncoder().withoutPadding().encodeToString(piece)}"
        }
        return listOf(slices.last(), header) + slices
    }

    private fun assumeFloatingSuggestable() {
        app.controller.refresh()
        assumeTrue("浮動麥克風要 Android 13 以上且尚未開啟", android.os.Build.VERSION.SDK_INT >= 33 && !app.controller.state.value.floatingEnabled)
    }

    /** 從引導第 3 步選手動、稍後再設、略過試說，走到浮動麥克風推薦頁。 */
    private fun openFloatingSuggestion() {
        openKeyStep()
        find("手動輸入金鑰").click()
        find("稍後再設").click()
        find("略過試說").click()
        find("先跳過")
        assertFalse(app.preferences.onboardingCompleted)
    }

    private fun openKeyStep() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        find("開始設定（約 1 分鐘）").click()
        // 第 1 步：鍵盤已啟用時是「下一步」，沒啟用時是「先略過」
        val step1 = device.wait(Until.findObject(By.text("下一步")), 3_000L) ?: find("先略過")
        val firstTop = find("步驟 1／3").visibleBounds.top
        val state = app.controller.state.value
        if (state.keyboardEnabled) {
            find("輸入文字時，隨時可以切換鍵盤。")
            find(if (state.keyboardSelected) "已啟用 · 目前使用中" else "已啟用 · 尚未選用")
            find(if (state.keyboardSelected) "切換鍵盤" else "切換為 SayIt 鍵盤")
        } else {
            find("尚未啟用")
        }
        step1.click()
        find("麥克風已就緒")
        val status = find("已允許 · 可以開始錄音").visibleBounds
        val stepTop = find("步驟 2／3").visibleBounds.top
        assertEquals(firstTop, stepTop)
        val gap = find("下一步").visibleBounds.top - status.bottom
        assertTrue("進度與內容過於靠上", stepTop * 2 >= gap)
        find("點麥克風開始錄音，說完按「送出」。")
        device.waitForIdle()
        find("下一步").click()
        find(SCAN_BUTTON)
        assertEquals(firstTop, find("步驟 3／3").visibleBounds.top)
    }

    private fun assertSaved(keys: Map<EnhancementProvider, String>) {
        keys.forEach { (provider, key) -> assertEquals(provider.displayName, KeyReadResult.Present(key), app.vault.readKey(provider)) }
    }

    private fun assertNothingSaved() {
        EnhancementProvider.entries.forEach { assertEquals(it.displayName, KeyReadResult.NotFound, app.vault.readKey(it)) }
    }

    /** 測試會改整理服務設定，結束時還原。 */
    private fun keepEnhancementPrefs(block: () -> Unit) {
        val fields = listOf("enhancement_enabled", "enhancement_provider", "enhancement_model", "local_enhancement_provider", "local_enhancement_model")
        val original = prefs.all.filterKeys { it in fields }
        try {
            block()
        } finally {
            prefs.edit().apply {
                fields.forEach { remove(it) }
                original.forEach { (k, v) -> if (v is Boolean) putBoolean(k, v) else putString(k, v as String) }
            }.commit()
        }
    }

    private fun scrollToBottom() {
        device.findObject(By.scrollable(true))?.scroll(androidx.test.uiautomator.Direction.DOWN, 1f)
        device.waitForIdle()
    }

    private fun find(text: String): UiObject2 =
        device.wait(Until.findObject(By.text(text)), TIMEOUT_MS) ?: error("畫面上找不到「$text」")

    companion object {
        /** 所有 E2E 會寫進裝置的假金鑰；只有這些可以被測試刪掉。 */
        private const val FLOATING_CARD = "新功能：用原本的鍵盤也能說話"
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

        private const val FULL_RESULT = "已同步：金鑰 4 把、設定 1 項、詞庫 1 筆"
        private const val REMINDER = "上次同步沒有完成，請重新掃碼"
        private const val PACKAGE = "tw.jackle.sayit"
        private const val TIMEOUT_MS = 10_000L
        private const val SCAN_BUTTON = "從電腦同步（推薦）"
        private val LONG_403 = """{"error":{"message":"${"Access denied. ".repeat(20)}"}}"""
        private val FOUR_KEYS = mapOf(
            EnhancementProvider.GROQ to "gsk_e2e_fake_never_sent",
            EnhancementProvider.OPENAI to "sk-e2e-fake",
            EnhancementProvider.ANTHROPIC to "sk-ant-e2e-fake",
            EnhancementProvider.GEMINI to "AIza-e2e-fake",
        )
    }
}
