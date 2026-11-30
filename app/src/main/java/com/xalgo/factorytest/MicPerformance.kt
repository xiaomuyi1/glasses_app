package com.xalgo.factorytest

import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** PCM data is carried directly in framed CMD=0xFF, KEY=0x04 responses. */

/**
 * Reassembles the firmware's 5453 notifications. V3.04 sends each frame as
 * [0xFF][0x04][640 bytes PCM], split by BLE MTU when necessary.
 */
class MicRawPcmParser(private val onFrame: (ByteArray) -> Unit) {
    private val pcm = ByteArray(640)
    private var pcmSize = 0
    private var prefixState = 0
    private var headerReady = false

    fun reset() {
        pcmSize = 0
        prefixState = 0
        headerReady = false
    }

    fun feed(bytes: ByteArray) {
        for (value in bytes) {
            val b = value.toInt() and 0xFF
            if (!headerReady) {
                if (prefixState == 0) {
                    prefixState = if (b == 0xFF) 1 else 0
                    continue
                }
                if (b == 0x04) {
                    prefixState = 0
                    headerReady = true
                    pcmSize = 0
                    continue
                }
                prefixState = if (b == 0xFF) 1 else 0
                continue
            }
            pcm[pcmSize++] = value
            if (pcmSize == pcm.size) {
                onFrame(pcm.copyOf())
                pcmSize = 0
                prefixState = 0
                headerReady = false
            }
        }
    }
}

data class MicPerformanceResult(
    val pass: Boolean,
    val amplitudePass: Boolean,
    val peakPass: Boolean,
    val frequencyPass: Boolean,
    val rmsDb: Double,
    val peakDb: Double,
    val startHz: Double,
    val endHz: Double,
    val spanHz: Double,
    val coverage: Double,
    val message: String
)

object MicPerformanceAnalyzer {
    /** Analyze the current factory-test stimulus: a 1 kHz fixed sine tone. */
    fun analyzeFixedTone(
        samples: ShortArray,
        minDb: Double,
        maxDb: Double,
        targetHz: Double = 1000.0,
        toleranceHz: Double = 50.0,
        peakMinDb: Double = -14.0,
        peakMaxDb: Double = -6.0
    ): MicPerformanceResult {
        if (samples.size < 1600) {
            return MicPerformanceResult(false, false, false, false, -120.0, -120.0, 0.0, 0.0, 0.0, 0.0, "PCM 数据不足（${samples.size} samples）")
        }
        var sum = 0.0
        var peak = 0
        samples.forEach {
            val v = it.toInt()
            sum += v.toDouble() * v
            peak = max(peak, kotlin.math.abs(v))
        }
        val rms = sqrt(sum / samples.size)
        val rmsDb = 20.0 * log10(max(rms / 32768.0, 1e-9))
        val peakDb = 20.0 * log10(max(peak / 32768.0, 1e-9))

        val win = 512
        val hop = 256
        val detected = ArrayList<Double>()
        var offset = 0
        while (offset + win <= samples.size) {
            var energy = 0.0
            for (n in 0 until win) {
                val v = samples[offset + n].toDouble()
                energy += v * v
            }
            val windowRms = sqrt(energy / win)
            if (windowRms >= 32.0) {
                var bestK = 1
                var best = -1.0
                for (k in 2 until win / 2) {
                    var re = 0.0
                    var im = 0.0
                    for (n in 0 until win) {
                        val w = 0.5 - 0.5 * cos(2.0 * Math.PI * n / (win - 1))
                        val a = samples[offset + n].toDouble() * w
                        val phase = 2.0 * Math.PI * k * n / win
                        re += a * cos(phase)
                        im -= a * sin(phase)
                    }
                    val mag = re * re + im * im
                    if (mag > best) { best = mag; bestK = k }
                }
                detected.add(bestK * 16000.0 / win)
            }
            offset += hop
        }
        val measuredHz = if (detected.isEmpty()) 0.0 else detected.sorted()[detected.size / 2]
        val frequencyPass = detected.size >= 3 && kotlin.math.abs(measuredHz - targetHz) <= toleranceHz
        val amplitudePass = rmsDb in minDb..maxDb
        val peakPass = peakDb in peakMinDb..peakMaxDb
        val pass = amplitudePass && peakPass && frequencyPass
        val message = "RMS %.1f dBFS，峰值 %.1f dBFS；主频 %.1f Hz（目标 %.0f ± %.0f Hz），有效窗口 %d".format(
            rmsDb, peakDb, measuredHz, targetHz, toleranceHz, detected.size
        )
        return MicPerformanceResult(pass, amplitudePass, peakPass, frequencyPass, rmsDb, peakDb, measuredHz, measuredHz, 0.0, detected.size.toDouble(), message)
    }

    fun analyze(samples: ShortArray, minDb: Double, maxDb: Double, minSpanHz: Double = 1500.0): MicPerformanceResult {
        if (samples.size < 1600) return MicPerformanceResult(false, false, false, false, -120.0, -120.0, 0.0, 0.0, 0.0, 0.0, "PCM 数据不足")
        var sum = 0.0
        var peak = 0
        samples.forEach { val v = it.toInt(); sum += v.toDouble() * v; peak = max(peak, kotlin.math.abs(v)) }
        val rms = sqrt(sum / samples.size)
        val rmsDb = 20.0 * log10(max(rms / 32768.0, 1e-9))
        val peakDb = 20.0 * log10(max(peak / 32768.0, 1e-9))

        val win = 512
        val hop = 256
        val freqs = ArrayList<Double>()
        var offset = 0
        while (offset + win <= samples.size) {
            var bestK = 1
            var best = -1.0
            for (k in 2 until win / 2) {
                var re = 0.0
                var im = 0.0
                for (n in 0 until win) {
                    val w = 0.5 - 0.5 * cos(2.0 * Math.PI * n / (win - 1))
                    val a = samples[offset + n].toDouble() * w
                    val phase = 2.0 * Math.PI * k * n / win
                    re += a * cos(phase)
                    im -= a * sin(phase)
                }
                val mag = re * re + im * im
                if (mag > best) { best = mag; bestK = k }
            }
            freqs.add(bestK * 16000.0 / win)
            offset += hop
        }
        val valid = freqs.filter { it in 70.0..7800.0 }
        val coverage = valid.size.toDouble() / max(freqs.size, 1)
        val startHz = valid.take(max(1, valid.size / 5)).averageOrZero()
        val endHz = valid.takeLast(max(1, valid.size / 5)).averageOrZero()
        val span = endHz - startHz
        var rising = 0
        for (i in 1 until valid.size) if (valid[i] >= valid[i - 1] * 0.88) rising++
        val trend = if (valid.size > 1) rising.toDouble() / (valid.size - 1) else 0.0
        val amplitudePass = rmsDb in minDb..maxDb
        val frequencyPass = coverage >= 0.55 && span >= minSpanHz && trend >= 0.55
        val pass = amplitudePass && frequencyPass
        val message = "RMS %.1f dBFS，峰值 %.1f dBFS；频率 %.0f→%.0f Hz，跨度 %.0f Hz，覆盖 %.0f%%，趋势 %.0f%%".format(
            rmsDb, peakDb, startHz, endHz, span, coverage * 100.0, trend * 100.0
        )
        return MicPerformanceResult(pass, amplitudePass, false, frequencyPass, rmsDb, peakDb, startHz, endHz, span, coverage, message)
    }
    private fun List<Double>.averageOrZero() = if (isEmpty()) 0.0 else average()
}
