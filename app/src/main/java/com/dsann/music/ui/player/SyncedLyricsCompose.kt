package com.dsann.music.ui.player

import com.dsann.music.CrashDiagnostics


import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import com.dsann.music.ui.theme.Button
import com.dsann.music.ui.theme.LoadingIndicator
import com.dsann.music.ui.theme.Icon
import com.dsann.music.ui.theme.DsmusicTheme
import com.dsann.music.ui.theme.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.SideEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import com.dsann.music.R
import com.dsann.music.data.lyrics.LineSyncedLyricTimeline
import com.dsann.music.data.lyrics.LyricLine
import com.dsann.music.data.lyrics.LyricWord
import com.dsann.music.data.lyrics.LyricsResult
import com.dsann.music.model.SongItem
import com.dsann.music.ui.theme.GoogleSansFlexNonRounded

// ════════════════════════════════════════════════════════════════════════════════
// ─ Data Classes & Constants
// ════════════════════════════════════════════════════════════════════════════════

private data class LyricDisplayItem(
    val line: LyricLine,
    val originalIndex: Int,
    val activeStartTimeMs: Long,
    val wordTimeOffsetMs: Long = 0L,
    val finalWordEndTimeMs: Long? = null,
    val isActive: Boolean = false,
    val isPast: Boolean = false
)

private fun addLyricTimeOffset(timeMs: Long, offsetMs: Long): Long {
    if (offsetMs <= 0L) return timeMs
    return if (timeMs > Long.MAX_VALUE - offsetMs) Long.MAX_VALUE else timeMs + offsetMs
}

private fun finalKaraokeWordEndMs(line: LyricLine): Long? =
    LineSyncedLyricTimeline.karaokeRowFinalWordEndMs(line)

private fun shiftLyricsWordTimes(words: List<LyricWord>, offsetMs: Long): List<LyricWord> {
    if (offsetMs <= 0L || words.isEmpty()) return words
    return words.map { word ->
        word.copy(absoluteStartTimeMs = addLyricTimeOffset(word.absoluteStartTimeMs, offsetMs))
    }
}

private data class PreparedSyncedLyrics(
    val isKaraokeMode: Boolean,
    val displayItems: List<LyricDisplayItem>,
    val totalWordCount: Int,
    val maxWordsPerLine: Int,
    val totalTextCharacters: Long,
    val longestLineCharacters: Int,
    val linesWithBackground: Int
)

internal fun lyricsActivationTimeMs(
    line: LyricLine,
    isKaraokeMode: Boolean = true
): Long {
    // Ordinary line-synced lyrics are governed exclusively by the provider's
    // line timestamp. Word/backing-vocal metadata must never move activation.
    if (!isKaraokeMode) return line.startTimeMs

    // Share the exact same first timed word used by karaoke row-follow. This keeps
    // the incoming row's transition boundary consistent when backing vocals begin
    // before its lead vocal, without changing the word sweep's timestamp source.
    return LineSyncedLyricTimeline.karaokeRowFirstWordStartMs(line)
}

internal fun shouldDisplayLyricLine(line: LyricLine, isKaraokeMode: Boolean): Boolean =
    !line.isInterlude && (isKaraokeMode || !line.isBackground)

private fun prepareSyncedLyrics(lyrics: List<LyricLine>): PreparedSyncedLyrics {
    // Standalone background-vocal rows are part of the karaoke presentation, not
    // ordinary line-synced lyrics. Determine the mode from lead-vocal word timing.
    val isKaraokeMode = lyrics.any {
        !it.isInterlude && !it.isBackground && it.isWordByWord && it.words.isNotEmpty()
    }
    val sortedItems = lyrics.mapIndexedNotNull { index, line ->
        if (!shouldDisplayLyricLine(line, isKaraokeMode)) null
        else LyricDisplayItem(
            line = line,
            originalIndex = index,
            activeStartTimeMs = lyricsActivationTimeMs(line, isKaraokeMode),
            finalWordEndTimeMs = finalKaraokeWordEndMs(line)
        )
    }.sortedWith(
        compareBy<LyricDisplayItem> { it.line.startTimeMs }
            .thenBy { it.originalIndex }
    )

    // Highlighting and word-sweep timing are independent of the list's position.
    val displayItems = sortedItems

    val totalWordCount = displayItems.sumOf { it.line.words.size + it.line.backgroundWords.size }
    val maxWordsPerLine = displayItems.maxOfOrNull {
        maxOf(it.line.words.size, it.line.backgroundWords.size)
    } ?: 0
    val totalTextCharacters = displayItems.sumOf {
        it.line.content.length.toLong() + (it.line.backgroundContent?.length ?: 0).toLong()
    }
    val longestLineCharacters = displayItems.maxOfOrNull {
        maxOf(it.line.content.length, it.line.backgroundContent?.length ?: 0)
    } ?: 0
    val linesWithBackground = displayItems.count {
        !it.line.backgroundContent.isNullOrBlank()
    }

    return PreparedSyncedLyrics(
        isKaraokeMode = isKaraokeMode,
        displayItems = displayItems,
        totalWordCount = totalWordCount,
        maxWordsPerLine = maxWordsPerLine,
        totalTextCharacters = totalTextCharacters,
        longestLineCharacters = longestLineCharacters,
        linesWithBackground = linesWithBackground
    )
}

// Apple Music-inspired easing curves
private object AppleMusicEasing {
    val smoothEnter = CubicBezierEasing(0.25f, 0.46f, 0.45f, 0.94f)
    val smoothExit = CubicBezierEasing(0.25f, 0.46f, 0.45f, 0.94f)
    val wordSweep = CubicBezierEasing(0.33f, 0.66f, 0.66f, 1.00f)
    val scaleDown = CubicBezierEasing(0.4f, 0.0f, 1.0f, 1.0f)
}

/**
 * Keep the selected lyric accent recognizable while ensuring that sung words
 * remain readable against the active player surface (including Theme background).
 * The adjustment only moves low-contrast colours toward the surface-opposite tone;
 * colours that already have sufficient contrast are left unchanged.
 */
internal fun uiMatchingLyricsColor(
    accentColor: Color,
    surfaceColor: Color
): Color {
    // Slightly deepen the artwork/theme accent before applying the existing
    // contrast safeguard, keeping the same hue family for lyrics and karaoke.
    val darkerAccent = Color(
        red = accentColor.red * 0.78f,
        green = accentColor.green * 0.78f,
        blue = accentColor.blue * 0.78f,
        alpha = 1f
    )
    return ensureLyricsHighlightContrast(darkerAccent, surfaceColor)
}

internal fun ensureLyricsHighlightContrast(
    highlightColor: Color,
    surfaceColor: Color,
    minimumContrast: Float = 4.5f
): Color {
    val opaqueSurface = surfaceColor.copy(alpha = 1f)
    val surfaceLuminance = opaqueSurface.luminance()

    fun contrastAgainstSurface(color: Color): Float {
        val luminance = color.copy(alpha = 1f).luminance()
        return (maxOf(luminance, surfaceLuminance) + 0.05f) /
            (minOf(luminance, surfaceLuminance) + 0.05f)
    }

    val opaqueHighlight = highlightColor.copy(alpha = 1f)
    if (contrastAgainstSurface(opaqueHighlight) >= minimumContrast) {
        return opaqueHighlight
    }

    val target = if (surfaceLuminance < 0.5f) Color.White else Color.Black
    for (step in 1..25) {
        val fraction = step / 25f
        val candidate = Color(
            red = opaqueHighlight.red + (target.red - opaqueHighlight.red) * fraction,
            green = opaqueHighlight.green + (target.green - opaqueHighlight.green) * fraction,
            blue = opaqueHighlight.blue + (target.blue - opaqueHighlight.blue) * fraction
        )
        if (contrastAgainstSurface(candidate) >= minimumContrast) {
            return candidate
        }
    }
    return target
}


/**
 * The fixed Home Studio palette is tuned for general UI use. Lift its karaoke
 * highlight stops slightly on dark surfaces so the sung sweep remains distinct
 * from the dim, unsung text without changing the selected gradient hue sequence.
 */
