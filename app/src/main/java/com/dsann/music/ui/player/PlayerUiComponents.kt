package com.dsann.music.ui.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import com.dsann.music.ui.theme.Icon
import com.dsann.music.ui.theme.DsmusicTheme
import com.dsann.music.ui.theme.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import com.dsann.music.R
import com.dsann.music.data.lyrics.LyricsResult
import com.dsann.music.model.SongItem
import com.dsann.music.ui.explore.SongArtistWithViews

/**
 * Custom Compose extension to render a marquee with smooth horizontal alpha-faded edges.
 * Uses drawWithCache to avoid allocating Brush and List objects on every frame of the drawing phase.
 */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.basicMarqueeWithFadedEdges(
    edgeWidth: Dp = 12.dp
): Modifier {
    // Keep the marquee interaction and scrolling, but skip the offscreen alpha-mask
    // compositing pass on API 23. The edge fade is purely decorative.
    if (android.os.Build.VERSION.SDK_INT <= android.os.Build.VERSION_CODES.M) {
        return this.basicMarquee().padding(horizontal = edgeWidth)
    }

    return this
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithCache {
            val edgeWidthPx = edgeWidth.toPx()
            // Cache the brushes so they aren't recreated every frame
            val leftBrush = Brush.horizontalGradient(
                colors = listOf(Color.Transparent, Color.Black),
                startX = 0f,
                endX = edgeWidthPx
            )
            val rightBrush = Brush.horizontalGradient(
                colors = listOf(Color.Black, Color.Transparent),
                startX = size.width - edgeWidthPx,
                endX = size.width
            )

            onDrawWithContent {
                drawContent()
                drawRect(brush = leftBrush, blendMode = BlendMode.DstIn)
                drawRect(brush = rightBrush, blendMode = BlendMode.DstIn)
            }
        }
        .basicMarquee()
        .padding(horizontal = edgeWidth)
}

internal fun formatDuration(ms: Long): String {
    val totalSeconds = ms / 1000
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return String.format(java.util.Locale.getDefault(), "%02d:%02d", minutes, seconds)
}

internal fun bestProgressContrastColor(backgroundColor: Color): Color {
    val dark = Color(0xFF1C1B1F)
    val backgroundArgb = backgroundColor.copy(alpha = 1f).toArgb()
    val darkContrast = androidx.core.graphics.ColorUtils.calculateContrast(
        dark.toArgb(),
        backgroundArgb
    )
    val lightContrast = androidx.core.graphics.ColorUtils.calculateContrast(
        Color.White.toArgb(),
        backgroundArgb
    )
    return if (darkContrast >= lightContrast) dark else Color.White
}

/**
 * Darken the requested progress hue as much as possible while retaining the
 * required contrast against the artwork. On dark artwork, use a light fallback
 * only when no sufficiently dark colour can remain readable.
 */
internal fun ensureProgressContrastColor(
    foregroundColor: Color,
    backgroundColor: Color,
    minimumContrast: Double = 4.5
): Color {
    val backgroundArgb = backgroundColor.copy(alpha = 1f).toArgb()
    val source = foregroundColor.copy(alpha = 1f)
    val dark = Color(0xFF111111)
    val light = Color.White
    val contrast = { color: Color ->
        androidx.core.graphics.ColorUtils.calculateContrast(
            color.toArgb(),
            backgroundArgb
        )
    }
    // Preserve the selected colour exactly whenever it already meets the
    // requested contrast. Only shift its hue/lightness when readability requires it.
    if (contrast(source) >= minimumContrast) return source

    val darkContrast = contrast(dark)
    val lightContrast = contrast(light)
    val target = if (darkContrast >= lightContrast) dark else light
    if (contrast(target) < minimumContrast) return target

    // Find the smallest change from the selected colour that reaches the target.
    var low = 0f
    var high = 1f
    repeat(18) {
        val fraction = (low + high) / 2f
        val candidate = Color(
            red = source.red + (target.red - source.red) * fraction,
            green = source.green + (target.green - source.green) * fraction,
            blue = source.blue + (target.blue - source.blue) * fraction,
            alpha = 1f
        )
        if (contrast(candidate) >= minimumContrast) high = fraction else low = fraction
    }
    return Color(
        red = source.red + (target.red - source.red) * high,
        green = source.green + (target.green - source.green) * high,
        blue = source.blue + (target.blue - source.blue) * high,
        alpha = 1f
    )
}

