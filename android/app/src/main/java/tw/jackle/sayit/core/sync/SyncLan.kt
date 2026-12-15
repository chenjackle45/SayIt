package tw.jackle.sayit.core.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket

internal suspend fun readSyncLan(header: SyncHeader, socketFactory: () -> Socket): ByteArray? = try {
    withContext(Dispatchers.IO) {
        val lan = checkNotNull(header.lan)
        socketFactory().use { socket ->
            // 阻塞操作交給子工作。取消或逾時會中斷 await，讓 use 立即關閉 socket 喚醒子工作。
            async { socket.connect(InetSocketAddress(lan.host, lan.port), 1500) }.await()
            val read = async {
                val input = DataInputStream(socket.getInputStream())
                if (input.readInt() == header.len) ByteArray(header.len).also(input::readFully) else null
            }
            withTimeoutOrNull(5000) { read.await() }
        }
    }
} catch (_: IOException) {
    null
}
