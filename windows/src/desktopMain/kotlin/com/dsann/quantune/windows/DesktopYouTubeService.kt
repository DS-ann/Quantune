package com.dsann.quantune.windows

import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.search.SearchInfo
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
import java.util.Locale

data class OnlineTrack(
    val id: String,
    val title: String,
    val artist: String,
    val url: String,
    val durationMs: Long,
    val thumbnailUrl: String?,
    val album: String? = null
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

    fun resolveAudio(track: OnlineTrack): ResolvedOnlineAudio {
        ensureInitialized()
        val info = StreamInfo.getInfo(ServiceList.YouTube, track.url)
        val streams = info.audioStreams.filter { it.content.startsWith("https://", ignoreCase = true) }
        if (streams.isEmpty()) {
            throw IllegalStateException(
                "No audio-only stream was returned. This video may require YouTube stream attestation or may not be playable."
            )
        }

        val m4a = streams.filter { stream ->
            val mime = stream.format?.mimeType.orEmpty()
            mime.contains("audio/mp4", ignoreCase = true) ||
                mime.contains("mp4a", ignoreCase = true) ||
                stream.codec?.contains("mp4a", ignoreCase = true) == true ||
                stream.itag == 140
        }
        val mp3 = streams.filter { stream ->
            val mime = stream.format?.mimeType.orEmpty()
            mime.contains("audio/mpeg", ignoreCase = true) ||
                stream.codec?.contains("mp3", ignoreCase = true) == true
        }
        val ogg = streams.filter { stream ->
            val mime = stream.format?.mimeType.orEmpty()
            mime.contains("audio/ogg", ignoreCase = true) ||
                stream.codec?.contains("vorbis", ignoreCase = true) == true
        }
        val candidates = m4a.ifEmpty { mp3 }.ifEmpty { ogg }.ifEmpty { streams }
        val selected = candidates.maxByOrNull { it.averageBitrate } ?: candidates.first()
        return selected.toResolved(track.durationMs)
    }

    fun downloadAudio(
        track: OnlineTrack,
        cacheDirectory: File,
        persistent: Boolean = false,
        shouldCancel: () -> Boolean = { false },
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit = { _, _ -> }
    ): File {
        val resolved = resolveAudio(track)
        val extension = when {
            resolved.mimeType.contains("audio/mp4", ignoreCase = true) ||
                resolved.mimeType.contains("audio/aac", ignoreCase = true) -> "m4a"
            resolved.mimeType.contains("audio/mpeg", ignoreCase = true) -> "mp3"
            resolved.mimeType.contains("audio/ogg", ignoreCase = true) -> "ogg"
            resolved.mimeType.contains("audio/flac", ignoreCase = true) -> "flac"
            else -> throw IllegalStateException(
                "The online stream codec is not supported by this Windows build: " +
                    resolved.mimeType.ifBlank { resolved.codec ?: "unknown codec" }
            )
        }

        val id = track.id.filter { it.isLetterOrDigit() || it == '_' || it == '-' }
        require(id.length == 11) { "The online track identifier is invalid." }
        if (!cacheDirectory.exists() && !cacheDirectory.mkdirs()) {
            throw IllegalStateException("Quantune could not create its online audio cache folder.")
        }

        val target = File(cacheDirectory, id + "." + extension)
        if (target.isFile && target.length() > MIN_CACHE_FILE_BYTES &&
            (persistent || System.currentTimeMillis() - target.lastModified() < CACHE_MAX_AGE_MS)
        ) {
            target.setLastModified(System.currentTimeMillis())
            return target
        }

        val temporary = File(cacheDirectory, id + "." + extension + ".part")
        cacheDirectory.listFiles()
            ?.filter { it.isFile && it.name.startsWith(id + ".") && it.name.endsWith(".part", true) && it != temporary }
            ?.forEach { runCatching { it.delete() } }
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
                    if (!persistent) trimCache(cacheDirectory, target)
                    return target
                }
                runCatching { temporary.delete() }
                throw IllegalStateException("The saved partial download could not be resumed. Retry to start it again.")
            }
            if (code !in 200..299) {
                throw IllegalStateException(
                    when (code) {
                        403, 429 -> "The service refused this audio URL (HTTP " + code + "). Retry to resolve a fresh stream."
                        404, 410 -> "The online audio URL expired. Retry to resolve a fresh URL."
                        else -> "Could not retrieve the online audio stream (HTTP " + code + ")."
                    }
                )
            }

            val append = resumeOffset > 0L && code == 206
            if (code == 206 && !append) {
                runCatching { temporary.delete() }
                throw IllegalStateException("The audio server returned an unexpected partial response. Retry the download.")
            }
            if (append) {
                val contentRange = connection.getHeaderField("Content-Range").orEmpty()
                if (!contentRange.startsWith("bytes " + resumeOffset + "-", ignoreCase = true)) {
                    runCatching { temporary.delete() }
                    throw IllegalStateException("The audio server returned an invalid resume offset. Retry the download.")
                }
            }

            // A 200 response means the origin ignored Range; truncate and restart safely.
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
                        if (shouldCancel()) throw java.util.concurrent.CancellationException("Download cancelled.")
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
                throw IllegalStateException("The connection ended early. The partial download has been saved for resume.")
            }
            if (downloaded < MIN_CACHE_FILE_BYTES) {
                throw IllegalStateException("The online audio stream returned an empty or incomplete file.")
            }

            try {
                Files.move(
                    temporary.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            target.setLastModified(System.currentTimeMillis())
            if (!persistent) trimCache(cacheDirectory, target)
            return target
        } catch (error: Exception) {
            // Keep incomplete bytes so a retry can resolve a fresh URL and resume with Range.
            throw error
        } finally {
            connection.disconnect()
        }
    }

    private fun trimCache(directory: File, protected: File) {
        val files = directory.listFiles()
            ?.filter { it.isFile && it != protected && !it.name.endsWith(".part", true) }
            .orEmpty()
            .sortedBy { it.lastModified() }
        var total = directory.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".part", true) }
            ?.sumOf { it.length() } ?: 0L
        for (file in files) {
            if (total <= CACHE_LIMIT_BYTES) break
            val size = file.length()
            if (runCatching { file.delete() }.getOrDefault(false)) total -= size
        }
    }

    companion object {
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
