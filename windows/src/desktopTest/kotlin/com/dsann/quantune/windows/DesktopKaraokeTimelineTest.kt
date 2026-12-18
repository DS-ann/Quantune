package com.dsann.quantune.windows

import com.dsann.music.data.lyrics.LyricWord
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DesktopKaraokeTimelineTest {
    @Test
    fun resolvesExplicitRangesAndSweepsWithinEachWord() {
        val words = listOf(
            LyricWord("Hello", 100L, 500L, 0..4),
            LyricWord("world", 600L, 400L, 6..10)
        )
        val spans = buildDesktopKaraokeWordSpans("Hello world", words)

        assertEquals(2, spans.size)
        assertEquals(0, spans[0].startOffset)
        assertEquals(5, spans[0].endOffsetExclusive)
        assertEquals(2.5f, calculateDesktopKaraokeOffset(spans, 350L), 0.001f)
        assertEquals(8.5f, calculateDesktopKaraokeOffset(spans, 800L), 0.001f)
        assertEquals(11f, calculateDesktopKaraokeOffset(spans, 1_000L), 0.001f)
    }

    @Test
    fun repairsDefaultProviderRangesBySearchingInDisplayOrder() {
        val words = listOf(
            LyricWord("Don't", 0L, 400L),
            LyricWord("stop", 400L, 300L),
            LyricWord("now", 700L, 300L)
        )
        val spans = buildDesktopKaraokeWordSpans("Don't stop now", words)

        assertEquals(listOf(0, 6, 11), spans.map { it.startOffset })
        assertEquals(listOf(5, 10, 14), spans.map { it.endOffsetExclusive })
        assertEquals(9.333333f, calculateDesktopKaraokeOffset(spans, 650L), 0.001f)
    }

    @Test
    fun overlappingDurationsCannotBlockTheNextSyllable() {
        val spans = listOf(
            DesktopKaraokeWordSpan(0, 4, 100L, 1_000L),
            DesktopKaraokeWordSpan(5, 9, 400L, 500L)
        )
        assertTrue(calculateDesktopKaraokeOffset(spans, 400L) >= 5f)
    }
}
