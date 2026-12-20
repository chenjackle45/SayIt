package tw.jackle.sayit.floating

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import tw.jackle.sayit.R
import tw.jackle.sayit.core.session.SessionState
import tw.jackle.sayit.ime.KeyboardPalette
import tw.jackle.sayit.ime.WaveformView
import kotlin.math.hypot
import kotlin.math.roundToInt

internal class FloatingMicView(
    context: Context,
    tap: () -> Unit,
    discard: () -> Unit,
    private val move: () -> Unit,
) : LinearLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).roundToInt()
    private val halo = dp(6) // 留給陰影
    private val size = dp(48) + 2 * halo
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val position = context.getSharedPreferences("floating_position", Context.MODE_PRIVATE)
    private var rightGap = position.getInt("right", dp(6))
    private var above = position.getInt("above", dp(66))
    private var downX = 0f
    private var downY = 0f
    private var initialRight = 0
    private var initialAbove = 0
    private var dragging = false
    private val pill = LinearLayout(context)
    private val cancel = ImageView(context)
    private val wave = WaveformView(context)
    private val label = TextView(context)
    private val send = ImageView(context)
    private val logo = ImageView(context)
    private val spinner = ProgressBar(context)

    init {
        setPadding(halo, halo, halo, halo)
        clipToPadding = false
        pill.gravity = Gravity.CENTER_VERTICAL
        pill.elevation = dp(4).toFloat()
        addView(pill, LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)))
        cancel.setImageResource(R.drawable.ic_kb_close)
        cancel.setPadding(dp(13), dp(14), dp(11), dp(14))
        cancel.imageAlpha = 180
        cancel.contentDescription = "取消浮動語音輸入"
        cancel.setOnClickListener { discard() }
        pill.addView(cancel, dp(44), dp(48))
        wave.barCount = 9
        pill.addView(wave, dp(59), dp(24))
        label.gravity = Gravity.CENTER_VERTICAL
        label.textSize = 14f
        label.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        label.fontFeatureSettings = "tnum"
        label.setSingleLine()
        label.ellipsize = TextUtils.TruncateAt.END
        pill.addView(label, LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)))
        send.setImageResource(R.drawable.ic_kb_send)
        send.setPadding(dp(9), dp(9), dp(9), dp(9))
        pill.addView(send, LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(6) })
        logo.setImageResource(R.drawable.sayit_seal)
        logo.clipToOutline = true
        logo.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = outline.setOval(0, 0, view.width, view.height)
        }
        pill.addView(logo, LayoutParams(dp(48) - 2 * dp(1), dp(48) - 2 * dp(1)).apply { setMargins(dp(1), dp(1), dp(1), dp(1)) }) // 外圍留給框線
        spinner.setPadding(dp(4), dp(14), dp(16), dp(14))
        pill.addView(spinner, dp(40), dp(48))
        setOnClickListener { tap() }
    }

    fun updateLevel(level: Double) = wave.updateLevel(level)

    fun render(recording: FloatingRecording, issue: String?, colors: KeyboardPalette) {
        val session = recording.session
        val state = session.state
        val retry = session.pendingDurationSeconds != null
        val title = when (state) {
            SessionState.Recording -> session.elapsedSeconds.let { "%d:%02d".format(it / 60, it % 60) }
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
        val live = state == SessionState.Recording
        val ready = live || state is SessionState.ReadyToInsert
        fun show(view: View, visible: Boolean) { view.visibility = if (visible) VISIBLE else GONE }
        show(cancel, retry || busy || ready)
        show(wave, live)
        wave.setAnimating(live)
        show(label, title.isNotEmpty())
        show(send, ready || (retry && issue == null))
        val idle = !busy && title.isEmpty()
        show(logo, idle)
        show(spinner, busy)
        label.text = title
        label.setPadding(
            if (live) dp(10) else if (cancel.visibility == VISIBLE) 0 else dp(18), 0,
            if (send.visibility == VISIBLE) dp(10) else dp(18), 0,
        )
        val fill = if (live) colors.recording else colors.primary
        cancel.setColorFilter(colors.primaryInk)
        label.setTextColor(colors.primaryInk)
        wave.setBarColor(colors.primaryInk)
        spinner.indeterminateTintList = ColorStateList.valueOf(colors.primaryInk)
        send.setColorFilter(fill)
        send.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(colors.primaryInk)
        }
        pill.background = GradientDrawable().apply {
            cornerRadius = dp(24).toFloat()
            setColor(fill)
            // 深色背景上也看得出邊界；半透明的框線會讓系統不畫陰影，所以先混好
            // Logo 是淺色底，固定用中間灰，深淺背景都看得出邊界
            setStroke(dp(1), if (idle) 0xFF9A968C.toInt() else ColorUtils.blendARGB(fill, colors.primaryInk, 0.14f))
        }
    }

    fun place(params: WindowManager.LayoutParams, screen: Rect, keyboardTop: Int) {
        label.maxWidth = screen.width() - 2 * halo - dp(86) // 取消與送出鍵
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
                // ✕ 外圍的陰影也算取消，免得想取消卻送出
                else if (cancel.visibility == VISIBLE && event.x < halo + cancel.width) cancel.performClick()
                else performClick()
                dragging = false
            }
            MotionEvent.ACTION_CANCEL -> dragging = false
        }
        return true
    }
}
