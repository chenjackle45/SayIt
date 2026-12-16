package tw.jackle.sayit.core.sync

import java.io.ByteArrayOutputStream
import java.nio.charset.CharacterCodingException
import java.security.GeneralSecurityException
import java.util.zip.InflaterInputStream
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

object SyncCrypto {
    private const val MAX_PLAIN_BYTES = 8 * 1024 * 1024

    internal class InvalidCiphertext(message: String) : IllegalArgumentException(message)

    fun open(header: SyncHeader, ciphertext: ByteArray): String {
        if (ciphertext.size != header.len || ciphertext.size < 16) {
            throw InvalidCiphertext("GCM 驗證失敗，密文長度不符")
        }
        val compressed = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(header.k, "AES"), GCMParameterSpec(128, header.nonce))
            cipher.updateAAD("SAYIT2".toByteArray())
            cipher.doFinal(ciphertext)
        } catch (_: GeneralSecurityException) {
            throw InvalidCiphertext("GCM 驗證失敗，請重新收集切片")
        }

        // 頭碼自帶 k，任何人都能做出 GCM 合法但內容壞掉的包；解壓與解碼錯誤一律轉成同一種例外。
        try {
            val output = ByteArrayOutputStream()
            InflaterInputStream(compressed.inputStream()).use { input ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(output.size() + count <= MAX_PLAIN_BYTES) { "解壓超過 8 MiB" }
                    output.write(buffer, 0, count)
                }
            }
            return output.toByteArray().decodeToString(throwOnInvalidSequence = true)
        } catch (_: java.io.IOException) {
            throw IllegalArgumentException("同步包內容損毀")
        } catch (_: CharacterCodingException) {
            throw IllegalArgumentException("同步包內容損毀")
        }
    }
}
