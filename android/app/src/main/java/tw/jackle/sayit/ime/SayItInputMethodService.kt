package tw.jackle.sayit.ime

import android.content.Intent
import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import tw.jackle.sayit.MainActivity
import tw.jackle.sayit.SayItApplication
import tw.jackle.sayit.core.session.processRecording
import tw.jackle.sayit.core.audio.AudioRecorder
import tw.jackle.sayit.core.audio.PcmRecorder
import tw.jackle.sayit.core.session.EditTarget
import tw.jackle.sayit.core.session.InputChangeKind
import tw.jackle.sayit.core.session.RecordingEndReason
import tw.jackle.sayit.core.session.RecordingSession
import tw.jackle.sayit.core.session.SelectionReading
import tw.jackle.sayit.core.session.SessionFailure
import tw.jackle.sayit.core.session.SessionState
import tw.jackle.sayit.core.session.isPasswordInput
import tw.jackle.sayit.core.storage.EnvironmentIssue
import tw.jackle.sayit.core.storage.ImeEnvironmentHelper
import tw.jackle.sayit.core.storage.KeyReadResult
import tw.jackle.sayit.core.text.EnhancementProvider
import java.io.File
import java.util.UUID

/**
 * SayIt Android 語音輸入法服務（InputMethodService）。
 * 與主 App 共用同一程序、AndroidKeyStore 金鑰、OpenCC 字表、詞庫與本機記錄。
 */
class SayItInputMethodService : InputMethodService(), KeyboardCallbacks {
    private val app: SayItApplication
        get() = application as SayItApplication

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var session: RecordingSession
    private lateinit var recorder: PcmRecorder

    private var keyboardView: SayItKeyboardView? = null
    private var uiState = KeyboardUiState()
    private var currentDocToken: String? = null
    private var activeUploadJob: Job? = null
    private var pendingAfterConsentAction: (() -> Unit)? = null
    private var recordingStartMs: Long = 0L
    /**
     * Groq 金鑰「有沒有」的快取（不含明文），避免錄音中每 250 ms 在主執行緒解密一次。
     * 金鑰儲存或刪除時 vault.revision 會變，快取跟著失效。
     */
    private var cachedGroqKeyStatus: Pair<Int, KeyReadResult>? = null

    private val timerTick = object : Runnable {
        override fun run() {
            if (session.state == SessionState.Recording) {
                refreshUi()
                mainHandler.postDelayed(this, 250L)
            }
        }
    }

    private var clearBannerRunnable: Runnable? = null

    override fun onCreate() {
        super.onCreate()
        session = RecordingSession(app.recordingsDir)
        recorder = app.recorderFactory()
        serviceScope.launch {
            app.syncFiles.pendingServices.collect { keyboardView?.showSyncReminder(it) }
        }
    }

    override fun onCreateInputView(): View {
        val palette = KeyboardPalette.resolve(this, app.preferences.appearance)
        val view = SayItKeyboardView(this, palette, this)
        keyboardView = view
        view.showSyncReminder(app.syncFiles.pendingServices.value)
        refreshUi()
        return view
    }

