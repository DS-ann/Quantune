package com.dsann.quantune.windows

import com.dsann.music.data.lyrics.LyricLine
import com.dsann.music.data.lyrics.LyricWord
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.text.Normalizer
import java.time.Duration
import java.util.Locale
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import kotlin.math.abs

data class DesktopLyricsResult(
    val lines: List<LyricLine>,
    val synced: Boolean,
    val providerName: String,
    val wordByWord: Boolean = false
)

/** Windows-only provider router. Uses the Android project's verified provider endpoints and order. */
class DesktopLyricsService {
    companion object {
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/140.0.0.0 Safari/537.36"
        private const val MAX_RESPONSE_CHARS = 2_000_000
    }

    private val client = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(8))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()

    private val innerTubeLyrics = DesktopInnerTubeService()

    @Volatile private var workingLyricsPlusMirror: String? = null

    /** Fetch the official track-matched lyrics tab before community fallbacks. */
    private fun fetchYouTubeMusicLyrics(track: Track): DesktopLyricsResult? {
        val videoId = track.remoteId?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{11}")) } ?: return null
        val raw = innerTubeLyrics.fetchLyrics(videoId)?.trim().orEmpty()
        if (raw.isBlank()) return null

        val ttml = parseTtml(raw)
        if (ttml.isNotEmpty()) {
            return DesktopLyricsResult(ttml, true, "YouTube Music", ttml.any { it.isWordByWord })
        }
        val synced = parseLrc(raw)
        if (synced.isNotEmpty()) {
            return DesktopLyricsResult(synced, true, "YouTube Music", synced.any { it.isWordByWord })
        }
        val plain = raw.lineSequence().map(String::trim).filter(String::isNotBlank)
            .mapIndexed { index, line -> LyricLine(index * 4000L, line) }
            .toList()
        return plain.takeIf { it.isNotEmpty() }?.let {
            DesktopLyricsResult(it, false, "YouTube Music")
        }
    }

    /** Search order follows the Android provider quality ladder, then Unison/Genius text fallbacks. */
    fun fetch(track: Track): DesktopLyricsResult? {
        if (track.title.isBlank() || track.artist.isBlank()) return null
        val providers: List<() -> DesktopLyricsResult?> = listOf(
            { fetchYouTubeMusicLyrics(track) },
            { fetchBetterLyricsApple(track) },
            { fetchLyricsPlus(track) },
            { fetchQqMusic(track) },
            { fetchKugou(track) },
            { fetchBini(track) },
            { fetchSyncLrc(track) },
            { fetchNetEase(track) },
            { fetchLiriQo(track) },
            { fetchUnison(track) },
            { fetchGenius(track) },
            { fetchLrcLib(track) }
        )
        providers.forEach { provider ->
            val result = runCatching { provider() }.getOrNull()
            if (result != null && result.lines.isNotEmpty()) return result
        }
        return null
    }


    /** Apple Music timed lyrics through the public Better Lyrics catalogue endpoint. */
    private fun fetchBetterLyricsApple(track: Track): DesktopLyricsResult? {
        val params = linkedMapOf("s" to cleanTitle(track.title), "a" to track.artist)
        if (track.durationMs > 0L) params["d"] = (track.durationMs / 1000L).toString()
        if (!track.album.isNullOrBlank()) params["al"] = track.album.orEmpty()
        val endpoints = listOf(
            "https://api.betterlyrics.org/getLyrics",
            "https://lyrics-api.boidu.dev/getLyrics"
        )
        for (endpoint in endpoints) {
            val root = get(endpoint, params)?.asObject() ?: continue
            val ttml = root.string("ttml")
                ?: root.string("lyrics")?.takeIf { it.contains("<tt", true) }
                ?: root.string("data")?.takeIf { it.contains("<tt", true) }
            val lines = ttml?.let(::parseTtml).orEmpty()
            if (lines.isNotEmpty()) return DesktopLyricsResult(lines, true, "Apple Music (Better Lyrics)", lines.any { it.isWordByWord })
        }
        return null
    }

    /** QQ Music QRC lyrics, preserving word/syllable timing where the API returns it. */
    private fun fetchQqMusic(track: Track): DesktopLyricsResult? {
        val params = linkedMapOf("s" to cleanTitle(track.title), "a" to track.artist)
        if (track.durationMs > 0L) params["d"] = (track.durationMs / 1000L).toString()
        if (!track.album.isNullOrBlank()) params["al"] = track.album.orEmpty()
        val root = get("https://api.betterlyrics.org/qq/getLyrics", params)?.asObject() ?: return null
        val xml = root.string("lyrics") ?: root.string("data") ?: return null
        val content = Regex("""LyricContent\s*=\s*["'](.*?)["']""", RegexOption.DOT_MATCHES_ALL)
            .find(xml)?.groupValues?.get(1) ?: return null
        val decoded = decodeEntities(content)
        val wordLines = parseQrc(decoded)
        if (wordLines.isNotEmpty()) return DesktopLyricsResult(wordLines, true, "QQ Music", true)
        val lrc = parseLrc(decoded)
        return lrc.takeIf { it.isNotEmpty() }?.let { DesktopLyricsResult(it, true, "QQ Music") }
    }

    /** KuGou KRC encrypted lyric payload, with LRC fallback if word timing is unavailable. */
    private fun fetchKugou(track: Track): DesktopLyricsResult? {
        val keywords = listOf(
            track.artist + " - " + cleanTitle(track.title),
            cleanTitle(track.title) + " - " + track.artist
        )
        val candidates = keywords.asSequence().mapNotNull { keyword ->
            get(
                "https://lyrics.kugou.com/search",
                linkedMapOf(
                    "ver" to "1", "man" to "yes", "client" to "pc",
                    "keyword" to keyword,
                    "duration" to track.durationMs.coerceAtLeast(0L).toString(),
                    "hash" to ""
                )
            )?.asObject()?.array("candidates")
        }.firstOrNull { it.isNotEmpty() } ?: return null

        val matching = candidates.filter { candidate ->
            val duration = candidate.asObject()?.double("duration") ?: 0.0
            durationFits(track.durationMs, if (duration > 10000.0) duration / 1000.0 else duration)
        }.sortedBy { candidate ->
            kotlin.math.abs((candidate.asObject()?.double("duration") ?: 0.0) - track.durationMs.toDouble())
        }

        for (candidate in matching.take(5)) {
            val item = candidate.asObject() ?: continue
            val id = item.string("id") ?: continue
            val accessKey = item.string("accesskey") ?: continue
            val common = linkedMapOf(
                "charset" to "utf8", "client" to "pc", "ver" to "1",
                "id" to id, "accesskey" to accessKey
            )
            val krc = get("https://lyrics.kugou.com/download", common + ("fmt" to "krc"))
                ?.asObject()?.string("content")
            val decodedKrc = krc?.let(::decodeKrc)
            val timed = decodedKrc?.let(::parseKrc).orEmpty()
            if (timed.isNotEmpty()) return DesktopLyricsResult(timed, true, "KuGou", true)

            val lrcContent = get("https://lyrics.kugou.com/download", common + ("fmt" to "lrc"))
                ?.asObject()?.string("content") ?: continue
            val rawLrc = runCatching {
                String(java.util.Base64.getDecoder().decode(rawBase64(lrcContent)), StandardCharsets.UTF_8)
            }.getOrNull() ?: continue
            val lines = parseLrc(rawLrc)
            if (lines.isNotEmpty()) return DesktopLyricsResult(lines, true, "KuGou")
        }
        return null
    }

    private fun decodeKrc(encoded: String): String? = runCatching {
        val bytes = java.util.Base64.getDecoder().decode(rawBase64(encoded))
        if (bytes.size < 5 || String(bytes, 0, 4, StandardCharsets.US_ASCII) != "krc1") return null
        val key = intArrayOf(64, 71, 97, 119, 94, 50, 116, 71, 81, 54, 49, 45, 206, 210, 110, 105)
        val decoded = ByteArray(bytes.size - 4) { index ->
            (bytes[index + 4].toInt() xor key[index % key.size]).toByte()
        }
        java.util.zip.InflaterInputStream(decoded.inputStream()).bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
    }.getOrNull()

    private fun rawBase64(value: String): String =
        value.replace('-', '+').replace('_', '/').replace(Regex("""\s+"""), "")

    private fun parseKrc(raw: String): List<LyricLine> {
        val header = Regex("""^\[(\d+),(\d+)](.*)$""")
        val marker = Regex("""<(\d+),(\d+),-?\d+>([^<]*)""")
        return raw.lineSequence().mapNotNull { line ->
            val h = header.find(line) ?: return@mapNotNull null
            val start = h.groupValues[1].toLongOrNull() ?: return@mapNotNull null
            val duration = h.groupValues[2].toLongOrNull() ?: 0L
            val tokens = marker.findAll(h.groupValues[3]).mapNotNull { match ->
                val relative = match.groupValues[1].toLongOrNull() ?: return@mapNotNull null
                val length = match.groupValues[2].toLongOrNull() ?: 0L
                val value = decodeEntities(match.groupValues[3])
                if (value.isBlank()) null else TimedWord(value, start + relative, length)
            }.toList()
            val words = buildWords(tokens, start + duration)
            val text = words.joinToString("") { it.text }.trim()
            if (words.isEmpty() || text.isBlank()) null
            else LyricLine(start, text, isWordByWord = true, words = alignWordRanges(words, text))
        }.sortedBy { it.startTimeMs }.toList()
    }

    private fun parseQrc(raw: String): List<LyricLine> {
        val header = Regex("""^\[(\d+),(\d+)](.*)$""")
        // QQ QRC timestamps follow the lyric segment they time, unlike KRC.
        val marker = Regex("""\((\d+),(\d+)\)""")
        return raw.lineSequence().mapNotNull { line ->
            val h = header.find(line) ?: return@mapNotNull null
            val start = h.groupValues[1].toLongOrNull() ?: return@mapNotNull null
            val duration = h.groupValues[2].toLongOrNull() ?: 0L
            val tail = h.groupValues[3]
            val tokens = mutableListOf<TimedWord>()
            var lastEnd = 0
            marker.findAll(tail).forEach { match ->
                val value = decodeEntities(tail.substring(lastEnd, match.range.first))
                val wordStart = match.groupValues[1].toLongOrNull() ?: start
                val wordDuration = match.groupValues[2].toLongOrNull() ?: 0L
                if (value.isNotBlank()) tokens += TimedWord(value, wordStart, wordDuration)
                lastEnd = match.range.last + 1
            }
            val words = buildWords(tokens, start + duration)
            val text = words.joinToString("") { it.text }.trim()
            if (words.isEmpty() || text.isBlank()) null
            else LyricLine(start, text, isWordByWord = true, words = alignWordRanges(words, text))
        }.sortedBy { it.startTimeMs }.toList()
    }

    /** Unison metadata search is a fallback when the current YouTube video ID is stale. */
    private fun fetchUnison(track: Track): DesktopLyricsResult? {
        val videoId = track.remoteId?.takeIf { it.isNotBlank() }
        if (videoId != null) {
            val byVideo = get("https://unison.betterlyrics.org/lyrics", mapOf("v" to videoId))
            parseUnisonResponse(byVideo, track)?.let { return it }
        }
        val metadata = linkedMapOf("song" to cleanTitle(track.title), "artist" to track.artist)
        if (!track.album.isNullOrBlank()) metadata["album"] = track.album.orEmpty()
        if (track.durationMs > 0L) metadata["duration"] = (track.durationMs / 1000L).toString()
        parseUnisonResponse(get("https://unison.betterlyrics.org/lyrics", metadata), track)?.let { return it }

        val search = get("https://unison.betterlyrics.org/lyrics/search", metadata + ("limit" to "5"))?.asObject()
            ?: return null
        if (!search.string("success").equals("true", true)) return null
        val candidates = search.array("data") ?: search.array("results") ?: return null
        for (candidate in candidates) {
            val item = candidate.asObject() ?: continue
            parseUnisonItem(item, track)?.let { return it }
            val id = item.string("id")
            if (!id.isNullOrBlank()) {
                val byId = get("https://unison.betterlyrics.org/lyrics/" + encode(id), emptyMap())
                parseUnisonResponse(byId, track)?.let { return it }
            }
            val candidateVideoId = item.string("videoId")
            if (!candidateVideoId.isNullOrBlank()) {
                parseUnisonResponse(
                    get("https://unison.betterlyrics.org/lyrics", mapOf("v" to candidateVideoId)),
                    track
                )?.let { return it }
            }
        }
        return null
    }

    private fun parseUnisonResponse(root: JsonElement?, track: Track): DesktopLyricsResult? {
        val obj = root?.asObject() ?: return null
        val success = obj.string("success")
        if (success != null && !success.equals("true", true)) return null
        val data = obj.obj("data") ?: obj.takeIf { it.has("lyrics") } ?: return null
        return parseUnisonItem(data, track)
    }

    private fun parseUnisonItem(data: JsonObject, track: Track): DesktopLyricsResult? {
        val raw = data.string("lyrics") ?: data.string("content") ?: return null
        val timedTtml = if (raw.contains("<tt", true) || raw.contains("<p begin=", true)) parseTtml(raw) else emptyList()
        if (timedTtml.isNotEmpty()) return DesktopLyricsResult(timedTtml, true, "Unison", timedTtml.any { it.isWordByWord })
        val synced = parseLrc(raw)
        if (synced.isNotEmpty()) return DesktopLyricsResult(synced, true, "Unison")
        val plain = raw.lines().map(String::trim).filter(String::isNotBlank)
            .mapIndexed { index, line -> LyricLine(index * 4000L, line) }
        return plain.takeIf { it.isNotEmpty() }?.let { DesktopLyricsResult(it, false, "Unison") }
    }

    /** Genius is the final plain-text fallback when no synced source is available. */
    private fun fetchGenius(track: Track): DesktopLyricsResult? {
        val bareTitle = cleanTitle(track.title)
            .replace(Regex("""\s*[\[(](?:feat|ft|with)\.?\s[^)\]]*[)\]]""", RegexOption.IGNORE_CASE), "")
            .trim()
        val search = get(
            "https://genius.com/api/search/multi",
            mapOf("q" to "$bareTitle ${track.artist}")
        )?.asObject()?.obj("response")?.array("sections") ?: return null
        val songSection = search.firstOrNull { it.asObject()?.string("type") == "song" }?.asObject()
        val hits = songSection?.array("hits") ?: return null
        for (hit in hits) {
            val result = hit.asObject()?.obj("result") ?: continue
            val title = result.string("title") ?: continue
            val artist = result.string("primary_artist_names")
                ?: result.obj("primary_artist")?.string("name").orEmpty()
            val wantedTitle = key(title)
            val actualTitle = key(track.title)
            val wantedArtist = key(artist)
            val actualArtist = key(track.artist)
            if (actualTitle.isBlank() || wantedTitle.isBlank()) continue
            if (!(wantedTitle == actualTitle || wantedTitle.contains(actualTitle) || actualTitle.contains(wantedTitle))) continue
            if (actualArtist.isNotBlank() && wantedArtist.isNotBlank() &&
                !(wantedArtist.contains(actualArtist) || actualArtist.contains(wantedArtist))
            ) continue
            val url = result.string("url")?.takeIf { it.startsWith("https://genius.com/") } ?: continue
            val html = getRaw(url) ?: continue
            val lyrics = extractGeniusLyrics(html) ?: continue
            val lines = lyrics.lines().map(String::trim).filter(String::isNotBlank)
                .mapIndexed { index, line -> LyricLine(index * 4000L, line) }
            if (lines.isNotEmpty()) return DesktopLyricsResult(lines, false, "Genius")
        }
        return null
    }

    private fun extractGeniusLyrics(html: String): String? {
        val startRegex = Regex("""(?is)<div\b(?=[^>]*data-lyrics-container\s*=\s*["']true["'])[^>]*>""")
        val divTags = Regex("""(?is)</?div\b[^>]*>""")
        val regions = mutableListOf<String>()
        for (opening in startRegex.findAll(html)) {
            var depth = 1
            val after = opening.range.last + 1
            var closingStart = -1
            for (tag in divTags.findAll(html, after)) {
                if (tag.value.startsWith("</", true)) {
                    depth--
                    if (depth == 0) { closingStart = tag.range.first; break }
                } else if (!tag.value.endsWith("/>")) depth++
            }
            if (closingStart >= after) regions += html.substring(after, closingStart)
        }
        if (regions.isEmpty()) return null
        return regions.joinToString("\n")
            .replace(Regex("""(?is)<script\b.*?</script>"""), "")
            .replace(Regex("""(?is)<style\b.*?</style>"""), "")
            .replace(Regex("""(?i)<br\s*/?>"""), "\n")
            .replace(Regex("""(?i)</(?:p|li|div|h[1-6])\s*>"""), "\n")
            .replace(Regex("""<[^>]+>"""), "")
            .let(::decodeEntities)
            .replace('\u00a0', ' ')
            .lines().joinToString("\n") { it.trim() }
            .replace(Regex("""\n{3,}"""), "\n\n")
            .trim()
            .takeIf { it.isNotBlank() }
    }

    private fun fetchLyricsPlus(track: Track): DesktopLyricsResult? {
        val mirrors = listOf(
            "https://lyricsplus.binimum.org",
            "https://lyricsplus.prjktla.workers.dev",
            "https://lyricsplus.prjktla.my.id",
            "https://lyricsplus.atomix.one",
            "https://lyricsplus-seven.vercel.app",
            "https://lyrics-plus-backend.vercel.app"
        )
        val preferred = workingLyricsPlusMirror
        val ordered = if (preferred == null) mirrors else listOf(preferred) + mirrors.filterNot { it == preferred }
        for (mirror in ordered) {
            val params = linkedMapOf("title" to cleanTitle(track.title), "artist" to track.artist)
            if (track.durationMs > 0L) params["duration"] = (track.durationMs / 1000L).toString()
            if (!track.album.isNullOrBlank()) params["album"] = track.album.orEmpty()
            val root = get(mirror + "/v2/lyrics/get", params)?.asObject() ?: continue
            if (root.string("type").equals("None", true)) continue
            val lines = parseLyricsPlus(root)
            if (lines.isNotEmpty()) {
                workingLyricsPlusMirror = mirror
                return DesktopLyricsResult(lines, true, "LyricsPlus", lines.any { it.isWordByWord })
            }
        }
        return null
    }

    private fun parseLyricsPlus(root: JsonObject): List<LyricLine> {
        val rawLines = root.array("lyrics") ?: return emptyList()
        return rawLines.mapNotNull { element ->
            val line = element.asObject() ?: return@mapNotNull null
            val start = line.long("time") ?: return@mapNotNull null
            val duration = line.long("duration")?.coerceAtLeast(0L) ?: 0L
            val syllables = line.array("syllabus") ?: line.array("syllables") ?: emptyList()
            val main = mutableListOf<TimedWord>()
            val background = mutableListOf<TimedWord>()
            syllables.forEach { element ->
                val word = element.asObject() ?: return@forEach
                val text = word.string("text").orEmpty()
                val time = word.long("time") ?: return@forEach
                val length = word.long("duration") ?: 0L
                if (text.isBlank()) return@forEach
                val token = TimedWord(text, time, length)
                if (word.string("isBackground").equals("true", true)) background += token else main += token
            }
            val words = buildWords(main, start + duration)
            val text = words.joinToString("") { it.text }.trim().ifBlank { line.string("text").orEmpty().trim() }
            if (text.isBlank()) return@mapNotNull null
            val backWords = buildWords(background, start + duration, true)
            LyricLine(
                startTimeMs = start.coerceAtLeast(0L),
                content = text,
                isWordByWord = words.isNotEmpty(),
                words = alignWordRanges(words, text),
                backgroundContent = backWords.joinToString("") { it.text }.trim().ifBlank { null },
                backgroundWords = backWords
            )
        }.sortedBy { it.startTimeMs }
    }

    private fun fetchBini(track: Track): DesktopLyricsResult? {
        fun makeQuery(includeDuration: Boolean): String {
            val params = linkedMapOf("track" to cleanTitle(track.title), "artist" to track.artist)
            if (includeDuration && track.durationMs > 0L) {
                params["duration"] = (track.durationMs / 1000L).toString()
            }
            return buildUrl("https://lyrics-api.binimum.org/", params)
        }
        val first = getRaw(makeQuery(true))?.let(::parseObject)?.array("results")
        val results = if (first.isNullOrEmpty()) getRaw(makeQuery(false))?.let(::parseObject)?.array("results") else first
        if (results.isNullOrEmpty()) return null
        val wantedTitle = key(cleanTitle(track.title))
        val candidates = results.filter { element ->
            val obj = element.asObject() ?: return@filter false
            val title = obj.string("track_name")
            val seconds = obj.double("duration")
            durationFits(track.durationMs, seconds) &&
                (title.isNullOrBlank() || key(title) == wantedTitle || key(title).startsWith(wantedTitle))
        }.sortedBy {
            when (it.asObject()?.string("timing_type")) { "word" -> 0; "line" -> 1; else -> 2 }
        }
        for (item in candidates) {
            val url = item.asObject()?.string("lyricsUrl")?.takeIf { it.startsWith("https://") } ?: continue
            val raw = getRaw(url) ?: continue
            val lines = parseTtml(raw)
            if (lines.isNotEmpty()) return DesktopLyricsResult(lines, true, "Bini", lines.any { it.isWordByWord })
        }
        return null
    }

    private fun fetchSyncLrc(track: Track): DesktopLyricsResult? {
        val params = linkedMapOf(
            "track" to cleanTitle(track.title), "artist" to track.artist,
            "type" to "karaoke", "format" to "lrc"
        )
        if (!track.album.isNullOrBlank()) params["album"] = track.album.orEmpty()
        if (track.durationMs > 0L) params["duration"] = (track.durationMs / 1000L).toString()
        val exact = get("https://api.synclrc.dev/lyrics", params)
        exact?.let { parseSyncPayload(it) }?.let { return it }

        val search = get(
            "https://api.synclrc.dev/search",
            linkedMapOf("q" to (cleanTitle(track.title) + " " + track.artist), "limit" to "8")
        ) ?: return null
        val candidates = findArray(search, "results", "tracks", "items", "data") ?: return null
        for (candidate in candidates) {
            parseSyncPayload(candidate)?.let { return it }
            val id = candidate.asObject()?.string("id") ?: continue
            val address = "https://api.synclrc.dev/lyrics/" + encode(id)
            val byId = get(address, linkedMapOf("type" to "karaoke", "format" to "lrc")) ?: continue
            parseSyncPayload(byId)?.let { return it }
        }
        return null
    }

    private fun parseSyncPayload(payload: JsonElement): DesktopLyricsResult? {
        val root = payload.asObject() ?: return null
        val data = root.obj("data") ?: root
        val nested = data.obj("lyrics")
        fun value(name: String): String? = data.string(name) ?: nested?.string(name)
        if (data.bool("instrumental") == true || nested?.bool("instrumental") == true) return null
        val raw = value("karaoke")?.takeIf { it.isNotBlank() }
            ?: value("synced")?.takeIf { it.isNotBlank() }
            ?: value("lyrics")?.takeIf { it.isNotBlank() }
        if (!raw.isNullOrBlank()) {
            val wordLines = parseInlineWordLrc(raw)
            if (wordLines.isNotEmpty()) return DesktopLyricsResult(wordLines, true, "SyncLRC", true)
            val lines = parseLrc(raw)
            if (lines.isNotEmpty()) return DesktopLyricsResult(lines, true, "SyncLRC")
        }
        val plain = value("plain")
        if (!plain.isNullOrBlank()) {
            val lines = plain.lines().map(String::trim).filter(String::isNotBlank)
                .mapIndexed { index, line -> LyricLine(index * 4000L, line) }
            if (lines.isNotEmpty()) return DesktopLyricsResult(lines, false, "SyncLRC")
        }
        return null
    }

    private fun fetchNetEase(track: Track): DesktopLyricsResult? {
        val searchUrl = buildUrl(
            "https://music.163.com/api/search/get",
            linkedMapOf("s" to (cleanTitle(track.title) + " " + track.artist), "type" to "1", "limit" to "10")
        )
        val root = getRaw(searchUrl, mapOf("Referer" to "https://music.163.com/"))?.let(::parseObject) ?: return null
        val songs = root.obj("result")?.array("songs") ?: return null
        val wantedTitle = key(cleanTitle(track.title))
        val wantedArtist = key(track.artist)
        val candidates = songs.mapNotNull { element ->
            val item = element.asObject() ?: return@mapNotNull null
            val title = item.string("name") ?: return@mapNotNull null
            val artistArray = item.array("artists") ?: item.array("ar")
            val artist = artistArray?.mapNotNull { it.asObject()?.string("name") }.orEmpty().joinToString(" ")
            val titleKey = key(title)
            val artistKey = key(artist)
            val titleMatch = titleKey == wantedTitle || titleKey.contains(wantedTitle) || wantedTitle.contains(titleKey)
            val artistMatch = wantedArtist.isBlank() || artistKey.isBlank() ||
                artistKey.contains(wantedArtist) || wantedArtist.contains(artistKey)
            val rawDuration = item.double("duration") ?: item.double("dt") ?: 0.0
            val seconds = if (rawDuration > 10000.0) rawDuration / 1000.0 else rawDuration
            if (titleMatch && artistMatch && durationFits(track.durationMs, seconds)) {
                val id = item.string("id") ?: return@mapNotNull null
                Triple(id, title, artist)
            } else null
        }
        for ((id, _, _) in candidates.take(5)) {
            val lyricUrl = buildUrl(
                "https://music.163.com/api/song/lyric",
                linkedMapOf("id" to id, "lv" to "1", "kv" to "1", "yv" to "1", "tv" to "-1")
            )
            val lyric = getRaw(lyricUrl, mapOf("Referer" to "https://music.163.com/"))
                ?.let(::parseObject) ?: continue
            val yrc = lyric.obj("yrc")?.string("lyric")
            if (!yrc.isNullOrBlank()) {
                val lines = parseYrc(yrc)
                if (lines.isNotEmpty()) return DesktopLyricsResult(lines, true, "NetEase Music", true)
            }
            val lrc = lyric.obj("lrc")?.string("lyric")
            val lines = lrc?.let(::parseLrc).orEmpty()
            if (lines.isNotEmpty()) return DesktopLyricsResult(lines, true, "NetEase Music")
        }
        return null
    }

    private fun fetchLiriQo(track: Track): DesktopLyricsResult? {
        val params = linkedMapOf("title" to cleanTitle(track.title), "artist" to track.artist)
        if (!track.album.isNullOrBlank()) params["album"] = track.album.orEmpty()
        if (track.durationMs > 0L) params["duration"] = (track.durationMs / 1000.0).toString()
        track.remoteId?.takeIf { it.isNotBlank() }?.let { params["v"] = it }
        val root = get("https://api.liriqo-alfarrizi.my.id/v1/lyrics", params)?.asObject() ?: return null
        val candidates = mutableListOf<JsonObject>()
        root.obj("primary")?.let(candidates::add)
        root.array("tracks")?.forEach { it.asObject()?.let(candidates::add) }
        val chosen = candidates.sortedBy { syncRank(it.string("syncLevel")) }
            .firstOrNull { hasLiriQoContent(it, root) } ?: return null
        val lines = chosen.array("timed").orEmpty().mapNotNull { element ->
            val line = element.asObject() ?: return@mapNotNull null
            val text = line.string("text").orEmpty()
            val start = line.long("start") ?: return@mapNotNull null
            val end = line.long("end") ?: (start + 3000L)
            if (text.isBlank()) return@mapNotNull null
            val rawWords = line.array("words")?.mapNotNull { it.asObject() }
                ?: line.string("id")?.let { chosen.obj("words")?.array(it)?.mapNotNull { w -> w.asObject() } }
                ?: emptyList()
            val tokens = rawWords.mapNotNull { word ->
                val wordText = word.string("text").orEmpty()
                val wordStart = word.long("start") ?: return@mapNotNull null
                val wordEnd = word.long("end") ?: return@mapNotNull null
                if (wordText.isBlank() || wordEnd <= wordStart) null else TimedWord(wordText, wordStart, wordEnd - wordStart)
            }
            val words = buildWords(tokens, end)
            LyricLine(start, words.joinToString("") { it.text }.ifBlank { text }, isWordByWord = words.isNotEmpty(), words = alignWordRanges(words, text))
        }
        if (lines.isNotEmpty()) return DesktopLyricsResult(lines, true, "LiriQo", lines.any { it.isWordByWord })
        val plain = chosen.string("plain") ?: chosen.string("lyrics")
        if (!plain.isNullOrBlank()) {
            val plainLines = plain.lines().map(String::trim).filter(String::isNotBlank)
                .mapIndexed { index, line -> LyricLine(index * 4000L, line) }
            if (plainLines.isNotEmpty()) return DesktopLyricsResult(plainLines, false, "LiriQo")
        }
        return null
    }

    private fun fetchLrcLib(track: Track): DesktopLyricsResult? {
        if (track.artist.equals("Unknown artist", true)) return null
        val root = get(
            "https://lrclib.net/api/search",
            linkedMapOf("track_name" to track.title, "artist_name" to track.artist)
        )?.asArray() ?: return null
        val wantedTitle = normalize(track.title)
        val wantedArtist = normalize(track.artist)
        val item = root.asSequence().mapNotNull { it.asObject() }.firstOrNull {
            normalize(it.string("trackName").orEmpty()) == wantedTitle &&
                normalize(it.string("artistName").orEmpty()) == wantedArtist
        } ?: return null
        val synced = item.string("syncedLyrics").orEmpty().trim()
        if (synced.isNotBlank()) {
            val lines = parseLrc(synced)
            if (lines.isNotEmpty()) return DesktopLyricsResult(lines, true, "LRCLIB")
        }
        val plain = item.string("plainLyrics").orEmpty().trim()
        if (plain.isNotBlank()) {
            val lines = plain.lines().map(String::trim).filter(String::isNotBlank)
                .mapIndexed { index, line -> LyricLine(index * 4000L, line) }
            if (lines.isNotEmpty()) return DesktopLyricsResult(lines, false, "LRCLIB")
        }
        return null
    }

    private fun parseTtml(raw: String): List<LyricLine> {
        if (!raw.contains("<tt", true) && !raw.contains("<p", true)) return emptyList()
        return runCatching {
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                setFeature("http://xml.org/sax/features/external-general-entities", false)
                setFeature("http://xml.org/sax/features/external-parameter-entities", false)
                setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
                isXIncludeAware = false
                setExpandEntityReferences(false)
            }
            val doc = factory.newDocumentBuilder().parse(raw.byteInputStream(Charsets.UTF_8))
            val ns = doc.getElementsByTagNameNS("*", "p")
            val nodes = if (ns.length > 0) ns else doc.getElementsByTagName("p")
            (0 until nodes.length).mapNotNull { index ->
                val paragraph = nodes.item(index) as? Element ?: return@mapNotNull null
                val start = parseTime(paragraph.getAttribute("begin")) ?: return@mapNotNull null
                val end = parseTime(paragraph.getAttribute("end")) ?: (start + 4000L)
                val text = paragraph.textContent.orEmpty().replace(Regex("\\s+"), " ").trim()
                if (text.isBlank()) return@mapNotNull null
                val spans = paragraph.getElementsByTagNameNS("*", "span")
                val tokens = mutableListOf<TimedWord>()
                for (i in 0 until spans.length) {
                    val span = spans.item(i) as? Element ?: continue
                    val wordText = span.textContent.orEmpty()
                    val wordStart = parseTime(span.getAttribute("begin")) ?: continue
                    val wordEnd = parseTime(span.getAttribute("end")) ?: continue
                    if (wordText.isNotBlank() && wordEnd > wordStart) tokens += TimedWord(wordText, wordStart, wordEnd - wordStart)
                }
                val words = buildWords(tokens, end)
                LyricLine(start, text, isWordByWord = words.isNotEmpty(), words = alignWordRanges(words, text))
            }.sortedBy { it.startTimeMs }
        }.getOrDefault(emptyList())
    }

    fun parseLrc(raw: String): List<LyricLine> {
        val timestamp = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]""")
        return raw.lineSequence().flatMap { rawLine ->
            val tags = timestamp.findAll(rawLine).toList()
            val content = rawLine.replace(timestamp, "").trim()
            if (tags.isEmpty() || content.isBlank()) emptySequence()
            else tags.asSequence().mapNotNull { tag ->
                val minute = tag.groupValues[1].toLongOrNull() ?: return@mapNotNull null
                val second = tag.groupValues[2].toLongOrNull() ?: return@mapNotNull null
                if (second !in 0L..59L) return@mapNotNull null
                LyricLine(minute * 60_000L + second * 1000L + fractionMs(tag.groupValues[3]), content)
            }
        }.sortedBy { it.startTimeMs }.toList()
    }

    private fun parseInlineWordLrc(raw: String): List<LyricLine> {
        val lines = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?](.*)""")
        val marker = Regex("""<(\d{1,3}):(\d{2})[.:](\d{1,3})>""")
        return raw.lineSequence().mapNotNull { line ->
            val header = lines.find(line) ?: return@mapNotNull null
            val lineStart = header.groupValues[1].toLong() * 60_000L +
                header.groupValues[2].toLong() * 1000L + fractionMs(header.groupValues[3])
            val content = header.groupValues[4]
            val markers = marker.findAll(content).toList()
            if (markers.isEmpty()) return@mapNotNull null
            val tokens = markers.mapIndexedNotNull { index, tag ->
                val start = tag.groupValues[1].toLong() * 60_000L +
                    tag.groupValues[2].toLong() * 1000L + fractionMs(tag.groupValues[3])
                val endIndex = markers.getOrNull(index + 1)?.range?.first ?: content.length
                val text = content.substring(tag.range.last + 1, endIndex)
                if (text.isBlank()) null else TimedWord(text, start, 300L)
            }
            val words = buildWords(tokens, lineStart + 5000L)
            val text = words.joinToString("") { it.text }.trim()
            if (words.isEmpty() || text.isBlank()) null
            else LyricLine(lineStart, text, isWordByWord = true, words = alignWordRanges(words, text))
        }.sortedBy { it.startTimeMs }.toList()
    }

    private fun parseYrc(raw: String): List<LyricLine> {
        val header = Regex("""^\[(\d+),(\d+)](.*)$""")
        val marker = Regex("""\((\d+),(\d+),-?\d+\)([^()]*)""")
        return raw.lineSequence().mapNotNull { line ->
            val head = header.find(line) ?: return@mapNotNull null
            val start = head.groupValues[1].toLongOrNull() ?: return@mapNotNull null
            val duration = head.groupValues[2].toLongOrNull() ?: 0L
            val tokens = marker.findAll(head.groupValues[3]).mapNotNull { match ->
                val wordStart = match.groupValues[1].toLongOrNull() ?: return@mapNotNull null
                val wordDuration = match.groupValues[2].toLongOrNull() ?: 0L
                val wordText = match.groupValues[3]
                if (wordText.isBlank()) null else TimedWord(wordText, wordStart, wordDuration)
            }.toList()
            val words = buildWords(tokens, start + duration)
            val text = words.joinToString("") { it.text }.trim()
            if (words.isEmpty() || text.isBlank()) null
            else LyricLine(start, text, isWordByWord = true, words = alignWordRanges(words, text))
        }.sortedBy { it.startTimeMs }.toList()
    }

    private data class TimedWord(val text: String, val start: Long, val duration: Long)

    private fun buildWords(tokens: List<TimedWord>, fallbackEnd: Long, isBackground: Boolean = false): List<LyricWord> {
        var cursor = 0
        return tokens.mapNotNull { token ->
            val text = decodeEntities(token.text)
            if (text.isEmpty()) return@mapNotNull null
            val from = cursor
            cursor += text.length
            val inferred = (fallbackEnd - token.start).coerceAtLeast(80L)
            LyricWord(
                text, token.start.coerceAtLeast(0L),
                (token.duration.takeIf { it > 0L } ?: inferred).coerceAtLeast(50L),
                from..(cursor - 1), isBackground
            )
        }
    }

    private fun alignWordRanges(words: List<LyricWord>, fullText: String): List<LyricWord> {
        var cursor = 0
        return words.map { word ->
            val at = fullText.indexOf(word.text, cursor).takeIf { it >= 0 } ?: cursor.coerceAtMost(fullText.length)
            val end = (at + word.text.length - 1).coerceAtLeast(at)
            cursor = (end + 1).coerceAtMost(fullText.length)
            word.copy(charRange = at..end)
        }
    }

    private fun decodeEntities(value: String): String =
        value.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&apos;", "'").replace("&#39;", "'")

    private fun get(base: String, params: Map<String, String>): JsonElement? =
        getRaw(buildUrl(base, params))?.let(::parseElement)

    private fun getRaw(address: String, headers: Map<String, String> = emptyMap()): String? = runCatching {
        val builder = HttpRequest.newBuilder(URI.create(address))
            .timeout(Duration.ofSeconds(9))
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json, text/plain, application/xml, */*")
            .GET()
        headers.forEach { (name, value) -> builder.header(name, value) }
        val response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
        if (response.statusCode() !in 200..299 || response.body().length > MAX_RESPONSE_CHARS) null
        else response.body()
    }.getOrNull()

    private fun buildUrl(base: String, params: Map<String, String>): String =
        base + "?" + params.entries.joinToString("&") { encode(it.key) + "=" + encode(it.value) }

    private fun encode(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20")

    private fun parseElement(raw: String): JsonElement? = runCatching { JsonParser.parseString(raw) }.getOrNull()
    private fun parseObject(raw: String): JsonObject? = parseElement(raw)?.asObject()

    private fun findArray(element: JsonElement, vararg keys: String): List<JsonElement>? {
        val root = element.asObject() ?: return element.asArray()?.toList()
        for (name in keys) root.array(name)?.let { return it }
        root.obj("data")?.let { nested -> for (name in keys) nested.array(name)?.let { return it } }
        return null
    }

    private fun hasLiriQoContent(candidate: JsonObject, root: JsonObject): Boolean =
        candidate.array("timed")?.any { it.asObject()?.string("text").orEmpty().isNotBlank() } == true ||
            candidate.string("plain").orEmpty().isNotBlank() ||
            root.obj("primary")?.string("plain").orEmpty().isNotBlank()

    private fun syncRank(value: String?): Int = when (value?.lowercase(Locale.ROOT)) {
        "syllable", "character", "word" -> 0
        "line" -> 1
        "plain" -> 2
        else -> 3
    }

    private fun parseTime(value: String?): Long? {
        val raw = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (raw.endsWith("ms")) return raw.removeSuffix("ms").toLongOrNull()
        if (raw.endsWith("s")) return raw.removeSuffix("s").toDoubleOrNull()?.let { (it * 1000.0).toLong() }
        val parts = raw.split(":")
        return runCatching {
            when (parts.size) {
                2 -> parts[0].toLong() * 60_000L + (parts[1].toDouble() * 1000.0).toLong()
                3 -> parts[0].toLong() * 3_600_000L + parts[1].toLong() * 60_000L +
                    (parts[2].toDouble() * 1000.0).toLong()
                else -> null
            }
        }.getOrNull()
    }

    private fun fractionMs(value: String): Long = when (value.length) {
        1 -> (value.toLongOrNull() ?: 0L) * 100L
        2 -> (value.toLongOrNull() ?: 0L) * 10L
        3 -> value.toLongOrNull() ?: 0L
        else -> 0L
    }

    private fun cleanTitle(value: String): String =
        value.replace(
            Regex("""\s*[\[(](?:official|lyrics?|audio|video|visualizer|music video|mv|hd|4k|explicit)[^\])]*[\])]""", RegexOption.IGNORE_CASE),
            ""
        ).replace(Regex("""\s*-\s*(?:official|lyrics?).*$""", RegexOption.IGNORE_CASE), "").trim()

    private fun key(value: String): String =
        Normalizer.normalize(cleanTitle(value).lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace(Regex("[^\\p{L}\\p{N}]"), "")

    private fun normalize(value: String): String =
        key(value).replace(Regex("\\s+"), " ").trim()

    private fun durationFits(durationMs: Long, seconds: Double?): Boolean =
        durationMs <= 0L || seconds == null || seconds <= 0.0 ||
            abs(durationMs / 1000.0 - seconds) <= 8.0

    private fun JsonElement?.asObject(): JsonObject? =
        runCatching { this?.takeIf { it.isJsonObject }?.asJsonObject }.getOrNull()
    private fun JsonElement?.asArray(): JsonArray? =
        runCatching { this?.takeIf { it.isJsonArray }?.asJsonArray }.getOrNull()
    private fun JsonObject.obj(name: String): JsonObject? = get(name).asObject()
    private fun JsonObject.array(name: String): List<JsonElement>? = get(name).asArray()?.toList()
    private fun JsonObject.string(name: String): String? =
        runCatching { get(name)?.takeIf { !it.isJsonNull }?.asString?.trim()?.takeIf { it.isNotEmpty() } }.getOrNull()
    private fun JsonObject.long(name: String): Long? =
        runCatching { get(name)?.takeIf { !it.isJsonNull }?.asLong }.getOrNull()
    private fun JsonObject.double(name: String): Double? =
        runCatching { get(name)?.takeIf { !it.isJsonNull }?.asDouble }.getOrNull()
    private fun JsonObject.bool(name: String): Boolean? =
        runCatching { get(name)?.takeIf { !it.isJsonNull }?.asBoolean }.getOrNull()
}


/**
 * Small Windows/JVM implementation of the Android InnerTube lyrics route.
 * It only calls the public YouTube Music WEB_REMIX next/browse endpoints and
 * does not depend on Android Context, OkHttp, coroutines, or Media3.
 */
data class DesktopExploreLink(
    val title: String,
    val subtitle: String,
    val browseId: String,
    val params: String? = null,
    val thumbnailUrl: String? = null
)

data class DesktopExploreCategory(
    val title: String,
    val browseId: String,
    val params: String? = null
)

data class DesktopExploreSection(
    val title: String,
    val tracks: List<OnlineTrack>,
    val browseId: String? = null,
    val params: String? = null,
    val continuationToken: String? = null,
    val links: List<DesktopExploreLink> = emptyList()
)

data class DesktopExplorePage(
    val title: String? = null,
    val description: String? = null,
    val thumbnailUrl: String? = null,
    val sections: List<DesktopExploreSection> = emptyList(),
    val continuationToken: String? = null,
    val categories: List<DesktopExploreCategory> = emptyList()
)

internal class DesktopInnerTubeService {
    companion object {
        private const val BASE_URL = "https://music.youtube.com/youtubei/v1"
        private const val API_KEY = "AIzaSyAO_JVGg4tq4r2T5Co2t8G3oG1d1dQ"
        private const val DEFAULT_CLIENT_VERSION = "1.20260707.12.00"
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        private const val MAX_RESPONSE_CHARS = 2_000_000
    }

    private val http = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()

    @Volatile private var clientVersion = DEFAULT_CLIENT_VERSION
    @Volatile private var visitorData: String? = null
    @Volatile private var identityUpdatedAtMs = 0L

    fun fetchLyrics(videoId: String): String? = runCatching {
        require(videoId.matches(Regex("[A-Za-z0-9_-]{11}"))) { "Invalid YouTube video ID." }
        refreshIdentity()
        val next = post("next", JsonObject().apply {
            add("context", webRemixContext())
            addProperty("videoId", videoId)
        }) ?: return null
        val tabs = next.path(
            "contents", "singleColumnMusicWatchNextResultsRenderer",
            "tabbedRenderer", "watchNextTabbedResultsRenderer", "tabs"
        )?.asJsonArray ?: return null

        val browseId = tabs.asSequence().mapNotNull { tab ->
            runCatching {
                tab.asJsonObject.getAsJsonObject("tabRenderer")
                    .getAsJsonObject("endpoint")
                    .getAsJsonObject("browseEndpoint")
                    .get("browseId")?.asString
            }.getOrNull()
        }.firstOrNull { it.startsWith("MPLYt") } ?: return null

        val lyrics = post("browse", JsonObject().apply {
            add("context", webRemixContext())
            addProperty("browseId", browseId)
        }) ?: return null

        val section = lyrics.path("contents", "sectionListRenderer", "contents")
            ?.asJsonArray?.firstOrNull()?.asJsonObject
            ?.getAsJsonObject("musicDescriptionShelfRenderer") ?: return null
        val description = section.getAsJsonObject("description") ?: return null
        val runs = description.getAsJsonArray("runs")
        val text = if (runs != null) {
            runs.joinToString("") { run ->
                run.takeIf { it.isJsonObject }?.asJsonObject?.get("text")
                    ?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
            }
        } else {
            description.get("simpleText")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
        }
        text.takeIf { it.isNotBlank() }
    }.getOrNull()

    fun homeSections(): List<DesktopExploreSection> = homePage().sections

    fun homePage(): DesktopExplorePage = requestBrowsePage(browseId = "FEmusic_home")

    fun homeContinuation(continuationToken: String): DesktopExplorePage {
        require(continuationToken.isNotBlank()) { "The Explore continuation token is empty." }
        return requestBrowsePage(continuationToken = continuationToken)
    }

    fun browsePage(browseId: String, params: String? = null): DesktopExplorePage {
        require(browseId.isNotBlank() && browseId.length <= 500) {
            "The YouTube Music browse destination is invalid."
        }
        return requestBrowsePage(browseId = browseId, params = params)
    }

    private fun requestBrowsePage(
        browseId: String? = null,
        params: String? = null,
        continuationToken: String? = null
    ): DesktopExplorePage {
        refreshIdentity()
        val body = JsonObject().apply {
            add("context", webRemixContext())
            if (!continuationToken.isNullOrBlank()) {
                addProperty("continuation", continuationToken)
            } else {
                addProperty("browseId", browseId ?: "FEmusic_home")
                params?.takeIf { it.isNotBlank() }?.let { addProperty("params", it) }
            }
        }
        val root = post("browse", body) ?: return DesktopExplorePage()
        return parseExplorePage(root, browseId?.let { if (it == "FEmusic_home") "Recommended for you" else null })
    }

    internal fun parseExplorePage(root: JsonObject, fallbackTitle: String? = null): DesktopExplorePage {
        val sections = mutableListOf<DesktopExploreSection>()
        val seenTitles = HashSet<String>()

        fun visit(node: JsonElement, depth: Int) {
            if (depth > 22) return
            if (node.isJsonArray) {
                node.asJsonArray.forEach { visit(it, depth + 1) }
                return
            }
            if (!node.isJsonObject) return

            val wrapper = node.asJsonObject
            val shelfKeys = listOf(
                "musicShelfRenderer",
                "musicCarouselShelfRenderer",
                "musicImmersiveCarouselShelfRenderer",
                "musicPlaylistShelfRenderer",
                "musicCardShelfRenderer",
                "gridRenderer"
            )
            shelfKeys.forEach { rendererKey ->
                val shelf = wrapper.get(rendererKey)?.takeIf { it.isJsonObject }?.asJsonObject
                    ?: return@forEach
                val title = firstText(
                    shelf.get("title"),
                    shelf.path("header", "musicCarouselShelfBasicHeaderRenderer", "title"),
                    shelf.path("header", "musicImmersiveCarouselShelfBasicHeaderRenderer", "title"),
                    shelf.path("header", "musicShelfHeaderRenderer", "title"),
                    shelf.path("header", "musicPlaylistShelfHeaderRenderer", "title"),
                    shelf.path("header", "musicCardShelfHeaderBasicRenderer", "title"),
                    shelf.path("header", "gridHeaderRenderer", "title")
                ).orEmpty().trim()
                val contents = shelf.get("contents") ?: shelf.get("items")
                val tracks = collectTracks(contents).distinctBy { it.id }.take(50)
                val links = collectBrowseLinks(contents)
                val browseEndpoint =
                    shelf.path("header", "musicCarouselShelfBasicHeaderRenderer", "moreContentButton", "buttonRenderer", "navigationEndpoint", "browseEndpoint")
                        ?: shelf.path("header", "musicShelfHeaderRenderer", "moreContentButton", "buttonRenderer", "navigationEndpoint", "browseEndpoint")
                        ?: shelf.path("header", "musicPlaylistShelfHeaderRenderer", "moreContentButton", "buttonRenderer", "navigationEndpoint", "browseEndpoint")
                val endpoint = browseEndpoint?.takeIf { it.isJsonObject }?.asJsonObject
                val browseId = endpoint?.get("browseId")?.takeIf { it.isJsonPrimitive }?.asString
                val browseParams = endpoint?.get("params")?.takeIf { it.isJsonPrimitive }?.asString
                val token = shelfContinuation(shelf)
                val key = title.lowercase(Locale.ROOT)
                if (key.isNotBlank() && (tracks.isNotEmpty() || links.isNotEmpty()) && seenTitles.add(key)) {
                    sections += DesktopExploreSection(
                        title = title,
                        tracks = tracks,
                        browseId = browseId,
                        params = browseParams,
                        continuationToken = token,
                        links = links
                    )
                }
            }
            wrapper.entrySet().forEach { (_, child) -> visit(child, depth + 1) }
        }
        visit(root, 0)

        val categories = mutableListOf<DesktopExploreCategory>()
        findObjects(root, "chipCloudRenderer").forEach { renderer ->
            renderer.get("chips")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { chip ->
                val item = chip.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                val chipRenderer = item.get("chipCloudChipRenderer")?.takeIf { it.isJsonObject }?.asJsonObject
                    ?: item
                val title = firstText(chipRenderer.get("text")).orEmpty().trim()
                val endpoint =
                    chipRenderer.path("navigationEndpoint", "browseEndpoint")
                        ?: chipRenderer.path("onSelectCommand", "browseEndpoint")
                val endpointObject = endpoint?.takeIf { it.isJsonObject }?.asJsonObject
                val id = endpointObject?.get("browseId")?.takeIf { it.isJsonPrimitive }?.asString
                if (title.isNotBlank() && !id.isNullOrBlank()) {
                    categories += DesktopExploreCategory(
                        title = title,
                        browseId = id,
                        params = endpointObject?.get("params")?.takeIf { it.isJsonPrimitive }?.asString
                    )
                }
            }
        }
        findObjects(root, "musicNavigationButtonRenderer").forEach { renderer ->
            val title = firstText(renderer.get("buttonText"), renderer.get("title")).orEmpty().trim()
            val endpoint = renderer.path("clickCommand", "browseEndpoint")
                ?: renderer.path("navigationEndpoint", "browseEndpoint")
            val endpointObject = endpoint?.takeIf { it.isJsonObject }?.asJsonObject
            val id = endpointObject?.get("browseId")?.takeIf { it.isJsonPrimitive }?.asString
            if (title.isNotBlank() && !id.isNullOrBlank()) {
                categories += DesktopExploreCategory(
                    title = title,
                    browseId = id,
                    params = endpointObject?.get("params")?.takeIf { it.isJsonPrimitive }?.asString
                )
            }
        }

        val header = findFirstObject(root, "musicResponsiveHeaderRenderer")
            ?: findFirstObject(root, "musicImmersiveHeaderRenderer")
            ?: findFirstObject(root, "musicVisualHeaderRenderer")
            ?: findFirstObject(root, "musicHeaderRenderer")
        val title = firstText(header?.get("title"))?.takeIf { it.isNotBlank() } ?: fallbackTitle
        val description = firstText(
            header?.get("description"),
            header?.get("descriptionText"),
            header?.get("subtitle")
        )
        val thumbnail = header?.let { findThumbnail(it) }
        val nextToken = firstContinuation(root)
        if (sections.isEmpty()) {
            val tracks = collectTracks(root).distinctBy { it.id }.take(50)
            if (tracks.isNotEmpty()) {
                sections += DesktopExploreSection(title ?: "Songs", tracks)
            }
        }
        return DesktopExplorePage(
            title = title,
            description = description,
            thumbnailUrl = thumbnail,
            sections = sections.take(30),
            continuationToken = nextToken,
            categories = categories.distinctBy { it.browseId + "|" + it.params.orEmpty() }
        )
    }

    private fun collectBrowseLinks(element: JsonElement?): List<DesktopExploreLink> {
        if (element == null || element.isJsonNull) return emptyList()
        val output = LinkedHashMap<String, DesktopExploreLink>()
        fun visit(node: JsonElement, depth: Int) {
            if (depth > 18) return
            if (node.isJsonArray) {
                node.asJsonArray.forEach { visit(it, depth + 1) }
                return
            }
            if (!node.isJsonObject) return
            val wrapper = node.asJsonObject
            val renderer = wrapper.get("musicTwoRowItemRenderer")?.takeIf { it.isJsonObject }?.asJsonObject
            if (renderer != null) {
                val endpoint =
                    renderer.path("navigationEndpoint", "browseEndpoint")
                        ?: renderer.path("navigationEndpoint", "commandExecutorCommand", "commands", "0", "browseEndpoint")
                val endpointObject = endpoint?.takeIf { it.isJsonObject }?.asJsonObject
                val id = endpointObject?.get("browseId")?.takeIf { it.isJsonPrimitive }?.asString
                val title = firstText(renderer.get("title")).orEmpty().trim()
                if (!id.isNullOrBlank() && title.isNotBlank()) {
                    output.putIfAbsent(
                        id,
                        DesktopExploreLink(
                            title = title.take(300),
                            subtitle = firstText(renderer.get("subtitle")).orEmpty().take(500),
                            browseId = id,
                            params = endpointObject?.get("params")?.takeIf { it.isJsonPrimitive }?.asString,
                            thumbnailUrl = findThumbnail(renderer)
                        )
                    )
                }
            }
            wrapper.entrySet().forEach { (_, child) -> visit(child, depth + 1) }
        }
        visit(element, 0)
        return output.values.toList()
    }

    private fun shelfContinuation(shelf: JsonObject): String? {
        val continuations = shelf.getAsJsonArray("continuations")
        val direct = continuations?.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
            ?.getAsJsonObject("nextContinuationData")?.get("continuation")
            ?.takeIf { it.isJsonPrimitive }?.asString
        if (!direct.isNullOrBlank()) return direct
        return findObjects(shelf, "continuationItemRenderer").firstNotNullOfOrNull { renderer ->
            renderer.path("continuationEndpoint", "continuationCommand", "token")
                ?.takeIf { it.isJsonPrimitive }?.asString
        }
    }

    private fun firstContinuation(root: JsonObject): String? {
        val rendererTypes = listOf(
            "sectionListRenderer", "sectionListContinuation",
            "musicCarouselShelfRenderer", "musicShelfRenderer",
            "musicPlaylistShelfRenderer", "gridRenderer"
        )
        rendererTypes.forEach { type ->
            findObjects(root, type).forEach { renderer ->
                val token = renderer.getAsJsonArray("continuations")
                    ?.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
                    ?.getAsJsonObject("nextContinuationData")?.get("continuation")
                    ?.takeIf { it.isJsonPrimitive }?.asString
                if (!token.isNullOrBlank()) return token
            }
        }
        return findObjects(root, "continuationItemRenderer").firstNotNullOfOrNull { renderer ->
            renderer.path("continuationEndpoint", "continuationCommand", "token")
                ?.takeIf { it.isJsonPrimitive }?.asString
        }
    }

    private fun findObjects(root: JsonElement, wanted: String): List<JsonObject> {
        val result = mutableListOf<JsonObject>()
        fun visit(node: JsonElement, depth: Int) {
            if (depth > 24) return
            if (node.isJsonArray) {
                node.asJsonArray.forEach { visit(it, depth + 1) }
            } else if (node.isJsonObject) {
                val wrapper = node.asJsonObject
                wrapper.get(wanted)?.takeIf { it.isJsonObject }?.asJsonObject?.let(result::add)
                wrapper.entrySet().forEach { (_, child) -> visit(child, depth + 1) }
            }
        }
        visit(root, 0)
        return result
    }

    private fun findFirstObject(root: JsonObject, wanted: String): JsonObject? =
        findObjects(root, wanted).firstOrNull()

    fun searchSongs(query: String, limit: Int = 30): List<OnlineTrack> {
        val clean = query.trim()
        if (clean.isEmpty()) return emptyList()
        refreshIdentity()
        val root = post("search", JsonObject().apply {
            add("context", webRemixContext())
            addProperty("query", clean)
        }) ?: return emptyList()
        return collectTracks(root).distinctBy { it.id }.take(limit.coerceIn(1, 100))
    }

    private fun collectTracks(element: JsonElement?): List<OnlineTrack> {
        if (element == null || element.isJsonNull) return emptyList()
        val found = LinkedHashMap<String, OnlineTrack>()
        fun walk(node: JsonElement, depth: Int) {
            if (depth > 20) return
            if (node.isJsonArray) {
                node.asJsonArray.forEach { walk(it, depth + 1) }
                return
            }
            if (!node.isJsonObject) return
            val obj = node.asJsonObject
            val responsive = obj.get("musicResponsiveListItemRenderer")
                ?.takeIf { it.isJsonObject }?.asJsonObject
            val twoRow = obj.get("musicTwoRowItemRenderer")
                ?.takeIf { it.isJsonObject }?.asJsonObject
            val item = responsive?.let(::parseResponsiveTrack) ?: twoRow?.let(::parseTwoRowTrack)
            if (item != null) {
                found.putIfAbsent(item.id, item)
                return
            }
            obj.entrySet().forEach { (_, child) -> walk(child, depth + 1) }
        }
        walk(element, 0)
        return found.values.toList()
    }

    private fun parseResponsiveTrack(renderer: JsonObject): OnlineTrack? {
        val videoId = findString(renderer, "videoId")
            ?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{11}")) } ?: return null
        val columns = renderer.getAsJsonArray("flexColumns")
        val firstColumn = columns?.takeIf { it.size() > 0 }?.get(0)
        val title = firstColumn?.let {
            firstText(it.asJsonObject.path("musicResponsiveListItemFlexColumnRenderer", "text"))
        }.orEmpty().trim()
        if (title.isBlank()) return null
        val artist = columns?.drop(1)?.mapNotNull { column ->
            firstText(column.asJsonObject.path("musicResponsiveListItemFlexColumnRenderer", "text"))
        }?.filter { it.isNotBlank() }?.joinToString(" · ")?.take(500).orEmpty()
            .ifBlank { "Unknown artist" }
        val durationText = findDuration(renderer)
        return OnlineTrack(
            id = videoId, title = title.take(500), artist = artist,
            url = "https://www.youtube.com/watch?v=" + videoId,
            durationMs = parseDurationMs(durationText), thumbnailUrl = findThumbnail(renderer)
        )
    }

    private fun parseTwoRowTrack(renderer: JsonObject): OnlineTrack? {
        val videoId = findString(renderer, "videoId")
            ?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{11}")) } ?: return null
        val title = firstText(renderer.get("title")).orEmpty().trim()
        if (title.isBlank()) return null
        val artist = firstText(renderer.get("subtitle")).orEmpty().trim().ifBlank { "Unknown artist" }
        return OnlineTrack(
            id = videoId, title = title.take(500), artist = artist.take(500),
            url = "https://www.youtube.com/watch?v=" + videoId,
            durationMs = 0L, thumbnailUrl = findThumbnail(renderer)
        )
    }

    private fun firstText(vararg candidates: JsonElement?): String? =
        candidates.firstNotNullOfOrNull { element ->
            when {
                element == null || element.isJsonNull -> null
                element.isJsonPrimitive -> element.asString
                element.isJsonObject -> {
                    val obj = element.asJsonObject
                    obj.get("simpleText")?.takeIf { it.isJsonPrimitive }?.asString
                        ?: obj.getAsJsonArray("runs")?.joinToString("") { run ->
                            run.takeIf { it.isJsonObject }?.asJsonObject?.get("text")
                                ?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                        }?.takeIf { it.isNotBlank() }
                }
                else -> null
            }
        }

    private fun findString(element: JsonElement?, wantedKey: String, depth: Int = 0): String? {
        if (element == null || depth > 18) return null
        if (element.isJsonObject) {
            val obj = element.asJsonObject
            obj.get(wantedKey)?.takeIf { it.isJsonPrimitive }?.asString
                ?.takeIf { it.isNotBlank() }?.let { return it }
            obj.entrySet().forEach { (_, child) ->
                findString(child, wantedKey, depth + 1)?.let { return it }
            }
        } else if (element.isJsonArray) {
            element.asJsonArray.forEach { child ->
                findString(child, wantedKey, depth + 1)?.let { return it }
            }
        }
        return null
    }

    private fun findDuration(element: JsonElement?, depth: Int = 0): String? {
        if (element == null || depth > 18) return null
        if (element.isJsonPrimitive && element.asJsonPrimitive.isString) {
            val value = element.asString.trim()
            if (value.matches(Regex("\\d{1,3}:\\d{2}(?::\\d{2})?"))) return value
        } else if (element.isJsonObject) {
            val obj = element.asJsonObject
            obj.entrySet().forEach { (_, child) ->
                findDuration(child, depth + 1)?.let { return it }
            }
        } else if (element.isJsonArray) {
            element.asJsonArray.forEach { child ->
                findDuration(child, depth + 1)?.let { return it }
            }
        }
        return null
    }

    private fun findThumbnail(element: JsonElement?, depth: Int = 0): String? {
        if (element == null || depth > 18) return null
        if (element.isJsonObject) {
            val obj = element.asJsonObject
            obj.getAsJsonArray("thumbnails")?.lastOrNull()?.asJsonObject?.get("url")
                ?.takeIf { it.isJsonPrimitive }?.asString
                ?.takeIf { it.startsWith("https://") }?.let { return it }
            obj.entrySet().forEach { (_, child) ->
                findThumbnail(child, depth + 1)?.let { return it }
            }
        } else if (element.isJsonArray) {
            element.asJsonArray.forEach { child ->
                findThumbnail(child, depth + 1)?.let { return it }
            }
        }
        return null
    }

    private fun parseDurationMs(raw: String?): Long {
        val parts = raw?.split(":")?.mapNotNull { it.toLongOrNull() } ?: return 0L
        if (parts.isEmpty()) return 0L
        val seconds = when (parts.size) {
            2 -> parts[0] * 60L + parts[1]
            3 -> parts[0] * 3600L + parts[1] * 60L + parts[2]
            else -> return 0L
        }
        return seconds.coerceAtLeast(0L) * 1000L
    }

    @Synchronized
    private fun refreshIdentity() {
        if (System.currentTimeMillis() - identityUpdatedAtMs < 12L * 60L * 60L * 1000L) return
        runCatching {
            val request = HttpRequest.newBuilder(URI.create("https://music.youtube.com/"))
                .timeout(Duration.ofSeconds(12))
                .header("User-Agent", USER_AGENT)
                .header("Accept-Language", Locale.getDefault().language + ",en;q=0.9")
                .GET()
                .build()
            val response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
            if (response.statusCode() !in 200..299) return
            val html = response.body().take(MAX_RESPONSE_CHARS * 4)
            Regex("\"INNERTUBE_CLIENT_VERSION\"\\s*:\\s*\"([^\"]+)\"")
                .find(html)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }?.let { clientVersion = it }
            Regex("\"VISITOR_DATA\"\\s*:\\s*\"([^\"]+)\"")
                .find(html)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }?.let { visitorData = it }
            identityUpdatedAtMs = System.currentTimeMillis()
        }
    }

    private fun webRemixContext(): JsonObject {
        val client = JsonObject().apply {
            addProperty("clientName", "WEB_REMIX")
            addProperty("clientVersion", clientVersion)
            addProperty("platform", "DESKTOP")
            addProperty("userAgent", USER_AGENT)
            addProperty("hl", Locale.getDefault().language)
            addProperty("gl", Locale.getDefault().country.ifBlank { "US" })
            visitorData?.let { addProperty("visitorData", it) }
        }
        return JsonObject().apply { add("client", client) }
    }

    private fun post(endpoint: String, body: JsonObject): JsonObject? {
        val request = HttpRequest.newBuilder(
            URI.create(BASE_URL + "/" + endpoint + "?key=" + API_KEY + "&prettyPrint=false")
        )
            .timeout(Duration.ofSeconds(20))
            .header("Content-Type", "application/json; charset=UTF-8")
            .header("Accept-Language", Locale.getDefault().language + ",en;q=0.9")
            .header("User-Agent", USER_AGENT)
            .header("Origin", "https://music.youtube.com")
            .header("Referer", "https://music.youtube.com/")
            .header("X-Origin", "https://music.youtube.com")
            .header("X-Goog-Api-Format-Version", "1")
            .header("X-YouTube-Client-Name", "67")
            .header("X-YouTube-Client-Version", clientVersion)
            .apply { visitorData?.takeIf { it.isNotBlank() }?.let { header("X-Goog-Visitor-Id", it) } }
            .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
            .build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
        if (response.statusCode() !in 200..299) return null
        val raw = response.body()
        if (raw.length > MAX_RESPONSE_CHARS) return null
        return runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull()
    }

    private fun JsonObject.path(vararg keys: String): JsonElement? {
        var current: JsonElement = this
        for (key in keys) {
            if (!current.isJsonObject) return null
            current = current.asJsonObject.get(key) ?: return null
            if (current.isJsonNull) return null
        }
        return current
    }
}
