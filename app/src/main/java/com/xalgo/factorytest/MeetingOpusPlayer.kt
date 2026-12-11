package com.xalgo.factorytest

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.HandlerThread
import com.theeasiestway.opus.Constants
import com.theeasiestway.opus.Opus
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Native libopus decoder for the glasses' 16 kHz mono, 320-sample frames. */
class MeetingOpusPlayer(
    private val onError: (String) -> Unit = {},
    private val onStats: (String) -> Unit = {},
    private val onPcm: (ByteArray) -> Unit = {},
    private val playLocal: Boolean = true
) {
    private val thread = HandlerThread("meeting-opus-player")
    private val handler: Handler
    private val playbackThread = HandlerThread("meeting-opus-playback")
    private val playbackHandler: Handler
    private val opus = Opus()
    private var track: AudioTrack? = null
    // At 16 kHz, 320 samples are 20 ms. Prebuffer about 0.5 seconds and keep
    // extra room for short BLE delivery bursts.
    private val pcmQueue = LinkedBlockingQueue<ByteArray>(60)
    private val prebufferFrames = 25
    @Volatile private var prebuffering = true
    @Volatile private var started = false
    private var inputFrames = 0L
    private var outputBytes = 0L

    init {
        thread.start()
        handler = Handler(thread.looper)
        playbackThread.start()
        playbackHandler = Handler(playbackThread.looper)
    }

    fun start() {
        handler.post {
            if (started) return@post
            val ret = opus.decoderInit(Constants.SampleRate._16000(), Constants.Channels.mono())
            if (ret != 0) {
                onError("libopus 解码器初始化失败：$ret")
                return@post
            }
            inputFrames = 0L
            outputBytes = 0L
            pcmQueue.clear()
            prebuffering = true
            if (playLocal) {
                try {
                    val min = AudioTrack.getMinBufferSize(16000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
                    track = AudioTrack.Builder()
                        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                        .setAudioFormat(AudioFormat.Builder().setSampleRate(16000).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                        .setBufferSizeInBytes(maxOf(min * 8, 32000))
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .build()
                    track?.setVolume(1.0f)
                    track?.play()
                } catch (e: Exception) {
                    try { opus.decoderRelease() } catch (_: Exception) { }
                    onError("PCM 播放初始化失败：${e.message ?: e.javaClass.simpleName}")
                    return@post
                }
            }
            started = true
            if (playLocal) {
                playbackHandler.removeCallbacks(playbackLoop)
                playbackHandler.post(playbackLoop)
                onStats("libopus 已启动：16 kHz 单声道，实时播放")
            } else {
                onStats("libopus 已启动：16 kHz 单声道，送给中文识别")
            }
        }
    }

    fun push(packet: ByteArray) {
        if (packet.isEmpty()) return
        handler.post {
            if (!started) return@post
            try {
                val decoded = opus.decode(packet, Constants.FrameSize._320(), 0)
                if (decoded == null || decoded.isEmpty()) {
                    onError("libopus 解码返回空数据，长度=${packet.size} B")
                    return@post
                }
                // Decode quickly and let the dedicated playback thread consume a
                // few frames of PCM. This absorbs normal BLE delivery jitter.
                onPcm(decoded.copyOf())
                if (playLocal && !pcmQueue.offer(decoded)) {
                    pcmQueue.poll()
                    pcmQueue.offer(decoded)
                }
                inputFrames++
                outputBytes += decoded.size
                if (inputFrames == 1L || inputFrames % 20L == 0L) {
                    onStats("libopus 已解码 $inputFrames 帧，PCM 输出 ${outputBytes} B")
                }
            } catch (e: Exception) {
                onError("libopus 解码异常：${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    fun stop() {
        started = false
        handler.post {
            try { opus.decoderRelease() } catch (_: Exception) { }
            thread.quitSafely()
        }
        pcmQueue.clear()
        playbackHandler.post { releaseTrack() }
        playbackThread.quitSafely()
    }

    fun stopAndPlay() {
        started = false
        handler.post {
            try { opus.decoderRelease() } catch (_: Exception) { }
            onStats("实时 PCM 播放已停止，共输出 ${outputBytes} B")
            thread.quitSafely()
        }
        pcmQueue.clear()
        playbackHandler.post { releaseTrack() }
        playbackThread.quitSafely()
    }

    private val playbackLoop = object : Runnable {
        override fun run() {
            if (!started) return
            if (prebuffering && pcmQueue.size < prebufferFrames) {
                playbackHandler.postDelayed(this, 5L)
                return
            }
            prebuffering = false
            val pcm = try { pcmQueue.poll(50, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { null }
            if (pcm != null && started) {
                try {
                    val written = track?.write(pcm, 0, pcm.size, AudioTrack.WRITE_BLOCKING) ?: -1
                    if (written < 0) onError("PCM 播放失败：$written")
                } catch (e: Exception) {
                    if (started) onError("PCM 播放异常：${e.message ?: e.javaClass.simpleName}")
                }
            }
            if (started) playbackHandler.post(this)
        }
    }

    private fun releaseTrack() {
        playbackHandler.removeCallbacks(playbackLoop)
        try { track?.stop() } catch (_: Exception) { }
        try { track?.release() } catch (_: Exception) { }
        track = null
    }
}

class MeetingOpusParser(
    private val onFrame: (ByteArray) -> Unit,
    private val onHeader: (Int) -> Unit = {}
) {
    private var buffer = ByteArray(0)
    fun reset() { buffer = ByteArray(0) }
    fun feed(data: ByteArray) {
        if (data.isEmpty()) return
        buffer += data
        while (buffer.size >= 2) {
            val len = (buffer[0].toInt() and 255) or ((buffer[1].toInt() and 255) shl 8)
            val total = len + 2
            if (len <= 0 || len > 1500) { buffer = buffer.copyOfRange(1, buffer.size); continue }
            if (buffer.size < total) return
            onHeader(2)
            onFrame(buffer.copyOfRange(2, total))
            buffer = buffer.copyOfRange(total, buffer.size)
        }
    }
}
