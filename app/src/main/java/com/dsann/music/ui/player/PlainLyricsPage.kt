package com.dsann.music.ui.player

import androidx.compose.foundation.background
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import coil.compose.AsyncImage
import androidx.compose.ui.layout.ContentScale
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.dsann.music.data.lyrics.LyricLine
import com.dsann.music.data.lyrics.LineSyncedLyricTimeline
import com.dsann.music.data.lyrics.LyricsResult
import com.dsann.music.model.SongItem
import com.dsann.music.ui.theme.DsmusicTheme
import com.dsann.music.ui.theme.observeKey
import com.dsann.music.ui.theme.Icon
import com.dsann.music.ui.theme.GoogleSansFlexNonRounded
import com.dsann.music.ui.theme.LoadingIndicator
import com.dsann.music.ui.theme.NoInternetState
import com.dsann.music.ui.theme.rememberLyricsInternetAvailable
import com.dsann.music.ui.theme.Text
import com.dsann.music.ui.theme.TextButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * Flatten line-synced and word-synced lyric payloads into readable, untimed text.
 * Background-vocal lines are retained as their own lines; timestamps and word
 * timing metadata are intentionally omitted.
 */
internal fun convertSyncedLyricsToPlainText(lyrics: List<LyricLine>): String {
    val output = ArrayList<String>(lyrics.size * 2)
    lyrics.forEach { line ->
        val mainText = line.content.ifBlank {
            line.words.joinToString(separator = "") { word -> word.text }
        }.trim()
        val backgroundText = line.backgroundContent.orEmpty().ifBlank {
            line.backgroundWords.joinToString(separator = "") { word -> word.text }
        }.trim()

        if (mainText.isNotBlank()) output += mainText
        if (backgroundText.isNotBlank() && !backgroundText.equals(mainText, ignoreCase = false)) {
            output += backgroundText
        }
    }
    return output.joinToString(separator = "\n")
}


private data class PreparedSyncedPageLine(
    val entry: LineSyncedLyricTimeline.Entry,
    val mainWordSpans: List<KaraokeWordSpan>,
    val backgroundWordSpans: List<KaraokeWordSpan>,
    val scrollFirstWordStartMs: Long,
    val scrollFinalWordEndMs: Long?
)

private data class PreparedSyncedPageLyrics(
    val lines: List<PreparedSyncedPageLine>,
    val timeline: List<LineSyncedLyricTimeline.Entry>,
    val hasKaraoke: Boolean,
    val hasTimedWordSweep: Boolean,
    val activeSwitchTimes: LongArray,
    val karaokeScrollBoundaries: LongArray,
    val lineSyncedScrollBoundaries: LongArray
)

/**
 * Keep ordinary synced-line gradient highlights readable on both light and dark
 * player surfaces. Karaoke retains its separate word-sweep brush and timing.
 */


/**
 * Floating-window body that reuses the standalone lyrics page's exact synced/karaoke
 * renderer. The popup changes only the viewport; timing, word spans, line-follow,
 * typography and lyric colour logic remain owned by SyncedLyricsPageContent.
 */
