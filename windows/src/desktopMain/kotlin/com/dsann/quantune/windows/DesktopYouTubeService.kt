package com.dsann.quantune.windows

import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.channel.ChannelInfoItem
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.services.youtube.extractors.YoutubeStreamExtractor
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.FileOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse as JdkHttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.Locale
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import java.util.concurrent.CancellationException

data class OnlineTrack(
    val id: String,
    val title: String,
    val artist: String,
    val url: String,
    val durationMs: Long,
    val thumbnailUrl: String?,
    val album: String? = null
)

data class DesktopOnlineSearchItem(
    val kind: String,
    val title: String,
    val subtitle: String,
    val thumbnailUrl: String?,
    val url: String,
    val browseId: String? = null,
    val track: OnlineTrack? = null
)

data class ResolvedOnlineAudio(
    val url: String,
    val mimeType: String,
    val codec: String?,
    val bitrateBps: Long?,
    val durationMs: Long,
    val extractor: String = "NewPipe"
)

/**
 * Desktop-only NewPipe integration.
 *
 * Uses the NewPipe Extractor and a JDK HTTP downloader. It deliberately avoids
 * Android Context, SharedPreferences, android.net.Uri, Log and Media3. YouTube's
 * current stream attestation can still prevent extraction for some videos; this
 * service does not invent or spoof PO tokens.
 */
class DesktopYouTubeService {
    private val downloader = DesktopNewPipeDownloader()
    @Volatile private var initialized = false

    @Synchronized
    private fun ensureInitialized() {
        if (initialized) return
        NewPipe.init(downloader)
        // Use NewPipe's supported iOS-client fallback if the standard web client
        // cannot expose data. Videos requiring a real PO token can remain unavailable.
        runCatching { YoutubeStreamExtractor.setFetchIosClient(true) }
        initialized = true
    }

    fun searchSongs(query: String, limit: Int = 30): List<OnlineTrack> {
        val cleanQuery = query.trim()
        require(cleanQuery.isNotEmpty()) { "Enter a song, artist or album to search." }
        ensureInitialized()

        val service = ServiceList.YouTube
        val handler = service.searchQHFactory.fromQuery(
            cleanQuery,
            listOf(YoutubeSearchQueryHandlerFactory.MUSIC_SONGS),
            ""
        )
        val info = SearchInfo.getInfo(service, handler)

        return info.relatedItems
            .filterIsInstance<StreamInfoItem>()
            .asSequence()
            .filter { item ->
                val type = item.streamType
                type == org.schabi.newpipe.extractor.stream.StreamType.AUDIO_STREAM ||
                    type == org.schabi.newpipe.extractor.stream.StreamType.VIDEO_STREAM
            }
            .mapNotNull { item ->
                val url = item.url?.trim().orEmpty()
                val id = extractVideoId(url) ?: return@mapNotNull null
                val title = item.name?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val artist = item.uploaderName?.trim()?.takeIf { it.isNotEmpty() } ?: "Unknown artist"
                val thumb = item.thumbnails.lastOrNull()?.url
                OnlineTrack(
                    id = id,
                    title = title,
                    artist = artist,
                    url = url,
                    durationMs = item.duration.coerceAtLeast(0L) * 1000L,
                    thumbnailUrl = thumb
                )
            }
            .distinctBy { it.id }
            .take(limit.coerceIn(1, 100))
            .toList()
    }

