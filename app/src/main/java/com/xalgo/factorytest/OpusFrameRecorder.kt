package com.xalgo.factorytest

import android.content.Context
import android.os.Environment
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Persists the raw Opus frames used by the audio stream.
 *
 * The format matches the app's audio protocol: every frame is written as a
 * two-byte little-endian length followed by the Opus payload. This lets the
 * saved file be replayed by the same frame reader used for meeting audio.
 */
class OpusFrameRecorder(context: Context, label: String) : AutoCloseable {
    private val lock = Any()
    private val directory = File(
        context.applicationContext.getExternalFilesDir(Environment.DIRECTORY_MUSIC),
        "OpusRecordings"
    ).apply { mkdirs() }
    val file: File = File(directory, "${safeLabel(label)}_${timestamp()}.opus")
    val playableFile: File = File(directory, "${file.nameWithoutExtension}_playable.opus")
    private val output = BufferedOutputStream(FileOutputStream(file))
    private val playableOutput = BufferedOutputStream(FileOutputStream(playableFile))
    private val ogg = OggOpusWriter(playableOutput)
    private var frames = 0L
    private var bytes = 0L
    private var closed = false

    fun appendFrame(opus: ByteArray) {
        if (opus.isEmpty()) return
        synchronized(lock) {
            if (closed) return
            val length = opus.size
            output.write(length and 0xff)
            output.write((length ushr 8) and 0xff)
            output.write(opus)
            ogg.append(opus)
            frames++
            bytes += opus.size
            if (frames % 20L == 0L) output.flush()
        }
    }

    fun frameCount(): Long = synchronized(lock) { frames }
    fun opusBytes(): Long = synchronized(lock) { bytes }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            try { output.flush() } catch (_: Exception) { }
            try { output.close() } catch (_: Exception) { }
            try { ogg.close() } catch (_: Exception) { }
            try { playableOutput.close() } catch (_: Exception) { }
        }
    }

    private companion object {
        fun timestamp(): String = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        fun safeLabel(value: String): String = value.replace(Regex("[^A-Za-z0-9_-]+"), "_").trim('_').ifBlank { "audio" }
    }
}

/** Minimal Ogg Opus muxer for 16 kHz mono, 20 ms packets. */
private class OggOpusWriter(private val output: OutputStream) {
    private val serial = (System.nanoTime().toInt())
    private var sequence = 0
    private var granule = 0L
    private var pending: ByteArray? = null

    init {
        writePage(0x02, 0L, opusHead())
        writePage(0x00, 0L, opusTags())
    }

    fun append(packet: ByteArray) {
        pending?.let { writePage(0x00, granule, it) }
        pending = packet.copyOf()
        // Ogg Opus granule positions use the mandatory 48 kHz clock. A
        // 20 ms packet advances it by 960 samples, even for 16 kHz input.
        granule += 960L
    }

    fun close() {
        pending?.let { writePage(0x04, granule, it) }
        pending = null
        output.flush()
    }

    private fun opusHead(): ByteArray = byteArrayOf(
        *"OpusHead".toByteArray(Charsets.US_ASCII),
        1, 1, 0x38, 0x01, // version, channels, pre-skip (312 samples)
        0x80.toByte(), 0x3e.toByte(), 0, 0, // input rate 16000 Hz
        0, 0, // output gain
        0 // mapping family: RTP single stream
    )

    private fun opusTags(): ByteArray {
        val vendor = "FactoryTest".toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream()
        // OpusTags is a required packet signature for Ogg Opus readers.
        out.write("OpusTags".toByteArray(Charsets.US_ASCII))
        writeIntLE(out, vendor.size)
        out.write(vendor)
        writeIntLE(out, 0)
        return out.toByteArray()
    }

    private fun writePage(type: Int, granulePosition: Long, packet: ByteArray) {
        val lacing = ArrayList<Int>()
        var remaining = packet.size
        while (remaining >= 255) { lacing += 255; remaining -= 255 }
        lacing += remaining
        val body = ByteArrayOutputStream(packet.size)
        body.write(packet)
        val header = ByteArrayOutputStream(27 + lacing.size)
        header.write("OggS".toByteArray(Charsets.US_ASCII))
        header.write(0)
        header.write(type)
        writeLongLE(header, granulePosition)
        writeIntLE(header, serial)
        writeIntLE(header, sequence++)
        writeIntLE(header, 0)
        header.write(lacing.size)
        lacing.forEach { header.write(it) }
        val page = ByteArrayOutputStream(header.size() + body.size())
        page.write(header.toByteArray())
        page.write(body.toByteArray())
        val bytes = page.toByteArray()
        val crc = oggCrc(bytes)
        bytes[22] = (crc and 0xff).toByte()
        bytes[23] = ((crc ushr 8) and 0xff).toByte()
        bytes[24] = ((crc ushr 16) and 0xff).toByte()
        bytes[25] = ((crc ushr 24) and 0xff).toByte()
        output.write(bytes)
    }

    private companion object {
        fun writeIntLE(out: ByteArrayOutputStream, value: Int) {
            out.write(value and 0xff); out.write((value ushr 8) and 0xff)
            out.write((value ushr 16) and 0xff); out.write((value ushr 24) and 0xff)
        }
        fun writeLongLE(out: ByteArrayOutputStream, value: Long) {
            for (i in 0..7) out.write((value ushr (i * 8)).toInt() and 0xff)
        }
        fun oggCrc(data: ByteArray): Int {
            var crc = 0
            for (byte in data) {
                crc = crc xor ((byte.toInt() and 0xff) shl 24)
                repeat(8) { crc = if ((crc and 0x80000000.toInt()) != 0) (crc shl 1) xor 0x04c11db7 else crc shl 1 }
            }
            return crc
        }
    }
}
