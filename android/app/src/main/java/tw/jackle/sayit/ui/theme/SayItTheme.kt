package tw.jackle.sayit.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import tw.jackle.sayit.R
import tw.jackle.sayit.core.storage.AppearanceMode

/**
 * 色票直接對齊 ios/App/AppStyle.swift（暖羊皮紙＋墨色）。
 */
@Immutable
data class SayItColors(
    val background: Color,
    val secondaryBackground: Color,
    val mutedSurface: Color,
    val card: Color,
    val ink: Color,
    val secondary: Color,
    val inverse: Color,
    val line: Color,
    val good: Color,
    val goodBackground: Color,
    val warning: Color,
    val warningBackground: Color,
    val danger: Color,
    val field: Color,
    val fieldLine: Color,
    val isDark: Boolean,
)

internal val LightSayItColors = SayItColors(
    background = Color(0xFFF3F0E8),
    secondaryBackground = Color(0xFFEBE6DA),
    mutedSurface = Color(0xFFDFDACF),
    card = Color(0xFFFBFAF6),
    ink = Color(0xFF1B1A18),
    secondary = Color(0xFF55524B),
    inverse = Color(0xFFFBFAF6),
    line = Color(0x241B1A18),
    good = Color(0xFF355A29),
    goodBackground = Color(0xFFE7ECDF),
    warning = Color(0xFF6F1D0F),
    warningBackground = Color(0xFFF4E3DC),
    danger = Color(0xFFA8321F),
    field = Color(0xFFFFFFFF),
    fieldLine = Color(0xFF898376),
    isDark = false,
)

internal val DarkSayItColors = SayItColors(
    background = Color(0xFF121110),
    secondaryBackground = Color(0xFF1C1B19),
    mutedSurface = Color(0xFF393733),
    card = Color(0xFF1F1E1C),
    ink = Color(0xFFF2F0EA),
    secondary = Color(0xFFBDBAB1),
    inverse = Color(0xFF1B1A18),
    line = Color(0x24FFFFFF),
    good = Color(0xFFB9DCA6),
    goodBackground = Color(0xFF243020),
    warning = Color(0xFFFFB4A3),
    warningBackground = Color(0xFF3A1F19),
    danger = Color(0xFFFF9B88),
    field = Color(0xFF171615),
    fieldLine = Color(0xFF817E76),
    isDark = true,
)

val LocalSayItColors = staticCompositionLocalOf { LightSayItColors }

object SayItUrls {
    const val GROQ_KEYS = "https://console.groq.com/keys"
    const val GROQ_TUTORIAL = "https://jackle.pro/tools/sayIt-groq"
    const val PRIVACY = "https://github.com/chenjackle45/SayIt/blob/main/PRIVACY.md"
    const val GITHUB = "https://github.com/chenjackle45/SayIt"
    const val ISSUES = "https://github.com/chenjackle45/SayIt/issues"
}

@Composable
fun SayItTheme(
    appearance: AppearanceMode,
    content: @Composable () -> Unit,
) {
    val dark = when (appearance) {
        AppearanceMode.DARK -> true
        AppearanceMode.LIGHT -> false
        AppearanceMode.SYSTEM -> isSystemInDarkTheme()
    }
    val colors = if (dark) DarkSayItColors else LightSayItColors
    val m3Scheme = if (dark) {
        darkColorScheme(
            primary = colors.ink,
            onPrimary = colors.inverse,
            background = colors.background,
            onBackground = colors.ink,
            surface = colors.card,
            onSurface = colors.ink,
            surfaceVariant = colors.secondaryBackground,
            surfaceContainerHighest = colors.mutedSurface,
            outline = colors.secondary,
            onSurfaceVariant = colors.secondary,
            error = colors.danger,
        )
    } else {
        lightColorScheme(
            primary = colors.ink,
            onPrimary = colors.inverse,
            background = colors.background,
            onBackground = colors.ink,
            surface = colors.card,
            onSurface = colors.ink,
            surfaceVariant = colors.secondaryBackground,
            surfaceContainerHighest = colors.mutedSurface,
            outline = colors.secondary,
            onSurfaceVariant = colors.secondary,
            error = colors.danger,
        )
    }
    CompositionLocalProvider(LocalSayItColors provides colors) {
        MaterialTheme(colorScheme = m3Scheme) {
            ProvideTextStyle(TextStyle(fontFamily = FontFamily.SansSerif), content)
        }
    }
}

