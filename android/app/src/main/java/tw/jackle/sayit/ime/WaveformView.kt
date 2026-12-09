package tw.jackle.sayit.ime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * 14 根左右對稱原地起伏的聲波條，數學模型與 iOS KeyboardPresentation.waveBars 一致。
 */
class WaveformView(context: Context) : View(context) {
    private val barCount = 14
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val envelope = DoubleArray(barCount) { idx ->
        val mid = (barCount - 1) / 2.0
        val dist = abs(idx - mid)
        val x = dist / mid
        (0.3 + 0.7 * (1.0 - x * x)) * (0.8 + 0.2 * cos(dist * 1.9))
    }

    private var targetLevel = 0.08
    private var currentLevel = 0.08
    private var animating = false
    private var lastFrameMs = 0L

    private val frameRunnable = object : Runnable {
        override fun run() {
            if (!animating) return
            val now = SystemClock.uptimeMillis()
            val dt = if (lastFrameMs == 0L) 0.016 else ((now - lastFrameMs) / 1000.0).coerceIn(0.001, 0.1)
            lastFrameMs = now
            val rate = if (targetLevel > currentLevel) 14.0 else 5.0
            currentLevel += (targetLevel - currentLevel) * (1.0 - exp(-rate * dt))
            invalidate()
            postOnAnimation(this)
        }
    }

    fun setBarColor(color: Int) {
        paint.color = color
        invalidate()
    }

    fun updateLevel(level: Double) {
        targetLevel = level.coerceIn(0.08, 1.0)
    }

    fun setAnimating(active: Boolean) {
        if (animating == active) return
        animating = active
        if (active) {
            lastFrameMs = SystemClock.uptimeMillis()
            postOnAnimation(frameRunnable)
        } else {
            removeCallbacks(frameRunnable)
            targetLevel = 0.08
            currentLevel = 0.08
            invalidate()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(frameRunnable)
        animating = false
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val density = resources.displayMetrics.density
        val barWidth = 3f * density
        val gap = 3.5f * density
        val totalWidth = barCount * barWidth + (barCount - 1) * gap
        val startX = (width - totalWidth) / 2f
        val maxH = height.toFloat().coerceAtLeast(8f * density)
        val minH = 4f * density
        val radius = barWidth / 2f
        val reduceMotion = isReduceMotionEnabled()
        val timeSec = SystemClock.uptimeMillis() / 1000.0
        val mid = (barCount - 1) / 2.0

        for (i in 0 until barCount) {
            val factor = if (reduceMotion || !animating) {
                envelope[i] * currentLevel
            } else {
                val dist = abs(i - mid)
                val freq = 1.6 + 1.1 * abs(sin(dist * 2.3))
                val phase = dist * 1.7
                envelope[i] * currentLevel * (0.72 + 0.28 * sin(2.0 * PI * freq * timeSec + phase))
            }
            val barH = (minH + (maxH - minH) * factor.toFloat()).coerceIn(minH, maxH)
            val left = startX + i * (barWidth + gap)
            val top = (height - barH) / 2f
            rect.set(left, top, left + barWidth, top + barH)
            canvas.drawRoundRect(rect, radius, radius, paint)
        }
    }

    private fun isReduceMotionEnabled(): Boolean {
        return try {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) == 0f
        } catch (_: Exception) {
            false
        }
    }
}
