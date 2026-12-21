package com.dsann.quantune.windows

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*
import com.dsann.music.data.lyrics.LineSyncedLyricTimeline
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import javax.imageio.ImageIO
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.swing.JFileChooser
import javax.swing.filechooser.FileNameExtensionFilter
import kotlin.math.pow

private val desktopSessionButtonNames = linkedMapOf(
    "like" to "Like",
    "shuffle" to "Shuffle",
    "repeat" to "Repeat",
    "dislike" to "Not for me",
    "back10" to "Back 10 seconds",
    "ahead30" to "Forward 30 seconds"
)

private val desktopPlayerButtonNames = linkedMapOf(
    "lyrics" to "Floating lyrics",
    "plain_lyrics" to "Lyrics",
    "video" to "Video",
    "queue" to "Up next",
    "share" to "Share",
    "download" to "Download",
    "like" to "Like",
    "dislike" to "Not for me",
    "sleep" to "Sleep timer",
    "shuffle" to "Shuffle",
    "listen_together" to "Listen Together",
    "repeat" to "Repeat",
    "visualizer" to "Visualizer"
)

@Composable
private fun OrderedActionSettings(
    title: String,
    description: String,
    selected: List<String>,
    names: Map<String, String>,
    minimum: Int,
    maximum: Int,
    fixed: Set<String> = emptySet(),
    onSelectionChanged: (List<String>) -> Unit,
    onMove: (Int, Int) -> Unit,
    onRestoreDefaults: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Text(description, fontSize = 11.sp, lineHeight = 15.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
        Text("Selected · in display order", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        selected.filter { it in names }.forEachIndexed { index, key ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = true,
                    onCheckedChange = { enabled ->
                        if (!enabled && key !in fixed && selected.size > minimum) onSelectionChanged(selected - key)
                    },
                    enabled = key !in fixed && selected.size > minimum
                )
                Text(names[key] ?: key, Modifier.weight(1f), fontSize = 12.sp)
                TextButton(onClick = { onMove(index, index - 1) }, enabled = index > 0) { Text("↑") }
                TextButton(onClick = { onMove(index, index + 1) }, enabled = index < selected.lastIndex) { Text("↓") }
            }
        }
        val available = names.filterKeys { it !in selected }
        if (available.isNotEmpty()) {
            Text("Available actions", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
            available.forEach { (key, label) ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = false,
                        enabled = selected.size < maximum,
                        onCheckedChange = { enabled ->
                            if (enabled && selected.size < maximum) onSelectionChanged(selected + key)
                        }
                    )
                    Text(label, Modifier.weight(1f), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f))
                }
            }
        }
        Text(selected.size.toString() + "/" + maximum + " selected", fontSize = 10.sp, color = MaterialTheme.colorScheme.primary)
        TextButton(onClick = onRestoreDefaults) { Text("Restore default order") }
    }
}


private val desktopSquareArtworkShape = androidx.compose.foundation.shape.GenericShape { size, _ ->
    moveTo(0f, 0f)
    lineTo(size.width, 0f)
    lineTo(size.width, size.height)
    lineTo(0f, size.height)
    close()
}

private val desktopSquircleArtworkShape = androidx.compose.foundation.shape.GenericShape { size, _ ->
    val centreX = size.width / 2f
    val centreY = size.height / 2f
    val steps = 64
    for (index in 0 until steps) {
        val angle = 2.0 * Math.PI * index / steps
        val x = kotlin.math.cos(angle)
        val y = kotlin.math.sin(angle)
        val px = centreX + centreX * kotlin.math.sign(x).toFloat() * kotlin.math.abs(x).pow(0.5).toFloat()
        val py = centreY + centreY * kotlin.math.sign(y).toFloat() * kotlin.math.abs(y).pow(0.5).toFloat()
        if (index == 0) moveTo(px, py) else lineTo(px, py)
    }
    close()
}

private fun desktopScallopedArtworkShape(lobes: Int, depth: Float) =
    androidx.compose.foundation.shape.GenericShape { size, _ ->
        val centreX = size.width / 2f
        val centreY = size.height / 2f
        val steps = lobes * 16
        for (index in 0 until steps) {
            val angle = 2.0 * Math.PI * index / steps
            val radius = 1f - depth + depth * kotlin.math.cos(lobes * angle).toFloat()
            val x = centreX + centreX * radius * kotlin.math.cos(angle).toFloat()
            val y = centreY + centreY * radius * kotlin.math.sin(angle).toFloat()
            if (index == 0) moveTo(x, y) else lineTo(x, y)
        }
        close()
    }

private val desktopFlowerArtworkShape = desktopScallopedArtworkShape(lobes = 8, depth = 0.11f)
private val desktopCookieArtworkShape = desktopScallopedArtworkShape(lobes = 12, depth = 0.045f)

private val desktopArchArtworkShape = androidx.compose.foundation.shape.GenericShape { size, _ ->
    val width = size.width
    val height = size.height
    val radius = width / 2f
    moveTo(0f, height)
    lineTo(0f, radius)
    cubicTo(0f, radius * 0.45f, radius * 0.45f, 0f, radius, 0f)
    cubicTo(radius * 1.55f, 0f, width, radius * 0.45f, width, radius)
    lineTo(width, height)
    close()
}

private val desktopSlantedArtworkShape = androidx.compose.foundation.shape.GenericShape { size, _ ->
    val lean = size.width * 0.10f
    moveTo(lean, 0f)
    lineTo(size.width, 0f)
    lineTo(size.width - lean, size.height)
    lineTo(0f, size.height)
    close()
}

private fun desktopArtworkShape(name: String, rounded: Dp = 24.dp): Shape = when (name) {
    "Square" -> desktopSquareArtworkShape
    "Circle" -> androidx.compose.foundation.shape.CircleShape
    "Squircle" -> desktopSquircleArtworkShape
    "Flower" -> desktopFlowerArtworkShape
    "Cookie" -> desktopCookieArtworkShape
    "Arch" -> desktopArchArtworkShape
    "Slanted" -> desktopSlantedArtworkShape
    else -> RoundedCornerShape(rounded)
}

private val Accent = Color(0xFFB69BFF)
private val AccentDeep = Color(0xFF8D6AE6)

private object DesktopBuildMetadata {
    val version: String by lazy {
        runCatching {
            val properties = java.util.Properties()
            DesktopBuildMetadata::class.java.getResourceAsStream("/quantune-version.properties")?.use { stream ->
                properties.load(stream)
            }
            properties.getProperty("VERSION_NAME")?.trim()?.takeIf { it.isNotEmpty() } ?: "Windows"
        }.getOrDefault("Windows")
    }
}

private val LocalDesktopContentGutter = compositionLocalOf { 28.dp }
private val desktopGestureActionLabels = listOf(
    "NEXT" to "Next song",
    "PREVIOUS" to "Previous song",
    "SEEK_BACK" to "Back 10 s",
    "SEEK_AHEAD" to "Ahead 10 s",
    "SEEK_SIDES" to "Seek by side",
    "PLAY_PAUSE" to "Play / pause",
    "LIKE" to "Like",
    "QUEUE" to "Up next",
    "LYRICS" to "Lyrics",
    "VIDEO" to "Video",
    "STOP" to "Close player",
    "OPEN" to "Open the player",
    "NONE" to "Nothing"
)

private fun desktopGestureLabel(action: String): String =
    desktopGestureActionLabels.firstOrNull { it.first == action }?.second ?: "Nothing"

private fun desktopGestureOptions(mini: Boolean = false, doubleTap: Boolean = false): List<String> =
    desktopGestureActionLabels.filter { (id, _) ->
        when (id) {
            "SEEK_SIDES" -> doubleTap
            "STOP", "OPEN" -> mini
            "LYRICS", "VIDEO" -> !mini
            else -> true
        }
    }.map { it.second }

private fun desktopGestureId(label: String): String =
    desktopGestureActionLabels.firstOrNull { it.second == label }?.first ?: "NONE"

private fun Modifier.desktopCoverGestures(player: DesktopPlayer): Modifier = pointerInput(
    player.currentTrack?.identity,
    player.coverSwipeUpAction,
    player.coverSwipeLeftAction,
    player.coverSwipeRightAction,
    player.coverDoubleTapLeftAction,
    player.coverDoubleTapRightAction,
    player.coverLongPressAction,
    player.doubleTapSeekSeconds
) {
    var lastTapUpTime = 0L
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = true)
        val startNanos = System.nanoTime()
        var total = Offset.Zero
        var moved = false
        var longTriggered = false
        var up: androidx.compose.ui.input.pointer.PointerInputChange? = null

        while (up == null) {
            val elapsedMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(0L)
            val remainingMs = (viewConfiguration.longPressTimeoutMillis.toLong() - elapsedMs).coerceAtLeast(1L)
            val event = if (!moved && !longTriggered) {
                withTimeoutOrNull(remainingMs) { awaitPointerEvent() }
            } else {
                awaitPointerEvent()
            }
            if (event == null) {
                if (!moved && !longTriggered) {
                    longTriggered = true
                    player.performConfiguredGesture(player.coverLongPressAction)
                }
                continue
            }
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            total = change.position - down.position
            if (total.getDistance() > viewConfiguration.touchSlop) {
                moved = true
                lastTapUpTime = 0L
                }
            if (!change.pressed) up = change
        }

        if (moved) {
            when {
                total.y < -viewConfiguration.touchSlop -> player.performConfiguredGesture(player.coverSwipeUpAction)
                total.y > viewConfiguration.touchSlop -> player.closeFullPlayer()
                total.x < -viewConfiguration.touchSlop -> player.performConfiguredGesture(player.coverSwipeLeftAction)
                total.x > viewConfiguration.touchSlop -> player.performConfiguredGesture(player.coverSwipeRightAction)
            }
        } else if (!longTriggered && up != null) {
            val secondTap = lastTapUpTime > 0L &&
                (up!!.uptimeMillis - lastTapUpTime) <= viewConfiguration.doubleTapTimeoutMillis
            if (secondTap) {
                val leftSide = down.position.x < size.width / 2f
                player.performConfiguredGesture(
                    if (leftSide) player.coverDoubleTapLeftAction else player.coverDoubleTapRightAction,
                    direction = if (leftSide) -1 else 1
                )
                lastTapUpTime = 0L
            } else {
                lastTapUpTime = up!!.uptimeMillis
            }
        } else {
            lastTapUpTime = 0L
        }
    }
}

private fun Modifier.desktopMiniPlayerGestures(player: DesktopPlayer): Modifier = pointerInput(
    player.miniSwipeLeftAction,
    player.miniSwipeRightAction,
    player.miniSwipeDownAction
) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = true)
        var total = Offset.Zero
        var up: androidx.compose.ui.input.pointer.PointerInputChange? = null
        while (up == null) {
            val event = awaitPointerEvent()
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            total = change.position - down.position
            if (total.getDistance() > viewConfiguration.touchSlop) Unit
            if (!change.pressed) up = change
        }
        if (total.getDistance() > viewConfiguration.touchSlop) {
            when {
                total.y > viewConfiguration.touchSlop -> player.performConfiguredGesture(player.miniSwipeDownAction)
                total.x < -viewConfiguration.touchSlop -> player.performConfiguredGesture(player.miniSwipeLeftAction)
                total.x > viewConfiguration.touchSlop -> player.performConfiguredGesture(player.miniSwipeRightAction)
            }
        }
    }
}

private val LocalDesktopCornerStyle = compositionLocalOf { "Soft" }

enum class DesktopPage(val title: String, val glyph: String) {
    EXPLORE("Explore", "⌂"),
    SEARCH("Search", "⌕"),
    LIBRARY("Library", "▦"),
    LOCAL_MUSIC("Local Music", "♫"),
    PLAYER("Now Playing", "♪"),
    QUEUE("Queue", "≡"),
    LYRICS("Lyrics", "♪"),
    PLAYLISTS("Playlists", "▦"),
    LIKED("Device favourites", "♥"),
    ONLINE_LIKED("YouTube Music likes", "♥"),
    RECAP("Listening Recap", "▤"),
    HISTORY("Listening history", "◷"),
    DOWNLOADS("Downloads", "↓"),
    PLAYLIST_DETAIL("Playlist", "♫"),
    RECOGNITION("Song recognition", "⌕"),
    LISTEN_TOGETHER("Listen Together", "↔"),
    SETTINGS("Settings", "⚙")
}

fun main() = application {
    val player = remember { DesktopPlayer() }
    val roomClient = remember { DesktopListenTogetherClient() }
    val mainVisible = remember { mutableStateOf(true) }
    val trayAvailable = remember { mutableStateOf(false) }
    val windowState = rememberWindowState(size = DpSize(1440.dp, 920.dp))
    val integration = remember(player) {
        WindowsPlatformIntegration(
            player = player,
            showMainWindow = {
                player.isHiddenToTray = false
                mainVisible.value = true
            },
            exitApplication = { exitApplication() }
        )
    }

    LaunchedEffect(DesktopAccountSession.sessionVersion) {
        if (!DesktopAccountSession.isConnected) {
            player.clearYouTubeMusicLibraryData()
        } else {
            player.loadYouTubeMusicHistory()
        }
    }

    DisposableEffect(player, integration, roomClient) {
        player.onTrackChanged = integration::notifyTrackChanged
        player.onRoomTrackChanged = { track ->
            if (roomClient.role == "HOST") {
                val includeLocal = roomClient.isLocalRoom
                val shared = player.toSharedRoomTrack(track, includeLocalFiles = includeLocal)
                if (shared != null) {
                    roomClient.sendTrackChange(
                        shared,
                        player.positionMs,
                        player.upcomingSharedRoomQueue(includeLocalFiles = includeLocal)
                    )
                } else {
                    player.errorMessage = "This track could not be shared in the current room."
                }
            }
        }
        player.onRoomPlaybackChanged = { playing, position ->
            when (roomClient.role) {
                "HOST" -> player.currentTrack?.let {
                    player.toSharedRoomTrack(it, includeLocalFiles = roomClient.isLocalRoom)
                }?.let { shared ->
                    roomClient.sendHostPlayback(playing, shared, position)
                }
                "GUEST" -> roomClient.sendGuestPlaybackControl(playing, position)
            }
        }
        player.onRoomSeek = { position ->
            if (roomClient.role == "HOST") {
                player.currentTrack?.let {
                    player.toSharedRoomTrack(it, includeLocalFiles = roomClient.isLocalRoom)
                }?.let { shared ->
                    roomClient.sendHostSeek(shared, position)
                }
            }
        }
        player.onRoomQueueChanged = {
            if (roomClient.role == "HOST") {
                roomClient.sendHostQueue(
                    player.upcomingSharedRoomQueue(includeLocalFiles = roomClient.isLocalRoom)
                )
            }
        }
        roomClient.onLocalPlaybackControl = { shouldPlay ->
            if (player.isPlaying != shouldPlay) player.togglePlayPause()
        }
        trayAvailable.value = integration.install()
        onDispose {
            player.onTrackChanged = null
            player.onRoomTrackChanged = null
            player.onRoomPlaybackChanged = null
            player.onRoomSeek = null
            player.onRoomQueueChanged = null
            roomClient.onLocalPlaybackControl = null
            integration.close()
            roomClient.close()
            player.close()
        }
    }

    Window(
        visible = mainVisible.value,
        onCloseRequest = {
            if (trayAvailable.value) {
                player.isHiddenToTray = true
                mainVisible.value = false
            } else {
                exitApplication()
            }
        },
        title = "Quantune",
        icon = painterResource("quantune-logo.png"),
        state = windowState,
        resizable = true
    ) {
        MaterialTheme(colorScheme = desktopColorScheme(player)) {
            QuantuneApp(player, roomClient)
        }
    }

    if (player.showMiniPlayerWindow) {
        Window(
            onCloseRequest = { player.showMiniPlayerWindow = false },
            title = "Quantune Mini Player",
            icon = painterResource("quantune-logo.png"),
            alwaysOnTop = true,
            resizable = false,
            state = rememberWindowState(size = DpSize(510.dp, 150.dp))
        ) {
            MaterialTheme(colorScheme = desktopColorScheme(player)) {
                FloatingMiniPlayer(player)
            }
        }
    }

    if (player.showLyricsOverlay) {
        Window(
            onCloseRequest = { player.showLyricsOverlay = false },
            title = "Quantune Floating Lyrics",
            icon = painterResource("quantune-logo.png"),
            alwaysOnTop = true,
            resizable = true,
            state = rememberWindowState(size = DpSize(500.dp, 560.dp))
        ) {
            MaterialTheme(colorScheme = desktopColorScheme(player)) {
                FloatingLyricsWindow(player)
            }
        }
    }
}

private fun desktopHexColor(value: String, fallback: Color): Color = runCatching {
    val cleaned = value.trim().removePrefix("#")
    require(cleaned.matches(Regex("[0-9A-Fa-f]{6}")))
    Color(0xFF000000L or cleaned.toLong(16))
}.getOrDefault(fallback)

private fun desktopAccent(player: DesktopPlayer): Color {
    if (player.dynamicAlbumTheme && player.dynamicAlbumAccentArgb != 0) return Color(player.dynamicAlbumAccentArgb)
    return when (player.appearancePreset) {
    "Ocean" -> Color(0xFF579BFF)
    "Violet" -> Color(0xFF9B83FF)
    "Emerald" -> Color(0xFF43B987)
    "Amber" -> Color(0xFFD7A13E)
    "Rose" -> Color(0xFFE279A0)
    "Monochrome" -> Color(0xFF9B9BA5)
    "Crimson" -> Color(0xFFE05B69)
    "Teal" -> Color(0xFF31ADA9)
    "Cyan" -> Color(0xFF37B9D5)
    "Indigo" -> Color(0xFF7582E8)
    "Lime" -> Color(0xFF9DBE43)
    "Graphite" -> Color(0xFF828A9B)
    "Custom" -> desktopHexColor(player.customAccentColor, AccentDeep)
    else -> AccentDeep
    }
}

private fun desktopColorScheme(player: DesktopPlayer): ColorScheme {
    val accent = desktopAccent(player)
    val background = when {
        player.isDark && player.amoledBlack -> Color.Black
        player.isDark -> Color(0xFF111015)
        else -> Color(0xFFF7F5FA)
    }
    val surface = when {
        player.isDark && player.amoledBlack -> Color(0xFF080808)
        player.isDark -> Color(0xFF19171F)
        else -> Color.White
    }
    val surfaceVariant = when {
        player.isDark && player.amoledBlack -> Color(0xFF151515)
        player.isDark -> Color(0xFF25222D)
        else -> Color(0xFFEDE9F4)
    }
    return if (player.isDark) {
        darkColorScheme(
            primary = accent,
            onPrimary = Color(0xFF17131F),
            secondary = accent.copy(alpha = 0.82f),
            background = background,
            surface = surface,
            surfaceVariant = surfaceVariant,
            onBackground = Color(0xFFF4F0FA),
            onSurface = Color(0xFFF4F0FA)
        )
    } else {
        lightColorScheme(
            primary = accent,
            onPrimary = Color.White,
            secondary = accent.copy(alpha = 0.9f),
            background = background,
            surface = surface,
            surfaceVariant = surfaceVariant,
            onBackground = Color(0xFF211D2A),
            onSurface = Color(0xFF211D2A)
        )
    }
}

@Composable
private fun desktopRoundedShape(radius: Dp = 18.dp): RoundedCornerShape = when (LocalDesktopCornerStyle.current) {
    "Tight" -> RoundedCornerShape(radius * 0.55f)
    "Round" -> RoundedCornerShape(radius * 1.55f)
    else -> RoundedCornerShape(radius)
}

@Composable
private fun desktopFontFamily(name: String): FontFamily = when (name) {
    "Cursive" -> FontFamily.Cursive
    "Sans" -> FontFamily.SansSerif
    "Serif" -> FontFamily.Serif
    "Monospace" -> FontFamily.Monospace
    else -> FontFamily.Default
}

@Composable
private fun QuantuneApp(player: DesktopPlayer, roomClient: DesktopListenTogetherClient) {
    LaunchedEffect(roomClient.role, roomClient.isInRoom) {
        player.isRoomGuest = roomClient.isInRoom && roomClient.role == "GUEST"
    }
    LaunchedEffect(roomClient.localRoomHostAddress) {
        player.setLocalRoomExpectedHostAddress(roomClient.localRoomHostAddress)
    }
    LaunchedEffect(roomClient.remotePlayback?.sequence, roomClient.role) {
        val remote = roomClient.remotePlayback
        if (roomClient.role == "GUEST" && remote != null) {
            player.applyRemoteRoomPlayback(remote)
        }
    }
    val currentDensity = LocalDensity.current
    val configuredFontScale = (currentDensity.fontScale * player.uiFontScale).coerceIn(0.75f, 1.6f)
    val configuredLetterSpacing = when (player.uiLetterSpacing) {
        "Tight" -> (-0.2f).sp
        "Wide" -> 0.4f.sp
        else -> 0.sp
    }
    CompositionLocalProvider(
        LocalDensity provides androidx.compose.ui.unit.Density(currentDensity.density, configuredFontScale),
        LocalTextStyle provides LocalTextStyle.current.copy(
            fontFamily = desktopFontFamily(player.uiFontFamily),
            letterSpacing = configuredLetterSpacing,
            fontWeight = when (player.uiFontWeight) {
                "Lighter" -> FontWeight.Light
                "Bolder" -> FontWeight.SemiBold
                else -> FontWeight.Normal
            }
        ),
        LocalDesktopCornerStyle provides player.uiCornerStyle
    ) {
    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        val contentWindowWidth = maxWidth
        val compactNavigation = true
        val compactPlayer = contentWindowWidth < 980.dp
        Row(Modifier.fillMaxSize()) {
        if (player.page != DesktopPage.PLAYER) Sidebar(player, compactNavigation)
        Column(Modifier.weight(1f).fillMaxHeight()) {
            if (player.page != DesktopPage.PLAYER) TopBar(player, compactNavigation)
            Box(Modifier.weight(1f).fillMaxWidth()) {
                CompositionLocalProvider(
                    LocalDesktopContentGutter provides when (player.uiDensity) {
                        "Compact" -> if (contentWindowWidth < 920.dp) 10.dp else if (contentWindowWidth < 1200.dp) 16.dp else 22.dp
                        "Large" -> if (contentWindowWidth < 920.dp) 18.dp else if (contentWindowWidth < 1200.dp) 25.dp else 34.dp
                        else -> if (contentWindowWidth < 920.dp) 14.dp else if (contentWindowWidth < 1200.dp) 20.dp else 28.dp
                    }
                ) {
                    Crossfade(
                        targetState = player.page,
                        animationSpec = tween(
                            durationMillis = (220f / player.pageTransitionSpeed.coerceIn(0.5f, 1.5f)).toInt(),
                            easing = FastOutSlowInEasing
                        ),
                        label = "quantune-page-transition"
                    ) { destination ->
                        when (destination) {
                        DesktopPage.EXPLORE -> ExplorePage(player)
                        DesktopPage.SEARCH -> SearchPage(player)
                        DesktopPage.LIBRARY -> LibraryHomePage(player)
                        DesktopPage.LOCAL_MUSIC -> LibraryPage(player)
                        DesktopPage.PLAYER -> FullPlayerPage(player)
                        DesktopPage.QUEUE -> QueuePage(player)
                        DesktopPage.LYRICS -> LyricsPage(player)
                        DesktopPage.PLAYLISTS -> PlaylistsPage(player)
                        DesktopPage.LIKED -> TrackCollectionPage(player, "Device favourites", player.tracksForPaths(player.likedPaths))
                        DesktopPage.ONLINE_LIKED -> OnlineLikedSongsPage(player)
                        DesktopPage.RECAP -> RecapPage(player)
                        DesktopPage.HISTORY -> TrackCollectionPage(
                            player,
                            "Listening history",
                            (player.youtubeAccountHistory.toList() + player.tracksForPaths(player.historyPaths))
                                .distinctBy { it.identity }
                        )
                        DesktopPage.DOWNLOADS -> DownloadsPage(player)
                        DesktopPage.PLAYLIST_DETAIL -> PlaylistDetailPage(player)
                        DesktopPage.RECOGNITION -> SongRecognitionPage(player)
                        DesktopPage.LISTEN_TOGETHER -> ListenTogetherPage(player, roomClient)
                        DesktopPage.SETTINGS -> SettingsPage(player)
                        }
                    }
                }
            }
            if (player.page != DesktopPage.PLAYER) MiniPlayer(player, compactPlayer)
        }
        }
    }
    }
    if (player.errorMessage != null) {
        AlertDialog(
            onDismissRequest = { player.errorMessage = null },
            title = { Text("Quantune") },
            text = { Text(player.errorMessage.orEmpty()) },
            confirmButton = {
                TextButton(onClick = { player.errorMessage = null }) { Text("OK") }
            }
        )
    }
}

@Composable
private fun Sidebar(player: DesktopPlayer, compact: Boolean) {
    Column(
        Modifier.width(if (compact) 76.dp else 244.dp).fillMaxHeight()
            .background(
                when (player.navBarStyle) {
                    "Minimal" -> Color.Transparent
                    "Docked" -> MaterialTheme.colorScheme.surface
                    else -> MaterialTheme.colorScheme.surface.copy(alpha = 0.96f)
                }
            )
            .then(if (compact) Modifier.verticalScroll(rememberScrollState()) else Modifier)
            .padding(horizontal = if (compact) 8.dp else 16.dp, vertical = if (compact) 14.dp else 22.dp)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(
                start = if (compact) 0.dp else 8.dp,
                bottom = if (compact) 18.dp else 28.dp
            ),
            horizontalArrangement = if (compact) Arrangement.Center else Arrangement.Start,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Image(
                painter = painterResource("quantune-logo.png"),
                contentDescription = "Quantune logo",
                modifier = Modifier.size(if (compact) 38.dp else 42.dp)
            )
            if (!compact) {
                Spacer(Modifier.width(11.dp))
                Column {
                    Text("Quantune", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "DISCOVER  ·  SYNC  ·  PLAY",
                        fontSize = 8.sp,
                        letterSpacing = 1.2.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.58f)
                    )
                }
            }
        }
        if (!compact) Text(
            "YOUR SPACE",
            modifier = Modifier.padding(start = 12.dp, bottom = 10.dp),
            fontSize = 10.sp,
            letterSpacing = 1.5.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.48f),
            fontWeight = FontWeight.SemiBold
        )
        listOf(DesktopPage.EXPLORE, DesktopPage.SEARCH, DesktopPage.LIBRARY, DesktopPage.SETTINGS).forEach { page ->
            val librarySubpages = setOf(
                DesktopPage.LOCAL_MUSIC, DesktopPage.QUEUE, DesktopPage.LYRICS,
                DesktopPage.PLAYLISTS, DesktopPage.LIKED, DesktopPage.ONLINE_LIKED,
                DesktopPage.HISTORY, DesktopPage.RECAP, DesktopPage.DOWNLOADS, DesktopPage.PLAYLIST_DETAIL,
                DesktopPage.RECOGNITION, DesktopPage.LISTEN_TOGETHER
            )
            val selected = player.page == page || (page == DesktopPage.LIBRARY && player.page in librarySubpages)
            val showLabel = player.navLabelsMode == "Always" || (player.navLabelsMode == "Selected" && selected)
            Surface(
                onClick = { player.page = page },
                modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                shape = RoundedCornerShape(13.dp),
                color = if (selected) Accent.copy(alpha = 0.17f) else Color.Transparent
            ) {
                Row(
                    Modifier.fillMaxWidth().height(
                        when (player.navBarSize) {
                            "Compact" -> if (compact) 48.dp else 42.dp
                            "Tall" -> if (compact) 62.dp else 56.dp
                            else -> if (compact) 56.dp else 48.dp
                        }
                    ).padding(horizontal = if (compact) 0.dp else 13.dp),
                    horizontalArrangement = if (compact) Arrangement.Center else Arrangement.Start,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (compact) {
                        // Android landscape navigation rail: icon above its optional label.
                        Column(
                            Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Text(
                                page.glyph,
                                fontSize = 19.sp,
                                color = if (selected) Accent else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f)
                            )
                            if (showLabel) {
                                Text(
                                    page.title,
                                    fontSize = 9.sp,
                                    maxLines = 1,
                                    color = if (selected) Accent else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.74f),
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                                )
                            }
                        }
                    } else {
                        Text(
                            page.glyph,
                            fontSize = 20.sp,
                            color = if (selected) Accent else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f)
                        )
                        if (showLabel) {
                            Spacer(Modifier.width(14.dp))
                            Text(
                                page.title,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }
        }
        if (!compact) {
            Spacer(Modifier.weight(1f))
            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)) {
                Column(Modifier.fillMaxWidth().padding(14.dp)) {
                    Text("DESKTOP EDITION", fontSize = 10.sp, letterSpacing = 1.sp, color = Accent)
                    Spacer(Modifier.height(6.dp))
                    Text("Native Windows playback, local music management and connected listening.", fontSize = 12.sp, lineHeight = 17.sp)
                }
            }
            Spacer(Modifier.height(14.dp))
            Text(
                "Quantune Desktop  ·  " + DesktopBuildMetadata.version,
                modifier = Modifier.padding(start = 8.dp),
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
            )
        }
    }
}

