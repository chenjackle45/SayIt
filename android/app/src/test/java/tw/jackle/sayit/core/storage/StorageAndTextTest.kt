package tw.jackle.sayit.core.storage

import android.content.ContextWrapper
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tw.jackle.sayit.core.sync.MemoryPreferences
import tw.jackle.sayit.core.text.EnhancementProvider
import java.io.File

class StorageAndTextTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test fun malformedManualKeysStopBeforeEncryption() {
        val data = MemoryPreferences()
        val vault = KeyStoreVault(object : ContextWrapper(null) {
            override fun getApplicationContext() = this
            override fun getSharedPreferences(name: String, mode: Int) = data.prefs
        })
        for (provider in EnhancementProvider.entries) {
            val failure = runCatching { vault.saveKey(provider, " test\u200B ") }.exceptionOrNull()
            assertEquals("金鑰格式不對，請重新複製", failure?.message)
        }
        assertEquals(0, data.edits)
        assertEquals(0, vault.revision)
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

        // 重新整理只更新還在的記錄；刪掉後才回來的結果不能讓它復活
        val renewed = recent.copy(finalText = "重新整理後")
        assertTrue(store.update(renewed, RecordRetention.FOREVER))
        assertEquals(listOf(renewed, old), store.list(RecordRetention.FOREVER))
        store.delete(recent.id)
        assertFalse(store.update(renewed, RecordRetention.FOREVER))
        // 等待整理時跨過保留期限，檔案還沒清掉也不能寫回
        assertFalse(store.update(old.copy(finalText = "太晚回來"), RecordRetention.SEVEN_DAYS))
        assertEquals(listOf(old), store.list(RecordRetention.FOREVER))

        // 寫回和刪除同時發生：不論誰先，刪除後都不能復活
        repeat(300) {
            store.append(recent, savesRecords = true, retention = RecordRetention.FOREVER)
            val update = kotlin.concurrent.thread { store.update(renewed, RecordRetention.FOREVER) }
            store.delete(recent.id)
            update.join()
            assertEquals(null, store.find(recent.id, RecordRetention.FOREVER))
        }

        // Delete all also removes pending recordings
        val recDir = File(base, "recordings").apply { mkdirs() }
        val pcm = File(recDir, "pending.pcm").apply { writeBytes(ByteArray(100)) }
        val floating = File(base, "recordings-floating").apply { mkdirs() }
        File(floating, "pending.pcm").writeBytes(ByteArray(100))
        File(floating, "pending.multipart").writeBytes(ByteArray(100))
        store.deleteAll()
        assertTrue(floating.listFiles()!!.isEmpty())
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
        assertTrue(store2.merged().buildWhisperPrompt().contains("Tauri v2"))
    }

    private fun vocabFixture(name: String): String {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").canonicalFile
        while (dir != null) {
            val candidate = File(dir, "tests/fixtures/vocab/$name")
            if (candidate.exists()) return candidate.readText(Charsets.UTF_8)
            dir = dir.parentFile
        }
        throw AssertionError("找不到共用素材 tests/fixtures/vocab/$name")
    }

    @Test
    fun exportMatchesSharedAndroidFixture() {
        val store = VocabularyStore(File(tempFolder.newFolder("vocab-fx"), "vocabulary.json"))
        store.add("SayIt")
        store.add("Tauri v2")
        val exported = JSONObject(store.exportDesktopJson(java.time.Instant.parse("2026-12-14T00:00:00Z")))
        val fixture = JSONObject(vocabFixture("android-export.json"))
        for (key in listOf("format", "version", "exportedAt")) {
            assertEquals(key, fixture.get(key).toString(), exported.get(key).toString())
        }
        assertFalse("匯出不可再用舊鍵 entries", exported.has("entries"))
        val a = exported.getJSONArray("terms")
        val b = fixture.getJSONArray("terms")
        assertEquals(b.length(), a.length())
        for (i in 0 until b.length()) {
            for (key in listOf("term", "source", "weight")) {
                assertEquals("terms[$i].$key", b.getJSONObject(i).get(key).toString(), a.getJSONObject(i).get(key).toString())
            }
        }
    }

    @Test
    fun importsDesktopProducedTerms() {
        val store = VocabularyStore(File(tempFolder.newFolder("vocab-desktop"), "vocabulary.json"))
        val result = store.importDesktopJson(vocabFixture("desktop-export.json"))
        assertEquals(2, result.added)
        val byTerm = store.list().associateBy { it.term }
        assertEquals(VocabularySource.MANUAL, byTerm.getValue("Groq").source)
        assertEquals(30, byTerm.getValue("Groq").weight)
        assertEquals(VocabularySource.AI, byTerm.getValue("Tauri").source)
        assertEquals(12, byTerm.getValue("Tauri").weight)
    }

    @Test
    fun importsLegacyEntriesFileFromEarlyAndroidBuild() {
        val store = VocabularyStore(File(tempFolder.newFolder("vocab-legacy"), "vocabulary.json"))
        val legacy = """{"format":"sayit-dictionary","version":1,"exportedAt":"2026-12-09T00:00:00Z",
            "entries":[{"term":"Jetpack","source":"manual","weight":3}]}"""
        assertEquals(1, store.importDesktopJson(legacy).added)
        assertEquals(3, store.list().single().weight)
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
