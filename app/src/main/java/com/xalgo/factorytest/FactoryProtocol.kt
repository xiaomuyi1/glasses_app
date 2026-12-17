package com.xalgo.factorytest

import java.nio.ByteBuffer
import java.nio.ByteOrder

object FactoryProtocol {
    const val SERVICE_UUID = "00005450-0000-1000-8000-00805f9b34fb"
    const val WRITE_UUID = "00005451-0000-1000-8000-00805f9b34fb"
    const val NOTIFY_UUID = "00005452-0000-1000-8000-00805f9b34fb"
    const val DATA_UUID = "00005453-0000-1000-8000-00805f9b34fb"
    const val FILE_UUID = "00005454-0000-1000-8000-00805f9b34fb"
    const val CCCD_UUID = "00002902-0000-1000-8000-00805f9b34fb"
    const val CMD_FACTORY = 0xFF
    const val CMD_FILE = 0x06
    const val CMD_STREAM = 0x05
    const val CMD_DEVICE = 0x05
    const val KEY_DEVICE_STATUS = 0x01
    const val CMD_GET = 0x03
    const val CMD_SET = 0x02
    const val KEY_SYS_WORK = 0x08
    const val KEY_AUDIO_STREAM_PLAY = 0x09
    const val KEY_MUSIC_VOLUME = 0x03
    const val SYS_WORK_TRANSLATE = 2
    const val SYS_WORK_PLAY_MEETING = 5
    const val KEY_MODE = 0x01
    const val KEY_TIME = 0x01
    const val KEY_WORK_STATUS = 0x15
    const val KEY_VERSION = 0x02
    const val KEY_LED = 0x05
    const val KEY_BLE_NON_SIGNALING = 0x07
    const val KEY_BATTERY = 0x08
    const val KEY_CHARGE = 0x09
    const val KEY_PPG = 0x0A
    const val KEY_GSENSOR = 0x0B
    const val KEY_TEMP = 0x0D
    const val KEY_NAND = 0x0D
    const val KEY_DMIC = 0x0C
    const val KEY_VAD = 0x12
    const val KEY_SPEAKER = 0x13
    const val KEY_MIC_RAW = 0x14
    const val KEY_MIC_DATA = 0x04
    const val KEY_BIO = 0x0A
    const val KEY_WEAR = 0x09
    const val KEY_FILE_SEARCH = 0x01
    const val KEY_FILE_READ = 0x02
    const val KEY_FILE_DATA = 0x08

