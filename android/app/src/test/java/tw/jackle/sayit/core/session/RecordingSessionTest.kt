package tw.jackle.sayit.core.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

class RecordingSessionTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun autoInsertsWhenContextUnchangedAndDeletesAudio() {
        val dir = tempFolder.newFolder("rec")
        val session = RecordingSession(dir)
        val id = UUID.randomUUID()

        assertTrue(session.begin(id, documentToken = "doc-1"))
        session.markStarted(id)
        assertTrue(session.appendPcm(id, ByteArray(3200))) // 0.1s
        val file = session.finish(id, RecordingEndReason.USER_STOP)
        assertNotNull(file)
        assertEquals(SessionState.Transcribing, session.state)

        assertTrue(session.receive(id, "你好世界", currentDocumentToken = "doc-1", hasSelection = false))
        assertEquals(SessionState.ReadyToInsert(true, "你好世界"), session.state)
        assertTrue(file!!.exists())

        var inserted: String? = null
        assertTrue(session.insertResult { inserted = it })
        assertEquals("你好世界", inserted)
        assertEquals(SessionState.Inserted, session.state)
        assertFalse("Audio should be deleted after successful insert", file.exists())
        // Single consumption guarantee
        assertFalse(session.insertResult { inserted = "duplicate" })
        assertEquals("你好世界", inserted)
    }

    @Test
    fun fallsBackToManualInsertOnAnyContextChange() {
        val changes = listOf(
            InputChangeKind.DOCUMENT_CHANGED,
            InputChangeKind.TEXT_CHANGED,
            InputChangeKind.SELECTION_CHANGED,
            InputChangeKind.KEY_PRESSED,
        )
        for (change in changes) {
            val dir = tempFolder.newFolder("rec-${change.name}")
            val session = RecordingSession(dir)
            val id = UUID.randomUUID()
            session.begin(id, documentToken = "doc-A")
            session.markStarted(id)
            session.appendPcm(id, ByteArray(3200))
            session.finish(id, RecordingEndReason.USER_STOP)

            session.observeInputChange(
                change,
                currentDocumentToken = if (change == InputChangeKind.DOCUMENT_CHANGED) "doc-B" else "doc-A",
            )
            session.receive(id, "結果", currentDocumentToken = "doc-A", hasSelection = false)
            assertEquals(
                "Change $change should disable auto-insert",
                SessionState.ReadyToInsert(false, "結果"),
                session.state,
            )
        }
    }

    @Test
    fun preservesAudioOnInterruptAndRecoversAcrossRestarts() {
        val dir = tempFolder.newFolder("rec-recover")
        val session1 = RecordingSession(dir)
        val id1 = UUID.randomUUID()
        session1.begin(id1, documentToken = "doc-1")
        session1.markStarted(id1)
        session1.appendPcm(id1, ByteArray(32_000 * 3)) // 3 seconds

        // Keyboard hidden -> preserve, do NOT upload, do NOT delete
        assertNull(session1.finish(id1, RecordingEndReason.KEYBOARD_HIDDEN))
        assertEquals(3, session1.pendingDurationSeconds)
        assertFalse("Cannot begin a new recording while pending exists", session1.canBegin)

        // Simulate IME restart
        val session2 = RecordingSession(dir)
        assertEquals(3, session2.pendingDurationSeconds)
        assertFalse(session2.canBegin)

        // Retry works and moves to Transcribing
        val id2 = UUID.randomUUID()
        val retryFile = session2.retry(id2)
        assertNotNull(retryFile)
        assertEquals(SessionState.Transcribing, session2.state)

        // Stale id1 cannot hijack session2
        assertFalse(session2.receive(id1, "stale", currentDocumentToken = "doc-1"))
        assertTrue(session2.receive(id2, "fresh", currentDocumentToken = "doc-1"))
        assertEquals(SessionState.ReadyToInsert(false, "fresh"), session2.state)
    }

    @Test
    fun explicitCancelDeletesAudioAndAllowsNextSession() {
        val dir = tempFolder.newFolder("rec-cancel")
        val session = RecordingSession(dir)
        val id = UUID.randomUUID()
        session.begin(id, documentToken = "doc-1")
        session.markStarted(id)
        session.appendPcm(id, ByteArray(32_000))
        val file = session.audioFile!!
        assertTrue(file.exists())

        session.cancel()
        assertFalse(file.exists())
        assertNull(session.pendingDurationSeconds)
        assertTrue(session.canBegin)
    }

    @Test
    fun cleansStaleMultipartFilesOlderThanOneDay() {
        val dir = tempFolder.newFolder("rec-stale")
        val stale = File(dir, "abc.boundary.multipart").apply {
            writeText("stale")
            setLastModified(1_000L)
        }
        val fresh = File(dir, "def.boundary.multipart").apply {
            writeText("fresh")
            setLastModified(90_000_000L)
        }
        RecordingSession(dir, nowMs = { 90_001_000L })
        assertFalse(stale.exists())
        assertTrue(fresh.exists())
    }

    @Test
    fun formatsTimerAndCountdownAtNineThirty() {
        assertEquals("0:05", RecordingSession.formatRecordingTime(5))
        assertEquals("9:29", RecordingSession.formatRecordingTime(569))
        assertEquals("剩餘 30 秒", RecordingSession.formatRecordingTime(570))
        assertEquals("剩餘 0 秒", RecordingSession.formatRecordingTime(600))
        assertEquals("上一段沒送出（1 分 15 秒）", RecordingSession.formatPendingTitle(75))
    }
}
