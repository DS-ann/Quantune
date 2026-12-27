package com.dsann.music.ui.theme

import android.os.Build
import android.view.ViewGroup
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.matchParentSize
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
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.viewinterop.AndroidView
import eightbitlab.com.blurview.BlurView

/**
 * Liquid Glass is a real backdrop blur on Android 12+ (RenderEffect via BlurView).
 * Android 6–11 use the same translucent tint, multi-stop frost and specular edges
 * drawn in Compose, so old devices get a compatible faux-glass surface.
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

/**
 * Backdrop layer for large, meaningful surfaces. The live blur is deliberately
 * limited to cards, sheets and docks; repeated song rows retain the lightweight
 * Compose treatment to avoid creating a native blur view for every list item.
 */
@Composable
internal fun LiquidGlassBackdrop(
    modifier: Modifier = Modifier,
    shape: Shape,
    color: Color = DsmusicTheme.colorScheme.surfaceContainer,
    accentColor: Color = DsmusicTheme.colorScheme.primary,
    blurRadius: Float = 24f
) {
    val enabled = LocalLiquidGlassEnabled.current
    val hostView = LocalView.current
    val rootView = remember(hostView) {
        val decorRoot = hostView.rootView as? ViewGroup
        (decorRoot?.findViewById(android.R.id.content) as? ViewGroup) ?: decorRoot
    }
    val useNativeBlur = enabled &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
        rootView != null

    if (useNativeBlur) {
        val darkSurface = color.luminance() < 0.34f
        val overlayColor = color.copy(alpha = if (darkSurface) 0.46f else 0.58f).toArgb()
        Box(modifier = modifier.clip(shape)) {
            AndroidView(
                modifier = Modifier.matchParentSize(),
                factory = { androidContext ->
                    BlurView(androidContext).apply {
                        setBackgroundColor(android.graphics.Color.TRANSPARENT)
                        rootView?.let { root ->
                            setupWith(root)
                                .setBlurRadius(blurRadius)
                                .setOverlayColor(overlayColor)
                        }
                    }
                },
                update = { blurView ->
                    blurView.setBlurRadius(blurRadius)
                    blurView.setOverlayColor(overlayColor)
                }
            )
            // Keep the reflective rim and soft specular highlight above the blurred pixels.
            Box(
                modifier = Modifier.matchParentSize().liquidGlassTreatment(
                    shape = shape,
                    enabled = true,
                    animated = false,
                    baseColor = color,
                    accentColor = accentColor
                )
            )
        }
    } else {
        // Android 6–11: no live backdrop capture. Use a layered frost, glow and edge treatment.
        Box(
            modifier = modifier
                .clip(shape)
                .background(if (enabled) liquidGlassTint(color, true) else color)
                .then(
                    if (enabled) {
                        Modifier.liquidGlassTreatment(
                            shape = shape,
                            enabled = true,
                            animated = false,
                            baseColor = color,
                            accentColor = accentColor
                        )
                    } else Modifier
                )
        )
    }
}
