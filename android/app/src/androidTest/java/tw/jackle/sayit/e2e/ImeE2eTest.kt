package tw.jackle.sayit.e2e

import android.Manifest
import android.graphics.Bitmap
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
import androidx.core.graphics.ColorUtils
import androidx.core.view.children
import androidx.core.view.descendants
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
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
import tw.jackle.sayit.core.audio.AudioRecorder
import tw.jackle.sayit.core.text.EnhancementProvider
import tw.jackle.sayit.ime.WaveformView
import tw.jackle.sayit.ime.KeyboardPalette
import tw.jackle.sayit.ime.SayItKeyboardView
import tw.jackle.sayit.ime.KeyboardMode
import tw.jackle.sayit.ime.KeyboardUiState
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
        for (page in listOf(MIC, "q", "Q", "1", DELETE_WORD, STOP)) {
            when (page) {
                "q" -> key(TYPING).click()
                "Q" -> device.findObject(By.desc("Shift")).click()
                "1" -> key("123").click()
                DELETE_WORD -> key(FIX_TAB).click()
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
                    assertTrue("$page 總高超過四成：$window", screenHeight - window.top <= screenHeight * 0.4f)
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
                    assertEquals(when (page) { "1" -> 19; DELETE_WORD -> 8; else -> 1 }, marks.size)
                    for (mark in marks) {
                        val ink = inkBounds(mark, mark.currentTextColor)
                        assertEquals("${mark.text} 水平", mark.width / 2f, ink.exactCenterX(), 2 * density + 1) // +1：像素取整
                        assertEquals("${mark.text} 垂直", mark.height / 2f, ink.exactCenterY(), 2 * density + 1) // +1：像素取整
                    }
                    if (page == DELETE_WORD) {
                        val hint = labels.single { it.isShown && it.text.toString() == "先選取要改的字" }
                        assertTrue(!hint.isEnabled && hint.alpha == 1f)
                        val title = labels.single { it.isShown && it.text.toString() == RESPEAK }
                        assertTrue(!title.isEnabled && !title.isClickable)
                        assertTrue(title.compoundDrawablesRelative[0]!!.alpha < 255)
                        assertTrue(title.parent == hint.parent && (title.parent as View).alpha < 1f)
                        assertTrue(bounds(title).bottom <= bounds(hint).top)
                        // 主副標都要完整落在鍵帽可見範圍內（背景上下各內縮 3dp）
                        val cap = title.parent as View
                        assertTrue("主標頂端被裁", title.top >= 3 * density - 1)
                        assertTrue("副標底部被裁：${hint.bottom} > ${cap.height - 3 * density}", hint.bottom <= cap.height - 3 * density + 1)
                        // LinearLayout 空間不夠時會把最後一個子元件壓扁，邊界在框內但字被裁，所以也要比高度
                        val needTitle = maxOf(title.layout.height, 18 * density.toInt())
                        assertTrue("主標被壓扁：${title.height} < $needTitle（列高 ${cap.height}）", title.height >= needTitle)
                        assertTrue("副標被壓扁：${hint.height} < ${hint.layout.height}（列高 ${cap.height}，主標高 ${title.height} layout ${title.layout.height} min ${title.minHeight} icon ${title.compoundDrawablesRelative[0]!!.bounds.height()} top ${title.top} pad ${title.paddingTop}/${title.paddingBottom}，列 pad ${cap.paddingTop}/${cap.paddingBottom}）", hint.height >= hint.layout.height)
                        val titleX = bounds(title).left + inkBounds(title, title.currentTextColor).exactCenterX()
                        val hintX = bounds(hint).left + inkBounds(hint, hint.currentTextColor).exactCenterX()
                        assertEquals("重講主副標筆畫中心", titleX, hintX, 2 * density + 1) // +1：像素取整
                        assertTrue(hint.textSize >= 12 * density - 1)
                        assertTrue(labels.filter { it.isShown && it.text.toString() in listOf(DELETE_WORD, "游標", "刪除") }
                            .none { it.typeface?.isBold == true })
                        for (key in labels.filter { it.isShown && it.compoundDrawablesRelative.any { icon -> icon != null } }) {
                            val icon = key.compoundDrawablesRelative.filterNotNull().single()
                            val group = key.paint.measureText(key.text.toString()) + icon.bounds.width() + key.compoundDrawablePadding
                            assertEquals(5 * density, key.compoundDrawablePadding.toFloat(), 1f)
                            assertEquals(key.width / 2f, key.paddingLeft + group / 2, 2f)
                        }
                    }
                    val selected = when (page) {
                        "1" -> "123"
                        DELETE_WORD -> FIX_TAB
                        else -> "ABC"
                    }
                    for (name in listOf("ABC", "123", FIX_TAB)) {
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
                val mic = labels.single { it.isShown && it.text.toString() == page }
                assertTrue(mic.compoundDrawablesRelative[0] != null)
                if (page == MIC) {
                    val idleHint = labels.single { it.isShown && it.text.toString() == "說完再按送出" }
                    if (screenHeight < 700 * density) {
                        assertTrue((idleHint.parent as View).height <= 23 * density)
                    }
                }
                assertEquals(1, mic.lineCount)
                val space = labels.single { it.isShown && it.text.toString() == "空白" }
                val action = (space.parent as ViewGroup).getChildAt(2)
                if (screenHeight < 700 * density) {
                    assertTrue(action.height <= 49 * density)
                }
                assertEquals(page == MIC, action.isEnabled)
                assertEquals(page == STOP, action.alpha < 1f)
                if (page == STOP) {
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
                assertEquals(3, buttons.size)
                if (page == MIC) {
                    val left = row.getChildAt(0)
                    val right = row.getChildAt(2)
                    val commaY = bounds(left).top + inkBounds(left, space.currentTextColor).exactCenterY()
                    val deleteY = bounds(right).top + inkBounds(right, space.currentTextColor).exactCenterY()
                    assertEquals("逗號與刪除筆畫中心", deleteY, commaY, 2 * density)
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
    fun commaIconStillCommitsFullWidthPunctuation() {
        openKeyboard()
        (device.wait(Until.findObject(By.desc("逗號")), TIMEOUT_MS) ?: error("缺少逗號")).click()
        waitUntil("逗號應輸出全形") { text() == "，" }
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
        val density = app.resources.displayMetrics.density
        if (device.displayHeight < 700 * density) {
            assertTrue(device.displayHeight - key("語音").visibleBounds.top <= device.displayHeight * 0.4f)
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
        key("錄完後，點頂列取代選取文字")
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
        assertTrue(!key(TYPING).isEnabled && !key("語音").isEnabled)
        val action = device.findObject(By.text(java.util.regex.Pattern.compile("完成|換行|下一個")))
        assertTrue(!action.isEnabled)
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

    @Test
    fun unauthorizedOpensKeySettingsAndKeepsRecording() {
        openKeyboard()
        FakeGroq.statusQueue += 401
        recordOnce(FakeGroq.B_BYTE)
        val title = key("需要更新 Groq 金鑰").visibleBounds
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
                val action = (space.parent as ViewGroup).getChildAt(2) as TextView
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
            assertTrue(device.displayHeight - key("語音").visibleBounds.top <= device.displayHeight * 0.4f)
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

    @Test
    fun pendingRecordingExplainsWhySelectionCannotBeRespoken() {
        openKeyboard()
        FakeGroq.statusQueue += 503
        recordOnce(FakeGroq.B_BYTE)
        key(RETRY)
        setText("hello", 0, 5)
        openCorrectionPage()
        assertEquals(0 to 5, selection())
        assertTrue(!key(RESPEAK).isEnabled)
        key(RESPEAK).click()
        key(DELETE_WORD)
        key("請先重送或放棄錄音")
        assertNull(device.findObject(By.text("先選取要改的字")))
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

        private const val MIC = "開始說話"
        private const val STOP = "送出"
        private const val CANCEL = "取消"
        private const val RETRY = "重送"
        private const val INSERT_PREFIX = "點此插入："
        private const val TYPING = "打字"
        private const val FIX_TAB = "修正"
        private const val DELETE_WORD = "刪前一詞"
        private const val RESPEAK = "重講選取文字"
    }
}
