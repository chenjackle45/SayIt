package tw.jackle.sayit.e2e

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tw.jackle.sayit.MainActivity
import tw.jackle.sayit.SayItApplication
import tw.jackle.sayit.core.sync.SyncBundle
import tw.jackle.sayit.core.text.PromptPreset

/** 自訂指示：草稿離頁、同步後都還在，儲存才生效，取消就丟掉。僅在乾淨的測試模擬器執行。 */
@RunWith(AndroidJUnit4::class)
class PromptEditorTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val app = instrumentation.targetContext.applicationContext as SayItApplication
    private val prefs = app.getSharedPreferences("sayit_preferences", 0)
    private val editor = By.clazz("android.widget.EditText").focusable(true)

    private fun find(text: String): UiObject2 =
        device.wait(Until.findObject(By.text(text)), 5000) ?: error("畫面上找不到「$text」")

    private fun openPromptEditor(): UiObject2 {
        find("從電腦更新") // 詳細頁的標題也叫「轉錄與整理」，回到設定頁才點
        find("轉錄與整理").click()
        find("API 金鑰（AndroidKeyStore 加密儲存）")
        repeat(20) {
            if (device.findObject(By.text("自訂指示")) == null) {
                device.swipe(device.displayWidth / 2, device.displayHeight * 3 / 4, device.displayWidth / 2, device.displayHeight / 4, 20)
                device.waitForIdle()
            }
        }
        shot("list")
        find("自訂指示").click()
        find("儲存自訂指示")
        return device.findObjects(editor).last()
    }

    private fun shot(name: String) {
        device.waitForIdle()
        device.takeScreenshot(app.getExternalFilesDir(null)!!.resolve("prompt-$name.png"))
    }

    @Test
    fun draftSurvivesLeavingAndSyncUntilSavedOrCancelled() {
        val fields = listOf("local_prompt_preset", "local_custom_prompt", "prompt_preset", "custom_prompt", "ui_locale",
            "onboarding_completed", "enhancement_enabled")
        val original = prefs.all.filterKeys { it in fields }
        try {
            prefs.edit().apply { fields.forEach { remove(it) } }.commit()
            app.preferences.onboardingCompleted = true
            ActivityScenario.launch(MainActivity::class.java).use {
                (device.wait(Until.findObject(By.desc("設定")), 5000) ?: error("找不到設定")).click()
                val input = openPromptEditor()
                assertTrue("起點要是現成的指示", input.text.contains("<transcript>"))
                input.text = "草稿甲"
                shot("editor")
                assertEquals(PromptPreset.MINIMAL, app.preferences.promptPreset)

                // 收起編輯框、離開這頁、電腦同步來另一份，草稿都要還在
                device.pressBack()
                if (device.hasObject(By.text("儲存自訂指示"))) device.pressBack()
                device.wait(Until.gone(By.text("儲存自訂指示")), 5000)
                device.pressBack()
                val bundle = SyncBundle.parse("""{"v":2,"keys":{"groq":"test"},
                    "settings":{"uiLocale":"zh-TW","promptMode":"custom","customPrompt":"電腦乙"}}""")
                app.preferences.saveSyncedSettings(requireNotNull(bundle.settings))
                instrumentation.runOnMainSync { app.controller.refresh() }
                assertEquals("草稿甲", openPromptEditor().text)
                assertEquals("電腦乙", app.preferences.customPrompt)

                find("儲存自訂指示").click()
                assertTrue(device.wait(Until.gone(By.text("儲存自訂指示")), 5000))
                assertEquals("草稿甲", app.preferences.customPrompt)
                find("已儲存自訂整理指示")
                find("好").click()
                find("跟電腦一致")

                find("自訂指示").click()
                find("儲存自訂指示")
                device.findObjects(editor).last().text = "不要的字"
                find("取消").click()
                assertTrue(device.wait(Until.gone(By.text("儲存自訂指示")), 5000))
                assertEquals("草稿甲", app.preferences.customPrompt)
                find("自訂指示").click()
                find("儲存自訂指示")
                assertFalse(device.hasObject(By.text("不要的字")))
            }
        } finally {
            val edit = prefs.edit()
            fields.forEach { field ->
                when (val value = original[field]) {
                    is String -> edit.putString(field, value)
                    is Boolean -> edit.putBoolean(field, value)
                    else -> edit.remove(field)
                }
            }
            edit.commit()
            instrumentation.runOnMainSync { app.controller.promptDraft = null }
        }
    }
}
