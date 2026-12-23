package tw.jackle.sayit.ui

import android.content.ComponentName
import android.provider.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tw.jackle.sayit.SayItApplication
import tw.jackle.sayit.core.api.EnhancementError
import tw.jackle.sayit.core.api.EnhancementPrompts
import tw.jackle.sayit.core.api.INVALID_KEY_MESSAGE
import tw.jackle.sayit.core.api.KeyValidationResult
import tw.jackle.sayit.core.storage.AppPreferences
import tw.jackle.sayit.core.storage.AppearanceMode
import tw.jackle.sayit.core.storage.ImeEnvironmentHelper
import tw.jackle.sayit.core.storage.KeyReadResult
import tw.jackle.sayit.core.storage.LocalRecord
import tw.jackle.sayit.core.storage.RecordRetention
import tw.jackle.sayit.core.storage.RecordStatistics
import tw.jackle.sayit.core.storage.VocabularyEntry
import tw.jackle.sayit.core.sync.SyncWriter
import tw.jackle.sayit.core.text.EnhancementProvider
import tw.jackle.sayit.core.text.ModelCatalog
import tw.jackle.sayit.core.text.PromptPreset
import tw.jackle.sayit.core.text.TranscriptLanguage
import tw.jackle.sayit.core.text.WhisperModel
import java.io.IOException

data class AppUiState(
    val onboardingCompleted: Boolean = false,
    val appearance: AppearanceMode = AppearanceMode.SYSTEM,
    val hapticFeedback: Boolean = true,
    val keyboardEnabled: Boolean = false,
    val keyboardSelected: Boolean = false,
    val floatingConsent: Boolean = false,
    val floatingEnabled: Boolean = false,
    val floatingIntroSeen: Boolean = false,
    val floatingShortcut: Boolean = false,
    val hasMicPermission: Boolean = false,
    val keyStatuses: Map<EnhancementProvider, String> = emptyMap(),
    val whisperModel: WhisperModel = WhisperModel.LARGE_V3,
    val transcriptLanguage: TranscriptLanguage = TranscriptLanguage.AUTO,
    val forceTraditionalChinese: Boolean = true,
    val enhancementEnabled: Boolean = true,
    val canFollowComputer: Boolean = false,
    val enhancementProvider: EnhancementProvider = EnhancementProvider.GROQ,
    val enhancementModel: String = ModelCatalog.defaultModelFor(EnhancementProvider.GROQ).id,
    val selectedPrompt: PromptPreset? = PromptPreset.MINIMAL,
    val hasSyncedPrompt: Boolean = false,
    val localCustomPrompt: String? = null,
    val shortTextThreshold: Int = 10,
    val shortTextEnabled: Boolean = false,
    val shortTextClamped: Boolean = false,
    val groqAudioConsent: Boolean = false,
    val enhancementConsent: Boolean? = null,
    val editConsent: Boolean? = null,
    val hasAnyEnhancementConsent: Boolean = false,
    val savesRecords: Boolean = true,
    val retention: RecordRetention = RecordRetention.FOREVER,
    val records: List<LocalRecord> = emptyList(),
    val reprocessing: Set<String> = emptySet(),
    val reprocessErrors: Map<String, String> = emptyMap(),
    val statistics: RecordStatistics = RecordStatistics(),
    val vocabulary: List<VocabularyEntry> = emptyList(),
    val lastVoiceInsertionId: String? = null,
    val message: String? = null,
)

/** 浮動麥克風需要 Android 13 以上；還沒開、也還沒看過推薦時才推薦。 */
val AppUiState.shouldSuggestFloating: Boolean
    get() = android.os.Build.VERSION.SDK_INT >= 33 && !floatingEnabled && !floatingIntroSeen

internal fun AppUiState.withShortText(prefs: AppPreferences) = copy(
    shortTextThreshold = prefs.shortTextThreshold,
    shortTextEnabled = prefs.shortTextEnabled,
    shortTextClamped = prefs.shortTextClamped,
)

internal suspend fun SyncWriter.keepPhoneKeyWithFeedback(provider: EnhancementProvider, showError: (String) -> Unit) {
    runCatching { keepPhoneKey(provider) }.onFailure {
        showError("無法解除同步提醒，請重試")
    }
}

