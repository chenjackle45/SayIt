package tw.jackle.sayit.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncTutorialTest {
    private fun playing(t: Float) = SyncFrame(t / 1.08f, lesson = true, reduced = false)

    @Test fun captionsAndArtworkShareBoundaries() {
        val expected = listOf(
            "在電腦選「同步到手機」\n按「顯示同步碼」",
            "點「開始掃碼」\n相機權限請按「允許」",
            "對準電腦上的同步碼\n輸入電腦上的確認碼",
            "看到提示再移開手機\n確認「同步完成」",
        )
        listOf(0f, .22f, .50f, .76f).forEachIndexed { index, start ->
            assertEquals(index, playing(start).step)
            assertEquals(expected[index], playing(start).caption)
            if (index > 0) assertEquals(index - 1, playing(start - .001f).step)
        }
        assertEquals(expected.last(), playing(1.059f).caption)
        assertEquals(expected.first(), playing(1.06f).caption)
        assertEquals(expected.first(), playing(1.08f).caption)
        assertEquals(expected.joinToString("\n"), syncSteps)
    }

    @Test fun semanticLinesFitEvenAtLargeFontScale() {
        for (width in listOf(320, 360, 409)) for (scale in listOf(1f, 1.3f)) {
            // 每字以全形 16sp 加上字距估算，左右內距各 20dp。
            syncSteps.lines().forEach { line ->
                assertEquals(line, true, line.length * 17 * scale <= width - 40)
            }
        }
    }

    @Test fun desktopPinReplacesSidebarLinesDuringInput() {
        val drawing = java.io.File("src/main/java/tw/jackle/sayit/ui/SyncDrawing.kt").readText()
        val sidebar = drawing.substringAfter("if (frame.step == 2 && frame.collecting) {").substringBefore("} else {")
        assertEquals("""label("4826", 62f, 60f, 14f, c.ink)""", sidebar.trim())
        assertTrue(SyncFrame(0f, lesson = true, reduced = true).collecting)
    }

    @Test fun phoneOnlyCollectsAfterAlignment() {
        assertEquals("對準同步碼", playing(.50f).scanLabel)
        assertEquals(false, playing(.649f).collecting)
        assertEquals(true, playing(.65f).collecting)
        assertEquals("確認碼", playing(.65f).scanLabel)
        assertEquals("同步完成", SYNC_SUCCESS)
    }

    @Test fun fullBarPrecedesRemovalAndSuccess() {
        assertEquals("確認碼", playing(.759f).scanLabel)
        for (i in 760..879) {
            val frame = playing(i / 1000f)
            assertEquals(1f, frame.progress)
            assertEquals("可以移開手機了", frame.scanLabel)
            assertEquals(3, frame.step)
        }
        assertEquals(0f, playing(.82f).offset, .000001f)
        assertEquals(.5f, playing(.85f).offset, .001f)
        assertEquals(1f, playing(.88f).offset)
        assertEquals("同步完成", playing(.88f).scanLabel)
    }

    @Test fun completedCheckAndPhoneStayStillForAtLeast700ms() {
        for (ms in 7360..8060) {
            val frame = SyncFrame(ms.toFloat() / syncDuration(true), lesson = true, reduced = false)
            assertEquals(SYNC_SUCCESS, frame.scanLabel)
            assertEquals(1f, frame.enter)
            assertEquals(1f, frame.offset)
            assertEquals(1f, frame.ease(.88f, .92f))
            assertEquals(1f, frame.codeAlpha)
        }
    }

    @Test fun qrClearsBeforeButtonReturns() {
        for (lesson in listOf(false, true)) {
            val duration = syncDuration(lesson)
            for (ms in duration - 320..duration) {
                val frame = SyncFrame(ms.toFloat() / duration, lesson, reduced = false)
                assertEquals(0f, frame.buttonAlpha * frame.codeAlpha)
                assertEquals(ms > duration - 160, frame.buttonAlpha > 0f)
                assertEquals(ms < duration - 160, frame.codeAlpha > 0f)
            }
            assertEquals(1f, SyncFrame(0f, lesson, reduced = false).buttonAlpha)
            assertEquals(1f, SyncFrame(1f, lesson, reduced = false).buttonAlpha)
        }
    }

    @Test fun exitReturnsToOpeningPose() {
        assertEquals(1f, playing(1.03f).enter)
        assertEquals(.5f, playing(1.045f).enter, .001f)
        assertEquals(0f, playing(1.06f).enter, .001f)
        assertEquals(playing(0f).enter, playing(1.08f).enter)
        assertEquals(.5f, playing(1.05f).codeAlpha, .001f)
        assertEquals(1f, playing(1.04f).codeAlpha)
        assertEquals(0f, playing(1.08f).codeAlpha)
        assertEquals(1f, playing(1.08f).travel)
        assertEquals(0f, playing(1.08f).press)
    }

    @Test fun holdsAlignmentWhileCollecting() {
        assertEquals(1f, playing(.50f).offset)
        assertEquals(0f, playing(.65f).offset)
        assertEquals(0f, playing(.65f).progress, .000001f)
        assertEquals(0f, playing(0f).progress)
        assertEquals(1f, playing(1.08f).progress)
        assertEquals(.5f, playing(.705f).progress, .001f)
        assertEquals(1f, playing(.82f).progress, .001f)
        assertEquals(1f, playing(1.08f).offset)
    }

    @Test fun staticFrameShowsCodeAndPartiallyCollectedScan() {
        val frame = SyncFrame(0f, lesson = true, reduced = true)
        assertEquals(syncSteps, frame.caption)
        assertEquals(frame.progress, SyncFrame(1f, lesson = true, reduced = true).progress)
        assertEquals(2, frame.step)
        assertEquals(0f, frame.offset)
        assertEquals(.5f, frame.progress, .001f)
    }

    @Test fun introOnlyShowsTheComputer() {
        assertEquals(4000, syncDuration(false))
        assertEquals(8640, syncDuration(true))
        for (t in listOf(0f, .16f, .32f, .5f, .9f, .96f, 1f)) {
            val intro = SyncFrame(t, lesson = false, reduced = false)
            assertEquals(0, intro.step)
            assertEquals(0f, intro.enter)
            assertEquals(if (t < .32f || t >= .96f) 0f else 1f, intro.codeAlpha, .001f)
            val still = SyncFrame(t, lesson = false, reduced = true)
            assertEquals(0, still.step)
            assertEquals(1f, still.codeAlpha)
        }
    }

    @Test fun tapPermissionThenShowPin() {
        assertEquals(0f, playing(.22f).enter, .000001f)
        for (i in 260..370) {
            val frame = playing(i / 1000f)
            assertEquals(1f, frame.enter)
            assertEquals(false, frame.permission)
            assertEquals(0f, frame.tap)
        }
        assertEquals(.5f, playing(.3875f).tap, .001f)
        assertEquals(false, playing(.404f).permission)
        assertEquals(true, playing(.405f).permission)
        assertEquals(0f, playing(.47f).tap)
        assertEquals(.5f, playing(.485f).tap, .001f)
        assertEquals(.15625f, playing(.25f).ease(0f, 1f))
        assertEquals("確認碼", playing(.71f).scanLabel)
    }
}
