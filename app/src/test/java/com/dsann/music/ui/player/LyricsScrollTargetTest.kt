package com.dsann.music.ui.player

import com.dsann.music.data.lyrics.LyricLine
import com.dsann.music.data.lyrics.LyricWord
import org.junit.Assert.assertEquals
import org.junit.Test

class LyricsScrollTargetTest {

    @Test
    fun lyricsScrollLooksAheadByThreeHundredMillisecondsAndSaturatesSafely() {
        assertEquals(300, lyricsScrollLookAheadPositionMs(0))
        assertEquals(1_300, lyricsScrollLookAheadPositionMs(1_000))
        assertEquals(Int.MAX_VALUE, lyricsScrollLookAheadPositionMs(Int.MAX_VALUE - 100))
    }


    @Test
    fun ordinaryLineScrollStartsAtMidpointAndFinishesAtNextLineStart() {
        val lineAStart = 1_000L
        val lineBStart = 2_000L
        val scrollStart = lyricsLineScrollStartTimeMs(lineAStart, lineBStart)

        assertEquals(1_500L, scrollStart)
        assertEquals(false, 1_499L >= scrollStart)
        assertEquals(true, 1_500L >= scrollStart)
        assertEquals(500, calculateLyricsScrollDurationMs(lineBStart - scrollStart, 1f))
        assertEquals(250, calculateLyricsScrollDurationMs(lineBStart - scrollStart, 2f))
    }

    @Test
    fun lineSyncTargetUsesConsecutiveProviderStartTimesNotOutgoingWordEnd() {
        val starts = longArrayOf(1_000L, 2_000L, 3_000L)

        assertEquals(-1, lyricsLineScrollTargetIndex(starts, 1_499L))
        assertEquals(1, lyricsLineScrollTargetIndex(starts, 1_500L))
        assertEquals(1, lyricsLineScrollTargetIndex(starts, 1_999L))
        assertEquals(1, lyricsLineScrollTargetIndex(starts, 2_000L))
        assertEquals(1, lyricsLineScrollTargetIndex(starts, 2_499L))
        assertEquals(2, lyricsLineScrollTargetIndex(starts, 2_500L))
    }

    @Test
    fun lineActivationUsesLineStartEvenWhenWordTimingStartsLater() {
        val starts = longArrayOf(1_000L, 2_000L)
        assertEquals(0, binarySearchLineStartIndex(starts, 1_999L))
        assertEquals(1, binarySearchLineStartIndex(starts, 2_000L))
    }

    @Test
    fun lineActivationBeforeFirstProviderTimestampHasNoActiveRow() {
        assertEquals(-1, binarySearchLineStartIndex(longArrayOf(500L, 1_000L), 499L))
    }

    @Test
    fun ordinaryLineScrollMidpointHandlesOddAndLargeTimestampsSafely() {
        assertEquals(1_501L, lyricsLineScrollStartTimeMs(1_000L, 2_003L))
        assertEquals(
            Long.MAX_VALUE - 5L,
            lyricsLineScrollStartTimeMs(Long.MAX_VALUE - 10L, Long.MAX_VALUE)
        )
    }

    @Test
    fun lyricsScrollSettleFollowsTheEasingCurveAndFinishesExactly() {
        val left = 300f
        val first = lyricsScrollSettleStep(left, 0f, 0.25f)
        assertEquals(75f, first, 0.001f)
        val second = lyricsScrollSettleStep(left - first, 0.25f, 0.5f)
        assertEquals(75f, second, 0.001f)
        val final = lyricsScrollSettleStep(left - first - second, 0.5f, 1f)
        assertEquals(150f, final, 0.001f)
        assertEquals(left, first + second + final, 0.001f)
    }

    @Test
    fun lyricsScrollSettleUsesTheWholeRemainingDistanceWhenAnimationEnds() {
        assertEquals(42f, lyricsScrollSettleStep(42f, 0.8f, 1f), 0.001f)
    }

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
    fun ordinaryLyricsAlwaysActivateAtProviderLineStartEvenWithWordMetadata() {
        val line = LyricLine(
            startTimeMs = 2_000L,
            content = "Ordinary line",
            backgroundWords = listOf(LyricWord("echo", 1_700L, 500L))
        )

        assertEquals(1_700L, lyricsActivationTimeMs(line))
        assertEquals(2_000L, lyricsActivationTimeMs(line, isKaraokeMode = false))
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

        assertEquals(0, findLyricsScrollTargetIndex(boundaries, 3_099L))
        assertEquals(2, findLyricsScrollTargetIndex(boundaries, 3_100L))
        assertEquals(2, findLyricsScrollTargetIndex(boundaries, 5_349L))
        assertEquals(3, findLyricsScrollTargetIndex(boundaries, 5_350L))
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

        // The outgoing word ends at 3,000 ms and the incoming line starts at 2,000 ms.
        // Scrolling begins at their midpoint (2,500 ms), not after the final highlight.
        assertEquals(0, findLyricsScrollTargetIndex(boundaries, 2_499L))
        assertEquals(1, findLyricsScrollTargetIndex(boundaries, 2_500L))
        assertEquals(1, findLyricsScrollTargetIndex(boundaries, 2_749L))
        assertEquals(2, findLyricsScrollTargetIndex(boundaries, 2_750L))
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

        // Scrolling begins halfway between the outgoing word end (2,000 ms)
        // and the incoming first word (2,600 ms).
        assertEquals(0, findLyricsScrollTargetIndex(boundaries, 2_299L))
        assertEquals(1, findLyricsScrollTargetIndex(boundaries, 2_300L))

        // The next line does not become active until its first word begins.
        assertEquals(2_600L, lyricsActivationTimeMs(nextLine))

        // No fixed 72/90/160 ms padding is added to the transition.
        assertEquals(600, calculateLyricsScrollDurationMs(600L, 1f))
        assertEquals(300, calculateLyricsScrollDurationMs(600L, 2f))
        assertEquals(1, calculateLyricsScrollDurationMs(0L, 1f))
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
    fun lineCompletionWaitsForBackingWordsAndHandoffUsesTransitionMidpoint() {
        val outgoing = LyricLine(
            startTimeMs = 1_000L,
            content = "Lead",
            isWordByWord = true,
            words = listOf(LyricWord("Lead", 1_200L, 500L)),
            backgroundContent = "Long echo",
            backgroundWords = listOf(LyricWord("Long echo", 1_600L, 1_000L))
        )
        val incoming = LyricLine(
            startTimeMs = 3_200L,
            content = "Next",
            isWordByWord = true,
            words = listOf(LyricWord("Next", 3_200L, 500L))
        )
        val boundaries = buildLyricsScrollBoundaries(listOf(outgoing, incoming))

        // Lead ends at 1,700 ms, but the backing vocal continues to 2,600 ms.
        assertEquals(0, findLyricsScrollTargetIndex(boundaries, 2_899L))
        assertEquals(1, findLyricsScrollTargetIndex(boundaries, 2_900L))
        assertEquals(2_900L, calculateLyricsActiveSwitchTimeMs(2_600L, 3_200L))
    }

    @Test
    fun standaloneBackgroundRowsAreHiddenOnlyInOrdinarySyncedMode() {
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
