package com.dsann.music.ui.theme

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawOutline
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.luminance

/**
 * Legacy-safe Liquid Glass treatment for Android 6+.
 *
 * This is deliberately a layered tint/highlight treatment, not a real-time
 * backdrop blur. It uses cached drawing brushes and never runs a perpetual
 * animation, so the effect has a small, bounded rendering cost.
 */
internal val LocalLiquidGlassEnabled = staticCompositionLocalOf { false }
internal val LocalLiquidGlassAnimations = staticCompositionLocalOf { false }

internal fun liquidGlassTint(color: Color, enabled: Boolean): Color {
    if (!enabled) return color
    val opacity = if (color.luminance() < 0.32f) 0.91f else 0.84f
    return color.copy(alpha = color.alpha * opacity)
}

@Composable
internal fun Modifier.liquidGlassTreatment(
    shape: Shape,
    enabled: Boolean = LocalLiquidGlassEnabled.current,
    animated: Boolean = LocalLiquidGlassAnimations.current
): Modifier {
    if (!enabled) return this

    // Static surfaces do not create an animator or coroutine at all.
    // Larger surfaces get one short sweep on entry, then become completely static.
    val sweep = if (animated) remember { Animatable(0f) } else null
    if (sweep != null) {
        LaunchedEffect(sweep) {
            sweep.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 680, easing = FastOutSlowInEasing)
            )
        }
    }

    return this.drawWithCache {
        // Read animation state inside the draw cache so frames invalidate drawing,
        // not the full composable hierarchy.
        val sweepProgress = sweep?.value ?: 1f
        val outline = shape.createOutline(size, layoutDirection, this)
        val gloss = Brush.verticalGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.15f),
                Color.White.copy(alpha = 0.045f),
                Color.Transparent
            ),
            startY = 0f,
            endY = (size.height * 0.56f).coerceAtLeast(1f)
        )
        val sweepBrush = if (sweepProgress < 1f && sweepProgress > 0.001f) {
            Brush.linearGradient(
                colors = listOf(
                    Color.Transparent,
                    Color.White.copy(alpha = 0.22f),
                    Color.White.copy(alpha = 0.08f),
                    Color.Transparent
                ),
                start = Offset(size.width * (sweepProgress - 0.76f), 0f),
                end = Offset(size.width * (sweepProgress + 0.18f), size.height)
            )
        } else null
        val edgeWidth = 0.85f.dp.toPx()
        val edgeAlpha = if (animated) 0.23f else 0.19f
        onDrawBehind {
            // Keep every highlight behind child text and controls for normal contrast.
            drawOutline(outline, brush = gloss, alpha = 0.72f)
            if (sweepBrush != null) {
                drawOutline(outline, brush = sweepBrush, alpha = 0.48f * sweepProgress)
            }
            drawOutline(
                outline,
                color = Color.White.copy(alpha = edgeAlpha),
                style = Stroke(width = edgeWidth)
            )
            val inset = 10.dp.toPx()
            if (size.width > inset * 2f && size.height > 2f) {
                drawLine(
                    color = Color.White.copy(alpha = 0.14f),
                    start = Offset(inset, 1.dp.toPx()),
                    end = Offset(size.width - inset, 1.dp.toPx()),
                    strokeWidth = 0.7f.dp.toPx()
                )
            }
        }
    }
}
