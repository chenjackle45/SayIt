package tw.jackle.sayit.ime

import org.junit.Assert.*
import org.junit.Test

class VoiceRowTest {
    @Test fun onlySuccessfulVoiceCommaInSameEditorAtExpectedCaret() {
        val editor = String(charArrayOf('a'))
        val mark = createVoiceComma(editor, "甲，", 3..5, true)!!
        assertTrue(mark.matches(editor, "甲，", 5..5, false))
        assertFalse(mark.matches(String(charArrayOf('a')), "甲，", 5..5, false))
        assertFalse(mark.matches(editor, "乙，", 5..5, false))
        assertFalse(mark.matches(editor, null, 5..5, false))
        assertFalse(mark.matches(editor, "甲，", null, false))
        assertFalse(mark.matches(editor, "甲，", 5..6, false))
        assertFalse(mark.matches(editor, "甲，", 6..6, false))
        assertFalse(mark.matches(editor, "甲，", 5..5, true))
        assertNull(createVoiceComma(editor, "甲，", 3..3, false))
        assertNull(createVoiceComma(editor, "甲，", null, true))
        assertNull(createVoiceComma(null, "甲，", 3..3, true))
        assertNull(createVoiceComma(editor, "甲,", 3..3, true))
        assertNull(createVoiceComma(editor, "，甲", 3..3, true))
    }

    @Test fun candidateUsesLocalCoordinatesAndExcludesOutsideEdges() {
        listOf("。", "？", "！", "、").forEachIndexed { index, mark ->
            assertEquals(mark, candidateAt(index * 48f, 0f, 192, 48, false))
        }
        assertNull(candidateAt(-1f, 2f, 192, 48, false))
        assertNull(candidateAt(192f, 2f, 192, 48, false))
        assertNull(candidateAt(1f, -1f, 192, 48, false))
        assertNull(candidateAt(1f, 48f, 192, 48, false))
    }

    @Test fun highlightTracksSlideExitAndReturnBeforeRelease() {
        assertEquals(listOf("。", "。", "？", "！", null, "。"),
            listOf(24f to 80f, 24f to 24f, 72f to 24f, 120f to 24f, 120f to 50f, 24f to 80f).map { (x, y) ->
                candidateAt(x, y, 192, 48, y >= 54f)
            })
    }

    @Test fun fitUsesMeasuredCaptionIncludingIconAndGap() {
        assertTrue(fitsCaption(100, 24, 8, 68))
        assertFalse(fitsCaption(99, 24, 8, 68))
        assertFalse(fitsCaption(100, 22, 8, 88))
    }

    @Test fun reduceBarsBeforeDroppingArrow() {
        assertEquals(RecordingFit(14, true), recordingFit(120, 26, 1f))
        assertEquals(RecordingFit(7, true), recordingFit(128, 52, 2f))
        assertEquals(RecordingFit(5, true), recordingFit(49, 26, 1f))
        assertEquals(RecordingFit(5, false), recordingFit(48, 26, 1f))
        assertEquals(RecordingFit(5, false), recordingFit(32, 26, 1f))
    }
}