    fun searchBrowseItems(query: String, category: String, limit: Int = 35): List<DesktopOnlineSearchItem> {
        val cleanQuery = query.trim()
        require(cleanQuery.isNotEmpty()) { "Enter a song, artist or album to search." }
        ensureInitialized()
        val normalizedCategory = category.uppercase(Locale.ROOT)
        val filter = when (normalizedCategory) {
            "VIDEOS" -> YoutubeSearchQueryHandlerFactory.MUSIC_VIDEOS
            "ALBUMS" -> YoutubeSearchQueryHandlerFactory.MUSIC_ALBUMS
            "ARTISTS" -> YoutubeSearchQueryHandlerFactory.MUSIC_ARTISTS
            "FEATURED_PLAYLISTS" -> "EgeKAQQoADgBagwQDhAKEAMQBBAJEAU="
            "PLAYLISTS" -> "EgeKAQQoAEABagwQDhAKEAMQBBAJEAU="
            "PODCASTS" -> "EgWKAQJQAWoMEA4QChADEAQQCRAF"
            "EPISODES" -> "EgWKAQJIAWoMEA4QChADEAQQCRAF"
            "LIVE" -> "EgJAAQ=="
            else -> YoutubeSearchQueryHandlerFactory.MUSIC_SONGS
        }
        val service = ServiceList.YouTube
        val handler = service.searchQHFactory.fromQuery(cleanQuery, listOf(filter), "")
        val result = SearchInfo.getInfo(service, handler)

        return result.relatedItems.asSequence().mapNotNull { item ->
            val title = item.name?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val url = item.url?.trim()?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
                ?: return@mapNotNull null
            val thumbnail = item.thumbnails.lastOrNull()?.url
            when (item) {
                is StreamInfoItem -> {
                    val id = extractVideoId(url) ?: return@mapNotNull null
                    val online = OnlineTrack(
                        id = id,
                        title = title,
                        artist = item.uploaderName?.trim()?.takeIf { it.isNotEmpty() } ?: "Unknown artist",
                        url = url,
                        durationMs = item.duration.coerceAtLeast(0L) * 1000L,
                        thumbnailUrl = thumbnail
                    )
                    DesktopOnlineSearchItem(
                        kind = when (normalizedCategory) {
                            "VIDEOS" -> "VIDEO"
                            "EPISODES" -> "EPISODE"
                            "LIVE" -> "LIVE"
                            else -> "SONG"
                        },
                        title = title,
                        subtitle = online.artist,
                        thumbnailUrl = thumbnail,
                        url = url,
                        track = online
                    )
                }
                is ChannelInfoItem -> {
                    val description = item.description?.trim().orEmpty()
                    val parts = mutableListOf<String>()
                    if (item.subscriberCount > 0L) parts += compactCount(item.subscriberCount) + " subscribers"
                    if (description.isNotBlank()) parts += description.take(100)
                    if (item.isVerified) parts += "Verified artist"
                    DesktopOnlineSearchItem(
                        kind = "ARTIST",
                        title = title,
                        subtitle = parts.joinToString(" · "),
                        thumbnailUrl = thumbnail,
                        url = url,
                        browseId = browseIdFromSearchUrl(url)
                    )
                }
                is PlaylistInfoItem -> {
                    val owner = item.uploaderName?.trim().orEmpty()
                    val count = if (item.streamCount > 0L) item.streamCount.toString() + " tracks" else ""
                    DesktopOnlineSearchItem(
                        kind = when (normalizedCategory) {
                            "ALBUMS" -> "ALBUM"
                            "PODCASTS" -> "PODCAST"
                            else -> "PLAYLIST"
                        },
                        title = title,
                        subtitle = listOf(owner, count).filter { it.isNotBlank() }.joinToString(" · "),
                        thumbnailUrl = thumbnail,
                        url = url,
                        browseId = browseIdFromSearchUrl(url)
                    )
                }
                else -> null
            }
        }.distinctBy { it.track?.id ?: it.browseId ?: it.url }
            .take(limit.coerceIn(1, 100))
            .toList()
    }

    /**
     * Android-style Top results: search each supported content type in parallel, then
     * merge and de-duplicate browseable items. Each category keeps its own server filter.
     */
    fun searchTopBrowseItems(query: String, limit: Int = 70): List<DesktopOnlineSearchItem> {
        val categories = listOf(
            "SONGS", "VIDEOS", "ALBUMS", "ARTISTS",
            "FEATURED_PLAYLISTS", "PLAYLISTS", "PODCASTS", "EPISODES", "LIVE"
        )
        val executor = java.util.concurrent.Executors.newFixedThreadPool(5) { task ->
            Thread(task, "Quantune top search").apply { isDaemon = true }
        }
        return try {
            val futures = executor.invokeAll(categories.map { category ->
                java.util.concurrent.Callable {
                    runCatching { searchBrowseItems(query, category, 12) }
                        .getOrDefault(emptyList())
                }
            })
            futures.flatMap { future ->
                runCatching { future.get() }.getOrDefault(emptyList())
            }.distinctBy { it.track?.id ?: it.browseId ?: it.url }
                .take(limit.coerceIn(1, 150))
        } finally {
            executor.shutdownNow()
        }
    }

