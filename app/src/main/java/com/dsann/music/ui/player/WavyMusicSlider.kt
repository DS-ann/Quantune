package com.dsann.music.ui.player

import android.annotation.SuppressLint
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import com.dsann.music.ui.theme.DsmusicTheme
import com.dsann.music.ui.theme.Slider
import com.dsann.music.ui.theme.SliderDefaults
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import kotlin.math.*
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import kotlin.math.roundToInt

/**
 * A highly optimized, custom Bezier curve wavy slider.
 * Flattens out automatically during user scrub operations to aid tracking visual precision.
 */

@SuppressLint("UnusedBoxWithConstraintsScope")
@Composable
fun WavyMusicSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    onValueChangeFinished: (() -> Unit)? = null,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
    trackHeight: Dp = 4.dp,
    thumbRadius: Dp = 10.dp,
    activeTrackColor: Color = DsmusicTheme.colorScheme.primary,
    inactiveTrackColor: Color = DsmusicTheme.colorScheme.surfaceVariant,
    thumbColor: Color = DsmusicTheme.colorScheme.primary,
    waveAmplitudeWhenPlaying: Dp = 2.5.dp,
    waveLength: Dp = 48.dp,
    waveAnimationDuration: Int = 2200,
    hideInactiveTrackPortion: Boolean = true,
    isPlaying: Boolean = true,
    thumbLineHeightWhenInteracting: Dp = 20.dp,
    thumbStyle: String = "Dot",
    trackStyle: String = "Waveform",
    isWaveEligible: Boolean = true,
    semanticsLabel: String? = null,
    semanticsProgressStep: Float = 0.01f,
    frameTimeNanos: State<Long>? = null,
    liveProgressProvider: (() -> Float)? = null
) {
    val isDragged by interactionSource.collectIsDraggedAsState()
    val isPressed by interactionSource.collectIsPressedAsState()
    // The app's lightweight Slider implementation does not emit interaction events.
    // Track its callbacks directly so live Media3 progress cannot overwrite a user's
    // requested seek position while the finger is moving.
    var isUserScrubbing by remember(interactionSource) { mutableStateOf(false) }
    val isInteracting = isDragged || isPressed || isUserScrubbing

    val thumbInteractionFractionState = animateFloatAsState(
        targetValue = if (isInteracting) 1f else 0f,
        animationSpec = tween(250, easing = FastOutSlowInEasing),
        label = "ThumbInteractionAnim"
    )

    val shouldShowWave = isWaveEligible && isPlaying && !isInteracting
    val localFrameTimeNanos = rememberAppAnimationFrameTimeNanos(
        active = frameTimeNanos == null && shouldShowWave
    )
    val activeFrameTimeNanos = frameTimeNanos ?: localFrameTimeNanos

    val animatedWaveAmplitude by animateDpAsState(
        targetValue = if (shouldShowWave) waveAmplitudeWhenPlaying else 0.dp,
        animationSpec = tween(300, easing = FastOutSlowInEasing),
        label = "WaveAmplitudeAnim"
    )

    val trackHeightPx = with(LocalDensity.current) { trackHeight.toPx() }
    val thumbRadiusPx = with(LocalDensity.current) { thumbRadius.toPx() }
    // Keep the ring outline slim and independent of the track's selected thickness.
    val ringStrokeWidthPx = with(LocalDensity.current) { 1.5.dp.toPx() }
    val waveAmplitudePxInternal = with(LocalDensity.current) { animatedWaveAmplitude.toPx() }
    val waveLengthPx = with(LocalDensity.current) { waveLength.toPx() }
    val waveFrequency = if (waveLengthPx > 0f) ((2 * PI) / waveLengthPx).toFloat() else 0f
    
    val thumbLineHeightPxInternal = with(LocalDensity.current) { thumbLineHeightWhenInteracting.toPx() }
    val thumbGapPx = with(LocalDensity.current) { 4.dp.toPx() }

    val wavePath = remember { Path() }

    val sliderVisualHeight = remember(trackHeight, thumbRadius, thumbLineHeightWhenInteracting) {
        max(trackHeight * 2, max(thumbRadius * 2, thumbLineHeightWhenInteracting) + 8.dp)
    }

    val clampedValue = value.coerceIn(valueRange.start, valueRange.endInclusive)
    val normalizedValue = if (valueRange.endInclusive == valueRange.start) 0f
        else ((clampedValue - valueRange.start) / (valueRange.endInclusive - valueRange.start)).coerceIn(0f, 1f)

    val safeSemanticsStep = semanticsProgressStep.coerceIn(0.005f, 0.25f)
    val semanticNormalizedValue = remember(normalizedValue, safeSemanticsStep) {
        ((normalizedValue / safeSemanticsStep).roundToInt() * safeSemanticsStep).coerceIn(0f, 1f)
    }
    val semanticSliderValue = remember(semanticNormalizedValue, valueRange) {
        valueRange.start + semanticNormalizedValue * (valueRange.endInclusive - valueRange.start)
    }

    BoxWithConstraints(modifier = modifier.clipToBounds()) {
        Slider(
            value = clampedValue,
            onValueChange = { newValue ->
                isUserScrubbing = true
                onValueChange(newValue)
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(sliderVisualHeight)
                .clearAndSetSemantics {
                    if (!semanticsLabel.isNullOrBlank()) {
                        contentDescription = semanticsLabel
                    }
                    progressBarRangeInfo = ProgressBarRangeInfo(
                        current = semanticSliderValue,
                        range = valueRange.start..valueRange.endInclusive,
                        steps = 0
                    )
                    if (enabled) {
                        setProgress { requested ->
                            val coerced = requested.coerceIn(valueRange.start, valueRange.endInclusive)
                            onValueChange(coerced)
                            onValueChangeFinished?.invoke()
                            true
                        }
                    }
                },
            enabled = enabled,
            valueRange = valueRange,
            onValueChangeFinished = {
                onValueChangeFinished?.invoke()
                isUserScrubbing = false
            },
            interactionSource = interactionSource,
            colors = SliderDefaults.colors(
                thumbColor = Color.Transparent,
                activeTrackColor = Color.Transparent,
                inactiveTrackColor = Color.Transparent
            ),
            // Match touch-to-progress mapping to the custom track's inset endpoints.
            touchTrackInset = thumbRadius
        )

        Spacer(
            modifier = Modifier
                .fillMaxWidth()
                .height(sliderVisualHeight)
                .drawWithCache {
                    val canvasWidth = size.width
                    val localCenterY = size.height / 2f
                    val localTrackStart = thumbRadiusPx
                    val localTrackEnd = canvasWidth - thumbRadiusPx
                    val localTrackWidth = (localTrackEnd - localTrackStart).coerceAtLeast(0f)
                    val taperDistancePx = 64.dp.toPx()
                    // The selected scrubber colour is rendered uniformly; do not
                    // fade or tint its leading edge with a second colour.
                    val activeTrackBrush = SolidColor(activeTrackColor)
                    val activeTrackStroke = Stroke(
                        width = trackHeightPx,
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                        miter = 1f
                    )
                    // Build the static inactive segment geometry once per size/style cache.
                    // A single path draw avoids issuing one GPU draw operation per segment.
                    val segmented = trackStyle == "Segmented Block"
                    val segmentWidth = 1.25.dp.toPx()
                    val segmentGap = 0.5.dp.toPx()
                    val segmentStep = segmentWidth + segmentGap
                    val segmentCount = if (segmented && segmentStep > 0f) {
                        floor((localTrackWidth + segmentGap) / segmentStep).toInt().coerceAtLeast(1)
                    } else 0
                    val inactiveSegmentsPath = Path()
                    if (segmented) {
                        val inactiveHeight = 3.dp.toPx().coerceAtMost(trackHeightPx)
                        for (index in 0 until segmentCount) {
                            val left = localTrackStart + index * segmentStep
                            val right = min(left + segmentWidth, localTrackEnd)
                            if (right > left) {
                                inactiveSegmentsPath.addRoundRect(
                                    RoundRect(
                                        left, localCenterY - inactiveHeight / 2f,
                                        right, localCenterY + inactiveHeight / 2f,
                                        CornerRadius(inactiveHeight / 2f)
                                    )
                                )
                            }
                        }
                    }
                    // Reused each frame; only its geometry changes with playback progress.
                    val activeSegmentsPath = Path()

                    onDrawWithContent {
                        // Read the shared frame timestamp in draw, not composition. While
                        // playing, sample Media3 directly for the visible progress line so the
                        // slider moves every selected frame without recomposing its parent.
                        val frameNanos = activeFrameTimeNanos.value
                        val liveProgress = if (
                            isPlaying && !isInteracting && !isUserScrubbing && frameNanos > 0L
                        ) liveProgressProvider?.invoke()?.takeIf { it.isFinite() } else null
                        val renderNormalizedValue = (liveProgress ?: normalizedValue).coerceIn(0f, 1f)
                        val thumbInteractionFraction = thumbInteractionFractionState.value
                        val phasePeriodNanos = waveAnimationDuration.coerceAtLeast(1).toLong() * 1_000_000L
                        val phaseShift = if (shouldShowWave && frameNanos > 0L && waveAnimationDuration > 0) {
                            ((frameNanos % phasePeriodNanos).toDouble() /
                                phasePeriodNanos.toDouble() * (2.0 * PI)).toFloat()
                        } else {
                            0f
                        }
                        val currentProgressPxEndVisual = localTrackStart + localTrackWidth * renderNormalizedValue
                        
                        // 1. Draw the inactive track. Segmented Block uses discrete rounded
                        // cells; all other styles retain the continuous track.
                        if (segmented) {
                            drawPath(inactiveSegmentsPath, color = inactiveTrackColor)
                        } else if (hideInactiveTrackPortion) {
                            if (currentProgressPxEndVisual < localTrackEnd) {
                                drawLine(
                                    color = inactiveTrackColor,
                                    start = Offset(currentProgressPxEndVisual, localCenterY),
                                    end = Offset(localTrackEnd, localCenterY),
                                    strokeWidth = trackHeightPx,
                                    cap = StrokeCap.Round
                                )
                            }
                        } else {
                            drawLine(
                                color = inactiveTrackColor,
                                start = Offset(localTrackStart, localCenterY),
                                end = Offset(localTrackEnd, localCenterY),
                                strokeWidth = trackHeightPx,
                                cap = StrokeCap.Round
                            )
                        }

                        // 2. Draw Active Track (wave, segmented blocks or continuous line).
                        if (renderNormalizedValue > 0f) {
                            val activeTrackVisualEnd = if (segmented) {
                                currentProgressPxEndVisual
                            } else {
                                currentProgressPxEndVisual - (thumbGapPx * thumbInteractionFraction)
                            }

                            if (segmented) {
                                activeSegmentsPath.reset()
                                val progressEnd = activeTrackVisualEnd.coerceIn(localTrackStart, localTrackEnd)
                                val animationSeconds = frameNanos / 1_000_000_000f
                                for (index in 0 until segmentCount) {
                                    val left = localTrackStart + index * segmentStep
                                    val right = min(left + segmentWidth, localTrackEnd)
                                    val filledWidth = (progressEnd - left).coerceIn(0f, (right - left).coerceAtLeast(0f))
                                    if (filledWidth > 0f) {
                                        // Keep the original per-segment animated height profile,
                                        // but batch all rounded cells into one path draw.
                                        val phase = ((index * 37 + index * index * 13 + 7) % 101) / 101f *
                                            (2f * PI.toFloat())
                                        val motion = (
                                            0.58f +
                                                0.27f * sin(animationSeconds * 5.2f + phase) +
                                                0.15f * sin(animationSeconds * 8.1f + phase * 1.73f)
                                            ).coerceIn(0.08f, 1f)
                                        val segmentHeightPx = (2.5f + 7.5f * motion).dp.toPx()
                                            .coerceAtMost(10.dp.toPx())
                                        activeSegmentsPath.addRoundRect(
                                            RoundRect(
                                                left, localCenterY - segmentHeightPx / 2f,
                                                left + filledWidth, localCenterY + segmentHeightPx / 2f,
                                                CornerRadius(min(segmentHeightPx / 2f, filledWidth / 2f))
                                            )
                                        )
                                    }
                                }
                                if (!activeSegmentsPath.isEmpty) {
                                    drawPath(activeSegmentsPath, brush = activeTrackBrush)
                                }
                            } else if (waveAmplitudePxInternal > 0.01f && waveFrequency > 0f) {
                                wavePath.reset()
                                val waveStartDrawX = localTrackStart
                                val waveEndDrawX = activeTrackVisualEnd.coerceAtLeast(waveStartDrawX)
                                if (waveEndDrawX > waveStartDrawX) {
                                    val periodPx = ((2 * PI) / waveFrequency).toFloat()
                                    val samplesPerCycle = 20f
                                    val waveStep = (periodPx / samplesPerCycle)
                                        .coerceAtLeast(1.2f)
                                        .coerceAtMost(trackHeightPx)

                                    fun yAt(x: Float): Float {
                                        val s = sin(waveFrequency * x + phaseShift)
                                        val breath = 1f
                                        // Taper active wave smoothly from the very start of the track
                                        val taper = ((x - waveStartDrawX) / taperDistancePx).coerceIn(0f, 1f)
                                        val finalAmplitude = waveAmplitudePxInternal * breath * taper

                                        return (localCenterY + finalAmplitude * s)
                                            .coerceIn(
                                                localCenterY - finalAmplitude - trackHeightPx / 2f,
                                                localCenterY + finalAmplitude + trackHeightPx / 2f
                                            )
                                    }

                                    var prevX = waveStartDrawX
                                    var prevY = yAt(prevX)
                                    wavePath.moveTo(prevX, prevY)

                                    var x = prevX + waveStep
                                    while (x < waveEndDrawX) {
                                        val y = yAt(x)
                                        val mX = (prevX + x) * 0.5f
                                        val mY = (prevY + y) * 0.5f
                                        wavePath.quadraticTo(prevX, prevY, mX, mY)
                                        prevX = x
                                        prevY = y
                                        x += waveStep
                                    }
                                    val endY = yAt(waveEndDrawX)
                                    wavePath.quadraticTo(prevX, prevY, waveEndDrawX, endY)

                                    drawPath(
                                        path = wavePath,
                                        brush = activeTrackBrush,
                                        style = activeTrackStroke
                                    )
                                }
                            } else {
                                if (activeTrackVisualEnd > localTrackStart) {
                                    drawLine(
                                        brush = activeTrackBrush,
                                        start = Offset(localTrackStart, localCenterY),
                                        end = Offset(activeTrackVisualEnd, localCenterY),
                                        strokeWidth = trackHeightPx,
                                        cap = StrokeCap.Round
                                    )
                                }
                            }
                        }

                        // 3. Draw Sleek Hollow Halo Ring / Capsule-morphing Thumb
                        val currentThumbCenterX = localTrackStart + localTrackWidth * renderNormalizedValue
                        
                        fun fastLerp(start: Float, stop: Float, fraction: Float): Float {
                            return start + (stop - start) * fraction
                        }

                        val thumbCurrentWidthPx = fastLerp(thumbRadiusPx * 2f, trackHeightPx * 1.2f, thumbInteractionFraction)
                        val thumbCurrentHeightPx = fastLerp(thumbRadiusPx * 2f, thumbLineHeightPxInternal, thumbInteractionFraction)

                        // Segmented Block has no progress marker by design. The Slider
                        // underneath remains interactive for seeking.
                        if (!segmented) when (thumbStyle) {
                            "None" -> Unit
                            "Ring" -> drawCircle(
                                color = thumbColor,
                                radius = (thumbRadiusPx - ringStrokeWidthPx / 2f).coerceAtLeast(1f),
                                center = Offset(currentThumbCenterX, localCenterY),
                                style = Stroke(width = ringStrokeWidthPx)
                            )
                            "Line" -> drawRoundRect(
                                color = thumbColor,
                                topLeft = Offset(
                                    currentThumbCenterX - (trackHeightPx * 1.5f) / 2f,
                                    localCenterY - thumbLineHeightPxInternal / 2f
                                ),
                                size = Size(trackHeightPx * 1.5f, thumbLineHeightPxInternal),
                                cornerRadius = CornerRadius(trackHeightPx)
                            )
                            "Dot" -> drawCircle(
                                color = thumbColor,
                                radius = thumbRadiusPx,
                                center = Offset(currentThumbCenterX, localCenterY)
                            )
                            else -> drawCircle(
                                color = thumbColor,
                                radius = thumbRadiusPx,
                                center = Offset(currentThumbCenterX, localCenterY)
                            )
                        }
                    }
                }
        )
    }
}
