package tw.jackle.sayit.core.session

import java.io.File
import java.io.FileOutputStream
import java.util.UUID

enum class RecordingEndReason(val message: String) {
    USER_STOP("手動停止"),
    CANCELLED("取消"),
    KEYBOARD_HIDDEN("鍵盤離開"),
    TIME_LIMIT("已錄滿 10 分鐘"),
    AUDIO_LOST("麥克風被系統收回"),
    FAILURE("錄音失敗"),
}

enum class SessionFailure(val message: String) {
    TIMEOUT("Groq 轉文字逾時，可重送同一段錄音"),
    UNAUTHORIZED("金鑰無效（401），請在 SayIt App 更換金鑰後重送"),
    NO_SPEECH("沒聽到內容，可重送或放棄這段錄音"),
    RATE_LIMITED("Groq 請求過多或額度已用完（429），請稍後重送"),
    OFFLINE("目前離線，請連上網路後重送"),
    SERVER_ERROR("Groq 服務暫時異常，請稍後重送"),
    UNKNOWN("轉文字失敗，可重送同一段錄音"),
    EDIT_FAILED("選取的字沒有變，可重送同一段錄音"),
}

sealed class SessionState {
    data object Idle : SessionState()
    data object Recording : SessionState()
    data object Transcribing : SessionState()
    data class ReadyToInsert(val automatically: Boolean, val previewText: String) : SessionState()
    data object Inserted : SessionState()
    data class Error(val failure: SessionFailure, val detail: String = failure.message) : SessionState()
}

enum class InputChangeKind {
    DOCUMENT_CHANGED,
    TEXT_CHANGED,
    KEY_PRESSED,
}

/**
 * 單段錄音工作階段狀態機：
 * - PCM 音訊以 16kHz / Mono / Int16 串流追加在 recordings/<id>.pcm
 * - 重啟只依檔長復原待重送，不依賴額外狀態檔
 * - 說修改指令的錄音檔名多 -edit，重開後才知道內容是指令；選取的字不寫檔
 * - 任何中斷／錯誤都保留原檔供手動重送，僅在插入成功或明確 cancel() 時刪除
 */
