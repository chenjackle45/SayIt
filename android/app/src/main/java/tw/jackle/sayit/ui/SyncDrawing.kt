package tw.jackle.sayit.ui

import android.graphics.Paint
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import tw.jackle.sayit.ui.theme.LocalSayItColors
import kotlin.math.abs

// WindowRecomposer 的比例是可觀察狀態，系統切換時連同重播鍵一起更新。
@Composable
internal fun syncMotionReduced() =
    rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor == 0f

// 只畫示意碼。三個定位角不動，資料區隨收齊進度換圖。
private val codes = List(4) { page ->
    Path().apply {
        for (y in 0..20) for (x in 0..20) {
            val dx = abs(minOf(x, 20 - x) - 3)
            val dy = abs(minOf(y, 20 - y) - 3)
            val dark = if (dx <= 4 && dy <= 4 && (x < 8 || y < 8)) {
                maxOf(dx, dy) == 3 || maxOf(dx, dy) < 2
            } else {
                (x * 17 + y * 31 + x * y * 7 + page * 13) % 23 < 11
            }
            if (dark) addRect(Rect(x - 10.5f, y - 10.5f, x - 9.5f, y - 9.5f))
        }
    }
}

@Composable
internal fun SyncDrawing(lesson: Boolean, reduced: Boolean) {
    val c = LocalSayItColors.current
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER } }
    val time = remember(reduced) { Animatable(0f) }
    if (!reduced) {
        LaunchedEffect(time) {
            time.animateTo(1f, infiniteRepeatable(tween(syncDuration(lesson), easing = LinearEasing)))
        }
    }
    val frame = SyncFrame(time.value, lesson, reduced)
    Column(Modifier.widthIn(max = 400.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(Modifier.fillMaxWidth().aspectRatio(250f / 154f)) {
            val target = Offset(137f, 71f)
            val blue = Color(0xFF0066CC)
            val coral = Color(0xFFFF8057)
            val code = codes[frame.page]
            scale(size.width / 250f, pivot = Offset.Zero) {
                fun box(x: Float, y: Float, w: Float, h: Float, r: Float, color: Color) {
                    drawRoundRect(color, Offset(x, y), Size(w, h), CornerRadius(r))
                }
                fun label(text: String, x: Float, y: Float, font: Float, color: Color) {
                    paint.color = color.toArgb()
                    paint.textSize = font
                    drawContext.canvas.nativeCanvas.drawText(text, x, y - (paint.ascent() + paint.descent()) / 2, paint)
                }
                fun qr(unit: Float) {
                    scale(unit, pivot = Offset.Zero) {
                        drawRect(Color.White, Offset(-12.5f, -12.5f), Size(25f, 25f))
                        drawPath(code, Color.Black)
                    }
                }

                // 電腦與指標。手機入場時讓出右側空間。
                val enter = frame.enter
                translate(15f * (1 - enter)) {
                    drawOval(Brush.radialGradient(listOf(c.ink.copy(alpha = .16f), Color.Transparent),
                        Offset(110f, 122f), 98f), Offset(12f, 116f), Size(196f, 12f))
                    box(29f, 23f, 162f, 96f, 7f, c.ink)
                    box(31f, 25f, 158f, 92f, 5f, c.secondaryBackground)
                    box(35f, 29f, 150f, 84f, 3f, c.card)
                    box(35f, 29f, 55f, 84f, 3f, c.secondaryBackground)
                    box(89f, 29f, 1f, 84f, 0f, c.line)
                    label("SayIt", 55f, 42f, 12f, c.ink)
                    box(42f, 53f, 31f, 3f, 1.5f, c.line)
                    box(42f, 61f, 23f, 3f, 1.5f, c.line)
                    box(38f, 71f, 50f, 17f, 4f, c.ink)
                    label("同步到手機", 63f, 79.5f, 9f, c.inverse)
                    box(16f, 112f, 188f, 10f, 5f, c.ink)
                    box(18f, 114f, 184f, 6f, 3f, c.secondaryBackground)
                    box(94f, 113f, 32f, 3f, 1.5f, c.secondary)
                    translate(target.x, target.y) {
                        if (frame.codeAlpha > 0f) {
                            qr(2f + .4f * frame.ease(.16f, .20f))
                            drawRect(c.card.copy(alpha = 1f - frame.codeAlpha), Offset(-31f, -31f), Size(62f, 62f))
                        }
                        if (frame.buttonAlpha > 0f) {
                            val canvas = drawContext.canvas.nativeCanvas
                            canvas.saveLayerAlpha(-42f, -32f, 58f, 44f, (255 * frame.buttonAlpha).toInt())
                            val press = frame.press
                            scale(1f - .06f * press, pivot = Offset.Zero) {
                                box(-40f, -12f, 80f, 24f, 5f, blue)
                                label("顯示同步碼", 0f, 0f, 12f, Color.White)
                            }
                            val travel = frame.travel
                            translate(18f + 16f * travel, 4f + 18f * travel) {
                                val pointer = Path().apply {
                                    moveTo(0f, 0f); lineTo(14f, 9f); lineTo(8f, 10f)
                                    lineTo(12f, 17f); lineTo(8f, 19f); lineTo(4f, 12f); lineTo(0f, 16f); close()
                                }
                                drawPath(pointer, Color.Black, style = Stroke(2f))
                                drawPath(pointer, Color.White)
                            }
                            canvas.restore()
                        }
                    }
                }
                if (!lesson) return@scale
                label("教學示意", 221f, 12f, 10f, c.secondary)

                val dx = 76f * frame.offset
                withTransform({
                    translate(target.x + dx + 36f * (1 - enter), target.y + 10f * frame.offset)
                    rotate(6f * frame.offset, pivot = Offset.Zero)
                }) {
                    val canvas = drawContext.canvas.nativeCanvas
                    canvas.saveLayerAlpha(-34f, -57f, 36f, 64f, (255 * enter).toInt())
                    box(-33f, -53f, 68f, 116f, 14f, Color.Black.copy(alpha = .14f))
                    box(-32f, -56f, 64f, 112f, 12f, c.ink)
                    box(-29f, -53f, 58f, 106f, 9f, c.card)
                    box(-8f, -50f, 16f, 4f, 2f, c.ink)
                    box(-10f, 47f, 20f, 2f, 1f, c.ink)
                    when (frame.step) {
                        1 -> {
                            val permit = frame.permission
                            if (permit) {
                                box(-26f, -25f, 52f, 50f, 7f, c.secondaryBackground)
                                label("相機", 0f, -11f, 11f, c.ink)
                            }
                            val tap = frame.tap
                            val pulse = 4 * tap * (1 - tap)
                            scale(1f - .08f * pulse, pivot = Offset(0f, if (permit) 11f else 0f)) {
                                if (permit) {
                                    box(-22f, -2f, 44f, 26f, 5f, blue)
                                    label("允許", 0f, 8f, 11f, Color.White)
                                } else {
                                    box(-26f, -13f, 52f, 26f, 5f, c.ink)
                                    label("開始掃碼", 0f, -3f, 11f, c.inverse)
                                }
                            }
                            drawCircle(coral.copy(alpha = pulse), 2f + 6f * tap,
                                Offset(0f, if (permit) 18f else 7f), style = Stroke(1.5f))
                        }
                        2 -> {
                            box(-28f, -43f, 56f, 86f, 6f, Color.Black)
                            clipRect(-28f, -25f, 28f, 25f) {
                                translate(-dx) { qr(1.6f) }
                            }
                            for (x in listOf(-23f, 23f)) for (y in listOf(-23f, 23f)) {
                                drawLine(coral, Offset(x, y), Offset(x * .64f, y), 2.5f, StrokeCap.Round)
                                drawLine(coral, Offset(x, y), Offset(x, y * .64f), 2.5f, StrokeCap.Round)
                            }
                            label(frame.scanLabel, 0f, -34f, 10f, Color.White)
                            if (frame.collecting) {
                                box(-20f, 32f, 40f, 4f, 2f, Color.DarkGray)
                                box(-20f, 32f, 40f * frame.progress, 4f, 2f, coral)
                            }
                        }
                        else -> if (frame.scanLabel == MOVE_PHONE) {
                            label(MOVE_PHONE.take(4), 0f, -12f, 11f, c.ink)
                            label(MOVE_PHONE.drop(4), 0f, 3f, 11f, c.ink)
                            box(-20f, 32f, 40f, 4f, 2f, coral)
                        } else {
                            drawCircle(c.goodBackground, 19f, Offset(0f, -9f))
                            val check = Path().apply {
                                moveTo(-10f, -9f); lineTo(-3f, -2f); lineTo(11f, -17f)
                            }
                            scale(frame.ease(.88f, .92f), pivot = Offset(0f, -9f)) {
                                drawPath(check, c.good, style = Stroke(3.5f, cap = StrokeCap.Round))
                            }
                            label(frame.scanLabel, 0f, 23f, 10f, c.good)
                        }
                    }
                    canvas.restore()
                }
            }
        }
        if (lesson) {
            Box(Modifier.clearAndSetSemantics { contentDescription = "教學示意。$syncSteps" }) {
                Text(
                    frame.caption,
                    color = c.ink,
                    minLines = 2,
                    textAlign = if (reduced) TextAlign.Start else TextAlign.Center,
                )
            }
        }
    }
}