    private fun browseIdFromSearchUrl(rawUrl: String): String? = runCatching {
        val uri = URI(rawUrl)
        val path = uri.path.orEmpty().trim('/').split('/').filter { it.isNotBlank() }
        val browseIndex = path.indexOf("browse")
        if (browseIndex >= 0 && browseIndex + 1 < path.size) {
            return@runCatching path[browseIndex + 1].takeIf { it.length <= 200 }
        }
        val channelIndex = path.indexOf("channel")
        if (channelIndex >= 0 && channelIndex + 1 < path.size) {
            return@runCatching path[channelIndex + 1].takeIf { it.startsWith("UC") }
        }
        val playlistId = uri.rawQuery.orEmpty().split('&')
            .firstOrNull { it.startsWith("list=") }
            ?.substringAfter("list=")
        playlistId?.takeIf { it.isNotBlank() && it.length <= 200 }?.let { id ->
            if (id.startsWith("VL") || id.startsWith("MPRE") || id.startsWith("FEmusic")) id else "VL" + id
        }
    }.getOrNull()

    private fun compactCount(value: Long): String {
        return when {
            value >= 1_000_000_000L -> String.format(Locale.US, "%.1fB", value / 1_000_000_000.0)
            value >= 1_000_000L -> String.format(Locale.US, "%.1fM", value / 1_000_000.0)
            value >= 1_000L -> String.format(Locale.US, "%.1fK", value / 1_000.0)
            else -> value.toString()
        }
    }

    private val innerTubePlaybackResolver = DesktopInnerTubePlaybackResolver()
    private val lastResolvedResolvers = ConcurrentHashMap<String, String>()

    fun lastResolvedResolver(videoId: String): String? = lastResolvedResolvers[videoId]

    private val anonymousResolverOrder = listOf(
        "NEWPIPE", "INNERTUBE", "VISIONOS", "WEB_REMIX", "COMPATIBLE"
    )

    fun resolverOrder(
        preference: String = "AUTO",
        preferredResolver: String? = null
    ): List<String> {
        val selected = preference.uppercase(Locale.ROOT)
        val available = if (DesktopAccountSession.isConnected) {
            listOf("ACCOUNT") + anonymousResolverOrder
        } else {
            anonymousResolverOrder
        }
        val remembered = preferredResolver?.uppercase(Locale.ROOT)
            ?.takeIf { it in available }
        val base = if (remembered == null) available
            else listOf(remembered) + available.filterNot { it == remembered }
        return when {
            selected == "AUTO" -> base
            selected == "ACCOUNT" -> listOf("ACCOUNT") + base.filterNot { it == "ACCOUNT" }
            selected in available -> listOf(selected) + base.filterNot { it == selected }
            else -> base
        }
    }

    fun resolveAudio(track: OnlineTrack): ResolvedOnlineAudio =
        resolveAudio(track, "AUTO", null, "Auto", "m4a") { }

