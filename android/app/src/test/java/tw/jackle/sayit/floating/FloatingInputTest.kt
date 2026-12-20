package tw.jackle.sayit.floating

import android.text.InputType.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tw.jackle.sayit.core.session.*

class FloatingInputTest {
    @get:Rule val temp = TemporaryFolder()
    private val input = FloatingInput()

    @Test fun consentAndKeyboardBeforeReadingWindows() {
        input.change(TYPE_CLASS_TEXT, 0, 0)
        assertFalse(input.canShow(false, false) { error("未同意不能查視窗") })
        assertFalse(input.canShow(true, true) { error("自己的鍵盤不必查視窗") })
        assertFalse(input.canShow(true, false) { false })
        assertTrue(input.canShow(true, false) { true })
    }

    @Test fun filtersAllPasswordVariationsEvenWithFlags() {
        for (type in listOf(TYPE_NULL, TYPE_CLASS_TEXT or TYPE_TEXT_VARIATION_PASSWORD,
            TYPE_CLASS_TEXT or TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, TYPE_CLASS_TEXT or TYPE_TEXT_VARIATION_WEB_PASSWORD,
            TYPE_CLASS_NUMBER or TYPE_NUMBER_VARIATION_PASSWORD)) {
            input.change(type or TYPE_TEXT_FLAG_NO_SUGGESTIONS, 0, 0)
            assertFalse(input.canShow(true, false) { true })
        }
        for (type in listOf(TYPE_CLASS_TEXT or TYPE_TEXT_VARIATION_WEB_EDIT_TEXT, TYPE_CLASS_PHONE,
            TYPE_CLASS_NUMBER, TYPE_CLASS_DATETIME, TYPE_CLASS_TEXT or TYPE_TEXT_VARIATION_URI)) {
            input.change(type, 0, 0)
            assertTrue(input.canShow(true, false) { true })
        }
    }

    private fun auto(start: Int = 0, end: Int = start, change: () -> Unit): Boolean {
        input.change(TYPE_CLASS_TEXT, start, end)
        val session = RecordingSession(temp.newFolder())
        assertTrue(session.begin(documentToken = input.token))
        val id = session.id!!
        session.markStarted(id)
        session.appendPcm(id, ByteArray(32))
        session.finish(id, RecordingEndReason.USER_STOP)
        change()
        assertTrue(input.receive(session, id, "一段話"))
        return (session.state as SessionState.ReadyToInsert).automatically
    }

    @Test fun cursorMovementAllowedButSelectionRequiresTap() {
        assertTrue(auto { input.select(3, 3) })
        assertFalse(auto(0, 3) {})
        assertFalse(auto { input.select(3, 0) })
        assertFalse(auto(-1) {})
    }

    @Test fun restartAndFinishEachInvalidateInputEvenForIdenticalEditors() {
        assertFalse(auto { input.change(TYPE_CLASS_TEXT, 0, 0) })
        assertFalse(auto { input.change(TYPE_NULL, 0, 0) })
    }

    private fun insertAt(start: Int, end: Int = start) {
        input.change(TYPE_CLASS_TEXT, start, end)
        input.willInsert("一段話")
    }

    @Test fun undoOnlyWhileCursorStaysRightAfterInsertedText() {
        insertAt(2)
        assertFalse(input.canUndo)
        input.select(2, 2) // 插入前最後一次回報晚到
        input.select(5, 5)
        assertTrue(input.canUndo)
        assertEquals(3, input.takeUndo())
        assertEquals(0, input.takeUndo())

        // 打字、選取、換輸入框後都不再提供；游標回到原處也一樣
        for (change in listOf({ input.select(6, 6) }, { input.select(4, 5) },
            { input.select(5, 5, composing = true) }, { input.change(TYPE_CLASS_TEXT, 5, 5) })) {
            insertAt(2)
            input.select(5, 5)
            change()
            assertFalse(input.canUndo)
            input.select(5, 5)
            assertFalse(input.canUndo)
        }
        // 還沒回報插入完成就先動到別處
        insertAt(2); input.select(9, 9); input.select(5, 5)
        assertFalse(input.canUndo)
    }

    @Test fun noUndoWhenSelectionWasReplacedOrCursorUnknown() {
        insertAt(0, 3); input.select(3, 3)
        assertFalse(input.canUndo)
        insertAt(-1); input.select(2, 2)
        assertFalse(input.canUndo)
        // 金額欄有 123，寫入「4。」被改成 1,234：游標剛好多兩格
        input.change(TYPE_CLASS_NUMBER, 3, 3); input.willInsert("4。"); input.select(5, 5)
        assertFalse(input.canUndo)
    }
}
