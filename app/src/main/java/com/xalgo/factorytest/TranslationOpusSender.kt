package com.xalgo.factorytest

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import java.io.FileInputStream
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
    // Diagnostics for the on-device "why does it stutter" question.
    private val sentAtMs = HashMap<ByteArray, Long>()
    private var prevSendAtMs = 0L
    private var maxGapMs = 0L
    private var gapSumMs = 0L
    private var gapSamples = 0L
    private var retryAttempts = 0L
    private var ackFailures = 0L
    private var maxAckLatencyMs = -1L
    private var lastSendAtMs = 0L
    // Pacing clock: audio time handed to the device may lead realtime by at
    // most PACE_LEAD_MS, which keeps the device FIFO fed without overflowing it.
    private var paceStartMs = 0L
    private var audioSentMs = 0L
    // Selected audio: null means the bundled music_1.wav frame bundle.
    private var pendingTrack: TranslationTrack? = null
    private var frameFile: java.io.File? = null
    private var trackLabel = TranslationAudio.builtin().label
    // A packet assembled ahead of the pace clock waits here; rebuilding it
    // would consume the same audio frames twice.
    private var readyPacket: ByteArray? = null
    private var readyFrames = 0L
    private var readyBytes = 0
    private var readyMinBytes = 0
    private var readyMaxBytes = 0

    init {
        retryPending = Runnable {
            if (!running || retryPackets.isEmpty()) return@Runnable
            if (bleWriteBusy) {
                // Keep the failed packet pending until the current ATT write
                // completes; the retry still starts after the 500 ms delay.
                handler.postDelayed(retryPending, 10L)
                return@Runnable
            }
            val packet = retryPackets.removeFirst()
            ackPackets.addFirst(packet)
            retryAttempts++
            TranslationTrace.log("RETRY #${retryAttempts} resend ${packet.size} B, inFlight=${ackPackets.size}")
            sendPacket(packet, isRetry = true)
            // Never strand further queued packets: keep the retry chain alive.
            if (retryPackets.isNotEmpty()) scheduleRetry(RETRY_DELAY_ACK_FAILED_MS)
        }
    }

    /** Warns whenever the pipeline stops producing packets for a noticeable time. */
    private val stallWatchdog = object : Runnable {
        override fun run() {
            if (!running) return
            val now = SystemClock.elapsedRealtime()
            val gap = if (lastSendAtMs == 0L) 0L else now - lastSendAtMs
            if (gap >= STALL_WARN_MS) {
                TranslationTrace.log(
                    "STALL no packet for ${gap}ms: inFlight=${ackPackets.size} retryQueued=${retryPackets.size} " +
                        "writeBusy=$bleWriteBusy packets=$packets frames=$frames ackFailures=$ackFailures retries=$retryAttempts"
                )
            }
            if (gap >= STALL_RECOVER_MS && !bleWriteBusy) {
                when {
                    retryPackets.isNotEmpty() -> {
                        TranslationTrace.log("RECOVER kick ${retryPackets.size} queued retr${if (retryPackets.size == 1) "y" else "ies"}")
                        scheduleRetry(0L)
                    }
                    ackPackets.size >= MAX_IN_FLIGHT_PACKETS -> {
                        // ACK never came for the whole window: drop it and resync
                        // instead of sitting silent forever.
                        TranslationTrace.log("RECOVER drop stuck window ${ackPackets.size} packets")
                        ackPackets.clear()
                        sentAtMs.clear()
                        paceStartMs = 0L
                        audioSentMs = 0L
                        handler.post(sendNext)
                    }
                }
            }
            handler.postDelayed(this, STALL_POLL_MS)
        }
    }

    fun start(): Boolean {
        if (running) return true
        return try {
            val track = pendingTrack ?: TranslationAudio.builtin()
            val usable = track.binFile?.takeIf { it.isFile } 
            frameFile = usable
            trackLabel = if (usable == null) TranslationAudio.builtin().label else track.label
            frameInput = openFrames()
            sourceCompleteFrames = if (usable == null) SOURCE_FRAME_COUNT else track.frameCount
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
            ackPackets.clear()
            retryPackets.clear()
            sentAtMs.clear()
            prevSendAtMs = 0L
            maxGapMs = 0L
            gapSumMs = 0L
            gapSamples = 0L
            retryAttempts = 0L
            ackFailures = 0L
            maxAckLatencyMs = -1L
            lastSendAtMs = SystemClock.elapsedRealtime()
            paceStartMs = SystemClock.elapsedRealtime()
            audioSentMs = 0L
            readyPacket = null
            readyFrames = 0L
            readyBytes = 0
            val effectiveDurationMs = sourceCompleteFrames * FRAME_DURATION_MS
            onState(
                "翻译模式：$trackLabel，每轮约 ${effectiveDurationMs / 1000.0f} 秒 / ${sourceCompleteFrames} 帧"
            )
            TranslationTrace.log(
                "SENDER start: track=$trackLabel file=${frameFile?.absolutePath ?: "res/raw"} " +
                    "mtu=${ble.maxWritePayload()} frames=$sourceCompleteFrames maxInFlight=$MAX_IN_FLIGHT_PACKETS"
            )
            handler.post(sendNext)
            handler.postDelayed(stallWatchdog, STALL_POLL_MS)
            true
        } catch (e: Exception) {
            onState("翻译模式启动失败：${e.message ?: e.javaClass.simpleName}")
            TranslationTrace.log("SENDER start failed: ${e.message ?: e.javaClass.simpleName}")
            stop()
            false
        }
    }

    /**
     * Chooses what gets streamed. Ignored while a stream is running so the
     * frame cursor of the current file is never mixed with another one.
     */
    fun setTrack(track: TranslationTrack): Boolean {
        if (running) {
            onState("翻译模式正在播放，请先停止再更换音频")
            return false
        }
        pendingTrack = track
        trackLabel = track.label
        TranslationTrace.log("SENDER setTrack: $trackLabel frames=${track.frameCount} file=${track.binFile?.absolutePath ?: "res/raw"}")
        return true
    }

    fun currentTrackLabel(): String = trackLabel

    /** Opens the selected frame bundle, or the bundled one when none is set. */
    private fun openFrames(): InputStream =
        frameFile?.let { FileInputStream(it) }
            ?: appContext.resources.openRawResource(R.raw.translation_audio_frames)

    fun stop() {
        running = false
        if (packets > 0L) {
            val avgGap = if (gapSamples > 0L) gapSumMs / gapSamples else 0L
            TranslationTrace.log(
                "SENDER stop: packets=$packets frames=$frames loops=$loops maxGap=${maxGapMs}ms " +
                    "avgGap=${avgGap}ms ackFailures=$ackFailures retries=$retryAttempts " +
                    "maxAckLatency=${maxAckLatencyMs}ms inFlightAtStop=${ackPackets.size}"
            )
        }
        pendingFrame = null
        bleWriteBusy = false
        packets = 0L
        loops = 1L
        sourceDurationMs = 0L
        sourceCompleteFrames = 0L
        lastPacketFrames = 0L
        framesInLoop = 0L
        loopBoundaryPending = false
        packetEndsLoop = false
        nextSendAtMs = 0L
        paceStartMs = 0L
        audioSentMs = 0L
        readyPacket = null
        readyFrames = 0L
        readyBytes = 0
        ackPackets.clear()
        retryPackets.clear()
        sentAtMs.clear()
        handler.removeCallbacksAndMessages(null)
        try { frameInput?.close() } catch (_: Exception) { }
        frameInput = null
        frameFile = null
        onState("翻译模式：已停止")
    }

    /** Called from the 0x5452 response path for CMD=0x02, KEY=0x09. */
    fun onDeviceAck(success: Boolean, code: Int = -1) {
        handler.post {
            if (!running || ackPackets.isEmpty()) {
                TranslationTrace.log("ACK code=$code ok=$success IGNORED running=$running inFlight=${ackPackets.size}")
                return@post
            }
            val packet = ackPackets.removeFirst()
            val sentAt = sentAtMs.remove(packet)
            val latency = if (sentAt != null) SystemClock.elapsedRealtime() - sentAt else -1L
            if (latency > maxAckLatencyMs) maxAckLatencyMs = latency
            TranslationTrace.log("ACK code=$code ok=$success latency=${latency}ms inFlight=${ackPackets.size} retryQueued=${retryPackets.size}")
            if (!success) {
                ackFailures++
                retryPackets.addFirst(packet)
                onState("翻译模式：Opus ACK 失败，${RETRY_DELAY_ACK_FAILED_MS / 1000} s 后重发当前数据")
                scheduleRetry(RETRY_DELAY_ACK_FAILED_MS)
            } else if (retryPackets.isEmpty()) {
                // ACK confirms the packet was accepted. Continue filling the
                // device FIFO whenever the bounded in-flight window has room.
                handler.post(sendNext)
            }
        }
    }

    private fun scheduleRetry(delayMs: Long = RETRY_DELAY_MS) {
        if (!running) return
        handler.removeCallbacks(retryPending)
        handler.postDelayed(retryPending, delayMs)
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
            if (bleWriteBusy || retryPackets.isNotEmpty() || ackPackets.size >= MAX_IN_FLIGHT_PACKETS) return
            try {
                if (readyPacket == null) buildNextPacket()
                // Real-time pacing: with no ATT response there is nothing else
                // to throttle the stream, so never run more than PACE_LEAD_MS
                // of audio ahead of the wall clock. A larger lead overflowed the
                // device FIFO and made it answer ACK=1.
                var now = SystemClock.elapsedRealtime()
                val audioMs = readyFrames * FRAME_DURATION_MS
                // After a retry/reconnect the pace clock is far behind, so clamp
                // how much may be refilled at once instead of re-anchoring the
                // clock (re-anchoring looped forever on >400 ms packets).
                val allowed = minOf(now - paceStartMs + PACE_LEAD_MS, audioSentMs + PACE_BURST_MS)
                val waitForPace = audioSentMs + audioMs - allowed
                // A silence run makes one packet longer than PACE_LEAD_MS
                // (e.g. 25 x 20 ms DTX frames = 500 ms); waiting on it would
                // deadlock the pipeline, so an empty FIFO always gets fed.
                if (waitForPace > 0L && ackPackets.isNotEmpty()) {
                    scheduleNextAfter(waitForPace)
                    return
                }
                val packet = readyPacket ?: return
                val packetFrames = readyFrames
                val packetBytes = readyBytes
                val minFrameBytes = readyMinBytes
                val maxFrameBytes = readyMaxBytes
                readyPacket = null
                packets++
                ackPackets.addLast(packet)
                audioSentMs += audioMs
                now = SystemClock.elapsedRealtime()
                lastPacketFrames = packetFrames
                packetEndsLoop = loopBoundaryPending
                val gapMs = if (prevSendAtMs == 0L) 0L else now - prevSendAtMs
                if (prevSendAtMs != 0L) {
                    gapSamples++
                    gapSumMs += gapMs
                    if (gapMs > maxGapMs) maxGapMs = gapMs
                }
                prevSendAtMs = now
                lastSendAtMs = now
                TranslationTrace.log(
                    "PKT #$packets frames=$packetFrames bytes=$packetBytes inFlight=${ackPackets.size} " +
                        "gap=${gapMs}ms audio=${audioMs}ms loop=$loops lead=${audioSentMs - (now - paceStartMs)}ms " +
                        "opus=${minFrameBytes}~${maxFrameBytes}B"
                )
                sendPacket(packet, isRetry = false)
                if (packets == 1L || packets % 10L == 0L) {
                    onState("翻译模式：第 ${packets} 包，${packetBytes} B，含 ${packetFrames} 帧，Opus 长度 ${minFrameBytes}~${maxFrameBytes} B；累计 ${frames} 帧；第 ${loops} 轮")
                }
            } catch (e: Exception) {
                onState("翻译模式发送异常：${e.message ?: e.javaClass.simpleName}")
                stop()
            }
        }
    }

    /**
     * Fills one protocol packet up to the negotiated ATT payload size. Each
     * item is [OpusLen LE:2][Opus data]; the glasses ACK the whole packet.
     */
    private fun buildNextPacket() {
        if (loopBoundaryPending) {
            frameInput?.close()
            frameInput = openFrames()
            loops++
            framesInLoop = 0L
            loopBoundaryPending = false
            onState("翻译模式：$trackLabel 开始第 ${loops} 轮")
        }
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
            if (framesInLoop >= sourceCompleteFrames) loopBoundaryPending = true
            if (loopBoundaryPending) break
            // DTX silence runs shrink every frame to ~3 B, so a size-only limit
            // would build 500 ms packets. The pace gate then has to hold such a
            // packet for its whole length, which let the device FIFO run dry.
            if (batchFrames * FRAME_DURATION_MS >= MAX_PACKET_AUDIO_MS) break
            if (batch.size() >= maxPayload) break
        }
        if (batchFrames == 0L) throw IllegalStateException("Opus 帧编码失败")
        val payload = batch.toByteArray()
        readyPacket = FactoryProtocol.audioStream(payload)
        readyFrames = batchFrames
        readyBytes = payload.size
        readyMinBytes = if (minFrameBytes == Int.MAX_VALUE) 0 else minFrameBytes
        readyMaxBytes = maxFrameBytes
    }

    /** Serialize ATT writes while keeping a bounded audio buffer in flight. */
    private fun sendPacket(packet: ByteArray, isRetry: Boolean) {
        if (!running || bleWriteBusy) return
        bleWriteBusy = true
        val writeStartedAt = SystemClock.elapsedRealtime()
        sentAtMs[packet] = writeStartedAt
        // Audio frames go out without an ATT response; the 0x5452 ACK is the
        // flow control. WRITE_TYPE_DEFAULT stalls ~1 s on this peripheral.
        ble.send(packet, noResponse = true) { ok ->
            handler.post {
                bleWriteBusy = false
                if (!running) return@post
                TranslationTrace.log(
                    "WRITE ok=$ok took=${SystemClock.elapsedRealtime() - writeStartedAt}ms size=${packet.size} retry=$isRetry"
                )
                if (!ok) {
                    sentAtMs.remove(packet)
                    if (isRetry && ackPackets.firstOrNull() === packet) ackPackets.removeFirst()
                    else ackPackets.remove(packet)
                    retryPackets.addFirst(packet)
                    scheduleRetry()
                }
                if (ok && retryPackets.isEmpty()) handler.post(sendNext)
            }
        }
        // BleTransport invokes the callback for both immediate rejection and
        // asynchronous GATT write failure, so the callback owns retry handling.
    }

    private companion object {
        const val FRAME_DURATION_MS = 20L
        const val PROTOCOL_OVERHEAD = 10 // BB/status/index/length/cmd/key/CRC
        // 32 packets hold roughly 1.9 s at the 20 ms Opus frame size even
        // when the negotiated MTU is only 247 bytes.
        const val MAX_IN_FLIGHT_PACKETS = 32
        const val RETRY_DELAY_MS = 500L
        const val STALL_POLL_MS = 500L
        const val STALL_WARN_MS = 800L
        const val STALL_RECOVER_MS = 2_000L
        // Audio handed to the device may lead the wall clock by this much at
        // most (~5 packets of 80 ms) so jitter never starves the FIFO.
        const val PACE_LEAD_MS = 400L
        // Upper bound for a refill burst after a retry/reconnect; keeps the
        // device FIFO (~800 ms) below the point where it answers ACK=1.
        const val PACE_BURST_MS = 800L
        // Upper bound on the audio carried by one packet (10 x 20 ms). Keeps
        // the pause between packets well inside the PACE_LEAD_MS buffer even
        // when a WAV contains long silent stretches of DTX frames.
        const val MAX_PACKET_AUDIO_MS = 200L
        // The glasses answer CMD=0x02/KEY=0x09 with a non-zero payload when
        // they reject the packet; give the device a moment to drain before
        // the same packet is pushed again.
        const val RETRY_DELAY_ACK_FAILED_MS = 1_000L
        // translation_audio_frames.bin is generated from the 252.03 s
        // music_1.wav asset as 16 kHz mono, 20 ms Opus packets.
        const val SOURCE_FRAME_COUNT = 12602L
        const val MAX_OPUS_FRAME_SIZE = 1500
    }

    /** Read one complete prebuilt [length][Opus] item; never split it here. */
    private fun encodeNextFrame(): ByteArray {
        val source = frameInput ?: throw IllegalStateException("Opus 帧资源未打开")
        val lo = source.read()
        if (lo < 0) {
            source.close()
            frameInput = openFrames()
            loops++
            onState("翻译模式：$trackLabel 开始第 ${loops} 轮")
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