internal val AppFieldShape = RoundedCornerShape(14.dp)

@Composable
internal fun appFieldColors() = with(LocalSayItColors.current) {
    OutlinedTextFieldDefaults.colors(
        focusedContainerColor = field,
        unfocusedContainerColor = field,
        disabledContainerColor = field,
        errorContainerColor = field,
        unfocusedBorderColor = fieldLine,
        disabledBorderColor = fieldLine,
    )
}

@Composable
fun AppSeal(size: Dp = 40.dp) {
    // 跟 iPhone 一樣用真正的 App 圖示，不另畫黑底白字。
    Image(
        painter = painterResource(R.drawable.sayit_seal),
        contentDescription = "言字印章",
        modifier = Modifier.size(size).clip(RoundedCornerShape(size * 0.23f)),
    )
}

@Composable
fun AppTitle(text: String, sizeSp: Float = 32f, align: TextAlign = TextAlign.Start) {
    Text(
        text = text,
        color = LocalSayItColors.current.ink,
        fontSize = sizeSp.sp,
        lineHeight = (sizeSp * 1.25f).sp,
        fontWeight = FontWeight.SemiBold,
        fontFamily = FontFamily.Serif,
        textAlign = align,
    )
}

@Composable
fun AppPanel(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = LocalSayItColors.current
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = c.card,
        border = BorderStroke(1.dp, c.line),
    ) {
        Column(modifier = Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
fun AppRow(
    title: String,
    subtitle: String = "",
    icon: ImageVector? = null,
    chevron: Boolean = false,
    destructive: Boolean = false,
    warning: Boolean = false,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val c = LocalSayItColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .heightIn(min = 60.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (warning) c.warning else c.secondary,
                modifier = Modifier.size(24.dp),
            )
            Spacer(Modifier.width(12.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = if (destructive) c.danger else c.ink,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
            )
            if (subtitle.isNotEmpty()) {
                Spacer(Modifier.height(3.dp))
                Text(
                    text = subtitle,
                    color = if (warning) c.warning else c.secondary,
                    fontSize = 13.5.sp,
                    lineHeight = 18.sp,
                )
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(8.dp))
            trailing()
        }
        if (chevron) {
            Spacer(Modifier.width(6.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = c.secondary,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
fun AppPrimaryButton(
    title: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val c = LocalSayItColors.current
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = c.ink,
            contentColor = c.inverse,
            disabledContainerColor = c.mutedSurface,
            disabledContentColor = c.secondary,
        ),
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
    ) {
        Text(text = title, fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
    }
}

@Composable
fun AppSegments(
    titles: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    subtitles: List<String?> = emptyList(),
) {
    val c = LocalSayItColors.current
    Row(
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        modifier = modifier
            .fillMaxWidth()
            .clip(AppFieldShape)
            .background(c.secondaryBackground)
            .border(1.dp, c.line, AppFieldShape)
            .padding(3.dp),
    ) {
        titles.forEachIndexed { idx, title ->
            val subtitle = subtitles.getOrNull(idx)
            val selected = idx == selectedIndex
            val color = if (selected) c.inverse else c.secondary
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .alpha(if (subtitle == null) 1f else 0.55f)
                    .background(if (selected) c.ink else Color.Transparent)
                    .clickable { onSelect(idx) },
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = title,
                        color = color,
                        fontSize = 16.sp,
                        textAlign = TextAlign.Center,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (subtitle != null) Text(subtitle, color = color, fontSize = 11.sp, textAlign = TextAlign.Center)
                }
            }
        }
    }
}

@Composable
fun AppEmpty(
    icon: ImageVector,
    title: String,
    subtitle: String,
) {
    val c = LocalSayItColors.current
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .padding(20.dp),
    ) {
        Icon(icon, null, Modifier.size(60.dp).background(c.mutedSurface, RoundedCornerShape(20.dp)).padding(16.dp), tint = c.ink)
        Spacer(Modifier.height(16.dp))
        AppTitle(title, 22f, TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(subtitle, color = c.secondary, fontSize = 14.sp, lineHeight = 22.sp, textAlign = TextAlign.Center)
    }
}

fun formatDurationMs(ms: Long): String {
    return when {
        ms >= 3_600_000L -> "%.1f 小時".format(ms / 3_600_000.0)
        ms >= 60_000L -> "%.1f 分鐘".format(ms / 60_000.0)
        else -> "%.1f 秒".format(ms / 1000.0)
    }
}
