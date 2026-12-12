package com.dsann.quantune.windows

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.dsann.music.data.lyrics.LyricLine
import java.io.File
import java.util.Locale
import java.util.Timer
import java.util.TimerTask
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.prefs.Preferences
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.Clip
import javax.sound.sampled.LineEvent
import javax.sound.sampled.UnsupportedAudioFileException
import javax.swing.SwingUtilities
import kotlin.math.log10

data class Track(
    val file: File,
    val title: String,
    val artist: String,
    val album: String? = null,
    val durationMs: Long = 0L
) {
    companion object {
        fun fromFile(file: File): Track {
            val name = file.nameWithoutExtension
            val parts = name.split(" - ", limit = 2)
            return if (parts.size == 2) {
                Track(file, parts[1].trim().ifBlank { name }, parts[0].trim().ifBlank { "Unknown artist" })
            } else Track(file, name, "Unknown artist")
        }
    }
    val identity: String get() = file.absoluteFile.toPath().normalize().toString()
}

data class DesktopPlaylist(val id: String, val name: String, val trackPaths: List<String>)

/**
 * Windows desktop library/player. User data is stored per Windows account in
 * Java Preferences, independently of Android MediaStore and Media3 services.
 */
class DesktopPlayer {
    private val preferences = Preferences.userRoot().node("com/dsann/quantune/windows")
    private val lyricsService = DesktopLyricsService()
    private val songRecognitionService = DesktopSongRecognitionService()
    private val lyricsRequested = ConcurrentHashMap.newKeySet<String>()
    private val metadataScans = ConcurrentHashMap.newKeySet<String>()

    val library = mutableStateListOf<Track>()
    val queue = mutableStateListOf<Track>()
    val lyrics = mutableStateListOf<LyricLine>()
    val likedPaths = mutableStateListOf<String>()
    val historyPaths = mutableStateListOf<String>()
    val playlists = mutableStateListOf<DesktopPlaylist>()

    var page by mutableStateOf(DesktopPage.EXPLORE)
    var currentTrack by mutableStateOf<Track?>(null)
    var isPlaying by mutableStateOf(false)
    var positionMs by mutableLongStateOf(0L)
    var durationMs by mutableLongStateOf(0L)
    var volumeLevel by mutableStateOf(0.72f)
    var isDark by mutableStateOf(preferences.getBoolean("darkTheme", true))
    var repeatOne by mutableStateOf(preferences.getBoolean("repeatOne", false))
    var shuffle by mutableStateOf(preferences.getBoolean("shuffle", false))
    var searchQuery by mutableStateOf("")
    var errorMessage by mutableStateOf<String?>(null)
    var lyricsStatus by mutableStateOf("Local lyrics are checked first. Online lookup uses LRCLIB.")
    var isLyricsLoading by mutableStateOf(false)
    var lyricsAreSynced by mutableStateOf(true)
    var selectedPlaylistId by mutableStateOf<String?>(null)
    var showMiniPlayerWindow by mutableStateOf(false)
    var showLyricsOverlay by mutableStateOf(false)
    var isHiddenToTray by mutableStateOf(false)
    var isRecognizing by mutableStateOf(false)
    var recognitionStatus by mutableStateOf("Use the microphone to identify music playing nearby.")
    var recognizedSong by mutableStateOf<RecognizedSong?>(null)

    var onTrackChanged: ((Track) -> Unit)? = null

    private var clip: Clip? = null
    private var progressTimer: Timer? = null
    private var completionHandled = AtomicBoolean(false)
    private val supportedExtensions = setOf(
        "mp3", "wav", "aiff", "aif", "au",
        "flac", "m4a", "aac", "ogg", "ape"
    )

    init {
        library.addAll(readTrackPaths("library"))
        queue.addAll(readTrackPaths("queue"))
        if (queue.isEmpty()) queue.addAll(library)
        likedPaths.addAll(readPaths("liked").filter { File(it).isFile })
        historyPaths.addAll(readPaths("history").filter { File(it).isFile })
        restorePlaylists()
        currentTrack = preferences.get("lastTrack", null)?.let(::trackFromPath) ?: queue.firstOrNull()
        currentTrack?.let { loadLyrics(it, fetchOnline = true) }
        refreshMetadataAsync(library + queue)
    }

