package com.dsann.quantune.windows

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.LinkedHashMap
import java.util.concurrent.Executors
import javax.imageio.ImageIO

/**
 * Shared, bounded artwork cache used by the desktop UI, tray and media session.
 * Local embedded artwork is preferred; remote thumbnails are fetched once and
 * retained on disk so track changes do not wait for a fresh network request.
 */
object DesktopArtworkCache {
    private const val MAX_IMAGE_BYTES = 8 * 1024 * 1024
    private const val MAX_IMAGE_PIXELS = 40_000_000L
    private const val MAX_MEMORY_BYTES = 32 * 1024 * 1024
    private const val MAX_DISK_BYTES = 128L * 1024L * 1024L
    private const val MAX_AGE_MS = 30L * 24L * 60L * 60L * 1000L

    private val directory = File(
        System.getenv("LOCALAPPDATA")?.let { File(it, "Quantune/Artwork").path }
            ?: File(System.getProperty("user.home"), ".cache/Quantune/Artwork").path
    )
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "Quantune artwork cache").apply { isDaemon = true }
    }
    private val lock = Any()
    private val memory = object : LinkedHashMap<String, ByteArray>(32, 0.75f, true) {}
    private var memoryBytes = 0
    @Volatile private var dataSaverEnabled = false

    fun setDataSaverEnabled(enabled: Boolean) {
        dataSaverEnabled = enabled
    }

    private fun lowerResolutionUrl(url: String): String {
        if (!dataSaverEnabled) return url
        return Regex("w\\d+-h\\d+", RegexOption.IGNORE_CASE)
            .replace(url, "w320-h320")
    }
    private val inFlight = mutableMapOf<String, MutableList<(ByteArray?) -> Unit>>()

    fun readBytes(track: Track): ByteArray? {
        val key = keyFor(track)
        synchronized(lock) {
            memory[key]?.let { return it.copyOf() }
        }

        val cachedFile = File(directory, key + ".img")
        if (cachedFile.isFile && cachedFile.length() in 1..MAX_IMAGE_BYTES.toLong()) {
            val bytes = runCatching { cachedFile.readBytes() }.getOrNull()
            if (bytes != null && isValidImage(bytes)) {
                synchronized(lock) { remember(key, bytes) }
                cachedFile.setLastModified(System.currentTimeMillis())
                return bytes
            }
            runCatching { cachedFile.delete() }
        }

        val embedded = if (track.file.isFile) {
            runCatching { DesktopMediaMetadataService.readArtwork(track.file) }.getOrNull()
        } else null
        val bytes = embedded?.takeIf(::isValidImage)
            ?: track.thumbnailUrl?.takeIf { it.startsWith("https://", true) || it.startsWith("http://", true) }
                ?.let(::lowerResolutionUrl)
                ?.let(::downloadImage)
            ?: return null

        if (bytes.size > MAX_IMAGE_BYTES || !isValidImage(bytes)) return null
        synchronized(lock) { remember(key, bytes) }
        persist(key, bytes)
        return bytes.copyOf()
    }

    fun cachedFile(track: Track): File? {
        val key = keyFor(track)
        val file = File(directory, key + ".img")
        if (file.isFile && file.length() in 1..MAX_IMAGE_BYTES.toLong()) {
            file.setLastModified(System.currentTimeMillis())
            return file
        }
        val bytes = synchronized(lock) { memory[key]?.copyOf() } ?: return null
        return persist(key, bytes)
    }

    fun prefetch(tracks: List<Track>) {
        tracks.asSequence().filter { it.thumbnailUrl != null || it.file.isFile }
            .distinctBy(::keyFor)
            .take(4)
            .forEach { track -> loadAsync(track) { } }
    }

    fun loadAsync(track: Track, onLoaded: (ByteArray?) -> Unit) {
        val key = keyFor(track)
        var cachedBytes: ByteArray? = null
        synchronized(lock) {
            memory[key]?.let { cachedBytes = it.copyOf() }
            if (cachedBytes == null) {
                val callbacks = inFlight[key]
                if (callbacks != null) {
                    callbacks += onLoaded
                    return
                }
                inFlight[key] = mutableListOf(onLoaded)
            }
        }
        cachedBytes?.let {
            runCatching { onLoaded(it) }
            return
        }

        executor.execute {
            val loaded = runCatching { readBytes(track) }.getOrNull()
            val listeners = synchronized(lock) {
                inFlight.remove(key)?.toList().orEmpty()
            }
            listeners.forEach { callback ->
                runCatching { callback(loaded?.copyOf()) }
            }
            trimDisk()
        }
    }

    private fun downloadImage(url: String): ByteArray? {
        val connection = runCatching { URL(url).openConnection() as? HttpURLConnection }.getOrNull() ?: return null
        return try {
            connection.connectTimeout = 7_000
            connection.readTimeout = 9_000
            connection.instanceFollowRedirects = true
            connection.setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0 Safari/537.36"
            )
            connection.setRequestProperty("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
            if (connection.responseCode !in 200..299) return null
            val declared = connection.contentLengthLong
            if (declared > MAX_IMAGE_BYTES) return null
            connection.inputStream.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(32 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > MAX_IMAGE_BYTES) return null
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
        } catch (_: Exception) {
            null
        } finally {
            connection.disconnect()
        }
    }

    private fun persist(key: String, bytes: ByteArray): File? = runCatching {
        if (!directory.exists() && !directory.mkdirs()) return null
        val target = File(directory, key + ".img")
        if (!target.isFile || target.length() != bytes.size.toLong()) {
            val temporary = File(directory, key + ".tmp")
            FileOutputStream(temporary).use { output -> output.write(bytes); output.fd.sync() }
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
        }
        target.setLastModified(System.currentTimeMillis())
        target
    }.getOrNull()

    private fun remember(key: String, bytes: ByteArray) {
        val old = memory.put(key, bytes.copyOf())
        if (old != null) memoryBytes -= old.size
        memoryBytes += bytes.size
        val iterator = memory.entries.iterator()
        while (memoryBytes > MAX_MEMORY_BYTES && iterator.hasNext()) {
            val entry = iterator.next()
            memoryBytes -= entry.value.size
            iterator.remove()
        }
    }

    private fun trimDisk() {
        val files = directory.listFiles()?.filter { it.isFile && it.extension == "img" }
            ?.sortedBy { it.lastModified() } ?: return
        val now = System.currentTimeMillis()
        var total = files.sumOf { it.length() }
        files.forEach { file ->
            if (now - file.lastModified() > MAX_AGE_MS || total > MAX_DISK_BYTES) {
                val size = file.length()
                if (runCatching { file.delete() }.getOrDefault(false)) total -= size
            }
        }
    }

    private fun keyFor(track: Track): String {
        val signature = track.identity + "|" + track.file.lastModified() + "|" +
            track.file.length() + "|" + track.thumbnailUrl.orEmpty() + "|dataSaver=" + dataSaverEnabled
        return MessageDigest.getInstance("SHA-256")
            .digest(signature.toByteArray(Charsets.UTF_8))
            .take(16)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    internal fun isValidImage(bytes: ByteArray): Boolean = runCatching {
        if (bytes.isEmpty() || bytes.size > MAX_IMAGE_BYTES) return false
        ImageIO.createImageInputStream(bytes.inputStream()).use { stream ->
            val readers = ImageIO.getImageReaders(stream)
            if (!readers.hasNext()) return false
            val reader = readers.next()
            try {
                reader.input = stream
                val width = reader.getWidth(0)
                val height = reader.getHeight(0)
                width > 0 && height > 0 &&
                    width.toLong() * height.toLong() <= MAX_IMAGE_PIXELS
            } finally {
                reader.dispose()
            }
        }
    }.getOrDefault(false)
}