class AppController(private val app: SayItApplication) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(AppUiState())
    val state: StateFlow<AppUiState> = _state.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        val prefs = app.preferences
        val keyStatuses = EnhancementProvider.entries.associateWith { app.vault.statusLabel(it) }
        val provider = prefs.enhancementProvider
        _state.update {
            it.copy(
                onboardingCompleted = prefs.onboardingCompleted,
                appearance = prefs.appearance,
                hapticFeedback = prefs.hapticFeedback,
                keyboardEnabled = ImeEnvironmentHelper.isKeyboardEnabled(app),
                keyboardSelected = ImeEnvironmentHelper.isKeyboardSelected(app),
                floatingConsent = prefs.floatingMicConsent,
                floatingIntroSeen = prefs.floatingIntroSeen,
                floatingEnabled = prefs.floatingMicConsent &&
                    secureListHasFloatingMic(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
                floatingShortcut = secureListHasFloatingMic("accessibility_button_targets"),
                hasMicPermission = ImeEnvironmentHelper.hasMicrophonePermission(app),
                keyStatuses = keyStatuses,
                whisperModel = prefs.whisperModel,
                transcriptLanguage = prefs.transcriptLanguage,
                forceTraditionalChinese = prefs.forceTraditionalChinese,
                enhancementEnabled = prefs.enhancementEnabled,
                enhancementProvider = provider,
                canFollowComputer = prefs.canFollowComputer,
                enhancementModel = prefs.enhancementModel,
                selectedPrompt = prefs.selectedPrompt,
                hasSyncedPrompt = prefs.hasSyncedPrompt,
                localCustomPrompt = prefs.localCustomPrompt,
                groqAudioConsent = prefs.groqAudioConsent,
                enhancementConsent = prefs.enhancementConsentFor(provider),
                editConsent = prefs.editConsentFor(provider),
                hasAnyEnhancementConsent = prefs.hasAnyEnhancementConsent(),
                savesRecords = prefs.savesRecords,
                retention = prefs.recordRetention,
                lastVoiceInsertionId = prefs.lastVoiceInsertionId,
            ).withShortText(prefs)
        }
        reloadDataAsync()
    }

    private var reload: Job? = null

    /** 只留最後一次：較早開始的載入可能讀到舊內容，不能晚到蓋掉新的。 */
    fun reloadDataAsync() {
        reload?.cancel()
        reload = scope.launch {
            val retention = app.preferences.recordRetention
            val (records, stats, vocab) = withContext(Dispatchers.IO) {
                app.recordStore.removeExpired(retention)
                Triple(
                    app.recordStore.list(retention),
                    app.recordStore.statistics(retention),
                    app.vocabularyStore.list(),
                )
            }
            _state.update { it.copy(records = records, statistics = stats, vocabulary = vocab) }
        }
    }

    fun completeOnboarding() {
        app.preferences.onboardingCompleted = true
        refresh()
    }

    fun dismissFloatingIntro() {
        app.preferences.floatingIntroSeen = true
        _state.update { it.copy(floatingIntroSeen = true) }
    }

    fun clearMessage() {
        _state.update { it.copy(message = null) }
    }

    fun showMessage(msg: String) {
        _state.update { it.copy(message = msg) }
    }

    // ── Keys ───────────────────────────────────────────────

    suspend fun validateAndSaveGroqKey(rawKey: String): KeyValidationResult {
        val result = app.keyValidator.validate(rawKey)
        if (result is KeyValidationResult.Verified || result is KeyValidationResult.SavedUnverified) {
            try {
                app.vault.saveKey(EnhancementProvider.GROQ, rawKey)
                refresh()
            } catch (_: Exception) {
                return KeyValidationResult.Failed("加密儲存失敗")
            }
        }
        return result
    }

    internal val pendingServices = app.syncFiles.pendingServices

    internal fun keepPhoneKey(provider: EnhancementProvider) {
        scope.launch {
            sync.keepPhoneKeyWithFeedback(provider) { message ->
                android.widget.Toast.makeText(app, message, android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    internal val testScanFrames get() = app.testScanFrames
    internal val hasSeenSyncTutorial get() = app.preferences.syncTutorialSeen

    internal fun markSyncTutorialSeen() {
        app.preferences.syncTutorialSeen = true
    }

    internal var saveSyncKey: (EnhancementProvider, String) -> Unit = app.vault::saveKey
    internal val sync = SyncWriter(
        files = app.syncFiles,
        preferences = app.preferences,
        currentGroq = { (app.vault.readKey(EnhancementProvider.GROQ) as? KeyReadResult.Present)?.value },
        validate = { app.keyValidator.validate(it) },
        saveKey = { provider, key -> saveSyncKey(provider, key) },
        invalidateCache = app.vault::invalidateCache,
        refresh = ::refresh,
    )

    fun saveApiKey(provider: EnhancementProvider, rawKey: String): Boolean {
        try {
            app.vault.saveKey(provider, rawKey)
            refresh()
            showMessage("已加密儲存 ${provider.displayName} 金鑰")
            return true
        } catch (_: IllegalArgumentException) {
            showMessage(INVALID_KEY_MESSAGE)
        } catch (_: Exception) {
            showMessage("加密儲存失敗")
        }
        return false
    }

    fun deleteApiKey(provider: EnhancementProvider) {
        app.vault.deleteKey(provider)
        refresh()
        showMessage("已刪除 ${provider.displayName} 金鑰")
    }

    // ── Transcription & Enhancement Settings ───────────────

    fun setWhisperModel(model: WhisperModel) {
        app.preferences.whisperModel = model
        refresh()
    }

    fun setTranscriptLanguage(lang: TranscriptLanguage) {
        app.preferences.transcriptLanguage = lang
        refresh()
    }

    fun setForceTraditionalChinese(enabled: Boolean) {
        app.preferences.forceTraditionalChinese = enabled
        refresh()
    }

    fun setEnhancementEnabled(enabled: Boolean) {
        app.preferences.enhancementEnabled = enabled
        refresh()
    }

    fun setEnhancementProvider(provider: EnhancementProvider) {
        app.preferences.enhancementProvider = provider
        refresh()
    }

    fun followComputer() {
        app.preferences.followComputer()
        refresh()
    }

    fun setEnhancementModel(modelId: String) {
        app.preferences.enhancementModel = modelId
        refresh()
    }

    // 返回設定總覽去掃碼時，轉錄頁會離開導覽堆疊。
    var promptDraft: String? = null
    private val prompts = EnhancementPrompts {
        app.assets.open("prompts.json").bufferedReader().use { it.readText() }
    }

    fun beginCustomPrompt(): String {
        return promptDraft ?: prompts.beginCustomPrompt(app.preferences).also { refresh() }
    }

    fun setPromptPreset(preset: PromptPreset?) {
        promptDraft = null
        app.preferences.selectedPrompt = preset
        refresh()
    }

    fun setCustomPrompt(text: String) {
        promptDraft = null
        app.preferences.saveCustomPrompt(text)
        refresh()
    }

    fun setShortTextThreshold(value: Int) {
        app.preferences.shortTextThreshold = value
        refresh()
    }

    // ── Privacy & Records ──────────────────────────────────

    private fun secureListHasFloatingMic(key: String) =
        // 捷徑清單不是公開設定，讀不到就當沒開。
        runCatching { Settings.Secure.getString(app.contentResolver, key) }.getOrNull().orEmpty().split(':').any {
            ComponentName.unflattenFromString(it) == ComponentName(app, "tw.jackle.sayit.floating.FloatingMicService")
        }

    /** 系統服務本來就開著時，同意後就能用，不必再去系統設定。 */
    fun agreeToFloating(): Boolean {
        setFloatingConsent(true)
        app.floating.returnAfterEnabling = !state.value.floatingEnabled
        return app.floating.returnAfterEnabling
    }

    fun setFloatingConsent(agreed: Boolean) {
        app.preferences.floatingMicConsent = agreed
        // 撤回同意就清掉記下的輸入框狀態；重新同意後，要等下一次點輸入框才出現按鈕
        if (!agreed) app.floating.input.change(0, -1, -1)
        app.floating.returnAfterEnabling = false
        app.floating.refresh?.invoke()
        refresh()
    }

    fun useTranscriptionOnly() {
        app.preferences.setEnhancementConsent(app.preferences.enhancementProvider, false)
        refresh()
    }

    fun setGroqAudioConsent(agreed: Boolean) {
        app.preferences.groqAudioConsent = agreed
        if (!agreed) app.floating.hide(disabled = true)
        refresh()
    }

    fun setEnhancementConsent(agreed: Boolean) {
        val provider = app.preferences.enhancementProvider
        if (agreed) {
            app.preferences.setEnhancementConsent(provider, true)
        } else {
            app.preferences.clearAllEnhancementConsents()
        }
        refresh()
    }

    fun revokeAllEnhancementConsents() {
        app.preferences.clearAllEnhancementConsents()
        refresh()
    }

    fun setSavesRecords(enabled: Boolean) {
        app.preferences.savesRecords = enabled
        refresh()
    }

    fun setRetention(retention: RecordRetention) {
        app.preferences.recordRetention = retention
        refresh()
    }

    fun deleteRecord(id: String) {
        scope.launch {
            withContext(Dispatchers.IO) { app.recordStore.delete(id) }
            reloadDataAsync()
        }
    }

    /** 詳情頁直接讀檔：首頁清單只載入最新 50 筆，開著的這筆可能已經被擠出去。 */
    suspend fun findRecord(id: String): LocalRecord? =
        withContext(Dispatchers.IO) { app.recordStore.find(id, app.preferences.recordRetention) }

    /** 還沒同意把文字交給目前的整理服務時，回傳要問的那一家。 */
    fun providerNeedingConsent(): EnhancementProvider? =
        app.preferences.enhancementProvider.takeIf { app.preferences.enhancementConsentFor(it) != true }

    /** 用目前的設定重新整理這筆的原文。失敗時記錄不變；等待時被刪除就不寫回。 */
    fun reprocess(record: LocalRecord, agreeing: EnhancementProvider? = null) {
        if (record.id in state.value.reprocessing) return
        if (agreeing != null) {
            app.preferences.setEnhancementConsent(agreeing, true)
            refresh()
        }
        _state.update { it.copy(reprocessing = it.reprocessing + record.id, reprocessErrors = it.reprocessErrors - record.id) }
        scope.launch {
            val error = try {
                val vocabulary = withContext(Dispatchers.IO) { app.vocabularyStore.merged() }
                val config = app.prompts.config(app.preferences, app.preferences.transcriptLanguage, vocabulary)
                val updated = app.enhancementClient.reprocess(
                    record = record,
                    config = config,
                    hasConsent = app.preferences.enhancementConsentFor(config.provider),
                    apiKey = (app.vault.readKey(config.provider) as? KeyReadResult.Present)?.value,
                    convertToTraditional = { text -> withContext(Dispatchers.Default) { app.openCc.convert(text) } },
                )
                withContext(Dispatchers.IO) { app.recordStore.update(updated, app.preferences.recordRetention) }
                reloadDataAsync()
                null
            } catch (e: EnhancementError) {
                e.userMessage
            } catch (e: IOException) {
                e.message ?: "無法儲存整理結果"
            }
            _state.update {
                it.copy(
                    reprocessing = it.reprocessing - record.id,
                    reprocessErrors = if (error == null) it.reprocessErrors else it.reprocessErrors + (record.id to error),
                )
            }
        }
    }

    fun deleteAllRecords() {
        scope.launch {
            app.floating.deleteAll()
            reloadDataAsync()
            showMessage("已刪除全部本機記錄")
        }
    }

    // ── Vocabulary ─────────────────────────────────────────

    fun addVocabularyTerm(term: String) {
        scope.launch {
            val ok = withContext(Dispatchers.IO) { app.vocabularyStore.add(term) }
            reloadDataAsync()
            if (!ok) showMessage("詞條為空或已存在於詞庫中")
        }
    }

    fun removeVocabularyTerm(term: String) {
        scope.launch {
            withContext(Dispatchers.IO) { app.vocabularyStore.remove(term) }
            reloadDataAsync()
        }
    }

    fun exportVocabularyJson(): String = app.vocabularyStore.exportDesktopJson()

    fun importVocabularyJson(json: String) {
        scope.launch {
            val msg = withContext(Dispatchers.IO) {
                try {
                    val res = app.vocabularyStore.importDesktopJson(json)
                    "已匯入 ${res.added} 個詞條（略過 ${res.skippedDuplicates} 個重複）"
                } catch (e: Exception) {
                    "匯入失敗：${e.message}"
                }
            }
            reloadDataAsync()
            showMessage(msg)
        }
    }

    // ── General ────────────────────────────────────────────

    fun setAppearance(mode: AppearanceMode) {
        app.preferences.appearance = mode
        refresh()
    }

    fun setHapticFeedback(enabled: Boolean) {
        app.preferences.hapticFeedback = enabled
        refresh()
    }
}