    fun addFiles(files: List<File>) {
        val accepted = files.filter {
            it.isFile && it.extension.lowercase(Locale.ROOT) in supportedExtensions
        }.distinctBy { it.absoluteFile.toPath().normalize().toString() }

        val newlyAdded = mutableListOf<Track>()
        accepted.forEach { file ->
            val track = Track.fromFile(file)
            if (library.none { it.identity == track.identity }) {
                library.add(track)
                newlyAdded.add(track)
            }
        }
        if (newlyAdded.isEmpty()) {
            errorMessage = "No new supported audio files were selected. Current formats: MP3, WAV, AIFF, AU, FLAC, M4A, AAC, Ogg Vorbis and APE."
            return
        }
        if (queue.isEmpty()) queue.addAll(library)
        persistAll()
        refreshMetadataAsync(newlyAdded)
        if (currentTrack == null) {
            currentTrack = queue.firstOrNull()
            currentTrack?.let { loadLyrics(it, fetchOnline = true) }
        }
    }

    fun clearQueue() {
        stopAndRelease()
        queue.clear()
        currentTrack = null
        lyrics.clear()
        lyricsStatus = "Queue cleared."
        isLyricsLoading = false
        preferences.remove("lastTrack")
        persistTracks("queue", emptyList())
    }

    fun moveTrack(index: Int, offset: Int) {
        val target = index + offset
        if (index !in queue.indices || target !in queue.indices) return
        val item = queue.removeAt(index)
        queue.add(target, item)
        persistTracks("queue", queue)
    }

    fun removeFromLibrary(track: Track) {
        library.removeAll { it.identity == track.identity }
        likedPaths.removeAll { it == track.identity }
        queue.removeAll { it.identity == track.identity }
        playlists.indices.forEach { index ->
            val playlist = playlists[index]
            playlists[index] = playlist.copy(trackPaths = playlist.trackPaths.filterNot { it == track.identity })
        }
        if (currentTrack?.identity == track.identity) {
            stopAndRelease()
            currentTrack = null
            lyrics.clear()
            lyricsStatus = "Track removed from library."
            preferences.remove("lastTrack")
        }
        persistAll()
    }

    fun play(track: Track) {
        val sameTrack = currentTrack?.identity == track.identity
        if (queue.none { it.identity == track.identity }) {
            val libraryIndex = library.indexOfFirst { it.identity == track.identity }
            queue.clear()
            if (libraryIndex >= 0) queue.addAll(library.drop(libraryIndex)) else queue.add(track)
            persistTracks("queue", queue)
        }

        currentTrack = track
        preferences.put("lastTrack", track.identity)
        if (!sameTrack) {
            addToHistory(track)
            onTrackChanged?.invoke(track)
            loadLyrics(track, fetchOnline = true)
        }

        if (sameTrack && clip != null) {
            val active = clip ?: return
            if (active.microsecondPosition >= active.microsecondLength && active.microsecondLength > 0L) {
                active.microsecondPosition = 0L
            }
            active.start()
            isPlaying = true
            return
        }

        stopAndRelease()
        try {
            val source = AudioSystem.getAudioInputStream(track.file)
            val originalFormat = source.format
            val pcmStream = if (
                originalFormat.encoding == AudioFormat.Encoding.PCM_SIGNED &&
                originalFormat.sampleSizeInBits == 16 &&
                !originalFormat.isBigEndian
            ) {
                source
            } else {
                val rate = originalFormat.sampleRate.takeIf { it.isFinite() && it > 0f } ?: 44100f
                val channels = originalFormat.channels.coerceAtLeast(1)
                val target = AudioFormat(AudioFormat.Encoding.PCM_SIGNED, rate, 16, channels, channels * 2, rate, false)
                if (!AudioSystem.isConversionSupported(target, originalFormat)) {
                    source.close()
                    throw UnsupportedAudioFileException("No PCM decoder is available for this audio format.")
                }
                AudioSystem.getAudioInputStream(target, source)
            }

            val openedClip = AudioSystem.getClip()
            try {
                openedClip.open(pcmStream)
            } finally {
                runCatching { pcmStream.close() }
                if (pcmStream !== source) runCatching { source.close() }
            }

            completionHandled = AtomicBoolean(false)
            openedClip.addLineListener { event ->
                if (
                    event.type == LineEvent.Type.STOP &&
                    openedClip.microsecondLength > 0L &&
                    openedClip.microsecondPosition >= openedClip.microsecondLength - 90_000L &&
                    completionHandled.compareAndSet(false, true)
                ) {
                    SwingUtilities.invokeLater {
                        if (clip === openedClip) onTrackCompleted(track)
                    }
                }
            }

            clip = openedClip
            durationMs = openedClip.microsecondLength / 1000L
            positionMs = 0L
            applyVolume()
            openedClip.start()
            isPlaying = true
            startProgressTimer(openedClip)
        } catch (error: Exception) {
            stopAndRelease()
            isPlaying = false
            errorMessage = "Quantune could not play " + track.file.name + ". " +
                (error.message ?: error.javaClass.simpleName) +
                "\n\nThis build supports MP3, WAV, AIFF, AU, FLAC, AAC/M4A, Ogg Vorbis and APE where a compatible Java Sound decoder is available."
        }
    }

