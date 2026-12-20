package tw.jackle.sayit.floating

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod
import android.content.Intent
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import androidx.annotation.RequiresApi
import tw.jackle.sayit.MainActivity
import tw.jackle.sayit.SayItApplication
import tw.jackle.sayit.core.session.RecordingEndReason
import tw.jackle.sayit.core.session.SessionState
import tw.jackle.sayit.core.storage.EnvironmentIssue
import tw.jackle.sayit.core.storage.ImeEnvironmentHelper
import tw.jackle.sayit.ime.KeyboardPalette

@RequiresApi(33)
class FloatingMicService : AccessibilityService() {
    private val app get() = application as SayItApplication
    private val recording get() = app.floating
    private val manager by lazy { getSystemService(WindowManager::class.java)!! }
    private val params = LayoutParams(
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
            recording.input.change(attribute.inputType, attribute.initialSelStart, attribute.initialSelEnd)
            refresh()
        }

        override fun onFinishInput() {
            recording.input.change(0, -1, -1)
            refresh()
        }

        override fun onUpdateSelection(oldStart: Int, oldEnd: Int, start: Int, end: Int, from: Int, to: Int) {
            recording.input.select(start, end)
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
            val bounds = Rect()
            keyboard?.getBoundsInScreen(bounds)
            keyboardTop = bounds.top
            !bounds.isEmpty
        }
        val session = recording.session
        if (!visible) {
            button?.let { manager.removeViewImmediate(it) }
            button = null
            recording.hide(disabled = !enabled)
        }
        if ((session.state as? SessionState.ReadyToInsert)?.automatically == true) {
            session.insertResult { visible && insert(it) }
        }
        if (!visible) return
        val view = button ?: FloatingMicView(this, ::tap, recording::discard, ::move)
        issue = if (session.canBegin || session.pendingDurationSeconds != null) recording.issue() else null
        view.render(recording, issue, KeyboardPalette.resolve(this, app.preferences.appearance))
        place(view)
        if (button == null) {
            button = view
            manager.addView(view, params)
        } else {
            manager.updateViewLayout(view, params)
        }
        if (session.state == SessionState.Recording) handler.postDelayed(tick, 500)
    }

    private fun place(view: FloatingMicView) {
        val metrics = manager.currentWindowMetrics
        val screen = Rect(metrics.bounds)
        screen.inset(metrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()))
        view.place(params, screen, keyboardTop)
    }

    private fun move() {
        val view = button ?: return
        place(view)
        manager.updateViewLayout(view, params)
    }

    private fun tap() {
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
        connection.commitText(text, 1, null)
        return true
    }
}