@Composable
private fun TopBar(player: DesktopPlayer, compact: Boolean) {
    Row(
        Modifier.fillMaxWidth().height(if (compact) 72.dp else 84.dp)
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = if (compact) 16.dp else 28.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column {
            Text(player.page.title, fontSize = if (compact) 20.sp else 24.sp, fontWeight = FontWeight.Bold)
            if (!compact) Text(
                when (player.page) {
                    DesktopPage.EXPLORE -> "Discover music, moods and recommendations"
                    DesktopPage.SEARCH -> "Find songs and artists"
                    DesktopPage.LIBRARY -> "Your playlists, favourites and listening history"
                    DesktopPage.LOCAL_MUSIC -> "Music stored on this computer"
                    DesktopPage.PLAYER -> "Now playing"
                    DesktopPage.QUEUE -> "Up next"
                    DesktopPage.LYRICS -> "Follow the words as the music plays"
                    DesktopPage.PLAYLISTS -> "Your listening collections"
                    DesktopPage.LIKED -> "Your favourite local tracks"
                    DesktopPage.ONLINE_LIKED -> "Your YouTube Music liked songs"
                    DesktopPage.RECAP -> "Play starts and listening patterns recorded on this PC"
                    DesktopPage.HISTORY -> "Recently played on this PC and your YouTube Music account"
                    DesktopPage.DOWNLOADS -> "Music saved for offline playback"
                    DesktopPage.PLAYLIST_DETAIL -> "A saved listening collection"
                    DesktopPage.RECOGNITION -> "Identify music playing around you"
                    DesktopPage.LISTEN_TOGETHER -> "Listen in sync with friends"
                    DesktopPage.SETTINGS -> "Make Quantune work your way"
                },
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
            )
        }
        Spacer(Modifier.weight(1f))
        OutlinedButton(
            onClick = { player.page = DesktopPage.SEARCH },
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.height(48.dp)
        ) {
            Text("⌕", fontSize = 21.sp)
            Spacer(Modifier.width(8.dp))
            Text("Search music")
        }
    }
}

@Composable
private fun ExplorePage(player: DesktopPlayer) {
    if (player.selectedExploreBrowseId != null) {
        ExploreDetailPage(player)
        return
    }
    val explorePreferences = remember {
        java.util.prefs.Preferences.userNodeForPackage(DesktopPlayer::class.java).node("explore")
    }
    var showExploreCustomizer by remember { mutableStateOf(false) }
    var showExploreMoodChips by remember { mutableStateOf(explorePreferences.getBoolean("showMoodChips", true)) }
    var hiddenExploreSections by remember {
        mutableStateOf(explorePreferences.get("hiddenSections", "").split('\u001F').filter { it.isNotBlank() }.toSet())
    }
    var exploreSectionOrder by remember {
        mutableStateOf(explorePreferences.get("sectionOrder", "").split('\u001F').filter { it.isNotBlank() })
    }
    val availableExploreTitles = player.exploreSections.map { it.title }
    LaunchedEffect(availableExploreTitles) {
        if (availableExploreTitles.isNotEmpty()) {
            val merged = exploreSectionOrder.filter { it in availableExploreTitles } +
                availableExploreTitles.filterNot { it in exploreSectionOrder }
            exploreSectionOrder = merged
            explorePreferences.put("sectionOrder", merged.joinToString("\u001F"))
        }
    }
    val visibleExploreSections = remember(player.exploreSections.toList(), exploreSectionOrder, hiddenExploreSections) {
        val order = exploreSectionOrder.withIndex().associate { it.value to it.index }
        player.exploreSections
            .filterNot { it.title in hiddenExploreSections }
            .sortedBy { order[it.title] ?: Int.MAX_VALUE }
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = LocalDesktopContentGutter.current, vertical = 16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("QUANTUNE", fontSize = 10.sp, letterSpacing = 1.7.sp, color = Accent, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text("Explore", fontSize = 25.sp, fontWeight = FontWeight.Bold)
                Text("Find your next favourite.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.58f))
            }
            TextButton(onClick = player::refreshExplore, enabled = !player.isExploreLoading) {
                Text(if (player.isExploreLoading) "Refreshing…" else "Refresh")
            }
            TextButton(onClick = { showExploreCustomizer = true }) { Text("Customize") }
        }
        Spacer(Modifier.height(15.dp))
        Surface(
            onClick = { player.page = DesktopPage.SEARCH },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(17.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.58f)
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("⌕", fontSize = 22.sp, color = Accent)
                Spacer(Modifier.width(12.dp))
                Text(
                    "Search songs, artists, albums or playlists",
                    modifier = Modifier.weight(1f),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.66f)
                )
                Text("→", fontSize = 18.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.52f))
            }
        }
        if (player.youtubeAccountHistory.isNotEmpty()) {
            Spacer(Modifier.height(20.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Recently played on YouTube Music", modifier = Modifier.weight(1f), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                TextButton(onClick = { player.page = DesktopPage.HISTORY }) { Text("See all") }
            }
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                player.youtubeAccountHistory.take(12).forEach { track ->
                    ExploreTrackCard(player, track)
                }
            }
        } else if (player.isLoadingYouTubeAccountHistory) {
            Spacer(Modifier.height(18.dp))
            ExplorePrecompositionSection("Recently played")
        }
        if (showExploreMoodChips && player.exploreCategories.isNotEmpty()) {
            Spacer(Modifier.height(20.dp))
            Text("Moods and genres", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                player.exploreCategories.forEach { category ->
                    FilterChip(
                        selected = false,
                        onClick = { player.openExploreDestination(category.browseId, category.title, category.params) },
                        label = { Text(category.title, maxLines = 1) }
                    )
                }
            }
        }
        if (player.exploreSections.isEmpty() && player.isExploreLoading) {
            Spacer(Modifier.height(20.dp))
            ExplorePrecompositionSection("Made for you")
            Spacer(Modifier.height(23.dp))
            ExplorePrecompositionSection("Discover something new")
            Spacer(Modifier.height(17.dp))
            Text(
                player.exploreStatus.ifBlank { "Preparing your recommendations…" },
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.48f)
            )
        } else if (player.exploreSections.isEmpty()) {
            Spacer(Modifier.height(22.dp))
            EmptyPanel(
                title = "Explore is unavailable",
                subtitle = player.exploreStatus.ifBlank { "YouTube Music did not return recommendations." },
                action = "Try again",
                onAction = player::refreshExplore
            )
        }
        visibleExploreSections.forEach { section ->
            Spacer(Modifier.height(22.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(section.title, modifier = Modifier.weight(1f), fontSize = 18.sp, fontWeight = FontWeight.Bold)
                section.browseId?.let { browseId ->
                    TextButton(onClick = { player.openExploreDestination(browseId, section.title, section.params) }) {
                        Text("See all")
                    }
                }
            }
            if (section.links.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    section.links.forEach { link ->
                        ExploreLinkCard(link.title, link.subtitle) {
                            player.openExploreDestination(link.browseId, link.title, link.params)
                        }
                    }
                }
            }
            if (section.tracks.isNotEmpty()) {
                Spacer(Modifier.height(9.dp))
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    section.tracks.take(12).forEach { online ->
                        ExploreTrackCard(player, player.trackForExplore(online))
                    }
                }
            }
            if (!section.continuationToken.isNullOrBlank()) {
                TextButton(
                    onClick = { player.loadMoreExploreSection(section.title) },
                    enabled = !player.isExploreLoadingMore
                ) { Text(if (player.isExploreLoadingMore) "Loading…" else "Load more") }
            }
        }
        if (!player.exploreContinuationToken.isNullOrBlank()) {
            Spacer(Modifier.height(12.dp))
            OutlinedButton(
                onClick = player::loadMoreExplore,
                enabled = !player.isExploreLoadingMore && !player.isExploreLoading
            ) { Text(if (player.isExploreLoadingMore) "Loading…" else "More recommendations") }
        }
        if (player.library.isNotEmpty()) {
            Spacer(Modifier.height(24.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Recently added to Local Music", modifier = Modifier.weight(1f), fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                TextButton(onClick = { player.page = DesktopPage.LOCAL_MUSIC }) { Text("View all") }
            }
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                player.library.take(8).forEach { ExploreTrackCard(player, it) }
            }
        }
        Spacer(Modifier.height(26.dp))
    }

    if (showExploreCustomizer) {
        AlertDialog(
            onDismissRequest = { showExploreCustomizer = false },
            title = { Text("Customize Explore") },
            text = {
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Moods and genres", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                            Text("Show the horizontal mood and genre shortcuts.", fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.58f))
                        }
                        TextButton(onClick = {
                            showExploreMoodChips = !showExploreMoodChips
                            explorePreferences.putBoolean("showMoodChips", showExploreMoodChips)
                        }) { Text(if (showExploreMoodChips) "Shown" else "Hidden") }
                    }
                    HorizontalDivider()
                    Text("Home sections", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    availableExploreTitles.forEach { title ->
                        val hidden = title in hiddenExploreSections
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(title, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                                Text(if (hidden) "Hidden from Explore" else "Visible on Explore",
                                    fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.54f))
                            }
                            TextButton(onClick = {
                                hiddenExploreSections = if (hidden) hiddenExploreSections - title else hiddenExploreSections + title
                                explorePreferences.put("hiddenSections", hiddenExploreSections.joinToString("\u001F"))
                            }) { Text(if (hidden) "Show" else "Hide") }
                            val index = exploreSectionOrder.indexOf(title).coerceAtLeast(0)
                            TextButton(
                                enabled = index > 0,
                                onClick = {
                                    val next = exploreSectionOrder.toMutableList()
                                    if (index > 0) {
                                        val current = next[index]
                                        next[index] = next[index - 1]
                                        next[index - 1] = current
                                        exploreSectionOrder = next
                                        explorePreferences.put("sectionOrder", next.joinToString("\u001F"))
                                    }
                                }
                            ) { Text("↑") }
                            TextButton(
                                enabled = index < exploreSectionOrder.lastIndex,
                                onClick = {
                                    val next = exploreSectionOrder.toMutableList()
                                    if (index < next.lastIndex) {
                                        val current = next[index]
                                        next[index] = next[index + 1]
                                        next[index + 1] = current
                                        exploreSectionOrder = next
                                        explorePreferences.put("sectionOrder", next.joinToString("\u001F"))
                                    }
                                }
                            ) { Text("↓") }
                        }
                    }
                    TextButton(onClick = {
                        hiddenExploreSections = emptySet()
                        exploreSectionOrder = availableExploreTitles
                        showExploreMoodChips = true
                        explorePreferences.put("hiddenSections", "")
                        explorePreferences.put("sectionOrder", availableExploreTitles.joinToString("\u001F"))
                        explorePreferences.putBoolean("showMoodChips", true)
                    }) { Text("Reset Explore layout") }
                }
            },
            confirmButton = {
                TextButton(onClick = { showExploreCustomizer = false }) { Text("Done") }
            }
        )
    }
}

@Composable
private fun ExplorePrecompositionSection(title: String) {
    Column {
        Text(title, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            repeat(5) {
                Column(Modifier.width(146.dp)) {
                    Surface(
                        modifier = Modifier.size(146.dp),
                        shape = RoundedCornerShape(17.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.62f)
                    ) {}
                    Spacer(Modifier.height(9.dp))
                    Surface(
                        modifier = Modifier.fillMaxWidth(0.82f).height(10.dp),
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f)
                    ) {}
                    Spacer(Modifier.height(6.dp))
                    Surface(
                        modifier = Modifier.fillMaxWidth(0.54f).height(8.dp),
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                    ) {}
                }
            }
        }
    }
}

@Composable
private fun ExploreLinkCard(title: String, subtitle: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.68f)
    ) {
        Column(Modifier.widthIn(min = 128.dp, max = 180.dp).padding(horizontal = 14.dp, vertical = 12.dp)) {
            Text(title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            if (subtitle.isNotBlank()) {
                Spacer(Modifier.height(3.dp))
                Text(subtitle, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.56f), maxLines = 1)
            }
        }
    }
}

@Composable
private fun ExploreTrackCard(player: DesktopPlayer, track: Track) {
    Surface(
        onClick = { player.play(track) },
        shape = RoundedCornerShape(17.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(Modifier.width(154.dp).padding(10.dp)) {
            TrackArtwork(track, 134.dp, player.currentTrack?.identity == track.identity)
            Spacer(Modifier.height(9.dp))
            Text(track.title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, lineHeight = 16.sp)
            Spacer(Modifier.height(3.dp))
            Text(track.artist, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.58f), maxLines = 1)
        }
    }
}

