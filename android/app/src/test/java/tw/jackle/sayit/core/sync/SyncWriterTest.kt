package tw.jackle.sayit.core.sync

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tw.jackle.sayit.core.api.KeyValidationResult
import tw.jackle.sayit.core.storage.AppPreferences
import tw.jackle.sayit.core.sync.SaveState.*
import tw.jackle.sayit.core.text.EnhancementProvider
import tw.jackle.sayit.core.text.EnhancementProvider.*
import tw.jackle.sayit.ui.ScanPage
import tw.jackle.sayit.ui.SyncScan
import tw.jackle.sayit.ui.completionMessage
import tw.jackle.sayit.ui.otherServicesNote
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SyncWriterTest {
    @get:Rule val temp = TemporaryFolder()
    private val bundle = SyncBundle.parse("""
        {"v":2,"keys":{"groq":"mock_secret_g","openai":"mock_secret_o","gemini":"mock_secret_m"},
         "settings":{"uiLocale":"ja","theme":"dark","customPrompt":"private_prompt"},
         "vocab":[{"t":"語音","s":"ai","c":2,"w":1001,"wr":1,"r":["魚音"]}]}
    """.trimIndent())

    private inner class Fixture(val dir: File = temp.newFolder()) {
        val stored = mutableMapOf<EnhancementProvider, String>()
        val prefs = MemoryPreferences()
        val events = mutableListOf<String>()
        var revision = 0
        var fail: SyncStep? = null
        var validation: KeyValidationResult = KeyValidationResult.Verified
        var afterKey: (EnhancementProvider) -> Unit = {}
        val staged = File(dir, "desktop-vocab.json.tmp")
        val snapshot = File(dir, "desktop-vocab.json")
        val marker = File(dir, "sync-incomplete")
        val files = SyncFiles(dir) { descriptor ->
            val step = if (this == staged) SyncStep.Stage else SyncStep.Marker
            events += step.name
            checkSafeFiles()
            descriptor.sync()
            if (step == fail) error("fsync")
        }
        val writer = SyncWriter(
            files, AppPreferences(prefs.prefs),
            currentGroq = { stored[GROQ] },
            validate = {
                assertEquals(bundle.keys[GROQ], it)
                events += "validate"
                if (fail == SyncStep.Validation) KeyValidationResult.Failed("無效") else validation
            },
            saveKey = { provider, value ->
                events += provider.id
                stored[provider] = value
                afterKey(provider)
                if (fail == SyncStep.Keys && provider == OPENAI) error("KeyStore")
            },
            invalidateCache = { revision++ },
            refresh = { events += "refresh" },
        )

        init {
            prefs.commit = {
                events += "settings"
                fail != SyncStep.Settings
            }
        }

        fun checkSafeFiles() {
            dir.listFiles()!!.filter { it.isFile }.forEach { file ->
                val content = file.readText()
                for (secret in bundle.keys.values + listOf("private_prompt", "\"settings\"", "\"keys\"")) {
                    assertFalse(file.name, content.contains(secret))
                }
            }
        }
    }

    @Test fun stopsOnFirstFailureThenRewritesEverything() = runBlocking {
        val order = listOf("validate", "Stage", "Marker", "groq", "openai", "gemini", "settings")
        for ((step, count) in mapOf(
            SyncStep.Validation to 1, SyncStep.Stage to 2, SyncStep.Marker to 3,
            SyncStep.Keys to 5, SyncStep.Settings to 7, SyncStep.Vocabulary to 7,
        )) {
            val f = Fixture()
            f.fail = step
            if (step == SyncStep.Vocabulary) assertTrue(f.snapshot.mkdir())
            val out = f.writer.importBundle(bundle)
            assertEquals(step, out.failedStep)
            assertEquals(SyncRunState.Done(out), f.writer.runState.value)
            assertEquals(1, f.revision)
            assertEquals(order.take(count) + "refresh", f.events)
            val expected = when (step) {
                SyncStep.Keys -> listOf(Uncertain, NotRun, NotRun)
                SyncStep.Settings -> listOf(Saved, Uncertain, NotRun)
                SyncStep.Vocabulary -> listOf(Saved, Saved, Uncertain)
                else -> listOf(NotRun, NotRun, NotRun)
            }
            assertEquals(expected, listOf(out.keys, out.settings, out.vocabulary))
            assertEquals(if (count == 7) 3 else if (count == 5) 1 else 0, out.keyCount)
            assertEquals(if (step == SyncStep.Vocabulary) 3 else 0, out.settingsCount)
            assertEquals(0, out.vocabularyCount)
            if (step == SyncStep.Validation) assertEquals(KeyValidationResult.Failed("無效"), out.groq)
            if (step == SyncStep.Keys) {
                assertEquals(mapOf(GROQ to Saved, OPENAI to Uncertain, GEMINI to NotRun), out.keyStates)
                assertEquals("", out.otherServicesNote())
            }
            if (step == SyncStep.Settings) assertEquals("dark", f.prefs.values["appearance"])
            assertEquals(if (count >= 5) bundle.keys.keys else emptySet(), f.files.pendingServices.value)
            assertEquals(if (count >= 5) "groq\nopenai\ngemini" else null, f.marker.takeIf { it.exists() }?.readText())
            assertFalse(f.snapshot.isFile)
            assertEquals(count >= 2, f.staged.exists())
            f.checkSafeFiles()

            if (step == SyncStep.Vocabulary) assertTrue(f.snapshot.delete())
            f.fail = null
            f.events.clear()
            val retry = f.writer.importBundle(bundle)
            assertEquals(order.drop(if (count >= 5) 1 else 0) + "refresh", f.events)
            assertNull(retry.failedStep)
            assertEquals(2, f.revision)
            assertEquals(listOf(Saved, Saved, Saved), listOf(retry.keys, retry.settings, retry.vocabulary))
            assertEquals(listOf(3, 3, 1), listOf(retry.keyCount, retry.settingsCount, retry.vocabularyCount))
            assertEquals(bundle.keys, f.stored)
            assertEquals("private_prompt", f.prefs.values["custom_prompt"])
            assertEquals(bundle.vocab, readDesktopVocabulary(f.dir))
            assertEquals(listOf(f.snapshot), f.dir.listFiles()!!.toList())
            assertEquals(emptySet<EnhancementProvider>(), f.files.pendingServices.value)
            f.checkSafeFiles()
        }
    }

    @Test fun restartPreservesOmittedServicesAndLegacyNeverClears() = runBlocking {
        val before = Fixture()
        before.fail = SyncStep.Settings
        before.writer.importBundle(bundle)
        assertTrue(before.staged.exists())
        before.fail = SyncStep.Marker
        before.writer.importBundle(bundle.copy(keys = bundle.keys.filterKeys { it != GEMINI }))
        assertEquals(bundle.keys.keys, before.files.readMarker())
        val f = Fixture(before.dir)
        assertFalse(f.staged.exists())
        assertFalse(File(f.dir, "sync-incomplete.tmp").exists())
        assertEquals(bundle.keys.keys, f.files.pendingServices.value)
        assertTrue(f.stored.isEmpty())
        val legacy = SyncBundle(bundle.keys, null, null, isLegacy = true)
        f.writer.importBundle(legacy)
        assertEquals(bundle.keys.keys, f.files.readMarker())
        val onlyGroq = SyncBundle(mapOf(GROQ to bundle.keys.getValue(GROQ)), null, null)
        f.writer.importBundle(onlyGroq)
        assertEquals(setOf(OPENAI, GEMINI), f.files.readMarker())
        f.writer.keepPhoneKey(OPENAI)
        assertEquals(setOf(GEMINI), f.files.pendingServices.value)
        assertEquals(setOf(GEMINI), f.files.readMarker())
        f.writer.keepPhoneKey(GEMINI)
        assertFalse(f.marker.exists())
    }

    @Test fun unreadableMarkerClearsAfterFullSync() = runBlocking {
        val dir = temp.newFolder()
        File(dir, "sync-incomplete").writeText("")
        val f = Fixture(dir)
        assertNull(f.files.pendingServices.value)
        val full = bundle.copy(keys = bundle.keys + (ANTHROPIC to "mock_secret_a"))
        assertNull(f.writer.importBundle(full).failedStep)
        assertFalse(f.marker.exists())
        assertEquals(emptySet<EnhancementProvider>(), f.files.pendingServices.value)
    }

    @Test fun unknownMarkerKeepsUnresolvedServices() = runBlocking {
        val dir = temp.newFolder()
        val marker = File(dir, "sync-incomplete")
        marker.writeText("unknown")
        val f = Fixture(dir)
        assertNull(f.files.pendingServices.value)
        f.writer.keepPhoneKey(OPENAI)
        assertEquals(setOf(GROQ, GEMINI, ANTHROPIC), f.files.readMarker())
        marker.writeText("unknown")
        assertNull(f.writer.importBundle(bundle).failedStep)
        assertEquals(setOf(ANTHROPIC), f.files.readMarker())
    }

    @Test fun finalUpdateFailureRemainsVisible() = runBlocking {
        val f = Fixture()
        f.files.writeMarker(setOf(ANTHROPIC))
        f.afterKey = { f.fail = SyncStep.Marker }
        val result = f.writer.importBundle(bundle)
        assertEquals(SyncStep.Finish, result.failedStep)
        assertEquals(Saved, result.vocabulary)
        assertEquals(EnhancementProvider.entries.toSet(), f.files.readMarker())
        assertEquals("refresh", f.events.last())
    }

    @Test fun omittedVersusEmptyAndRateLimit() = runBlocking {
        val f = Fixture()
        f.validation = KeyValidationResult.SavedUnverified("429")
        val saved = f.writer.importBundle(bundle)
        assertEquals(f.validation, saved.groq)
        assertEquals("已帶入金鑰 3 把\nGroq 暫時無法驗證（429）。金鑰已儲存但未驗證。\n另外帶入：OpenAI、Google Gemini", saved.completionMessage())
        val onlyGroq = SyncBundle(mapOf(GROQ to bundle.keys.getValue(GROQ)), null, null)
        val skipped = f.writer.importBundle(onlyGroq)
        assertNull(skipped.groq)
        assertEquals("已帶入金鑰 1 把", skipped.completionMessage())
        assertEquals(bundle.keys, f.stored)
        assertEquals(NotRun, skipped.settings)
        assertEquals(NotRun, skipped.vocabulary)
        assertEquals(bundle.vocab, readDesktopVocabulary(f.dir))
        val badPair = SyncBundle.parse("""{"v":2,"keys":{"groq":"mock_secret_g"},"vocab":[],
            "settings":{"llmProvider":"groq","llmModel":"gpt-6-luna"}}""")
        val cleared = f.writer.importBundle(badPair)
        assertTrue(cleared.invalidModel)
        assertEquals(NotRun, cleared.settings)
        assertEquals(1, f.prefs.commits)
        assertEquals(Saved, cleared.vocabulary)
        assertEquals(0, cleared.vocabularyCount)
        assertTrue(readDesktopVocabulary(f.dir).isEmpty())
    }

    @Test fun failedDismissalDoesNotDisableRetry() = runBlocking {
        val f = Fixture()
        f.files.writeMarker(setOf(GROQ, OPENAI))
        f.fail = SyncStep.Marker
        assertTrue(runCatching { f.writer.keepPhoneKey(OPENAI) }.isFailure)
        assertEquals(setOf(GROQ, OPENAI), f.files.readMarker())
        f.fail = null
        assertNull(f.writer.importBundle(bundle).failedStep)
        assertFalse(f.marker.exists())
    }

    @Test fun legacyDoesNotTouchAnUnreadableMarker() = runBlocking {
        val dir = temp.newFolder()
        val marker = File(dir, "sync-incomplete")
        marker.writeText("")
        val f = Fixture(dir)
        val result = f.writer.importBundle(SyncBundle(bundle.keys, null, null, isLegacy = true))
        assertNull(result.failedStep)
        assertEquals("", marker.readText())
        assertEquals("已帶入金鑰 3 把\nGroq 金鑰已通過驗證。\n另外帶入：OpenAI、Google Gemini", result.completionMessage())
    }

    @Test fun directorySyncFollowsBothRenamesEvenWhenUnsupported() {
        val dir = temp.newFolder()
        val published = mutableListOf<List<String>>()
        val files = SyncFiles(dir, syncDirectory = {
            assertEquals(dir, it)
            published += it.list()!!.sorted()
            throw UnsupportedOperationException()
        })
        files.writeMarker(setOf(GROQ))
        files.stage(emptyList())
        files.publish()
        assertEquals(listOf(listOf("sync-incomplete"), listOf("desktop-vocab.json", "sync-incomplete")), published)
    }

    @Test fun failedMarkerRenameCannotPublishPendingList() {
        val dir = temp.newFolder()
        val marker = File(dir, "sync-incomplete")
        val files = SyncFiles(dir) {
            it.sync()
            assertTrue(marker.mkdir())
        }
        assertThrows(IllegalStateException::class.java) { files.writeMarker(setOf(GROQ)) }
        assertEquals(emptySet<EnhancementProvider>(), files.pendingServices.value)
    }

    @Test fun rescanAndKeepPhoneKeyWaitForActiveSync() = runBlocking {
        val f = Fixture()
        assertEquals(SyncRunState.Idle, f.writer.runState.value)
        f.writer.importBundle(bundle)
        f.files.writeMarker(setOf(ANTHROPIC))
        val first = CompletableDeferred<Unit>()
        val resume = CountDownLatch(1)
        f.afterKey = {
            if (it == GROQ && first.complete(Unit)) check(resume.await(5, TimeUnit.SECONDS))
        }
        val active = async { f.writer.importBundle(bundle) }
        withTimeout(5000) { first.await() }
        f.writer.clearResult()
        assertEquals(SyncRunState.Running, f.writer.runState.value)
        assertEquals(ScanPage.Writing, SyncScan(true, true, 0, null).pageFor(f.writer.runState.value))
        val keep = async { f.writer.keepPhoneKey(ANTHROPIC) }
        val rescan = async { f.writer.importBundle(bundle) }
        try {
            assertNull(withTimeoutOrNull(200) { keep.await() })
            assertNull(withTimeoutOrNull(200) { rescan.await() })
        } finally {
            resume.countDown()
        }
        assertNull(active.await().failedStep)
        keep.await()
        val result = rescan.await()
        assertNull(result.failedStep)
        assertEquals(SyncRunState.Done(result), f.writer.runState.value)
        val rebuilt = SyncScan(true, true, 0, null)
        assertEquals(ScanPage.Result, rebuilt.pageFor(f.writer.runState.value))
        f.writer.clearResult()
        assertEquals(SyncRunState.Idle, f.writer.runState.value)
        assertEquals(ScanPage.Scanning, rebuilt.pageFor(f.writer.runState.value))
        assertFalse(f.marker.exists())
    }

    @Test fun cancellingCallerAfterFirstKeyDoesNotCancelWritesOrRefresh() = runBlocking {
        for (fail in listOf(null, SyncStep.Keys)) {
            val f = Fixture()
            f.fail = fail
            val first = CompletableDeferred<Unit>()
            val resume = CountDownLatch(1)
            f.afterKey = {
                if (it == GROQ) {
                    first.complete(Unit)
                    check(resume.await(5, TimeUnit.SECONDS))
                }
            }
            val caller = launch { f.writer.importBundle(bundle) }
            withTimeout(5000) { first.await() }
            caller.cancelAndJoin()
            resume.countDown()
            val result = withTimeout(5000) {
                f.writer.runState.filterIsInstance<SyncRunState.Done>().first().result
            }
            assertEquals(fail, result.failedStep)
            assertEquals("refresh", f.events.last())
            assertEquals(fail == null, f.snapshot.exists())
            assertEquals(fail != null, f.marker.exists())
        }
    }
}
