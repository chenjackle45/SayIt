package tw.jackle.sayit.core.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WavMultipartBuilderTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun producesValid16kHzMonoPcmWavHeader() {
        val pcmBytes = 32_000
        val header = WavMultipartBuilder.makeWavHeader(pcmBytes)
        assertEquals(44, header.size)
        val bb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", String(header, 0, 4, Charsets.US_ASCII))
        assertEquals(36 + pcmBytes, bb.getInt(4))
        assertEquals("WAVEfmt ", String(header, 8, 8, Charsets.US_ASCII))
        assertEquals(16, bb.getInt(16))
        assertEquals(1.toShort(), bb.getShort(20)) // PCM
        assertEquals(1.toShort(), bb.getShort(22)) // Mono
        assertEquals(16_000, bb.getInt(24))
        assertEquals(32_000, bb.getInt(28))
        assertEquals(2.toShort(), bb.getShort(32))
        assertEquals(16.toShort(), bb.getShort(34))
        assertEquals("data", String(header, 36, 4, Charsets.US_ASCII))
        assertEquals(pcmBytes, bb.getInt(40))
    }

    @Test
    fun buildsMultipartFileWithModelPromptLanguageAndCleansOldParts() {
        val dir = tempFolder.newFolder("wav")
        val pcm = File(dir, "session1.pcm").apply { writeBytes(ByteArray(1000) { 1 }) }
        val oldMultipart = File(dir, "session1.old.multipart").apply { writeText("old") }

        val spec = WavMultipartBuilder.buildUploadFile(
            pcmFile = pcm,
            whisperModel = "whisper-large-v3-turbo",
            whisperPrompt = "SayIt, Tauri",
            languageCode = "zh",
            boundary = "TESTBOUNDARY",
        )
        assertFalse("Old multipart for same session should be removed", oldMultipart.exists())
        assertTrue(spec.file.exists())
        assertEquals(1000, spec.pcmBytes)

        val content = spec.file.readText(Charsets.ISO_8859_1)
        assertTrue(content.contains("name=\"model\"\r\n\r\nwhisper-large-v3-turbo"))
        assertTrue(content.contains("name=\"prompt\"\r\n\r\nSayIt, Tauri"))
        assertTrue(content.contains("name=\"language\"\r\n\r\nzh"))
        assertTrue(content.contains("filename=\"audio.wav\""))
        assertTrue(content.contains("RIFF"))
        assertTrue(content.endsWith("\r\n--TESTBOUNDARY--\r\n"))
    }
}