@Composable
private fun ExploreDetailPage(player: DesktopPlayer) {
    val page = player.exploreDetailPage
    val collectionTracks = page.sections
        .flatMap { section -> section.tracks.map(player::trackForExplore) }
        .distinctBy { it.remoteId ?: it.identity }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = LocalDesktopContentGutter.current, vertical = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = player::closeExploreDestination) { Text("← Back to Explore") }
            Spacer(Modifier.weight(1f))
            if (player.isExploreDetailLoading) {
                CircularProgressIndicator(Modifier.size(17.dp), strokeWidth = 2.dp)
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            page.title ?: player.selectedExploreTitleFallback.ifBlank { "YouTube Music" },
            fontSize = 27.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 2
        )
        page.description?.takeIf { it.isNotBlank() }?.let {
            Spacer(Modifier.height(6.dp))
            Text(
                it,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f)
            )
        }
        if (collectionTracks.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = player::downloadCurrentExploreCollection,
                    enabled = !player.isExploreDetailLoading && !player.isExploreDetailLoadingMore
                ) { Text("Download complete collection") }
                Spacer(Modifier.width(10.dp))
                Text(
                    if (!page.continuationToken.isNullOrBlank()) {
                        "Includes all remaining pages · saved in Downloads"
                    } else {
                        collectionTracks.size.toString() + " tracks · saved in Downloads"
                    },
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                )
            }
        }
        if (page.categories.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                page.categories.forEach { category ->
                    OutlinedButton(
                        onClick = {
                            player.openExploreDestination(category.browseId, category.title, category.params)
                        }
                    ) { Text(category.title, maxLines = 1) }
                }
            }
        }
        if (page.sections.isEmpty() && player.isExploreDetailLoading) {
            Spacer(Modifier.height(28.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator()
            }
        }
        page.sections.forEach { section ->
            Spacer(Modifier.height(18.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(section.title, modifier = Modifier.weight(1f), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                section.browseId?.let { browseId ->
                    TextButton(
                        onClick = { player.openExploreDestination(browseId, section.title, section.params) }
                    ) { Text("Open") }
                }
            }
            if (section.links.isNotEmpty()) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    section.links.forEach { link ->
                        OutlinedButton(
                            onClick = { player.openExploreDestination(link.browseId, link.title, link.params) }
                        ) {
                            Column(Modifier.widthIn(max = 155.dp)) {
                                Text(link.title, maxLines = 1, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                if (link.subtitle.isNotBlank()) {
                                    Text(
                                        link.subtitle,
                                        maxLines = 1,
                                        fontSize = 9.sp,
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                                    )
                                }
                            }
                        }
                    }
                }
            }
            section.tracks.forEach { online ->
                TrackRow(player, player.trackForExplore(online))
            }
        }
        if (!page.continuationToken.isNullOrBlank()) {
            Spacer(Modifier.height(14.dp))
            OutlinedButton(
                onClick = player::loadMoreExploreDetail,
                enabled = !player.isExploreDetailLoadingMore && !player.isExploreDetailLoading
            ) {
                Text(if (player.isExploreDetailLoadingMore) "Loading more…" else "Load more")
            }
        }
        if (player.exploreDetailStatus.isNotBlank()) {
            Spacer(Modifier.height(10.dp))
            Text(
                player.exploreDetailStatus,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
            )
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun SearchPage(player: DesktopPlayer) {
    val searchResultsListState = rememberLazyListState()
    LaunchedEffect(player.onlineSearchQuery, player.onlineSearchCategory) {
        searchResultsListState.scrollToItem(0)
    }
    Column(
        Modifier.fillMaxSize().padding(horizontal = LocalDesktopContentGutter.current, vertical = 17.dp)
    ) {
        Text("FIND YOUR SOUND", fontSize = 10.sp, letterSpacing = 1.7.sp, color = Accent, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text("Search", fontSize = 25.sp, fontWeight = FontWeight.Bold)
        Text("Search YouTube Music and play results in Quantune.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.58f))
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = player.onlineSearchQuery,
                onValueChange = { player.onlineSearchQuery = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                placeholder = { Text("Songs, videos, artists, albums, podcasts…") },
                leadingIcon = { Text("⌕", fontSize = 23.sp) },
                shape = RoundedCornerShape(16.dp)
            )
            Spacer(Modifier.width(10.dp))
            Button(
                onClick = { player.searchOnlineSongs() },
                enabled = !player.isOnlineSearching && player.onlineSearchQuery.isNotBlank()
            ) { Text(if (player.isOnlineSearching) "Searching…" else "Search") }
        }
        Spacer(Modifier.height(11.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            listOf(
                "TOP" to "Top results",
                "SONGS" to "Songs",
                "VIDEOS" to "Videos",
                "ALBUMS" to "Albums",
                "ARTISTS" to "Artists",
                "FEATURED_PLAYLISTS" to "Featured playlists",
                "PLAYLISTS" to "Community playlists",
                "PODCASTS" to "Podcasts",
                "EPISODES" to "Episodes",
                "LIVE" to "Live"
            ).forEach { (category, label) ->
                FilterChip(
                    selected = player.onlineSearchCategory == category,
                    onClick = {
                        player.onlineSearchCategory = category
                        if (player.onlineSearchQuery.isNotBlank()) player.searchOnlineSongs()
                    },
                    label = { Text(label) }
                )
            }
        }
        if (player.isOnlineSearching) {
            Spacer(Modifier.height(9.dp))
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        if (player.onlineSearchQuery.isBlank()) {
            if (player.recentOnlineSearches.isNotEmpty()) {
                Spacer(Modifier.height(20.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Recent searches", modifier = Modifier.weight(1f), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    TextButton(onClick = player::clearOnlineSearchHistory) { Text("Clear") }
                }
                player.recentOnlineSearches.forEach { query ->
                    Surface(
                        onClick = { player.onlineSearchQuery = query; player.searchOnlineSongs(query) },
                        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface
                    ) {
                        Row(Modifier.padding(horizontal = 14.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("◷", color = Accent, fontSize = 17.sp)
                            Spacer(Modifier.width(12.dp))
                            Text(query, modifier = Modifier.weight(1f), fontSize = 13.sp, maxLines = 1)
                            Text("↗", color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
                        }
                    }
                }
            }
            if (player.youtubeAccountHistory.isNotEmpty()) {
                Spacer(Modifier.height(20.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Recently played", modifier = Modifier.weight(1f), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    TextButton(onClick = { player.page = DesktopPage.HISTORY }) { Text("See all") }
                }
                player.youtubeAccountHistory.take(8).forEach { track -> TrackRow(player, track) }
            } else if (player.isLoadingYouTubeAccountHistory) {
                Spacer(Modifier.height(20.dp))
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            if (player.exploreCategories.isNotEmpty()) {
                Spacer(Modifier.height(20.dp))
                Text("Browse moods and genres", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    player.exploreCategories.forEach { category ->
                        FilterChip(
                            selected = false,
                            onClick = {
                                player.page = DesktopPage.EXPLORE
                                player.openExploreDestination(category.browseId, category.title, category.params)
                            },
                            label = { Text(category.title, maxLines = 1) }
                        )
                    }
                }
            }
            Spacer(Modifier.height(22.dp))
            EmptyPanel(
                title = "What would you like to hear?",
                subtitle = "Search for a song or artist, or browse a mood or genre.",
                action = null,
                onAction = {}
            )
        } else {
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when (player.onlineSearchCategory) {
                        "TOP" -> "Top results"
                        "FEATURED_PLAYLISTS" -> "Featured playlists"
                        "PLAYLISTS" -> "Community playlists"
                        else -> player.onlineSearchCategory.lowercase(Locale.ROOT).replaceFirstChar { it.uppercase() }
                    },
                    modifier = Modifier.weight(1f),
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(player.onlineSearchStatus, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.56f))
            }
            val hasResults = if (player.onlineSearchCategory == "SONGS") {
                player.onlineResults.isNotEmpty()
            } else {
                player.onlineBrowseResults.isNotEmpty()
            }
            if (!hasResults && !player.isOnlineSearching) {
                Spacer(Modifier.height(14.dp))
                EmptyPanel(
                    title = if (player.onlineSearchStatus.contains("No ", true)) "No results found" else "Search music",
                    subtitle = player.onlineSearchStatus,
                    action = "Search again",
                    onAction = { player.searchOnlineSongs() }
                )
            } else {
                LazyColumn(
                    state = searchResultsListState,
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    contentPadding = PaddingValues(bottom = 16.dp)
                ) {
                    if (player.onlineSearchCategory == "SONGS") {
                        itemsIndexed(
                            items = player.onlineResults,
                            key = { index, track -> "online-search-song:$index:${track.identity}" }
                        ) { _, track ->
                            TrackRow(player, track)
                        }
                    } else {
                        itemsIndexed(
                            items = player.onlineBrowseResults,
                            key = { index, result -> "online-search-browse:$index:${result.url}" }
                        ) { _, result ->
                            DesktopOnlineSearchResultRow(player, result)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DesktopOnlineSearchResultRow(player: DesktopPlayer, item: DesktopOnlineSearchItem) {
    val glyph = when (item.kind) {
        "ARTIST" -> "◉"
        "ALBUM" -> "▣"
        "PLAYLIST", "PODCAST" -> "♫"
        "VIDEO", "LIVE" -> "▶"
        "EPISODE" -> "◷"
        else -> "♪"
    }
    Surface(
        onClick = { player.openOnlineBrowseResult(item) },
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
        shape = desktopRoundedShape(15.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        val artworkTrack = remember(item.url) { player.artworkTrackForSearchResult(item) }
        var artwork by remember(item.url) { mutableStateOf<ImageBitmap?>(null) }
        LaunchedEffect(item.url) {
            DesktopArtworkCache.loadAsync(artworkTrack) { bytes ->
                artwork = bytes?.let {
                    runCatching { ImageIO.read(ByteArrayInputStream(it))?.toComposeImageBitmap() }.getOrNull()
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().heightIn(min = 66.dp).padding(horizontal = 13.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (artwork != null) {
                Image(
                    bitmap = artwork!!,
                    contentDescription = item.title + " artwork",
                    modifier = Modifier.size(48.dp).background(MaterialTheme.colorScheme.surfaceVariant, desktopRoundedShape(12.dp))
                )
            } else {
                Box(
                    Modifier.size(48.dp).background(MaterialTheme.colorScheme.surfaceVariant, desktopRoundedShape(12.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(glyph, fontSize = 20.sp, color = MaterialTheme.colorScheme.primary)
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(item.title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                if (item.subtitle.isNotBlank()) {
                    Text(
                        item.subtitle,
                        fontSize = 10.sp,
                        lineHeight = 14.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                        maxLines = 2
                    )
                }
            }
            Text(item.kind, fontSize = 9.sp, letterSpacing = 0.8.sp, color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(8.dp))
            Text("›", fontSize = 20.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.48f))
        }
    }
}

@Composable
private fun LibraryHomePage(player: DesktopPlayer) {
    LaunchedEffect(DesktopAccountSession.sessionVersion) {
        player.loadYouTubeMusicLibraryCollections()
        player.loadYouTubeMusicPlaylists()
        player.loadYouTubeMusicLikedSongs()
    }

    val onlinePlaylists = player.youtubePlaylistChoices
    val onlineCollections = player.youtubeLibraryCollections
    val albums = onlineCollections.filter { it.kind == "ALBUMS" }
    val artists = onlineCollections.filter { it.kind == "ARTISTS" }
    val podcasts = onlineCollections.filter { it.kind == "PODCASTS" }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = LocalDesktopContentGutter.current, vertical = 17.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("YOUR COLLECTION", fontSize = 10.sp, letterSpacing = 1.7.sp, color = Accent, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text("Library", fontSize = 25.sp, fontWeight = FontWeight.Bold)
                Text("Your playlists, favourites and saved music in one place.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.58f))
            }
            if (DesktopAccountSession.isConnected) {
                OutlinedButton(
                    onClick = {
                        player.loadYouTubeMusicLibraryCollections(forceRefresh = true)
                        player.loadYouTubeMusicPlaylists()
                        player.loadYouTubeMusicLikedSongs(forceRefresh = true)
                        player.loadYouTubeMusicHistory(forceRefresh = true)
                    },
                    enabled = !player.isLoadingYouTubeLibraryCollections && !player.isLoadingYouTubePlaylists &&
                        !player.isLoadingYouTubeLikedTracks && !player.isLoadingYouTubeAccountHistory
                ) {
                    Text(if (player.isLoadingYouTubeLibraryCollections || player.isLoadingYouTubePlaylists ||
                        player.isLoadingYouTubeLikedTracks || player.isLoadingYouTubeAccountHistory) "Syncing…" else "↻  Sync")
                }
            } else {
                Button(onClick = {
                    DesktopAccountSession.openSignInWindow { connected ->
                        if (connected) {
                            player.loadYouTubeMusicLibraryCollections(forceRefresh = true)
                            player.loadYouTubeMusicPlaylists()
                            player.loadYouTubeMusicLikedSongs(forceRefresh = true)
                            player.loadYouTubeMusicHistory(forceRefresh = true)
                        }
                    }
                }) { Text("Connect account") }
            }
        }

        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            LibraryDestinationTile("Local Music", player.library.size.toString() + " tracks on this PC", "♫", Modifier.weight(1f)) {
                player.page = DesktopPage.LOCAL_MUSIC
            }
            LibraryDestinationTile("Playlists", player.playlists.size.toString() + " saved playlists", "▦", Modifier.weight(1f)) {
                player.page = DesktopPage.PLAYLISTS
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            LibraryDestinationTile("YouTube Music likes", player.youtubeLikedTracks.size.toString() + " account favourites", "♥", Modifier.weight(1f)) {
                player.page = DesktopPage.ONLINE_LIKED
            }
            LibraryDestinationTile("Downloads", player.downloadedTracks.size.toString() + " offline tracks", "↓", Modifier.weight(1f)) {
                player.page = DesktopPage.DOWNLOADS
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            LibraryDestinationTile(
                "Listening history",
                (player.youtubeAccountHistory.size + player.historyPaths.size).toString() + " recent tracks",
                "◷",
                Modifier.weight(1f)
            ) {
                player.page = DesktopPage.HISTORY
            }
            LibraryDestinationTile("Play queue", player.queue.size.toString() + " queued tracks", "≡", Modifier.weight(1f)) {
                player.page = DesktopPage.QUEUE
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            LibraryDestinationTile("Song recognition", "Identify music playing nearby", "⌕", Modifier.weight(1f)) {
                player.page = DesktopPage.RECOGNITION
            }
            LibraryDestinationTile("Listen Together", "Listen in sync with friends", "↔", Modifier.weight(1f)) {
                player.page = DesktopPage.LISTEN_TOGETHER
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            LibraryDestinationTile("Device favourites", player.likedPaths.size.toString() + " local favourites", "♡", Modifier.weight(1f)) {
                player.page = DesktopPage.LIKED
            }
            LibraryDestinationTile("Listening Recap", player.listeningHistoryEvents.size.toString() + " recorded play starts", "▤", Modifier.weight(1f)) {
                player.page = DesktopPage.RECAP
            }
        }

        Spacer(Modifier.height(22.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("YouTube Music library", modifier = Modifier.weight(1f), fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Text(
                if (DesktopAccountSession.isConnected) "Connected" else "Not connected",
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            if (DesktopAccountSession.isConnected) player.youtubeLibraryCollectionsStatus
            else "Connect your YouTube Music account to show saved albums, artists, playlists and podcasts.",
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.58f)
        )
        if (DesktopAccountSession.isConnected &&
            (player.isLoadingYouTubeLibraryCollections || player.isLoadingYouTubePlaylists || player.isLoadingYouTubeLikedTracks)
        ) {
            Spacer(Modifier.height(10.dp))
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }

        if (onlinePlaylists.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Playlists", modifier = Modifier.weight(1f), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                TextButton(onClick = { player.page = DesktopPage.PLAYLISTS }) { Text("Device playlists") }
            }
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                onlinePlaylists.take(20).forEach { playlist ->
                    val browseId = if (playlist.id.startsWith("VL")) playlist.id else "VL" + playlist.id
                    LibraryOnlineCollectionCard(
                        title = playlist.title,
                        subtitle = listOfNotNull("Playlist", playlist.songCount?.takeIf { it.isNotBlank() }).joinToString(" · "),
                        thumbnailUrl = playlist.thumbnailUrl,
                        isCircle = false,
                        onClick = { player.openExploreDestination(browseId, playlist.title) }
                    )
                }
            }
        }

        val remoteGroups = listOf(
            Triple("Albums", albums, false),
            Triple("Artists", artists, true),
            Triple("Podcasts", podcasts, false)
        )
        remoteGroups.forEach { (title, items, circular) ->
            if (items.isNotEmpty()) {
                Spacer(Modifier.height(18.dp))
                Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(9.dp))
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items.take(24).forEach { item ->
                        LibraryOnlineCollectionCard(
                            title = item.title,
                            subtitle = item.subtitle.ifBlank { title.removeSuffix("s") },
                            thumbnailUrl = item.thumbnailUrl,
                            isCircle = circular || item.isCircle,
                            onClick = { player.openExploreDestination(item.browseId, item.title) }
                        )
                    }
                }
            }
        }

        if (DesktopAccountSession.isConnected && onlinePlaylists.isEmpty() &&
            onlineCollections.isEmpty() && player.youtubeLikedTracks.isEmpty() &&
            !player.isLoadingYouTubeLibraryCollections && !player.isLoadingYouTubePlaylists &&
            !player.isLoadingYouTubeLikedTracks
        ) {
            Spacer(Modifier.height(15.dp))
            EmptyPanel(
                title = "No saved online collections",
                subtitle = player.youtubeLibraryCollectionsStatus,
                action = "Sync library",
                onAction = {
                    player.loadYouTubeMusicLibraryCollections(forceRefresh = true)
                    player.loadYouTubeMusicPlaylists()
                    player.loadYouTubeMusicLikedSongs(forceRefresh = true)
                    player.loadYouTubeMusicHistory(forceRefresh = true)
                }
            )
        }

        Spacer(Modifier.height(22.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Recently played", modifier = Modifier.weight(1f), fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            TextButton(onClick = { player.page = DesktopPage.HISTORY }) { Text("History") }
        }
        val recentTracks = (
            player.youtubeAccountHistory.toList() + player.tracksForPaths(player.historyPaths)
        ).distinctBy { it.identity }.take(6)
        if (recentTracks.isEmpty()) {
            EmptyPanel(
                "Nothing played yet",
                if (player.isLoadingYouTubeAccountHistory) "Loading your YouTube Music history…" else "Tracks you play will appear in your listening history.",
                null
            ) {}
        } else {
            recentTracks.forEach { TrackRow(player, it) }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun RecapPage(player: DesktopPlayer) {
    var selectedPeriod by remember { mutableStateOf("This month") }
    val events = player.listeningHistoryEvents.toList()
    val now = System.currentTimeMillis()
    val startTime = remember(selectedPeriod) {
        when (selectedPeriod) {
            "This month" -> java.util.Calendar.getInstance().apply {
                set(java.util.Calendar.DAY_OF_MONTH, 1)
                set(java.util.Calendar.HOUR_OF_DAY, 0)
                set(java.util.Calendar.MINUTE, 0)
                set(java.util.Calendar.SECOND, 0)
                set(java.util.Calendar.MILLISECOND, 0)
            }.timeInMillis
            "Last 30 days" -> now - 30L * 24L * 60L * 60L * 1000L
            "This year" -> java.util.Calendar.getInstance().apply {
                set(java.util.Calendar.MONTH, java.util.Calendar.JANUARY)
                set(java.util.Calendar.DAY_OF_MONTH, 1)
                set(java.util.Calendar.HOUR_OF_DAY, 0)
                set(java.util.Calendar.MINUTE, 0)
                set(java.util.Calendar.SECOND, 0)
                set(java.util.Calendar.MILLISECOND, 0)
            }.timeInMillis
            else -> Long.MIN_VALUE
        }
    }
    val filteredEvents = remember(events, selectedPeriod) {
        events.filter { it.timestamp >= startTime && it.timestamp <= now }
    }
    val topSongs = remember(filteredEvents) {
        filteredEvents.groupBy { it.identity }
            .mapNotNull { (_, plays) ->
                val latest = plays.maxByOrNull { it.timestamp } ?: return@mapNotNull null
                latest to plays.size
            }
            .sortedByDescending { it.second }
            .take(10)
    }
    val topArtists = remember(filteredEvents) {
        filteredEvents.groupBy { it.artist.ifBlank { "Unknown artist" }.trim().lowercase(Locale.ROOT) }
            .map { (_, plays) ->
                (plays.firstOrNull()?.artist?.ifBlank { "Unknown artist" } ?: "Unknown artist") to plays.size
            }
            .sortedByDescending { it.second }
            .take(8)
    }
    val activeDays = remember(filteredEvents) {
        filteredEvents.map { event ->
            java.text.SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(java.util.Date(event.timestamp))
        }.distinct().size
    }
    val peakHour = remember(filteredEvents) {
        filteredEvents.groupBy { event ->
            java.util.Calendar.getInstance().apply { timeInMillis = event.timestamp }
                .get(java.util.Calendar.HOUR_OF_DAY)
        }.maxByOrNull { it.value.size }?.key
    }
    val peakHabit = when (peakHour ?: -1) {
        in 5..11 -> "Morning"
        in 12..16 -> "Afternoon"
        in 17..21 -> "Evening"
        -1 -> "Not enough data"
        else -> "Late night"
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = LocalDesktopContentGutter.current, vertical = 17.dp)
    ) {
        Text("YOUR LISTENING, RECAP", fontSize = 10.sp, letterSpacing = 1.6.sp, color = Accent, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Listening Recap", fontSize = 25.sp, fontWeight = FontWeight.Bold)
                Text(
                    "A summary of play starts recorded by Quantune on this PC.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.58f)
                )
            }
            TextButton(onClick = { player.page = DesktopPage.LIBRARY }) { Text("← Library") }
        }
        Spacer(Modifier.height(17.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf("This month", "Last 30 days", "This year", "All time").forEach { period ->
                FilterChip(
                    selected = selectedPeriod == period,
                    onClick = { selectedPeriod = period },
                    label = { Text(period) }
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        Text(
            "This recap counts when a track starts playing. It does not estimate how long you listened, and older imported history without timestamps is excluded.",
            fontSize = 10.sp,
            lineHeight = 15.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.56f)
        )

        if (filteredEvents.isEmpty()) {
            Spacer(Modifier.height(22.dp))
            EmptyPanel(
                title = "Your recap is building",
                subtitle = "Play some music on this PC and Quantune will record play starts for future recaps.",
                action = null,
                onAction = {}
            )
        } else {
            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                RecapMetricCard("PLAY STARTS", filteredEvents.size.toString(), Modifier.weight(1f))
                RecapMetricCard("ACTIVE DAYS", activeDays.toString(), Modifier.weight(1f))
                RecapMetricCard("PEAK TIME", peakHabit, Modifier.weight(1f))
            }
            Spacer(Modifier.height(22.dp))
            Text("Most played songs", fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(9.dp))
            topSongs.forEachIndexed { index, (event, plays) ->
                val remoteId = event.identity.takeIf { it.startsWith("youtube:") }?.substringAfter("youtube:")
                val track = remember(event.identity, event.title, event.artist) {
                    Track(
                        file = if (remoteId == null) File(event.identity) else File(""),
                        title = event.title,
                        artist = event.artist,
                        remoteId = remoteId,
                        sourceUrl = remoteId?.let { "https://www.youtube.com/watch?v=" + it },
                        thumbnailUrl = event.thumbnailUrl
                    )
                }
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text((index + 1).toString(), modifier = Modifier.width(22.dp), fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
                    TrackArtwork(track, 46.dp, shapeName = player.playerArtworkShape)
                    Spacer(Modifier.width(11.dp))
                    Column(Modifier.weight(1f)) {
                        Text(event.title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        Text(event.artist, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.56f), maxLines = 1)
                    }
                    Text(
                        plays.toString() + if (plays == 1) " play" else " plays",
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.58f)
                    )
                }
            }
            Spacer(Modifier.height(20.dp))
            Text("Top artists", fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(9.dp))
            topArtists.forEachIndexed { index, (artist, plays) ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text((index + 1).toString(), modifier = Modifier.width(24.dp), fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
                    Column(Modifier.weight(1f)) {
                        Text(artist, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                    }
                    Text(plays.toString() + if (plays == 1) " play" else " plays",
                        fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.58f))
                }
                if (index != topArtists.lastIndex) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            }
            Spacer(Modifier.height(20.dp))
            val dateFormatter = remember { java.text.SimpleDateFormat("dd MMM, HH:mm", Locale.getDefault()) }
            Text("Recent play starts", fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            filteredEvents.take(30).forEach { event ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(event.title, fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                        Text(event.artist, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f), maxLines = 1)
                    }
                    Text(dateFormatter.format(java.util.Date(event.timestamp)), fontSize = 9.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
                }
            }
        }
        Spacer(Modifier.height(25.dp))
    }
}

@Composable
private fun RecapMetricCard(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.heightIn(min = 82.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Text(label, fontSize = 9.sp, letterSpacing = 1.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.54f))
            Text(value, fontSize = 19.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}

@Composable
private fun OnlineLikedSongsPage(player: DesktopPlayer) {
    LaunchedEffect(DesktopAccountSession.sessionVersion) {
        player.loadYouTubeMusicLikedSongs()
    }
    var query by remember { mutableStateOf("") }
    val visibleTracks = player.youtubeLikedTracks.filter { track ->
        query.isBlank() || track.title.contains(query, true) ||
            track.artist.contains(query, true) || track.album.orEmpty().contains(query, true)
    }
    Column(
        Modifier.fillMaxSize().padding(horizontal = LocalDesktopContentGutter.current, vertical = 15.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("YOUTUBE MUSIC LIBRARY", fontSize = 10.sp, letterSpacing = 1.6.sp, color = Accent, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(3.dp))
                Text("Liked songs", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text(player.youtubeLikedTracksStatus, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.58f))
            }
            if (DesktopAccountSession.isConnected) {
                OutlinedButton(
                    onClick = { player.loadYouTubeMusicLikedSongs(forceRefresh = true) },
                    enabled = !player.isLoadingYouTubeLikedTracks
                ) { Text(if (player.isLoadingYouTubeLikedTracks) "Loading…" else "↻  Refresh") }
            } else {
                Button(onClick = {
                    DesktopAccountSession.openSignInWindow { connected ->
                        if (connected) player.loadYouTubeMusicLikedSongs(forceRefresh = true)
                    }
                }) { Text("Connect account") }
            }
        }
        if (player.isLoadingYouTubeLikedTracks) {
            Spacer(Modifier.height(10.dp))
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        if (player.youtubeLikedTracks.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("Search liked songs") },
                leadingIcon = { Text("⌕", fontSize = 20.sp) },
                shape = RoundedCornerShape(15.dp)
            )
        }
        Spacer(Modifier.height(10.dp))
        when {
            !DesktopAccountSession.isConnected -> EmptyPanel(
                "Connect YouTube Music",
                "Sign in to view and play songs saved to your account.",
                "Connect account",
                onAction = {
                    DesktopAccountSession.openSignInWindow { connected ->
                        if (connected) player.loadYouTubeMusicLikedSongs(forceRefresh = true)
                    }
                }
            )
            player.youtubeLikedTracks.isEmpty() && player.isLoadingYouTubeLikedTracks -> {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            player.youtubeLikedTracks.isEmpty() -> EmptyPanel(
                "No liked songs loaded",
                player.youtubeLikedTracksStatus,
                "Try again",
                onAction = { player.loadYouTubeMusicLikedSongs(forceRefresh = true) }
            )
            visibleTracks.isEmpty() -> EmptyPanel("No matches", "Try a different song or artist name.", null) {}
            else -> LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                items(visibleTracks, key = { it.identity }) { track ->
                    TrackRow(player, track)
                }
            }
        }
    }
}

@Composable
private fun LibraryOnlineCollectionCard(
    title: String,
    subtitle: String,
    thumbnailUrl: String?,
    isCircle: Boolean,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(17.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(Modifier.width(142.dp).padding(10.dp)) {
            val artworkTrack = Track(
                file = File(""),
                title = title,
                artist = subtitle,
                thumbnailUrl = thumbnailUrl
            )
            TrackArtwork(
                track = artworkTrack,
                size = 122.dp,
                shapeName = if (isCircle) "Circle" else "Rounded"
            )
            Spacer(Modifier.height(8.dp))
            Text(title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text(
                subtitle,
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.56f),
                maxLines = 1
            )
        }
    }
}

@Composable
private fun LibraryDestinationTile(
    title: String,
    subtitle: String,
    glyph: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        modifier = modifier.heightIn(min = 116.dp),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(Modifier.fillMaxSize().padding(15.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(glyph, fontSize = 23.sp, color = Accent)
                Spacer(Modifier.weight(1f))
                Text("›", fontSize = 23.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f))
            }
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text(subtitle, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.56f), maxLines = 2)
        }
    }
}

@Composable
private fun LibraryPage(player: DesktopPlayer) {
    var libraryView by remember { mutableStateOf("TRACKS") }
    var selectedGroup by remember(libraryView) { mutableStateOf<String?>(null) }
    val visibleTracks = player.library.filter {
        player.searchQuery.isBlank() ||
            it.title.contains(player.searchQuery, ignoreCase = true) ||
            it.artist.contains(player.searchQuery, ignoreCase = true) ||
            it.album.orEmpty().contains(player.searchQuery, ignoreCase = true) ||
            it.genre.orEmpty().contains(player.searchQuery, ignoreCase = true) ||
            it.file.name.contains(player.searchQuery, ignoreCase = true)
    }
    val groupCounts = when (libraryView) {
        "ARTISTS" -> visibleTracks.groupingBy { it.artist.trim().ifBlank { "Unknown artist" } }.eachCount().toList()
        "ALBUMS" -> visibleTracks.groupingBy { it.album?.trim()?.takeIf { value -> value.isNotBlank() } ?: "Unknown album" }.eachCount().toList()
        "GENRES" -> visibleTracks.groupingBy { it.genre?.trim()?.takeIf { value -> value.isNotBlank() } ?: "Unknown genre" }.eachCount().toList()
        else -> emptyList()
    }.sortedBy { it.first.lowercase(Locale.ROOT) }
    val selectedTracks = if (selectedGroup == null) visibleTracks else visibleTracks.filter { track ->
        when (libraryView) {
            "ARTISTS" -> track.artist.trim().ifBlank { "Unknown artist" }.equals(selectedGroup, true)
            "ALBUMS" -> (track.album?.trim()?.takeIf { it.isNotBlank() } ?: "Unknown album").equals(selectedGroup, true)
            "GENRES" -> (track.genre?.trim()?.takeIf { it.isNotBlank() } ?: "Unknown genre").equals(selectedGroup, true)
            else -> true
        }
    }
    val categoryTitle = when (libraryView) {
        "ARTISTS" -> "Artists"
        "ALBUMS" -> "Albums"
        "GENRES" -> "Genres"
        else -> "Tracks"
    }
    Column(Modifier.fillMaxSize().padding(horizontal = LocalDesktopContentGutter.current, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                player.library.size.toString() + " tracks in library",
                modifier = Modifier.weight(1f),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.58f)
            )
            OutlinedTextField(
                value = player.searchQuery,
                onValueChange = { player.searchQuery = it },
                modifier = Modifier.width(210.dp).height(52.dp),
                singleLine = true,
                placeholder = { Text("Filter local music") },
                leadingIcon = { Text("⌕", fontSize = 20.sp) },
                shape = RoundedCornerShape(14.dp)
            )
            Spacer(Modifier.width(8.dp))
            OutlinedButton(onClick = { chooseMusicFiles(player::addFiles) }) { Text("＋  Add files") }
            Spacer(Modifier.width(8.dp))
            OutlinedButton(onClick = { chooseMusicFolderPath(player::addLibraryFolder) }) { Text("Add folder") }
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 12.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            listOf("TRACKS" to "Tracks", "ARTISTS" to "Artists", "ALBUMS" to "Albums", "GENRES" to "Genres").forEach { (key, title) ->
                FilterChip(
                    selected = libraryView == key,
                    onClick = { libraryView = key; selectedGroup = null },
                    label = { Text(title) }
                )
            }
        }
        if (selectedGroup != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { selectedGroup = null }) { Text("← $categoryTitle") }
                Text(selectedGroup.orEmpty(), fontWeight = FontWeight.SemiBold, maxLines = 1)
                Spacer(Modifier.weight(1f))
                Text(selectedTracks.size.toString() + " tracks", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.56f))
            }
        }
        Spacer(Modifier.height(8.dp))
        when {
            visibleTracks.isEmpty() -> EmptyPanel(
                title = if (player.searchQuery.isBlank()) "No music in your library yet" else "No matching tracks",
                subtitle = if (player.searchQuery.isBlank()) "Import audio files or choose a music folder on this PC." else "Try another title, artist, album or genre.",
                action = if (player.searchQuery.isBlank()) "Add music" else null,
                onAction = { chooseMusicFiles(player::addFiles) }
            )
            selectedGroup != null && selectedTracks.isEmpty() -> EmptyPanel(
                "No tracks in this group",
                "Try another library category or search.",
                null
            ) { }
            libraryView == "TRACKS" || selectedGroup != null -> LazyColumn(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                items(selectedTracks, key = { it.identity }) { track -> TrackRow(player, track) }
            }
            else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                items(groupCounts, key = { it.first }) { (name, count) ->
                    Surface(
                        onClick = { selectedGroup = name },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surface
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 15.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                when (libraryView) {
                                    "ARTISTS" -> "♟"
                                    "ALBUMS" -> "▣"
                                    else -> "♫"
                                },
                                fontSize = 20.sp,
                                color = Accent
                            )
                            Spacer(Modifier.width(13.dp))
                            Column(Modifier.weight(1f)) {
                                Text(name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                Text("$count tracks", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
                            }
                            Text("›", fontSize = 22.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.48f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QueuePage(player: DesktopPlayer) {
    var showSaveDialog by remember { mutableStateOf(false) }
    var showYouTubePlaylistPicker by remember { mutableStateOf(false) }
    var playlistName by remember { mutableStateOf("Queue playlist") }
    var destination by remember { mutableStateOf("DEVICE") }
    Column(Modifier.fillMaxSize().padding(horizontal = LocalDesktopContentGutter.current, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Playing queue", fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "Use the arrows to change track order.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                )
            }
            OutlinedButton(
                onClick = {
                    playlistName = "Queue playlist"
                    destination = "DEVICE"
                    showSaveDialog = true
                },
                enabled = player.queue.isNotEmpty() && !player.playlistUploadInProgress
            ) { Text("Save as playlist") }
            Spacer(Modifier.width(8.dp))
            TextButton(onClick = { player.clearQueue() }, enabled = player.queue.isNotEmpty()) { Text("Clear queue") }
        }
        player.playlistActionMessage?.let {
            Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 6.dp))
        }
        Spacer(Modifier.height(12.dp))
        if (player.queue.isEmpty()) {
            EmptyPanel("Your queue is empty", "Add music from your library to build a queue.", "Open library") {
                player.page = DesktopPage.LIBRARY
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                itemsIndexed(player.queue, key = { index, track -> index.toString() + ":" + track.identity }) { index, track ->
                    TrackRow(player, track, index = index, showReorder = true)
                }
            }
        }
    }

    if (showYouTubePlaylistPicker) {
        AlertDialog(
            onDismissRequest = {
                if (!player.playlistUploadInProgress) showYouTubePlaylistPicker = false
            },
            title = { Text("Add queue to YouTube Music") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Choose a playlist in your connected YouTube Music account, or create a new one.",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.58f)
                    )
                    if (player.isLoadingYouTubePlaylists) {
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 18.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Text("Loading playlists…", fontSize = 12.sp)
                        }
                    } else if (player.youtubePlaylistChoices.isEmpty()) {
                        Text(
                            player.playlistActionMessage ?: "No playlists were found.",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f)
                        )
                    } else {
                        LazyColumn(Modifier.heightIn(max = 320.dp)) {
                            items(player.youtubePlaylistChoices, key = { it.id }) { option ->
                                Surface(
                                    onClick = {
                                        player.addQueueToYouTubePlaylist(option.id, option.title)
                                        showYouTubePlaylistPicker = false
                                    },
                                    color = Color.Transparent,
                                    shape = RoundedCornerShape(10.dp)
                                ) {
                                    Row(
                                        Modifier.fillMaxWidth().padding(vertical = 7.dp, horizontal = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Surface(
                                            modifier = Modifier.size(38.dp),
                                            shape = RoundedCornerShape(7.dp),
                                            color = MaterialTheme.colorScheme.surfaceVariant
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Text("♫", color = MaterialTheme.colorScheme.primary)
                                            }
                                        }
                                        Spacer(Modifier.width(10.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(option.title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                            Text(option.songCount ?: "YouTube Music playlist", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
                                        }
                                        Text("＋", color = MaterialTheme.colorScheme.primary, fontSize = 18.sp)
                                    }
                                }
                            }
                        }
                    }
                    TextButton(
                        onClick = {
                            player.createPlaylistFromQueue(playlistName, "YOUTUBE")
                            showYouTubePlaylistPicker = false
                        },
                        enabled = !player.playlistUploadInProgress && player.queue.all { !it.remoteId.isNullOrBlank() }
                    ) { Text("Create new YouTube Music playlist") }
                    TextButton(
                        onClick = { player.loadYouTubeMusicPlaylists() },
                        enabled = !player.isLoadingYouTubePlaylists
                    ) { Text("Refresh playlists") }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { showYouTubePlaylistPicker = false },
                    enabled = !player.playlistUploadInProgress
                ) { Text("Done") }
            }
        )
    }

    if (showSaveDialog) {
        AlertDialog(
            onDismissRequest = { if (!player.playlistUploadInProgress) showSaveDialog = false },
            title = { Text("Save queue as playlist") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = playlistName,
                        onValueChange = { playlistName = it.take(64) },
                        label = { Text("Playlist name") },
                        singleLine = true
                    )
                    Text("Save destination", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(
                            selected = destination == "DEVICE",
                            onClick = { destination = "DEVICE" }
                        )
                        Text("This device")
                        Spacer(Modifier.width(12.dp))
                        RadioButton(
                            selected = destination == "YOUTUBE",
                            onClick = { destination = "YOUTUBE" },
                            enabled = player.queue.all { !it.remoteId.isNullOrBlank() }
                        )
                        Text("YouTube Music")
                    }
                    if (destination == "YOUTUBE" && !DesktopAccountSession.isConnected) {
                        Text("Connect a YouTube Music account in Settings first.", fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                    }
                    Text(
                        if (destination == "YOUTUBE") "Creates a private playlist in your connected YouTube Music account."
                        else "Keeps this playlist on this PC, including local files and repeated queue entries.",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.58f)
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = playlistName.isNotBlank() && !player.playlistUploadInProgress &&
                        (destination != "YOUTUBE" || DesktopAccountSession.isConnected),
                    onClick = {
                        if (destination == "DEVICE") {
                            player.createPlaylistFromQueue(playlistName, "DEVICE")
                            showSaveDialog = false
                        } else {
                            showSaveDialog = false
                            showYouTubePlaylistPicker = true
                            player.loadYouTubeMusicPlaylists()
                        }
                    }
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showSaveDialog = false }, enabled = !player.playlistUploadInProgress) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun LyricsPage(player: DesktopPlayer) {
    val displayedLyrics = player.displayedLyrics
    val timeline = remember(player.currentTrack, displayedLyrics.size, player.showTranslatedLyrics) {
        LineSyncedLyricTimeline.build(displayedLyrics)
    }
    val activeIndex = LineSyncedLyricTimeline.activeLineIndexAtStart(timeline, player.positionMs, player.durationMs)
    Column(
        Modifier.fillMaxSize().padding(horizontal = LocalDesktopContentGutter.current, vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("NOW PLAYING", fontSize = 10.sp, letterSpacing = 2.sp, color = Accent)
        Spacer(Modifier.height(6.dp))
        Text(player.currentTrack?.title ?: "Nothing is playing", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text(
            player.currentTrack?.artist ?: "Choose a track from your library",
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.56f)
        )
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(player.lyricsStatus, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
            Spacer(Modifier.width(10.dp))
            TextButton(
                onClick = player::reloadLyrics,
                enabled = !player.isLyricsLoading && player.currentTrack != null
            ) { Text(if (player.isLyricsLoading) "Searching…" else "Refresh") }
            TextButton(
                onClick = player::translateLyrics,
                enabled = !player.isLyricsTranslating && player.lyrics.isNotEmpty() &&
                    player.lyricsTranslationSettings.enabled
            ) { Text(if (player.isLyricsTranslating) "Translating…" else "Translate") }
            if (player.hasTranslatedLyricsForCurrentTrack) {
                TextButton(
                    onClick = {
                        player.showTranslatedLyrics = !player.showTranslatedLyrics
                    }
                ) { Text(if (player.showTranslatedLyrics) "Original" else "Translation") }
            }
            TextButton(onClick = { player.showLyricsOverlay = true }) { Text("Floating lyrics") }
        }
        Text(
            player.lyricsTranslationStatus,
            modifier = Modifier.fillMaxWidth(),
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.48f)
        )
        Spacer(Modifier.height(12.dp))
        if (displayedLyrics.isEmpty()) {
            EmptyPanel(
                title = if (player.isLyricsLoading) "Looking for lyrics…" else "No lyrics found",
                subtitle = "Quantune checks local .lrc files, then the official YouTube Music lyrics tab when available, followed by LyricsPlus, Bini, SyncLRC, NetEase, LiriQo and LRCLIB. Word-timed results are retained where supplied.",
                action = "Open library",
                onAction = { player.page = DesktopPage.LIBRARY }
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                contentPadding = PaddingValues(vertical = 30.dp)
            ) {
                itemsIndexed(displayedLyrics) { index, line ->
                    val lineIsActive = index == activeIndex && player.lyricsAreSynced
                    val activeColor = MaterialTheme.colorScheme.onSurface
                    val inactiveColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.42f)
                    val rendered = remember(line, player.positionMs, lineIsActive, activeColor, inactiveColor, player.lyricsCadenceEnabled) {
                        buildTimedLyricText(
                            line.content,
                            line.words,
                            player.positionMs,
                            lineIsActive,
                            activeColor,
                            inactiveColor,
                            cadenceEnabled = player.lyricsCadenceEnabled
                        )
                    }
                    Text(
                        rendered,
                        modifier = Modifier.padding(horizontal = LocalDesktopContentGutter.current, vertical = 13.dp),
                        fontSize = if (lineIsActive) 23.sp else 17.sp,
                        lineHeight = if (lineIsActive) 31.sp else 25.sp,
                        fontWeight = if (lineIsActive) FontWeight.Bold else FontWeight.Medium,
                        color = if (lineIsActive) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.42f)
                    )
                }
            }
        }
    }
}

private fun buildTimedLyricText(
    lineText: String,
    words: List<com.dsann.music.data.lyrics.LyricWord>,
    positionMs: Long,
    lineIsActive: Boolean,
    activeColor: Color,
    inactiveColor: Color,
    cadenceEnabled: Boolean = false
) = buildAnnotatedString {
    val spans = buildDesktopKaraokeWordSpans(lineText, words)
    if (spans.isEmpty()) {
        append(lineText)
        return@buildAnnotatedString
    }

    val baseColor = if (lineIsActive) activeColor else inactiveColor
    val sungOffset = if (lineIsActive) calculateDesktopKaraokeOffset(spans, positionMs) else 0f
    val sungBoundary = kotlin.math.floor(sungOffset + 0.5f).toInt().coerceIn(0, lineText.length)
    var cursor = 0

    spans.forEach { span ->
        val start = span.startOffset.coerceIn(cursor, lineText.length)
        val end = span.endOffsetExclusive.coerceIn(start, lineText.length)
        if (start > cursor) {
            withStyle(SpanStyle(color = baseColor)) { append(lineText.substring(cursor, start)) }
        }
        if (end > start) {
            val highlightedEnd = sungBoundary.coerceIn(start, end)
            val isCurrentTimedWord = lineIsActive &&
                positionMs >= span.startTimeMs &&
                positionMs < span.startTimeMs + span.durationMs.coerceAtLeast(1L)
            if (highlightedEnd > start) {
                withStyle(
                    SpanStyle(
                        color = Accent,
                        fontWeight = if (cadenceEnabled && isCurrentTimedWord) FontWeight.ExtraBold else FontWeight.Bold
                    )
                ) { append(lineText.substring(start, highlightedEnd)) }
            }
            if (end > highlightedEnd) {
                withStyle(
                    SpanStyle(
                        color = baseColor,
                        fontWeight = if (cadenceEnabled && isCurrentTimedWord) FontWeight.ExtraBold else FontWeight.Medium
                    )
                ) { append(lineText.substring(highlightedEnd, end)) }
            }
            cursor = end
        }
    }
    if (cursor < lineText.length) {
        withStyle(SpanStyle(color = baseColor)) { append(lineText.substring(cursor)) }
    }
}


@Composable
private fun PlaylistsPage(player: DesktopPlayer) {
    var showCreate by remember { mutableStateOf(false) }
    var playlistName by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().padding(horizontal = LocalDesktopContentGutter.current, vertical = 18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Your playlists", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text(player.playlists.size.toString() + " saved playlists", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
            }
            OutlinedButton(onClick = { choosePlaylistImport(player) }) { Text("Import M3U") }
            Spacer(Modifier.width(8.dp))
            Button(onClick = { playlistName = ""; showCreate = true }) { Text("＋  Create playlist") }
        }
        Spacer(Modifier.height(14.dp))
        if (player.playlists.isEmpty()) {
            EmptyPanel("No playlists yet", "Create a playlist, or import an M3U / M3U8 playlist file.", "Create playlist") {
                showCreate = true
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(player.playlists, key = { it.id }) { playlist ->
                    Surface(
                        onClick = { player.selectedPlaylistId = playlist.id; player.page = DesktopPage.PLAYLIST_DETAIL },
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surface
                    ) {
                        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (playlist.isDownloadedCollection) "⇩" else "▦",
                                fontSize = 24.sp,
                                color = if (playlist.isDownloadedCollection) MaterialTheme.colorScheme.primary else Accent
                            )
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(playlist.name, fontWeight = FontWeight.SemiBold)
                                Text(playlist.trackPaths.size.toString() + " tracks", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
                                if (playlist.isDownloadedCollection) {
                                    Text(
                                        "DOWNLOADED · " + (playlist.downloadFolderPath?.let(::File)?.name ?: "Downloads"),
                                        fontSize = 9.sp,
                                        letterSpacing = 0.7.sp,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                                if (!playlist.youtubePlaylistId.isNullOrBlank() && playlist.hasBeenUploadedToYouTube) {
                                    Text("UPLOADED TO YOUTUBE MUSIC", fontSize = 9.sp, letterSpacing = 0.7.sp, color = MaterialTheme.colorScheme.primary)
                                }
                            }
                            TextButton(onClick = {
                                choosePlaylistExport(playlist.name) { destination ->
                                    if (!player.exportPlaylistFile(playlist.id, destination)) {
                                        player.errorMessage = "This playlist has no available local tracks to export."
                                    }
                                }
                            }) { Text("Export") }
                            TextButton(onClick = { player.removePlaylist(playlist.id) }) { Text("Delete") }
                        }
                    }
                }
            }
        }
    }

    if (showCreate) {
        AlertDialog(
            onDismissRequest = { showCreate = false },
            title = { Text("Create playlist") },
            text = {
                OutlinedTextField(
                    value = playlistName,
                    onValueChange = { playlistName = it.take(64) },
                    singleLine = true,
                    label = { Text("Playlist name") }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (player.createPlaylist(playlistName)) showCreate = false
                    else player.errorMessage = "Enter a unique playlist name."
                }) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { showCreate = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun PlaylistDetailPage(player: DesktopPlayer) {
    var search by remember(player.selectedPlaylistId) { mutableStateOf("") }
    var sortOrder by remember(player.selectedPlaylistId) {
        mutableStateOf(
            runCatching {
                java.util.prefs.Preferences.userRoot()
                    .node("com/dsann/quantune/windows")
                    .get("playlistSort." + player.selectedPlaylistId, "A_Z")
            }.getOrDefault("A_Z")
        )
    }
    var ascending by remember(player.selectedPlaylistId) {
        mutableStateOf(
            runCatching {
                java.util.prefs.Preferences.userRoot()
                    .node("com/dsann/quantune/windows")
                    .getBoolean("playlistAscending." + player.selectedPlaylistId, true)
            }.getOrDefault(true)
        )
    }
    var sortMenuOpen by remember { mutableStateOf(false) }
    var confirmDeleteRemote by remember { mutableStateOf(false) }
    val playlist = player.playlists.firstOrNull { it.id == player.selectedPlaylistId }
    if (playlist == null) {
        EmptyPanel("Playlist not found", "This playlist may have been removed.", "Back to playlists") {
            player.page = DesktopPage.PLAYLISTS
        }
        return
    }
    val preferenceNode = remember { java.util.prefs.Preferences.userRoot().node("com/dsann/quantune/windows") }
    LaunchedEffect(playlist.id, sortOrder, ascending) {
        preferenceNode.put("playlistSort." + playlist.id, sortOrder)
        preferenceNode.putBoolean("playlistAscending." + playlist.id, ascending)
        runCatching { preferenceNode.flush() }
    }
    val tracks = player.tracksFor(playlist)
    val visibleTracks = remember(tracks, search, sortOrder, ascending) {
        val filtered = tracks.filter {
            search.isBlank() || it.title.contains(search, true) || it.artist.contains(search, true)
        }
        val sorted = when (sortOrder) {
            "DATE_ADDED" -> filtered
            "ARTIST" -> filtered.sortedBy { it.artist.lowercase(Locale.ROOT) }
            "DURATION" -> filtered.sortedBy { it.durationMs }
            else -> filtered.sortedBy { it.title.lowercase(Locale.ROOT) }
        }
        if (ascending) sorted else sorted.asReversed()
    }
    Column(Modifier.fillMaxSize().padding(horizontal = LocalDesktopContentGutter.current, vertical = 18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TrackArtwork(tracks.firstOrNull(), 76.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(playlist.name, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 2)
                Text(tracks.size.toString() + " tracks", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
                if (playlist.isDownloadedCollection) {
                    Text(
                        "DOWNLOADED · " + (playlist.downloadFolderPath?.let(::File)?.name ?: "Downloads"),
                        fontSize = 9.sp,
                        letterSpacing = 0.7.sp,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                if (!playlist.youtubePlaylistId.isNullOrBlank() && playlist.hasBeenUploadedToYouTube) {
                    Text("UPLOADED TO YOUTUBE MUSIC", fontSize = 9.sp, letterSpacing = 0.7.sp, color = MaterialTheme.colorScheme.primary)
                } else if (playlist.hasBeenUploadedToYouTube) {
                    Text("PREVIOUSLY UPLOADED", fontSize = 9.sp, letterSpacing = 0.7.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f))
                }
            }
            TextButton(onClick = { player.page = DesktopPage.PLAYLISTS }) { Text("All playlists") }
        }
        if (!playlist.youtubePlaylistId.isNullOrBlank()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { confirmDeleteRemote = true },
                    enabled = !player.playlistUploadInProgress
                ) { Text("Delete YouTube copy") }
                Text("The device copy stays here.", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
            }
        } else {
            OutlinedButton(
                onClick = { player.uploadPlaylistToYouTube(playlist.id) },
                enabled = !player.playlistUploadInProgress && tracks.isNotEmpty() && tracks.all { !it.remoteId.isNullOrBlank() }
            ) { Text(if (player.playlistUploadInProgress) "Uploading…" else "Upload to YouTube Music") }
        }
        player.playlistActionMessage?.let {
            Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 4.dp))
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                label = { Text("Search playlist") }
            )
            Box {
                TextButton(onClick = { sortMenuOpen = true }) { Text("Sort: " + when (sortOrder) {
                    "DATE_ADDED" -> "Date added"
                    "ARTIST" -> "Artist"
                    "DURATION" -> "Duration"
                    else -> "A–Z"
                }) }
                DropdownMenu(expanded = sortMenuOpen, onDismissRequest = { sortMenuOpen = false }) {
                    listOf("A_Z" to "A–Z", "DATE_ADDED" to "Date added", "ARTIST" to "Artist", "DURATION" to "Duration").forEach { (id, label) ->
                        DropdownMenuItem(
                            text = { Text((if (sortOrder == id) "✓  " else "") + label) },
                            leadingIcon = { Text(when (id) { "DATE_ADDED" -> "◷"; "ARTIST" -> "♙"; "DURATION" -> "◴"; else -> "↕" }) },
                            onClick = { sortOrder = id; sortMenuOpen = false }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(if (ascending) "Ascending" else "Ascending") },
                        leadingIcon = { Text("↑") },
                        onClick = { ascending = true }
                    )
                    DropdownMenuItem(
                        text = { Text("Descending") },
                        leadingIcon = { Text("↓") },
                        onClick = { ascending = false }
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        if (visibleTracks.isEmpty()) {
            EmptyPanel(
                if (tracks.isEmpty()) "This playlist is empty" else "No matching tracks",
                if (tracks.isEmpty()) "Open Library and use a track menu to add music." else "Try another search term.",
                if (tracks.isEmpty()) "Open library" else null
            ) { player.page = DesktopPage.LIBRARY }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                itemsIndexed(visibleTracks, key = { index, track -> index.toString() + ":" + track.identity }) { _, track ->
                    TrackRow(player, track, playlistId = playlist.id)
                }
            }
        }
    }

    if (confirmDeleteRemote) {
        AlertDialog(
            onDismissRequest = { confirmDeleteRemote = false },
            title = { Text("Delete YouTube Music playlist?") },
            text = { Text("This deletes the linked online playlist only. The device playlist and its tracks remain on this PC.") },
            confirmButton = {
                Button(onClick = {
                    player.deleteUploadedYouTubePlaylist(playlist.id)
                    confirmDeleteRemote = false
                }, enabled = !player.playlistUploadInProgress) { Text("Delete online copy") }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteRemote = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun DownloadsPage(player: DesktopPlayer) {
    val tracks = player.downloadedTracks.toList()
    val pending = player.pendingDownloadTracks.toList()
    val prefs = remember { java.util.prefs.Preferences.userRoot().node("com/dsann/quantune/windows") }
    var search by remember { mutableStateOf("") }
    var sortOrder by remember { mutableStateOf(prefs.get("downloadsSortOrder", "A_Z")) }
    var ascending by remember { mutableStateOf(prefs.getBoolean("downloadsSortAscending", true)) }
    var sortMenuOpen by remember { mutableStateOf(false) }
    LaunchedEffect(sortOrder, ascending) {
        prefs.put("downloadsSortOrder", sortOrder)
        prefs.putBoolean("downloadsSortAscending", ascending)
        runCatching { prefs.flush() }
    }
    val visibleTracks = remember(tracks, search, sortOrder, ascending) {
        val filtered = tracks.filter {
            search.isBlank() || it.title.contains(search, true) || it.artist.contains(search, true)
        }
        val sorted = when (sortOrder) {
            "DATE_ADDED" -> filtered.sortedBy { it.file.lastModified() }
            "ARTIST" -> filtered.sortedBy { it.artist.lowercase(Locale.ROOT) }
            "DURATION" -> filtered.sortedBy { it.durationMs }
            else -> filtered.sortedBy { it.title.lowercase(Locale.ROOT) }
        }
        if (ascending) sorted else sorted.asReversed()
    }
    Column(Modifier.fillMaxSize().padding(horizontal = LocalDesktopContentGutter.current, vertical = 18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Downloads", fontSize = 21.sp, fontWeight = FontWeight.Bold)
                Text(
                    visibleTracks.size.toString() + " of " + tracks.size + " saved tracks · " + formatBytes(player.downloadsSizeBytes()),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                )
            }
            Box {
                OutlinedButton(onClick = { sortMenuOpen = true }) { Text("Sort") }
                DropdownMenu(expanded = sortMenuOpen, onDismissRequest = { sortMenuOpen = false }) {
                    listOf("A_Z" to "A–Z", "DATE_ADDED" to "Date added", "ARTIST" to "Artist", "DURATION" to "Duration").forEach { (id, label) ->
                        DropdownMenuItem(
                            text = { Text((if (sortOrder == id) "✓  " else "   ") + label) },
                            leadingIcon = { Text(when (id) { "DATE_ADDED" -> "◷"; "ARTIST" -> "♙"; "DURATION" -> "◴"; else -> "↕" }) },
                            onClick = { sortOrder = id; sortMenuOpen = false }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(if (ascending) "↑  Ascending" else "   Ascending") },
                        onClick = { ascending = true }
                    )
                    DropdownMenuItem(
                        text = { Text(if (!ascending) "↓  Descending" else "   Descending") },
                        onClick = { ascending = false }
                    )
                }
            }
        }
        OutlinedTextField(
            value = search,
            onValueChange = { search = it },
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 8.dp),
            singleLine = true,
            label = { Text("Search downloads") }
        )
        Text(
            player.downloadStatusMessage,
            modifier = Modifier.padding(top = 2.dp, bottom = 10.dp),
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
        )
        if (tracks.isEmpty() && pending.isEmpty()) {
            EmptyPanel(
                "No offline downloads",
                "Use a YouTube Music search result's menu and choose Download for offline playback.",
                "Discover music",
                { player.page = DesktopPage.EXPLORE }
            )
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                if (pending.isNotEmpty()) {
                    item(key = "pending-download-heading") {
                        Text("In progress / waiting to resume", fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(top = 8.dp, bottom = 4.dp))
                    }
                    items(pending, key = { "pending:" + it.identity }) {
                        TrackRow(player, it, showDownloadActions = true)
                    }
                }
                if (visibleTracks.isNotEmpty()) {
                    item(key = "saved-download-heading") {
                        Text("Available offline", fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
                    }
                    items(visibleTracks, key = { "saved:" + it.identity }) {
                        TrackRow(player, it, showDownloadActions = true)
                    }
                } else if (tracks.isNotEmpty()) {
                    item(key = "no-download-match") {
                        Text("No downloads match this search.", color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackCollectionPage(player: DesktopPlayer, title: String, tracks: List<Track>) {
    Column(Modifier.fillMaxSize().padding(horizontal = LocalDesktopContentGutter.current, vertical = 18.dp)) {
        Text(title, fontSize = 21.sp, fontWeight = FontWeight.Bold)
        Text(tracks.size.toString() + " tracks", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
        Spacer(Modifier.height(12.dp))
        if (tracks.isEmpty()) {
            EmptyPanel("Nothing here yet", "Tracks you like or play will appear here.", null, {})
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                items(tracks, key = { it.identity }) { TrackRow(player, it) }
            }
        }
    }
}

@Composable
private fun ListenTogetherPage(player: DesktopPlayer, room: DesktopListenTogetherClient) {
    var username by remember { mutableStateOf("Listener") }
    var code by remember { mutableStateOf("") }
    var serverUrl by remember { mutableStateOf(DesktopListenTogetherClient.DEFAULT_SERVER) }
    var localEndpoint by remember { mutableStateOf("") }
    var localPin by remember { mutableStateOf("") }
    var chatText by remember { mutableStateOf("") }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = LocalDesktopContentGutter.current, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Listen Together", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text(
                    "Listen in sync with friends in a shared room.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.56f)
                )
            }
            if (room.isInRoom) {
                TextButton(onClick = { room.leaveRoom() }) { Text("Leave room") }
            }
        }

        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        room.connectionState.uppercase(),
                        fontSize = 10.sp,
                        letterSpacing = 1.1.sp,
                        fontWeight = FontWeight.Bold,
                        color = when (room.connectionState) {
                            "Connected" -> Color(0xFF57B88A)
                            "Reconnecting", "Connecting" -> Accent
                            else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                        }
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(room.statusMessage, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f))
                }

                if (!room.isInRoom) {
                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it.take(32) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Your display name") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = serverUrl,
                        onValueChange = { serverUrl = it.take(300) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Room server") },
                        singleLine = true
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = {
                                runCatching { room.createRoom(username, serverUrl) }
                                    .onFailure { player.errorMessage = it.message ?: "Could not create room." }
                            },
                            enabled = room.connectionState == "Disconnected" || room.connectionState == "Connection error"
                        ) { Text("Create room") }
                        OutlinedTextField(
                            value = code,
                            onValueChange = { code = it.uppercase().filter { c -> c.isLetterOrDigit() }.take(12) },
                            modifier = Modifier.weight(1f),
                            label = { Text("Room code") },
                            singleLine = true
                        )
                        Button(
                            onClick = {
                                runCatching { room.joinRoom(code, username, serverUrl) }
                                    .onFailure { player.errorMessage = it.message ?: "Could not join room." }
                            },
                            enabled = code.isNotBlank() &&
                                (room.connectionState == "Disconnected" || room.connectionState == "Connection error")
                        ) { Text("Join") }
                    }
                    Text(
                        "Online rooms use the relay server; every join request needs host approval.",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                    )
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    Text("LOCAL WI-FI ROOM", fontSize = 10.sp, letterSpacing = 1.2.sp, color = Accent)
                    Text(
                        "Connect directly over the same Wi-Fi or hotspot. Nearby rooms are discovered with mDNS; no internet relay is used.",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = {
                                runCatching { room.createLocalRoom(username) }
                                    .onFailure { player.errorMessage = it.message ?: "Could not start a local room." }
                            },
                            enabled = !room.joinPending &&
                                (room.connectionState == "Disconnected" || room.connectionState == "Connection error")
                        ) { Text("Create local room") }
                        OutlinedButton(
                            onClick = room::discoverLocalRooms,
                            enabled = !room.joinPending
                        ) { Text("Find nearby rooms") }
                    }
                    Text(
                        room.localDiscoveryStatus,
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                    )
                    OutlinedTextField(
                        value = localPin,
                        onValueChange = { localPin = it.filter(Char::isDigit).take(6) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Six-digit PIN shown by the host") },
                        singleLine = true
                    )
                    room.discoveredLocalRooms.forEach { discovered ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(discovered.serviceName, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                                    Text(discovered.endpoint, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
                                }
                                Button(
                                    onClick = {
                                        runCatching { room.joinLocalRoom(discovered.copy(pin = localPin), username) }
                                            .onFailure { player.errorMessage = it.message ?: "Could not join the local room." }
                                    },
                                    enabled = localPin.length == 6 && !room.joinPending &&
                                        (room.connectionState == "Disconnected" || room.connectionState == "Connection error")
                                ) { Text("Join") }
                            }
                        }
                    }
                    OutlinedTextField(
                        value = localEndpoint,
                        onValueChange = { localEndpoint = it.take(180) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Manual host address (IP:port)") },
                        singleLine = true
                    )
                    Button(
                        onClick = {
                            runCatching { room.joinLocalRoom(localEndpoint, localPin, username) }
                                .onFailure { player.errorMessage = it.message ?: "Could not join the local room." }
                        },
                        enabled = localEndpoint.isNotBlank() && localPin.length == 6 &&
                            !room.joinPending &&
                            (room.connectionState == "Disconnected" || room.connectionState == "Connection error")
                    ) { Text("Join by address") }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(if (room.isLocalRoom) "LOCAL ROOM PIN" else "ROOM CODE", fontSize = 10.sp, letterSpacing = 1.3.sp, color = Accent)
                            Text(room.roomCode.orEmpty(), fontSize = 30.sp, fontWeight = FontWeight.Bold)
                            Text(
                                when {
                                    room.isLocalRoom && room.role == "HOST" -> "You are the local host"
                                    room.isLocalRoom -> "Connected to a local host"
                                    room.role == "HOST" -> "You are the host"
                                    else -> "You are a guest"
                                },
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                            )
                            if (room.localAddress != null) {
                                Text("Host address: " + room.localAddress, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.58f))
                            }
                        }
                        TextButton(onClick = {
                            java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(
                                java.awt.datatransfer.StringSelection(room.roomCode.orEmpty()), null
                            )
                        }) { Text("Copy code") }
                        if (room.role == "HOST") {
                            Button(
                                onClick = { player.shareCurrentRoomPlayback(room) },
                                enabled = player.currentTrack != null
                            ) { Text(if (room.isLocalRoom) "Share current track / file" else "Share current track") }
                        } else {
                            FilledTonalButton(
                                onClick = player::togglePlayPause,
                                enabled = player.currentTrack != null
                            ) { Text(if (player.isPlaying) "Pause shared track" else "Play shared track") }
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Text("LISTENERS (${room.roomUsers.size})", fontSize = 10.sp, letterSpacing = 1.2.sp, color = Accent)
                    room.roomUsers.forEach { name ->
                        Text(name, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f))
                    }
                    if (room.role == "HOST" && room.joinRequests.isNotEmpty()) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Text("JOIN REQUESTS", fontSize = 10.sp, letterSpacing = 1.2.sp, color = Accent)
                        room.joinRequests.forEach { request ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(request.username, modifier = Modifier.weight(1f), fontSize = 13.sp)
                                TextButton(onClick = { room.rejectJoin(request.userId) }) { Text("Decline") }
                                Button(onClick = { room.approveJoin(request.userId) }) { Text("Approve") }
                            }
                        }
                    }
                }
            }
        }

        if (room.isInRoom) {
            val playback = room.remotePlayback
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("SHARED PLAYBACK", fontSize = 10.sp, letterSpacing = 1.2.sp, color = Accent)
                    Text(playback?.track?.title ?: player.currentTrack?.title ?: "No track shared yet", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        playback?.track?.artist ?: player.currentTrack?.artist ?: "The host can start a YouTube Music track.",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.58f)
                    )
                    if (playback != null) {
                        Text(
                            if (playback.isPlaying) "Playing · synchronized with host" else "Paused by room state",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f)
                        )
                    }
                    if (room.role == "HOST") {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = {
                                room.sendHostQueue(player.upcomingSharedRoomQueue())
                            }) { Text("Share queue") }
                            OutlinedButton(onClick = { player.togglePlayPause() }, enabled = player.currentTrack != null) {
                                Text(if (player.isPlaying) "Pause everyone" else "Play everyone")
                            }
                        }
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("ROOM CHAT", fontSize = 10.sp, letterSpacing = 1.2.sp, color = Accent, modifier = Modifier.weight(1f))
                        if (room.unreadChatCount > 0) {
                            Text("${room.unreadChatCount} unread", fontSize = 10.sp, color = Accent)
                            TextButton(onClick = room::markChatRead) { Text("Mark read") }
                        }
                    }
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 80.dp, max = 220.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(room.chatMessages, key = { it.id }) { chat ->
                            Column {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(chat.senderName, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        java.text.SimpleDateFormat("HH:mm", Locale.getDefault()).format(java.util.Date(chat.timestampMs)),
                                        fontSize = 9.sp,
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.42f)
                                    )
                                }
                                Text(chat.text, fontSize = 12.sp, lineHeight = 17.sp)
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = chatText,
                            onValueChange = { chatText = it.take(500) },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            placeholder = { Text("Message the room") }
                        )
                        Spacer(Modifier.width(8.dp))
                        Button(
                            onClick = {
                                if (room.sendChatMessage(chatText)) chatText = ""
                            },
                            enabled = room.isChatAvailable && chatText.isNotBlank()
                        ) { Text("Send") }
                    }
                }
            }
        }
    }
}

@Composable
private fun SongRecognitionPage(player: DesktopPlayer) {
    val song = player.recognizedSong
    Column(
        Modifier.fillMaxSize().padding(horizontal = LocalDesktopContentGutter.current, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("SONG RECOGNITION", fontSize = 10.sp, letterSpacing = 2.sp, color = Accent)
        Spacer(Modifier.height(12.dp))
        Text("What’s playing?", fontSize = 28.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(
            "Quantune listens through your Windows default microphone, creates a fingerprint on this PC, and sends only that fingerprint for matching.",
            modifier = Modifier.widthIn(max = 560.dp),
            fontSize = 13.sp,
            lineHeight = 19.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f)
        )
        Spacer(Modifier.height(22.dp))
        FilledTonalButton(
            onClick = player::startSongRecognition,
            enabled = !player.isRecognizing
        ) {
            Text(if (player.isRecognizing) "Listening…" else "Start recognition")
        }
        Spacer(Modifier.height(12.dp))
        Text(
            player.recognitionStatus,
            modifier = Modifier.widthIn(max = 560.dp),
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
        )
        if (song != null) {
            Spacer(Modifier.height(24.dp))
            Surface(
                modifier = Modifier.widthIn(max = 600.dp).fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surface
            ) {
                Column(Modifier.padding(22.dp)) {
                    Text("MATCH FOUND", fontSize = 10.sp, letterSpacing = 1.5.sp, color = Accent)
                    Spacer(Modifier.height(8.dp))
                    Text(song.title, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Text(song.artist, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f))
                    song.album?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)) }
                    song.releaseDate?.let { Text("Released: " + it, fontSize = 11.sp) }
                    song.genre?.let { Text("Genre: " + it, fontSize = 11.sp) }
                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.wrapContentWidth()) {
                        song.shazamUrl?.let { TextButton(onClick = { openExternalUrl(it) }) { Text("Shazam") } }
                        song.appleMusicUrl?.let { TextButton(onClick = { openExternalUrl(it) }) { Text("Apple Music") } }
                        song.spotifyUrl?.let { TextButton(onClick = { openExternalUrl(it) }) { Text("Spotify") } }
                    }
                }
            }
        }
        Spacer(Modifier.height(18.dp))
        Text(
            "Windows microphone access is controlled by Windows privacy settings. Quantune does not store the captured microphone audio.",
            modifier = Modifier.widthIn(max = 560.dp),
            fontSize = 11.sp,
            lineHeight = 16.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
        )
    }
}

private fun openExternalUrl(value: String) {
    runCatching {
        val uri = java.net.URI(value)
        require(uri.scheme == "https" || uri.scheme == "http")
        if (java.awt.Desktop.isDesktopSupported()) {
            java.awt.Desktop.getDesktop().browse(uri)
        }
    }
}

@Composable
private fun SettingsPage(player: DesktopPlayer) {
    var accountConnected by remember(DesktopAccountSession.sessionVersion) { mutableStateOf(DesktopAccountSession.isConnected) }
    var translationSettings by remember { mutableStateOf(player.lyricsTranslationSettings) }
    var showTranslationConfiguration by remember { mutableStateOf(false) }
    var translationProviderMenuOpen by remember { mutableStateOf(false) }
    var translationModeMenuOpen by remember { mutableStateOf(false) }
    var translationFormalityMenuOpen by remember { mutableStateOf(false) }
    var translationApiKey by remember { mutableStateOf("") }
    var translationKeySaved by remember(translationSettings.provider) {
        mutableStateOf(DesktopAiLyricsTranslationSecretStore.hasKey(translationSettings.provider))
    }
    val cachePreferences = remember { java.util.prefs.Preferences.userRoot().node("com/dsann/quantune/windows") }
    var showCachedTracks by remember { mutableStateOf(false) }
    var cacheSearch by remember { mutableStateOf("") }
    var cacheSortOrder by remember { mutableStateOf(cachePreferences.get("onlineCacheSortOrder", "DATE_ADDED")) }
    var cacheAscending by remember { mutableStateOf(cachePreferences.getBoolean("onlineCacheSortAscending", false)) }
    var cacheSortMenuOpen by remember { mutableStateOf(false) }
    var cacheActionsMenuOpen by remember { mutableStateOf(false) }
    var cachedTracks by remember { mutableStateOf(player.onlineCachedTracks()) }
    LaunchedEffect(cacheSortOrder, cacheAscending) {
        cachePreferences.put("onlineCacheSortOrder", cacheSortOrder)
        cachePreferences.putBoolean("onlineCacheSortAscending", cacheAscending)
        runCatching { cachePreferences.flush() }
    }
    LaunchedEffect(showCachedTracks) {
        if (showCachedTracks) cachedTracks = player.onlineCachedTracks()
    }
    val visibleCachedTracks = remember(cachedTracks, cacheSearch, cacheSortOrder, cacheAscending) {
        val filtered = cachedTracks.filter {
            cacheSearch.isBlank() || it.title.contains(cacheSearch, true) || it.artist.contains(cacheSearch, true)
        }
        val sorted = when (cacheSortOrder) {
            "ARTIST" -> filtered.sortedBy { it.artist.lowercase(Locale.ROOT) }
            "DURATION" -> filtered.sortedBy { it.durationMs }
            "A_Z" -> filtered.sortedBy { it.title.lowercase(Locale.ROOT) }
            else -> filtered.sortedBy { it.file.lastModified() }
        }
        if (cacheAscending) sorted else sorted.asReversed()
    }
    var settingsDestination by remember { mutableStateOf("OVERVIEW") }
    if (settingsDestination == "OVERVIEW") {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = LocalDesktopContentGutter.current, vertical = 18.dp)
        ) {
            Text("YOUR LISTENING SPACE", fontSize = 10.sp, letterSpacing = 1.7.sp, color = Accent, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(4.dp))
            Text("Settings", fontSize = 25.sp, fontWeight = FontWeight.Bold)
            Text(
                "Make Quantune look and sound the way you like.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.58f)
            )
            Spacer(Modifier.height(20.dp))
            LibraryDestinationTile(
                "Appearance",
                "Theme and visual presentation",
                "✦",
                Modifier.fillMaxWidth().heightIn(min = 94.dp)
            ) { settingsDestination = "APPEARANCE" }
            Spacer(Modifier.height(14.dp))
            Text("LISTENING & CONTROL", fontSize = 10.sp, letterSpacing = 1.4.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.52f), fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(9.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LibraryDestinationTile("Playback", "Playback behaviour and resolvers", "▶", Modifier.weight(1f)) { settingsDestination = "PLAYBACK" }
                LibraryDestinationTile("Lyrics", "Lyrics and translation options", "♪", Modifier.weight(1f)) { settingsDestination = "LYRICS" }
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LibraryDestinationTile("Audio", "Equalizer and visualizer", "▥", Modifier.weight(1f)) { settingsDestination = "AUDIO" }
                LibraryDestinationTile("Controls", "Keyboard shortcuts and player actions", "Controls", Modifier.weight(1f)) { settingsDestination = "CONTROLS" }
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LibraryDestinationTile("Account & Windows", "YouTube Music login and desktop integration", "◉", Modifier.weight(1f)) { settingsDestination = "ACCOUNT" }
                LibraryDestinationTile("Storage & migration", "Cache, Android import and saved data", "▣", Modifier.weight(1f)) { settingsDestination = "STORAGE" }
            }
            Spacer(Modifier.height(14.dp))
            Text("BACKUP & SUPPORT", fontSize = 10.sp, letterSpacing = 1.4.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.52f), fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(9.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LibraryDestinationTile("Backup & Restore", "Export or recover settings and library data", "⇄", Modifier.weight(1f)) { settingsDestination = "BACKUP" }
                LibraryDestinationTile("Feedback", "Report issues and request features", "↗", Modifier.weight(1f)) { settingsDestination = "FEEDBACK" }
            }
            Spacer(Modifier.height(14.dp))
            Text("LIBRARY & SUPPORT", fontSize = 10.sp, letterSpacing = 1.4.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.52f), fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(9.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LibraryDestinationTile("About Quantune", "Version and Windows capabilities", "ⓘ", Modifier.weight(1f)) { settingsDestination = "ABOUT" }
                Spacer(Modifier.weight(1f))
            }
            Spacer(Modifier.height(24.dp))
        }
    } else {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = LocalDesktopContentGutter.current, vertical = 18.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { settingsDestination = "OVERVIEW" }) { Text("← Settings") }
                Spacer(Modifier.weight(1f))
                Text(
                    when (settingsDestination) {
                        "APPEARANCE" -> "Appearance"
                        "ACCOUNT" -> "Account & Windows"
                        "PLAYBACK" -> "Playback"
                        "LYRICS" -> "Lyrics"
                        "AUDIO" -> "Audio"
                        "CONTROLS" -> "Controls"
                        "STORAGE" -> "Storage & migration"
                        "BACKUP" -> "Backup & Restore"
                        "FEEDBACK" -> "Feedback & Bug Reports"
                        else -> "About Quantune"
                    },
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(Modifier.height(8.dp))
            when (settingsDestination) {
                "APPEARANCE" -> { AppearanceSettingsPage(player) }
                "BACKUP" -> { BackupRestoreSettingsPage(player) }
                "FEEDBACK" -> { FeedbackSettingsPage() }
                "ACCOUNT" -> {
        Text("Windows integration", fontSize = 19.sp, fontWeight = FontWeight.Bold)
        SettingRow(
            "YouTube Music account",
            "Connect in the embedded browser. Quantune stores the session encrypted for this Windows user."
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (DesktopAccountSession.isConnected && accountConnected) "Connected" else "Sign in required",
                    fontSize = 11.sp,
                    color = if (accountConnected) Color(0xFF57B88A)
                    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                )
                Spacer(Modifier.width(8.dp))
                if (DesktopAccountSession.isConnected && accountConnected) {
                    OutlinedButton(onClick = {
                        DesktopAccountSession.disconnect()
                        accountConnected = false
                        if (player.playbackResolverPreference == "ACCOUNT") {
                            player.playbackResolverStatus = "Account disconnected. Automatic playback will use anonymous resolvers."
                        }
                    }) { Text("Disconnect") }
                } else {
                    Button(onClick = {
                        DesktopAccountSession.openSignInWindow {
                            accountConnected = DesktopAccountSession.isConnected
                            if (accountConnected) {
                                player.playbackResolverStatus = "YouTube Music signed-in resolver is ready."
                            }
                        }
                    }) { Text("Connect") }
                }
            }
        }
        SettingsGroupHeading("Data Saving")
        SettingSwitchRow(
            "Data Saver",
            "Reduce audio streaming bitrate to at most 128 kbps and request smaller album artwork.",
            player.dataSaverEnabled
        ) { player.updateDataSaverEnabled(it) }
        SettingsGroupHeading("Playlists & privacy")
        SettingSwitchRow(
            "Pause Listening History",
            "Stop saving the songs you listen to for recommendations and recent history.",
            player.pauseListeningHistory
        ) { player.updatePauseListeningHistory(it) }
        HorizontalDivider(Modifier.padding(vertical = 12.dp))
        SettingRow("Floating mini-player", "Keep a compact player window above other apps.") {
            Switch(checked = player.showMiniPlayerWindow, onCheckedChange = { player.showMiniPlayerWindow = it })
        }
        SettingRow("Floating lyrics", "Show synchronized lyrics in an always-on-top window.") {
            Switch(checked = player.showLyricsOverlay, onCheckedChange = { player.showLyricsOverlay = it })
        }
        Text(
            "Closing the main window sends Quantune to the notification area when the Windows system tray is available. Audio keeps playing.",
            fontSize = 11.sp,
            lineHeight = 16.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.56f)
        )
        Spacer(Modifier.height(8.dp))
        var updateStatus by remember { mutableStateOf("Check whether a newer Windows release is available.") }
        var updateResult by remember { mutableStateOf<DesktopWindowsUpdateResult?>(null) }
        var isCheckingUpdates by remember { mutableStateOf(false) }
        var isDownloadingUpdate by remember { mutableStateOf(false) }
        var downloadedUpdateInstaller by remember { mutableStateOf<File?>(null) }
        val updateScope = rememberCoroutineScope()
        SettingRow(
            "Quantune for Windows updates",
            "Installed version " + DesktopBuildMetadata.version + ". Check the Windows release channel without mixing Android APK versions."
        ) {
            OutlinedButton(
                enabled = !isCheckingUpdates,
                onClick = {
                    updateScope.launch {
                        isCheckingUpdates = true
                        updateStatus = "Checking Windows releases…"
                        updateResult = null
                        val result = withContext(Dispatchers.IO) {
                            runCatching { DesktopWindowsUpdateService.check(DesktopBuildMetadata.version) }
                                .getOrElse { error ->
                                    DesktopWindowsUpdateResult(
                                        currentVersion = DesktopBuildMetadata.version,
                                        message = error.message ?: "Could not check for Windows updates."
                                    )
                                }
                        }
                        updateResult = result
                        updateStatus = result.message
                        isCheckingUpdates = false
                    }
                }
            ) {
                Text(if (isCheckingUpdates) "Checking…" else "Check for updates")
            }
        }
        Text(
            updateStatus,
            modifier = Modifier.padding(start = 2.dp),
            fontSize = 11.sp,
            lineHeight = 16.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f)
        )
        updateResult?.let { availableUpdate ->
            if (availableUpdate.updateAvailable) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(
                        enabled = !isDownloadingUpdate && availableUpdate.installerUrl != null &&
                            availableUpdate.installerSha256 != null,
                        onClick = {
                            updateScope.launch {
                                isDownloadingUpdate = true
                                downloadedUpdateInstaller = null
                                updateStatus = "Downloading and verifying the Windows installer ZIP…"
                                val result = withContext(Dispatchers.IO) {
                                    runCatching { DesktopWindowsUpdateService.downloadAndVerifyInstaller(availableUpdate) }
                                }
                                result.onSuccess { installer ->
                                    downloadedUpdateInstaller = installer
                                    updateStatus = "Installer ZIP verified. MSI is ready: " + installer.name + " (EXE alternative is in the same folder)."
                                }.onFailure { error ->
                                    updateStatus = error.message ?: "Could not download the Windows installer."
                                }
                                isDownloadingUpdate = false
                            }
                        }
                    ) {
                        Text(if (isDownloadingUpdate) "Downloading…" else "Download and verify installer ZIP")
                    }
                    availableUpdate.releaseUrl?.let { url ->
                        OutlinedButton(onClick = { openExternalUrl(url) }) { Text("Release page") }
                    }
                }
                downloadedUpdateInstaller?.let { installer ->
                    OutlinedButton(
                        onClick = {
                            runCatching { java.awt.Desktop.getDesktop().open(installer) }
                                .onFailure { error ->
                                    updateStatus = error.message ?: "Windows could not open the downloaded installer."
                                }
                        }
                    ) { Text("Open MSI installer to update") }
                    Text(
                        "The installer opens only after you press this button. Windows controls the installation prompt.",
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.52f)
                    )
                }
            }
        }

        HorizontalDivider(Modifier.padding(vertical = 18.dp))
                }
                "PLAYBACK" -> {
        var resolverMenuExpanded by remember { mutableStateOf(false) }
        var sleepTimerDialogVisible by remember { mutableStateOf(false) }
        var sleepTimerMinutes by remember { mutableIntStateOf(60) }
        Text("Playback", fontSize = 19.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp))
        SettingRow(
            "Online playback resolver",
            "Automatic follows the adaptive route order. A chosen resolver is tried first; other Windows routes remain available as fallback."
        ) {
            Box {
                OutlinedButton(onClick = { resolverMenuExpanded = true }) {
                    Text(
                        when (player.playbackResolverPreference) {
                            "NEWPIPE" -> "NewPipe"
                            "ACCOUNT" -> "Signed-in clients"
                            "INNERTUBE" -> "InnerTube"
                            "VISIONOS" -> "VisionOS"
                            "WEB_REMIX" -> "Web Remix"
                            "COMPATIBLE" -> "Compatible AAC"
                            else -> "Automatic"
                        }
                    )
                }
                DropdownMenu(
                    expanded = resolverMenuExpanded,
                    onDismissRequest = { resolverMenuExpanded = false }
                ) {
                    listOf(
                        "AUTO" to "Automatic",
                        "NEWPIPE" to "NewPipe",
                        "ACCOUNT" to "Signed-in clients",
                        "INNERTUBE" to "InnerTube",
                        "VISIONOS" to "VisionOS",
                        "WEB_REMIX" to "Web Remix",
                        "COMPATIBLE" to "Compatible AAC fallback"
                    ).forEach { (id, label) ->
                        DropdownMenuItem(
                            text = { Text(label) },
                            leadingIcon = { Text(when (id) {
                                "AUTO" -> "✧"
                                "ACCOUNT" -> "♙"
                                "NEWPIPE" -> "▶"
                                "INNERTUBE" -> "◉"
                                "VISIONOS" -> "◈"
                                "WEB_REMIX" -> "▣"
                                else -> "♫"
                            }) },
                            onClick = {
                                player.updatePlaybackResolverPreference(id)
                                resolverMenuExpanded = false
                            }
                        )
                    }
                }
            }
        }
        Text(
            player.playbackResolverStatus,
            modifier = Modifier.padding(start = 2.dp, bottom = 5.dp),
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.58f)
        )
        SettingRow("Repeat current track", "Start the current track again when it finishes.") {
            Switch(checked = player.repeatOne, onCheckedChange = { player.repeatOne = it; player.persistSettings() })
        }
        SettingRow("Shuffle queue", "Choose the next queued track randomly.") {
            Switch(checked = player.shuffle, onCheckedChange = { player.shuffle = it; player.persistSettings() })
        }
        SettingRow("Gapless playback", "Preload the next local or cached track and switch at the track boundary.") {
            Switch(
                checked = player.gaplessPlaybackEnabled,
                onCheckedChange = player::updateGaplessPlaybackEnabled
            )
        }
        SettingRow("Crossfade", "Blend the outgoing and incoming local or cached tracks. Direct online streams keep their streaming engine.") {
            Switch(
                checked = player.crossfadeEnabled,
                onCheckedChange = player::updateCrossfadeEnabled
            )
        }
        if (player.crossfadeEnabled) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Crossfade duration", modifier = Modifier.width(132.dp), fontSize = 11.sp)
                Slider(
                    value = player.crossfadeDurationMs.toFloat() / 1000f,
                    onValueChange = { player.setCrossfadeDuration(it.toLong() * 1000L) },
                    valueRange = 1f..12f,
                    steps = 10,
                    modifier = Modifier.weight(1f).height(30.dp)
                )
                Text(
                    "${player.crossfadeDurationMs / 1000L}s",
                    modifier = Modifier.width(36.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.End,
                    fontSize = 10.sp
                )
            }
        }
        Text("Playback behaviour", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        SettingRow(
            "Sleep timer",
            when (player.sleepTimerMode) {
                "END_OF_SONG" -> "Active · stop at the end of the current track"
                "END_OF_QUEUE" -> "Active · stop at the end of the queue"
                "CUSTOM" -> {
                    val remaining = ((player.sleepTimerEndTime - System.currentTimeMillis()).coerceAtLeast(0L) / 60_000L)
                    "Active · " + remaining + " min remaining"
                }
                else -> "Stop after a chosen time, current track or queue"
            }
        ) {
            Button(onClick = { sleepTimerDialogVisible = true }) { Text("Configure") }
        }
        SettingRow("Autoplay", "Continue with recommended music when the current queue ends.") {
            Switch(checked = player.autoplayEnabled, onCheckedChange = { player.autoplayEnabled = it; player.persistSettings() })
        }
        SettingRow("Audio focus", "Pause or lower playback when another Windows app takes audio focus.") {
            Switch(checked = player.audioFocusEnabled, onCheckedChange = { player.audioFocusEnabled = it; player.persistSettings() })
        }
        SettingChoiceRow("Playback quality", "Preferred bitrate when the stream resolver exposes multiple choices.", player.audioQuality,
            listOf("Auto", "64 kbps", "96 kbps", "128 kbps", "160 kbps", "192 kbps", "256 kbps", "320 kbps")) {
            player.audioQuality = it
            player.persistSettings()
        }
        SettingChoiceRow("Download format", "Preferred audio format for offline downloads when available.", player.downloadAudioFormat,
            listOf("m4a", "mp3", "opus", "flac")) {
            player.downloadAudioFormat = it
            player.persistSettings()
        }
        SettingChoiceRow("Download quality", "Preferred bitrate for offline audio when the source supports it.", player.downloadBitrate,
            listOf("64 kbps", "96 kbps", "128 kbps", "160 kbps", "192 kbps", "256 kbps", "320 kbps")) {
            player.downloadBitrate = it
            player.persistSettings()
        }
        SettingChoiceRow(
            "Animation smoothness",
            "Choose how often the player visualizer and UI animation update.",
            when (player.playerFrameRate) {
                20 -> "Battery saver"
                30 -> "Balanced"
                40 -> "Smooth"
                60 -> "Very smooth"
                else -> "Device default"
            },
            listOf("Device default", "Battery saver", "Balanced", "Smooth", "Very smooth")
        ) {
            player.playerFrameRate = when (it) {
                "Battery saver" -> 20
                "Balanced" -> 30
                "Smooth" -> 40
                "Very smooth" -> 60
                else -> 0
            }
            player.persistSettings()
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Page transition speed", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text("Control how quickly screens slide between destinations.", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
            }
            Text(String.format(Locale.US, "%.2f×", player.pageTransitionSpeed), fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
        }
        Slider(
            value = player.pageTransitionSpeed,
            onValueChange = { player.pageTransitionSpeed = it },
            onValueChangeFinished = player::persistSettings,
            valueRange = 0.5f..1.5f,
            steps = 3
        )
        if (sleepTimerDialogVisible) {
            AlertDialog(
                onDismissRequest = { sleepTimerDialogVisible = false },
                title = { Text("Sleep Timer") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            when (player.sleepTimerMode) {
                                "END_OF_SONG" -> "Currently set to stop at the end of the current track."
                                "END_OF_QUEUE" -> "Currently set to stop when the queue finishes."
                                "CUSTOM" -> {
                                    val remaining = ((player.sleepTimerEndTime - System.currentTimeMillis()).coerceAtLeast(0L) / 60_000L)
                                    "Custom countdown · " + remaining + " minutes remaining."
                                }
                                else -> "Set a countdown or stop at the end of a track or queue."
                            },
                            fontSize = 12.sp
                        )
                        Text(
                            "Custom timer · " + sleepTimerMinutes + " minutes",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Slider(
                            value = sleepTimerMinutes.toFloat(),
                            onValueChange = { sleepTimerMinutes = it.toInt().coerceIn(60, 300) },
                            valueRange = 60f..300f,
                            steps = 3
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("1 hour", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
                            Text("5 hours", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
                        }
                    }
                },
                confirmButton = {
                    Column(horizontalAlignment = Alignment.End) {
                        Button(onClick = {
                            player.startCustomSleepTimer(sleepTimerMinutes)
                            sleepTimerDialogVisible = false
                        }) { Text("Start countdown") }
                        TextButton(onClick = {
                            player.updateSleepTimerMode("END_OF_SONG")
                            sleepTimerDialogVisible = false
                        }) { Text("Stop at end of current track") }
                        TextButton(onClick = {
                            player.updateSleepTimerMode("END_OF_QUEUE")
                            sleepTimerDialogVisible = false
                        }) { Text("Stop at end of queue") }
                    }
                },
                dismissButton = {
                    Row {
                        TextButton(onClick = {
                            player.updateSleepTimerMode("OFF")
                            sleepTimerDialogVisible = false
                        }) { Text("Cancel timer") }
                        TextButton(onClick = { sleepTimerDialogVisible = false }) { Text("Close") }
                    }
                }
            )
        }
        HorizontalDivider(Modifier.padding(vertical = 18.dp))
                }
                "LYRICS" -> {
        Text("AI lyrics translation", fontSize = 19.sp, fontWeight = FontWeight.Bold)
        SettingRow(
            "Enable AI lyrics translation",
            "Translate loaded lyrics using your chosen provider. Lyrics are sent only when you press Translate."
        ) {
            Switch(
                checked = translationSettings.enabled,
                onCheckedChange = { translationSettings = translationSettings.copy(enabled = it) }
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    translationSettings.provider + " · " + translationSettings.targetLanguage,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    if (translationKeySaved) "API key protected for this Windows user"
                    else "No API key saved for this provider",
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                )
            }
            OutlinedButton(onClick = { showTranslationConfiguration = !showTranslationConfiguration }) {
                Text(if (showTranslationConfiguration) "Close" else "Configure")
            }
        }
        Button(
            onClick = { player.saveLyricsTranslationSettings(translationSettings) },
            enabled = translationSettings.targetLanguage.isNotBlank() &&
                (translationSettings.provider == "DeepL" ||
                    translationSettings.model.isNotBlank())
        ) { Text("Save translation settings") }
        if (showTranslationConfiguration) {
            Text("Translation provider", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Box {
                OutlinedButton(
                    onClick = { translationProviderMenuOpen = true },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Provider · " + translationSettings.provider) }
                DropdownMenu(
                    expanded = translationProviderMenuOpen,
                    onDismissRequest = { translationProviderMenuOpen = false }
                ) {
                    DesktopAiLyricsTranslationCatalog.providers.forEach { provider ->
                        DropdownMenuItem(
                            text = { Text(provider) },
                            onClick = {
                                translationSettings = translationSettings.copy(
                                    provider = provider,
                                    model = DesktopAiLyricsTranslationCatalog.defaultModelFor(provider)
                                )
                                translationApiKey = ""
                                translationKeySaved = DesktopAiLyricsTranslationSecretStore.hasKey(provider)
                                translationProviderMenuOpen = false
                            }
                        )
                    }
                }
            }
            if (translationSettings.provider == "Custom") {
                OutlinedTextField(
                    value = translationSettings.customEndpoint,
                    onValueChange = { translationSettings = translationSettings.copy(customEndpoint = it) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Custom HTTPS endpoint") },
                    placeholder = { Text("https://host.example/v1/chat/completions") }
                )
            }
            if (translationSettings.provider != "DeepL") {
                OutlinedTextField(
                    value = translationSettings.model,
                    onValueChange = { translationSettings = translationSettings.copy(model = it) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Model ID") }
                )
                DesktopAiLyricsTranslationCatalog.modelsFor(translationSettings.provider).takeIf { it.isNotEmpty() }?.let { models ->
                    Text("Suggested models: " + models.take(4).joinToString(" · "), fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
                }
            } else {
                Text(
                    "DeepL uses its own model and does not require a model ID.",
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                )
            }
            OutlinedTextField(
                value = translationSettings.targetLanguage,
                onValueChange = { translationSettings = translationSettings.copy(targetLanguage = it) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("Translate into") },
                placeholder = { Text("Bengali, Hindi, English…") }
            )
            if (translationSettings.provider == "DeepL") {
                Box {
                    OutlinedButton(
                        onClick = { translationFormalityMenuOpen = true },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("DeepL formality · " + translationSettings.deeplFormality) }
                    DropdownMenu(
                        expanded = translationFormalityMenuOpen,
                        onDismissRequest = { translationFormalityMenuOpen = false }
                    ) {
                        listOf("default", "more", "less").forEach { value ->
                            DropdownMenuItem(
                                text = { Text(value) },
                                onClick = {
                                    translationSettings = translationSettings.copy(deeplFormality = value)
                                    translationFormalityMenuOpen = false
                                }
                            )
                        }
                    }
                }
            } else {
                Box {
                    OutlinedButton(
                        onClick = { translationModeMenuOpen = true },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Mode · " + translationSettings.mode) }
                    DropdownMenu(
                        expanded = translationModeMenuOpen,
                        onDismissRequest = { translationModeMenuOpen = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Literal · translate meaning") },
                            onClick = {
                                translationSettings = translationSettings.copy(mode = "Literal")
                                translationModeMenuOpen = false
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Transcribed · reproduce pronunciation") },
                            onClick = {
                                translationSettings = translationSettings.copy(mode = "Transcribed")
                                translationModeMenuOpen = false
                            }
                        )
                    }
                }
                OutlinedTextField(
                    value = translationSettings.systemPrompt,
                    onValueChange = { translationSettings = translationSettings.copy(systemPrompt = it) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Custom system prompt (optional)") },
                    placeholder = { Text("Use {lineCount} for the number of lyric lines.") },
                    minLines = 3,
                    maxLines = 6
                )
                TextButton(onClick = {
                    translationSettings = translationSettings.copy(systemPrompt = "")
                }) { Text("Reset prompt") }
            }
            Text("API credentials", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            OutlinedTextField(
                value = translationApiKey,
                onValueChange = { translationApiKey = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                label = { Text(translationSettings.provider + " API key") },
                placeholder = { Text("Credentials are encrypted with Windows DPAPI.") }
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        runCatching {
                            DesktopAiLyricsTranslationSecretStore.save(translationSettings.provider, translationApiKey)
                        }.onSuccess {
                            translationApiKey = ""
                            translationKeySaved = true
                        }.onFailure { error ->
                            player.lyricsTranslationStatus = error.message ?: "Could not protect the API key."
                        }
                    },
                    enabled = translationApiKey.isNotBlank(),
                    modifier = Modifier.weight(1f)
                ) { Text("Save API key") }
                OutlinedButton(
                    onClick = {
                        DesktopAiLyricsTranslationSecretStore.clear(translationSettings.provider)
                        translationApiKey = ""
                        translationKeySaved = false
                    },
                    enabled = translationKeySaved,
                    modifier = Modifier.weight(1f)
                ) { Text("Remove key") }
            }
            val keyHelp = DesktopAiLyricsTranslationCatalog.keyHelpUrl(translationSettings.provider)
            if (keyHelp.isNotBlank()) {
                TextButton(onClick = {
                    runCatching {
                        if (java.awt.Desktop.isDesktopSupported()) {
                            java.awt.Desktop.getDesktop().browse(java.net.URI(keyHelp))
                        }
                    }
                }) { Text("Get " + translationSettings.provider + " API key") }
            }
            Text(
                "Model IDs and provider quotas change independently. Verify the exact model name with your provider. Lyrics are transmitted only after you choose Translate.",
                fontSize = 10.sp,
                lineHeight = 14.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
            )
        }
        Text(
            player.lyricsTranslationStatus,
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
        )
        HorizontalDivider(Modifier.padding(vertical = 18.dp))
                }
                "AUDIO" -> {
        Text("Equalizer", fontSize = 19.sp, fontWeight = FontWeight.Bold)
        SettingRow("Enable 10-band equalizer", "Applies software EQ to the next track opened.") {
            Switch(
                checked = player.equalizerEnabled,
                onCheckedChange = player::updateEqualizerEnabled
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            listOf("Flat", "Bass", "Rock", "Vocal", "Treble").forEach { preset ->
                TextButton(
                    onClick = { player.applyEqualizerPreset(preset) },
                    contentPadding = PaddingValues(horizontal = 7.dp, vertical = 2.dp)
                ) { Text(preset, fontSize = 11.sp) }
            }
        }
        DesktopEqualizer.BAND_FREQUENCIES_HZ.forEachIndexed { index, frequency ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (frequency >= 1000f) (frequency / 1000f).toString() + " kHz" else frequency.toInt().toString() + " Hz",
                    modifier = Modifier.width(58.dp),
                    fontSize = 11.sp
                )
                Slider(
                    value = player.equalizerBands[index],
                    onValueChange = { player.setEqualizerBand(index, it) },
                    onValueChangeFinished = player::refreshPlaybackPreload,
                    valueRange = DesktopEqualizer.MIN_GAIN_DB..DesktopEqualizer.MAX_GAIN_DB,
                    enabled = player.equalizerEnabled,
                    modifier = Modifier.weight(1f).height(30.dp)
                )
                Text(
                    String.format(Locale.US, "%+.0f dB", player.equalizerBands[index]),
                    modifier = Modifier.width(48.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.End,
                    fontSize = 10.sp
                )
            }
        }
        var visualizerStyleMenu by remember { mutableStateOf(false) }
        SettingChoiceRow(
            "Visualizer colour",
            "Choose gradient, system-matching or white visualizer colours.",
            player.visualizerColorStyle,
            listOf("Gradient (Horizontal)", "Gradient (Vertical)", "UI Matching", "White", "Cover")
        ) {
            player.visualizerColorStyle = it
            player.persistSettings()
        }
        SettingRow("Player visualizer", "Show a local waveform or live online spectrum. Choose the visual treatment.") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(
                    checked = player.visualizerEnabled,
                    onCheckedChange = player::updateVisualizerEnabled
                )
                Box {
                    TextButton(
                        onClick = { visualizerStyleMenu = true },
                        enabled = player.visualizerEnabled
                    ) { Text(when (player.visualizerStyle) {
                        "MIRROR" -> "Mirror"
                        "LINE" -> "Line"
                        else -> "Bars"
                    }) }
                    DropdownMenu(
                        expanded = visualizerStyleMenu,
                        onDismissRequest = { visualizerStyleMenu = false }
                    ) {
                        listOf("BARS" to "▥  Bars", "MIRROR" to "▤  Mirror", "LINE" to "〰  Line").forEach { (style, label) ->
                            DropdownMenuItem(
                                text = { Text(label.substring(3)) },
                                leadingIcon = { Text(label.take(1)) },
                                onClick = {
                                    player.updateVisualizerStyle(style)
                                    visualizerStyleMenu = false
                                }
                            )
                        }
                    }
                }
            }
        }
        HorizontalDivider(Modifier.padding(vertical = 18.dp))
                }
                "CONTROLS" -> {
                    Text("Keyboard shortcuts", fontSize = 19.sp, fontWeight = FontWeight.Bold)
                    SettingRow("Enable keyboard shortcuts", "Use keyboard controls while the full player is open.") {
                        Switch(
                            checked = player.keyboardShortcutsEnabled,
                            onCheckedChange = { player.keyboardShortcutsEnabled = it; player.persistSettings() }
                        )
                    }
                    HorizontalDivider(Modifier.padding(vertical = 12.dp))
                    Text("Player cover", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Use mouse/touch swipes, double taps and long-press on the full-player artwork. Swipe down always closes the full player.",
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.56f)
                    )
                    SettingChoiceRow(
                        "Swipe up", "Choose what an upward cover swipe does.",
                        desktopGestureLabel(player.coverSwipeUpAction), desktopGestureOptions()
                    ) { player.updateGesturePreference("cover_swipe_up", desktopGestureId(it)) }
                    SettingChoiceRow(
                        "Swipe left", "Choose what a left cover swipe does.",
                        desktopGestureLabel(player.coverSwipeLeftAction), desktopGestureOptions()
                    ) { player.updateGesturePreference("cover_swipe_left", desktopGestureId(it)) }
                    SettingChoiceRow(
                        "Swipe right", "Choose what a right cover swipe does.",
                        desktopGestureLabel(player.coverSwipeRightAction), desktopGestureOptions()
                    ) { player.updateGesturePreference("cover_swipe_right", desktopGestureId(it)) }
                    SettingChoiceRow(
                        "Double tap left", "Choose the action for the left half of the artwork.",
                        desktopGestureLabel(player.coverDoubleTapLeftAction), desktopGestureOptions(doubleTap = true)
                    ) { player.updateGesturePreference("cover_double_tap_left", desktopGestureId(it)) }
                    SettingChoiceRow(
                        "Double tap right", "Choose the action for the right half of the artwork.",
                        desktopGestureLabel(player.coverDoubleTapRightAction), desktopGestureOptions(doubleTap = true)
                    ) { player.updateGesturePreference("cover_double_tap_right", desktopGestureId(it)) }
                    SettingChoiceRow(
                        "Long press", "Choose the action for pressing and holding the artwork.",
                        desktopGestureLabel(player.coverLongPressAction), desktopGestureOptions()
                    ) { player.updateGesturePreference("cover_long_press", desktopGestureId(it)) }
                    if (player.coverDoubleTapLeftAction == "SEEK_SIDES" || player.coverDoubleTapRightAction == "SEEK_SIDES") {
                        SettingChoiceRow(
                            "Double-tap seek",
                            "Choose how far a left or right seek action moves playback.",
                            player.doubleTapSeekSeconds.toString() + " s",
                            listOf("3 s", "5 s", "10 s", "15 s")
                        ) { player.updateDoubleTapSeekSeconds(it.substringBefore(' ').toIntOrNull() ?: 10) }
                    }
                    HorizontalDivider(Modifier.padding(vertical = 14.dp))
                    Text("Mini player", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    Text("Swipe across the mini player to change tracks or pull down to close it.", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.56f))
                    SettingChoiceRow(
                        "Swipe left", "Choose the action for a left mini-player swipe.",
                        desktopGestureLabel(player.miniSwipeLeftAction), desktopGestureOptions(mini = true)
                    ) { player.updateGesturePreference("mini_swipe_left", desktopGestureId(it)) }
                    SettingChoiceRow(
                        "Swipe right", "Choose the action for a right mini-player swipe.",
                        desktopGestureLabel(player.miniSwipeRightAction), desktopGestureOptions(mini = true)
                    ) { player.updateGesturePreference("mini_swipe_right", desktopGestureId(it)) }
                    SettingChoiceRow(
                        "Pull down", "Choose what a downward mini-player swipe does.",
                        desktopGestureLabel(player.miniSwipeDownAction), desktopGestureOptions(mini = true)
                    ) { player.updateGesturePreference("mini_swipe_down", desktopGestureId(it)) }
                    OutlinedButton(onClick = player::restoreDefaultGestures) { Text("Restore default actions") }
                    HorizontalDivider(Modifier.padding(vertical = 14.dp))
                    OrderedActionSettings(
                        title = "Notification actions",
                        description = "Choose up to two actions for Windows media controls. Reorder them to change their display order.",
                        selected = player.sessionButtons,
                        names = desktopSessionButtonNames,
                        minimum = 0,
                        maximum = 2,
                        onSelectionChanged = player::updateSessionButtons,
                        onMove = player::moveSessionButton,
                        onRestoreDefaults = { player.updateSessionButtons(listOf("like", "shuffle")) }
                    )
                    HorizontalDivider(Modifier.padding(vertical = 14.dp))
                    OrderedActionSettings(
                        title = "Full-player actions",
                        description = "Choose 3–9 actions and arrange their order. Visualizer is always included.",
                        selected = player.playerButtons,
                        names = desktopPlayerButtonNames,
                        minimum = 3,
                        maximum = 9,
                        fixed = setOf("visualizer"),
                        onSelectionChanged = player::updatePlayerButtons,
                        onMove = player::movePlayerButton,
                        onRestoreDefaults = {
                            player.updatePlayerButtons(listOf("plain_lyrics", "video", "queue", "share", "download", "listen_together", "repeat", "visualizer"))
                        }
                    )
                    HorizontalDivider(Modifier.padding(vertical = 12.dp))
                    SettingRow("Space", "Play or pause the current track.") { Text("Space") }
                    SettingRow("Left / Right", "Seek backward or forward by five seconds.") { Text("Left / Right") }
                    SettingRow("Ctrl + Left / Right", "Play the previous or next track.") { Text("Ctrl + arrows") }
                    SettingRow("Esc", "Close the full-screen player.") { Text("Esc") }
                }
                "STORAGE" -> {
        SettingsGroupHeading("Music folders", "Keep local audio sources linked to your library. Quantune scans them in the background.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { chooseMusicFolderPath(player::addLibraryFolder) }) { Text("Add music folder") }
            OutlinedButton(
                onClick = player::rescanLibraryFolders,
                enabled = player.libraryFolderPaths.isNotEmpty() && !player.isScanningLibraryFolders
            ) { Text(if (player.isScanningLibraryFolders) "Scanning…" else "Rescan") }
        }
        Text(player.libraryScanStatus, fontSize = 11.sp, lineHeight = 15.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.58f))
        if (player.libraryFolderPaths.isEmpty()) {
            Text(
                "No folder sources have been added. Add a folder to scan it automatically when Quantune opens.",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
            )
        } else {
            player.libraryFolderPaths.forEach { folderPath ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(File(folderPath).name.ifBlank { folderPath }, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        Text(folderPath, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f), maxLines = 2)
                    }
                    TextButton(onClick = { player.removeLibraryFolder(folderPath) }) { Text("Remove") }
                }
            }
        }
        SettingSwitchRow("Ignore hidden folders", "Skip hidden folders and hidden audio files while scanning.", player.ignoreHiddenLibraryFolders) {
            player.updateIgnoreHiddenLibraryFolders(it)
        }
        SettingSwitchRow("Ignore short audio", "Skip tracks shorter than the configured minimum duration.", player.ignoreShortAudio) {
            player.updateIgnoreShortAudio(it)
        }
        SettingChoiceRow(
            "Minimum audio duration",
            "Shorter audio files are skipped when Ignore short audio is enabled.",
            player.minimumAudioDurationSeconds.toString() + " seconds",
            listOf("10 seconds", "15 seconds", "30 seconds", "45 seconds", "60 seconds", "90 seconds", "120 seconds", "180 seconds", "300 seconds")
        ) {
            player.updateMinimumAudioDuration(it.substringBefore(' ').toIntOrNull() ?: 30)
        }
        HorizontalDivider(Modifier.padding(vertical = 18.dp))
        SettingsGroupHeading("Hidden folders", "Exclude specific folders from every configured music source.")
        if (player.hiddenLibraryFolderPaths.isEmpty()) {
            Text("No excluded folders. All visible folders inside your music sources can be scanned.", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
        } else {
            player.hiddenLibraryFolderPaths.forEach { hiddenPath ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(File(hiddenPath).name.ifBlank { hiddenPath }, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Text(hiddenPath, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.52f), maxLines = 2)
                    }
                    TextButton(onClick = { player.removeHiddenLibraryFolder(hiddenPath) }) { Text("Unhide") }
                }
            }
        }
        OutlinedButton(onClick = { chooseMusicFolderPath(player::addHiddenLibraryFolder) }) {
            Text("Add hidden folder")
        }
        SettingsGroupHeading("Downloads", "Choose where permanent offline audio downloads are stored.")
        Text(
            player.downloadFolderPath,
            fontSize = 10.sp,
            lineHeight = 14.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.58f)
        )
        OutlinedButton(onClick = { chooseMusicFolderPath(player::updateDownloadFolder) }) {
            Text("Change download folder")
        }
        HorizontalDivider(Modifier.padding(vertical = 18.dp))
        Text("Android data migration", fontSize = 19.sp, fontWeight = FontWeight.Bold)
        Text(
            "Import playlist metadata, YouTube-backed playlist tracks and listening history from a copied Quantune Android Room database. Android-local media IDs cannot be mapped to files on this PC.",
            fontSize = 11.sp,
            lineHeight = 16.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.56f)
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = { chooseAndroidDatabaseImport(player) }) {
                Text("Import Android database")
            }
            OutlinedButton(onClick = { chooseAndroidDownloadsImport(player) }) {
                Text("Import Android downloads")
            }
        }
        Text(
            "For downloads, select the exported dsmusic_downloaded_track_uris.xml file and the folder containing the audio files copied from your Android device.",
            fontSize = 10.sp,
            lineHeight = 15.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.52f)
        )
        HorizontalDivider(Modifier.padding(vertical = 18.dp))
        Text("Local storage and cache", fontSize = 19.sp, fontWeight = FontWeight.Bold)
        SettingSwitchRow(
            "Save online audio",
            "Temporarily save complete online songs so they load faster on repeat playback.",
            player.onlineAudioCacheEnabled
        ) { player.updateOnlineAudioCacheEnabled(it) }
        if (player.onlineAudioCacheEnabled) {
            SettingChoiceRow(
                "Online audio storage limit",
                "When the cache is full, the oldest cached songs are removed first.",
                player.onlineAudioCacheLimitGb.toString() + " GB",
                (1..10).map { "$it GB" }
            ) {
                player.updateOnlineAudioCacheLimit(it.substringBefore(' ').toIntOrNull() ?: 2)
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    "Online audio cache · " + formatBytes(player.onlineCacheSizeBytes()),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                )
                Text(
                    "Resolved online tracks are kept locally for up to seven days, with a 2 GB cache limit.",
                    modifier = Modifier.padding(top = 4.dp),
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.52f)
                )
            }
            TextButton(
                onClick = {
                    showCachedTracks = !showCachedTracks
                    if (!showCachedTracks) cacheSearch = ""
                },
                enabled = player.onlineCacheSizeBytes() > 0L
            ) { Text(if (showCachedTracks) "Hide tracks" else "Browse tracks") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(
                onClick = {
                    player.clearOnlineCache()
                    cachedTracks = emptyList()
                },
                enabled = player.onlineCacheSizeBytes() > 0L
            ) { Text("Clear online cache") }
            Box {
                TextButton(onClick = { cacheActionsMenuOpen = true }) { Text("More  ⋮") }
                DropdownMenu(
                    expanded = cacheActionsMenuOpen,
                    onDismissRequest = { cacheActionsMenuOpen = false }
                ) {
                    DropdownMenuItem(
                        text = { Text("Download full cache as playlist") },
                        leadingIcon = { Text("⇩") },
                        enabled = player.onlineCacheSizeBytes() > 0L,
                        onClick = {
                            cacheActionsMenuOpen = false
                            player.downloadOnlineCacheAsPlaylist()
                            cachedTracks = player.onlineCachedTracks()
                        }
                    )
                }
            }
            if (showCachedTracks) {
                TextButton(onClick = { cachedTracks = player.onlineCachedTracks() }) {
                    Text("Refresh list")
                }
            }
        }
        if (showCachedTracks) {
            OutlinedTextField(
                value = cacheSearch,
                onValueChange = { cacheSearch = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("Search cached tracks") }
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    visibleCachedTracks.size.toString() + " cached tracks",
                    modifier = Modifier.weight(1f),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                )
                Box {
                    TextButton(onClick = { cacheSortMenuOpen = true }) {
                        Text("Sort: " + when (cacheSortOrder) {
                            "A_Z" -> "A–Z"
                            "ARTIST" -> "Artist"
                            "DURATION" -> "Duration"
                            else -> "Date added"
                        })
                    }
                    DropdownMenu(
                        expanded = cacheSortMenuOpen,
                        onDismissRequest = { cacheSortMenuOpen = false }
                    ) {
                        listOf(
                            "DATE_ADDED" to "Date added",
                            "A_Z" to "A–Z",
                            "ARTIST" to "Artist",
                            "DURATION" to "Duration"
                        ).forEach { (id, label) ->
                            DropdownMenuItem(
                                text = { Text(label) },
                                leadingIcon = { Text(when (id) {
                                    "DATE_ADDED" -> "◷"
                                    "ARTIST" -> "♙"
                                    "DURATION" -> "◴"
                                    else -> "↕"
                                }) },
                                onClick = { cacheSortOrder = id; cacheSortMenuOpen = false }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("Ascending") },
                            leadingIcon = { Text("↑") },
                            onClick = { cacheAscending = true }
                        )
                        DropdownMenuItem(
                            text = { Text("Descending") },
                            leadingIcon = { Text("↓") },
                            onClick = { cacheAscending = false }
                        )
                    }
                }
            }
            Column(
                Modifier.fillMaxWidth().heightIn(max = 280.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                visibleCachedTracks.forEach { track ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TrackArtwork(track, 38.dp)
                        Spacer(Modifier.width(9.dp))
                        Column(Modifier.weight(1f)) {
                            Text(track.title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            Text(
                                track.artist + " · " + formatBytes(track.file.length()),
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                                maxLines = 1
                            )
                        }
                        TextButton(onClick = {
                            player.removeOnlineCacheTrack(track)
                            cachedTracks = player.onlineCachedTracks()
                        }) { Text("Remove") }
                    }
                }
            }
            if (visibleCachedTracks.isEmpty()) {
                Text(
                    if (cacheSearch.isBlank()) "No cached tracks." else "No cached tracks match this search.",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                )
            }
        }
        HorizontalDivider(Modifier.padding(vertical = 18.dp))
                }
                "ABOUT" -> {
        Text("About", fontSize = 19.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp))
        Text("Quantune for Windows · " + DesktopBuildMetadata.version, fontSize = 14.sp)
        Text(
            "Windows includes progressive streaming, signed-in and anonymous YouTube resolvers, offline downloads, lyrics, equalizer, gapless playback, crossfade, visualizers, local and online Listen Together rooms, and native Windows media controls. Account, network and device behaviour still requires real Windows testing.",
            modifier = Modifier.padding(top = 6.dp),
            fontSize = 12.sp,
            lineHeight = 18.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.58f)
        )
                }
            }
        }
    }

}


