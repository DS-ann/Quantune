package com.dsann.quantune.windows

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*
import com.dsann.music.data.lyrics.LineSyncedLyricTimeline
import java.io.File
import java.util.Locale
import javax.swing.JFileChooser
import javax.swing.filechooser.FileNameExtensionFilter

private val Accent = Color(0xFFB69BFF)
private val AccentDeep = Color(0xFF8D6AE6)

enum class DesktopPage(val title: String, val glyph: String) {
    EXPLORE("Explore", "⌂"),
    LIBRARY("Library", "♫"),
    QUEUE("Queue", "≡"),
    LYRICS("Lyrics", "♪"),
    PLAYLISTS("Playlists", "▦"),
    SETTINGS("Settings", "⚙")
}

fun main() = application {
    val player = remember { DesktopPlayer() }
    val windowState = rememberWindowState(size = DpSize(1440.dp, 920.dp))
    DisposableEffect(player) {
        onDispose { player.close() }
    }
    Window(
        onCloseRequest = ::exitApplication,
        title = "Quantune",
        state = windowState,
        resizable = true
    ) {
        val scheme = if (player.isDark) {
            darkColorScheme(
                primary = Accent,
                onPrimary = Color(0xFF20172F),
                secondary = Color(0xFFCFBFFF),
                background = Color(0xFF111015),
                surface = Color(0xFF19171F),
                surfaceVariant = Color(0xFF25222D),
                onBackground = Color(0xFFF4F0FA),
                onSurface = Color(0xFFF4F0FA)
            )
        } else {
            lightColorScheme(
                primary = AccentDeep,
                onPrimary = Color.White,
                secondary = Color(0xFF7555C8),
                background = Color(0xFFF7F5FA),
                surface = Color.White,
                surfaceVariant = Color(0xFFEDE9F4),
                onBackground = Color(0xFF211D2A),
                onSurface = Color(0xFF211D2A)
            )
        }
        MaterialTheme(colorScheme = scheme) {
            QuantuneApp(player)
        }
    }
}

