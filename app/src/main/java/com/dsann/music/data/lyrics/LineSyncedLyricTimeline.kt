package com.dsann.music.data.lyrics

/**
 * Whole-line lyric timing shared by compact queue and widget previews.
 * Word-timed karaoke is displayed as one complete line: first word starts it,
 * last word completes it, and a silent gap transitions at its midpoint.
 */
object LineSyncedLyricTimeline {
    data class Entry(
        val line: LyricLine,
        val startTimeMs: Long,
        val completionTimeMs: Long,
        val lastWordEndMs: Long?
    )

    /**
     * Normal line-synced row-follow begins nine-tenths of the way through the gap
     * between consecutive line-start timestamps, leaving the final tenth for scrolling.
     * The final row has no outgoing transition.
     */
    fun lineSyncedScrollStartTimeMs(
        currentLineStartTimeMs: Long,
        nextLineStartTimeMs: Long?
    ): Long {
        if (nextLineStartTimeMs == null) return Long.MAX_VALUE
        if (nextLineStartTimeMs <= currentLineStartTimeMs) {
            return currentLineStartTimeMs
        }
        val gapMs = nextLineStartTimeMs - currentLineStartTimeMs
        val nineTenthsGapMs = (gapMs / 10L) * 9L + ((gapMs % 10L) * 9L) / 10L
        return currentLineStartTimeMs + nineTenthsGapMs
    }

    /** Total playback-time duration used for short karaoke row transitions. */
    const val KARAOKE_SCROLL_TRANSITION_DURATION_MS = 300L

    data class KaraokeScrollWindow(
        val startTimeMs: Long,
        val finishTimeMs: Long
    )

    /**
     * First timed word on a displayed karaoke row. Lead and backing-vocal starts
     * are considered for row-follow timing, matching the player's display timeline.
     * This is separate from the standalone page's active-line/highlight authority.
     */
    fun karaokeRowFirstWordStartMs(line: LyricLine): Long {
        val timedWords = buildList {
            if (line.isWordByWord) addAll(line.words)
            addAll(line.backgroundWords)
        }
        return timedWords.minOfOrNull { it.absoluteStartTimeMs } ?: line.startTimeMs
    }

    /**
     * Final timed word on one displayed karaoke row. Backing-vocal words belong to
     * the same visual row, so their completion must be included in row-follow timing.
     * This is intentionally separate from active-line/highlight handoff timing.
     */
    fun karaokeRowFinalWordEndMs(line: LyricLine): Long? {
        val timedWords = buildList {
            if (line.isWordByWord) addAll(line.words)
            addAll(line.backgroundWords)
        }
        return timedWords.asSequence()
            .map { word ->
                val start = word.absoluteStartTimeMs.coerceAtLeast(0L)
                val duration = word.durationMs.coerceAtLeast(1L)
                if (start > Long.MAX_VALUE - duration) Long.MAX_VALUE else start + duration
            }
            .maxOrNull()
    }

    /** Shared karaoke transition window used by every lyrics surface. */
    fun karaokeScrollWindow(entry: Entry, nextEntry: Entry?): KaraokeScrollWindow =
        karaokeScrollWindow(
            entryStartTimeMs = entry.startTimeMs,
            finalWordEndMs = karaokeRowFinalWordEndMs(entry.line) ?: entry.lastWordEndMs,
            nextStartTimeMs = nextEntry?.let { karaokeRowFirstWordStartMs(it.line) }
        )

