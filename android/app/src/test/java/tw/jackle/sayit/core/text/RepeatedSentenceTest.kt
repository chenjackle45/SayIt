package tw.jackle.sayit.core.text

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RepeatedSentenceTest {
    @Test
    fun `三端共用案例`() {
        val cases = JSONArray(File("../../tests/fixtures/repeated-sentence.json").readText())
        assertTrue(cases.length() > 0)
        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)
            assertEquals(
                case.getString("name"),
                case.getString("expected"),
                dropRepeatedSentence(case.getString("text"), case.getLong("durationMs")),
            )
        }
    }

    @Test
    fun `鍵盤與浮動麥克風共用的流程，整理前先去掉重複`() {
        val source = File("src/main/java/tw/jackle/sayit/core/session/ProcessRecording.kt").readText()
        assertTrue(source.contains("rawTranscript = dropRepeatedSentence(transcription.text, session.sampleCount * 1000L / RecordingSession.SAMPLE_RATE)"))
    }
}
