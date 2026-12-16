package tw.jackle.sayit.core.sync

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import tw.jackle.sayit.core.text.EnhancementProvider
import java.io.File
import java.io.FileDescriptor
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes

private const val SNAPSHOT = "desktop-vocab.json"

private fun File.readIfPresent(): String? = try {
    Files.readAllBytes(toPath()).decodeToString(throwOnInvalidSequence = true)
} catch (_: NoSuchFileException) {
    null
}

internal class DesktopVocabularySnapshot(dir: File) {
    private val path = File(dir, SNAPSHOT).toPath()
    private var cached: Pair<BasicFileAttributes, List<SyncBundle.Term>>? = null

    fun read(): List<SyncBundle.Term> = try {
        val current = Files.readAttributes(path, BasicFileAttributes::class.java)
        // 同一時間戳內也可能重新同步，rename 會換檔案身分。
        val previous = cached
        if (previous != null && previous.first.lastModifiedTime() == current.lastModifiedTime() &&
            previous.first.fileKey() == current.fileKey()) {
            previous.second
        } else {
            val text = Files.readAllBytes(path).decodeToString(throwOnInvalidSequence = true)
            val terms = SyncBundle.parseTerms(parseSyncJson(text).getJSONArray("vocab"))
            cached = current to terms
            terms
        }
    } catch (_: NoSuchFileException) {
        emptyList()
    } catch (_: Exception) {
        throw IOException("電腦詞庫讀取失敗，請重新同步")
    }
}

internal class SyncFiles(
    private val dir: File,
    private val syncDirectory: (File) -> Unit = { FileChannel.open(it.toPath()).use { channel -> channel.force(true) } },
    private val fsync: File.(FileDescriptor) -> Unit = { it.sync() },
) {
    private val snapshot = File(dir, SNAPSHOT)
    private val staged = File(dir, "$SNAPSHOT.tmp")
    private val marker = File(dir, "sync-incomplete")
    private val nextMarker = File(dir, "sync-incomplete.tmp")

    // null 表示標記讀取失敗，不能把上次未完成的服務清掉。
    private val pending = MutableStateFlow(readMarkerOrNull())
    val pendingServices = pending.asStateFlow()

    init {
        staged.delete()
        nextMarker.delete()
    }

    private fun File.writeSynced(text: String) {
        outputStream().use {
            it.write(text.toByteArray())
            fsync(it.fd)
        }
    }

    fun stage(terms: List<SyncBundle.Term>) {
        val array = JSONArray()
        for (term in terms) {
            array.put(JSONObject().put("t", term.t).put("w", term.w).put("s", term.s)
                .put("c", term.c).put("wr", term.wr ?: JSONObject.NULL).put("r", JSONArray(term.r)))
        }
        staged.writeSynced(JSONObject().put("vocab", array).toString())
    }

    private fun File.publishTo(target: File) {
        check(renameTo(target))
        try {
            syncDirectory(dir)
        } catch (_: Exception) {
            // 部分平台不支援開啟目錄或對目錄 force，rename 已成功。
        }
    }

    fun publish() = staged.publishTo(snapshot)

    private fun readMarkerOrNull(): Set<EnhancementProvider>? = runCatching {
        val names = marker.readIfPresent() ?: return emptySet()
        names.lines().mapTo(linkedSetOf()) { name -> EnhancementProvider.entries.first { it.id == name } }
    }.getOrNull()

    // 寫入時保守地保留全部服務，逐一解除已同步或選擇留在手機的項目。
    fun readMarker(): Set<EnhancementProvider> = readMarkerOrNull() ?: EnhancementProvider.entries.toSet()

    fun writeMarker(services: Set<EnhancementProvider>) {
        if (services.isEmpty()) {
            Files.deleteIfExists(marker.toPath())
        } else {
            // 重掃時先保留舊清單，直到新清單確實寫完。
            nextMarker.writeSynced(services.joinToString("\n") { it.id })
            nextMarker.publishTo(marker)
        }
        pending.value = services
    }
}
