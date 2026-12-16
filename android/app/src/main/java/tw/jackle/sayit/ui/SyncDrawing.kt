package tw.jackle.sayit.ui

import android.graphics.Paint
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.dp
import tw.jackle.sayit.ui.theme.LocalSayItColors

/** 沿用樣張 250 × 154 的座標與 4.8 秒節奏。 */
@Composable
internal fun SyncDrawing(lesson: Boolean) {
    val c = LocalSayItColors.current
    val qr = rememberVectorPainter(Icons.Default.QrCode2)
    val time = remember { Animatable(0f) }
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER } }
    LaunchedEffect(lesson) {
        if (lesson) time.animateTo(1f, tween(4800, easing = LinearEasing))
    }
    Canvas(Modifier.widthIn(max = 400.dp).fillMaxWidth().aspectRatio(250f / 154f)) {
        val t = time.value
        scale(size.width / 250f, pivot = Offset.Zero) {
            fun label(text: String, x: Float, y: Float, font: Float, color: Color) {
                paint.color = color.toArgb()
                paint.textSize = font
                drawContext.canvas.nativeCanvas.drawText(text, x, y, paint)
            }
            drawRoundRect(c.card, Offset(30f, 24f), Size(160f, 94f), CornerRadius(6f))
            drawRoundRect(c.ink, Offset(30f, 24f), Size(160f, 94f), CornerRadius(6f), style = Stroke(2f))
            drawLine(c.ink, Offset(90f, 24f), Offset(90f, 113f))
            drawRoundRect(c.card, Offset(17f, 113f), Size(186f, 8f), CornerRadius(4f))
            drawRoundRect(c.ink, Offset(17f, 113f), Size(186f, 8f), CornerRadius(4f), style = Stroke(2f))
            label("SayIt", 59f, 46f, 11f, c.ink)
            drawRoundRect(c.ink, Offset(38f, 71f), Size(50f, 17f), CornerRadius(3f))
            label("同步到手機", 63f, 83f, 9f, c.inverse)
            if (!lesson) {
                drawRoundRect(Color(0xff0066cc), Offset(97f, 59f), Size(80f, 24f), CornerRadius(5f))
                label("顯示同步碼", 137f, 75f, 11f, Color.White)
                return@scale
            }
            translate(107f, 41f) {
                drawRect(Color.White, size = Size(60f, 60f))
                with(qr) { draw(Size(60f, 60f)) }
            }
            val slide = ((t - 0.61f) / 0.22f).coerceIn(0f, 1f)
            translate(176f - 67f * slide, 22f) {
                drawRoundRect(c.ink, size = Size(56f, 98f), cornerRadius = CornerRadius(9f))
                drawRoundRect(c.card, Offset(3f, 3f), Size(50f, 92f), CornerRadius(7f))
                drawCircle(c.ink, 2f, Offset(28f, 8f))
                drawLine(c.ink, Offset(18f, 90f), Offset(38f, 90f), 2f)
                when {
                    t < 0.31f -> {
                        drawRoundRect(c.ink, Offset(6f, 41f), Size(44f, 17f), CornerRadius(4f))
                        label("開始掃碼", 28f, 53f, 10f, c.inverse)
                    }
                    t < 0.61f -> {
                        label("相機", 28f, 43f, 11f, c.ink)
                        label("允許", 28f, 59f, 11f, Color(0xff0066cc))
                    }
                    else -> {
                        drawRect(Color.White, Offset(7f, 28f), Size(42f, 42f))
                        if (t >= 0.83f) translate(8f, 29f) { with(qr) { draw(Size(40f, 40f)) } }
                        drawRect(Color(0xffcf5834), Offset(7f, 28f), Size(42f, 42f), style = Stroke(2f))
                    }
                }
            }
        }
    }
}
