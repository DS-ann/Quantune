package com.dsann.quantune.windows

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.io.FileOutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ExecutorService
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import javax.sound.sampled.AudioSystem

data class DesktopSharedLocalFile(
    val id: String,
    val url: String,
    val fileName: String
)

/**
 * Shares only files explicitly referenced by the host's queue. A random room token
 * gates every request; the HTTP endpoint supports byte ranges and does not expose
 * arbitrary filesystem paths.
 */
internal class DesktopRoomFileServer : AutoCloseable {
    companion object {
        private const val MAX_SHARED_FILE_BYTES = 300L * 1024L * 1024L
        private const val MAX_CACHE_BYTES = 1024L * 1024L * 1024L
        private const val CACHE_MAX_AGE_MS = 30L * 24L * 60L * 60L * 1000L
        private val cacheDirectory = File(
            System.getenv("LOCALAPPDATA")?.let { File(it, "Quantune/ListenTogetherCache").path }
                ?: File(System.getProperty("user.home"), ".cache/Quantune/ListenTogetherCache").path
        )
    }

    private val secureRandom = SecureRandom()
    private val files = ConcurrentHashMap<String, File>()
    private val pathToId = ConcurrentHashMap<String, String>()
    @Volatile private var server: HttpServer? = null
    @Volatile private var transferExecutor: ExecutorService? = null
    @Volatile private var roomToken: String? = null
    @Volatile private var baseUrl: String? = null

    @Synchronized
    fun start(): String {
        baseUrl?.let { return it }
        val address = findLocalIpv4Address()
            ?: throw IllegalStateException("Windows is not connected to a local Wi-Fi or Ethernet network.")
        val tokenBytes = ByteArray(24).also(secureRandom::nextBytes)
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(tokenBytes)
        tokenBytes.fill(0)
        val http = HttpServer.create(InetSocketAddress("0.0.0.0", 0), 16)
        http.createContext("/") { exchange -> handleRequest(exchange) }
        val boundedExecutor = ThreadPoolExecutor(
            2,
            4,
            60L,
            TimeUnit.SECONDS,
            ArrayBlockingQueue(32),
            { runnable -> Thread(runnable, "Quantune LAN audio transfer").apply { isDaemon = true } },
            ThreadPoolExecutor.CallerRunsPolicy()
        )
        http.executor = boundedExecutor
        try {
            http.start()
        } catch (error: Exception) {
            boundedExecutor.shutdownNow()
            throw error
        }
        transferExecutor = boundedExecutor
        server = http
        roomToken = token
        baseUrl = "http://$address:${http.address.port}/$token"
        return baseUrl!!
    }

    fun share(file: File): DesktopSharedLocalFile {
        require(file.isFile && file.canRead()) { "The local audio file is no longer available." }
        require(file.length() in 1..MAX_SHARED_FILE_BYTES) {
            "This local audio file is larger than the 300 MB room-sharing limit."
        }
        val canonical = file.canonicalPath + "|" + file.lastModified() + "|" + file.length()
        val id = pathToId.computeIfAbsent(canonical) {
            val generated = java.util.UUID.randomUUID().toString().replace("-", "")
            files[generated] = file.canonicalFile
            generated
        }
        val base = start()
        return DesktopSharedLocalFile(
            id = id,
            url = "$base/$id/${encodePathSegment(file.name)}",
            fileName = file.name.take(180)
        )
    }

