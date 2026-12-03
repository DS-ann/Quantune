package com.dsann.music.ui.player

import com.dsann.music.CrashDiagnostics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextOverflow
import com.dsann.music.data.lyrics.LyricWord
import com.dsann.music.ui.theme.Text
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sin

/**
 * A word's visible range inside the displayed lyric string. The range is half-open so
 * a fractional character offset can represent the moving karaoke frontier.
 */
internal data class KaraokeWordSpan(
    val startOffset: Int,
    val endOffsetExclusive: Int,
    val startTimeMs: Long,
    val durationMs: Long
)

/**
 * Resolve provider offsets once when the text changes. A few older provider payloads
 * leave every charRange at its default value; those are aligned by searching the
 * original word text instead of letting every word point at character zero.
 */
internal fun buildKaraokeWordSpans(
    text: String,
    words: List<LyricWord>,
    wordOffset: Int = 0,
    checkCancellation: (() -> Unit)? = null
): List<KaraokeWordSpan> {
    if (text.isEmpty() || words.isEmpty()) return emptyList()

    val spans = ArrayList<KaraokeWordSpan>(words.size)
    var fallbackCursor = 0

    for ((wordIndex, word) in words.withIndex()) {
        // Allow a superseded song or a dismissed lyrics screen to cancel preparation
        // even when a provider returns an unusually large word list.
        if ((wordIndex and 0x3F) == 0) checkCancellation?.invoke()
        if (word.text.isEmpty()) continue

        val explicitStart = word.charRange.first - wordOffset
        val explicitEnd = word.charRange.last - wordOffset + 1
        val explicitLength = explicitEnd - explicitStart
        val expectedLength = word.text.length

        // A provider range is only trusted when it points at the exact visible token.
        // Older payloads frequently leave every range at 0..0; accepting that default
        // for a one-character word silently highlights the wrong glyph.
        val hasUsableExplicitRange =
            explicitStart >= fallbackCursor &&
                explicitStart >= 0 &&
                explicitEnd <= text.length &&
                explicitLength == expectedLength &&
                text.regionMatches(
                    thisOffset = explicitStart,
                    other = word.text,
                    otherOffset = 0,
                    length = expectedLength,
                    ignoreCase = false
                )

        // Fall back to locating the actual token in display order. If the provider's
        // token cannot be found, omit its sweep span rather than highlighting unrelated
        // characters at the current cursor.
        val fallbackStart = if (hasUsableExplicitRange) -1 else {
            val token = word.text.trim()
            text.indexOf(token, fallbackCursor)
                .takeIf { it >= 0 }
                ?: text.indexOf(token, fallbackCursor, ignoreCase = true)
                    .takeIf { it >= 0 }
                ?: findNormalizedKaraokeTokenStart(text, token, fallbackCursor)
        }
        val start = if (hasUsableExplicitRange) explicitStart else fallbackStart
        if (start < 0) continue
        // Keep the provider's exact timed segment here. Some rap/phonetic providers
        // split one unspaced word into several timed syllables; expanding this range to
        // the next whitespace would consume those following segments before they can
        // be resolved. Trailing punctuation is attached after all spans are sorted.
        var end = start + if (hasUsableExplicitRange) expectedLength else word.text.trim().length
        if (end > text.length) end = text.length

        if (end > start && end <= text.length) {
            spans += KaraokeWordSpan(
                startOffset = start,
                endOffsetExclusive = end,
                startTimeMs = word.absoluteStartTimeMs.coerceAtLeast(0L),
                durationMs = word.durationMs.coerceAtLeast(1L)
            )
            fallbackCursor = max(fallbackCursor, end)
        }
    }

    val sortedSpans = spans.sortedBy { it.startOffset }.toMutableList()

    // Attach punctuation/combining marks omitted by a provider to the preceding
    // timed segment, but never consume the next timed segment. This preserves each
    // syllable's own sweep even when several segments share one unspaced word.
    for (spanIndex in sortedSpans.indices) {
        val span = sortedSpans[spanIndex]
        val nextTimedStart = sortedSpans.getOrNull(spanIndex + 1)?.startOffset ?: text.length
        val extensionLimit = minOf(text.length, nextTimedStart)
        var extendedEnd = span.endOffsetExclusive.coerceAtMost(extensionLimit)
        while (extendedEnd < extensionLimit) {
            val codePoint = text.codePointAt(extendedEnd)
            if (Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint)) break
            extendedEnd += Character.charCount(codePoint)
        }
        if (extendedEnd > span.endOffsetExclusive) {
            sortedSpans[spanIndex] = span.copy(endOffsetExclusive = extendedEnd)
        }
    }

    return sortedSpans
}

