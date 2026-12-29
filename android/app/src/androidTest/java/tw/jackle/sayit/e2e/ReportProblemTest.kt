package tw.jackle.sayit.e2e

import android.app.Activity
import android.app.Instrumentation
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.core.net.MailTo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import tw.jackle.sayit.MainActivity
import tw.jackle.sayit.SayItApplication
import tw.jackle.sayit.ui.reportFields

/** 從關於頁走到郵件 App：看到什麼就寄什麼。信件由測試攔下，不會寄出。僅在乾淨的測試模擬器執行。 */
@RunWith(AndroidJUnit4::class)
class ReportProblemTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val app = instrumentation.targetContext.applicationContext as SayItApplication
    private val errors = app.getSharedPreferences("last_error", 0)
    private val editor = By.clazz("android.widget.EditText")
    @Volatile private var sent: Intent? = null
    @Volatile private var hasMailApp = true
    private val mail = object : Instrumentation.ActivityMonitor() {
        override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
            if (intent.action != Intent.ACTION_SENDTO) return null
            if (!hasMailApp) throw ActivityNotFoundException()
            sent = intent
            return Instrumentation.ActivityResult(Activity.RESULT_OK, null)
        }
    }

    @Before fun setUp() {
        app.preferences.onboardingCompleted = true
        errors.edit().clear().commit()
        instrumentation.addMonitor(mail)
    }

    @After fun tearDown() {
        instrumentation.removeMonitor(mail)
        errors.edit().clear().commit()
    }

    private fun find(text: String): UiObject2 =
        device.wait(Until.findObject(By.text(text)), 5000) ?: error("畫面上找不到「$text」")

    private fun scrollTo(text: String): UiObject2 {
        repeat(8) {
            device.findObject(By.text(text))?.let { found ->
                // 頁面還在滑動時按下去只會讓它停住，等位置不再變才交出去
                var before = found.visibleBounds
                repeat(20) {
                    Thread.sleep(200)
                    val now = device.findObject(By.text(text)) ?: return@repeat
                    if (now.visibleBounds == before) return now
                    before = now.visibleBounds
                }
                error("「$text」一直在動")
            }
            device.swipe(device.displayWidth / 2, device.displayHeight * 3 / 4, device.displayWidth / 2, device.displayHeight / 3, 100) // 慢慢拖，不甩
            device.waitForIdle()
        }
        return find(text)
    }

    private fun openReport() {
        (device.wait(Until.findObject(By.desc("設定")), 5000) ?: error("找不到設定")).click()
        find("從電腦更新")
        scrollTo("關於").click()
        find("回報問題").click()
        find("會一起附上這些資料")
    }

    private fun send(): String {
        scrollTo("看完整內容並寄出").click()
        device.wait({ sent != null }, 5000)
        val intent = requireNotNull(sent) { "沒有打開郵件 App" }
        val mail = MailTo.parse(intent.dataString!!)
        assertEquals("sayit-support@googlegroups.com", mail.to)
        // 只讀網址和只讀附加欄位的郵件 App 都要拿到同一份
        assertEquals(intent.getStringExtra(Intent.EXTRA_TEXT), mail.body)
        return mail.body!!
    }

    @Test fun mailContainsWhatThePageShowsMinusWhatWasTurnedOff() {
        app.lastErrors.record("檢查 Groq 金鑰", "HTTP 403")
        ActivityScenario.launch(MainActivity::class.java).use {
            openReport()
            device.findObject(editor).text = "圖示會跳 & 很怪 +1 #%2B😀"
            assertTrue(device.wait(Until.hasObject(By.textStartsWith("檢查 Groq 金鑰，HTTP 403，")), 5000))
            device.findObject(By.desc("附上手機")).click()
            val body = send()

            assertEquals("圖示會跳 & 很怪 +1 #%2B😀", body.lines().first())
            assertEquals(listOf("SayIt", "最近一次錯誤", "VPN", "SayIt 鍵盤", "正在用的鍵盤"),
                body.lines().drop(2).map { it.substringBefore('：') })
            assertFalse(body, android.os.Build.MODEL in body)
            assertTrue(body, "最近一次錯誤：檢查 Groq 金鑰，HTTP 403，" in body)
        }
    }

    @Test fun floatingPositionIsListedOnlyWhenTheServiceIsOn() {
        val position = app.getSharedPreferences("floating_position", 0)
        fun row(on: Boolean) = app.reportFields(on).firstOrNull { it.title == "浮動麥克風位置" }?.value
        try {
            position.edit().clear().commit()
            assertEquals("在預設位置", row(true))
            position.edit().putInt("right", 40).commit()
            assertEquals("拖過", row(true))
            assertNull(row(false))
        } finally {
            position.edit().clear().commit()
        }
    }

    @Test fun rotatingKeepsWordsAndSwitchesAndNoErrorMeansNoRow() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openReport()
            assertNull(device.findObject(By.text("最近一次錯誤")))
            device.findObject(editor).text = "寫到一半"
            scrollTo("VPN")
            device.findObject(By.desc("附上VPN")).click()
            app.lastErrors.record("語音轉文字", "HTTP 429") // 看過之後才發生的，不能混進信裡
            scenario.recreate()
            val body = send()
            assertFalse(body, "429" in body)
            assertEquals("寫到一半", body.lines().first())
            assertFalse(body, "VPN" in body)
        }
    }

    /** 六萬字的信交出去，系統的視窗管理會連續出錯，所以要在交出去之前擋下。 */
    @Test fun textTooLongForTheMailAppStaysOnThePage() {
        ActivityScenario.launch(MainActivity::class.java).use {
            openReport()
            device.findObject(editor).text = "測".repeat(60_000)
            scrollTo("看完整內容並寄出").click()
            find("內容太長，郵件 App 收不下")
            assertNull(sent)
            find("複製信箱和內容")
        }
    }

    @Test fun withoutMailAppTheAddressIsShownAndWordsStay() {
        hasMailApp = false
        ActivityScenario.launch(MainActivity::class.java).use {
            openReport()
            device.findObject(editor).text = "沒有郵件"
            scrollTo("看完整內容並寄出").click()
            find("打不開郵件 App")
            assertTrue(device.hasObject(By.textContains("sayit-support@googlegroups.com")))
            find("複製信箱和內容").click()
            it.onActivity { activity ->
                val clip = (activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip!!.getItemAt(0).text
                assertTrue(clip.toString(), clip.startsWith("sayit-support@googlegroups.com\n\n沒有郵件\n"))
            }
        }
    }
}
