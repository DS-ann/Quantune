package com.dsann.quantune.windows

import com.dsann.music.data.lyrics.LyricWord
import kotlin.math.max
import kotlin.math.min

/** A resolved character range for one provider-timed lyric token. */
internal data class DesktopKaraokeWordSpan(
    val startOffset: Int,
    val endOffsetExclusive: Int,
    val startTimeMs: Long,
    val durationMs: Long
)

/** Resolve word ranges once. Default provider ranges are located in display order. */
internal fun buildDesktopKaraokeWordSpans(
    text: String,
    words: List<LyricWord>
): List<DesktopKaraokeWordSpan> {
    if (text.isEmpty() || words.isEmpty()) return emptyList()

    val result = ArrayList<DesktopKaraokeWordSpan>(words.size)
    var searchCursor = 0
    for (word in words) {
        val token = word.text.trim()
        if (token.isEmpty()) continue

        val explicitStart = word.charRange.first
        val explicitEnd = word.charRange.last + 1
        val explicitRangeIsValid =
            explicitStart >= searchCursor &&
                explicitStart >= 0 &&
                explicitEnd - explicitStart == token.length &&
                explicitEnd <= text.length &&
                text.regionMatches(explicitStart, token, 0, token.length, ignoreCase = false)

        val locatedStart = if (explicitRangeIsValid) {
            explicitStart
        } else {
            text.indexOf(token, searchCursor).takeIf { it >= 0 }
                ?: text.indexOf(token, searchCursor, ignoreCase = true).takeIf { it >= 0 }
                ?: -1
        }
        if (locatedStart < 0) continue

        var locatedEnd = if (explicitRangeIsValid) explicitEnd else locatedStart + token.length
        locatedEnd = locatedEnd.coerceAtMost(text.length)
        while (locatedEnd < text.length) {
            val character = text[locatedEnd]
            if (character.isWhitespace() || character.isLetterOrDigit()) break
            locatedEnd++
        }

        if (locatedEnd > locatedStart) {
            result += DesktopKaraokeWordSpan(
                startOffset = locatedStart,
                endOffsetExclusive = locatedEnd,
                startTimeMs = word.absoluteStartTimeMs.coerceAtLeast(0L),
                durationMs = word.durationMs.coerceAtLeast(1L)
            )
            searchCursor = max(searchCursor, locatedEnd)
        }
    }
    return result.sortedBy { it.startOffset }
}

/** Calculate a character frontier and prevent overlapping durations blocking later words. */
internal fun calculateDesktopKaraokeOffset(
    spans: List<DesktopKaraokeWordSpan>,
    positionMs: Long
): Float {
    if (spans.isEmpty()) return 0f
    var completedOffset = 0f
    spans.forEachIndexed { index, span ->
        if (positionMs < span.startTimeMs) return completedOffset

        val nextStart = spans.getOrNull(index + 1)?.startTimeMs
        val providerDuration = span.durationMs.coerceAtLeast(1L)
        val activeDuration = when {
            nextStart == null -> providerDuration
            nextStart > span.startTimeMs -> min(providerDuration, nextStart - span.startTimeMs)
            else -> 1L
        }.coerceAtLeast(1L)
        val elapsed = (positionMs - span.startTimeMs).coerceAtLeast(0L)
        val endTime = if (span.startTimeMs > Long.MAX_VALUE - activeDuration) {
            Long.MAX_VALUE
        } else {
            span.startTimeMs + activeDuration
        }
        val completionWindow = min(60L, max(12L, activeDuration / 12L))
        val progress = if (positionMs >= endTime - completionWindow) {
            1f
        } else {
            (elapsed.toDouble() / activeDuration.toDouble()).toFloat().coerceIn(0f, 1f)
        }
        completedOffset = max(
            completedOffset,
            span.startOffset + (span.endOffsetExclusive - span.startOffset) * progress
        )
        if (progress < 1f) return completedOffset
    }
    return completedOffset
}
