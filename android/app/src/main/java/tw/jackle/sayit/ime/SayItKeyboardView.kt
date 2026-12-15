package tw.jackle.sayit.ime

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.PopupMenu
import android.widget.TextView
import tw.jackle.sayit.R
import tw.jackle.sayit.ui.syncReminderText
import tw.jackle.sayit.core.session.RecordingSession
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
)

interface KeyboardCallbacks {
    fun onRescan()
    fun onKeepPhoneKey(provider: EnhancementProvider)
    fun onToggleMode(mode: KeyboardMode)
    fun onSelectTypingTab(tab: TypingSubTab)
    fun onMicCapsuleTap()
    fun onCancelTap()
    fun onRetryPendingTap()
    fun onDiscardPendingTap()
    fun onInsertPendingTap()
    fun onDiscardReadyTextTap()
    fun onConsentAccept(prompt: ConsentPrompt)
    fun onConsentDecline(prompt: ConsentPrompt)
    fun onConsentAudioOnly(provider: EnhancementProvider)
    fun onEnvironmentAction(issue: EnvironmentIssue)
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

    // Header
    private val headerRow = LinearLayout(context)
    private val brandIcon = ImageView(context)
    private val statusChip = LinearLayout(context)
    private val recordingDot = View(context)
    private val statusLabel = TextView(context)
    private val readyBar = LinearLayout(context)
    private val readyInsertBtn = TextView(context)
    private val readyDismissBtn = TextView(context)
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
    private val voiceHintLabel = TextView(context)
    private val voiceMainRow = LinearLayout(context)
    private val leftRoundBtn = TextView(context)
    private val centerCapsule = LinearLayout(context)
    private val capsuleSpinner = ProgressBar(context, null, android.R.attr.progressBarStyleSmall)
    private val waveformView = WaveformView(context)
    private val capsuleText = TextView(context)
    private val rightRoundBtn = TextView(context)
    private val cardContainer = LinearLayout(context)
    private val voiceBottomRow = LinearLayout(context)
    private val voiceGlobeBtn = TextView(context)
    private val voiceSpaceBtn = TextView(context)
    private val voiceReturnBtn = TextView(context)

    // Typing panel
    private val typingContainer = LinearLayout(context)
    private val typingTabRow = LinearLayout(context)
    private val typingKeysContainer = LinearLayout(context)

    init {
        orientation = VERTICAL
        layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        setPadding(0, dp(4), 0, dp(36))
        ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
            val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            view.setPadding(0, dp(4), 0, maxOf(navBottom + dp(8), dp(36)))
            insets
        }
        buildHeader()
        buildVoicePanel()
        buildTypingPanel()

