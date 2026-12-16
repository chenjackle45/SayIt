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

        assertTrue(session.begin(id, documentToken = "doc-1", startSelection = 5..5))
        session.markStarted(id)
        assertTrue(session.appendPcm(id, ByteArray(3200))) // 0.1s
        val file = session.finish(id, RecordingEndReason.USER_STOP)
        assertNotNull(file)
        assertEquals(SessionState.Transcribing, session.state)

        assertTrue(session.receive(id, "你好世界", currentDocumentToken = "doc-1", hasSelection = false, currentSelection = 5..5))
        assertEquals(SessionState.ReadyToInsert(true, "你好世界"), session.state)
        assertTrue(file!!.exists())

        var inserted: String? = null
        assertTrue(session.insertResult { inserted = it; true })
        assertEquals("你好世界", inserted)
        assertEquals(SessionState.Inserted, session.state)
        assertFalse("Audio should be deleted after successful insert", file.exists())
        // Single consumption guarantee
        assertFalse(session.insertResult { inserted = "duplicate"; true })
        assertEquals("你好世界", inserted)
    }

    @Test
    fun fallsBackToManualInsertOnAnyContextChange() {
        val changes = listOf(
            InputChangeKind.DOCUMENT_CHANGED,
            InputChangeKind.TEXT_CHANGED,
            InputChangeKind.KEY_PRESSED,
        )
        for (change in changes) {
            val dir = tempFolder.newFolder("rec-${change.name}")
            val session = RecordingSession(dir)
            val id = UUID.randomUUID()
            session.begin(id, documentToken = "doc-A", startSelection = 3..3)
            session.markStarted(id)
            session.appendPcm(id, ByteArray(3200))
            session.finish(id, RecordingEndReason.USER_STOP)

            session.observeInputChange(
                change,
                currentDocumentToken = if (change == InputChangeKind.DOCUMENT_CHANGED) "doc-B" else "doc-A",
            )
            session.receive(id, "結果", currentDocumentToken = "doc-A", hasSelection = false, currentSelection = 3..3)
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

    /** 開始錄音、錄下一點音訊、停止，回到 Transcribing。 */
    private fun recordedSession(name: String, startSelection: IntRange?, replacesSelection: Boolean = false): Pair<RecordingSession, UUID> {
        val session = RecordingSession(tempFolder.newFolder(name))
        val id = UUID.randomUUID()
        assertTrue(session.begin(id, documentToken = "doc", replacesSelection = replacesSelection, startSelection = startSelection))
        session.markStarted(id)
        assertTrue(session.appendPcm(id, ByteArray(3200)))
        assertNotNull(session.finish(id, RecordingEndReason.USER_STOP))
        return session to id
    }

    @Test
    fun absoluteSelectionAddsExtractOffset() {
        assertEquals(12..12, RecordingSession.absoluteSelection(10, 2, 2))
        assertEquals(32..35, RecordingSession.absoluteSelection(30, 5, 2))
        assertNull(RecordingSession.absoluteSelection(0, -1, -1))
    }

    @Test
    fun cursorMovedBeforeSelectionCallbackDoesNotAutoCommit() {
        // 游標從文件位置 12 移到 32；兩次摘錄起點不同、摘錄內位置都是 2；選取通知還沒到
        val (session, id) = recordedSession("moved", RecordingSession.absoluteSelection(10, 2, 2))
        session.receive(id, "丙", currentDocumentToken = "doc", currentSelection = RecordingSession.absoluteSelection(30, 2, 2))
        assertEquals(SessionState.ReadyToInsert(false, "丙"), session.state)
    }

    @Test
    fun cursorMoveDuringOrdinaryRecordingRequiresManualInsert() {
        val session = RecordingSession(tempFolder.newFolder("moved-recording"))
        val id = UUID.randomUUID()
        session.begin(id, documentToken = "doc", startSelection = 2..2)
        session.markStarted(id)
        session.appendPcm(id, ByteArray(3200))
        // 錄音中就點了別處（選取通知不再轉送，靠前後位置比對）
        session.finish(id, RecordingEndReason.USER_STOP)
        session.receive(id, "丙", currentDocumentToken = "doc", currentSelection = 1..1)
        assertEquals(SessionState.ReadyToInsert(false, "丙"), session.state)
    }

    @Test
    fun lateCallbackFromPreviousInsertStillAutoCommits() {
        // 游標一直在文件位置 2；上一段插入的 1→2 通知到轉錄階段才送達
        val (session, id) = recordedSession("late", RecordingSession.absoluteSelection(0, 2, 2))
        session.receive(id, "乙", currentDocumentToken = "doc", currentSelection = RecordingSession.absoluteSelection(1, 1, 1))
        assertEquals(SessionState.ReadyToInsert(true, "乙"), session.state)
    }

    @Test
    fun unavailableSelectionAlwaysRequiresManualInsert() {
        val cases = listOf<Pair<IntRange?, IntRange?>>(null to 2..2, 2..2 to null, null to null)
        cases.forEachIndexed { i, (start, current) ->
            val (session, id) = recordedSession("unavailable-$i", start)
            session.receive(id, "丙", currentDocumentToken = "doc", currentSelection = current)
            assertEquals("case $i", SessionState.ReadyToInsert(false, "丙"), session.state)
        }
    }

    @Test
    fun respeakSelectionAlwaysWaitsForConfirmation() {
        val (session, id) = recordedSession("respeak", 4..7, replacesSelection = true)
        session.receive(id, "新字", currentDocumentToken = "doc", hasSelection = true, currentSelection = 4..7)
        assertEquals(SessionState.ReadyToInsert(false, "新字"), session.state)
    }

    @Test
    fun rejectedCommitKeepsResultAndAudio() {
        val (session, id) = recordedSession("rejected", 2..2)
        val file = session.audioFile!!
        session.receive(id, "結果", currentDocumentToken = "doc", currentSelection = 2..2)
        assertEquals(SessionState.ReadyToInsert(true, "結果"), session.state)

        // 輸入框拒收（或連線不在）：結果與錄音都留著，改成手動待插入讓「點此插入」出現
        assertFalse(session.insertResult { false })
        assertEquals(SessionState.ReadyToInsert(false, "結果"), session.state)
        assertTrue(file.exists())

        // 從按鈕重試成功：只插入一次，成功後才刪錄音
        val inserted = mutableListOf<String>()
        assertTrue(session.insertResult { inserted.add(it); true })
        assertFalse(session.insertResult { inserted.add(it); true })
        assertEquals(listOf("結果"), inserted)
        assertFalse(file.exists())
        assertEquals(SessionState.Inserted, session.state)
    }

    @Test
    fun ordinaryDictationOverSelectionNeverAutoCommits() {
        // 選取第 4–7 字後按普通麥克風；插入前查選取文字逾時回 null（hasSelection=false），範圍仍是 4..7
        val (session, id) = recordedSession("over-selection", 4..7)
        session.receive(id, "丙", currentDocumentToken = "doc", hasSelection = false, currentSelection = 4..7)
        assertEquals(SessionState.ReadyToInsert(false, "丙"), session.state)
    }

    @Test
    fun lateChunkFromCancelledRunNeverLandsInNextRun() {
        val session = RecordingSession(tempFolder.newFolder("race"))
        val idA = UUID.randomUUID()
        session.begin(idA, documentToken = "doc", startSelection = 0..0)
        session.markStarted(idA)
        val fileA = session.audioFile!!

        // 舊一輪 A 的最後一塊：已確認是 A、還沒寫檔時暫停
        val paused = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        session.beforePcmWriteForTest = { paused.countDown(); release.await() }
        val writer = Thread { session.appendPcm(idA, ByteArray(320) { 1 }) }
        writer.start()
        assertTrue(paused.await(2, java.util.concurrent.TimeUnit.SECONDS))
        session.beforePcmWriteForTest = {}

        // 主執行緒此時取消 A、開始 B（有鎖時會等 A 寫完）
        val idB = UUID.randomUUID()
        val switcher = Thread {
            session.cancel()
            session.begin(idB, documentToken = "doc", startSelection = 0..0)
            session.markStarted(idB)
        }
        switcher.start()
        switcher.join(300)
        release.countDown()
        writer.join(2_000)
        switcher.join(2_000)

        val fileB = session.audioFile!!
        assertTrue(session.appendPcm(idB, ByteArray(320) { 2 }))
        assertTrue("B 只能有 B 的聲音", fileB.readBytes().all { it == 2.toByte() })
        assertEquals(320L, fileB.length())
        assertFalse("取消的 A 檔不能復活", fileA.exists())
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
