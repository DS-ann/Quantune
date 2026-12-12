package com.dsann.quantune.windows

import com.dsann.music.data.lyrics.LyricLine
import com.google.gson.JsonParser
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.Locale

data class DesktopLyricsResult(val lines: List<LyricLine>, val synced: Boolean)

/**
 * LRCLIB desktop adapter. Requests identify Quantune through User-Agent and
 * fetch lyrics metadata only; the user's audio files are never uploaded.
 */
class DesktopLyricsService {
    private val client = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(7))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()

    fun fetch(track: Track): DesktopLyricsResult? {
        if (track.artist.equals("Unknown artist", ignoreCase = true) || track.title.isBlank()) return null
        val query = "track_name=" + encode(track.title) + "&artist_name=" + encode(track.artist)
        val request = HttpRequest.newBuilder()
            .uri(URI.create("https://lrclib.net/api/search?$query"))
            .timeout(Duration.ofSeconds(12))
            .header("Accept", "application/json")
            .header("User-Agent", "Quantune Windows/0.2 (https://github.com/DS-ann/Quantune)")
            .GET()
            .build()

        val response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
        if (response.statusCode() == 429) return null
        if (response.statusCode() !in 200..299) return null

        val records = runCatching { JsonParser.parseString(response.body()).asJsonArray }.getOrNull() ?: return null
        val wantedTitle = normalize(track.title)
        val wantedArtist = normalize(track.artist)
        val match = records.asSequence()
            .filter { it.isJsonObject }
            .map { it.asJsonObject }
            .firstOrNull {
                normalize(it.get("trackName")?.asString.orEmpty()) == wantedTitle &&
                    normalize(it.get("artistName")?.asString.orEmpty()) == wantedArtist
            } ?: return null

        val syncedText = match.get("syncedLyrics")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
        if (syncedText.isNotBlank()) {
            val syncedLines = parseLrc(syncedText)
            if (syncedLines.isNotEmpty()) return DesktopLyricsResult(syncedLines, true)
        }

        val plainText = match.get("plainLyrics")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
        if (plainText.isNotBlank()) {
            val plainLines = plainText.lines().map(String::trim).filter(String::isNotBlank)
                .mapIndexed { index, text -> LyricLine(index * 4000L, text) }
            if (plainLines.isNotEmpty()) return DesktopLyricsResult(plainLines, false)
        }
        return null
    }

    fun parseLrc(raw: String): List<LyricLine> {
        val pattern = Regex("""\[(\d{1,2}):(\d{2})(?:[.:](\d{1,3}))?]""")
        return raw.lineSequence().flatMap { line ->
            val tags = pattern.findAll(line).toList()
            val content = line.replace(pattern, "").trim()
            if (tags.isEmpty() || content.isBlank()) emptySequence()
            else tags.asSequence().mapNotNull { match ->
                val minutes = match.groupValues[1].toLongOrNull() ?: return@mapNotNull null
                val seconds = match.groupValues[2].toLongOrNull() ?: return@mapNotNull null
                val fraction = match.groupValues.getOrNull(3).orEmpty()
                val fractionMs = when (fraction.length) {
                    1 -> (fraction.toLongOrNull() ?: 0L) * 100L
                    2 -> (fraction.toLongOrNull() ?: 0L) * 10L
                    3 -> fraction.toLongOrNull() ?: 0L
                    else -> 0L
                }
                LyricLine(minutes * 60_000L + seconds * 1000L + fractionMs, content)
            }
        }.sortedBy { it.startTimeMs }.toList()
    }

    private fun encode(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8)

    private fun normalize(value: String): String =
        value.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
}
