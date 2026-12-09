package com.xalgo.factorytest

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import java.io.InputStream

/** Loops a prebuilt [2-byte little-endian length][Opus data] stream. */
class TranslationOpusSender(
    context: Context,
    private val ble: BleTransport,
    private val onState: (String) -> Unit = {},
    private val onOpusFrame: ((ByteArray) -> Unit)? = null
) {
    private val appContext = context.applicationContext
    private val thread = HandlerThread("translation-opus-sender").also { it.start() }
    private val handler = Handler(thread.looper)
    private var frameInput: InputStream? = null
    private var running = false
    private var pendingFrame: ByteArray? = null
    private var frames = 0L
    private var bleWriteBusy = false
    private var awaitingDeviceAck = false
    private var packets = 0L
    private var loops = 1L
    private var sourceDurationMs = 0L
    private var sourceCompleteFrames = 0L
    private var lastPacketFrames = 0L
    private var framesInLoop = 0L
    private var loopBoundaryPending = false
    private var packetEndsLoop = false
    private var nextSendAtMs = 0L
    private val ackPackets = ArrayDeque<ByteArray>()
    private val retryPackets = ArrayDeque<ByteArray>()
    private lateinit var retryPending: Runnable
    private lateinit var ackTimeout: Runnable

    init {
        ackTimeout = Runnable {
            if (!running || !awaitingDeviceAck || ackPackets.isEmpty()) return@Runnable
            val packet = ackPackets.removeFirst()
            awaitingDeviceAck = false
            retryPackets.addFirst(packet)
            onState("翻译模式：Opus ACK 超时，100 ms 后重发当前数据")
            scheduleRetry()
        }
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
            awaitingDeviceAck = true
            sendPacket(packet, isRetry = true)
        }
    }

    fun start(): Boolean {
        if (running) return true
        return try {
            frameInput = appContext.resources.openRawResource(R.raw.translation_audio_frames)
            sourceCompleteFrames = SOURCE_FRAME_COUNT
            sourceDurationMs = sourceCompleteFrames * FRAME_DURATION_MS
            running = true
            frames = 0L
            packets = 0L
            loops = 1L
            lastPacketFrames = 0L
            framesInLoop = 0L
            loopBoundaryPending = false
            packetEndsLoop = false
            nextSendAtMs = 0L
            pendingFrame = null
            bleWriteBusy = false
            awaitingDeviceAck = false
            ackPackets.clear()
            retryPackets.clear()
            val effectiveDurationMs = sourceCompleteFrames * FRAME_DURATION_MS
            onState("翻译模式：开始循环发送 Opus（每轮约 ${effectiveDurationMs / 1000.0f} 秒，${sourceCompleteFrames} 帧；原 WAV ${sourceDurationMs / 1000.0f} 秒）")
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
        awaitingDeviceAck = false
        packets = 0L
        loops = 1L
        sourceDurationMs = 0L
        sourceCompleteFrames = 0L
        lastPacketFrames = 0L
        framesInLoop = 0L
        loopBoundaryPending = false
        packetEndsLoop = false
        nextSendAtMs = 0L
        ackPackets.clear()
        retryPackets.clear()
        handler.removeCallbacksAndMessages(null)
        try { frameInput?.close() } catch (_: Exception) { }
        frameInput = null
        onState("翻译模式：已停止")
    }

    /** Called from the 0x5452 response path for CMD=0x02, KEY=0x09. */
    fun onDeviceAck(success: Boolean) {
        handler.post {
            if (!running || ackPackets.isEmpty()) return@post
            val packet = ackPackets.removeFirst()
            handler.removeCallbacks(ackTimeout)
            awaitingDeviceAck = false
            if (!success) {
                retryPackets.addFirst(packet)
                onState("翻译模式：Opus ACK 失败，100 ms 后重发当前数据")
                scheduleRetry()
            } else if (retryPackets.isEmpty()) {
                // The device ACK is the flow-control signal. Leave 10 ms
                // between normal MTU packets and 1 s between audio loops.
                scheduleNextAfter(if (packetEndsLoop) LOOP_GAP_MS else PACKET_GAP_MS)
            }
        }
    }

    private fun scheduleRetry() {
        if (!running) return
        handler.removeCallbacks(retryPending)
        handler.postDelayed(retryPending, 100L)
    }

    private fun scheduleNextAfter(delayMs: Long) {
        if (!running) return
        val target = SystemClock.uptimeMillis() + delayMs
        nextSendAtMs = maxOf(nextSendAtMs, target)
        handler.removeCallbacks(sendNext)
        handler.postDelayed(sendNext, (nextSendAtMs - SystemClock.uptimeMillis()).coerceAtLeast(0L))
    }

    private val sendNext = object : Runnable {
        override fun run() {
            if (!running) return
            val waitMs = nextSendAtMs - SystemClock.uptimeMillis()
            if (waitMs > 0L) {
                handler.postDelayed(this, waitMs)
                return
            }
            if (bleWriteBusy || awaitingDeviceAck || retryPackets.isNotEmpty()) return
            try {
                if (loopBoundaryPending) {
                    frameInput?.close()
                    frameInput = appContext.resources.openRawResource(R.raw.translation_audio_frames)
                    loops++
                    framesInLoop = 0L
                    loopBoundaryPending = false
                    onState("翻译模式：开始第 ${loops} 轮音频")
                }
                // Fill one protocol packet up to the negotiated ATT payload
                // size. Each item is [OpusLen LE:2][Opus data]. The glasses
                // ACK the complete packet, providing back-pressure.
                val maxPayload = (ble.maxWritePayload() - PROTOCOL_OVERHEAD).coerceAtLeast(2)
                val batch = java.io.ByteArrayOutputStream(maxPayload)
                var batchFrames = 0L
                var minFrameBytes = Int.MAX_VALUE
                var maxFrameBytes = 0
                while (batch.size() < maxPayload) {
                    val frame = pendingFrame ?: encodeNextFrame()
                    if (batchFrames > 0L && batch.size() + frame.size > maxPayload) {
                        pendingFrame = frame
                        break
                    }
                    batch.write(frame)
                    pendingFrame = null
                    batchFrames++
                    val opusBytes = frame.size - 2
                    minFrameBytes = minOf(minFrameBytes, opusBytes)
                    maxFrameBytes = maxOf(maxFrameBytes, opusBytes)
                    frames++
                    framesInLoop++
                    if (framesInLoop >= SOURCE_FRAME_COUNT) {
                        loopBoundaryPending = true
                    }
                    if (loopBoundaryPending) break
                    if (batch.size() >= maxPayload) break
                }
                if (batchFrames == 0L) throw IllegalStateException("Opus 帧编码失败")
                val packet = FactoryProtocol.audioStream(batch.toByteArray())
                packets++
                lastPacketFrames = batchFrames
                packetEndsLoop = loopBoundaryPending
                ackPackets.addLast(packet)
                awaitingDeviceAck = true
                sendPacket(packet, isRetry = false)
                if (packets == 1L || packets % 10L == 0L) {
                    onState("翻译模式：第 ${packets} 包，${batch.size()} B，含 ${batchFrames} 帧，Opus 长度 ${minFrameBytes}~${maxFrameBytes} B；累计 ${frames} 帧；第 ${loops} 轮")
                }
            } catch (e: Exception) {
                onState("翻译模式发送异常：${e.message ?: e.javaClass.simpleName}")
                stop()
            }
        }
    }

    /** Serialize ATT writes; the device ACK releases the next audio packet. */
    private fun sendPacket(packet: ByteArray, isRetry: Boolean) {
        if (!running || bleWriteBusy) return
        bleWriteBusy = true
        ble.send(packet) { ok ->
            handler.post {
                bleWriteBusy = false
                if (!running) return@post
                if (!ok) {
                    handler.removeCallbacks(ackTimeout)
                    if (isRetry && ackPackets.firstOrNull() === packet) ackPackets.removeFirst()
                    else ackPackets.remove(packet)
                    awaitingDeviceAck = false
                    retryPackets.addFirst(packet)
                    scheduleRetry()
                }
                // A successful GATT write only means the packet reached the
                // phone's BLE stack.  The next frame is released by
                // onDeviceAck() after the glasses accept this frame.
                if (ok && awaitingDeviceAck && ackPackets.firstOrNull() === packet) {
                    handler.postDelayed(ackTimeout, ACK_TIMEOUT_MS)
                }
                // Some devices can send the protocol ACK before Android reports
                // the GATT write callback. In that case onDeviceAck() already
                // released the packet; continue once the ATT write is done.
                if (ok && !awaitingDeviceAck && retryPackets.isEmpty()) {
                    scheduleNextAfter(if (packetEndsLoop) LOOP_GAP_MS else PACKET_GAP_MS)
                }
            }
        }
        // BleTransport invokes the callback for both immediate rejection and
        // asynchronous GATT write failure, so the callback owns retry handling.
    }

    private companion object {
        const val FRAME_DURATION_MS = 20L
        const val PROTOCOL_OVERHEAD = 10 // BB/status/index/length/cmd/key/CRC
        const val ACK_TIMEOUT_MS = 300L
        const val PACKET_GAP_MS = 10L
        const val LOOP_GAP_MS = 1000L
        const val SOURCE_FRAME_COUNT = 201L
        const val MAX_OPUS_FRAME_SIZE = 1500
    }

    /** Read one complete prebuilt [length][Opus] item; never split it here. */
    private fun encodeNextFrame(): ByteArray {
        val source = frameInput ?: throw IllegalStateException("Opus 帧资源未打开")
        val lo = source.read()
        if (lo < 0) {
            source.close()
            frameInput = appContext.resources.openRawResource(R.raw.translation_audio_frames)
            loops++
            onState("翻译模式：开始第 ${loops} 轮音频")
            return encodeNextFrame()
        }
        val hi = source.read()
        if (hi < 0) throw IllegalStateException("Opus 帧长度不完整")
        val len = lo or (hi shl 8)
        if (len <= 0 || len > MAX_OPUS_FRAME_SIZE) throw IllegalStateException("Opus 帧长度异常：${len}")
        val frame = ByteArray(len + 2)
        frame[0] = lo.toByte(); frame[1] = hi.toByte()
        var off = 0
        while (off < len) {
            val n = source.read(frame, off + 2, len - off)
            if (n <= 0) throw IllegalStateException("Opus 帧数据不完整")
            off += n
        }
        // Notify the caller once for each source frame. Retries reuse the
        // already-built packet and therefore do not create duplicate captures.
        onOpusFrame?.invoke(frame.copyOfRange(2, frame.size))
        return frame
    }

}
