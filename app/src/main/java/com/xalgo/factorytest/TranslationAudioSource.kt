package com.xalgo.factorytest

import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Environment
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * One playable translation track.
 *
 * [binFile] is `null` for the bundled `music_1.wav` frame bundle stored in
 * res/raw; otherwise it points at a cache file produced by [TranslationAudio].
 */
data class TranslationTrack(
    val label: String,
    val binFile: File?,
    val frameCount: Long,
    val durationMs: Long
) {
    val durationSeconds: Float get() = durationMs / 1000f
}

/**
 * Turns any WAV file into the frame bundle the glasses expect:
 * 16 kHz mono, 20 ms Opus frames, each stored as [length LE:2][Opus data].
 *
 * The bundled `music_1.wav` is the default source so the factory UI always has
 * something to play; an operator can swap in another WAV at runtime instead of
 * rebuilding the APK.
 */
object TranslationAudio {
    const val SAMPLE_RATE = 16_000
    const val FRAME_MS = 20
    const val SAMPLES_PER_FRAME = SAMPLE_RATE * FRAME_MS / 1000
    const val BITRATE = 32_000
    const val BUILTIN_FRAMES = 12_602L
    /** Guard against picking a multi-GB file by accident. */
    private const val MAX_WAV_BYTES = 80 * 1024 * 1024

    fun builtin(): TranslationTrack = TranslationTrack(
        label = "music_1.wav（内置）",
        binFile = null,
        frameCount = BUILTIN_FRAMES,
        durationMs = BUILTIN_FRAMES * FRAME_MS
    )

    fun cacheDir(context: Context): File =
        File(context.getExternalFilesDir(Environment.DIRECTORY_MUSIC), "TranslationAudio")
            .apply { mkdirs() }

    /**
     * Decodes [input] (RIFF/WAVE), resamples to 16 kHz mono and re-encodes it
     * with the platform Opus encoder. Blocking: call it off the UI thread.
     */
    fun convert(
        context: Context,
        input: InputStream,
        displayName: String,
        onProgress: (Int) -> Unit = {},
        keep: File? = null
    ): TranslationTrack {
        val wav = WavData.read(input)
        val mono = wav.resampleToSampleRate(SAMPLE_RATE)
        if (mono.isEmpty()) throw IllegalArgumentException("WAV 中没有音频数据")
        val frames = ((mono.size + SAMPLES_PER_FRAME - 1) / SAMPLES_PER_FRAME).toLong()
        val dir = cacheDir(context)
        // One cached track is enough for the factory line; drop stale ones but
        // never the track the operator is currently using.
        dir.listFiles()?.forEach { if (keep == null || it.absolutePath != keep.absolutePath) it.delete() }
        val safeName = displayName
            .substringBeforeLast('.')
            .replace(Regex("[^A-Za-z0-9_\\-\\u4e00-\\u9fa5]+"), "_")
            .trim('_')
            .ifBlank { "audio" }
        val bin = File(dir, "${safeName}_${frames}帧.bin")
        encodeOpusFrames(mono, bin, frames, onProgress)
        return TranslationTrack(
            label = displayName,
            binFile = bin,
            frameCount = frames,
            durationMs = frames * FRAME_MS
        )
    }

    private fun encodeOpusFrames(
        mono: FloatArray,
        bin: File,
        frames: Long,
        onProgress: (Int) -> Unit
    ) {
        val format = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_OPUS, SAMPLE_RATE, 1
        ).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, BITRATE)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, SAMPLES_PER_FRAME * 2)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var samplePos = 0
            var written = 0L
            var eosQueued = false
            var idleAfterEos = 0
            BufferedOutputStream(FileOutputStream(bin), 1 shl 16).use { out ->
                val pcm = ByteArray(SAMPLES_PER_FRAME * 2)
                while (true) {
                    if (!eosQueued) {
                        val inIndex = codec.dequeueInputBuffer(10_000)
                        if (inIndex >= 0) {
                            val remaining = mono.size - samplePos
                            val count = minOf(SAMPLES_PER_FRAME, remaining)
                            val buffer = codec.getInputBuffer(inIndex)!!
                            buffer.clear()
                            val order = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
                            for (i in 0 until count) {
                                val v = (mono[samplePos + i].coerceIn(-1f, 1f) * 32767f).toInt()
                                order.putShort(i * 2, v.toShort())
                            }
                            // Pad the tail so the decoder always gets 20 ms.
                            for (i in count until SAMPLES_PER_FRAME) order.putShort(i * 2, 0)
                            buffer.put(pcm, 0, SAMPLES_PER_FRAME * 2)
                            val ptsUs = samplePos * 1_000_000L / SAMPLE_RATE
                            val flags = if (remaining <= SAMPLES_PER_FRAME) {
                                eosQueued = true
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            } else 0
                            codec.queueInputBuffer(inIndex, 0, SAMPLES_PER_FRAME * 2, ptsUs, flags)
                            samplePos += count
                        }
                    }
                    val outIndex = codec.dequeueOutputBuffer(info, 10_000)
                    when {
                        outIndex >= 0 -> {
                            if (info.size > 0) {
                                val buffer = codec.getOutputBuffer(outIndex)!!
                                buffer.position(info.offset)
                                buffer.limit(info.offset + info.size)
                                val data = ByteArray(info.size)
                                buffer.get(data)
                                out.write(data.size and 0xff)
                                out.write((data.size ushr 8) and 0xff)
                                out.write(data)
                                written++
                                if (written % 200L == 0L) {
                                    onProgress((written * 100L / frames).toInt().coerceIn(0, 99))
                                }
                            }
                            codec.releaseOutputBuffer(outIndex, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                        }
                        outIndex == MediaCodec.INFO_TRY_AGAIN_LATER && eosQueued -> {
                            // Some encoders need a few empty drains before the
                            // end-of-stream buffer shows up.
                            if (++idleAfterEos > 300) break
                        }
                    }
                }
            }
            onProgress(100)
        } finally {
            try { codec.stop() } catch (_: Exception) { }
            try { codec.release() } catch (_: Exception) { }
        }
    }
}

