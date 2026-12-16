package tw.jackle.sayit.ime

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.ceil
import kotlin.math.roundToInt
import tw.jackle.sayit.R
import tw.jackle.sayit.ui.syncReminderText
import tw.jackle.sayit.core.session.RecordingSession
import tw.jackle.sayit.core.session.SessionFailure
import tw.jackle.sayit.core.session.SessionState
import tw.jackle.sayit.core.storage.EnvironmentIssue
import tw.jackle.sayit.core.text.EnhancementProvider

enum class KeyboardMode { VOICE, TYPING }
enum class TypingSubTab { ABC, SYMBOLS, FIX }

sealed class ConsentPrompt {
    data object GroqAudio : ConsentPrompt()
    data class Enhancement(val provider: EnhancementProvider, val model: String) : ConsentPrompt()
}

data class KeyboardUiState(
    val mode: KeyboardMode = KeyboardMode.VOICE,
    val typingTab: TypingSubTab = TypingSubTab.ABC,
    val shifted: Boolean = false,
    val sessionState: SessionState = SessionState.Idle,
    val elapsedSeconds: Int = 0,
    val pendingDurationSeconds: Int? = null,
    val environmentIssue: EnvironmentIssue? = null,
    val consentPrompt: ConsentPrompt? = null,
    val transientBanner: String? = null,
    val actionLabel: String = "換行",
    val hasSelection: Boolean = false,
    val isEnhancingPhase: Boolean = false,
) {
    val respeakHint: String?
        get() = when {
            pendingDurationSeconds != null -> "請先重送或放棄錄音"
            !hasSelection -> "先選取要改的字"
            else -> null
        }
}

interface KeyboardCallbacks {
    fun onRescan()
    fun onKeepPhoneKey(provider: EnhancementProvider)
    fun onToggleMode(mode: KeyboardMode)
    fun onSelectTypingTab(tab: TypingSubTab)
    fun onMicCapsuleTap()
    fun onCancelTap()
    fun onUpdateGroqKey()
    fun onRetryPendingTap()
    fun onDiscardPendingTap()
    fun onInsertPendingTap()
    fun onDiscardReadyTextTap()
    fun onConsentAccept(prompt: ConsentPrompt)
    fun onConsentDecline(prompt: ConsentPrompt)
    fun onConsentAudioOnly(provider: EnhancementProvider)
    fun onEnvironmentAction(issue: EnvironmentIssue)
    fun onPeriod()
    fun onCommitText(text: String)
    fun onBackspace()
    fun onDeletePreviousWord()
    fun onMoveCursor(delta: Int)
    fun onRespeakTap()
    fun onImeAction()
    fun onSwitchIme()
    fun onToggleShift()
}

/**
 * 原生 Android 雙模式鍵盤面板（語音頁 ＋ ABC／123／修正打字頁），
 * 色票、比例與操作語意對齊 SayIt iOS v2 鍵盤。
 */
