package com.dsann.music.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KaraokePlaybackClockTest {
    @Test
    fun freezesKaraokeClockDuringNetworkPositionStallAndResumesWithoutJumping() {
        val clock = KaraokePlaybackClock()
        val frame = 16_000_000L
        assertEquals(1_000, clock.update(frame, 1_000, 1f, true))
        assertEquals(1_016, clock.update(frame * 2, 1_016, 1f, true))
        assertEquals(1_016, clock.update(frame * 6, 1_016, 1f, true))
        assertEquals(1_016, clock.update(frame * 7, 1_016, 1f, true))
        assertEquals(1_016, clock.update(frame * 8, 1_016, 1f, true))
        assertEquals(1_032, clock.update(frame * 9, 1_032, 1f, true))
        assertEquals(1_048, clock.update(frame * 10, 1_048, 1f, true))
    }

    @Test
    fun genuineSeekStillReanchorsImmediately() {
        val clock = KaraokePlaybackClock()
        assertEquals(1_000, clock.update(16_000_000L, 1_000, 1f, true))
        assertEquals(5_000, clock.update(32_000_000L, 5_000, 1f, true))
    }

    @Test
    fun pausedPositionRemainsAuthoritative() {
        val clock = KaraokePlaybackClock()
        assertEquals(1_000, clock.update(16_000_000L, 1_000, 1f, true))
        assertEquals(8_000, clock.update(32_000_000L, 8_000, 1f, false))
    }
}