@Composable
private fun SettingsGroupHeading(title: String, subtitle: String? = null) {
    Column(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 6.dp)) {
        Text(
            title.uppercase(Locale.ROOT),
            fontSize = 10.sp,
            letterSpacing = 1.35.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
        if (!subtitle.isNullOrBlank()) {
            Spacer(Modifier.height(3.dp))
            Text(
                subtitle,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
            )
        }
    }
}

@Composable
private fun SettingChoiceRow(
    title: String,
    description: String,
    selected: String,
    options: List<String>,
    onSelected: (String) -> Unit
) {
    var expanded by remember(title) { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text(
                description,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
            )
        }
        Box {
            OutlinedButton(onClick = { expanded = true }, shape = desktopRoundedShape(13.dp)) {
                Text(selected, maxLines = 1)
                Spacer(Modifier.width(4.dp))
                Text("⌄")
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                options.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(option) },
                        leadingIcon = {
                            if (option == selected) Text("✓", color = MaterialTheme.colorScheme.primary)
                        },
                        onClick = {
                            expanded = false
                            onSelected(option)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    SettingRow(title, description) {
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun AppearanceSettingsPage(player: DesktopPlayer) {
    var newLookName by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            "Change how the player and app look. Choose layouts, button styles, colours and text settings.",
            fontSize = 12.sp,
            lineHeight = 17.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.58f)
        )
        SettingsGroupHeading("Your looks", "Save a complete visual setup and switch between looks at any time.")
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = newLookName,
                onValueChange = { newLookName = it.take(40) },
                modifier = Modifier.weight(1f),
                singleLine = true,
                label = { Text("Name this look") },
                placeholder = { Text("e.g. Midnight violet") }
            )
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = {
                    if (player.saveAppearanceLook(newLookName)) newLookName = ""
                },
                enabled = newLookName.isNotBlank() && player.appearanceLooks.size < DesktopAppearanceLookStore.MAX_SAVED_LOOKS
            ) { Text("Save") }
        }
        if (player.appearanceLooks.isEmpty()) {
            Text(
                "No saved looks yet. Choose your colours and player options, then save them here.",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
            )
        } else {
            player.appearanceLooks.forEach { look ->
                Surface(
                    shape = desktopRoundedShape(14.dp),
                    color = MaterialTheme.colorScheme.surface
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(look.name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            Text(
                                java.text.SimpleDateFormat("dd MMM yyyy", Locale.getDefault()).format(java.util.Date(look.createdAt)),
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.52f)
                            )
                        }
                        TextButton(onClick = { player.applyAppearanceLook(look.id) }) { Text("Apply") }
                        TextButton(onClick = { player.deleteAppearanceLook(look.id) }) { Text("Delete") }
                    }
                }
            }
        }
        SettingsGroupHeading("Theme", "The same palette and colour profile used throughout Quantune.")
        SettingChoiceRow(
            "Theme mode",
            "Follow Windows, or choose a fixed light or dark appearance.",
            player.themeMode.replaceFirstChar { it.uppercase() },
            listOf("System", "Light", "Dark")
        ) { player.updateThemeMode(it.lowercase(Locale.ROOT)) }
        SettingSwitchRow(
            "Pure AMOLED black",
            "Use black app surfaces in dark mode.",
            player.amoledBlack
        ) {
            player.amoledBlack = it
            player.persistSettings()
        }
        SettingSwitchRow(
            "Dynamic album theme",
            "Use album artwork colours for the player where artwork accents are available.",
            player.dynamicAlbumTheme
        ) {
            player.dynamicAlbumTheme = it
            player.persistSettings()
            player.refreshDynamicAlbumAccent()
        }

        SettingsGroupHeading("Colour palette")
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            listOf(
                "Ocean", "Violet", "Emerald", "Amber", "Rose", "Monochrome",
                "Crimson", "Teal", "Cyan", "Indigo", "Lime", "Graphite"
            ).forEach { preset ->
                FilterChip(
                    selected = player.appearancePreset == preset,
                    onClick = {
                        player.appearancePreset = preset
                        player.persistSettings()
                    },
                    label = { Text(preset) }
                )
            }
        }
        SettingChoiceRow(
            "Genre card gradient",
            "Choose the gradient used for browse and mood cards.",
            player.genreGradientStyle,
            listOf("Theme", "Aurora", "Ocean", "Sunset", "Forest", "Berry")
        ) {
            player.genreGradientStyle = it
            player.persistSettings()
        }
        var customHex by remember(player.customAccentColor) { mutableStateOf(player.customAccentColor) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = customHex,
                onValueChange = { customHex = it.take(7) },
                modifier = Modifier.weight(1f),
                singleLine = true,
                label = { Text("Custom accent · #RRGGBB") }
            )
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = {
                    val normalized = customHex.trim().uppercase(Locale.ROOT).let {
                        if (it.startsWith("#")) it else "#" + it
                    }
                    if (normalized.matches(Regex("#[0-9A-F]{6}"))) {
                        player.customAccentColor = normalized
                        player.appearancePreset = "Custom"
                        player.persistSettings()
                    }
                },
                enabled = customHex.trim().removePrefix("#").matches(Regex("[0-9A-Fa-f]{6}"))
            ) { Text("Apply") }
        }

        SettingsGroupHeading("Full screen player", "Landscape uses the same player controls with artwork and lyrics arranged side by side.")
        SettingChoiceRow(
            "Player layout",
            "Choose the visual treatment for the album artwork.",
            player.playerLayout,
            listOf("Standard", "Vinyl", "Cassette")
        ) {
            player.playerLayout = it
            player.persistSettings()
        }
        SettingChoiceRow(
            "Player artwork shape",
            "Choose the shape used for the main player artwork.",
            player.playerArtworkShape,
            listOf("Rounded", "Square", "Circle", "Squircle", "Flower", "Cookie", "Arch", "Slanted")
        ) {
            player.playerArtworkShape = it
            player.persistSettings()
        }
        SettingChoiceRow(
            "Player background",
            "Use the artwork treatment or the app surface.",
            player.playerBackgroundStyle,
            listOf("Artwork", "Theme")
        ) {
            player.playerBackgroundStyle = it
            player.persistSettings()
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Artwork size", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "Scale the main album artwork without changing its aspect ratio.",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                )
            }
            Text((player.playerArtworkScale * 100f).toInt().toString() + "%", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
        }
        Slider(
            value = player.playerArtworkScale,
            onValueChange = { player.playerArtworkScale = it },
            onValueChangeFinished = player::persistSettings,
            valueRange = 0.65f..1f
        )
        SettingChoiceRow(
            "Playing animation",
            "Choose the artwork animation shown while a track is playing.",
            player.nowPlayingCoverAnimation,
            listOf("None", "Bars", "Wave", "Pulse", "Vinyl")
        ) {
            player.nowPlayingCoverAnimation = it
            player.persistSettings()
        }
        SettingChoiceRow("Title alignment", "Place the song title on the left or in the centre.", player.playerTitleAlign, listOf("Left", "Centered")) {
            player.playerTitleAlign = it
            player.persistSettings()
        }
        SettingChoiceRow("Title size", "Change the size of the song title.", player.playerTitleSize, listOf("Small", "Medium", "Large")) {
            player.playerTitleSize = it
            player.persistSettings()
        }
        SettingChoiceRow("Title weight", "Choose how thin or bold the song title looks.", player.playerTitleWeight, listOf("Light", "Regular", "Bold")) {
            player.playerTitleWeight = it
            player.persistSettings()
        }
        SettingSwitchRow("Scrolling titles", "Move long song titles instead of truncating them.", player.playerTitleScroll) {
            player.playerTitleScroll = it
            player.persistSettings()
        }
        SettingChoiceRow("Time labels", "Show elapsed time, time remaining, both or neither.", player.playerTimes, listOf("Both", "Elapsed", "Time left", "None")) {
            player.playerTimes = it
            player.persistSettings()
        }
        SettingChoiceRow("Progress style", "Choose a thin line, line, waveform or segmented blocks.", player.scrubberStyle, listOf("Hairline", "Line", "Waveform", "Segmented Block")) {
            player.scrubberStyle = it
            player.persistSettings()
        }
        SettingChoiceRow("Progress colour", "Use the app accent or white.", player.scrubberColor, listOf("Accent", "White", "Cover")) {
            player.scrubberColor = it
            player.persistSettings()
        }
        SettingChoiceRow("Progress marker", "Choose the progress marker.", player.scrubberThumbStyle, listOf("Dot", "Line", "Ring", "None")) {
            player.scrubberThumbStyle = it
            player.persistSettings()
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Progress thickness", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text("Adjust the visual weight of the progress indicator.", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
            }
            Text(String.format(Locale.US, "%.2f×", player.scrubberThickness), fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
        }
        Slider(
            value = player.scrubberThickness,
            onValueChange = { player.scrubberThickness = it },
            onValueChangeFinished = player::persistSettings,
            valueRange = 0.5f..2f
        )
        SettingChoiceRow("Button presentation", "Choose the shape behind player action buttons.", player.playerButtonStyle, listOf("Round", "Pill", "None", "Square")) {
            player.playerButtonStyle = it
            player.persistSettings()
        }
        SettingSwitchRow("Group player buttons", "Place player actions in one capsule group.", player.playerButtonsPill) {
            player.playerButtonsPill = it
            player.persistSettings()
        }
        Text("Player actions", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Text("Choose which actions appear in the player.", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
        val actionOptions = listOf(
            "plain_lyrics" to "Lyrics",
            "video" to "Video",
            "queue" to "Queue",
            "share" to "Share",
            "download" to "Download",
            "like" to "Like",
            "dislike" to "Dislike",
            "sleep" to "Sleep",
            "shuffle" to "Shuffle",
            "listen_together" to "Listen Together",
            "repeat" to "Repeat",
            "visualizer" to "Visualizer"
        )
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            actionOptions.forEach { (key, label) ->
                FilterChip(
                    selected = key in player.playerButtons,
                    onClick = {
                        player.playerButtons = if (key in player.playerButtons) player.playerButtons - key else player.playerButtons + key
                        player.persistSettings()
                    },
                    label = { Text(label) }
                )
            }
        }

        SettingsGroupHeading("Mini player")
        SettingChoiceRow("Mini player style", "Choose the bottom mini-player presentation.", player.miniPlayerStyle, listOf("Card", "Flat", "Compact", "Pill")) {
            player.miniPlayerStyle = it
            player.persistSettings()
        }
        SettingChoiceRow("Mini-player button shape", "Choose the background behind playback buttons.", player.miniPlayerControlShape, listOf("Circle", "Rounded", "Pill", "None")) {
            player.miniPlayerControlShape = it
            player.persistSettings()
        }
        SettingChoiceRow("Mini-player icon set", "Choose the previous, play/pause and next icon style.", player.miniPlayerControlIcons, listOf("Classic", "Chevron", "Seek")) {
            player.miniPlayerControlIcons = it
            player.persistSettings()
        }
        SettingChoiceRow("Mini-player progress", "Show progress as a ring, line, fill, matching artwork or none.", player.miniPlayerProgressStyle, listOf("Ring", "Line", "Fill", "Matching cover", "None")) {
            player.miniPlayerProgressStyle = it
            player.persistSettings()
        }
        SettingChoiceRow("Minimizer background", "Use the app theme or artwork-backed minimizer surface.", player.minimizerBackgroundStyle, listOf("Theme", "Artwork")) {
            player.minimizerBackgroundStyle = it
            player.persistSettings()
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Minimizer artwork size", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text("Set the artwork size in the compact floating player.", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
            }
            Text(player.minimizerCompactArtworkSize.toInt().toString() + " dp", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
        }
        Slider(
            value = player.minimizerCompactArtworkSize,
            onValueChange = { player.minimizerCompactArtworkSize = it },
            onValueChangeFinished = player::persistSettings,
            valueRange = 20f..70f
        )

        SettingsGroupHeading("Lyrics")
        SettingSwitchRow("Show synced lyrics in player", "Show the current lyric line in the compact player when synced lyrics are available.", player.showSyncedLyricsInPlayer) {
            player.showSyncedLyricsInPlayer = it
            player.persistSettings()
        }
        SettingChoiceRow("Lyrics text size", "Change the size of the lyrics in the full player.", player.lyricsTextSize, listOf("Smaller", "Small", "Medium", "Large", "Larger")) {
            player.lyricsTextSize = it
            player.persistSettings()
        }
        SettingSwitchRow("Animated cadence", "Emphasise the active sung line as karaoke highlighting advances.", player.lyricsCadenceEnabled) {
            player.lyricsCadenceEnabled = it
            player.persistSettings()
        }
        SettingChoiceRow("Lyrics colour", "Choose gradient, UI-matching or white lyrics.", player.lyricsColorStyle, listOf("Dynamic (Gradient)", "Home Studio Gradient", "Gradient", "UI Matching", "White")) {
            player.lyricsColorStyle = it
            player.persistSettings()
        }
        SettingChoiceRow("Lyrics alignment", "Choose original alignment, left or centre.", player.lyricsAlignment, listOf("Original", "Left", "Center")) {
            player.lyricsAlignment = it
            player.persistSettings()
        }
        SettingChoiceRow("Lyrics font", "Choose the lyric typeface.", player.lyricsFontFamily, listOf("Rounded", "Sans", "Serif", "Mono")) {
            player.lyricsFontFamily = it
            player.persistSettings()
        }

        SettingsGroupHeading("Text and layout")
        SettingChoiceRow("Interface font", "Choose the typeface used throughout Quantune.", player.uiFontFamily, listOf("Cursive", "Roboto", "Sans", "Serif", "Monospace")) {
            player.uiFontFamily = it
            player.persistSettings()
        }
        SettingChoiceRow("Font weight", "Choose how thin or bold interface text appears.", player.uiFontWeight, listOf("Default", "Lighter", "Bolder")) {
            player.uiFontWeight = it
            player.persistSettings()
        }
        SettingChoiceRow("Letter spacing", "Change the spacing between interface characters.", player.uiLetterSpacing, listOf("Tight", "Normal", "Wide")) {
            player.uiLetterSpacing = it
            player.persistSettings()
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Global font size", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text("Live preview · AaBb 123", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
            }
            Text((player.uiFontScale * 100f).toInt().toString() + "%", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
        }
        Slider(
            value = player.uiFontScale,
            onValueChange = { player.uiFontScale = it },
            onValueChangeFinished = player::persistSettings,
            valueRange = 0.85f..1.30f
        )
        SettingChoiceRow("Interface corners", "Choose how rounded menus, cards and buttons appear.", player.uiCornerStyle, listOf("Tight", "Soft", "Round")) {
            player.uiCornerStyle = it
            player.persistSettings()
        }
        SettingChoiceRow("Screen spacing", "Compact shows more content; Large adds more room around controls.", player.uiDensity, listOf("Compact", "Comfortable", "Large")) {
            player.uiDensity = it
            player.persistSettings()
        }
        SettingSwitchRow("Thin song dividers", "Show a thin separator between track rows.", player.taperedSongDividers) {
            player.taperedSongDividers = it
            player.persistSettings()
        }

        SettingsGroupHeading("Navigation")
        SettingChoiceRow("Navigation labels", "Always show labels, show only the selected label or hide them.", player.navLabelsMode, listOf("Always", "Selected", "Never")) {
            player.navLabelsMode = it
            player.persistSettings()
        }
        SettingChoiceRow("Dock style", "Choose the Windows navigation rail surface.", player.navBarStyle, listOf("Floating", "Docked", "Minimal")) {
            player.navBarStyle = it
            player.persistSettings()
        }
        SettingChoiceRow("Dock size", "Choose the height of navigation items.", player.navBarSize, listOf("Compact", "Standard", "Tall")) {
            player.navBarSize = it
            player.persistSettings()
        }
    }
}

