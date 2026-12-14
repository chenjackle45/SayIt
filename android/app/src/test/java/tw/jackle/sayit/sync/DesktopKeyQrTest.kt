package tw.jackle.sayit.sync

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jackle.sayit.core.api.KeyValidationResult
import tw.jackle.sayit.core.sync.DesktopKeyQr
import tw.jackle.sayit.core.sync.importDesktopKeys
import tw.jackle.sayit.core.text.EnhancementProvider
import java.util.Base64

class DesktopKeyQrTest {
    private fun qr(json: String) =
        DesktopKeyQr.PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray())

    @Test fun parsesKnownProvidersTrimsAndSkipsEmpty() {
        val p = DesktopKeyQr.parse(qr("""{"groq":" gsk_a ","openai":"sk-b","gemini":""}"""))
        assertEquals(
            DesktopKeyQr.Parsed.Keys(mapOf(EnhancementProvider.GROQ to "gsk_a", EnhancementProvider.OPENAI to "sk-b")),
            p,
        )
    }

    @Test fun rejectsUnknownFieldAndNonStringValue() {
        assertTrue(DesktopKeyQr.parse(qr("""{"groq":"gsk_a","future":"x"}""")) is DesktopKeyQr.Parsed.Invalid)
        assertTrue(DesktopKeyQr.parse(qr("""{"groq":"gsk_a","openai":123}""")) is DesktopKeyQr.Parsed.Invalid)
    }

    /** 審查 H1／H2：非 ASCII 字元會讓 OkHttp 建標頭時丟例外（閃退或把金鑰帶進錯誤訊息），解析時就要擋下。 */
    @Test fun rejectsKeysThatCannotBeHttpHeaders() {
        assertTrue(DesktopKeyQr.parse(qr("""{"groq":"gsk_a中b"}""")) is DesktopKeyQr.Parsed.Invalid)
        assertTrue(DesktopKeyQr.parse(qr("""{"groq":"gsk_a","anthropic":"sk-ant b"}""")) is DesktopKeyQr.Parsed.Invalid)
    }

    /** 電腦版 `buildAndroidKeyQrText` 實際產出的字串（2026-12-14 以 tsx 執行產生）；兩邊格式要一致。 */
    @Test fun parsesDesktopGeneratedFixture() {
        val fromDesktop = "SAYITKEYS1:eyJncm9xIjoiZ3NrX2ZpeHR1cmUiLCJvcGVuYWkiOiJzay1maXh0dXJlIiwiZ2VtaW5pIjoiQUl6YS1maXh0dXJlIn0"
        assertEquals(
            DesktopKeyQr.Parsed.Keys(
                mapOf(
                    EnhancementProvider.GROQ to "gsk_fixture",
                    EnhancementProvider.OPENAI to "sk-fixture",
                    EnhancementProvider.GEMINI to "AIza-fixture",
                ),
            ),
            DesktopKeyQr.parse(fromDesktop),
        )
    }

    @Test fun acceptsPaddedBase64() {
        val padded = DesktopKeyQr.PREFIX + Base64.getUrlEncoder().encodeToString("""{"groq":"gsk_x"}""".toByteArray())
        assertTrue(DesktopKeyQr.parse(padded) is DesktopKeyQr.Parsed.Keys)
    }

    @Test fun rejectsWrongPrefix() {
        assertTrue(DesktopKeyQr.parse("https://example.com") is DesktopKeyQr.Parsed.Invalid)
    }

    @Test fun rejectsGarbagePayload() {
        assertTrue(DesktopKeyQr.parse(DesktopKeyQr.PREFIX + "!!!") is DesktopKeyQr.Parsed.Invalid)
        assertTrue(DesktopKeyQr.parse(qr("not json")) is DesktopKeyQr.Parsed.Invalid)
    }

    @Test fun rejectsMissingGroq() {
        val p = DesktopKeyQr.parse(qr("""{"openai":"sk-b"}"""))
        assertEquals(DesktopKeyQr.Parsed.Invalid("QR 碼裡沒有 Groq 金鑰"), p)
    }

    @Test fun rejectsOverlongKey() {
        assertTrue(DesktopKeyQr.parse(qr("""{"groq":"${"a".repeat(513)}"}""")) is DesktopKeyQr.Parsed.Invalid)
    }

    private val all = mapOf(
        EnhancementProvider.GROQ to "gsk_a",
        EnhancementProvider.OPENAI to "sk-b",
        EnhancementProvider.GEMINI to "g-c",
    )

    @Test fun groqFailureSavesNothing() = runTest {
        val saved = mutableListOf<EnhancementProvider>()
        val out = importDesktopKeys(all, { KeyValidationResult.Failed("無效") }) { p, _ -> saved += p }
        assertEquals(KeyValidationResult.Failed("無效"), out.groq)
        assertTrue(saved.isEmpty())
        assertTrue(out.savedOthers.isEmpty())
    }

    @Test fun groqVerifiedSavesOthers() = runTest {
        val saved = mutableMapOf<EnhancementProvider, String>()
        val out = importDesktopKeys(all, { KeyValidationResult.Verified }) { p, k -> saved[p] = k }
        assertEquals(mapOf(EnhancementProvider.OPENAI to "sk-b", EnhancementProvider.GEMINI to "g-c"), saved)
        assertEquals(listOf(EnhancementProvider.OPENAI, EnhancementProvider.GEMINI), out.savedOthers)
    }

    @Test fun rateLimitedStillSavesOthers() = runTest {
        val saved = mutableListOf<EnhancementProvider>()
        importDesktopKeys(all, { KeyValidationResult.SavedUnverified("429") }) { p, _ -> saved += p }
        assertEquals(listOf(EnhancementProvider.OPENAI, EnhancementProvider.GEMINI), saved)
    }

    @Test fun reportsOtherSaveFailure() = runTest {
        val out = importDesktopKeys(all, { KeyValidationResult.Verified }) { p, _ ->
            if (p == EnhancementProvider.OPENAI) error("keystore")
        }
        assertEquals(listOf(EnhancementProvider.GEMINI), out.savedOthers)
        assertEquals(listOf(EnhancementProvider.OPENAI), out.failedOthers)
    }
}
