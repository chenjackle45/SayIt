package tw.jackle.sayit.ui

import android.Manifest
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import tw.jackle.sayit.SayItApplication
import tw.jackle.sayit.core.sync.DesktopKeyQr
import tw.jackle.sayit.core.sync.SliceAssembler
import tw.jackle.sayit.core.sync.SyncBundle
import tw.jackle.sayit.core.sync.SyncCrypto
import tw.jackle.sayit.core.sync.SyncHeader
import tw.jackle.sayit.core.sync.SyncRunState
import tw.jackle.sayit.core.sync.SyncWriter
import tw.jackle.sayit.core.sync.readSyncLan
import tw.jackle.sayit.core.sync.LanReply
import java.io.IOException
import java.net.Socket

internal enum class ScanPage {
    NoPlayServices, UpdatePlayServices, Tutorial, Permission, Denied, PermanentlyDenied, Scanning, Verifying, Failed, Writing, Result
}

// 僅保留在 Activity 的 ViewModel。頭碼含解密金鑰，不寫入 savedInstanceState。
internal class SyncSession(
    private val writer: SyncWriter,
    private val newScan: () -> SyncScan,
) : ViewModel() {
    var scan by mutableStateOf<SyncScan?>(null)
        private set

    fun start() = close {
        writer.clearResult()
        scan = newScan()
    }

    fun receive(source: SyncScan, text: String) {
        if (source === scan) source.receive(text, viewModelScope, writer::importBundle)
    }

    fun close(onClosed: () -> Unit = {}) {
        // 驗證開始後 Application 會繼續寫入。返回或重掃都不能讓使用者同時手動覆寫金鑰。
        if (scan?.page == ScanPage.Verifying && writer.runState.value !is SyncRunState.Done) return
        scan?.cancelTransfers()
        scan = null
        onClosed()
    }
}

internal fun SayItApplication.newSyncScan() = newSyncScan(
    controller.hasSeenSyncTutorial,
    checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED,
    GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(this),
    controller.testScanFrames,
    getSystemService(ConnectivityManager::class.java).syncNetworks(),
    ::Socket,
)

@Suppress("DEPRECATION")
internal fun ConnectivityManager.syncNetworks() = SyncNetworks<Network>(
    { allNetworks },
    { getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true },
    { network, socket -> network.bindSocket(socket) },
)

internal class SyncNetworks<N>(
    private val all: () -> Array<N>,
    private val isWifi: (N) -> Boolean,
    val bind: (N, Socket) -> Unit,
) {
    fun wifiNetwork(): N? = all().firstOrNull(isWifi)
}

internal fun <N> newSyncScan(
    seen: Boolean,
    granted: Boolean,
    playServicesStatus: Int,
    testFrames: List<String>?,
    networks: SyncNetworks<N>,
    socketFactory: () -> Socket,
) = SyncScan(seen, granted, playServicesStatus, testFrames, socketFactory) {
    // 每次連線重新找 Wi-Fi。自行建立 socket，綁定失敗時才能關閉它。
    networks.wifiNetwork()?.let { network ->
        val socket = socketFactory()
        try {
            networks.bind(network, socket)
            socket
        } catch (e: IOException) {
            socket.close()
            throw e
        }
    }
}