    private fun handleRequest(exchange: HttpExchange) {
        try {
            if (exchange.requestMethod != "GET" && exchange.requestMethod != "HEAD") {
                exchange.responseHeaders.add("Allow", "GET, HEAD")
                exchange.sendResponseHeaders(405, -1)
                return
            }
            val parts = exchange.requestURI.path.split('/').filter { it.isNotBlank() }
            val expectedToken = roomToken
            if (parts.size < 2 || expectedToken.isNullOrBlank() || parts[0] != expectedToken) {
                exchange.sendResponseHeaders(404, -1)
                return
            }
            val file = files[parts[1]]?.takeIf { it.isFile && it.canRead() } ?: run {
                exchange.sendResponseHeaders(404, -1)
                return
            }
            val total = file.length()
            if (total <= 0L || total > MAX_SHARED_FILE_BYTES) {
                exchange.sendResponseHeaders(404, -1)
                return
            }

            var start = 0L
            var end = total - 1L
            var status = 200
            val range = exchange.requestHeaders.getFirst("Range")
            if (!range.isNullOrBlank()) {
                val match = Regex("^bytes=(\\d*)-(\\d*)$").matchEntire(range.trim())
                if (match == null) {
                    exchange.responseHeaders.add("Content-Range", "bytes */$total")
                    exchange.sendResponseHeaders(416, -1)
                    return
                }
                val rawStart = match.groupValues[1]
                val rawEnd = match.groupValues[2]
                if (rawStart.isBlank()) {
                    val suffix = rawEnd.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                    start = (total - suffix).coerceAtLeast(0L)
                } else {
                    start = rawStart.toLongOrNull() ?: total
                    end = rawEnd.takeIf { it.isNotBlank() }?.toLongOrNull() ?: end
                }
                if (start >= total || end < start) {
                    exchange.responseHeaders.add("Content-Range", "bytes */$total")
                    exchange.sendResponseHeaders(416, -1)
                    return
                }
                end = end.coerceAtMost(total - 1L)
                status = 206
            }

            val length = end - start + 1L
            exchange.responseHeaders.add("Accept-Ranges", "bytes")
            exchange.responseHeaders.add("Content-Type", mimeType(file.extension))
            exchange.responseHeaders.add("Content-Disposition", "inline; filename=\"" + safeHeader(file.name) + "\"")
            exchange.responseHeaders.add("Cache-Control", "no-store")
            if (status == 206) {
                exchange.responseHeaders.add("Content-Range", "bytes $start-$end/$total")
            }
            if (exchange.requestMethod == "HEAD") {
                exchange.responseHeaders.add("Content-Length", length.toString())
                exchange.sendResponseHeaders(status, -1)
                return
            }

            exchange.sendResponseHeaders(status, length)
            file.inputStream().use { input ->
                input.skipNBytes(start)
                exchange.responseBody.use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var remaining = length
                    while (remaining > 0L) {
                        val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        remaining -= count
                    }
                }
            }
        } catch (_: Exception) {
            runCatching { exchange.close() }
        } finally {
            runCatching { exchange.close() }
        }
    }

    fun download(shared: DesktopSharedTrack, expectedHostAddress: String?): File {
        val remoteUrl = shared.localFileUrl
            ?: throw IllegalArgumentException("The shared local-file URL is missing.")
        validateLocalRoomDownloadUrl(remoteUrl, expectedHostAddress)
        val id = sha256(shared.id).take(32)
        val extension = File(shared.localFileName.orEmpty()).extension
            .lowercase()
            .takeIf { it.matches(Regex("[a-z0-9]{1,8}")) } ?: "audio"
        if (!cacheDirectory.exists() && !cacheDirectory.mkdirs()) {
            throw IllegalStateException("Quantune could not create its local room cache.")
        }
        val target = File(cacheDirectory, "$id.$extension")
        if (target.isFile && target.length() > 0L && isDecodable(target)) {
            target.setLastModified(System.currentTimeMillis())
            return target
        }

        val connection = URL(remoteUrl).openConnection() as? java.net.HttpURLConnection
            ?: throw IllegalStateException("The local host could not be reached.")
        val temporary = File(cacheDirectory, "$id.$extension.part")
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 25_000
            connection.instanceFollowRedirects = false
            connection.requestMethod = "GET"
            if (connection.responseCode !in 200..299) {
                throw IllegalStateException("The host did not provide this shared file (HTTP ${connection.responseCode}).")
            }
            if (connection.contentLengthLong > MAX_SHARED_FILE_BYTES) {
                throw IllegalStateException("The shared audio file exceeds the room transfer limit.")
            }
            connection.inputStream.use { input ->
                FileOutputStream(temporary).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var copied = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        copied += count
                        if (copied > MAX_SHARED_FILE_BYTES) {
                            throw IllegalStateException("The shared audio file exceeds the room transfer limit.")
                        }
                        output.write(buffer, 0, count)
                    }
                    output.fd.sync()
                }
            }
            if (!isDecodable(temporary)) {
                throw IllegalStateException("The received local audio file could not be decoded on this PC.")
            }
            try {
                java.nio.file.Files.move(
                    temporary.toPath(),
                    target.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: Exception) {
                java.nio.file.Files.move(
                    temporary.toPath(),
                    target.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING
                )
            }
            trimCache()
            return target
        } finally {
            connection.disconnect()
            runCatching { temporary.delete() }
        }
    }

    private fun isDecodable(file: File): Boolean = runCatching {
        AudioSystem.getAudioInputStream(file).use { stream -> stream.format.frameSize > 0 }
    }.getOrDefault(false)

    private fun trimCache() {
        val files = cacheDirectory.listFiles()?.filter { it.isFile && !it.name.endsWith(".part") }
            ?.sortedBy { it.lastModified() } ?: return
        val now = System.currentTimeMillis()
        var total = files.sumOf { it.length() }
        files.forEach { file ->
            if (now - file.lastModified() > CACHE_MAX_AGE_MS || total > MAX_CACHE_BYTES) {
                val size = file.length()
                if (runCatching { file.delete() }.getOrDefault(false)) total -= size
            }
        }
    }

    private fun findLocalIpv4Address(): String? = runCatching {
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching null
        while (interfaces.hasMoreElements()) {
            val iface = interfaces.nextElement()
            if (!iface.isUp || iface.isLoopback) continue
            val addresses = iface.inetAddresses
            while (addresses.hasMoreElements()) {
                val address = addresses.nextElement()
                if (address is Inet4Address && !address.isLoopbackAddress &&
                    !address.isLinkLocalAddress && address.isSiteLocalAddress
                ) return@runCatching address.hostAddress
            }
        }
        null
    }.getOrNull()

    private fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun encodePathSegment(value: String): String =
        java.net.URLEncoder.encode(value, Charsets.UTF_8).replace("+", "%20")

    private fun safeHeader(value: String): String =
        value.replace(Regex("[\\r\\n\\\"]"), "_").take(120)

    private fun mimeType(extension: String): String = when (extension.lowercase()) {
        "mp3" -> "audio/mpeg"
        "m4a", "mp4" -> "audio/mp4"
        "aac" -> "audio/aac"
        "wav" -> "audio/wav"
        "flac" -> "audio/flac"
        "ogg", "oga" -> "audio/ogg"
        "ape" -> "audio/ape"
        else -> "application/octet-stream"
    }

    @Synchronized
    override fun close() {
        server?.stop(0)
        server = null
        transferExecutor?.shutdownNow()
        transferExecutor = null
        baseUrl = null
        roomToken = null
        files.clear()
        pathToId.clear()
    }
}


