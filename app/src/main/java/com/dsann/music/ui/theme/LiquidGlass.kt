package com.dsann.music.ui.theme

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawOutline
import androidx.compose.ui.graphics.drawscope.drawLine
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

    // The optional sweep is finite and only reacts to the setting being enabled.
    // With animations off, the static tint and edge remain but there is no animator.
    val sweepProgress by animateFloatAsState(
        targetValue = if (animated) 1f else 0f,
        animationSpec = tween(durationMillis = 680, easing = FastOutSlowInEasing),
        label = "liquid-glass-sweep"
    )

    return this.drawWithCache {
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
        val sweep = if (animated && sweepProgress > 0.001f) {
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
        onDrawWithContent {
            drawContent()
            drawOutline(outline, brush = gloss, alpha = 0.72f)
            if (sweep != null) {
                drawOutline(outline, brush = sweep, alpha = 0.48f * sweepProgress)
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
