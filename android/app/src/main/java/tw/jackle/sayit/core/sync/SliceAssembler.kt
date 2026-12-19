package tw.jackle.sayit.core.sync

class SliceAssembler {
    var header: SyncHeader? = null
        private set
    private var sid: String? = null
    private val pieces = mutableMapOf<Int, ByteArray>()
    val received: Int get() = pieces.size
    var total: Int = 0
        private set

    /** GCM 失敗後保留頭碼，讓同一輪可重新掃片。 */
    fun clearSlices() {
        pieces.clear()
    }

    /** 頭碼錯誤會拋出原因。無關、重複、無效或尚未湊齊的切片回傳 null。 */
    fun accept(text: String): ByteArray? {
        if (SyncHeader.isHeader(text)) {
            val next = SyncHeader.parse(text)
            if (header?.sid == next.sid) return null
            if (next.requiresPin || sid != next.sid || total != next.n) clearSlices()
            sid = next.sid
            total = next.n
            header = next
            // 頭碼晚到時才知道尾片的確切長度。
            val last = pieces[total - 1]
            if (last != null && last.size != next.len - (total - 1) * SLICE_BYTES) clearSlices()
        } else {
            if (header?.requiresPin == true) return null
            val match = slice.matchEntire(text) ?: return null
            val (id, index, count, data) = match.destructured
            if (sid != null && sid != id) return null
            val i = index.toInt()
            val n = count.toInt()
            if (n > MAX_SLICES || i >= n || (sid != null && n != total)) return null
            val bytes = try {
                base64Url.decode(data)
            } catch (_: IllegalArgumentException) {
                return null
            }
            val previous = pieces[i]
            if (previous != null) {
                if (!previous.contentEquals(bytes)) clearSlices()
                return null
            }
            if (bytes.size > SLICE_BYTES) return null
            if (i < n - 1 && bytes.size != SLICE_BYTES) return null
            val len = header?.len
            if (len != null && i == n - 1 && bytes.size != len - i * SLICE_BYTES) return null
            sid = id
            total = n
            pieces[i] = bytes
        }

        val current = header ?: return null
        if (total == 0 || received != total) return null
        val result = ByteArray(current.len)
        for (i in 0 until total) pieces.getValue(i).copyInto(result, i * SLICE_BYTES)
        return result
    }

    private val slice = Regex("SAYIT2D:($sessionId):([0-9]{1,2})/([0-9]{1,2}):(.+)")
}