@Composable
private fun QuantuneApp(player: DesktopPlayer) {
    Row(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Sidebar(player)
        Column(Modifier.weight(1f).fillMaxHeight()) {
            TopBar(player)
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (player.page) {
                    DesktopPage.EXPLORE -> ExplorePage(player)
                    DesktopPage.LIBRARY -> LibraryPage(player)
                    DesktopPage.QUEUE -> QueuePage(player)
                    DesktopPage.LYRICS -> LyricsPage(player)
                    DesktopPage.PLAYLISTS -> PlaylistsPage()
                    DesktopPage.SETTINGS -> SettingsPage(player)
                }
            }
            MiniPlayer(player)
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
private fun Sidebar(player: DesktopPlayer) {
    Column(
        Modifier.width(244.dp).fillMaxHeight()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 16.dp, vertical = 22.dp)
    ) {
        Row(
            Modifier.padding(start = 8.dp, bottom = 28.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Image(
                painter = painterResource("quantune-logo.png"),
                contentDescription = "Quantune logo",
                modifier = Modifier.size(42.dp)
            )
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
        Text(
            "YOUR SPACE",
            modifier = Modifier.padding(start = 12.dp, bottom = 10.dp),
            fontSize = 10.sp,
            letterSpacing = 1.5.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.48f),
            fontWeight = FontWeight.SemiBold
        )
        DesktopPage.entries.forEach { page ->
            val selected = player.page == page
            Surface(
                onClick = { player.page = page },
                modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                shape = RoundedCornerShape(13.dp),
                color = if (selected) Accent.copy(alpha = 0.17f) else Color.Transparent
            ) {
                Row(
                    Modifier.height(46.dp).padding(horizontal = 13.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        page.glyph,
                        fontSize = 20.sp,
                        color = if (selected) Accent else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f)
                    )
                    Spacer(Modifier.width(14.dp))
                    Text(
                        page.title,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
        Spacer(Modifier.weight(1f))
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)) {
            Column(Modifier.fillMaxWidth().padding(14.dp)) {
                Text("WINDOWS PREVIEW", fontSize = 10.sp, letterSpacing = 1.sp, color = Accent)
                Spacer(Modifier.height(6.dp))
                Text("Local music playback is ready. More Android features are being ported.", fontSize = 12.sp, lineHeight = 17.sp)
            }
        }
        Spacer(Modifier.height(14.dp))
        Text(
            "Quantune Desktop  ·  0.1.0",
            modifier = Modifier.padding(start = 8.dp),
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
        )
    }
}

@Composable
private fun TopBar(player: DesktopPlayer) {
    Row(
        Modifier.fillMaxWidth().height(84.dp)
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 28.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column {
            Text(player.page.title, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Text(
                when (player.page) {
                    DesktopPage.EXPLORE -> "A listening space that feels like yours"
                    DesktopPage.LIBRARY -> "Your music collection on this PC"
                    DesktopPage.QUEUE -> "Up next"
                    DesktopPage.LYRICS -> "Follow the words as the music plays"
                    DesktopPage.PLAYLISTS -> "Your listening collections"
                    DesktopPage.SETTINGS -> "Make Quantune work your way"
                },
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
            )
        }
        Spacer(Modifier.weight(1f))
        OutlinedTextField(
            value = player.searchQuery,
            onValueChange = { player.searchQuery = it },
            modifier = Modifier.width(310.dp).height(56.dp),
            singleLine = true,
            placeholder = { Text("Search your library") },
            leadingIcon = { Text("⌕", fontSize = 22.sp) },
            shape = RoundedCornerShape(16.dp)
        )
    }
}

@Composable
private fun ExplorePage(player: DesktopPlayer) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 28.dp, vertical = 12.dp)
    ) {
        Card(
            modifier = Modifier.fillMaxWidth().height(270.dp),
            shape = RoundedCornerShape(28.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF29203D))
        ) {
            Box(
                Modifier.fillMaxSize().background(
                    Brush.linearGradient(listOf(Color(0xFF382852), Color(0xFF211B31), Color(0xFF17151E)))
                ).padding(30.dp)
            ) {
                Column(Modifier.align(Alignment.CenterStart)) {
                    Text(
                        "YOUR SOUND. YOUR WORLD.",
                        color = Color(0xFFD7C8FF),
                        fontSize = 11.sp,
                        letterSpacing = 2.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "Music, without\nlimits.",
                        color = Color.White,
                        fontSize = 38.sp,
                        lineHeight = 43.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(9.dp))
                    Text(
                        "Bring your music library into Quantune and make the next track yours.",
                        color = Color.White.copy(alpha = 0.76f),
                        fontSize = 13.sp
                    )
                    Spacer(Modifier.height(20.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(onClick = { chooseMusicFiles(player::addFiles) }) { Text("＋  Add music") }
                        OutlinedButton(
                            onClick = { chooseMusicFolder(player::addFiles) },
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)
                        ) { Text("Open music folder") }
                    }
                }
                Text(
                    "Q",
                    modifier = Modifier.align(Alignment.CenterEnd).padding(end = 40.dp),
                    fontSize = 150.sp,
                    fontWeight = FontWeight.Black,
                    color = Color.White.copy(alpha = 0.055f)
                )
            }
        }
        Spacer(Modifier.height(28.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Recently added", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text(
                    "Music imported from this computer",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                )
            }
            TextButton(onClick = { player.page = DesktopPage.LIBRARY }) { Text("View library") }
        }
        Spacer(Modifier.height(10.dp))
        if (player.queue.isEmpty()) {
            EmptyPanel(
                title = "Your library starts here",
                subtitle = "Add MP3, WAV, AIFF or AU files to begin listening.",
                action = "Choose music",
                onAction = { chooseMusicFiles(player::addFiles) }
            )
        } else {
            player.queue.take(5).forEach { TrackRow(player, it) }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun LibraryPage(player: DesktopPlayer) {
    val visibleTracks = player.queue.filter {
        player.searchQuery.isBlank() ||
            it.title.contains(player.searchQuery, ignoreCase = true) ||
            it.artist.contains(player.searchQuery, ignoreCase = true) ||
            it.file.name.contains(player.searchQuery, ignoreCase = true)
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                player.queue.size.toString() + " tracks",
                modifier = Modifier.weight(1f),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.58f)
            )
            OutlinedButton(onClick = { chooseMusicFiles(player::addFiles) }) { Text("＋  Add files") }
            Spacer(Modifier.width(8.dp))
            OutlinedButton(onClick = { chooseMusicFolder(player::addFiles) }) { Text("Add folder") }
        }
        Spacer(Modifier.height(14.dp))
        if (visibleTracks.isEmpty()) {
            EmptyPanel(
                title = if (player.searchQuery.isBlank()) "No music in your library yet" else "No matching tracks",
                subtitle = if (player.searchQuery.isBlank()) "Import music files from your computer to see them here." else "Try another title or artist.",
                action = if (player.searchQuery.isBlank()) "Add music" else null,
                onAction = { chooseMusicFiles(player::addFiles) }
            )
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                items(visibleTracks, key = { it.file.absolutePath }) { track -> TrackRow(player, track) }
            }
        }
    }
}

