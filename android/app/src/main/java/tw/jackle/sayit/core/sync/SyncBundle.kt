package tw.jackle.sayit.core.sync

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import tw.jackle.sayit.core.api.INVALID_KEY_MESSAGE
import tw.jackle.sayit.core.text.EnhancementProvider

data class SyncBundle(
    val keys: Map<EnhancementProvider, String>,
    val settings: Settings?,
    val vocab: List<Term>?,
    val isLegacy: Boolean = false,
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

    data class ShortText(val enabled: Boolean, val chars: Long)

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
                    val field = raw?.opt(provider.id) ?: continue
                    val value = (field as? String)?.trim()
                    if (value == "") continue
                    require(value != null && keyPattern.matches(value)) { "${provider.displayName} $INVALID_KEY_MESSAGE" }
                    put(provider, value)
                }
            }
            require(EnhancementProvider.GROQ in keys) { "缺少有效的 Groq 金鑰" }
            val settings = root.optJSONObject("settings")?.let { parseSettings(it) }
            val vocab = root.opt("vocab")?.let { array ->
                require(array is JSONArray) { "vocab 必須是陣列" }
                parseTerms(array)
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
                val chars = it.opt("chars")
                require(chars is Int || chars is Long) { "chars 格式錯誤" }
                val count = (chars as Number).toLong()
                require(count > 0) { "chars 必須是正整數" }
                ShortText(requireNotNull(it.opt("enabled") as? Boolean) { "enabled 格式錯誤" }, count)
            }
            // 只有缺欄才是 null。其他型別也交給設定白名單，讓同步結果列出不相容欄位。
            return Settings(
                obj.opt("uiLocale")?.toString(),
                obj.opt("whisperModel")?.toString(),
                obj.opt("transcriptionLocale")?.toString(),
                provider.takeIf { model != null },
                model.takeIf { provider != null },
                obj.opt("promptMode")?.toString(),
                prompt,
                shortText,
                obj.opt("theme")?.toString(),
            )
        }

        internal fun parseTerms(array: JSONArray): List<Term> {
            require(array.length() <= 20_000) { "詞庫超過 20,000 筆" }
            return try {
                List(array.length()) { parseTerm(array.getJSONObject(it)) }
            } catch (_: JSONException) {
                throw IllegalArgumentException("詞條格式錯誤")
            }
        }

        private fun parseTerm(obj: JSONObject): Term {
            val rank = if (obj.get("wr") === JSONObject.NULL) null else obj.field<Int>("wr")
            val replacements = obj.field<JSONArray>("r")
            return Term(
                obj.field("t"), obj.field("w"), obj.field("s"), obj.field("c"), rank,
                List(replacements.length()) {
                    requireNotNull(replacements.get(it) as? String) { "聽錯寫法格式錯誤" }
                },
            )
        }

        private inline fun <reified T> JSONObject.field(name: String): T =
            requireNotNull(get(name) as? T) { "$name 格式錯誤" }
    }
}
