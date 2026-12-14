package tw.jackle.sayit.core.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.log10
import kotlin.math.sqrt

/** 錄音器的最小契約；自動化測試用假的錄音器替換。 */
interface PcmRecorder {
    fun start(
        onStarted: () -> Unit,
        onChunk: (pcmBytes: ByteArray, length: Int, rms: Double) -> Boolean,
        onStopped: (error: String?) -> Unit,
    )

    fun stop()
}

/**
 * 原生 AudioRecord 16 kHz / Mono / Int16 PCM 串流錄音器。
 * 計算即時 RMS 供聲波顯示，並將每個小端 PCM 區塊交給呼叫端追加寫入磁碟。
 */
class AudioRecorder(
    private val sampleRate: Int = 16_000,
) : PcmRecorder {
    /** 目前這一輪的停止旗標；每輪各自一個，舊一輪收尾時不會改到新一輪。 */
    private var currentRun: AtomicBoolean? = null
    private var workerThread: Thread? = null

    val isRecording: Boolean
        get() = currentRun?.get() == true

    @SuppressLint("MissingPermission")
    override fun start(
        onStarted: () -> Unit,
        onChunk: (pcmBytes: ByteArray, length: Int, rms: Double) -> Boolean,
        onStopped: (error: String?) -> Unit,
    ) {
        if (currentRun?.get() == true) return
        val running = AtomicBoolean(true)
        currentRun = running

        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) {
            running.set(false)
            onStopped("裝置不支援 16 kHz 單聲道錄音")
            return
        }
        val bufferSize = maxOf(minBuf * 2, sampleRate / 5 * 2) // 至少 200ms 緩衝

        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize,
            )
        } catch (e: SecurityException) {
            running.set(false)
            onStopped("沒有麥克風權限，請到設定允許")
            return
        } catch (e: Exception) {
            running.set(false)
            onStopped("無法啟動麥克風：${e.message}")
            return
        }

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            running.set(false)
            onStopped("麥克風初始化失敗")
            return
        }

        val thread = Thread({
            var stopError: String? = null
            try {
                record.startRecording()
                if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    stopError = "麥克風無法開始錄音（可能被其他 App 佔用）"
                    return@Thread
                }
                onStarted()
                val shortBuf = ShortArray(1600) // 100ms @ 16kHz
                val byteBuf = ByteArray(shortBuf.size * 2)
                val bb = ByteBuffer.wrap(byteBuf).order(ByteOrder.LITTLE_ENDIAN)

                while (running.get()) {
                    val read = record.read(shortBuf, 0, shortBuf.size)
                    if (read > 0) {
                        var sumSquares = 0.0
                        bb.clear()
                        for (i in 0 until read) {
                            val s = shortBuf[i]
                            bb.putShort(s)
                            val normalized = s / 32768.0
                            sumSquares += normalized * normalized
                        }
                        val rms = sqrt(sumSquares / read)
                        val keepGoing = onChunk(byteBuf, read * 2, rms)
                        if (!keepGoing) {
                            running.set(false)
                            break
                        }
                    } else if (read == AudioRecord.ERROR_INVALID_OPERATION || read == AudioRecord.ERROR_BAD_VALUE) {
                        stopError = "收音中斷（錯誤碼 $read）"
                        break
                    }
                }
            } catch (e: Exception) {
                if (running.get()) {
                    stopError = "錄音過程異常：${e.message}"
                }
            } finally {
                running.set(false)
                try {
                    if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        record.stop()
                    }
                } catch (_: Exception) {
                }
                try {
                    record.release()
                } catch (_: Exception) {
                }
                onStopped(stopError)
            }
        }, "SayIt-AudioRecorder")
        thread.priority = Thread.MAX_PRIORITY
        workerThread = thread
        thread.start()
    }

    override fun stop() {
        currentRun?.set(false)
        currentRun = null
        workerThread = null
    }

    companion object {
        /** 與 iOS KeyboardPresentation.waveLevel 一致：-55dB ~ -10dB 線性映射到 0..1 */
        fun waveLevel(rms: Double): Double {
            val decibels = 20.0 * log10(rms.coerceAtLeast(1e-6))
            return ((decibels + 55.0) / 45.0).coerceIn(0.0, 1.0)
        }
    }
}