    fun togglePlayPause() {
        val active = clip
        if (active == null) {
            currentTrack?.let(::play)
            return
        }
        if (active.isRunning) {
            active.stop()
            isPlaying = false
        } else {
            if (active.microsecondLength > 0L && active.microsecondPosition >= active.microsecondLength) {
                active.microsecondPosition = 0L
            }
            active.start()
            isPlaying = true
        }
    }

    fun next() {
        val current = currentTrack ?: return
        if (queue.isEmpty()) return
        val index = queue.indexOfFirst { it.identity == current.identity }
        val nextIndex = if (shuffle && queue.size > 1) queue.indices.filter { it != index }.random() else index + 1
        when {
            nextIndex in queue.indices -> play(queue[nextIndex])
            repeatOne -> play(current)
            else -> { isPlaying = false; positionMs = durationMs }
        }
    }

    fun previous() {
        val active = clip
        if (active != null && active.microsecondPosition > 3_000_000L) {
            seek(0L)
            return
        }
        val current = currentTrack ?: return
        val index = queue.indexOfFirst { it.identity == current.identity }
        if (index - 1 in queue.indices) play(queue[index - 1]) else seek(0L)
    }

    fun seek(targetMs: Long) {
        val active = clip ?: return
        val bounded = targetMs.coerceIn(0L, durationMs.coerceAtLeast(0L))
        active.microsecondPosition = bounded * 1000L
        positionMs = bounded
    }

    fun updateVolume(value: Float) {
        volumeLevel = value.coerceIn(0f, 1f)
        applyVolume()
    }

    fun isLiked(track: Track): Boolean = likedPaths.contains(track.identity)

    fun toggleLiked(track: Track) {
        if (isLiked(track)) likedPaths.remove(track.identity) else likedPaths.add(track.identity)
        persistPaths("liked", likedPaths)
    }

    fun createPlaylist(name: String): Boolean {
        val clean = name.trim().take(64)
        if (clean.isBlank() || playlists.any { it.name.equals(clean, ignoreCase = true) }) return false
        playlists.add(DesktopPlaylist(java.util.UUID.randomUUID().toString(), clean, emptyList()))
        persistPlaylists()
        return true
    }

    fun addToPlaylist(playlistId: String, track: Track) {
        val index = playlists.indexOfFirst { it.id == playlistId }
        if (index < 0) return
        val playlist = playlists[index]
        if (track.identity !in playlist.trackPaths) {
            playlists[index] = playlist.copy(trackPaths = playlist.trackPaths + track.identity)
            persistPlaylists()
        }
    }

    fun removeFromPlaylist(playlistId: String, track: Track) {
        val index = playlists.indexOfFirst { it.id == playlistId }
        if (index < 0) return
        val playlist = playlists[index]
        playlists[index] = playlist.copy(trackPaths = playlist.trackPaths.filterNot { it == track.identity })
        persistPlaylists()
    }

    fun removePlaylist(playlistId: String) {
        playlists.removeAll { it.id == playlistId }
        runCatching {
            preferences.node("playlists").node(playlistId).removeNode()
            preferences.flush()
        }
    }