    fun resolveAudio(
        track: OnlineTrack,
        resolverPreference: String,
        preferredResolver: String? = null,
        preferredAudioQuality: String = "Auto",
        preferredAudioFormat: String = "m4a",
        onResolverStatus: (String) -> Unit
    ): ResolvedOnlineAudio {
        require(track.id.matches(Regex("[A-Za-z0-9_-]{11}"))) { "The online track identifier is invalid." }
        // InnerTube signature and throttling deciphering are backed by NewPipe's JS player manager,
        // so initialize its desktop downloader even when the user manually selects InnerTube.
        ensureInitialized()
        val failures = mutableListOf<String>()
        var lastError: Exception? = null
        for (route in resolverOrder(resolverPreference, preferredResolver)) {
            onResolverStatus("Trying " + resolverLabel(route) + "…")
            try {
                val resolved = resolveWithRoute(track, route, preferredAudioQuality, preferredAudioFormat)
                lastResolvedResolvers[track.id] = route
                onResolverStatus("Stream resolved with " + resolverLabel(route) + ".")
                return resolved.copy(extractor = resolverLabel(route))
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                lastError = error
                failures += resolverLabel(route) + ": " + (error.message ?: error.javaClass.simpleName).take(180)
                onResolverStatus(resolverLabel(route) + " failed; trying the next resolver…")
            }
        }
        throw IllegalStateException(
            "Every Windows playback resolver failed. " + failures.joinToString(" · "),
            lastError
        )
    }

    private fun resolveWithRoute(
        track: OnlineTrack,
        route: String,
        preferredAudioQuality: String = "Auto",
        preferredAudioFormat: String = "m4a"
    ): ResolvedOnlineAudio =
        when (route) {
            "NEWPIPE" -> resolveNewPipeAudio(track, preferredFormat = preferredAudioFormat, preferredQuality = preferredAudioQuality)
            "INNERTUBE" -> innerTubePlaybackResolver.resolveInnerTube(track.id, track.durationMs)
            "VISIONOS" -> innerTubePlaybackResolver.resolveVisionOS(track.id, track.durationMs)
            "WEB_REMIX" -> innerTubePlaybackResolver.resolveWebRemix(track.id, track.durationMs)
            "ACCOUNT" -> innerTubePlaybackResolver.resolveSignedIn(track.id, track.durationMs)
            "COMPATIBLE" -> resolveNewPipeAudio(track, requireM4a = true)
            else -> throw IllegalArgumentException("Unknown Windows playback resolver: " + route)
        }

    private fun resolverLabel(route: String): String = when (route) {
        "NEWPIPE" -> "NewPipe"
        "INNERTUBE" -> "InnerTube"
        "VISIONOS" -> "VisionOS"
        "WEB_REMIX" -> "Web Remix"
        "ACCOUNT" -> "Signed-in clients"
        "COMPATIBLE" -> "Compatible AAC fallback"
        else -> route
    }

