package tw.jackle.sayit.core.session

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tw.jackle.sayit.SayItApplication
import tw.jackle.sayit.core.api.EnhancementOutcome
import tw.jackle.sayit.core.api.GroqHttpException
import tw.jackle.sayit.core.storage.KeyReadResult
import tw.jackle.sayit.core.storage.LocalRecord
import tw.jackle.sayit.core.text.EnhancementProvider
import tw.jackle.sayit.core.text.dropRepeatedSentence
import java.io.File
import java.io.IOException
import java.util.UUID

internal suspend fun SayItApplication.processRecording(
    session: RecordingSession,
    sessionId: UUID,
    pcmFile: File,
    recordDurationMs: Long,
    onEnhancing: () -> Unit = {},
    accept: (EnhancementOutcome) -> Boolean,
): LocalRecord? {
    // 送出前重新確認同意與金鑰。
    if (!preferences.groqAudioConsent) {
        session.fail(sessionId, SessionFailure.UNKNOWN, "傳送同意已撤回，未送出")
        return null
    }
    val groqKey = when (val res = vault.readKey(EnhancementProvider.GROQ)) {
        is KeyReadResult.Present -> res.value
        is KeyReadResult.NotFound -> {
            session.fail(sessionId, SessionFailure.UNAUTHORIZED, "尚未設定 Groq 金鑰，請在 SayIt App 設定後重送")
            return null
        }
        is KeyReadResult.Failure -> {
            session.fail(sessionId, SessionFailure.UNKNOWN, res.message)
            return null
        }
    }

    val language = preferences.transcriptLanguage
    val vocabulary = try {
        withContext(Dispatchers.IO) { vocabularyStore.merged() }
    } catch (e: IOException) {
        session.fail(sessionId, SessionFailure.UNKNOWN, e.message.orEmpty())
        return null
    }

    val transcription = try {
        groqClient.transcribe(
            pcmFile = pcmFile,
            apiKey = groqKey,
            whisperModel = preferences.whisperModel.id,
            whisperPrompt = withContext(Dispatchers.Default) { vocabulary.buildWhisperPrompt() }.ifEmpty { null },
            languageCode = language.whisperCode,
        )
    } catch (e: GroqHttpException) {
        session.fail(sessionId, e.failure, e.userMessage)
        return null
    } catch (e: Exception) {
        session.fail(sessionId, SessionFailure.UNKNOWN, e.message ?: "轉文字失敗")
        return null
    }

    onEnhancing()

    val enhanceConfig = prompts.config(preferences, language, vocabulary)
    val provider = enhanceConfig.provider
    val enhanceKey = (vault.readKey(provider) as? KeyReadResult.Present)?.value
    val outcome = enhancementClient.process(
        // 用實際收到的音訊長度算語速；重送時傳進來的 recordDurationMs 只精確到秒。
        rawTranscript = dropRepeatedSentence(transcription.text, session.sampleCount * 1000L / RecordingSession.SAMPLE_RATE),
        config = enhanceConfig,
        enhancementEnabled = preferences.enhancementEnabled,
        hasConsent = preferences.enhancementConsentFor(provider),
        apiKey = enhanceKey,
        isStillCurrent = { session.id == sessionId && session.state == SessionState.Transcribing },
        convertToTraditional = { text -> withContext(Dispatchers.Default) { openCc.convert(text) } },
    )

    if (!accept(outcome)) return null
    return LocalRecord(
        rawText = outcome.rawText,
        finalText = if (outcome.wasEnhanced) outcome.text else null,
        wasEnhanced = outcome.wasEnhanced,
        recordMs = recordDurationMs,
        transcribeMs = transcription.transcribeMs,
        enhanceMs = outcome.enhanceMs,
    )
}
