package com.dsann.music.data.lyrics

import org.junit.Assert.assertEquals
import org.junit.Test

class LineSyncedLyricTimelineTest {

    @Test
    fun standardSyncedLinesUseTheirLineTimestamps() {
        // Auxiliary word metadata must not turn ordinary LRC lines into karaoke timing.
        val lines = listOf(
            LyricLine(
                startTimeMs = 1_000L,
                content = "First line",
                isWordByWord = false,
                words = listOf(LyricWord("First", 1_600L, 300L))
            ),
            LyricLine(
                startTimeMs = 3_000L,
                content = "Second line",
                isWordByWord = false,
                words = listOf(LyricWord("Second", 3_400L, 300L))
            )
        )

        val timeline = LineSyncedLyricTimeline.build(lines)

        assertEquals(1_000L, timeline[0].startTimeMs)
        assertEquals(3_000L, timeline[0].completionTimeMs)
        assertEquals(0, LineSyncedLyricTimeline.activeIndexAt(timeline, 1_000L))
        assertEquals(0, LineSyncedLyricTimeline.activeIndexAt(timeline, 2_999L))
        assertEquals(1, LineSyncedLyricTimeline.activeIndexAt(timeline, 3_000L))
    }

    @Test
    fun ordinaryLineSyncedScrollRunsFromStartTimeMidpointToNextLineStart() {
        assertEquals(
            2_000L,
            LineSyncedLyricTimeline.lineSyncedScrollStartTimeMs(1_000L, 3_000L)
        )
        // Odd intervals use the lower integer millisecond as the midpoint.
        assertEquals(
            2_000L,
            LineSyncedLyricTimeline.lineSyncedScrollStartTimeMs(1_001L, 3_000L)
        )
        assertEquals(
            Long.MAX_VALUE,
            LineSyncedLyricTimeline.lineSyncedScrollStartTimeMs(3_000L, null)
        )
    }

    @Test
    fun karaokeLinesKeepTheirWordTiming() {
        val lines = listOf(
            LyricLine(
                startTimeMs = 1_000L,
                content = "Karaoke line",
                isWordByWord = true,
                words = listOf(
                    LyricWord("Karaoke", 1_200L, 400L),
                    LyricWord("line", 1_800L, 400L)
                )
            ),
            LyricLine(
                startTimeMs = 2_500L,
                content = "Next line",
                isWordByWord = true,
                words = listOf(LyricWord("Next", 2_700L, 300L))
            )
        )

        val timeline = LineSyncedLyricTimeline.build(lines)

        assertEquals(1_200L, timeline[0].startTimeMs)
        // The highlighted line hands over at the gap midpoint after the
        // outgoing final word has completed.
        assertEquals(2_450L, timeline[0].completionTimeMs)
        assertEquals(0, LineSyncedLyricTimeline.activeIndexAt(timeline, 2_449L))
        assertEquals(1, LineSyncedLyricTimeline.activeIndexAt(timeline, 2_450L))

        val activeSwitchTimes = LineSyncedLyricTimeline.buildActiveSwitchTimes(timeline)
        assertEquals(2_450L, activeSwitchTimes[0])
        assertEquals(
            0,
            LineSyncedLyricTimeline.activeIndexAtSwitchTimes(
                timeline, activeSwitchTimes, 2_449L
            )
        )
        assertEquals(
            1,
            LineSyncedLyricTimeline.activeIndexAtSwitchTimes(
                timeline, activeSwitchTimes, 2_450L
            )
        )
    }

    @Test
    fun karaokeScrollWaitsForOutgoingFinalWordAndHasNoFinalRowBoundary() {
        val lines = listOf(
            LyricLine(
                startTimeMs = 1_000L,
                content = "First",
                isWordByWord = true,
                words = listOf(LyricWord("First", 1_200L, 700L))
            ),
            LyricLine(
                startTimeMs = 2_500L,
                content = "Next",
                isWordByWord = true,
                words = listOf(LyricWord("Next", 2_700L, 300L))
            )
        )
        val timeline = LineSyncedLyricTimeline.build(lines)

        assertEquals(
            1_900L,
            LineSyncedLyricTimeline.karaokeScrollStartTimeMs(timeline[0], timeline[1])
        )
        assertEquals(
            Long.MAX_VALUE,
            LineSyncedLyricTimeline.karaokeScrollStartTimeMs(timeline[1], null)
        )
    }

