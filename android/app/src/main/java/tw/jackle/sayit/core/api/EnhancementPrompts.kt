package tw.jackle.sayit.core.api

import org.json.JSONObject
import tw.jackle.sayit.core.storage.AppPreferences
import tw.jackle.sayit.core.storage.MergedVocabulary
import tw.jackle.sayit.core.text.PromptPreset
import tw.jackle.sayit.core.text.TranscriptLanguage
import tw.jackle.sayit.core.text.selectEnhancementTerms

internal class EnhancementPrompts(load: () -> String) {
    private val content by lazy { JSONObject(load()).getJSONObject("content") }

    fun edit(uiLocale: String, instruction: String): String =
        "${content.getJSONObject("editByUiLocale").getString(uiLocale)}\n\n<instruction>\n$instruction\n</instruction>"

    fun beginCustomPrompt(prefs: AppPreferences): String {
        prefs.localCustomPrompt?.let {
            prefs.selectedPrompt = PromptPreset.CUSTOM
            return it
        }
        return prefs.syncedCustomPrompt
            ?: config(prefs, prefs.transcriptLanguage, MergedVocabulary(emptyList(), emptyList())).systemPrompt("")
    }

    fun config(
        prefs: AppPreferences,
        language: TranscriptLanguage,
        vocabulary: MergedVocabulary,
    ): EnhancementRequestConfig {
        val uiLocale = prefs.uiLocale
        val auto = language == TranscriptLanguage.AUTO
        val effective = if (auto) uiLocale else language.code
        val preset = prefs.promptPreset
        val custom = prefs.customPrompt
        val minimal = preset == PromptPreset.MINIMAL
        return EnhancementRequestConfig(
            provider = prefs.enhancementProvider,
            model = prefs.enhancementModel,
            threshold = prefs.effectiveThreshold,
            forceTraditionalChinese = prefs.forceTraditionalChinese,
            convertTranscript = effective == "zh-TW" || effective == "yue",
            wrapTranscript = minimal || (prefs.selectedPrompt == PromptPreset.CUSTOM && "<transcript>" in custom),
            systemPrompt = { text ->
                val locale = if (preset == PromptPreset.CUSTOM) uiLocale else effective
                val localized = content.getJSONObject("byLocale").getJSONObject(locale)
                val base = when {
                    preset == PromptPreset.CUSTOM -> custom.ifEmpty { localized.getString("minimal") }
                    auto -> content.getJSONObject("autoByUiLocale").getJSONObject(uiLocale).getString(preset.id)
                    else -> localized.getString(preset.id)
                }
                val terms = vocabulary.selectEnhancementTerms(text)
                if (terms.isEmpty()) base else {
                    val note = localized.getString(if (minimal) "revisedNote" else "legacyNote")
                    "$base\n\n$note\n<vocabulary>\n${terms.joinToString(", ")}\n</vocabulary>"
                }
            },
        )
    }
}