@Composable
private fun BackupRestoreSettingsPage(player: DesktopPlayer) {
    var restoreCandidate by remember { mutableStateOf<File?>(null) }
    var status by remember { mutableStateOf("Export your settings and library references. Audio files and playback cache are not included.") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            "Move your Quantune appearance, player settings, local library references, playlists and favourites between installations.",
            fontSize = 12.sp,
            lineHeight = 17.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.58f)
        )
        Surface(shape = desktopRoundedShape(18.dp), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                SettingSwitchRow(
                    "Include listening history",
                    "Export only the latest 200 listening entries.",
                    player.includeListeningHistoryInBackup
                ) {
                    player.includeListeningHistoryInBackup = it
                    player.persistSettings()
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = {
                            val chooser = JFileChooser().apply {
                                dialogTitle = "Export Quantune backup"
                                dialogType = JFileChooser.SAVE_DIALOG
                                fileFilter = FileNameExtensionFilter("Quantune backup (*.qbackup)", "qbackup")
                                selectedFile = File(System.getProperty("user.home"), "Quantune-Backup.qbackup")
                            }
                            if (chooser.showSaveDialog(null) == JFileChooser.APPROVE_OPTION) {
                                var target = chooser.selectedFile
                                if (!target.name.endsWith(".qbackup", true)) {
                                    target = File(target.parentFile, target.name + ".qbackup")
                                }
                                busy = true
                                scope.launch {
                                    val result = withContext(Dispatchers.IO) {
                                        runCatching {
                                            DesktopBackupService.export(target, player.includeListeningHistoryInBackup)
                                        }
                                    }
                                    busy = false
                                    status = result.fold(
                                        { "Backup exported to " + target.absolutePath },
                                        { "Backup failed: " + (it.message ?: "Unknown error") }
                                    )
                                }
                            }
                        },
                        enabled = !busy,
                        modifier = Modifier.weight(1f)
                    ) { Text(if (busy) "Working…" else "Export Settings & Library") }
                    OutlinedButton(
                        onClick = {
                            val chooser = JFileChooser().apply {
                                dialogTitle = "Import Quantune backup"
                                fileFilter = FileNameExtensionFilter("Quantune backup (*.qbackup)", "qbackup")
                            }
                            if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
                                restoreCandidate = chooser.selectedFile
                            }
                        },
                        enabled = !busy,
                        modifier = Modifier.weight(1f)
                    ) { Text("Import Settings & Library") }
                }
            }
        }
        Text(status, fontSize = 11.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f))
        Text(
            "Backups do not contain downloaded audio, temporary stream cache files or YouTube sign-in credentials. Local tracks are restored as file references and must remain available at the same paths.",
            fontSize = 10.sp,
            lineHeight = 15.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.52f)
        )
    }

    restoreCandidate?.let { backup ->
        AlertDialog(
            onDismissRequest = { restoreCandidate = null },
            title = { Text("Restore Quantune backup?") },
            text = {
                Text("This replaces the current Windows preferences and library references with " + backup.name + ". Export the current installation first if you may need to return to it.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        restoreCandidate = null
                        busy = true
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                runCatching { DesktopBackupService.restore(backup) }
                            }
                            result.onSuccess {
                                player.refreshSettingsAfterRestore()
                                status = "Restored " + it.preferenceCount + " settings and " + it.childNodeCount +
                                    " nested data groups. Restart playback if a restored item does not immediately appear."
                            }.onFailure {
                                status = "Restore failed: " + (it.message ?: "Unknown error")
                            }
                            busy = false
                        }
                    }
                ) { Text("Restore") }
            },
            dismissButton = {
                TextButton(onClick = { restoreCandidate = null }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun FeedbackSettingsPage() {
    val debugInfo = remember {
        buildString {
            appendLine("Device: Windows")
            appendLine("OS: " + System.getProperty("os.name") + " " + System.getProperty("os.version"))
            appendLine("Architecture: " + System.getProperty("os.arch"))
            appendLine("Java runtime: " + System.getProperty("java.version"))
            appendLine("Quantune version: " + DesktopBuildMetadata.version)
        }.trim()
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            "Help improve Quantune by reporting a reproducible issue or suggesting a feature.",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.58f)
        )
        LibraryDestinationTile(
            "Report a bug",
            "Open the Quantune issue form with Windows diagnostics.",
            "!",
            Modifier.fillMaxWidth()
        ) {
            val title = java.net.URLEncoder.encode("[Bug] ", "UTF-8")
            val body = java.net.URLEncoder.encode(
                "## Description\n\n\n## Windows information\n" + debugInfo + "\n\n## Steps to reproduce\n1.\n2.\n3.\n",
                "UTF-8"
            )
            openExternalUrl("https://github.com/DS-ann/Quantune/issues/new?title=" + title + "&body=" + body)
        }
        LibraryDestinationTile(
            "Request a feature",
            "Suggest a change to Quantune.",
            "+",
            Modifier.fillMaxWidth()
        ) {
            val title = java.net.URLEncoder.encode("[Feature] ", "UTF-8")
            val body = java.net.URLEncoder.encode("## Feature description\n\n\n## Why is this needed?\n\n", "UTF-8")
            openExternalUrl("https://github.com/DS-ann/Quantune/issues/new?title=" + title + "&body=" + body)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(
                    java.awt.datatransfer.StringSelection(debugInfo),
                    null
                )
            }) { Text("Copy debug information") }
            OutlinedButton(onClick = {
                val chooser = JFileChooser().apply {
                    dialogTitle = "Export Quantune diagnostics"
                    dialogType = JFileChooser.SAVE_DIALOG
                    fileFilter = FileNameExtensionFilter("Text file (*.txt)", "txt")
                    selectedFile = File(System.getProperty("user.home"), "Quantune-Diagnostics.txt")
                }
                if (chooser.showSaveDialog(null) == JFileChooser.APPROVE_OPTION) {
                    val target = chooser.selectedFile
                    runCatching { target.writeText(debugInfo + System.lineSeparator()) }
                        .onFailure { error -> java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(
                            java.awt.datatransfer.StringSelection(debugInfo), null
                        ) }
                }
            }) { Text("Export diagnostics") }
        }
        Text(debugInfo, fontSize = 10.sp, lineHeight = 15.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
    }
}