    private fun resolveNewPipeAudio(
        track: OnlineTrack,
        requireM4a: Boolean = false,
        preferredFormat: String = "m4a",
        preferredQuality: String = "Auto"
    ): ResolvedOnlineAudio {
        ensureInitialized()
        val info = StreamInfo.getInfo(ServiceList.YouTube, track.url)
        val streams = info.audioStreams.filter { stream ->
            stream.content.startsWith("https://", ignoreCase = true) &&
                isWindowsDecodable(
                    stream.format?.mimeType?.substringBefore(';')?.trim().orEmpty(),
                    stream.codec
                )
        }
        if (streams.isEmpty()) {
            throw IllegalStateException(
                "NewPipe returned no directly playable Windows audio stream. This video may require attestation or an unsupported codec."
            )
        }

        val m4a = streams.filter { stream ->
            val mime = stream.format?.mimeType.orEmpty()
            mime.contains("audio/mp4", ignoreCase = true) ||
                mime.contains("audio/aac", ignoreCase = true) ||
                mime.contains("mp4a", ignoreCase = true) ||
                stream.codec?.contains("mp4a", ignoreCase = true) == true ||
                stream.itag == 140
        }
        if (requireM4a && m4a.isEmpty()) {
            throw IllegalStateException("NewPipe did not expose the compatible AAC/M4A fallback.")
        }
        val mp3 = streams.filter { stream ->
            stream.format?.mimeType.orEmpty().contains("audio/mpeg", ignoreCase = true) ||
                stream.codec?.contains("mp3", ignoreCase = true) == true
        }
        val flac = streams.filter { stream ->
            stream.format?.mimeType.orEmpty().contains("audio/flac", ignoreCase = true) ||
                stream.codec?.contains("flac", ignoreCase = true) == true
        }
        val ogg = streams.filter { stream ->
            stream.format?.mimeType.orEmpty().contains("audio/ogg", ignoreCase = true) &&
                (stream.codec?.contains("vorbis", ignoreCase = true) == true ||
                    stream.codec?.contains("opus", ignoreCase = true) == true)
        }
        if (requireM4a && m4a.isEmpty()) {
            throw IllegalStateException("NewPipe did not expose the compatible AAC/M4A fallback.")
        }
        val orderedCandidates = when (preferredFormat.lowercase(Locale.ROOT)) {
            "mp3" -> listOf(mp3, m4a, ogg, flac)
            "flac" -> listOf(flac, m4a, mp3, ogg)
            "opus" -> listOf(ogg.filter { it.codec?.contains("opus", true) == true }, m4a, mp3, flac)
            else -> listOf(m4a, mp3, ogg, flac)
        }
        val candidates = if (requireM4a) m4a else orderedCandidates.firstOrNull { it.isNotEmpty() }.orEmpty()
        if (candidates.isEmpty()) {
            throw IllegalStateException("NewPipe did not return a codec supported by the Windows decoder.")
        }
        val targetKbps = if (preferredQuality.equals("Auto", true)) null
        else preferredQuality.substringBefore(' ').toIntOrNull()?.coerceIn(32, 512)
        val selected = if (targetKbps == null) {
            candidates.maxByOrNull { it.averageBitrate } ?: candidates.first()
        } else {
            candidates.filter { it.averageBitrate in 1..targetKbps }
                .maxByOrNull { it.averageBitrate }
                ?: candidates.filter { it.averageBitrate > 0 }
                    .minByOrNull { it.averageBitrate }
                ?: candidates.first()
        }
        return selected.toResolved(track.durationMs)
    }

    private fun isWindowsDecodable(mime: String, codec: String?): Boolean = when {
        mime.contains("audio/mp4", true) || mime.contains("audio/aac", true) -> true
        mime.contains("audio/mpeg", true) -> true
        mime.contains("audio/flac", true) -> true
        mime.contains("audio/ogg", true) -> codec.isNullOrBlank() || codec.contains("vorbis", true) || codec.contains("opus", true)
        else -> false
    }

    fun downloadAudio(
        track: OnlineTrack,
        cacheDirectory: File,
        persistent: Boolean = false,
        shouldCancel: () -> Boolean = { false },
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit = { _, _ -> },
        resolverPreference: String = "AUTO",
        onResolverStatus: (String) -> Unit = { },
        preferredResolver: String? = null,
        preferredAudioQuality: String = "Auto",
        preferredAudioFormat: String = "m4a",
        cacheLimitBytes: Long = CACHE_LIMIT_BYTES
    ): File {
        ensureInitialized()
        val id = track.id.filter { it.isLetterOrDigit() || it == '_' || it == '-' }
        require(id.length == 11) { "The online track identifier is invalid." }
        if (!cacheDirectory.exists() && !cacheDirectory.mkdirs()) {
            throw IllegalStateException("Quantune could not create its online audio cache folder.")
        }

        val existing = cacheDirectory.listFiles()
            ?.filter { file ->
                file.isFile &&
                    file.name.startsWith(id + ".") &&
                    !file.name.endsWith(".part", ignoreCase = true) &&
                    file.length() > MIN_CACHE_FILE_BYTES &&
                    file.extension.lowercase(Locale.ROOT) in SUPPORTED_AUDIO_EXTENSIONS &&
                    isPlayableAudioFile(file) &&
                    (persistent || System.currentTimeMillis() - file.lastModified() < CACHE_MAX_AGE_MS)
            }
            ?.maxByOrNull { it.lastModified() }
        if (existing != null) {
            existing.setLastModified(System.currentTimeMillis())
            return existing
        }

        val failures = mutableListOf<String>()
        var lastError: Exception? = null
        for (route in resolverOrder(resolverPreference, preferredResolver)) {
            if (shouldCancel()) throw CancellationException("Download cancelled.")
            onResolverStatus("Resolving with " + resolverLabel(route) + "…")
            try {
                val resolved = resolveWithRoute(track, route, preferredAudioQuality, preferredAudioFormat)
                val downloaded = downloadResolvedAudio(
                    id = id,
                    resolved = resolved,
                    route = route,
                    cacheDirectory = cacheDirectory,
                    persistent = persistent,
                    shouldCancel = shouldCancel,
                    onProgress = onProgress,
                    cacheLimitBytes = cacheLimitBytes.coerceIn(1L * 1024L * 1024L, 10L * 1024L * 1024L * 1024L)
                )
                lastResolvedResolvers[id] = route
                onResolverStatus("Using " + resolverLabel(route) + ".")
                return downloaded
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                lastError = error
                val reason = error.message ?: error.javaClass.simpleName
                failures += resolverLabel(route) + ": " + reason.take(180)
                onResolverStatus(resolverLabel(route) + " failed; trying the next resolver…")
            }
        }
        throw IllegalStateException(
            "Could not obtain playable audio from any Windows resolver. " + failures.joinToString(" · "),
            lastError
        )
    }