class RecordingSession(
    private val recordingsDir: File,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    var state: SessionState = SessionState.Idle
        private set
    var id: UUID? = null
        private set
    var audioFile: File? = null
        private set(value) {
            if (value == null) editTarget = null
            field = value
        }
    /** 這段錄音要修改的字；重開 App 後就沒有了，只剩檔名看得出是指令。 */
    var editTarget: EditTarget? = null
        private set
    val isEdit: Boolean
        get() = audioFile?.nameWithoutExtension?.endsWith(EDIT_SUFFIX) == true
    var sampleCount: Int = 0
        private set
    var lastError: String? = null
        private set

    private var hasStarted: Boolean = false
    private var isRecoveryBlocked: Boolean = false
    private var documentToken: String? = null
    private var isInsertionContextUnchanged: Boolean = false
    /** 開始錄音時輸入框的選取範圍（文件絕對位置）；查不到時為 null，結果一律轉手動插入。 */
    private var startSelection: IntRange? = null
    // 錄音執行緒寫 PCM、主執行緒取消／換輪都經過 @Synchronized 方法，舊一輪的最後一塊不會寫進新一輪或讓刪掉的檔復活
    private val ledger = InsertionLedger()

    /** 測試用：在確認是本輪、還沒寫檔之間暫停，用來重現跨輪寫檔的競態。 */
    internal var beforePcmWriteForTest: () -> Unit = {}

    val hasReachedLimit: Boolean
        get() = sampleCount >= MAXIMUM_SAMPLES

    val elapsedSeconds: Int
        get() = sampleCount / SAMPLE_RATE

    val canBegin: Boolean
        get() = state == SessionState.Inserted ||
            (audioFile == null && state != SessionState.Recording && !isRecoveryBlocked)

    val pendingDurationSeconds: Int?
        get() {
            if (sampleCount <= 0 || audioFile == null) return null
            return when (state) {
                is SessionState.Idle, is SessionState.Error -> sampleCount / SAMPLE_RATE
                else -> null
            }
        }

    init {
        recover()
    }

    @Synchronized
    fun recover() {
        isRecoveryBlocked = false
        try {
            if (!recordingsDir.exists()) {
                lastError = null
                return
            }
            val files = recordingsDir.listFiles().orEmpty()
            val currentAudio = audioFile
            if (currentAudio != null && files.none { it.name == currentAudio.name }) {
                audioFile = null
                sampleCount = 0
            }
            val now = nowMs()
            for (file in files) {
                if (file.extension == "multipart" && now - file.lastModified() > 86_400_000L) {
                    file.delete()
                }
            }
            if (audioFile == null) {
                val pcm = files
                    .filter { it.extension == "pcm" }
                    .sortedBy { it.name }
                    .firstOrNull { (it.length() / 2L) > 0L }
                if (pcm != null) {
                    audioFile = pcm
                    sampleCount = (pcm.length() / 2L).toInt()
                }
            }
            lastError = null
        } catch (e: Exception) {
            isRecoveryBlocked = true
            lastError = "無法讀取待重送錄音：${e.message}"
        }
    }

    @Synchronized
    fun begin(
        sessionId: UUID = UUID.randomUUID(),
        documentToken: String? = null,
        startSelection: IntRange? = null,
        editTarget: EditTarget? = null,
    ): Boolean {
        if (!canBegin) return false
        removeAudio()
        lastError = null
        try {
            if (!recordingsDir.exists() && !recordingsDir.mkdirs()) {
                lastError = "無法建立錄音資料夾"
                return false
            }
            val file = File(recordingsDir, "$sessionId${if (editTarget != null) EDIT_SUFFIX else ""}.pcm")
            file.writeBytes(ByteArray(0))
            audioFile = file
        } catch (e: Exception) {
            lastError = "無法建立錄音檔：${e.message}"
            return false
        }
        this.id = sessionId
        this.editTarget = editTarget
        this.documentToken = documentToken
        this.startSelection = startSelection
        this.sampleCount = 0
        this.hasStarted = false
        this.isRecoveryBlocked = false
        this.isInsertionContextUnchanged = true
        this.state = SessionState.Recording
        ledger.begin(sessionId)
        return true
    }

    @Synchronized
    fun markStarted(sessionId: UUID) {
        if (id != sessionId || state != SessionState.Recording) return
        hasStarted = true
    }

    @Synchronized
    fun appendPcm(sessionId: UUID, bytes: ByteArray, length: Int = bytes.size): Boolean {
        if (id != sessionId || state != SessionState.Recording || !hasStarted) return false
        val target = audioFile ?: return false
        if (hasReachedLimit) return false
        beforePcmWriteForTest()
        val availableSamples = (length / 2).coerceAtMost(MAXIMUM_SAMPLES - sampleCount)
        if (availableSamples <= 0) return false
        return try {
            FileOutputStream(target, true).use { out ->
                out.write(bytes, 0, availableSamples * 2)
            }
            sampleCount += availableSamples
            true
        } catch (e: Exception) {
            lastError = "無法保存錄音：${e.message}"
            false
        }
    }

    @Synchronized
    fun finish(sessionId: UUID, reason: RecordingEndReason): File? {
        if (id != sessionId || state != SessionState.Recording) return null
        if (reason == RecordingEndReason.CANCELLED) {
            cancel()
            return null
        }
        val canUpload = (reason == RecordingEndReason.USER_STOP ||
            (reason == RecordingEndReason.TIME_LIMIT && hasReachedLimit)) && sampleCount > 0
        if (!canUpload) {
            preserve()
            return null
        }
        state = SessionState.Transcribing
        hasStarted = false
        return audioFile
    }

    @Synchronized
    fun retry(sessionId: UUID = UUID.randomUUID()): File? {
        val file = audioFile ?: return null
        if (pendingDurationSeconds == null || !file.exists()) return null
        this.id = sessionId
        this.startSelection = null
        this.isInsertionContextUnchanged = false
        this.state = SessionState.Transcribing
        ledger.begin(sessionId)
        return file
    }

    @Synchronized
    fun observeInputChange(change: InputChangeKind, currentDocumentToken: String? = null) {
        if (state != SessionState.Recording && state != SessionState.Transcribing) return
        when (change) {
            InputChangeKind.DOCUMENT_CHANGED -> {
                if (currentDocumentToken != documentToken) {
                    isInsertionContextUnchanged = false
                }
            }
            InputChangeKind.TEXT_CHANGED,
            InputChangeKind.KEY_PRESSED -> {
                isInsertionContextUnchanged = false
            }
        }
    }

    @Synchronized
    fun receive(
        sessionId: UUID,
        text: String,
        currentDocumentToken: String? = null,
        hasSelection: Boolean = false,
        currentSelection: IntRange? = null,
        requireUnmovedCursor: Boolean = true,
        selectedText: String? = null,
    ): Boolean {
        if (id != sessionId || state != SessionState.Transcribing) return false
        ledger.receive(sessionId, text)
        val start = startSelection
        val target = editTarget
        val sameSelection = if (target != null) {
            currentSelection == target.range && selectedText == target.text
        } else {
            !hasSelection &&
                (!requireUnmovedCursor || (start != null && start.first == start.last && start == currentSelection))
        }
        val autoInsert = documentToken != null &&
            documentToken == currentDocumentToken &&
            isInsertionContextUnchanged &&
            sameSelection
        state = SessionState.ReadyToInsert(automatically = autoInsert, previewText = text)
        return true
    }

    @Synchronized
    fun fail(sessionId: UUID, failure: SessionFailure, detail: String = failure.message) {
        if (id != sessionId || state != SessionState.Transcribing) return
        preserve()
        state = SessionState.Error(failure, detail)
    }

    fun consume(sessionId: UUID): String? {
        val text = ledger.consume(sessionId) ?: return null
        id = null
        state = SessionState.Inserted
        return text
    }

    /**
     * 把結果寫進輸入框。[insertText] 回傳是否真的寫進去；
     * 寫入失敗時保留結果與錄音，並改成手動待插入，讓使用者從「點此插入」重試。
     */
    @Synchronized
    fun insertResult(insertText: (String) -> Boolean): Boolean {
        val currentId = id ?: return false
        val text = ledger.peek(currentId) ?: return false
        if (!insertText(text)) {
            state = SessionState.ReadyToInsert(automatically = false, previewText = text)
            return false
        }
        consume(currentId)
        removeAudio()
        return true
    }

    fun resetInsertedToIdle() {
        if (state == SessionState.Inserted) {
            state = SessionState.Idle
        }
    }

    /** 中斷或失敗：作廢當次世代，但保留 PCM 音檔供使用者手動重送。 */
    @Synchronized
    fun preserve() {
        id = null
        hasStarted = false
        startSelection = null
        ledger.cancel()
        if (state != SessionState.Inserted) {
            state = SessionState.Idle
        }
        val file = audioFile
        if (file != null) {
            if (!file.exists()) {
                audioFile = null
                sampleCount = 0
                return
            }
            sampleCount = (file.length() / 2L).toInt()
            if (sampleCount == 0) {
                file.delete()
                audioFile = null
            }
        }
    }

    /** 使用者明確取消或放棄：作廢世代並刪除音檔。 */
    @Synchronized
    fun cancel() {
        preserve()
        removeAudio()
        state = SessionState.Idle
    }

    private fun removeAudio() {
        val file = audioFile ?: return
        try {
            val basePrefix = "${file.nameWithoutExtension}."
            file.delete()
            recordingsDir.listFiles().orEmpty()
                .filter { it.extension == "multipart" && it.name.startsWith(basePrefix) }
                .forEach { it.delete() }
            audioFile = null
            sampleCount = 0
            lastError = null
        } catch (e: Exception) {
            lastError = "無法刪除錄音：${e.message}"
        }
    }

    companion object {
        /** 輸入框回報的選取是相對於摘錄的位置，加上摘錄起點才是文件位置；回報無效時為 null。 */
        fun absoluteSelection(startOffset: Int, selectionStart: Int, selectionEnd: Int): IntRange? {
            if (startOffset < 0 || selectionStart < 0 || selectionEnd < 0) return null
            val start = startOffset + minOf(selectionStart, selectionEnd)
            val end = startOffset + maxOf(selectionStart, selectionEnd)
            return start..end
        }

        private const val EDIT_SUFFIX = "-edit"
        const val SAMPLE_RATE = 16_000
        const val MAXIMUM_SECONDS = 600
        const val COUNTDOWN_START_SECONDS = 570
        const val MAXIMUM_SAMPLES = MAXIMUM_SECONDS * SAMPLE_RATE

        fun formatRecordingTime(seconds: Int): String {
            return if (seconds >= COUNTDOWN_START_SECONDS) {
                "剩餘 ${(MAXIMUM_SECONDS - seconds).coerceAtLeast(0)} 秒"
            } else {
                "%d:%02d".format(seconds / 60, seconds % 60)
            }
        }

        fun formatPendingTitle(seconds: Int): String {
            return "上一段沒送出（${seconds / 60} 分 ${seconds % 60} 秒）"
        }
    }
}
