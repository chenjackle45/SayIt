package tw.jackle.sayit.e2e

import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tw.jackle.sayit.MainActivity
import tw.jackle.sayit.SayItApplication
import tw.jackle.sayit.core.storage.LocalRecord
import tw.jackle.sayit.core.storage.RecordRetention

/** 僅在乾淨的測試模擬器執行。 */
@RunWith(AndroidJUnit4::class)
class OpenAppTest {
    @Test
    fun openHomeFromColdStartSettingsDetailAndOnboarding() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        val app = instrumentation.targetContext.applicationContext as SayItApplication
        val intent = Intent(app, MainActivity::class.java).apply {
            action = MainActivity.ACTION_HOME
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val original = app.preferences.onboardingCompleted
        val record = LocalRecord(rawText = "首頁跳轉測試", finalText = null, wasEnhanced = false,
            recordMs = 1000, transcribeMs = 100, enhanceMs = null)
        try {
            app.preferences.onboardingCompleted = true
            assertTrue(app.recordStore.append(record, true, RecordRetention.FOREVER))
            // ActivityScenario 會在傳入的 Intent 加上 CLEAR_TASK，必須給副本，否則後面每次都是重開 App
            ActivityScenario.launch<MainActivity>(Intent(intent)).use {
                device.wait(Until.findObject(By.desc("設定")), 5000).click()
                assertTrue(device.wait(Until.hasObject(By.text("轉錄與整理")), 5000))
                app.startActivity(intent)
                device.wait(Until.findObject(By.text(record.rawText)), 5000).click()
                assertTrue(device.wait(Until.hasObject(By.text("複製文字")), 5000))
                app.startActivity(intent)
                assertTrue(device.wait(Until.hasObject(By.text("詞庫")), 5000))

                // 同步途中回首頁要一併關掉同步，再進設定不能回到舊的同步頁
                app.startActivity(Intent(intent).setAction(MainActivity.ACTION_SYNC))
                assertTrue(device.wait(Until.gone(By.text("詞庫")), 5000))
                device.waitForIdle()
                app.startActivity(intent)
                assertTrue(device.wait(Until.hasObject(By.text("詞庫")), 5000))
                device.findObject(By.desc("設定")).click()
                assertTrue(device.wait(Until.hasObject(By.text("轉錄與整理")), 5000))
            }
            app.preferences.onboardingCompleted = false
            ActivityScenario.launch<MainActivity>(Intent(intent)).use {
                device.wait(Until.findObject(By.textContains("開始設定")), 5000).click()
                assertTrue(device.wait(Until.hasObject(By.text("啟用 SayIt 語音鍵盤")), 5000))
                app.startActivity(intent)
                instrumentation.waitForIdleSync()
                assertTrue(device.hasObject(By.text("啟用 SayIt 語音鍵盤")))
            }
        } finally {
            app.recordStore.delete(record.id)
            app.preferences.onboardingCompleted = original
        }
    }
}
