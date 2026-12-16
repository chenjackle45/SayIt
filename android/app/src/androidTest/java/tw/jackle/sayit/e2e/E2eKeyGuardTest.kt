package tw.jackle.sayit.e2e

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tw.jackle.sayit.SayItApplication
import tw.jackle.sayit.core.storage.KeyReadResult
import tw.jackle.sayit.core.text.EnhancementProvider

/** 回歸：E2E 遇到非測試金鑰拒跑時，金鑰與首次設定狀態都不能被動到（審查第 4 輪 HIGH）。 */
@RunWith(AndroidJUnit4::class)
class E2eKeyGuardTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as SayItApplication

    @Test
    fun refusedRunLeavesKeysAndOnboardingUntouched() {
        // 本測試自己也會寫一把 Groq：先確認裝置上沒有開發者的金鑰
        OnboardingKeyImportE2eTest.checkOnlyTestKeys(app)
        val looksReal = "gsk_guard_probe_not_a_test_value"
        val onboarding = app.preferences.onboardingCompleted
        app.vault.saveKey(EnhancementProvider.GROQ, looksReal)
        try {
            val e2e = OnboardingKeyImportE2eTest()
            val refused = runCatching { e2e.setUp() }.exceptionOrNull()
            e2e.tearDown()
            assertTrue("應拒絕執行", refused is IllegalStateException)
            assertEquals(KeyReadResult.Present(looksReal), app.vault.readKey(EnhancementProvider.GROQ))
            assertEquals(onboarding, app.preferences.onboardingCompleted)
        } finally {
            app.vault.deleteKey(EnhancementProvider.GROQ)
        }
    }
}
