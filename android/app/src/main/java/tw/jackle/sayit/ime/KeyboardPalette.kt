package tw.jackle.sayit.ime

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import tw.jackle.sayit.core.storage.AppearanceMode

/**
 * 視覺色票直接對齊 ios/Shared/KeyboardTokens.swift（docs/demos/ios-keyboard/v2.html）。
 */
data class KeyboardPalette(
    val panel: Int,
    val key: Int,
    val ink: Int,
    val function: Int,
    val functionInk: Int,
    val primary: Int,
    val primaryInk: Int,
    val hint: Int,
    val secondary: Int,
    val capsule: Int,
    val capsuleInk: Int,
    val toggleTrack: Int,
    val toggleThumb: Int,
    val toggleOn: Int,
    val toggleOff: Int,
    val tabOn: Int,
    val tabInk: Int,
    val tabOff: Int,
    val card: Int,
    val cardInk: Int,
    val cardSecondary: Int,
    val warning: Int,
    val warningBg: Int,
    val success: Int,
    val successBg: Int,
    val line: Int,
    val recording: Int,
) {
    companion object {
        private fun argb(alpha: Float, rgb: Int): Int {
            val a = (alpha * 255f).toInt().coerceIn(0, 255)
            return Color.argb(a, (rgb shr 16) and 0xFF, (rgb shr 8) and 0xFF, rgb and 0xFF)
        }

        private fun rgb(value: Int): Int = argb(1f, value)

        val Light = KeyboardPalette(
            panel = rgb(0xEAE6DD),
            key = rgb(0xFDFCF9),
            ink = rgb(0x1B1A18),
            function = rgb(0xD5D0C5),
            functionInk = rgb(0x1B1A18),
            primary = rgb(0x1B1A18),
            primaryInk = rgb(0xFBFAF6),
            hint = rgb(0x36342F),
            secondary = rgb(0x55524B),
            capsule = rgb(0x1B1A18),
            capsuleInk = rgb(0xFBFAF6),
            toggleTrack = argb(0.10f, 0x1B1A18),
            toggleThumb = rgb(0xFDFCF9),
            toggleOn = rgb(0x1B1A18),
            toggleOff = rgb(0x4A4740),
            tabOn = rgb(0x1B1A18),
            tabInk = rgb(0xFBFAF6),
            tabOff = rgb(0x3B3934),
            card = rgb(0xFBFAF6),
            cardInk = rgb(0x1B1A18),
            cardSecondary = rgb(0x45423C),
            warning = rgb(0x6F1D0F),
            warningBg = rgb(0xF4E3DC),
            success = rgb(0x355A29),
            successBg = rgb(0xE7ECDF),
            line = argb(0.18f, 0x1B1A18),
            recording = rgb(0xD8573C),
        )

        val Dark = KeyboardPalette(
            panel = rgb(0x1E1D20),
            key = rgb(0x454449),
            ink = rgb(0xF6F5F1),
            function = rgb(0x302F33),
            functionInk = rgb(0xF6F5F1),
            primary = rgb(0xF2F0EA),
            primaryInk = rgb(0x1B1A18),
            hint = rgb(0xDCDAD3),
            secondary = rgb(0xCFCCC4),
            capsule = rgb(0xF2F0EA),
            capsuleInk = rgb(0x1B1A18),
            toggleTrack = argb(0.12f, 0xFFFFFF),
            toggleThumb = rgb(0x5A595F),
            toggleOn = rgb(0xFFFFFF),
            toggleOff = rgb(0xD2CFC8),
            tabOn = rgb(0xF2F0EA),
            tabInk = rgb(0x1B1A18),
            tabOff = rgb(0xDCDAD3),
            card = rgb(0x2C2B2F),
            cardInk = rgb(0xF6F5F1),
            cardSecondary = rgb(0xD5D2CA),
            warning = rgb(0xFFB4A3),
            warningBg = rgb(0x3A1F19),
            success = rgb(0xB9DCA6),
            successBg = rgb(0x243020),
            line = argb(0.22f, 0xFFFFFF),
            recording = rgb(0xD8573C),
        )

        fun resolve(context: Context, mode: AppearanceMode): KeyboardPalette {
            val isDark = when (mode) {
                AppearanceMode.DARK -> true
                AppearanceMode.LIGHT -> false
                AppearanceMode.SYSTEM -> {
                    val mask = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
                    mask == Configuration.UI_MODE_NIGHT_YES
                }
            }
            return if (isDark) Dark else Light
        }
    }
}
