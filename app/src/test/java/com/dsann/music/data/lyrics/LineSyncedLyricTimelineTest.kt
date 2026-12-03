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
    fun ordinaryLineSyncedScrollStartsNineTenthsIntoTheGapAndFinishesAtNextLineStart() {
        // A 3-second gap starts scrolling at 2.7 seconds, leaving the final 300ms.
        assertEquals(
            2_700L,
            LineSyncedLyricTimeline.lineSyncedScrollStartTimeMs(0L, 3_000L)
        )
        assertEquals(
            2_800L,
            LineSyncedLyricTimeline.lineSyncedScrollStartTimeMs(1_000L, 3_000L)
        )
        // Integer division rounds down to the lower millisecond.
        assertEquals(
            2_800L,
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
    fun karaokeShortSilenceExpandsIntoA300msBalancedScrollWindow() {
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

        // x before the outgoing word + real silence + x after the incoming
        // word-start always totals 300ms (to millisecond precision).
        listOf(0L, 99L, 100L, 250L, 299L).forEach { gapMs ->
            val incomingStart = 1_700L + gapMs
            val incoming = LineSyncedLyricTimeline.Entry(
                line = LyricLine(
                    startTimeMs = incomingStart,
                    content = "Incoming",
                    isWordByWord = true,
                    words = listOf(LyricWord("Incoming", incomingStart, 300L))
                ),
                startTimeMs = incomingStart,
                completionTimeMs = incomingStart + 300L,
                lastWordEndMs = incomingStart + 300L
            )
            val window = LineSyncedLyricTimeline.karaokeScrollWindow(outgoing, incoming)

            assertEquals(300L, window.finishTimeMs - window.startTimeMs)
            assertEquals(
                window.startTimeMs,
                LineSyncedLyricTimeline.karaokeScrollStartTimeMs(outgoing, incoming)
            )
            assertEquals(
                window.finishTimeMs,
                LineSyncedLyricTimeline.karaokeScrollFinishTimeMs(outgoing, incoming)
            )
        }

        val zeroGap = LineSyncedLyricTimeline.karaokeScrollWindow(
            outgoing,
            LineSyncedLyricTimeline.Entry(
                line = LyricLine(startTimeMs = 1_700L, content = "Next"),
                startTimeMs = 1_700L,
                completionTimeMs = 2_000L,
                lastWordEndMs = null
            )
        )
        assertEquals(1_550L, zeroGap.startTimeMs)
        assertEquals(1_850L, zeroGap.finishTimeMs)

        val gap250Window = LineSyncedLyricTimeline.karaokeScrollWindow(
            outgoing,
            LineSyncedLyricTimeline.Entry(
                line = LyricLine(startTimeMs = 1_950L, content = "Next"),
                startTimeMs = 1_950L,
                completionTimeMs = 2_250L,
                lastWordEndMs = null
            )
        )
        assertEquals(1_675L, gap250Window.startTimeMs)
        assertEquals(1_975L, gap250Window.finishTimeMs)
    }

    @Test
    fun karaokeGapOf300msOrMoreUsesTheSilenceOnlyWindow() {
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
                startTimeMs = 2_000L,
                content = "Incoming",
                isWordByWord = true,
                words = listOf(LyricWord("Incoming", 2_000L, 300L))
            ),
            startTimeMs = 2_000L,
            completionTimeMs = 2_300L,
            lastWordEndMs = 2_300L
        )

        assertEquals(
            1_700L,
            LineSyncedLyricTimeline.karaokeScrollStartTimeMs(outgoing, incoming)
        )
        assertEquals(
            2_000L,
            LineSyncedLyricTimeline.karaokeScrollFinishTimeMs(outgoing, incoming)
        )
    }

    @Test
    fun karaokeScrollUsesBackingVocalEndWithoutChangingLeadWordHandoffTiming() {
        val outgoingLine = LyricLine(
            startTimeMs = 1_000L,
            content = "Lead",
            isWordByWord = true,
            words = listOf(LyricWord("Lead", 1_200L, 500L)),
            backgroundContent = "Backing",
            backgroundWords = listOf(LyricWord("Backing", 1_500L, 700L))
        )
        val outgoing = LineSyncedLyricTimeline.build(listOf(outgoingLine)).single()
        val incoming = LineSyncedLyricTimeline.Entry(
            line = LyricLine(startTimeMs = 2_250L, content = "Next"),
            startTimeMs = 2_250L,
            completionTimeMs = 2_550L,
            lastWordEndMs = null
        )

        assertEquals(1_700L, outgoing.lastWordEndMs)
        assertEquals(2_200L, LineSyncedLyricTimeline.karaokeRowFinalWordEndMs(outgoingLine))
        val window = LineSyncedLyricTimeline.karaokeScrollWindow(outgoing, incoming)
        assertEquals(2_075L, window.startTimeMs)
        assertEquals(2_375L, window.finishTimeMs)
    }

    @Test
    fun karaokeScrollUsesEarliestIncomingLeadOrBackingWordStart() {
        val outgoing = LineSyncedLyricTimeline.Entry(
            line = LyricLine(
                startTimeMs = 1_000L,
                content = "Outgoing",
                isWordByWord = true,
                words = listOf(LyricWord("Outgoing", 1_200L, 1_000L))
            ),
            startTimeMs = 1_200L,
            completionTimeMs = 2_200L,
            lastWordEndMs = 2_200L
        )
        val incomingLine = LyricLine(
            startTimeMs = 2_500L,
            content = "Incoming lead",
            isWordByWord = true,
            words = listOf(LyricWord("Incoming", 2_700L, 300L)),
            backgroundContent = "Incoming backing",
            backgroundWords = listOf(LyricWord("Backing", 2_450L, 250L))
        )
        val incoming = LineSyncedLyricTimeline.Entry(
            line = incomingLine,
            startTimeMs = 2_700L,
            completionTimeMs = 3_000L,
            lastWordEndMs = 3_000L
        )

        assertEquals(2_450L, LineSyncedLyricTimeline.karaokeRowFirstWordStartMs(incomingLine))
        val window = LineSyncedLyricTimeline.karaokeScrollWindow(outgoing, incoming)
        assertEquals(2_175L, window.startTimeMs)
        assertEquals(2_475L, window.finishTimeMs)
        assertEquals(300L, window.finishTimeMs - window.startTimeMs)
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
