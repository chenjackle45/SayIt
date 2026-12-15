package tw.jackle.sayit.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.android.gms.common.ConnectionResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tw.jackle.sayit.core.sync.DesktopKeyQr
import tw.jackle.sayit.core.sync.SliceAssembler
import tw.jackle.sayit.core.sync.SyncBundle
import tw.jackle.sayit.core.sync.SyncCrypto
import tw.jackle.sayit.core.sync.SyncHeader
import tw.jackle.sayit.core.sync.SyncRunState

internal enum class ScanPage {
    NoPlayServices, Tutorial, Permission, Denied, PermanentlyDenied, Scanning, Verifying, Failed, Writing, Result
}

internal class SyncScan(
    seen: Boolean,
    granted: Boolean,
    playServicesStatus: Int,
    val testFrames: List<String>?,
) {
    private val assembler = SliceAssembler()
    val startPage = if (granted) ScanPage.Scanning else ScanPage.Permission
    var page by mutableStateOf(if (seen) startPage else ScanPage.Tutorial)
    var hint by mutableStateOf("")
    var received by mutableStateOf(0)
    var total by mutableStateOf(0)

    init {
        if (testFrames == null && playServicesStatus != ConnectionResult.SUCCESS) {
            page = ScanPage.NoPlayServices
            hint = "這台手機沒有 Google Play 服務，無法掃碼，請手動貼上金鑰"
        }
    }

    fun pageFor(state: SyncRunState): ScanPage = when (state) {
        SyncRunState.Idle -> page
        SyncRunState.Running -> ScanPage.Writing
        is SyncRunState.Done -> ScanPage.Result
    }

    fun permissionResult(allowed: Boolean, shouldShowRationale: Boolean) {
        page = when {
            allowed -> ScanPage.Scanning
            shouldShowRationale -> ScanPage.Denied
            else -> ScanPage.PermanentlyDenied
        }
    }

    /** 主執行緒依序收碼。離開掃描狀態後，同一幀或延遲送達的碼都不能再次觸發匯入。 */
    suspend fun accept(text: String): SyncBundle? {
        if (page != ScanPage.Scanning) return null
        if (!text.startsWith(SyncHeader.PREFIX) && !text.startsWith("SAYIT2D:")) {
            when (val parsed = DesktopKeyQr.parse(text)) {
                is DesktopKeyQr.Parsed.Invalid -> hint = parsed.reason
                is DesktopKeyQr.Parsed.Keys -> {
                    page = ScanPage.Verifying
                    return SyncBundle(parsed.keys, null, null, isLegacy = true)
                }
            }
            return null
        }
        try {
            val previous = assembler.header
            val ciphertext = assembler.accept(text)
            total = assembler.total
            received = assembler.received
            if (ciphertext == null) {
                hint = when {
                    assembler.header?.n == 0 -> "這個碼需要 Wi-Fi 同步，目前無法使用"
                    received > 0 && received == total -> "請保持對準，等待頭碼"
                    received == 0 && previous === assembler.header -> hint
                    else -> ""
                }
                return null
            }
            page = ScanPage.Verifying
            val header = checkNotNull(assembler.header)
            return withContext(Dispatchers.Default) {
                SyncBundle.parse(SyncCrypto.open(header, ciphertext))
            }
        } catch (e: IllegalArgumentException) {
            hint = e.message.orEmpty()
            if (e is SyncCrypto.InvalidCiphertext) {
                assembler.clearSlices()
                received = 0
                page = ScanPage.Scanning
            } else if (page == ScanPage.Verifying) {
                page = ScanPage.Failed
            }
            return null
        }
    }
}
