package tw.jackle.sayit.core.storage

import android.content.Context
import android.content.SharedPreferences
import tw.jackle.sayit.core.sync.SyncBundle
import tw.jackle.sayit.core.text.EnhancementProvider
import tw.jackle.sayit.core.text.ModelCatalog
import tw.jackle.sayit.core.text.PromptPreset
import tw.jackle.sayit.core.text.TranscriptLanguage
import tw.jackle.sayit.core.text.WhisperModel

enum class AppearanceMode(val id: String, val title: String) {
    SYSTEM("system", "跟隨系統"),
    LIGHT("light", "淺色"),
    DARK("dark", "深色");

    companion object {
        fun fromId(id: String?): AppearanceMode = entries.firstOrNull { it.id == id } ?: SYSTEM
    }
}

enum class RecordRetention(val id: String, val title: String, val days: Int?) {
    FOREVER("forever", "永遠", null),
    THIRTY_DAYS("thirtyDays", "30 天", 30),
    SEVEN_DAYS("sevenDays", "7 天", 7),
    NONE("none", "不保留", 0);

    fun includes(createdAtMs: Long, nowMs: Long): Boolean {
        val d = days ?: return true
        if (d <= 0) return false
        return createdAtMs >= nowMs - d.toLong() * 86_400_000L
    }

    companion object {
        fun fromId(id: String?): RecordRetention = entries.firstOrNull { it.id == id } ?: FOREVER
    }
}

/**
 * 同意紀錄格式與 iOS IosSyncedSettings 一致：以逗號分隔（例：`openai,declined:groq`）。
 */
object ConsentCodec {
    fun hasAgreed(provider: EnhancementProvider, raw: String?): Boolean? {
        val entries = raw.orEmpty().split(',')
        if (entries.contains("declined:${provider.id}")) return false
        if (entries.contains(provider.id)) return true
        return null
    }

    fun record(raw: String?, provider: EnhancementProvider, agreed: Boolean): String {
        val others = raw.orEmpty().split(',').filter {
            it.isNotEmpty() && it != provider.id && it != "declined:${provider.id}"
        }
        val entry = if (agreed) provider.id else "declined:${provider.id}"
        return (others + entry).joinToString(",")
    }

    fun hasAnyAgreed(raw: String?): Boolean {
        return EnhancementProvider.entries.any { hasAgreed(it, raw) == true }
    }
}

