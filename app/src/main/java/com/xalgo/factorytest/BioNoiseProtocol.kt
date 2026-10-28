package com.xalgo.factorytest

/** Payload layouts shared with AtaTestTool's BioElectrodeCheck and HandleBioRawData. */
object BioNoiseProtocol {
    sealed class Level(val label: String) {
        data object UNKNOWN : Level("等待")
        data object NORMAL : Level("正常")
        data object HIGH : Level("偏高")
        data object ABNORMAL : Level("异常")
    }
    val names = listOf("EL1", "EL2", "EL3", "EL4", "EL5", "EL6", "RLD")
    data class Samples(val channel: Int, val values: IntArray)

    fun samples(payload: ByteArray): Samples? {
        if (payload.size < 10 || (payload.size - 6) % 4 != 0) return null
        val channel = when (payload[0].toInt() and 255) { 11 -> 0; 20 -> 1; 21 -> 2; else -> return null }
        return Samples(channel, IntArray((payload.size - 6) / 4) { FactoryProtocol.i32(payload, 6 + it * 4) })
    }

    fun electrodes(payload: ByteArray): List<Level>? {
        if (payload.isEmpty() || payload[0].toInt() != 1) return null
        val levels = MutableList<Level>(7) { Level.UNKNOWN }
        fun byte(i: Int) = payload[i].toInt() and 255
        if (payload.size == 8) {
            val mapping = intArrayOf(2, 3, 4, 5, 0, 1, 6)
            repeat(7) { i ->
                levels[mapping[i]] = when (byte(i + 1)) {
                    i * 2 + 1 -> Level.NORMAL
                    i * 2 + 2 -> Level.ABNORMAL
                    else -> Level.UNKNOWN
                }
            }
            return levels
        }
        // v2: result, version, channel count, channel records, electrode count, records, trailer.
        if (payload.size < 7 || byte(2) != 2) return null
        var pos = 4 + byte(3) * 4
        if (pos >= payload.size) return null
        val count = byte(pos++)
        if (payload.size - pos != count * 4 + 2) return null
        val seen = BooleanArray(7)
        repeat(count) {
            val id = byte(pos)
            val index = when (id) { in 0..5 -> id; 8 -> 6; else -> -1 }
            if (index >= 0) {
                if (seen[index]) return null
                seen[index] = true
                levels[index] = when (byte(pos + 1)) {
                    1 -> Level.NORMAL
                    2 -> Level.HIGH
                    3, 4 -> Level.ABNORMAL
                    else -> Level.UNKNOWN
                }
            }
            pos += 4
        }
        return levels
    }
}
