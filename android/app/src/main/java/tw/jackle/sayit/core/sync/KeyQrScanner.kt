package tw.jackle.sayit.core.sync

import android.content.Context
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning

sealed class ScanOutcome {
    data class Scanned(val raw: String) : ScanOutcome()
    data object Canceled : ScanOutcome()
    data class Unavailable(val reason: String) : ScanOutcome()
}

/** 掃 QR 的入口；測試時由 [tw.jackle.sayit.SayItApplication.keyQrScannerFactory] 換成假的。 */
interface KeyQrScanner {
    /** 手機有 Google Play services 才顯示掃碼按鈕。 */
    fun isSupported(): Boolean

    /** 先請 Google 下載掃碼模組：從 Play 商店以外安裝時，安裝當下不會預先下載。 */
    fun prepare()

    fun scan(onResult: (ScanOutcome) -> Unit)
}

class GmsKeyQrScanner(private val context: Context) : KeyQrScanner {
    private val scanner by lazy {
        GmsBarcodeScanning.getClient(
            context,
            GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build(),
        )
    }

    override fun isSupported(): Boolean =
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS

    override fun prepare() {
        if (!isSupported()) return
        ModuleInstall.getClient(context)
            .installModules(ModuleInstallRequest.newBuilder().addApi(scanner).build())
    }

    override fun scan(onResult: (ScanOutcome) -> Unit) {
        scanner.startScan()
            .addOnSuccessListener { barcode ->
                val raw = barcode.rawValue
                onResult(if (raw.isNullOrEmpty()) ScanOutcome.Unavailable("沒有讀到內容，請再掃一次") else ScanOutcome.Scanned(raw))
            }
            .addOnCanceledListener { onResult(ScanOutcome.Canceled) }
            .addOnFailureListener {
                onResult(ScanOutcome.Unavailable("掃碼元件還沒準備好（第一次使用要先下載），請稍後再試，或先手動貼上"))
            }
    }
}
