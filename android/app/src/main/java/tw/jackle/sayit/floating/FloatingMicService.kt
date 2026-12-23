package tw.jackle.sayit.floating

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod
import android.content.Intent
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Region
import android.graphics.RegionIterator
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import androidx.annotation.RequiresApi
import tw.jackle.sayit.MainActivity
import tw.jackle.sayit.SayItApplication
import tw.jackle.sayit.core.session.RecordingEndReason
import tw.jackle.sayit.core.session.SessionState
import tw.jackle.sayit.core.storage.EnvironmentIssue
import tw.jackle.sayit.core.storage.ImeEnvironmentHelper
import tw.jackle.sayit.floating.FloatingChip.Kind
import tw.jackle.sayit.ime.KeyboardPalette

@RequiresApi(33)
class FloatingMicService : AccessibilityService() {
    private val app get() = application as SayItApplication
    private val recording get() = app.floating
    private val manager by lazy { getSystemService(WindowManager::class.java)!! }
    private val params = overlay()
    private val chipParams = overlay().apply { flags = flags or LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH }
    private fun overlay() = LayoutParams(
        LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            LayoutParams.FLAG_HARDWARE_ACCELERATED, // 陰影與聲波動畫需要
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.LEFT
        fitInsetsTypes = 0
        setCanPlayMoveAnimation(false) // 變寬時不要先滑出螢幕右側
    }
    private var button: FloatingMicView? = null
    private var chip: FloatingChip? = null
    private val chipExpired = Runnable {
        recording.input.forgetUndo()
        if (chip?.kind == Kind.UNDO) updateChip() else showChip(null)
    }
    /** 到這時游標還沒到位：輸入框沒收下整段文字，或不回報游標，都不能復原。 */
    private val insertionTimeout = Runnable {
        recording.input.forgetUndo()
        if (button?.isIdle == true) showTip()
    }
    private val notes by lazy { getSharedPreferences("floating_position", MODE_PRIVATE) }
    private var keyboardTop = 0
    private var issue: String? = null
    private val handler = Handler(Looper.getMainLooper())
    private val tick = Runnable { refresh() }
    private val imeObserver = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) = refresh()
    }

    override fun onServiceConnected() {
        recording.refresh = ::refresh
        recording.level = { level -> handler.post { button?.updateLevel(level) } }
        contentResolver.registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.DEFAULT_INPUT_METHOD), false, imeObserver)
        refresh()
        if (recording.returnAfterEnabling) {
            recording.returnAfterEnabling = false
            // 系統設定頁疊在說明頁上面，要收掉才看得到
            openGuide(Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
    }

    override fun onCreateInputMethod(): InputMethod = object : InputMethod(this) {
        override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
            // 使用者可能跳過 App 的說明頁、直接在系統設定開服務：同意前不記輸入框類型與游標
            if (app.preferences.floatingMicConsent) {
                recording.input.change(attribute.inputType, attribute.initialSelStart, attribute.initialSelEnd)
            }
            refresh()
        }

        override fun onFinishInput() {
            recording.input.change(0, -1, -1)
            refresh()
        }

        override fun onUpdateSelection(oldStart: Int, oldEnd: Int, start: Int, end: Int, from: Int, to: Int) {
            if (!app.preferences.floatingMicConsent) return
            val couldUndo = recording.input.canUndo
            recording.input.select(start, end, composing = from in 0..<to)
            if (recording.input.canUndo != couldUndo) updateChip()
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) = refresh()
    override fun onInterrupt() = Unit

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refresh()
    }

    override fun onUnbind(intent: Intent): Boolean {
        contentResolver.unregisterContentObserver(imeObserver)
        recording.refresh = null
        recording.level = null
        recording.input.change(0, -1, -1)
        refresh()
        return super.onUnbind(intent)
    }

    private fun refresh() {
        handler.removeCallbacks(tick)
        val enabled = recording.refresh != null && app.preferences.floatingMicConsent
        val visible = recording.input.canShow(enabled, ImeEnvironmentHelper.isKeyboardSelected(this)) {
            val keyboard = windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            val area = Region()
            keyboard?.getRegionInScreen(area)
            keyboardTop = bodyTop(area)
            !area.isEmpty
        }
        val session = recording.session
        if (!visible) {
            button?.let { manager.removeViewImmediate(it) }
            button = null
            dismissChip()
            recording.hide(disabled = !enabled)
        }
        if ((session.state as? SessionState.ReadyToInsert)?.automatically == true) {
            session.insertResult { visible && insert(it) }
        }
        if (!visible) return
        val view = button ?: FloatingMicView(this, ::tap, recording::discard, ::openMenu, ::dismissChip, ::move)
        issue = if (session.canBegin || session.pendingDurationSeconds != null) recording.issue() else null
        view.render(recording, issue, KeyboardPalette.resolve(this, app.preferences.appearance))
        place(view)
        if (button == null) {
            button = view
            manager.addView(view, params)
        } else {
            manager.updateViewLayout(view, params)
        }
        updateChip()
        if (session.state == SessionState.Recording) handler.postDelayed(tick, 500)
    }

    /**
     * 鍵盤本體的上緣。鍵盤的範圍還包括上方冒出的提示泡泡，單手鍵盤底部也另有一條滿寬的導覽列。
     * 以面積最大的那塊當本體，跟它差不多寬的才算；跟著泡泡走，圖示會上下跳。
     */
    private fun bodyTop(area: Region): Int {
        val parts = buildList {
            val part = Rect()
            val iterator = RegionIterator(area)
            while (iterator.next(part)) add(Rect(part))
        }
        val body = parts.maxByOrNull { it.width() * it.height() } ?: return 0
        return parts.filter { it.width() >= body.width() * 0.9 }.minOf { it.top }
    }

    private fun screen(): Rect {
        val metrics = manager.currentWindowMetrics
        return Rect(metrics.bounds).apply {
            inset(metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()))
        }
    }

    private fun place(view: FloatingMicView) {
        val screen = screen()
        view.place(params, screen, keyboardTop)
        chip?.let {
            it.place(chipParams, screen, view.anchor)
            manager.updateViewLayout(it, chipParams)
        }
    }

    /** 「復原」跟著游標狀態出現和消失；其他小按鈕由各自的動作打開。 */
    private fun updateChip() {
        when {
            button?.isIdle != true -> dismissChip()
            recording.input.canUndo -> if (chip?.kind != Kind.UNDO) showChip(Kind.UNDO)
            chip?.kind == Kind.UNDO -> showTip()
        }
    }

    /** 長按看不出來，所以第一次用完後說一次。 */
    private fun showTip() {
        if (notes.getBoolean("hold_known", false)) return showChip(null)
        notes.edit().putBoolean("hold_known", true).apply()
        showChip(Kind.TIP)
    }

    private fun openMenu() {
        notes.edit().putBoolean("hold_known", true).apply()
        recording.input.forgetUndo()
        showChip(Kind.KEYBOARD)
    }

    private fun dismissChip() {
        recording.input.forgetUndo()
        showChip(null)
    }

    private fun showChip(kind: Kind?) {
        handler.removeCallbacks(chipExpired)
        handler.removeCallbacks(insertionTimeout)
        chip?.let { manager.removeViewImmediate(it) }
        chip = null
        val view = button ?: return
        if (kind == null) return
        val next = FloatingChip(this, kind, KeyboardPalette.resolve(this, app.preferences.appearance), { chipTapped(kind) }) {
            if (kind == Kind.KEYBOARD) handler.post { if (chip?.kind == Kind.KEYBOARD) showChip(null) }
        }
        next.place(chipParams, screen(), view.anchor)
        manager.addView(next, chipParams)
        chip = next
        val timeout = getSystemService(AccessibilityManager::class.java)
            .getRecommendedTimeoutMillis(kind.millis, AccessibilityManager.FLAG_CONTENT_CONTROLS)
        handler.postDelayed(chipExpired, timeout.toLong())
    }

    private fun chipTapped(kind: Kind) {
        val length = recording.input.takeUndo()
        showChip(null)
        when (kind) {
            Kind.UNDO -> {
                if (length > 0) inputMethod?.currentInputConnection?.deleteSurroundingText(length, 0)
                showTip()
            }
            Kind.KEYBOARD -> {
                val id = ImeEnvironmentHelper.IME_SERVICE_SUFFIX
                softKeyboardController.setInputMethodEnabled(id, true) // 只用浮動按鈕的人可能還沒開過
                if (!softKeyboardController.switchToInputMethod(id)) ImeEnvironmentHelper.showInputMethodPicker(this)
            }
            Kind.TIP -> Unit
        }
    }

    private fun move() {
        val view = button ?: return
        place(view)
        manager.updateViewLayout(view, params)
    }

    private fun tap() {
        dismissChip()
        refresh()
        if (button == null) return
        val session = recording.session
        when (session.state) {
            SessionState.Recording -> recording.stop(RecordingEndReason.USER_STOP)
            SessionState.Transcribing -> return
            is SessionState.ReadyToInsert -> session.insertResult(::insert)
            else -> when (issue) {
                null -> recording.startOrRetry()
                EnvironmentIssue.OFFLINE.title -> return
                else -> openGuide()
            }
        }
        refresh()
    }

    private fun openGuide(flags: Int = 0) = startActivity(Intent(this, MainActivity::class.java).apply {
        action = MainActivity.ACTION_FLOATING_MIC
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or flags)
    })

    private fun insert(text: String): Boolean {
        val connection = inputMethod?.currentInputConnection ?: return false
        recording.input.willInsert(text)
        connection.commitText(text, 1, null)
        handler.postDelayed(insertionTimeout, 500)
        return true
    }
}
