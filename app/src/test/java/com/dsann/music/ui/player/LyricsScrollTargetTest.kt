package com.dsann.music.ui.player

import com.dsann.music.data.lyrics.LyricLine
import com.dsann.music.data.lyrics.LyricWord
import org.junit.Assert.assertEquals
import org.junit.Test

class LyricsLineHighlightTest {

    @Test
    fun ordinaryLineHighlightUsesProviderStartTimes() {
        val starts = longArrayOf(1_000L, 2_000L, 3_000L)

        assertEquals(-1, binarySearchLineStartIndex(starts, 999L))
        assertEquals(0, binarySearchLineStartIndex(starts, 1_000L))
        assertEquals(0, binarySearchLineStartIndex(starts, 1_999L))
        assertEquals(1, binarySearchLineStartIndex(starts, 2_000L))
        assertEquals(2, binarySearchLineStartIndex(starts, 3_000L))
    }

    @Test
    fun ordinaryLineHighlightIgnoresAuxiliaryWordMetadata() {
        val line = LyricLine(
            startTimeMs = 2_000L,
            content = "Ordinary line",
            backgroundWords = listOf(LyricWord("echo", 1_700L, 500L))
        )

        assertEquals(1_700L, lyricsActivationTimeMs(line))
        assertEquals(2_000L, lyricsActivationTimeMs(line, isKaraokeMode = false))
    }

    @Test
    fun karaokeActivationUsesTheEarlierLeadOrBackingWordTimestamp() {
        val line = LyricLine(
            startTimeMs = 900L,
            content = "Lead",
            isWordByWord = true,
            words = listOf(LyricWord("Lead", 1_200L, 500L)),
            backgroundContent = "Echo",
            backgroundWords = listOf(LyricWord("Echo", 1_000L, 900L))
        )

        assertEquals(1_000L, lyricsActivationTimeMs(line))
    }

    @Test
    fun karaokeLineActivatesAtItsFirstTimedWord() {
        val line = LyricLine(
            startTimeMs = 1_000L,
            content = "First word",
            isWordByWord = true,
            words = listOf(
                LyricWord("First", 1_180L, 420L),
                LyricWord(" word", 1_650L, 300L)
            )
        )

        assertEquals(1_180L, lyricsActivationTimeMs(line))
    }

    @Test
    fun standaloneBackgroundRowsAreShownOnlyInKaraokeMode() {
        val backgroundLine = LyricLine(
            startTimeMs = 1_000L,
            content = "Backing voice",
            isWordByWord = true,
            words = listOf(LyricWord("Backing voice", 1_000L, 500L)),
            isBackground = true
        )

        assertEquals(false, shouldDisplayLyricLine(backgroundLine, isKaraokeMode = false))
        assertEquals(true, shouldDisplayLyricLine(backgroundLine, isKaraokeMode = true))
    }
}
