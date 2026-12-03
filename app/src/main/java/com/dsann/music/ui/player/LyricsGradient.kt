package com.dsann.music.ui.player

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb

/**
 * Quantune's existing Home Studio lyric palette, with stronger saturation.
 * Hue order and overall lightness are preserved so the gradient stays familiar.
 */
private val lyricsGradientBaseColors = listOf(
    Color(0xFF53F6FF),
    Color(0xFF699DFF),
    Color(0xFFAE7EFF),
    Color(0xFFFF70CD),
    Color(0xFFFFCF7F)
)

internal fun increaseLyricsGradientSaturation(color: Color): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(color.toArgb(), hsv)
    hsv[1] = (hsv[1] * 1.32f).coerceAtMost(1f)
    return Color(android.graphics.Color.HSVToColor(hsv))
}

internal fun lyricsHomeStudioGradientColors(): List<Color> =
    lyricsGradientBaseColors.map(::increaseLyricsGradientSaturation)

internal fun lyricsHomeStudioGradientBrush(
    startX: Float = 0f,
    endX: Float = Float.POSITIVE_INFINITY
): Brush = Brush.horizontalGradient(
    colors = lyricsHomeStudioGradientColors(),
    startX = startX,
    endX = endX
)
