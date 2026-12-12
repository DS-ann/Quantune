package com.dsann.quantune.windows

import javax.sound.sampled.AudioFormat
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/**
 * Ten-band peaking equalizer for signed 16-bit little-endian PCM audio.
 * Each channel owns an independent biquad state so stereo separation is preserved.
 */
object DesktopEqualizer {
    val BAND_FREQUENCIES_HZ = floatArrayOf(31f, 62f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f)
    const val MIN_GAIN_DB = -12f
    const val MAX_GAIN_DB = 12f

    fun applyInPlace(pcm: ByteArray, format: AudioFormat, gainsDb: List<Float>) {
        require(format.encoding == AudioFormat.Encoding.PCM_SIGNED) {
            "Equalizer requires signed PCM audio."
        }
        require(format.sampleSizeInBits == 16 && !format.isBigEndian) {
            "Equalizer requires 16-bit little-endian PCM audio."
        }
        val channels = format.channels.coerceAtLeast(1)
        val frameSize = format.frameSize
        require(frameSize >= channels * 2 && frameSize > 0) {
            "Equalizer received an unsupported PCM frame layout."
        }

        val sampleRate = format.sampleRate.toDouble()
        val bandGains = BAND_FREQUENCIES_HZ.indices.map { index ->
            gainsDb.getOrNull(index)?.coerceIn(MIN_GAIN_DB, MAX_GAIN_DB) ?: 0f
        }
        if (bandGains.all { kotlin.math.abs(it) < 0.01f }) return

        for (channel in 0 until channels) {
            val filters = BAND_FREQUENCIES_HZ.indices.mapNotNull { index ->
                val frequency = BAND_FREQUENCIES_HZ[index].toDouble()
                val gain = bandGains[index].toDouble()
                if (kotlin.math.abs(gain) < 0.01 || frequency >= sampleRate / 2.0) null
                else Biquad.peaking(sampleRate, frequency, q = 1.4, gainDb = gain)
            }

            var frameOffset = 0
            while (frameOffset + frameSize <= pcm.size) {
                val sampleOffset = frameOffset + channel * 2
                val raw = (pcm[sampleOffset].toInt() and 0xFF) or
                    ((pcm[sampleOffset + 1].toInt() and 0xFF) shl 8)
                val signed = if (raw >= 0x8000) raw - 0x10000 else raw

                var sample = signed.toDouble()
                filters.forEach { filter -> sample = filter.process(sample) }
                val bounded = sample.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                pcm[sampleOffset] = (bounded and 0xFF).toByte()
                pcm[sampleOffset + 1] = ((bounded ushr 8) and 0xFF).toByte()
                frameOffset += frameSize
            }
        }
    }

    private class Biquad(
        private val b0: Double,
        private val b1: Double,
        private val b2: Double,
        private val a1: Double,
        private val a2: Double
    ) {
        private var x1 = 0.0
        private var x2 = 0.0
        private var y1 = 0.0
        private var y2 = 0.0

        fun process(input: Double): Double {
            val output = b0 * input + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1
            x1 = input
            y2 = y1
            y1 = output
            return output
        }

        companion object {
            fun peaking(sampleRate: Double, centerFrequency: Double, q: Double, gainDb: Double): Biquad {
                val a = 10.0.pow(gainDb / 40.0)
                val omega = 2.0 * PI * centerFrequency / sampleRate
                val cosine = cos(omega)
                val alpha = sin(omega) / (2.0 * q)
                val a0 = 1.0 + alpha / a
                val b0 = (1.0 + alpha * a) / a0
                val b1 = (-2.0 * cosine) / a0
                val b2 = (1.0 - alpha * a) / a0
                val a1 = (-2.0 * cosine) / a0
                val a2 = (1.0 - alpha / a) / a0
                return Biquad(b0, b1, b2, a1, a2)
            }
        }
    }
}
