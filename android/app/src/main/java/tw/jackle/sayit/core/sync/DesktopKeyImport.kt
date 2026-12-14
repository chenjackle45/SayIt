package tw.jackle.sayit.core.sync

import tw.jackle.sayit.core.api.KeyValidationResult
import tw.jackle.sayit.core.text.EnhancementProvider

/** 從電腦帶入的結果：Groq 的驗證結果，以及其他服務實際存成功的清單。 */
data class DesktopKeyImportOutcome(
    val groq: KeyValidationResult,
    val savedOthers: List<EnhancementProvider>,
    val failedOthers: List<EnhancementProvider>,
)

/**
 * Groq 走既有「驗證並儲存」；只有驗證通過或 429（已儲存、未驗證）時，才把其他服務的金鑰一起存。
 * Groq 失敗時什麼都不存，使用者可以重掃或手動貼上。
 */
suspend fun importDesktopKeys(
    keys: Map<EnhancementProvider, String>,
    validateAndSaveGroq: suspend (String) -> KeyValidationResult,
    saveKey: (EnhancementProvider, String) -> Unit,
): DesktopKeyImportOutcome {
    // keys 來自 DesktopKeyQr.parse，解析時已保證有 Groq
    val groq = validateAndSaveGroq(keys.getValue(EnhancementProvider.GROQ))
    if (groq is KeyValidationResult.Failed) return DesktopKeyImportOutcome(groq, emptyList(), emptyList())
    val saved = mutableListOf<EnhancementProvider>()
    val failed = mutableListOf<EnhancementProvider>()
    for ((provider, key) in keys) {
        if (provider == EnhancementProvider.GROQ) continue
        try {
            saveKey(provider, key)
            saved += provider
        } catch (e: Exception) {
            failed += provider
        }
    }
    return DesktopKeyImportOutcome(groq, saved, failed)
}