    private fun downloadResolvedAudio(
        id: String,
        resolved: ResolvedOnlineAudio,
        route: String,
        cacheDirectory: File,
        persistent: Boolean,
        shouldCancel: () -> Boolean,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
        cacheLimitBytes: Long
    ): File {
        val extension = when {
            resolved.mimeType.contains("audio/mp4", ignoreCase = true) ||
                resolved.mimeType.contains("audio/aac", ignoreCase = true) -> "m4a"
            resolved.mimeType.contains("audio/mpeg", ignoreCase = true) -> "mp3"
            resolved.mimeType.contains("audio/ogg", ignoreCase = true) &&
                (resolved.codec?.contains("vorbis", ignoreCase = true) != false ||
                    resolved.codec?.contains("opus", ignoreCase = true) == true) -> "ogg"
            resolved.mimeType.contains("audio/flac", ignoreCase = true) -> "flac"
            else -> throw IllegalStateException(
                "The Windows decoder does not support this stream codec: " +
                    resolved.mimeType.ifBlank { resolved.codec ?: "unknown codec" }
            )
        }

        val target = File(cacheDirectory, id + "." + extension)
        if (target.isFile && target.length() > MIN_CACHE_FILE_BYTES &&
            (persistent || System.currentTimeMillis() - target.lastModified() < CACHE_MAX_AGE_MS)
        ) {
            if (isPlayableAudioFile(target)) {
                target.setLastModified(System.currentTimeMillis())
                return target
            }
            runCatching { target.delete() }
        }

        // Each resolver owns its own partial file. Bytes from two different signed URLs
        // are never concatenated, while a later retry of the same resolver can resume.
        val temporary = File(cacheDirectory, id + "." + route.lowercase(Locale.ROOT) + "." + extension + ".part")
        if (temporary.length() > MAX_TRACK_BYTES) runCatching { temporary.delete() }
        val resumeOffset = temporary.length().coerceAtLeast(0L)
        val connection = URL(resolved.url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = 15_000
            connection.readTimeout = 35_000
            connection.instanceFollowRedirects = true
            connection.setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/124.0 Safari/537.36"
            )
            connection.setRequestProperty("Referer", "https://www.youtube.com/")
            connection.setRequestProperty("Accept", "*/*")
            if (resumeOffset > 0L) connection.setRequestProperty("Range", "bytes=" + resumeOffset + "-")

            val code = connection.responseCode
            if (code == 416) {
                val total = connection.getHeaderField("Content-Range")?.substringAfterLast("/")?.toLongOrNull()
                if (total != null && total == resumeOffset && resumeOffset >= MIN_CACHE_FILE_BYTES) {
                    try {
                        Files.move(
                            temporary.toPath(), target.toPath(),
                            StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE
                        )
                    } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                        Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    }
                    target.setLastModified(System.currentTimeMillis())
                    if (!persistent) trimCache(cacheDirectory, target, cacheLimitBytes)
                    return target
                }
                runCatching { temporary.delete() }
                throw IllegalStateException("The saved partial download could not be resumed.")
            }
            if (code !in 200..299) {
                throw IllegalStateException(
                    when (code) {
                        403, 429 -> "The audio server rejected the resolved URL (HTTP " + code + ")."
                        404, 410 -> "The resolved audio URL expired or is no longer available (HTTP " + code + ")."
                        else -> "Could not retrieve the audio stream (HTTP " + code + ")."
                    }
                )
            }