internal class SyncScan(
    seen: Boolean,
    granted: Boolean,
    playServicesStatus: Int,
    testFrames: List<String>?,
    private val socketFactory: () -> Socket = ::Socket,
    private val elapsedMillis: () -> Long = android.os.SystemClock::elapsedRealtime,
    private val wifiSocket: () -> Socket? = { null },
) {
    private val assembler = SliceAssembler()
    private var startedAt: Long? = null
    var receipt = ""
        private set
    private var lanJob: Job? = null
    private var pinTimer: Job? = null
    private var pinDeadline = 0L
    var enteringPin by mutableStateOf(false)
        private set
    var legacyLan by mutableStateOf(false)
        private set
    /** 換輪時輸入框要重建，不能留著上一輪打的數字 */
    val round get() = assembler.header?.sid
    val requiresPin get() = assembler.header?.requiresPin == true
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
            page = ScanPage.UpdatePlayServices
            hint = when (playServicesStatus) {
                ConnectionResult.SERVICE_VERSION_UPDATE_REQUIRED -> "請到 Play 商店更新 Google Play 服務，再按「重新檢查」"
                ConnectionResult.SERVICE_UPDATING -> "Google Play 服務正在更新，請稍後再試"
                ConnectionResult.SERVICE_DISABLED -> "請到系統設定啟用 Google Play 服務，再按「重新檢查」"
                else -> {
                    page = ScanPage.NoPlayServices
                    "這台手機沒有 Google Play 服務，無法掃碼，請手動貼上金鑰"
                }
            }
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
        startedAt = startedAt ?: System.nanoTime()
        if (!SyncHeader.isHeader(text) && !text.startsWith("SAYIT2D:")) {
            when (val parsed = DesktopKeyQr.parse(text)) {
                is DesktopKeyQr.Parsed.Invalid -> hint = parsed.reason
                is DesktopKeyQr.Parsed.Keys -> {
                    cancelTransfers()
                    receivedVia(wifi = false)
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
            legacyLan = header?.lan != null && !header.requiresPin
            if (header?.lan != null) startLan(header, scope, onBundle)
        }
        total = assembler.total
        received = assembler.received
        hint = when {
            requiresPin && previous === header -> hint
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

    private fun receivedVia(wifi: Boolean) {
        receipt = if (wifi) "已透過 Wi-Fi 取得" else "已透過掃碼取得"
        val elapsedMs = (System.nanoTime() - checkNotNull(startedAt)) / 1_000_000
        Log.i("SayItSync", "$receipt elapsedMs=$elapsedMs")
        page = ScanPage.Verifying
    }

    fun cancelTransfers() {
        enteringPin = false
        pinTimer?.cancel()
        canRetryLan = false
        lanJob?.cancel()
        qrJob?.cancel()
    }

    fun retryLan(scope: CoroutineScope, onBundle: suspend (SyncBundle) -> Unit) {
        if (!canRetryLan) return
        canRetryLan = false
        startLan(checkNotNull(assembler.header), scope, onBundle)
    }

    fun resumePin(scope: CoroutineScope) {
        val remaining = pinDeadline - elapsedMillis()
        if (remaining <= 0) return closed()
        pinTimer?.cancel()
        pinTimer = scope.launch {
            delay(remaining)
            closed()
        }
    }

    fun submitPin(pin: String, scope: CoroutineScope, onBundle: suspend (SyncBundle) -> Unit) {
        if (!enteringPin || pin.length != 4 || pin.any { it !in '0'..'9' }) return
        if (elapsedMillis() >= pinDeadline) return closed()
        enteringPin = false
        hint = "正在驗證確認碼…"
        startLan(checkNotNull(assembler.header), scope, onBundle, pin)
    }

    private fun closed() {
        cancelTransfers()
        hint = "請在電腦按「顯示同步碼」重掃；碼還在畫面上就先關閉"
    }

    private fun startLan(
        header: SyncHeader, scope: CoroutineScope, onBundle: suspend (SyncBundle) -> Unit, pin: String? = null,
    ) {
        lanJob = scope.launch {
            if (!header.requiresPin) return@launch verify(header, null, onBundle)
            val reply = readSyncLan(header, wifiSocket, pin, socketFactory)
            // 換輪取消後，舊連線的失敗仍會以 null 回來，不能拿去關掉新的一輪
            ensureActive()
            when (reply) {
                is LanReply.Prompt -> {
                    pinDeadline = elapsedMillis() + reply.milliseconds
                    enteringPin = true
                    hint = "請輸入電腦上的 4 位數確認碼"
                    resumePin(scope)
                }
                is LanReply.Wrong -> {
                    enteringPin = true
                    hint = "確認碼錯誤，還剩 ${reply.remaining} 次。"
                }
                is LanReply.Body -> {
                    pinTimer?.cancel()
                    verify(header, reply.bytes, onBundle, wifi = true)
                }
                LanReply.Closed -> closed()
                null -> when {
                    pin != null -> closed()
                    header.n == 0 -> hint = "連不上電腦。換到同一個 Wi-Fi 後，在電腦關閉同步碼，再按「顯示同步碼」重新掃。"
                    else -> hint = "連不上電腦。請讓手機和電腦連同一個 Wi-Fi，在電腦關閉同步碼，再按「顯示同步碼」重掃。沒有同一個 Wi-Fi，就按「改用多張碼」。"
                }
            }
        }
    }

    private fun lanFailed(header: SyncHeader) {
        canRetryLan = header.n == 0
        if (!canRetryLan && received == 0) hint = "連不上電腦，請在電腦按「改用多張碼」。"
    }

    private suspend fun verify(
        header: SyncHeader,
        slices: ByteArray?,
        onBundle: suspend (SyncBundle) -> Unit,
        wifi: Boolean = slices == null,
    ) {
        // 在背景把格式錯誤也轉成結果，換輪取消後 withContext 不會把舊結果交回主執行緒。
        val result = withContext(Dispatchers.Default) {
            val bytes = slices ?: (readSyncLan(header, wifiSocket, socketFactory = socketFactory) as? LanReply.Body)?.bytes
                ?: return@withContext null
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
                receivedVia(wifi)
                if (wifi) qrJob?.cancel() else lanJob?.cancel()
                onBundle(bundle)
            }
            header.requiresPin -> closed()
            error != null && error !is SyncCrypto.InvalidCiphertext -> {
                cancelTransfers()
                page = ScanPage.Failed
                hint = error.message.orEmpty()
            }
            wifi -> lanFailed(header)
            else -> {
                assembler.clearSlices()
                received = 0
                hint = error?.message.orEmpty()
            }
        }
    }
}