internal fun dsmusicKaraokeHighlightColors(surfaceColor: Color): List<Color> {
    val baseColors = listOf(
        Color(0xFF53F6FF),
        Color(0xFF699DFF),
        Color(0xFFAE7EFF),
        Color(0xFFFF70CD),
        Color(0xFFFFCF7F)
    )
    // Shared contrast-adjusted stops for fullscreen lyrics, minimizer and widgets.
    val isDarkSurface = surfaceColor.luminance() < 0.5f
    val adjustment = if (isDarkSurface) 0.42f else 0.34f
    val target = if (isDarkSurface) Color.White else Color.Black
    return baseColors.map { color ->
        increaseLyricsGradientSaturation(
            Color(
                red = color.red + (target.red - color.red) * adjustment,
                green = color.green + (target.green - color.green) * adjustment,
                blue = color.blue + (target.blue - color.blue) * adjustment,
                alpha = 1f
            )
        )
    }
}

internal fun dsmusicKaraokeHighlightBrush(surfaceColor: Color): Brush =
    Brush.horizontalGradient(dsmusicKaraokeHighlightColors(surfaceColor))

// ════════════════════════════════════════════════════════════════════════════════
// ─ Main Synced Lyrics Composable
// ════════════════════════════════════════════════════════════════════════════════

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SyncedLyricsCompose(
    onSeekTo: (Int) -> Unit,
    lyrics: List<LyricLine>,
    currentPositionProvider: () -> Int,
    playbackSpeedProvider: () -> Float = { 1f },
    isPlaying: Boolean,
    contentColor: Color,
    dynamicAccentColor: Color,
    currentSong: SongItem? = null,
    selectedProvider: String? = null,
    providerResults: Map<String, LyricsResult> = emptyMap(),
    lyricsColorStyle: String = "Home Studio Gradient",
    lyricsTextSize: String,
    lyricsAlignment: String,
    lyricsFontFamily: String,
    lyricsVisualStyle: String = "Minimal",
    gradientFontBorderWidth: Dp = 1.dp,
    centerLineLyrics: Boolean = false,
    forceLowCostRendering: Boolean = false,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()
    val configuredLyricsScale = when (lyricsTextSize) {
        "Smaller" -> 0.40f
        "Small" -> 0.55f
        "Medium" -> 0.70f
        "Large" -> 0.85f
        "Larger", "Standard" -> 1f
        else -> 1f
    }
    val isLandscape = LocalConfiguration.current.orientation ==
        android.content.res.Configuration.ORIENTATION_LANDSCAPE
    // Compact landscape callers and devices with constrained graphics/memory
    // use the same timed renderer with simpler paint: no glyph outline or glow layer.
    // This deliberately keeps karaoke word timing and the visible sweep intact.

    val currentView = LocalView.current
    DisposableEffect(currentView) {
        currentView.keepScreenOn = true
        onDispose {
            currentView.keepScreenOn = false
        }
    }

    // Sorting, karaoke detection and word-boundary scans can be costly for
    // large karaoke payloads. Prepare them away from the UI thread so activating
    // the lyrics view never blocks the first frame after its entrance transition.
    var preparedSyncedLyrics by remember(lyrics) {
        mutableStateOf<PreparedSyncedLyrics?>(null)
    }
    LaunchedEffect(lyrics) {
        preparedSyncedLyrics = null
        val preparationStartedAt = android.os.SystemClock.elapsedRealtime()
        CrashDiagnostics.updateLyricsPreparation(
            "started; inputLines=${lyrics.size}; callerThread=${Thread.currentThread().name}"
        )
        try {
            val prepared = withContext(Dispatchers.Default) {
                prepareSyncedLyrics(lyrics)
            }
            val elapsedMs = android.os.SystemClock.elapsedRealtime() - preparationStartedAt
            CrashDiagnostics.updateLyricsPreparation(
                "ready; inputLines=${lyrics.size}; displayLines=${prepared.displayItems.size}; " +
                    "words=${prepared.totalWordCount}; elapsed=${elapsedMs}ms; worker=Dispatchers.Default"
            )
            preparedSyncedLyrics = prepared
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            CrashDiagnostics.updateLyricsPreparation(
                "cancelled; inputLines=${lyrics.size}; elapsed=${android.os.SystemClock.elapsedRealtime() - preparationStartedAt}ms"
            )
            throw cancelled
        } catch (failure: Exception) {
            CrashDiagnostics.updateLyricsPreparation(
                "failed; inputLines=${lyrics.size}; elapsed=${android.os.SystemClock.elapsedRealtime() - preparationStartedAt}ms; " +
                    "error=${failure.javaClass.simpleName}: ${failure.message.orEmpty().take(180)}"
            )
            throw failure
        }
    }
    val isLyricsPrepared = preparedSyncedLyrics != null
    val isKaraokeMode = preparedSyncedLyrics?.isKaraokeMode ?: false
    // The UI's neutral timing value is 0 ms; karaoke playback uses a fixed +20 ms
    // internal baseline so this compensation is invisible in the adjustment controls.
    val timedPositionProvider: () -> Int = remember(currentPositionProvider, isKaraokeMode) {
        if (isKaraokeMode) {
            {
                (currentPositionProvider().toLong() + DEFAULT_KARAOKE_TIMING_BASE_OFFSET_MS)
                    .coerceIn(0L, Int.MAX_VALUE.toLong())
                    .toInt()
            }
        } else {
            currentPositionProvider
        }
    }
    // Rendering quality is not reduced based on the device's RAM classification.
    // Only an explicit caller request may select the optional low-cost presentation.
    val useLowCostLyricsRendering = forceLowCostRendering
    // Lyrics are playback-critical rather than decorative. Sample every presented
    // display frame even when the global animation preference is capped at 20/30 FPS;
    // otherwise rapid rap syllables can jump several timed words per rendered update.
    val karaokeFrameTimeNanos = rememberAppAnimationFrameTimeNanos(
        active = isPlaying && isLyricsPrepared,
        forceDisplayRefresh = false
    )

    // The prepared row list and all word-time boundaries were built off-main.
    // Keep the empty fallback stable while the worker result is being prepared.
    val displayItems = preparedSyncedLyrics?.displayItems.orEmpty()

    // Interpolate from Media3's live playback position at display-frame cadence. The
    // dedicated clock applies bounded phase correction and re-anchors on seeks, pauses,
    // invalid frame gaps and decoder clock discontinuities.
    // Keep the displayed clock scoped to the active track so a new queue item cannot
    // inherit the previous track's final lyric position.
    // Online SongItem IDs are derived from String.hashCode(). Use the original video ID
    // as the primary identity so a hash collision or repeated queue entry cannot inherit
    // another track's final lyric clock.
    val lyricTrackKey = currentSong?.videoId?.takeIf { it.isNotBlank() }
        ?: currentSong?.path?.takeIf { it.isNotBlank() }
        ?: currentSong?.id?.toString()
    val lyricClock = remember(lyricTrackKey) {
        mutableIntStateOf(timedPositionProvider().coerceAtLeast(0))
    }
    // Dedicated authoritative Media3 clock for line activation and highlighting.
    // The smoothed clock below remains available for word-sweep rendering only.
    val lineSyncClock = remember(lyricTrackKey) {
        mutableIntStateOf(currentPositionProvider().coerceAtLeast(0))
    }
    val karaokePlaybackClock = remember(lyricTrackKey) { KaraokePlaybackClock() }
    LaunchedEffect(
        isPlaying, lyricTrackKey, lyrics, timedPositionProvider, playbackSpeedProvider,
        isKaraokeMode, isLyricsPrepared
    ) {
        if (!isLyricsPrepared) return@LaunchedEffect
        val initialPosition = timedPositionProvider().coerceAtLeast(0)
        var previousPosition = initialPosition
        karaokePlaybackClock.reset(initialPosition)
        lyricClock.intValue = initialPosition
        lineSyncClock.intValue = currentPositionProvider().coerceAtLeast(0)

        if (isPlaying) {
            // Collect one continuous stream from the shared display-VSYNC clock for
            // both word-timed karaoke and ordinary line-synced lyrics.
            // No timer or second frame loop competes with the renderer.
            snapshotFlow { karaokeFrameTimeNanos.value }
                .filter { it > 0L }
                .collect { frameNanos ->
                    val actualMs = timedPositionProvider().coerceAtLeast(0)
                    val framePosition = if (
                        actualMs < previousPosition - 750 &&
                        actualMs <= (displayItems.firstOrNull()?.activeStartTimeMs ?: 0L) + 1200L
                    ) {
                        // Re-anchor word timing when a track restarts from the beginning.
                        karaokePlaybackClock.reset(actualMs)
                        actualMs
                    } else {
                        karaokePlaybackClock.update(
                            frameTimeNanos = frameNanos,
                            actualPositionMs = actualMs,
                            playbackSpeed = playbackSpeedProvider(),
                            isPlaying = true
                        )
                    }
                    previousPosition = actualMs
                    if (lineSyncClock.intValue != actualMs) {
                        lineSyncClock.intValue = actualMs
                    }
                    if (lyricClock.intValue != framePosition) {
                        lyricClock.intValue = framePosition
                    }
                }
        } else {
            while (true) {
                if (!isPlaying) {
                    // Keep paused seeks responsive without running an idle display-frame loop.
                    val actualMs = timedPositionProvider().coerceAtLeast(0)
                    val rewoundToStart = actualMs < previousPosition - 750 &&
                        actualMs <= (displayItems.firstOrNull()?.activeStartTimeMs ?: 0L) + 1200L
                    karaokePlaybackClock.reset(actualMs)
                    if (lineSyncClock.intValue != actualMs) lineSyncClock.intValue = actualMs
                    if (lyricClock.intValue != actualMs) lyricClock.intValue = actualMs
                    previousPosition = actualMs
                    delay(if (android.os.Build.VERSION.SDK_INT <= android.os.Build.VERSION_CODES.M) 80L else 60L)
                } else {
                    // Ordinary synced lyrics only need accurate line changes, not word-sweep FPS.
                    val interval = if (android.os.Build.VERSION.SDK_INT <= android.os.Build.VERSION_CODES.M) 84L else 40L
                    delay(interval)
                    val actualMs = timedPositionProvider().coerceAtLeast(0)
                    val rewoundToStart = actualMs < previousPosition - 750 &&
                        actualMs <= (displayItems.firstOrNull()?.activeStartTimeMs ?: 0L) + 1200L
                    if (rewoundToStart) {
                        // A replay/restart of the same song does not change currentSong.id.
                        // Re-anchor the active clock without changing the listener's list position.
                        karaokePlaybackClock.reset(actualMs)
                    }
                    if (lineSyncClock.intValue != actualMs) lineSyncClock.intValue = actualMs
                    if (lyricClock.intValue != actualMs) lyricClock.intValue = actualMs
                    previousPosition = actualMs
                }
            }
        }
    }
    // Ordinary synced-line highlighting uses provider line timestamps only.
    // Karaoke word sweep continues to use its own timed-word clock.
    val lineStartTimes = remember(displayItems) {
        LongArray(displayItems.size) { index -> displayItems[index].line.startTimeMs }
    }
    // Karaoke row emphasis must not advance just because the next line has begun.
    // Build the same end-of-word / silent-gap handoff used by the shared lyric timeline,
    // but use this screen's full row timing (including any backing-vocal words).
    val karaokeActiveTimeline = remember(displayItems, isKaraokeMode) {
        if (!isKaraokeMode) {
            emptyList()
        } else {
            displayItems.mapIndexed { index, item ->
                val nextStart = displayItems.getOrNull(index + 1)?.activeStartTimeMs
                val finalWordEnd = item.finalWordEndTimeMs
                val completionTime = when {
                    finalWordEnd == null -> nextStart ?: Long.MAX_VALUE
                    nextStart == null -> finalWordEnd
                    nextStart > finalWordEnd ->
                        finalWordEnd + ((nextStart - finalWordEnd) / 2L)
                    else -> finalWordEnd
                }
                LineSyncedLyricTimeline.Entry(
                    line = item.line,
                    startTimeMs = item.activeStartTimeMs,
                    completionTimeMs = completionTime,
                    lastWordEndMs = finalWordEnd
                )
            }
        }
    }
    val karaokeActiveSwitchTimes = remember(karaokeActiveTimeline) {
        LineSyncedLyricTimeline.buildActiveSwitchTimes(karaokeActiveTimeline)
    }
    // A manually tapped karaoke row takes visual ownership immediately instead of
    // waiting for the previous row's completion/midpoint handoff.
    var manuallySelectedKaraokeLine by remember(lyricTrackKey) {
        mutableIntStateOf(-1)
    }
    var manualKaraokeSelectionReachedStart by remember(lyricTrackKey) {
        mutableStateOf(false)
    }
    LaunchedEffect(
        manuallySelectedKaraokeLine,
        lyricClock.intValue,
        karaokeActiveTimeline
    ) {
        val selectedIndex = manuallySelectedKaraokeLine
        if (selectedIndex < 0) return@LaunchedEffect
        val selectedEntry = karaokeActiveTimeline.getOrNull(selectedIndex) ?: run {
            manuallySelectedKaraokeLine = -1
            manualKaraokeSelectionReachedStart = false
            return@LaunchedEffect
        }
        val position = lyricClock.intValue.toLong()
        val selectedStart = addLyricTimeOffset(
            selectedEntry.startTimeMs,
            DEFAULT_KARAOKE_TIMING_BASE_OFFSET_MS
        )
        val selectedEnd = addLyricTimeOffset(
            selectedEntry.completionTimeMs,
            DEFAULT_KARAOKE_TIMING_BASE_OFFSET_MS
        )
        if (position in selectedStart..selectedEnd) {
            manualKaraokeSelectionReachedStart = true
        } else if (manualKaraokeSelectionReachedStart && position > selectedEnd) {
            manuallySelectedKaraokeLine = -1
            manualKaraokeSelectionReachedStart = false
        }
    }
    val activeIndex by remember(
        displayItems, lineStartTimes, lineSyncClock, lyricClock, currentSong?.duration,
        isKaraokeMode, karaokeActiveTimeline, karaokeActiveSwitchTimes,
        manuallySelectedKaraokeLine
    ) {
        derivedStateOf {
            // The karaoke background and its painted word frontier must share one clock.
            // Otherwise the raw Media3 sample can switch rows a frame before the final
            // glyph is visibly filled by the interpolated sweep renderer.
            val currentPos = if (isKaraokeMode) {
                lyricClock.intValue.toLong()
            } else {
                lineSyncClock.intValue.toLong()
            }
            val actualPlaybackPosition = lineSyncClock.intValue.toLong()
            val songDurationMs = currentSong?.duration?.takeIf { it > 0L }
            val hasPassedSongEnd = songDurationMs != null &&
                actualPlaybackPosition >= songDurationMs

            if (!isLyricsPrepared || displayItems.isEmpty() || hasPassedSongEnd) {
                -1
            } else if (isKaraokeMode) {
                manuallySelectedKaraokeLine.takeIf { it >= 0 } ?: 
                    LineSyncedLyricTimeline.activeIndexAtSwitchTimes(
                        timeline = karaokeActiveTimeline,
                        activeSwitchTimes = karaokeActiveSwitchTimes,
                        positionMs = currentPos
                    )
            } else {
                binarySearchLineStartIndex(lineStartTimes, currentPos)
            }
        }
    }

    // Keep independent scroll boundaries for both timing modes. Karaoke follows
    // word completion; ordinary synced lyrics begin two-thirds of the way through each line-start gap.
    val karaokeScrollBoundaries = remember(displayItems, isKaraokeMode) {
        LongArray(displayItems.size).also { boundaries ->
            var greatest = Long.MIN_VALUE
            displayItems.forEachIndexed { index, item ->
                val boundary = if (isKaraokeMode) {
                    val timingOffset = DEFAULT_KARAOKE_TIMING_BASE_OFFSET_MS
                    LineSyncedLyricTimeline.karaokeScrollStartTimeMs(
                        entryStartTimeMs = addLyricTimeOffset(item.activeStartTimeMs, timingOffset),
                        finalWordEndMs = item.finalWordEndTimeMs
                            ?.let { addLyricTimeOffset(it, timingOffset) },
                        nextStartTimeMs = displayItems.getOrNull(index + 1)?.activeStartTimeMs
                            ?.let { addLyricTimeOffset(it, timingOffset) }
                    )
                } else {
                    Long.MAX_VALUE
                }
                greatest = maxOf(greatest, boundary)
                boundaries[index] = greatest
            }
        }
    }
    val karaokeScrollTargetIndex by remember(
        displayItems, karaokeScrollBoundaries, lineSyncClock, currentSong?.duration,
        isKaraokeMode
    ) {
        derivedStateOf {
            val position = lineSyncClock.intValue.toLong()
            val songDurationMs = currentSong?.duration?.takeIf { it > 0L }
            val finalWordEnd = displayItems.lastOrNull()?.finalWordEndTimeMs
                ?.let { addLyricTimeOffset(it, DEFAULT_KARAOKE_TIMING_BASE_OFFSET_MS) }
            if (
                !isKaraokeMode ||
                displayItems.isEmpty() ||
                position < addLyricTimeOffset(
                    displayItems.first().activeStartTimeMs,
                    DEFAULT_KARAOKE_TIMING_BASE_OFFSET_MS
                ) ||
                (songDurationMs != null && position >= songDurationMs) ||
                (finalWordEnd != null && position > finalWordEnd + 1_000L)
            ) {
                -1
            } else {
                var low = 0
                var high = karaokeScrollBoundaries.lastIndex
                var lastCompleted = -1
                while (low <= high) {
                    val middle = (low + high) ushr 1
                    if (position >= karaokeScrollBoundaries[middle]) {
                        lastCompleted = middle
                        low = middle + 1
                    } else {
                        high = middle - 1
                    }
                }
                (lastCompleted + 1).coerceIn(0, displayItems.lastIndex)
            }
        }
    }
    val lineSyncedScrollBoundaries = remember(displayItems, isKaraokeMode) {
        LongArray(displayItems.size).also { boundaries ->
            var greatest = Long.MIN_VALUE
            displayItems.forEachIndexed { index, item ->
                val boundary = if (!isKaraokeMode) {
                    LineSyncedLyricTimeline.lineSyncedScrollStartTimeMs(
                        currentLineStartTimeMs = item.line.startTimeMs,
                        nextLineStartTimeMs = displayItems.getOrNull(index + 1)?.line?.startTimeMs
                    )
                } else {
                    Long.MAX_VALUE
                }
                greatest = maxOf(greatest, boundary)
                boundaries[index] = greatest
            }
        }
    }
    val lineSyncedScrollTargetIndex by remember(
        displayItems, lineSyncedScrollBoundaries, lineSyncClock, currentSong?.duration,
        isKaraokeMode
    ) {
        derivedStateOf {
            val position = lineSyncClock.intValue.toLong()
            val songDurationMs = currentSong?.duration?.takeIf { it > 0L }
            if (
                isKaraokeMode ||
                displayItems.isEmpty() ||
                position < displayItems.first().line.startTimeMs ||
                (songDurationMs != null && position >= songDurationMs)
            ) {
                -1
            } else {
                var low = 0
                var high = lineSyncedScrollBoundaries.lastIndex
                var lastCompleted = -1
                while (low <= high) {
                    val middle = (low + high) ushr 1
                    if (position >= lineSyncedScrollBoundaries[middle]) {
                        lastCompleted = middle
                        low = middle + 1
                    } else {
                        high = middle - 1
                    }
                }
                (lastCompleted + 1).coerceIn(0, displayItems.lastIndex)
            }
        }
    }

    val lyricsDensity = LocalDensity.current
    val lastKaraokeCenteredIndex = remember(lyricTrackKey) { mutableIntStateOf(-1) }
    val lastLineSyncedCenteredIndex = remember(lyricTrackKey) { mutableIntStateOf(-1) }

    LaunchedEffect(lyricTrackKey, displayItems) {
        if (displayItems.isNotEmpty()) {
            listState.scrollToItem(0)
            lastKaraokeCenteredIndex.intValue = -1
            lastLineSyncedCenteredIndex.intValue = -1
        }
    }

    LaunchedEffect(
        karaokeScrollTargetIndex, displayItems, lyricsDensity, isKaraokeMode
    ) {
        if (!isKaraokeMode || karaokeScrollTargetIndex !in displayItems.indices) {
            return@LaunchedEffect
        }
        val previousIndex = lastKaraokeCenteredIndex.intValue
        val isInitialOrSeek = previousIndex < 0 ||
            kotlin.math.abs(karaokeScrollTargetIndex - previousIndex) > 1
        val outgoing = displayItems.getOrNull(karaokeScrollTargetIndex - 1)
        val incoming = displayItems.getOrNull(karaokeScrollTargetIndex)
        val timingOffset = DEFAULT_KARAOKE_TIMING_BASE_OFFSET_MS
        val scrollFinishTimeMs = if (outgoing != null && incoming != null) {
            LineSyncedLyricTimeline.karaokeScrollFinishTimeMs(
                finalWordEndMs = outgoing.finalWordEndTimeMs
                    ?.let { addLyricTimeOffset(it, timingOffset) },
                nextStartTimeMs = addLyricTimeOffset(incoming.activeStartTimeMs, timingOffset)
            )
        } else {
            incoming?.activeStartTimeMs
                ?.let { addLyricTimeOffset(it, timingOffset) }
                ?: Long.MAX_VALUE
        }
        val remainingPlaybackMs =
            (scrollFinishTimeMs - lineSyncClock.intValue.toLong()).coerceAtLeast(0L)
        val speed = playbackSpeedProvider().takeIf { it.isFinite() && it > 0f } ?: 1f
        val scrollDurationMs = if (isInitialOrSeek || scrollFinishTimeMs == Long.MAX_VALUE) {
            0
        } else {
            (remainingPlaybackMs.coerceAtLeast(16L) / speed)
                .roundToInt()
                .coerceAtLeast(16)
        }
        scrollSyncedDisplayRowToCenter(
            listState = listState,
            index = karaokeScrollTargetIndex,
            estimatedItemHalfHeightPx = with(lyricsDensity) { 36.dp.roundToPx() },
            durationMs = scrollDurationMs,
            immediate = isInitialOrSeek
        )
        lastKaraokeCenteredIndex.intValue = karaokeScrollTargetIndex
    }

    LaunchedEffect(
        lineSyncedScrollTargetIndex, displayItems, lyricsDensity, isKaraokeMode, isPlaying
    ) {
        if (
            isKaraokeMode ||
            !isPlaying ||
            lineSyncedScrollTargetIndex !in displayItems.indices
        ) {
            return@LaunchedEffect
        }
        val previousIndex = lastLineSyncedCenteredIndex.intValue
        val isInitialOrSeek = previousIndex < 0 ||
            kotlin.math.abs(lineSyncedScrollTargetIndex - previousIndex) > 1
        val incomingLineStartMs = displayItems[lineSyncedScrollTargetIndex].line.startTimeMs
        val remainingPlaybackMs =
            (incomingLineStartMs - lineSyncClock.intValue.toLong()).coerceAtLeast(0L)
        val speed = playbackSpeedProvider().takeIf { it.isFinite() && it > 0f } ?: 1f
        val scrollDurationMs = if (isInitialOrSeek) {
            0
        } else {
            (remainingPlaybackMs.coerceAtLeast(16L) / speed)
                .roundToInt()
                .coerceAtLeast(16)
        }
        scrollSyncedDisplayRowToCenter(
            listState = listState,
            index = lineSyncedScrollTargetIndex,
            estimatedItemHalfHeightPx = with(lyricsDensity) { 36.dp.roundToPx() },
            durationMs = scrollDurationMs,
            immediate = isInitialOrSeek
        )
        lastLineSyncedCenteredIndex.intValue = lineSyncedScrollTargetIndex
    }

    SideEffect {
        val prepared = preparedSyncedLyrics
        val visibleRows = listState.layoutInfo.visibleItemsInfo.size
        val frameRate = AppAnimationFrameRateController.frameRate.value
        CrashDiagnostics.updateLyricsRendering(
            "Synced/Karaoke; renderer=${if (isKaraokeMode) "cached TextLayoutResult + direct Canvas word sweep" else "single TextLayoutResult + Canvas contour"}; " +
                "prepared=$isLyricsPrepared; lines=${prepared?.displayItems?.size ?: lyrics.size}; " +
                "visibleRows=$visibleRows; totalWords=${prepared?.totalWordCount ?: -1}; " +
                "maxWordsPerLine=${prepared?.maxWordsPerLine ?: -1}; " +
                "totalTextChars=${prepared?.totalTextCharacters ?: -1}; " +
                "longestLineChars=${prepared?.longestLineCharacters ?: -1}; " +
                "backgroundLines=${prepared?.linesWithBackground ?: -1}; " +
                "activeIndex=$activeIndex; autoScroll=karaoke+line-synced-two-thirds; " +
                "karaoke=$isKaraokeMode; playing=$isPlaying; frameRatePref=$frameRate; " +
                "rowAlpha=colour modulation; offscreenRowLayers=disabled; karaokeBlur=disabled; " +
                "outlineWidthDp=$gradientFontBorderWidth"
        )
    }
    // Both timing modes now follow playback: ordinary LRC transitions from the
    // two-thirds of the gap between line starts to the incoming line's exact start.

    // Avoid a full-screen offscreen composition on every karaoke frame.
    // The active-line emphasis and generous edge padding keep the reading focus clear.
    BoxWithConstraints(modifier = modifier) {
        if (!isLyricsPrepared) {
            LoadingIndicator(
                modifier = Modifier.align(Alignment.Center).size(32.dp),
                color = dynamicAccentColor
            )
        } else {
        // The two-pane landscape player has a much shorter lyrics viewport than portrait.
        // Scale against that real viewport instead of keeping the portrait 38sp lyric size.
        val viewportScale = if (isLandscape && maxHeight != Dp.Infinity) {
            // The lyrics pane occupies only half of the landscape player. On phones
            // that half is much narrower than on tablets, so height-only scaling leaves
            // the same 38sp type disproportionately large. Fit to both pane dimensions.
            val heightScale = (maxHeight.value / 420f).coerceIn(0.58f, 0.86f)
            val widthScale = (maxWidth.value / 460f).coerceIn(0.58f, 0.86f)
            minOf(heightScale, widthScale)
        } else {
            1f
        }
        val lyricsScale = (configuredLyricsScale * viewportScale).coerceIn(0.48f, 1.18f)

        // Reserve half the viewport at both ends so even the first and last lines
        // can occupy the same centred reading position as every line between them.
        val activeLineEdgePadding = (maxHeight / 2f - 36.dp).coerceAtLeast(40.dp)
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = activeLineEdgePadding,
                bottom = activeLineEdgePadding
            ),
            verticalArrangement = Arrangement.spacedBy(0.dp)
        ) {
            itemsIndexed(
                items = displayItems,
                key = { _, item -> "${item.line.startTimeMs}_${item.originalIndex}" }
            ) { displayIndex, item ->
                val line = item.line
                val isActive = displayIndex == activeIndex
                val isPast = displayIndex < activeIndex
                // Keep an outgoing karaoke row composited until its own final word
                // has completed, even if the next row already owns the active
                // background. This prevents the last glyph from being cut off by
                // the single-row activeIndex handoff.
                val hasTimedKaraokeContent =
                    (line.isWordByWord && line.words.isNotEmpty()) || line.backgroundWords.isNotEmpty()
                val karaokeSweepVisible = hasTimedKaraokeContent &&
                    lyricClock.intValue.toLong() >= (
                        lyricsActivationTimeMs(line)
                            .let { addLyricTimeOffset(it, item.wordTimeOffsetMs) }
                    ) &&
                    // Keep the completed sweep alive briefly beyond its exact
                    // endpoint. Playback clocks update on display frames, so a frame
                    // may land just after the end timestamp; removing the outgoing row
                    // on that first late frame would hide the fully-highlighted glyph.
                    (
                        (isPast && manuallySelectedKaraokeLine < 0) ||
                            lyricClock.intValue.toLong() <= (
                                finalKaraokeWordEndMs(line)
                                    ?.let { addLyricTimeOffset(it, item.wordTimeOffsetMs) }
                                    ?.let { addLyricTimeOffset(it, 120L) }
                                    ?: Long.MIN_VALUE
                            )
                    )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                ) {
                    if (line.isInterlude) {
                        if (isActive) {
                            InterludeItem(
                                line = line,
                                accentColor = dynamicAccentColor,
                                contentColor = contentColor
                            )
                        }
                    } else {
                        LyricLineItem(
                            line = line,
                            isActive = isActive,
                            isPast = isPast,
                            isKaraokeVisible = karaokeSweepVisible,
                            showBackgroundVocals = isKaraokeMode,
                            currentPositionState = lyricClock,
                            wordTimeOffsetMs = item.wordTimeOffsetMs,
                            lineCompletionTimeMs = karaokeActiveTimeline
                                .getOrNull(displayIndex)
                                ?.completionTimeMs
                                ?.let { addLyricTimeOffset(it, item.wordTimeOffsetMs) },
                            contentColor = contentColor,
                            accentColor = dynamicAccentColor,
                            lyricsColorStyle = lyricsColorStyle,
                            textScale = lyricsScale * when (lyricsVisualStyle) {
                                "__removed__" -> 1.045f
                                "__removed__" -> 1.015f
                                else -> 1f
                            },
                            alignment = lyricsAlignment,
                            visualStyle = lyricsVisualStyle,
                            gradientFontBorderWidth = gradientFontBorderWidth,
                            centerLineLyrics = centerLineLyrics,
                            fontFamilyChoice = lyricsFontFamily,
                            lowCostRendering = useLowCostLyricsRendering,
                            onClick = {
                                if (isKaraokeMode) {
                                    manuallySelectedKaraokeLine = displayIndex
                                    manualKaraokeSelectionReachedStart = false
                                }
                                // In karaoke mode, seek to the active-row handoff boundary,
                                // while the tapped row is highlighted immediately by the
                                // manual selection override above.
                                val karaokeHandoffMs = if (isKaraokeMode) {
                                    val previousRowHandoff = karaokeActiveSwitchTimes
                                        .getOrNull(displayIndex - 1)
                                        ?: Long.MIN_VALUE
                                    maxOf(item.activeStartTimeMs, previousRowHandoff)
                                } else {
                                    line.startTimeMs
                                }
                                onSeekTo(
                                    karaokeHandoffMs.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
                                )
                            }
                        )
                    }
                }
            }

            // ── Metadata footer at the end of lyrics ──
            item(key = "lyrics_metadata_footer") {
                LyricsMetadataFooter(
                    currentSong = currentSong,
                    selectedProvider = selectedProvider,
                    providerResults = providerResults,
                    contentColor = contentColor
                )
            }
        }
        }
    }
}