@Composable
private fun SettingRow(title: String, description: String, control: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(description, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
        }
        control()
    }
}

@Composable
private fun TrackArtwork(
    track: Track?,
    size: Dp,
    selected: Boolean = false,
    shapeName: String = "Rounded",
    gestureModifier: Modifier = Modifier
) {
    // Keep the previous artwork visible while the next track is loaded. The shared
    // cache serves the already-prefetched thumbnail immediately and performs any new
    // disk/network work away from Compose's UI thread.
    var artwork by remember { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(track?.identity, track?.file?.lastModified(), track?.thumbnailUrl) {
        val activeTrack = track
        if (activeTrack == null) {
            artwork = null
        } else {
            val image = withContext(Dispatchers.IO) {
                DesktopArtworkCache.readBytes(activeTrack)?.let { bytes ->
                    runCatching { ImageIO.read(ByteArrayInputStream(bytes))?.toComposeImageBitmap() }
                        .getOrNull()
                }
            }
            artwork = image
        }
    }

    val artworkShape = desktopArtworkShape(shapeName)
    Surface(
        shape = artworkShape,
        color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.2f) else MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.size(size).then(gestureModifier)
    ) {
        Crossfade(
            targetState = artwork,
            animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
            label = "track-artwork-skip-transition"
        ) { displayedArtwork ->
            if (displayedArtwork != null) {
                Image(
                    bitmap = displayedArtwork,
                    contentDescription = "Album artwork",
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        "♫",
                        fontSize = (size.value * 0.52f).sp,
                        color = if (selected) Accent else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
                    )
                }
            }
        }
    }
}

