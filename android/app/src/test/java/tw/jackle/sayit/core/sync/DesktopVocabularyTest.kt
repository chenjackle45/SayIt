package tw.jackle.sayit.core.sync

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tw.jackle.sayit.core.storage.MergedVocabulary
import tw.jackle.sayit.core.storage.VocabularyEntry
import tw.jackle.sayit.core.storage.VocabularySource
import tw.jackle.sayit.core.storage.VocabularyStore
import java.io.File
import java.io.IOException

class DesktopVocabularyTest {
    @get:Rule val temp = TemporaryFolder()

    private fun term(name: String, rank: Int?) = SyncBundle.Term(name, 1001, "ai", 3, rank, listOf("配對"))

    @Test fun mergeDoesNotRewriteLocalOrLoseReplacements() {
        val file = temp.newFile("vocabulary.json")
        val store = VocabularyStore(file)
        store.add("SayIt", VocabularySource.AI, 777)
        store.add("手機")
        store.add("輕", VocabularySource.AI, 1)
        store.importDesktopJson("""{"format":"sayit-dictionary","version":1,"terms":[
            {"term":"匯入","source":"manual","weight":999}]}""")
        val original = file.readBytes()
        assertTrue(store.merged().desktop.isEmpty())
        val files = SyncFiles(temp.root)
        val desktop = listOf(term("先", 8), term("SAYIT", null), term("後", 1), term("同分", 1))
        repeat(2) {
            files.stage(desktop)
            files.publish()
            val merged = store.merged()
            assertEquals(desktop, merged.desktop)
            assertEquals(listOf("先", "SAYIT", "後", "同分", "匯入", "手機", "輕"), merged.prioritizedTerms())
            assertEquals("Important Vocabulary: 輕, 手機, 匯入, 先, 同分, 後", merged.buildWhisperPrompt())
        }
        files.stage(emptyList())
        files.publish()
        val restored = store.merged()
        assertEquals(VocabularyEntry("SayIt", VocabularySource.AI, 777), restored.local[2])
        assertEquals("Important Vocabulary: 輕, SayIt, 手機, 匯入", restored.buildWhisperPrompt())
        assertArrayEquals(original, file.readBytes())
    }

    @Test fun badSnapshotIsNeverTreatedAsEmpty() {
        val snapshot = temp.newFile("desktop-vocab.json")
        val store = VocabularyStore(File(temp.root, "vocabulary.json"))
        for (bad in listOf("", "{}", """{"vocab":{}}""", """{"vocab":[]}x""",
            """{"vocab":[{"t":"A","s":"ai","c":0,"w":1,"r":[]}]}""")) {
            snapshot.writeText(bad)
            assertEquals("電腦詞庫讀取失敗，請重新同步", assertThrows(IOException::class.java) { store.merged() }.message)
        }
        snapshot.writeBytes("""{"vocab":[{"t":"""".toByteArray() + byteArrayOf(-1) +
            """","s":"ai","c":0,"w":1,"wr":1,"r":[]}]}""".toByteArray())
        assertThrows(IOException::class.java) { store.merged() }
    }

    @Test fun whisperLimitsIncludePrefixAndSeparatorsAndSkipOversizedTerms() {
        val prefix = "Important Vocabulary: "
        val local = listOf(VocabularyEntry("手機"))
        val many = MergedVocabulary(List(81) { term("word$it", it) }, local)
        assertEquals(List(80) { "word$it" }, many.prioritizedTerms())
        assertEquals((49 downTo 0).joinToString(", ", prefix) { "word$it" }, many.buildWhisperPrompt())
        val long = "語".repeat(288) + "AB"
        val terms = listOf(term("語".repeat(300), 1), term(long, 2), term("擠不下的", 3))
        val prompt = MergedVocabulary(terms, local).buildWhisperPrompt()
        assertEquals(prefix + "手機, " + long, prompt)
        assertEquals(896, prompt.toByteArray().size)
        assertEquals(prefix + long, MergedVocabulary(terms, listOf(VocabularyEntry("手機a"))).buildWhisperPrompt())
        assertEquals("", MergedVocabulary(emptyList(), emptyList()).buildWhisperPrompt())
    }
}