/** Keep the unplayed part of the seek bar visible at a measured 3:1 contrast. */
internal fun progressTrackContrastColor(
    backgroundColor: Color,
    minimumContrast: Double = 3.0
): Color {
    val backgroundArgb = backgroundColor.copy(alpha = 1f).toArgb()
    val trackColor = bestProgressContrastColor(backgroundColor)

    var low = 0f
    var high = 1f
    repeat(16) {
        val alpha = (low + high) / 2f
        val candidate = trackColor.copy(alpha = alpha)
        if (
            androidx.core.graphics.ColorUtils.calculateContrast(
                candidate.toArgb(),
                backgroundArgb
            ) >= minimumContrast
        ) {
            high = alpha
        } else {
            low = alpha
        }
    }
    // Retain the same contrast-derived track tint, but reduce its current
    // rendered opacity by 25% so the unplayed portion is less prominent.
    return trackColor.copy(alpha = high * 0.75f)
}

internal fun deriveArtworkSurfaceColor(
    sourceColor: Color,
    isDark: Boolean,
    darkLightness: Float,
    lightLightness: Float,
    darkSaturationRange: ClosedFloatingPointRange<Float>,
    lightSaturationRange: ClosedFloatingPointRange<Float>,
    monochromeSaturationThreshold: Float = 0.06f
): Color {
    val hsl = FloatArray(3)
    androidx.core.graphics.ColorUtils.colorToHSL(sourceColor.toArgb(), hsl)
    val isMonochrome = hsl[1] < monochromeSaturationThreshold
    hsl[2] = if (isDark) darkLightness else lightLightness
    hsl[1] = if (isMonochrome) {
        0f
    } else if (isDark) {
        hsl[1].coerceIn(darkSaturationRange.start, darkSaturationRange.endInclusive)
    } else {
        hsl[1].coerceIn(lightSaturationRange.start, lightSaturationRange.endInclusive)
    }
    return Color(androidx.core.graphics.ColorUtils.HSLToColor(hsl))
}