    fun importPlaylistFile(source: File): Boolean {
        if (!source.isFile ||
            (!source.extension.equals("m3u", ignoreCase = true) &&
                !source.extension.equals("m3u8", ignoreCase = true))
        ) return false

        val importedTracks = runCatching {
            source.readLines(Charsets.UTF_8)
                .asSequence()
                .map(String::trim)
                .filter { it.isNotBlank() && !it.startsWith("#") }
                .mapNotNull { raw ->
                    val candidate = runCatching {
                        val parsed = java.net.URI(raw)
                        when {
                            parsed.scheme.equals("http", true) || parsed.scheme.equals("https", true) -> null
                            parsed.scheme.equals("file", true) -> File(parsed)
                            parsed.scheme != null -> null
                            else -> {
                                val entry = File(raw)
                                if (entry.isAbsolute) entry else File(source.parentFile, raw)
                            }
                        }
                    }.getOrElse {
                        val entry = File(raw)
                        if (entry.isAbsolute) entry else File(source.parentFile, raw)
                    }
                    candidate?.takeIf { it.isFile }?.let(Track::fromFile)
                }
                .distinctBy { it.identity }
                .toList()
        }.getOrDefault(emptyList())

        if (importedTracks.isEmpty()) return false

        importedTracks.forEach { track ->
            if (library.none { it.identity == track.identity }) library.add(track)
        }
        val baseName = source.nameWithoutExtension.ifBlank { "Imported playlist" }
        val uniqueName = generateSequence(baseName) { current -> "$current (imported)" }
            .first { candidate -> playlists.none { it.name.equals(candidate, ignoreCase = true) } }
            .take(64)
        playlists.add(
            DesktopPlaylist(
                id = java.util.UUID.randomUUID().toString(),
                name = uniqueName,
                trackPaths = importedTracks.map { it.identity }
            )
        )
        if (queue.isEmpty()) queue.addAll(library)
        persistAll()
        refreshMetadataAsync(importedTracks)
        return true
    }

    fun exportPlaylistFile(playlistId: String, destination: File): Boolean {
        val playlist = playlists.firstOrNull { it.id == playlistId } ?: return false
        val existingTracks = tracksFor(playlist)
        if (existingTracks.isEmpty()) return false

        return runCatching {
            val destinationDirectory = destination.absoluteFile.parentFile
                ?: throw IllegalArgumentException("Choose a valid destination folder.")
            val output = buildString {
                appendLine("#EXTM3U")
                appendLine("#PLAYLIST:\${playlist.name}")
                existingTracks.forEach { track ->
                    appendLine("#EXTINF:-1,\${track.artist} - \${track.title}")
                    val path = track.file.absoluteFile.toPath().normalize()
                    val base = destinationDirectory.toPath().toAbsolutePath().normalize()
                    val storedPath = runCatching { base.relativize(path).toString() }
                        .getOrElse { path.toString() }
                    appendLine(storedPath)
                }
            }
            destination.writeText(output, Charsets.UTF_8)
            true
        }.getOrDefault(false)
    }

    fun tracksFor(playlist: DesktopPlaylist): List<Track> = playlist.trackPaths.mapNotNull(::trackFromPath)
    fun tracksForPaths(paths: List<String>): List<Track> = paths.mapNotNull(::trackFromPath)

    fun reloadLyrics() {
        currentTrack?.let { loadLyrics(it, fetchOnline = true, force = true) }
    }

    fun updateTrackMetadata(
        track: Track,
        title: String,
        artist: String,
        album: String,
        coverArtBytes: ByteArray? = null
    ) {
        if (title.isBlank() || artist.isBlank()) {
            errorMessage = "Title and artist are required."
            return
        }
        Thread({
            val result = runCatching {
                DesktopMediaMetadataService.write(track.file, title, artist, album, coverArtBytes)
                DesktopMediaMetadataService.read(track.file)
                    ?: DesktopAudioMetadata(title.trim(), artist.trim(), album.trim().takeIf { it.isNotBlank() }, track.durationMs)
            }
            SwingUtilities.invokeLater {
                result.onSuccess { metadata ->
                    applyMetadata(track.identity, metadata)
                    errorMessage = "Audio tags saved successfully."
                }.onFailure { error ->
                    errorMessage = "Could not write audio tags: " + (error.message ?: error.javaClass.simpleName)
                }
            }
        }, "Quantune audio tag writer").apply {
            isDaemon = true
            start()
        }
    }