/** Validate peer-provided URLs before opening any socket. */
internal fun validateLocalRoomDownloadUrl(value: String, expectedHostAddress: String?): URI {
    val expected = expectedHostAddress?.trim()
        ?: throw IllegalArgumentException("The local room host address is unavailable.")
    fun isPrivateIpv4(raw: String): Boolean {
        val parts = raw.split('.')
        if (parts.size != 4 || parts.any { it.isEmpty() || it.length > 3 || !it.all(Char::isDigit) }) return false
        val octets = parts.map { it.toIntOrNull() ?: return false }
        if (octets.any { it !in 0..255 }) return false
        val address = runCatching { InetAddress.getByAddress(octets.map { it.toByte() }.toByteArray()) }.getOrNull()
            ?: return false
        return address is Inet4Address && address.isSiteLocalAddress &&
            !address.isLoopbackAddress && !address.isLinkLocalAddress && !address.isMulticastAddress
    }
    require(isPrivateIpv4(expected)) { "The joined local room host address is not a private IPv4 address." }
    val uri = runCatching { URI(value) }.getOrNull()
        ?: throw IllegalArgumentException("The shared local-file URL is invalid.")
    require(uri.scheme.equals("http", true)) { "Local room files must use the room's HTTP transfer endpoint." }
    require(uri.userInfo == null && uri.query == null && uri.fragment == null) {
        "The shared local-file URL contains unsupported URL fields."
    }
    val host = uri.host ?: throw IllegalArgumentException("The shared local-file URL has no host.")
    require(host.equals(expected, true) && isPrivateIpv4(host)) {
        "The shared local-file URL does not belong to the connected room host."
    }
    require(uri.port in 1..65535) { "The shared local-file URL has an invalid port." }
    val segments = uri.path.split('/').filter { it.isNotEmpty() }
    require(segments.size == 3) { "The shared local-file URL path is invalid." }
    require(segments[0].matches(Regex("[A-Za-z0-9_-]{24,64}")) &&
        segments[1].matches(Regex("[A-Fa-f0-9]{32}"))) {
        "The shared local-file URL does not match a Quantune room file endpoint."
    }
    return uri
}
