package tw.jackle.sayit.ui

import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jackle.sayit.ime.KeyboardUiState
import tw.jackle.sayit.ime.SayItKeyboardView
import tw.jackle.sayit.ui.theme.DarkSayItColors
import tw.jackle.sayit.ui.theme.LightSayItColors

class KeyboardLayoutTest {
    @Test
    fun shortScreensIncludeNavigationInFortyPercentBudget() {
        for (scale in listOf(1f, 1.5f, 2.625f, 3f)) {
            val boundary = kotlin.math.ceil(700 * scale).toInt()
            for (pixels in listOf((560 * scale).toInt(), (640 * scale).toInt(), boundary - 1, boundary, (840 * scale).toInt())) {
                val limit = SayItKeyboardView.keyboardHeightLimit(pixels, scale)
                assertEquals(if (pixels < boundary) pixels * 2 / 5 else pixels * 45 / 100, limit)
            }
        }
    }

    @Test
    fun pendingAudioTakesPrecedenceOverSelection() {
        val idle = KeyboardUiState()
        assertEquals("先選取要改的字", idle.respeakHint)
        assertNull(idle.copy(hasSelection = true).respeakHint)
        for (selected in listOf(false, true)) {
            assertEquals("請先重送或放棄錄音", idle.copy(hasSelection = selected, pendingDurationSeconds = 0).respeakHint)
        }
    }

    @Test
    fun disabledLabelsAndEmptyIconsHaveDistinctSurfaces() {
        for (colors in listOf(LightSayItColors, DarkSayItColors)) {
            val surface = colors.mutedSurface.luminance() + 0.05f
            val text = colors.secondary.luminance() + 0.05f
            assertEquals(1f, colors.mutedSurface.alpha)
            assertEquals(1f, colors.secondary.alpha)
            assertTrue(maxOf(surface, text) / minOf(surface, text) >= 3f)
            for (background in listOf(colors.card, colors.background)) {
                val base = background.luminance() + 0.05f
                assertTrue((if (colors.isDark) surface / base else base / surface) >= 1.15f)
            }
        }
    }
}
