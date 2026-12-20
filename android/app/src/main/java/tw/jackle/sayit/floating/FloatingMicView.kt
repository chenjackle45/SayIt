package tw.jackle.sayit.floating

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.RoundedBitmapDrawableFactory
import tw.jackle.sayit.R
import tw.jackle.sayit.core.session.SessionState
import tw.jackle.sayit.ime.KeyboardPalette
import tw.jackle.sayit.ime.WaveformView
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * 「言」Logo 與錄音膠囊是同一顆鍵的不同形狀。換狀態時外框連續變形；✕ 跟著左緣、
 * 時間與圓盤跟著右緣、聲波撐開在中間，所以任何一刻都不會互相穿過或被切掉。
 */
internal class FloatingMicView(
    context: Context,
    tap: () -> Unit,
    discard: () -> Unit,
    hold: () -> Unit,
    private val drag: () -> Unit,
    private val move: () -> Unit,
) : FrameLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).roundToInt()
    private val halo = dp(6) // 留給陰影
    private val size = dp(48) + 2 * halo
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val position = context.getSharedPreferences("floating_position", Context.MODE_PRIVATE)
    private var rightGap = position.getInt("right", dp(6))
    private var above = position.getInt("above", dp(66))
    private var actualRight = rightGap // 靠到螢幕邊時跟 rightGap 不同
    private var downX = 0f
    private var downY = 0f
    private var downKey: String? = null // 按下時碰到的鍵；放開時要還在同一個鍵上才算
    private var ignored = false
    private var pressedCancel = false
    private var shapeSince = 0L
    private var initialRight = 0
    private var initialAbove = 0
    private var dragging = false
    private var held = false
    private val holdTimer = Runnable { // 變形途中按在膠囊另一頭的，「言」已經不在手指底下
        if (downX >= anchor.left - halo && downX <= anchor.right + halo) held = performLongClick()
    } // 成功時系統會輕震一下
    val isIdle get() = logo in wanted
    /** 按鈕目前（變形完成後）在螢幕上的位置，給旁邊的小按鈕對齊。 */
    val anchor = Rect()

    private val pill = Pill(context)
    private val cancel = ImageView(context)
    private val wave = WaveformView(context)
    private val label = TextView(context)
    private val send = ImageView(context)
    private val logo = ImageView(context)
    private val spinner = RingView(context)
    private val parts = listOf(cancel, wave, label, send, logo, spinner)

    private var shape = ""
    private var wanted = setOf<View>()
    private var labelGap = 0 // 時間或訊息離右緣多遠
    private val target = Rect() // 變形完成後的膠囊，螢幕座標；高度只求不是空的
    private val from = Rect()
    private val frame = Rect() // 視窗裡放膠囊的範圍，變形途中取前後兩者較大的
    private var disc = LOGO.toFloat() // Logo 與送出圓盤目前的直徑（dp）
    private var arrow = 0f // 送出箭頭的進場程度
    private var morph: ValueAnimator? = null
    private var launched = false

    init {
        layoutDirection = LAYOUT_DIRECTION_LTR // 位置都用左右算，不隨系統語言翻轉
        setPadding(halo, halo, halo, halo)
        clipToPadding = false
        pill.elevation = dp(4).toFloat()
        addView(pill, LayoutParams(LayoutParams.MATCH_PARENT, dp(48)))
        cancel.setImageResource(R.drawable.ic_kb_close)
        cancel.setPadding(dp(13), dp(14), dp(11), dp(14))
        cancel.imageAlpha = 180
        cancel.contentDescription = "取消浮動語音輸入"
        cancel.setOnClickListener { discard() }
        wave.barCount = 9
        label.gravity = Gravity.CENTER_VERTICAL
        label.textSize = 14f
        label.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        label.fontFeatureSettings = "tnum"
        label.setSingleLine()
        label.ellipsize = TextUtils.TruncateAt.END
        send.setImageResource(R.drawable.ic_kb_send)
        send.setPadding(dp(9), dp(9), dp(9), dp(9))
        logo.setImageDrawable(RoundedBitmapDrawableFactory.create(resources,
            BitmapFactory.decodeResource(resources, R.drawable.sayit_seal)).apply { isCircular = true })
        fun add(view: View, width: Int, height: Int) = pill.addView(view, LayoutParams(width, height, Gravity.CENTER_VERTICAL))
        add(cancel, dp(CANCEL), dp(48))
        add(wave, dp(WAVE), dp(24))
        add(label, LayoutParams.WRAP_CONTENT, dp(48))
        add(send, dp(SEND), dp(SEND))
        add(spinner, dp(48), dp(48))
        add(logo, dp(LOGO), dp(LOGO)) // 外圍留給框線
        for (view in parts) view.visibility = INVISIBLE
        setOnClickListener { tap() }
        setOnLongClickListener { isIdle.also { if (it) hold() } }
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
        val idle = !busy && title.isEmpty()
        val wasIdle = logo in wanted
        wanted = buildSet {
            if (retry || busy || ready) add(cancel)
            if (live) add(wave)
            if (title.isNotEmpty()) add(label)
            if (ready || (retry && issue == null)) add(send)
            if (idle) add(logo)
            if (busy) add(spinner)
        }
        isLongClickable = idle
        if (live) wave.setAnimating(true)
        val fill = if (idle) 0xFFDDDDDD.toInt() else if (live) colors.recording else colors.primary // Logo 邊緣的紙色
        // Logo 是淺色底，固定用中間灰，深淺背景都看得出邊界
        val line = if (idle) 0xFF9A968C.toInt() else ColorUtils.blendARGB(fill, colors.primaryInk, 0.14f)
        cancel.setColorFilter(colors.primaryInk)
        label.setTextColor(colors.primaryInk)
        wave.setBarColor(colors.primaryInk)
        spinner.color = colors.primaryInk
        // 要退場的內容維持原樣淡出，只更新留下來的
        if (title.isNotEmpty()) {
            labelGap = if (send in wanted) dp(SEND + 6) else 0
            label.text = title
            label.setPadding(
                if (live) dp(10) else if (cancel in wanted) 0 else dp(18), 0,
                if (send in wanted) dp(10) else dp(18), 0,
            )
        }
        if (send in wanted) {
            send.setColorFilter(fill)
            send.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(colors.primaryInk)
            }
        }
        val next = "$live $busy $ready $retry $idle"
        val changed = next != shape && shape.isNotEmpty()
        shape = next
        if (changed) shapeSince = SystemClock.uptimeMillis()
        if (changed) startMorph(fill, line, wasIdle) else if (morph == null) settle(fill, line)
    }

    private fun discSize() = if (logo in wanted) LOGO else if (spinner in wanted) SPINNER else SEND

    private fun settle(fill: Int, line: Int) {
        for (view in parts) {
            view.alpha = if (view in wanted) 1f else 0f
            view.visibility = if (view in wanted) VISIBLE else INVISIBLE
        }
        wave.scaleY = 1f
        wave.setAnimating(wave in wanted) // 退場後才停，聲波才會從當下的高度收下去
        disc = discSize().toFloat()
        arrow = if (send in wanted) 1f else 0f
        pill.paint(fill, line)
        arrange()
    }

    /** 依目前外框的左右緣擺放內容；靜止和變形途中都用同一套算法。 */
    private fun arrange() {
        val left = (pill.shown.left - frame.left).toFloat()
        val right = (pill.shown.right - frame.left).toFloat()
        val center = right - dp(24)
        pill.origin = frame.left
        pill.pivotX = if (pressedCancel) left + dp(CANCEL) / 2 else center // 以按著的那顆鍵為中心縮放
        pill.pivotY = dp(24).toFloat()
        cancel.translationX = left
        val waveEnd = right - labelGap - label.measuredWidth
        val room = (waveEnd - left - dp(CANCEL)).coerceAtLeast(0f)
        wave.translationX = left + dp(CANCEL) + (room - dp(WAVE)) / 2
        wave.scaleX = (room / dp(WAVE)).coerceAtMost(1f)
        label.translationX = waveEnd
        // 訊息比當下的膠囊長時，只露出 ✕ 右邊的部分
        val hidden = if (cancel.alpha > 0f) (left + dp(CANCEL) - waveEnd).coerceAtLeast(0f).roundToInt() else 0
        label.clipBounds = Rect(hidden, 0, maxOf(hidden, label.measuredWidth), dp(48))
        send.translationX = center - dp(SEND) / 2f
        logo.translationX = center - dp(LOGO) / 2f
        spinner.translationX = center - dp(24)
        send.scaleX = disc / SEND
        send.scaleY = disc / SEND
        logo.scaleX = disc / LOGO
        logo.scaleY = disc / LOGO
        spinner.diameter = disc * density
        send.imageAlpha = (arrow * 255).roundToInt()
        send.scrollY = (-dp(5) * (1f - arrow)).roundToInt()
        pill.invalidateOutline()
        pill.invalidate()
    }

    private fun startMorph(fill: Int, line: Int, wasIdle: Boolean) {
        morph?.cancel()
        pill.animate().cancel()
        from.set(pill.shown)
        val oldFill = if (wasIdle) fill else pill.fill // 從 Logo 出發時，新底色直接從它外圍露出來
        val oldLine = pill.line
        val oldDisc = disc
        val oldArrow = arrow
        val oldHole = spinner.hole
        val oldScale = pill.scaleX // 按下的縮放併進變形裡復原，才不會先彈開再收合
        val oldAlpha = parts.associateWith { it.alpha }
        val idle = logo in wanted
        val keepsDisc = idle && oldAlpha.getValue(send) > 0f // 送出圓盤墊在 Logo 底下，直到被蓋住
        val discToRing = spinner in wanted && oldAlpha.getValue(send) > 0f // 圓盤挖空成處理中的圓環
        val ringToDisc = idle && oldAlpha.getValue(spinner) > 0f
        for (view in parts) if (view in wanted || oldAlpha.getValue(view) > 0f) view.visibility = VISIBLE
        launched = false
        morph = ValueAnimator.ofFloat(0f, 1f).apply {
            interpolator = LinearInterpolator()
            addUpdateListener {
                val t = it.animatedValue as Float
                fun part(start: Float, end: Float) = ((t - start) / (end - start)).coerceIn(0f, 1f)
                val eased = (if (idle) SETTLE else EMPHASIZED).getInterpolation(t)
                pill.scaleX = oldScale + (1f - oldScale) * eased
                pill.scaleY = pill.scaleX
                pill.shown.set(lerp(from.left, target.left, eased), 0, lerp(from.right, target.right, eased), 1)
                disc = oldDisc + (discSize() - oldDisc) * eased
                fun fade(view: View, start: Float, end: Float, out: Float = 0.24f) {
                    val old = oldAlpha.getValue(view)
                    view.alpha = if (view in wanted) old + (1f - old) * part(start, end) else old * (1f - part(0f, out))
                }
                fade(label, 0.18f, 0.45f)
                fade(cancel, 0.26f, 0.5f)
                fade(wave, 0.34f, 0.6f)
                wave.scaleY = if (wave in wanted) DECELERATE.getInterpolation(part(0.34f, 0.85f)) else 1f - part(0f, 0.24f)
                fade(spinner, 0.06f, 0.32f)
                fade(send, 0.12f, 0.4f)
                if (wasIdle && send in wanted || keepsDisc) send.alpha = 1f
                if (discToRing) {
                    send.alpha = if (t < 0.14f) 1f else 0f // 箭頭淡完，換成同樣大小的圓環接手
                    spinner.alpha = 1f - send.alpha
                    spinner.hole = DECELERATE.getInterpolation(part(0.14f, 0.6f))
                } else if (ringToDisc) { // 圓環闔上填滿成圓盤，「言」再浮上來
                    spinner.alpha = 1f
                    spinner.hole = oldHole * (1f - DECELERATE.getInterpolation(part(0f, 0.34f)))
                } else spinner.hole = oldHole + (1f - oldHole) * eased
                fade(logo, if (ringToDisc) 0.2f else 0.1f, if (ringToDisc) 0.5f else 0.34f, out = 0.32f)
                arrow = if (send in wanted) oldArrow + (1f - oldArrow) * DECELERATE.getInterpolation(part(0.33f, 0.68f))
                    else oldArrow * (1f - part(0f, 0.12f))
                pill.paint(ColorUtils.blendARGB(oldFill, fill, if (idle) part(0.36f, 0.68f) else part(0f, 0.6f)), ColorUtils.blendARGB(oldLine, line, part(0f, 0.6f)))
                arrange()
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) { cancelled = true }
                override fun onAnimationEnd(animation: Animator) {
                    if (cancelled) return
                    morph = null
                    move() // 視窗縮回膠囊的大小
                    settle(fill, line)
                }
            })
        }
    }

    fun place(params: WindowManager.LayoutParams, screen: Rect, keyboardTop: Int) {
        label.maxWidth = screen.width() - 2 * halo - dp(CANCEL + SEND + 6)
        label.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.makeMeasureSpec(dp(48), MeasureSpec.EXACTLY))
        val contentWidth = when {
            logo in wanted -> dp(48)
            spinner in wanted -> dp(88)
            else -> label.measuredWidth + labelGap + (if (cancel in wanted) dp(CANCEL) else 0) + (if (wave in wanted) dp(WAVE) else 0)
        }
        val width = contentWidth + 2 * halo
        val x = (screen.right - rightGap - width).coerceIn(screen.left, maxOf(screen.left, screen.right - width))
        actualRight = screen.right - x - width
        target.set(x + halo, 0, x + halo + contentWidth, 1)
        frame.set(target)
        if (morph != null) frame.union(from) else pill.shown.set(target)
        params.x = frame.left - halo
        params.width = frame.width() + 2 * halo
        params.height = size
        params.y = (keyboardTop - above - size).coerceIn(screen.top, maxOf(screen.top, screen.bottom - size))
        anchor.set(target.left, params.y + halo, target.right, params.y + size - halo)
        if (dragging) {
            rightGap = actualRight
            above = keyboardTop - params.y - size
        }
        arrange()
        morph?.takeIf { !launched }?.let {
            launched = true
            it.duration = if (logo in wanted) 310 else if (target.width() > from.width()) 440 else 360
            it.setCurrentFraction(0f)
            // 視窗放大的那一格比較久，等它畫完再開始計時，前幾格才不會被跳過
            postOnAnimation { postOnAnimation { if (morph === it) it.start() } }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        morph?.end() // 轉向後舊座標沒有意義
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(holdTimer)
        morph?.cancel()
        morph = null
    }

    override fun onInterceptTouchEvent(event: MotionEvent) = true // 點到哪裡由下面統一判斷

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (ignored && event.actionMasked != MotionEvent.ACTION_DOWN) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.rawX
                downY = event.rawY
                val key = keyAt(event)
                ignored = key == null // 收回途中的透明處：整段手勢都不算
                if (ignored) return false
                // 剛換形狀時的第二下是連點，不是要按新出現的鍵
                val settled = event.eventTime - shapeSince > SECOND_TAP_MS
                downKey = if (settled) key else null
                if (downKey != null) {
                    pressedCancel = cancel in wanted && onCancel(event)
                    arrange()
                    if (morph == null) press(0.92f) // 變形途中由變形決定大小
                }
                initialRight = actualRight
                initialAbove = above
                dragging = false
                held = false
                if (isIdle) postDelayed(holdTimer, maxOf(HOLD_MS, ViewConfiguration.getLongPressTimeout().toLong()))
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downX
                val dy = event.rawY - downY
                if (dragging || hypot(dx, dy) > slop) {
                    if (!dragging) {
                        removeCallbacks(holdTimer)
                        morph?.end()
                        drag()
                    }
                    dragging = true
                    rightGap = initialRight - dx.roundToInt()
                    above = initialAbove - dy.roundToInt()
                    move()
                }
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(holdTimer)
                if (dragging) position.edit().putInt("right", rightGap).putInt("above", above).apply()
                else if (!held && downKey != null && downKey == keyAt(event)) {
                    if (cancel in wanted && onCancel(event)) cancel.performClick() else performClick()
                }
                if (morph == null) press(1f)
                dragging = false
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(holdTimer)
                press(1f)
                dragging = false
            }
        }
        return true
    }

    /** ✕ 外圍的陰影也算取消，免得想取消卻送出。 */
    private fun onCancel(event: MotionEvent) = event.rawX < pill.shown.left + dp(CANCEL)

    /** 手指在哪顆鍵上；按鈕可能在按住時被鍵盤推走，所以放開時也要在按鈕上。 */
    private fun keyAt(event: MotionEvent) = when {
        event.y < 0 || event.y > height || event.rawX < pill.shown.left - halo || event.rawX > pill.shown.right + halo -> null
        cancel !in wanted || !onCancel(event) -> "$shape main"
        cancel.alpha > 0.5f -> "$shape cancel"
        else -> null // ✕ 還沒出現
    }

    private fun press(scale: Float) {
        pill.animate().scaleX(scale).scaleY(scale).setDuration(if (scale < 1f) 90 else 220).setInterpolator(DECELERATE).start()
    }

    private companion object {
        const val SECOND_TAP_MS = 400L // 要比收回動畫久
        const val HOLD_MS = 500L
        const val CANCEL = 44
        const val WAVE = 59
        const val SEND = 36
        const val LOGO = 46
        const val SPINNER = 22
        val SETTLE = PathInterpolator(0.2f, 0f, 0.2f, 1f) // 收成圓形時尾端不拖，免得 Logo 旁邊留一彎底色
        val EMPHASIZED = PathInterpolator(0.2f, 0f, 0f, 1f)
        val DECELERATE = PathInterpolator(0f, 0f, 0.2f, 1f)
        fun lerp(a: Int, b: Int, t: Float) = (a + (b - a) * t).roundToInt()
    }
}

