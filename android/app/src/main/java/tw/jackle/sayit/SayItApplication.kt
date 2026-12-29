package tw.jackle.sayit

import android.app.Application
import tw.jackle.sayit.core.api.EnhancementPrompts
import tw.jackle.sayit.core.api.GroqKeyValidator
import tw.jackle.sayit.core.api.GroqTranscriptionClient
import tw.jackle.sayit.core.api.LastErrorLog
import tw.jackle.sayit.core.api.TextEnhancementClient
import tw.jackle.sayit.core.audio.AudioRecorder
import tw.jackle.sayit.core.audio.PcmRecorder
import tw.jackle.sayit.core.opencc.TraditionalChineseConverter
import tw.jackle.sayit.core.storage.AppPreferences
import tw.jackle.sayit.core.storage.KeyStoreVault
import tw.jackle.sayit.core.storage.LocalRecordStore
import tw.jackle.sayit.core.storage.VocabularyStore
import tw.jackle.sayit.core.sync.SyncFiles
import tw.jackle.sayit.floating.FloatingRecording
import tw.jackle.sayit.ui.AppController
import java.io.File

class SayItApplication : Application() {
    internal val prompts = EnhancementPrompts {
        assets.open("prompts.json").bufferedReader().use { it.readText() }
    }

    internal val floating by lazy { FloatingRecording(this) }
    val controller by lazy { AppController(this) }
    internal val lastErrors by lazy { LastErrorLog(getSharedPreferences("last_error", MODE_PRIVATE)) }
    internal lateinit var syncFiles: SyncFiles
        private set
    lateinit var preferences: AppPreferences
        private set
    lateinit var vault: KeyStoreVault
        private set
    lateinit var recordStore: LocalRecordStore
        internal set
    lateinit var vocabularyStore: VocabularyStore
        private set
    lateinit var openCc: TraditionalChineseConverter
        private set
    lateinit var groqClient: GroqTranscriptionClient
        internal set
    lateinit var keyValidator: GroqKeyValidator
        internal set
    lateinit var enhancementClient: TextEnhancementClient
        internal set

    /** 鍵盤服務建立時取一個錄音器；自動化測試換成假的。 */
    internal var recorderFactory: () -> PcmRecorder = { AudioRecorder() }

    /** E2E 用文字序列替代相機，沿用同一套重組、驗證與匯入流程。 */
    internal var testScanFrames: List<String>? = null

    val recordingsDir: File
        get() = File(filesDir, "recordings")

    override fun onCreate() {
        super.onCreate()
        syncFiles = SyncFiles(filesDir)
        preferences = AppPreferences(this)
        vault = KeyStoreVault(this)
        recordStore = LocalRecordStore(filesDir)
        vocabularyStore = VocabularyStore(File(filesDir, "vocabulary.json"))
        openCc = TraditionalChineseConverter.fromAssets(this)
        groqClient = GroqTranscriptionClient(errors = lastErrors)
        keyValidator = GroqKeyValidator(errors = lastErrors)
        enhancementClient = TextEnhancementClient(errors = lastErrors)
    }
}