    private fun refreshMetadataAsync(tracks: List<Track>) {
        val pending = tracks.distinctBy { it.identity }
            .filter { metadataScans.add(it.identity) }
        if (pending.isEmpty()) return
        Thread({
            pending.forEach { track ->
                try {
                    val metadata = DesktopMediaMetadataService.read(track.file)
                    if (metadata != null) {
                        SwingUtilities.invokeLater { applyMetadata(track.identity, metadata) }
                    }
                } finally {
                    metadataScans.remove(track.identity)
                }
            }
        }, "Quantune library metadata scanner").apply {
            isDaemon = true
            start()
        }
    }

    private fun applyMetadata(identity: String, metadata: DesktopAudioMetadata) {
        fun merge(track: Track): Track = track.copy(
            title = metadata.title ?: track.title,
            artist = metadata.artist ?: track.artist,
            album = metadata.album ?: track.album,
            durationMs = metadata.durationMs.takeIf { it > 0L } ?: track.durationMs
        )

        val libraryIndex = library.indexOfFirst { it.identity == identity }
        if (libraryIndex >= 0) library[libraryIndex] = merge(library[libraryIndex])
        val queueIndex = queue.indexOfFirst { it.identity == identity }
        if (queueIndex >= 0) queue[queueIndex] = merge(queue[queueIndex])

        val active = currentTrack
        if (active?.identity == identity) {
            currentTrack = merge(active)
            if (lyrics.isEmpty()) {
                currentTrack?.let { loadLyrics(it, fetchOnline = true, force = true) }
            }
        }
    }

    fun startSongRecognition() {
        if (isRecognizing) return
        isRecognizing = true
        recognizedSong = null
        recognitionStatus = "Preparing microphone…"
        Thread({
            val result = runCatching {
                songRecognitionService.recognize { stage ->
                    SwingUtilities.invokeLater { recognitionStatus = stage }
                }
            }
            SwingUtilities.invokeLater {
                isRecognizing = false
                result.onSuccess { match ->
                    recognizedSong = match
                    recognitionStatus = "Song identified."
                }.onFailure { error ->
                    recognitionStatus = error.message ?: "Song recognition failed. Please try again."
                }
            }
        }, "Quantune Windows song recognition").apply {
            isDaemon = true
            start()
        }
    }

    fun persistSettings() {
        preferences.putBoolean("darkTheme", isDark)
        preferences.putBoolean("repeatOne", repeatOne)
        preferences.putBoolean("shuffle", shuffle)
        runCatching { preferences.flush() }
    }

    private fun loadLyrics(track: Track, fetchOnline: Boolean, force: Boolean = false) {
        if (force) lyricsRequested.remove(track.identity)
        val sidecar = File(track.file.parentFile, track.file.nameWithoutExtension + ".lrc")
        if (sidecar.isFile) {
            val local = lyricsService.parseLrc(runCatching { sidecar.readText(Charsets.UTF_8) }.getOrDefault(""))
            if (local.isNotEmpty()) {
                lyrics.clear()
                lyrics.addAll(local)
                lyricsAreSynced = true
                lyricsStatus = "Local synced lyrics · " + sidecar.name
                isLyricsLoading = false
                return
            }
        }

        lyrics.clear()
        if (!fetchOnline || !lyricsRequested.add(track.identity)) {
            lyricsStatus = "No local lyrics found."
            isLyricsLoading = false
            return
        }

        isLyricsLoading = true
        lyricsStatus = "Searching LRCLIB…"
        Thread({
            val result = runCatching { lyricsService.fetch(track) }.getOrNull()
            SwingUtilities.invokeLater {
                if (currentTrack?.identity != track.identity) return@invokeLater
                isLyricsLoading = false
                if (result != null && result.lines.isNotEmpty()) {
                    lyrics.clear()
                    lyrics.addAll(result.lines)
                    lyricsAreSynced = result.synced
                    lyricsStatus = if (result.synced) "Synced lyrics · LRCLIB" else "Plain lyrics · LRCLIB"
                } else {
                    lyricsStatus = "No matching online lyrics were found."
                }
            }
        }, "Quantune desktop lyrics lookup").apply { isDaemon = true; start() }
    }