@Composable
internal fun SplitLikeDislikeChip(
    isLiked: Boolean,
    isDisliked: Boolean,
    likesCount: String,
    onLikeClick: () -> Unit,
    onDislikeClick: () -> Unit,
    contentColor: Color,
    accentColor: Color,
    isDark: Boolean
) {
    val backgroundColor = contentColor.copy(alpha = if (isDark) 0.08f else 0.06f)
    val displayLikesText = remember(likesCount) {
        likesCount.ifBlank { "Like" }
    }
    
    Row(
        modifier = Modifier
            .height(36.dp)
            .clip(CircleShape)
            .background(backgroundColor),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Like Button
        Row(
            modifier = Modifier
                .fillMaxHeight()
                .clip(RoundedCornerShape(topStart = 18.dp, bottomStart = 18.dp))
                .clickable(onClick = onLikeClick)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                painter = painterResource(id = if (isLiked) R.drawable.ic_thumbup else R.drawable.ic_outline_thumbup),
                contentDescription = "Like",
                tint = if (isLiked) accentColor else contentColor.copy(alpha = 0.8f),
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = displayLikesText,
                style = DsmusicTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                fontSize = 12.sp,
                color = if (isLiked) accentColor else contentColor.copy(alpha = 0.8f)
            )
        }
        
        // Vertical Divider
        Spacer(
            modifier = Modifier
                .width(1.dp)
                .fillMaxHeight(0.5f)
                .background(contentColor.copy(alpha = 0.15f))
        )
        
        // Dislike Button
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .clip(RoundedCornerShape(topEnd = 18.dp, bottomEnd = 18.dp))
                .clickable(onClick = onDislikeClick)
                .padding(horizontal = 14.dp),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painter = painterResource(id = if (isDisliked) R.drawable.ic_thumbdown else R.drawable.ic_outline_thumbdown),
                contentDescription = "Dislike",
                tint = if (isDisliked) accentColor else contentColor.copy(alpha = 0.8f),
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
internal fun PillChip(
    icon: Any,
    label: String,
    onClick: () -> Unit,
    contentColor: Color,
    accentColor: Color,
    isDark: Boolean,
    isSelected: Boolean = false,
    progress: Float? = null,
    style: String = "Pill",
    modifier: Modifier = Modifier,
    sizeScale: Float = 1f
) {
    val backgroundColor = if (isSelected) {
        accentColor.copy(alpha = if (isDark) 0.25f else 0.18f)
    } else {
        contentColor.copy(alpha = if (isDark) 0.08f else 0.06f)
    }

    val tintColor = if (isSelected) accentColor else contentColor.copy(alpha = 0.8f)
    val progressColor = accentColor.copy(alpha = if (isDark) 0.35f else 0.25f)
    val noBackground = style == "None"
    val compactPill = style == "CompactPill"
    val responsiveScale = sizeScale.coerceIn(0.65f, 1f)
    val chipShape = when (style) {
        "Round", "Pill", "CompactPill" -> CircleShape
        "Square" -> RoundedCornerShape(5.dp)
        else -> RoundedCornerShape(0.dp)
    }
    val chipHeight = when {
        compactPill -> 28.dp
        style == "Pill" -> 36.dp
        else -> 40.dp
    } * responsiveScale
    val chipBackground = if (noBackground) Color.Transparent else backgroundColor
    
    val animatedFill by animateFloatAsState(
        targetValue = progress ?: 0f,
        animationSpec = spring(dampingRatio = 0.85f, stiffness = 150f),
        label = "DownloadChipProgress"
    )
    
    Box(
        modifier = modifier
            .height(chipHeight)
            .clip(chipShape)
            .background(chipBackground)
            .drawBehind {
                if (progress != null && progress > 0f) {
                    drawRect(
                        color = progressColor,
                        size = size.copy(width = size.width * animatedFill)
                    )
                }
                if (style == "Round" || style == "Square") {
                    val borderRadius = if (style == "Square") 4.dp.toPx() else size.minDimension / 2f
                    drawRoundRect(
                        color = (if (isSelected) accentColor else contentColor).copy(
                            alpha = if (isSelected) 0.78f else 0.28f
                        ),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(borderRadius),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.dp.toPx())
                    )
                }
            }
            .clickable(onClick = onClick),
        contentAlignment = Alignment.CenterStart
    ) {
        Row(
            modifier = Modifier.padding(
                horizontal = (when {
                    compactPill -> 9.dp
                    noBackground -> 8.dp
                    else -> 14.dp
                }) * responsiveScale
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy((if (compactPill) 4.dp else 6.dp) * responsiveScale)
        ) {
            when (icon) {
                is ImageVector -> {
                    Icon(
                        imageVector = icon,
                        contentDescription = label,
                        tint = tintColor,
                        modifier = Modifier.size((if (compactPill) 14.dp else 18.dp) * responsiveScale)
                    )
                }
                is Painter -> {
                    Icon(
                        painter = icon,
                        contentDescription = label,
                        tint = tintColor,
                        modifier = Modifier.size((if (compactPill) 14.dp else 18.dp) * responsiveScale)
                    )
                }
            }
            Text(
                text = label,
                style = DsmusicTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                fontSize = (if (compactPill) 10.sp else 12.sp) * responsiveScale,
                color = tintColor
            )
        }
    }
}

@Composable
internal fun WavySliderWithLabels(
    currentPositionProvider: () -> Int,
    currentPositionFlow: StateFlow<Int>,
    currentSongId: Long?,
    frameTimeNanos: State<Long>,
    isPlayerVisible: Boolean,
    duration: Int,
    isPlaying: Boolean,
    onSeekTo: (Int) -> Unit,
    dynamicAccentColor: Color,
    contentColor: Color,
    contentSecondary: Color,
    isDark: Boolean,
    scrubberStyle: String = "Waveform",
    scrubberColor: String = "Accent",
    playerTimes: String = "Both",
    scrubberThickness: Float = 1.5f,
    scrubberThumbStyle: String = "Dot",
    coverDerivedColor: Color = dynamicAccentColor,
    backgroundSurfaceColor: Color = Color.Black,
    reduceAnimationLoad: Boolean = false,
    modifier: Modifier = Modifier,
    sizeScale: Float = 1f
) {
    val responsiveScale = sizeScale.coerceIn(0.65f, 1f)
    // Reset gesture/seek state when the selected track changes. A committed seek
    // remains visible until ExoPlayer's clock reaches the requested position.
    var isScrubbing by remember(currentSongId) { mutableStateOf(false) }
    var sliderScrubPos by remember(currentSongId) { mutableFloatStateOf(0f) }
    var pendingSeekPositionMs by remember(currentSongId) { mutableStateOf<Int?>(null) }

    // API 23 progress is a continuously moving control, not a decorative effect.
    // Give its draw pass a display-vsync clock even when the global animation cap is low.
    val isApi23 = android.os.Build.VERSION.SDK_INT <= android.os.Build.VERSION_CODES.M
    val api23ProgressFrameTimeNanos = rememberAppAnimationFrameTimeNanos(
        active = isApi23 && isPlayerVisible && isPlaying,
        forceDisplayRefresh = false
    )
    val sliderFrameTimeNanos = if (isApi23) {
        api23ProgressFrameTimeNanos
    } else {
        frameTimeNanos
    }

    // The service can publish at 20-60 FPS. Time labels only need a 4 Hz snapshot;
    // the actual slider line samples Media3 in the draw pass below on every selected frame.
    val liveProgressEnabled = isPlayerVisible && isPlaying
    val latestPositionProvider = rememberUpdatedState(currentPositionProvider)

    var labelPositionMs by remember(currentPositionFlow) {
        mutableIntStateOf(currentPositionFlow.value.coerceAtLeast(0))
    }
    var sliderPositionMs by remember(currentPositionFlow) {
        mutableIntStateOf(currentPositionFlow.value.coerceAtLeast(0))
    }

    // The ViewModel can accept a seek before Media3 has moved its playback clock.
    // Keep the selected position rendered during that short hand-off so no progress
    // style flashes back to the pre-seek frame. Synchronize the sampled UI state before
    // releasing the temporary target, otherwise its next composition can show one stale frame.
    LaunchedEffect(pendingSeekPositionMs, currentSongId) {
        val targetPosition = pendingSeekPositionMs ?: return@LaunchedEffect
        kotlinx.coroutines.withTimeoutOrNull(2_500L) {
            while (true) {
                val actualPosition = latestPositionProvider.value().coerceAtLeast(0)
                if (kotlin.math.abs(actualPosition.toLong() - targetPosition.toLong()) <= 1_200L) {
                    sliderPositionMs = targetPosition
                    labelPositionMs = targetPosition
                    break
                }
                withFrameNanos { }
            }
        }
        if (pendingSeekPositionMs == targetPosition) {
            pendingSeekPositionMs = null
        }
    }

    LaunchedEffect(isPlayerVisible, isPlaying, currentPositionFlow, reduceAnimationLoad) {
        if (liveProgressEnabled && !reduceAnimationLoad) {
            var lastDisplayedSecond = Int.MIN_VALUE
            // Follow the selected app animation cadence instead of waking the parent
            // composable on every physical vsync. The draw pass still samples Media3's
            // clock on each selected frame, so playback time itself is never slowed.
            snapshotFlow { sliderFrameTimeNanos.value }.collect { frameNanos ->
                if (frameNanos <= 0L) return@collect
                val latest = latestPositionProvider.value().coerceAtLeast(0)
                sliderPositionMs = latest
                val displayedSecond = latest / 1000
                if (displayedSecond != lastDisplayedSecond) {
                    lastDisplayedSecond = displayedSecond
                    labelPositionMs = latest
                }
            }
        } else if (isPlayerVisible) {
            // Landscape and paused playback follow Media3 updates instead of forcing
            // a hardware redraw on every display vsync.
            var lastDisplayedSecond = Int.MIN_VALUE
            var lastProgressUpdateMs = 0L
            currentPositionFlow.collect { position ->
                val latest = position.coerceAtLeast(0)
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - lastProgressUpdateMs >= 250L) {
                    lastProgressUpdateMs = now
                    sliderPositionMs = latest
                }
                val displayedSecond = latest / 1000
                if (displayedSecond != lastDisplayedSecond) {
                    lastDisplayedSecond = displayedSecond
                    labelPositionMs = latest
                }
            }
        }
    }

    val currentPosition = if (isPlayerVisible) {
        labelPositionMs
    } else {
        currentPositionProvider().coerceAtLeast(0)
    }
    val sliderPosition = if (isPlayerVisible) {
        sliderPositionMs
    } else {
        currentPosition
    }
    // A missing duration is not a one-millisecond track. Treat progress as unknown/zero
    // until Media3 publishes a valid duration, otherwise any restored position renders full.
    val safeDur = duration.takeIf { it > 0 }?.toFloat()
    val pendingSeekTargetMs = pendingSeekPositionMs
    val selectedPositionMs = when {
        isScrubbing && safeDur != null ->
            (sliderScrubPos * safeDur).toInt().coerceIn(0, duration)
        pendingSeekTargetMs != null ->
            pendingSeekTargetMs.coerceIn(0, duration.coerceAtLeast(0))
        else -> null
    }
    val displayPos = selectedPositionMs ?: currentPosition
    val progressPosition = selectedPositionMs ?: sliderPosition
    val progressRatio = safeDur?.let {
        (progressPosition.toFloat() / it).coerceIn(0f, 1f)
    } ?: 0f
    val liveProgressProvider: (() -> Float)? = safeDur
        ?.takeIf {
            liveProgressEnabled && !isScrubbing &&
                pendingSeekTargetMs == null && !reduceAnimationLoad
        }
        ?.let { liveDuration ->
            {
                (currentPositionProvider().coerceAtLeast(0).toFloat() / liveDuration)
                    .coerceIn(0f, 1f)
            }
        }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp * responsiveScale)
    ) {
        val inactiveTrackColor = progressTrackContrastColor(backgroundSurfaceColor)
        val requestedActiveColor = when (scrubberColor) {
            "White" -> Color.White
            else -> dynamicAccentColor
        }
        // The full-player seek bar is rendered on the resolved player surface,
        // which can differ substantially from the raw album-art colour. Measure
        // contrast against the pixels' actual backing surface to avoid invisible Accent.
        // Keep the progressed portion at a 3:1 contrast target for a less aggressive
        // accent while preserving clear separation from the player surface.
        val activeColor = if (scrubberColor == "White") {
            Color.White
        } else {
            ensureProgressContrastColor(
                foregroundColor = requestedActiveColor,
                backgroundColor = backgroundSurfaceColor,
                minimumContrast = 3.0
            )
        }
        val thickness = if (scrubberStyle == "Segmented Block") {
            10.dp * responsiveScale
        } else {
            (if (scrubberStyle == "Hairline") 2.dp else 4.dp) *
                scrubberThickness.coerceIn(0.6f, 2f) * responsiveScale
        }
        // The custom Canvas waveform is supported on API 23 too. Android 6
        // receives its own vsync clock above, so do not silently replace the wave
        // with a flat line on legacy devices.
        val waveEnabled = !reduceAnimationLoad &&
            scrubberStyle == "Waveform"
        WavyMusicSlider(
            value = if (isScrubbing && safeDur != null) sliderScrubPos else progressRatio,
            onValueChange = {
                isScrubbing = true
                pendingSeekPositionMs = null
                sliderScrubPos = it
            },
            onValueChangeFinished = {
                safeDur?.let { durationMs ->
                    val targetPosition = (sliderScrubPos * durationMs)
                        .toInt()
                        .coerceIn(0, duration)
                    // Publish the visual target before releasing the drag state and
                    // before requesting the asynchronous ExoPlayer seek.
                    pendingSeekPositionMs = targetPosition
                    onSeekTo(targetPosition)
                }
                isScrubbing = false
            },
            enabled = safeDur != null,
            activeTrackColor = activeColor,
            inactiveTrackColor = inactiveTrackColor,
            thumbColor = activeColor,
            isPlaying = isPlaying && isPlayerVisible,
            trackHeight = thickness,
            thumbRadius = when (scrubberThumbStyle) {
                "Dot", "Ring" -> 7.dp
                "None" -> 2.dp
                else -> if (scrubberStyle == "Medium") 7.dp else 3.dp
            } * responsiveScale,
            thumbStyle = scrubberThumbStyle,
            waveAmplitudeWhenPlaying = (if (waveEnabled) 6.dp else 0.dp) * responsiveScale,
            waveLength = 48.dp * responsiveScale,
            isWaveEligible = waveEnabled && isPlayerVisible,
            frameTimeNanos = sliderFrameTimeNanos,
            liveProgressProvider = liveProgressProvider,
            trackStyle = scrubberStyle
        )

        if (playerTimes != "None") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp * responsiveScale),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = if (playerTimes == "Both" || playerTimes == "Elapsed") {
                        formatDuration(displayPos.toLong())
                    } else "",
                    style = DsmusicTheme.typography.labelSmall.copy(
                        fontSize = DsmusicTheme.typography.labelSmall.fontSize * responsiveScale
                    ),
                    color = contentSecondary
                )
                Text(
                    text = when (playerTimes) {
                        "Both" -> formatDuration(duration.toLong())
                        "Time left" -> "-${formatDuration((duration - displayPos).coerceAtLeast(0).toLong())}"
                        else -> ""
                    },
                    style = DsmusicTheme.typography.labelSmall.copy(
                        fontSize = DsmusicTheme.typography.labelSmall.fontSize * responsiveScale
                    ),
                    color = contentSecondary
                )
            }
        }
    }
}