/**
 * Match a provider token when punctuation, apostrophe style, or Unicode
 * normalization differs between the timed word and the displayed lyric.
 * Only letters/digits are compared; the returned range still covers the exact
 * source characters so the sweep never skips the final glyph.
 */
private fun findNormalizedKaraokeTokenStart(
    text: String,
    token: String,
    fromIndex: Int
): Int {
    val wanted = token.filter { it.isLetterOrDigit() }
    if (wanted.isEmpty()) return -1
    var start = fromIndex.coerceIn(0, text.length)
    while (start < text.length) {
        val first = text[start]
        if (!first.isLetterOrDigit()) {
            start++
            continue
        }
        var sourceIndex = start
        var matched = 0
        while (sourceIndex < text.length && matched < wanted.length) {
            val ch = text[sourceIndex]
            if (ch.isLetterOrDigit()) {
                if (!ch.equals(wanted[matched], ignoreCase = true)) break
                matched++
            }
            sourceIndex++
        }
        if (matched == wanted.length) {
            // The provider may omit leading punctuation (for example, "dont"
            // for the displayed "don't"). Attach adjacent punctuation to this
            // timed token, but never cross whitespace or consume a prior word.
            var visibleStart = start
            while (visibleStart > fromIndex) {
                val previousIndex = Character.offsetByCodePoints(text, visibleStart, -1)
                val previousCodePoint = text.codePointAt(previousIndex)
                if (
                    Character.isWhitespace(previousCodePoint) ||
                    Character.isSpaceChar(previousCodePoint) ||
                    Character.isLetterOrDigit(previousCodePoint)
                ) break
                visibleStart = previousIndex
            }
            return visibleStart
        }
        start++
    }
    return -1
}

/**
 * Return the exclusive character offset that has been sung at [positionMs]. This is
 * deliberately a small timeline calculation: all provider range resolution happens
 * once in [buildKaraokeWordSpans], not in the frame draw callback.
 */
internal fun calculateSungTextOffset(
    spans: List<KaraokeWordSpan>,
    positionMs: Long,
    lineCompletionTimeMs: Long? = null
): Float {
    if (spans.isEmpty()) return 0f

    // The row timeline is the final authority when providers overlap the next line
    // or report an overlong last-word duration. Complete the outgoing row slightly
    // before its handoff so at least one rendered frame contains the full final glyph.
    val completionTime = lineCompletionTimeMs
    if (completionTime != null) {
        val completionLeadMs = 80L
        val completionStart = if (completionTime < Long.MIN_VALUE + completionLeadMs) {
            Long.MIN_VALUE
        } else {
            completionTime - completionLeadMs
        }
        if (positionMs >= completionStart) {
            return spans.last().endOffsetExclusive.toFloat()
        }
    }

    var completedOffset = 0f

    // Spans are in visual character order. Treat the sung region as a contiguous
    // prefix: a later token cannot jump ahead of an unfinished earlier token even
    // when provider timestamps overlap or arrive out of order. Conversely, once a
    // token reaches its exact end timestamp, advance through its complete exclusive
    // character range (including the final glyph) before considering the next token.
    for ((spanIndex, span) in spans.withIndex()) {
        if (positionMs < span.startTimeMs) break

        val elapsed = (positionMs - span.startTimeMs).coerceAtLeast(0L)
        val providerDuration = span.durationMs.coerceAtLeast(1L)
        // Rap and syllable-oriented providers sometimes give adjacent visual tokens
        // overlapping durations. Let the next token's onset close the preceding
        // token's sweep window; otherwise a long earlier duration blocks every later
        // syllable even though those syllables have already started playing.
        val nextTokenStartMs = spans.getOrNull(spanIndex + 1)?.startTimeMs
        val duration = when {
            nextTokenStartMs == null -> providerDuration
            nextTokenStartMs > span.startTimeMs ->
                minOf(providerDuration, nextTokenStartMs - span.startTimeMs)
            else -> 1L
        }.coerceAtLeast(1L)
        // Clamp using an overflow-safe end timestamp. A frame that lands exactly
        // on the final word's end must paint its full exclusive character range.
        val wordEnd = if (span.startTimeMs > Long.MAX_VALUE - duration) {
            Long.MAX_VALUE
        } else {
            span.startTimeMs + duration
        }
        // Playback positions are sampled and provider durations are often rounded.
        // If we wait for the exact end millisecond, the clock can advance to the next
        // line before the final glyph receives a frame at 100%. Snap the tail of every
        // timed segment to completion so the final character (including punctuation)
        // is fully painted instead of remaining a few pixels short.
        val completionWindowMs = minOf(60L, maxOf(12L, duration / 12L))
        val progress = if (positionMs >= wordEnd - completionWindowMs) 1f else {
            (elapsed.toDouble() / duration.toDouble()).toFloat().coerceIn(0f, 1f)
        }
        val wordOffset = span.startOffset +
            (span.endOffsetExclusive - span.startOffset) * progress
        completedOffset = max(completedOffset, wordOffset)

        if (progress < 1f) break
    }

    return completedOffset
}