@Composable
private fun QueuePage(player: DesktopPlayer) {
    Column(Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Playing queue", fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "Use the arrows to change track order.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                )
            }
            TextButton(onClick = { player.clearQueue() }, enabled = player.queue.isNotEmpty()) { Text("Clear queue") }
        }
        Spacer(Modifier.height(12.dp))
        if (player.queue.isEmpty()) {
            EmptyPanel("Your queue is empty", "Add music from your library to build a queue.", "Open library") {
                player.page = DesktopPage.LIBRARY
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                itemsIndexed(player.queue, key = { _, track -> track.file.absolutePath }) { index, track ->
                    TrackRow(player, track, index = index, showReorder = true)
                }
            }
        }
    }
}

@Composable
private fun LyricsPage(player: DesktopPlayer) {
    val timeline = remember(player.currentTrack, player.lyrics.size) {
        LineSyncedLyricTimeline.build(player.lyrics.toList())
    }
    val activeIndex = LineSyncedLyricTimeline.activeLineIndexAtStart(timeline, player.positionMs, player.durationMs)
    Column(
        Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 18.dp),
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
        Spacer(Modifier.height(25.dp))
        if (player.lyrics.isEmpty()) {
            EmptyPanel(
                title = "No local synced lyrics found",
                subtitle = "Place an .lrc file beside the audio file using the same file name. Online lyrics providers are not connected in this Windows preview.",
                action = "Open library",
                onAction = { player.page = DesktopPage.LIBRARY }
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                contentPadding = PaddingValues(vertical = 30.dp)
            ) {
                itemsIndexed(player.lyrics) { index, line ->
                    Text(
                        line.content,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 13.dp),
                        fontSize = if (index == activeIndex) 23.sp else 17.sp,
                        lineHeight = if (index == activeIndex) 31.sp else 25.sp,
                        fontWeight = if (index == activeIndex) FontWeight.Bold else FontWeight.Medium,
                        color = if (index == activeIndex) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.42f)
                    )
                }
            }
        }
    }
}

@Composable
private fun PlaylistsPage() {
    EmptyPanel(
        title = "Playlists are coming to Windows",
        subtitle = "The Android playlist database is not being reused directly. Desktop playlist storage and editing are part of the next porting stage.",
        action = null,
        onAction = {}
    )
}

