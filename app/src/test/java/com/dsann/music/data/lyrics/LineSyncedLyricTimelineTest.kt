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
        // Non-karaoke LRC keeps its existing inferred scroll lead window.
        assertEquals(
            2_500L,
            LineSyncedLyricTimeline.scrollStartTimeMs(timeline[0], timeline[1])
        )
        assertEquals(0, LineSyncedLyricTimeline.activeIndexAt(timeline, 1_000L))
        assertEquals(0, LineSyncedLyricTimeline.activeIndexAt(timeline, 2_999L))
        assertEquals(1, LineSyncedLyricTimeline.activeIndexAt(timeline, 3_000L))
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
        // The active background hands over at the gap midpoint, but scrolling
        // must not begin until the outgoing final word has fully completed.
        assertEquals(2_450L, timeline[0].completionTimeMs)
        assertEquals(0, LineSyncedLyricTimeline.activeIndexAt(timeline, 2_449L))
        assertEquals(1, LineSyncedLyricTimeline.activeIndexAt(timeline, 2_450L))
        assertEquals(
            2_200L,
            LineSyncedLyricTimeline.scrollStartTimeMs(timeline[0], timeline[1])
        )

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
        // Even though the next line starts before the current final word ends,
        // the outgoing row's scroll is not allowed to start on that final word.
        assertEquals(
            4_200L,
            LineSyncedLyricTimeline.scrollStartTimeMs(timeline[0], timeline[1])
        )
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
