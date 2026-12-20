package tw.jackle.sayit.floating

import kotlinx.coroutines.*
import tw.jackle.sayit.SayItApplication
import tw.jackle.sayit.core.audio.AudioRecorder
import tw.jackle.sayit.core.audio.PcmRecorder
import tw.jackle.sayit.core.session.*
import tw.jackle.sayit.core.storage.ImeEnvironmentHelper
import tw.jackle.sayit.core.storage.KeyReadResult
import tw.jackle.sayit.core.text.EnhancementProvider
import java.io.File
import java.util.UUID

/** 由 App 持有，服務解除綁定後仍能等所有寫檔工作結束。 */
internal class FloatingRecording(private val app: SayItApplication) {
    val session = RecordingSession(app.recordStore.floatingRecordingsDir)
    val input = FloatingInput()
    var refresh: (() -> Unit)? = null
    @Volatile var level: ((Double) -> Unit)? = null
    /** 從說明頁去系統設定時，開好就帶使用者回來。 */
    var returnAfterEnabling = false
    var error: String? = null
        private set
    private val jobs = SupervisorJob()
    private val scope = CoroutineScope(jobs + Dispatchers.Main.immediate)
    private var upload: Job? = null
    private var recorder: PcmRecorder? = null
    private var deletion: Job? = null

    fun issue(): String? {
        val problem = ImeEnvironmentHelper.firstIssue(
            ImeEnvironmentHelper.hasMicrophonePermission(app),
            app.vault.readKey(EnhancementProvider.GROQ),
            ImeEnvironmentHelper.isOnline(app),
        )
        if (problem != null) return problem.title
        val prefs = app.preferences
        if (!prefs.groqAudioConsent) return "尚未同意傳送錄音"
        val provider = prefs.enhancementProvider
        if (prefs.enhancementEnabled && prefs.enhancementConsentFor(provider) == null &&
            app.vault.readKey(provider) is KeyReadResult.Present) return "尚未同意傳送文字"
        return null
    }

    fun hide(disabled: Boolean) {
        if (session.state == SessionState.Recording) {
            recorder?.stop()
            session.preserve()
        } else if (session.state == SessionState.Transcribing) {
            if (disabled) {
                upload?.cancel()
                session.preserve()
            } else {
                session.observeInputChange(InputChangeKind.DOCUMENT_CHANGED)
            }
        }
    }

    fun discard() {
        recorder?.stop()
        if (session.state == SessionState.Transcribing) upload?.cancel()
        session.cancel()
        error = null
        refresh?.invoke()
    }

    suspend fun deleteAll() {
        deletion?.let { return it.join() }
        deletion = currentCoroutineContext().job
        try {
            recorder?.stop()
            session.preserve()
            // 包含已取消但尚未退出的網路工作，以及已插入後仍在寫入的歷史。
            val pending = jobs.children.toList()
            pending.forEach { it.cancel() }
            pending.joinAll()
            session.cancel()
            error = null
            refresh?.invoke()
            withContext(Dispatchers.IO) { app.recordStore.deleteAll() }
        } finally {
            deletion = null
        }
    }

    fun startOrRetry() {
        if (deletion != null) return
        error = null
        val id = UUID.randomUUID()
        if (session.pendingDurationSeconds != null) {
            session.retry(id)?.let { send(id, it) }
            return
        }
        if (!session.begin(id, input.token)) {
            error = session.lastError
            return
        }
        val capture = app.recorderFactory()
        recorder = capture
        capture.start(
            onStarted = { session.markStarted(id) },
            onChunk = { bytes, length, rms ->
                level?.invoke(AudioRecorder.waveLevel(rms))
                session.appendPcm(id, bytes, length) && !session.hasReachedLimit
            },
            onStopped = { reason ->
                scope.launch {
                    if (session.id != id || session.state != SessionState.Recording) return@launch
                    if (session.hasReachedLimit) {
                        stop(RecordingEndReason.TIME_LIMIT)
                    } else {
                        error = reason ?: session.lastError ?: "錄音中斷"
                        session.preserve()
                    }
                    refresh?.invoke()
                }
            },
        )
    }

    fun stop(reason: RecordingEndReason) {
        val id = session.id ?: return
        recorder?.stop()
        session.finish(id, reason)?.let { send(id, it) }
    }

    private fun send(id: UUID, file: File) {
        val duration = session.sampleCount * 1000L / RecordingSession.SAMPLE_RATE
        upload = scope.launch {
            val record = app.processRecording(session, id, file, duration) { outcome ->
                input.receive(session, id, outcome.text)
            }
            refresh?.invoke()
            if (record != null) withContext(Dispatchers.IO) {
                runCatching {
                    app.recordStore.append(record, app.preferences.savesRecords, app.preferences.recordRetention)
                }
            }
        }
    }
}
