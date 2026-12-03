package com.dsann.music.data.lyrics.providers

import android.util.Log
import com.dsann.music.data.lyrics.AdvancedLyricsParser
import com.dsann.music.data.lyrics.LyricsResult
import com.dsann.music.data.lyrics.TrackMetadata
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.util.concurrent.TimeUnit

/**
 * LiriQo aggregates multiple catalogues and normalizes their lyrics into one
 * response. Native word timing is retained as KRC-style tokens understood by
 * AdvancedLyricsParser; line-only and plain results remain honest fallbacks.
 */
class LiriQoLyricsProvider(client: OkHttpClient) : LyricsProvider {
    companion object {
        private const val TAG = "LiriQoLyrics"
        private const val BASE_URL = "https://api.liriqo-alfarrizi.my.id/v1/lyrics"
    }

    private val http = client.newBuilder()
        .callTimeout(11, TimeUnit.SECONDS)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    override fun getName(): String = "LiriQo"
    override fun getPriority(): Int = 5

    override fun search(track: TrackMetadata): LyricsResult? {
        if (track.cleanedTitle.isBlank()) return null
        return try {
            val url = BASE_URL.toHttpUrl().newBuilder()
                .addQueryParameter("title", track.cleanedTitle)
                .addQueryParameter("artist", track.cleanedArtist)
                .apply {
                    if (track.album.isNotBlank()) addQueryParameter("album", track.album)
                    if (track.durationMs > 0L) {
                        addQueryParameter("duration", (track.durationMs / 1000.0).toString())
                    }
                    track.videoId?.takeIf { it.isNotBlank() }?.let {
                        addQueryParameter("v", it)
                    }
                }
                .build()
            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .header("User-Agent", "Quantune Android Lyrics Client")
                .build()

            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    Log.d(TAG, "Lookup HTTP ${response.code}")
                    return null
                }
                val body = response.body?.string()?.takeIf { it.isNotBlank() } ?: return null
                val root = JsonParser.parseString(body).asObjectOrNull() ?: return null
                if (root.string("error") != null) return null

                val metadata = root.obj("metadata")
                val candidates = mutableListOf<JsonObject>()
                root.obj("primary")?.let { candidates += it }
                root.array("tracks")?.forEach { it.asObjectOrNull()?.let(candidates::add) }
                val candidate = candidates
                    .distinctBy { it.string("provider") + "|" + it.toString() }
                    .sortedBy { syncRank(it.string("syncLevel")) }
                    .firstOrNull { hasUsableContent(it, root) }
                    ?: return null

                val result = parseCandidate(candidate, root, metadata, track) ?: return null
                if (!result.hasLyrics() && !result.isInstrumental) return null
                result
            }
        } catch (error: Exception) {
            Log.w(TAG, "LiriQo lookup failed: ${error.message}")
            null
        }
    }

    private fun parseCandidate(
        candidate: JsonObject,
        root: JsonObject,
        metadata: JsonObject?,
        track: TrackMetadata
    ): LyricsResult? {
        val timed = candidate.array("timed")
        val rawLines = timed?.mapNotNull { it.asObjectOrNull() }.orEmpty()
        val lines = rawLines.mapNotNull { line ->
            val text = line.string("text").orEmpty()
            val start = line.number("start")?.toLong() ?: return@mapNotNull null
            val end = line.number("end")?.toLong() ?: (start + 3000L)
            if (text.isBlank()) return@mapNotNull null
            val lineId = line.string("id") ?: line.number("id")?.toLong()?.toString()
            val rawWords = line.array("words")?.mapNotNull { it.asObjectOrNull() }
                ?: candidate.obj("words")?.let { wordsByLine ->
                    lineId?.let { wordsByLine.array(it)?.mapNotNull { word -> word.asObjectOrNull() } }
                }
            val parsedWords = rawWords.orEmpty().mapNotNull { word ->
                val wordText = word.string("text").orEmpty()
                val wordStart = word.number("start")?.toLong() ?: return@mapNotNull null
                val wordEnd = word.number("end")?.toLong() ?: return@mapNotNull null
                if (wordText.isEmpty() || wordEnd <= wordStart) null
                else WordToken(wordText, wordStart, wordEnd)
            }
            TimedLine(
                id = lineId,
                text = text,
                start = start.coerceAtLeast(0L),
                end = end.coerceAtLeast(start + 50L),
                words = parsedWords
            )
        }

        val result = LyricsResult(
            providerName = getName(),
            matchedTitle = metadata?.string("title") ?: candidate.string("title") ?: track.cleanedTitle,
            matchedArtist = metadata?.string("artist") ?: candidate.string("artist") ?: track.cleanedArtist,
            matchedDuration = metadata?.number("duration")?.toFloat()
                ?: candidate.number("duration")?.toFloat()
                ?: (track.durationMs / 1000f),
            isInstrumental = candidate.boolean("isInstrumental") == true
        )

        if (lines.isNotEmpty()) {
            val wordLines = lines.map { line -> line.toKrcLine() }
            val hasNativeWords = wordLines.isNotEmpty() && wordLines.all { it.second }
            if (hasNativeWords) {
                val raw = wordLines.joinToString("\n") { it.first }
                result.setSyncedLyrics(AdvancedLyricsParser.wrapWords(AdvancedLyricsParser.WordKind.KRC, raw))
            } else {
                val lrc = lines.joinToString("\n") { line ->
                    "[${formatLrcTime(line.start)}]${line.text}"
                }
                result.setSyncedLyrics(lrc)
            }
        } else {
            val plain = candidate.string("plain")
                ?: candidate.string("lyrics")
                ?: root.obj("primary")?.string("plain")
            if (!plain.isNullOrBlank()) result.setPlainLyrics(plain)
        }

        val upstream = candidate.string("upstreamProvider")
            ?: candidate.string("lyricsSource")
            ?: candidate.string("provider")
        if (!upstream.isNullOrBlank()) {
            result.sourceCreditText = "Lyrics via LiriQo · $upstream"
            result.sourceCreditUrl = "https://github.com/AlFarrizi-Studio/LiriQo"
        }
        return result.takeIf { it.hasLyrics() || it.isInstrumental }
    }

    private data class TimedLine(
        val id: String?,
        val text: String,
        val start: Long,
        val end: Long,
        val words: List<WordToken>
    ) {
        fun toKrcLine(): Pair<String, Boolean> {
            val validWords = words.sortedBy { it.start }

            if (validWords.isEmpty()) {
                val duration = (end - start).coerceAtLeast(50L)
                return "[${start},${duration}]${text}" to false
            }

            val tokens = StringBuilder()
            validWords.forEach { word ->
                val offset = (word.start - start).coerceAtLeast(0L)
                val duration = (word.end - word.start).coerceAtLeast(50L)
                tokens.append("<").append(offset).append(",").append(duration).append(",0>")
                    .append(word.text)
            }
            val duration = (end - start).coerceAtLeast(50L)
            return "[${start},${duration}]${tokens}" to true
        }
    }

    private data class WordToken(val text: String, val start: Long, val end: Long)

    private fun hasUsableContent(candidate: JsonObject, root: JsonObject): Boolean =
        candidate.array("timed")?.any { it.asObjectOrNull()?.string("text").orEmpty().isNotBlank() } == true ||
            candidate.string("plain").orEmpty().isNotBlank() ||
            root.obj("primary")?.string("plain").orEmpty().isNotBlank()

    private fun syncRank(level: String?): Int = when (level?.lowercase()) {
        "syllable", "character", "word" -> 0
        "line" -> 1
        "plain" -> 2
        else -> 3
    }

    private fun formatLrcTime(milliseconds: Long): String {
        val centiseconds = milliseconds.coerceAtLeast(0L) / 10L
        val minutes = centiseconds / 6000L
        val seconds = (centiseconds / 100L) % 60L
        val fraction = centiseconds % 100L
        return String.format(java.util.Locale.US, "%02d:%02d.%02d", minutes, seconds, fraction)
    }

    private fun JsonElement?.asObjectOrNull(): JsonObject? =
        try { if (this != null && isJsonObject) asJsonObject else null } catch (_: Exception) { null }

    private fun JsonObject.string(key: String): String? =
        try { get(key)?.takeUnless { it.isJsonNull }?.asString } catch (_: Exception) { null }

    private fun JsonObject.number(key: String): Double? =
        try { get(key)?.takeUnless { it.isJsonNull }?.asDouble } catch (_: Exception) { null }

    private fun JsonObject.boolean(key: String): Boolean? =
        try { get(key)?.takeUnless { it.isJsonNull }?.asBoolean } catch (_: Exception) { null }

    private fun JsonObject.obj(key: String): JsonObject? = get(key).asObjectOrNull()

    private fun JsonObject.array(key: String): List<JsonElement>? =
        try { get(key)?.takeIf { it.isJsonArray }?.asJsonArray?.toList() } catch (_: Exception) { null }
}
