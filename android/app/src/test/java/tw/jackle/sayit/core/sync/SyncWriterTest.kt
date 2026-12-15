package tw.jackle.sayit.core.sync

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.StandardTestDispatcher
import org.json.JSONObject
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
import tw.jackle.sayit.ui.SyncSession
import tw.jackle.sayit.ui.completionMessage
import tw.jackle.sayit.ui.keepPhoneKeyWithFeedback
import tw.jackle.sayit.ui.otherServicesNote
import tw.jackle.sayit.ui.syncReminderText
import java.io.File
import java.io.IOException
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
        var throwOnRefresh = false
        var throwOnInvalidate = false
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
            if (step == fail) throw IOException("fsync")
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
            invalidateCache = {
                revision++
                if (throwOnInvalidate) error("invalidate")
            },
            refresh = {
                events += "refresh"
                if (throwOnRefresh) error("refresh")
            },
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

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun newSessionDiscardsQueuedAndLateCameraFrames() {
        val main = StandardTestDispatcher()
        Dispatchers.setMain(main)
        try {
            val f = Fixture()
            val session = SyncSession(f.writer) { SyncScan(true, true, 0, null) }
            val vector = JSONObject(javaClass.getResource("/sync-v2/vector-multi.json")!!.readText())
            val frames = List(vector.getInt("n")) { vector.getJSONArray("slices").getString(it) }
            session.start()
            val first = session.scan!!
            session.receive(first, vector.getString("header"))
            frames.forEach { session.receive(first, it) }
            assertEquals(frames.size, first.received)
            val queued = session.viewModelScope.coroutineContext.job.children.single()
            session.start()
            assertTrue(queued.isCancelled)
            main.scheduler.advanceUntilIdle()
            session.receive(first, "SAYITKEYS1:eyJncm9xIjoidGVzdCJ9")
            assertEquals(ScanPage.Scanning, first.page)
            assertEquals(0, session.scan!!.received)
            assertTrue(f.events.isEmpty())
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test fun sessionRetainsImportUntilDoneThenDropsPreviousResult() = runBlocking {
        val f = Fixture()
        val session = SyncSession(f.writer) { SyncScan(true, true, 0, null) }
        session.start()
        val first = session.scan!!
        session.start()
        val current = session.scan!!
        assertNotSame(first, current)
        current.page = ScanPage.Verifying
        session.close { fail("驗證中不能切換到手動貼上") }
        assertSame(current, session.scan)
        val saving = CompletableDeferred<Unit>()
        val resume = CountDownLatch(1)
        f.afterKey = {
            saving.complete(Unit)
            check(resume.await(5, TimeUnit.SECONDS))
        }
        val job = async { f.writer.importBundle(bundle) }
        withTimeout(5000) { saving.await() }
        try {
            session.start()
            assertSame(current, session.scan)
            session.close { fail("寫入中不能切換到手動貼上") }
            assertSame(current, session.scan)
        } finally {
            resume.countDown()
        }
        assertNull(job.await().failedStep)
        session.start()
        assertNotSame(current, session.scan)
        assertEquals(SyncRunState.Idle, f.writer.runState.value)
        var openedManual = false
        session.close { openedManual = true }
        assertTrue(openedManual)
        assertNull(session.scan)
    }

    @Test fun trimBeforeSyncValidationAndStorage() = runBlocking {
        val f = Fixture()
        f.writer.importBundle(bundle.copy(keys = bundle.keys.mapValues { "  " + it.value + "  " }))
        assertEquals(bundle.keys, f.stored)
    }

    @Test fun malformedKeyStopsBeforeValidationOrWrites() = runBlocking {
        for (provider in listOf(GROQ, OPENAI)) {
            val f = Fixture()
            val invalid = bundle.copy(keys = bundle.keys + (provider to "test\u200B"))
            val result = f.writer.importBundle(invalid)
            assertEquals(SyncStep.KeyFormat, result.failedStep)
            assertTrue(result.completionMessage(false).contains("金鑰格式不對，請重新複製"))
            assertEquals(listOf("refresh"), f.events)
            assertTrue(f.stored.isEmpty())
        }
    }

    @Test fun refreshFailureStillPublishesDone() = runBlocking {
        for (failure in listOf(null, SyncStep.Keys)) {
            val f = Fixture()
            f.throwOnInvalidate = failure != null
            f.throwOnRefresh = true
            f.fail = failure
            val result = f.writer.importBundle(bundle)
            assertEquals(failure, result.failedStep)
            assertEquals(1, f.revision)
            assertEquals("refresh", f.events.last())
            assertEquals(SyncRunState.Done(result), f.writer.runState.value)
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
            val message = out.completionMessage(false)
            if (step == SyncStep.Validation) {
                assertEquals("無效\n這次沒有儲存任何資料。請在電腦確認金鑰後，再重新掃碼。", message)
            } else {
                val detail = when (step) {
                    SyncStep.Keys -> "金鑰結果不確定；設定沒執行；詞庫沒執行"
                    SyncStep.Settings -> "金鑰已保存；設定結果不確定；詞庫沒執行"
                    SyncStep.Vocabulary -> "金鑰已保存；設定已保存；詞庫結果不確定"
                    else -> "金鑰沒執行；設定沒執行；詞庫沒執行"
                }
                assertEquals("同步沒有完成：$detail。請重新掃碼同步一次。", message.substringBefore('\n'))
            }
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
            assertEquals(bundle.vocab, DesktopVocabularySnapshot(f.dir).read())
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
        assertEquals("上次同步沒有完成，請重新掃碼\nOpenAI、Google Gemini", syncReminderText(f.files.pendingServices.value))
        f.writer.keepPhoneKey(OPENAI)
        assertEquals("上次同步沒有完成，請重新掃碼\nGoogle Gemini", syncReminderText(f.files.pendingServices.value))
        assertEquals(setOf(GEMINI), f.files.pendingServices.value)
        assertEquals(setOf(GEMINI), f.files.readMarker())
        f.writer.keepPhoneKey(GEMINI)
        assertNull(syncReminderText(f.files.pendingServices.value))
        assertFalse(f.marker.exists())
    }

    @Test fun unreadableMarkerClearsAfterFullSync() = runBlocking {
        val dir = temp.newFolder()
        File(dir, "sync-incomplete").writeText("")
        val f = Fixture(dir)
        assertNull(f.files.pendingServices.value)
        assertEquals("上次同步沒有完成，請重新掃碼\n無法讀取未完成的服務清單", syncReminderText(f.files.pendingServices.value))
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
        assertTrue(result.completionMessage(true).startsWith("同步沒有完成：金鑰已保存；設定已保存；詞庫已保存。請重新掃碼同步一次。"))
        assertEquals(Saved, result.vocabulary)
        assertEquals(EnhancementProvider.entries.toSet(), f.files.readMarker())
        assertEquals("refresh", f.events.last())
    }

    @Test fun rateLimitOnlyReportsSavedAfterGroqWrite() = runBlocking {
        for (provider in listOf(GROQ, OPENAI)) {
            val f = Fixture()
            f.validation = KeyValidationResult.SavedUnverified("429")
            f.afterKey = { if (it == provider) error("KeyStore") }
            val result = f.writer.importBundle(bundle)
            assertEquals(provider == OPENAI, result.completionMessage(false).contains("已儲存但未驗證"))
        }
    }

    @Test fun incompatibleSettingsAreNamedAndOnlyValidFieldsOverwrite() = runBlocking {
        val f = Fixture()
        val prefs = AppPreferences(f.prefs.prefs)
        prefs.saveSyncedSettings(SyncBundle.parse("""{"v":2,"keys":{"groq":"test"},"settings":{
            "uiLocale":"ko","whisperModel":"whisper-large-v3-turbo","transcriptionLocale":"ja",
            "promptMode":"active","theme":"dark"}}""").settings!!)
        val before = f.prefs.values.toMap()
        val result = f.writer.importBundle(SyncBundle.parse("""{"v":2,"keys":{"groq":"mock_secret_g"},
            "settings":{"uiLocale":"yue","whisperModel":"new","transcriptionLocale":"fr",
            "promptMode":"other","theme":"future","customPrompt":"保留"}}"""))
        assertEquals(before + ("custom_prompt" to "保留"), f.prefs.values)
        assertEquals("已更新：設定 1 項、詞庫 0 筆\n介面語言、轉錄模型、轉錄語言、整理模式、外觀不相容，保留手機原本的設定" +
            "\nGroq 金鑰已通過驗證。", result.completionMessage(true))
    }

    @Test fun omittedVersusEmptyAndRateLimit() = runBlocking {
        val f = Fixture()
        f.validation = KeyValidationResult.SavedUnverified("429")
        val saved = f.writer.importBundle(bundle)
        assertEquals(f.validation, saved.groq)
        assertEquals("已更新：設定 3 項、詞庫 1 筆", saved.completionMessage(true).substringBefore('\n'))
        assertEquals("已同步：金鑰 3 把、設定 3 項、詞庫 1 筆\nGroq 暫時無法驗證（429）。金鑰已儲存但未驗證。", saved.completionMessage(false))
        val onlyGroq = SyncBundle(mapOf(GROQ to bundle.keys.getValue(GROQ)), null, null)
        val skipped = f.writer.importBundle(onlyGroq)
        assertNull(skipped.groq)
        assertEquals("已同步：金鑰 1 把、設定 0 項、詞庫 0 筆", skipped.completionMessage(false))
        assertEquals(bundle.keys, f.stored)
        assertEquals(NotRun, skipped.settings)
        assertEquals(NotRun, skipped.vocabulary)
        assertEquals(bundle.vocab, DesktopVocabularySnapshot(f.dir).read())
        val badPair = SyncBundle.parse("""{"v":2,"keys":{"groq":"mock_secret_g"},"vocab":[],
            "settings":{"llmProvider":"groq","llmModel":"gpt-6-luna"}}""")
        val cleared = f.writer.importBundle(badPair)
        assertEquals(listOf("整理模型"), cleared.incompatible)
        assertEquals("已更新：設定 0 項、詞庫 0 筆\n整理模型不相容，保留手機原本的設定", cleared.completionMessage(true))
        assertEquals(NotRun, cleared.settings)
        assertEquals(1, f.prefs.commits)
        assertEquals(Saved, cleared.vocabulary)
        assertEquals(0, cleared.vocabularyCount)
        assertTrue(DesktopVocabularySnapshot(f.dir).read().isEmpty())
    }

    @Test fun failedDismissalDoesNotDisableRetry() = runBlocking {
        val f = Fixture()
        f.files.writeMarker(setOf(GROQ, OPENAI))
        f.fail = SyncStep.Marker
        val messages = mutableListOf<String>()
        f.writer.keepPhoneKeyWithFeedback(OPENAI) { messages += it }
        assertEquals(listOf("無法解除同步提醒，請重試"), messages)
        assertEquals(setOf(GROQ, OPENAI), f.files.readMarker())
        f.fail = null
        f.writer.keepPhoneKeyWithFeedback(OPENAI) { fail(it) }
        assertEquals(setOf(GROQ), f.files.readMarker())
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
        assertEquals("已匯入 3 把金鑰。舊版碼只帶入金鑰，設定與詞庫沒有變更。\nGroq 金鑰已通過驗證。", result.completionMessage(true))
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