    /**
     * When the silence between the outgoing row's final timed word and the next
     * row's first word is below 300ms, split the missing time evenly around the
     * silence: x ms before the outgoing word ends and x ms after the incoming word
     * starts. Integer-millisecond rounding may place the extra 1ms on the latter side.
     *
     * For gaps of 300ms or more, preserve the existing silence-only transition.
     * If final-word timing is unavailable, retain the established lead-in fallback.
     */
    fun karaokeScrollWindow(
        entryStartTimeMs: Long,
        finalWordEndMs: Long?,
        nextStartTimeMs: Long?
    ): KaraokeScrollWindow {
        if (nextStartTimeMs == null) {
            return KaraokeScrollWindow(Long.MAX_VALUE, Long.MAX_VALUE)
        }

        val finalEnd = finalWordEndMs
        if (finalEnd == null) {
            val interval = (nextStartTimeMs - entryStartTimeMs).coerceAtLeast(0L)
            val leadWindow = minOf(
                interval,
                (interval / 3L).coerceIn(120L, 500L)
            )
            return KaraokeScrollWindow(
                startTimeMs = (nextStartTimeMs - leadWindow).coerceAtLeast(entryStartTimeMs),
                finishTimeMs = nextStartTimeMs
            )
        }

        val gapMs = nextStartTimeMs - finalEnd
        if (gapMs >= KARAOKE_SCROLL_TRANSITION_DURATION_MS) {
            return KaraokeScrollWindow(
                startTimeMs = finalEnd,
                finishTimeMs = nextStartTimeMs
            )
        }

        val remainingWindowMs = (KARAOKE_SCROLL_TRANSITION_DURATION_MS - gapMs)
            .coerceAtLeast(0L)
        val beforeMs = remainingWindowMs / 2L
        val afterMs = remainingWindowMs - beforeMs
        val startTime = if (finalEnd < Long.MIN_VALUE + beforeMs) {
            Long.MIN_VALUE
        } else {
            finalEnd - beforeMs
        }
        val finishTime = if (nextStartTimeMs > Long.MAX_VALUE - afterMs) {
            Long.MAX_VALUE
        } else {
            nextStartTimeMs + afterMs
        }
        return KaraokeScrollWindow(startTime, finishTime)
    }

    fun karaokeScrollStartTimeMs(entry: Entry, nextEntry: Entry?): Long =
        karaokeScrollWindow(entry, nextEntry).startTimeMs

    fun karaokeScrollStartTimeMs(
        entryStartTimeMs: Long,
        finalWordEndMs: Long?,
        nextStartTimeMs: Long?
    ): Long = karaokeScrollWindow(
        entryStartTimeMs, finalWordEndMs, nextStartTimeMs
    ).startTimeMs

    fun karaokeScrollFinishTimeMs(entry: Entry, nextEntry: Entry?): Long =
        karaokeScrollWindow(entry, nextEntry).finishTimeMs

    fun karaokeScrollFinishTimeMs(
        finalWordEndMs: Long?,
        nextStartTimeMs: Long?
    ): Long = karaokeScrollWindow(
        entryStartTimeMs = finalWordEndMs ?: (nextStartTimeMs ?: Long.MAX_VALUE),
        finalWordEndMs = finalWordEndMs,
        nextStartTimeMs = nextStartTimeMs
    ).finishTimeMs

    fun build(lines: List<LyricLine>): List<Entry> {
        val sorted = lines.mapIndexedNotNull { index, line ->
            if (line.isInterlude || line.content.isBlank()) null
            else {
                // Standard line-synced providers may attach auxiliary word metadata, but
                // their authoritative boundary is still the line timestamp. Only genuine
                // karaoke lines may shift to the first word timestamp.
                val firstWordStart = if (line.isWordByWord && line.words.isNotEmpty()) {
                    line.words.minOfOrNull { it.absoluteStartTimeMs }
                } else {
                    null
                }
                Triple(index, line, firstWordStart ?: line.startTimeMs)
            }
        }.sortedWith(
            compareBy<Triple<Int, LyricLine, Long>> { it.third }.thenBy { it.first }
        )

        return sorted.mapIndexed { index, (_, line, start) ->
            // Do not let incidental word metadata shorten an ordinary synced line.
            // The widget displays one complete line; word timing is used only for
            // sources explicitly classified as word-by-word karaoke.
            val lastWordEnd = if (line.isWordByWord) line.words.asSequence()
                .filter { it.durationMs > 0L }
                .map { it.absoluteStartTimeMs + it.durationMs }
                .maxOrNull()
            else null
            val nextStart = sorted.getOrNull(index + 1)?.third
            val completion = when {
                nextStart == null -> lastWordEnd ?: Long.MAX_VALUE
                lastWordEnd != null && nextStart > lastWordEnd ->
                    lastWordEnd + (nextStart - lastWordEnd) / 2L
                lastWordEnd != null -> lastWordEnd
                else -> nextStart
            }
            Entry(line, start, completion, lastWordEnd)
        }
    }