@Composable
internal fun FloatingLyricsPopupContent(
    lyrics: List<LyricLine>,
    plainLyrics: String?,
    currentSong: SongItem?,
    currentPositionProvider: () -> Int,
    playbackSpeedProvider: () -> Float,
    isPlaying: Boolean,
    isLoading: Boolean,
    backgroundColor: Color,
    contentColor: Color,
    accentColor: Color,
    secondaryColor: Color,
    lyricsColorStyle: String,
    lyricsFontFamily: String,
    lyricsAlignment: String,
    sourceLabel: String,
    onSeekTo: (Int) -> Unit,
    lyricsErrorMessage: String? = null
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val preferences = remember(context) {
        context.applicationContext.getSharedPreferences(
            "AppSettings", android.content.Context.MODE_PRIVATE
        )
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(backgroundColor)
    ) {
        when {
            lyrics.isNotEmpty() -> SyncedLyricsPageContent(
                lyrics = lyrics,
                currentSong = currentSong,
                currentPositionProvider = currentPositionProvider,
                playbackSpeedProvider = playbackSpeedProvider,
                isPlaying = isPlaying,
                contentColor = contentColor,
                accentColor = accentColor,
                lyricsColorStyle = lyricsColorStyle,
                lyricsFontFamily = lyricsFontFamily,
                lyricsAlignment = lyricsAlignment,
                sourceLabel = sourceLabel,
                secondaryColor = secondaryColor,
                onSeekTo = onSeekTo,
                textSizeScaleOverride = 1f,
                surfaceColorOverride = DsmusicTheme.colorScheme.background
            )
            !plainLyrics.isNullOrBlank() -> {
                val fontFamily = when (lyricsFontFamily) {
                    "Serif" -> FontFamily.Serif
                    "Mono" -> FontFamily.Monospace
                    else -> GoogleSansFlexNonRounded
                }
                val textAlign = when (lyricsAlignment) {
                    "Left" -> TextAlign.Start
                    "Center" -> TextAlign.Center
                    else -> TextAlign.Start
                }
                val lines = remember(plainLyrics) { plainLyrics.lineSequence().toList() }
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 24.dp, end = 24.dp, top = 12.dp, bottom = 36.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    itemsIndexed(lines, key = { index, _ -> "floating-plain-$index" }) { _, line ->
                        Text(
                            text = line.ifEmpty { " " },
                            color = Color.Unspecified,
                            style = DsmusicTheme.typography.bodyLarge.copy(
                                fontSize = 44.sp,
                                lineHeight = 58.sp,
                                fontFamily = fontFamily,
                                fontWeight = FontWeight.ExtraBold,
                                textAlign = textAlign,
                                brush = dsmusicKaraokeHighlightBrush(DsmusicTheme.colorScheme.background)
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
            isLoading -> LoadingIndicator(
                modifier = Modifier.align(Alignment.Center).size(32.dp),
                color = accentColor
            )
            else -> Column(
                modifier = Modifier.align(Alignment.Center).padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = if (lyricsErrorMessage.isNullOrBlank()) {
                        "No lyrics available"
                    } else {
                        "Lyrics could not be loaded"
                    },
                    color = contentColor,
                    style = DsmusicTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                if (!lyricsErrorMessage.isNullOrBlank()) {
                    Text(
                        text = lyricsErrorMessage,
                        color = secondaryColor,
                        style = DsmusicTheme.typography.bodySmall,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }
}

/**
 * Lightweight playback-synced lyrics surface for the standalone page.
 *
 * Timeline construction happens off-main. Only the active karaoke line owns a
 * word-sweep renderer; the rest of the list remains ordinary Compose text. The
 * playback clock is shared with the player's vsync publisher and re-anchors to
 * Media3 after seeks, pauses, stalls and track changes.
 */
@Composable
internal fun SyncedLyricsPageContent(
    lyrics: List<LyricLine>,
    currentSong: SongItem?,
    currentPositionProvider: () -> Int,
    playbackSpeedProvider: () -> Float,
    isPlaying: Boolean,
    contentColor: Color,
    accentColor: Color,
    lyricsColorStyle: String,
    lyricsFontFamily: String,
    lyricsAlignment: String,
    sourceLabel: String,
    secondaryColor: Color,
    onSeekTo: (Int) -> Unit,
    textSizeScaleOverride: Float? = null,
    surfaceColorOverride: Color? = null
) {
    val lyricsContext = androidx.compose.ui.platform.LocalContext.current
    val lyricsPreferences = remember(lyricsContext) {
        lyricsContext.applicationContext.getSharedPreferences(
            "AppSettings", android.content.Context.MODE_PRIVATE
        )
    }
    val lyricsTextSize by lyricsPreferences.observeKey("lyrics_text_size", "Larger")
    val lyricsVisualStyle = "Minimal"
    var preparedPageLyrics by remember(lyrics) {
        mutableStateOf<PreparedSyncedPageLyrics?>(null)
    }
    LaunchedEffect(lyrics) {
        preparedPageLyrics = null
        val preparationContext = currentCoroutineContext()
        preparedPageLyrics = withContext(Dispatchers.Default) {
            val entries = LineSyncedLyricTimeline.build(lyrics)
            val preparedLines = ArrayList<PreparedSyncedPageLine>(entries.size)
            entries.forEach { entry ->
                preparationContext.ensureActive()
                val line = entry.line
                val mainSpans = if (line.isWordByWord && line.words.isNotEmpty()) {
                    buildKaraokeWordSpans(line.content, line.words, 0) {
                        preparationContext.ensureActive()
                    }
                } else {
                    emptyList()
                }
                val backgroundSpans = if (
                    !line.backgroundContent.isNullOrBlank() && line.backgroundWords.isNotEmpty()
                ) {
                    buildKaraokeWordSpans(line.backgroundContent, line.backgroundWords, 0) {
                        preparationContext.ensureActive()
                    }
                } else {
                    emptyList()
                }
                preparedLines += PreparedSyncedPageLine(
                    entry = entry,
                    mainWordSpans = mainSpans,
                    backgroundWordSpans = backgroundSpans,
                    scrollFirstWordStartMs = LineSyncedLyricTimeline.karaokeRowFirstWordStartMs(line),
                    scrollFinalWordEndMs = LineSyncedLyricTimeline.karaokeRowFinalWordEndMs(line)
                )
            }

            // Build every payload-sized lookup off the UI thread as well. Previously
            // only word spans were prepared here; the active-switch and auto-scroll
            // boundary arrays were then scanned on the main thread on first display.
            val timeline = entries
            val hasKaraoke = preparedLines.any {
                it.entry.line.isWordByWord && it.mainWordSpans.isNotEmpty()
            }
            val hasTimedWordSweep = preparedLines.any {
                it.mainWordSpans.isNotEmpty() || it.backgroundWordSpans.isNotEmpty()
            }
            val activeSwitchTimes = LineSyncedLyricTimeline.buildActiveSwitchTimes(timeline)

            val karaokeScrollBoundaries = LongArray(timeline.size).also { boundaries ->
                var greatest = Long.MIN_VALUE
                timeline.forEachIndexed { index, entry ->
                    preparationContext.ensureActive()
                    val boundary = if (hasKaraoke) {
                        LineSyncedLyricTimeline.karaokeScrollStartTimeMs(
                            entryStartTimeMs = entry.startTimeMs,
                            finalWordEndMs = preparedLines[index].scrollFinalWordEndMs
                                ?: entry.lastWordEndMs,
                            nextStartTimeMs = preparedLines.getOrNull(index + 1)?.scrollFirstWordStartMs
                        )
                    } else {
                        Long.MAX_VALUE
                    }
                    greatest = maxOf(greatest, boundary)
                    boundaries[index] = greatest
                }
            }
            val lineSyncedScrollBoundaries = LongArray(timeline.size).also { boundaries ->
                var greatest = Long.MIN_VALUE
                timeline.forEachIndexed { index, entry ->
                    preparationContext.ensureActive()
                    val boundary = if (!hasKaraoke) {
                        LineSyncedLyricTimeline.lineSyncedScrollStartTimeMs(
                            currentLineStartTimeMs = entry.startTimeMs,
                            nextLineStartTimeMs = timeline.getOrNull(index + 1)?.startTimeMs
                        )
                    } else {
                        Long.MAX_VALUE
                    }
                    greatest = maxOf(greatest, boundary)
                    boundaries[index] = greatest
                }
            }
            PreparedSyncedPageLyrics(
                lines = preparedLines,
                timeline = timeline,
                hasKaraoke = hasKaraoke,
                hasTimedWordSweep = hasTimedWordSweep,
                activeSwitchTimes = activeSwitchTimes,
                karaokeScrollBoundaries = karaokeScrollBoundaries,
                lineSyncedScrollBoundaries = lineSyncedScrollBoundaries
            )
        }
    }

    val preparedLines = preparedPageLyrics?.lines.orEmpty()
    val timeline = preparedPageLyrics?.timeline.orEmpty()
    val hasKaraoke = preparedPageLyrics?.hasKaraoke ?: false
    val hasTimedWordSweep = preparedPageLyrics?.hasTimedWordSweep ?: false
    val trackKey = currentSong?.videoId?.takeIf { it.isNotBlank() }
        ?: currentSong?.path?.takeIf { it.isNotBlank() }
        ?: currentSong?.id?.toString()
    val positionState = remember(trackKey) {
        mutableIntStateOf(currentPositionProvider().coerceAtLeast(0))
    }
    val playbackClock = remember(trackKey) { KaraokePlaybackClock() }
    // A tapped karaoke row becomes the visual active row immediately. Keep this
    // override until playback enters that row and reaches its completion boundary;
    // otherwise the normal midpoint handoff can briefly keep the previous row active.
    var manuallySelectedKaraokeLine by remember(trackKey) { mutableStateOf<Int?>(null) }
    var manualSelectionReachedStart by remember(trackKey) { mutableStateOf(false) }
    // Word timing is part of playback presentation, not a decorative animation.
    // Do not inherit the global 20/30 FPS cap: fast syllables need display-vsync updates.
    val frameTimeNanos = rememberAppAnimationFrameTimeNanos(
        // Ordinary synced lyrics also need display-frame position updates so the
        // two-thirds-triggered scroll begins and finishes on the intended timestamps.
        active = isPlaying && (hasTimedWordSweep || timeline.isNotEmpty()),
        forceDisplayRefresh = false
    )

    LaunchedEffect(
        trackKey,
        timeline,
        isPlaying,
        hasTimedWordSweep,
        currentPositionProvider,
        playbackSpeedProvider
    ) {
        if (preparedPageLyrics == null) return@LaunchedEffect
        val initialPosition = currentPositionProvider().coerceAtLeast(0)
        playbackClock.reset(initialPosition)
        positionState.intValue = initialPosition

        if (isPlaying && (hasTimedWordSweep || timeline.isNotEmpty())) {
            snapshotFlow { frameTimeNanos.value }
                .filter { it > 0L }
                .collect { frameNanos ->
                    val actualPosition = currentPositionProvider().coerceAtLeast(0)
                    val displayPosition = if (hasTimedWordSweep) {
                        playbackClock.update(
                            frameTimeNanos = frameNanos,
                            actualPositionMs = actualPosition,
                            playbackSpeed = playbackSpeedProvider(),
                            isPlaying = true
                        )
                    } else {
                        // Preserve the authoritative provider clock for ordinary LRC;
                        // do not apply karaoke phase smoothing to line timestamps.
                        actualPosition
                    }
                    if (positionState.intValue != displayPosition) {
                        positionState.intValue = displayPosition
                    }
                }
        } else if (!isPlaying && timeline.isNotEmpty()) {
            // Paused seeks still update the selected lyric line, but they do not need
            // a high-frequency playback clock. Timed lyrics refresh at 5 Hz while paused.
            while (true) {
                val actualPosition = currentPositionProvider().coerceAtLeast(0)
                playbackClock.reset(actualPosition)
                if (positionState.intValue != actualPosition) {
                    positionState.intValue = actualPosition
                }
                delay(200L)
            }
        }
    }

    val songDurationMs = currentSong?.duration?.takeIf { it > 0L }
    val finalWordEndMs = preparedLines.lastOrNull()?.scrollFinalWordEndMs
        ?: timeline.lastOrNull()?.lastWordEndMs
    // The visual active-line handoff uses the timeline's midpoint completion
    // boundary. Prefix maxima preserve sequential progression when provider timings
    // overlap, while keeping this frame-driven lookup logarithmic.
    val activeSwitchTimes = preparedPageLyrics?.activeSwitchTimes ?: LongArray(0)
    LaunchedEffect(manuallySelectedKaraokeLine, positionState.intValue, timeline) {
        val selectedIndex = manuallySelectedKaraokeLine ?: return@LaunchedEffect
        val selectedEntry = timeline.getOrNull(selectedIndex) ?: run {
            manuallySelectedKaraokeLine = null
            manualSelectionReachedStart = false
            return@LaunchedEffect
        }
        val position = positionState.intValue.toLong()
        if (position >= selectedEntry.startTimeMs && position <= selectedEntry.completionTimeMs) {
            manualSelectionReachedStart = true
        } else if (manualSelectionReachedStart && position > selectedEntry.completionTimeMs) {
            manuallySelectedKaraokeLine = null
            manualSelectionReachedStart = false
        }
    }

    val activeIndex by remember(
        timeline, activeSwitchTimes, positionState, songDurationMs, finalWordEndMs,
        manuallySelectedKaraokeLine
    ) {
        derivedStateOf {
            manuallySelectedKaraokeLine?.takeIf { hasKaraoke } ?: run {
                val positionMs = positionState.intValue.toLong()
                if (hasKaraoke) {
                    LineSyncedLyricTimeline.activeIndexAtSwitchTimes(
                        timeline = timeline,
                        activeSwitchTimes = activeSwitchTimes,
                        positionMs = positionMs,
                        durationMs = songDurationMs ?: 0L
                    )
                } else {
                    LineSyncedLyricTimeline.activeLineIndexAtStart(
                        timeline = timeline,
                        positionMs = positionMs,
                        durationMs = songDurationMs ?: 0L
                    )
                }
            }
        }
    }

    // Karaoke follows the outgoing row's final word. Ordinary LRC follows a
    // separate two-thirds-gap boundary between consecutive line-start timestamps.
    val karaokeScrollBoundaries = preparedPageLyrics?.karaokeScrollBoundaries ?: LongArray(0)
    val karaokeScrollTargetIndex by remember(
        timeline, karaokeScrollBoundaries, positionState,
        songDurationMs, finalWordEndMs, hasKaraoke
    ) {
        derivedStateOf {
            val position = positionState.intValue.toLong()
            if (
                !hasKaraoke ||
                timeline.isEmpty() ||
                position < timeline.first().startTimeMs ||
                (songDurationMs != null && position >= songDurationMs) ||
                (finalWordEndMs != null && position > finalWordEndMs + 1_000L)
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
                (lastCompleted + 1).coerceIn(0, timeline.lastIndex)
            }
        }
    }

    val lineSyncedScrollBoundaries = preparedPageLyrics?.lineSyncedScrollBoundaries ?: LongArray(0)
    val lineSyncedScrollTargetIndex by remember(
        timeline, lineSyncedScrollBoundaries, positionState, songDurationMs, hasKaraoke
    ) {
        derivedStateOf {
            val position = positionState.intValue.toLong()
            if (
                hasKaraoke ||
                timeline.isEmpty() ||
                position < timeline.first().startTimeMs ||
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
                (lastCompleted + 1).coerceIn(0, timeline.lastIndex)
            }
        }
    }

    val listState = rememberLazyListState()
    val density = LocalDensity.current
    val lastCenteredIndex = remember(trackKey) { mutableIntStateOf(-1) }
    val lastLineSyncedCenteredIndex = remember(trackKey) { mutableIntStateOf(-1) }

    // Reset the list on a new track/payload. Each timing mode then owns its own
    // playback-driven row-follow state without changing the other mode's logic.
    LaunchedEffect(trackKey, timeline) {
        if (timeline.isNotEmpty()) {
            listState.scrollToItem(0)
            lastCenteredIndex.intValue = -1
            lastLineSyncedCenteredIndex.intValue = -1
        }
    }

    LaunchedEffect(karaokeScrollTargetIndex, timeline, density, hasKaraoke) {
        if (!hasKaraoke || karaokeScrollTargetIndex !in timeline.indices) {
            return@LaunchedEffect
        }
        val previousIndex = lastCenteredIndex.intValue
        val isInitialOrSeek = previousIndex < 0 ||
            kotlin.math.abs(karaokeScrollTargetIndex - previousIndex) > 1
        val incomingEntry = timeline.getOrNull(karaokeScrollTargetIndex)
        val outgoingEntry = timeline.getOrNull(karaokeScrollTargetIndex - 1)
        val scrollFinishTimeMs = if (outgoingEntry != null && incomingEntry != null) {
            LineSyncedLyricTimeline.karaokeScrollFinishTimeMs(
                finalWordEndMs = preparedLines.getOrNull(karaokeScrollTargetIndex - 1)
                    ?.scrollFinalWordEndMs ?: outgoingEntry.lastWordEndMs,
                nextStartTimeMs = preparedLines.getOrNull(karaokeScrollTargetIndex)
                    ?.scrollFirstWordStartMs ?: incomingEntry.startTimeMs
            )
        } else {
            incomingEntry?.startTimeMs ?: Long.MAX_VALUE
        }
        val remainingPlaybackMs =
            (scrollFinishTimeMs - positionState.intValue.toLong()).coerceAtLeast(0L)
        val speed = playbackSpeedProvider().takeIf { it.isFinite() && it > 0f } ?: 1f
        val scrollDurationMs = if (isInitialOrSeek || scrollFinishTimeMs == Long.MAX_VALUE) {
            0
        } else {
            (remainingPlaybackMs.coerceAtLeast(16L) / speed)
                .roundToInt()
                .coerceAtLeast(16)
        }
        scrollLyricLineToCenter(
            listState = listState,
            index = karaokeScrollTargetIndex,
            estimatedItemHalfHeightPx = with(density) { 36.dp.roundToPx() },
            durationMs = scrollDurationMs,
            immediate = isInitialOrSeek
        )
        lastCenteredIndex.intValue = karaokeScrollTargetIndex
    }

    LaunchedEffect(
        lineSyncedScrollTargetIndex, activeIndex, timeline, density, hasKaraoke, isPlaying
    ) {
        // On a paused open, use the active LRC line at the frozen playback position.
        // The two-thirds scroll trigger may not have fired yet, so its target can be
        // behind the actual playing line.
        val targetIndex = if (!isPlaying && lastLineSyncedCenteredIndex.intValue < 0) {
            activeIndex
        } else {
            lineSyncedScrollTargetIndex
        }
        if (
            hasKaraoke ||
            targetIndex !in timeline.indices ||
            (!isPlaying && lastLineSyncedCenteredIndex.intValue >= 0)
        ) {
            return@LaunchedEffect
        }
        val previousIndex = lastLineSyncedCenteredIndex.intValue
        val isInitialOrSeek = previousIndex < 0 ||
            kotlin.math.abs(targetIndex - previousIndex) > 1
        val incomingLineStartMs = timeline[targetIndex].startTimeMs
        val remainingPlaybackMs =
            (incomingLineStartMs - positionState.intValue.toLong()).coerceAtLeast(0L)
        val speed = playbackSpeedProvider().takeIf { it.isFinite() && it > 0f } ?: 1f
        val scrollDurationMs = if (isInitialOrSeek || !isPlaying) {
            0
        } else {
            (remainingPlaybackMs.coerceAtLeast(16L) / speed)
                .roundToInt()
                .coerceAtLeast(16)
        }
        scrollLyricLineToCenter(
            listState = listState,
            index = targetIndex,
            estimatedItemHalfHeightPx = with(density) { 36.dp.roundToPx() },
            durationMs = scrollDurationMs,
            immediate = isInitialOrSeek
        )
        lastLineSyncedCenteredIndex.intValue = targetIndex
    }

    val gradientEnabled = lyricsColorStyle == "Home Studio Gradient"
    // Resolve the surface once so UI-Matching lyrics use the same darker,
    // contrast-checked accent in the full page and floating minimizer.
    val lyricsSurfaceColor = surfaceColorOverride ?: DsmusicTheme.colorScheme.background
    // A gradient is reserved for the highlighted line/word sweep. Inactive lines
    // use a neutral, low-opacity white just like the White colour mode.
    val lyricBaseColor = when (lyricsColorStyle) {
        "UI Matching" -> uiMatchingLyricsColor(accentColor, lyricsSurfaceColor)
        "White", "Home Studio Gradient" -> Color.White
        else -> contentColor
    }
    val isLightLyricsSurface = DsmusicTheme.colorScheme.background.luminance() >= 0.5f
    val inactiveLyricColor = if (lyricsColorStyle == "UI Matching") {
        Color.White
    } else if (isLightLyricsSurface) {
        DsmusicTheme.colorScheme.onSurface
    } else {
        lyricBaseColor
    }
    val karaokeBaseColor = inactiveLyricColor.copy(
        alpha = if (isLightLyricsSurface) 0.504f else 0.168f
    )
    val highlightBrush = if (gradientEnabled) {
        // Use the exact same contrast-adjusted palette as the fullscreen karaoke sweep.
        dsmusicKaraokeHighlightBrush(DsmusicTheme.colorScheme.background)
    } else {
        SolidColor(lyricBaseColor)
    }
    // Each active row creates its own gradient shader; sharing one Brush instance
    // between LazyColumn rows can leave recycled text nodes with stale shader bounds.

    Box(modifier = Modifier.fillMaxSize()) {
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 24.dp,
            end = 24.dp,
            top = 12.dp,
            bottom = 36.dp
        ),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        itemsIndexed(
            items = preparedLines,
            key = { index, prepared -> "synced-page-${prepared.entry.line.startTimeMs}-$index" }
        ) { index, prepared ->
            val entry = prepared.entry
            val line = entry.line
            val active = index == activeIndex
            val linePositionMs = positionState.intValue.toLong()
            // Keep the outgoing row's final completed sweep alive briefly after a
            // rapid handoff. A playback sample can jump over the pre-handoff frame;
            // retaining this row ensures the last glyph is still visibly completed.
            val karaokeSweepVisible = active || (
                manuallySelectedKaraokeLine == null &&
                    index < activeIndex &&
                    linePositionMs >= entry.startTimeMs &&
                    linePositionMs <= entry.completionTimeMs + 120L
                )
            val activeLineGradientBrush = remember(active, gradientEnabled, lyricsSurfaceColor) {
                if (active && gradientEnabled) {
                    dsmusicKaraokeHighlightBrush(lyricsSurfaceColor)
                } else {
                    null
                }
            }
            val lineAlignment = when (lyricsAlignment) {
                "Left" -> TextAlign.Start
                "Center" -> TextAlign.Center
                else -> if (line.isRightAligned) TextAlign.End else TextAlign.Start
            }
            val lyricsSizeScale = textSizeScaleOverride ?: when (lyricsTextSize) {
                "Smaller" -> 0.40f
                "Small" -> 0.55f
                "Medium" -> 0.70f
                "Large" -> 0.85f
                else -> 1f
            }
            val visualScale = when (lyricsVisualStyle) {
                "__removed__" -> 1.045f
                "__removed__" -> 1.015f
                else -> 1f
            }
            val lineTextStyle = DsmusicTheme.typography.bodyLarge.copy(
                fontSize = 44.sp * lyricsSizeScale * visualScale,
                lineHeight = 58.sp * lyricsSizeScale * visualScale,
                textAlign = lineAlignment,
                fontFamily = when (lyricsFontFamily) {
                    "Serif" -> FontFamily.Serif
                    "Mono" -> FontFamily.Monospace
                    else -> GoogleSansFlexNonRounded
                },
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = if (lyricsVisualStyle == "__removed__") 0.25.sp else 0.sp,
                shadow = if (lyricsVisualStyle == "__removed__") {
                    androidx.compose.ui.graphics.Shadow(
                        color = accentColor.copy(alpha = 0.22f),
                        offset = androidx.compose.ui.geometry.Offset.Zero,
                        blurRadius = 12f
                    )
                } else null
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (active) {
                            Modifier
                                .then(
                                    if (hasKaraoke) {
                                        Modifier.background(
                                            contentColor.copy(alpha = 0.025f),
                                            RoundedCornerShape(16.dp)
                                        )
                                    } else {
                                        Modifier
                                    }
                                )
                        } else {
                            Modifier
                        }
                    )
                    .clickable {
                        if (hasKaraoke) {
                            manuallySelectedKaraokeLine = index
                            manualSelectionReachedStart = positionState.intValue.toLong() in
                                entry.startTimeMs..entry.completionTimeMs
                        }
                        onSeekTo(
                            entry.startTimeMs.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
                        )
                    },
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // Use the karaoke renderer only when provider word ranges actually
                // resolve to visible text. A provider can mark a line word-timed while
                // supplying unusable ranges; drawing that line with the dim karaoke base
                // would make an otherwise active synced line appear permanently faint.
                if (karaokeSweepVisible && prepared.mainWordSpans.isNotEmpty()) {
                    KaraokeSweepText(
                        text = line.content,
                        words = line.words,
                        wordOffset = 0,
                        positionState = positionState,
                        preparedSpans = prepared.mainWordSpans,
                        style = lineTextStyle,
                        baseColor = karaokeBaseColor,
                        highlightBrush = highlightBrush,
                        modifier = Modifier.fillMaxWidth(),
                        lineCompletionTimeMs = prepared.entry.completionTimeMs
                    )
                } else {
                    androidx.compose.runtime.key(active, gradientEnabled) {
                        Text(
                            text = line.content,
                            color = when {
                                active && activeLineGradientBrush != null -> Color.Unspecified
                                active -> lyricBaseColor
                                else -> inactiveLyricColor.copy(alpha = if (isLightLyricsSurface) 0.192f else 0.144f)
                            },
                            style = if (activeLineGradientBrush != null) {
                                lineTextStyle.copy(brush = activeLineGradientBrush)
                            } else {
                                lineTextStyle.copy(brush = null)
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                if (!line.backgroundContent.isNullOrBlank()) {
                    val backgroundStyle = lineTextStyle.copy(
                        fontSize = 32.sp * lyricsSizeScale,
                        lineHeight = 42.sp * lyricsSizeScale,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (karaokeSweepVisible && prepared.backgroundWordSpans.isNotEmpty()) {
                        KaraokeSweepText(
                            text = line.backgroundContent,
                            words = line.backgroundWords,
                            wordOffset = 0,
                            positionState = positionState,
                            preparedSpans = prepared.backgroundWordSpans,
                            style = backgroundStyle,
                            baseColor = inactiveLyricColor.copy(alpha = if (isLightLyricsSurface) 0.288f else 0.144f),
                            highlightBrush = highlightBrush,
                            modifier = Modifier.fillMaxWidth().then(
                                if (lyricsVisualStyle == "__removed__") {
                                    Modifier
                                        .background(
                                            contentColor.copy(alpha = 0.045f),
                                            RoundedCornerShape(14.dp)
                                        )
                                        .padding(horizontal = 10.dp, vertical = 4.dp)
                                } else Modifier
                            ),
                            lineCompletionTimeMs = prepared.entry.completionTimeMs
                        )
                    } else {
                        androidx.compose.runtime.key(active, gradientEnabled) {
                            Text(
                                text = line.backgroundContent,
                                color = if (active && activeLineGradientBrush != null) {
                                    Color.Unspecified
                                } else if (active) {
                                    lyricBaseColor.copy(alpha = 0.24f)
                                } else {
                                    inactiveLyricColor.copy(alpha = if (isLightLyricsSurface) 0.168f else 0.12f)
                                },
                                style = if (activeLineGradientBrush != null) {
                                    backgroundStyle.copy(brush = activeLineGradientBrush)
                                } else {
                                    backgroundStyle.copy(brush = null)
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }
        }
        item(key = "synced-page-source-footer") {
            Text(
                text = "Source: $sourceLabel",
                color = secondaryColor,
                style = DsmusicTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 8.dp)
            )
        }
    }
    if (preparedPageLyrics == null) {
        LoadingIndicator(
            modifier = Modifier.align(Alignment.Center).size(32.dp),
            color = accentColor
        )
    }
    }
}

/**
 * Small icon-only entry point for the resizable floating lyrics/player overlay.
 * The system permission screen is shown only when the user has not granted overlay access.
 */
@Composable
private fun FloatingLyricsOverlayLauncher(
    accentColor: Color,
    contentColor: Color,
    backgroundColor: Color
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(RoundedCornerShape(11.dp))
            .background(contentColor.copy(alpha = 0.055f))
            .clickable {
                if (
                    android.os.Build.VERSION.SDK_INT >= 23 &&
                    !android.provider.Settings.canDrawOverlays(context)
                ) {
                    runCatching {
                        context.startActivity(
                            android.content.Intent(
                                android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                android.net.Uri.parse("package:${context.packageName}")
                            ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                } else {
                    val overlayIntent = android.content.Intent(
                        context,
                        com.dsann.music.service.FloatingLyricsOverlayService::class.java
                    ).setAction(
                        com.dsann.music.service.FloatingLyricsOverlayService.ACTION_SHOW
                    ).putExtra(
                        com.dsann.music.service.FloatingLyricsOverlayService.EXTRA_ACCENT_COLOR,
                        accentColor.toArgb()
                    ).putExtra(
                        com.dsann.music.service.FloatingLyricsOverlayService.EXTRA_CONTENT_COLOR,
                        contentColor.toArgb()
                    ).putExtra(
                        com.dsann.music.service.FloatingLyricsOverlayService.EXTRA_BACKGROUND_COLOR,
                        backgroundColor.toArgb()
                    )
                    runCatching {
                        androidx.core.content.ContextCompat.startForegroundService(
                            context, overlayIntent
                        )
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Rounded.PictureInPictureAlt,
            contentDescription = "Open floating lyrics player",
            tint = accentColor,
            modifier = Modifier.size(19.dp)
        )
    }
}

/**
 * A separate lyrics surface. Unsynced text remains static; timed sources use a
 * lightweight active-line and active-word renderer scoped to the visible page.
 */
@Composable
internal fun PlainLyricsPage(
    currentSong: SongItem?,
    syncedLyrics: List<LyricLine>?,
    currentPositionProvider: () -> Int,
    playbackSpeedProvider: () -> Float,
    isPlaying: Boolean,
    onSeekTo: (Int) -> Unit,
    onPlayPauseClick: () -> Unit,
    onPreviousClick: () -> Unit,
    onNextClick: () -> Unit,
    canSkipPrevious: Boolean = true,
    canSkipNext: Boolean = true,
    plainLyrics: String?,
    isLoading: Boolean,
    lyricsError: Throwable?,
    backgroundBrush: Brush,
    backgroundColor: Color,
    contentColor: Color,
    secondaryColor: Color,
    accentColor: Color,
    lyricsColorStyle: String,
    lyricsFontFamily: String = "Sans",
    lyricsAlignment: String = "Original",
    showTranslatedLyrics: Boolean,
    isTranslating: Boolean,
    translationMessage: String,
    onTranslateLyrics: () -> Unit,
    syncOffsetMs: Int,
    onSyncOffsetStep: (Int) -> Unit,
    onResetSyncOffset: () -> Unit,
    providerResults: Map<String, LyricsResult>,
    selectedProvider: String?,
    onProviderSelected: (String) -> Unit,
    onRetryLyrics: () -> Unit,
    onFetchLyrics: () -> Unit,
    onDismiss: () -> Unit
) {
    var showProviderPicker by remember(currentSong?.id) { mutableStateOf(false) }
    // Reveal the lyrics-page cover as the shared player artwork arrives in the lyrics header.
    var lyricsArtworkVisible by remember(currentSong?.id) { mutableStateOf(false) }
    val lyricsArtworkReveal by animateFloatAsState(
        targetValue = if (lyricsArtworkVisible) 1f else 0f,
        animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
        label = "LyricsPageArtworkReveal"
    )
    LaunchedEffect(currentSong?.id) {
        lyricsArtworkVisible = false
        lyricsArtworkVisible = true
    }
    var showSyncControls by remember(currentSong?.id) { mutableStateOf(false) }
    val hasValidatedInternet = rememberLyricsInternetAvailable()
    val pageContext = androidx.compose.ui.platform.LocalContext.current
    val pagePreferences = remember(pageContext) {
        pageContext.applicationContext.getSharedPreferences(
            "AppSettings", android.content.Context.MODE_PRIVATE
        )
    }
    val lyricsTextSize by pagePreferences.observeKey("lyrics_text_size", "Larger")
    val artworkShapeName by pagePreferences.observeKey("player_artwork_shape", "Rounded")
    val playerLayout by pagePreferences.observeKey("player_layout", "Standard")
    val artworkShape = remember(artworkShapeName, playerLayout) {
        DsmCoverShapes.forPlayerLayout(playerLayout, artworkShapeName)
    }
    val artworkModel = remember(currentSong) {
        currentSong?.thumbnailUrl?.takeIf { it.isNotBlank() }
            ?.let { SongItem.enhanceThumbnailUrl(it) }
            ?: currentSong?.videoId?.takeIf { it.isNotBlank() }
                ?.let { "https://img.youtube.com/vi/$it/hqdefault.jpg" }
            ?: currentSong?.getAlbumArtUri()
    }
    val lyricsSizeScale = when (lyricsTextSize) {
        "Smaller" -> 0.40f
        "Small" -> 0.55f
        "Medium" -> 0.70f
        "Large" -> 0.85f
        else -> 1f
    }
    val lyricsVisualStyle = "Minimal"
    val plainStyleScale = when (lyricsVisualStyle) {
        "__removed__" -> 1.045f
        "__removed__" -> 1.015f
        else -> 1f
    }
    // Keep the current track's text mounted while same-track provider updates arrive.
    // The first frame still shows a loader, but subsequent payload changes do not
    // tear down the visible list or flash the loading state again.
    var displayLines by remember(currentSong?.id) { mutableStateOf<List<String>>(emptyList()) }
    var hasPreparedContent by remember(currentSong?.id) { mutableStateOf(false) }
    var linesLocked by remember(currentSong?.id) { mutableStateOf(false) }
    var lastTranslationMode by remember(currentSong?.id) { mutableStateOf(showTranslatedLyrics) }

    // A retry/refind clears the controller payload before new provider callbacks arrive.
    // Release the first-result lock and discard the old prepared snapshot at that point,
    // otherwise the page can keep showing stale/empty lines while the provider has new data.
    val retryAndRefreshLyrics = {
        linesLocked = false
        displayLines = emptyList()
        hasPreparedContent = false
        onRetryLyrics()
    }
    val fetchAndRefreshLyrics = {
        linesLocked = false
        displayLines = emptyList()
        hasPreparedContent = false
        onFetchLyrics()
    }

    LaunchedEffect(plainLyrics, syncedLyrics, showTranslatedLyrics) {
        if (lastTranslationMode != showTranslatedLyrics) {
            lastTranslationMode = showTranslatedLyrics
            linesLocked = false
        }
        // Provider searches can return several results for the same song. Keep the first
        // usable payload mounted; a manual provider selection explicitly unlocks it.
        if (linesLocked) return@LaunchedEffect

        val preparedLines = withContext(Dispatchers.Default) {
            val source = plainLyrics?.takeIf { it.isNotBlank() }
                ?: convertSyncedLyricsToPlainText(syncedLyrics.orEmpty())
            if (source.isBlank()) {
                emptyList()
            } else {
                source.replace("\r\n", "\n")
                    .replace('\r', '\n')
                    .split('\n')
                    .map { it.trimEnd() }
            }
        }
        if (preparedLines != displayLines) displayLines = preparedLines
        if (preparedLines.isNotEmpty()) linesLocked = true
        hasPreparedContent = true
    }

    val activeResult = selectedProvider?.let { providerResults[it] }
        ?: providerResults.values.firstOrNull { it.hasLyrics() }
    val sourceLabel = activeResult?.providerName
        ?.takeIf { it.isNotBlank() }
        ?: selectedProvider?.takeIf { it.isNotBlank() }
        ?: "Choose lyrics source"

    // Plain lyrics use the same full karaoke gradient brush in every page layout.
    val plainLyricsPageBrush = dsmusicKaraokeHighlightBrush(DsmusicTheme.colorScheme.background)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        val dialogWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
        DisposableEffect(dialogWindow) {
            dialogWindow?.setLayout(
                android.view.WindowManager.LayoutParams.MATCH_PARENT,
                android.view.WindowManager.LayoutParams.MATCH_PARENT
            )
            onDispose { }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(backgroundBrush)
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(58.dp)
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(13.dp))
                            .background(contentColor.copy(alpha = 0.06f))
                            .clickable(onClick = onDismiss),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ArrowBack,
                            contentDescription = "Close lyrics",
                            tint = accentColor,
                            modifier = Modifier.size(21.dp)
                        )
                    }
                    Column(
                        modifier = Modifier.weight(1f).padding(start = 11.dp),
                        verticalArrangement = Arrangement.Center
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .background(
                                        lyricsHomeStudioGradientBrush(),
                                        RoundedCornerShape(3.dp)
                                    )
                            )
                            Spacer(Modifier.size(6.dp))
                            Text(
                                text = "LYRICS",
                                color = contentColor,
                                fontWeight = FontWeight.ExtraBold,
                                letterSpacing = 1.5.sp,
                                style = DsmusicTheme.typography.titleMedium.copy(fontSize = 10.sp)
                            )
                        }
                        Text(
                            text = when {
                                !syncedLyrics.isNullOrEmpty() && syncedLyrics.any { line ->
                                    line.isWordByWord && (line.words.isNotEmpty() || line.backgroundWords.isNotEmpty())
                                } -> "KARAOKE"
                                !syncedLyrics.isNullOrEmpty() -> "SYNCED LYRICS"
                                else -> "PLAIN TEXT"
                            },
                            color = secondaryColor,
                            style = DsmusicTheme.typography.labelSmall.copy(fontSize = 9.sp),
                            letterSpacing = 1.15.sp
                        )
                    }
                    FloatingLyricsOverlayLauncher(
                        accentColor = accentColor,
                        contentColor = contentColor,
                        backgroundColor = backgroundColor
                    )
                    Spacer(Modifier.size(6.dp))
                    Box(
                        modifier = Modifier
                            .height(34.dp)
                            .clip(CircleShape)
                            .background(
                                if (showSyncControls) accentColor.copy(alpha = 0.16f)
                                else contentColor.copy(alpha = 0.055f)
                            )
                            .border(
                                1.dp,
                                accentColor.copy(alpha = if (showSyncControls) 0.72f else 0.28f),
                                CircleShape
                            )
                            .clickable { showSyncControls = !showSyncControls }
                            .padding(horizontal = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Sync",
                            color = if (showSyncControls) accentColor else contentColor,
                            style = DsmusicTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Spacer(Modifier.size(7.dp))
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                if (showTranslatedLyrics) accentColor.copy(alpha = 0.15f)
                                else contentColor.copy(alpha = 0.055f)
                            )
                            .clickable(
                                enabled = !isTranslating,
                                onClick = onTranslateLyrics
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Translate,
                            contentDescription = if (showTranslatedLyrics) "Show original lyrics" else "Translate lyrics",
                            tint = if (showTranslatedLyrics) accentColor else contentColor,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(Modifier.size(7.dp))
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(contentColor.copy(alpha = 0.055f))
                            .clickable(onClick = { showProviderPicker = true }),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MoreVert,
                            contentDescription = "Choose lyrics provider",
                            tint = contentColor,
                            modifier = Modifier.size(21.dp)
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 8.dp)
                        .clip(RoundedCornerShape(17.dp))
                        .background(contentColor.copy(alpha = 0.05f))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    AsyncImage(
                        model = artworkModel,
                        contentDescription = "Album cover",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(46.dp)
                            .graphicsLayer {
                                alpha = lyricsArtworkReveal
                                scaleX = 0.82f + 0.18f * lyricsArtworkReveal
                                scaleY = 0.82f + 0.18f * lyricsArtworkReveal
                            }
                            .clip(artworkShape)
                            .background(contentColor.copy(alpha = 0.08f))
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = currentSong?.title?.takeIf { it.isNotBlank() } ?: "Unknown track",
                            color = contentColor,
                            style = DsmusicTheme.typography.titleSmall.copy(
                                fontSize = 12.sp,
                                lineHeight = 14.sp
                            ),
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = currentSong?.artist?.takeIf { it.isNotBlank() } ?: "Unknown artist",
                            color = secondaryColor,
                            style = DsmusicTheme.typography.bodySmall.copy(
                                fontSize = 10.sp,
                                lineHeight = 12.sp
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (translationMessage.isNotBlank()) {
                            Text(
                                text = translationMessage,
                                color = secondaryColor,
                                style = DsmusicTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    LyricsPlaybackButton(
                        icon = Icons.Rounded.SkipPrevious,
                        description = "Previous song",
                        enabled = canSkipPrevious,
                        accentColor = accentColor,
                        contentColor = contentColor,
                        onClick = onPreviousClick
                    )
                    LyricsPlaybackButton(
                        icon = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        description = if (isPlaying) "Pause" else "Play",
                        enabled = true,
                        accentColor = accentColor,
                        contentColor = contentColor,
                        emphasized = true,
                        onClick = onPlayPauseClick
                    )
                    LyricsPlaybackButton(
                        icon = Icons.Rounded.SkipNext,
                        description = "Next song",
                        enabled = canSkipNext,
                        accentColor = accentColor,
                        contentColor = contentColor,
                        onClick = onNextClick
                    )
                }

                if (showSyncControls) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        LyricsSyncAdjustmentControl(
                            offsetMs = syncOffsetMs,
                            accentColor = accentColor,
                            contentColor = contentColor,
                            onAdjust = onSyncOffsetStep,
                            onReset = onResetSyncOffset
                        )
                    }
                }

                if (!syncedLyrics.isNullOrEmpty()) {
                    SyncedLyricsPageContent(
                        lyrics = syncedLyrics,
                        currentSong = currentSong,
                        currentPositionProvider = currentPositionProvider,
                        playbackSpeedProvider = playbackSpeedProvider,
                        isPlaying = isPlaying,
                        contentColor = contentColor,
                        accentColor = accentColor,
                        lyricsColorStyle = lyricsColorStyle,
                        lyricsFontFamily = lyricsFontFamily,
                        lyricsAlignment = lyricsAlignment,
                        sourceLabel = sourceLabel,
                        secondaryColor = secondaryColor,
                        onSeekTo = onSeekTo
                    )
                } else if (displayLines.isNotEmpty()) {
                    Text(
                        text = "${displayLines.size} lines",
                        color = secondaryColor.copy(alpha = 0.8f),
                        style = DsmusicTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 22.dp, vertical = 4.dp)
                    )
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentPadding = PaddingValues(
                            start = 24.dp,
                            end = 24.dp,
                            top = 12.dp,
                            bottom = 36.dp
                        ),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        itemsIndexed(
                            items = displayLines,
                            key = { index, _ -> "plain-lyrics-line-$index" }
                        ) { _, line ->
                            if (line.isBlank()) {
                                Spacer(modifier = Modifier.height(8.dp))
                            } else {
                                Text(
                                    text = line,
                                    color = Color.Unspecified,
                                    style = DsmusicTheme.typography.bodyLarge.copy(
                                        fontSize = 44.sp * lyricsSizeScale * plainStyleScale,
                                        lineHeight = 58.sp * lyricsSizeScale * plainStyleScale,
                                        textAlign = when (lyricsAlignment) {
                                            "Left" -> TextAlign.Start
                                            "Center" -> TextAlign.Center
                                            else -> TextAlign.Start
                                        },
                                        fontFamily = when (lyricsFontFamily) {
                                            "Serif" -> FontFamily.Serif
                                            "Mono" -> FontFamily.Monospace
                                            else -> GoogleSansFlexNonRounded
                                        },
                                        fontWeight = FontWeight.ExtraBold,
                                        letterSpacing = if (lyricsVisualStyle == "__removed__") 0.25.sp else 0.sp,
                                        shadow = if (lyricsVisualStyle == "__removed__") {
                                            androidx.compose.ui.graphics.Shadow(
                                                color = accentColor.copy(alpha = 0.22f),
                                                offset = androidx.compose.ui.geometry.Offset.Zero,
                                                blurRadius = 12f
                                            )
                                        } else null,
                                        brush = plainLyricsPageBrush,
                                        platformStyle = androidx.compose.ui.text.PlatformTextStyle(
                                            includeFontPadding = false
                                        )
                                    ),
                                    modifier = Modifier.fillMaxWidth().then(
                                        if (lyricsVisualStyle == "__removed__") {
                                            Modifier
                                                .background(
                                                    contentColor.copy(alpha = 0.045f),
                                                    RoundedCornerShape(16.dp)
                                                )
                                                .padding(horizontal = 12.dp, vertical = 6.dp)
                                        } else Modifier
                                    )
                                )
                            }
                        }
                        item(key = "plain-page-source-footer") {
                            Text(
                                text = "Source: $sourceLabel",
                                color = secondaryColor,
                                style = DsmusicTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 8.dp)
                            )
                        }
                    }
                } else if (!hasValidatedInternet) {
                    Box(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        NoInternetState(
                            modifier = Modifier.fillMaxSize(),
                            onRetry = retryAndRefreshLyrics
                        )
                    }
                } else if (isLoading || !hasPreparedContent) {
                    Box(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        LoadingIndicator(color = accentColor)
                    }
                } else {
                    Box(
                        modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 28.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                text = if (lyricsError != null) "Lyrics could not be loaded" else "No lyrics available",
                                color = contentColor,
                                style = DsmusicTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = lyricsError?.message
                                    ?.takeIf { it.isNotBlank() }
                                    ?: "Try another provider or search for lyrics again.",
                                color = secondaryColor,
                                style = DsmusicTheme.typography.bodyMedium
                            )
                            TextButton(
                                onClick = if (lyricsError != null) retryAndRefreshLyrics else fetchAndRefreshLyrics
                            ) {
                                Text(
                                    text = if (lyricsError != null) "Retry" else "Find lyrics",
                                    color = accentColor
                                )
                            }
                        }
                    }
                }
            }
        }

        if (showProviderPicker) {
            LyricsProviderPickerSheet(
                providerResults = providerResults,
                selectedProvider = selectedProvider,
                onProviderSelected = { provider ->
                    val result = providerResults[provider]
                    if (result?.hasLyrics() == true || result?.payloadClearedForMemory == true) {
                        linesLocked = false
                        onProviderSelected(provider)
                    }
                    // Missing/empty results are handled as a retry by the sheet itself.
                    // Do not select the provider or dismiss the picker.
                },
                onRefindClick = retryAndRefreshLyrics,
                accentColor = accentColor,
                contentColor = contentColor,
                backgroundBrush = backgroundBrush,
                onDismissRequest = { showProviderPicker = false }
            )
        }
    }
}



/** Landscape right-pane affordance; tapping opens the standalone lyrics page. */
@Composable
internal fun LandscapeLyricsOpener(
    modifier: Modifier = Modifier,
    contentColor: Color,
    secondaryColor: Color,
    accentColor: Color,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(24.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(contentColor.copy(alpha = 0.035f), shape)
            .clickable(onClick = onClick)
            .padding(18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(68.dp)
                .background(accentColor.copy(alpha = 0.14f), RoundedCornerShape(22.dp)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Fullscreen,
                contentDescription = "Open full-screen lyrics",
                tint = accentColor,
                modifier = Modifier.size(34.dp)
            )
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = "Open full-screen lyrics",
            color = contentColor,
            style = DsmusicTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            text = "View the lyrics on the full screen",
            color = secondaryColor,
            style = DsmusicTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 5.dp)
        )
    }
}

@Composable
private fun LyricsSyncAdjustmentControl(
    offsetMs: Int,
    accentColor: Color,
    contentColor: Color,
    onAdjust: (Int) -> Unit,
    onReset: () -> Unit
) {
    val offsetLabel = if (offsetMs == 0) {
        "0.00 s"
    } else {
        String.format(Locale.US, "%+.2f s", offsetMs / 1000.0)
    }
    Row(
        modifier = Modifier
            .height(34.dp)
            .clip(CircleShape)
            .background(contentColor.copy(alpha = 0.055f))
            .border(1.dp, accentColor.copy(alpha = 0.42f), CircleShape)
            .padding(horizontal = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        LyricsSyncStepButton("−", accentColor, contentColor) { onAdjust(-250) }
        Text(
            text = offsetLabel,
            color = contentColor,
            style = DsmusicTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold
        )
        LyricsSyncStepButton("+", accentColor, contentColor) { onAdjust(250) }
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .clickable(onClick = onReset)
                .padding(horizontal = 7.dp, vertical = 5.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "Reset",
                color = accentColor,
                style = DsmusicTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun LyricsSyncStepButton(
    label: String,
    accentColor: Color,
    contentColor: Color,
    onAdjust: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scope = rememberCoroutineScope()
    var longPressActive by remember { mutableStateOf(false) }
    var repeatJob by remember { mutableStateOf<Job?>(null) }

    LaunchedEffect(isPressed) {
        if (!isPressed) {
            repeatJob?.cancel()
            repeatJob = null
            longPressActive = false
        }
    }

    Box(
        modifier = Modifier
            .size(25.dp)
            .clip(CircleShape)
            .background(accentColor.copy(alpha = 0.14f))
            .combinedClickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = { if (!longPressActive) onAdjust() },
                onLongClick = {
                    longPressActive = true
                    onAdjust()
                    repeatJob?.cancel()
                    repeatJob = scope.launch {
                        var intervalMs = 180L
                        while (isPressed) {
                            delay(intervalMs)
                            if (isPressed) onAdjust()
                            intervalMs = (intervalMs * 0.82f).toLong().coerceAtLeast(45L)
                        }
                    }
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = contentColor,
            style = DsmusicTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold
        )
    }
}

/** Compact embedded variant of the standalone plain-lyrics page for landscape players. */
@Composable
internal fun PlainLyricsSideView(
    modifier: Modifier = Modifier,
    currentSong: SongItem?,
    syncedLyrics: List<LyricLine>?,
    plainLyrics: String?,
    isLoading: Boolean,
    lyricsError: Throwable?,
    backgroundBrush: Brush,
    contentColor: Color,
    secondaryColor: Color,
    accentColor: Color,
    lyricsColorStyle: String,
    lyricsFontFamily: String,
    lyricsAlignment: String = "Original",
    lyricsVisualStyle: String = "Minimal",
    currentPositionProvider: () -> Int,
    playbackSpeedProvider: () -> Float,
    isPlaying: Boolean,
    onSeekTo: (Int) -> Unit,
    translationEnabled: Boolean,
    showTranslatedLyrics: Boolean,
    isTranslating: Boolean,
    onTranslateLyrics: () -> Unit,
    syncOffsetMs: Int,
    onSyncOffsetStep: (Int) -> Unit,
    onResetSyncOffset: () -> Unit,
    onZoom: () -> Unit,
    providerResults: Map<String, LyricsResult>,
    selectedProvider: String?,
    onProviderSelected: (String) -> Unit,
    onRetryLyrics: () -> Unit,
    onFetchLyrics: () -> Unit
) {
    var showProviderPicker by remember(currentSong?.id) { mutableStateOf(false) }
    var showSyncControls by remember(currentSong?.id) { mutableStateOf(false) }
    val hasValidatedInternet = rememberLyricsInternetAvailable()
    val sideContext = androidx.compose.ui.platform.LocalContext.current
    val sidePreferences = remember(sideContext) {
        sideContext.applicationContext.getSharedPreferences(
            "AppSettings", android.content.Context.MODE_PRIVATE
        )
    }
    val sideLyricsTextSize by sidePreferences.observeKey("lyrics_text_size", "Larger")
    val sideLyricsSizeScale = when (sideLyricsTextSize) {
        "Smaller" -> 0.40f
        "Small" -> 0.55f
        "Medium" -> 0.70f
        "Large" -> 0.85f
        else -> 1f
    }
    val landscapePlainLines = remember(plainLyrics) {
        plainLyrics.orEmpty()
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .split('\n')
            .map { it.trimEnd() }
    }
    val activeResult = selectedProvider?.let { providerResults[it] }
        ?: providerResults.values.firstOrNull { it.hasLyrics() }
    val sourceLabel = activeResult?.providerName
        ?.takeIf { it.isNotBlank() }
        ?: selectedProvider?.takeIf { it.isNotBlank() }
        ?: "Choose lyrics source"
    val isLightLyricsSurface = DsmusicTheme.colorScheme.background.luminance() >= 0.5f
    val plainLyricsHighlightColor = when (lyricsColorStyle) {
        "UI Matching" -> uiMatchingLyricsColor(
            accentColor,
            DsmusicTheme.colorScheme.background
        )
        "Home Studio Gradient", "White" -> if (isLightLyricsSurface) {
            DsmusicTheme.colorScheme.onSurface
        } else Color.White
        else -> contentColor
    }
    val plainLyricsTextColor = plainLyricsHighlightColor.copy(alpha = 0.92f)
    val plainLyricsBrush = dsmusicKaraokeHighlightBrush(DsmusicTheme.colorScheme.background)
    Column(
        modifier = modifier
            .background(backgroundBrush, RoundedCornerShape(22.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().height(48.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.Center
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(5.dp)
                            .background(
                                lyricsHomeStudioGradientBrush(),
                                RoundedCornerShape(3.dp)
                            )
                    )
                    Spacer(Modifier.size(6.dp))
                    Text(
                        text = "LYRICS",
                        color = contentColor,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 1.2.sp,
                        style = DsmusicTheme.typography.titleSmall.copy(fontSize = 10.sp)
                    )
                }
                Text(
                    text = currentSong?.title ?: "Plain text",
                    color = secondaryColor,
                    style = DsmusicTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            FloatingLyricsOverlayLauncher(
                accentColor = accentColor,
                contentColor = contentColor,
                backgroundColor = DsmusicTheme.colorScheme.background
            )
            Spacer(Modifier.size(5.dp))
            if (!syncedLyrics.isNullOrEmpty()) {
                Box(
                    modifier = Modifier
                        .height(34.dp)
                        .clip(CircleShape)
                        .background(
                            if (showSyncControls) accentColor.copy(alpha = 0.16f)
                            else contentColor.copy(alpha = 0.055f)
                        )
                        .border(
                            1.dp,
                            accentColor.copy(alpha = if (showSyncControls) 0.72f else 0.28f),
                            CircleShape
                        )
                        .clickable { showSyncControls = !showSyncControls }
                        .padding(horizontal = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Sync",
                        color = if (showSyncControls) accentColor else contentColor,
                        style = DsmusicTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            if (translationEnabled) {
                Spacer(Modifier.size(5.dp))
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(
                            if (showTranslatedLyrics) accentColor.copy(alpha = 0.15f)
                            else contentColor.copy(alpha = 0.055f)
                        )
                        .clickable(enabled = !isTranslating, onClick = onTranslateLyrics),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Translate,
                        contentDescription = if (showTranslatedLyrics) "Show original lyrics" else "Translate lyrics",
                        tint = if (showTranslatedLyrics) accentColor else contentColor,
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
            Spacer(Modifier.size(5.dp))
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(accentColor.copy(alpha = 0.14f))
                    .clickable(onClick = onZoom),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Fullscreen,
                    contentDescription = "Expand lyrics",
                    tint = accentColor,
                    modifier = Modifier.size(19.dp)
                )
            }
            Spacer(Modifier.size(6.dp))
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(contentColor.copy(alpha = 0.055f))
                    .clickable(onClick = { showProviderPicker = true }),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.MoreVert,
                    contentDescription = "Choose lyrics provider",
                    tint = contentColor,
                    modifier = Modifier.size(19.dp)
                )
            }
        }

        if (showSyncControls) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 2.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                LyricsSyncAdjustmentControl(
                    offsetMs = syncOffsetMs,
                    accentColor = accentColor,
                    contentColor = contentColor,
                    onAdjust = onSyncOffsetStep,
                    onReset = onResetSyncOffset
                )
            }
        }

        // Match the immersive page's state precedence: retain an already available
        // lyrics payload while a refresh is running, then show offline/loading/error
        // states only when there is no usable cached content.
        when {
            !syncedLyrics.isNullOrEmpty() -> SyncedLyricsPageContent(
                lyrics = syncedLyrics,
                currentSong = currentSong,
                currentPositionProvider = currentPositionProvider,
                playbackSpeedProvider = playbackSpeedProvider,
                isPlaying = isPlaying,
                contentColor = contentColor,
                accentColor = accentColor,
                lyricsColorStyle = lyricsColorStyle,
                lyricsFontFamily = lyricsFontFamily,
                lyricsAlignment = lyricsAlignment,
                sourceLabel = sourceLabel,
                secondaryColor = secondaryColor,
                onSeekTo = onSeekTo
            )
            !plainLyrics.isNullOrBlank() -> LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(
                    start = 24.dp,
                    end = 24.dp,
                    top = 12.dp,
                    bottom = 36.dp
                ),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                itemsIndexed(
                    items = landscapePlainLines,
                    key = { index, _ -> "plain-lyrics-line-$index" }
                ) { _, line ->
                    if (line.isBlank()) {
                        Spacer(modifier = Modifier.height(8.dp))
                    } else {
                        Text(
                            text = line,
                            color = if (plainLyricsBrush != null) Color.Unspecified else plainLyricsTextColor,
                            style = DsmusicTheme.typography.bodyLarge.copy(
                                brush = plainLyricsBrush,
                                fontSize = 38.sp * sideLyricsSizeScale,
                                lineHeight = 50.sp * sideLyricsSizeScale,
                                textAlign = when (lyricsAlignment) {
                                    "Left" -> TextAlign.Start
                                    "Center" -> TextAlign.Center
                                    else -> TextAlign.Start
                                },
                                fontFamily = when (lyricsFontFamily) {
                                    "Serif" -> FontFamily.Serif
                                    "Mono" -> FontFamily.Monospace
                                    else -> GoogleSansFlexNonRounded
                                },
                                fontWeight = FontWeight.ExtraBold,
                                platformStyle = androidx.compose.ui.text.PlatformTextStyle(
                                    includeFontPadding = false
                                )
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
                item(key = "plain-page-source-footer") {
                    Text(
                        text = "Source: $sourceLabel",
                        color = secondaryColor,
                        style = DsmusicTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 8.dp)
                    )
                }
            }
            !hasValidatedInternet -> NoInternetState(
                modifier = Modifier.fillMaxWidth().weight(1f),
                onRetry = onRetryLyrics
            )
            isLoading -> Box(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentAlignment = Alignment.Center
            ) {
                LoadingIndicator(color = accentColor)
            }
            lyricsError != null -> Box(
                modifier = Modifier.fillMaxWidth().weight(1f).padding(horizontal = 28.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "Lyrics could not be loaded",
                        color = contentColor,
                        style = DsmusicTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = lyricsError.message?.takeIf { it.isNotBlank() }
                            ?: "Try another provider or search for lyrics again.",
                        color = secondaryColor,
                        style = DsmusicTheme.typography.bodyMedium
                    )
                    TextButton(onClick = onRetryLyrics) {
                        Text("Retry", color = accentColor)
                    }
                }
            }
            else -> Box(
                modifier = Modifier.fillMaxWidth().weight(1f).padding(horizontal = 28.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "No lyrics available",
                        color = contentColor,
                        style = DsmusicTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    TextButton(onClick = onFetchLyrics) {
                        Text("Find lyrics", color = accentColor)
                    }
                }
            }
        }
    }

    if (showProviderPicker) {
        LyricsProviderPickerSheet(
            providerResults = providerResults,
            selectedProvider = selectedProvider,
            onProviderSelected = { provider ->
                val result = providerResults[provider]
                if (result?.hasLyrics() == true || result?.payloadClearedForMemory == true) {
                    onProviderSelected(provider)
                }
                // Missing/empty results are retried without selecting or closing the picker.
            },
            onRefindClick = onRetryLyrics,
            accentColor = accentColor,
            contentColor = contentColor,
            backgroundBrush = backgroundBrush,
            onDismissRequest = { showProviderPicker = false }
        )
    }
}

/**
 * Keeps the active karaoke row on the vertical centre anchor. Normal row changes
 * animate only the measured correction distance; initial placement and large seeks
 * re-anchor immediately. This helper is called only for word-timed karaoke.
 */
@OptIn(ExperimentalFoundationApi::class)
private suspend fun scrollLyricLineToCenter(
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


@Composable
private fun LyricsPlaybackButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    enabled: Boolean,
    accentColor: Color,
    contentColor: Color,
    emphasized: Boolean = false,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(if (emphasized) 36.dp else 32.dp)
            .clip(CircleShape)
            .background(
                if (emphasized) accentColor.copy(alpha = 0.18f)
                else contentColor.copy(alpha = 0.055f)
            )
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = when {
                !enabled -> contentColor.copy(alpha = 0.28f)
                emphasized -> accentColor
                else -> contentColor
            },
            modifier = Modifier.size(if (emphasized) 21.dp else 19.dp)
        )
    }
}
