package tw.jackle.sayit.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UndoTrackerTest {
    @Test
    fun allowsUndoOnlyWhenExactContextMatches() {
        val tracker = UndoTracker()
        tracker.recordInsertion("明天見", "doc-1")

        assertTrue(tracker.canUndo("doc-1", "嗨，明天見", hasSelection = false))
        // Different document
        assertFalse(tracker.canUndo("doc-2", "嗨，明天見", hasSelection = false))
        // Active selection
        assertFalse(tracker.canUndo("doc-1", "嗨，明天見", hasSelection = true))
        // Equal-length rewrite
        assertFalse(tracker.canUndo("doc-1", "嗨，後天見", hasSelection = false))
        // Truncated context shorter than inserted text
        assertFalse(tracker.canUndo("doc-1", "天見", hasSelection = false))

        assertEquals(3, tracker.consumeUndoLength("doc-1", "嗨，明天見", hasSelection = false))
        // Cannot undo twice
        assertFalse(tracker.canUndo("doc-1", "嗨，明天見", hasSelection = false))
    }

    @Test
    fun manualKeyInvalidatesUndoImmediately() {
        val tracker = UndoTracker()
        tracker.recordInsertion("好", "doc-1")
        tracker.invalidate()
        assertFalse(tracker.canUndo("doc-1", "好好", hasSelection = false))
    }
}
