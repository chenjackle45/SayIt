package tw.jackle.sayit.e2e

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.graphics.Rect
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.text.InputType
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.InputMethodManager
import android.view.inspector.WindowInspector
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import androidx.core.os.bundleOf
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import tw.jackle.sayit.MainActivity
import tw.jackle.sayit.SayItApplication
import tw.jackle.sayit.core.api.GroqTranscriptionClient
import tw.jackle.sayit.core.audio.AudioRecorder
import tw.jackle.sayit.core.storage.ImeEnvironmentHelper
import tw.jackle.sayit.core.text.EnhancementProvider
import tw.jackle.sayit.floating.FloatingChip
import tw.jackle.sayit.floating.FloatingMicView
import tw.jackle.sayit.testhost.ImeTestHostActivity
import tw.jackle.sayit.testhost.TestKeyboard
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 限專用模擬器。保留 Gboard 與真的無障礙服務，只替換錄音與轉錄。 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 33)
class FloatingMicE2eTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation get() = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
    private val app = instrumentation.targetContext.applicationContext as SayItApplication
    private val service = "tw.jackle.sayit/.floating.FloatingMicService"
    private val sayIt = "tw.jackle.sayit/.ime.SayItInputMethodService"
    private val otherKeyboard = "tw.jackle.sayit.test/tw.jackle.sayit.testhost.TestKeyboard"
    private val audio get() = app.recordStore.floatingRecordingsDir
    private val original = mutableMapOf<String, String>()
    private lateinit var gboard: String
    private lateinit var host: ActivityScenario<ImeTestHostActivity>

    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(
        automation.executeShellCommand(command)
    ).bufferedReader().use { it.readText().trim() }

    private fun waitFor(poll: Long = 50, detail: () -> String = { "" }, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 8000
        while (!condition()) {
            check(SystemClock.uptimeMillis() < deadline) { "等待浮動麥克風或輸入框逾時。${detail()}${screenState()}" }
            SystemClock.sleep(poll)
        }
    }

    /** 逾時當下的畫面，只用在失敗訊息。讀不到就寫讀不到，不蓋掉原本的失敗。 */
    private fun screenState(): String {
        val icons = runCatching {
            var found = emptyList<String>()
            instrumentation.runOnMainSync {
                found = WindowInspector.getGlobalWindowViews().filterIsInstance<FloatingMicView>().map {
                    val xy = IntArray(2)
                    it.getLocationOnScreen(xy)
                    "「${it.contentDescription}」左 ${xy[0]} 上 ${xy[1]} 寬 ${it.width} 高 ${it.height}${if (it.isShown) "" else "（沒顯示）"}"
                }
            }
            found.joinToString().ifEmpty { "不在畫面上" }
        }.getOrElse { "讀不到（$it）" }
        val keyboard = runCatching {
            automation.serviceInfo = automation.serviceInfo.apply {
                flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            }
            SystemClock.sleep(500) // 剛開啟讀取視窗，清單要等一下才有
            val bounds = Rect()
            automation.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
                ?.let { it.getBoundsInScreen(bounds); "${bounds.top}" } ?: "沒有鍵盤"
        }.getOrElse { "讀不到（$it）" }
        val state = runCatching { app.floating.session.state::class.simpleName }.getOrElse { "讀不到（$it）" }
        return "圖示：$icons；鍵盤上緣：$keyboard；App 狀態：$state"
    }

    @Before fun prepare() {
        OnboardingKeyImportE2eTest.checkOnlyTestKeys(app)
        gboard = shell("ime list -a -s").lines().first { it.startsWith("com.google.android.inputmethod.latin/") }
        for (key in listOf("default_input_method", "enabled_input_methods", "show_ime_with_hard_keyboard",
            "enabled_accessibility_services", "accessibility_enabled")) {
            original[key] = shell("settings get secure $key")
        }
        FakeRecorder.reset()
        FakeGroq.reset()
        app.recorderFactory = { FakeRecorder }
        app.groqClient = GroqTranscriptionClient(FakeGroq.client)
        app.preferences.groqAudioConsent = true
        app.preferences.enhancementEnabled = false
        app.vault.saveKey(EnhancementProvider.GROQ, "gsk_e2e_fake_key_never_sent")
        app.getSharedPreferences("floating_position", 0).edit().clear().commit()
        shell("settings put secure show_ime_with_hard_keyboard 1")
        shell("ime enable $gboard")
        shell("ime set $gboard")
    }

    private fun open(consent: Boolean = true, grantMic: Boolean = true) {
        if (grantMic) automation.grantRuntimePermission(app.packageName, Manifest.permission.RECORD_AUDIO)
        instrumentation.runOnMainSync { app.controller.setFloatingConsent(consent) }
        shell("settings put secure enabled_accessibility_services $service")
        shell("settings put secure accessibility_enabled 1")
        waitFor {
            var connected = false
            instrumentation.runOnMainSync { connected = app.floating.refresh != null }
            connected
        }
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        host = ActivityScenario.launch(ImeTestHostActivity::class.java)
        host.onActivity { it.showKeyboard() }
        // 輸入法剛換好就要求打開，系統有時不會打開，App 卻以為已經開著。要先收起，再要求才會送出去。
        repeat(2) {
            if (keyboardOpens()) return
            host.onActivity { it.hideKeyboard() }
            host.onActivity { it.showKeyboard() }
        }
        check(keyboardOpens()) { "鍵盤沒打開，要求了 3 次。${screenState()}" }
    }

    private fun keyboardOpens(): Boolean {
        // 要連續看到半秒才算：前一條測試的鍵盤可能還沒收完，一下子就不見。
        val deadline = SystemClock.uptimeMillis() + 3000
        var since = SystemClock.uptimeMillis()
        while (SystemClock.uptimeMillis() - since < 500) {
            if (SystemClock.uptimeMillis() > deadline) return false
            SystemClock.sleep(50)
            if (keyboardWindow() == null) since = SystemClock.uptimeMillis()
        }
        return true
    }

    private fun keyboardWindow() = automation.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }

    @After fun restore() {
        if (original.isEmpty()) return
        FakeGroq.holdResponse?.countDown()
        if (::host.isInitialized) host.close()
        instrumentation.runOnMainSync {
            app.controller.setFloatingConsent(false)
            app.floating.discard()
            app.controller.clearMessage()
        }
        for ((key, value) in original) {
            if (value == "null" || value.isEmpty()) shell("settings delete secure $key")
            // executeShellCommand 不經過 shell，加引號會連引號一起存進設定。
            else shell("settings put secure $key $value")
        }
        app.recorderFactory = { AudioRecorder() }
        app.groqClient = GroqTranscriptionClient()
        app.vault.deleteKey(EnhancementProvider.GROQ)
        // 還原成系統認不得的鍵盤時，下一條測試開頭會拆掉重建 Gboard，剛好撞上叫出鍵盤就不會出現。
        original["default_input_method"]?.takeIf { '/' in it }
            ?.let { assertEquals(it, shell("settings get secure default_input_method")) }
    }

    private fun button(title: String? = null): Rect? {
        var bounds: Rect? = null
        instrumentation.runOnMainSync {
            val view = WindowInspector.getGlobalWindowViews().filterIsInstance<FloatingMicView>().singleOrNull()
            if (view != null && view.isShown && view.width > 0 &&
                (title == null || view.contentDescription.toString().startsWith(title))) {
                val xy = IntArray(2)
                view.getLocationOnScreen(xy)
                bounds = Rect(xy[0], xy[1], xy[0] + view.width, xy[1] + view.height)
            }
        }
        return bounds
    }

    private val located = mutableMapOf<String, Int>()

    private fun locate(title: String): Rect {
        // 鍵盤滑入時按鈕會跟著移動，停住後再點，免得點到鍵盤上的鍵。
        var previous: Rect? = null
        var since = 0L
        var changes = 0
        val round = located.merge(title, 1, Int::plus)
        waitFor(detail = { "這條測試第 $round 次找「$title」，期間出現、消失或移動 $changes 次；" }) {
            val current = button(title)
            if (current != previous) changes++
            if (current == null || current != previous) since = SystemClock.uptimeMillis()
            previous = current
            current != null && SystemClock.uptimeMillis() - since > 400
        }
        return previous!!
    }

    private fun tap(title: String, drag: Int = 0, cancel: Boolean = false) {
        val rect = locate(title)
        val x = if (cancel) rect.left + 4 else rect.right - rect.height() / 2
        val now = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP)) {
            val dx = if (action == MotionEvent.ACTION_DOWN) 0 else drag
            val event = MotionEvent.obtain(now, SystemClock.uptimeMillis(), action, (x + dx).toFloat(), rect.exactCenterY(), 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            assertTrue(automation.injectInputEvent(event, true))
            event.recycle()
            // 停一下再放開，避免系統預測軌跡多滑一段。
            if (drag != 0) SystemClock.sleep(100)
        }
    }

    private fun record() {
        val count = FakeRecorder.runs.size
        tap("浮動麥克風")
        waitFor { FakeRecorder.runs.size > count }
        assertTrue(FakeRecorder.runs.last().emit(ByteArray(32000) { FakeGroq.A_BYTE }))
    }

    private fun hold(byTouch: Boolean = true) {
        val uploads = FakeGroq.uploadedPcm.size
        record()
        FakeGroq.holdResponse = CountDownLatch(1)
        if (byTouch) tap("停止並送出")
        else instrumentation.runOnMainSync {
            WindowInspector.getGlobalWindowViews().filterIsInstance<FloatingMicView>().single().performClick()
        }
        waitFor { FakeGroq.uploadedPcm.size > uploads }
    }

    private fun expectText(text: String) {
        waitFor {
            var matches = false
            host.onActivity { matches = it.editor.text.toString() == text }
            matches
        }
    }

    @Test fun gboardInsertAndDragAcrossReopen() {
        open()
        val initial = locate("浮動麥克風")
        assertTrue(initial.width() >= 48 * app.resources.displayMetrics.density - 1)
        tap("浮動麥克風", drag = -initial.width())
        assertEquals(initial.left - initial.width(), locate("浮動麥克風").left)
        assertTrue(FakeRecorder.runs.isEmpty())
        host.onActivity { it.hideKeyboard() }
        waitFor { button() == null }
        host.onActivity { it.showKeyboard() }
        assertEquals(initial.left - initial.width(), locate("浮動麥克風").left)
        record()
        tap("停止並送出")
        expectText("alpha")
        assertEquals(gboard, shell("settings get secure default_input_method"))
        assertTrue(audio.listFiles().orEmpty().isEmpty())
    }

    private fun command(action: String, data: Bundle) = host.onActivity {
        it.getSystemService(InputMethodManager::class.java).sendAppPrivateCommand(it.editor, action, data)
    }

    /** 接下來這段時間裡，按鈕上緣出現過的所有位置。不能用 locate()：它會等按鈕停住，跳上去又回來就看不到。 */
    private fun topsAfter(action: String, data: Bundle): Set<Int?> {
        val tops = mutableSetOf(button()?.top)
        command(action, data)
        val until = SystemClock.uptimeMillis() + 800
        while (SystemClock.uptimeMillis() < until) { tops += button()?.top; SystemClock.sleep(10) }
        return tops
    }

    /** 系統回報的鍵盤外框上緣，泡泡也算在內。 */
    private fun outerTop(): Int {
        val bounds = Rect()
        waitFor {
            keyboardWindow()?.getBoundsInScreen(bounds)
            !bounds.isEmpty
        }
        return bounds.top
    }

    private fun openWithOtherKeyboard(): Int {
        shell("ime enable $otherKeyboard")
        shell("ime set $otherKeyboard")
        open()
        return locate("浮動麥克風").top
    }

    @Test fun staysPutWhenKeyboardShowsBubble() {
        val top = openWithOtherKeyboard()
        val edge = outerTop()
        for (shown in listOf(true, false)) {
            assertEquals(setOf<Int?>(top), topsAfter("bubble", bundleOf("shown" to shown)))
            assertEquals("泡泡沒有算進鍵盤範圍，這條測試就測不到東西", shown, outerTop() < edge)
        }
        // 泡泡還在的時候收起再打開，也是同樣的距離
        command("bubble", bundleOf("shown" to true))
        host.onActivity { it.hideKeyboard() }
        waitFor { button() == null }
        host.onActivity { it.showKeyboard() }
        assertEquals(top, locate("浮動麥克風").top)
    }

    @Test fun followsKeyboardThatGetsShorter() {
        val top = openWithOtherKeyboard()
        topsAfter("keys", bundleOf("height" to TestKeyboard.KEYS - 60))
        // 系統回報的位置會差一兩個像素
        assertEquals(60f, (button()!!.top - top) / app.resources.displayMetrics.density, 2f)
    }

    /** 單手鍵盤：本體變窄，底部另有一條滿寬的導覽列。 */
    @Test fun staysAboveNarrowKeyboard() {
        val top = openWithOtherKeyboard()
        assertEquals(setOf<Int?>(top), topsAfter("narrow", bundleOf("width" to 280)))
    }

    @Test fun returnsToGuideOnlyAfterGoingFromGuide() {
        open()
        app.preferences.onboardingCompleted = true
        host.close()
        Configurator.getInstance().uiAutomationFlags = UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
        val device = UiDevice.getInstance(instrumentation)
        fun reconnect() {
            shell("settings put secure enabled_accessibility_services null")
            waitFor { app.floating.refresh == null }
            device.pressHome()
        }
        fun connect() = shell("settings put secure enabled_accessibility_services $service")

        // 按了同意又反悔，之後才開服務：不跳回 App
        reconnect()
        instrumentation.runOnMainSync { app.controller.agreeToFloating(); app.controller.setFloatingConsent(false) }
        connect()
        assertFalse(device.wait(Until.hasObject(By.text("浮動麥克風")), 3000))

        // 從說明頁去開：跳回來，試用框可以直接說話
        reconnect()
        instrumentation.runOnMainSync { assertTrue(app.controller.agreeToFloating()) }
        connect()
        val field = device.wait(Until.findObject(By.textContains("點這裡")), 8000)!!
        instrumentation.runOnMainSync { assertFalse(app.controller.agreeToFloating()) } // 已開著就不再去系統設定
        field.click()
        locate("浮動麥克風"); record(); tap("停止並送出")
        assertTrue(device.wait(Until.hasObject(By.text("alpha")), 8000))
        host = ActivityScenario.launch(ImeTestHostActivity::class.java)
    }

    private fun quickTap(x: Int, y: Int, release: Int = x, releaseY: Int = y) {
        val now = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(now, SystemClock.uptimeMillis(), action,
                (if (action == MotionEvent.ACTION_UP) release else x).toFloat(),
                (if (action == MotionEvent.ACTION_UP) releaseY else y).toFloat(), 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            assertTrue(automation.injectInputEvent(event, true))
            event.recycle()
        }
    }

    @Test fun touchBesideShrinkingButtonDoesNothing() {
        open()
        val density = app.resources.displayMetrics.density
        val idle = locate("浮動麥克風")
        repeat(3) {
            hold(byTouch = false) // 最後一次點到的是 Logo
            locate("正在處理錄音")
            FakeGroq.holdResponse!!.countDown()
            waitFor(5) { button("浮動麥克風") != null }
            // 快收完時，按在 Logo 外側的透明處，滑進 Logo 才放開
            SystemClock.sleep(200)
            val outside = idle.left - (9 * density).toInt()
            repeat(3) { quickTap(outside, idle.centerY(), release = outside + (7 * density).toInt()) }
            locate("浮動麥克風")
            assertEquals(it + 1, FakeRecorder.runs.size)
        }
    }

    private fun chip(): Pair<FloatingChip.Kind, Rect>? {
        var found: Pair<FloatingChip.Kind, Rect>? = null
        instrumentation.runOnMainSync {
            val view = WindowInspector.getGlobalWindowViews().filterIsInstance<FloatingChip>().singleOrNull()
            if (view != null && view.width > 0) {
                val xy = IntArray(2)
                view.getLocationOnScreen(xy)
                found = view.kind to Rect(xy[0], xy[1], xy[0] + view.width, xy[1] + view.height)
            }
        }
        return found
    }

    private fun tapChip(kind: FloatingChip.Kind) {
        waitFor { chip()?.first == kind }
        SystemClock.sleep(400) // 出場動畫
        val rect = chip()!!.second
        assertFalse(Rect.intersects(Rect(rect).apply { inset(12, 12) }, Rect(button()!!).apply { inset(12, 12) }))
        quickTap(rect.centerX(), rect.centerY())
    }

    private fun touch(action: Int, x: Int, y: Int, downAt: Long) {
        val event = MotionEvent.obtain(downAt, SystemClock.uptimeMillis(), action, x.toFloat(), y.toFloat(), 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        assertTrue(automation.injectInputEvent(event, true))
        event.recycle()
    }

    @Test fun undoRemovesOnlyInsertedTextAndHintComesOnce() {
        open()
        host.onActivity { it.editor.setText("前後"); it.editor.setSelection(1) }
        record(); tap("停止並送出")
        expectText("前alpha後")
        tapChip(FloatingChip.Kind.UNDO)
        expectText("前後")
        tapChip(FloatingChip.Kind.TIP) // 長按的說明只說一次
        waitFor { chip() == null }

        // 插入後自己再打字：「復原」消失
        record(); tap("停止並送出")
        expectText("前alpha後")
        waitFor { chip()?.first == FloatingChip.Kind.UNDO }
        host.onActivity { it.editor.text.insert(it.editor.selectionStart, "字") }
        waitFor { chip() == null }
        record(); tap("停止並送出")
        waitFor { chip()?.first == FloatingChip.Kind.UNDO }
        waitFor { chip() == null } // 6 秒後自己消失
        expectText("前alpha字alpha後")
    }

    @Test fun noUndoWhenFieldRejectsTextOrKeyboardReopens() {
        open()
        host.onActivity { it.editor.inputType = InputType.TYPE_CLASS_NUMBER; it.editor.setText("123456"); it.editor.setSelection(0) }
        record(); tap("停止並送出")
        waitFor { chip()?.first == FloatingChip.Kind.TIP } // 數字欄不收文字
        host.onActivity { it.editor.setSelection(5) }
        SystemClock.sleep(500)
        assertNotEquals(FloatingChip.Kind.UNDO, chip()?.first)

        host.onActivity { it.editor.inputType = InputType.TYPE_CLASS_TEXT; it.editor.setText("") }
        record(); tap("停止並送出")
        waitFor { chip()?.first == FloatingChip.Kind.UNDO }
        host.onActivity { it.hideKeyboard() }
        waitFor { button() == null && chip() == null }
        host.onActivity { it.showKeyboard() }
        locate("浮動麥克風")
        assertNull(chip())

        // 變成別的狀態再回來（例如離線）：也不會冒出來
        record(); tap("停止並送出")
        waitFor { chip()?.first == FloatingChip.Kind.UNDO }
        app.preferences.groqAudioConsent = false
        instrumentation.runOnMainSync { app.floating.refresh!!.invoke() }
        app.preferences.groqAudioConsent = true
        instrumentation.runOnMainSync { app.floating.refresh!!.invoke() }
        locate("浮動麥克風")
        assertNull(chip())
    }

    @Test fun holdOpensKeyboardMenuAndMovingTurnsIntoDrag() {
        shell("ime disable $sayIt")
        open()
        val rect = locate("浮動麥克風")
        val x = rect.centerX(); val y = rect.centerY()
        fun press(hold: Long, dx: Int) {
            val at = SystemClock.uptimeMillis()
            touch(MotionEvent.ACTION_DOWN, x, y, at)
            SystemClock.sleep(hold)
            assertEquals(if (hold > 500) FloatingChip.Kind.KEYBOARD else null, chip()?.first)
            if (dx != 0) for (part in 1..2) {
                touch(MotionEvent.ACTION_MOVE, x + dx * part / 2, y, at)
                SystemClock.sleep(100) // 避免系統預測軌跡多滑一段
            }
            SystemClock.sleep(700) // 拖曳途中停住也不會跳出選單
            assertEquals(if (dx == 0) FloatingChip.Kind.KEYBOARD else null, chip()?.first)
            touch(MotionEvent.ACTION_UP, x + dx, y, at)
        }
        for (hold in listOf(100L, 800L)) {
            press(hold, -rect.width())
            assertEquals(rect.left - rect.width(), locate("浮動麥克風").left)
            tap("浮動麥克風", drag = rect.width())
            locate("浮動麥克風")
        }
        press(800, 0)
        quickTap(x, rect.top - 200) // 點旁邊就收起
        waitFor { chip() == null }
        press(800, 0)
        tapChip(FloatingChip.Kind.KEYBOARD)
        waitFor { shell("settings get secure default_input_method") == sayIt }
        waitFor { button() == null && chip() == null }
        assertTrue(FakeRecorder.runs.isEmpty())
    }

    @Test fun quickSecondTapDoesNothing() {
        open()
        // 第二下落在剛變形時，和快收完、視窗還沒縮回時
        for ((round, gap) in listOf(120L, 310L, 120L, 310L).withIndex()) {
            if (round == 2) tap("浮動麥克風", drag = -app.resources.displayMetrics.widthPixels) // 靠左時往右展開，✕ 在 Logo 原位
            val idle = locate("浮動麥克風")
            val right = idle.right - idle.height() / 2
            val y = idle.centerY()
            // 連點 Logo：只開始錄音，不會馬上送出
            quickTap(right, y); SystemClock.sleep(120); quickTap(right, y)
            val live = locate("停止並送出")
            assertEquals(round * 2 + 1, FakeRecorder.runs.size)
            assertFalse(FakeRecorder.runs.last().stopRequested)
            // 送出後點原本 ✕ 的位置：錄音照常送出
            assertTrue(FakeRecorder.runs.last().emit(ByteArray(32000) { FakeGroq.A_BYTE }))
            quickTap(live.right - live.height() / 2, y); SystemClock.sleep(gap); quickTap(live.left + 40, y)
            expectText("alpha".repeat(round + 1))
            // 取消後再點原本 ✕ 的位置：不會又開始一段
            locate("浮動麥克風"); record()
            val left = locate("停止並送出").left + 40
            // 按在 ✕ 邊緣、滑到旁邊才放開：不取消也不送出
            val edge = left - 40 + (50 * app.resources.displayMetrics.density).toInt()
            quickTap(edge - 4, y, release = edge + 4); quickTap(edge + 4, y, release = edge - 4)
            // 放開時已經在按鈕外面：也不算（位移比拖曳門檻小）
            val top = y - live.height() / 2
            quickTap(left, top + 3, releaseY = top - 4); quickTap(live.right - live.height() / 2, top + 3, releaseY = top - 4)
            assertFalse(FakeRecorder.runs.last().stopRequested)
            SystemClock.sleep(250)
            quickTap(left, y); SystemClock.sleep(gap); quickTap(left, y)
            locate("浮動麥克風")
            assertEquals(round * 2 + 2, FakeRecorder.runs.size)
        }
    }

    @Test fun consentHidePasswordAndKeyboardSwitchPreserveRecording() {
        open(consent = false)
        waitFor {
            var shown = false
            host.onActivity {
                shown = it.editor.rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime()) == true
            }
            shown
        }
        assertNull(button())
        instrumentation.runOnMainSync { app.controller.setFloatingConsent(true) }
        reconnectInput()
        for (step in 0..3) {
            record()
            when (step) {
                0 -> host.onActivity { it.hideKeyboard() }
                1 -> host.onActivity { it.editor.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
                2 -> instrumentation.runOnMainSync { app.controller.setFloatingConsent(false) }
                3 -> {
                    shell("ime enable $sayIt")
                    shell("ime set $sayIt")
                }
            }
            waitFor { button() == null && FakeRecorder.runs.last().stopRequested }
            assertEquals(32000L, audio.listFiles()!!.single().length())
            when (step) {
                1 -> host.onActivity { it.editor.inputType = InputType.TYPE_CLASS_TEXT }
                2 -> {
                    instrumentation.runOnMainSync { app.controller.setFloatingConsent(true) }
                    reconnectInput()
                }
                3 -> shell("ime set $gboard")
            }
            host.onActivity { it.showKeyboard() }
            tap("重送", cancel = true)
        }
        assertTrue(FakeGroq.uploadedPcm.isEmpty())
    }

    @Test fun cancelAndRetrySameAudio() {
        open()
        record()
        tap("停止並送出", cancel = true)
        locate("浮動麥克風")
        assertTrue(audio.listFiles()!!.isEmpty())
        assertTrue(FakeGroq.uploadedPcm.isEmpty())
        record()
        FakeGroq.statusQueue.add(429)
        tap("停止並送出")
        tap("重送 · Groq 請求過多或額度已用完（429）")
        tap("點此插入")
        expectText("alpha")
        assertArrayEquals(FakeGroq.uploadedPcm.first(), FakeGroq.uploadedPcm.last())
    }

    @Test fun sameIdNewEditorRequiresExplicitInsert() {
        open()
        hold()
        lateinit var other: EditText
        var before = ""
        host.onActivity {
            before = app.floating.input.token
            other = EditText(it).apply { id = it.editor.id }
            (it.editor.parent as ViewGroup).addView(other)
            other.requestFocus()
            it.getSystemService(InputMethodManager::class.java).showSoftInput(other, 0)
        }
        waitFor {
            var changed = false
            host.onActivity { changed = app.floating.input.token != before }
            changed
        }
        FakeGroq.holdResponse!!.countDown()
        tap("點此插入")
        waitFor {
            var inserted = false
            host.onActivity { inserted = other.text.toString() == "alpha" && it.editor.text.isEmpty() }
            inserted
        }
    }

    @Test fun webRestartRequiresExplicitInsert() {
        open()
        lateinit var web: WebView
        host.onActivity { activity ->
            web = WebView(activity)
            activity.setContentView(web)
            web.settings.javaScriptEnabled = true
            web.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) {
                    web.requestFocus()
                    web.evaluateJavascript("document.querySelector('input').focus()", null)
                    activity.getSystemService(InputMethodManager::class.java).showSoftInput(web, 0)
                }
            }
            web.loadData("<input><input id='b'>", "text/html", "UTF-8")
        }
        waitFor { hostEditorIsWeb(web) }
        hold()
        var before = ""
        host.onActivity {
            before = app.floating.input.token
            web.evaluateJavascript("document.getElementById('b').focus()", null)
        }
        waitFor {
            var changed = false
            host.onActivity { changed = app.floating.input.token != before }
            changed
        }
        FakeGroq.holdResponse!!.countDown()
        locate("點此插入")
        fun values(): String {
            val ready = CountDownLatch(1)
            var result = ""
            host.onActivity {
                web.evaluateJavascript("Array.from(document.querySelectorAll('input'), i => i.value)") { json ->
                    result = json
                    ready.countDown()
                }
            }
            assertTrue(ready.await(2, TimeUnit.SECONDS))
            return result
        }
        assertEquals("""["",""]""", values())
        tap("點此插入")
        waitFor { values() == """["","alpha"]""" }
    }

    private fun hostEditorIsWeb(web: WebView): Boolean {
        var active = false
        host.onActivity { active = it.getSystemService(InputMethodManager::class.java).isActive(web) }
        return active
    }

    @Test fun selectionIsReplacedOnlyAfterTap() {
        open()
        host.onActivity { it.editor.setText("原文") }
        hold()
        host.onActivity { it.editor.selectAll() }
        instrumentation.waitForIdleSync()
        FakeGroq.holdResponse!!.countDown()
        locate("點此插入")
        expectText("原文")
        tap("點此插入")
        expectText("alpha")
    }

    @Test fun cancelDuringUploadIgnoresLateResult() {
        open()
        hold()
        tap("正在處理錄音", cancel = true)
        locate("浮動麥克風")
        FakeGroq.holdResponse!!.countDown()
        waitFor { FakeGroq.client.dispatcher.runningCallsCount() == 0 }
        instrumentation.waitForIdleSync()
        locate("浮動麥克風")
        assertTrue(audio.listFiles().orEmpty().isEmpty())
        expectText("")
    }

    @Test fun hiddenDuringUploadRequiresTapAfterReopen() {
        open()
        hold()
        host.onActivity { it.hideKeyboard() }
        waitFor { button() == null }
        FakeGroq.holdResponse!!.countDown()
        host.onActivity { it.showKeyboard() }
        locate("點此插入")
        expectText("")
        tap("點此插入", cancel = true)
        locate("浮動麥克風")
        assertTrue(audio.listFiles().orEmpty().isEmpty())
    }

    @Test fun revokeDuringUploadKeepsAudioForRetry() {
        open()
        hold()
        instrumentation.runOnMainSync { app.controller.setFloatingConsent(false) }
        waitFor { button() == null }
        FakeGroq.holdResponse!!.countDown()
        instrumentation.runOnMainSync { app.controller.setFloatingConsent(true) }
        SystemClock.sleep(1000)
        assertNull(button()) // 撤回時已清掉輸入框狀態
        reconnectInput()
        locate("重送")
        expectText("")
        assertEquals(32000L, audio.listFiles()!!.single { it.extension == "pcm" }.length())
    }

    @Test fun withdrawingGroqConsentStopsTheUpload() {
        open()
        hold()
        instrumentation.runOnMainSync {
            app.controller.setGroqAudioConsent(false)
            assertNotNull(app.floating.session.pendingDurationSeconds)
        }
        FakeGroq.holdResponse!!.countDown()
        instrumentation.runOnMainSync {
            app.controller.setGroqAudioConsent(true)
            app.floating.refresh!!.invoke()
        }
        locate("重送")
        expectText("")
    }

    @Test fun deleteAllWaitsForLateResponse() {
        open()
        app.preferences.savesRecords = true
        hold()
        instrumentation.runOnMainSync {
            app.controller.clearMessage()
            app.controller.deleteAllRecords()
        }
        assertNull(app.controller.state.value.message)
        FakeGroq.holdResponse!!.countDown()
        waitFor { app.controller.state.value.message == "已刪除全部本機記錄" }
        assertTrue(audio.listFiles().orEmpty().isEmpty())
        assertTrue(app.recordingsDir.listFiles().orEmpty().isEmpty())
        assertTrue(app.recordStore.list(app.preferences.recordRetention).isEmpty())
        expectText("")
    }

    private fun expectSettings(title: String) {
        tap(title)
        waitFor {
            var opened = false
            instrumentation.runOnMainSync {
                opened = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .any { it is MainActivity && it.intent.action == MainActivity.ACTION_FLOATING_MIC }
            }
            opened
        }
        // 預設旗標會停掉其他無障礙服務，連同受測的浮動麥克風。
        Configurator.getInstance().uiAutomationFlags = UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
        assertTrue(UiDevice.getInstance(instrumentation).wait(Until.hasObject(By.text("還差這些才能使用")), 8000))
        assertTrue(FakeRecorder.runs.isEmpty())
    }

    @Test fun missingKey() {
        app.vault.deleteKey(EnhancementProvider.GROQ)
        open()
        expectSettings("尚未設定 Groq 金鑰")
    }

    @Test fun missingEnhancementConsent() {
        app.preferences.enhancementEnabled = true
        app.preferences.enhancementProvider = EnhancementProvider.GROQ
        app.preferences.clearAllEnhancementConsents()
        open()
        expectSettings("尚未同意傳送文字")
    }

    /** 使用者跳過 App 的說明頁、直接在系統設定開服務：同意前不記輸入框狀態，同意後要重新點輸入框才出現 */
    @Test fun noInputStateBeforeConsent() {
        open(consent = false)
        waitFor {
            var shown = false
            host.onActivity { shown = it.editor.rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime()) == true }
            shown
        }
        instrumentation.runOnMainSync { app.controller.setFloatingConsent(true) }
        SystemClock.sleep(1500)
        assertNull(button())
        reconnectInput()
        waitFor { button() != null }
    }

    /** 同意前不記輸入框，按同意後要等輸入框重新連線（實際使用是點下一個輸入框）。 */
    private fun reconnectInput() = host.onActivity {
        it.getSystemService(android.view.inputmethod.InputMethodManager::class.java).restartInput(it.editor)
    }

    @Test fun missingConsent() {
        app.preferences.groqAudioConsent = false
        open()
        expectSettings("尚未同意傳送錄音")
    }

    /** 需在第一次授權前單跑，測試程序內撤銷麥克風會終止自身。 */
    @Test fun missingMic() {
        Assume.assumeFalse(ImeEnvironmentHelper.hasMicrophonePermission(app))
        open(grantMic = false)
        expectSettings("尚未允許麥克風權限")
    }
}
