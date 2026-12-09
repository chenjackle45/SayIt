package tw.jackle.sayit.core.opencc

import android.content.Context
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 四張緊湊二進位 Trie 的繁中台灣字形轉換器（對應 opencc-js configs.s2tw 與 iOS Swift 版）。
 * 延後載入並重用唯讀位元組陣列，執行緒安全。
 */
class TraditionalChineseConverter(
    private val loader: () -> ByteArray
) {
    private val lock = Any()
    @Volatile
    private var tries: List<BinaryTrie>? = null

    fun convert(text: String): String {
        if (text.isEmpty()) return text
        val loadedTries = ensureLoaded()
        val input = toCodePoints(text)
        val normalized = loadedTries[0].convert(input, 0, input.size)
        val segments = loadedTries[1].segment(normalized)
        val out = StringBuilder(text.length)
        for (segment in segments) {
            val first = loadedTries[2].convert(normalized, segment.first, segment.last + 1)
            val second = loadedTries[3].convert(first, 0, first.size)
            for (cp in second) {
                out.appendCodePoint(cp)
            }
        }
        return out.toString()
    }

    private fun ensureLoaded(): List<BinaryTrie> {
        tries?.let { return it }
        synchronized(lock) {
            tries?.let { return it }
            val bytes = loader()
            require(bytes.size >= 48) { "繁中轉換資源損毀" }
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val parsed = (0 until 4).map { index ->
                BinaryTrie(
                    bytes = bytes,
                    buf = buf,
                    nodes = buf.getInt(index * 12),
                    edges = buf.getInt(index * 12 + 4),
                    values = buf.getInt(index * 12 + 8),
                )
            }
            tries = parsed
            return parsed
        }
    }

    private fun toCodePoints(text: String): IntArray {
        val count = text.codePointCount(0, text.length)
        val result = IntArray(count)
        var i = 0
        var offset = 0
        while (offset < text.length) {
            val cp = text.codePointAt(offset)
            result[i++] = cp
            offset += Character.charCount(cp)
        }
        return result
    }

    companion object {
        const val ASSET_PATH = "opencc/cn2tw.bin"

        fun fromAssets(context: Context): TraditionalChineseConverter {
            val appContext = context.applicationContext
            return TraditionalChineseConverter {
                appContext.assets.open(ASSET_PATH).use { it.readBytes() }
            }
        }

        fun fromFile(file: File): TraditionalChineseConverter {
            return TraditionalChineseConverter { file.readBytes() }
        }
    }
}

private class BinaryTrie(
    private val bytes: ByteArray,
    private val buf: ByteBuffer,
    private val nodes: Int,
    private val edges: Int,
    private val values: Int,
) {
    private data class Match(val end: Int, val node: Int)

    private fun word(offset: Int): Int = buf.getInt(offset)

    private fun match(input: IntArray, start: Int, limit: Int): Match? {
        var node = 0
        var matched: Match? = null
        for (position in start until limit) {
            val address = nodes + node * 16
            var low = word(address)
            var high = low + word(address + 4)
            var next = -1
            val target = input[position]
            while (low < high) {
                val middle = (low + high) ushr 1
                val edge = edges + middle * 8
                val scalar = word(edge)
                if (scalar == target) {
                    next = word(edge + 4)
                    break
                }
                if (Integer.compareUnsigned(scalar, target) < 0) {
                    low = middle + 1
                } else {
                    high = middle
                }
            }
            if (next < 0) break
            node = next
            if (word(nodes + node * 16 + 12) != -1) {
                matched = Match(position + 1, node)
            }
        }
        return matched
    }

    fun segment(input: IntArray): List<IntRange> {
        val segments = ArrayList<IntRange>()
        var start = 0
        var position = 0
        while (position < input.size) {
            val matched = match(input, position, input.size)
            if (matched != null) {
                if (start < position) segments.add(start until position)
                segments.add(position until matched.end)
                position = matched.end
                start = position
            } else {
                position = idsEnd(input, position, input.size) ?: (position + 1)
            }
        }
        if (start < position) segments.add(start until position)
        return segments
    }

    fun convert(input: IntArray, startInclusive: Int, endExclusive: Int): IntArray {
        val result = IntArrayBuilder(endExclusive - startInclusive)
        var position = startInclusive
        while (position < endExclusive) {
            val matched = match(input, position, endExclusive)
            if (matched != null) {
                val address = nodes + matched.node * 16
                val valueStart = values + word(address + 8)
                val valueLen = word(address + 12)
                val decoded = String(bytes, valueStart, valueLen, Charsets.UTF_8)
                var offset = 0
                while (offset < decoded.length) {
                    val cp = decoded.codePointAt(offset)
                    result.add(cp)
                    offset += Character.charCount(cp)
                }
                position = matched.end
            } else {
                val end = idsEnd(input, position, endExclusive) ?: (position + 1)
                for (i in position until end) {
                    result.add(input[i])
                }
                position = end
            }
        }
        return result.toArray()
    }

    private fun idsEnd(input: IntArray, start: Int, limit: Int): Int? {
        val scalar = input[start]
        if (scalar !in 0x2FF0..0x2FFF) return null
        val arity = if (scalar == 0x2FF2 || scalar == 0x2FF3) 3 else 2
        var end = start + 1
        repeat(arity) {
            if (end >= limit) return null
            end = idsEnd(input, end, limit) ?: (end + 1)
        }
        return end
    }
}

private class IntArrayBuilder(initialCapacity: Int) {
    private var data = IntArray(initialCapacity.coerceAtLeast(16))
    private var size = 0

    fun add(value: Int) {
        if (size == data.size) {
            data = data.copyOf(data.size * 2)
        }
        data[size++] = value
    }

    fun toArray(): IntArray = data.copyOf(size)
}