// ════════════════════════════════════════════════════════════════════════════════
// ─ Lyric Line Item Composable - APPLE MUSIC STYLE HIGHLIGHTING
// ════════════════════════════════════════════════════════════════════════════════

@Composable
private fun LyricLineItem(
    line: LyricLine,
    isActive: Boolean,
    isPast: Boolean,
    isKaraokeVisible: Boolean,
    showBackgroundVocals: Boolean,
    currentPositionState: androidx.compose.runtime.State<Int>,
    wordTimeOffsetMs: Long = 0L,
    lineCompletionTimeMs: Long? = null,
    contentColor: Color,
    accentColor: Color,
    lyricsColorStyle: String,
    textScale: Float,
    alignment: String,
    gradientFontBorderWidth: Dp = 1.dp,
    centerLineLyrics: Boolean = false,
    fontFamilyChoice: String,
    visualStyle: String = "Minimal",
    onClick: () -> Unit,
    lowCostRendering: Boolean = false
) {
    val isKaraoke = line.isWordByWord && line.words.isNotEmpty()
    val showKaraokeSweep = isKaraoke && isKaraokeVisible
    val showBackgroundSweep = showBackgroundVocals &&
        line.backgroundWords.isNotEmpty() && isKaraokeVisible
    val timedWords = remember(line.words, wordTimeOffsetMs) {
        shiftLyricsWordTimes(line.words, wordTimeOffsetMs)
    }
    val timedBackgroundWords = remember(line.backgroundWords, wordTimeOffsetMs) {
        shiftLyricsWordTimes(line.backgroundWords, wordTimeOffsetMs)
    }

    if (lowCostRendering) {
        // Keep the compact renderer inexpensive, but do not remove time-synchronized
        // highlighting. The cached single-layout sweep has no offscreen layer or glyph
        // geometry rebuild, so it is suitable for the landscape/low-cost path as well.
        val lowCostAlignment = if (centerLineLyrics) {
            TextAlign.Center
        } else {
            when (alignment) {
                "Left" -> TextAlign.Start
                "Center" -> TextAlign.Center
                else -> if (line.isRightAligned) TextAlign.End else TextAlign.Start
            }
        }
        val lowCostColor = when (lyricsColorStyle) {
            "UI Matching" -> uiMatchingLyricsColor(
                accentColor, DsmusicTheme.colorScheme.background
            )
            "White", "Home Studio Gradient" -> Color.White
            else -> contentColor
        }
        val lowCostHighlightColor = ensureLyricsHighlightContrast(
            lowCostColor,
            DsmusicTheme.colorScheme.background
        )
        val lowCostIsLightTheme =
            DsmusicTheme.colorScheme.background.luminance() >= 0.5f
        val lowCostInactiveColor = if (lowCostIsLightTheme) {
            DsmusicTheme.colorScheme.onSurface
        } else {
            lowCostColor
        }
        val lowCostKaraokeBaseColor = lowCostInactiveColor.copy(
            alpha = if (lyricsColorStyle == "UI Matching") 0.78f
                else if (lowCostIsLightTheme) 0.42f else 0.18f
        )
        val lowCostSyncedInactiveColor = if (lowCostIsLightTheme) {
            DsmusicTheme.colorScheme.onSurface
        } else {
            contentColor
        }
        val lowCostHighlightBrush = if (lyricsColorStyle == "Home Studio Gradient") {
            dsmusicKaraokeHighlightBrush(DsmusicTheme.colorScheme.background)
        } else {
            SolidColor(lowCostHighlightColor)
        }
        // Match the dim text paint used by the full-cost renderer: only the
        // active line is fully lit; surrounding lines stay deliberately subdued.
        val lowCostAlpha = when {
            isActive -> 1f
            isPast -> 0.12f
            else -> 0.08f
        }
        val lowCostInactiveAlpha = if (lyricsColorStyle == "UI Matching") {
            0.78f
        } else if (lowCostIsLightTheme) {
            if (isPast) 0.16f else 0.12f
        } else {
            lowCostAlpha
        }
        val lowCostFont = when (fontFamilyChoice) {
            "Sans" -> FontFamily.SansSerif
            "Serif" -> FontFamily.Serif
            "Mono" -> FontFamily.Monospace
            else -> GoogleSansFlexNonRounded
        }
        val lowCostStyle = DsmusicTheme.typography.headlineMedium.copy(
            brush = null,
            shadow = if (visualStyle == "__removed__") {
                androidx.compose.ui.graphics.Shadow(
                    color = accentColor.copy(alpha = 0.18f),
                    offset = androidx.compose.ui.geometry.Offset.Zero,
                    blurRadius = 8f
                )
            } else null,
            fontFamily = lowCostFont,
            fontSize = 38.sp * textScale,
            fontWeight = FontWeight.Bold,
            lineHeight = 50.sp * textScale,
            textAlign = lowCostAlignment,
            platformStyle = PlatformTextStyle(includeFontPadding = true)
        )
        val lowCostBackgroundStyle = DsmusicTheme.typography.bodySmall.copy(
            fontFamily = lowCostFont,
            fontSize = 18.sp * textScale,
            lineHeight = 26.sp * textScale,
            textAlign = lowCostAlignment,
            shadow = null,
            brush = null
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    // Glass is restricted to active karaoke rows; synced rows stay clear.
                    if (isActive && isKaraoke && visualStyle == "__removed__") {
                        drawRoundRect(
                            color = contentColor.copy(alpha = 0.075f),
                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(
                                18.dp.toPx(),
                                18.dp.toPx()
                            )
                        )
                    }
                    // The accent rail remains the ordinary synced-line indicator.
                    if (isActive && !isKaraoke) {
                        val railHeight = (size.height - 20.dp.toPx()).coerceAtLeast(0f)
                        drawRoundRect(
                            color = accentColor.copy(alpha = 0.98f),
                            topLeft = androidx.compose.ui.geometry.Offset(5.dp.toPx(), 10.dp.toPx()),
                            size = androidx.compose.ui.geometry.Size(3.dp.toPx(), railHeight),
                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(
                                1.5.dp.toPx(),
                                1.5.dp.toPx()
                            )
                        )
                    }
                }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onClick
                )
                .padding(
                    start = if (centerLineLyrics) 24.dp else 28.dp,
                    end = 24.dp,
                    top = 12.dp,
                    bottom = 12.dp
                )
        ) {
            if (showKaraokeSweep) {
                KaraokeSweepText(
                    text = line.content,
                    words = timedWords,
                    wordOffset = 0,
                    positionState = currentPositionState,
                    style = lowCostStyle,
                    baseColor = lowCostKaraokeBaseColor,
                    highlightBrush = lowCostHighlightBrush,
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = Int.MAX_VALUE
                )
            } else {
                Text(
                    text = line.content,
                    style = if (isActive && !isKaraoke && lyricsColorStyle == "Home Studio Gradient") {
                        lowCostStyle.copy(brush = lowCostHighlightBrush)
                    } else lowCostStyle,
                    color = if (isActive && !isKaraoke && lyricsColorStyle == "Home Studio Gradient") {
                        Color.Unspecified
                    } else if (isActive && !isKaraoke) {
                        lowCostHighlightColor
                    } else if (!isKaraoke) {
                        lowCostSyncedInactiveColor.copy(alpha = lowCostInactiveAlpha)
                    } else {
                        lowCostInactiveColor.copy(alpha = lowCostInactiveAlpha)
                    },
                    maxLines = Int.MAX_VALUE
                )
            }
            if (showBackgroundVocals && !line.backgroundContent.isNullOrBlank()) {
                if (showBackgroundSweep) {
                    KaraokeSweepText(
                        text = line.backgroundContent,
                        words = timedBackgroundWords,
                        wordOffset = 0,
                        positionState = currentPositionState,
                        style = lowCostBackgroundStyle,
                        baseColor = lowCostInactiveColor.copy(alpha = if (lowCostIsLightTheme) 0.24f else 0.14f),
                        highlightBrush = lowCostHighlightBrush,
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        maxLines = 2
                    )
                } else {
                    Text(
                        text = line.backgroundContent,
                        style = lowCostBackgroundStyle,
                        color = if (isActive && !isKaraoke) {
                            lowCostColor.copy(alpha = 0.24f)
                        } else if (!isKaraoke && !isActive) {
                            lowCostSyncedInactiveColor.copy(
                                alpha = if (lowCostIsLightTheme) 0.12f else 0.08f
                            )
                        } else {
                            lowCostInactiveColor.copy(
                                alpha = if (lowCostIsLightTheme) {
                                    if (isActive) 0.24f else 0.12f
                                } else {
                                    if (isActive) 0.24f else 0.08f
                                }
                            )
                        },
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        maxLines = 2
                    )
                }
            }
        }
        return
    }
    // Keep the same 1 dp gradient font contour in the fullscreen renderer.
    val lineSyncedGradientBorderWidth = gradientFontBorderWidth
    // Preserve the previous row emphasis without applying alpha to a composited
    // graphics layer. Text alpha is cheaper and avoids an off-screen surface per row.
    val alpha = when {
        isActive -> 1f
        isPast -> 0.50f
        else -> 0.40f
    }


    val bracketMatch = remember(line.content) {
        Regex("""^(.*?)\s*([({\[].+?[)}\]])\s*$""").find(line.content)
    }
    
    val hasValidMainContent = remember(bracketMatch) {
        bracketMatch != null && bracketMatch.groupValues[1].isNotBlank()
    }

    val mainContent = remember(line.content, bracketMatch, hasValidMainContent) {
        if (hasValidMainContent) {
            bracketMatch!!.groupValues[1].trimEnd() + " "
        } else {
            line.content + " "
        }
    }
    
    val bracketContent = remember(line.content, bracketMatch, hasValidMainContent) {
        if (hasValidMainContent) {
            bracketMatch!!.groupValues[2] + " "
        } else {
            null
        }
    }
    
    val bracketStartIndex = remember(line.content, bracketMatch, hasValidMainContent) {
        if (hasValidMainContent) bracketMatch!!.groups[2]?.range?.first ?: -1 else -1
    }

    val lyricFontFamily = when (fontFamilyChoice) {
        "Sans" -> FontFamily.SansSerif
        "Serif" -> FontFamily.Serif
        "Mono" -> FontFamily.Monospace
        else -> GoogleSansFlexNonRounded
    }
    // Both ordinary synced active lines and karaoke's sung sweep use the
    // same contrast-adjusted Home Studio gradient palette.
    val karaokeHighlightBrush = if (lyricsColorStyle == "Home Studio Gradient") {
        dsmusicKaraokeHighlightBrush(DsmusicTheme.colorScheme.background)
    } else null
    val lyricsBrush = karaokeHighlightBrush
    val selectedLyricsColor = when (lyricsColorStyle) {
        "UI Matching" -> accentColor
        "White", "Home Studio Gradient" -> Color.White
        else -> contentColor
    }
    // Theme player backgrounds use this exact theme surface. Raise only a low-contrast
    // active highlight while retaining the selected UI-matching hue.
    val renderedColor = ensureLyricsHighlightContrast(
        selectedLyricsColor,
        DsmusicTheme.colorScheme.background
    )
    // Use the theme's contrasting foreground for unsung glyphs on light surfaces;
    // the selected lyric colour/gradient remains reserved for the sung sweep.
    val isLightLyricsSurface = DsmusicTheme.colorScheme.background.luminance() >= 0.5f
    val dimColor = if (lyricsColorStyle == "UI Matching") {
        // Keep unsung and surrounding rows readable; the active word sweep still
        // uses the selected accent, while the base text uses the theme foreground.
        DsmusicTheme.colorScheme.onSurface.copy(alpha = 0.78f)
    } else if (isLightLyricsSurface) {
        DsmusicTheme.colorScheme.onSurface.copy(alpha = 0.42f * alpha)
    } else {
        renderedColor.copy(alpha = 0.20f * alpha)
    }
    // Ordinary synced lines must not inherit a faint version of the selected
    // highlight hue. Keep their inactive paint neutral; karaoke keeps dimColor.
    val syncedInactiveColor = if (lyricsColorStyle == "UI Matching") {
        DsmusicTheme.colorScheme.onSurface.copy(alpha = 0.78f)
    } else if (isLightLyricsSurface) {
        DsmusicTheme.colorScheme.onSurface.copy(alpha = 0.42f * alpha)
    } else {
        contentColor.copy(alpha = 0.20f * alpha)
    }
    val litColor = renderedColor

    val commonModifier = Modifier
        .fillMaxWidth()
        .drawBehind {
            // Glass is an optional karaoke-only surface treatment. Ordinary synced
            // lines remain transparent in every style.
            if (isActive && isKaraoke && visualStyle == "__removed__") {
                drawRoundRect(
                    color = contentColor.copy(alpha = 0.075f),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(
                        18.dp.toPx(),
                        18.dp.toPx()
                    )
                )
            }
            // Keep only the slim leading indicator for ordinary synced lines.
            if (isActive && !isKaraoke) {
                val railHeight = (size.height - 20.dp.toPx()).coerceAtLeast(0f)
                drawRoundRect(
                    color = accentColor.copy(alpha = 0.98f),
                    topLeft = androidx.compose.ui.geometry.Offset(5.dp.toPx(), 10.dp.toPx()),
                    size = androidx.compose.ui.geometry.Size(3.dp.toPx(), railHeight),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(
                        1.5.dp.toPx(),
                        1.5.dp.toPx()
                    )
                )
            }
        }
        .clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            onClick = onClick
        )
        .padding(
            start = if (centerLineLyrics) 24.dp else 28.dp,
            end = 24.dp,
            top = 12.dp,
            bottom = 12.dp
        )

    // In the immersive fullscreen player, all lyric lines use a fixed horizontal
    // centre. The inline player continues to respect the saved lyrics alignment.
    val lineAlignment = if (centerLineLyrics) {
        TextAlign.Center
    } else {
        when (alignment) {
            "Left" -> TextAlign.Start
            "Center" -> TextAlign.Center
            else -> if (line.isRightAligned) TextAlign.End else TextAlign.Start
        }
    }
    // Ordinary line-synced lyrics are rendered once, without a backdrop or
    // glow layer. Karaoke keeps its separate word-timing overlay below.
    val mainTextStyle = DsmusicTheme.typography.headlineMedium.copy(
        brush = lyricsBrush,
        fontFamily = lyricFontFamily,
        fontSize = 38.sp * textScale,
        fontWeight = FontWeight.Bold,
        letterSpacing = if (visualStyle == "__removed__") 0.3.sp else 0.sp,
        lineHeight = 50.sp * textScale,
        textAlign = lineAlignment,
        shadow = if (visualStyle == "__removed__") {
            androidx.compose.ui.graphics.Shadow(
                color = accentColor.copy(alpha = 0.22f),
                offset = androidx.compose.ui.geometry.Offset.Zero,
                blurRadius = 12f
            )
        } else null,
        platformStyle = PlatformTextStyle(includeFontPadding = true)
    )

    val bracketTextStyle = DsmusicTheme.typography.bodyLarge.copy(
        brush = lyricsBrush,
        fontFamily = GoogleSansFlexNonRounded,
        fontSize = 20.sp * textScale,
        fontWeight = FontWeight.Medium,
        lineHeight = 28.sp * textScale,
        textAlign = lineAlignment,
        platformStyle = PlatformTextStyle(includeFontPadding = true)
    )

    val gradientOutlineWidthPx = with(LocalDensity.current) {
        gradientFontBorderWidth.toPx()
    }

    Column(modifier = commonModifier) {
        // ── Main Text Box ──
        // One text layout is reused for the dim line and the animated sung prefix.
        Box(modifier = Modifier.fillMaxWidth()
            .padding(horizontal = 6.dp)) {
            if (showKaraokeSweep) {
                KaraokeSweepText(
                    text = mainContent,
                    words = timedWords,
                    wordOffset = 0,
                    positionState = currentPositionState,
                    style = mainTextStyle,
                    baseColor = dimColor,
                    highlightBrush = karaokeHighlightBrush ?: SolidColor(litColor),
                    modifier = Modifier.fillMaxWidth(),
                    lineCompletionTimeMs = lineCompletionTimeMs,
                    outlineWidthPx = if (lyricsBrush != null) gradientOutlineWidthPx else 0f
                )
            } else {
                androidx.compose.runtime.key(isActive, lyricsBrush != null) {
                    LyricsText(
                        text = mainContent,
                        style = if (isKaraoke || !isActive) mainTextStyle.copy(brush = null) else mainTextStyle,
                        color = if (isKaraoke) dimColor else if (isActive && lyricsBrush != null) Color.Unspecified
                            else if (isActive) renderedColor.copy(alpha = alpha) else syncedInactiveColor,
                        maxLines = Int.MAX_VALUE,
                        outlineWidth = lineSyncedGradientBorderWidth,
                        textAlign = lineAlignment,
                        fillTextWidth = true
                    )
                }
            }
        }

        // ── Bracket Text Box ──
        if (bracketContent != null) {
            Box(modifier = Modifier.fillMaxWidth()
                .padding(start = 6.dp, end = 6.dp, top = 4.dp)) {
                if (showKaraokeSweep) {
                    KaraokeSweepText(
                        text = bracketContent,
                        words = timedWords,
                        wordOffset = bracketStartIndex,
                        positionState = currentPositionState,
                        style = bracketTextStyle,
                        baseColor = dimColor,
                        highlightBrush = karaokeHighlightBrush ?: SolidColor(litColor),
                        modifier = Modifier.fillMaxWidth(),
                        lineCompletionTimeMs = lineCompletionTimeMs,
                        // Keep long ad-lib/parenthesized phrases fully laid out so
                        // every timed word can participate in the sweep instead of
                        // clipping the smaller-font tail at the first visual line.
                        maxLines = Int.MAX_VALUE,
                        outlineWidthPx = if (lyricsBrush != null) gradientOutlineWidthPx else 0f
                    )
                } else {
                    androidx.compose.runtime.key(isActive, lyricsBrush != null) {
                        LyricsText(
                            text = bracketContent,
                            style = if (isKaraoke || !isActive) bracketTextStyle.copy(brush = null) else bracketTextStyle,
                            color = if (isKaraoke) dimColor else if (isActive && lyricsBrush != null) Color.Unspecified
                                else if (isActive) renderedColor else syncedInactiveColor,
                            maxLines = Int.MAX_VALUE,
                            outlineWidth = lineSyncedGradientBorderWidth,
                            textAlign = lineAlignment,
                            fillTextWidth = true
                        )
                    }
                }
            }
        }

        if (showBackgroundVocals && !line.backgroundContent.isNullOrBlank()) {
            val backgroundText = line.backgroundContent + " "
            val backgroundStyle = bracketTextStyle.copy(
                fontSize = 18.sp,
                lineHeight = 26.sp,
                fontWeight = FontWeight.Medium
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp)
                    .padding(top = 4.dp)
            ) {
                if (showBackgroundSweep) {
                    KaraokeSweepText(
                        text = backgroundText,
                        words = timedBackgroundWords,
                        wordOffset = 0,
                        positionState = currentPositionState,
                        style = backgroundStyle,
                        baseColor = contentColor.copy(alpha = 0.18f),
                        highlightBrush = karaokeHighlightBrush ?: SolidColor(litColor),
                        modifier = Modifier.fillMaxWidth(),
                        lineCompletionTimeMs = lineCompletionTimeMs,
                        maxLines = 2,
                        outlineWidthPx = if (lyricsBrush != null) gradientOutlineWidthPx else 0f
                    )
                } else {
                    androidx.compose.runtime.key(isActive, lyricsBrush != null) {
                        LyricsText(
                            text = backgroundText,
                            style = if (isKaraoke || !isActive) backgroundStyle.copy(brush = null) else backgroundStyle,
                            color = if (isActive) contentColor.copy(alpha = 0.24f * alpha)
                                else if (isKaraoke) dimColor else syncedInactiveColor,
                            modifier = Modifier.fillMaxWidth(),
                            maxLines = 2,
                            outlineWidth = lineSyncedGradientBorderWidth,
                            textAlign = lineAlignment,
                            fillTextWidth = true
                        )
                    }
                }
            }
        }
    }
}

