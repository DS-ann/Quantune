package com.dsann.quantune.windows

import java.io.ByteArrayInputStream
import java.io.File
import javax.sound.sampled.AudioFileFormat
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioInputStream
import javax.sound.sampled.AudioSystem
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DesktopWaveformAnalyzerTest {
    @Test
    fun analyzesPcmWaveIntoBoundedNormalizedPeaks() {
        val file = createWaveFile()
        try {
            val peaks = DesktopWaveformAnalyzer.analyze(file, binCount = 64)
            assertEquals(64, peaks.size)
            assertTrue(peaks.any { it > 0.5f })
            assertTrue(peaks.all { it in 0f..1f })
        } finally {
            file.delete()
        }
    }

    @Test
    fun missingFilesReturnNoWaveform() {
        val missing = File(System.getProperty("java.io.tmpdir"), "quantune-no-such-wave-" + System.nanoTime() + ".wav")
        assertTrue(DesktopWaveformAnalyzer.analyze(missing).isEmpty())
    }

    @Test
    fun rejectsUnreasonableBinCounts() {
        val file = createWaveFile()
        try {
            kotlin.test.assertFailsWith<IllegalArgumentException> {
                DesktopWaveformAnalyzer.analyze(file, binCount = 32)
            }
        } finally {
            file.delete()
        }
    }

    private fun createWaveFile(): File {
        val frameCount = 4096
        val sampleRate = 44_100f
        val bytes = ByteArray(frameCount * 2)
        for (frame in 0 until frameCount) {
            val sample = (sin(2.0 * PI * 440.0 * frame / sampleRate) * 16_000.0).toInt()
            bytes[frame * 2] = sample.toByte()
            bytes[frame * 2 + 1] = (sample shr 8).toByte()
        }
        val format = AudioFormat(AudioFormat.Encoding.PCM_SIGNED, sampleRate, 16, 1, 2, sampleRate, false)
        val file = File.createTempFile("quantune-waveform-test-", ".wav")
        AudioInputStream(ByteArrayInputStream(bytes), format, frameCount.toLong()).use { stream ->
            assertTrue(AudioSystem.write(stream, AudioFileFormat.Type.WAVE, file) > 0)
        }
        return file
    }
}
