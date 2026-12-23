package tw.jackle.sayit.core.session

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tw.jackle.sayit.SayItApplication
import tw.jackle.sayit.core.api.EnhancementError
import tw.jackle.sayit.core.api.EnhancementOutcome
import tw.jackle.sayit.core.api.GroqHttpException
import tw.jackle.sayit.core.storage.KeyReadResult
import tw.jackle.sayit.core.storage.LocalRecord
import tw.jackle.sayit.core.text.EnhancementProvider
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
    val isEdit = session.isEdit
    val target = session.editTarget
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
    if (isEdit) {
        val instruction = if (enhanceConfig.convertTranscript || enhanceConfig.forceTraditionalChinese) {
            withContext(Dispatchers.Default) { openCc.convert(transcription.text) }
        } else transcription.text
        if (target == null) {
            accept(EnhancementOutcome(instruction, instruction, false, "原本選的字已經不在，這是你說的指令"))
            return null
        }
        val startedAt = System.currentTimeMillis()
        val text = try {
            val key = (vault.readKey(provider) as? KeyReadResult.Present)?.value
                ?: throw EnhancementError("尚未設定 ${provider.displayName} 金鑰")
            // 失敗後可能去設定關掉整理或撤回同意，再回來按重送
            if (!preferences.enhancementEnabled) throw EnhancementError("AI 整理已關閉")
            if (!preferences.canSendSelection(provider)) throw EnhancementError("沒有同意把選取的字交給 ${provider.displayName}")
            enhancementClient.edit(target.text, prompts.edit(preferences.uiLocale, instruction), provider, enhanceConfig.model, key)
        } catch (e: EnhancementError) {
            session.fail(sessionId, SessionFailure.EDIT_FAILED, "${e.userMessage}。${SessionFailure.EDIT_FAILED.message}")
            return null
        }
        if (!accept(EnhancementOutcome(text, instruction, true))) return null
        return LocalRecord(
            rawText = instruction,
            finalText = text,
            wasEnhanced = true,
            recordMs = recordDurationMs,
            transcribeMs = transcription.transcribeMs,
            enhanceMs = System.currentTimeMillis() - startedAt,
            isEdit = true,
        )
    }
    val enhanceKey = (vault.readKey(provider) as? KeyReadResult.Present)?.value
    val outcome = enhancementClient.process(
        rawTranscript = transcription.text,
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