class AppPreferences internal constructor(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

    init {
        if (!prefs.getBoolean("short_text_migrated", false)) {
            val old = when {
                prefs.contains("short_text_threshold") -> prefs.getInt("short_text_threshold", 0)
                prefs.all.isNotEmpty() -> 8
                else -> 0
            }
            prefs.edit()
                .putBoolean("short_text_enabled", old > 0)
                .putInt("short_text_threshold", if (old > 0) old else 10)
                .putBoolean("short_text_migrated", true)
                .apply()
        }
        if (!prefs.contains("ui_locale") && (prefs.contains("prompt_preset") || prefs.contains("custom_prompt"))) {
            val preset = prefs.getString("prompt_preset", null)
            val text = prefs.getString("custom_prompt", null)
            val edit = prefs.edit().remove("prompt_preset").remove("custom_prompt")
            if (!text.isNullOrBlank()) edit.putString("local_custom_prompt", text)
            if (preset != null && (preset != PromptPreset.CUSTOM.id || !text.isNullOrBlank())) {
                edit.putString("local_prompt_preset", preset)
            }
            edit.apply()
        }
    }

    val uiLocale: String get() = prefs.getString("ui_locale", null) ?: "zh-TW"

    internal data class SettingsWrite(val count: Int, val incompatible: List<String>, val committed: Boolean)

    internal fun saveSyncedSettings(settings: SyncBundle.Settings): SettingsWrite = with(settings) {
        val edit = prefs.edit()
        val incompatible = mutableListOf<String>()
        var count = 0
        fun put(name: String, value: String?) {
            if (value != null) {
                edit.putString(name, value)
                count++
            }
        }
        fun checked(value: String?, label: String, valid: Boolean): String? {
            if (value != null && !valid) {
                incompatible += label
                return null
            }
            return value
        }
        put("ui_locale", checked(uiLocale, "介面語言", uiLocale in listOf("zh-TW", "zh-CN", "en", "ja", "ko")))
        put("whisper_model", checked(whisperModel, "轉錄模型", WhisperModel.entries.any { it.id == whisperModel }))
        put("transcript_language", checked(transcriptionLocale, "轉錄語言",
            TranscriptLanguage.entries.any { it.code == transcriptionLocale }))
        val invalidModel = llmProvider != null && llmModel != null &&
            ModelCatalog.models.none { it.provider.id == llmProvider && it.id == llmModel }
        if (invalidModel) {
            incompatible += "整理模型"
        } else {
            put("enhancement_provider", llmProvider)
            put("enhancement_model", llmModel)
        }
        put("prompt_preset", checked(promptMode, "整理模式", PromptPreset.entries.any { it.id == promptMode }))
        put("custom_prompt", customPrompt)
        shortText?.let {
            edit.putBoolean("short_text_enabled", it.enabled)
                .putInt("short_text_threshold", it.chars.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                .putBoolean("short_text_clamped", it.chars > Int.MAX_VALUE)
            count++
        }
        put("appearance", checked(theme, "外觀", AppearanceMode.entries.any { it.id == theme }))
        SettingsWrite(count, incompatible, count == 0 || edit.commit())
    }

    var syncTutorialSeen: Boolean
        get() = prefs.getBoolean("sync_tutorial_seen", false)
        set(value) { prefs.edit().putBoolean("sync_tutorial_seen", value).apply() }

    var onboardingCompleted: Boolean
        get() = prefs.getBoolean("onboarding_completed", false)
        set(value) { prefs.edit().putBoolean("onboarding_completed", value).apply() }

    var appearance: AppearanceMode
        get() = AppearanceMode.fromId(prefs.getString("appearance", null))
        set(value) { prefs.edit().putString("appearance", value.id).apply() }

    var hapticFeedback: Boolean
        get() = prefs.getBoolean("haptic_feedback", true)
        set(value) { prefs.edit().putBoolean("haptic_feedback", value).apply() }

    var whisperModel: WhisperModel
        get() = WhisperModel.fromId(prefs.getString("whisper_model", null))
        set(value) { prefs.edit().putString("whisper_model", value.id).apply() }

    var transcriptLanguage: TranscriptLanguage
        get() = TranscriptLanguage.fromCode(prefs.getString("transcript_language", null))
        set(value) { prefs.edit().putString("transcript_language", value.code).apply() }

    var forceTraditionalChinese: Boolean
        get() = prefs.getBoolean("force_traditional_chinese", false)
        set(value) { prefs.edit().putBoolean("force_traditional_chinese", value).apply() }

    var enhancementEnabled: Boolean
        get() = prefs.getBoolean("enhancement_enabled", true)
        set(value) { prefs.edit().putBoolean("enhancement_enabled", value).apply() }

    // 舊版欄位照舊接收同步，本機選擇一律成對寫入或清除。
    var enhancementProvider: EnhancementProvider
        get() = EnhancementProvider.fromId(prefs.getString("local_enhancement_provider", null)
            ?: prefs.getString("enhancement_provider", null))
        set(value) {
            val model = if (value == enhancementProvider) enhancementModel else ModelCatalog.defaultModelFor(value).id
            selectModel(value, model)
        }

    var enhancementModel: String
        get() = ModelCatalog.resolveModel(enhancementProvider, prefs.getString("local_enhancement_model", null)
            ?: prefs.getString("enhancement_model", null))
        set(value) { selectModel(enhancementProvider, value) }

    private fun selectModel(provider: EnhancementProvider, model: String) {
        prefs.edit().putString("local_enhancement_provider", provider.id)
            .putString("local_enhancement_model", model).apply()
    }

    val canFollowComputer: Boolean
        get() {
            val provider = prefs.getString("enhancement_provider", null)
            val model = prefs.getString("enhancement_model", null)
            return prefs.contains("local_enhancement_provider") &&
                ModelCatalog.models.any { it.provider.id == provider && it.id == model }
        }

    fun followComputer() {
        prefs.edit().remove("local_enhancement_provider").remove("local_enhancement_model").apply()
    }

    val hasSyncedPrompt: Boolean get() = prefs.contains("prompt_preset")
    val localCustomPrompt: String? get() = prefs.getString("local_custom_prompt", null)
    val syncedCustomPrompt: String? get() = prefs.getString("custom_prompt", null)

    // null 代表跟電腦一致。尚未同步時顯示精簡，但不把預設值寫成本機選擇。
    var selectedPrompt: PromptPreset?
        get() {
            val local = prefs.getString("local_prompt_preset", null)
            return if (local == null && hasSyncedPrompt) null else PromptPreset.fromId(local)
        }
        set(value) { prefs.edit().putString("local_prompt_preset", value?.id).apply() }

    val promptPreset: PromptPreset
        get() = selectedPrompt ?: PromptPreset.fromId(prefs.getString("prompt_preset", null))

    val customPrompt: String
        get() = (if (selectedPrompt == null) syncedCustomPrompt else localCustomPrompt).orEmpty()

    fun saveCustomPrompt(text: String) {
        prefs.edit().putString("local_prompt_preset", PromptPreset.CUSTOM.id)
            .putString("local_custom_prompt", text).apply()
    }

    val shortTextEnabled: Boolean get() = prefs.getBoolean("short_text_enabled", false)
    val shortTextClamped: Boolean get() = prefs.getBoolean("short_text_clamped", false)
    val effectiveThreshold: Int get() = if (shortTextEnabled) shortTextThreshold else 0

    var shortTextThreshold: Int
        get() = prefs.getInt("short_text_threshold", 10)
        set(value) {
            // 舊滑桿用 0 表示關閉，保留上一次的正數門檻。
            val edit = prefs.edit().putBoolean("short_text_enabled", value > 0)
            if (value > 0) edit.putInt("short_text_threshold", value)
            edit.putBoolean("short_text_clamped", false).apply()
        }

    var savesRecords: Boolean
        get() = prefs.getBoolean("saves_records", true)
        set(value) { prefs.edit().putBoolean("saves_records", value).apply() }

    var recordRetention: RecordRetention
        get() = RecordRetention.fromId(prefs.getString("record_retention", null))
        set(value) { prefs.edit().putString("record_retention", value.id).apply() }

    var floatingMicConsent: Boolean
        get() = prefs.getBoolean("floating_mic_consent", false)
        set(value) { prefs.edit().putBoolean("floating_mic_consent", value).apply() }

    /** 看過浮動麥克風推薦（引導頁或首頁卡片，選了設定或跳過都算），之後兩處都不再推薦。 */
    var floatingIntroSeen: Boolean
        get() = prefs.getBoolean("floating_intro_seen", false)
        set(value) { prefs.edit().putBoolean("floating_intro_seen", value).apply() }

    var groqAudioConsent: Boolean
        get() = prefs.getBoolean("groq_audio_consent", false)
        set(value) { prefs.edit().putBoolean("groq_audio_consent", value).apply() }

    var lastVoiceInsertionId: String?
        get() = prefs.getString("last_voice_insertion_id", null)
        set(value) { prefs.edit().putString("last_voice_insertion_id", value).apply() }

    private var rawEnhancementConsent: String
        get() = prefs.getString("enhancement_consent_map", "") ?: ""
        set(value) { prefs.edit().putString("enhancement_consent_map", value).apply() }

    fun enhancementConsentFor(provider: EnhancementProvider): Boolean? {
        return ConsentCodec.hasAgreed(provider, rawEnhancementConsent)
    }

    fun setEnhancementConsent(provider: EnhancementProvider, agreed: Boolean) {
        rawEnhancementConsent = ConsentCodec.record(rawEnhancementConsent, provider, agreed)
        // 現在的整理同意文字已經寫明包含「你選來修改的文字」
        if (agreed) setEditConsent(provider, true)
    }

    /** 送出選取文字的同意。另外存，舊版 App 讀原本的整理同意時意思才不會變；null 代表還沒問過。 */
    fun editConsentFor(provider: EnhancementProvider): Boolean? =
        ConsentCodec.hasAgreed(provider, prefs.getString("edit_consent_map", ""))

    fun setEditConsent(provider: EnhancementProvider, agreed: Boolean) {
        prefs.edit().putString("edit_consent_map",
            ConsentCodec.record(prefs.getString("edit_consent_map", ""), provider, agreed)).apply()
    }

    fun canSendSelection(provider: EnhancementProvider): Boolean =
        enhancementConsentFor(provider) == true && editConsentFor(provider) == true

    fun clearAllEnhancementConsents() {
        rawEnhancementConsent = ""
        prefs.edit().remove("edit_consent_map").apply()
    }

    fun hasAnyEnhancementConsent(): Boolean {
        return ConsentCodec.hasAnyAgreed(rawEnhancementConsent)
    }

    companion object {
        private const val PREFS_NAME = "sayit_preferences"
    }
}