/**
 * Footer showing song metadata at the bottom of lyrics.
 * Displays song name, artist, album, and lyrics provider — only when values are present.
 * Styled to look "always inactive" with small text and low opacity.
 */
@Composable
internal fun LyricsMetadataFooter(
    currentSong: SongItem?,
    selectedProvider: String?,
    providerResults: Map<String, LyricsResult>,
    contentColor: Color,
    modifier: Modifier = Modifier
) {
    if (currentSong == null) return

    // Prefer the provider that actually supplied lyrics. Fall back to the selected
    // provider only for metadata that is still available while results are being restored.
    val activeProviderEntry = selectedProvider
        ?.let { name -> providerResults[name]?.takeIf { it.hasLyrics() }?.let { name to it } }
        ?: providerResults.entries.firstOrNull { it.value.hasLyrics() }?.let { it.key to it.value }
    val activeResult = activeProviderEntry?.second
        ?: selectedProvider?.let { providerResults[it] }
    val providerName = activeProviderEntry?.first
        ?: activeResult?.providerName?.takeIf { it.isNotBlank() }
    val albumName = activeResult?.matchedAlbum
    val uriHandler = LocalUriHandler.current

    val mutedColor = contentColor.copy(alpha = 0.35f)
    val metaStyle = DsmusicTheme.typography.labelSmall.copy(
        fontWeight = FontWeight.Normal,
        letterSpacing = 0.3.sp,
        color = mutedColor
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        // Song title
        if (currentSong.title.isNotBlank()) {
            Text(text = currentSong.title, style = metaStyle, maxLines = 1)
        }
        // Artist
        if (currentSong.artist.isNotBlank() &&
            !currentSong.artist.equals("Unknown Artist", ignoreCase = true)
        ) {
            SongArtistWithViews(
                artist = currentSong.artist,
                videoId = currentSong.videoId,
                initialViewCount = currentSong.viewCount,
                style = metaStyle
            )
        }
        // Album (from lyrics provider match)
        if (!albumName.isNullOrBlank()) {
            Text(text = albumName, style = metaStyle, maxLines = 1)
        }
        // Centered attribution for the source that supplied the displayed lyrics.
        if (!providerName.isNullOrBlank()) {
            Text(
                text = "Lyrics provided by $providerName",
                style = metaStyle.copy(
                    fontWeight = FontWeight.Medium,
                    color = contentColor.copy(alpha = 0.58f)
                ),
                maxLines = 1,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
        }
        // Unison requires visible links to both its lyric entry and the contributor.
        val sourceCredit = activeResult?.sourceCreditText
        val sourceCreditUrl = activeResult?.sourceCreditUrl
        if (!sourceCredit.isNullOrBlank()) {
            Text(
                text = sourceCredit,
                style = metaStyle,
                maxLines = 1,
                modifier = if (!sourceCreditUrl.isNullOrBlank()) {
                    Modifier.clickable {
                        runCatching { uriHandler.openUri(sourceCreditUrl) }
                    }
                } else Modifier
            )
        }
        val submitterCredit = activeResult?.sourceSubmitterText
        val submitterUrl = activeResult?.sourceSubmitterUrl
        if (!submitterCredit.isNullOrBlank()) {
            Text(
                text = submitterCredit,
                style = metaStyle,
                maxLines = 1,
                modifier = if (!submitterUrl.isNullOrBlank()) {
                    Modifier.clickable {
                        runCatching { uriHandler.openUri(submitterUrl) }
                    }
                } else Modifier
            )
        }
    }
}