            val append = resumeOffset > 0L && code == 206
            if (code == 206 && !append) {
                runCatching { temporary.delete() }
                throw IllegalStateException("The server returned an unexpected partial response.")
            }
            if (append) {
                val contentRange = connection.getHeaderField("Content-Range").orEmpty()
                if (!contentRange.startsWith("bytes " + resumeOffset + "-", ignoreCase = true)) {
                    runCatching { temporary.delete() }
                    throw IllegalStateException("The server returned an invalid resume offset.")
                }
            }

            val startBytes = if (append) resumeOffset else 0L
            val responseBytes = connection.contentLengthLong.takeIf { it > 0L }
            val expectedBytes = responseBytes?.let { startBytes + it }
            if (expectedBytes != null && expectedBytes > MAX_TRACK_BYTES) {
                throw IllegalStateException("This online audio stream exceeds the 100 MB cache limit.")
            }

            var downloaded = startBytes
            onProgress(downloaded, expectedBytes)
            BufferedInputStream(connection.inputStream).use { input ->
                BufferedOutputStream(FileOutputStream(temporary, append)).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        if (shouldCancel()) throw CancellationException("Download cancelled.")
                        val count = input.read(buffer)
                        if (count < 0) break
                        downloaded += count
                        if (downloaded > MAX_TRACK_BYTES) {
                            throw IllegalStateException("The online audio stream exceeded the 100 MB cache limit.")
                        }
                        output.write(buffer, 0, count)
                        onProgress(downloaded, expectedBytes)
                    }
                    output.flush()
                }
            }

            if (expectedBytes != null && downloaded < expectedBytes) {
                throw IllegalStateException("The connection ended early. The partial file has been saved for resume.")
            }
            if (downloaded < MIN_CACHE_FILE_BYTES) {
                throw IllegalStateException("The online audio stream returned an empty or incomplete file.")
            }

            try {
                Files.move(
                    temporary.toPath(), target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            if (!isPlayableAudioFile(target)) {
                runCatching { target.delete() }
                throw IllegalStateException(
                    "The resolved stream downloaded, but Windows could not decode its audio format."
                )
            }
            target.setLastModified(System.currentTimeMillis())
            if (!persistent) trimCache(cacheDirectory, target)
            return target
        } catch (error: Exception) {
            throw error
        } finally {
            connection.disconnect()
        }
    }

    private fun isPlayableAudioFile(file: File): Boolean = runCatching {
        AudioSystem.getAudioInputStream(file).use { source ->
            val original = source.format
            if (
                original.encoding == AudioFormat.Encoding.PCM_SIGNED &&
                original.sampleSizeInBits == 16 &&
                !original.isBigEndian
            ) {
                true
            } else {
                val rate = original.sampleRate.takeIf { it.isFinite() && it > 0f } ?: 44_100f
                val channels = original.channels.coerceAtLeast(1)
                val target = AudioFormat(
                    AudioFormat.Encoding.PCM_SIGNED,
                    rate,
                    16,
                    channels,
                    channels * 2,
                    rate,
                    false
                )
                AudioSystem.isConversionSupported(target, original)
            }
        }
    }.getOrDefault(false)

    fun onStreamCacheCompleted(file: File, cacheLimitBytes: Long = CACHE_LIMIT_BYTES) {
        if (!file.isFile) return
        file.setLastModified(System.currentTimeMillis())
        file.parentFile?.let { trimCache(it, file, cacheLimitBytes) }
    }

    fun applyOnlineCacheLimit(directory: File, cacheLimitBytes: Long) {
        if (!directory.isDirectory) return
        trimCache(directory, File(directory, ".quantune-cache-limit-protection"), cacheLimitBytes)
    }

    private fun trimCache(
        directory: File,
        protected: File,
        limitBytes: Long = CACHE_LIMIT_BYTES
    ) {
        val files = directory.listFiles()
            ?.filter { it.isFile && it != protected && !it.name.endsWith(".part", true) }
            .orEmpty()
            .sortedBy { it.lastModified() }
        var total = directory.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".part", true) }
            ?.sumOf { it.length() } ?: 0L
        for (file in files) {
            if (total <= limitBytes.coerceAtLeast(1L * 1024L * 1024L)) break
            val size = file.length()
            if (runCatching { file.delete() }.getOrDefault(false)) total -= size
        }
    }

    companion object {
        private val SUPPORTED_AUDIO_EXTENSIONS = setOf("m4a", "mp3", "ogg", "flac")
        private const val MIN_CACHE_FILE_BYTES = 16_384L
        private const val MAX_TRACK_BYTES = 100L * 1024L * 1024L
        private const val CACHE_LIMIT_BYTES = 2L * 1024L * 1024L * 1024L
        private const val CACHE_MAX_AGE_MS = 7L * 24L * 60L * 60L * 1000L
    }

    private fun AudioStream.toResolved(trackDurationMs: Long): ResolvedOnlineAudio {
        val mime = format?.mimeType?.substringBefore(';')?.trim().orEmpty()
        val streamBitrate = when {
            bitrate > 0 -> bitrate.toLong()
            averageBitrate > 0 -> averageBitrate.toLong() * 1000L
            else -> null
        }
        return ResolvedOnlineAudio(
            url = content,
            mimeType = mime,
            codec = codec,
            bitrateBps = streamBitrate,
            durationMs = trackDurationMs.coerceAtLeast(0L)
        )
    }

    private fun extractVideoId(rawUrl: String): String? = runCatching {
        val uri = URI(rawUrl)
        val host = uri.host.orEmpty().lowercase(Locale.ROOT)
        when {
            host.endsWith("youtu.be") -> uri.path.trim('/').substringBefore('/').takeIf { it.length == 11 }
            host.contains("youtube.com") -> uri.rawQuery.orEmpty().split('&')
                .firstOrNull { it.startsWith("v=") }
                ?.substringAfter("v=")
                ?.takeIf { it.length == 11 }
            else -> null
        }
    }.getOrNull()
}

