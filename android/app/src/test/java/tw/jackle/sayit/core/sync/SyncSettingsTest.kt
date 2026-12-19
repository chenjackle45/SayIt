package tw.jackle.sayit.core.sync

import android.content.SharedPreferences
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import tw.jackle.sayit.core.api.EnhancementRequestConfig
import tw.jackle.sayit.core.api.TextEnhancementClient
import tw.jackle.sayit.core.storage.AppPreferences
import tw.jackle.sayit.core.text.EnhancementProvider
import tw.jackle.sayit.core.text.ModelCatalog
import tw.jackle.sayit.ui.AppUiState
import tw.jackle.sayit.ui.shortTextTitle
import tw.jackle.sayit.ui.enhancementWarning
import tw.jackle.sayit.ui.serviceHints
import tw.jackle.sayit.ui.transcriptionKeyStatuses
import tw.jackle.sayit.ui.parseThreshold
import tw.jackle.sayit.ui.thresholdNotice
import tw.jackle.sayit.ui.withShortText
import java.lang.reflect.Proxy

/** commit 回 false 也先改記憶體，模擬 Android 的部分成功。 */
internal class MemoryPreferences(vararg initial: Pair<String, Any>) {
    val values = mutableMapOf(*initial)
    var commits = 0
    var edits = 0
    var commit: () -> Boolean = { true }

    @Suppress("UNCHECKED_CAST")
    private fun <T> proxy(type: Class<T>, call: (Any, String, Array<out Any?>) -> Any?) =
        Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { obj, method, args ->
            call(obj, method.name, args.orEmpty())
        } as T

    val prefs = proxy(SharedPreferences::class.java) { _, name, args ->
        when (name) {
            "getAll" -> values
            "contains" -> args[0] in values
            "getInt", "getBoolean", "getString" -> values[args[0]] ?: args[1]
            "edit" -> {
                edits++
                val changes = mutableMapOf<String, Any>()
                val removed = mutableSetOf<String>()
                proxy(SharedPreferences.Editor::class.java) { editor, action, params ->
                    when (action) {
                        "putString", "putInt", "putBoolean" -> {
                            val key = params[0] as String
                            val value = params[1]
                            if (value == null) removed += key else changes[key] = value
                            editor
                        }
                        "remove" -> {
                            removed += params[0] as String
                            editor
                        }
                        "apply" -> {
                            values.keys.removeAll(removed)
                            values.putAll(changes)
                        }
                        "commit" -> {
                            values.putAll(changes)
                            commits++
                            commit()
                        }
                        else -> error(action)
                    }
                }
            }
            else -> error(name)
        }
    }
}

class SyncSettingsTest {
    private fun parse(fields: String) = SyncBundle.parse(
        """{"v":2,"keys":{"groq":"test"},"settings":{$fields}}"""
    ).settings!!

    @Test fun geminiUsesMarkedDefault() {
        val provider = EnhancementProvider.GEMINI
        assertEquals("gemini-3.5-flash-lite", ModelCatalog.defaultModelFor(provider).id)
        assertEquals("gemini-3.5-flash-lite", ModelCatalog.resolveModel(provider, "expired"))
    }

    @Test fun reselectingServiceKeepsEffectiveModel() {
        val data = MemoryPreferences("enhancement_provider" to "gemini", "enhancement_model" to "gemini-3.6-flash")
        val prefs = AppPreferences(data.prefs)
        prefs.enhancementProvider = EnhancementProvider.GEMINI
        assertEquals("gemini-3.6-flash", prefs.enhancementModel)
        assertTrue(prefs.canFollowComputer)

        prefs.enhancementProvider = EnhancementProvider.OPENAI
        assertEquals(ModelCatalog.defaultModelFor(EnhancementProvider.OPENAI).id, data.values["local_enhancement_model"])
        prefs.enhancementProvider = EnhancementProvider.GEMINI
        assertEquals("gemini-3.5-flash-lite", prefs.enhancementModel)
        prefs.enhancementModel = "gemini-3.6-flash"
        prefs.enhancementProvider = EnhancementProvider.GEMINI
        assertEquals("gemini-3.6-flash", prefs.enhancementModel)
    }

    @Test fun serviceHintsRequireKeys() {
        val state = AppUiState(keyStatuses = mapOf(EnhancementProvider.GROQ to "已設定",
            EnhancementProvider.OPENAI to "已設定", EnhancementProvider.ANTHROPIC to "未設定",
            EnhancementProvider.GEMINI to "未設定"))
        assertEquals(listOf(null, null, "先設定金鑰", "先設定金鑰"), state.keyStatuses.serviceHints)
    }

