package com.dsann.quantune.windows

import java.io.File
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioInputStream
import javax.sound.sampled.AudioSystem

/**
 * Small, bounded waveform index for the desktop player.
 *
 * It stores one peak value per time bucket (not decoded audio), so visualization
 * does not keep an additional copy of a complete song in memory.
 */
internal object DesktopWaveformAnalyzer {
    fun analyze(file: File, binCount: Int = 512): List<Float> {
        require(binCount in 64..2048)
        if (!file.isFile || file.length() <= 0L) return emptyList()

        val source = AudioSystem.getAudioInputStream(file)
        var pcm: AudioInputStream? = null
        try {
            val original = source.format
            val normalized = if (
                original.encoding == AudioFormat.Encoding.PCM_SIGNED &&
                original.sampleSizeInBits == 16 &&
                !original.isBigEndian &&
                original.frameSize >= original.channels * 2
            ) {
                source
            } else {
                val sampleRate = original.sampleRate.takeIf { it.isFinite() && it > 0f } ?: 44_100f
                val channels = original.channels.coerceIn(1, 2)
                val target = AudioFormat(
                    AudioFormat.Encoding.PCM_SIGNED,
                    sampleRate,
                    16,
                    channels,
                    channels * 2,
                    sampleRate,
                    false
                )
                if (!AudioSystem.isConversionSupported(target, original)) return emptyList()
                AudioSystem.getAudioInputStream(target, source).also { pcm = it }
            }

            val frameSize = normalized.format.frameSize
            val channels = normalized.format.channels.coerceIn(1, 2)
            if (frameSize < channels * 2 || frameSize <= 0) return emptyList()

            val totalFrames = normalized.frameLength
            if (totalFrames <= 0L) return emptyList()
            val peaks = FloatArray(binCount)
            val buffer = ByteArray(frameSize * 2048)
            var frameIndex = 0L

            while (true) {
                val count = normalized.read(buffer)
                if (count <= 0) break
                val completeBytes = count - count % frameSize
                var offset = 0
                while (offset < completeBytes && frameIndex < totalFrames) {
                    var peak = 0
                    for (channel in 0 until channels) {
                        val sampleOffset = offset + channel * 2
                        val raw = (buffer[sampleOffset].toInt() and 0xFF) or
                            ((buffer[sampleOffset + 1].toInt() and 0xFF) shl 8)
                        val sample = if (raw >= 0x8000) raw - 0x10000 else raw
                        peak = maxOf(peak, kotlin.math.abs(sample))
                    }
                    val bin = ((frameIndex * binCount) / totalFrames)
                        .toInt().coerceIn(0, binCount - 1)
                    peaks[bin] = maxOf(peaks[bin], peak / 32768f)
                    frameIndex++
                    offset += frameSize
                }
            }
            if (frameIndex == 0L) return emptyList()

            // A mild square-root curve makes quieter passages visible without
            // flattening transients or modifying the audio being played.
            return peaks.map { kotlin.math.sqrt(it.coerceIn(0f, 1f)) }
        } finally {
            runCatching { pcm?.close() }
            if (pcm !== source) runCatching { source.close() }
        }
    }
}
