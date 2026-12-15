package tw.jackle.sayit.core.storage

import org.json.JSONArray
import org.json.JSONObject
import tw.jackle.sayit.core.sync.SyncBundle
import tw.jackle.sayit.core.sync.readDesktopVocabulary
import java.io.File
import java.time.Instant

enum class VocabularySource(val id: String, val label: String) {
    MANUAL("manual", "手動"),
    AI("ai", "自動學的");

    companion object {
        fun fromId(id: String?): VocabularySource = entries.firstOrNull { it.id == id } ?: MANUAL
    }
}

data class VocabularyEntry(
    val term: String,
    val source: VocabularySource = VocabularySource.MANUAL,
    val weight: Int = 1,
)

data class VocabularyImportResult(
    val added: Int,
    val skippedDuplicates: Int,
)

/**
 * 本機詞庫存放區：
 * - 以小寫去重（與桌面端 vocabularyTransfer.ts 一致）
 * - 匯入／匯出完全相容桌面端 `sayit-dictionary` v1 JSON 格式
 */
class VocabularyStore(
    private val file: File,
) {
    fun list(): List<VocabularyEntry> {
        if (!file.exists()) return emptyList()
        return try {
            val root = JSONObject(file.readText(Charsets.UTF_8))
            val arr = root.optJSONArray("entries") ?: return emptyList()
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val term = normalizeTerm(obj.optString("term", ""))
                    if (term.isEmpty()) continue
                    add(
                        VocabularyEntry(
                            term = term,
                            source = VocabularySource.fromId(obj.optString("source")),
                            weight = obj.optInt("weight", 1).coerceIn(1, MAX_WEIGHT),
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun add(rawTerm: String, source: VocabularySource = VocabularySource.MANUAL, weight: Int = 1): Boolean {
        val term = normalizeTerm(rawTerm)
        if (term.isEmpty()) return false
        val current = list().toMutableList()
        if (current.any { it.term.equals(term, ignoreCase = true) }) return false
        current.add(0, VocabularyEntry(term, source, weight.coerceIn(1, MAX_WEIGHT)))
        save(current)
        return true
    }

    fun remove(term: String) {
        val updated = list().filterNot { it.term.equals(term, ignoreCase = true) }
        save(updated)
    }

    fun exportDesktopJson(exportedAt: Instant = Instant.now()): String {
        val entries = list()
        val arr = JSONArray()
        for (entry in entries) {
            arr.put(
                JSONObject()
                    .put("term", entry.term)
                    .put("source", entry.source.id)
                    .put("weight", entry.weight)
            )
        }
        return JSONObject()
            .put("format", EXPORT_FORMAT)
            .put("version", EXPORT_VERSION)
            .put("exportedAt", exportedAt.toString())
            .put("terms", arr)
            .toString(2)
    }

    fun importDesktopJson(jsonText: String): VocabularyImportResult {
        require(jsonText.toByteArray(Charsets.UTF_8).size <= MAX_IMPORT_BYTES) {
            "檔案超過 2 MB 上限"
        }
        val root = JSONObject(jsonText)
        val format = root.optString("format", "")
        require(format == EXPORT_FORMAT) { "這不是 SayIt 詞庫檔（format 不符）" }
        val version = root.optInt("version", 0)
        require(version == EXPORT_VERSION) { "不支援的詞庫版本（v$version）" }
        // 桌機格式用 terms；早期 Android 測試版匯出的是 entries，仍可讀
        val arr = root.optJSONArray("terms")
            ?: root.optJSONArray("entries")
            ?: throw IllegalArgumentException("詞庫檔缺少 terms")
        require(arr.length() <= MAX_IMPORT_ENTRIES) { "單次匯入不可超過 $MAX_IMPORT_ENTRIES 筆" }

        val current = list().toMutableList()
        val seen = current.map { it.term.lowercase() }.toMutableSet()
        var added = 0
        var skipped = 0
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val term = normalizeTerm(obj.optString("term", ""))
            if (term.isEmpty()) continue
            val key = term.lowercase()
            if (seen.contains(key)) {
                skipped++
                continue
            }
            seen.add(key)
            current.add(
                VocabularyEntry(
                    term = term,
                    source = VocabularySource.fromId(obj.optString("source")),
                    weight = obj.optInt("weight", 1).coerceIn(1, MAX_WEIGHT),
                )
            )
            added++
        }
        save(current)
        return VocabularyImportResult(added = added, skippedDuplicates = skipped)
    }

    fun merged(): MergedVocabulary {
        val desktop = readDesktopVocabulary(file.absoluteFile.parentFile!!)
        val names = desktop.mapTo(hashSetOf()) { it.t.lowercase() }
        val local = list().filterNot { it.term.lowercase() in names }.sortedWith(
            compareByDescending<VocabularyEntry> { it.source == VocabularySource.MANUAL }
                .thenByDescending { it.weight }
        )
        return MergedVocabulary(desktop, local)
    }

    private fun save(entries: List<VocabularyEntry>) {
        file.parentFile?.let { if (!it.exists()) it.mkdirs() }
        val arr = JSONArray()
        for (entry in entries) {
            arr.put(
                JSONObject()
                    .put("term", entry.term)
                    .put("source", entry.source.id)
                    .put("weight", entry.weight)
            )
        }
        val root = JSONObject()
            .put("format", EXPORT_FORMAT)
            .put("version", EXPORT_VERSION)
            .put("entries", arr)
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(root.toString(), Charsets.UTF_8)
        if (!tmp.renameTo(file)) {
            file.writeText(root.toString(), Charsets.UTF_8)
            tmp.delete()
        }
    }

    companion object {
        const val EXPORT_FORMAT = "sayit-dictionary"
        const val EXPORT_VERSION = 1
        const val MAX_IMPORT_BYTES = 2 * 1024 * 1024
        const val MAX_IMPORT_ENTRIES = 5000
        const val MAX_WEIGHT = 1000

        fun normalizeTerm(value: String): String =
            value.trim().replace(Regex("\\s+"), " ")
    }
}

class MergedVocabulary(
    val desktop: List<SyncBundle.Term>,
    val local: List<VocabularyEntry>,
) {
    fun prioritizedTerms(): List<String> =
        (desktop.asSequence().map { it.t } + local.asSequence().map { it.term }).take(80).toList()

    fun buildWhisperPrompt(): String {
        val ranked = desktop.filter { it.wr != null }.sortedBy { it.wr }
        val candidates = ranked.asSequence().map { it.t } + local.asSequence().map { it.term }
        val prefix = "Important Vocabulary: "
        var bytes = prefix.length
        val terms = mutableListOf<String>()
        for (term in candidates) {
            val next = bytes + term.toByteArray().size + if (terms.isEmpty()) 0 else 2
            if (next > 896) continue
            terms += term
            bytes = next
            if (terms.size == 50) break
        }
        return if (terms.isEmpty()) "" else terms.asReversed().joinToString(", ", prefix)
    }
}
