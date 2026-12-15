package tw.jackle.sayit.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.android.gms.common.ConnectionResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tw.jackle.sayit.core.sync.DesktopKeyQr
import tw.jackle.sayit.core.sync.SliceAssembler
import tw.jackle.sayit.core.sync.SyncBundle
import tw.jackle.sayit.core.sync.SyncCrypto
import tw.jackle.sayit.core.sync.SyncHeader
import tw.jackle.sayit.core.sync.SyncRunState
import tw.jackle.sayit.core.sync.readSyncLan
import java.net.Socket

internal enum class ScanPage {
    NoPlayServices, Tutorial, Permission, Denied, PermanentlyDenied, Scanning, Verifying, Failed, Writing, Result
}

internal class SyncScan(
    seen: Boolean,
    granted: Boolean,
    playServicesStatus: Int,
    val testFrames: List<String>?,
    private val socketFactory: () -> Socket = ::Socket,
) {
    private val assembler = SliceAssembler()
    private var lanJob: Job? = null
    private var qrJob: Job? = null
    var canRetryLan by mutableStateOf(false)
        private set
    val startPage = if (granted) ScanPage.Scanning else ScanPage.Permission
    var page by mutableStateOf(if (seen) startPage else ScanPage.Tutorial)
    var hint by mutableStateOf("")
    var received by mutableStateOf(0)
    var total by mutableStateOf(0)
    val progressText: String? get() = if (received > 0) "已收到 $received／$total" else null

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

    /** 收碼與決定勝方都在主執行緒。驗證期間繼續接收新頭碼。 */
    fun receive(text: String, scope: CoroutineScope, onBundle: suspend (SyncBundle) -> Unit) {
        if (page != ScanPage.Scanning) return
        if (!text.startsWith(SyncHeader.PREFIX) && !text.startsWith("SAYIT2D:")) {
            when (val parsed = DesktopKeyQr.parse(text)) {
                is DesktopKeyQr.Parsed.Invalid -> hint = parsed.reason
                is DesktopKeyQr.Parsed.Keys -> {
                    cancelTransfers()
                    page = ScanPage.Verifying
                    scope.launch { onBundle(SyncBundle(parsed.keys, null, null, isLegacy = true)) }
                }
            }
            return
        }
        if (qrJob?.isActive == true && text.startsWith("SAYIT2D:")) return
        val previous = assembler.header
        val ciphertext = try {
            assembler.accept(text)
        } catch (e: IllegalArgumentException) {
            hint = e.message.orEmpty()
            return
        }
        val header = assembler.header
        if (header !== previous) {
            cancelTransfers()
            if (header?.lan != null) startLan(header, scope, onBundle)
        }
        total = assembler.total
        received = assembler.received
        hint = when {
            header?.n == 0 -> "正在連線到電腦…"
            header == null && received > 0 && received == total -> "請保持對準，等待頭碼"
            received == 0 && previous === header -> hint
            header?.lan != null && received == 0 -> "正在從電腦取得資料"
            else -> ""
        }
        if (ciphertext != null) {
            qrJob = scope.launch { verify(checkNotNull(header), ciphertext, onBundle) }
        }
    }

    private fun cancelTransfers() {
        canRetryLan = false
        lanJob?.cancel()
        qrJob?.cancel()
    }

    fun retryLan(scope: CoroutineScope, onBundle: suspend (SyncBundle) -> Unit) {
        if (!canRetryLan) return
        canRetryLan = false
        startLan(checkNotNull(assembler.header), scope, onBundle)
    }

    private fun startLan(header: SyncHeader, scope: CoroutineScope, onBundle: suspend (SyncBundle) -> Unit) {
        lanJob = scope.launch { verify(header, null, onBundle) }
    }

    private suspend fun verify(
        header: SyncHeader,
        slices: ByteArray?,
        onBundle: suspend (SyncBundle) -> Unit,
    ) {
        // 在背景把格式錯誤也轉成結果，換輪取消後 withContext 不會把舊結果交回主執行緒。
        val result = withContext(Dispatchers.Default) {
            val bytes = slices ?: readSyncLan(header, socketFactory) ?: return@withContext null
            try {
                Result.success(SyncBundle.parse(SyncCrypto.open(header, bytes)))
            } catch (e: IllegalArgumentException) {
                Result.failure(e)
            }
        }
        val bundle = result?.getOrNull()
        val error = result?.exceptionOrNull()
        when {
            bundle != null -> {
                page = ScanPage.Verifying
                if (slices == null) qrJob?.cancel() else lanJob?.cancel()
                onBundle(bundle)
            }
            error != null && error !is SyncCrypto.InvalidCiphertext -> {
                cancelTransfers()
                page = ScanPage.Failed
                hint = error.message.orEmpty()
            }
            slices == null -> {
                canRetryLan = header.n == 0
                if (!canRetryLan && received == 0) {
                    hint = "連不上電腦\n手機繼續對準螢幕，電腦會自動改成多張碼；也可以在電腦點「改用多張碼」。"
                }
            }
            else -> {
                assembler.clearSlices()
                received = 0
                hint = error?.message.orEmpty()
            }
        }
    }
}
