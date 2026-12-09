package tw.jackle.sayit.ime

import android.content.Intent
import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tw.jackle.sayit.MainActivity
import tw.jackle.sayit.SayItApplication
import tw.jackle.sayit.core.api.EnhancementRequestConfig
import tw.jackle.sayit.core.api.GroqHttpException
import tw.jackle.sayit.core.audio.AudioRecorder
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
import tw.jackle.sayit.core.text.ModelCatalog
import tw.jackle.sayit.core.text.PreviousWordDeletion
import tw.jackle.sayit.core.text.TranscriptLanguage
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
    private val recorder = AudioRecorder()
    private val undoTracker = UndoTracker()

    private var keyboardView: SayItKeyboardView? = null
    private var uiState = KeyboardUiState()
    private var currentDocToken: String? = null
    private var activeUploadJob: Job? = null
    private var pendingRespeakAction: Boolean = false
    private var pendingAfterConsentAction: (() -> Unit)? = null
    private var recordingStartMs: Long = 0L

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
    }

    override fun onCreateInputView(): View {
        val palette = KeyboardPalette.resolve(this, app.preferences.appearance)
        val view = SayItKeyboardView(this, palette, this)
        keyboardView = view
        refreshUi()
        return view
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        val newToken = buildDocumentToken(info)
        if (currentDocToken != null && currentDocToken != newToken) {
            session.observeInputChange(InputChangeKind.DOCUMENT_CHANGED, newToken)
            undoTracker.invalidate()
        }
        currentDocToken = newToken
        session.recover()
        keyboardView?.updatePalette(KeyboardPalette.resolve(this, app.preferences.appearance))
        val actionLabel = SayItKeyboardView.resolveActionLabel(info?.imeOptions ?: 0)
        uiState = uiState.copy(actionLabel = actionLabel)
        refreshUi()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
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
        if (oldSelStart != newSelStart || oldSelEnd != newSelEnd) {
            session.observeInputChange(InputChangeKind.SELECTION_CHANGED)
        }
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
        haptic()
        when (session.state) {
            SessionState.Recording -> stopRecording(RecordingEndReason.USER_STOP)
            SessionState.Transcribing -> Unit
            else -> startRecordingFlow(replacesSelection = false)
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
        pendingRespeakAction = false
        session.cancel()
        uiState = uiState.copy(isEnhancingPhase = false)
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
        val ok = session.insertResult { text ->
            commitVoiceResult(text, replaceLastInserted = false)
        }
        if (ok) {
            refreshUi()
        }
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

    override fun onCommitText(text: String) {
        haptic()
        currentInputConnection?.commitText(text, 1)
        session.observeInputChange(InputChangeKind.KEY_PRESSED)
        undoTracker.invalidate()
        if (uiState.shifted && text.length == 1 && text[0].isUpperCase()) {
            uiState = uiState.copy(shifted = false)
        }
        refreshUi()
    }

    override fun onBackspace() {
        haptic()
        val ic = currentInputConnection ?: return
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            ic.commitText("", 1)
        } else {
            ic.deleteSurroundingText(1, 0)
        }
        session.observeInputChange(InputChangeKind.KEY_PRESSED)
        undoTracker.invalidate()
        refreshUi()
    }

    override fun onDeletePreviousWord() {
        haptic()
        val ic = currentInputConnection ?: return
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            ic.commitText("", 1)
        } else {
            val before = ic.getTextBeforeCursor(64, 0)?.toString()
            val count = PreviousWordDeletion.utf16DeleteCount(before)
            if (count > 0) {
                ic.deleteSurroundingText(count, 0)
            }
        }
        session.observeInputChange(InputChangeKind.KEY_PRESSED)
        undoTracker.invalidate()
        refreshUi()
    }

    override fun onMoveCursor(delta: Int) {
        haptic()
        val keyCode = if (delta < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
        sendDownUpKeyEvents(keyCode)
        session.observeInputChange(InputChangeKind.KEY_PRESSED)
        undoTracker.invalidate()
        refreshUi()
    }

    override fun onUndoLastInsertion() {
        haptic()
        val ic = currentInputConnection ?: return
        val expectedLen = undoTracker.lastInsertedText?.length ?: return
        val before = ic.getTextBeforeCursor(expectedLen + 4, 0)?.toString()
        val hasSel = hasActiveSelection()
        val deleteLen = undoTracker.consumeUndoLength(currentDocToken, before, hasSel)
        if (deleteLen > 0) {
            ic.deleteSurroundingText(deleteLen, 0)
            showBanner("已撤銷剛才的語音內容")
        }
        refreshUi()
    }

    override fun onRespeakTap() {
        haptic()
        val hasSel = hasActiveSelection()
        val canUndo = canUndoCurrent()
        if (!hasSel && !canUndo) return
        pendingRespeakAction = !hasSel && canUndo
        uiState = uiState.copy(mode = KeyboardMode.VOICE)
        startRecordingFlow(replacesSelection = hasSel)
    }

    override fun onImeAction() {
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
        undoTracker.invalidate()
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

    private fun startRecordingFlow(replacesSelection: Boolean) {
        val issue = currentEnvironmentIssue()
        if (issue != null) {
            refreshUi()
            return
        }
        if (!ensureConsentsBeforeSend { beginAudioCapture(replacesSelection) }) return
        beginAudioCapture(replacesSelection)
    }

    private fun ensureConsentsBeforeSend(onReady: () -> Unit): Boolean {
        if (!app.preferences.groqAudioConsent) {
            pendingAfterConsentAction = onReady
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

    private fun beginAudioCapture(replacesSelection: Boolean) {
        val sessionId = UUID.randomUUID()
        if (!session.begin(sessionId, currentDocToken, replacesSelection)) {
            showBanner(session.lastError ?: "目前無法開始錄音")
            refreshUi()
            return
        }
        recordingStartMs = System.currentTimeMillis()
        refreshUi()
        mainHandler.post(timerTick)

        recorder.start(
            onStarted = {
                mainHandler.post {
                    session.markStarted(sessionId)
                    refreshUi()
                }
            },
            onChunk = { bytes, len, rms ->
                val level = AudioRecorder.waveLevel(rms)
                mainHandler.post { keyboardView?.updateWaveLevel(level) }
                val ok = session.appendPcm(sessionId, bytes, len)
                if (ok && session.hasReachedLimit) {
                    mainHandler.post {
                        showBanner("已錄滿 10 分鐘，已自動送出")
                        stopRecording(RecordingEndReason.TIME_LIMIT)
                    }
                    false
                } else {
                    ok
                }
            },
            onStopped = { error ->
                if (error != null) {
                    mainHandler.post {
                        mainHandler.removeCallbacks(timerTick)
                        session.preserve()
                        showBanner(error)
                        refreshUi()
                    }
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
            val whisperPrompt = withContext(Dispatchers.IO) { app.vocabularyStore.buildWhisperPrompt() }

            val transcription = try {
                app.groqClient.transcribe(
                    pcmFile = pcmFile,
                    apiKey = groqKey,
                    whisperModel = app.preferences.whisperModel.id,
                    whisperPrompt = whisperPrompt.ifEmpty { null },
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

            val provider = app.preferences.enhancementProvider
            val vocabTerms = withContext(Dispatchers.IO) { app.vocabularyStore.prioritizedTerms() }
            val systemPrompt = ModelCatalog.buildSystemPrompt(
                preset = app.preferences.promptPreset,
                customPrompt = app.preferences.customPrompt,
                language = language,
                vocabularyTerms = vocabTerms,
            )
            val forceTrad = app.preferences.forceTraditionalChinese ||
                language == TranscriptLanguage.ZH_TW ||
                language == TranscriptLanguage.YUE
            val enhanceKey = (app.vault.readKey(provider) as? KeyReadResult.Present)?.value
            val enhanceConfig = EnhancementRequestConfig(
                provider = provider,
                model = app.preferences.enhancementModel,
                systemPrompt = systemPrompt,
                wrapTranscript = app.preferences.promptPreset != tw.jackle.sayit.core.text.PromptPreset.CUSTOM,
                threshold = app.preferences.shortTextThreshold,
                forceTraditionalChinese = forceTrad,
            )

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

            val hasSel = hasActiveSelection()
            val accepted = session.receive(
                sessionId = sessionId,
                text = outcome.text,
                currentDocumentToken = currentDocToken,
                hasSelection = hasSel && !session.replacesSelection,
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
            if (ready != null && (ready.automatically || session.replacesSelection)) {
                val replaceLast = pendingRespeakAction
                pendingRespeakAction = false
                session.insertResult { text ->
                    commitVoiceResult(text, replaceLastInserted = replaceLast)
                }
            } else {
                pendingRespeakAction = false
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

    private fun commitVoiceResult(text: String, replaceLastInserted: Boolean) {
        val ic = currentInputConnection ?: return
        if (replaceLastInserted && canUndoCurrent()) {
            val expectedLen = undoTracker.lastInsertedText?.length ?: 0
            val before = ic.getTextBeforeCursor(expectedLen + 4, 0)?.toString()
            val deleteLen = undoTracker.consumeUndoLength(currentDocToken, before, hasActiveSelection())
            if (deleteLen > 0) {
                ic.deleteSurroundingText(deleteLen, 0)
            }
        }
        ic.commitText(text, 1)
        undoTracker.recordInsertion(text, currentDocToken)
        app.preferences.lastVoiceInsertionId = UUID.randomUUID().toString()
    }

    // ── Helpers ────────────────────────────────────────────

    private fun refreshUi() {
        val issue = currentEnvironmentIssue()
        uiState = uiState.copy(
            sessionState = session.state,
            elapsedSeconds = session.elapsedSeconds,
            pendingDurationSeconds = session.pendingDurationSeconds,
            environmentIssue = issue,
            canUndoLast = canUndoCurrent(),
            hasSelection = hasActiveSelection(),
        )
        keyboardView?.render(uiState)
    }

    private fun currentEnvironmentIssue(): EnvironmentIssue? {
        return ImeEnvironmentHelper.firstIssue(
            hasMic = ImeEnvironmentHelper.hasMicrophonePermission(this),
            keyResult = app.vault.readKey(EnhancementProvider.GROQ),
            isOnline = ImeEnvironmentHelper.isOnline(this),
        )
    }

    private fun canUndoCurrent(): Boolean {
        val ic = currentInputConnection ?: return false
        val expected = undoTracker.lastInsertedText ?: return false
        val before = ic.getTextBeforeCursor(expected.length + 4, 0)?.toString()
        return undoTracker.canUndo(currentDocToken, before, hasActiveSelection())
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
