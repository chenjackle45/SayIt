package tw.jackle.sayit.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ReportScreenTest {
    @Test fun bodyStartsWithTheUsersWordsThenEachField() {
        val fields = listOf(ReportField("SayIt", "Android 版 1.2.0 (4)"), ReportField("VPN", "沒開"))
        assertEquals("圖示 & 字\n會跳 +1 #😀\n\nSayIt：Android 版 1.2.0 (4)\nVPN：沒開", reportBody("圖示 & 字\n會跳 +1 #😀", fields))
        assertEquals("只有這句\n", reportBody("只有這句", emptyList()))
    }
}