// ════════════════════════════════════════════════════════════════════════════════
// ─ Interlude Item Composable
// ════════════════════════════════════════════════════════════════════════════════

@Composable
private fun InterludeItem(
    line: LyricLine,
    accentColor: Color,
    contentColor: Color
) {
    // A synced-lyrics gap is not a playback progress widget. Keep it static so
    // ordinary line-synchronized lyrics never show a fake loading animation.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 28.dp, end = 24.dp, top = 18.dp, bottom = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            painter = painterResource(id = R.drawable.ic_music_note),
            contentDescription = null,
            tint = accentColor.copy(alpha = 0.45f),
            modifier = Modifier.size(20.dp)
        )
        Text(
            text = line.content.ifBlank { "Instrumental" },
            color = contentColor.copy(alpha = 0.48f),
            style = DsmusicTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            maxLines = 2
        )
    }
}

// ════════════════════════════════════════════════════════════════════════════════
// ─ Error State Composable
// ════════════════════════════════════════════════════════════════════════════════

@Composable
internal fun LyricsErrorState(
    message: String,
    onRetry: () -> Unit
) {
    val isDark = DsmusicTheme.colorScheme.background.luminance() < 0.5f
    val textColor = if (isDark) {
        Color.White.copy(alpha = 0.85f)
    } else {
        Color(0xFF1C1B1F).copy(alpha = 0.85f)
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(18.dp),
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp)
    ) {
        Text(
            text = message,
            style = DsmusicTheme.typography.titleMedium,
            color = textColor,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
        Button(onClick = onRetry) {
            Text("Retry")
        }
    }
}

