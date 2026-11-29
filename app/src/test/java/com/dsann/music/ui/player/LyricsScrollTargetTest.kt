package com.dsann.music.ui.player

import com.dsann.music.data.lyrics.LyricLine
import com.dsann.music.data.lyrics.LyricWord
import org.junit.Assert.assertEquals
import org.junit.Test

class LyricsScrollTargetTest {

    @Test
    fun karaokeLineActivatesAtItsFirstTimedWord() {
        val karaokeLine = LyricLine(
            startTimeMs = 1_000L,
            content = "First word",
            isWordByWord = true,
            words = listOf(
                LyricWord("First", 1_180L, 420L),
                LyricWord(" word", 1_650L, 300L)
            )
        )
        val ordinaryLine = LyricLine(startTimeMs = 2_000L, content = "Ordinary line")

        assertEquals(1_180L, lyricsActivationTimeMs(karaokeLine))
        assertEquals(2_000L, lyricsActivationTimeMs(ordinaryLine))
    }

    @Test
    fun binarySearchPreservesCompletionBoundariesAndSkipsInterludes() {
        val lines = listOf(
            LyricLine(
                startTimeMs = 1_000L,
                content = "First",
                isWordByWord = true,
                words = listOf(LyricWord("First", 1_400L, 600L))
            ),
            LyricLine(startTimeMs = 2_500L, content = "", isInterlude = true),
            LyricLine(
                startTimeMs = 4_000L,
                content = "Second",
                isWordByWord = true,
                words = listOf(LyricWord("Second", 4_200L, 500L))
            ),
            LyricLine(startTimeMs = 6_000L, content = "Third")
        )
        val boundaries = buildLyricsScrollBoundaries(lines)

        assertEquals(0, findLyricsScrollTargetIndex(boundaries, 1_999L))
        assertEquals(2, findLyricsScrollTargetIndex(boundaries, 2_000L))
        assertEquals(2, findLyricsScrollTargetIndex(boundaries, 4_699L))
        assertEquals(3, findLyricsScrollTargetIndex(boundaries, 4_700L))
        assertEquals(3, findLyricsScrollTargetIndex(boundaries, 9_000L))
    }

    @Test
    fun overlappingKaraokeLineWaitsForTheActualFinalWordEndBeforeScrolling() {
        val lines = listOf(
            LyricLine(
                startTimeMs = 1_000L,
                content = "First",
                isWordByWord = true,
                words = listOf(LyricWord("First", 1_500L, 1_500L))
            ),
            LyricLine(
                startTimeMs = 2_000L,
                content = "Second",
                isWordByWord = true,
                words = listOf(LyricWord("Second", 2_000L, 500L))
            ),
            LyricLine(startTimeMs = 3_000L, content = "Third")
        )
        val boundaries = buildLyricsScrollBoundaries(lines)

        assertEquals(0, findLyricsScrollTargetIndex(boundaries, 2_500L))
        assertEquals(2, findLyricsScrollTargetIndex(boundaries, 3_000L))
    }


    @Test
    fun karaokeScrollRunsFromFinalWordEndUntilTheNextFirstWordStarts() {
        val firstLine = LyricLine(
            startTimeMs = 1_000L,
            content = "First",
            isWordByWord = true,
            words = listOf(LyricWord("First", 1_400L, 600L))
        )
        val nextLine = LyricLine(
            startTimeMs = 2_400L,
            content = "Next",
            isWordByWord = true,
            words = listOf(LyricWord("Next", 2_600L, 400L))
        )
        val boundaries = buildLyricsScrollBoundaries(listOf(firstLine, nextLine))

        // Scrolling begins exactly when the first line's final word completes.
        assertEquals(0, findLyricsScrollTargetIndex(boundaries, 1_999L))
        assertEquals(1, findLyricsScrollTargetIndex(boundaries, 2_000L))

        // The next line does not become active until its first word begins.
        assertEquals(2_600L, lyricsActivationTimeMs(nextLine))

        // No fixed 72/90/160 ms padding is added to the transition.
        assertEquals(600, calculateLyricsScrollDurationMs(600L, 1f))
        assertEquals(300, calculateLyricsScrollDurationMs(600L, 2f))
        assertEquals(1, calculateLyricsScrollDurationMs(0L, 1f))
    }

    @Test
    fun emptyAndSingleLineListsHaveSafeTargets() {
        assertEquals(
            -1,
            findLyricsScrollTargetIndex(buildLyricsScrollBoundaries(emptyList()), 1_000L)
        )
        assertEquals(
            0,
            findLyricsScrollTargetIndex(
                buildLyricsScrollBoundaries(listOf(LyricLine(1_000L, "Only line"))),
                1_000L
            )
        )
    }
}
