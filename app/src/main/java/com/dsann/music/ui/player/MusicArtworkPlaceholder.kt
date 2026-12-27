package com.dsann.music.ui.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.dsann.music.R
import com.dsann.music.model.SongItem
import com.dsann.music.ui.theme.Icon

/**
 * A real album-cover-shaped loading state. Its palette is stable per song, so
 * moving through the queue changes the placeholder immediately without ever
 * showing the previous track's cover while the next artwork request is pending.
 */
@Composable
internal fun MusicArtworkPlaceholder(
    song: SongItem,
    modifier: Modifier = Modifier,
    shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(22.dp)
) {
    val palette = remember(song.id, song.title, song.artist) {
        val palettes = listOf(
            listOf(Color(0xFF142A55), Color(0xFF286C9E), Color(0xFF79C4C7)),
            listOf(Color(0xFF3E174F), Color(0xFF874C9D), Color(0xFFE39BAF)),
            listOf(Color(0xFF243F35), Color(0xFF4B8A68), Color(0xFFB6C98A)),
            listOf(Color(0xFF572C21), Color(0xFFB15E3F), Color(0xFFE6B77E)),
            listOf(Color(0xFF20264E), Color(0xFF515DAB), Color(0xFFB1A5E4)),
            listOf(Color(0xFF3D3342), Color(0xFF776B81), Color(0xFFD0B8C8))
        )
        val seed = 31 * song.id.hashCode() + song.title.hashCode() * 7 + song.artist.hashCode()
        palettes[(seed and Int.MAX_VALUE) % palettes.size]
    }

    Box(
        modifier = modifier.clip(shape).background(
            Brush.linearGradient(
                colors = palette,
                start = Offset.Zero,
                end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY)
            )
        ),
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val side = minOf(size.width, size.height)
            val orbitCenter = Offset(size.width * 0.73f, size.height * 0.27f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color.White.copy(alpha = 0.30f), Color.Transparent),
                    center = orbitCenter,
                    radius = side * 0.64f
                ),
                radius = side * 0.64f,
                center = orbitCenter
            )
            listOf(0.30f, 0.43f, 0.56f).forEachIndexed { index, fraction ->
                drawCircle(
                    color = Color.White.copy(alpha = 0.15f - index * 0.025f),
                    radius = side * fraction,
                    center = Offset(size.width * 0.72f, size.height * 0.72f),
                    style = Stroke(width = (side * 0.008f).coerceAtLeast(1f))
                )
            }
            drawRoundRect(
                brush = Brush.linearGradient(
                    colors = listOf(Color.White.copy(alpha = 0.20f), Color.White.copy(alpha = 0.025f))
                ),
                topLeft = Offset(size.width * 0.08f, size.height * 0.12f),
                size = Size(size.width * 0.25f, size.height * 0.50f),
                cornerRadius = CornerRadius(side * 0.10f)
            )
            drawCircle(
                color = Color.White.copy(alpha = 0.42f),
                radius = side * 0.024f,
                center = Offset(size.width * 0.19f, size.height * 0.76f)
            )
            drawCircle(
                color = Color.White.copy(alpha = 0.25f),
                radius = side * 0.015f,
                center = Offset(size.width * 0.32f, size.height * 0.84f)
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize(0.34f)
                .aspectRatio(1f)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_music_note),
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.94f),
                modifier = Modifier.fillMaxSize(0.43f)
            )
        }
    }
}