class SayItKeyboardView(
    context: Context,
    private var palette: KeyboardPalette,
    private val callbacks: KeyboardCallbacks,
) : LinearLayout(context) {

    private val handler = Handler(Looper.getMainLooper())
    private var lastState = KeyboardUiState()

    private val touchSize = ceil(48 * resources.displayMetrics.density).toInt()

    // Header
    private val headerRow = LinearLayout(context)
    private val brandIcon = ImageView(context)
    private val recordingTime = TextView(context)
    private val statusLabel = TextView(context)
    private val readyBar = LinearLayout(context)
    private val readyInsertBtn = TextView(context)
    private val readyDismissBtn = ImageView(context)
    private val modeToggle = LinearLayout(context)
    private val voiceToggleBtn = TextView(context)
    private val typingToggleBtn = TextView(context)

    // Body container
    private val bodyFrame = FrameLayout(context)

    // Voice panel
    private val syncRow = LinearLayout(context)
    private val syncMessage = TextView(context)
    private val keepKey = TextView(context)
    private val voiceContainer = LinearLayout(context)
    private val hintRow = LinearLayout(context)
    private val voiceHintLabel = TextView(context)
    private val voiceMarks = listOf("？" to "問號", "！" to "驚嘆號", "、" to "頓號", "：" to "冒號", "；" to "分號")
        .map { (mark, name) ->
            TextView(context).apply {
                text = mark
                contentDescription = name
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 17f)
                setOnClickListener { callbacks.onCommitText(mark) }
            }
        }
    private val voiceMainRow = LinearLayout(context)
    private val leftRoundBtn = FrameLayout(context)
    private val commaIcon = ImageView(context)
    private val cancelLabel = TextView(context)
    private val period = ImageView(context)
    private val micIcon = ImageView(context)
    private val arrow = context.getDrawable(R.drawable.ic_kb_send)!!
    private val centerCapsule = LinearLayout(context)
    private val capsuleSpinner = ProgressBar(context, null, android.R.attr.progressBarStyleSmall)
    private val waveformView = WaveformView(context)
    private val capsuleText = TextView(context)
    private val rightRoundBtn = ImageView(context)
    private val cardContainer = LinearLayout(context)
    private val voiceBottomRow = LinearLayout(context)
    private val voiceGlobeBtn = iconKey(R.drawable.ic_kb_language, "切換輸入法")
    private val voiceLeft = iconKey(R.drawable.ic_kb_chevron_left, "左移游標")
    private val voiceRight = iconKey(R.drawable.ic_kb_chevron_right, "右移游標")
    private val voiceSpaceBtn = TextView(context)
    private val voiceReturnBtn = TextView(context)

    // Typing panel
    private val typingContainer = LinearLayout(context)
    private val typingTabRow = LinearLayout(context)
    private val typingKeysContainer = LinearLayout(context)

    private var candidates: LinearLayout? = null
    private val finger = PointF()
    private val periodBounds = Rect()
    private val showCandidates = Runnable {
        val key = periodBounds
        key.set(0, 0, period.width, period.height)
        offsetDescendantRectToMyCoords(period, key)
        val visible = Rect()
        if (!getLocalVisibleRect(visible)) return@Runnable cancelPeriod()
        val w = minOf(touchSize * punctuation.size, visible.width())
        // 膠囊和句號同層，以最高的膠囊為基準，上下都留出淨空。
        val gap = ceil(6 * resources.displayMetrics.density).toInt()
        val top = key.top + centerCapsule.top - period.top - gap
        val bottom = key.top + centerCapsule.bottom - period.top + gap
        val h = minOf(touchSize, maxOf(top - visible.top, visible.bottom - bottom))
        val x = (key.centerX() - w / (2 * punctuation.size)).coerceIn(visible.left, visible.right - w)
        val y = if (top - h >= visible.top) top - h else bottom
        val menu = LinearLayout(context)
        menu.background = rounded(KeyboardPalette.Light.primary, dp(10), KeyboardPalette.Dark.function, 1)
        menu.elevation = dp(6).toFloat()
        val inset = dp(3)
        for (mark in punctuation) {
            val item = if (mark == "。") ImageView(context).apply {
                setImageResource(R.drawable.ic_kb_period)
                scaleType = ImageView.ScaleType.CENTER
            } else TextView(context).apply {
                text = mark
                gravity = Gravity.CENTER
                textSize = 20f
                centerMark(mark)
            }
            item.background = rounded(Color.TRANSPARENT, dp(7))
            menu.addView(item, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { setMargins(inset, inset, inset, inset) })
        }
        menu.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
        menu.layout(x, y, x + w, y + h)
        overlay.add(menu)
        candidates = menu
        hintRow.visibility = INVISIBLE
        val toggle = Rect(0, 0, modeToggle.width, modeToggle.height)
        offsetDescendantRectToMyCoords(modeToggle, toggle)
        if (toggle.intersects(x, y, x + w, y + h)) modeToggle.visibility = INVISIBLE
        highlight(menu)
    }

    init {
        orientation = VERTICAL
        layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        setPadding(0, 0, 0, dp(24))
        ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
            val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            view.setPadding(0, 0, 0, maxOf(navBottom, dp(24)))
            insets
        }
        buildHeader()
        buildVoicePanel()
        buildTypingPanel()

        bodyFrame.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0)
        bodyFrame.addView(voiceContainer, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        bodyFrame.addView(typingContainer, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        syncRow.gravity = Gravity.CENTER_VERTICAL
        syncRow.setPadding(dp(10), dp(4), dp(10), dp(4))
        syncMessage.textSize = 13f
        syncMessage.minimumHeight = touchSize
        syncMessage.gravity = Gravity.CENTER_VERTICAL
        syncMessage.setOnClickListener { callbacks.onRescan() }
        syncRow.addView(syncMessage, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        keepKey.text = "保留手機上的金鑰"
        keepKey.textSize = 12f
        keepKey.gravity = Gravity.CENTER
        syncRow.addView(keepKey, LayoutParams(dp(88), touchSize))
        // 橫向或多出待插入／同步列時，保留觸控面積，超出的列可捲動。
        val rows = LinearLayout(context).apply {
            orientation = VERTICAL
            addView(headerRow)
            addView(readyBar)
            addView(syncRow)
            addView(bodyFrame)
        }
        addView(ScrollView(context).apply { addView(rows) }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        applyPalette(palette)
        render(lastState)
    }

    fun showSyncReminder(pending: Set<EnhancementProvider>?) {
        syncMessage.text = syncReminderText(pending)
        keepKey.setOnClickListener {
            PopupMenu(context, keepKey).apply {
                (pending ?: EnhancementProvider.entries).forEach { provider ->
                    menu.add(provider.displayName).setOnMenuItemClickListener {
                        callbacks.onKeepPhoneKey(provider)
                        true
                    }
                }
                show()
            }
        }
        render(lastState)
    }

    fun updatePalette(newPalette: KeyboardPalette) {
        if (palette == newPalette) return
        palette = newPalette
        applyPalette(newPalette)
        render(lastState)
    }

    fun updateWaveLevel(level: Double) {
        waveformView.updateLevel(level)
    }

    fun render(state: KeyboardUiState) {
        lastState = state
        renderHeader(state)
        syncRow.visibility = if (state.mode == KeyboardMode.VOICE && syncMessage.text.isNotEmpty()) VISIBLE else GONE
        if (state.mode == KeyboardMode.VOICE) {
            voiceContainer.visibility = VISIBLE
            typingContainer.visibility = GONE
            renderVoicePanel(state)
            val card = cardContainer.visibility == VISIBLE
            voiceReturnBtn.background = keyBackground(if (card) palette.function else palette.primary)
            voiceReturnBtn.setTextColor(if (card) palette.functionInk else palette.primaryInk)
        } else {
            voiceContainer.visibility = GONE
            typingContainer.visibility = VISIBLE
            renderTypingPanel(state)
        }
        if (!period.isEnabled || !period.isShown) cancelPeriod()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val available = width - voiceContainer.paddingLeft - voiceContainer.paddingRight
        val diameter = (available / 6).coerceIn(touchSize, dp(58))
        for (button in listOf(leftRoundBtn, period, rightRoundBtn)) {
            button.layoutParams.width = diameter
            button.layoutParams.height = diameter
        }
        val gap = (leftRoundBtn.layoutParams as LayoutParams).marginEnd
        val capsuleWidth = minOf(dp(200), available - 3 * (diameter + gap))
        centerCapsule.layoutParams.width = capsuleWidth
        fitCapsule(capsuleWidth - centerCapsule.paddingLeft - centerCapsule.paddingRight)
        val metrics = resources.displayMetrics
        val screen = metrics.heightPixels
        // 高度上限只用在直向；橫向時螢幕很矮，套四成會把下面幾排鍵擠到要捲動，維持原本高度。
        val landscape = metrics.widthPixels > screen
        val compact = !landscape && screen < 700 * metrics.density
        // 提示列平時是一排標點鍵，至少 36dp 才好按；小螢幕語音頁為此把上限放寬 14dp（使用者 2026-12-17 選「加高一點」）。
        val punctuationRoom = if (compact && typingContainer.visibility != VISIBLE) dp(14) else 0
        val limit = if (landscape) Int.MAX_VALUE / 2 else keyboardHeightLimit(screen, metrics.density) + punctuationRoom
        val minimumRow = ceil(44 * metrics.density).toInt()
        // 頂列、刪除與底列保持 48dp，先收掉提示列與留白，再縮其餘兩列。
        val hint = dp(36)
        val footer = if (compact) touchSize else touchSize + dp(6)
        voiceBottomRow.layoutParams.height = footer
        val minimum = if (typingContainer.visibility == VISIBLE) {
            2 * (minimumRow + touchSize)
        } else {
            hint + centerCapsule.layoutParams.height + footer
        }
        val body = (limit - paddingBottom - touchSize).coerceIn(minimum, 4 * touchSize + dp(30))
        // 長文卡片依內容量高，避免放大字體後把同意或重送操作擠出卡片。
        cardContainer.minimumHeight = body - footer - dp(4)
        bodyFrame.layoutParams.height = if (voiceContainer.visibility == VISIBLE && cardContainer.visibility == VISIBLE) {
            LayoutParams.WRAP_CONTENT
        } else {
            body
        }
        // 修正頁把刪除放在第二列，字母與符號頁則在第三列。
        if (typingContainer.visibility == VISIBLE) {
            val deleteRow = if (lastState.typingTab == TypingSubTab.FIX) 1 else 2
            for (i in listOf(deleteRow, 3)) {
                val params = typingKeysContainer.getChildAt(i).layoutParams as LayoutParams
                params.height = maxOf(touchSize, body / 4)
                params.weight = 0f
            }
        }
        hintRow.layoutParams.height = if (compact) hint else maxOf(hint, dp(30) + (body - 4 * touchSize) / 2)
        val spec = if (compact) MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST) else heightMeasureSpec
        super.onMeasure(widthMeasureSpec, spec)
    }

    private fun buildHeader() {
        headerRow.orientation = HORIZONTAL
        headerRow.gravity = Gravity.CENTER_VERTICAL
        headerRow.layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, touchSize)
        headerRow.setPadding(dp(12), 0, dp(10), 0)

        brandIcon.setImageResource(R.drawable.ic_kb_brand)
        brandIcon.scaleType = ImageView.ScaleType.FIT_CENTER
        brandIcon.clipToOutline = true
        brandIcon.layoutParams = LayoutParams(dp(28), dp(28))

        statusLabel.layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(8)
            marginEnd = dp(8)
        }
        recordingTime.textSize = 15f
        recordingTime.typeface = Typeface.DEFAULT_BOLD
        recordingTime.layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(10)
        }
        statusLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        statusLabel.setTypeface(null, Typeface.BOLD)
        statusLabel.maxLines = 1
        statusLabel.ellipsize = TextUtils.TruncateAt.END

        // 待插入文字獨佔一列，打字時仍可操作。
        readyBar.orientation = HORIZONTAL
        readyBar.gravity = Gravity.CENTER_VERTICAL
        readyBar.visibility = GONE
        readyBar.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, touchSize).apply {
            marginStart = dp(6)
            marginEnd = dp(8)
        }
        readyInsertBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        readyInsertBtn.setTypeface(null, Typeface.BOLD)
        readyInsertBtn.gravity = Gravity.CENTER_VERTICAL
        readyInsertBtn.maxLines = 1
        readyInsertBtn.ellipsize = TextUtils.TruncateAt.END
        readyInsertBtn.setPadding(dp(10), 0, 0, 0)
        readyInsertBtn.layoutParams = LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        readyInsertBtn.setOnClickListener { callbacks.onInsertPendingTap() }

        readyDismissBtn.setImageResource(R.drawable.ic_kb_close)
        readyDismissBtn.contentDescription = "放棄待插入文字"
        readyDismissBtn.scaleType = ImageView.ScaleType.CENTER
        readyDismissBtn.layoutParams = LayoutParams(touchSize, ViewGroup.LayoutParams.MATCH_PARENT)
        readyDismissBtn.setOnClickListener { callbacks.onDiscardReadyTextTap() }
        readyBar.addView(readyInsertBtn)
        readyBar.addView(readyDismissBtn)

        // Mode toggle capsule
        modeToggle.orientation = HORIZONTAL
        modeToggle.gravity = Gravity.CENTER_VERTICAL
        modeToggle.layoutParams = LayoutParams(2 * touchSize + 2 * dp(3), touchSize)

        voiceToggleBtn.text = "語音"
        voiceToggleBtn.gravity = Gravity.CENTER
        voiceToggleBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        voiceToggleBtn.layoutParams = LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        voiceToggleBtn.setOnClickListener { callbacks.onToggleMode(KeyboardMode.VOICE) }

        typingToggleBtn.text = "打字"
        typingToggleBtn.gravity = Gravity.CENTER
        typingToggleBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        typingToggleBtn.layoutParams = LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        typingToggleBtn.setOnClickListener { callbacks.onToggleMode(KeyboardMode.TYPING) }

        modeToggle.addView(voiceToggleBtn)
        modeToggle.addView(typingToggleBtn)

        headerRow.addView(brandIcon)
        headerRow.addView(statusLabel)
        headerRow.addView(typingTabRow)
        headerRow.addView(modeToggle)
    }

    private fun fitCapsule(width: Int) {
        val textWidth = ceil(capsuleText.paint.measureText(capsuleText.text.toString())).toInt()
        val gap = capsuleText.compoundDrawablePadding
        if (waveformView.visibility == VISIBLE) {
            val waveGap = (waveformView.layoutParams as LayoutParams).marginEnd
            val fit = recordingFit(width - textWidth - waveGap, arrow.intrinsicWidth + gap, resources.displayMetrics.density)
            waveformView.barCount = fit.bars
            val icon = if (fit.arrow) arrow else null
            if (capsuleText.compoundDrawables[0] !== icon) {
                capsuleText.setCompoundDrawablesWithIntrinsicBounds(icon, null, null, null)
            }
            capsuleText.visibility = VISIBLE
        } else {
            val icon = if (micIcon.visibility == VISIBLE) micIcon else capsuleSpinner
            val fits = fitsCaption(width, icon.layoutParams.width, gap, textWidth)
            capsuleText.visibility = if (fits) VISIBLE else GONE
            (icon.layoutParams as LayoutParams).marginEnd = if (fits) gap else 0
        }
    }

    private fun TextView.centerMark(label: String) {
        includeFontPadding = false
        val ink = Rect()
        paint.getTextBounds(label, 0, 1, ink)
        val dx = (paint.measureText(label) / 2 - ink.exactCenterX()).roundToInt()
        val dy = ((paint.ascent() + paint.descent()) / 2 - ink.exactCenterY()).roundToInt()
        setPadding(dx, dy, -dx, -dy)
    }

    private fun isOnPeriod() = finger.x >= 0 && finger.x < period.width && finger.y >= 0 && finger.y < period.height

    private fun highlight(menu: LinearLayout): String? {
        val mark = candidateAt(finger.x + periodBounds.left - menu.left, finger.y + periodBounds.top - menu.top,
            menu.width, menu.height, isOnPeriod())
        punctuation.forEachIndexed { index, symbol ->
            val item = menu.getChildAt(index)
            val selected = symbol == mark
            (item.background as GradientDrawable).setColor(if (selected) KeyboardPalette.Light.primaryInk else Color.TRANSPARENT)
            val ink = if (selected) KeyboardPalette.Light.primary else KeyboardPalette.Light.primaryInk
            if (item is ImageView) item.setColorFilter(ink) else (item as TextView).setTextColor(ink)
        }
        return mark
    }

    fun cancelPeriod() {
        modeToggle.visibility = VISIBLE
        if (hintRow.visibility == INVISIBLE) hintRow.visibility = VISIBLE
        handler.removeCallbacks(showCandidates)
        candidates?.let { overlay.remove(it) }
        candidates = null
        period.isPressed = false
        period.parent?.requestDisallowInterceptTouchEvent(false)
    }

    override fun onDetachedFromWindow() {
        cancelPeriod()
        super.onDetachedFromWindow()
    }

    private fun buildPeriod() {
        period.setImageResource(R.drawable.ic_kb_period)
        period.scaleType = ImageView.ScaleType.CENTER
        period.contentDescription = "句號"
        period.layoutParams = LayoutParams(0, 0).apply { marginEnd = dp(10) }
        period.setOnClickListener { if (period.isEnabled) callbacks.onPeriod() }
        for ((index, name) in listOf("問號", "驚嘆號", "頓號").withIndex()) {
            ViewCompat.addAccessibilityAction(period, "輸入$name") { view, _ ->
                if (view.isEnabled) callbacks.onCommitText(punctuation[index + 1])
                view.isEnabled
            }
        }
        period.setOnTouchListener { view, event ->
            finger.set(event.x, event.y)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    view.isPressed = true
                    view.parent.requestDisallowInterceptTouchEvent(true)
                    handler.postAtTime(showCandidates, event.downTime + 400)
                }
                MotionEvent.ACTION_MOVE -> candidates?.let { highlight(it) }
                MotionEvent.ACTION_CANCEL -> cancelPeriod()
                MotionEvent.ACTION_UP -> if (view.isPressed) {
                    val menu = candidates
                    val mark = menu?.let { highlight(it) }
                    cancelPeriod()
                    if (menu == null) {
                        if (isOnPeriod()) view.performClick()
                    } else if (mark != null) callbacks.onCommitText(mark)
                }
            }
            true
        }
    }

    private fun buildVoicePanel() {
        voiceContainer.orientation = VERTICAL
        voiceContainer.setPadding(dp(6), 0, dp(6), 0)

        // Hint line
        voiceHintLabel.gravity = Gravity.CENTER
        voiceHintLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
        voiceHintLabel.maxLines = 1
        voiceHintLabel.ellipsize = TextUtils.TruncateAt.END
        hintRow.apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0)
            addView(recordingTime)
            addView(voiceHintLabel)
            for (key in voiceMarks) addView(key, LayoutParams(touchSize, LayoutParams.MATCH_PARENT))
        }

        // Main capsule row
        voiceMainRow.orientation = HORIZONTAL
        voiceMainRow.gravity = Gravity.CENTER
        voiceMainRow.layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)

        commaIcon.setImageResource(R.drawable.ic_kb_comma)
        commaIcon.scaleType = ImageView.ScaleType.CENTER
        cancelLabel.gravity = Gravity.CENTER
        cancelLabel.text = "取消"
        cancelLabel.textSize = 14f
        cancelLabel.setTypeface(null, Typeface.BOLD)
        leftRoundBtn.addView(commaIcon)
        leftRoundBtn.addView(cancelLabel)
        leftRoundBtn.layoutParams = LayoutParams(0, 0).apply { marginEnd = dp(10) }
        leftRoundBtn.setOnClickListener {
            when (lastState.sessionState) {
                SessionState.Recording, SessionState.Transcribing -> callbacks.onCancelTap()
                else -> callbacks.onCommitText("，")
            }
        }

        buildPeriod()
        micIcon.setImageResource(R.drawable.ic_kb_mic)
        centerCapsule.orientation = HORIZONTAL
        centerCapsule.gravity = Gravity.CENTER
        centerCapsule.elevation = dp(3).toFloat()
        centerCapsule.layoutParams = LayoutParams(0, dp(70))
        centerCapsule.setOnClickListener { callbacks.onMicCapsuleTap() }

        capsuleSpinner.visibility = GONE
        capsuleSpinner.layoutParams = LayoutParams(dp(22), dp(22))
        waveformView.visibility = GONE
        waveformView.layoutParams = LayoutParams(0, dp(36), 1f).apply { marginEnd = dp(12) }
        capsuleText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        capsuleText.setTypeface(null, Typeface.BOLD)
        capsuleText.gravity = Gravity.CENTER
        capsuleText.compoundDrawablePadding = dp(8)
        capsuleText.isSingleLine = true
        centerCapsule.addView(micIcon, LayoutParams(micIcon.drawable.intrinsicWidth, micIcon.drawable.intrinsicHeight))
        centerCapsule.addView(capsuleSpinner)
        centerCapsule.addView(waveformView)
        centerCapsule.addView(capsuleText)

        rightRoundBtn.setImageResource(R.drawable.ic_kb_backspace)
        rightRoundBtn.contentDescription = "刪除"
        rightRoundBtn.scaleType = ImageView.ScaleType.CENTER
        rightRoundBtn.layoutParams = LayoutParams(0, 0).apply { marginStart = dp(10) }
        attachRepeatableClick(rightRoundBtn) { callbacks.onBackspace() }

        voiceMainRow.addView(leftRoundBtn)
        voiceMainRow.addView(period)
        voiceMainRow.addView(centerCapsule)
        voiceMainRow.addView(rightRoundBtn)

        // Overlay card container (consent / environment issue / pending retry / error)
        cardContainer.orientation = VERTICAL
        cardContainer.gravity = Gravity.CENTER_VERTICAL
        cardContainer.visibility = GONE
        cardContainer.setPadding(dp(14), dp(6), dp(14), dp(6))
        cardContainer.layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
            topMargin = dp(2)
            bottomMargin = dp(2)
        }

        // Bottom row
        voiceBottomRow.orientation = HORIZONTAL
        voiceBottomRow.gravity = Gravity.CENTER_VERTICAL
        voiceBottomRow.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, touchSize)

        for (key in listOf(voiceGlobeBtn, voiceLeft, voiceRight)) key.layoutParams.width = dp(54)
        voiceGlobeBtn.setOnClickListener { callbacks.onSwitchIme() }
        attachRepeatableClick(voiceLeft) { callbacks.onMoveCursor(-1) }
        attachRepeatableClick(voiceRight) { callbacks.onMoveCursor(1) }

        voiceSpaceBtn.text = "空白"
        voiceSpaceBtn.gravity = Gravity.CENTER
        voiceSpaceBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        voiceSpaceBtn.layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
        voiceSpaceBtn.setOnClickListener { callbacks.onCommitText(" ") }

        voiceReturnBtn.text = "換行"
        voiceReturnBtn.gravity = Gravity.CENTER
        voiceReturnBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        voiceReturnBtn.setTypeface(null, Typeface.BOLD)
        voiceReturnBtn.layoutParams = LayoutParams(dp(86), LayoutParams.MATCH_PARENT)
        voiceReturnBtn.setOnClickListener { callbacks.onImeAction() }

        voiceBottomRow.addView(voiceGlobeBtn)
        voiceBottomRow.addView(voiceLeft)
        voiceBottomRow.addView(voiceSpaceBtn)
        voiceBottomRow.addView(voiceRight)
        voiceBottomRow.addView(voiceReturnBtn)

        voiceContainer.addView(hintRow)
        voiceContainer.addView(voiceMainRow)
        voiceContainer.addView(cardContainer)
        voiceContainer.addView(voiceBottomRow)
    }

    private fun buildTypingPanel() {
        typingContainer.orientation = VERTICAL
        typingContainer.visibility = GONE
        typingContainer.setPadding(dp(6), 0, dp(6), 0)

        typingTabRow.orientation = HORIZONTAL
        typingTabRow.gravity = Gravity.CENTER_VERTICAL
        typingTabRow.layoutParams = LayoutParams(0, touchSize, 1f)

        typingKeysContainer.orientation = VERTICAL
        typingKeysContainer.layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)

        typingContainer.addView(typingKeysContainer)
    }

    private fun applyPalette(p: KeyboardPalette) {
        setBackgroundColor(p.panel)
        brandIcon.background = rounded(p.ink, dp(8))
        brandIcon.setColorFilter(p.panel)
        capsuleSpinner.indeterminateTintList = ColorStateList.valueOf(p.capsuleInk)
        capsuleText.compoundDrawableTintList = ColorStateList.valueOf(p.capsuleInk)
        recordingTime.setTextColor(p.recording)
        modeToggle.background = InsetDrawable(rounded(p.toggleTrack, dp(21), p.line, 1), 0, dp(4), 0, dp(4))
        modeToggle.setPadding(dp(3), 0, dp(3), 0)
        readyBar.background = rounded(p.capsule, dp(24))
        readyInsertBtn.setTextColor(p.capsuleInk)
        readyDismissBtn.setColorFilter(p.capsuleInk)

        syncRow.setBackgroundColor(p.warningBg)
        syncMessage.setTextColor(p.warning)
        keepKey.setTextColor(p.ink)
        voiceHintLabel.setTextColor(p.hint)
        leftRoundBtn.background = rounded(p.function, dp(29), p.line, 1)
        period.background = rounded(p.function, dp(29), p.line, 1)
        period.setColorFilter(p.functionInk)
        micIcon.setColorFilter(p.capsuleInk)
        commaIcon.setColorFilter(p.functionInk)
        cancelLabel.setTextColor(p.functionInk)
        rightRoundBtn.background = rounded(p.function, dp(29), p.line, 1)
        rightRoundBtn.setColorFilter(p.functionInk)
        for (key in listOf(voiceGlobeBtn, voiceLeft, voiceRight)) {
            key.background = keyBackground(p.function)
            key.setColorFilter(p.functionInk)
        }
        for (key in voiceMarks) {
            key.background = keyBackground(p.function)
            key.setTextColor(p.functionInk)
            key.centerMark(key.text.toString())
        }
        voiceSpaceBtn.background = keyBackground(p.key)
        voiceSpaceBtn.setTextColor(p.ink)
        cardContainer.background = rounded(p.card, dp(16), p.line, 1)
    }

    private fun renderHeader(state: KeyboardUiState) {
        // Toggle buttons
        val voiceSelected = state.mode == KeyboardMode.VOICE
        val busy = state.sessionState == SessionState.Recording || state.sessionState == SessionState.Transcribing
        modeToggle.alpha = if (busy) 0.55f else 1f
        voiceReturnBtn.isEnabled = !busy
        voiceReturnBtn.alpha = modeToggle.alpha
        commaIcon.visibility = if (busy) GONE else VISIBLE
        cancelLabel.visibility = if (busy) VISIBLE else GONE
        period.isEnabled = !busy && state.sessionState !is SessionState.Error
        period.alpha = if (period.isEnabled) 1f else 0.4f
        leftRoundBtn.contentDescription = if (busy) null else "逗號"
        for (button in listOf(voiceToggleBtn, typingToggleBtn)) {
            val selected = (button === voiceToggleBtn) == voiceSelected
            button.isEnabled = !busy
            button.isSelected = selected
            button.background = if (selected) InsetDrawable(rounded(palette.toggleThumb, dp(17)), 0, dp(7), 0, dp(7)) else null
            button.setTextColor(if (selected) palette.toggleOn else palette.toggleOff)
            button.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
        }
        // 打字頁平常顯示分頁；有暫時提示（例如插入失敗）時先讓提示蓋過分頁，提示消失再換回來。
        val showBanner = state.transientBanner != null
        typingTabRow.visibility = if (voiceSelected || showBanner) GONE else VISIBLE
        brandIcon.visibility = if (voiceSelected) VISIBLE else GONE
        statusLabel.visibility = if (voiceSelected || showBanner) VISIBLE else GONE
        val ready = state.sessionState as? SessionState.ReadyToInsert
        if (ready != null && !ready.automatically) {
            readyBar.visibility = VISIBLE
            readyInsertBtn.text = "點此插入：${ready.previewText}"
        } else {
            readyBar.visibility = GONE
        }
        statusLabel.setTextColor(if (state.transientBanner != null) palette.warning else palette.ink)
        statusLabel.text = state.transientBanner ?: "SayIt"
    }

    private fun renderVoicePanel(state: KeyboardUiState) {
        voiceReturnBtn.text = state.actionLabel

        // 同意卡優先，其次是失敗或待重送的錄音、環境提示、一般錄音操作。
        val consent = state.consentPrompt
        val issue = state.environmentIssue
        val errorState = state.sessionState as? SessionState.Error
        val pendingSec = state.pendingDurationSeconds

        if (consent != null) {
            showVoiceCard()
            renderConsentCard(consent)
            return
        }
        if (errorState != null) {
            showVoiceCard()
            val invalidKey = errorState.failure == SessionFailure.UNAUTHORIZED
            renderPendingOrErrorCard(
                titleText = if (invalidKey) "需要更新 Groq 金鑰" else "未能完成轉錄",
                bodyText = if (invalidKey) "錄音已保留。更新金鑰後，回到鍵盤按「重送」。" else errorState.detail,
                primary = when {
                    invalidKey -> cardButton("前往設定", true, callbacks::onUpdateGroqKey)
                    pendingSec != null -> cardButton("重送", true, callbacks::onRetryPendingTap)
                    else -> null
                },
            )
            return
        }
        if (pendingSec != null && state.sessionState == SessionState.Idle) {
            showVoiceCard()
            renderPendingOrErrorCard(
                titleText = RecordingSession.formatPendingTitle(pendingSec),
                bodyText = "錄音已保存在手機，可立即重送或放棄。",
                primary = cardButton("重送", true, callbacks::onRetryPendingTap),
            )
            return
        }
        if (issue != null && state.sessionState == SessionState.Idle) {
            showVoiceCard()
            renderIssueCard(issue)
            return
        }

        // Normal mic stage
        cardContainer.visibility = GONE
        hintRow.visibility = if (candidates == null) VISIBLE else INVISIBLE
        voiceHintLabel.visibility = if (period.isEnabled) GONE else VISIBLE
        for (key in voiceMarks) key.visibility = if (period.isEnabled) VISIBLE else GONE
        voiceMainRow.visibility = VISIBLE
        recordingTime.visibility = if (state.sessionState == SessionState.Recording) VISIBLE else GONE

        micIcon.visibility = GONE
        centerCapsule.isEnabled = state.sessionState != SessionState.Transcribing
        when (state.sessionState) {
            SessionState.Recording -> {
                recordingTime.text = "●  ${RecordingSession.formatRecordingTime(state.elapsedSeconds)}"
                voiceHintLabel.text = if (state.elapsedSeconds >= RecordingSession.COUNTDOWN_START_SECONDS) {
                    "滿 10 分鐘自動送出"
                } else {
                    "說完按「送出」"
                }
                centerCapsule.background = rounded(palette.recording, dp(35))
                capsuleSpinner.visibility = GONE
                waveformView.visibility = VISIBLE
                waveformView.setBarColor(palette.capsuleInk)
                waveformView.setAnimating(true)
                capsuleText.setTextColor(palette.capsuleInk)
                capsuleText.text = "送出"
                rightRoundBtn.isEnabled = false
                rightRoundBtn.alpha = 0.4f
            }
            SessionState.Transcribing -> {
                voiceHintLabel.text = if (state.isEnhancingPhase) "正在用 AI 整理文字…" else "正在將錄音送至 Groq 轉文字…"
                capsuleText.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, 0, 0)
                centerCapsule.background = rounded(palette.capsule, dp(35))
                capsuleSpinner.visibility = VISIBLE
                waveformView.visibility = GONE
                waveformView.setAnimating(false)
                capsuleText.setTextColor(palette.capsuleInk)
                capsuleText.text = if (state.isEnhancingPhase) "整理中…" else "轉文字中…"
                rightRoundBtn.isEnabled = false
                rightRoundBtn.alpha = 0.4f
            }
            else -> {
                centerCapsule.background = rounded(palette.capsule, dp(35))
                capsuleSpinner.visibility = GONE
                waveformView.visibility = GONE
                waveformView.setAnimating(false)
                capsuleText.setTextColor(palette.capsuleInk)
                micIcon.visibility = VISIBLE
                capsuleText.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, 0, 0)
                capsuleText.text = "開始說話"
                rightRoundBtn.isEnabled = true
                rightRoundBtn.alpha = 1f
            }
        }
        val inset = dp(if (state.sessionState == SessionState.Recording) 14 else 10)
        centerCapsule.setPadding(inset, 0, inset, 0)
        centerCapsule.contentDescription = capsuleText.text.toString().removeSuffix("…")
    }

    private fun showVoiceCard() {
        waveformView.setAnimating(false)
        hintRow.visibility = GONE
        voiceMainRow.visibility = GONE
        cardContainer.visibility = VISIBLE
        cardContainer.removeAllViews()
    }

    private fun renderConsentCard(prompt: ConsentPrompt) {
        val title = TextView(context).apply {
            text = when (prompt) {
                ConsentPrompt.GroqAudio -> "傳送錄音至 Groq 轉文字？"
                is ConsentPrompt.Enhancement -> "傳送文字至 ${prompt.provider.displayName} 整理？"
            }
            setTextColor(palette.cardInk)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            setTypeface(null, Typeface.BOLD)
        }
        val body = TextView(context).apply {
            text = when (prompt) {
                ConsentPrompt.GroqAudio -> "按「送出」或錄滿 10 分鐘時，錄音會直接送到你的 Groq 帳號轉文字；SayIt 沒有伺服器。之後隨時可在隱私設定撤回。"
                is ConsentPrompt.Enhancement -> "轉出的文字會送到你設定的 ${prompt.provider.displayName}（${prompt.model}）去贅字與校對；也可選擇「只轉文字、不整理」。"
            }
            setTextColor(palette.cardSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = dp(4)
            }
        }
        val actions = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.END
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, touchSize)
        }
        if (prompt is ConsentPrompt.Enhancement) {
            actions.addView(cardButton("只轉文字", primary = false) { callbacks.onConsentAudioOnly(prompt.provider) })
        } else {
            actions.addView(cardButton("取消", primary = false) { callbacks.onConsentDecline(prompt) })
        }
        actions.addView(cardButton("同意並繼續", primary = true) { callbacks.onConsentAccept(prompt) })
        cardContainer.addView(title)
        cardContainer.addView(body)
        cardContainer.addView(actions)
    }

    private fun renderIssueCard(issue: EnvironmentIssue) {
        val title = TextView(context).apply {
            text = issue.title
            setTextColor(palette.warning)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            setTypeface(null, Typeface.BOLD)
        }
        val body = TextView(context).apply {
            text = issue.detail
            setTextColor(palette.cardSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = dp(6)
            }
        }
        val actions = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.END
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, touchSize)
        }
        actions.addView(cardButton("切換打字", primary = false) { callbacks.onToggleMode(KeyboardMode.TYPING) })
        actions.addView(cardButton(issue.actionLabel, primary = true) { callbacks.onEnvironmentAction(issue) })
        cardContainer.addView(title)
        cardContainer.addView(body)
        cardContainer.addView(actions)
    }

    private fun renderPendingOrErrorCard(titleText: String, bodyText: String, primary: TextView?) {
        val title = TextView(context).apply {
            text = titleText
            setTextColor(palette.warning)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            setTypeface(null, Typeface.BOLD)
        }
        val body = TextView(context).apply {
            text = bodyText
            setTextColor(palette.cardSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
                bottomMargin = dp(8)
            }
        }
        val actions = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.END
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, touchSize)
        }
        actions.addView(cardButton("放棄錄音", primary = false) { callbacks.onDiscardPendingTap() })
        if (primary != null) actions.addView(primary)
        cardContainer.addView(title)
        cardContainer.addView(body)
        cardContainer.addView(actions)
    }

    private fun cardButton(label: String, primary: Boolean, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(14), 0, dp(14), 0)
            background = if (primary) rounded(palette.primary, dp(24)) else rounded(palette.function, dp(24))
            setTextColor(if (primary) palette.primaryInk else palette.functionInk)
            layoutParams = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, touchSize).apply {
                marginStart = dp(8)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun renderTypingPanel(state: KeyboardUiState) {
        typingTabRow.removeAllViews()
        val tabs = listOf(
            TypingSubTab.ABC to "ABC",
            TypingSubTab.SYMBOLS to "123",
            TypingSubTab.FIX to "修正",
        )
        for ((tab, title) in tabs) {
            val selected = state.typingTab == tab
            val btn = TextView(context).apply {
                text = title
                gravity = Gravity.CENTER
                setTypeface(null, Typeface.BOLD)
                isSelected = selected
                background = if (selected) InsetDrawable(rounded(palette.tabOn, dp(17)), 0, dp(7), 0, dp(7)) else null
                setPadding(dp(12), 0, dp(12), 0)
                setTextColor(if (selected) palette.tabInk else palette.tabOff)
                maxLines = 1
                setAutoSizeTextTypeUniformWithConfiguration(10, 14, 1, TypedValue.COMPLEX_UNIT_DIP)
                layoutParams = LayoutParams(dp(60), touchSize)
                setOnClickListener { callbacks.onSelectTypingTab(tab) }
            }
            typingTabRow.addView(btn)
        }

        typingKeysContainer.removeAllViews()
        when (state.typingTab) {
            TypingSubTab.ABC -> buildAbcKeys(state)
            TypingSubTab.SYMBOLS -> buildSymbolKeys(state)
            TypingSubTab.FIX -> buildFixKeys(state)
        }
    }

    private fun buildAbcKeys(state: KeyboardUiState) {
        val rows = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
        rows.forEachIndexed { rowIdx, letters ->
            val row = keyRow()
            if (rowIdx == 1) row.addView(View(context), LayoutParams(0, 0, 0.5f))
            if (rowIdx == 2) {
                row.addView(iconKey(R.drawable.ic_kb_shift, "Shift").apply {
                    layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1.6f)
                    isSelected = state.shifted
                    if (state.shifted) {
                        background = keyBackground(palette.primary)
                        setColorFilter(palette.primaryInk)
                    }
                    setOnClickListener { callbacks.onToggleShift() }
                })
            }
            for (ch in letters) {
                val display = if (state.shifted) ch.uppercase() else ch.toString()
                row.addView(makeKey(display, weight = 1f) { callbacks.onCommitText(display) })
            }
            if (rowIdx == 1) row.addView(View(context), LayoutParams(0, 0, 0.5f))
            if (rowIdx == 2) {
                val del = iconKey(R.drawable.ic_kb_backspace, "刪除")
                del.layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1.6f)
                attachRepeatableClick(del) { callbacks.onBackspace() }
                row.addView(del)
            }
            typingKeysContainer.addView(row)
        }
        typingKeysContainer.addView(buildTypingBottomRow(state, includePeriod = true))
    }

    private fun buildSymbolKeys(state: KeyboardUiState) {
        val row1 = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")
        val row2 = listOf("，", "。", "、", "？", "！", "：", "；", "「", "」", "…")
        val row3 = listOf("-", "/", "(", ")", "@", "#", "$", "\"", "'")

        val r1 = keyRow()
        row1.forEach { s -> r1.addView(makeKey(s, 1f) { callbacks.onCommitText(s) }) }
        typingKeysContainer.addView(r1)

        val r2 = keyRow()
        row2.forEach { s -> r2.addView(makeKey(s, 1f) { callbacks.onCommitText(s) }) }
        typingKeysContainer.addView(r2)

        val r3 = keyRow()
        row3.forEach { s -> r3.addView(makeKey(s, 1f) { callbacks.onCommitText(s) }) }
        val del = iconKey(R.drawable.ic_kb_backspace, "刪除")
        attachRepeatableClick(del) { callbacks.onBackspace() }
        r3.addView(del)
        typingKeysContainer.addView(r3)

        typingKeysContainer.addView(buildTypingBottomRow(state, includePeriod = false))
    }

    private fun buildFixKeys(state: KeyboardUiState) {
        // Row 1: Full-width punctuation
        val r1 = keyRow()
        listOf("，", "。", "、", "？", "！", "：", "「", "」").forEach { p ->
            r1.addView(makeKey(p, 1f) { callbacks.onCommitText(p) })
        }
        typingKeysContainer.addView(r1)

        // Row 2: Cursor & deletion
        val r2 = keyRow()
        val leftKey = makeKey("游標", 1.1f, isFunction = true) {}.apply {
            contentDescription = "左移游標"
            setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_kb_chevron_left, 0, 0, 0)
        }
        attachRepeatableClick(leftKey) { callbacks.onMoveCursor(-1) }
        val rightKey = makeKey("游標", 1.1f, isFunction = true) {}.apply {
            contentDescription = "右移游標"
            setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.ic_kb_chevron_right, 0)
        }
        attachRepeatableClick(rightKey) { callbacks.onMoveCursor(1) }
        val delWord = makeKey("刪前一詞", 1.2f, isFunction = true) { callbacks.onDeletePreviousWord() }
        val delChar = makeKey("刪除", 1.0f, isFunction = true) {}.apply {
            contentDescription = "刪除"
            setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_kb_backspace, 0, 0, 0)
        }
        attachRepeatableClick(delChar) { callbacks.onBackspace() }
        r2.addView(leftKey)
        r2.addView(rightKey)
        r2.addView(delWord)
        r2.addView(delChar)
        typingKeysContainer.addView(r2)

        // Row 3: Respeak selection（與 iOS 一致：只重講選取的字，錄完要點一下才取代）
        val r3 = keyRow()
        val hint = state.respeakHint
        val canRespeak = hint == null
        val respeakBtn = makeKey("重講選取文字", 1f, isPrimary = canRespeak, isFunction = !canRespeak) {}.apply {
            // 這列在小螢幕只有約 38dp 可見，麥克風縮成 18dp，主副標兩行才放得下。
            val mic = context.getDrawable(R.drawable.ic_kb_mic)!!.mutate().apply { setBounds(0, 0, dp(18), dp(18)) }
            setCompoundDrawablesRelative(mic, null, null, null)
            isEnabled = canRespeak
        }
        r3.orientation = VERTICAL
        r3.gravity = Gravity.CENTER
        r3.background = respeakBtn.background
        if (!canRespeak) {
            r3.alpha = 0.65f
            respeakBtn.compoundDrawablesRelative[0]!!.alpha = 180
        }
        respeakBtn.background = null
        respeakBtn.isClickable = false
        respeakBtn.includeFontPadding = false
        // 中文後備字型的行高比字面高很多，小螢幕這列只剩約 38dp，改用主字型行高才放得下主副標兩行。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) respeakBtn.isFallbackLineSpacing = false
        r3.setOnClickListener { callbacks.onRespeakTap() }
        r3.isEnabled = canRespeak
        r3.addView(respeakBtn, LayoutParams(LayoutParams.MATCH_PARENT, dp(18)))
        r3.addView(TextView(context).apply {
            text = hint ?: "錄完後，點頂列取代選取文字"
            textSize = 12f
            gravity = Gravity.CENTER
            includeFontPadding = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isFallbackLineSpacing = false
            setTextColor(respeakBtn.currentTextColor)
            isEnabled = canRespeak
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(1) })
        typingKeysContainer.addView(r3)

        for (key in listOf(leftKey, rightKey, delChar, respeakBtn)) {
            key.compoundDrawablePadding = dp(5)
            key.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                val icon = key.compoundDrawablesRelative.filterNotNull().single()
                val groupWidth = icon.bounds.width() + dp(5) + ceil(key.paint.measureText(key.text.toString())).toInt()
                val inset = maxOf(dp(2), (key.width - groupWidth) / 2)
                key.setPadding(inset, 0, inset, 0)
            }
        }
        typingKeysContainer.addView(buildTypingBottomRow(state, includePeriod = false))
    }

    private fun buildTypingBottomRow(state: KeyboardUiState, includePeriod: Boolean): LinearLayout {
        val row = keyRow()
        row.addView(iconKey(R.drawable.ic_kb_language, "切換輸入法").apply {
            layoutParams = LayoutParams(dp(54), LayoutParams.MATCH_PARENT)
            setOnClickListener { callbacks.onSwitchIme() }
        })
        row.addView(makeKey("空白", 1f) { callbacks.onCommitText(" ") })
        if (includePeriod) {
            row.addView(makeKey(".", 1.0f) { callbacks.onCommitText(".") }.apply {
                layoutParams = LayoutParams(touchSize, LayoutParams.MATCH_PARENT)
            })
        }
        row.addView(makeKey(state.actionLabel, 1f, isPrimary = true) { callbacks.onImeAction() }.apply {
            layoutParams = LayoutParams(dp(86), LayoutParams.MATCH_PARENT)
        })
        return row
    }

    private fun keyRow(): LinearLayout = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
    }

    private fun keyBackground(color: Int) =
        InsetDrawable(rounded(color, dp(8)), dp(1), dp(3), dp(1), dp(3))

    private fun iconKey(icon: Int, description: String) = ImageView(context).apply {
        layoutParams = LayoutParams(touchSize, LayoutParams.MATCH_PARENT)
        background = keyBackground(palette.function)
        scaleType = ImageView.ScaleType.CENTER
        setImageResource(icon)
        setColorFilter(palette.functionInk)
        contentDescription = description
    }

    private fun makeKey(
        label: String,
        weight: Float,
        isFunction: Boolean = false,
        isPrimary: Boolean = false,
        onClick: () -> Unit,
    ): TextView {
        return TextView(context).apply {
            text = label
            gravity = Gravity.CENTER
            textSize = when {
                label.length > 1 -> 13.5f
                !label.first().isLetterOrDigit() -> 21f
                else -> 18f
            }
            if (isPrimary) setTypeface(null, Typeface.BOLD)
            val bg = when {
                isPrimary -> palette.primary
                isFunction -> palette.function
                else -> palette.key
            }
            val fg = when {
                isPrimary -> palette.primaryInk
                isFunction -> palette.functionInk
                else -> palette.ink
            }
            background = keyBackground(bg)
            // 全形標點的字面留白不對稱，只移動筆畫，不改變鍵帽和輸出。
            if (label.length == 1 && !label.first().isLetterOrDigit()) {
                centerMark(label)
            }
            setTextColor(fg)
            compoundDrawableTintList = ColorStateList.valueOf(fg)
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight)
            setOnClickListener { onClick() }
        }
    }

    private fun attachRepeatableClick(view: View, action: () -> Unit) {
        view.setOnClickListener { action() }
        var repeatRunnable: Runnable? = null
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (!v.isEnabled) return@setOnTouchListener false
                    v.isPressed = true
                    action()
                    val r = object : Runnable {
                        override fun run() {
                            if (v.isPressed && v.isEnabled) {
                                action()
                                handler.postDelayed(this, 65L)
                            }
                        }
                    }
                    repeatRunnable = r
                    handler.postDelayed(r, 380L)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    repeatRunnable?.let { handler.removeCallbacks(it) }
                    repeatRunnable = null
                    true
                }
                else -> false
            }
        }
    }

    private fun rounded(fill: Int, radiusPx: Int, strokeColor: Int = 0, strokePx: Int = 0): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx.toFloat()
            val contrast = if (ColorUtils.calculateLuminance(fill) > 0.4) Color.BLACK else Color.WHITE
            color = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_pressed), intArrayOf()),
                intArrayOf(ColorUtils.blendARGB(fill, contrast, 0.24f), fill),
            )
            if (strokePx > 0) setStroke(strokePx, strokeColor)
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    companion object {
        internal fun keyboardHeightLimit(screenHeight: Int, density: Float): Int =
            screenHeight * (if (screenHeight < 700 * density) 40 else 45) / 100

        fun resolveActionLabel(imeOptions: Int): String {
            return when (imeOptions and EditorInfo.IME_MASK_ACTION) {
                EditorInfo.IME_ACTION_GO -> "前往"
                EditorInfo.IME_ACTION_SEARCH -> "搜尋"
                EditorInfo.IME_ACTION_SEND -> "傳送"
                EditorInfo.IME_ACTION_NEXT -> "下一個"
                EditorInfo.IME_ACTION_DONE -> "完成"
                EditorInfo.IME_ACTION_PREVIOUS -> "上一個"
                else -> "換行"
            }
        }
    }
}
