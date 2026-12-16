package com.dsann.quantune.windows

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class DesktopPcmAudioTest {
    @Test
    fun downmixesInterleavedStereoPcmToMono() {
        val stereo = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(10_000)
            .putShort(-10_000)
            .putShort(3_000)
            .putShort(5_000)
            .array()

        val mono = DesktopPcmAudio.downmixToMono(stereo, channels = 2)
        val samples = ByteBuffer.wrap(mono).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0, samples.short.toInt())
        assertEquals(4_000, samples.short.toInt())
    }

    @Test
    fun resamplesFortyFourPointOneKhzMonoToSixteenKhz() {
        val sampleCount = 4_410
        val bytes = ByteBuffer.allocate(sampleCount * 2).order(ByteOrder.LITTLE_ENDIAN)
        repeat(sampleCount) { bytes.putShort(12_000) }

        val output = DesktopPcmAudio.resampleMono16Le(bytes.array(), 44_100, 16_000)
        assertEquals(1_600 * 2, output.size)
        val samples = ByteBuffer.wrap(output).order(ByteOrder.LITTLE_ENDIAN)
        while (samples.hasRemaining()) assertEquals(12_000, samples.short.toInt())
    }

    @Test
    fun rejectsPartialPcmFramesAndUnsupportedChannels() {
        assertFailsWith<IllegalArgumentException> {
            DesktopPcmAudio.downmixToMono(byteArrayOf(1, 2, 3), channels = 2)
        }
        assertFailsWith<IllegalArgumentException> {
            DesktopPcmAudio.downmixToMono(byteArrayOf(1, 2), channels = 0)
        }
    }

    @Test
    fun returnsIndependentBytesWhenSampleRatesAlreadyMatch() {
        val input = byteArrayOf(1, 2, 3, 4)
        val output = DesktopPcmAudio.resampleMono16Le(input, 16_000, 16_000)
        assertTrue(input !== output)
        assertEquals(input.toList(), output.toList())
    }
}
