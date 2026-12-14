package tw.jackle.sayit.core.sync

import org.json.JSONArray
import org.json.JSONObject
import tw.jackle.sayit.core.text.EnhancementProvider

data class SyncBundle(
    val keys: Map<EnhancementProvider, String>,
    val settings: Settings?,
    val vocab: List<Term>?,
) {
    data class Settings(
        val uiLocale: String?,
        val whisperModel: String?,
        val transcriptionLocale: String?,
        val llmProvider: String?,
        val llmModel: String?,
        val promptMode: String?,
        val customPrompt: String?,
        val shortText: ShortText?,
        val theme: String?,
    )

    data class ShortText(val enabled: Boolean, val chars: Int)

    data class Term(
        val t: String,
        val w: Int,
        val s: String,
        val c: Int,
        val wr: Int?,
        val r: List<String>,
    )

    override fun toString() = "SyncBundle"

    companion object {
        private val keyPattern = Regex("""[\x21-\x7E]{1,512}""")

        fun parse(json: String): SyncBundle {
            val root = parseSyncJson(json)
            require(root.opt("v") == 2) { "不支援此同步版本，請更新 App" }
            val raw = root.optJSONObject("keys")
            val keys = buildMap {
                for (provider in EnhancementProvider.entries) {
                    val value = (raw?.opt(provider.id) as? String)?.trim() ?: continue
                    if (keyPattern.matches(value)) put(provider, value)
                }
            }
            require(EnhancementProvider.GROQ in keys) { "缺少有效的 Groq 金鑰" }
            val settings = root.optJSONObject("settings")?.let { parseSettings(it) }
            val vocab = root.opt("vocab")?.let { array ->
                require(array is JSONArray) { "vocab 必須是陣列" }
                require(array.length() <= 20_000) { "詞庫超過 20,000 筆" }
                List(array.length()) { parseTerm(array.optJSONObject(it)) }
            }
            return SyncBundle(keys, settings, vocab)
        }

        private fun parseSettings(obj: JSONObject): Settings {
            val provider = obj.opt("llmProvider") as? String
            val model = obj.opt("llmModel") as? String
            val prompt = obj.opt("customPrompt") as? String
            require(prompt == null || prompt.codePointCount(0, prompt.length) <= 20_000) {
                "自訂提示詞超過 20,000 字元"
            }
            val shortText = obj.optJSONObject("shortText")?.let {
                ShortText(it.field("enabled"), it.field("chars"))
            }
            return Settings(
                obj.opt("uiLocale") as? String,
                obj.opt("whisperModel") as? String,
                obj.opt("transcriptionLocale") as? String,
                provider.takeIf { model != null },
                model.takeIf { provider != null },
                obj.opt("promptMode") as? String,
                prompt,
                shortText,
                obj.opt("theme") as? String,
            )
        }

        private fun parseTerm(obj: JSONObject?): Term {
            requireNotNull(obj) { "詞條格式錯誤" }
            val rank = if (obj.isNull("wr")) null else obj.field<Int>("wr")
            val replacements = obj.field<JSONArray>("r")
            return Term(
                obj.field("t"), obj.field("w"), obj.field("s"), obj.field("c"), rank,
                List(replacements.length()) {
                    requireNotNull(replacements.opt(it) as? String) { "聽錯寫法格式錯誤" }
                },
            )
        }

        private inline fun <reified T> JSONObject.field(name: String): T =
            requireNotNull(opt(name) as? T) { "$name 格式錯誤" }
    }
}
