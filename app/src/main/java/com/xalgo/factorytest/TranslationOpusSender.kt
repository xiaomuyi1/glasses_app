package com.xalgo.factorytest

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import com.theeasiestway.opus.Constants
import com.theeasiestway.opus.Opus
import java.io.InputStream

/** Loops music_1.wav and sends [2-byte little-endian length][Opus data]. */
class TranslationOpusSender(
    context: Context,
    private val ble: BleTransport,
    private val onState: (String) -> Unit = {}
) {
    private val appContext = context.applicationContext
    private val thread = HandlerThread("translation-opus-sender").also { it.start() }
    private val handler = Handler(thread.looper)
    private val opus = Opus()
    private var input: InputStream? = null
    private var dataRemaining = 0L
    private var running = false
    private var pendingFrame: ByteArray? = null
    private var frames = 0L
    private var bleWriteBusy = false
    private val ackPackets = ArrayDeque<ByteArray>()
    private val retryPackets = ArrayDeque<ByteArray>()
    private lateinit var retryPending: Runnable

    init {
        retryPending = Runnable {
            if (!running || retryPackets.isEmpty()) return@Runnable
            if (bleWriteBusy) {
                // Keep the failed packet pending until the current ATT write
                // completes; the retry still starts after the 100 ms delay.
                handler.postDelayed(retryPending, 10L)
                return@Runnable
            }
            val packet = retryPackets.removeFirst()
            ackPackets.addFirst(packet)
            sendPacket(packet, isRetry = true)
        }
    }

    fun start(): Boolean {
        if (running) return true
        return try {
            opus.encoderInit(Constants.SampleRate._16000(), Constants.Channels.mono(), Constants.Application.audio())
            // Match the V3.01 firmware encoder profile: 32 kbps, complexity 1.
            opus.encoderSetBitrate(Constants.Bitrate.instance(32000))
            opus.encoderSetComplexity(Constants.Complexity.instance(1))
            input = appContext.resources.openRawResource(R.raw.music_1)
            skipWaveHeader(input!!)
            running = true
            frames = 0L
            pendingFrame = null
            bleWriteBusy = false
            ackPackets.clear()
            retryPackets.clear()
            onState("翻译模式：开始循环发送 Opus")
            handler.post(sendNext)
            true
        } catch (e: Exception) {
            onState("翻译模式启动失败：${e.message ?: e.javaClass.simpleName}")
            stop()
            false
        }
    }

    fun stop() {
        running = false
        pendingFrame = null
        bleWriteBusy = false
        ackPackets.clear()
        retryPackets.clear()
        handler.removeCallbacksAndMessages(null)
        try { input?.close() } catch (_: Exception) { }
        input = null
        try { opus.encoderRelease() } catch (_: Exception) { }
        onState("翻译模式：已停止")
    }

    /** Called from the 0x5452 response path for CMD=0x02, KEY=0x09. */
    fun onDeviceAck(success: Boolean) {
        handler.post {
            if (!running || ackPackets.isEmpty()) return@post
            val packet = ackPackets.removeFirst()
            if (!success) {
                retryPackets.addFirst(packet)
                onState("翻译模式：Opus ACK 失败，100 ms 后重发当前数据")
                scheduleRetry()
            }
        }
    }

    private fun scheduleRetry() {
        if (!running) return
        handler.removeCallbacks(retryPending)
        handler.postDelayed(retryPending, 100L)
    }

    private val sendNext = object : Runnable {
        override fun run() {
            if (!running) return
            if (bleWriteBusy || retryPackets.isNotEmpty()) return
            try {
                // Keep the complete protocol frame within one ATT write whenever
                // possible.  If MTU negotiation was unavailable, an Opus frame
                // is normally larger than the 20-byte default ATT value; still
                // send that single frame and let BleTransport fragment it.
                val maxPayload = (ble.maxWritePayload() - PROTOCOL_OVERHEAD).coerceAtLeast(2)
                val batch = java.io.ByteArrayOutputStream(maxPayload)
                var batchFrames = 0L
                while (batch.size() < maxPayload) {
                    val frame = pendingFrame ?: encodeNextFrame()
                    if (batchFrames > 0L && batch.size() + frame.size > maxPayload) {
                        pendingFrame = frame
                        break
                    }
                    batch.write(frame)
                    pendingFrame = null
                    batchFrames++
                    frames++
                    if (batch.size() >= maxPayload) break
                }
                if (batchFrames == 0L) throw IllegalStateException("Opus 帧编码失败")
                val packet = FactoryProtocol.audioStream(batch.toByteArray())
                ackPackets.addLast(packet)
                sendPacket(packet, isRetry = false)
                if (frames == batchFrames || frames % 50L < batchFrames) onState("翻译模式：已发送 $frames 帧")
            } catch (e: Exception) {
                onState("翻译模式发送异常：${e.message ?: e.javaClass.simpleName}")
                stop()
            }
        }
    }

    /** Serialize ATT writes, but do not wait for the device ACK before sending the next packet. */
    private fun sendPacket(packet: ByteArray, isRetry: Boolean) {
        if (!running || bleWriteBusy) return
        bleWriteBusy = true
        ble.send(packet) { ok ->
            handler.post {
                bleWriteBusy = false
                if (!running) return@post
                if (!ok) {
                    if (isRetry && ackPackets.firstOrNull() === packet) ackPackets.removeFirst()
                    else ackPackets.remove(packet)
                    retryPackets.addFirst(packet)
                    scheduleRetry()
                }
                // BLE write completion is enough to continue. ACK is only
                // used to remove a packet or trigger the 100 ms retry path.
                if (ok) {
                    if (retryPackets.isEmpty()) handler.post(sendNext)
                    else scheduleRetry()
                }
            }
        }
        // BleTransport invokes the callback for both immediate rejection and
        // asynchronous GATT write failure, so the callback owns retry handling.
    }

    private companion object {
        const val PROTOCOL_OVERHEAD = 10 // BB/status/index/length/cmd/key/CRC
    }

    private fun encodeNextFrame(): ByteArray {
        val pcm = readMonoFrame() ?: run {
            input?.close()
            input = appContext.resources.openRawResource(R.raw.music_1)
            skipWaveHeader(input!!)
            readMonoFrame()
        } ?: throw IllegalStateException("music_1.wav 没有可用 PCM")
        val pcmBytes = ByteArray(pcm.size * 2)
        for (i in pcm.indices) {
            pcmBytes[i * 2] = pcm[i].toByte()
            pcmBytes[i * 2 + 1] = (pcm[i].toInt() ushr 8).toByte()
        }
        val encoded = opus.encode(pcmBytes, Constants.FrameSize._320())
            ?: throw IllegalStateException("Opus 编码返回空数据")
        if (encoded.isEmpty() || encoded.size > 0xFFFF) throw IllegalStateException("Opus 帧长度异常：${encoded.size}")
        return ByteArray(encoded.size + 2).also {
            it[0] = encoded.size.toByte()
            it[1] = (encoded.size ushr 8).toByte()
            encoded.copyInto(it, 2)
        }
    }

    /** Return exactly 320 signed 16-bit mono samples, matching V3.01's Opus input. */
    private fun readMonoFrame(): ShortArray? {
        val source = input ?: return null
        val stereo = ByteArray(320 * 4)
        var offset = 0
        while (offset < stereo.size) {
            val n = source.read(stereo, offset, stereo.size - offset)
            if (n < 0) return if (offset == 0) null else null
            if (n == 0) continue
            offset += n
        }
        val mono = ShortArray(320)
        for (i in 0 until 320) {
            val left = (stereo[i * 4].toInt() and 255) or ((stereo[i * 4 + 1].toInt() and 255) shl 8)
            val right = (stereo[i * 4 + 2].toInt() and 255) or ((stereo[i * 4 + 3].toInt() and 255) shl 8)
            val l = if (left and 0x8000 != 0) left - 65536 else left
            val r = if (right and 0x8000 != 0) right - 65536 else right
            val sample = ((l + r) / 2).coerceIn(-32768, 32767)
            mono[i] = sample.toShort()
        }
        return mono
    }

    private fun skipWaveHeader(source: InputStream) {
        val header = ByteArray(12)
        readFully(source, header)
        if (String(header, 0, 4, Charsets.US_ASCII) != "RIFF" || String(header, 8, 4, Charsets.US_ASCII) != "WAVE") {
            throw IllegalArgumentException("不是有效 WAV 文件")
        }
        while (true) {
            val chunk = ByteArray(8)
            readFully(source, chunk)
            val id = String(chunk, 0, 4, Charsets.US_ASCII)
            val size = (chunk[4].toLong() and 255) or ((chunk[5].toLong() and 255) shl 8) or
                ((chunk[6].toLong() and 255) shl 16) or ((chunk[7].toLong() and 255) shl 24)
            if (id == "data") {
                dataRemaining = size
                return
            }
            var skip = size + (size and 1L)
            while (skip > 0) skip -= source.skip(skip)
        }
    }

    private fun readFully(source: InputStream, buffer: ByteArray) {
        var offset = 0
        while (offset < buffer.size) {
            val n = source.read(buffer, offset, buffer.size - offset)
            if (n <= 0) throw IllegalArgumentException("WAV 文件头不完整")
            offset += n
        }
    }
}
