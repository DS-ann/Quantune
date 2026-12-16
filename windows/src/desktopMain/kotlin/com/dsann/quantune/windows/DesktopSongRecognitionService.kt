package com.dsann.quantune.windows

import com.dsann.music.data.features.ShazamCompatibleFingerprint
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.TargetDataLine
import kotlin.math.max

data class RecognizedSong(
    val title: String,
    val artist: String,
    val album: String? = null,
    val releaseDate: String? = null,
    val coverArtUrl: String? = null,
    val shazamUrl: String? = null,
    val appleMusicUrl: String? = null,
    val spotifyUrl: String? = null,
    val genre: String? = null,
    val label: String? = null,
    val isrc: String? = null,
    val youtubeVideoId: String? = null
)

/**
 * Windows microphone-based song recognition.
 *
 * The microphone capture is processed locally and is never sent to the service.
 * Only the compact audio fingerprint and its duration are posted for matching.
 * Capture starts only after the user presses the recognition button.
 */
class DesktopSongRecognitionService {
    companion object {
        private const val PREFERRED_CAPTURE_RATE = 44_100
        private const val FINGERPRINT_RATE = 16_000
        private const val CAPTURE_SECONDS = 12
        private const val MIN_CAPTURE_SECONDS = 6
        private const val MIN_REQUEST_INTERVAL_MS = 1_000L
        private const val REQUEST_TIMEOUT_MS = 25_000
    }

    private val cache = ConcurrentHashMap<String, RecognizedSong>()
    @Volatile private var lastRequestAt = 0L

    private data class CapturedAudio(
        val pcm: ByteArray,
        val sampleRate: Int,
        val channels: Int
    )

    fun recognize(onStage: (String) -> Unit = {}): RecognizedSong {
        onStage("Listening through the default Windows microphone…")
        val captured = captureMicrophone()
        onStage("Preparing microphone audio…")
        val monoPcm = DesktopPcmAudio.downmixToMono(captured.pcm, captured.channels)
        onStage("Building an audio fingerprint…")
        val mono16k = DesktopPcmAudio.resampleMono16Le(
            monoPcm,
            captured.sampleRate,
            FINGERPRINT_RATE
        )
        val signature = ShazamCompatibleFingerprint.create(mono16k)
        val durationMs = (monoPcm.size.toLong() / 2L) * 1000L / captured.sampleRate
        onStage("Searching for a match…")
        return lookup(signature, durationMs)
    }

    private fun captureMicrophone(): CapturedAudio {
        val candidateFormats = listOf(
            PREFERRED_CAPTURE_RATE to 1,
            48_000 to 1,
            PREFERRED_CAPTURE_RATE to 2,
            48_000 to 2
        ).map { (sampleRate, channels) ->
            AudioFormat(
                AudioFormat.Encoding.PCM_SIGNED,
                sampleRate.toFloat(),
                16,
                channels,
                channels * 2,
                sampleRate.toFloat(),
                false
            )
        }
        var lastFailure: Throwable? = null

        for (format in candidateFormats) {
            val info = DataLine.Info(TargetDataLine::class.java, format)
            if (!AudioSystem.isLineSupported(info)) continue

            val lineResult = runCatching { AudioSystem.getLine(info) as TargetDataLine }
            if (lineResult.isFailure) {
                lastFailure = lineResult.exceptionOrNull()
                continue
            }
            val line = lineResult.getOrThrow()
            val frameSize = format.frameSize
            val expectedBytes = format.sampleRate.toInt() * frameSize * CAPTURE_SECONDS
            val minimumBytes = format.sampleRate.toInt() * frameSize * MIN_CAPTURE_SECONDS
            val buffer = ByteArray(8192)
            val output = ByteArrayOutputStream(expectedBytes)

            try {
                line.open(format, max(buffer.size * 2, 16_384))
                line.start()
                while (output.size() < expectedBytes) {
                    val remaining = expectedBytes - output.size()
                    val count = line.read(buffer, 0, minOf(buffer.size, remaining))
                    if (count < 0) {
                        throw IllegalStateException("The microphone stopped before capture completed.")
                    }
                    if (count > 0) output.write(buffer, 0, count)
                }
                val pcm = output.toByteArray()
                require(pcm.size >= minimumBytes) {
                    "Not enough microphone audio was captured. Please try again."
                }
                return CapturedAudio(pcm, format.sampleRate.toInt(), format.channels)
            } catch (error: Exception) {
                lastFailure = error
            } finally {
                runCatching { if (line.isRunning) line.stop() }
                runCatching { line.flush() }
                runCatching { line.close() }
            }
        }

        throw IllegalStateException(
            "Quantune could not capture audio from the default Windows microphone. " +
                "It tried 44.1 kHz and 48 kHz mono/stereo PCM. Check Windows microphone privacy " +
                "and select an available input device.",
            lastFailure
        )
    }