// ════════════════════════════════════════════════════════════════════════════════
// ─ Helper Functions
// ════════════════════════════════════════════════════════════════════════════════

/**
 * Interpolate between two colors smoothly
 * Used for Apple Music-style word highlighting
 */
private fun interpolateColor(
    startColor: Color,
    endColor: Color,
    progress: Float
): Color {
    val clampedProgress = progress.coerceIn(0f, 1f)

    return Color(
        red = startColor.red + (endColor.red - startColor.red) * clampedProgress,
        green = startColor.green + (endColor.green - startColor.green) * clampedProgress,
        blue = startColor.blue + (endColor.blue - startColor.blue) * clampedProgress,
        alpha = startColor.alpha + (endColor.alpha - startColor.alpha) * clampedProgress
    )
}

/**
 * Ordinary synced lyrics use the provider's line timestamps as the sole
 * highlight authority. The list position is never derived from playback time.
 */
internal fun binarySearchLineStartIndex(
    lineStartTimesMs: LongArray,
    currentPositionMs: Long
): Int {
    if (lineStartTimesMs.isEmpty() || currentPositionMs < lineStartTimesMs.first()) {
        return -1
    }

    var low = 0
    var high = lineStartTimesMs.lastIndex
    var activeIndex = -1
    while (low <= high) {
        val middle = (low + high) ushr 1
        if (currentPositionMs >= lineStartTimesMs[middle]) {
            activeIndex = middle
            low = middle + 1
        } else {
            high = middle - 1
        }
    }
    return activeIndex
}