private fun readRemoteArtwork(address: String): ByteArray? = runCatching {
    val connection = URL(address).openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 5_000
        connection.readTimeout = 8_000
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", "Quantune Windows/0.2")
        if (connection.responseCode !in 200..299) return null
        val length = connection.contentLengthLong
        if (length > 3L * 1024L * 1024L) return null
        connection.inputStream.use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (output.size() + count > 3 * 1024 * 1024) return null
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
    } finally {
        connection.disconnect()
    }
}.getOrNull()

@Composable
private fun TrackRow(
    player: DesktopPlayer,
    track: Track,
    index: Int = -1,
    showReorder: Boolean = false,
    playlistId: String? = null,
    showDownloadActions: Boolean = false
) {
    var menuOpen by remember { mutableStateOf(false) }
    var showTagEditor by remember(track.identity) { mutableStateOf(false) }
    var editTitle by remember(track.identity, track.title) { mutableStateOf(track.title) }
    var editArtist by remember(track.identity, track.artist) { mutableStateOf(track.artist) }
    var editAlbum by remember(track.identity, track.album) { mutableStateOf(track.album.orEmpty()) }
    var editGenre by remember(track.identity, track.genre) { mutableStateOf(track.genre.orEmpty()) }
    var coverArtBytes by remember(track.identity) { mutableStateOf<ByteArray?>(null) }
    val selected = player.currentTrack?.identity == track.identity

    Surface(
        onClick = { player.play(track) },
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = if (selected) Accent.copy(alpha = 0.13f) else MaterialTheme.colorScheme.surface
    ) {
        Row(Modifier.height(68.dp).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            TrackArtwork(track, 42.dp, selected)
            Spacer(Modifier.width(13.dp))
            Column(Modifier.weight(1f)) {
                Text(track.title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                val subtitle = when {
                    player.isDownloading(track) -> "Downloading offline · " +
                        String.format(Locale.US, "%.0f%%", player.downloadProgressFor(track) * 100f)
                    player.isDownloadScheduled(track) -> "Scheduled offline download"
                    player.isDownloaded(track) -> "Downloaded for offline playback"
                    else -> listOfNotNull(
                        track.artist.takeIf { it.isNotBlank() },
                        track.album?.takeIf { it.isNotBlank() }
                    ).joinToString("  ·  ")
                }
                Text(subtitle, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f), maxLines = 1)
                if (player.isDownloading(track)) {
                    LinearProgressIndicator(
                        progress = { player.downloadProgressFor(track) },
                        modifier = Modifier.fillMaxWidth().padding(top = 3.dp).height(3.dp)
                    )
                }
            }
            if (track.durationMs > 0L) {
                Text(
                    formatTime(track.durationMs),
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f),
                    modifier = Modifier.padding(horizontal = 5.dp)
                )
            }
            if (showReorder && index >= 0) {
                IconButton(onClick = { player.moveTrack(index, -1) }, enabled = index > 0) { Text("↑") }
                IconButton(onClick = { player.moveTrack(index, 1) }, enabled = index < player.queue.lastIndex) { Text("↓") }
            }
            IconButton(onClick = { player.toggleLiked(track) }) {
                Text(if (player.isLiked(track)) "♥" else "♡", fontSize = 19.sp, color = if (player.isLiked(track)) Accent else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
            }
            Box {
                IconButton(onClick = { menuOpen = true }) { Text("⋮", fontSize = 19.sp) }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    if (track.remoteId == null || track.file.isFile) {
                        DropdownMenuItem(
                            text = { Text("Edit audio tags") },
                            leadingIcon = { Text("✎") },
                            onClick = {
                                editTitle = track.title
                                editArtist = track.artist
                                editAlbum = track.album.orEmpty()
                                editGenre = track.genre.orEmpty()
                                menuOpen = false
                                showTagEditor = true
                            }
                        )
                    }
                    if (playlistId != null) {
                        DropdownMenuItem(
                            text = { Text("Remove from playlist") },
                            leadingIcon = { Text("−") },
                            onClick = { player.removeFromPlaylist(playlistId, track); menuOpen = false }
                        )
                    }
                    if (track.remoteId != null && !player.isInLibrary(track)) {
                        DropdownMenuItem(
                            text = { Text("Add to library") },
                            leadingIcon = { Text("＋") },
                            onClick = { player.addOnlineToLibrary(track); menuOpen = false }
                        )
                    }
                    if (track.remoteId != null) {
                        when {
                            player.isDownloading(track) -> DropdownMenuItem(
                                text = { Text("Cancel download") },
                                leadingIcon = { Text("×") },
                                onClick = { player.cancelDownload(track); menuOpen = false }
                            )
                            player.isDownloadScheduled(track) -> DropdownMenuItem(
                                text = { Text("Cancel scheduled download") },
                                leadingIcon = { Text("×") },
                                onClick = { player.cancelDownload(track); menuOpen = false }
                            )
                            player.isDownloaded(track) -> DropdownMenuItem(
                                text = { Text("Remove offline download") },
                                leadingIcon = { Text("⌫") },
                                onClick = { player.removeDownloadedTrack(track); menuOpen = false }
                            )
                            else -> DropdownMenuItem(
                                text = { Text("Download for offline") },
                                leadingIcon = { Text("↓") },
                                onClick = { player.downloadTrack(track); menuOpen = false }
                            )
                        }
                        if (!player.isDownloading(track) && !player.isDownloaded(track) &&
                            !player.isDownloadScheduled(track)
                        ) {
                            DropdownMenuItem(
                                text = { Text("Schedule offline download") },
                                leadingIcon = { Text("◷") },
                                onClick = {
                                    val delayChoices = linkedMapOf(
                                        "In 15 minutes" to 15L,
                                        "In 1 hour" to 60L,
                                        "In 3 hours" to 180L,
                                        "In 6 hours" to 360L,
                                        "In 12 hours" to 720L,
                                        "In 24 hours" to 1440L
                                    )
                                    val selectedDelay = javax.swing.JOptionPane.showInputDialog(
                                        null,
                                        "When should Quantune download this track?",
                                        "Schedule offline download",
                                        javax.swing.JOptionPane.QUESTION_MESSAGE,
                                        null,
                                        delayChoices.keys.toTypedArray(),
                                        "In 1 hour"
                                    ) as? String
                                    selectedDelay?.let { label ->
                                        delayChoices[label]?.let { player.scheduleDownload(track, it) }
                                    }
                                    menuOpen = false
                                }
                            )
                        }
                    }

                    if (player.playlists.isNotEmpty()) {
                        player.playlists.forEach { playlist ->
                            DropdownMenuItem(
                                text = { Text("Add to " + playlist.name) },
                                leadingIcon = { Text("▦") },
                                onClick = { player.addToPlaylist(playlist.id, track); menuOpen = false }
                            )
                        }
                    } else {
                        DropdownMenuItem(text = { Text("Create a playlist first") }, enabled = false, onClick = {})
                    }
                    DropdownMenuItem(
                        text = { Text(if (track.remoteId != null) "Remove from queue" else "Remove from library") },
                        leadingIcon = { Text("⌫") },
                        onClick = {
                            if (track.remoteId != null) player.removeFromQueue(track)
                            else player.removeFromLibrary(track)
                            menuOpen = false
                        }
                    )
                }
            }
            IconButton(onClick = { player.play(track) }) {
                Text(if (selected && player.isPlaying) "Ⅱ" else "▶", fontSize = 16.sp, color = Accent)
            }
        }
    }

    if (showTagEditor) {
        AlertDialog(
            onDismissRequest = { showTagEditor = false },
            title = { Text("Edit audio tags") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        track.file.name,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                    )
                    OutlinedTextField(
                        value = editTitle,
                        onValueChange = { editTitle = it },
                        singleLine = true,
                        label = { Text("Title") }
                    )
                    OutlinedTextField(
                        value = editArtist,
                        onValueChange = { editArtist = it },
                        singleLine = true,
                        label = { Text("Artist") }
                    )
                    OutlinedTextField(
                        value = editAlbum,
                        onValueChange = { editAlbum = it },
                        singleLine = true,
                        label = { Text("Album") }
                    )
                    OutlinedTextField(
                        value = editGenre,
                        onValueChange = { editGenre = it },
                        singleLine = true,
                        label = { Text("Genre") }
                    )
                    OutlinedButton(onClick = { chooseCoverImage(player) { coverArtBytes = it } }) {
                        Text(if (coverArtBytes == null) "Choose cover art" else "Cover art selected")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    player.updateTrackMetadata(track, editTitle, editArtist, editAlbum, coverArtBytes, editGenre)
                    showTagEditor = false
                }) { Text("Save tags") }
            },
            dismissButton = { TextButton(onClick = { showTagEditor = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun EmptyPanel(title: String, subtitle: String, action: String?, onAction: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            Modifier.fillMaxWidth().padding(35.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("♫", fontSize = 34.sp, color = Accent)
            Spacer(Modifier.height(10.dp))
            Text(title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(5.dp))
            Text(
                subtitle,
                modifier = Modifier.widthIn(max = 520.dp),
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.56f)
            )
            if (action != null) {
                Spacer(Modifier.height(15.dp))
                Button(onClick = onAction) { Text(action) }
            }
        }
    }
}

@Composable
private fun FullPlayerPage(player: DesktopPlayer) {
    var showSleepTimerDialog by remember { mutableStateOf(false) }
    var customSleepTimerMinutes by remember { mutableIntStateOf(60) }

    val track = player.currentTrack
    val displayedLyrics = player.displayedLyrics
    val timeline = remember(track?.identity, displayedLyrics.size, player.showTranslatedLyrics) {
        LineSyncedLyricTimeline.build(displayedLyrics)
    }
    var showSyncControls by remember(track?.identity) { mutableStateOf(false) }
    var lyricsSyncOffsetMs by remember(track?.identity) { mutableLongStateOf(0L) }
    val lyricsPositionMs = (player.positionMs - lyricsSyncOffsetMs).coerceAtLeast(0L)
    val activeIndex = LineSyncedLyricTimeline.activeLineIndexAtStart(timeline, lyricsPositionMs, player.durationMs)
    val lyricsListState = rememberLazyListState()
    LaunchedEffect(track?.identity, activeIndex, displayedLyrics.size) {
        if (activeIndex >= 0 && activeIndex < displayedLyrics.size) {
            lyricsListState.animateScrollToItem(activeIndex)
        }
    }

    Row(
        Modifier.fillMaxSize().onPreviewKeyEvent { event ->
            if (!player.keyboardShortcutsEnabled || event.type != KeyEventType.KeyDown) false
            else when {
                event.key == Key.Escape -> { player.closeFullPlayer(); true }
                event.isCtrlPressed && event.key == Key.DirectionLeft -> { player.previous(); true }
                event.isCtrlPressed && event.key == Key.DirectionRight -> { player.next(); true }
                event.key == Key.Spacebar -> { player.togglePlayPause(); true }
                event.key == Key.DirectionLeft -> { player.seek((player.positionMs - 5000L).coerceAtLeast(0L)); true }
                event.key == Key.DirectionRight -> { player.seek((player.positionMs + 5000L).coerceAtMost(player.durationMs)); true }
                else -> false
            }
        }.padding(horizontal = 18.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Match Android landscape: equal playback and lyrics panes.
        Column(
            Modifier.weight(1f).fillMaxHeight(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                Modifier.fillMaxWidth().height(48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Surface(
                    onClick = player::closeFullPlayer,
                    modifier = Modifier.size(42.dp),
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.075f)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text("⌄", fontSize = 25.sp, color = MaterialTheme.colorScheme.onSurface)
                    }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "NOW PLAYING",
                        fontSize = 10.sp,
                        letterSpacing = 1.7.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f)
                    )
                    Text(
                        track?.album?.takeIf { it.isNotBlank() } ?: "Random",
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.52f),
                        maxLines = 1
                    )
                }
                Spacer(Modifier.size(42.dp))
            }

            BoxWithConstraints(
                Modifier.fillMaxWidth().weight(1f),
                contentAlignment = Alignment.Center
            ) {
                if (track != null) {
                    val availableArtwork = minOf(maxWidth - 20.dp, maxHeight - 12.dp, 270.dp)
                        .coerceAtLeast(72.dp)
                    val artworkSize = (availableArtwork * player.playerArtworkScale).coerceAtLeast(72.dp)
                    TrackArtwork(
                        track = track,
                        size = artworkSize,
                        selected = true,
                        shapeName = when (player.playerLayout) {
                            "Vinyl" -> "Circle"
                            "Cassette" -> "Square"
                            else -> player.playerArtworkShape
                        },
                        gestureModifier = Modifier.desktopCoverGestures(player)
                    )
                } else {
                    EmptyPanel(
                        title = "Nothing is playing",
                        subtitle = "Choose a song from Explore, Search or Local Music.",
                        action = "Search music",
                        onAction = { player.page = DesktopPage.SEARCH }
                    )
                }
            }

            if (track != null) {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        track.title,
                        modifier = Modifier.fillMaxWidth(),
                        fontSize = 18.sp,
                        fontWeight = when (player.playerTitleWeight) {
                            "Light" -> FontWeight.Light
                            "Regular" -> FontWeight.Normal
                            else -> FontWeight.Bold
                        },
                        maxLines = 1,
                        textAlign = if (player.playerTitleAlign == "Left") {
                            androidx.compose.ui.text.style.TextAlign.Start
                        } else {
                            androidx.compose.ui.text.style.TextAlign.Center
                        }
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        track.artist,
                        modifier = Modifier.fillMaxWidth(),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.58f),
                        maxLines = 1,
                        textAlign = if (player.playerTitleAlign == "Left") {
                            androidx.compose.ui.text.style.TextAlign.Start
                        } else {
                            androidx.compose.ui.text.style.TextAlign.Center
                        }
                    )
                }

                if (player.visualizerEnabled && player.nowPlayingCoverAnimation != "None") {
                    Spacer(Modifier.height(5.dp))
                    TrackVisualizer(player, 16.dp)
                }

                val playerActions = player.playerButtons
                val actionsSurface: @Composable () -> Unit = {
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        playerActions.forEach { action ->
                            when (action) {
                                "lyrics" -> TextButton(onClick = { player.showLyricsOverlay = true }) { Text("Floating lyrics") }
                                "like" -> TextButton(onClick = { player.toggleLiked(track) }) {
                                    Text(if (player.isLiked(track)) "♥ Liked" else "♡ Like")
                                }
                                "dislike" -> TextButton(onClick = { player.toggleDisliked(track) }) {
                                    Text(if (player.isDisliked(track)) "▾ Disliked" else "▿ Dislike")
                                }
                                "shuffle" -> TextButton(onClick = { player.shuffle = !player.shuffle; player.persistSettings() }) {
                                    Text(if (player.shuffle) "Shuffle on" else "Shuffle")
                                }
                                "repeat" -> TextButton(onClick = { player.repeatOne = !player.repeatOne; player.persistSettings() }) {
                                    Text(if (player.repeatOne) "Repeat one" else "Repeat")
                                }
                                "plain_lyrics" -> TextButton(onClick = { player.page = DesktopPage.LYRICS }) { Text("Lyrics") }
                                "queue" -> TextButton(onClick = { player.page = DesktopPage.QUEUE }) { Text("Queue") }
                                "download" -> TextButton(
                                    onClick = { player.downloadTrack(track) },
                                    enabled = !player.isDownloaded(track) && !player.isDownloading(track)
                                ) { Text(if (player.isDownloaded(track)) "Downloaded" else "Download") }
                                "video" -> TextButton(onClick = {
                                    val url = track.sourceUrl ?: track.remoteId?.let { "https://www.youtube.com/watch?v=$it" }
                                    if (url != null) openExternalUrl(url) else player.errorMessage = "This track has no online video."
                                }, enabled = track.remoteId != null || track.sourceUrl != null) { Text("Video") }
                                "share" -> TextButton(onClick = {
                                    val value = track.sourceUrl ?: track.remoteId?.let { "https://music.youtube.com/watch?v=$it" } ?: track.file.toURI().toString()
                                    runCatching {
                                        java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(
                                            java.awt.datatransfer.StringSelection(value), null
                                        )
                                    }.onFailure { player.errorMessage = it.message ?: "Could not copy the track link." }
                                }) { Text("Share") }
                                "sleep" -> TextButton(onClick = { showSleepTimerDialog = true }) { Text("Sleep timer") }
                                "listen_together" -> TextButton(onClick = { player.page = DesktopPage.LISTEN_TOGETHER }) { Text("Listen Together") }
                                "visualizer" -> TextButton(onClick = { player.updateVisualizerEnabled(!player.visualizerEnabled) }) {
                                    Text(if (player.visualizerEnabled) "Hide visualizer" else "Visualizer")
                                }
                            }
                        }
                    }
                }
                if (player.playerButtonsPill) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.055f)
                    ) { Box(Modifier.padding(horizontal = 5.dp, vertical = 0.dp)) { actionsSurface() } }
                } else {
                    actionsSurface()
                }

                Spacer(Modifier.height(7.dp))
                TrackSeekSlider(player, Modifier.fillMaxWidth().padding(horizontal = 12.dp).height(26.dp))

                if (player.playerTimes != "None") {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (player.playerTimes == "Both" || player.playerTimes == "Elapsed") {
                            Text(
                                formatTime(player.positionMs),
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.56f)
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        if (player.playerTimes == "Both" || player.playerTimes == "Time left") {
                            val remaining = (player.durationMs - player.positionMs).coerceAtLeast(0L)
                            Text(
                                if (player.playerTimes == "Time left") "−" + formatTime(remaining) else formatTime(player.durationMs),
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.56f)
                            )
                        }
                    }
                }

                Spacer(Modifier.height(6.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(15.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if ("shuffle" in player.playerButtons) {
                        IconButton(onClick = { player.shuffle = !player.shuffle; player.persistSettings() }) {
                            Text("⇄", fontSize = 21.sp, color = if (player.shuffle) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                        }
                    }
                    IconButton(onClick = player::previous, enabled = player.queue.isNotEmpty()) {
                        Text("|◀", fontSize = 23.sp)
                    }
                    FilledIconButton(
                        onClick = player::togglePlayPause,
                        modifier = Modifier.size(58.dp),
                        shape = when (player.playerButtonStyle) {
                            "Round" -> CircleShape
                            "Square" -> RoundedCornerShape(5.dp)
                            "None" -> RoundedCornerShape(0.dp)
                            else -> RoundedCornerShape(18.dp)
                        }
                    ) {
                        Text(if (player.isPlaying) "Ⅱ" else "▶", fontSize = 24.sp)
                    }
                    IconButton(onClick = player::next, enabled = player.queue.isNotEmpty()) {
                        Text("▶|", fontSize = 23.sp)
                    }
                    if ("repeat" in player.playerButtons) {
                        IconButton(onClick = { player.repeatOne = !player.repeatOne; player.persistSettings() }) {
                            Text("↻", fontSize = 21.sp, color = if (player.repeatOne) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }

                TextButton(
                    onClick = { player.page = DesktopPage.QUEUE },
                    modifier = Modifier.height(28.dp)
                ) { Text("⌄  Up next", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f)) }


                if (player.downloadStatusMessage.isNotBlank() && player.isDownloading(track)) {
                    Text(
                        player.downloadStatusMessage,
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.48f),
                        maxLines = 1
                    )
                }
            }
        }

        Surface(
            modifier = Modifier.weight(1f).fillMaxHeight(),
            shape = desktopRoundedShape(24.dp),
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.035f)
        ) {
            Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("LYRICS", fontSize = 10.sp, letterSpacing = 1.7.sp, color = Accent, fontWeight = FontWeight.ExtraBold)
                        Text(
                            player.lyricsStatus,
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                            maxLines = 1
                        )
                    }
                    TextButton(onClick = { showSyncControls = !showSyncControls }, enabled = player.lyricsAreSynced) {
                        Text("Sync", fontSize = 11.sp, color = if (showSyncControls) Accent else MaterialTheme.colorScheme.onSurface)
                    }
                    TextButton(
                        onClick = player::reloadLyrics,
                        enabled = track != null && !player.isLyricsLoading
                    ) { Text(if (player.isLyricsLoading) "↻" else "Refresh", fontSize = 11.sp) }
                    TextButton(
                        onClick = player::translateLyrics,
                        enabled = player.lyrics.isNotEmpty() && player.lyricsTranslationSettings.enabled && !player.isLyricsTranslating
                    ) { Text(if (player.isLyricsTranslating) "…" else "Translate", fontSize = 11.sp) }
                    if (player.hasTranslatedLyricsForCurrentTrack) {
                        TextButton(onClick = { player.showTranslatedLyrics = !player.showTranslatedLyrics }) {
                            Text(if (player.showTranslatedLyrics) "Original" else "Translation", fontSize = 11.sp)
                        }
                    }
                }

                if (showSyncControls && player.lyricsAreSynced) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.End
                    ) {
                        Text("Lyrics sync", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
                        Spacer(Modifier.width(8.dp))
                        TextButton(
                            onClick = { lyricsSyncOffsetMs = (lyricsSyncOffsetMs - 250L).coerceIn(-10000L, 10000L) }
                        ) { Text("−0.25s", fontSize = 10.sp) }
                        Text(
                            String.format(Locale.US, "%+.2fs", lyricsSyncOffsetMs / 1000f),
                            fontSize = 10.sp,
                            color = Accent
                        )
                        TextButton(
                            onClick = { lyricsSyncOffsetMs = (lyricsSyncOffsetMs + 250L).coerceIn(-10000L, 10000L) }
                        ) { Text("+0.25s", fontSize = 10.sp) }
                        TextButton(onClick = { lyricsSyncOffsetMs = 0L }) { Text("Reset", fontSize = 10.sp) }
                    }
                }

                Surface(
                    modifier = Modifier.fillMaxWidth().padding(top = 7.dp, bottom = 8.dp),
                    shape = RoundedCornerShape(17.dp),
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f)
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 9.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        TrackArtwork(track = track, size = 46.dp, shapeName = player.playerArtworkShape)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(track?.title ?: "Nothing is playing", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            Text(
                                track?.artist ?: "Choose a track to see its lyrics",
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.58f),
                                maxLines = 1
                            )
                            if (player.lyricsTranslationStatus.isNotBlank() && player.showTranslatedLyrics) {
                                Text(player.lyricsTranslationStatus, fontSize = 9.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f), maxLines = 1)
                            }
                        }
                        IconButton(onClick = player::previous, enabled = player.queue.isNotEmpty()) { Text("|◀", fontSize = 16.sp) }
                        FilledIconButton(onClick = player::togglePlayPause, modifier = Modifier.size(34.dp), shape = CircleShape) {
                            Text(if (player.isPlaying) "Ⅱ" else "▶", fontSize = 15.sp)
                        }
                        IconButton(onClick = player::next, enabled = player.queue.isNotEmpty()) { Text("▶|", fontSize = 16.sp) }
                    }
                }

                if (displayedLyrics.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        EmptyPanel(
                            title = if (player.isLyricsLoading) "Looking for lyrics…" else "No lyrics found",
                            subtitle = "Quantune checks local lyrics and available synced and plain lyrics providers.",
                            action = if (track == null) "Search music" else "Try again",
                            onAction = { if (track == null) player.page = DesktopPage.SEARCH else player.reloadLyrics() }
                        )
                    }
                } else {
                    Text(
                        displayedLyrics.size.toString() + " lines · " + if (player.lyricsAreSynced) "Synced" else "Plain lyrics",
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 5.dp, vertical = 2.dp),
                        fontSize = 9.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.48f)
                    )
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        state = lyricsListState,
                        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 30.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                        itemsIndexed(displayedLyrics) { index, line ->
                            val active = index == activeIndex && player.lyricsAreSynced
                            Text(
                                buildTimedLyricText(
                                    line.content,
                                    line.words,
                                    lyricsPositionMs,
                                    active,
                                    MaterialTheme.colorScheme.onSurface,
                                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                                    cadenceEnabled = player.lyricsCadenceEnabled
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = player.lyricsAreSynced) { player.seek((line.startTimeMs + lyricsSyncOffsetMs).coerceAtLeast(0L)) }
                                    .padding(horizontal = 8.dp, vertical = 5.dp),
                                fontSize = if (active) {
                                    when (player.lyricsTextSize) {
                                        "Smaller" -> 18.sp
                                        "Small" -> 20.sp
                                        "Large" -> 25.sp
                                        "Larger" -> 28.sp
                                        else -> 22.sp
                                    }
                                } else {
                                    when (player.lyricsTextSize) {
                                        "Smaller" -> 13.sp
                                        "Small" -> 14.sp
                                        "Large" -> 18.sp
                                        "Larger" -> 20.sp
                                        else -> 16.sp
                                    }
                                },
                                lineHeight = if (active) 30.sp else 23.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                fontFamily = when (player.lyricsFontFamily) {
                                    "Serif" -> FontFamily.Serif
                                    "Mono" -> FontFamily.Monospace
                                    "Sans" -> FontFamily.SansSerif
                                    else -> FontFamily.SansSerif
                                },
                                textAlign = when {
                                    player.lyricsAlignment == "Center" -> androidx.compose.ui.text.style.TextAlign.Center
                                    player.lyricsAlignment == "Original" && line.isRightAligned -> androidx.compose.ui.text.style.TextAlign.End
                                    else -> androidx.compose.ui.text.style.TextAlign.Start
                                },
                                color = when {
                                    player.lyricsColorStyle == "White" -> Color.White.copy(alpha = if (active) 1f else 0.48f)
                                    player.lyricsColorStyle == "UI Matching" -> MaterialTheme.colorScheme.primary.copy(alpha = if (active) 1f else 0.42f)
                                    active -> MaterialTheme.colorScheme.onSurface
                                    else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.42f)
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    if (showSleepTimerDialog) {
        AlertDialog(
            onDismissRequest = { showSleepTimerDialog = false },
            title = { Text("Sleep Timer") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        when (player.sleepTimerMode) {
                            "END_OF_SONG" -> "Stop at the end of the current track."
                            "END_OF_QUEUE" -> "Stop when the queue finishes."
                            "CUSTOM" -> "A custom countdown is active."
                            else -> "Choose when playback should stop."
                        },
                        fontSize = 12.sp
                    )
                    Text("Custom timer · " + customSleepTimerMinutes + " minutes", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Slider(
                        value = customSleepTimerMinutes.toFloat(),
                        onValueChange = { customSleepTimerMinutes = it.toInt().coerceIn(1, 300) },
                        valueRange = 1f..300f,
                        steps = 58
                    )
                }
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    Button(onClick = {
                        player.startCustomSleepTimer(customSleepTimerMinutes)
                        showSleepTimerDialog = false
                    }) { Text("Start countdown") }
                    TextButton(onClick = {
                        player.updateSleepTimerMode("END_OF_SONG")
                        showSleepTimerDialog = false
                    }) { Text("Stop at end of current track") }
                    TextButton(onClick = {
                        player.updateSleepTimerMode("END_OF_QUEUE")
                        showSleepTimerDialog = false
                    }) { Text("Stop at end of queue") }
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        player.updateSleepTimerMode("OFF")
                        showSleepTimerDialog = false
                    }) { Text("Cancel timer") }
                    TextButton(onClick = { showSleepTimerDialog = false }) { Text("Close") }
                }
            }
        )
    }
}
@Composable
private fun MiniPlayer(player: DesktopPlayer, compact: Boolean) {
    val miniHeight = when (player.miniPlayerStyle) {
        "Compact" -> if (compact) 72.dp else 82.dp
        "Pill" -> if (compact) 82.dp else 92.dp
        "Flat" -> if (compact) 80.dp else 92.dp
        else -> if (compact) 88.dp else 100.dp
    }
    val miniShape = when (player.miniPlayerStyle) {
        "Flat" -> RoundedCornerShape(0.dp)
        "Compact" -> desktopRoundedShape(14.dp)
        "Pill" -> RoundedCornerShape(50)
        else -> desktopRoundedShape(18.dp)
    }
    val controlShape = when (player.miniPlayerControlShape) {
        "Circle" -> androidx.compose.foundation.shape.CircleShape
        "Pill" -> RoundedCornerShape(50)
        "None" -> RoundedCornerShape(0.dp)
        else -> desktopRoundedShape(12.dp)
    }
    Surface(
        modifier = Modifier.fillMaxWidth().height(miniHeight).desktopMiniPlayerGestures(player),
        shape = miniShape,
        color = if (player.miniPlayerStyle == "Flat") MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.surface,
        shadowElevation = if (player.miniPlayerStyle == "Flat") 0.dp else 10.dp
    ) {
        Box(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxSize().padding(
                    horizontal = if (compact) 10.dp else 23.dp,
                    vertical = if (compact) 8.dp else 12.dp
                ),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.size(if (compact) 42.dp else 54.dp)) {
                    TrackArtwork(
                        player.currentTrack,
                        if (compact) 42.dp else 54.dp,
                        shapeName = player.playerArtworkShape
                    )
                    if (player.miniPlayerProgressStyle == "Matching cover" && player.durationMs > 0L) {
                        val matchingCoverProgressColor = MaterialTheme.colorScheme.primary
                        Canvas(Modifier.fillMaxSize().padding(1.dp)) {
                            drawArc(
                                color = matchingCoverProgressColor,
                                startAngle = -90f,
                                sweepAngle = 360f * (player.positionMs.toFloat() / player.durationMs.toFloat()).coerceIn(0f, 1f),
                                useCenter = false,
                                style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx())
                            )
                        }
                    }
                }
                Spacer(Modifier.width(if (compact) 8.dp else 12.dp))
                Column(Modifier.width(if (compact) 118.dp else 190.dp)) {
                    Text(
                        player.currentTrack?.title ?: "Choose something to play",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                    Text(
                        player.currentTrack?.artist ?: "Your Quantune player is ready",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.54f),
                        maxLines = 1
                    )
                    if (player.showSyncedLyricsInPlayer && player.lyricsAreSynced && player.displayedLyrics.isNotEmpty()) {
                        val timeline = remember(player.currentTrack?.identity, player.displayedLyrics.size) {
                            LineSyncedLyricTimeline.build(player.displayedLyrics)
                        }
                        val activeLine = LineSyncedLyricTimeline.activeLineIndexAtStart(timeline, player.positionMs, player.durationMs)
                        if (activeLine in player.displayedLyrics.indices) {
                            Text(
                                player.displayedLyrics[activeLine].content,
                                fontSize = 9.sp,
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.92f),
                                maxLines = 1
                            )
                        }
                    }
                }
                Spacer(Modifier.width(if (compact) 8.dp else 12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = player::openFullPlayer, enabled = player.currentTrack != null, modifier = Modifier.size(if (compact) 34.dp else 48.dp)) {
                        Text("⤢", fontSize = 17.sp)
                    }
                    IconButton(onClick = player::previous, enabled = player.queue.isNotEmpty(), modifier = Modifier.size(if (compact) 34.dp else 48.dp)) {
                        Text(if (player.miniPlayerControlIcons == "Chevron") "‹" else if (player.miniPlayerControlIcons == "Seek") "⏮" else "|◀")
                    }
                    FilledIconButton(
                        onClick = player::togglePlayPause,
                        enabled = player.currentTrack != null,
                        modifier = Modifier.size(if (compact) 36.dp else 48.dp),
                        shape = controlShape
                    ) {
                        Text(if (player.isPlaying) "Ⅱ" else "▶", fontSize = 17.sp)
                    }
                    IconButton(onClick = player::next, enabled = player.queue.isNotEmpty(), modifier = Modifier.size(if (compact) 34.dp else 48.dp)) {
                        Text(if (player.miniPlayerControlIcons == "Chevron") "›" else if (player.miniPlayerControlIcons == "Seek") "⏭" else "▶|")
                    }
                }
                Spacer(Modifier.width(if (compact) 8.dp else 18.dp))
                Column(Modifier.weight(1f)) {
                    if (!compact) TrackVisualizer(player, 12.dp)
                    when (player.miniPlayerProgressStyle) {
                        "Line" -> TrackSeekSlider(player, Modifier.fillMaxWidth().height(22.dp))
                        "Ring" -> if (player.durationMs > 0L) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                                CircularProgressIndicator(
                                    progress = { (player.positionMs.toFloat() / player.durationMs.toFloat()).coerceIn(0f, 1f) },
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp
                                )
                            }
                        }
                    }
                    if (player.playerTimes != "None") {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            if (player.playerTimes == "Both" || player.playerTimes == "Elapsed") {
                                Text(formatTime(player.positionMs), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
                            }
                            Spacer(Modifier.weight(1f))
                            if (player.playerTimes == "Both" || player.playerTimes == "Time left") {
                                Text(
                                    if (player.playerTimes == "Time left") "-" + formatTime((player.durationMs - player.positionMs).coerceAtLeast(0L)) else formatTime(player.durationMs),
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                                )
                            }
                        }
                    }
                }
                if (!compact) {
                    Spacer(Modifier.width(20.dp))
                    Column(Modifier.width(105.dp)) {
                        Text("VOLUME", fontSize = 9.sp, letterSpacing = 1.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.48f))
                        Slider(value = player.volumeLevel, onValueChange = player::updateVolume, modifier = Modifier.fillMaxWidth().height(22.dp))
                    }
                }
            }
            if (player.miniPlayerProgressStyle == "Fill" && player.durationMs > 0L) {
                LinearProgressIndicator(
                    progress = { (player.positionMs.toFloat() / player.durationMs.toFloat()).coerceIn(0f, 1f) },
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = Color.Transparent
                )
            }
        }
    }
}

