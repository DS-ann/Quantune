package com.dsann.quantune.windows

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Bounded 16-bit little-endian PCM normalization for microphone fingerprints. */
internal object DesktopPcmAudio {
    fun downmixToMono(input: ByteArray, channels: Int): ByteArray {
        require(channels in 1..8) { "The microphone channel count is unsupported." }
        val frameSize = channels * 2
        require(input.size % frameSize == 0) { "The microphone returned an incomplete PCM frame." }
        if (channels == 1) return input.copyOf()

        val frames = input.size / frameSize
        val mono = ByteArray(frames * 2)
        val source = ByteBuffer.wrap(input).order(ByteOrder.LITTLE_ENDIAN)
        val target = ByteBuffer.wrap(mono).order(ByteOrder.LITTLE_ENDIAN)
        repeat(frames) {
            var sum = 0L
            repeat(channels) { sum += source.short.toLong() }
            val sample = (sum / channels).coerceIn(Short.MIN_VALUE.toLong(), Short.MAX_VALUE.toLong())
            target.putShort(sample.toShort())
        }
        return mono
    }

    fun resampleMono16Le(input: ByteArray, inputRate: Int, outputRate: Int): ByteArray {
        require(input.size >= 2 && input.size % 2 == 0) { "The microphone returned invalid PCM audio." }
        require(inputRate in 8_000..192_000 && outputRate in 8_000..192_000) {
            "The microphone sample rate is unsupported."
        }
        if (inputRate == outputRate) return input.copyOf()

        val sourceBuffer = ByteBuffer.wrap(input).order(ByteOrder.LITTLE_ENDIAN)
        val source = ShortArray(input.size / 2) { sourceBuffer.short }
        val outputCount = (source.size.toLong() * outputRate / inputRate)
            .toInt().coerceAtLeast(1)
        val output = ByteArray(outputCount * 2)
        val target = ByteBuffer.wrap(output).order(ByteOrder.LITTLE_ENDIAN)
        val ratio = outputRate.toDouble() / inputRate

        for (index in 0 until outputCount) {
            val sourcePosition = index / ratio
            val left = sourcePosition.toInt().coerceIn(0, source.lastIndex)
            val right = (left + 1).coerceAtMost(source.lastIndex)
            val fraction = sourcePosition - left
            val sample = (
                source[left] * (1.0 - fraction) + source[right] * fraction
            ).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            target.putShort(sample.toShort())
        }
        return output
    }
}