/** Minimal RIFF/WAVE reader: PCM 8/16/24/32 bit and IEEE float 32/64. */
private class WavData(
    private val samples: FloatArray,
    private val channels: Int,
    private val sampleRate: Int
) {
    fun resampleToSampleRate(target: Int): FloatArray {
        if (sampleRate == target) return samples
        val ratio = sampleRate.toDouble() / target
        val outLength = (samples.size / ratio).toInt().coerceAtLeast(1)
        val out = FloatArray(outLength)
        if (ratio >= 1.5) {
            // Crude box filter: enough anti-aliasing for a factory test tone.
            val width = ratio.toInt().coerceAtLeast(1)
            for (i in 0 until outLength) {
                val start = (i * ratio).toInt()
                var sum = 0f
                var count = 0
                var k = start
                while (k < minOf(start + width, samples.size)) {
                    sum += samples[k]
                    count++
                    k++
                }
                out[i] = if (count > 0) sum / count else 0f
            }
        } else {
            for (i in 0 until outLength) {
                val position = i * ratio
                val base = position.toInt()
                val frac = (position - base).toFloat()
                val a = samples[minOf(base, samples.size - 1)]
                val b = samples[minOf(base + 1, samples.size - 1)]
                out[i] = a + (b - a) * frac
            }
        }
        return out
    }

    companion object {
        fun read(input: InputStream): WavData {
            val bytes = input.readBytes()
            require(bytes.size in 45..MAX_BYTES) { "WAV 文件大小异常（${bytes.size} B）" }
            fun u8(i: Int) = bytes[i].toInt() and 0xff
            fun u16(i: Int) = u8(i) or (u8(i + 1) shl 8)
            fun u32(i: Int): Long = (u16(i).toLong()) or (u16(i + 2).toLong() shl 16)
            fun tag(i: Int) = String(bytes, i, 4, Charsets.US_ASCII)
            require(tag(0) == "RIFF" && tag(8) == "WAVE") { "不是有效的 WAV 文件" }

            var fmt = -1
            var fmtSize = 0
            var data = -1
            var dataSize = 0
            var pos = 12
            while (pos + 8 <= bytes.size) {
                val id = tag(pos)
                val size = u32(pos + 4).toInt()
                if (size < 0) break
                if (id == "fmt ") {
                    fmt = pos + 8
                    fmtSize = size
                } else if (id == "data") {
                    data = pos + 8
                    dataSize = minOf(size, bytes.size - (pos + 8))
                }
                pos += 8 + size + (size and 1)
            }
            require(fmt > 0 && data > 0 && dataSize > 0) { "WAV 缺少 fmt/data 块" }

            var tagValue = u16(fmt)
            val channels = u16(fmt + 2)
            val rate = u32(fmt + 4).toInt()
            val blockAlign = u16(fmt + 12)
            val bits = u16(fmt + 14)
            if (tagValue == 0xFFFE && fmtSize >= 40) tagValue = u16(fmt + 24)
            require(channels in 1..8 && rate in 8_000..192_000) { "WAV 声道/采样率不支持：${channels}ch $rate Hz" }
            val bytesPerSample = blockAlign / channels
            require(bytesPerSample in 1..8) { "WAV 位深不支持：$bits bit" }
            val floatData = tagValue == 3
            require(floatData || tagValue == 1) { "WAV 编码不支持（format=$tagValue）" }

            val frames = dataSize / blockAlign
            val mono = FloatArray(frames)
            val order = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            var offset = data
            for (f in 0 until frames) {
                var sum = 0f
                for (c in 0 until channels) {
                    sum += when {
                        floatData && bytesPerSample == 4 -> order.getFloat(offset)
                        floatData && bytesPerSample == 8 -> order.getDouble(offset).toFloat()
                        bytesPerSample == 1 -> (u8(offset) - 128) / 128f
                        bytesPerSample == 2 -> order.getShort(offset) / 32768f
                        bytesPerSample == 3 -> {
                            val v = u8(offset) or (u8(offset + 1) shl 8) or (u8(offset + 2) shl 16)
                            val signed = if (v and 0x800000 != 0) v - 0x1000000 else v
                            signed / 8388608f
                        }
                        bytesPerSample == 4 -> order.getInt(offset) / 2147483648f
                        else -> 0f
                    }
                    offset += bytesPerSample
                }
                mono[f] = sum / channels
            }
            return WavData(mono, channels, rate)
        }

        private const val MAX_BYTES = 80 * 1024 * 1024
    }
}
