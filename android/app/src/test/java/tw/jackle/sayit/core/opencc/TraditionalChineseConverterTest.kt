package tw.jackle.sayit.core.opencc

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TraditionalChineseConverterTest {
    private fun locateRepoRoot(): File {
        var dir = File(System.getProperty("user.dir") ?: ".").canonicalFile
        repeat(5) {
            if (File(dir, "ios/Tests/Fixtures/opencc-golden.json").exists()) return dir
            dir = dir.parentFile ?: return dir
        }
        return File("..").canonicalFile
    }

    @Test
    fun matchesAll240GoldenCasesFromMacOpenCC() {
        val root = locateRepoRoot()
        val bin = File(root, "android/app/src/main/assets/opencc/cn2tw.bin")
        val golden = File(root, "ios/Tests/Fixtures/opencc-golden.json")
        assertTrue("Expected cn2tw.bin at ${bin.path}", bin.exists())
        assertTrue("Expected opencc-golden.json at ${golden.path}", golden.exists())

        val converter = TraditionalChineseConverter.fromFile(bin)
        val cases = JSONArray(golden.readText(Charsets.UTF_8))
        assertEquals(240, cases.length())

        for (i in 0 until cases.length()) {
            val item = cases.getJSONObject(i)
            val input = item.getString("input")
            val expected = item.getString("expected")
            val actual = converter.convert(input)
            assertEquals("Mismatch at golden index $i for input: $input", expected, actual)
        }
    }

    @Test
    fun handlesEmptyAndAsciiQuickly() {
        val root = locateRepoRoot()
        val bin = File(root, "android/app/src/main/assets/opencc/cn2tw.bin")
        val converter = TraditionalChineseConverter.fromFile(bin)
        assertEquals("", converter.convert(""))
        assertEquals("Hello SayIt 123", converter.convert("Hello SayIt 123"))
        assertEquals("裡面的頭髮。請確認以後回覆。", converter.convert("里面的头发。请确认以后回复。"))
    }
}
