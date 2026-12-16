package tw.jackle.sayit.ui

import android.content.Intent
import com.google.android.gms.common.ConnectionResult
import com.google.mlkit.common.MlKitException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import tw.jackle.sayit.MainActivity
import tw.jackle.sayit.core.sync.SyncBundle
import tw.jackle.sayit.requestsSync
import tw.jackle.sayit.core.sync.SyncHeader
import tw.jackle.sayit.core.text.EnhancementProvider
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.DeflaterOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class SyncScanTest {
    private val vector = JSONObject(javaClass.getResource("/sync-v2/vector-multi.json")!!.readText())
    private val frames = List(vector.getInt("n")) { vector.getJSONArray("slices").getString(it) }
    private val header = vector.getString("header")
    private val scan = SyncScan(true, true, ConnectionResult.SUCCESS, null)

    private suspend fun SyncScan.accept(text: String): SyncBundle? {
        var result: SyncBundle? = null
        coroutineScope { receive(text, this) { result = it } }
        return result
    }

    @Test fun receiptSeparatorOnlyAppearsWithChannel() {
        assertEquals("可以移開手機了。", scan.withReceipt("可以移開手機了。", "，"))
        assertEquals("已同步", scan.withReceipt("已同步", "\n"))
    }

    @Test fun missingModelAndOtherFailures() {
        assertEquals("正在準備掃碼…", scanFailureMessage(MlKitException.UNAVAILABLE))
        assertEquals("無法掃碼，請稍後再試或手動貼上金鑰", scanFailureMessage(null))
    }

    @Test fun tutorialOnceAndPermissionRetry() {
        assertEquals(ScanPage.Tutorial, SyncScan(false, true, ConnectionResult.SUCCESS, null).page)
        assertEquals(ScanPage.Tutorial, SyncScan(false, false, ConnectionResult.SUCCESS, null).page)
        val repeat = SyncScan(true, false, ConnectionResult.SUCCESS, null)
        assertEquals(ScanPage.Permission, repeat.page)
        repeat.permissionResult(false, shouldShowRationale = true)
        assertEquals(ScanPage.Denied, repeat.page)
        repeat.permissionResult(false, shouldShowRationale = false)
        assertEquals(ScanPage.PermanentlyDenied, repeat.page)
        repeat.permissionResult(true, shouldShowRationale = false)
        assertEquals(ScanPage.Scanning, repeat.page)
        assertEquals(ScanPage.Scanning, scan.page)
    }

    @Test fun cameraRequiresAvailablePlayServices() {
        for (status in listOf(
            ConnectionResult.SERVICE_MISSING, ConnectionResult.SERVICE_INVALID,
        )) {
            val scanner = SyncScan(seen = true, granted = true, playServicesStatus = status, testFrames = null)
            assertEquals(ScanPage.NoPlayServices, scanner.page)
            assertEquals("這台手機沒有 Google Play 服務，無法掃碼，請手動貼上金鑰", scanner.hint)
        }
        assertEquals(ScanPage.NoPlayServices, SyncScan(false, false, ConnectionResult.SERVICE_MISSING, null).page)
        assertEquals(ScanPage.Scanning, SyncScan(true, true, ConnectionResult.SERVICE_MISSING, emptyList()).page)
    }

    @Test fun repairablePlayServicesCanBeRechecked() {
        for ((status, hint) in listOf(
            ConnectionResult.SERVICE_VERSION_UPDATE_REQUIRED to "請到 Play 商店更新 Google Play 服務，再按「重新檢查」",
            ConnectionResult.SERVICE_UPDATING to "Google Play 服務正在更新，請稍後再試",
            ConnectionResult.SERVICE_DISABLED to "請到系統設定啟用 Google Play 服務，再按「重新檢查」",
        )) {
            val scanner = SyncScan(false, false, status, null)
            assertEquals(ScanPage.UpdatePlayServices, scanner.page)
            assertEquals(hint, scanner.hint)
        }
    }

    @Test fun onlyFreshKeyboardIntentsRequestSync() {
        val flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        assertTrue(requestsSync(MainActivity.ACTION_SYNC, flags))
        assertFalse(requestsSync(MainActivity.ACTION_SYNC, flags or Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY))
        assertFalse(requestsSync(Intent.ACTION_MAIN, flags))
    }

    @Test fun lateHeaderAndDuplicateFrames() = runBlocking {
        frames.forEachIndexed { index, text ->
            repeat(2) { assertNull(scan.accept(text)) }
            assertEquals(index + 1, scan.received)
            assertEquals(frames.size, scan.total)
            if (index < frames.lastIndex) assertEquals("", scan.hint)
        }
        assertEquals("請保持對準，等待頭碼", scan.hint)
        val bundle = scan.accept(header)!!
        assertEquals(4, bundle.keys.size)
        assertNotNull(bundle.settings)
        assertNotNull(bundle.vocab)
        assertFalse(bundle.isLegacy)
        assertEquals("已透過掃碼取得", scan.receipt)
        assertEquals("已透過掃碼取得，正在驗證", scan.withReceipt("正在驗證", "，"))
        assertEquals("已透過掃碼取得\n已同步", scan.withReceipt("已同步", "\n"))
        assertEquals(ScanPage.Verifying, scan.page)
        assertNull(scan.accept("SAYITKEYS1:eyJncm9xIjoidGVzdCJ9"))
    }

    @Test fun badTagClearsAllSlicesButRetainsHeader() = runBlocking {
        scan.accept(header)
        val first = frames.first()
        val i = first.lastIndexOf(':') + 1
        val bad = first.replaceRange(i, i + 1, if (first[i] == 'A') "B" else "A")
        scan.accept(bad)
        frames.drop(1).forEach { assertNull(scan.accept(it)) }
        assertEquals(ScanPage.Scanning, scan.page)
        assertEquals(0, scan.received)
        assertEquals("GCM 驗證失敗，請重新收集切片", scan.hint)
        assertNull(scan.accept(header))
        assertEquals("GCM 驗證失敗，請重新收集切片", scan.hint)
        frames.dropLast(1).forEach { assertNull(scan.accept(it)) }
        assertEquals("", scan.hint)
        assertEquals("gsk_TEST1", scan.accept(frames.last())!!.keys.getValue(EnhancementProvider.GROQ))
    }

    @Test fun authenticatedInvalidBundleStopsEvenIfFramesRepeat() = runBlocking {
        val seed = SyncHeader.parse(header)
        val encoder = Base64.getUrlEncoder().withoutPadding()
        for ((json, reason) in listOf(
            """{"v":3,"keys":{"groq":"test"}}""" to "不支援此同步版本，請更新 App",
            """{"v":2,"keys":{}}""" to "缺少有效的 Groq 金鑰",
            """{"v":2,"keys":{"groq":"ok","openai":"test中"}}""" to "OpenAI 金鑰格式不對，請重新複製",
            """{"v":2,"keys":{"groq":"test中"}}""" to "Groq 金鑰格式不對，請重新複製",
        )) {
            val compressed = ByteArrayOutputStream()
            DeflaterOutputStream(compressed).use { it.write(json.toByteArray()) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(seed.k, "AES"), GCMParameterSpec(128, seed.nonce))
            cipher.updateAAD("SAYIT2".toByteArray())
            val bytes = cipher.doFinal(compressed.toByteArray())
            val head = JSONObject(String(Base64.getUrlDecoder().decode(header.substringAfter(':'))))
                .put("n", 1).put("len", bytes.size)
            val scanner = SyncScan(true, true, ConnectionResult.SUCCESS, null)
            repeat(2) {
                assertNull(scanner.accept("SAYIT2H:" + encoder.encodeToString(head.toString().toByteArray())))
                assertNull(scanner.accept("SAYIT2D:${seed.sid}:0/1:" + encoder.encodeToString(bytes)))
                assertEquals(ScanPage.Failed, scanner.page)
                assertEquals(reason, scanner.hint)
            }
        }
    }

    @Test fun shortCiphertextRetries() = runBlocking {
        val head = JSONObject(String(Base64.getUrlDecoder().decode(header.substringAfter(':'))))
            .put("n", 1).put("len", 1)
        scan.accept("SAYIT2H:" + Base64.getUrlEncoder().withoutPadding().encodeToString(head.toString().toByteArray()))
        assertNull(scan.accept("SAYIT2D:${head.getString("sid")}:0/1:AA"))
        assertEquals(ScanPage.Scanning, scan.page)
        assertEquals(0, scan.received)
        assertEquals("GCM 驗證失敗，密文長度不符", scan.hint)
    }

    @Test fun malformedHeader() = runBlocking {
        assertNull(scan.accept("SAYIT2D:!"))
        assertEquals("", scan.hint)
        assertNull(scan.accept("SAYIT2H:!"))
        assertEquals("頭碼 必須是無填充的 Base64URL", scan.hint)
        assertEquals(ScanPage.Scanning, scan.page)
    }

    @Test fun foreignAndLegacyCodes() = runBlocking {
        assertNull(scan.accept("https://example.com"))
        assertEquals("這不是 SayIt 電腦版的金鑰 QR 碼", scan.hint)
        val legacy = scan.accept("SAYITKEYS1:eyJncm9xIjoidGVzdCJ9")!!
        assertTrue(legacy.isLegacy)
        assertEquals(mapOf(EnhancementProvider.GROQ to "test"), legacy.keys)
        assertEquals("已透過掃碼取得", scan.receipt)
        assertEquals(ScanPage.Verifying, scan.page)
    }
}