    private fun addToHistory(track: Track) {
        historyPaths.remove(track.identity)
        historyPaths.add(0, track.identity)
        while (historyPaths.size > 500) historyPaths.removeAt(historyPaths.lastIndex)
        persistPaths("history", historyPaths)
    }

    private fun readPaths(key: String): List<String> {
        val count = preferences.getInt("$key.count", 0).coerceIn(0, 20_000)
        return (0 until count).mapNotNull { preferences.get("$key.$it", null) }
    }

    private fun readTrackPaths(key: String): List<Track> =
        readPaths(key).mapNotNull(::trackFromPath).distinctBy { it.identity }

    private fun trackFromPath(path: String): Track? = runCatching {
        val file = File(path)
        if (file.isFile && file.extension.lowercase(Locale.ROOT) in supportedExtensions) Track.fromFile(file) else null
    }.getOrNull()

    private fun persistPaths(key: String, paths: List<String>) {
        val safe = paths.distinct().take(20_000)
        val previousCount = preferences.getInt("$key.count", 0).coerceIn(0, 20_000)
        safe.forEachIndexed { index, path -> preferences.put("$key.$index", path.take(7000)) }
        for (index in safe.size until previousCount) preferences.remove("$key.$index")
        preferences.putInt("$key.count", safe.size)
        runCatching { preferences.flush() }
    }

    private fun persistTracks(key: String, tracks: List<Track>) =
        persistPaths(key, tracks.map { it.identity })

    private fun restorePlaylists() {
        runCatching {
            val root = preferences.node("playlists")
            root.childrenNames().forEach { id ->
                val node = root.node(id)
                val name = node.get("name", "").take(64)
                val count = node.getInt("count", 0).coerceIn(0, 20_000)
                val paths = (0 until count).mapNotNull { node.get("track.$it", null) }.filter { File(it).isFile }
                if (name.isNotBlank()) playlists.add(DesktopPlaylist(id, name, paths))
            }
        }
    }

    private fun persistPlaylists() {
        runCatching {
            val root = preferences.node("playlists")
            val keep = playlists.map { it.id }.toSet()
            root.childrenNames().filterNot { it in keep }.forEach { root.node(it).removeNode() }
            playlists.forEach { playlist ->
                val node = root.node(playlist.id)
                node.put("name", playlist.name.take(64))
                val paths = playlist.trackPaths.distinct().take(20_000)
                val oldCount = node.getInt("count", 0).coerceIn(0, 20_000)
                paths.forEachIndexed { index, path -> node.put("track.$index", path.take(7000)) }
                for (index in paths.size until oldCount) node.remove("track.$index")
                node.putInt("count", paths.size)
            }
            preferences.flush()
        }
    }

    private fun persistAll() {
        persistTracks("library", library)
        persistTracks("queue", queue)
        persistPaths("liked", likedPaths)
        persistPaths("history", historyPaths)
        persistPlaylists()
    }

    private fun applyVolume() {
        val control = runCatching {
            clip?.getControl(javax.sound.sampled.FloatControl.Type.MASTER_GAIN) as? javax.sound.sampled.FloatControl
        }.getOrNull() ?: return
        control.value = if (volumeLevel <= 0.001f) control.minimum
        else (20f * log10(volumeLevel)).coerceIn(control.minimum, control.maximum)
    }

    private fun startProgressTimer(activeClip: Clip) {
        progressTimer?.cancel()
        progressTimer = Timer("Quantune playback clock", true).apply {
            scheduleAtFixedRate(object : TimerTask() {
                override fun run() {
                    val now = activeClip.microsecondPosition / 1000L
                    SwingUtilities.invokeLater {
                        if (clip === activeClip) positionMs = now.coerceIn(0L, durationMs)
                    }
                }
            }, 0L, 150L)
        }
    }

    private fun onTrackCompleted(track: Track) {
        if (repeatOne) play(track) else next()
    }

    private fun stopAndRelease() {
        progressTimer?.cancel()
        progressTimer = null
        val oldClip = clip
        clip = null
        runCatching { oldClip?.stop() }
        runCatching { oldClip?.close() }
        isPlaying = false
        positionMs = 0L
        durationMs = 0L
    }

    fun close() {
        persistAll()
        persistSettings()
        stopAndRelease()
    }
}