        bodyFrame.layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(224))
        bodyFrame.addView(voiceContainer, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        bodyFrame.addView(typingContainer, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(headerRow)
        syncRow.gravity = Gravity.CENTER_VERTICAL
        syncRow.setPadding(dp(10), dp(4), dp(10), dp(4))
        syncMessage.textSize = 13f
        syncMessage.setOnClickListener { callbacks.onRescan() }
        syncRow.addView(syncMessage, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        keepKey.text = "保留手機上的金鑰"
        keepKey.textSize = 12f
        keepKey.gravity = Gravity.CENTER
        syncRow.addView(keepKey, LayoutParams(dp(88), dp(48)))
        addView(syncRow)
        addView(bodyFrame)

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
        } else {
            voiceContainer.visibility = GONE
            typingContainer.visibility = VISIBLE
            renderTypingPanel(state)
        }
    }

    private fun buildHeader() {
        headerRow.orientation = HORIZONTAL
        headerRow.gravity = Gravity.CENTER_VERTICAL
        headerRow.layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46))
        headerRow.setPadding(dp(12), dp(2), dp(10), dp(2))

        brandIcon.setImageResource(R.drawable.keyboard_brand)
        brandIcon.scaleType = ImageView.ScaleType.CENTER_CROP
        brandIcon.clipToOutline = true
        brandIcon.layoutParams = LayoutParams(dp(28), dp(28))

        statusChip.orientation = HORIZONTAL
        statusChip.gravity = Gravity.CENTER_VERTICAL
        statusChip.setPadding(dp(8), dp(4), dp(8), dp(4))
        statusChip.layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(8)
            marginEnd = dp(8)
        }
        recordingDot.layoutParams = LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(6) }
        statusLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        statusLabel.maxLines = 1
        statusLabel.ellipsize = TextUtils.TruncateAt.END
        statusChip.addView(recordingDot)
        statusChip.addView(statusLabel)

        // Ready-to-insert bar
        readyBar.orientation = HORIZONTAL
        readyBar.gravity = Gravity.CENTER_VERTICAL
        readyBar.visibility = GONE
        readyBar.layoutParams = LayoutParams(0, dp(34), 1f).apply {
            marginStart = dp(6)
            marginEnd = dp(8)
        }
        readyInsertBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        readyInsertBtn.setTypeface(null, Typeface.BOLD)
        readyInsertBtn.gravity = Gravity.CENTER_VERTICAL
        readyInsertBtn.maxLines = 1
        readyInsertBtn.ellipsize = TextUtils.TruncateAt.END
        readyInsertBtn.setPadding(dp(12), 0, dp(8), 0)
        readyInsertBtn.layoutParams = LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        readyInsertBtn.setOnClickListener { callbacks.onInsertPendingTap() }

        readyDismissBtn.text = "✕"
        readyDismissBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        readyDismissBtn.gravity = Gravity.CENTER
        readyDismissBtn.layoutParams = LayoutParams(dp(34), ViewGroup.LayoutParams.MATCH_PARENT)
        readyDismissBtn.setOnClickListener { callbacks.onDiscardReadyTextTap() }
        readyBar.addView(readyInsertBtn)
        readyBar.addView(readyDismissBtn)

        // Mode toggle capsule
        modeToggle.orientation = HORIZONTAL
        modeToggle.gravity = Gravity.CENTER_VERTICAL
        modeToggle.setPadding(dp(3), dp(3), dp(3), dp(3))
        modeToggle.layoutParams = LayoutParams(dp(116), dp(36))

        voiceToggleBtn.text = "語音"
        voiceToggleBtn.gravity = Gravity.CENTER
        voiceToggleBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        voiceToggleBtn.setTypeface(null, Typeface.BOLD)
        voiceToggleBtn.layoutParams = LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        voiceToggleBtn.setOnClickListener { callbacks.onToggleMode(KeyboardMode.VOICE) }

        typingToggleBtn.text = "打字"
        typingToggleBtn.gravity = Gravity.CENTER
        typingToggleBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        typingToggleBtn.setTypeface(null, Typeface.BOLD)
        typingToggleBtn.layoutParams = LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        typingToggleBtn.setOnClickListener { callbacks.onToggleMode(KeyboardMode.TYPING) }

        modeToggle.addView(voiceToggleBtn)
        modeToggle.addView(typingToggleBtn)

        headerRow.addView(brandIcon)
        headerRow.addView(statusChip)
        headerRow.addView(readyBar)
        headerRow.addView(modeToggle)
    }

    private fun buildVoicePanel() {
        voiceContainer.orientation = VERTICAL
        voiceContainer.setPadding(dp(10), dp(4), dp(10), 0)

        // Hint line
        voiceHintLabel.gravity = Gravity.CENTER
        voiceHintLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
        voiceHintLabel.maxLines = 1
        voiceHintLabel.ellipsize = TextUtils.TruncateAt.END
        voiceHintLabel.layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34))

        // Main capsule row
        voiceMainRow.orientation = HORIZONTAL
        voiceMainRow.gravity = Gravity.CENTER
        voiceMainRow.layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(122))

        leftRoundBtn.gravity = Gravity.CENTER
        leftRoundBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        leftRoundBtn.setTypeface(null, Typeface.BOLD)
        leftRoundBtn.layoutParams = LayoutParams(dp(58), dp(58)).apply { marginEnd = dp(14) }
        leftRoundBtn.setOnClickListener {
            when (lastState.sessionState) {
                SessionState.Recording, SessionState.Transcribing -> callbacks.onCancelTap()
                else -> callbacks.onCommitText("，")
            }
        }

        centerCapsule.orientation = HORIZONTAL
        centerCapsule.gravity = Gravity.CENTER
        centerCapsule.setPadding(dp(18), 0, dp(18), 0)
        centerCapsule.layoutParams = LayoutParams(dp(208), dp(70))
        centerCapsule.setOnClickListener { callbacks.onMicCapsuleTap() }

        capsuleSpinner.visibility = GONE
        capsuleSpinner.layoutParams = LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(8) }
        waveformView.visibility = GONE
        waveformView.layoutParams = LayoutParams(dp(96), dp(36)).apply { marginEnd = dp(8) }
        capsuleText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        capsuleText.setTypeface(null, Typeface.BOLD)
        capsuleText.gravity = Gravity.CENTER
        centerCapsule.addView(capsuleSpinner)
        centerCapsule.addView(waveformView)
        centerCapsule.addView(capsuleText)

        rightRoundBtn.text = "⌫"
        rightRoundBtn.gravity = Gravity.CENTER
        rightRoundBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        rightRoundBtn.layoutParams = LayoutParams(dp(58), dp(58)).apply { marginStart = dp(14) }
        attachRepeatableClick(rightRoundBtn) { callbacks.onBackspace() }

        voiceMainRow.addView(leftRoundBtn)
        voiceMainRow.addView(centerCapsule)
        voiceMainRow.addView(rightRoundBtn)

        // Overlay card container (consent / environment issue / pending retry / error)
        cardContainer.orientation = VERTICAL
        cardContainer.visibility = GONE
        cardContainer.setPadding(dp(14), dp(10), dp(14), dp(10))
        cardContainer.layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(152)).apply {
            topMargin = dp(2)
            bottomMargin = dp(2)
        }

        // Bottom row
        voiceBottomRow.orientation = HORIZONTAL
        voiceBottomRow.gravity = Gravity.CENTER_VERTICAL
        voiceBottomRow.layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)).apply {
            topMargin = dp(4)
        }

        voiceGlobeBtn.text = "🌐"
        voiceGlobeBtn.gravity = Gravity.CENTER
        voiceGlobeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        voiceGlobeBtn.layoutParams = LayoutParams(dp(54), dp(44)).apply { marginEnd = dp(6) }
        voiceGlobeBtn.setOnClickListener { callbacks.onSwitchIme() }

        voiceSpaceBtn.text = "空白"
        voiceSpaceBtn.gravity = Gravity.CENTER
        voiceSpaceBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        voiceSpaceBtn.layoutParams = LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(6) }
        voiceSpaceBtn.setOnClickListener { callbacks.onCommitText(" ") }

        voiceReturnBtn.text = "換行"
        voiceReturnBtn.gravity = Gravity.CENTER
        voiceReturnBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        voiceReturnBtn.setTypeface(null, Typeface.BOLD)
        voiceReturnBtn.layoutParams = LayoutParams(dp(96), dp(44))
        voiceReturnBtn.setOnClickListener { callbacks.onImeAction() }

        voiceBottomRow.addView(voiceGlobeBtn)
        voiceBottomRow.addView(voiceSpaceBtn)
        voiceBottomRow.addView(voiceReturnBtn)

        voiceContainer.addView(voiceHintLabel)
        voiceContainer.addView(voiceMainRow)
        voiceContainer.addView(cardContainer)
        voiceContainer.addView(voiceBottomRow)
    }

    private fun buildTypingPanel() {
        typingContainer.orientation = VERTICAL
        typingContainer.visibility = GONE
        typingContainer.setPadding(dp(4), dp(2), dp(4), 0)

        typingTabRow.orientation = HORIZONTAL
        typingTabRow.gravity = Gravity.CENTER_VERTICAL
        typingTabRow.layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)).apply {
            bottomMargin = dp(4)
        }
        typingTabRow.setPadding(dp(6), 0, dp(6), 0)

        typingKeysContainer.orientation = VERTICAL
        typingKeysContainer.layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)

        typingContainer.addView(typingTabRow)
        typingContainer.addView(typingKeysContainer)
    }

    private fun applyPalette(p: KeyboardPalette) {
        setBackgroundColor(p.panel)
        brandIcon.background = rounded(p.card, dp(7), p.line, 1)
        recordingDot.background = rounded(p.recording, dp(4))
        modeToggle.background = rounded(p.toggleTrack, dp(18))
        readyBar.background = rounded(p.capsule, dp(17))
        readyInsertBtn.setTextColor(p.capsuleInk)
        readyDismissBtn.setTextColor(p.capsuleInk)

        syncRow.setBackgroundColor(p.warningBg)
        syncMessage.setTextColor(p.warning)
        keepKey.setTextColor(p.ink)
        voiceHintLabel.setTextColor(p.hint)
        leftRoundBtn.background = rounded(p.function, dp(29))
        leftRoundBtn.setTextColor(p.functionInk)
        rightRoundBtn.background = rounded(p.function, dp(29))
        rightRoundBtn.setTextColor(p.functionInk)
        voiceGlobeBtn.background = rounded(p.function, dp(10))
        voiceGlobeBtn.setTextColor(p.functionInk)
        voiceSpaceBtn.background = rounded(p.key, dp(10))
        voiceSpaceBtn.setTextColor(p.ink)
        voiceReturnBtn.background = rounded(p.primary, dp(10))
        voiceReturnBtn.setTextColor(p.primaryInk)
        cardContainer.background = rounded(p.card, dp(16), p.line, 1)
    }

    private fun renderHeader(state: KeyboardUiState) {
        // Toggle buttons
        val voiceSelected = state.mode == KeyboardMode.VOICE
        voiceToggleBtn.background = if (voiceSelected) rounded(palette.toggleThumb, dp(15)) else null
        voiceToggleBtn.setTextColor(if (voiceSelected) palette.toggleOn else palette.toggleOff)
        typingToggleBtn.background = if (!voiceSelected) rounded(palette.toggleThumb, dp(15)) else null
        typingToggleBtn.setTextColor(if (!voiceSelected) palette.toggleOn else palette.toggleOff)

        // Ready-to-insert bar takes header middle when manual insert pending
        val ready = state.sessionState as? SessionState.ReadyToInsert
        if (ready != null && !ready.automatically) {
            readyBar.visibility = VISIBLE
            statusChip.visibility = GONE
            readyInsertBtn.text = "點此插入：${ready.previewText}"
            return
        }

        readyBar.visibility = GONE
        statusChip.visibility = VISIBLE
        when {
            state.sessionState == SessionState.Recording -> {
                recordingDot.visibility = VISIBLE
                statusLabel.setTextColor(palette.recording)
                statusLabel.text = RecordingSession.formatRecordingTime(state.elapsedSeconds)
            }
            state.sessionState == SessionState.Transcribing -> {
                recordingDot.visibility = GONE
                statusLabel.setTextColor(palette.hint)
                statusLabel.text = if (state.isEnhancingPhase) "AI 整理中…" else "轉文字中…"
            }
            state.transientBanner != null -> {
                recordingDot.visibility = GONE
                statusLabel.setTextColor(palette.warning)
                statusLabel.text = state.transientBanner
            }
            state.sessionState == SessionState.Inserted -> {
                recordingDot.visibility = GONE
                statusLabel.setTextColor(palette.success)
                statusLabel.text = "已插入"
            }
            else -> {
                recordingDot.visibility = GONE
                statusLabel.setTextColor(palette.secondary)
                statusLabel.text = "SayIt"
            }
        }
    }

    private fun renderVoicePanel(state: KeyboardUiState) {
        voiceReturnBtn.text = state.actionLabel

        // Priority: Consent card > Environment issue > Pending/Error card > Normal mic stage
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
            renderPendingOrErrorCard(
                titleText = "未能完成轉錄",
                bodyText = errorState.detail,
                canRetry = pendingSec != null,
            )
            return
        }
        if (pendingSec != null && state.sessionState == SessionState.Idle) {
            showVoiceCard()
            renderPendingOrErrorCard(
                titleText = RecordingSession.formatPendingTitle(pendingSec),
                bodyText = "錄音已保存在手機，可立即重送或放棄。",
                canRetry = true,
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
        voiceHintLabel.visibility = VISIBLE
        voiceMainRow.visibility = VISIBLE

        when (state.sessionState) {
            SessionState.Recording -> {
                voiceHintLabel.text = if (state.elapsedSeconds >= RecordingSession.COUNTDOWN_START_SECONDS) {
                    "即將達 10 分鐘上限，時間到會自動送出"
                } else {
                    "說完點一下中間按鈕停止"
                }
                leftRoundBtn.text = "取消"
                leftRoundBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                centerCapsule.background = rounded(palette.recording, dp(35))
                capsuleSpinner.visibility = GONE
                waveformView.visibility = VISIBLE
                waveformView.setBarColor(palette.capsuleInk)
                waveformView.setAnimating(true)
                capsuleText.setTextColor(palette.capsuleInk)
                capsuleText.text = "停止"
                rightRoundBtn.isEnabled = false
                rightRoundBtn.alpha = 0.4f
            }
            SessionState.Transcribing -> {
                voiceHintLabel.text = if (state.isEnhancingPhase) "正在用 AI 整理文字…" else "正在將錄音送至 Groq 轉文字…"
                leftRoundBtn.text = "取消"
                leftRoundBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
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
                voiceHintLabel.text = if (state.sessionState == SessionState.Inserted) "已插入文字，可繼續說話" else "點一下開始說話"
                leftRoundBtn.text = "，"
                leftRoundBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
                centerCapsule.background = rounded(palette.capsule, dp(35))
                capsuleSpinner.visibility = GONE
                waveformView.visibility = GONE
                waveformView.setAnimating(false)
                capsuleText.setTextColor(palette.capsuleInk)
                capsuleText.text = "🎙 開始說話"
                rightRoundBtn.isEnabled = true
                rightRoundBtn.alpha = 1f
            }
        }
    }

    private fun showVoiceCard() {
        waveformView.setAnimating(false)
        voiceHintLabel.visibility = GONE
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
                ConsentPrompt.GroqAudio -> "按「停止」或錄滿 10 分鐘時，錄音會直接送到你的 Groq 帳號轉文字；SayIt 沒有伺服器。之後隨時可在隱私設定撤回。"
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
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(38))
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
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(38))
        }
        actions.addView(cardButton("切換打字", primary = false) { callbacks.onToggleMode(KeyboardMode.TYPING) })
        actions.addView(cardButton(issue.actionLabel, primary = true) { callbacks.onEnvironmentAction(issue) })
        cardContainer.addView(title)
        cardContainer.addView(body)
        cardContainer.addView(actions)
    }

    private fun renderPendingOrErrorCard(titleText: String, bodyText: String, canRetry: Boolean) {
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
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = dp(6)
            }
        }
        val actions = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.END
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(38))
        }
        actions.addView(cardButton("放棄錄音", primary = false) { callbacks.onDiscardPendingTap() })
        if (canRetry) {
            actions.addView(cardButton("重送", primary = true) { callbacks.onRetryPendingTap() })
        }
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
            background = if (primary) rounded(palette.primary, dp(18)) else rounded(palette.function, dp(18))
            setTextColor(if (primary) palette.primaryInk else palette.functionInk)
            layoutParams = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)).apply {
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
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(14), 0, dp(14), 0)
                background = if (selected) rounded(palette.tabOn, dp(14)) else null
                setTextColor(if (selected) palette.tabInk else palette.tabOff)
                layoutParams = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(28)).apply {
                    marginEnd = dp(6)
                }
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
            if (rowIdx == 1) row.setPadding(dp(14), 0, dp(14), 0)
            if (rowIdx == 2) {
                row.addView(makeKey(if (state.shifted) "⬆" else "⇧", weight = 1.4f, isFunction = !state.shifted, isPrimary = state.shifted) {
                    callbacks.onToggleShift()
                })
            }
            for (ch in letters) {
                val display = if (state.shifted) ch.uppercase() else ch.toString()
                row.addView(makeKey(display, weight = 1f) { callbacks.onCommitText(display) })
            }
            if (rowIdx == 2) {
                val del = makeKey("⌫", weight = 1.4f, isFunction = true) {}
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
        val del = makeKey("⌫", weight = 1.4f, isFunction = true) {}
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
        val leftKey = makeKey("◀ 游標", 1.1f, isFunction = true) {}
        attachRepeatableClick(leftKey) { callbacks.onMoveCursor(-1) }
        val rightKey = makeKey("游標 ▶", 1.1f, isFunction = true) {}
        attachRepeatableClick(rightKey) { callbacks.onMoveCursor(1) }
        val delWord = makeKey("刪前一詞", 1.2f, isFunction = true) { callbacks.onDeletePreviousWord() }
        val delChar = makeKey("⌫ 刪除", 1.0f, isFunction = true) {}
        attachRepeatableClick(delChar) { callbacks.onBackspace() }
        r2.addView(leftKey)
        r2.addView(rightKey)
        r2.addView(delWord)
        r2.addView(delChar)
        typingKeysContainer.addView(r2)

        // Row 3: Respeak selection（與 iOS 一致：只重講選取的字，錄完要點一下才取代）
        val r3 = keyRow()
        val canRespeak = state.hasSelection && state.pendingDurationSeconds == null
        val respeakLabel = if (canRespeak) "🎙 重講選取文字" else "🎙 先選取要改的字"
        val respeakBtn = makeKey(respeakLabel, 1f, isPrimary = canRespeak, isFunction = !canRespeak) {
            callbacks.onRespeakTap()
        }.apply {
            isEnabled = canRespeak
            alpha = if (canRespeak) 1f else 0.4f
        }
        r3.addView(respeakBtn)
        typingKeysContainer.addView(r3)

        typingKeysContainer.addView(buildTypingBottomRow(state, includePeriod = false))
    }

    private fun buildTypingBottomRow(state: KeyboardUiState, includePeriod: Boolean): LinearLayout {
        val row = keyRow()
        row.addView(makeKey("🌐", 1.2f, isFunction = true) { callbacks.onSwitchIme() })
        row.addView(makeKey("空白", if (includePeriod) 4.0f else 4.8f) { callbacks.onCommitText(" ") })
        if (includePeriod) {
            row.addView(makeKey(".", 1.0f) { callbacks.onCommitText(".") })
        }
        row.addView(makeKey(state.actionLabel, 2.0f, isPrimary = true) { callbacks.onImeAction() })
        return row
    }

    private fun keyRow(): LinearLayout = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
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
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (label.length > 2) 13.5f else 18f)
            if (isPrimary || label.length > 2) setTypeface(null, Typeface.BOLD)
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
            background = rounded(bg, dp(8))
            setTextColor(fg)
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight).apply {
                setMargins(dp(2), dp(3), dp(2), dp(3))
            }
            setOnClickListener { onClick() }
        }
    }

    private fun attachRepeatableClick(view: View, action: () -> Unit) {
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
            setColor(fill)
            if (strokePx > 0) setStroke(strokePx, strokeColor)
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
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