    fun crc16(bytes: ByteArray, length: Int = bytes.size): Int {
        var crc = 0xFFFF
        for (i in 0 until length) {
            crc = crc xor (bytes[i].toInt() and 0xFF)
            repeat(8) { crc = if ((crc and 1) != 0) (crc ushr 1) xor 0xA001 else crc ushr 1 }
        }
        return crc and 0xFFFF
    }
    fun frame(cmd: Int, key: Int, payload: ByteArray = byteArrayOf()): ByteArray {
        val n = 2 + payload.size
        val out = ByteArray(n + 8)
        out[0] = 0xBB.toByte(); out[1] = 2; out[2] = 0; out[3] = 0
        out[4] = n.toByte(); out[5] = (n ushr 8).toByte(); out[6] = cmd.toByte(); out[7] = key.toByte()
        payload.copyInto(out, 8)
        val c = crc16(out, out.size - 2); out[out.size - 2] = c.toByte(); out[out.size - 1] = (c ushr 8).toByte()
        return out
    }
    fun hex(data: ByteArray) = data.joinToString(" ") { "%02X".format(it.toInt() and 255) }
    fun enter() = frame(CMD_FACTORY, KEY_MODE, byteArrayOf(1))
    fun exit() = frame(CMD_FACTORY, KEY_MODE, byteArrayOf(0))
    fun version() = frame(CMD_FACTORY, KEY_VERSION)
    fun streamStart() = frame(CMD_STREAM, 2, byteArrayOf(4, 1))
    fun streamStop() = frame(CMD_STREAM, 2, byteArrayOf(4, 2))
    fun queryWear() = frame(CMD_GET, KEY_WEAR)
    /** 产测导通检测：CMD=0xFF、KEY=0x0A、Mode=3，检测图片对应的 EL1+EL2+RLD。 */
    fun queryAfeConductivity() = frame(CMD_FACTORY, KEY_BIO, byteArrayOf(3, 1, 2))
    fun getMusicVolume() = frame(CMD_GET, KEY_MUSIC_VOLUME)
    /** 音量控制：0 减一级，1 加一级；设备音量范围为 1～10。 */
    fun setMusicVolume(volumeCtrl: Int) = frame(CMD_SET, KEY_MUSIC_VOLUME, byteArrayOf((volumeCtrl and 1).toByte()))
    fun command(key: Int, payload: ByteArray = byteArrayOf()) = frame(CMD_FACTORY, key, payload)
    fun micRawStart(mic: Int) = command(KEY_MIC_RAW, byteArrayOf(1, mic.toByte()))
    fun micRawStop(mic: Int) = command(KEY_MIC_RAW, byteArrayOf(0, mic.toByte()))
    fun devicePower(mode: Int) = frame(CMD_DEVICE, KEY_DEVICE_STATUS, byteArrayOf(mode.toByte()))
    /** Restore device settings to factory defaults (CMD=0x05, KEY=0x01, mode=0x04). */
    fun restoreFactory() = devicePower(4)
    /** Set device clock. year is little-endian; zone is UTC offset in 15-minute units. */
    fun setTime(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int, week: Int, zone: Int): ByteArray {
        val payload = byteArrayOf(
            (year and 0xFF).toByte(),
            ((year ushr 8) and 0xFF).toByte(),
            month.toByte(), day.toByte(), hour.toByte(), minute.toByte(), second.toByte(),
            week.toByte(), zone.toByte()
        )
        return frame(CMD_SET, KEY_TIME, payload)
    }
    fun workStatus() = frame(CMD_FACTORY, KEY_WORK_STATUS)
    fun fileSearch(type: Int = 1, page: Int = 1) = frame(CMD_FILE, KEY_FILE_SEARCH, byteArrayOf(type.toByte(), page.toByte(), (page ushr 8).toByte()))
    fun fileRead(path: String) = frame(CMD_FILE, KEY_FILE_READ, path.toByteArray(Charsets.UTF_8) + byteArrayOf(0))
    fun sysWork(mode: Int, status: Int = 1) = frame(CMD_SET, KEY_SYS_WORK, byteArrayOf(mode.toByte(), status.toByte()))
    fun audioStream(payload: ByteArray) = frame(CMD_SET, KEY_AUDIO_STREAM_PLAY, payload)

    data class Parsed(val cmd: Int, val key: Int, val payload: ByteArray, val raw: ByteArray, val status: Int = 0, val index: Int = 0)
    fun parse(frame: ByteArray): Parsed? {
        if (frame.size < 10 || frame[0] != 0xBB.toByte()) return null
        val n = (frame[4].toInt() and 255) or ((frame[5].toInt() and 255) shl 8)
        if (n + 8 != frame.size || crc16(frame, frame.size - 2) != ((frame[frame.size-2].toInt() and 255) or ((frame[frame.size-1].toInt() and 255) shl 8))) return null
        val status = frame[1].toInt() and 255
        val index = (frame[2].toInt() and 255) or ((frame[3].toInt() and 255) shl 8)
        return Parsed(frame[6].toInt() and 255, frame[7].toInt() and 255, frame.copyOfRange(8, frame.size - 2), frame, status, index)
    }
    fun u16(a: ByteArray, i: Int) = (a[i].toInt() and 255) or ((a[i+1].toInt() and 255) shl 8)
    fun i16(a: ByteArray, i: Int) = u16(a, i).let { if (it and 0x8000 != 0) it - 65536 else it }
    fun i32(a: ByteArray, i: Int) = ByteBuffer.wrap(a, i, 4).order(ByteOrder.LITTLE_ENDIAN).int
    fun u32(a: ByteArray, i: Int) = ByteBuffer.wrap(a, i, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
}

class FrameParser(private val onFrame: (FactoryProtocol.Parsed) -> Unit, private val onCrcError: () -> Unit) {
    private val buf = ArrayList<Byte>()
    fun reset() = buf.clear()
    fun feed(data: ByteArray) {
        data.forEach { buf.add(it) }
        while (true) {
            while (buf.isNotEmpty() && buf[0] != 0xBB.toByte()) buf.removeAt(0)
            if (buf.size < 6) return
            val n = (buf[4].toInt() and 255) or ((buf[5].toInt() and 255) shl 8)
            val total = n + 8
            if (total < 10 || total > 16384) { buf.removeAt(0); continue }
            if (buf.size < total) return
            val f = ByteArray(total) { buf.removeAt(0) }
            val p = FactoryProtocol.parse(f)
            if (p != null) onFrame(p) else onCrcError()
        }
    }
}