@Composable
private fun FloatingMiniPlayer(player: DesktopPlayer) {
    Column(
        Modifier.fillMaxSize().background(
            if (player.minimizerBackgroundStyle == "Artwork") MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface
        ).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TrackArtwork(
                player.currentTrack,
                player.minimizerCompactArtworkSize.dp,
                shapeName = player.playerArtworkShape
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(player.currentTrack?.title ?: "Quantune", fontWeight = FontWeight.SemiBold, maxLines = 1)
                Text(player.currentTrack?.artist ?: "No track playing", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f), maxLines = 1)
            }
            IconButton(onClick = player::previous) { Text("|◀") }
            FilledIconButton(onClick = player::togglePlayPause) { Text(if (player.isPlaying) "Ⅱ" else "▶") }
            IconButton(onClick = player::next) { Text("▶|") }
        }
        if (player.nowPlayingCoverAnimation != "None") TrackVisualizer(player, 12.dp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(formatTime(player.positionMs), fontSize = 10.sp)
            TrackSeekSlider(player, Modifier.weight(1f).padding(horizontal = 8.dp))
            Text(formatTime(player.durationMs), fontSize = 10.sp)
        }
    }
}


@Composable
private fun TrackSeekSlider(player: DesktopPlayer, modifier: Modifier = Modifier) {
    val trackIdentity = player.currentTrack?.identity
    val durationSnapshot = player.durationMs
    var dragging by remember(trackIdentity) { mutableStateOf(false) }
    var preview by remember(trackIdentity) { mutableFloatStateOf(0f) }

    LaunchedEffect(trackIdentity, player.positionMs, durationSnapshot, dragging) {
        if (!dragging) {
            preview = if (durationSnapshot > 0L) {
                (player.positionMs.toFloat() / durationSnapshot.toFloat()).coerceIn(0f, 1f)
            } else 0f
        }
    }

    val progress = preview.coerceIn(0f, 1f)
    val activeColor = when (player.scrubberColor) {
        "White" -> Color.White
        else -> MaterialTheme.colorScheme.primary
    }
    val inactiveColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.22f)
    Box(modifier) {
        Canvas(Modifier.matchParentSize()) {
            val centreY = size.height / 2f
            val progressX = size.width * progress
            val thicknessDp = player.scrubberThickness.coerceIn(0.5f, 2f)
            val thickness = when (player.scrubberStyle) {
                "Hairline" -> 1.dp.toPx()
                "Line" -> 2.dp.toPx() * thicknessDp
                "Segmented Block" -> 5.dp.toPx() * thicknessDp
                else -> 4.dp.toPx() * thicknessDp
            }.coerceIn(1f, size.height.coerceAtLeast(1f))
            val radius = CornerRadius(thickness / 2f, thickness / 2f)

            when (player.scrubberStyle) {
                "Segmented Block" -> {
                    val count = 48
                    val gap = 2.dp.toPx()
                    val segmentWidth = ((size.width - gap * (count - 1)) / count).coerceAtLeast(1f)
                    repeat(count) { index ->
                        val left = index * (segmentWidth + gap)
                        val isActive = (index + 1).toFloat() / count <= progress + 0.0001f
                        drawRoundRect(
                            color = if (isActive) activeColor else inactiveColor,
                            topLeft = Offset(left, centreY - thickness / 2f),
                            size = Size(segmentWidth, thickness),
                            cornerRadius = radius
                        )
                    }
                }
                "Waveform" -> {
                    val values = player.visualizerBars
                    val bars = if (values.isNotEmpty()) values else List(48) { 0.12f }
                    val gap = 2.dp.toPx()
                    val barWidth = ((size.width - gap * (bars.size - 1)) / bars.size).coerceAtLeast(1f)
                    bars.forEachIndexed { index, raw ->
                        val barHeight = (0.18f + raw.coerceIn(0f, 1f) * 0.82f) * size.height * 0.82f
                        val left = index * (barWidth + gap)
                        drawRoundRect(
                            color = if (index.toFloat() / bars.size < progress) activeColor else inactiveColor,
                            topLeft = Offset(left, centreY - barHeight / 2f),
                            size = Size(barWidth, barHeight.coerceAtLeast(1f)),
                            cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
                        )
                    }
                }
                else -> {
                    drawRoundRect(
                        color = inactiveColor,
                        topLeft = Offset(0f, centreY - thickness / 2f),
                        size = Size(size.width, thickness),
                        cornerRadius = radius
                    )
                    if (progressX > 0f) {
                        drawRoundRect(
                            color = activeColor,
                            topLeft = Offset(0f, centreY - thickness / 2f),
                            size = Size(progressX.coerceAtMost(size.width), thickness),
                            cornerRadius = radius
                        )
                    }
                }
            }

            val markerX = progressX.coerceIn(0f, size.width)
            when (player.scrubberThumbStyle) {
                "Dot" -> drawCircle(activeColor, radius = 4.dp.toPx(), center = Offset(markerX, centreY))
                "Ring" -> {
                    drawCircle(activeColor, radius = 5.dp.toPx(), center = Offset(markerX, centreY), style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx()))
                }
                "Line" -> drawLine(
                    color = activeColor,
                    start = Offset(markerX, centreY - 8.dp.toPx()),
                    end = Offset(markerX, centreY + 8.dp.toPx()),
                    strokeWidth = 2.dp.toPx(),
                    cap = androidx.compose.ui.graphics.StrokeCap.Round
                )
            }
        }
        Slider(
            value = progress,
            onValueChange = { value ->
                dragging = true
                preview = value.coerceIn(0f, 1f)
            },
            onValueChangeFinished = {
                val targetIdentity = trackIdentity
                val targetDuration = durationSnapshot
                val targetFraction = preview
                dragging = false
                if (
                    targetIdentity != null &&
                    targetDuration > 0L &&
                    player.currentTrack?.identity == targetIdentity
                ) {
                    player.seek((targetFraction * targetDuration.toFloat()).toLong())
                }
            },
            enabled = trackIdentity != null && durationSnapshot > 0L,
            modifier = Modifier.matchParentSize(),
            colors = SliderDefaults.colors(
                thumbColor = Color.Transparent,
                activeTrackColor = Color.Transparent,
                inactiveTrackColor = Color.Transparent,
                activeTickColor = Color.Transparent,
                inactiveTickColor = Color.Transparent
            )
        )
    }
}

@Composable
private fun TrackVisualizer(player: DesktopPlayer, height: Dp) {
    if (!player.visualizerEnabled) return
    val values = player.visualizerBars
    val activeColor = when (player.visualizerColorStyle) {
        "White" -> Color.White
        "UI Matching" -> MaterialTheme.colorScheme.onSurface
        else -> MaterialTheme.colorScheme.primary
    }
    val inactiveColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.24f)
    val gradientEnd = when (player.visualizerColorStyle) {
        "Gradient (Vertical)" -> MaterialTheme.colorScheme.secondary
        "Gradient (Horizontal)" -> MaterialTheme.colorScheme.tertiary
        "Cover" -> MaterialTheme.colorScheme.primary.copy(alpha = 0.72f)
        else -> activeColor
    }
    Canvas(Modifier.fillMaxWidth().height(height)) {
        if (values.isEmpty()) return@Canvas
        val gap = 1.dp.toPx()
        val count = values.size
        val barWidth = ((size.width - gap * (count - 1)) / count).coerceAtLeast(1f)
        val progress = if (player.durationMs > 0L) {
            (player.positionMs.toFloat() / player.durationMs.toFloat()).coerceIn(0f, 1f)
        } else 0f
        val activeCount = (progress * count).toInt()
        fun activeTint(index: Int): Color {
            if (!player.visualizerColorStyle.startsWith("Gradient")) return activeColor
            val fraction = if (count <= 1) 0f else index.toFloat() / (count - 1)
            return Color(
                red = activeColor.red + (gradientEnd.red - activeColor.red) * fraction,
                green = activeColor.green + (gradientEnd.green - activeColor.green) * fraction,
                blue = activeColor.blue + (gradientEnd.blue - activeColor.blue) * fraction,
                alpha = activeColor.alpha + (gradientEnd.alpha - activeColor.alpha) * fraction
            )
        }
        when (player.visualizerStyle) {
            "LINE" -> {
                if (values.size > 1) {
                    for (index in 0 until values.lastIndex) {
                        val x1 = index.toFloat() / (count - 1) * size.width
                        val x2 = (index + 1).toFloat() / (count - 1) * size.width
                        val y1 = size.height * (1f - values[index].coerceIn(0f, 1f))
                        val y2 = size.height * (1f - values[index + 1].coerceIn(0f, 1f))
                        drawLine(
                            color = if (index < activeCount) activeTint(index) else inactiveColor,
                            start = Offset(x1, y1),
                            end = Offset(x2, y2),
                            strokeWidth = 1.8.dp.toPx()
                        )
                    }
                }
            }
            "MIRROR" -> values.forEachIndexed { index, raw ->
                val barHeight = (raw.coerceIn(0f, 1f) * size.height * 0.46f).coerceAtLeast(1.5.dp.toPx())
                val left = index * (barWidth + gap)
                drawRoundRect(
                    color = if (index < activeCount) activeTint(index) else inactiveColor,
                    topLeft = Offset(left, size.height / 2f - barHeight),
                    size = Size(barWidth, barHeight * 2f),
                    cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
                )
            }
            else -> values.forEachIndexed { index, raw ->
                val barHeight = (raw.coerceIn(0f, 1f) * size.height).coerceAtLeast(1.5.dp.toPx())
                val left = index * (barWidth + gap)
                drawRoundRect(
                    color = if (index < activeCount) activeTint(index) else inactiveColor,
                    topLeft = Offset(left, (size.height - barHeight) / 2f),
                    size = Size(barWidth, barHeight),
                    cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
                )
            }
        }
    }
}


@Composable
private fun FloatingLyricsWindow(player: DesktopPlayer) {
    val displayedLyrics = player.displayedLyrics
    val timeline = remember(player.currentTrack, displayedLyrics.size, player.showTranslatedLyrics) {
        LineSyncedLyricTimeline.build(displayedLyrics)
    }
    val active = LineSyncedLyricTimeline.activeLineIndexAtStart(timeline, player.positionMs, player.durationMs)
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(player.currentTrack?.title ?: "Quantune lyrics", fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        Text(player.currentTrack?.artist ?: "", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(
                onClick = player::translateLyrics,
                enabled = !player.isLyricsTranslating && player.lyrics.isNotEmpty() &&
                    player.lyricsTranslationSettings.enabled
            ) { Text(if (player.isLyricsTranslating) "Translating…" else "Translate") }
            if (player.hasTranslatedLyricsForCurrentTrack) {
                TextButton(onClick = {
                    player.showTranslatedLyrics = !player.showTranslatedLyrics
                }) { Text(if (player.showTranslatedLyrics) "Original" else "Translation") }
            }
        }
        Text(
            player.lyricsTranslationStatus,
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.48f)
        )
        Spacer(Modifier.height(12.dp))
        if (displayedLyrics.isEmpty()) {
            Text(if (player.isLyricsLoading) "Searching for lyrics…" else player.lyricsStatus, fontSize = 13.sp)
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                contentPadding = PaddingValues(vertical = 30.dp)
            ) {
                itemsIndexed(displayedLyrics) { index, line ->
                    val lineIsActive = index == active && player.lyricsAreSynced
                    val activeColor = MaterialTheme.colorScheme.onSurface
                    val inactiveColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
                    val rendered = remember(line, player.positionMs, lineIsActive, activeColor, inactiveColor) {
                        buildTimedLyricText(line.content, line.words, player.positionMs, lineIsActive, activeColor, inactiveColor)
                    }
                    Text(
                        rendered,
                        modifier = Modifier.padding(vertical = 10.dp),
                        fontSize = if (lineIsActive) 22.sp else 16.sp,
                        fontWeight = if (lineIsActive) FontWeight.Bold else FontWeight.Medium,
                        color = if (lineIsActive) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
                    )
                }
            }
        }
    }
}

private fun chooseAndroidDatabaseImport(player: DesktopPlayer) {
    val chooser = JFileChooser().apply {
        dialogTitle = "Import Quantune Android database"
        isMultiSelectionEnabled = false
        fileSelectionMode = JFileChooser.FILES_ONLY
        fileFilter = FileNameExtensionFilter("SQLite databases", "db", "sqlite", "sqlite3")
    }
    if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
        player.importAndroidDatabase(chooser.selectedFile)
    }
}

private fun chooseAndroidDownloadsImport(player: DesktopPlayer) {
    val manifestChooser = JFileChooser().apply {
        dialogTitle = "Select Android downloaded-track preferences XML"
        isMultiSelectionEnabled = false
        fileSelectionMode = JFileChooser.FILES_ONLY
        fileFilter = FileNameExtensionFilter("SharedPreferences XML", "xml")
    }
    if (manifestChooser.showOpenDialog(null) != JFileChooser.APPROVE_OPTION) return

    val folderChooser = JFileChooser().apply {
        dialogTitle = "Select the folder containing copied Android audio downloads"
        isMultiSelectionEnabled = false
        fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
    }
    if (folderChooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
        player.importAndroidDownloads(manifestChooser.selectedFile, folderChooser.selectedFile)
    }
}

private fun choosePlaylistImport(player: DesktopPlayer) {
    val chooser = JFileChooser().apply {
        dialogTitle = "Import an M3U playlist"
        isMultiSelectionEnabled = false
        fileSelectionMode = JFileChooser.FILES_ONLY
        fileFilter = FileNameExtensionFilter("M3U playlists", "m3u", "m3u8")
    }
    if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
        if (!player.importPlaylistFile(chooser.selectedFile)) {
            player.errorMessage = "The playlist did not contain any available local audio files."
        }
    }
}

private fun chooseCoverImage(player: DesktopPlayer, onSelected: (ByteArray) -> Unit) {
    val chooser = JFileChooser().apply {
        dialogTitle = "Choose embedded cover art"
        fileSelectionMode = JFileChooser.FILES_ONLY
        fileFilter = FileNameExtensionFilter("Image files", "jpg", "jpeg", "png")
    }
    if (chooser.showOpenDialog(null) != JFileChooser.APPROVE_OPTION) return
    val file = chooser.selectedFile
    if (file.length() !in 1..(8L * 1024L * 1024L)) {
        player.errorMessage = "Cover art must be a non-empty image no larger than 8 MB."
        return
    }
    val bytes = runCatching { file.readBytes() }.getOrNull()
    val validImage = runCatching { javax.imageio.ImageIO.read(file) != null }.getOrDefault(false)
    if (bytes == null || !validImage) {
        player.errorMessage = "Quantune could not read the selected image."
        return
    }
    onSelected(bytes)
}

private fun choosePlaylistExport(name: String, onSave: (File) -> Unit) {
    val chooser = JFileChooser().apply {
        dialogTitle = "Export playlist"
        dialogType = JFileChooser.SAVE_DIALOG
        isMultiSelectionEnabled = false
        fileSelectionMode = JFileChooser.FILES_ONLY
        fileFilter = FileNameExtensionFilter("M3U playlist", "m3u")
        selectedFile = File(name.replace(Regex("[\\\\/:*?\"<>|]"), "_") + ".m3u")
    }
    if (chooser.showSaveDialog(null) == JFileChooser.APPROVE_OPTION) {
        var destination = chooser.selectedFile
        if (!destination.name.endsWith(".m3u", ignoreCase = true)) {
            destination = File(destination.parentFile, destination.name + ".m3u")
        }
        onSave(destination)
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
    return String.format(Locale.US, "%.2f GB", mb / 1024.0)
}

private fun formatTime(milliseconds: Long): String {
    val totalSeconds = milliseconds.coerceAtLeast(0L) / 1000L
    return String.format(Locale.US, "%d:%02d", totalSeconds / 60L, totalSeconds % 60L)
}

private fun chooseMusicFiles(onPicked: (List<File>) -> Unit) {
    val chooser = JFileChooser().apply {
        dialogTitle = "Add music to Quantune"
        isMultiSelectionEnabled = true
        fileSelectionMode = JFileChooser.FILES_ONLY
        fileFilter = FileNameExtensionFilter(
            "Audio files (MP3, WAV, AIFF, AU, FLAC, M4A, AAC, OGG, APE)",
            "mp3", "wav", "aiff", "aif", "au", "flac", "m4a", "aac", "ogg", "ape"
        )
    }
    if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
        val selected = chooser.selectedFiles?.toList().orEmpty().ifEmpty { listOfNotNull(chooser.selectedFile) }
        onPicked(selected)
    }
}

private fun chooseMusicFolderPath(onPicked: (File) -> Unit) {
    val chooser = JFileChooser().apply {
        dialogTitle = "Add a Quantune music folder"
        fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
        isAcceptAllFileFilterUsed = false
    }
    if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
        chooser.selectedFile?.let(onPicked)
    }
}

private fun chooseMusicFolder(onPicked: (List<File>) -> Unit) {
    val chooser = JFileChooser().apply {
        dialogTitle = "Choose a music folder"
        fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
    }
    if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
        val folder = chooser.selectedFile
        val supported = setOf("mp3", "wav", "aiff", "aif", "au", "flac", "m4a", "aac", "ogg", "ape")
        val files = folder.walkTopDown()
            .filter { it.isFile && it.extension.lowercase(Locale.ROOT) in supported }
            .take(5000)
            .toList()
        onPicked(files)
    }
}
