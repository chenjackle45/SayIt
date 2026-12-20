package tw.jackle.sayit.floating

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import tw.jackle.sayit.R
import tw.jackle.sayit.core.session.SessionState
import tw.jackle.sayit.ime.KeyboardPalette
import kotlin.math.hypot
import kotlin.math.roundToInt

internal class FloatingMicView(
    context: Context,
    tap: () -> Unit,
    discard: () -> Unit,
    private val move: () -> Unit,
) : LinearLayout(context) {
    private val density = resources.displayMetrics.density
    private val size = (48 * density).roundToInt()
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val position = context.getSharedPreferences("floating_position", Context.MODE_PRIVATE)
    private var rightGap = position.getInt("right", (12 * density).roundToInt())
    private var above = position.getInt("above", (72 * density).roundToInt())
    private var downX = 0f
    private var downY = 0f
    private var initialRight = 0
    private var initialAbove = 0
    private var dragging = false
    private val cancel = ImageView(context)
    private val label = TextView(context)
    private val mic = ImageView(context)
    private val spinner = ProgressBar(context)

    init {
        gravity = Gravity.CENTER
        cancel.setImageResource(R.drawable.ic_kb_close)
        cancel.contentDescription = "取消浮動語音輸入"
        cancel.setOnClickListener { discard() }
        addView(cancel, size, size)
        label.gravity = Gravity.CENTER
        label.textSize = 14f
        label.setSingleLine()
        label.ellipsize = TextUtils.TruncateAt.END
        label.setPadding(size / 4, 0, size / 4, 0)
        addView(label, LayoutParams(LayoutParams.WRAP_CONTENT, size))
        mic.setImageResource(R.drawable.ic_kb_mic)
        addView(mic, size, size)
        spinner.setPadding(size / 4, size / 4, size / 4, size / 4)
        addView(spinner, size, size)
        setOnClickListener { tap() }
    }

    fun render(recording: FloatingRecording, issue: String?, colors: KeyboardPalette) {
        val session = recording.session
        val state = session.state
        val retry = session.pendingDurationSeconds != null
        val title = when (state) {
            SessionState.Recording -> "■  ${session.elapsedSeconds} 秒"
            SessionState.Transcribing -> ""
            is SessionState.ReadyToInsert -> "點此插入"
            else -> issue ?: when {
                state is SessionState.Error -> "重送 · ${state.detail}"
                retry -> "重送 · ${recording.error ?: "上一段沒送出"}"
                else -> recording.error.orEmpty()
            }
        }
        contentDescription = when (state) {
            SessionState.Recording -> "停止並送出"
            SessionState.Transcribing -> "正在處理錄音"
            else -> title.ifEmpty { "浮動麥克風" }
        }
        val busy = state == SessionState.Transcribing
        cancel.visibility = if (retry || busy || state == SessionState.Recording ||
            state is SessionState.ReadyToInsert) VISIBLE else GONE
        spinner.visibility = if (busy) VISIBLE else GONE
        label.visibility = if (title.isEmpty()) GONE else VISIBLE
        mic.visibility = if (!busy && title.isEmpty()) VISIBLE else GONE
        label.text = title
        label.setTextColor(colors.primaryInk)
        cancel.setColorFilter(colors.primaryInk)
        mic.setColorFilter(colors.primaryInk)
        spinner.indeterminateTintList = ColorStateList.valueOf(colors.primaryInk)
        background = GradientDrawable().apply {
            cornerRadius = size / 2f
            setColor(if (state == SessionState.Recording) colors.recording else colors.primary)
        }
    }

    fun place(params: WindowManager.LayoutParams, screen: Rect, keyboardTop: Int) {
        label.maxWidth = screen.width() - if (cancel.visibility == VISIBLE) size else 0
        measure(MeasureSpec.makeMeasureSpec(screen.width(), MeasureSpec.AT_MOST),
            MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY))
        params.width = measuredWidth
        params.height = size
        params.x = (screen.right - rightGap - measuredWidth).coerceIn(screen.left, maxOf(screen.left, screen.right - measuredWidth))
        params.y = (keyboardTop - above - size).coerceIn(screen.top, maxOf(screen.top, screen.bottom - size))
        if (dragging) {
            rightGap = screen.right - params.x - measuredWidth
            above = keyboardTop - params.y - size
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.rawX
                downY = event.rawY
                initialRight = rightGap
                initialAbove = above
                dragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downX
                val dy = event.rawY - downY
                if (dragging || hypot(dx, dy) > slop) {
                    dragging = true
                    rightGap = initialRight - dx.roundToInt()
                    above = initialAbove - dy.roundToInt()
                    move()
                }
            }
            MotionEvent.ACTION_UP -> {
                if (dragging) position.edit().putInt("right", rightGap).putInt("above", above).apply()
                else performClick()
                dragging = false
            }
            MotionEvent.ACTION_CANCEL -> dragging = false
        }
        return true
    }
}
