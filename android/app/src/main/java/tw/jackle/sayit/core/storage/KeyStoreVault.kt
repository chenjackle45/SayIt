package tw.jackle.sayit.core.storage

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import tw.jackle.sayit.core.api.INVALID_KEY_MESSAGE
import tw.jackle.sayit.core.api.isVisibleApiKey
import tw.jackle.sayit.core.text.EnhancementProvider
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

sealed class KeyReadResult {
    data class Present(val value: String) : KeyReadResult()
    data object NotFound : KeyReadResult()
    data class Failure(val message: String) : KeyReadResult()
}

/**
 * 使用 AndroidKeyStore AES-256-GCM 加密各家 API 金鑰並存放於私有 SharedPreferences。
 * 區分「有值 / 確定沒有 / 讀取失敗」三態，不把解密異常當成未設定。
 */
class KeyStoreVault(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** 每次儲存或刪除金鑰就加一；鍵盤用它判斷「有沒有金鑰」的快取是否過期。 */
    @Volatile
    var revision: Int = 0
        private set

    fun readKey(provider: EnhancementProvider): KeyReadResult {
        val encoded = prefs.getString(prefKey(provider), null) ?: return KeyReadResult.NotFound
        return try {
            val blob = Base64.decode(encoded, Base64.NO_WRAP)
            if (blob.size <= IV_LENGTH) {
                return KeyReadResult.Failure("金鑰資料格式損毀")
            }
            val iv = blob.copyOfRange(0, IV_LENGTH)
            val cipherText = blob.copyOfRange(IV_LENGTH, blob.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            val plain = String(cipher.doFinal(cipherText), Charsets.UTF_8).trim()
            if (plain.isEmpty()) KeyReadResult.NotFound else KeyReadResult.Present(plain)
        } catch (e: Exception) {
            KeyReadResult.Failure("無法解密金鑰：${e.message}")
        }
    }

    fun saveKey(provider: EnhancementProvider, rawKey: String) {
        val trimmed = rawKey.trim()
        require(trimmed.isVisibleApiKey()) { INVALID_KEY_MESSAGE }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val iv = cipher.iv
        val encrypted = cipher.doFinal(trimmed.toByteArray(Charsets.UTF_8))
        val blob = ByteArray(iv.size + encrypted.size)
        System.arraycopy(iv, 0, blob, 0, iv.size)
        System.arraycopy(encrypted, 0, blob, iv.size, encrypted.size)
        val encoded = Base64.encodeToString(blob, Base64.NO_WRAP)
        check(prefs.edit().putString(prefKey(provider), encoded).commit()) {
            "無法寫入加密金鑰"
        }
        invalidateCache()
    }

    fun deleteKey(provider: EnhancementProvider) {
        prefs.edit().remove(prefKey(provider)).commit()
        invalidateCache()
    }

    @Synchronized
    fun invalidateCache() { revision++ }

    fun statusLabel(provider: EnhancementProvider): String {
        return when (readKey(provider)) {
            is KeyReadResult.Present -> "已設定"
            is KeyReadResult.NotFound -> "未設定"
            is KeyReadResult.Failure -> "讀取失敗"
        }
    }

    private fun prefKey(provider: EnhancementProvider): String = "enc_apikey_${provider.id}"

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "tw.jackle.sayit.vault.aes256.v1"
        private const val PREFS_NAME = "sayit_secure_vault"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_LENGTH = 12
        private const val GCM_TAG_BITS = 128
    }
}
