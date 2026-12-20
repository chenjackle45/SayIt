package tw.jackle.sayit.floating

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import tw.jackle.sayit.SayItApplication
import tw.jackle.sayit.core.audio.PcmRecorder
import tw.jackle.sayit.core.session.*
import tw.jackle.sayit.core.storage.AppPreferences
import tw.jackle.sayit.core.storage.LocalRecordStore
import tw.jackle.sayit.core.sync.MemoryPreferences

@OptIn(ExperimentalCoroutinesApi::class)
class FloatingRecordingTest {
    @get:Rule val temp = TemporaryFolder()
    private val app = SayItApplication()
    private lateinit var recording: FloatingRecording
    private lateinit var stopped: (String?) -> Unit
    private var stops = 0

    @Before fun setup() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        // JVM 不啟動 Android 的 Application.onCreate，僅裝入本機測試資料。
        for ((name, value) in listOf("recordStore" to LocalRecordStore(temp.root),
            "preferences" to AppPreferences(MemoryPreferences().prefs))) {
            app.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(app, value)
        }
        app.recorderFactory = {
            object : PcmRecorder {
                override fun start(
                    onStarted: () -> Unit,
                    onChunk: (ByteArray, Int, Double) -> Boolean,
                    onStopped: (String?) -> Unit,
                ) {
                    stopped = onStopped
                    onStarted()
                    assertTrue(onChunk(ByteArray(32000), 32000, 0.0))
                }
                override fun stop() { stops++ }
            }
        }
        recording = FloatingRecording(app)
    }

    @After fun reset() = Dispatchers.resetMain()

    @Test fun hidePreservesAndDiscardIgnoresLateStop() {
        recording.startOrRetry()
        val late = stopped
        recording.hide(false)
        assertEquals(1, stops)
        assertEquals(1, recording.session.pendingDurationSeconds)
        recording.discard()
        assertTrue(app.recordStore.floatingRecordingsDir.listFiles()!!.isEmpty())
        recording.startOrRetry()
        late("前一次的錯誤")
        assertEquals(SessionState.Recording, recording.session.state)
        stopped("麥克風被收回")
        assertEquals("麥克風被收回", recording.error)
        assertEquals(1, recording.session.pendingDurationSeconds)
        recording.discard()
        assertNull(recording.error)
    }

    @Test fun hiddenResultStaysManualAndDisabledDropsLateResult() {
        for (disabled in listOf(false, true)) {
            recording.startOrRetry()
            val session = recording.session
            val id = session.id!!
            session.finish(id, RecordingEndReason.USER_STOP)
            recording.input.select(3, 3)
            recording.hide(disabled)
            assertEquals(!disabled, recording.input.receive(session, id, "結果"))
            if (disabled) assertEquals(1, session.pendingDurationSeconds)
            else assertEquals(SessionState.ReadyToInsert(false, "結果"), session.state)
            recording.discard()
        }
    }

    @Test fun revokedConsentFailsBeforeSendingAndRetryKeepsAudio() {
        recording.startOrRetry()
        val file = recording.session.audioFile!!
        recording.stop(RecordingEndReason.USER_STOP)
        assertEquals(1, stops)
        var updates = 0
        recording.refresh = { updates++ }
        repeat(2) {
            assertEquals(SessionState.Error(SessionFailure.UNKNOWN, "傳送同意已撤回，未送出"), recording.session.state)
            assertEquals(32000L, file.length())
            if (it == 0) recording.startOrRetry()
            assertEquals(1, updates)
        }
    }

    @Test fun discardStopsActiveRecorder() {
        recording.startOrRetry()
        recording.discard()
        assertEquals(1, stops)
        assertNull(recording.session.audioFile)
    }

    @Test fun deleteWaitsForInFlightWriterAndBlocksNewAudio() = runBlocking {
        recording.startOrRetry()
        val session = recording.session
        val file = session.audioFile!!
        var updates = 0
        recording.refresh = { updates++ }
        val jobs = recording.javaClass.getDeclaredField("jobs").apply { isAccessible = true }.get(recording) as Job
        val release = CompletableDeferred<Unit>()
        val late = java.io.File(app.recordStore.floatingRecordingsDir, "late.multipart")
        val writer = launch(jobs, start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                release.await()
                late.writeText("晚到的寫入")
            }
        }
        val first = launch(start = CoroutineStart.UNDISPATCHED) { recording.deleteAll() }
        try {
            assertTrue(writer.isCancelled)
            assertTrue(file.exists())
            assertNull(session.id)
            recording.startOrRetry()
            assertEquals(SessionState.Idle, session.state)
            launch(start = CoroutineStart.UNDISPATCHED) { recording.deleteAll() }
        } finally {
            release.complete(Unit)
        }
        first.join()
        writer.join()
        coroutineContext.job.children.toList().joinAll()
        assertFalse(late.exists())
        assertEquals(1, updates)
    }

    @Test fun deletionStopsRecordingAndInvalidatesLateCallback() = runBlocking {
        recording.startOrRetry()
        val file = recording.session.audioFile!!
        recording.deleteAll()
        stopped("刪除後的回呼")
        assertEquals(1, stops)
        assertNull(recording.error)
        assertFalse(file.exists())
        assertNull(recording.session.audioFile)
        assertTrue(recording.session.canBegin)
    }
}