private class DesktopNewPipeDownloader : Downloader() {
    private val client = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(15))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()

    override fun execute(request: Request): Response {
        val uri = URI.create(request.url())
        val method = request.httpMethod().uppercase(Locale.ROOT)
        val bytes = request.dataToSend()
        val publisher = if (bytes == null || method == "GET" || method == "HEAD") {
            HttpRequest.BodyPublishers.noBody()
        } else {
            HttpRequest.BodyPublishers.ofByteArray(bytes)
        }

        val builder = HttpRequest.newBuilder(uri)
            .timeout(Duration.ofSeconds(30))
            .method(method, publisher)

        var hasUserAgent = false
        request.headers().forEach { (name, values) ->
            if (name.equals("User-Agent", ignoreCase = true)) {
                hasUserAgent = true
                values.lastOrNull()?.let { builder.header("User-Agent", it) }
            } else {
                values.forEach { value -> runCatching { builder.header(name, value) } }
            }
        }
        if (!hasUserAgent) {
            builder.header(
                "User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/124.0 Safari/537.36"
            )
        }

        val response = client.send(
            builder.build(),
            JdkHttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)
        )
        return Response(
            response.statusCode(),
            "HTTP " + response.statusCode(),
            response.headers().map(),
            response.body(),
            response.uri().toString()
        )
    }
}
