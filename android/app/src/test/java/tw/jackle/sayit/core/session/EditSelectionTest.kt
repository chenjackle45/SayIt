package tw.jackle.sayit.core.session

import android.text.InputType.*
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tw.jackle.sayit.core.api.EnhancementError
import tw.jackle.sayit.core.api.TextEnhancementClient
import tw.jackle.sayit.core.storage.AppPreferences
import tw.jackle.sayit.core.storage.LocalRecord
import tw.jackle.sayit.core.sync.MemoryPreferences
import tw.jackle.sayit.core.text.EnhancementProvider
import java.util.UUID

class EditSelectionTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun onlyFullyReadSelectionCanBeEdited() {
        fun read(text: String?, range: IntRange?) = SelectionReading.of(text, range)
        assertEquals(SelectionReading.None, read(null, null))
        assertEquals(SelectionReading.None, read("", 4..4))
        assertEquals("只給一部分", SelectionReading.Incomplete, read("甲".repeat(500), 0..5000))
        assertEquals("查不到位置", SelectionReading.Incomplete, read("甲", null))
        assertEquals("有範圍但讀不到字", SelectionReading.Incomplete, read("", 0..5))
        val whole = (read("早😀安", 3..7) as SelectionReading.Complete).target
        assertEquals("早😀安", whole.text)
        assertEquals(3, whole.characters)
    }

    @Test fun recognisesEveryPasswordField() {
        for (type in listOf(
            TYPE_CLASS_TEXT or TYPE_TEXT_VARIATION_PASSWORD, TYPE_CLASS_TEXT or TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            TYPE_CLASS_TEXT or TYPE_TEXT_VARIATION_WEB_PASSWORD, TYPE_CLASS_NUMBER or TYPE_NUMBER_VARIATION_PASSWORD,
        )) assertTrue(isPasswordInput(type))
        for (type in listOf(TYPE_CLASS_TEXT, TYPE_CLASS_TEXT or TYPE_TEXT_VARIATION_WEB_EDIT_TEXT, TYPE_CLASS_NUMBER, TYPE_CLASS_PHONE)) {
            assertFalse(isPasswordInput(type))
        }
    }

    private fun recorded(dir: java.io.File = folder.newFolder(), target: EditTarget? = EditTarget("早安", 0..2)): Pair<RecordingSession, UUID> {
        val session = RecordingSession(dir)
        val id = UUID.randomUUID()
        session.begin(id, "edit:1", 0..2, target)
        session.markStarted(id)
        session.appendPcm(id, ByteArray(3200))
        return session to id
    }

    @Test fun replacesOnlyTheSameTextAtTheSamePlaceInTheSameInput() {
        fun automatic(token: String = "edit:1", range: IntRange? = 0..2, text: String? = "早安"): Boolean {
            val (session, id) = recorded()
            session.finish(id, RecordingEndReason.USER_STOP)
            session.receive(id, "Hello", token, hasSelection = true, currentSelection = range, selectedText = text)
            return (session.state as SessionState.ReadyToInsert).automatically
        }
        assertTrue(automatic())
        assertFalse("換了輸入框", automatic(token = "edit:2"))
        assertFalse("位置不同", automatic(range = 3..5))
        assertFalse("字不同", automatic(text = "晚安"))
        assertFalse("組字中", automatic(text = null))
    }

    @Test fun retriedEditKeepsTheTextButNeverReplacesByItself() {
        val (session, id) = recorded()
        session.finish(id, RecordingEndReason.USER_STOP)
        session.fail(id, SessionFailure.EDIT_FAILED)
        assertEquals("早安", session.editTarget?.text)
        val again = UUID.randomUUID()
        assertNotNull(session.retry(again))
        session.receive(again, "Hello", "edit:1", hasSelection = true, currentSelection = 0..2, selectedText = "早安")
        assertEquals(SessionState.ReadyToInsert(false, "Hello"), session.state)
        session.insertResult { true }
        assertNull("寫入後不留選取的字", session.editTarget)
    }

    @Test fun reopenedEditRecordingIsKnownToBeAnInstructionWithoutItsText() {
        val dir = folder.newFolder()
        val (first, _) = recorded(dir)
        first.preserve()
        assertFalse(dir.walk().any { "早安" in it.name })
        val reopened = RecordingSession(dir)
        assertTrue(reopened.isEdit)
        assertNull(reopened.editTarget)
        reopened.cancel()
        assertFalse(recorded(target = null).first.isEdit)
    }

    @Test fun newConsentCoversSelectionAndEarlierConsentDoesNot() {
        val groq = EnhancementProvider.GROQ
        val stored = MemoryPreferences("enhancement_consent_map" to "groq,openai")
        val prefs = AppPreferences(stored.prefs)
        assertFalse(prefs.canSendSelection(groq))
        assertNull(prefs.editConsentFor(groq))
        prefs.setEditConsent(groq, true)
        assertTrue(prefs.canSendSelection(groq))
        assertNull("每家各問一次", prefs.editConsentFor(EnhancementProvider.OPENAI))
        assertEquals("舊版讀的那份不能變", "groq,openai", stored.values["enhancement_consent_map"])
        prefs.setEditConsent(groq, false)
        assertEquals("只拒絕選取的字，整理照舊", true, prefs.enhancementConsentFor(groq))

        prefs.setEditConsent(groq, true)
        prefs.clearAllEnhancementConsents()
        assertNull(prefs.enhancementConsentFor(groq))
        assertNull("撤回要一起清掉", prefs.editConsentFor(groq))
        prefs.setEnhancementConsent(groq, true)
        assertTrue("重新同意一次就都能用", prefs.canSendSelection(groq))
        prefs.setEnhancementConsent(groq, false)
        assertFalse(prefs.canSendSelection(groq))
    }

    private fun answer(provider: EnhancementProvider, text: String, finish: String) = when (provider) {
        EnhancementProvider.GROQ, EnhancementProvider.OPENAI ->
            """{"choices":[{"finish_reason":"$finish","message":{"content":"$text"}}]}"""
        EnhancementProvider.ANTHROPIC -> """{"stop_reason":"$finish","content":[{"type":"text","text":"$text"}]}"""
        EnhancementProvider.GEMINI -> """{"candidates":[{"finishReason":"$finish","content":{"parts":[{"text":"$text"}]}}]}"""
    }

    @Test fun unfinishedAnswersAreRejectedAndLongTranslationsAreKept() = runTest {
        val finished = mapOf(EnhancementProvider.ANTHROPIC to "end_turn", EnhancementProvider.GEMINI to "STOP")
        val cut = mapOf(EnhancementProvider.ANTHROPIC to "max_tokens", EnhancementProvider.GEMINI to "MAX_TOKENS")
        val long = "Good morning, everyone, and thank you for coming"
        for (provider in EnhancementProvider.entries) {
            suspend fun edit(finish: String, text: String = long) = TextEnhancementClient().edit("早安", "SYS", provider, "m", "test") {
                assertEquals("改字要等久一點", 30L, it.timeoutSeconds)
                200 to answer(provider, text, finish)
            }
            assertEquals(long, edit(finished[provider] ?: "stop"))
            val error = runCatching { edit(cut[provider] ?: "length") }.exceptionOrNull() as EnhancementError
            assertEquals("服務沒有寫完", error.userMessage)
            assertEquals("修改結果空白", (runCatching { edit(finished[provider] ?: "stop", "<think>a</think> ") }.exceptionOrNull() as EnhancementError).userMessage)
        }
    }

    @Test fun geminiAnswerInSeveralPartsIsComplete() = runTest {
        val body = """{"candidates":[{"finishReason":"STOP","content":{"parts":[{"thought":true,"text":"想"},{"text":"Hello "},{"text":"world"}]}}]}"""
        assertEquals("Hello world", TextEnhancementClient().edit("早安", "SYS", EnhancementProvider.GEMINI, "m", "test") { 200 to body })
    }

    @Test fun networkProblemsAreReportedInWords() = runTest {
        for ((thrown, message) in listOf(
            java.io.InterruptedIOException("timeout") to "修改逾時", java.io.IOException("reset") to "連線失敗",
        )) {
            val error = runCatching {
                TextEnhancementClient().edit("早安", "SYS", EnhancementProvider.GROQ, "m", "test") { throw thrown }
            }.exceptionOrNull() as EnhancementError
            assertEquals(message, error.userMessage)
        }
    }

    @Test fun recordRemembersItWasAnEdit() {
        val record = LocalRecord(rawText = "翻成英文", finalText = "Hello", wasEnhanced = true, recordMs = 1, transcribeMs = 1, enhanceMs = 1, isEdit = true)
        assertEquals(record, LocalRecord.fromJson(record.toJson()))
        val earlier = record.toJson().apply { remove("isEdit") }
        assertFalse(LocalRecord.fromJson(JSONObject(earlier.toString())).isEdit)
    }
}
