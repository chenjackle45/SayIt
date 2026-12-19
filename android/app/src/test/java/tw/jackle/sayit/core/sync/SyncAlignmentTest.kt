package tw.jackle.sayit.core.sync

import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tw.jackle.sayit.core.api.EnhancementPrompts
import tw.jackle.sayit.core.api.TextEnhancementClient
import tw.jackle.sayit.core.audio.WavMultipartBuilder
import tw.jackle.sayit.core.opencc.TraditionalChineseConverter
import tw.jackle.sayit.core.storage.AppPreferences
import tw.jackle.sayit.core.storage.MergedVocabulary
import tw.jackle.sayit.core.storage.VocabularyStore
import tw.jackle.sayit.core.text.EnhancementProvider
import tw.jackle.sayit.core.text.ModelCatalog
import tw.jackle.sayit.core.text.PromptPreset
import tw.jackle.sayit.core.text.TranscriptLanguage
import tw.jackle.sayit.ui.canSavePrompt
import java.io.File
import java.security.MessageDigest

class SyncAlignmentTest {
    @get:Rule val temp = TemporaryFolder()
    private val assets = File("src/main/assets")
    private val prompts = EnhancementPrompts { assets.resolve("prompts.json").readText() }
    private val converter = TraditionalChineseConverter.fromFile(assets.resolve("opencc/cn2tw.bin"))
    private val client = TextEnhancementClient()
    private val prefs = AppPreferences(MemoryPreferences().prefs)
    private val empty = MergedVocabulary(emptyList(), emptyList())

    private fun fixture(file: String) = javaClass.getResource("/sync-alignment/$file.json")!!.readBytes()