/** 自己畫底色與框線的膠囊，外框可以比視窗小，變形時不必每一格都改視窗大小。 */
private class Pill(context: Context) : FrameLayout(context) {
    private val stroke = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val shown = Rect() // 目前看得到的左右緣，螢幕座標
    var origin = 0
    var fill = 0
        private set
    var line = 0
        private set

    init {
        setWillNotDraw(false)
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) =
                outline.setRoundRect(shown.left - origin, 0, shown.right - origin, height, height / 2f)
        }
    }

    fun paint(fill: Int, line: Int) {
        this.fill = fill
        this.line = line
    }

    override fun onDraw(canvas: Canvas) {
        val left = (shown.left - origin).toFloat()
        val right = (shown.right - origin).toFloat()
        paint.color = line
        canvas.drawRoundRect(left, 0f, right, height.toFloat(), height / 2f, height / 2f, paint)
        paint.color = fill
        canvas.drawRoundRect(left + stroke, stroke, right - stroke, height - stroke, height / 2f, height / 2f, paint)
    }
}

/** 處理中的圓環。hole 從 0 到 1：實心圓盤挖空成圓環，再打開缺口。 */
private class RingView(context: Context) : View(context) {
    private val thickness = 2.5f * resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    var color by paint::color
    var diameter = 0f
        set(value) { field = value; invalidate() }
    var hole = 1f
        set(value) { field = value; invalidate() }

    override fun onDraw(canvas: Canvas) {
        val stroke = diameter / 2 + (thickness - diameter / 2) * hole
        val radius = (diameter - stroke) / 2
        val moving = ValueAnimator.areAnimatorsEnabled()
        val angle = if (moving) SystemClock.uptimeMillis() % TURN_MS * 360f / TURN_MS else 0f
        paint.strokeWidth = stroke
        paint.strokeCap = if (hole < 1f) Paint.Cap.BUTT else Paint.Cap.ROUND
        canvas.drawArc(width / 2f - radius, height / 2f - radius, width / 2f + radius, height / 2f + radius,
            angle, 360f - 100f * ((hole - 0.6f) / 0.4f).coerceAtLeast(0f), false, paint)
        if (moving && alpha > 0f) postInvalidateOnAnimation()
    }

    private companion object { const val TURN_MS = 900L }
}
