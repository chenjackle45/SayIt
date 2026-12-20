package tw.jackle.sayit.floating

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import tw.jackle.sayit.R
import tw.jackle.sayit.ime.KeyboardPalette
import kotlin.math.roundToInt

/** 「言」旁邊暫時出現的一顆小按鈕。 */
@SuppressLint("ViewConstructor")
internal class FloatingChip(
    context: Context,
    val kind: Kind,
    colors: KeyboardPalette,
    tap: () -> Unit,
    private val touchOutside: () -> Unit,
) : FrameLayout(context) {
    enum class Kind(val title: String, val icon: Int, val millis: Int) {
        UNDO("復原", R.drawable.ic_kb_undo, 6000),
        KEYBOARD("SayIt 鍵盤", R.drawable.ic_kb_keyboard, 5000),
        TIP("按住「言」，可切到 SayIt 鍵盤", 0, 6000),
    }

    private val density = resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).roundToInt()
    private val halo = dp(6) // 留給陰影
    private val label = TextView(context)
    private val shownAt = SystemClock.uptimeMillis()

    init {
        setPadding(halo, halo, halo, halo)
        clipToPadding = false
        val isTip = kind == Kind.TIP
        val ink = if (isTip) colors.panel else colors.ink
        label.text = kind.title
        label.textSize = 15f
        label.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        label.setTextColor(ink)
        label.gravity = Gravity.CENTER_VERTICAL
        label.minHeight = dp(48)
        label.setPadding(dp(16), dp(6), dp(18), dp(6))
        label.setCompoundDrawablesRelativeWithIntrinsicBounds(kind.icon, 0, 0, 0)
        label.compoundDrawablePadding = dp(8)
        label.compoundDrawableTintList = ColorStateList.valueOf(ink)
        label.elevation = dp(4).toFloat()
        label.background = GradientDrawable().apply {
            setColor(if (isTip) colors.ink else colors.key)
            cornerRadius = dp(24).toFloat()
        }
        addView(label)
        label.setOnClickListener { tap() }
        alpha = 0f
        animate().alpha(1f).setStartDelay(if (kind == Kind.KEYBOARD) 0 else 200).setDuration(160).start() // 等「言」收好
    }

    /** 放在「言」旁邊比較寬的那一側；字放大時換行，不超出螢幕。 */
    fun place(params: WindowManager.LayoutParams, screen: Rect, anchor: Rect) {
        val onLeft = anchor.centerX() > screen.centerX()
        val room = if (onLeft) anchor.left - screen.left else screen.right - anchor.right
        label.maxWidth = room - halo - dp(8)
        measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
        params.width = measuredWidth
        params.height = measuredHeight
        params.x = if (onLeft) anchor.left - dp(8) + halo - measuredWidth else anchor.right + dp(8) - halo
        params.y = (anchor.centerY() - measuredHeight / 2)
            .coerceIn(screen.top, maxOf(screen.top, screen.bottom - measuredHeight))
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) touchOutside()
        // 剛出現時還看不清楚，這時按到的多半是想按原本在這裡的 ✕
        if (event.actionMasked == MotionEvent.ACTION_DOWN && event.eventTime - shownAt < 400) return false
        return super.dispatchTouchEvent(event)
    }
}
