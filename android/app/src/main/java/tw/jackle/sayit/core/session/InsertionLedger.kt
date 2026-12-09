package tw.jackle.sayit.core.session

import java.util.UUID

/**
 * 單次插入帳本：確保每筆轉錄結果只會被插入一次，晚到或取消的結果不可誤插。
 */
class InsertionLedger {
    private var pendingId: UUID? = null
    private var pendingText: String? = null

    fun begin(id: UUID) {
        pendingId = id
        pendingText = null
    }

    fun receive(id: UUID, text: String) {
        if (pendingId != id) return
        pendingText = text
    }

    fun peek(id: UUID): String? {
        return if (pendingId == id) pendingText else null
    }

    fun consume(id: UUID): String? {
        if (pendingId != id) return null
        val text = pendingText ?: return null
        pendingId = null
        pendingText = null
        return text
    }

    fun cancel() {
        pendingId = null
        pendingText = null
    }
}
