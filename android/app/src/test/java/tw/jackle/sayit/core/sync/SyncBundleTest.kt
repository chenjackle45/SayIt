package tw.jackle.sayit.core.sync

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import tw.jackle.sayit.core.text.EnhancementProvider

class SyncBundleTest {
    private fun bundle() = JSONObject().put("v", 2).put("keys", JSONObject().put("groq", "test"))

    private fun rejects(reason: String, json: String) {
        val error = assertThrows(IllegalArgumentException::class.java) { SyncBundle.parse(json) }
        assertTrue(reason, error.message!!.contains(reason))
        assertNull(error.cause)
    }

    @Test fun requiredVersionAndGroq() {
        for (v in listOf(null, 1, 3, "2", 2.5)) rejects("請更新 App", bundle().put("v", v).toString())
        rejects("Groq", """{"v":2}""")
        for (bad in listOf(null, "", "a b", "中", "a".repeat(513), 123, "a\u007F")) {
            val keys = JSONObject().put("groq", bad).put("openai", "ok")
            rejects("Groq", bundle().put("keys", keys).toString())
        }
        rejects("JSON 格式錯誤", """{"keys":{"groq":"test"}""")
    }

    @Test fun rejectInvalidOpenAiKey() {
        rejects("OpenAI 金鑰格式不對，請重新複製", """{"v":2,"keys":{"groq":"ok","openai":"a b"}}""")
    }

    @Test fun rejectInvalidAnthropicKey() {
        rejects("Anthropic 金鑰格式不對，請重新複製", """{"v":2,"keys":{"groq":"ok","anthropic":"扣"}}""")
    }

    @Test fun rejectInvalidGeminiKey() {
        for (bad in listOf("中", 123)) {
            val keys = JSONObject().put("groq", "ok").put("gemini", bad)
            rejects("Google Gemini 金鑰格式不對，請重新複製", bundle().put("keys", keys).toString())
        }
    }

    @Test fun trimAndSkipEmptyKeysAsInDesktopQr() {
        val keys = JSONObject().put("groq", " !~ ").put("openai", "  ").put("unknown", "other")
        val parsed = SyncBundle.parse(bundle().put("keys", keys).toString())
        assertTrue(parsed.keys == mapOf(EnhancementProvider.GROQ to "!~"))
        assertFalse(parsed.toString().contains("!~"))
        EnhancementProvider.entries.forEach { keys.put(it.id, "a".repeat(512)) }
        assertEquals(4, SyncBundle.parse(bundle().put("keys", keys).toString()).keys.size)
    }

    @Test fun omissionIsDifferentFromEmpty() {
        val parsed = SyncBundle.parse(bundle().toString())
        assertNull(parsed.settings)
        assertNull(parsed.vocab)
        assertEquals(emptyList<SyncBundle.Term>(), SyncBundle.parse(bundle().put("vocab", org.json.JSONArray()).toString()).vocab)
        for (field in listOf("llmProvider", "llmModel")) {
            val settings = JSONObject().put(field, "one")
            val result = SyncBundle.parse(bundle().put("settings", settings).toString()).settings!!
            assertEquals(SyncBundle.Settings(null, null, null, null, null, null, null, null, null), result)
        }
    }

    @Test fun promptLimitUsesCodePoints() {
        val text = "😄".repeat(20_000)
        val settings = JSONObject().put("customPrompt", text)
        val source = bundle().put("settings", settings)
        assertEquals(text, SyncBundle.parse(source.toString()).settings!!.customPrompt)
        settings.put("customPrompt", text + "a")
        rejects("自訂提示詞超過 20,000", source.toString())
    }

    @Test fun vocabularyLimitAndInvalidShapes() {
        val term = """{"t":"詞","s":"ai","w":1,"c":1,"wr":null,"r":[]}"""
        fun json(array: String) = """{"v":2,"keys":{"groq":"a"},"vocab":$array}"""
        val words = List(20_000) { term }.joinToString(",")
        assertEquals(20_000, SyncBundle.parse(json("[$words]")).vocab!!.size)
        rejects("詞庫超過 20,000", json("[$words,$term]"))
        rejects("vocab 必須是陣列", json("null"))
        rejects("詞條格式", json("[3]"))
        rejects("wr 格式", json("[${term.replace("null", "1.5")}]"))
        rejects("聽錯寫法格式", json("[${term.replace("[]", "[1]")}]"))
    }
}
