package tw.jackle.sayit.core.sync

import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import kotlin.io.encoding.Base64

internal const val SLICE_BYTES = 700
internal const val MAX_SLICES = 60
internal val sessionId = Regex("[0-9a-fA-F]{8}")
internal val base64Url = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

// JSON 例外可能帶有整段輸入，只回傳固定訊息。
internal fun parseSyncJson(text: String): JSONObject {
    val reader = JSONTokener(text)
    return try {
        val json = JSONObject(reader)
        require(reader.nextClean() == '\u0000') { "JSON 結尾格式錯誤" }
        json
    } catch (_: JSONException) {
        throw IllegalArgumentException("JSON 格式錯誤")
    }
}

class SyncHeader private constructor(
    val sid: String,
    val n: Int,
    val len: Int,
    val k: ByteArray,
    val nonce: ByteArray,
    val lan: Lan?,
    val requiresPin: Boolean,
) {
    data class Lan(val host: String, val port: Int)

    companion object {
        const val PREFIX = "SAYIT2H:"
        const val PIN_PREFIX = "SAYIT3H:"

        fun isHeader(text: String) = text.startsWith(PREFIX) || text.startsWith(PIN_PREFIX)

        fun parse(text: String): SyncHeader {
            val requiresPin = text.startsWith(PIN_PREFIX)
            require(isHeader(text)) { "頭碼前綴錯誤" }
            val json = parseSyncJson(decode(text.drop(PREFIX.length), "頭碼").decodeToString())
            val sid = json.opt("sid") as? String
            require(sid != null && sessionId.matches(sid)) { "sid 必須是 8 位十六進位" }
            val n = json.opt("n")
            require(n is Int && n in 0..MAX_SLICES) { "n 必須是 0 到 60 的整數" }
            val len = json.opt("len")
            require(len is Int && len in 1..1024 * 1024) { "len 必須是 1 到 1048576 的整數" }
            require(n == 0 || n == (len + SLICE_BYTES - 1) / SLICE_BYTES) { "n 與 len 不符" }
            val lan = json.opt("lan")?.let {
                require(it is JSONObject) { "lan 格式錯誤" }
                val host = it.opt("host") as? String
                require(host != null && isPrivateIp(host)) { "lan.host 必須是私有 IPv4" }
                val port = it.opt("port")
                require(port is Int && port in 1024..65535) { "lan.port 必須是 1024 到 65535 的整數" }
                Lan(host, port)
            }
            require(n > 0 || lan != null) { "n 為 0 時必須有 lan" }
            require(!requiresPin || lan != null) { "單張碼缺少 Wi-Fi 位址" }
            val k = decode(json.opt("k") as? String, "k")
            val nonce = decode(json.opt("nonce") as? String, "nonce")
            require(k.size == 32) { "k 必須是 32 bytes" }
            require(nonce.size == 12) { "nonce 必須是 12 bytes" }
            return SyncHeader(sid, n, len, k, nonce, lan, requiresPin)
        }

        private fun decode(value: String?, field: String): ByteArray = try {
            base64Url.decode(requireNotNull(value))
        } catch (_: IllegalArgumentException) {
            throw IllegalArgumentException("$field 必須是無填充的 Base64URL")
        }

        private fun isPrivateIp(host: String): Boolean {
            val parts = host.split('.')
            if (parts.size != 4) return false
            val ip = parts.map {
                val octet = it.toIntOrNull() ?: return false
                if (octet !in 0..255 || octet.toString() != it) return false
                octet
            }
            return ip[0] == 10 || (ip[0] == 172 && ip[1] in 16..31) || (ip[0] == 192 && ip[1] == 168)
        }
    }
}
