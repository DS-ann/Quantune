package com.dsann.music.data.lyrics.providers.paxsenix

import android.util.Log
import com.dsann.music.data.lyrics.LyricsResult
import com.dsann.music.data.lyrics.PaxsenixApi
import com.dsann.music.data.lyrics.TrackMetadata
import com.dsann.music.data.lyrics.providers.LyricsProvider
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.util.Locale
import kotlin.math.abs

/**
 * Apple Music lyrics through Paxsenix/Lyrically.
 *
 * Apple Music catalogue discovery uses the public iTunes Search API. The old
 * implementation embedded a short-lived Apple Music bearer token which has
 * expired and caused every catalogue lookup to fail. Paxsenix accepts the
 * Apple track ID directly and v=2 returns its current lyrics payload.
 */
class PaxsenixAppleMusicProvider(private val api: PaxsenixApi) : LyricsProvider {
    companion object {
        private const val TAG = "PaxsenixAppleMusic"
    }

    override fun getName(): String = "Apple Music"
    override fun getPriority(): Int = 2

    override fun search(track: TrackMetadata): LyricsResult? {
        return try {
            val query = "${track.cleanedTitle} ${track.cleanedArtist}".trim()
            if (query.isBlank()) return null

            val searchResponse = api.searchItunes(query).execute()
            if (!searchResponse.isSuccessful || searchResponse.body() == null) {
                Log.w(TAG, "iTunes catalogue search HTTP ${searchResponse.code()}")
                return null
            }

            val results = searchResponse.body()
                ?.takeIf { it.isJsonObject }
                ?.asJsonObject
                ?.get("results")
                ?.takeIf { it.isJsonArray }
                ?.asJsonArray
                ?: return null

            val candidates = (0 until results.size()).mapNotNull { index ->
                val item = results[index].takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                val id = string(item, "trackId") ?: return@mapNotNull null
                val title = string(item, "trackName") ?: return@mapNotNull null
                val artist = string(item, "artistName") ?: return@mapNotNull null
                val duration = number(item, "trackTimeMillis") ?: 0L
                val album = string(item, "collectionName")
                Candidate(id, title, artist, album, duration, score(title, artist, duration, track))
            }.filter { it.score >= 12 }
                .sortedByDescending { it.score }

            val best = candidates.firstOrNull() ?: run {
                Log.d(TAG, "No matching iTunes catalogue entry for $query")
                return null
            }

            Log.d(TAG, "Paxsenix Apple match: ${best.title} by ${best.artist} (score=${best.score})")
            val lyricsResponse = api.getAppleMusicLyrics(best.id, 2).execute()
            if (!lyricsResponse.isSuccessful || lyricsResponse.body() == null) {
                Log.w(TAG, "Paxsenix Apple lyrics v2 HTTP ${lyricsResponse.code()}")
                return null
            }

            val raw = lyricsResponse.body()!!.string().trim()
            if (raw.isBlank()) return null

            val ttml = extractTtml(raw)
            val lyrics = if (ttml != null) ttml else extractLyrics(raw) ?: return null
            val result = LyricsResult(
                providerName = getName(),
                matchedTitle = best.title,
                matchedArtist = best.artist,
                matchedDuration = if (best.durationMs > 0L) best.durationMs / 1000f else (track.durationMs / 1000f)
            )
            result.matchedAlbum = best.album

            when {
                lyrics.startsWith("<tt", ignoreCase = true) || lyrics.startsWith("<?xml", ignoreCase = true) -> {
                    result.setSyncedLyrics(lyrics)
                    result.setWordByWord(true)
                }
                LyricsResult.looksSynchronized(lyrics) -> {
                    result.setSyncedLyrics(lyrics)
                    if (PaxsenixProviderUtils.isWordByWord(lyrics)) result.setWordByWord(true)
                }
                else -> result.setPlainLyrics(lyrics)
            }
            result.takeIf { it.hasLyrics() }
        } catch (error: Exception) {
            Log.w(TAG, "Paxsenix Apple lookup failed: ${error.javaClass.simpleName}: ${error.message}")
            null
        }
    }

    private data class Candidate(
        val id: String,
        val title: String,
        val artist: String,
        val album: String?,
        val durationMs: Long,
        val score: Int
    )

    private fun score(
        title: String,
        artist: String,
        durationMs: Long,
        track: TrackMetadata
    ): Int {
        val wantedTitle = normalize(track.cleanedTitle)
        val wantedArtist = normalize(track.cleanedArtist)
        val foundTitle = normalize(title)
        val foundArtist = normalize(artist)
        var score = when {
            foundTitle == wantedTitle -> 20
            foundTitle.contains(wantedTitle) || wantedTitle.contains(foundTitle) -> 10
            else -> 0
        }
        score += when {
            foundArtist == wantedArtist -> 15
            foundArtist.contains(wantedArtist) || wantedArtist.contains(foundArtist) -> 5
            else -> 0
        }
        if (track.durationMs > 0L && durationMs > 0L) {
            val difference = abs(durationMs - track.durationMs)
            score += when {
                difference < 3_000L -> 10
                difference < 10_000L -> 5
                else -> 0
            }
        }
        return score
    }

    private fun normalize(value: String): String =
        value.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

    private fun string(obj: JsonObject, key: String): String? = runCatching {
        obj.get(key)?.takeIf { it.isJsonPrimitive && !it.isJsonNull }?.asString?.trim()
            ?.takeIf { it.isNotEmpty() }
    }.getOrNull()

    private fun number(obj: JsonObject, key: String): Long? = runCatching {
        obj.get(key)?.takeIf { it.isJsonPrimitive && !it.isJsonNull }?.asLong
    }.getOrNull()

    private fun extractTtml(raw: String): String? {
        if (raw.startsWith("<tt", ignoreCase = true) || raw.startsWith("<?xml", ignoreCase = true)) {
            return raw
        }
        val json = runCatching { JsonParser.parseString(raw) }.getOrNull()
            ?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        val content = string(json, "content") ?: string(json, "ttml") ?: return null
        return content.takeIf {
            it.contains("<tt", ignoreCase = true) || it.contains("<?xml", ignoreCase = true)
        }
    }

    private fun extractLyrics(raw: String): String? {
        val parsed = runCatching { JsonParser.parseString(raw) }.getOrNull()
        if (parsed != null) {
            PaxsenixProviderUtils.extractLyrics(parsed)?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return raw.takeIf {
            it.isNotBlank() && !it.startsWith("{") && !it.startsWith("[")
        }
    }
}
