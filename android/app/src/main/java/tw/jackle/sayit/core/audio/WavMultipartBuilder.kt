package tw.jackle.sayit.core.audio

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

data class MultipartUploadSpec(
    val file: File,
    val boundary: String,
    val pcmBytes: Int,
)

class TranscriptionException(val userMessage: String) : Exception(userMessage)

/**
 * 16 kHz / Mono / Int16 PCM → WAV + multipart/form-data 分塊串流組包。
 * 不將整段音訊載入記憶體，支援最長 10 分鐘錄音（約 19.2 MB）。
 */
object WavMultipartBuilder {
    const val SAMPLE_RATE = 16_000
    const val MAX_WAV_BYTES = 25_000_000

    fun makeWavHeader(pcmBytes: Int, sampleRate: Int = SAMPLE_RATE): ByteArray {
        val buf = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray(Charsets.US_ASCII))
        buf.putInt(36 + pcmBytes)
        buf.put("WAVEfmt ".toByteArray(Charsets.US_ASCII))
        buf.putInt(16) // PCM fmt chunk size
        buf.putShort(1) // PCM format
        buf.putShort(1) // Mono
        buf.putInt(sampleRate)
        buf.putInt(sampleRate * 2) // byteRate
        buf.putShort(2) // blockAlign
        buf.putShort(16) // bitsPerSample
        buf.put("data".toByteArray(Charsets.US_ASCII))
        buf.putInt(pcmBytes)
        return buf.array()
    }

    fun makeWav(pcm: ByteArray, sampleRate: Int = SAMPLE_RATE): ByteArray {
        val header = makeWavHeader(pcm.size, sampleRate)
        return header + pcm
    }

    fun buildUploadFile(
        pcmFile: File,
        whisperModel: String = "whisper-large-v3",
        whisperPrompt: String? = null,
        languageCode: String? = null,
        boundary: String = "SayIt-${UUID.randomUUID()}",
    ): MultipartUploadSpec {
        if (!pcmFile.exists() || pcmFile.length() <= 0L) {
            throw TranscriptionException("找不到錄音檔，無法送出")
        }
        val rawLength = pcmFile.length()
        val pcmBytes = (rawLength - (rawLength % 2L)).toInt()
        if (pcmBytes + 44 > MAX_WAV_BYTES) {
            throw TranscriptionException("錄音超過 25 MB，未送出")
        }

        val dir = pcmFile.parentFile ?: throw TranscriptionException("錄音目錄無效")
        val prefix = "${pcmFile.nameWithoutExtension}."
        dir.listFiles().orEmpty()
            .filter { it.extension == "multipart" && it.name.startsWith(prefix) }
            .forEach { it.delete() }

        val outFile = File(dir, "${pcmFile.nameWithoutExtension}.$boundary.multipart")
        BufferedOutputStream(FileOutputStream(outFile), 65_536).use { out ->
            out.write(multipartPrefix(boundary, whisperModel, whisperPrompt, languageCode))
            out.write(makeWavHeader(pcmBytes))
            BufferedInputStream(FileInputStream(pcmFile), 65_536).use { input ->
                val buffer = ByteArray(65_536)
                var remaining = pcmBytes
                while (remaining > 0) {
                    val read = input.read(buffer, 0, minOf(buffer.size, remaining))
                    if (read <= 0) {
                        throw TranscriptionException("錄音檔提前結束，未送出")
                    }
                    out.write(buffer, 0, read)
                    remaining -= read
                }
            }
            out.write("\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8))
            out.flush()
        }
        return MultipartUploadSpec(file = outFile, boundary = boundary, pcmBytes = pcmBytes)
    }

    private fun multipartPrefix(
        boundary: String,
        whisperModel: String,
        whisperPrompt: String?,
        languageCode: String?,
    ): ByteArray {
        val sb = StringBuilder()
        fun field(name: String, value: String) {
            sb.append("--").append(boundary).append("\r\n")
            sb.append("Content-Disposition: form-data; name=\"").append(name).append("\"\r\n\r\n")
            sb.append(value).append("\r\n")
        }
        field("model", whisperModel)
        field("response_format", "json")
        if (!whisperPrompt.isNullOrBlank()) {
            field("prompt", whisperPrompt)
        }
        if (!languageCode.isNullOrBlank() && languageCode != "auto") {
            field("language", languageCode)
        }
        sb.append("--").append(boundary).append("\r\n")
        sb.append("Content-Disposition: form-data; name=\"file\"; filename=\"audio.wav\"\r\n")
        sb.append("Content-Type: audio/wav\r\n\r\n")
        return sb.toString().toByteArray(Charsets.UTF_8)
    }
}
