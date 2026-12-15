package tw.jackle.sayit.core.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import tw.jackle.sayit.core.api.KeyValidationResult
import tw.jackle.sayit.core.api.isVisibleApiKey
import tw.jackle.sayit.core.storage.AppPreferences
import tw.jackle.sayit.core.text.EnhancementProvider

enum class SaveState { Saved, Uncertain, NotRun }
enum class SyncStep { KeyFormat, Validation, Stage, Marker, Keys, Settings, Vocabulary, Finish }

data class SyncResult(
    val groq: KeyValidationResult?, // 與手機相同時略過驗證
    val keyStates: Map<EnhancementProvider, SaveState>,
    val settings: SaveState,
    val vocabulary: SaveState,
    val settingsCount: Int,
    val vocabularyCount: Int,
    val incompatible: List<String>,
    val failedStep: SyncStep?,
    val isLegacy: Boolean,
) {
    val keyCount get() = keyStates.values.count { it == SaveState.Saved }
    val keys get() = when {
        SaveState.Uncertain in keyStates.values -> SaveState.Uncertain
        keyCount == keyStates.size -> SaveState.Saved
        else -> SaveState.NotRun
    }
}

internal sealed interface SyncRunState {
    data object Idle : SyncRunState
    data object Running : SyncRunState
    data class Done(val result: SyncResult) : SyncRunState
}

/** 由 Application 持有。畫面只等結果，取消等待不會取消寫入；重掃、解除提醒共用同一把鎖。 */
internal class SyncWriter(
    private val files: SyncFiles,
    private val preferences: AppPreferences,
    private val currentGroq: () -> String?,
    private val validate: suspend (String) -> KeyValidationResult,
    private val saveKey: (EnhancementProvider, String) -> Unit,
    private val invalidateCache: () -> Unit,
    private val refresh: () -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val state = MutableStateFlow<SyncRunState>(SyncRunState.Idle)
    val runState = state.asStateFlow()

    fun clearResult() {
        state.update { if (it is SyncRunState.Done) SyncRunState.Idle else it }
    }

    suspend fun keepPhoneKey(provider: EnhancementProvider) = scope.async {
        mutex.withLock { files.writeMarker(files.readMarker() - provider) }
    }.await()

    suspend fun importBundle(bundle: SyncBundle): SyncResult = scope.async {
        mutex.withLock {
            state.value = SyncRunState.Running
            val outcome = write(bundle)
            state.value = SyncRunState.Done(outcome)
            outcome
        }
    }.await()

    private suspend fun write(bundle: SyncBundle): SyncResult {
        var groq: KeyValidationResult? = null
        val keys = bundle.keys.mapValuesTo(linkedMapOf()) { SaveState.NotRun }
        var settings = SaveState.NotRun
        var vocabulary = SaveState.NotRun
        var settingsCount = 0
        var incompatible = emptyList<String>()
        fun outcome(failure: SyncStep?) = SyncResult(
            groq, keys, settings, vocabulary, settingsCount,
            if (vocabulary == SaveState.Saved) bundle.vocab.orEmpty().size else 0,
            incompatible, failure, bundle.isLegacy,
        )

        var step = SyncStep.Validation
        try {
            val trimmedKeys = bundle.keys.mapValues { it.value.trim() }
            if (trimmedKeys.values.any { !it.isVisibleApiKey() }) return outcome(SyncStep.KeyFormat)
            val key = trimmedKeys.getValue(EnhancementProvider.GROQ)
            if (key != currentGroq()) {
                groq = validate(key)
                if (groq is KeyValidationResult.Failed) return outcome(step)
            }

            step = SyncStep.Stage
            bundle.vocab?.let { files.stage(it) }

            step = SyncStep.Marker
            val remaining = if (bundle.isLegacy) null else {
                val previous = files.readMarker()
                files.writeMarker(previous + keys.keys)
                previous - keys.keys
            }

            step = SyncStep.Keys
            for ((provider, value) in trimmedKeys) {
                keys[provider] = SaveState.Uncertain
                saveKey(provider, value)
                keys[provider] = SaveState.Saved
            }

            bundle.settings?.let {
                step = SyncStep.Settings
                settings = SaveState.Uncertain
                val saved = preferences.saveSyncedSettings(it)
                incompatible = saved.incompatible
                if (!saved.committed) return outcome(step)
                settingsCount = saved.count
                settings = if (saved.count > 0) SaveState.Saved else SaveState.NotRun
            }

            if (bundle.vocab != null) {
                step = SyncStep.Vocabulary
                vocabulary = SaveState.Uncertain
                files.publish()
                vocabulary = SaveState.Saved
            }

            step = SyncStep.Finish
            remaining?.let { files.writeMarker(it) }
            return outcome(null)
        } catch (_: Exception) {
            return outcome(step)
        } finally {
            // 刷新失敗不能覆蓋寫入結果，也不能阻止呼叫端發布 Done。
            runCatching(invalidateCache)
            runCatching(refresh)
        }
    }
}
