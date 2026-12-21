package com.dsann.quantune.windows

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.URL
import java.util.UUID
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal data class DesktopStreamSource(
    val url: String,
    val sessionId: String
)

/**
 * Loopback HTTP bridge for JavaFX MediaPlayer.
 *
 * It forwards JavaFX GET/HEAD/Range requests to the resolved YouTube audio URL, adds the
 * browser headers expected by the origin, and writes returned byte ranges into the same
 * route-specific partial file used by the download-resume path. Once every byte is present
 * and the Windows decoder can open the file, the partial file is atomically promoted to cache.
 */
internal class DesktopAudioStreamProxy(
    private val cacheDirectory: File,
    cacheEnabled: Boolean = true,
    cacheLimitBytes: Long = 2L * 1024L * 1024L * 1024L,
    private val onCacheCompleted: (String, File) -> Unit
) : Closeable {
    @Volatile private var cacheEnabled = cacheEnabled
    @Volatile private var cacheLimitBytes =
        cacheLimitBytes.coerceIn(1L * 1024L * 1024L, 10L * 1024L * 1024L * 1024L)

    fun updateCachePolicy(
        enabled: Boolean,
        limitBytes: Long,
        activeTrackId: String? = null
    ) {
        cacheEnabled = enabled
        val safeLimit = limitBytes.coerceIn(1L * 1024L * 1024L, 10L * 1024L * 1024L * 1024L)
        cacheLimitBytes = safeLimit
        // Only the session for the currently playing track may finish. Existing
        // preloaded/upcoming sessions are switched off immediately.
        sessions.values.forEach { session ->
            session.updateCachePolicy(
                enabled = enabled,
                limitBytes = safeLimit,
                allowCurrentTrackToFinish = !enabled && !activeTrackId.isNullOrBlank() &&
                    session.trackId == activeTrackId
            )
        }
    }
    private val sessions = ConcurrentHashMap<String, CacheSession>()
    private val executor = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "Quantune Windows audio proxy").apply { isDaemon = true }
    }
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange -> handle(exchange) }
        setExecutor(this@DesktopAudioStreamProxy.executor)
        start()
    }
    private val baseUrl = "http://127.0.0.1:" + server.address.port

    fun open(track: OnlineTrack, resolved: ResolvedOnlineAudio, resolverId: String): DesktopStreamSource {
        val safeId = track.id.filter { it.isLetterOrDigit() || it == '_' || it == '-' }
        require(safeId.length == 11) { "The stream track identifier is invalid." }
        val extension = extensionFor(resolved)
        if (!cacheDirectory.exists() && !cacheDirectory.mkdirs()) {
            throw IllegalStateException("Quantune could not create its online audio cache folder.")
        }
        val sessionId = UUID.randomUUID().toString().replace("-", "")
        val route = resolverId.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() || it == '_' || it == '-' }
        val session = CacheSession(
            sessionId = sessionId,
            trackId = safeId,
            resolverId = route,
            streamUrl = resolved.url,
            mimeType = resolved.mimeType,
            temporary = File(cacheDirectory, safeId + "." + route + "." + extension + ".stream.part"),
            target = File(cacheDirectory, safeId + "." + extension),
            cacheEnabled = cacheEnabled,
            cacheLimitBytes = cacheLimitBytes,
            onCacheCompleted = onCacheCompleted
        )
        sessions[sessionId] = session
        return DesktopStreamSource(baseUrl + "/stream/" + sessionId + "." + extension, sessionId)
    }

    fun closeSession(sessionId: String?) {
        if (sessionId.isNullOrBlank()) return
        sessions.remove(sessionId)
    }

    private fun handle(exchange: HttpExchange) {
        val sessionId = exchange.requestURI.path.substringAfterLast('/').substringBefore('.').takeIf { it.isNotBlank() }
        val session = sessionId?.let { sessions[it] }
        if (session == null) {
            sendText(exchange, 404, "Stream session expired.")
            return
        }
        val method = exchange.requestMethod.uppercase(Locale.ROOT)
        if (method != "GET" && method != "HEAD") {
            exchange.responseHeaders.add("Allow", "GET, HEAD")
            sendText(exchange, 405, "Method not allowed.")
            return
        }

        var upstream: java.net.HttpURLConnection? = null
        try {
            val connection = URL(session.streamUrl).openConnection() as java.net.HttpURLConnection
            upstream = connection
            connection.requestMethod = method
            connection.connectTimeout = 15_000
            connection.readTimeout = 35_000
            connection.instanceFollowRedirects = true
            connection.setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36"
            )
            connection.setRequestProperty("Referer", "https://www.youtube.com/")
            connection.setRequestProperty("Accept", "*/*")
            exchange.requestHeaders.getFirst("Range")?.let { connection.setRequestProperty("Range", it) }
            exchange.requestHeaders.getFirst("If-Range")?.let { connection.setRequestProperty("If-Range", it) }

            val status = connection.responseCode
            val upstreamContentType = connection.contentType?.substringBefore(';')?.trim()
                ?.takeIf { it.isNotBlank() } ?: session.mimeType
            val contentType = when {
                upstreamContentType.contains("audio/mp4", true) ||
                    upstreamContentType.contains("audio/aac", true) -> "audio/x-m4a"
                else -> upstreamContentType
            }
            val contentLength = connection.contentLengthLong
            val contentRange = connection.getHeaderField("Content-Range")
            val acceptsRanges = connection.getHeaderField("Accept-Ranges") ?: "bytes"

            exchange.responseHeaders.add("Content-Type", contentType)
            exchange.responseHeaders.add("Accept-Ranges", acceptsRanges)
            exchange.responseHeaders.add("Cache-Control", "no-store")
            contentRange?.let { exchange.responseHeaders.add("Content-Range", it) }
            connection.getHeaderField("Content-Disposition")?.let {
                exchange.responseHeaders.add("Content-Disposition", it)
            }

            if (method == "HEAD") {
                if (contentLength >= 0L) exchange.responseHeaders.add("Content-Length", contentLength.toString())
                exchange.sendResponseHeaders(status, -1L)
                exchange.close()
                return
            }

            val responseLength = if (contentLength >= 0L) contentLength else 0L
            exchange.sendResponseHeaders(status, responseLength)
            if (status !in 200..299) {
                val errorStream = connection.errorStream
                if (errorStream != null) {
                    errorStream.use { input ->
                        exchange.responseBody.use { output -> input.copyTo(output) }
                    }
                } else {
                    exchange.responseBody.close()
                }
                return
            }

            val range = parseContentRange(contentRange)
            val cacheStart = range?.first ?: 0L
            val totalBytes = range?.third ?: if (status == 200) contentLength.takeIf { it > 0L } else null
            if (status == 200 && totalBytes != null) {
                session.resetCacheForFullResponse(totalBytes)
            }
            var transferred = 0L
            var cacheWriteFailed = false
            connection.inputStream.use { input ->
                exchange.responseBody.use { output ->
                    session.openCacheWriter(cacheStart, totalBytes).use { cacheWriter ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            output.flush()
                            if (cacheWriter != null && !cacheWriteFailed) {
                                runCatching { cacheWriter.write(buffer, 0, count) }
                                    .onFailure { cacheWriteFailed = true }
                            }
                            transferred += count
                        }
                    }
                }
            }
            if (!cacheWriteFailed && totalBytes != null && transferred > 0L) {
                session.recordRange(cacheStart, transferred, totalBytes)
            }
        } catch (error: Exception) {
            runCatching {
                if (!exchange.responseHeaders.containsKey("Content-Type")) {
                    sendText(exchange, 502, "The upstream audio stream could not be opened.")
                } else {
                    exchange.close()
                }
            }
        } finally {
            runCatching { upstream?.disconnect() }
            runCatching { exchange.close() }
        }
    }

    private fun parseContentRange(value: String?): Triple<Long, Long, Long?>? {
        val match = Regex("""bytes\s+(\d+)-(\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE)
            .find(value.orEmpty()) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull() ?: return null
        val total = match.groupValues[3].toLongOrNull()
        return Triple(start, end, total)
    }

    private fun sendText(exchange: HttpExchange, status: Int, body: String) {
        runCatching {
            val bytes = body.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "text/plain; charset=utf-8")
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }.onFailure { runCatching { exchange.close() } }
    }

    private fun extensionFor(resolved: ResolvedOnlineAudio): String = when {
        resolved.mimeType.contains("audio/mp4", true) || resolved.mimeType.contains("audio/aac", true) -> "m4a"
        resolved.mimeType.contains("audio/mpeg", true) -> "mp3"
        resolved.mimeType.contains("audio/ogg", true) -> "ogg"
        resolved.mimeType.contains("audio/flac", true) -> "flac"
        else -> throw IllegalStateException("Windows cannot stream this audio codec: " + resolved.mimeType)
    }

    override fun close() {
        sessions.clear()
        runCatching { server.stop(0) }
        executor.shutdownNow()
    }

    private class CacheSession(
        val sessionId: String,
        val trackId: String,
        val resolverId: String,
        val streamUrl: String,
        val mimeType: String,
        val temporary: File,
        val target: File,
        cacheEnabled: Boolean,
        cacheLimitBytes: Long,
        private val onCacheCompleted: (String, File) -> Unit
    ) {
        @Volatile private var cacheEnabled = cacheEnabled
        @Volatile private var cacheLimitBytes = cacheLimitBytes
        private val lock = Any()
        private val intervals = mutableListOf<LongRange>()

        fun updateCachePolicy(
            enabled: Boolean,
            limitBytes: Long,
            allowCurrentTrackToFinish: Boolean
        ) {
            cacheEnabled = enabled || allowCurrentTrackToFinish
            cacheLimitBytes = limitBytes
        }
        private var expectedTotal: Long? = null
        private val promoted = AtomicBoolean(false)

        fun resetCacheForFullResponse(total: Long) {
            if (!cacheEnabled || total <= 0L || total > MAX_TRACK_BYTES || promoted.get()) return
            synchronized(lock) {
                expectedTotal = total
                intervals.clear()
                temporary.parentFile?.mkdirs()
                RandomAccessFile(temporary, "rw").use { it.setLength(0L) }
            }
        }

        inner class RangeCacheWriter(
            private val file: RandomAccessFile,
            start: Long
        ) : Closeable {
            private var nextOffset = start

            fun write(bytes: ByteArray, offset: Int, length: Int) {
                if (!cacheEnabled) return
                synchronized(lock) {
                    if (!cacheEnabled) return
                    file.seek(nextOffset)
                    file.write(bytes, offset, length)
                    nextOffset += length
                }
            }

            override fun close() {
                synchronized(lock) { file.close() }
            }
        }

        fun openCacheWriter(start: Long, total: Long?): RangeCacheWriter? = runCatching {
            if (!cacheEnabled || total == null || total <= 0L || total > MAX_TRACK_BYTES || promoted.get()) return null
            synchronized(lock) {
                expectedTotal = total
                temporary.parentFile?.mkdirs()
                val file = RandomAccessFile(temporary, "rw")
                if (file.length() > MAX_TRACK_BYTES) file.setLength(0L)
                RangeCacheWriter(file, start)
            }
        }.getOrNull()

        fun recordRange(start: Long, length: Long, total: Long) {
            if (!cacheEnabled || length <= 0L || total <= 0L || total > MAX_TRACK_BYTES || promoted.get()) return
            val complete = synchronized(lock) {
                expectedTotal = total
                intervals += start..(start + length - 1L)
                val merged = mutableListOf<LongRange>()
                intervals.sortedBy { it.first }.forEach { range ->
                    val last = merged.lastOrNull()
                    if (last != null && range.first <= last.last + 1L) {
                        merged[merged.lastIndex] = last.first..maxOf(last.last, range.last)
                    } else {
                        merged += range
                    }
                }
                intervals.clear()
                intervals.addAll(merged)
                val coverage = merged.firstOrNull()?.takeIf { it.first == 0L }?.last ?: -1L
                coverage >= total - 1L && temporary.isFile && temporary.length() >= total
            }
            if (complete && promoted.compareAndSet(false, true)) {
                if (isPlayableAudioFile(temporary)) {
                    try {
                        Files.move(
                            temporary.toPath(), target.toPath(),
                            StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE
                        )
                    } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                        Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    }
                    target.setLastModified(System.currentTimeMillis())
                    trimCompletedCache(target, cacheLimitBytes)
                    onCacheCompleted(trackId, target)
                } else {
                    promoted.set(false)
                }
            }
        }

        private fun trimCompletedCache(protected: File, limitBytes: Long) {
            val directory = protected.parentFile ?: return
            val files = directory.listFiles()
                ?.filter { it.isFile && it != protected && !it.name.endsWith(".part", true) }
                ?.sortedBy { it.lastModified() }
                .orEmpty()
            var total = directory.listFiles()
                ?.filter { it.isFile && !it.name.endsWith(".part", true) }
                ?.sumOf { it.length() } ?: 0L
            for (file in files) {
                if (total <= limitBytes) break
                val size = file.length()
                if (runCatching { file.delete() }.getOrDefault(false)) total -= size
            }
        }

        private fun isPlayableAudioFile(file: File): Boolean = runCatching {
            AudioSystem.getAudioInputStream(file).use { source ->
                val original = source.format
                if (
                    original.encoding == AudioFormat.Encoding.PCM_SIGNED &&
                    original.sampleSizeInBits == 16 &&
                    !original.isBigEndian
                ) true else {
                    val rate = original.sampleRate.takeIf { it.isFinite() && it > 0f } ?: 44_100f
                    val channels = original.channels.coerceAtLeast(1)
                    val targetFormat = AudioFormat(
                        AudioFormat.Encoding.PCM_SIGNED, rate, 16, channels, channels * 2, rate, false
                    )
                    AudioSystem.isConversionSupported(targetFormat, original)
                }
            }
        }.getOrDefault(false)

        companion object {
            private const val MAX_TRACK_BYTES = 100L * 1024L * 1024L
        }
    }
}