/**
 * A short, playback-clock-driven bounce for each letter as the karaoke sweep reaches it.
 * Only the currently moving letters are returned; completed letters settle back into
 * the normal highlighted baseline instead of leaving the whole sung prefix displaced.
 */
private data class CadenceGlyph(
    val characterOffset: Int,
    val verticalOffsetFraction: Float
)

private fun calculateCadenceGlyphs(
    text: String,
    spans: List<KaraokeWordSpan>,
    positionMs: Long,
    animationDurationMs: Long = 190L
): List<CadenceGlyph> {
    if (text.isEmpty() || spans.isEmpty()) return emptyList()
    val animated = ArrayList<CadenceGlyph>(3)
    val duration = animationDurationMs.coerceAtLeast(1L)

    for (span in spans) {
        val wordDuration = span.durationMs.coerceAtLeast(1L)
        // Old words have already settled. Skip them before walking their characters;
        // otherwise every display frame rescans the entire sung history on fast tracks.
        if (positionMs < span.startTimeMs ||
            positionMs - span.startTimeMs > wordDuration + duration
        ) continue
        val wordLength = (span.endOffsetExclusive - span.startOffset).coerceAtLeast(0)
        if (wordLength == 0) continue

        // Build the visual letter sequence by Unicode code point. Combining marks
        // stay attached to their base glyph and whitespace/punctuation do not bounce.
        val letterOffsets = ArrayList<Int>(wordLength)
        var index = span.startOffset.coerceIn(0, text.length)
        val end = span.endOffsetExclusive.coerceIn(index, text.length)
        while (index < end) {
            val codePoint = text.codePointAt(index)
            val type = Character.getType(codePoint)
            val isCombiningMark = type == Character.NON_SPACING_MARK.toInt() ||
                type == Character.COMBINING_SPACING_MARK.toInt() ||
                type == Character.ENCLOSING_MARK.toInt()
            if (Character.isLetterOrDigit(codePoint) && !isCombiningMark &&
                !Character.isLowSurrogate(text[index])
            ) {
                letterOffsets += index
            }
            index += Character.charCount(codePoint)
        }
        if (letterOffsets.isEmpty()) continue

        for (letterIndex in letterOffsets.indices) {
            if (animated.size >= 3) return animated
            val triggerOffset = (
                wordDuration.toDouble() * letterIndex.toDouble() /
                    letterOffsets.size.toDouble()
                ).toLong()
            val triggerTime = if (span.startTimeMs > Long.MAX_VALUE - triggerOffset) {
                Long.MAX_VALUE
            } else {
                span.startTimeMs + triggerOffset
            }
            val elapsed = positionMs - triggerTime
            if (elapsed < 0L || elapsed > duration) continue

            val phase = (elapsed.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
            // One smooth up-and-down pulse per letter; the next letter starts as the
            // karaoke frontier advances, creating a continuous travelling cadence.
            val pulse = sin(PI.toFloat() * phase)
            if (pulse > 0f) {
                animated += CadenceGlyph(
                    characterOffset = letterOffsets[letterIndex],
                    verticalOffsetFraction = -pulse
                )
            }
        }
    }
    return animated
}

private data class SweptRow(
    val top: Float,
    val bottom: Float,
    val isRtl: Boolean
)

/**
 * Caches the line bands for a TextLayoutResult and reuses one clip path. Only the
 * current frontier moves; line geometry is rebuilt only when Compose produces a new
 * text layout (text, font, width, or configuration change).
 */
private class SweptRows {
    private var cachedLayout: TextLayoutResult? = null
    private var rows: List<SweptRow> = emptyList()
    private val clip = Path()

    fun rowsFor(layout: TextLayoutResult): List<SweptRow> {
        if (layout === cachedLayout) return rows

        rows = List(layout.lineCount) { index ->
            val lineStart = layout.getLineStart(index)
            SweptRow(
                top = layout.getLineTop(index),
                bottom = layout.getLineBottom(index),
                isRtl = layout.getParagraphDirection(lineStart) ==
                    ResolvedTextDirection.Rtl
            )
        }
        cachedLayout = layout
        return rows
    }

    fun clipFor(
        layout: TextLayoutResult,
        sungOffset: Float,
        width: Float
    ): Path {
        clip.reset()
        if (rows.isEmpty() || sungOffset <= 0f || width <= 0f) return clip

        val textLength = layout.layoutInput.text.length
        if (sungOffset >= textLength.toFloat()) {
            rows.forEach { row ->
                clip.addRect(Rect(0f, row.top, width, row.bottom))
            }
            return clip
        }

        val characterIndex = floor(sungOffset)
            .toInt()
            .coerceIn(0, (textLength - 1).coerceAtLeast(0))
        val partialCharacter = (sungOffset - characterIndex).coerceIn(0f, 1f)
        val lineIndex = layout.getLineForOffset(characterIndex)
            .coerceIn(0, rows.lastIndex)
        val row = rows[lineIndex]
        val characterBounds = layout.getBoundingBox(characterIndex)
        val characterDirection = layout.getBidiRunDirection(characterIndex)

        val rawBoundaryX = if (characterBounds.width > 0f) {
            if (characterDirection == ResolvedTextDirection.Rtl) {
                characterBounds.right - characterBounds.width * partialCharacter
            } else {
                characterBounds.left + characterBounds.width * partialCharacter
            }
        } else {
            layout.getCursorRect(characterIndex).left
        }
        // Keep fractional progress exact, but at a completed character boundary use
        // the preceding painted glyph's real layout bounds. The cursor position alone
        // can stop short of italic overhangs and the last antialiased pixels, leaving
        // the final letter looking only partly highlighted on some fonts/devices.
        var boundaryX = rawBoundaryX.coerceIn(0f, width)
        if (partialCharacter <= 0.0001f && characterIndex > 0) {
            val sourceText = layout.layoutInput.text.text
            var previousIndex = characterIndex
            while (previousIndex > 0) {
                var candidate = previousIndex - 1
                if (
                    Character.isLowSurrogate(sourceText[candidate]) &&
                    candidate > 0 &&
                    Character.isHighSurrogate(sourceText[candidate - 1])
                ) {
                    candidate--
                }
                val codePoint = sourceText.codePointAt(candidate)
                val type = Character.getType(codePoint)
                val isCombiningMark =
                    type == Character.NON_SPACING_MARK.toInt() ||
                        type == Character.COMBINING_SPACING_MARK.toInt() ||
                        type == Character.ENCLOSING_MARK.toInt()
                val isFormattingMark = type == Character.FORMAT.toInt()

                // Skip trailing spaces and zero-width marks to find the last glyph
                // that actually paints at this boundary.
                if (
                    Character.isWhitespace(codePoint) ||
                    Character.isSpaceChar(codePoint) ||
                    isCombiningMark ||
                    isFormattingMark
                ) {
                    previousIndex = candidate
                    continue
                }

                if (layout.getLineForOffset(candidate) == lineIndex) {
                    val previousBounds = layout.getBoundingBox(candidate)
                    if (previousBounds.width > 0f && previousBounds.height > 0f) {
                        val previousDirection = layout.getBidiRunDirection(candidate)
                        boundaryX = (
                            if (previousDirection == ResolvedTextDirection.Rtl) {
                                minOf(boundaryX, previousBounds.left - 1.5f)
                            } else {
                                maxOf(boundaryX, previousBounds.right + 3f)
                            }
                        ).coerceIn(0f, width)
                    }
                }
                break
            }
        }

        for (index in 0..lineIndex) {
            val current = rows[index]
            if (index < lineIndex) {
                clip.addRect(Rect(0f, current.top, width, current.bottom))
            } else {
                val left = if (current.isRtl) boundaryX else 0f
                val right = if (current.isRtl) width else boundaryX
                if (right > left) {
                    clip.addRect(Rect(left, current.top, right, current.bottom))
                }
            }
        }
        return clip
    }
}

/**
 * Observe the cadence switch without putting preference I/O in the frame callback.
 * The listener also makes the setting live when changed while a player surface exists.
 */
@Composable
private fun rememberLyricsCadenceEnabled(): Boolean {
    val context = LocalContext.current
    val preferences = remember(context) {
        context.applicationContext.getSharedPreferences(
            "AppSettings",
            android.content.Context.MODE_PRIVATE
        )
    }
    var enabled by remember(preferences) {
        mutableStateOf(preferences.getBoolean("lyrics_cadence_enabled", false))
    }
    DisposableEffect(preferences) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
            if (key == "lyrics_cadence_enabled") {
                enabled = prefs.getBoolean(key, false)
            }
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return enabled
}

/**
 * One Compose text node owns layout and semantics. Its draw pass paints the dim line
 * once, then draws the sung portion directly from that same cached layout. No duplicate
 * Text composables, per-character Paths, DstOut masks, or offscreen graphics layers.
 */
@Composable
internal fun KaraokeSweepText(
    text: String,
    words: List<LyricWord>,
    wordOffset: Int,
    positionState: State<Int>,
    preparedSpans: List<KaraokeWordSpan>? = null,
    lineCompletionTimeMs: Long? = null,
    style: TextStyle,
    baseColor: Color,
    highlightBrush: Brush,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
    outlineWidthPx: Float = 0f
) {
    // Brush, shadow and color changes do not alter glyph geometry. Keep the measured
    // layout alive across paint-only recompositions; Text replaces it via onTextLayout
    // only when its actual layout changes.
    val layoutState = remember(text, maxLines) {
        mutableStateOf<TextLayoutResult?>(null)
    }
    // Provider word ranges can be large and may require fallback string searches.
    // Never resolve them during composition: prepare them on Default and let the
    // base text render immediately while the karaoke sweep data is being built.
    val spanState = remember(text, words, wordOffset, preparedSpans) {
        mutableStateOf<List<KaraokeWordSpan>?>(preparedSpans)
    }
    LaunchedEffect(text, words, wordOffset, preparedSpans) {
        if (preparedSpans != null) {
            spanState.value = preparedSpans
            return@LaunchedEffect
        }
        spanState.value = null
        val preparationContext = currentCoroutineContext()
        spanState.value = withContext(Dispatchers.Default) {
            buildKaraokeWordSpans(text, words, wordOffset) {
                preparationContext.ensureActive()
            }
        }
    }
    val spans = spanState.value
    val cadenceEnabled = rememberLyricsCadenceEnabled()
    val sweptRows = remember { SweptRows() }
    val layoutStyle = remember(style) {
        style.copy(brush = null, shadow = null)
    }

    Text(
        text = text,
        style = layoutStyle,
        color = baseColor,
        modifier = modifier.drawWithCache {
            val layout = layoutState.value
            val cachedRows = layout?.let(sweptRows::rowsFor)

            onDrawWithContent {
                val drawStartedAt = System.nanoTime()
                try {
                    if (layout == null || cachedRows.isNullOrEmpty()) {
                        drawContent()
                        return@onDrawWithContent
                    }

                    // Base pass: every glyph is drawn once in its unsung colour.
                    drawText(
                        textLayoutResult = layout,
                        color = baseColor,
                        topLeft = Offset.Zero
                    )

                    // Word geometry may still be preparing on a worker. Keep the
                    // unsung line visible and begin the sweep as soon as its spans arrive.
                    val readySpans = spans ?: return@onDrawWithContent
                    val sungOffset = calculateSungTextOffset(
                        spans = readySpans,
                        positionMs = positionState.value.toLong(),
                        lineCompletionTimeMs = lineCompletionTimeMs
                    )
                    if (sungOffset <= 0f) return@onDrawWithContent

                    val sungClip = sweptRows.clipFor(
                        layout = layout,
                        sungOffset = sungOffset,
                        width = size.width
                    )
                    if (sungClip.isEmpty) return@onDrawWithContent

                    // Paint the normal karaoke sweep first. Cadence then lifts only
                    // the letters currently passing the sung frontier, one after another.
                    clipPath(sungClip) {
                        if (outlineWidthPx > 0f) {
                            drawText(
                                textLayoutResult = layout,
                                brush = SolidColor(Color.Black),
                                topLeft = Offset.Zero,
                                drawStyle = Stroke(width = outlineWidthPx)
                            )
                        }
                        drawText(
                            textLayoutResult = layout,
                            brush = highlightBrush,
                            topLeft = Offset.Zero,
                            alpha = 1f
                        )

                        if (cadenceEnabled) {
                            val cadenceGlyphs = calculateCadenceGlyphs(
                                text = text,
                                spans = readySpans,
                                positionMs = positionState.value.toLong()
                            )
                            val cadenceAmplitudePx = 5.dp.toPx()
                            for (glyph in cadenceGlyphs) {
                                val bounds = layout.getBoundingBox(glyph.characterOffset)
                                if (bounds.width <= 0f || bounds.height <= 0f) continue
                                val verticalOffset = cadenceAmplitudePx *
                                    glyph.verticalOffsetFraction

                                // Erase this glyph at its baseline, then redraw just its
                                // clipped glyph region at the animated vertical position.
                                // The layout itself remains cached and shaping is preserved.
                                clipRect(
                                    left = (bounds.left - 0.7f).coerceAtLeast(0f),
                                    top = bounds.top,
                                    right = bounds.right + 0.7f,
                                    bottom = bounds.bottom
                                ) {
                                    drawText(
                                        textLayoutResult = layout,
                                        color = baseColor,
                                        topLeft = Offset.Zero
                                    )
                                }
                                clipRect(
                                    left = (bounds.left - 0.7f).coerceAtLeast(0f),
                                    top = bounds.top + verticalOffset,
                                    right = bounds.right + 0.7f,
                                    bottom = bounds.bottom + verticalOffset
                                ) {
                                    translate(top = verticalOffset) {
                                        if (outlineWidthPx > 0f) {
                                            drawText(
                                                textLayoutResult = layout,
                                                brush = SolidColor(Color.Black),
                                                topLeft = Offset.Zero,
                                                drawStyle = Stroke(width = outlineWidthPx)
                                            )
                                        }
                                        drawText(
                                            textLayoutResult = layout,
                                            brush = highlightBrush,
                                            topLeft = Offset.Zero,
                                            alpha = 1f
                                        )
                                    }
                                }
                            }
                        }
                    }
                } finally {
                    CrashDiagnostics.recordLyricsDraw(System.nanoTime() - drawStartedAt)
                }
            }
        },
        maxLines = maxLines,
        softWrap = true,
        overflow = TextOverflow.Clip,
        onTextLayout = {
            layoutState.value = it
            CrashDiagnostics.recordLyricsTextLayout(text.length, it.lineCount)
        }
    )
}
