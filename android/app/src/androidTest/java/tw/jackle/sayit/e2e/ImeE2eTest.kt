package tw.jackle.sayit.e2e

import android.Manifest
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import android.view.MotionEvent
import android.widget.ProgressBar
import androidx.core.graphics.ColorUtils
import androidx.core.view.children
import androidx.core.view.descendants
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import kotlin.math.ceil
import kotlin.math.roundToInt
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import tw.jackle.sayit.SayItApplication
import tw.jackle.sayit.core.api.GroqTranscriptionClient
import tw.jackle.sayit.core.api.TextEnhancementClient
import tw.jackle.sayit.core.audio.AudioRecorder
import tw.jackle.sayit.core.text.EnhancementProvider
import tw.jackle.sayit.core.session.SessionState
import tw.jackle.sayit.ime.ConsentPrompt
import tw.jackle.sayit.ime.KeyboardCallbacks
import tw.jackle.sayit.ime.WaveformView
import tw.jackle.sayit.ime.KeyboardPalette
import tw.jackle.sayit.ime.SayItKeyboardView
import tw.jackle.sayit.ime.KeyboardMode
import tw.jackle.sayit.ime.KeyboardUiState
import tw.jackle.sayit.testhost.ComposeImeTestHostActivity
import tw.jackle.sayit.testhost.ImeTestHostActivity
import java.io.FileInputStream
import java.lang.reflect.Proxy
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
        FakeEnhancement.reset()
        app.enhancementClient = TextEnhancementClient(FakeEnhancement.client)
        app.preferences.clearAllEnhancementConsents()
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
            app.enhancementClient = TextEnhancementClient()
            app.preferences.clearAllEnhancementConsents()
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
    fun brandIconOpensAppHome() {
        val original = app.preferences.onboardingCompleted
        app.preferences.onboardingCompleted = true
        try {
            openKeyboard()
            device.findObject(By.desc("開啟 SayIt")).click()
            assertTrue(device.wait(Until.hasObject(By.desc("設定").pkg(PACKAGE)), TIMEOUT_MS))
            assertTrue(device.hasObject(By.text("詞庫")))
        } finally {
            app.preferences.onboardingCompleted = original
        }
    }

    @Test
    fun firstRecordingAsksEnhancementConsentAfterAudioConsent() {
        val provider = EnhancementProvider.ANTHROPIC
        app.vault.saveKey(provider, TEST_KEY)
        app.preferences.enhancementProvider = provider
        app.preferences.enhancementEnabled = true
        app.preferences.groqAudioConsent = false
        try {
            openKeyboard()
            key(MIC).click()
            device.wait(Until.findObject(By.text("同意並繼續")), TIMEOUT_MS).click()
            assertTrue("要接著問整理同意", device.wait(Until.hasObject(By.textStartsWith("傳送文字至")), TIMEOUT_MS))
            assertFalse(device.hasObject(By.desc(STOP)))
        } finally {
            app.preferences.enhancementEnabled = false
            app.preferences.followComputer()
            app.vault.deleteKey(provider)
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun keyboardLayoutFitsWindowAndUsesVectorIcons() {
        for (palette in listOf(KeyboardPalette.Light, KeyboardPalette.Dark)) {
            assertTrue(ColorUtils.calculateContrast(palette.tabInk, palette.tabOn) >= 4.5)
            assertTrue(ColorUtils.calculateContrast(palette.tabOn, palette.panel) < 2)
            val track = ColorUtils.compositeColors(palette.toggleTrack, palette.panel)
            assertTrue(ColorUtils.calculateContrast(palette.toggleThumb, track) >= 3)
            assertTrue(ColorUtils.calculateContrast(palette.toggleOn, palette.toggleThumb) >= 4.5)
            assertTrue(ColorUtils.calculateContrast(palette.recording, palette.panel) >= 4.5)
            assertTrue(ColorUtils.calculateContrast(palette.capsuleInk, palette.recording) >= 4.5)
            assertTrue(ColorUtils.calculateContrast(palette.functionInk, palette.function) >= 4.5)
        }
        assertTrue(ColorUtils.calculateContrast(KeyboardPalette.Dark.function, KeyboardPalette.Dark.panel) >= 1.5)
        openKeyboard()
        // UiAutomator.visibleBounds 會先裁切，量原始 View 才能抓到半顆按鈕。
        fun bounds(view: View): Rect {
            val xy = IntArray(2)
            view.getLocationOnScreen(xy)
            return Rect(xy[0], xy[1], xy[0] + view.width, xy[1] + view.height)
        }

        // 取實際繪出的前景筆畫，避免只量到外框或 drawable 的透明留白。
        fun inkBounds(view: View, ink: Int): Rect {
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            val result = Rect()
            for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) {
                val pixel = bitmap.getPixel(x, y)
                if (Color.alpha(pixel) > 160 && (Color.red(pixel) > 128) == (Color.red(ink) > 128)) {
                    result.union(x, y, x + 1, y + 1)
                }
            }
            assertTrue("沒有找到筆畫", !result.isEmpty)
            return result
        }

        val screenHeight = device.displayHeight
        val editor = host { it.editor }
        val glyph = Regex("[🌐🎙✕⇧⬆⌫◀▶]|[\\x{1F000}-\\x{1FAFF}]")
        val centers = mutableMapOf<String, Float>()
        for (page in listOf(MIC, "q", "Q", "1", STOP)) {
            when (page) {
                "q" -> key(TYPING).click()
                "Q" -> device.findObject(By.desc("Shift")).click()
                "1" -> key("123").click()
                STOP -> {
                    key("語音").click()
                    key(MIC).click()
                    awaitRun(1).emit(bytes(FakeGroq.B_BYTE))
                }
            }
            key(page)
            device.waitForIdle()
            instrumentation.runOnMainSync {
                val keyboard = WindowInspector.getGlobalWindowViews()
                    .filterIsInstance<ViewGroup>().flatMap { it.descendants }
                    .filterIsInstance<SayItKeyboardView>().single { it.isShown }
                val labels = keyboard.descendants.filterIsInstance<TextView>().toList()
                labels.forEach { assertTrue("字元圖示：${it.text}", !glyph.containsMatchIn(it.text)) }
                val visible = keyboard.descendants.filter { it.isShown }.toList()
                val density = keyboard.resources.displayMetrics.density
                val minimum = 48 * density
                val window = bounds(keyboard)
                if (screenHeight < 700 * density) {
                    // 語音頁平時有一排標點鍵，小螢幕上限放寬 14dp（使用者 2026-12-17 選「加高一點」）；打字頁維持四成。
                    val allowance = if (page == MIC || page == STOP) 14 * density else 0f
                    assertTrue("$page 總高超過四成：$window", screenHeight - window.top <= screenHeight * 0.4f + allowance)
                }
                if (screenHeight >= 640 * density - 1) {
                    val total = screenHeight - window.top
                    assertTrue("$page 鍵盤 $total / $screenHeight", total <= screenHeight * 0.45f)
                    assertTrue("輸入欄被遮住", bounds(editor).top + editor.lineHeight <= window.top)
                }
                assertTrue(window.intersect(bounds(keyboard.rootView)))
                for (mode in listOf("語音", TYPING)) {
                    val toggle = labels.single { it.text.toString() == mode }
                    assertTrue(toggle.isShown)
                    assertEquals(page != STOP, toggle.isEnabled)
                    assertEquals(page == STOP, (toggle.parent as View).alpha < 1f)
                    assertEquals(if (page == MIC || page == STOP) mode == "語音" else mode == TYPING, toggle.isSelected)
                    assertEquals(toggle.isSelected, toggle.typeface?.isBold == true)
                    assertEquals(toggle.isSelected, toggle.background != null)
                    assertTrue(window.contains(bounds(toggle)))
                    assertTrue(toggle.width >= minimum && toggle.height >= minimum)
                }
                for (name in listOf("切換輸入法", "刪除")) {
                    val button = visible.single { it.contentDescription == name }
                    assertTrue(button.isClickable)
                    assertTrue(button.width >= minimum && button.height >= minimum)
                    assertTrue(window.contains(bounds(button)))
                }
                if (page == "q" || page == "Q") {
                    val shift = visible.single { it.contentDescription == "Shift" } as ImageView
                    assertEquals(page == "Q", shift.isSelected)
                    val pitch = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm").map { row ->
                        val keys = labels.filter { it.isShown && it.text.length == 1 && it.text.first().lowercaseChar() in row }
                        assertEquals(row.length, keys.size)
                        keys.sumOf { it.width }.toFloat() / row.length
                    }
                    assertEquals(pitch[0], pitch[1], density)
                    assertEquals(pitch[0], pitch[2], density)
                    val firstRow = labels.filter { it.isShown && it.text.length == 1 && it.text.first().lowercaseChar() in "qwertyuiop" }
                    firstRow.zipWithNext { a, b -> assertEquals(bounds(a).right, bounds(b).left) }
                    for (key in firstRow) {
                        val cap = (key.background as InsetDrawable).drawable!!.bounds
                        assertTrue(cap.width() >= key.width - 2 * Math.round(density))
                        assertTrue(key.height >= 44 * density)
                    }
                    val globe = visible.single { it.contentDescription == "切換輸入法" } as ImageView
                    assertEquals(page == "Q", shift.colorFilter != globe.colorFilter)
                }
                if (page != MIC && page != STOP) {
                    val punctuation = labels.filter { it.isShown && it.text.toString() in listOf("，", "。", "、", "「", "」", ".") }
                    for (mark in punctuation) {
                        assertTrue(mark.textSize > 18 * density)
                        assertTrue(mark.paddingBottom != mark.paddingTop)
                    }
                    val marks = labels.filter { it.isShown && it.text.length == 1 && !it.text.first().isLetterOrDigit() }
                    assertEquals(when (page) { "1" -> 19; else -> 1 }, marks.size)
                    for (mark in marks) {
                        val ink = inkBounds(mark, mark.currentTextColor)
                        assertEquals("${mark.text} 水平", mark.width / 2f, ink.exactCenterX(), 2 * density + 1) // +1：像素取整
                        assertEquals("${mark.text} 垂直", mark.height / 2f, ink.exactCenterY(), 2 * density + 1) // +1：像素取整
                    }
                    assertFalse(labels.any { it.isShown && it.text.toString() == "修正" })
                    val selected = when (page) {
                        "1" -> "123"
                        else -> "ABC"
                    }
                    for (name in listOf("ABC", "123")) {
                        val tab = labels.single { it.isShown && it.text.toString() == name }
                        assertTrue(window.contains(bounds(tab)))
                        assertTrue(tab.width >= 56 * density && tab.height >= minimum)
                        assertEquals(bounds(labels.single { it.text.toString() == TYPING }).centerY(), bounds(tab).centerY())
                        assertEquals(12 * density, tab.paddingLeft.toFloat(), 1f)
                        val x = bounds(tab).exactCenterX()
                        assertEquals(centers.getOrPut(name) { x }, x, 0f)
                        assertEquals(name == selected, tab.isSelected)
                        if (tab.isSelected) {
                            val cap = (tab.background as InsetDrawable).drawable!!.bounds
                            assertEquals(34 * density, cap.height().toFloat(), 2f)
                            assertTrue(cap.width() >= tab.paint.measureText(name) + 24 * density)
                            assertEquals(1, tab.lineCount)
                        }
                    }
                    return@runOnMainSync
                }
                val capsule = visible.single { it.contentDescription == page } as ViewGroup
                val mic = capsule.children.filterIsInstance<TextView>().single()
                if (page == MIC) {
                    assertTrue(capsule.children.filterIsInstance<ImageView>().single().isShown)
                    val marks = visible.filter { it.contentDescription in MARKS }
                    assertEquals(MARKS, marks.map { it.contentDescription })
                    assertTrue(marks.all { it.isClickable && window.contains(bounds(it)) })
                    if (screenHeight < 700 * density) {
                        assertTrue("小螢幕標點鍵至少 36dp", marks.all { it.height >= 36 * density - 1 })
                    }
                }
                if (mic.isShown) assertEquals(1, mic.lineCount)
                val space = labels.single { it.isShown && it.text.toString() == "空白" }
                val action = (space.parent as ViewGroup).children.last()
                if (screenHeight < 700 * density) {
                    assertTrue(action.height <= 49 * density)
                }
                assertEquals(page == MIC, action.isEnabled)
                assertEquals(page == STOP, action.alpha < 1f)
                if (page == STOP) {
                    assertTrue(visible.none { it.contentDescription in MARKS })
                    val wave = visible.filterIsInstance<WaveformView>().single()
                    assertTrue(bounds(wave).right <= bounds(mic).left)
                    assertTrue(inkBounds(wave, mic.currentTextColor).height() > 10 * density)
                    assertTrue(mic.layout.getEllipsisCount(0) == 0)
                    assertTrue(mic.width >= mic.paint.measureText(STOP) + mic.compoundPaddingLeft + mic.compoundPaddingRight)
                    val time = labels.single { it.isShown && it.text.startsWith("●") }
                    val hint = labels.single { it.isShown && it.text.toString() == "說完按「送出」" }
                    assertEquals(time.parent, hint.parent)
                    assertTrue(window.contains(bounds(time)))
                    val cancel = labels.single { it.isShown && it.text.toString() == CANCEL }
                    assertTrue(cancel.compoundDrawablesRelative.all { it == null })
                }
                val fill = ((mic.parent as View).background as GradientDrawable).color!!
                assertTrue(fill.defaultColor != fill.getColorForState(intArrayOf(android.R.attr.state_pressed), fill.defaultColor))
                val row = mic.parent.parent as ViewGroup
                val buttons = row.children.map {
                    assertTrue(it.isShown && it.alpha > 0f)
                    val visibleRect = Rect()
                    assertTrue(it.getLocalVisibleRect(visibleRect))
                    assertEquals(Rect(0, 0, it.width, it.height), visibleRect)
                    bounds(it)
                }.toList()
                assertEquals(4, buttons.size)
                assertEquals("句號", row.getChildAt(1).contentDescription)
                assertEquals(page == MIC, row.getChildAt(1).isEnabled)
                assertEquals(capsule, row.getChildAt(2))
                if (page == MIC) {
                    val left = row.getChildAt(0)
                    val right = row.getChildAt(3)
                    val period = row.getChildAt(1) as TextView
                    val comma = (left as ViewGroup).children.filterIsInstance<TextView>().single { it.isShown }
                    assertEquals("。", period.text.toString())
                    assertEquals("，", comma.text.toString())
                    assertEquals(comma.textSize, period.textSize, 0f)
                    assertEquals(comma.typeface, period.typeface)
                    val commaY = bounds(left).top + inkBounds(left, space.currentTextColor).exactCenterY()
                    val deleteY = bounds(right).top + inkBounds(right, space.currentTextColor).exactCenterY()
                    // 全形「，」字形本身偏下，與 iPhone 用同一字形；容許 3dp。
                    assertEquals("逗號與刪除筆畫中心", deleteY, commaY, 3 * density)
                }
                buttons.forEachIndexed { index, button ->
                    assertTrue("$button 超出 $window", window.contains(button))
                    assertTrue("$button 觸控區太小", button.width() >= minimum && button.height() >= minimum)
                    buttons.take(index).forEach { other ->
                        assertTrue("$button 與 $other 重疊", !Rect.intersects(button, other))
                    }
                }
            }
        }
        key(CANCEL).click()
        key(MIC)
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

    @Test
    fun adjacentKeysCommitOnBothSidesOfBoundary() {
        openKeyboard()
        key(TYPING).click()
        val q = key("q").visibleBounds
        val w = key("w").visibleBounds
        assertEquals(q.right, w.left)
        repeat(3) {
            // 每下間隔約等於快速打字（120ms）；UiAutomator 無間隔連點會被系統合併或吞掉
            device.click(q.right - 1, q.centerY()); SystemClock.sleep(120)
            device.click(w.left, w.centerY()); SystemClock.sleep(120)
        }
        waitUntil("連續點擊相鄰鍵的邊緣（q=$q w=$w 目前：${text()}）") { text() == "qwqwqw" }
    }

    @Test
    fun typingPageShowsTransientBannerOverTabs() {
        openKeyboard()
        key(TYPING).click()
        key("ABC")
        val banner = "沒有插入成功，回到輸入框後再點一次"
        fun renderBanner(text: String?) = instrumentation.runOnMainSync {
            WindowInspector.getGlobalWindowViews().filterIsInstance<ViewGroup>().flatMap { it.descendants }
                .filterIsInstance<SayItKeyboardView>().single { it.isShown }
                .render(KeyboardUiState(mode = KeyboardMode.TYPING, transientBanner = text))
        }
        renderBanner(banner)
        assertTrue("打字頁要看得到暫時提示", device.wait(Until.hasObject(By.text(banner)), TIMEOUT_MS))
        renderBanner(null)
        assertTrue("提示消失後分頁要回來", device.wait(Until.hasObject(By.text("ABC")), TIMEOUT_MS))
        assertFalse(device.hasObject(By.text(banner)))
    }

    @Test
    fun landscapeTypingPageShowsAllRowsWithoutScrolling() {
        if (android.os.Build.VERSION.SDK_INT < 29) return
        device.setOrientationLeft()
        try {
            openKeyboard()
            key(TYPING).click()
            key("ABC")
            device.waitForIdle()
            instrumentation.runOnMainSync {
                val keyboard = WindowInspector.getGlobalWindowViews().filterIsInstance<ViewGroup>()
                    .flatMap { it.descendants }.filterIsInstance<SayItKeyboardView>().single { it.isShown }
                val rows = keyboard.descendants.filterIsInstance<ScrollView>().single()
                assertFalse("橫向時打字頁不該要捲動才看得到底列", rows.canScrollVertically(1))
            }
        } finally {
            device.setOrientationNatural()
            device.unfreezeRotation()
        }
    }

    @Test
    fun commaAndMarksCommitFullWidthPunctuation() {
        openKeyboard()
        (device.wait(Until.findObject(By.desc("逗號")), TIMEOUT_MS) ?: error("缺少逗號")).click()
        waitUntil("逗號應輸出全形") { text() == "，" }
        MARKS.forEach { key(it).click() }
        waitUntil("待命標點列逐字插入") { text() == "，？！、：；「」" }
    }

    @Test
    fun voiceCursorKeysTapAndRepeat() {
        openKeyboard()
        setText("abcdefghij", 5, 5)
        key("左移游標").click()
        waitUntil("左移一格") { selection() == (4 to 4) }
        key("右移游標").click()
        waitUntil("右移一格") { selection() == (5 to 5) }
        key("左移游標").click(750)
        waitUntil("長按連續左移") { selection().first <= 3 }
        val start = selection().first
        key("右移游標").click(750)
        waitUntil("長按連續右移") { selection().first >= start + 2 }
        assertEquals("abcdefghij", text())
    }

    @Test
    fun shortPeriodOnlyReplacesVoiceCommaOnce() {
        app.groqClient = GroqTranscriptionClient(FakeGroq.client.newBuilder().apply {
            interceptors().add(0) { chain ->
                val response = chain.proceed(chain.request())
                response.close()
                response.newBuilder().body("""{"text":"甲，"}""".toResponseBody("application/json".toMediaType())).build()
            }
        }.build())
        openKeyboard()
        for (prefix in listOf("", "，", ",")) {
            setText(prefix, prefix.length, prefix.length)
            key("句號").click()
            waitUntil("普通輸入只補句號") { text() == prefix + "。" }
        }
        setText("甲，乙", 2, 3)
        key("句號").click()
        waitUntil("保留選取前的逗號") { text() == "甲，。" }
        setText("", 0, 0)
        val hold = CountDownLatch(1)
        FakeGroq.holdResponse = hold
        key(MIC).click()
        awaitRun(1).emit(bytes(FakeGroq.B_BYTE))
        val disabled = key("句號")
        assertFalse(disabled.isEnabled)
        device.click(disabled.visibleCenter.x, disabled.visibleCenter.y)
        key(STOP).click()
        try {
            assertFalse(key("轉文字中").isEnabled)
            assertFalse(key("句號").isEnabled)
            assertEquals("", text())
        } finally {
            hold.countDown()
        }
        waitUntil("自動插入語音") { text() == "甲，" }
        key("句號").click()
        waitUntil("只替換語音尾逗號") { text() == "甲。" }
        key("句號").click()
        waitUntil("連按再插入") { text() == "甲。。" }
        key(MIC).click()
        awaitRun(2).emit(bytes(FakeGroq.B_BYTE))
        key(STOP).click()
        waitUntil("再插入帶尾逗號的語音") { text() == "甲。。甲，" }
        key("問號").click()
        waitUntil("標點列保留語音尾逗號") { text() == "甲。。甲，？" }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun periodPressSurvivesRenderOnlyWhileAvailable() {
        openKeyboard()
        instrumentation.runOnMainSync {
            val keyboard = WindowInspector.getGlobalWindowViews().filterIsInstance<ViewGroup>()
                .flatMap { it.descendants }.filterIsInstance<SayItKeyboardView>().single { it.isShown }
            val period = keyboard.descendants.single { it.contentDescription == "句號" }
            for (state in listOf(KeyboardUiState(consentPrompt = ConsentPrompt.GroqAudio),
                KeyboardUiState(sessionState = SessionState.Recording),
                KeyboardUiState(mode = KeyboardMode.TYPING), KeyboardUiState(sessionState = SessionState.Inserted))) {
                val now = SystemClock.uptimeMillis()
                val event = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, period.width / 2f, period.height / 2f, 0)
                period.dispatchTouchEvent(event)
                keyboard.render(state)
                assertEquals(state.sessionState == SessionState.Inserted,
                    keyboard.descendants.any { it.isShown && it.contentDescription in MARKS })
                keyboard.render(KeyboardUiState())
                assertEquals(state.sessionState == SessionState.Inserted, period.isPressed)
                event.action = MotionEvent.ACTION_UP
                period.dispatchTouchEvent(event)
                event.recycle()
            }
        }
        waitUntil("可用時重繪仍應輸出一次") { text() == "。" }
    }

    @Test
    fun periodPopupClearsTallestKeyAt700ms() {
        openKeyboard()
        val top = key(MIC).visibleBounds.top
        val toggle = key("語音").visibleBounds
        toggle.union(key(TYPING).visibleBounds)
        val key = key("句號").visibleBounds
        val density = app.resources.displayMetrics.density
        val cell = ceil(48 * density).toInt()
        val x = key.centerX()
        val down = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, x.toFloat(), key.exactCenterY(), 0)
        event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
        instrumentation.sendPointerSync(event)
        val path = "/sdcard/period-popup.png"
        val toggleVisible: Boolean
        try {
            SystemClock.sleep(700)
            assertEquals("", shell("screencap -p $path"))
            toggleVisible = device.hasObject(By.text("語音"))
        } finally {
            event.action = MotionEvent.ACTION_CANCEL
            instrumentation.sendPointerSync(event)
            event.recycle()
        }
        val image = ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("cat $path"))
            .use { requireNotNull(BitmapFactory.decodeStream(it)) }
        // 在字形上方掃描反白底，直接量截圖，避免拿定位公式驗自己。
        val sampleY = top - (cell * .8f).roundToInt()
        val light = KeyboardPalette.Light.primaryInk
        val dark = KeyboardPalette.Light.primary
        val start = (x downTo 0).first { closerTo(image.getPixel(it, sampleY), dark, light) } + 1
        val end = (start until image.width).first { closerTo(image.getPixel(it, sampleY), dark, light) }
        assertEquals(cell - 2f * (3 * density).roundToInt(), (end - start).toFloat(), 2f)
        val center = (start + end) / 2f
        val left = (center - cell / 2f).roundToInt()
        val right = left + 4 * cell
        assertTrue("浮層 [$left, $right] 超出畫面", left >= 0 && right <= image.width)
        assertTrue(closerTo(image.getPixel(left + 2, sampleY), dark, light))
        assertTrue(closerTo(image.getPixel(right - 3, sampleY), dark, light))
        if (x >= cell / 2f && x + 3.5f * cell <= image.width) {
            assertEquals("預選句號應對準原鍵", key.exactCenterX(), center, 4 * density)
        }
        // 從格縫的深色底往下量到外框，計入 1px 描邊。
        val seam = left + 2 * cell
        val mid = top - cell / 2
        assertEquals(KeyboardPalette.Light.primaryInk, image.getPixel(seam - cell * 7 / 4, mid))
        assertEquals(KeyboardPalette.Light.primary, image.getPixel(seam, mid))
        val bottom = (mid until key.bottom).first {
            closerTo(image.getPixel(seam, it), KeyboardPalette.Dark.function, dark)
        } + 1
        assertEquals(KeyboardPalette.Light.primary, image.getPixel(seam - cell * 3 / 2, bottom - (2 * density).roundToInt()))
        val popup = Rect(left, bottom - cell, right, bottom)
        assertFalse("候選列 $popup 蓋住模式切換 $toggle", toggleVisible && Rect.intersects(popup, toggle))
        val restored = this.key("語音").visibleBounds
        restored.union(this.key(TYPING).visibleBounds)
        assertEquals(toggle, restored)
        image.recycle()
        assertTrue("浮層淨空 ${(top - bottom) / density}dp", top - bottom >= 6 * density)
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun longPressReleasesOnceOrCancels() {
        openKeyboard()
        val key = key("句號").visibleBounds
        // 候選列以較高的麥克風膠囊定位，取樣列跟著膠囊上緣走。
        val row = key(MIC).visibleBounds.top - .8f * ceil(48 * app.resources.displayMetrics.density)
        val x = key.exactCenterX()
        val y = key.exactCenterY()
        val cell = ceil(48 * app.resources.displayMetrics.density)
        val menuLeft = (x - cell / 2).coerceIn(0f, device.displayWidth - 4 * cell)
        fun checkHighlight(expected: List<Int>) = instrumentation.runOnMainSync {
            val keyboard = WindowInspector.getGlobalWindowViews().filterIsInstance<ViewGroup>()
                .flatMap { it.descendants }.filterIsInstance<SayItKeyboardView>().single { it.isShown }
            // 用鍵盤當下的狀態重繪（與正式程式相同），驗證重繪不收掉候選列；
            // 若用預設狀態會改變版面、讓手指座標不再落在句號鍵上。
            val current = SayItKeyboardView::class.java.getDeclaredField("lastState")
                .apply { isAccessible = true }.get(keyboard) as KeyboardUiState
            assertTrue(keyboard.descendants.none { it.isShown && it.contentDescription in MARKS })
            keyboard.render(current)
            assertTrue(keyboard.descendants.none { it.isShown && it.contentDescription in MARKS })
            val xy = IntArray(2)
            keyboard.getLocationOnScreen(xy)
            val bitmap = Bitmap.createBitmap(keyboard.width, keyboard.height, Bitmap.Config.ARGB_8888)
            keyboard.draw(Canvas(bitmap))
            // 在各格左側取樣，避開文字和圓角。
            val selected = (0..3).filter {
                val pixel = bitmap.getPixel((menuLeft + (it + .14f) * cell).toInt() - xy[0],
                    row.toInt() - xy[1])
                closerTo(pixel, KeyboardPalette.Light.primaryInk, KeyboardPalette.Light.primary)
            }
            bitmap.recycle()
            assertEquals(expected, selected)
        }
        // 長按浮層與 MOVE 事件都可能晚一個影格才送到（系統會把 MOVE 攢到下一格）：最多再等 1 秒。
        fun expectHighlight(expected: List<Int>) {
            val deadline = SystemClock.uptimeMillis() + 1000
            while (true) {
                try { checkHighlight(expected); return } catch (e: AssertionError) {
                    if (SystemClock.uptimeMillis() > deadline) throw e
                    SystemClock.sleep(50)
                }
            }
        }
        fun hold(endX: Float, endY: Float, cancel: Boolean = false) {
            val down = SystemClock.uptimeMillis()
            fun touch(action: Int, px: Float, py: Float) {
                // 系統會依時間在前後兩個 MOVE 之間推算手指位置；手指從遠處瞬移時，
                // 推算點可能落在兩點中間。同位置連送兩次，推算點就等於目標點。
                repeat(if (action == MotionEvent.ACTION_MOVE) 2 else 1) {
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, px, py, 0)
                    event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                    instrumentation.sendPointerSync(event)
                    event.recycle()
                    if (action == MotionEvent.ACTION_MOVE) SystemClock.sleep(20)
                }
            }
            touch(MotionEvent.ACTION_DOWN, x, y)
            SystemClock.sleep(500)
            expectHighlight(listOf(0))
            touch(MotionEvent.ACTION_MOVE, menuLeft + 1.5f * cell, row)
            expectHighlight(listOf(1))
            touch(MotionEvent.ACTION_MOVE, key.right + cell, y)
            expectHighlight(emptyList())
            touch(MotionEvent.ACTION_MOVE, x, y)
            expectHighlight(listOf(0))
            touch(MotionEvent.ACTION_MOVE, endX, endY)
            touch(if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, endX, endY)
            device.waitForIdle()
            MARKS.forEach { assertTrue(key(it).isEnabled) }
        }
        hold(menuLeft + 1.5f * cell, row)
        assertEquals("？", text())
        hold(x, y)
        assertEquals("？。", text())
        hold(key.right + cell, y)
        hold(x, y, cancel = true)
        assertEquals(listOf("？", "。"), commits())
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun accessibilityPunctuationStopsDuringRecording() {
        openKeyboard()
        fun invokeActions(enabled: Boolean) = instrumentation.runOnMainSync {
            val period = WindowInspector.getGlobalWindowViews().filterIsInstance<ViewGroup>()
                .flatMap { it.descendants }.single { it.isShown && it.contentDescription == "句號" }
            val actions = period.createAccessibilityNodeInfo().actionList
            for (name in listOf("輸入問號", "輸入驚嘆號", "輸入頓號")) {
                val action = actions.single { it.label == name }
                assertEquals(enabled, period.performAccessibilityAction(action.id, null))
            }
        }
        invokeActions(true)
        waitUntil("無障礙動作各插入一次") { text() == "？！、" }
        key(MIC).click()
        key(STOP)
        invokeActions(false)
        key(CANCEL).click()
        key(MIC)
        assertEquals("？！、", text())
    }

    @Test
    fun measuredVoiceRowAtFourWidthsAndTwoFontScales() = instrumentation.runOnMainSync {
        val callbacks = Proxy.newProxyInstance(KeyboardCallbacks::class.java.classLoader,
            arrayOf(KeyboardCallbacks::class.java)) { _, _, _ -> null } as KeyboardCallbacks
        for (scale in listOf(1f, 1.3f)) {
            val context = app.createConfigurationContext(Configuration().apply { fontScale = scale })
            val density = context.resources.displayMetrics.density
            fun dp(n: Int) = (n * density).roundToInt()
            val keyboard = SayItKeyboardView(context, KeyboardPalette.Light, callbacks)
            val palette = if (scale == 1f) KeyboardPalette.Light else KeyboardPalette.Dark
            keyboard.updatePalette(palette)
            for (width in listOf(320, 360, 409, 768)) {
                for ((state, name) in listOf(SessionState.Idle to MIC, SessionState.Recording to STOP,
                    SessionState.Transcribing to "轉文字中", SessionState.Transcribing to "整理中",
                    SessionState.Inserted to MIC, SessionState.ReadyToInsert(false, "字") to MIC)) {
                    keyboard.render(KeyboardUiState(sessionState = state, isEnhancingPhase = name == "整理中"))
                    keyboard.measure(View.MeasureSpec.makeMeasureSpec(dp(width), View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(dp(400), View.MeasureSpec.AT_MOST))
                    keyboard.layout(0, 0, dp(width), keyboard.measuredHeight)
                    val capsule = keyboard.descendants.single { it.contentDescription == name } as ViewGroup
                    val row = capsule.parent as ViewGroup
                    val marks = keyboard.descendants.filterIsInstance<TextView>()
                        .filter { it.contentDescription in MARKS && it.visibility == View.VISIBLE }.toList()
                    assertEquals(if (name == MIC) MARKS else emptyList(), marks.map { it.contentDescription })
                    val clear = keyboard.descendants.filterIsInstance<TextView>().single { it.text == "全刪" }
                    val selectAll = keyboard.descendants.filterIsInstance<TextView>().single { it.text == "全選" }
                    assertEquals(name == MIC, clear.visibility == View.VISIBLE)
                    assertEquals(name == MIC, selectAll.visibility == View.VISIBLE)
                    if (name == MIC) {
                        assertEquals("？！、：；「」", marks.joinToString("") { it.text })
                        val buttons = marks + selectAll + clear
                        android.util.Log.i("SayItWidth", "${width}dp: ${buttons.map { it.width / density }}")
                        assertEquals(0, buttons.first().left)
                        assertEquals(row.width, clear.right)
                        buttons.zipWithNext().forEach { (a, b) -> assertTrue(a.right <= b.left) }
                        for (mark in buttons) {
                            assertEquals(if (mark !in marks) palette.functionInk else palette.ink, mark.currentTextColor)
                            val cap = (mark.background as InsetDrawable).drawable as GradientDrawable
                            assertEquals(if (mark !in marks) palette.function else palette.key, cap.color!!.defaultColor)
                            assertEquals(row.width / 9f, mark.width.toFloat(), 1f)
                            assertEquals(1, mark.lineCount)
                            assertEquals((mark.parent as View).height, mark.height)
                        }
                    }
                    val space = keyboard.descendants.filterIsInstance<TextView>().single { it.text.toString() == "空白" }
                    val footer = space.parent as ViewGroup
                    val bottom = footer.children.toList()
                    assertEquals(5, bottom.size)
                    assertEquals(listOf("切換輸入法", "左移游標", "右移游標"),
                        listOf(0, 1, 3).map { (bottom[it] as ImageView).contentDescription })
                    assertEquals(space, bottom[2])
                    assertEquals("換行", (bottom.last() as TextView).text.toString())
                    for (icon in listOf(bottom[1], bottom[3])) {
                        assertTrue(icon.isClickable && (icon as ImageView).drawable != null)
                        assertEquals((bottom[0] as ImageView).colorFilter, (icon as ImageView).colorFilter)
                    }
                    assertEquals(dp(54), bottom[0].width)
                    assertEquals(bottom[0].width, bottom[1].width)
                    assertEquals(bottom[0].width, bottom[3].width)
                    bottom.zipWithNext().forEach { (a, b) -> assertTrue(a.right <= b.left) }
                    for (button in bottom) {
                        val bounds = Rect(0, 0, button.width, button.height)
                        keyboard.offsetDescendantRectToMyCoords(button, bounds)
                        assertEquals(View.VISIBLE, button.visibility)
                        assertTrue(bounds.left >= 0 && bounds.right <= keyboard.width)
                        if (state == SessionState.Idle) assertTrue(bounds.top >= 0 && bounds.bottom <= keyboard.height)
                    }
                    assertEquals(1, space.lineCount)
                    assertTrue(space.width >= space.paint.measureText("空白") + space.compoundPaddingLeft + space.compoundPaddingRight)
                    val keys = row.children.toList()
                    assertEquals(4, keys.size)
                    assertEquals(name == MIC, keys[1].isEnabled)
                    assertEquals(name != MIC, keys[1].alpha < 1f)
                    keys.forEach { assertTrue(it.width >= 48 * density && it.height >= 48 * density) }
                    keys.zipWithNext().forEach { (left, right) -> assertEquals(dp(10), right.left - left.right) }
                    assertTrue(keys.last().right <= row.width)
                    assertEquals(keys.first().left.toFloat(), (row.width - keys.last().right).toFloat(), 1f)
                    assertEquals(minOf(dp(200), row.width - 3 * (keys.first().width + dp(10))), capsule.width)
                    val label = capsule.children.filterIsInstance<TextView>().single()
                    val textWidth = ceil(label.paint.measureText(label.text.toString())).toInt()
                    val available = capsule.width - capsule.paddingLeft - capsule.paddingRight
                    if (name == STOP) {
                        val wave = capsule.children.filterIsInstance<WaveformView>().single()
                        assertTrue(wave.barCount in 5..14)
                        assertTrue(wave.width >= (5 * wave.barCount - 2) * density)
                        assertEquals(dp(12), label.left - wave.right)
                        assertEquals(dp(14), capsule.paddingLeft)
                        assertEquals(dp(14), capsule.paddingRight)
                        assertEquals(STOP, label.text.toString())
                        assertEquals(View.VISIBLE, label.visibility)
                        val arrow = context.getDrawable(tw.jackle.sayit.R.drawable.ic_kb_send)!!
                        assertEquals(available - textWidth - dp(12) - dp(8) - arrow.intrinsicWidth >= 23 * density,
                            label.compoundDrawables[0] != null)
                    } else {
                        val icon = capsule.children.single { it.visibility == View.VISIBLE && (it is ImageView || it is ProgressBar) }
                        val fits = available >= icon.width + dp(8) + textWidth
                        assertEquals(if (fits) View.VISIBLE else View.GONE, label.visibility)
                        if (fits) assertTrue(icon.right <= label.left)
                        else assertEquals(capsule.width / 2f, (icon.left + icon.right) / 2f, 1f)
                    }
                    if (label.visibility == View.VISIBLE) {
                        assertEquals(1, label.lineCount)
                        assertEquals(0, label.layout.getEllipsisCount(0))
                        assertTrue(label.width >= textWidth + label.compoundPaddingLeft + label.compoundPaddingRight)
                        assertTrue(label.right <= capsule.width)
                    }
                }
            }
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

    // 同一句真的講兩次：兩句都要貼出來（#103 的第一版規則會刪掉一句，已撤回）
    @Test
    fun sentenceSaidTwiceIsInsertedTwice() {
        val twice = "今天下午三點開會。今天下午三點開會。"
        FakeGroq.fixedText = twice
        openKeyboard()
        setText("", 0, 0)
        // 16 個字錄 1.95 秒，是真人盡量講快的長度：Cheng & Xu（Interspeech 2009）量到四位台灣華語使用者
        // 盡量講快時平均每秒 9.3 個音節，16 個字約 1.72 秒，再加按鍵前後約 0.23 秒
        recordOnce(FakeGroq.B_BYTE, durationMs = 1_950)
        waitUntil("輸入框要有文字") { text().isNotEmpty() }
        assertEquals(twice, text())
        assertEquals(listOf(twice), commits())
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
        val density = app.resources.displayMetrics.density
        if (device.displayHeight < 700 * density) {
            assertTrue(device.displayHeight - key("語音").visibleBounds.top <= device.displayHeight * 0.4f + 14 * density)
        }
        if (device.displayHeight < 700 * density && android.os.Build.VERSION.SDK_INT >= 29) {
            instrumentation.runOnMainSync {
                val keyboard = WindowInspector.getGlobalWindowViews().filterIsInstance<ViewGroup>()
                    .flatMap { it.descendants }.filterIsInstance<SayItKeyboardView>().single { it.isShown }
                val rows = keyboard.descendants.filterIsInstance<ScrollView>().single()
                assertTrue("待插入列出現後仍能捲到底列", rows.canScrollVertically(1))
            }
        }
        assertEquals("hello world", text())
        assertEquals(emptyList<String>(), commits())
        insert.click()
        waitUntil("點了才插在新位置") { text() == "hellobravo world" }
        assertEquals(listOf("bravo"), commits())
    }

    // 關掉 AI 整理的人選字按麥克風：照舊聽寫，選取的字不送出去
    @Test
    fun selectionStaysLocalWhenEnhancementIsOff() {
        agreeToEdit()
        app.preferences.enhancementEnabled = false
        openKeyboard()
        setText("hello world", 0, 5)
        recordOnce(FakeGroq.B_BYTE)
        key(INSERT_PREFIX, prefix = true)
        assertEquals("hello world", text())
        assertEquals(0, FakeEnhancement.requests.size)
    }

    // 3. 選過「只轉文字」的人有選取時按麥克風：照舊聽寫，選取的字不被蓋掉
    @Test
    fun selectionNotOverwrittenByOrdinaryDictation() {
        app.preferences.setEnhancementConsent(EnhancementProvider.GROQ, false)
        openKeyboard()
        setText("hello world", 0, 5)
        recordOnce(FakeGroq.B_BYTE)
        key(INSERT_PREFIX, prefix = true)
        assertEquals("hello world", text())
        assertEquals(0 to 5, selection())
        assertEquals(emptyList<String>(), commits())
    }

    @Test
    fun clearOverOneBatchKeepsUndoAfterSelectionCallbacks() {
        openKeyboard()
        // 超過一批（10000 個 UTF-16）時要刪兩批；系統對每批的游標通知不能把復原清掉。
        val long = "首" + "甲".repeat(10_000)
        setText(long, long.length, long.length)
        key("全刪").click()
        waitUntil("全刪清空輸入框") { text().isEmpty() }
        SystemClock.sleep(800)
        key("復原").click()
        waitUntil("完整復原") { text() == long }
    }

    @Test
    fun clearAndUndoInComposeTextField() {
        shell("settings put secure show_ime_with_hard_keyboard 1")
        shell("ime enable $IME_ID")
        shell("ime set $IME_ID")
        waitUntil("SayIt 要成為目前輸入法") { shell("settings get secure default_input_method").trim() == IME_ID }
        val compose = ActivityScenario.launch(ComposeImeTestHostActivity::class.java)
        try {
            fun read(): String { var t = ""; compose.onActivity { t = it.value.text }; return t }
            for (value in listOf("甲😀乙", "首" + "甲".repeat(10_000))) {
                // 先點再填字：長文字鋪滿畫面時，點一下會把游標移到中間，全刪只刪游標前的字
                device.click(200, 400)
                key(MIC)
                compose.onActivity { it.setText(value) }
                device.waitForIdle()
                key("全刪").click()
                waitUntil("Compose 全刪清空（${value.length} 字）") { read().isEmpty() }
                SystemClock.sleep(800)
                key("復原").click()
                waitUntil("Compose 完整復原（${value.length} 字）") { read() == value }
            }
        } finally {
            compose.close()
        }
    }

    @Test
    fun clearAndUndoBeforeCursor() {
        openKeyboard()
        setText("甲😀乙", 4, 4)
        key("全刪").click()
        waitUntil("全刪清空輸入框") { text().isEmpty() }
        key("復原").click()
        waitUntil("完整復原") { text() == "甲😀乙" }
        setText("前後", 1, 1)
        key("全刪").click()
        key("復原")
        assertEquals("後", text())
        key("左引號").click()
        key("全刪")
        assertEquals("「後", text())
    }

    @Test
    fun clearUndoEndsOnMovementTypingRecordingAndDismissal() {
        openKeyboard()
        fun clear() {
            setText("前後", 1, 1)
            key("全刪").click()
            key("復原")
        }
        clear()
        host { it.editor.setSelection(1) }
        key("全刪")
        assertEquals("後", text())
        clear()
        key(TYPING).click()
        key("q").click()
        key("語音").click()
        key("全刪")
        assertEquals("q後", text())
        clear()
        key(MIC).click()
        key(STOP)
        assertFalse(device.hasObject(By.text("復原")))
        key(CANCEL).click()
        key("全刪")
        clear()
        host { it.hideKeyboard() }
        assertTrue(device.wait(Until.gone(By.desc(MIC)), TIMEOUT_MS))
        host { it.showKeyboard() }
        key("全刪")
    }

    @Test
    fun clearUndoExpiresAfterFiveSeconds() {
        openKeyboard()
        setText("甲", 1, 1)
        key("全刪").click()
        key("復原")
        Thread.sleep(4000)
        assertTrue(device.hasObject(By.text("復原")))
        assertTrue(device.wait(Until.hasObject(By.text("全刪")), 2000))
        assertEquals("", text())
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
        assertTrue("鍵盤要收起", device.wait(Until.gone(By.desc(STOP)), TIMEOUT_MS))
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

    @Test
    fun unauthorizedOpensKeySettingsAndKeepsRecording() {
        openKeyboard()
        FakeGroq.statusQueue += 401
        recordOnce(FakeGroq.B_BYTE)
        val title = key("需要更新 Groq 金鑰").visibleBounds
        MARKS.forEach { assertFalse(device.hasObject(By.desc(it))) }
        val detail = key("錄音已保留。更新金鑰後，回到鍵盤按「重送」。").visibleBounds
        val density = app.resources.displayMetrics.density
        assertEquals(6 * density, (detail.top - title.bottom).toFloat(), 1f)
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            instrumentation.runOnMainSync {
                val body = WindowInspector.getGlobalWindowViews().filterIsInstance<ViewGroup>()
                    .flatMap { it.descendants }.filterIsInstance<TextView>()
                    .single { it.isShown && it.text.startsWith("錄音已保留。") }
                assertEquals("說明頂端不應額外留白", 0, body.totalPaddingTop)
                val keyboard = WindowInspector.getGlobalWindowViews().filterIsInstance<ViewGroup>()
                    .flatMap { it.descendants }.filterIsInstance<SayItKeyboardView>().single { it.isShown }
                val labels = keyboard.descendants.filterIsInstance<TextView>().filter { it.isShown }
                val space = labels.single { it.text.toString() == "空白" }
                val action = (space.parent as ViewGroup).children.last() as TextView
                val primary = labels.single { it.text.toString() == "前往設定" }
                assertTrue(action.currentTextColor != primary.currentTextColor)
                val cap = (action.background as InsetDrawable).drawable as GradientDrawable
                assertTrue(cap.color!!.defaultColor != (primary.background as GradientDrawable).color!!.defaultColor)
                val card = body.parent as ViewGroup
                assertTrue(card.getChildAt(2).top - body.bottom in 0..(16 * density).toInt())
                assertTrue(card.getChildAt(2).bottom <= card.height - card.paddingBottom)
                assertTrue(body.layout.height <= body.height)
            }
        }
        if (device.displayHeight < 700 * density) {
            assertTrue(device.displayHeight - key("語音").visibleBounds.top <= device.displayHeight * 0.4f + 14 * density)
        }
        if (device.displayHeight >= 640 * density - 1) {
            assertTrue(device.displayHeight - key("語音").visibleBounds.top <= device.displayHeight * 0.45f)
        }
        key("放棄錄音")
        assertNull(device.findObject(By.text(RETRY)))
        key("前往設定").click()
        key("轉錄與整理")
        key("目前金鑰驗證失敗，請更換")
        assertNull(device.findObject(By.text("已設定")))
        key("驗證並儲存 Groq 金鑰")
        assertEquals(1, pcmCount())
        device.pressBack()
        device.waitForIdle()
        device.pressBack()
        device.waitForIdle()
        host { it.showKeyboard() }
        key(RETRY).click()
        key(INSERT_PREFIX, prefix = true)
        assertEquals(2, FakeGroq.uploadedPcm.size)
        assertArrayEquals(FakeGroq.uploadedPcm.first(), FakeGroq.uploadedPcm.last())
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

    // ── 選字後用說的改 ──

    private fun agreeToEdit() {
        app.preferences.enhancementEnabled = true
        app.preferences.setEnhancementConsent(EnhancementProvider.GROQ, true)
    }

    /** 舊版 App 只寫這一份同意記錄。 */
    private fun agreeWithEarlierText() {
        app.preferences.enhancementEnabled = true
        app.getSharedPreferences("sayit_preferences", android.content.Context.MODE_PRIVATE)
            .edit().putString("enhancement_consent_map", "groq").commit()
    }

    private fun say(instruction: String) {
        FakeGroq.fixedText = instruction
        val round = FakeRecorder.runs.size + 1
        key(MIC).click()
        awaitRun(round).emit(bytes(FakeGroq.B_BYTE))
        key(STOP).click()
    }

    @Test
    fun selectionIsReplacedAndCanBeRestored() {
        agreeToEdit()
        openKeyboard()
        FakeEnhancement.text = "Good morning, everyone"
        // 段首、段中、段尾；前後還有一樣的字，復原不能換錯地方
        for ((start, end) in listOf(0 to 2, 3 to 5, 6 to 8)) {
            setText("大家，大家，大家", start, end)
            key(MIC).click()
            key("說出要怎麼改（已選 2 個字）")
            key(CANCEL).click()
            say("翻成英文")
            val changed = "大家，大家，大家".replaceRange(start, end, "Good morning, everyone")
            waitUntil("選取的字要換成結果") { text() == changed }
            waitUntil("成功後錄音檔要清掉") { pcmCount() == 0 }
            key("復原").click()
            waitUntil("要換回原文") { text() == "大家，大家，大家" }
            key("全刪")
        }
        val request = org.json.JSONObject(FakeEnhancement.requests.last()).getJSONArray("messages")
        assertEquals("大家", request.getJSONObject(1).getString("content"))
        assertTrue(request.getJSONObject(0).getString("content").endsWith("<instruction>\n翻成英文\n</instruction>"))
        waitUntil("記錄要標明是修改，而且不存選取的字") {
            val record = app.recordStore.list(app.preferences.recordRetention, limit = 1).firstOrNull()
            record != null && record.isEdit && record.rawText == "翻成英文" && record.finalText == "Good morning, everyone"
        }
    }

    @Test
    fun editUndoEndsWhenCursorMovesOrTextIsTyped() {
        agreeToEdit()
        openKeyboard()
        for (change in listOf({ host { it.editor.setSelection(1) } }, { key("頓號").click() })) {
            setText("早安", 0, 2)
            say("翻成英文")
            key("復原")
            change()
            key("全刪")
        }
        assertEquals("Hello、", text())
    }

    @Test
    fun changedSelectionOrInputIsNeverReplacedAutomatically() {
        agreeToEdit()
        openKeyboard()
        val changes = listOf<(ImeTestHostActivity) -> Unit>(
            { it.editor.setSelection(3, 5) }, // 字一樣、位置不同
            { it.editor.setSelection(1) },
            { it.editor.text.replace(0, 2, "晚安"); it.editor.setSelection(0, 2) }, // 位置一樣、字不同
            { it.restartInput() }, // 同一網頁換到另一欄：位置、字、欄位屬性都一樣
            { it.composeElsewhere() }, // 輸入框還在組別的字，這時寫入會換掉那一段
        )
        for ((index, change) in changes.withIndex()) {
            setText("早安，早安", 0, 2)
            FakeEnhancement.hold = CountDownLatch(1)
            say("翻成英文")
            waitUntil("請求要送出") { FakeEnhancement.requests.size == index + 1 }
            key("正在修改選取的字…")
            host { change(it) }
            instrumentation.waitForIdleSync()
            val before = text()
            FakeEnhancement.hold!!.countDown()
            key(INSERT_PREFIX, prefix = true)
            assertEquals("第 $index 種", before, text())
            assertEquals(emptyList<String>(), commits())
            device.findObject(By.desc("放棄待插入文字")).click()
            key(MIC)
        }
    }

    // 輸入框還在組字時自己點插入：系統換掉的是組字那段，跟聽寫一樣。寫的位置不是選取處，
    // 所以要說看不到有沒有寫完、留著錄音，也不能拿原本選取的字來復原
    @Test
    fun manualInsertWhileComposingOffersNoRestoreAndKeepsRecording() {
        agreeToEdit()
        openKeyboard()
        // 組字範圍都是後面的「早安」；一次另外選了前面的字，一次只有游標停在組字中
        for ((start, end) in listOf(0 to 2, 5 to 5)) {
            setText("早安，早安", 0, 2)
            FakeEnhancement.bodies += ""
            say("翻成英文")
            key(RETRY).click()
            key(INSERT_PREFIX, prefix = true)
            host { it.editor.setSelection(start, end); it.composeElsewhere() }
            instrumentation.waitForIdleSync()
            tap(INSERT_PREFIX, prefix = true)
            key("看不到有沒有寫完，請先檢查；錄音還留著")
            assertEquals("早安，Hello", text())
            assertFalse(device.hasObject(By.text("復原")))
            assertEquals(1, pcmCount())
            device.findObject(By.desc("放棄待插入文字")).click()
            SystemClock.sleep(4_200) // 等提示消失，下一輪才不會看到上一輪的
        }
    }

    @Test
    fun failedEditKeepsSelectionAndRecordingThenRetryWaitsForTap() {
        agreeToEdit()
        openKeyboard()
        val failures = listOf(
            "" to "服務錯誤（HTTP 500）", FakeEnhancement.answer("Hel", "length") to "服務沒有寫完",
            FakeEnhancement.answer(" ") to "修改結果空白",
        )
        for ((body, reason) in failures) {
            setText("早安，大家", 0, 2)
            FakeEnhancement.bodies += body
            say("翻成英文")
            key("沒有修改")
            key("$reason。選取的字沒有變，可重送同一段錄音")
            assertEquals("早安，大家", text())
            assertEquals(emptyList<String>(), commits())
            assertEquals(1, pcmCount())
            key(RETRY).click()
            val insert = key(INSERT_PREFIX, prefix = true)
            assertEquals("早安，大家", text())
            insert.click()
            waitUntil("點了才換掉") { text() == "Hello，大家" }
            key("復原").click()
            waitUntil("手動換掉也能復原") { text() == "早安，大家" }
        }
    }

    @Test
    fun retryAfterTurningEnhancementOffSendsNothing() {
        agreeToEdit()
        openKeyboard()
        setText("早安，大家", 0, 2)
        FakeEnhancement.bodies += ""
        say("翻成英文")
        key("沒有修改")
        val refusals = listOf(
            { app.preferences.setEnhancementConsent(EnhancementProvider.GROQ, false) } to "沒有同意把選取的字交給 Groq",
            { app.preferences.enhancementEnabled = false } to "AI 整理已關閉",
        )
        for ((refuse, reason) in refusals) {
            refuse()
            key(RETRY).click()
            key("$reason。選取的字沒有變，可重送同一段錄音")
        }
        assertEquals(1, FakeEnhancement.requests.size)
        assertEquals("早安，大家", text())
        assertEquals(1, pcmCount())
    }

    @Test
    fun restoreLeavesTextAloneWhenAppRewroteIt() {
        agreeToEdit()
        openKeyboard()
        setText("早安", 0, 2)
        say("翻成英文")
        key("復原")
        // 多人共編或自動校正會換掉前面的字，游標位置不變
        host { it.editor.text.replace(0, 1, "J") }
        key("復原").click()
        key("內容已經變了，沒有復原")
        assertEquals("Jello", text())
        assertEquals(5 to 5, selection())
    }

    @Test
    fun partlyAcceptedResultKeepsRecordingAndOffersRestore() {
        agreeToEdit()
        openKeyboard()
        setText("早安，大家", 0, 2)
        host { it.editor.commitLimit = 3 }
        say("翻成英文")
        key("這個輸入框沒有收下全部內容")
        assertEquals("Hel，大家", text())
        assertEquals(1, pcmCount())
        host { it.editor.commitLimit = Int.MAX_VALUE }
        key("復原").click()
        waitUntil("只換掉寫進去的那幾個字") { text() == "早安，大家" }
        device.findObject(By.desc("放棄待插入文字")).click()

        setText("早安，大家", 0, 2)
        host { it.editor.commitLimit = 0 }
        say("翻成英文")
        // 系統對別的 App 的輸入框一律回「已送出」，拒收也不會回報失敗
        key("看不到有沒有寫完，請先檢查；錄音還留著")
        assertEquals("早安，大家", text())
        assertEquals(1, pcmCount())
        assertFalse(device.hasObject(By.text("復原")))
        device.findObject(By.desc("放棄待插入文字")).click()

        // 整段都寫進去了，只是讀不回來：不能說沒插入，不然再點一次就貼兩份
        SystemClock.sleep(4_200) // 等上一則相同的提示消失
        setText("早安，大家", 0, 2)
        host { it.editor.commitLimit = Int.MAX_VALUE; it.editor.textBeforeLimit = -1 }
        say("翻成英文")
        key("看不到有沒有寫完，請先檢查；錄音還留著")
        assertEquals("Hello，大家", text())
        assertEquals(1, pcmCount())
        assertFalse(device.hasObject(By.text("復原")))
        device.findObject(By.desc("放棄待插入文字")).click()

        // 寫完把游標移到最後的輸入框：後面的「，大家」不是剛寫的，不能讓復原刪掉
        SystemClock.sleep(4_200)
        setText("早安，大家", 0, 2)
        host { it.editor.textBeforeLimit = Int.MAX_VALUE; it.editor.jumpsToEndAfterCommit = true }
        say("翻成英文")
        key("看不到有沒有寫完，請先檢查；錄音還留著")
        assertEquals("Hello，大家", text())
        assertFalse(device.hasObject(By.text("復原")))
    }

    @Test
    fun selectionMovedWhileWritingIsNeverOverwritten() {
        agreeToEdit()
        openKeyboard()
        for (reads in 1..3) {
            setText("早安，晚安", 0, 2)
            FakeEnhancement.hold = CountDownLatch(1)
            say("翻成英文")
            waitUntil("請求要送出") { FakeEnhancement.requests.size == reads }
            instrumentation.waitForIdleSync()
            host {
                it.editor.selectionReadsBeforeChange = reads
                it.editor.changeSelection = { it.editor.setSelection(3, 5) }
            }
            FakeEnhancement.hold!!.countDown()
            key(INSERT_PREFIX, prefix = true)
            host { it.editor.changeSelection = null }
            assertEquals("第 $reads 次讀完改選", "早安，晚安", text())
            device.findObject(By.desc("放棄待插入文字")).click()
            key(MIC)
        }
    }

    @Test
    fun manualInsertKeepsRecordingUnlessEverythingIsWritten() {
        agreeToEdit()
        openKeyboard()
        fun readyToInsert() {
            setText("早安，大家", 0, 2)
            FakeEnhancement.bodies += ""
            say("翻成英文")
            key(RETRY).click()
            key(INSERT_PREFIX, prefix = true)
        }
        readyToInsert()
        setText("你好", 2, 2)
        host { it.editor.commitLimit = 3 }
        tap(INSERT_PREFIX, prefix = true)
        key("這個輸入框沒有收下全部內容")
        assertEquals("你好Hel", text())
        assertEquals(1, pcmCount())
        key("復原").click()
        waitUntil("只拿掉剛寫的") { text() == "你好" }
        host { it.editor.commitLimit = Int.MAX_VALUE; it.editor.selectedTextLimit = 1 }
        host { it.editor.setSelection(0, 2) }
        tap(INSERT_PREFIX, prefix = true)
        key("選太長，請選短一點")
        assertEquals("你好", text())
        assertEquals(1, pcmCount())
    }

    @Test
    fun incompleteSelectionIsNeverRecorded() {
        agreeToEdit()
        openKeyboard()
        setText("甲".repeat(5_000), 0, 5_000)
        for (limit in listOf(500, 0)) {
            host { it.editor.selectedTextLimit = limit }
            key(MIC).click()
            key("選太長，請選短一點")
            assertEquals(0, FakeRecorder.runs.size)
        }
        host { it.editor.selectedTextLimit = Int.MAX_VALUE; it.editor.setText("早😀安"); it.editor.setSelection(4, 0) }
        say("翻成英文")
        waitUntil("反向選取與表情符號都完整") { text() == "Hello" }
    }

    @Test
    fun missingServiceKeyIsReportedBeforeRecording() {
        agreeToEdit()
        app.preferences.setEnhancementConsent(EnhancementProvider.ANTHROPIC, true)
        app.preferences.enhancementProvider = EnhancementProvider.ANTHROPIC
        try {
            openKeyboard()
            setText("早安", 0, 2)
            key(MIC).click()
            key("尚未設定 ${EnhancementProvider.ANTHROPIC.displayName} 金鑰，不能修改選取的字")
            assertEquals(0, FakeRecorder.runs.size)
        } finally {
            app.preferences.followComputer()
        }
    }

    @Test
    fun passwordSelectionIsNeverSentToEnhancement() {
        agreeToEdit()
        openKeyboard()
        host { it.usePasswordInput() }
        setText("secret", 0, 6)
        key("全選").click()
        key("密碼欄不能全選")
        say("翻成英文")
        key(INSERT_PREFIX, prefix = true)
        assertEquals("secret", text())
        assertTrue(FakeEnhancement.requests.none { "secret" in it })
    }

    @Test
    fun selectAllReportsCountOnlyWhenEverythingIsSelected() {
        agreeToEdit()
        openKeyboard()
        setText("早安😀\n大家", 2, 2)
        key("全選").click()
        key("已選 6 個字")
        assertEquals(0 to 7, selection())
        say("翻成英文")
        waitUntil("整段換掉") { text() == "Hello" }

        host { it.editor.ignoresSelectAll = true }
        setText("早安大家", 0, 2)
        key("全選").click()
        key("這個輸入框不能全選")
        assertEquals("早安大家", text())
        SystemClock.sleep(4_200)
        setText("早安大家", 2, 4)
        host { it.editor.textBeforeLimit = -1 }
        key("全選").click()
        key("這個輸入框不能全選") // 看不到前文就不能說全選了
        host { it.editor.textBeforeLimit = Int.MAX_VALUE }

        // 剛改完還能復原時按全選：復原鍵要一起變回全刪，不然點「復原」會刪字
        setText("早安，大家", 0, 2)
        say("翻成英文")
        key("復原")
        key("全選").click()
        key("全刪")
        host { it.editor.ignoresSelectAll = false }
        SystemClock.sleep(4_200)
        setText("", 0, 0)
        key("全選").click()
        key("這個輸入框不能全選")
    }

    @Test
    fun earlierConsentIsAskedOnceBeforeSendingSelection() {
        agreeWithEarlierText()
        openKeyboard()
        // 沒選字的聽寫不會問；錄音中才選起來的字也不會被當成要修改的字
        setText("早安，大家", 0, 0)
        FakeEnhancement.text = "bravo"
        key(MIC).click()
        awaitRun(1).emit(bytes(FakeGroq.B_BYTE))
        host { it.editor.setSelection(0, 2) }
        key(STOP).click()
        key(INSERT_PREFIX, prefix = true)
        assertEquals("早安，大家", text())
        assertTrue(FakeEnhancement.requests.none { "早安" in it })
        device.findObject(By.desc("放棄待插入文字")).click()
        FakeEnhancement.reset()
        FakeRecorder.reset()

        setText("早安，大家", 0, 2)
        key(MIC).click()
        key("傳送選取的文字至 Groq？")
        assertEquals(0, FakeRecorder.runs.size)
        // 視窗開著時改選別的字：送出的只有按下當時選的，也不自動換掉後來選的
        host { it.editor.setSelection(3, 5) }
        tap("同意並繼續")
        awaitRun(1).emit(bytes(FakeGroq.B_BYTE))
        key(STOP).click()
        key(INSERT_PREFIX, prefix = true)
        assertEquals("早安，大家", text())
        assertTrue("大家" !in FakeEnhancement.requests.single() && "早安" in FakeEnhancement.requests.single())
        device.findObject(By.desc("放棄待插入文字")).click()

        setText("早安，大家", 0, 2)
        say("翻成英文")
        waitUntil("第二次不再問") { text() == "Hello，大家" }
    }

    @Test
    fun decliningSelectionKeepsOrdinaryDictationAndIsNotAskedAgain() {
        agreeWithEarlierText()
        openKeyboard()
        setText("早安", 0, 2)
        key(MIC).click()
        key("不同意").click()
        key(MIC).click()
        key("你沒有同意把選取的文字交給 Groq")
        assertFalse(device.hasObject(By.text("同意並繼續")))
        assertEquals("早安", text())
        assertEquals(0, FakeRecorder.runs.size)
        host { it.editor.setSelection(2) }
        FakeEnhancement.text = "bravo"
        recordOnce(FakeGroq.B_BYTE)
        waitUntil("沒選字的聽寫照常") { text() == "早安bravo" }
        assertTrue("一般整理照送、但不含選取的字", FakeEnhancement.requests.single().let { "bravo" in it && "早安" !in it })
    }

    @Test
    fun newConsentCoversSelectionAndTextOnlyMeansOrdinaryDictation() {
        app.preferences.enhancementEnabled = true
        openKeyboard()
        setText("早安", 0, 2)
        key(MIC).click()
        device.wait(Until.findObject(By.textContains("以及你選來修改的文字")), TIMEOUT_MS) ?: fail("同意文字要寫明選取的字")
        key("只轉文字").click()
        awaitRun(1).emit(bytes(FakeGroq.B_BYTE))
        key(STOP).click()
        key(INSERT_PREFIX, prefix = true)
        assertEquals("早安", text())
        assertEquals(0, FakeEnhancement.requests.size)
        device.findObject(By.desc("放棄待插入文字")).click()

        // 同意視窗開著時換成以前同意過的服務：「只轉文字」仍然算數，選取的字不送
        app.preferences.clearAllEnhancementConsents()
        key(MIC).click()
        key("只轉文字")
        app.vault.saveKey(EnhancementProvider.ANTHROPIC, TEST_KEY)
        app.preferences.setEnhancementConsent(EnhancementProvider.ANTHROPIC, true)
        app.preferences.enhancementProvider = EnhancementProvider.ANTHROPIC
        try {
            key("只轉文字").click()
            awaitRun(2).emit(bytes(FakeGroq.B_BYTE))
            key(STOP).click()
            key(INSERT_PREFIX, prefix = true)
            assertTrue(FakeEnhancement.requests.none { "早安" in it })
        } finally {
            app.preferences.followComputer()
            app.vault.deleteKey(EnhancementProvider.ANTHROPIC)
        }
        device.findObject(By.desc("放棄待插入文字")).click()

        app.preferences.clearAllEnhancementConsents()
        key(MIC).click()
        key("同意並繼續").click()
        awaitRun(3).emit(bytes(FakeGroq.B_BYTE))
        key(STOP).click()
        waitUntil("同意一次就能改") { text() == "Hello" }
    }

    @Test
    fun reopenedKeyboardShowsInstructionInsteadOfEditingOtherText() {
        agreeToEdit()
        openKeyboard()
        setText("早安", 0, 2)
        FakeGroq.fixedText = "翻成英文"
        key(MIC).click()
        awaitRun(1).emit(bytes(FakeGroq.B_BYTE))
        host { it.hideKeyboard() }
        waitUntil("錄音要留著") { pcmCount() == 1 }
        shell("ime disable $IME_ID")
        awaitImeServiceGone()
        shell("ime enable $IME_ID")
        shell("ime set $IME_ID")
        waitUntil("SayIt 要成為目前輸入法") { shell("settings get secure default_input_method").trim() == IME_ID }
        setText("別的字", 0, 3)
        host { it.showKeyboard() }
        key(RETRY).click()
        key("原本選的字已經不在，這是你說的指令")
        key("${INSERT_PREFIX}翻成英文")
        assertEquals("別的字", text())
        assertEquals(0, FakeEnhancement.requests.size)
    }

    @Test
    fun selectAllEditAndRestoreInComposeTextField() {
        agreeToEdit()
        shell("settings put secure show_ime_with_hard_keyboard 1")
        shell("ime enable $IME_ID")
        shell("ime set $IME_ID")
        waitUntil("SayIt 要成為目前輸入法") { shell("settings get secure default_input_method").trim() == IME_ID }
        val compose = ActivityScenario.launch(ComposeImeTestHostActivity::class.java)
        try {
            fun read(): String { var t = ""; compose.onActivity { t = it.value.text }; return t }
            device.click(200, 400)
            key(MIC)
            compose.onActivity { it.setText("早安😀大家") }
            device.waitForIdle()
            key("全選").click()
            key("已選 5 個字")
            say("翻成英文")
            waitUntil("Compose 整段換掉") { read() == "Hello" }
            waitUntil("寫入有確認，錄音要清掉") { pcmCount() == 0 }
            key("復原").click()
            waitUntil("Compose 換回原文") { read() == "早安😀大家" }
        } finally {
            compose.close()
        }
    }

    // ── helpers ──

    private fun recordOnce(fill: Byte, durationMs: Int = 100) {
        key(MIC).click()
        val run = awaitRun(1)
        run.emit(bytes(fill, durationMs))
        key(STOP).click()
    }

    private fun awaitRun(count: Int): FakeRecorder.Run {
        waitUntil("錄音器要開始第 $count 輪") { FakeRecorder.runs.size >= count }
        return FakeRecorder.runs[count - 1]
    }

    private fun key(text: String, prefix: Boolean = false): UiObject2 {
        val selector = when {
            prefix -> By.textStartsWith(text)
            text in MARKS || text in listOf(MIC, STOP, "句號", "轉文字中", "左移游標", "右移游標") -> By.desc(text)
            else -> By.text(text)
        }
        return device.wait(Until.findObject(selector), TIMEOUT_MS)
            ?: fail("找不到鍵盤上的「$text」\n${windowDump()}") as Nothing
    }

    /** 選取變動的通知可能晚到，鍵盤會重畫按鈕；抓到舊按鈕時還沒點出去，重抓再點。 */
    private fun tap(text: String, prefix: Boolean = false) {
        repeat(5) {
            try {
                return key(text, prefix).click()
            } catch (_: StaleObjectException) {
            }
        }
        key(text, prefix).click()
    }

    /** 16 kHz、16 位元單聲道：每毫秒 32 個位元組。 */
    private fun bytes(fill: Byte, durationMs: Int = 100) = ByteArray(durationMs * 32) { fill }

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

        private val MARKS = listOf("問號", "驚嘆號", "頓號", "冒號", "分號", "左引號", "右引號")
        private const val MIC = "開始說話"
        private const val STOP = "送出"
        private const val CANCEL = "取消"
        private const val RETRY = "重送"
        private const val INSERT_PREFIX = "點此插入："
        private const val TYPING = "打字"
    }
}

/** 小數倍率下筆畫邊緣是混色像素：以「比較接近哪個色」判斷，不比對精確色值。 */
private fun closerTo(pixel: Int, target: Int, other: Int): Boolean {
    fun distance(a: Int, b: Int) = (0..2).sumOf { shift ->
        val d = ((a shr (shift * 8)) and 0xFF) - ((b shr (shift * 8)) and 0xFF)
        d * d
    }
    return distance(pixel, target) < distance(pixel, other)
}