/**
 * Cubic easing out curve for smooth animations
 */
private fun easeOutCubic(t: Float): Float {
    val clampedT = t.coerceIn(0f, 1f)
    val f = clampedT - 1f
    return f * f * f + 1f
}

/**
 * Centre a synced-lyrics display row. Initial placement and large seeks re-anchor
 * immediately; normal row transitions animate only the measured correction.
 */
@OptIn(ExperimentalFoundationApi::class)
private suspend fun scrollSyncedDisplayRowToCenter(
    listState: androidx.compose.foundation.lazy.LazyListState,
    index: Int,
    estimatedItemHalfHeightPx: Int,
    durationMs: Int,
    immediate: Boolean
) {
    if (index < 0) return

    snapshotFlow {
        listState.layoutInfo.viewportEndOffset - listState.layoutInfo.viewportStartOffset
    }.first { it > 0 }

    var layout = listState.layoutInfo
    var item = layout.visibleItemsInfo.firstOrNull { it.index == index }
    if (item == null) {
        val viewportCenter = (layout.viewportStartOffset + layout.viewportEndOffset) / 2f
        val initialOffset = -(viewportCenter - estimatedItemHalfHeightPx).roundToInt()
        listState.scrollToItem(index, scrollOffset = initialOffset)
        withFrameNanos { }
        layout = listState.layoutInfo
        item = layout.visibleItemsInfo.firstOrNull { it.index == index } ?: return
    }

    val viewportCenter = (layout.viewportStartOffset + layout.viewportEndOffset) / 2f
    val itemCenter = item.offset + item.size / 2f
    val correctionPx = itemCenter - viewportCenter
    if (kotlin.math.abs(correctionPx) > 1.5f) {
        if (immediate || durationMs <= 0) {
            listState.scrollBy(correctionPx)
        } else {
            listState.animateScrollBy(
                value = correctionPx,
                animationSpec = tween(
                    durationMillis = durationMs.coerceAtLeast(1),
                    easing = FastOutSlowInEasing
                )
            )
        }
    }
}