    /**
     * Select ordinary synced lyrics by the authoritative timestamp on each line.
     * This is intentionally separate from karaoke completion/midpoint handoffs:
     * normal LRC highlighting must not depend on scroll-transition timing.
     */
    fun activeLineIndexAtStart(
        timeline: List<Entry>,
        positionMs: Long,
        durationMs: Long = 0L
    ): Int {
        if (timeline.isEmpty() || positionMs < timeline.first().startTimeMs) return -1
        if (durationMs > 0L && positionMs >= durationMs) return -1

        var low = 0
        var high = timeline.lastIndex
        var activeIndex = -1
        while (low <= high) {
            val middle = (low + high) ushr 1
            if (positionMs >= timeline[middle].startTimeMs) {
                activeIndex = middle
                low = middle + 1
            } else {
                high = middle - 1
            }
        }
        return activeIndex
    }

    /**
     * Precompute monotonically increasing handoff boundaries for frame-driven UI.
     * Prefix maxima retain the same sequential semantics as activeIndexAt when
     * provider word timestamps overlap or arrive out of order.
     */
    fun buildActiveSwitchTimes(timeline: List<Entry>): LongArray {
        val switchTimes = LongArray((timeline.size - 1).coerceAtLeast(0))
        var latestCompletion = Long.MIN_VALUE
        for (index in switchTimes.indices) {
            latestCompletion = maxOf(latestCompletion, timeline[index].completionTimeMs)
            switchTimes[index] = latestCompletion
        }
        return switchTimes
    }

    fun activeIndexAt(
        timeline: List<Entry>,
        positionMs: Long,
        durationMs: Long = 0L
    ): Int = activeIndexAtSwitchTimes(
        timeline = timeline,
        activeSwitchTimes = buildActiveSwitchTimes(timeline),
        positionMs = positionMs,
        durationMs = durationMs
    )

    /** O(log n) lookup using precomputed midpoint handoff times. */
    fun activeIndexAtSwitchTimes(
        timeline: List<Entry>,
        activeSwitchTimes: LongArray,
        positionMs: Long,
        durationMs: Long = 0L
    ): Int {
        if (timeline.isEmpty() || positionMs < timeline.first().startTimeMs) return -1
        if (durationMs > 0L && positionMs >= durationMs) return -1

        var low = 0
        var high = minOf(activeSwitchTimes.lastIndex, timeline.lastIndex - 1)
        var lastCompleted = -1
        while (low <= high) {
            val middle = (low + high) ushr 1
            if (positionMs >= activeSwitchTimes[middle]) {
                lastCompleted = middle
                low = middle + 1
            } else {
                high = middle - 1
            }
        }
        val index = (lastCompleted + 1).coerceIn(0, timeline.lastIndex)
        val finalWordEnd = timeline.last().lastWordEndMs
        if (
            index == timeline.lastIndex &&
            finalWordEnd != null &&
            positionMs > finalWordEnd + 1_000L
        ) return -1
        return index
    }

    /** Schedules line changes only; it deliberately ignores intermediate word events. */
    fun nextBoundaryAfter(timeline: List<Entry>, positionMs: Long): Long? {
        if (timeline.isEmpty()) return null
        if (positionMs < timeline.first().startTimeMs) return timeline.first().startTimeMs
        val index = activeIndexAt(timeline, positionMs)
        if (index < 0) {
            return timeline.last().lastWordEndMs?.plus(1_001L)?.takeIf { it > positionMs }
        }
        if (index < timeline.lastIndex) {
            return timeline[index].completionTimeMs
                .takeIf { it != Long.MAX_VALUE && it > positionMs }
        }
        return timeline.last().lastWordEndMs?.plus(1_001L)?.takeIf { it > positionMs }
    }
}
