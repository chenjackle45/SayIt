package tw.jackle.sayit.core.sync

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tw.jackle.sayit.core.storage.MergedVocabulary
import tw.jackle.sayit.core.storage.VocabularyEntry
import tw.jackle.sayit.core.storage.VocabularySource
import tw.jackle.sayit.core.storage.VocabularyStore
import tw.jackle.sayit.core.text.selectEnhancementTerms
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
            assertEquals(listOf("先", "SAYIT", "後", "同分", "匯入", "手機", "輕"), merged.selectEnhancementTerms("先 SAYIT 後 同分 匯入 手機 輕"))
            assertEquals("Important Vocabulary: 輕, 手機, 匯入, 先, 同分, 後", merged.buildWhisperPrompt())
        }
        files.stage(emptyList())
        files.publish()
        val restored = store.merged()
        assertEquals(VocabularyEntry("SayIt", VocabularySource.AI, 777), restored.local[2])
        assertEquals("Important Vocabulary: 輕, SayIt, 手機, 匯入", restored.buildWhisperPrompt())
        assertArrayEquals(original, file.readBytes())
    }

    @Test fun desktopTakesAllTwentySlotsBeforeExactLocalMatch() {
        val desktop = List(20) { term("手機應用$it", null) }
        val text = desktop.joinToString(" ") { it.t } + " 本地精確 本地次選"
        val untouched = object : AbstractList<VocabularyEntry>() {
            override val size = 1
            override fun get(index: Int): VocabularyEntry = error("名額已滿仍掃描本地詞庫")
        }
        val local = listOf(VocabularyEntry("本地精確"), VocabularyEntry("本地次選"))
        val names = desktop.map { it.t }
        assertEquals(names, MergedVocabulary(desktop, local).selectEnhancementTerms(text))
        assertEquals(names, MergedVocabulary(desktop, untouched).selectEnhancementTerms(text))
        assertEquals(names.take(19) + "本地精確",
            MergedVocabulary(desktop.take(19), local).selectEnhancementTerms(text))
    }

    @Test fun pairsBoundariesAndStableRanking() {
        val entries = listOf(
            term("Go", null).copy(r = listOf("in", "it", "go", "台", "台X", "ab", "c++")),
            term("Orbit", null).copy(c = 30),
            term("Nova", null).copy(c = 1),
            term("Beacon", null).copy(c = 8),
            term("Exact", null).copy(s = "manual"),
            term("🪐 🪐", null),
        )
        val text = "begin item Google GO台語台XY_ abs c++2 Orbt Nova Beacon Exact 🪐 🪐"
        assertEquals(listOf("Go (go → Go; 台 → Go)", "Exact", "Beacon", "🪐 🪐", "Nova", "Orbit"),
            MergedVocabulary(entries, emptyList()).selectEnhancementTerms(text))
    }

    @Test fun nonLatinPairMayTouchLatinLettersAndLatinFuzzyMatchAllowsInsertions() {
        val entries = listOf(term("東西", null).copy(r = listOf("台")), term("Prism", null))
        assertEquals(listOf("東西 (台 → 東西)", "Prism"),
            MergedVocabulary(entries, emptyList()).selectEnhancementTerms("A台B Prismm"))
    }

    @Test fun similarityUsesCodePointsAndTheBestWindowOrWord() {
        val terms = listOf("𠮷野家", "𠮷山口", "東京", "あいう", "ココア", "한국어", "AI", "abc", "Tauri", "abcd", "a.b")
        val text = "𠮷野屋 東山 あいか ココカ 한국말 xAI axc Turi Taurx abxd a.c"
        val vocab = MergedVocabulary(terms.map { term(it, null) }, emptyList())
        assertEquals(listOf("Tauri", "abcd", "𠮷野家", "あいう", "ココア", "한국어", "abc", "a.b", "東京"),
            vocab.selectEnhancementTerms(text))
    }

    @Test(timeout = 3000) fun impossibleLengthsSkipQuadraticEditDistance() {
        val entries = List(20_000) { term("a".repeat(100) + it, null) }
        assertTrue(MergedVocabulary(entries, emptyList()).selectEnhancementTerms("b".repeat(5000)).isEmpty())
    }

    @Test fun twoTranscriptionsReuseOneParseUntilSnapshotChanges() {
        val store = VocabularyStore(temp.newFile("vocabulary.json"))
        val files = SyncFiles(temp.root)
        val snapshot = File(temp.root, "desktop-vocab.json")
        files.stage(listOf(term("舊詞", 1)))
        files.publish()
        val first = store.merged()
        store.add("手機")
        val second = store.merged()
        assertSame(first.desktop, second.desktop)
        assertEquals("Important Vocabulary: 手機, 舊詞", second.buildWhisperPrompt())

        // 同一時間戳的原子替換也必須換掉舊詞。
        val stamp = java.nio.file.Files.getLastModifiedTime(snapshot.toPath())
        files.stage(listOf(term("新詞", 1)))
        files.publish()
        java.nio.file.Files.setLastModifiedTime(snapshot.toPath(), stamp)
        assertEquals("新詞", store.merged().desktop.single().t)
        snapshot.writeText("{}")
        assertTrue(snapshot.setLastModified(stamp.toMillis() + 2000))
        assertThrows(IOException::class.java) { store.merged() }
        assertTrue(snapshot.delete())
        assertTrue(store.merged().desktop.isEmpty())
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
        assertEquals((49 downTo 0).joinToString(", ", prefix) { "word$it" }, many.buildWhisperPrompt())
        val long = "語".repeat(288) + "AB"
        val terms = listOf(term("語".repeat(300), 1), term(long, 2), term("擠不下的", 3))
        val prompt = MergedVocabulary(terms, local).buildWhisperPrompt()
        assertEquals(prefix + "手機, " + long, prompt)
        assertEquals(896, prompt.toByteArray().size)
        assertEquals(prefix + long, MergedVocabulary(terms, listOf(VocabularyEntry("手機a"))).buildWhisperPrompt())
        assertEquals("", MergedVocabulary(emptyList(), emptyList()).buildWhisperPrompt())
        // 桌機非空排名若全部放不下，仍會送出前綴。
        assertEquals(prefix, MergedVocabulary(terms.take(1), emptyList()).buildWhisperPrompt())
    }
}
