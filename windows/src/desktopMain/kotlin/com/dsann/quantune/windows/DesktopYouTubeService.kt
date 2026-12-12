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
import java.net.URI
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
    val thumbnailUrl: String?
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
