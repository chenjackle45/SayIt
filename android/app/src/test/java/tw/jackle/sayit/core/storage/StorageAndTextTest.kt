package tw.jackle.sayit.core.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tw.jackle.sayit.core.text.EnhancementProvider
import tw.jackle.sayit.core.text.PreviousWordDeletion
import java.io.File

class StorageAndTextTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun previousWordDeletionMatchesIosRules() {
        assertEquals(0, PreviousWordDeletion.utf16DeleteCount(null))
        assertEquals(0, PreviousWordDeletion.utf16DeleteCount(""))
        assertEquals(5, PreviousWordDeletion.utf16DeleteCount("hello world"))
        assertEquals(3, PreviousWordDeletion.utf16DeleteCount("abc   "))
        assertEquals(1, PreviousWordDeletion.utf16DeleteCount("今天天氣"))
        assertEquals(1, PreviousWordDeletion.utf16DeleteCount("test_"))
        assertEquals(2, PreviousWordDeletion.utf16DeleteCount("好😀")) // surrogate pair
    }

    @Test
    fun consentCodecTracksEachProviderIndependently() {
        var raw = ""
        assertNull(ConsentCodec.hasAgreed(EnhancementProvider.GROQ, raw))

        raw = ConsentCodec.record(raw, EnhancementProvider.GROQ, true)
        assertEquals(true, ConsentCodec.hasAgreed(EnhancementProvider.GROQ, raw))
        assertNull(ConsentCodec.hasAgreed(EnhancementProvider.OPENAI, raw))

        raw = ConsentCodec.record(raw, EnhancementProvider.OPENAI, false)
        assertEquals(true, ConsentCodec.hasAgreed(EnhancementProvider.GROQ, raw))
        assertEquals(false, ConsentCodec.hasAgreed(EnhancementProvider.OPENAI, raw))
        assertTrue(ConsentCodec.hasAnyAgreed(raw))

        // Decline wins if both ever appear
        assertEquals(false, ConsentCodec.hasAgreed(EnhancementProvider.GROQ, "groq,declined:groq"))
    }

    @Test
    fun localRecordStorePersistsFiltersRetentionAndCalculatesStats() {
        val base = tempFolder.newFolder("records-base")
        val now = 1_760_000_000_000L
        val store = LocalRecordStore(base, nowMs = { now })

        val recent = LocalRecord(
            id = "r1",
            createdAtMs = now - 1_000L,
            rawText = "這是一段二十個字左右的測試語音輸入內容喔",
            finalText = "這是一段二十個字左右的測試語音輸入內容。",
            wasEnhanced = true,
            recordMs = 4_000L,
            transcribeMs = 800L,
            enhanceMs = 500L,
        )
        val old = LocalRecord(
            id = "r2",
            createdAtMs = now - 10L * 86_400_000L,
            rawText = "十天前說的話",
            finalText = null,
            wasEnhanced = false,
            recordMs = 2_000L,
            transcribeMs = 600L,
            enhanceMs = null,
        )

        assertTrue(store.append(old, savesRecords = true, retention = RecordRetention.FOREVER))
        assertTrue(store.append(recent, savesRecords = true, retention = RecordRetention.FOREVER))
        assertEquals(2, store.list(RecordRetention.FOREVER).size)

        // 7-day retention excludes 10-day-old record
        val sevenDayList = store.list(RecordRetention.SEVEN_DAYS)
        assertEquals(1, sevenDayList.size)
        assertEquals("r1", sevenDayList.first().id)

        val stats = store.statistics(RecordRetention.SEVEN_DAYS)
        assertEquals(1, stats.count)
        assertEquals(20, stats.characters)
        assertTrue(stats.savedMs > 0L)

        // Delete all also removes pending recordings
        val recDir = File(base, "recordings").apply { mkdirs() }
        val pcm = File(recDir, "pending.pcm").apply { writeBytes(ByteArray(100)) }
        store.deleteAll()
        assertEquals(0, store.list(RecordRetention.FOREVER).size)
        assertFalse(pcm.exists())
    }

    @Test
    fun vocabularyStoreDeduplicatesAndRoundTripsDesktopJson() {
        val file = File(tempFolder.newFolder("vocab"), "vocabulary.json")
        val store = VocabularyStore(file)

        assertTrue(store.add("SayIt"))
        assertFalse("Case-insensitive duplicate should be rejected", store.add("sayit"))
        assertTrue(store.add("  Tauri   v2 "))

        val exported = store.exportDesktopJson()
        val file2 = File(tempFolder.newFolder("vocab2"), "vocabulary.json")
        val store2 = VocabularyStore(file2)
        store2.add("sayit") // pre-existing duplicate

        val imported = store2.importDesktopJson(exported)
        assertEquals(1, imported.added)
        assertEquals(1, imported.skippedDuplicates)
        assertEquals(2, store2.list().size)
        assertTrue(store2.buildWhisperPrompt().contains("Tauri v2"))
    }

    @Test
    fun environmentIssuePriorityOrder() {
        assertEquals(
            EnvironmentIssue.MICROPHONE_DENIED,
            ImeEnvironmentHelper.firstIssue(false, KeyReadResult.NotFound, false),
        )
        assertEquals(
            EnvironmentIssue.KEY_MISSING,
            ImeEnvironmentHelper.firstIssue(true, KeyReadResult.NotFound, false),
        )
        assertEquals(
            EnvironmentIssue.KEY_READ_FAILED,
            ImeEnvironmentHelper.firstIssue(true, KeyReadResult.Failure("err"), false),
        )
        assertEquals(
            EnvironmentIssue.OFFLINE,
            ImeEnvironmentHelper.firstIssue(true, KeyReadResult.Present("gsk_1"), false),
        )
        assertNull(
            ImeEnvironmentHelper.firstIssue(true, KeyReadResult.Present("gsk_1"), true),
        )
    }
}
