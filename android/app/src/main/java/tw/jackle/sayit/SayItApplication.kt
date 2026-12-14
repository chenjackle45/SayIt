package tw.jackle.sayit

import android.app.Application
import tw.jackle.sayit.core.api.GroqKeyValidator
import tw.jackle.sayit.core.api.GroqTranscriptionClient
import tw.jackle.sayit.core.api.TextEnhancementClient
import tw.jackle.sayit.core.audio.AudioRecorder
import tw.jackle.sayit.core.audio.PcmRecorder
import tw.jackle.sayit.core.opencc.TraditionalChineseConverter
import tw.jackle.sayit.core.storage.AppPreferences
import tw.jackle.sayit.core.storage.KeyStoreVault
import tw.jackle.sayit.core.storage.LocalRecordStore
import tw.jackle.sayit.core.storage.VocabularyStore
import java.io.File

class SayItApplication : Application() {
    lateinit var preferences: AppPreferences
        private set
    lateinit var vault: KeyStoreVault
        private set
    lateinit var recordStore: LocalRecordStore
        private set
    lateinit var vocabularyStore: VocabularyStore
        private set
    lateinit var openCc: TraditionalChineseConverter
        private set
    lateinit var groqClient: GroqTranscriptionClient
        internal set
    lateinit var keyValidator: GroqKeyValidator
        internal set
    lateinit var enhancementClient: TextEnhancementClient
        private set

    /** 鍵盤服務建立時取一個錄音器；自動化測試換成假的。 */
    internal var recorderFactory: () -> PcmRecorder = { AudioRecorder() }

    /** 掃電腦版金鑰 QR 的元件；E2E 測試換成假的。 */
    internal var keyQrScannerFactory: (android.content.Context) -> tw.jackle.sayit.core.sync.KeyQrScanner =
        { tw.jackle.sayit.core.sync.GmsKeyQrScanner(it) }

    val recordingsDir: File
        get() = File(filesDir, "recordings")

    override fun onCreate() {
        super.onCreate()
        preferences = AppPreferences(this)
        vault = KeyStoreVault(this)
        recordStore = LocalRecordStore(filesDir)
        vocabularyStore = VocabularyStore(File(filesDir, "vocabulary.json"))
        openCc = TraditionalChineseConverter.fromAssets(this)
        groqClient = GroqTranscriptionClient()
        keyValidator = GroqKeyValidator()
        enhancementClient = TextEnhancementClient()
    }
}
