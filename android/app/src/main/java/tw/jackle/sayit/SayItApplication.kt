package tw.jackle.sayit

import android.app.Application
import tw.jackle.sayit.core.api.GroqKeyValidator
import tw.jackle.sayit.core.api.GroqTranscriptionClient
import tw.jackle.sayit.core.api.TextEnhancementClient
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
        private set
    lateinit var keyValidator: GroqKeyValidator
        private set
    lateinit var enhancementClient: TextEnhancementClient
        private set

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
