package com.dsann.music.ui.theme

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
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
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.luminance

/**
 * Android 6+ Liquid Glass. This uses layered frost, specular light and an
 * accent edge; it intentionally avoids RenderEffect and live backdrop blur.
 */
internal val LocalLiquidGlassEnabled = staticCompositionLocalOf { false }
internal val LocalLiquidGlassAnimations = staticCompositionLocalOf { false }

internal fun liquidGlassTint(color: Color, enabled: Boolean): Color {
    if (!enabled) return color
    // Let a meaningful amount of the surface behind show through.
    return color.copy(alpha = color.alpha * 0.78f)
}

@Composable
internal fun Modifier.liquidGlassTreatment(
    shape: Shape,
    enabled: Boolean = LocalLiquidGlassEnabled.current,
    animated: Boolean = LocalLiquidGlassAnimations.current,
    baseColor: Color = DsmusicTheme.colorScheme.surfaceContainer,
    accentColor: Color = DsmusicTheme.colorScheme.primary
): Modifier {
    if (!enabled) return this

    // Only opted-in larger surfaces allocate an animation. Static rows/chips
    // use the same lighting but do not create a coroutine.
    val sweep = if (animated) remember { Animatable(0f) } else null
    if (sweep != null) {
        LaunchedEffect(sweep) {
            sweep.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 760, easing = FastOutSlowInEasing)
            )
        }
    }

    return this.drawWithCache {
        // Observing the Animatable here invalidates only the drawing layer.
        val sweepProgress = sweep?.value ?: 1f
        val darkSurface = baseColor.luminance() < 0.34f
        val frostBrush = Brush.verticalGradient(
            colorStops = arrayOf(
                0f to Color.White.copy(alpha = if (darkSurface) 0.24f else 0.50f),
                0.10f to Color.White.copy(alpha = if (darkSurface) 0.13f else 0.27f),
                0.42f to accentColor.copy(alpha = if (darkSurface) 0.13f else 0.10f),
                0.78f to accentColor.copy(alpha = 0.055f),
                1f to Color.Transparent
            ),
            startY = 0f,
            endY = size.height.coerceAtLeast(1f)
        )
        val sweepBrush = if (sweepProgress < 1f && sweepProgress > 0.001f) {
            Brush.linearGradient(
                colors = listOf(
                    Color.Transparent,
                    Color.White.copy(alpha = 0.78f),
                    Color.White.copy(alpha = 0.18f),
                    Color.Transparent
                ),
                start = Offset(size.width * (sweepProgress - 0.82f), 0f),
                end = Offset(size.width * (sweepProgress + 0.16f), size.height)
            )
        } else null
        val outline = shape.createOutline(size, layoutDirection, this)
        val edgeWidth = 1.15f.dp.toPx()
        val inset = 12.dp.toPx()
        onDrawBehind {
            // The frosted tint and reflections are drawn behind all labels/icons.
            drawOutline(outline, brush = frostBrush)
            if (sweepBrush != null) {
                drawOutline(outline, brush = sweepBrush, alpha = 0.72f)
            }
            drawOutline(
                outline,
                color = Color.White.copy(alpha = if (darkSurface) 0.48f else 0.76f),
                style = Stroke(width = edgeWidth)
            )
            drawOutline(
                outline,
                color = accentColor.copy(alpha = if (darkSurface) 0.34f else 0.26f),
                style = Stroke(width = 0.65f.dp.toPx())
            )
            if (size.width > inset * 2f && size.height > 2f) {
                drawLine(
                    color = Color.White.copy(alpha = if (darkSurface) 0.68f else 0.92f),
                    start = Offset(inset, 1.dp.toPx()),
                    end = Offset(size.width - inset, 1.dp.toPx()),
                    strokeWidth = 1.15f.dp.toPx()
                )
                drawLine(
                    color = accentColor.copy(alpha = 0.34f),
                    start = Offset(inset * 1.4f, size.height - 1.1f.dp.toPx()),
                    end = Offset(size.width - inset * 1.4f, size.height - 1.1f.dp.toPx()),
                    strokeWidth = 0.8f.dp.toPx()
                )
            }
        }
    }
}
