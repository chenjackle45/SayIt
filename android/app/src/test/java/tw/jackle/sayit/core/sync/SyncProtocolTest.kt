package tw.jackle.sayit.core.sync

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import tw.jackle.sayit.core.text.EnhancementProvider
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.DeflaterOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random

class SyncProtocolTest {
    private val one = vector("1")
    private val multi = vector("multi")

    private fun vector(name: String) = JSONObject(
        javaClass.getResourceAsStream("/sync-v2/vector-$name.json")!!.bufferedReader().use { it.readText() },
    )

    private fun encode(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    private fun header(vararg fields: Pair<String, Any?>): String {
        val json = JSONObject().put("sid", one.getString("sid")).put("n", 1).put("len", 700)
            .put("k", one.getString("k")).put("nonce", one.getString("nonce"))
        for ((name, value) in fields) json.put(name, value)
        return "SAYIT2H:" + encode(json.toString().toByteArray())
    }

    private fun lan(host: String, port: Any) = JSONObject().put("host", host).put("port", port)

    private fun rejects(reason: String, block: () -> Unit) {
        val error = assertThrows(IllegalArgumentException::class.java, block)
        assertTrue(reason, error.message!!.contains(reason))
    }

    @Test fun rustVectorsWithLateHeaderAndRepeatedFrames() {
        for (vector in listOf(one, multi)) {
            val assembler = SliceAssembler()
            val n = vector.getInt("n")
            val frames = List(n) { vector.getJSONArray("slices").getString(it) }
            val head = vector.getString("header")
            for ((index, frame) in frames.shuffled(Random(42)).withIndex()) {
                assertNull(assembler.accept(frame))
                assertNull(assembler.accept(frame))
                assertEquals(index + 1, assembler.received)
                assertEquals(n, assembler.total)
            }
            val ciphertext = assembler.accept(head)!!
            assertNull(assembler.accept(head))
            assertNull(assembler.accept(frames.first()))
            val parsed = assembler.header!!
            assertEquals(vector.getString("sid"), parsed.sid)
            assertEquals(vector.getInt("len"), ciphertext.size)
            assertNull(parsed.lan)
            val json = SyncCrypto.open(parsed, ciphertext)
            assertTrue(json == vector.getString("json"))
            val bundle = SyncBundle.parse(json)
            assertEquals(4, bundle.keys.size)
            EnhancementProvider.entries.forEachIndexed { i, provider ->
                assertTrue(bundle.keys[provider] == "gsk_TEST${i + 1}")
            }
            assertEquals(SyncBundle.Settings(
                "zh-TW", "whisper-large-v3-turbo", "auto", "groq", "openai/gpt-oss-20b",
                "minimal", "請保留專有名詞。", SyncBundle.ShortText(false, 10), "system",
            ), bundle.settings)
            val words = bundle.vocab!!
            assertEquals(if (n == 1) 5 else 305, words.size)
            assertEquals(SyncBundle.Term("臺北", 5, "manual", 0, 2, emptyList()), words.first())
            assertNull(words[1].wr)
            assertEquals(SyncBundle.Term("Tauri", 3, "ai", 2, 3, listOf("陶瑞", "陶芮")), words[2])
            if (n > 1) assertEquals("測試詞299", words.last().t)
        }
    }

    @Test fun headerBoundsAndPrivateNetworks() {
        for (host in listOf("10.0.0.0", "172.16.0.1", "172.31.255.255", "192.168.1.2")) {
            for (port in listOf(1024, 65535)) {
                val parsed = SyncHeader.parse(header("n" to 0, "len" to 1048576, "lan" to lan(host, port)))
                assertEquals(SyncHeader.Lan(host, port), parsed.lan)
            }
        }
        for ((len, n) in listOf(1 to 1, 700 to 1, 701 to 2, 42000 to 60)) {
            assertEquals(n, SyncHeader.parse(header("len" to len, "n" to n, "sid" to "ABCDef12")).n)
        }
        for (host in listOf("8.8.8.8", "10.1.2", "10.1.2.3.4", "10.1.2.256", "10.-1.2.3",
            "10.1.2.x", "010.0.0.1", "172.15.1.1", "172.32.1.1", "192.169.1.1", "127.0.0.1", "::1")) {
            rejects("lan.host") { SyncHeader.parse(header("lan" to lan(host, 1024))) }
        }
        for (port in listOf(1023, 65536, 1024.1, "1024")) {
            rejects("lan.port") { SyncHeader.parse(header("lan" to lan("10.0.0.1", port))) }
        }
        rejects("lan.host") { SyncHeader.parse(header("lan" to JSONObject().put("port", 1024))) }
        rejects("lan.port") { SyncHeader.parse(header("lan" to JSONObject().put("host", "10.1.2.3"))) }
        rejects("lan 格式") { SyncHeader.parse(header("lan" to JSONObject.NULL)) }
        rejects("必須有 lan") { SyncHeader.parse(header("n" to 0)) }
        rejects("n 與 len") { SyncHeader.parse(header("len" to 701)) }
        rejects("n 與 len") { SyncHeader.parse(header("n" to 2)) }
        rejects("n 必須") { SyncHeader.parse(header("n" to 61, "len" to 42001)) }
        rejects("len 必須") { SyncHeader.parse(header("n" to 0, "len" to 1048577, "lan" to lan("10.1.1.1", 1234))) }
    }

    @Test fun invalidFieldsAndEncodings() {
        for ((field, values) in mapOf(
            "sid" to listOf(null, "0abc123", "abcdefgh", "123456789", 12345678),
            "n" to listOf(null, -1, "1", 1.5),
            "len" to listOf(null, 0, -1, "700", 699.5),
            "k" to listOf(null, encode(ByteArray(31)), encode(ByteArray(33)), one.getString("k") + "="),
            "nonce" to listOf(null, encode(ByteArray(11)), encode(ByteArray(13)), "*"),
        )) {
            for (value in values) rejects("$field 必須") { SyncHeader.parse(header(field to value)) }
        }
        rejects("前綴") { SyncHeader.parse(header().removePrefix("SAYIT2H:")) }
        rejects("頭碼 必須") { SyncHeader.parse("SAYIT2H:***") }
        rejects("JSON 格式") { SyncHeader.parse("SAYIT2H:" + encode("[".toByteArray())) }
        rejects("JSON 結尾") { SyncHeader.parse("SAYIT2H:" + encode("{}!".toByteArray())) }
    }

    private fun frame(i: Int, n: Int, size: Int, value: Byte = 0, sid: String = "0abc0001") =
        "SAYIT2D:$sid:$i/$n:" + encode(ByteArray(size) { value })

    @Test fun rejectBadFramesBeforeAndAfterHeader() {
        val a = SliceAssembler()
        for (bad in listOf(frame(0, 61, 700), frame(2, 2, 700), frame(0, 2, 699), frame(0, 1, 701),
            frame(0, 1, 1, sid = "xxxxxxxx"), frame(0, 1, 0), frame(0, 0, 700),
            "SAYIT2D:0abc0001:x/1:AA", "SAYIT2D:0abc0001:0/x:AA", "SAYIT2D:0abc0001:0/1:**",
            "SAYIT2D:0abc0001:0/1:A", "SAYIT2D:0abc0001:-1/1:AA")) {
            assertNull(a.accept(bad))
            assertEquals(0, a.received)
            assertEquals(0, a.total)
        }
        val head = header("len" to 701, "n" to 2)
        a.accept(head)
        a.accept(frame(0, 2, 700))
        a.accept(head)
        for (bad in listOf(frame(1, 2, 1, sid = "11223344"), frame(1, 3, 700), frame(1, 2, 2))) {
            assertNull(a.accept(bad))
            assertEquals(1, a.received)
        }
        assertArrayEquals(ByteArray(701), a.accept(frame(1, 2, 1)))
    }

    @Test fun conflictAndRetryKeepHeader() {
        val a = SliceAssembler()
        a.accept(header("len" to 1401, "n" to 3))
        a.accept(frame(0, 3, 700))
        a.accept(frame(1, 3, 700))
        assertNull(a.accept(frame(0, 3, 700, 1)))
        assertEquals(0, a.received)
        assertEquals(3, a.total)
        repeat(2) {
            a.accept(frame(2, 3, 1))
            a.accept(frame(0, 3, 700))
            assertArrayEquals(ByteArray(1401), a.accept(frame(1, 3, 700)))
            a.clearSlices()
            assertEquals(0, a.received)
        }
    }

    @Test fun lateHeaderChecksTailCountAndSession() {
        for (bad in listOf(frame(1, 2, 2), frame(0, 3, 700), frame(0, 2, 700, sid = "11223344"))) {
            val a = SliceAssembler()
            a.accept(bad)
            assertNull(a.accept(header("len" to 701, "n" to 2)))
            assertEquals(0, a.received)
        }
        val a = SliceAssembler()
        a.accept(header())
        a.accept(frame(0, 1, 700))
        a.accept(header("sid" to "abcdef12"))
        assertEquals(0, a.received)
        assertNull(a.accept(frame(0, 1, 700)))
        assertArrayEquals(ByteArray(700), a.accept(frame(0, 1, 700, sid = "abcdef12")))
        assertNull(a.accept(header("n" to 0, "lan" to lan("10.0.0.1", 1024))))
        assertEquals(0, a.total)
        assertNull(a.accept(frame(0, 1, 700)))
        assertEquals(0, a.received)
    }

    @Test fun tamperingAndTruncation() {
        val a = SliceAssembler()
        a.accept(one.getString("header"))
        rejects("GCM 驗證失敗") { SyncCrypto.open(SyncHeader.parse(header("len" to 1)), byteArrayOf(1)) }
        val bytes = a.accept(one.getJSONArray("slices").getString(0))!!
        for (i in bytes.indices) {
            val changed = bytes.clone()
            changed[i] = (changed[i].toInt() xor 1).toByte()
            rejects("GCM 驗證失敗，請重新收集切片") { SyncCrypto.open(a.header!!, changed) }
            rejects("GCM 驗證失敗，密文長度不符") { SyncCrypto.open(a.header!!, bytes.copyOf(i)) }
        }
    }

    @Test fun authenticatedInflateLimitCountsBytes() {
        val seed = SyncHeader.parse(header())
        val text = "é".repeat(4 * 1024 * 1024)
        fun open(plain: ByteArray): String {
            val compressed = ByteArrayOutputStream()
            DeflaterOutputStream(compressed).use { it.write(plain) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(seed.k, "AES"), GCMParameterSpec(128, seed.nonce))
            cipher.updateAAD("SAYIT2".toByteArray())
            val bytes = cipher.doFinal(compressed.toByteArray())
            val h = SyncHeader.parse(header("len" to bytes.size, "n" to (bytes.size + 699) / 700))
            return SyncCrypto.open(h, bytes)
        }
        assertTrue(text == open(text.toByteArray()))
        rejects("解壓超過 8 MiB") { open((text + "a").toByteArray()) }
        rejects("同步包內容損毀") { open(byteArrayOf(-1)) }
    }

    // 900 MiB 的零壓縮後不到 1 MiB；先全部解開再檢查的實作會在這裡記憶體不足，邊解邊擋才會過。
    @Test fun inflateStopsBeforeExpandingBomb() {
        val seed = SyncHeader.parse(header())
        val compressed = ByteArrayOutputStream()
        DeflaterOutputStream(compressed, java.util.zip.Deflater(9)).use { out ->
            val zeros = ByteArray(1024 * 1024)
            repeat(900) { out.write(zeros) }
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(seed.k, "AES"), GCMParameterSpec(128, seed.nonce))
        cipher.updateAAD("SAYIT2".toByteArray())
        val bytes = cipher.doFinal(compressed.toByteArray())
        assertTrue(bytes.size <= 1048576)
        val h = SyncHeader.parse(header("n" to 0, "len" to bytes.size, "lan" to lan("10.0.0.1", 53122)))
        val started = System.nanoTime()
        rejects("解壓超過 8 MiB") { SyncCrypto.open(h, bytes) }
        assertTrue((System.nanoTime() - started) < 2_000_000_000L)
    }
}
