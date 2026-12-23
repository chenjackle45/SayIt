package tw.jackle.sayit.core.storage

import org.json.JSONObject
import java.io.File
import java.util.Calendar
import java.util.UUID
import kotlin.math.roundToLong

data class LocalRecord(
    val id: String = UUID.randomUUID().toString(),
    val createdAtMs: Long = System.currentTimeMillis(),
    val rawText: String,
    val finalText: String?,
    val wasEnhanced: Boolean,
    val recordMs: Long,
    val transcribeMs: Long,
    val enhanceMs: Long?,
    /** 選字後用說的改：原文是說出的指令，結果是改好的字。 */
    val isEdit: Boolean = false,
) {
    val displayText: String
        get() = finalText ?: rawText

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("createdAtMs", createdAtMs)
        put("rawText", rawText)
        if (finalText != null) put("finalText", finalText) else put("finalText", JSONObject.NULL)
        put("wasEnhanced", wasEnhanced)
        put("recordMs", recordMs)
        put("transcribeMs", transcribeMs)
        if (enhanceMs != null) put("enhanceMs", enhanceMs) else put("enhanceMs", JSONObject.NULL)
        put("isEdit", isEdit)
    }

    companion object {
        fun fromJson(json: JSONObject): LocalRecord {
            val finalRaw = if (json.isNull("finalText")) null else json.optString("finalText")
            val enhanceRaw = if (json.isNull("enhanceMs")) null else json.optLong("enhanceMs")
            return LocalRecord(
                id = json.getString("id"),
                createdAtMs = json.getLong("createdAtMs"),
                rawText = json.getString("rawText"),
                finalText = finalRaw,
                wasEnhanced = json.getBoolean("wasEnhanced"),
                recordMs = json.getLong("recordMs"),
                transcribeMs = json.getLong("transcribeMs"),
                enhanceMs = enhanceRaw,
                isEdit = json.optBoolean("isEdit"),
            )
        }
    }
}

data class RecordStatistics(
    val count: Int = 0,
    val characters: Int = 0,
    val recordMs: Long = 0L,
    val todayCount: Int = 0,
    val todayCharacters: Int = 0,
    val weekCharacters: Int = 0,
) {
    /** 依每分鐘打 40 字估算，扣掉說話時間（與 iOS RecordStatistics 一致）。 */
    val savedMs: Long
        get() = ((characters / 40.0 * 60_000.0).roundToLong() - recordMs).coerceAtLeast(0L)
}

/**
 * 逐筆原子寫入 JSON 檔的本機記錄存放區，與 iOS LocalRecordStore 契約一致。
 */
class LocalRecordStore(
    private val baseDir: File,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    private val recordsDir: File get() = File(baseDir, "records")
    internal val floatingRecordingsDir get() = File(baseDir, "recordings-floating")

    fun append(record: LocalRecord, savesRecords: Boolean, retention: RecordRetention): Boolean {
        removeExpired(retention)
        if (!savesRecords || retention == RecordRetention.NONE) return false
        if (!recordsDir.exists()) recordsDir.mkdirs()
        write(record)
        return true
    }

    /** 只更新還在的那一筆：等待整理時被刪除或過期的記錄，不可以再寫回來。 */
    @Synchronized
    fun update(record: LocalRecord, retention: RecordRetention): Boolean {
        if (find(record.id, retention) == null) return false
        write(record)
        return true
    }

    fun find(id: String, retention: RecordRetention): LocalRecord? =
        readSafe(File(recordsDir, "$id.json"))?.takeIf { retention.includes(it.createdAtMs, nowMs()) }

    private fun write(record: LocalRecord) {
        val target = File(recordsDir, "${record.id}.json")
        val tmp = File(recordsDir, "${record.id}.json.tmp")
        tmp.writeText(record.toJson().toString(), Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(record.toJson().toString(), Charsets.UTF_8)
            tmp.delete()
        }
    }

    fun list(retention: RecordRetention, offset: Int = 0, limit: Int = 50): List<LocalRecord> {
        val now = nowMs()
        return loadAllValid(retention, now)
            .sortedByDescending { it.createdAtMs }
            .drop(offset)
            .take(limit)
    }

    fun statistics(retention: RecordRetention): RecordStatistics {
        val now = nowMs()
        val cal = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val dayStart = cal.timeInMillis
        val daysSinceMonday = (cal.get(Calendar.DAY_OF_WEEK) + 5) % 7
        cal.add(Calendar.DAY_OF_YEAR, -daysSinceMonday)
        val weekStart = cal.timeInMillis

        var count = 0
        var chars = 0
        var recordMs = 0L
        var todayCount = 0
        var todayChars = 0
        var weekChars = 0

        for (rec in loadAllValid(retention, now)) {
            val len = rec.rawText.length
            count++
            chars += len
            recordMs += rec.recordMs
            if (rec.createdAtMs >= dayStart) {
                todayCount++
                todayChars += len
            }
            if (rec.createdAtMs >= weekStart) {
                weekChars += len
            }
        }
        return RecordStatistics(
            count = count,
            characters = chars,
            recordMs = recordMs,
            todayCount = todayCount,
            todayCharacters = todayChars,
            weekCharacters = weekChars,
        )
    }

    @Synchronized
    fun removeExpired(retention: RecordRetention) {
        if (retention == RecordRetention.FOREVER || !recordsDir.exists()) return
        val now = nowMs()
        recordsDir.listFiles().orEmpty()
            .filter { it.extension == "json" }
            .forEach { file ->
                val rec = readSafe(file)
                if (rec != null && !retention.includes(rec.createdAtMs, now)) {
                    file.delete()
                }
            }
    }

    @Synchronized
    fun delete(id: String) {
        File(recordsDir, "$id.json").delete()
    }

    @Synchronized
    fun deleteAll() {
        if (recordsDir.exists()) {
            recordsDir.listFiles().orEmpty().filter { it.extension == "json" }.forEach { it.delete() }
        }
        for (recordingsDir in listOf(File(baseDir, "recordings"), floatingRecordingsDir)) {
            recordingsDir.listFiles().orEmpty()
                .filter { it.extension == "pcm" || it.extension == "multipart" }
                .forEach { it.delete() }
        }
    }

    private fun loadAllValid(retention: RecordRetention, now: Long): List<LocalRecord> {
        if (!recordsDir.exists()) return emptyList()
        return recordsDir.listFiles().orEmpty()
            .filter { it.extension == "json" }
            .mapNotNull { readSafe(it) }
            .filter { retention.includes(it.createdAtMs, now) }
    }

    private fun readSafe(file: File): LocalRecord? {
        return try {
            LocalRecord.fromJson(JSONObject(file.readText(Charsets.UTF_8)))
        } catch (_: Exception) {
            null
        }
    }
}
