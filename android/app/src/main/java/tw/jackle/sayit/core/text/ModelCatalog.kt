package tw.jackle.sayit.core.text

enum class EnhancementProvider(
    val id: String,
    val displayName: String,
    val timeoutSeconds: Long,
) {
    GROQ("groq", "Groq", 8L),
    OPENAI("openai", "OpenAI", 30L),
    ANTHROPIC("anthropic", "Anthropic", 30L),
    GEMINI("gemini", "Google Gemini", 30L);

    companion object {
        fun fromId(id: String?): EnhancementProvider {
            return entries.firstOrNull { it.id == id } ?: GROQ
        }
    }
}

enum class WhisperModel(
    val id: String,
    val displayName: String,
    val subtitle: String,
) {
    LARGE_V3("whisper-large-v3", "Whisper Large v3", "辨識最準（預設）"),
    LARGE_V3_TURBO("whisper-large-v3-turbo", "Whisper Large v3 Turbo", "速度最快");

    companion object {
        fun fromId(id: String?): WhisperModel {
            return entries.firstOrNull { it.id == id } ?: LARGE_V3
        }
    }
}

data class LlmModelSpec(
    val id: String,
    val provider: EnhancementProvider,
    val displayName: String,
    val note: String,
    val isDefault: Boolean = false,
)

enum class TranscriptLanguage(
    val code: String,
    val whisperCode: String?,
    val displayName: String,
) {
    AUTO("auto", null, "自動偵測"),
    ZH_TW("zh-TW", "zh", "繁體中文"),
    ZH_CN("zh-CN", "zh", "簡體中文"),
    YUE("yue", "yue", "廣東話"),
    EN("en", "en", "English"),
    JA("ja", "ja", "日本語"),
    KO("ko", "ko", "한국어");

    companion object {
        fun fromCode(code: String?): TranscriptLanguage {
            return entries.firstOrNull { it.code == code } ?: AUTO
        }
    }
}

enum class PromptPreset(
    val id: String,
    val displayName: String,
    val subtitle: String,
) {
    MINIMAL("minimal", "精簡整理", "去贅字、修錯字、補標點，保留原本語氣與語序"),
    ACTIVE("active", "積極整理", "整理得更通順有條理，適合長段口述與草稿"),
    CUSTOM("custom", "自訂指示", "照你自己寫的系統指示整理");

    companion object {
        fun fromId(id: String?): PromptPreset {
            return entries.firstOrNull { it.id == id } ?: MINIMAL
        }
    }
}

object ModelCatalog {
    val models: List<LlmModelSpec> = listOf(
        LlmModelSpec("qwen/qwen3.8-27b", EnhancementProvider.GROQ, "Qwen3.8 27B (Preview)", "免費額度佳，繁中均衡（預設）", isDefault = true),
        LlmModelSpec("openai/gpt-oss-120b", EnhancementProvider.GROQ, "GPT OSS 120B", "高精準度"),
        LlmModelSpec("openai/gpt-oss-20b", EnhancementProvider.GROQ, "GPT OSS 20B", "極速輕量"),
        LlmModelSpec("gpt-6-luna", EnhancementProvider.OPENAI, "GPT-6 Luna", "最新輕量模型", isDefault = true),
        LlmModelSpec("gpt-5.6-luna", EnhancementProvider.OPENAI, "GPT-5.6 Luna", "穩定平衡"),
        LlmModelSpec("claude-haiku-5-5", EnhancementProvider.ANTHROPIC, "Claude Haiku 5.5", "最新快速模型", isDefault = true),
        LlmModelSpec("claude-haiku-4-5-20251001", EnhancementProvider.ANTHROPIC, "Claude Haiku 4.5", "穩定版本"),
        LlmModelSpec("gemini-3.6-flash", EnhancementProvider.GEMINI, "Gemini 3.6 Flash", "快速高準確"),
        LlmModelSpec("gemini-3.5-flash-lite", EnhancementProvider.GEMINI, "Gemini 3.5 Flash-Lite", "極速低延遲", isDefault = true),
    )

    fun modelsFor(provider: EnhancementProvider): List<LlmModelSpec> =
        models.filter { it.provider == provider }

    fun defaultModelFor(provider: EnhancementProvider): LlmModelSpec =
        models.first { it.provider == provider && it.isDefault }

    fun resolveModel(provider: EnhancementProvider, modelId: String?): String {
        val candidates = modelsFor(provider)
        return candidates.firstOrNull { it.id == modelId }?.id ?: defaultModelFor(provider).id
    }
}