    @Test fun catalogMatchesDesktopIncludingNamesAndDefaults() {
        val llm = JSONObject(File("../../tests/fixtures/sync-ios/models.json").readText()).getJSONObject("llm")
        assertEquals(EnhancementProvider.entries.map { it.id }.toSet(), llm.keyNames())
        for (provider in EnhancementProvider.entries) {
            val rows = llm.getJSONArray(provider.id)
            val models = ModelCatalog.modelsFor(provider)
            assertEquals(rows.length(), models.size)
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                val item = models.single { it.id == row.getString("id") }
                assertEquals(row.getString("displayName"), item.displayName)
                assertEquals(row.getBoolean("isDefault"), item.isDefault)
            }
        }
    }

    @Test fun phonePromptRequests() = runTest {
        suspend fun checkRequest(system: String, wrapped: Boolean) {
            var sent: JSONObject? = null
            client.process("原文", prompts.config(prefs, prefs.transcriptLanguage, empty), true, true, "test",
                executor = { sent = JSONObject(it.bodyJson); 503 to "" })
            val messages = sent!!.getJSONArray("messages")
            assertEquals(system, messages.getJSONObject(0).getString("content"))
            assertEquals(if (wrapped) "<transcript>\n原文\n</transcript>" else "原文", messages.getJSONObject(1).getString("content"))
        }
        val data = JSONObject(fixture("prompts").decodeToString()).getJSONObject("content")
        val auto = data.getJSONObject("autoByUiLocale").getJSONObject("zh-TW")
        assertFalse(prefs.hasSyncedPrompt)
        assertEquals(PromptPreset.MINIMAL, prefs.selectedPrompt)
        val minimal = prompts.beginCustomPrompt(prefs)
        assertEquals(auto.getString("minimal"), minimal)
        checkRequest(minimal, true)
        prefs.selectedPrompt = PromptPreset.ACTIVE
        assertEquals(auto.getString("active"), prompts.beginCustomPrompt(prefs))
        checkRequest(auto.getString("active"), false)
        prefs.saveCustomPrompt(minimal + "保留語氣")
        checkRequest(minimal + "保留語氣", true)
        prefs.saveCustomPrompt("自己寫")
        checkRequest("自己寫", false)
        prefs.transcriptLanguage = TranscriptLanguage.JA
        prefs.selectedPrompt = PromptPreset.MINIMAL
        checkRequest(data.getJSONObject("byLocale").getJSONObject("ja").getString("minimal"), true)
    }

    @Test fun promptSaveLimits() {
        val limit = "😀".repeat(20_000)
        assertFalse(canSavePrompt(" \n\t", null))
        assertTrue(canSavePrompt(limit, null))
        assertFalse(canSavePrompt(limit + "\u0301", null))
        val seed = prompts.beginCustomPrompt(prefs)
        assertTrue(canSavePrompt(seed, null))
        assertFalse(canSavePrompt(seed, seed))
        assertTrue(canSavePrompt(seed + "改", seed))
    }

    @Test fun promptMigrationAndSync() {
        fun sync(p: AppPreferences, mode: String) {
            p.saveSyncedSettings(SyncBundle.parse("""{"v":2,"keys":{"groq":"test"},
                "settings":{"uiLocale":"en","promptMode":"$mode","customPrompt":"電腦 <transcript>"}}""").settings!!)
        }
        for (blank in listOf("", "  \n")) {
            val old = AppPreferences(MemoryPreferences("prompt_preset" to "custom", "custom_prompt" to blank).prefs)
            assertEquals(PromptPreset.MINIMAL, old.promptPreset)
            assertNull(old.localCustomPrompt)
        }
        val textOnly = MemoryPreferences("custom_prompt" to "另存")
        val migrated = AppPreferences(textOnly.prefs)
        assertEquals("另存", migrated.localCustomPrompt)
        assertFalse("local_prompt_preset" in textOnly.values)
        assertFalse("custom_prompt" in textOnly.values)
        val partial = MemoryPreferences("local_prompt_preset" to "active", "custom_prompt" to "另存")
        assertEquals(PromptPreset.ACTIVE, AppPreferences(partial.prefs).selectedPrompt)
        val before = textOnly.edits
        AppPreferences(textOnly.prefs)
        assertEquals(before, textOnly.edits)
        val memory = MemoryPreferences("prompt_preset" to "custom", "custom_prompt" to "手機")
        val old = AppPreferences(memory.prefs)
        assertFalse(old.hasSyncedPrompt)
        assertFalse("custom_prompt" in memory.values)
        assertEquals(PromptPreset.CUSTOM, old.selectedPrompt)
        assertEquals("手機", old.customPrompt)
        old.selectedPrompt = PromptPreset.ACTIVE
        sync(old, "minimal")
        assertEquals(PromptPreset.ACTIVE, old.promptPreset)
        assertEquals("手機", prompts.beginCustomPrompt(old))
        assertEquals(PromptPreset.CUSTOM, old.selectedPrompt)
        val active = AppPreferences(MemoryPreferences("prompt_preset" to "active").prefs)
        assertEquals(PromptPreset.ACTIVE, active.selectedPrompt)
        sync(prefs, "minimal")
        assertTrue(prefs.hasSyncedPrompt)
        assertNull(prefs.selectedPrompt)
        assertEquals("電腦 <transcript>", prompts.beginCustomPrompt(prefs))
        assertNull(prefs.selectedPrompt)
        prefs.saveCustomPrompt("本機")
        assertEquals(PromptPreset.CUSTOM, prefs.selectedPrompt)
        sync(prefs, "custom")
        assertEquals("本機", prompts.config(prefs, TranscriptLanguage.AUTO, empty).systemPrompt("原文"))
        prefs.selectedPrompt = null
        assertNull(prefs.selectedPrompt)
        val config = prompts.config(prefs, TranscriptLanguage.AUTO, empty)
        assertFalse(config.wrapTranscript)
        assertEquals("電腦 <transcript>", config.systemPrompt("原文"))
        assertEquals("本機", prompts.beginCustomPrompt(prefs))
        assertEquals("本機", prefs.customPrompt)
        val synced = AppPreferences(MemoryPreferences("ui_locale" to "en", "prompt_preset" to "custom", "custom_prompt" to "舊").prefs)
        assertNull(synced.localCustomPrompt)
        assertNull(synced.selectedPrompt)
        assertEquals("舊", synced.customPrompt)
    }

    @Test fun phoneOnlyUsesSelectedModelInRequest() = runTest {
        for (model in listOf("qwen/qwen3.8-27b", "gpt-5.6-luna")) {
            if (model == "gpt-5.6-luna") {
                prefs.enhancementProvider = EnhancementProvider.OPENAI
                prefs.enhancementModel = model
            }
            var sent: String? = null
            client.process("測試", prompts.config(prefs, prefs.transcriptLanguage, empty), true, true, "test",
                executor = { request ->
                    sent = JSONObject(request.bodyJson).getString("model")
                    503 to ""
                })
            assertEquals(model, sent)
        }
    }

    @Test fun copiesMatchDesktopDbe60d9() {
        fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val promptHash = "8bbe74d73a0d25867d524e364d9b26f5ec1f947c6fdac8bb43c587a4da7b2b7b"
        assertEquals(promptHash, sha(assets.resolve("prompts.json").readBytes()))
        assertEquals(promptHash, sha(fixture("prompts")))
        assertEquals("031e773304d33a9700df33699762e26145e9c7d46220b576fefdec7ddcb9a7ae", sha(fixture("cases")))
        assertEquals("ec9dca0d4e10c72810dd94e79a74d0afcf56416d46a813892497a0dd50f11480", sha(fixture("expected")))
        assertEquals("bb4957239f3653cdc8fc1cbd5381d29dfb0b47925903a38fbbdb36710ae6b3f3", sha(fixture("wr-source")))
    }

    @Test fun desktopRequestsFromRawTranscripts() = runTest {
        val cases = JSONObject(fixture("cases").decodeToString())
        val expected = JSONObject(fixture("expected").decodeToString())
        assertEquals(expected.keyNames(), cases.keyNames())
        val files = SyncFiles(temp.root)
        val store = VocabularyStore(temp.newFile("vocabulary.json"))
        val pcm = temp.newFile("fixture.pcm").apply { writeBytes(ByteArray(2)) }
        for (id in cases.keyNames()) {
            val input = cases.getJSONObject(id)
            val answer = expected.getJSONObject(id)
            val bundle = SyncBundle.parse(input.getJSONObject("bundle").toString())
            prefs.forceTraditionalChinese = input.getBoolean("forceTraditional")
            assertTrue(prefs.saveSyncedSettings(bundle.settings!!).incompatible.isEmpty())
            files.stage(bundle.vocab!!)
            files.publish()
            val vocabulary = store.merged()
            val upload = WavMultipartBuilder.buildUploadFile(pcm, prefs.whisperModel.id,
                vocabulary.buildWhisperPrompt().ifEmpty { null }, prefs.transcriptLanguage.whisperCode)
            val field = "name=\"prompt\"\r\n\r\n"
            val body = upload.file.readText()
            val prompt = if (field in body) body.substringAfter(field).substringBefore("\r\n--${upload.boundary}") else null
            assertEquals(id, answer.plain()["whisperPrompt"], prompt)
            val requests = answer.getJSONObject("requests")
            assertEquals(requests.keyNames(), EnhancementProvider.entries.map { it.id }.toSet())
            for (provider in EnhancementProvider.entries) {
                prefs.enhancementProvider = provider
                val config = prompts.config(prefs, prefs.transcriptLanguage, vocabulary)
                var sent: JSONObject? = null
                client.process(input.getString("rawText"), config, true, true, bundle.keys.getValue(provider),
                    convertToTraditional = converter::convert,
                    executor = { request ->
                        sent = JSONObject(request.bodyJson)
                        503 to ""
                    })
                val messages = sent!!.plain().filterKeys { it in setOf("messages", "system", "contents", "system_instruction") }
                assertEquals("$id / $provider", requests.getJSONObject(provider.id).plain(), messages)
            }
        }
    }

    @Test fun forceTraditionalOnlyChangesOutputOutsideTraditionalLocales() = runTest {
        prefs.forceTraditionalChinese = true
        val raw = "我们测试电脑"
        for ((language, expectedInput) in mapOf(
            TranscriptLanguage.JA to raw, TranscriptLanguage.ZH_CN to raw,
            TranscriptLanguage.AUTO to "我們測試電腦", TranscriptLanguage.YUE to "我們測試電腦",
        )) {
            val config = prompts.config(prefs, language, empty)
            suspend fun process(enabled: Boolean = true, threshold: Int = 0, status: Int = 200) =
                client.process(raw, config.copy(threshold = threshold), enabled, true, "fake",
                    convertToTraditional = converter::convert,
                    executor = { request ->
                        val messages = JSONObject(request.bodyJson).getJSONArray("messages")
                        assertEquals("<transcript>\n$expectedInput\n</transcript>", messages.getJSONObject(1).getString("content"))
                        status to """{"choices":[{"message":{"content":"测试软件"}}]}"""
                    })
            assertEquals("測試軟件", process().text)
            assertEquals("我們測試電腦", process(enabled = false).text)
            assertEquals("我們測試電腦", process(threshold = 30).text)
            assertEquals("我們測試電腦", process(status = 503).text)
        }
    }

    @Test fun autoUsesUiLanguageAndLoadsTheAssetOnce() = runTest {
        var loads = 0
        val catalog = EnhancementPrompts {
            loads++
            assets.resolve("prompts.json").readText()
        }
        val data = JSONObject(fixture("prompts").decodeToString()).getJSONObject("content")
        for (locale in data.getJSONObject("autoByUiLocale").keyNames()) {
            prefs.saveSyncedSettings(SyncBundle.parse("""{"v":2,"keys":{"groq":"fake"},
                "settings":{"uiLocale":"$locale","shortText":{"enabled":true,"chars":2}}}""").settings!!)
            val config = catalog.config(prefs, TranscriptLanguage.AUTO, empty)
            assertEquals(2, config.threshold)
            assertEquals(data.getJSONObject("autoByUiLocale").getJSONObject(locale).getString("minimal"),
                config.systemPrompt("电脑"))
            val result = client.process("电脑", config, true, true, "fake", convertToTraditional = converter::convert,
                executor = { 200 to """{"choices":[{"message":{"content":"开会"}}]}""" })
            assertEquals(if (locale == "zh-TW") "開會" else "开会", result.text)
        }
        assertEquals(1, loads)
    }

    @Test fun onlyMinimalStripsTagsAndEmptyCustomUsesUiLanguage() = runTest {
        val tagged = "<transcript>開會</transcript>"
        for (mode in PromptPreset.entries) {
            prefs.saveSyncedSettings(SyncBundle.parse("""{"v":2,"keys":{"groq":"test"},
                "settings":{"promptMode":"${mode.id}"}}""").settings!!)
            val config = prompts.config(prefs, TranscriptLanguage.EN, empty)
            if (mode == PromptPreset.CUSTOM) {
                val tw = JSONObject(fixture("prompts").decodeToString()).getJSONObject("content")
                    .getJSONObject("byLocale").getJSONObject("zh-TW")
                assertEquals(tw.getString("minimal"), config.systemPrompt("原文"))
            }
            val outcome = client.process("這是足夠長的逐字稿，測試模型輸出時有沒有剝標籤", config, true, true, "fake",
                executor = { 200 to """{"choices":[{"message":{"content":"$tagged"}}]}""" })
            assertEquals(if (mode == PromptPreset.MINIMAL) "開會" else tagged, outcome.text)
        }
    }
}

// Android 編譯期的 org.json 沒有 keySet()／toMap()；用 keys() 自己轉，執行期與裝置行為一致。
private fun JSONObject.keyNames(): Set<String> = keys().asSequence().toSet()

private fun JSONObject.plain(): Map<String, Any?> = keys().asSequence().associateWith { plainValue(get(it)) }

private fun plainValue(value: Any?): Any? = when (value) {
    is JSONObject -> value.plain()
    is org.json.JSONArray -> (0 until value.length()).map { plainValue(value.get(it)) }
    JSONObject.NULL -> null
    else -> value
}