    @Test
    fun karaokeShortGapUses150msBeforeEndAnd150msAfterNextStart() {
        val outgoing = LineSyncedLyricTimeline.Entry(
            line = LyricLine(
                startTimeMs = 1_000L,
                content = "Outgoing",
                isWordByWord = true,
                words = listOf(LyricWord("Outgoing", 1_200L, 500L))
            ),
            startTimeMs = 1_200L,
            completionTimeMs = 1_700L,
            lastWordEndMs = 1_700L
        )
        val incoming = LineSyncedLyricTimeline.Entry(
            line = LyricLine(
                startTimeMs = 1_799L,
                content = "Incoming",
                isWordByWord = true,
                words = listOf(LyricWord("Incoming", 1_850L, 300L))
            ),
            startTimeMs = 1_799L,
            completionTimeMs = 2_150L,
            lastWordEndMs = 2_150L
        )

        assertEquals(
            1_550L,
            LineSyncedLyricTimeline.karaokeScrollStartTimeMs(outgoing, incoming)
        )
        assertEquals(
            1_949L,
            LineSyncedLyricTimeline.karaokeScrollFinishTimeMs(outgoing, incoming)
        )
    }

    @Test
    fun karaokeGapOfExactly100msKeepsExistingScrollWindow() {
        val outgoing = LineSyncedLyricTimeline.Entry(
            line = LyricLine(1_000L, "Outgoing", true,
                listOf(LyricWord("Outgoing", 1_200L, 500L))),
            startTimeMs = 1_200L,
            completionTimeMs = 1_700L,
            lastWordEndMs = 1_700L
        )
        val incoming = LineSyncedLyricTimeline.Entry(
            line = LyricLine(1_800L, "Incoming", true,
                listOf(LyricWord("Incoming", 1_850L, 300L))),
            startTimeMs = 1_800L,
            completionTimeMs = 2_150L,
            lastWordEndMs = 2_150L
        )

        assertEquals(
            1_700L,
            LineSyncedLyricTimeline.karaokeScrollStartTimeMs(outgoing, incoming)
        )
        assertEquals(
            1_800L,
            LineSyncedLyricTimeline.karaokeScrollFinishTimeMs(outgoing, incoming)
        )
    }

    @Test
    fun overlappingKaraokeCompletionsKeepTheHandoffSequential() {
        val lines = listOf(
            LyricLine(
                startTimeMs = 1_000L,
                content = "First",
                isWordByWord = true,
                words = listOf(LyricWord("First", 1_200L, 3_000L))
            ),
            LyricLine(
                startTimeMs = 2_000L,
                content = "Second",
                isWordByWord = true,
                words = listOf(LyricWord("Second", 2_100L, 200L))
            ),
            LyricLine(
                startTimeMs = 4_000L,
                content = "Third",
                isWordByWord = true,
                words = listOf(LyricWord("Third", 4_100L, 200L))
            )
        )

        val timeline = LineSyncedLyricTimeline.build(lines)
        val activeSwitchTimes = LineSyncedLyricTimeline.buildActiveSwitchTimes(timeline)

        assertEquals(4_200L, activeSwitchTimes[0])
        assertEquals(4_200L, activeSwitchTimes[1])
        // Even when timestamps overlap, highlighted-line handoff remains sequential.
        assertEquals(
            0,
            LineSyncedLyricTimeline.activeIndexAtSwitchTimes(
                timeline, activeSwitchTimes, 4_199L
            )
        )
        assertEquals(
            2,
            LineSyncedLyricTimeline.activeIndexAtSwitchTimes(
                timeline, activeSwitchTimes, 4_200L
            )
        )
    }
}