    private var voiceComma: VoiceComma? = null
    private var composing = false
    /** 每次開始輸入就換。同一網頁換欄位時欄位屬性可能完全相同，只有這個編號分得出來。 */
    private var inputGeneration = 0

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        inputGeneration++
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        voiceComma = null
        discardClear()
        composing = false
        val newToken = buildDocumentToken(info)
        if (currentDocToken != null && currentDocToken != newToken) {
            session.observeInputChange(InputChangeKind.DOCUMENT_CHANGED, newToken)
        }
        currentDocToken = newToken
        session.recover()
        keyboardView?.updatePalette(KeyboardPalette.resolve(this, app.preferences.appearance))
        val actionLabel = SayItKeyboardView.resolveActionLabel(info?.imeOptions ?: 0)
        uiState = uiState.copy(actionLabel = actionLabel)
        refreshUi()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        keyboardView?.cancelPeriod()
        voiceComma = null
        discardClear()
        super.onFinishInputView(finishingInput)
        if (session.state == SessionState.Recording) {
            stopRecording(RecordingEndReason.KEYBOARD_HIDDEN)
        } else if (session.state == SessionState.Transcribing) {
            activeUploadJob?.cancel()
            activeUploadJob = null
            session.preserve()
        }
        mainHandler.removeCallbacks(timerTick)
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        composing = candidatesStart >= 0 && candidatesEnd >= 0
        if (newSelStart != voiceComma?.cursor || newSelEnd != newSelStart || composing) voiceComma = null
        if (clearUndo != null && !canUndoClear() || editUndo != null && !canUndoEdit()) discardClear()
        // 游標有沒有動由 RecordingSession.receive() 比對開始與當下的選取範圍判斷（通知可能晚到）
        refreshUi()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        keyboardView?.updatePalette(KeyboardPalette.resolve(this, app.preferences.appearance))
    }

    override fun onDestroy() {
        recorder.stop()
        activeUploadJob?.cancel()
        mainHandler.removeCallbacksAndMessages(null)
        serviceScope.cancel()
        super.onDestroy()
    }

    // ── KeyboardCallbacks ──────────────────────────────────

    override fun onOpenApp() {
        startActivity(Intent(this, MainActivity::class.java).apply {
            action = MainActivity.ACTION_HOME
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        })
    }

    override fun onRescan() {
        startActivity(Intent(this, MainActivity::class.java).apply {
            action = MainActivity.ACTION_SYNC
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        })
    }

    override fun onKeepPhoneKey(provider: EnhancementProvider) = app.controller.keepPhoneKey(provider)

    override fun onToggleMode(mode: KeyboardMode) {
        haptic()
        uiState = uiState.copy(mode = mode)
        refreshUi()
    }

    override fun onSelectTypingTab(tab: TypingSubTab) {
        haptic()
        uiState = uiState.copy(typingTab = tab)
        refreshUi()
    }

    override fun onMicCapsuleTap() {
        discardClear()
        haptic()
        when (session.state) {
            SessionState.Recording -> stopRecording(RecordingEndReason.USER_STOP)
            SessionState.Transcribing -> Unit
            else -> startRecordingFlow()
        }
    }

    override fun onCancelTap() {
        haptic()
        if (session.state == SessionState.Recording) {
            recorder.stop()
            mainHandler.removeCallbacks(timerTick)
        }
        activeUploadJob?.cancel()
        activeUploadJob = null
        session.cancel()
        uiState = uiState.copy(isEnhancingPhase = false)
        refreshUi()
    }

    override fun onUpdateGroqKey() {
        haptic()
        startActivity(Intent(this, MainActivity::class.java).apply {
            action = MainActivity.ACTION_GROQ_SETTINGS
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        })
        // 清掉錯誤卡，保留同一段錄音，回鍵盤時顯示待重送。
        session.preserve()
        refreshUi()
    }

    override fun onRetryPendingTap() {
        haptic()
        val issue = currentEnvironmentIssue()
        if (issue != null) {
            showBanner(issue.title)
            refreshUi()
            return
        }
        if (!ensureConsentsBeforeSend(session.editTarget != null) { performRetryUpload() }) return
        performRetryUpload()
    }

    override fun onDiscardPendingTap() {
        haptic()
        activeUploadJob?.cancel()
        activeUploadJob = null
        session.cancel()
        refreshUi()
    }

    override fun onInsertPendingTap() {
        haptic()
        if (!session.insertResult { commitResult(it) }) {
            showBanner(commitProblem ?: "沒有插入成功，回到輸入框後再點一次")
        }
        refreshUi()
    }

    override fun onDiscardReadyTextTap() {
        haptic()
        session.cancel()
        refreshUi()
    }

    override fun onConsentAccept(prompt: ConsentPrompt) {
        haptic()
        when (prompt) {
            ConsentPrompt.GroqAudio -> app.preferences.groqAudioConsent = true
            is ConsentPrompt.Enhancement -> app.preferences.setEnhancementConsent(prompt.provider, true)
            is ConsentPrompt.Selection -> app.preferences.setEditConsent(prompt.provider, true)
        }
        uiState = uiState.copy(consentPrompt = null)
        val next = pendingAfterConsentAction
        pendingAfterConsentAction = null
        refreshUi()
        next?.invoke()
    }

    override fun onConsentDecline(prompt: ConsentPrompt) {
        haptic()
        if (prompt is ConsentPrompt.Selection) app.preferences.setEditConsent(prompt.provider, false)
        pendingAfterConsentAction = null
        uiState = uiState.copy(consentPrompt = null)
        refreshUi()
    }

    override fun onConsentAudioOnly(provider: EnhancementProvider) {
        haptic()
        app.preferences.setEnhancementConsent(provider, false)
        uiState = uiState.copy(consentPrompt = null)
        val next = pendingAfterConsentAction
        pendingAfterConsentAction = null
        refreshUi()
        next?.invoke()
    }

    override fun onEnvironmentAction(issue: EnvironmentIssue) {
        haptic()
        when (issue) {
            EnvironmentIssue.MICROPHONE_DENIED -> {
                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", packageName, null)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(intent)
            }
            EnvironmentIssue.KEY_MISSING, EnvironmentIssue.KEY_READ_FAILED -> {
                val intent = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(intent)
            }
            EnvironmentIssue.OFFLINE -> {
                refreshUi()
            }
        }
    }

    override fun onPeriod() {
        val mark = voiceComma
        val ic = currentInputConnection ?: return
        if (mark == null || !mark.matches(currentInputEditorInfo,
                ic.getTextBeforeCursor(mark.text.length, 0)?.toString(), currentAbsoluteSelection(), composing)) {
            onCommitText("。")
            return
        }
        voiceComma = null
        haptic()
        ic.beginBatchEdit()
        try {
            ic.deleteSurroundingText(1, 0)
            ic.commitText("。", 1)
        } finally {
            ic.endBatchEdit()
        }
        session.observeInputChange(InputChangeKind.KEY_PRESSED)
        refreshUi()
    }

    override fun onCommitText(text: String) {
        voiceComma = null
        discardClear()
        haptic()
        currentInputConnection?.commitText(text, 1)
        session.observeInputChange(InputChangeKind.KEY_PRESSED)
        if (uiState.shifted && text.length == 1 && text[0].isUpperCase()) {
            uiState = uiState.copy(shifted = false)
        }
        refreshUi()
    }

    override fun onBackspace() {
        voiceComma = null
        discardClear()
        haptic()
        val ic = currentInputConnection ?: return
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            ic.commitText("", 1)
        } else {
            ic.deleteSurroundingText(1, 0)
        }
        session.observeInputChange(InputChangeKind.KEY_PRESSED)
        refreshUi()
    }

    private var clearUndo: ClearUndo? = null
    private val expireClear = Runnable {
        discardClear()
        refreshUi()
    }

    private fun discardClear() {
        mainHandler.removeCallbacks(expireClear)
        clearUndo = null
        editUndo = null
    }

    /** 剛改好的字：[original] 是原本選取的字，[written] 是實際寫進輸入框、停在游標前的字。 */
    private class EditUndo(val original: EditTarget, val written: String) {
        val start = original.range.first
        val end = start + written.length
    }

    private var editUndo: EditUndo? = null

    private fun canUndoEdit(): Boolean {
        val undo = editUndo ?: return false
        return !composing && currentAbsoluteSelection() == undo.end..undo.end
    }

    private fun undoEdit(undo: EditUndo) {
        val ic = currentInputConnection
        val allowed = canUndoEdit()
        discardClear()
        haptic()
        if (ic == null || !allowed) return refreshUi()
        // 先選起來核對，一模一樣才換回去；別的字一個都不碰
        if (undo.written.isNotEmpty()) {
            ic.setSelection(undo.start, undo.end)
            if (ic.getSelectedText(0)?.toString() != undo.written) {
                ic.setSelection(undo.end, undo.end)
                showBanner("內容已經變了，沒有復原")
                return
            }
        }
        ic.commitText(undo.original.text, 1)
        session.observeInputChange(InputChangeKind.KEY_PRESSED)
        refreshUi()
    }

    private fun canUndoClear(): Boolean {
        val ic = currentInputConnection ?: return false
        return !composing && !hasActiveSelection() && clearUndo?.matches(
            ic.getTextBeforeCursor(16, 0)?.toString(),
            ic.getTextAfterCursor(16, 0)?.toString(), SystemClock.elapsedRealtime(),
        ) == true
    }

    override fun onSelectAll() {
        voiceComma = null
        discardClear()
        haptic()
        val ic = currentInputConnection ?: return
        refreshUi()
        if (isPasswordInput(currentInputEditorInfo?.inputType ?: 0)) return showBanner("密碼欄不能全選")
        ic.performContextMenuAction(android.R.id.selectAll)
        session.observeInputChange(InputChangeKind.KEY_PRESSED)
        // 輸入框可能不理會這個動作，而原本選的一小段還在；前後都沒有字才是真的全選
        val whole = ic.getTextBeforeCursor(1, 0)?.isEmpty() == true && ic.getTextAfterCursor(1, 0)?.isEmpty() == true
        val selection = readSelection()
        showBanner(when {
            selection is SelectionReading.None || !whole -> "這個輸入框不能全選"
            selection is SelectionReading.Complete -> "已選 ${selection.target.characters} 個字"
            else -> SELECTION_INCOMPLETE
        })
    }

    override fun onClearOrUndo() {
        editUndo?.let { return undoEdit(it) }
        val ic = currentInputConnection ?: return
        val undo = clearUndo
        if (undo != null) {
            if (canUndoClear()) onCommitText(undo.text) else expireClear.run()
            return
        }
        if (composing || hasActiveSelection()) return
        // 不包批次編輯：Compose 輸入框要等整組編輯結束才套用刪除，批次內讀到的會是刪除前的文字。
        val text = clearBeforeCursor(
            read = { ic.getTextBeforeCursor(it, 0)?.toString() },
            delete = { ic.deleteSurroundingText(it, 0) },
            selection = currentAbsoluteSelection(),
        )
        if (text.isEmpty()) return
        clearUndo = ClearUndo.afterClear(text, ic.getTextBeforeCursor(16, 0)?.toString(),
            ic.getTextAfterCursor(16, 0)?.toString(), SystemClock.elapsedRealtime())
        if (clearUndo != null) mainHandler.postDelayed(expireClear, ClearUndo.DURATION_MS)
        voiceComma = null
        haptic()
        session.observeInputChange(InputChangeKind.KEY_PRESSED)
        refreshUi()
    }

    override fun onMoveCursor(delta: Int) {
        voiceComma = null
        discardClear()
        haptic()
        val keyCode = if (delta < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
        sendDownUpKeyEvents(keyCode)
        session.observeInputChange(InputChangeKind.KEY_PRESSED)
        refreshUi()
    }

    override fun onImeAction() {
        voiceComma = null
        discardClear()
        haptic()
        val ic = currentInputConnection ?: return
        val info = currentInputEditorInfo
        val action = (info?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
        val isMultiLine = (info?.inputType ?: 0) and EditorInfo.TYPE_TEXT_FLAG_MULTI_LINE != 0
        val noEnterAction = (info?.imeOptions ?: 0) and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0

        if (!noEnterAction && action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED && !isMultiLine) {
            ic.performEditorAction(action)
        } else {
            ic.commitText("\n", 1)
        }
        session.observeInputChange(InputChangeKind.KEY_PRESSED)
        refreshUi()
    }

    override fun onSwitchIme() {
        haptic()
        val switched = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            switchToNextInputMethod(false)
        } else {
            false
        }
        if (!switched) {
            ImeEnvironmentHelper.showInputMethodPicker(this)
        }
    }

    override fun onToggleShift() {
        haptic()
        uiState = uiState.copy(shifted = !uiState.shifted)
        refreshUi()
    }

    // ── Recording & Transcription Pipeline ────────────────

    private fun startRecordingFlow() {
        val issue = currentEnvironmentIssue()
        if (issue != null) {
            refreshUi()
            return
        }
        // 選字後按麥克風＝說怎麼改。只認按下當時選的字，中間跳同意視窗時改選別的也不算。
        // 關掉 AI 整理或選過「只轉文字」的人維持原本的聽寫。
        val provider = app.preferences.enhancementProvider
        val textOnly = !app.preferences.enhancementEnabled || app.preferences.enhancementConsentFor(provider) == false
        val selection = if (textOnly) SelectionReading.None else readSelection()
        if (selection is SelectionReading.Incomplete) return showBanner(SELECTION_INCOMPLETE)
        val target = (selection as? SelectionReading.Complete)?.target
        val generation = inputGeneration
        val begin = {
            // 同意視窗選了「只轉文字」，或開著時去換了服務，這一輪就是一般聽寫
            val allowed = provider == app.preferences.enhancementProvider && app.preferences.canSendSelection(provider)
            beginAudioCapture(target.takeIf { allowed }, generation)
        }
        if (ensureConsentsBeforeSend(target != null, begin)) begin()
    }

    private fun ensureConsentsBeforeSend(editing: Boolean, onReady: () -> Unit): Boolean {
        if (!app.preferences.groqAudioConsent) {
            // 同意傳音訊後還要再問整理，否則第一筆會沒問過就只轉文字
            pendingAfterConsentAction = { if (ensureConsentsBeforeSend(editing, onReady)) onReady() }
            uiState = uiState.copy(consentPrompt = ConsentPrompt.GroqAudio)
            refreshUi()
            return false
        }
        if (app.preferences.enhancementEnabled) {
            val provider = app.preferences.enhancementProvider
            val keyAvailable = app.vault.readKey(provider) is KeyReadResult.Present
            if (editing && !keyAvailable) {
                showBanner("尚未設定 ${provider.displayName} 金鑰，不能修改選取的字")
                return false
            }
            if (editing && app.preferences.enhancementConsentFor(provider) == true) {
                when (app.preferences.editConsentFor(provider)) {
                    true -> Unit
                    false -> {
                        showBanner("你沒有同意把選取的文字交給 ${provider.displayName}")
                        return false
                    }
                    null -> {
                        pendingAfterConsentAction = onReady
                        uiState = uiState.copy(
                            consentPrompt = ConsentPrompt.Selection(provider, app.preferences.enhancementModel))
                        refreshUi()
                        return false
                    }
                }
            }
            if (keyAvailable && app.preferences.enhancementConsentFor(provider) == null) {
                pendingAfterConsentAction = onReady
                uiState = uiState.copy(
                    consentPrompt = ConsentPrompt.Enhancement(
                        provider = provider,
                        model = app.preferences.enhancementModel,
                    )
                )
                refreshUi()
                return false
            }
        }
        return true
    }

    private fun beginAudioCapture(target: EditTarget?, generation: Int) {
        val sessionId = UUID.randomUUID()
        val token = if (target != null) editToken(generation) else currentDocToken
        if (!session.begin(sessionId, token, currentAbsoluteSelection(), target)) {
            showBanner(session.lastError ?: "目前無法開始錄音")
            refreshUi()
            return
        }
        recordingStartMs = System.currentTimeMillis()
        refreshUi()
        mainHandler.post(timerTick)

        recorder.start(
            onStarted = {
                // 在錄音執行緒同步標記：第一塊音訊緊接著就會送來，不能等主執行緒排到
                session.markStarted(sessionId)
                mainHandler.post { refreshUi() }
            },
            onChunk = { bytes, len, rms ->
                val level = AudioRecorder.waveLevel(rms)
                mainHandler.post { keyboardView?.updateWaveLevel(level) }
                val ok = session.appendPcm(sessionId, bytes, len)
                if (ok && session.hasReachedLimit) {
                    mainHandler.post {
                        if (session.id != sessionId) return@post
                        showBanner("已錄滿 10 分鐘，已自動送出")
                        stopRecording(RecordingEndReason.TIME_LIMIT)
                    }
                    false
                } else {
                    ok
                }
            },
            onStopped = { error ->
                mainHandler.post {
                    // 舊一輪錄音的晚到回呼不能停掉或改動新的一輪
                    if (session.id != sessionId || session.state != SessionState.Recording) return@post
                    // 錄音器自己停了（出錯或寫檔失敗），但沒經過 stopRecording：保留已錄的部分，離開錄音狀態
                    mainHandler.removeCallbacks(timerTick)
                    session.preserve()
                    showBanner(error ?: session.lastError ?: "錄音中斷，已保留錄到的部分")
                    refreshUi()
                }
            },
        )
    }

    private fun stopRecording(reason: RecordingEndReason) {
        val sessionId = session.id ?: return
        recorder.stop()
        mainHandler.removeCallbacks(timerTick)
        val recordDurationMs = (System.currentTimeMillis() - recordingStartMs).coerceAtLeast(100L)
        val pcmFile = session.finish(sessionId, reason)
        refreshUi()
        if (pcmFile != null) {
            launchUploadAndEnhance(sessionId, pcmFile, recordDurationMs)
        }
    }

    private fun performRetryUpload() {
        val sessionId = UUID.randomUUID()
        val durationMs = (session.pendingDurationSeconds ?: 1) * 1000L
        val pcmFile = session.retry(sessionId) ?: return
        refreshUi()
        launchUploadAndEnhance(sessionId, pcmFile, durationMs)
    }

    private fun launchUploadAndEnhance(sessionId: UUID, pcmFile: File, recordDurationMs: Long) {
        activeUploadJob?.cancel()
        uiState = uiState.copy(isEnhancingPhase = false)
        refreshUi()

        activeUploadJob = serviceScope.launch {
            val record = app.processRecording(session, sessionId, pcmFile, recordDurationMs, onEnhancing = {
                uiState = uiState.copy(isEnhancingPhase = true)
                refreshUi()
            }) { outcome ->
                uiState = uiState.copy(isEnhancingPhase = false)
                val accepted = session.receive(
                    sessionId = sessionId,
                    text = outcome.text,
                    currentDocumentToken = if (session.editTarget != null) editToken(inputGeneration) else currentDocToken,
                    hasSelection = hasActiveSelection(),
                    currentSelection = currentAbsoluteSelection(),
                    // 組字中寫入會換掉組字的那段，不是選取的字
                    selectedText = if (composing) null else currentInputConnection?.getSelectedText(0)?.toString(),
                )
                if (accepted && outcome.fallbackReason != null) {
                    showBanner(if (session.isEdit) outcome.fallbackReason else "使用原文（${outcome.fallbackReason}）")
                }
                accepted
            } ?: return@launch refreshUi()

            val ready = session.state as? SessionState.ReadyToInsert
            if (ready != null && ready.automatically) {
                if (!session.insertResult { commitResult(it, session.editTarget) }) {
                    showBanner(commitProblem ?: "沒有插入成功，可以點上方的「點此插入」")
                }
            }

            // Persist local record off main thread without blocking insertion
            serviceScope.launch(Dispatchers.IO) {
                runCatching {
                    app.recordStore.append(
                        record = record,
                        savesRecords = app.preferences.savesRecords,
                        retention = app.preferences.recordRetention,
                    )
                }
            }

            refreshUi()
        }
    }

    /** [commitResult] 沒有確認寫完時要告訴使用者的話；null 代表根本沒寫進去。 */
    private var commitProblem: String? = null

    /**
     * 寫入選字修改的結果：有選字就換掉，沒有就寫在游標處（使用者自己點插入）。
     * [expected] 是自動換掉時唯一可以換的字；比對後使用者仍可能改選，所以寫入前再核對一次。
     */
    private fun commitResult(text: String, expected: EditTarget? = null): Boolean {
        commitProblem = null
        if (!session.isEdit) return commitVoiceResult(text)
        val ic = currentInputConnection ?: return false
        val target = when (val selection = readSelection()) {
            is SelectionReading.Complete -> selection.target
            is SelectionReading.Incomplete -> {
                commitProblem = SELECTION_INCOMPLETE
                return false
            }
            is SelectionReading.None -> EditTarget("", currentAbsoluteSelection() ?: return commitVoiceResult(text))
        }
        if (expected != null && (target.range != expected.range || target.text != expected.text)) return false
        val start = target.range.first
        voiceComma = null
        discardClear()
        if (!ic.commitText(text, 1)) return false
        // 原文已經被換掉，所以要讀回來確認整段都寫進去，才算成功、才刪錄音
        commitProblem = "看不到有沒有寫完，請先檢查；錄音還留著"
        val cursor = currentAbsoluteSelection()?.takeIf { it.first == it.last && it.first >= start }?.first ?: return false
        val written = if (cursor == start) "" else ic.getTextBeforeCursor(cursor - start, 0)?.toString().orEmpty()
        // 讀回太短，或游標被移到後文：不知道哪些字是剛寫的，不能提供復原
        if (written.length != cursor - start || !text.startsWith(written)) return false
        editUndo = EditUndo(target, written)
        commitProblem = "這個輸入框沒有收下全部內容"
        return written == text
    }

    /**
     * 回傳是否送出到輸入框；確定沒送出（沒有連線或 commitText 回 false）時，呼叫端保留結果與錄音。
     * commitText 回 true 只代表已送出，輸入框仍可能悄悄丟掉文字（與 iOS 相同、系統不提供確認），
     * 這種情況靠本機歷史紀錄找回（預設開啟、可複製）；不用讀回比對，因為輸入框改寫文字時會誤判並引導重複插入。
     */
    private fun commitVoiceResult(text: String): Boolean {
        val ic = currentInputConnection ?: return false
        val editor = currentInputEditorInfo
        val selection = currentAbsoluteSelection()
        discardClear()
        val accepted = ic.commitText(text, 1)
        voiceComma = createVoiceComma(editor, text, selection, accepted)
        if (!accepted) return false
        app.preferences.lastVoiceInsertionId = UUID.randomUUID().toString()
        return true
    }

    // ── Helpers ────────────────────────────────────────────

    private fun refreshUi() {
        val issue = currentEnvironmentIssue()
        uiState = uiState.copy(
            sessionState = session.state,
            elapsedSeconds = session.elapsedSeconds,
            pendingDurationSeconds = session.pendingDurationSeconds,
            environmentIssue = issue,
            canUndoClear = clearUndo != null || editUndo != null,
            editingCharacters = session.editTarget?.characters,
        )
        keyboardView?.render(uiState)
    }

    private fun currentEnvironmentIssue(): EnvironmentIssue? {
        return ImeEnvironmentHelper.firstIssue(
            hasMic = ImeEnvironmentHelper.hasMicrophonePermission(this),
            keyResult = groqKeyStatus(),
            isOnline = ImeEnvironmentHelper.isOnline(this),
        )
    }

    private fun groqKeyStatus(): KeyReadResult {
        val revision = app.vault.revision
        cachedGroqKeyStatus?.let { (cachedRevision, status) -> if (cachedRevision == revision) return status }
        val status = when (val result = app.vault.readKey(EnhancementProvider.GROQ)) {
            is KeyReadResult.Present -> KeyReadResult.Present("") // 只記有金鑰，不留明文
            else -> result
        }
        // 讀取失敗可能是暫時的，不快取，下次再讀
        cachedGroqKeyStatus = if (status is KeyReadResult.Failure) null else revision to status
        return status
    }

    /**
     * 直接向輸入框查目前選取範圍，換成文件內的絕對位置（摘錄起點＋摘錄內位置）。
     * 輸入框不提供摘錄時回傳 null，該段結果改成手動插入。
     */
    private fun currentAbsoluteSelection(): IntRange? {
        val extracted = currentInputConnection?.getExtractedText(ExtractedTextRequest(), 0) ?: return null
        return RecordingSession.absoluteSelection(extracted.startOffset, extracted.selectionStart, extracted.selectionEnd)
    }

    private fun hasActiveSelection(): Boolean {
        return !currentInputConnection?.getSelectedText(0).isNullOrEmpty()
    }

    private fun readSelection(): SelectionReading {
        if (isPasswordInput(currentInputEditorInfo?.inputType ?: 0)) return SelectionReading.None
        return SelectionReading.of(currentInputConnection?.getSelectedText(0)?.toString(), currentAbsoluteSelection())
    }

    private fun editToken(generation: Int) = "edit:$generation"

    private fun buildDocumentToken(info: EditorInfo?): String {
        if (info == null) return "unknown"
        return "${info.packageName}:${info.fieldId}:${info.inputType}"
    }

    private fun showBanner(message: String) {
        clearBannerRunnable?.let { mainHandler.removeCallbacks(it) }
        uiState = uiState.copy(transientBanner = message)
        keyboardView?.render(uiState)
        val r = Runnable {
            uiState = uiState.copy(transientBanner = null)
            keyboardView?.render(uiState)
        }
        clearBannerRunnable = r
        mainHandler.postDelayed(r, 4000L)
    }

    private fun haptic() {
        if (!app.preferences.hapticFeedback) return
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (getSystemService(VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(VIBRATOR_SERVICE) as? Vibrator
            }
            vibrator?.vibrate(VibrationEffect.createOneShot(12L, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Exception) {
        }
    }

    private companion object {
        const val SELECTION_INCOMPLETE = "選太長，請選短一點"
    }
}
