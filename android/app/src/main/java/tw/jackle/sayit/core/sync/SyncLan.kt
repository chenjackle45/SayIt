package tw.jackle.sayit.core.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketException
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal sealed interface LanReply {
    class Prompt(val milliseconds: Long) : LanReply
    class Wrong(val remaining: Int) : LanReply
    class Body(val bytes: ByteArray) : LanReply
    data object Closed : LanReply
}

private fun SyncHeader.request(pin: String?): ByteArray {
    if (pin == null) return "SAYIT3H$sid".toByteArray()
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(k, "HmacSHA256"))
    return "SAYIT3V$sid".toByteArray() + mac.doFinal((pin + sid).toByteArray())
}

private fun DataInputStream.reply(header: SyncHeader, hello: Boolean): LanReply? {
    if (header.requiresPin) {
        when (ByteArray(7).also(::readFully).decodeToString()) {
            "SAYIT3C" -> return LanReply.Closed
            "SAYIT3P" -> return if (hello) LanReply.Prompt(readInt().toUInt().toLong()) else null
            "SAYIT3X" -> return if (!hello) LanReply.Wrong(readUnsignedByte()) else null
            "SAYIT3O" -> if (hello) return null
            else -> return null
        }
    }
    if (readInt() != header.len) return null
    return LanReply.Body(ByteArray(header.len).also(::readFully))
}

internal suspend fun readSyncLan(
    header: SyncHeader,
    wifiSocket: () -> Socket? = { null },
    pin: String? = null,
    socketFactory: () -> Socket,
): LanReply? = try {
    withContext(Dispatchers.IO) {
        val lan = checkNotNull(header.lan)
        var connected = false
        suspend fun transfer(source: Socket) = coroutineScope {
            source.use { socket ->
                // 阻塞操作交給子工作。取消或逾時會中斷 await，讓 use 立即關閉 socket 喚醒子工作。
                async { socket.connect(InetSocketAddress(lan.host, lan.port), 1500) }.await()
                connected = true
                val read = async {
                    if (header.requiresPin) socket.getOutputStream().write(header.request(pin))
                    DataInputStream(socket.getInputStream()).reply(header, pin == null)
                }
                withTimeoutOrNull(5000) { read.await() }
            }
        }
        try {
            wifiSocket()?.let { return@withContext transfer(it) }
        } catch (e: SocketException) {
            // VPN 可能禁止繞過預設網路。只在綁定或連線失敗時改走預設網路一次。
            if (connected) throw e
        }
        transfer(socketFactory())
    }
} catch (_: IOException) {
    null
}
