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
import kotlinx.coroutines.withContext
import tw.jackle.sayit.MainActivity
import tw.jackle.sayit.SayItApplication
import tw.jackle.sayit.core.api.EnhancementPrompts
import tw.jackle.sayit.core.api.GroqHttpException
import tw.jackle.sayit.core.audio.AudioRecorder
import tw.jackle.sayit.core.audio.PcmRecorder
import tw.jackle.sayit.core.session.InputChangeKind
import tw.jackle.sayit.core.session.RecordingEndReason
import tw.jackle.sayit.core.session.RecordingSession
import tw.jackle.sayit.core.session.SessionFailure
import tw.jackle.sayit.core.session.SessionState
import tw.jackle.sayit.core.storage.EnvironmentIssue
import tw.jackle.sayit.core.storage.ImeEnvironmentHelper
import tw.jackle.sayit.core.storage.KeyReadResult
import tw.jackle.sayit.core.storage.LocalRecord
import tw.jackle.sayit.core.text.EnhancementProvider
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * SayIt Android 語音輸入法服務（InputMethodService）。
 * 與主 App 共用同一程序、AndroidKeyStore 金鑰、OpenCC 字表、詞庫與本機記錄。
 */
class SayItInputMethodService : InputMethodService(), KeyboardCallbacks {
    private val prompts = EnhancementPrompts {
        assets.open("prompts.json").bufferedReader().use { it.readText() }
    }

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
        if (clearUndo != null && !canUndoClear()) discardClear()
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
        if (!ensureConsentsBeforeSend { performRetryUpload() }) return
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
        if (!session.insertResult { text -> commitVoiceResult(text) }) {
            showBanner("沒有插入成功，回到輸入框後再點一次")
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
        }
        uiState = uiState.copy(consentPrompt = null)
        val next = pendingAfterConsentAction
        pendingAfterConsentAction = null
        refreshUi()
        next?.invoke()
    }

    override fun onConsentDecline(prompt: ConsentPrompt) {
        haptic()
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
    }

    private fun canUndoClear(): Boolean {
        val ic = currentInputConnection ?: return false
        return !composing && !hasActiveSelection() && clearUndo?.matches(
            ic.getTextBeforeCursor(16, 0)?.toString(),
            ic.getTextAfterCursor(16, 0)?.toString(), SystemClock.elapsedRealtime(),
        ) == true
    }

    override fun onClearOrUndo() {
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
        if (!ensureConsentsBeforeSend { beginAudioCapture() }) return
        beginAudioCapture()
    }

    private fun ensureConsentsBeforeSend(onReady: () -> Unit): Boolean {
        if (!app.preferences.groqAudioConsent) {
            // 同意傳音訊後還要再問整理，否則第一筆會沒問過就只轉文字
            pendingAfterConsentAction = { if (ensureConsentsBeforeSend(onReady)) onReady() }
            uiState = uiState.copy(consentPrompt = ConsentPrompt.GroqAudio)
            refreshUi()
            return false
        }
        if (app.preferences.enhancementEnabled) {
            val provider = app.preferences.enhancementProvider
            val keyAvailable = app.vault.readKey(provider) is KeyReadResult.Present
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

    private fun beginAudioCapture() {
        val sessionId = UUID.randomUUID()
        if (!session.begin(sessionId, currentDocToken, currentAbsoluteSelection())) {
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
            // Re-read consent & key right before sending
            if (!app.preferences.groqAudioConsent) {
                session.fail(sessionId, SessionFailure.UNKNOWN, "傳送同意已撤回，未送出")
                refreshUi()
                return@launch
            }
            val groqKey = when (val res = app.vault.readKey(EnhancementProvider.GROQ)) {
                is KeyReadResult.Present -> res.value
                is KeyReadResult.NotFound -> {
                    session.fail(sessionId, SessionFailure.UNAUTHORIZED, "尚未設定 Groq 金鑰，請在 SayIt App 設定後重送")
                    refreshUi()
                    return@launch
                }
                is KeyReadResult.Failure -> {
                    session.fail(sessionId, SessionFailure.UNKNOWN, res.message)
                    refreshUi()
                    return@launch
                }
            }

            val language = app.preferences.transcriptLanguage
            val vocabulary = try {
                withContext(Dispatchers.IO) { app.vocabularyStore.merged() }
            } catch (e: IOException) {
                session.fail(sessionId, SessionFailure.UNKNOWN, e.message.orEmpty())
                refreshUi()
                return@launch
            }

            val transcription = try {
                app.groqClient.transcribe(
                    pcmFile = pcmFile,
                    apiKey = groqKey,
                    whisperModel = app.preferences.whisperModel.id,
                    whisperPrompt = withContext(Dispatchers.Default) { vocabulary.buildWhisperPrompt() }.ifEmpty { null },
                    languageCode = language.whisperCode,
                )
            } catch (e: GroqHttpException) {
                session.fail(sessionId, e.failure, e.userMessage)
                refreshUi()
                return@launch
            } catch (e: Exception) {
                session.fail(sessionId, SessionFailure.UNKNOWN, e.message ?: "轉文字失敗")
                refreshUi()
                return@launch
            }

            // Enhancement stage
            uiState = uiState.copy(isEnhancingPhase = true)
            refreshUi()

            val enhanceConfig = prompts.config(app.preferences, language, vocabulary)
            val provider = enhanceConfig.provider
            val enhanceKey = (app.vault.readKey(provider) as? KeyReadResult.Present)?.value
            val outcome = app.enhancementClient.process(
                rawTranscript = transcription.text,
                config = enhanceConfig,
                enhancementEnabled = app.preferences.enhancementEnabled,
                hasConsent = app.preferences.enhancementConsentFor(provider),
                apiKey = enhanceKey,
                isStillCurrent = { session.id == sessionId && session.state == SessionState.Transcribing },
                convertToTraditional = { text -> withContext(Dispatchers.Default) { app.openCc.convert(text) } },
            )

            uiState = uiState.copy(isEnhancingPhase = false)

            val accepted = session.receive(
                sessionId = sessionId,
                text = outcome.text,
                currentDocumentToken = currentDocToken,
                hasSelection = hasActiveSelection(),
                currentSelection = currentAbsoluteSelection(),
            )
            if (!accepted) {
                refreshUi()
                return@launch
            }

            if (outcome.fallbackReason != null) {
                showBanner("使用原文（${outcome.fallbackReason}）")
            }

            val record = LocalRecord(
                rawText = outcome.rawText,
                finalText = if (outcome.wasEnhanced) outcome.text else null,
                wasEnhanced = outcome.wasEnhanced,
                recordMs = recordDurationMs,
                transcribeMs = transcription.transcribeMs,
                enhanceMs = outcome.enhanceMs,
            )

            val ready = session.state as? SessionState.ReadyToInsert
            if (ready != null && ready.automatically) {
                if (!session.insertResult { text -> commitVoiceResult(text) }) {
                    showBanner("沒有插入成功，可以點上方的「點此插入」")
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
            canUndoClear = clearUndo != null,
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
}