@Composable
private fun SettingsPage(player: DesktopPlayer) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 28.dp, vertical = 18.dp)
    ) {
        Text("Appearance", fontSize = 19.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp))
        SettingRow("Dark theme", "Use Quantune's dark desktop palette.") {
            Switch(checked = player.isDark, onCheckedChange = { player.isDark = it })
        }
        HorizontalDivider(Modifier.padding(vertical = 18.dp))
        Text("Playback", fontSize = 19.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp))
        SettingRow("Repeat current track", "Start the current track again when it finishes.") {
            Switch(checked = player.repeatOne, onCheckedChange = { player.repeatOne = it })
        }
        SettingRow("Shuffle queue", "Choose the next queued track randomly.") {
            Switch(checked = player.shuffle, onCheckedChange = { player.shuffle = it })
        }
        HorizontalDivider(Modifier.padding(vertical = 18.dp))
        Text("About", fontSize = 19.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp))
        Text("Quantune for Windows · Preview 0.1.0", fontSize = 14.sp)
        Text(
            "This is the first desktop porting milestone. Online discovery, Android streaming resolvers, downloads, Listen Together, song recognition, widgets and other platform-specific features are not implemented yet.",
            modifier = Modifier.padding(top = 6.dp),
            fontSize = 12.sp,
            lineHeight = 18.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.58f)
        )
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
private fun TrackRow(
    player: DesktopPlayer,
    track: Track,
    index: Int = -1,
    showReorder: Boolean = false
) {
    val selected = player.currentTrack?.file?.absolutePath == track.file.absolutePath
    Surface(
        onClick = { player.play(track) },
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = if (selected) Accent.copy(alpha = 0.13f) else MaterialTheme.colorScheme.surface
    ) {
        Row(Modifier.height(68.dp).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(
                shape = RoundedCornerShape(11.dp),
                color = if (selected) Accent.copy(alpha = 0.2f) else MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.size(42.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text("♫", fontSize = 21.sp, color = if (selected) Accent else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f))
                }
            }
            Spacer(Modifier.width(13.dp))
            Column(Modifier.weight(1f)) {
                Text(track.title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Text(track.artist, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f), maxLines = 1)
            }
            if (showReorder && index >= 0) {
                IconButton(onClick = { player.moveTrack(index, -1) }, enabled = index > 0) { Text("↑") }
                IconButton(onClick = { player.moveTrack(index, 1) }, enabled = index < player.queue.lastIndex) { Text("↓") }
            }
            IconButton(onClick = { player.play(track) }) {
                Text(if (selected && player.isPlaying) "Ⅱ" else "▶", fontSize = 16.sp, color = Accent)
            }
        }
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
private fun MiniPlayer(player: DesktopPlayer) {
    Surface(
        modifier = Modifier.fillMaxWidth().height(100.dp),
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 10.dp
    ) {
        Row(
            Modifier.fillMaxSize().padding(horizontal = 23.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.width(210.dp)) {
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
            }
            Spacer(Modifier.width(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = player::previous, enabled = player.queue.isNotEmpty()) { Text("|◀") }
                FilledIconButton(
                    onClick = player::togglePlayPause,
                    enabled = player.currentTrack != null
                ) { Text(if (player.isPlaying) "Ⅱ" else "▶", fontSize = 17.sp) }
                IconButton(onClick = player::next, enabled = player.queue.isNotEmpty()) { Text("▶|") }
            }
            Spacer(Modifier.width(18.dp))
            Column(Modifier.weight(1f)) {
                Slider(
                    value = if (player.durationMs > 0L) {
                        (player.positionMs.toFloat() / player.durationMs.toFloat()).coerceIn(0f, 1f)
                    } else 0f,
                    onValueChange = { fraction -> player.seek((fraction * player.durationMs).toLong()) },
                    enabled = player.durationMs > 0L,
                    modifier = Modifier.fillMaxWidth().height(22.dp)
                )
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(formatTime(player.positionMs), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
                    Spacer(Modifier.weight(1f))
                    Text(formatTime(player.durationMs), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
                }
            }
            Spacer(Modifier.width(20.dp))
            Column(Modifier.width(105.dp)) {
                Text("VOLUME", fontSize = 9.sp, letterSpacing = 1.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.48f))
                Slider(value = player.volume, onValueChange = player::setVolume, modifier = Modifier.fillMaxWidth().height(22.dp))
            }
        }
    }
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
        fileFilter = FileNameExtensionFilter("Audio files (MP3, WAV, AIFF, AU)", "mp3", "wav", "aiff", "aif", "au")
    }
    if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
        val selected = chooser.selectedFiles?.toList().orEmpty().ifEmpty { listOfNotNull(chooser.selectedFile) }
        onPicked(selected)
    }
}

private fun chooseMusicFolder(onPicked: (List<File>) -> Unit) {
    val chooser = JFileChooser().apply {
        dialogTitle = "Choose a music folder"
        fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
    }
    if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
        val folder = chooser.selectedFile
        val supported = setOf("mp3", "wav", "aiff", "aif", "au")
        val files = folder.walkTopDown()
            .filter { it.isFile && it.extension.lowercase(Locale.ROOT) in supported }
            .take(5000)
            .toList()
        onPicked(files)
    }
}
