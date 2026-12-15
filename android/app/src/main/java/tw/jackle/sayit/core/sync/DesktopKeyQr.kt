package tw.jackle.sayit.core.sync

import org.json.JSONObject
import tw.jackle.sayit.core.api.INVALID_KEY_MESSAGE
import tw.jackle.sayit.core.text.EnhancementProvider
import java.util.Base64

/**
 * 電腦版「帶到 Android 手機」顯示的 QR 內容：`SAYITKEYS1:` ＋ Base64URL(JSON)。
 * JSON 以服務 id 為鍵、金鑰為值，例如 `{"groq":"gsk_…","openai":"sk-…"}`；只放有值的服務。
 * 電腦端只在有 Groq 金鑰時才出 QR，所以這裡要求一定要有 Groq。
 */
object DesktopKeyQr {
    const val PREFIX = "SAYITKEYS1:"
    private val KEY_PATTERN = Regex("""[\x21-\x7E]{1,512}""")

    sealed class Parsed {
        data class Keys(val keys: Map<EnhancementProvider, String>) : Parsed()
        data class Invalid(val reason: String) : Parsed()
    }

    fun parse(raw: String): Parsed {
        val text = raw.trim()
        if (!text.startsWith(PREFIX)) return Parsed.Invalid("這不是 SayIt 電腦版的金鑰 QR 碼")
        val json = try {
            JSONObject(String(Base64.getUrlDecoder().decode(text.removePrefix(PREFIX)), Charsets.UTF_8))
        } catch (e: Exception) {
            return Parsed.Invalid("QR 碼內容讀不懂，請在電腦上重新產生")
        }
        val known = EnhancementProvider.entries.associateBy { it.id }
        val keys = linkedMapOf<EnhancementProvider, String>()
        for (field in json.keys()) {
            val provider = known[field] ?: return Parsed.Invalid("QR 碼裡有不認得的欄位，請把電腦和手機的 SayIt 都更新到最新版")
            val value = (json.get(field) as? String)?.trim()
                ?: return Parsed.Invalid("${provider.displayName} 金鑰格式不對，請在電腦上重新產生")
            if (value.isEmpty()) continue
            // 金鑰會放進 HTTP 標頭：只收可見的 ASCII 字元，避免 OkHttp 建標頭時丟例外
            if (!KEY_PATTERN.matches(value)) return Parsed.Invalid("${provider.displayName} $INVALID_KEY_MESSAGE")
            keys[provider] = value
        }
        if (EnhancementProvider.GROQ !in keys) return Parsed.Invalid("QR 碼裡沒有 Groq 金鑰")
        return Parsed.Keys(keys)
    }
}