    private fun lookup(signature: String, durationMs: Long): RecognizedSong {
        val cacheKey = sha256(signature)
        cache[cacheKey]?.let { return it }

        val elapsed = System.currentTimeMillis() - lastRequestAt
        if (elapsed < MIN_REQUEST_INTERVAL_MS) Thread.sleep(MIN_REQUEST_INTERVAL_MS - elapsed)
        lastRequestAt = System.currentTimeMillis()

        val timestamp = System.currentTimeMillis() / 1000L
        val firstTag = UUID.randomUUID().toString().uppercase(Locale.US)
        val secondTag = UUID.randomUUID().toString()
        val endpoint = (
            "https://amp.shazam.com/discovery/v5/en/US/android/-/tag/" +
                firstTag + "/" + secondTag +
                "?sync=true&webv3=true&sampling=true&connected=" +
                "&shazamapiversion=v3&sharehub=true&video=v3"
            )

        val geo = JsonObject().apply {
            addProperty("altitude", 0.0)
            addProperty("latitude", 0.0)
            addProperty("longitude", 0.0)
        }
        val signatureData = JsonObject().apply {
            addProperty("samplems", durationMs)
            addProperty("timestamp", timestamp)
            addProperty("uri", signature)
        }
        val body = JsonObject().apply {
            add("geolocation", geo)
            add("signature", signatureData)
            addProperty("timestamp", timestamp)
            addProperty("timezone", "UTC")
        }

        var lastError: Exception? = null
        for (attempt in 0..2) {
            try {
                val result = post(endpoint, body)
                cache[cacheKey] = result
                return result
            } catch (error: Exception) {
                lastError = error
                val isRateLimited = error.message?.contains("429") == true
                if (!isRateLimited || attempt == 2) throw error
                Thread.sleep(2_000L shl attempt)
            }
        }
        throw lastError ?: IllegalStateException("Song recognition failed. Please try again.")
    }

    private fun post(endpoint: String, body: JsonObject): RecognizedSong {
        val connection = URL(endpoint).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 15_000
            connection.readTimeout = REQUEST_TIMEOUT_MS
            connection.doOutput = true
            connection.useCaches = false
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setRequestProperty("Content-Language", "en_US")
            connection.setRequestProperty("User-Agent", "Quantune Windows/0.2 (https://github.com/DS-ann/Quantune)")

            connection.outputStream.use { stream ->
                stream.write(body.toString().toByteArray(Charsets.UTF_8))
                stream.flush()
            }

            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()

            when {
                code == 404 -> throw IllegalStateException("No song match was found. Try again with clearer audio.")
                code == 429 -> throw IllegalStateException("Recognition rate limit reached (HTTP 429).")
                code !in 200..299 -> throw IllegalStateException(
                    if (code >= 500) "The recognition service is temporarily unavailable."
                    else "Recognition failed (HTTP $code)."
                )
            }
            val root = JsonParser.parseString(text).asJsonObject
            return parseMatch(root)
        } finally {
            connection.disconnect()
        }
    }

    private fun parseMatch(root: JsonObject): RecognizedSong {
        val track = root.getAsJsonObject("track")
            ?: throw IllegalStateException("No song match was returned.")
        val title = track.string("title")
            ?: throw IllegalStateException("The match did not include a song title.")
        val artist = track.string("subtitle") ?: "Unknown artist"

        var album: String? = null
        var release: String? = null
        var label: String? = null
        track.array("sections")?.forEachObject { section ->
            if (section.string("type") == "SONG") {
                section.array("metadata")?.forEachObject { metadata ->
                    when (metadata.string("title")?.lowercase(Locale.ROOT)) {
                        "album" -> album = metadata.string("text")
                        "released" -> release = metadata.string("text")
                        "label" -> label = metadata.string("text")
                    }
                }
            }
        }

        val hub = track.obj("hub")
        var appleUrl: String? = null
        var videoUrl: String? = null
        hub?.array("options")?.forEachObject { option ->
            val actionUri = option.array("actions")?.firstObject()?.string("uri")
            if (appleUrl == null && option.string("providername")?.contains("apple", true) == true) {
                appleUrl = actionUri
            }
            if (videoUrl == null && option.string("type")?.contains("video", true) == true) {
                videoUrl = actionUri
            }
        }

        var spotifyUrl: String? = null
        hub?.array("providers")?.forEachObject { provider ->
            if (spotifyUrl == null && provider.string("caption")?.contains("spotify", true) == true) {
                spotifyUrl = provider.array("actions")?.firstObject()?.string("uri")
            }
        }

        val images = track.obj("images")
        val artwork = (images?.string("coverarthq") ?: images?.string("coverart"))
            ?.replace("{w}", "600")?.replace("{h}", "600")
        val shazamUrl = track.string("url")
        val videoId = videoUrl?.let { uri ->
            uri.substringAfterLast("v=", "").takeIf { it.isNotBlank() }
                ?: uri.substringAfterLast("/", "").takeIf { it.length == 11 }
        }

        return RecognizedSong(
            title = title,
            artist = artist,
            album = album,
            releaseDate = release,
            coverArtUrl = artwork,
            shazamUrl = shazamUrl,
            appleMusicUrl = appleUrl,
            spotifyUrl = spotifyUrl,
            genre = track.obj("genres")?.string("primary"),
            label = label,
            isrc = track.string("isrc"),
            youtubeVideoId = videoId
        )
    }

    private fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte) }

    private fun JsonObject.string(name: String): String? =
        get(name)?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.asString
            ?.trim()?.takeIf { it.isNotEmpty() && !it.equals("null", true) }

    private fun JsonObject.obj(name: String): JsonObject? =
        get(name)?.takeIf { it.isJsonObject }?.asJsonObject

    private fun JsonObject.array(name: String): JsonArray? =
        get(name)?.takeIf { it.isJsonArray }?.asJsonArray

    private inline fun JsonArray.forEachObject(block: (JsonObject) -> Unit) {
        for (index in 0 until size()) {
            get(index)?.takeIf { it.isJsonObject }?.asJsonObject?.let(block)
        }
    }

    private fun JsonArray.firstObject(): JsonObject? =
        firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
}
