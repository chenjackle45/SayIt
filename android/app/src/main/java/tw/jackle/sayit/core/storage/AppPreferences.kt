package tw.jackle.sayit.core.storage

import android.content.Context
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

class AppPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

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

    var enhancementProvider: EnhancementProvider
        get() = EnhancementProvider.fromId(prefs.getString("enhancement_provider", null))
        set(value) { prefs.edit().putString("enhancement_provider", value.id).apply() }

    var enhancementModel: String
        get() = ModelCatalog.resolveModel(enhancementProvider, prefs.getString("enhancement_model", null))
        set(value) { prefs.edit().putString("enhancement_model", value).apply() }

    var promptPreset: PromptPreset
        get() = PromptPreset.fromId(prefs.getString("prompt_preset", null))
        set(value) { prefs.edit().putString("prompt_preset", value.id).apply() }

    var customPrompt: String
        get() = prefs.getString("custom_prompt", "") ?: ""
        set(value) { prefs.edit().putString("custom_prompt", value).apply() }

    var shortTextThreshold: Int
        get() = prefs.getInt("short_text_threshold", 8).coerceIn(0, 100)
        set(value) { prefs.edit().putInt("short_text_threshold", value.coerceIn(0, 100)).apply() }

    var savesRecords: Boolean
        get() = prefs.getBoolean("saves_records", true)
        set(value) { prefs.edit().putBoolean("saves_records", value).apply() }

    var recordRetention: RecordRetention
        get() = RecordRetention.fromId(prefs.getString("record_retention", null))
        set(value) { prefs.edit().putString("record_retention", value.id).apply() }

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
    }

    fun clearAllEnhancementConsents() {
        rawEnhancementConsent = ""
    }

    fun hasAnyEnhancementConsent(): Boolean {
        return ConsentCodec.hasAnyAgreed(rawEnhancementConsent)
    }

    companion object {
        private const val PREFS_NAME = "sayit_preferences"
    }
}