    @Test fun groq401RequiresKeyReplacementBeforeModelSelection() {
        val state = AppUiState(keyStatuses = mapOf(EnhancementProvider.GROQ to "已設定",
            EnhancementProvider.OPENAI to "已設定"))
        val statuses = state.transcriptionKeyStatuses(rejected = true)
        assertEquals("目前金鑰驗證失敗，請更換", statuses[EnhancementProvider.GROQ])
        assertEquals("先設定金鑰", statuses.serviceHints[state.enhancementProvider.ordinal])
        assertNull(statuses.serviceHints[EnhancementProvider.OPENAI.ordinal])
        val missing = AppUiState(keyStatuses = mapOf(EnhancementProvider.GROQ to "未設定"))
        assertEquals("未設定", missing.transcriptionKeyStatuses(rejected = true)[EnhancementProvider.GROQ])
        assertNull(state.transcriptionKeyStatuses(rejected = false).serviceHints[EnhancementProvider.GROQ.ordinal])
    }

    @Test fun localPairSurvivesSyncUntilClearedInOneEdit() {
        val data = MemoryPreferences("enhancement_provider" to "openai", "enhancement_model" to "gpt-5.6-luna")
        val prefs = AppPreferences(data.prefs)
        assertEquals("gpt-5.6-luna", prefs.enhancementModel)
        assertFalse(prefs.canFollowComputer)
        val before = data.edits
        prefs.enhancementProvider = EnhancementProvider.GEMINI
        assertEquals(before + 1, data.edits)
        assertEquals("gemini-3.5-flash-lite", prefs.enhancementModel)
        assertEquals("gpt-5.6-luna", data.values["enhancement_model"])
        assertTrue(prefs.canFollowComputer)
        prefs.enhancementModel = "gemini-3.6-flash"
        assertEquals(before + 2, data.edits)
        prefs.saveSyncedSettings(parse(""""llmProvider":"anthropic","llmModel":"claude-haiku-5-5""""))
        val saved = AppPreferences(data.prefs)
        assertEquals(EnhancementProvider.GEMINI, saved.enhancementProvider)
        assertEquals("gemini-3.6-flash", saved.enhancementModel)
        assertTrue(saved.canFollowComputer)
        saved.followComputer()
        assertEquals(before + 4, data.edits)
        assertFalse(saved.canFollowComputer)
        assertEquals(EnhancementProvider.ANTHROPIC, saved.enhancementProvider)
        assertEquals("claude-haiku-5-5", saved.enhancementModel)
        assertFalse(data.values.keys.any { it.startsWith("local_enhancement_") })
    }

    @Test fun modelOnlySelectionRequiresAnActualValidPairToFollow() {
        for (data in listOf(MemoryPreferences(), MemoryPreferences("enhancement_provider" to "groq"),
            MemoryPreferences("enhancement_model" to "qwen/qwen3.8-27b"),
            MemoryPreferences("enhancement_provider" to "gemini", "enhancement_model" to "gpt-6-luna"))) {
            val prefs = AppPreferences(data.prefs)
            val provider = prefs.enhancementProvider
            val model = ModelCatalog.modelsFor(provider).first { !it.isDefault }.id
            prefs.enhancementModel = model
            assertFalse(prefs.canFollowComputer)
            prefs.saveSyncedSettings(parse(""""llmProvider":"openai","llmModel":"gpt-6-luna""""))
            assertEquals(provider, prefs.enhancementProvider)
            assertEquals(model, prefs.enhancementModel)
            assertTrue(prefs.canFollowComputer)
        }
    }

    @Test fun migratesOnlyOnce() {
        for ((data, enabled, chars) in listOf(
            Triple(MemoryPreferences(), false, 10),
            Triple(MemoryPreferences("short_text_threshold" to 0), false, 10),
            Triple(MemoryPreferences("short_text_threshold" to 8), true, 8),
            Triple(MemoryPreferences("short_text_threshold" to 99), true, 99),
            Triple(MemoryPreferences("onboarding_completed" to false), true, 8),
            Triple(MemoryPreferences("haptic_feedback" to false), true, 8),
        )) {
            val prefs = AppPreferences(data.prefs)
            assertEquals(enabled, prefs.shortTextEnabled)
            assertEquals(chars, prefs.shortTextThreshold)
            assertEquals(if (enabled) chars else 0, prefs.effectiveThreshold)
            assertEquals("zh-TW", prefs.uiLocale)
            prefs.shortTextThreshold = 180
            assertEquals(180, prefs.effectiveThreshold)
            prefs.shortTextThreshold = 0
            val restarted = AppPreferences(data.prefs)
            assertEquals(180, restarted.shortTextThreshold)
            assertEquals(0, restarted.effectiveThreshold)
            assertEquals(3, data.edits)
        }
    }

    @Test fun disabledThresholdPreservesLastCountAndShowsEffectiveTitle() {
        assertEquals(10, AppUiState().shortTextThreshold)
        for (data in listOf(MemoryPreferences(), MemoryPreferences("short_text_threshold" to 0))) {
            val prefs = AppPreferences(data.prefs)
            fun screen() = AppUiState().withShortText(prefs)
            assertEquals(10, screen().shortTextThreshold)
            prefs.shortTextThreshold = 12
            prefs.shortTextThreshold = 0
            assertEquals(12, screen().shortTextThreshold)
            assertEquals("短文字門檻：全部送 AI 整理", screen().shortTextTitle)
            prefs.shortTextThreshold = 8
            assertTrue(screen().shortTextEnabled)
            assertEquals(8, screen().shortTextThreshold)
            assertEquals("短文字門檻：未滿 8 字不送 AI 整理", screen().shortTextTitle)
        }
    }

    @Test fun thresholdInputAcceptsOnlyPositiveIntRange() {
        for (value in listOf(1, 31, 180, 16777217, Int.MAX_VALUE)) {
            assertEquals(value, parseThreshold(value.toString()))
        }
        for (invalid in listOf("", "0", "-1", "3.5", "2147483648", "abc")) assertNull(parseThreshold(invalid))
    }

    @Test fun inputKeepsExactCountAndReportsOnlyIntegerOverflow() {
        val prefs = AppPreferences(MemoryPreferences().prefs)
        prefs.shortTextThreshold = 99
        val state = AppUiState().withShortText(prefs)
        assertEquals(99, state.shortTextThreshold)
        assertEquals("短文字門檻：未滿 99 字不送 AI 整理", state.shortTextTitle)
        assertNull(state.thresholdNotice)
        assertEquals(99, prefs.effectiveThreshold)
        prefs.saveSyncedSettings(parse(""""shortText":{"enabled":true,"chars":2147483648}"""))
        val clamped = AppUiState().withShortText(prefs)
        assertEquals("短文字門檻同步值超過上限，已調整為 2147483647 字", clamped.thresholdNotice)
        assertEquals(Int.MAX_VALUE, clamped.shortTextThreshold)
        assertEquals(Int.MAX_VALUE, prefs.effectiveThreshold)
        prefs.shortTextThreshold = 14
        assertEquals(14, AppUiState().withShortText(prefs).shortTextThreshold)
        assertNull(AppUiState().withShortText(prefs).thresholdNotice)
    }

    @Test fun zeroThresholdClearsClampNoticeAndKeepsLastPositiveValue() {
        val data = MemoryPreferences()
        val prefs = AppPreferences(data.prefs)
        prefs.saveSyncedSettings(parse(""""shortText":{"enabled":true,"chars":2147483648}"""))
        assertTrue(prefs.shortTextClamped)
        prefs.shortTextThreshold = 0
        val saved = AppPreferences(data.prefs)
        assertEquals(0, saved.effectiveThreshold)
        assertEquals(Int.MAX_VALUE, saved.shortTextThreshold)
        assertFalse(saved.shortTextClamped)
        assertNull(AppUiState().withShortText(saved).thresholdNotice)
    }

    @Test fun explainsMissingKeyOrConsentForSelectedService() {
        val p = EnhancementProvider.OPENAI
        val state = AppUiState(enhancementProvider = p, keyStatuses = mapOf(p to "未設定"))
        assertNull(state.copy(enhancementEnabled = false, enhancementConsent = false).enhancementWarning)
        assertEquals("整理尚不可用：OpenAI 未設定金鑰、尚未同意傳送文字", state.copy(enhancementConsent = false).enhancementWarning)
        assertEquals("整理尚不可用：OpenAI 未設定金鑰", state.enhancementWarning)
        assertEquals("整理尚不可用：OpenAI 未設定金鑰", state.copy(enhancementConsent = true).enhancementWarning)
        val ready = state.copy(keyStatuses = mapOf(p to "已設定"), enhancementConsent = true)
        assertNull(ready.enhancementWarning)
        assertNull(ready.copy(enhancementConsent = null).enhancementWarning)
        assertEquals("整理尚不可用：OpenAI 尚未同意傳送文字", ready.copy(enhancementConsent = false).enhancementWarning)
        assertEquals("整理尚不可用：OpenAI 金鑰讀取失敗", ready.copy(keyStatuses = mapOf(p to "讀取失敗")).enhancementWarning)
    }

    @Test fun exactlyAtThresholdReachesConsentCheck() = runTest {
        val prefs = AppPreferences(MemoryPreferences("short_text_threshold" to 8).prefs)
        val client = TextEnhancementClient()
        suspend fun result(length: Int) = client.process(
            "字".repeat(length),
            EnhancementRequestConfig(EnhancementProvider.GROQ, "model", { "prompt" },
                convertTranscript = false, threshold = prefs.effectiveThreshold),
            enhancementEnabled = true, hasConsent = false, apiKey = null,
        ).fallbackReason
        assertEquals("字數未達門檻", result(7))
        assertEquals("已選擇只轉文字", result(8))
        prefs.shortTextThreshold = 0
        assertEquals("已選擇只轉文字", result(1))
    }

    @Test fun overwritesExactlyNineSettingsInOneCommit() {
        val data = MemoryPreferences(
            "force_traditional_chinese" to true, "enhancement_enabled" to false, "saves_records" to false,
            "record_retention" to "none", "haptic_feedback" to false, "enhancement_consent_map" to "declined:groq",
            "groq_audio_consent" to true, "onboarding_completed" to true,
        )
        val local = data.values.toMap()
        val prefs = AppPreferences(data.prefs)
        val result = prefs.saveSyncedSettings(parse("""
            "uiLocale":"en","whisperModel":"whisper-large-v3-turbo","transcriptionLocale":"ja",
            "llmProvider":"openai","llmModel":"gpt-6-luna","promptMode":"custom",
            "customPrompt":"😄","shortText":{"enabled":false,"chars":2147483648},"theme":"dark",
            "groqAudioConsent":false,"savesRecords":true,"enhancementEnabled":true
        """))
        assertEquals(AppPreferences.SettingsWrite(9, emptyList(), true), result)
        assertEquals(1, data.commits)
        assertEquals(2, data.edits)
        assertEquals(local, data.values.filterKeys { it in local })
        val saved = AppPreferences(data.prefs)
        assertEquals("en", saved.uiLocale)
        assertEquals("whisper-large-v3-turbo", saved.whisperModel.id)
        assertEquals("ja", saved.transcriptLanguage.code)
        assertEquals("openai", saved.enhancementProvider.id)
        assertEquals("gpt-6-luna", saved.enhancementModel)
        assertEquals("custom", saved.promptPreset.id)
        assertEquals("😄", saved.customPrompt)
        assertEquals("dark", saved.appearance.id)
        assertFalse(saved.shortTextEnabled)
        assertTrue(saved.shortTextClamped)
        assertTrue(AppUiState().withShortText(saved).shortTextClamped)
        assertEquals(Int.MAX_VALUE, saved.shortTextThreshold)
        saved.shortTextThreshold = 1
        assertFalse(saved.shortTextClamped)
        saved.saveSyncedSettings(parse(""""shortText":{"enabled":true,"chars":9223372036854775807}"""))
        assertEquals(Int.MAX_VALUE, saved.effectiveThreshold)
        saved.saveSyncedSettings(parse(""""shortText":{"enabled":true,"chars":2147483647}"""))
        assertFalse(saved.shortTextClamped)
        assertEquals(Int.MAX_VALUE, saved.effectiveThreshold)
    }

    @Test fun skipsInvalidPairsAndMissingFields() {
        val data = MemoryPreferences("enhancement_provider" to "gemini", "enhancement_model" to "gemini-3.6-flash")
        val prefs = AppPreferences(data.prefs)
        val before = data.values.toMap()
        for (fields in listOf("", """"llmProvider":"openai"""", """"llmModel":"gpt-6-luna"""")) {
            assertEquals(AppPreferences.SettingsWrite(0, emptyList(), true), prefs.saveSyncedSettings(parse(fields)))
        }
        assertEquals(0, data.commits)
        for (provider in listOf("unknown", "groq")) {
            val result = prefs.saveSyncedSettings(parse(""""llmProvider":"$provider","llmModel":"gpt-6-luna""""))
            assertEquals(AppPreferences.SettingsWrite(0, listOf("整理模型"), true), result)
        }
        assertEquals(before, data.values)
    }

    @Test fun nonStringSettingsAreReportedRatherThanTreatedAsMissing() {
        val data = MemoryPreferences()
        val prefs = AppPreferences(data.prefs)
        val result = prefs.saveSyncedSettings(parse("""
            "uiLocale":null,"whisperModel":123,"transcriptionLocale":false,"promptMode":[],"theme":{}
        """))
        assertEquals(listOf("介面語言", "轉錄模型", "轉錄語言", "整理模式", "外觀"), result.incompatible)
        assertEquals(0, data.commits)
    }

    @Test fun rejectsInvalidShortText() {
        for ((field, reason) in listOf(
            "0" to "chars 必須是正整數", "-1" to "chars 必須是正整數",
            "1.5" to "chars 格式錯誤", "\"8\"" to "chars 格式錯誤",
        )) {
            assertEquals(reason, assertThrows(IllegalArgumentException::class.java) {
                parse(""""shortText":{"enabled":true,"chars":$field}""")
            }.message)
        }
        assertEquals("enabled 格式錯誤", assertThrows(IllegalArgumentException::class.java) {
            parse(""""shortText":{"chars":10}""")
        }.message)
    }
}
