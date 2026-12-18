package com.dsann.quantune.windows

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Duration
import java.util.Locale

/**
 * Authenticated YouTube Music playlist writes for the Windows account session.
 * Cookies are read only from DPAPI-protected DesktopAccountSession memory and
 * are never persisted or logged by this service.
 */
data class DesktopYouTubePlaylistOption(
    val id: String,
    val title: String,
    val thumbnailUrl: String? = null,
    val songCount: String? = null
)

/** A saved YouTube Music collection that can be opened in the browse-detail view. */
data class DesktopYouTubeLibraryCollection(
    val browseId: String,
    val title: String,
    val thumbnailUrl: String? = null,
    val subtitle: String = "",
    val kind: String,
    val isCircle: Boolean = false
)

/** A YouTube Music song returned by the account's Liked Songs playlist. */
data class DesktopYouTubeLibraryTrack(
    val videoId: String,
    val title: String,
    val artist: String,
    val durationMs: Long = 0L,
    val thumbnailUrl: String? = null
)

internal class DesktopYouTubePlaylistService {
    companion object {
        private const val BASE_URL = "https://music.youtube.com/youtubei/v1"
        private const val API_KEY = "AIzaSyAO_JVGg4tq4r2T5Co2t8G3oG1d1dQ"
        private const val CLIENT_VERSION = "1.20260707.12.00"
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        private const val MAX_RESPONSE_CHARS = 2_000_000
    }

    private val client = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(12))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()

    fun uploadNewPlaylist(title: String, videoIds: List<String>): String {
        val cleanTitle = title.trim().take(150)
        require(cleanTitle.isNotBlank()) { "Enter a playlist name." }
        val validIds = videoIds.map(String::trim)
            .filter { it.matches(Regex("[A-Za-z0-9_-]{11}")) }
            .distinct()
        require(validIds.isNotEmpty()) {
            "This playlist has no YouTube Music tracks that can be uploaded."
        }

        val created = createPlaylist(cleanTitle)
        try {
            validIds.chunked(50).forEach { addToPlaylist(created, it) }
            return created
        } catch (error: Exception) {
            // Avoid leaving an empty or partially uploaded remote playlist behind.
            runCatching { deletePlaylist(created) }
            throw error
        }
    }

    fun createPlaylist(title: String): String {
        val body = JsonObject().apply {
            add("context", webRemixContext())
            addProperty("title", title.trim().take(150))
            addProperty("description", "Created with Quantune")
            addProperty("privacyStatus", "PRIVATE")
            add("videoIds", JsonArray())
        }
        val response = post("playlist/create", body)
        val playlistId = response.string("playlistId")
            ?: response.getAsJsonObject("playlist")?.string("playlistId")
            ?: throw IllegalStateException(
                response.getAsJsonObject("error")?.string("message")
                    ?: "YouTube Music did not return the new playlist ID."
            )
        require(playlistId.isNotBlank()) { "YouTube Music returned an empty playlist ID." }
        return playlistId
    }

    fun addToPlaylist(playlistId: String, videoIds: List<String>) {
        require(playlistId.isNotBlank()) { "YouTube playlist ID is missing." }
        val ids = videoIds.map(String::trim)
            .filter { it.matches(Regex("[A-Za-z0-9_-]{11}")) }
            .distinct()
        if (ids.isEmpty()) return
        val actions = JsonArray()
        ids.forEach { id ->
            actions.add(JsonObject().apply {
                addProperty("action", "ACTION_ADD_VIDEO")
                addProperty("addedVideoId", id)
                addProperty("dedupeOption", "DEDUPE_OPTION_SKIP")
            })
        }
        val body = JsonObject().apply {
            add("context", webRemixContext())
            addProperty("playlistId", playlistId)
            add("actions", actions)
        }
        val response = post("browse/edit_playlist", body)
        ensureMutationSucceeded(response, "YouTube Music could not add these tracks to the playlist.")
    }

    fun listLibraryPlaylists(): List<DesktopYouTubePlaylistOption> {
        val first = post("browse", JsonObject().apply {
            add("context", webRemixContext())
            addProperty("browseId", "FEmusic_liked_playlists")
        }) ?: throw IllegalStateException("YouTube Music did not return the playlist library.")
        val result = LinkedHashMap<String, DesktopYouTubePlaylistOption>()
        collectPlaylistItems(first, result)
        var continuation = extractPlaylistContinuation(first)
        val seen = HashSet<String>()
        var pages = 0
        while (!continuation.isNullOrBlank() && pages < 25 && seen.add(continuation)) {
            pages++
            val next = post("browse", JsonObject().apply {
                add("context", webRemixContext())
                addProperty("continuation", continuation)
            }) ?: throw IllegalStateException(
                "YouTube Music returned an incomplete playlist library; deletion reconciliation was skipped."
            )
            collectContinuationPlaylistItems(next, result)
            continuation = extractContinuation(next)
        }
        check(continuation.isNullOrBlank()) {
            "The YouTube Music playlist library exceeded the safe pagination limit; deletion reconciliation was skipped."
        }
        return result.values.toList()
    }


    /**
     * Loads the authenticated account's saved albums, artists or podcasts.
     * Uses the same WEB_REMIX browse ids as the Android library and follows
     * continuation tokens with a hard page limit.
     */
    fun listLibraryCollections(category: String): List<DesktopYouTubeLibraryCollection> {
        val kind = category.trim().uppercase(Locale.ROOT)
        val browseId = when (kind) {
            "ALBUMS" -> "FEmusic_library_corpus_albums"
            "ARTISTS" -> "FEmusic_library_corpus_artists"
            "PODCASTS" -> "FEmusic_library_corpus_podcasts"
            else -> throw IllegalArgumentException("Unsupported library collection: " + category)
        }
        val first = post("browse", JsonObject().apply {
            add("context", webRemixContext())
            addProperty("browseId", browseId)
        })
        val output = LinkedHashMap<String, DesktopYouTubeLibraryCollection>()

        fun collect(items: JsonArray?) {
            items?.forEach { element ->
                val root = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                val twoRow = root.obj("musicTwoRowItemRenderer")
                val responsive = root.obj("musicResponsiveListItemRenderer")
                val title: String
                val itemBrowseId: String
                val thumbnail: String?
                val subtitle: String
                if (twoRow != null) {
                    title = twoRow.pathString("title.runs.0.text") ?: return@forEach
                    itemBrowseId = twoRow.pathString("navigationEndpoint.browseEndpoint.browseId")
                        ?: return@forEach
                    thumbnail = twoRow.pathArray("thumbnailRenderer.musicThumbnailRenderer.thumbnail.thumbnails")
                        ?.lastOrNull()?.asJsonObjectOrNull()?.string("url")
                    subtitle = twoRow.pathArray("subtitle.runs")?.joinToString("") { run ->
                        run.asJsonObjectOrNull()?.string("text").orEmpty()
                    }.orEmpty()
                } else if (responsive != null) {
                    title = responsive.pathString("flexColumns.0.musicResponsiveListItemFlexColumnRenderer.text.runs.0.text")
                        ?: return@forEach
                    itemBrowseId = responsive.pathString("navigationEndpoint.browseEndpoint.browseId")
                        ?: responsive.pathString("flexColumns.0.musicResponsiveListItemFlexColumnRenderer.text.runs.0.navigationEndpoint.browseEndpoint.browseId")
                        ?: return@forEach
                    thumbnail = responsive.pathArray("thumbnail.musicThumbnailRenderer.thumbnail.thumbnails")
                        ?.lastOrNull()?.asJsonObjectOrNull()?.string("url")
                    subtitle = responsive.pathArray("flexColumns.1.musicResponsiveListItemFlexColumnRenderer.text.runs")
                        ?.joinToString("") { run -> run.asJsonObjectOrNull()?.string("text").orEmpty() }
                        .orEmpty()
                } else {
                    return@forEach
                }
                if (itemBrowseId.isBlank() || itemBrowseId == "LM") return@forEach
                output[itemBrowseId] = DesktopYouTubeLibraryCollection(
                    browseId = itemBrowseId,
                    title = title,
                    thumbnailUrl = thumbnail,
                    subtitle = subtitle,
                    kind = kind,
                    isCircle = kind == "ARTISTS"
                )
            }
        }

        collect(firstArray(
            first,
            "contents.singleColumnBrowseResultsRenderer.tabs.0.tabRenderer.content.sectionListRenderer.contents.0.gridRenderer.items",
            "contents.twoColumnBrowseResultsRenderer.tabs.0.tabRenderer.content.sectionListRenderer.contents.0.gridRenderer.items",
            "contents.sectionListRenderer.contents.0.gridRenderer.items",
            "contents.singleColumnBrowseResultsRenderer.tabs.0.tabRenderer.content.musicGridRenderer.items",
            "contents.sectionListRenderer.contents.0.musicGridRenderer.items",
            "contents.singleColumnBrowseResultsRenderer.tabs.0.tabRenderer.content.sectionListRenderer.contents.0.musicShelfRenderer.contents",
            "contents.sectionListRenderer.contents.0.musicShelfRenderer.contents"
        ))

        var continuation = extractPlaylistContinuation(first)
        val seen = HashSet<String>()
        var pages = 0
        while (!continuation.isNullOrBlank() && pages < 25 && seen.add(continuation)) {
            pages++
            val next = post("browse", JsonObject().apply {
                add("context", webRemixContext())
                addProperty("continuation", continuation)
            })
            collect(firstArray(
                next,
                "continuationContents.gridContinuation.items",
                "continuationContents.musicGridContinuation.items",
                "continuationContents.musicShelfContinuation.contents"
            ))
            continuation = extractContinuation(next)
        }
        check(continuation.isNullOrBlank()) {
            "The YouTube Music library exceeded the safe pagination limit."
        }
        return output.values.toList()
    }


    /**
     * Fetches the signed-in account's YouTube Music Liked Songs playlist.
     * Playlist id LM is exposed by YouTube Music as browse id VLLM.
     */
    fun listLikedSongs(maxItems: Int = 500): List<DesktopYouTubeLibraryTrack> {
        val first = post("browse", JsonObject().apply {
            add("context", webRemixContext())
            addProperty("browseId", "VLLM")
        })
        val output = LinkedHashMap<String, DesktopYouTubeLibraryTrack>()

        fun collect(items: JsonArray?) {
            items?.forEach { element ->
                val root = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                val renderer = root.obj("musicResponsiveListItemRenderer") ?: return@forEach
                val title = renderer.pathString("flexColumns.0.musicResponsiveListItemFlexColumnRenderer.text.runs.0.text")
                    ?: return@forEach
                val videoId = renderer.pathString("overlay.musicItemThumbnailOverlayRenderer.content.musicPlayButtonRenderer.playNavigationEndpoint.watchEndpoint.videoId")
                    ?: renderer.pathString("navigationEndpoint.watchEndpoint.videoId")
                    ?: renderer.pathString("flexColumns.0.musicResponsiveListItemFlexColumnRenderer.text.runs.0.navigationEndpoint.watchEndpoint.videoId")
                    ?: return@forEach
                if (!videoId.matches(Regex("[A-Za-z0-9_-]{11}"))) return@forEach
                val artist = renderer.pathArray("flexColumns.1.musicResponsiveListItemFlexColumnRenderer.text.runs")
                    ?.joinToString("") { run -> run.asJsonObjectOrNull()?.string("text").orEmpty() }
                    ?.trim().orEmpty()
                val duration = renderer.pathString("fixedColumns.0.musicResponsiveListItemFixedColumnRenderer.text.runs.0.text")
                    .orEmpty()
                val thumbnail = renderer.pathArray("thumbnail.musicThumbnailRenderer.thumbnail.thumbnails")
                    ?.lastOrNull()?.asJsonObjectOrNull()?.string("url")
                val durationMs = parseDurationMillis(duration)
                output[videoId] = DesktopYouTubeLibraryTrack(
                    videoId = videoId,
                    title = title,
                    artist = artist.ifBlank { "Unknown artist" },
                    durationMs = durationMs,
                    thumbnailUrl = thumbnail
                )
            }
        }

        collect(firstArray(
            first,
            "contents.twoColumnBrowseResultsRenderer.secondaryContents.sectionListRenderer.contents.0.musicPlaylistShelfRenderer.contents",
            "contents.twoColumnBrowseResultsRenderer.secondaryContents.sectionListRenderer.contents.0.musicShelfRenderer.contents",
            "contents.singleColumnBrowseResultsRenderer.tabs.0.tabRenderer.content.sectionListRenderer.contents.0.musicPlaylistShelfRenderer.contents",
            "contents.singleColumnBrowseResultsRenderer.tabs.0.tabRenderer.content.sectionListRenderer.contents.0.musicShelfRenderer.contents",
            "contents.sectionListRenderer.contents.0.musicPlaylistShelfRenderer.contents",
            "contents.sectionListRenderer.contents.0.musicShelfRenderer.contents"
        ))

        var continuation =
            first.pathString("contents.twoColumnBrowseResultsRenderer.secondaryContents.sectionListRenderer.contents.0.musicPlaylistShelfRenderer.continuations.0.nextContinuationData.continuation")
                ?: first.pathString("contents.twoColumnBrowseResultsRenderer.secondaryContents.sectionListRenderer.contents.0.musicShelfRenderer.continuations.0.nextContinuationData.continuation")
                ?: first.pathString("contents.singleColumnBrowseResultsRenderer.tabs.0.tabRenderer.content.sectionListRenderer.contents.0.musicPlaylistShelfRenderer.continuations.0.nextContinuationData.continuation")
                ?: first.pathString("contents.singleColumnBrowseResultsRenderer.tabs.0.tabRenderer.content.sectionListRenderer.contents.0.musicShelfRenderer.continuations.0.nextContinuationData.continuation")
        val seen = HashSet<String>()
        var pages = 0
        while (!continuation.isNullOrBlank() && pages < 25 && output.size < maxItems && seen.add(continuation)) {
            pages++
            val next = post("browse", JsonObject().apply {
                add("context", webRemixContext())
                addProperty("continuation", continuation)
            })
            collect(firstArray(
                next,
                "continuationContents.musicPlaylistShelfContinuation.contents",
                "continuationContents.musicPlaylistShelfContinuation.items",
                "continuationContents.musicShelfContinuation.contents"
            ))
            continuation =
                next.pathString("continuationContents.musicPlaylistShelfContinuation.continuations.0.nextContinuationData.continuation")
                    ?: next.pathString("continuationContents.musicShelfContinuation.continuations.0.nextContinuationData.continuation")
        }
        return output.values.take(maxItems.coerceIn(1, 2000)).toList()
    }


    /**
     * Loads the signed-in user's YouTube Music listening history.
     * The Android client reads FEmusic_history and renders each music shelf.
     */
    fun listListeningHistory(maxItems: Int = 200): List<DesktopYouTubeLibraryTrack> {
        val response = post("browse", JsonObject().apply {
            add("context", webRemixContext())
            addProperty("browseId", "FEmusic_history")
        })
        val output = LinkedHashMap<String, DesktopYouTubeLibraryTrack>()

        fun collect(items: JsonArray?) {
            items?.forEach { element ->
                if (output.size >= maxItems.coerceIn(1, 1000)) return
                val root = element.asJsonObjectOrNull() ?: return@forEach
                val renderer = root.obj("musicResponsiveListItemRenderer") ?: return@forEach
                val title = renderer.pathString(
                    "flexColumns.0.musicResponsiveListItemFlexColumnRenderer.text.runs.0.text"
                ) ?: return@forEach
                val videoId = renderer.pathString(
                    "overlay.musicItemThumbnailOverlayRenderer.content.musicPlayButtonRenderer.playNavigationEndpoint.watchEndpoint.videoId"
                ) ?: renderer.pathString("navigationEndpoint.watchEndpoint.videoId")
                    ?: renderer.pathString(
                        "flexColumns.0.musicResponsiveListItemFlexColumnRenderer.text.runs.0.navigationEndpoint.watchEndpoint.videoId"
                    ) ?: return@forEach
                if (!videoId.matches(Regex("[A-Za-z0-9_-]{11}"))) return@forEach
                val artist = renderer.pathArray(
                    "flexColumns.1.musicResponsiveListItemFlexColumnRenderer.text.runs"
                )?.joinToString("") { run ->
                    run.asJsonObjectOrNull()?.string("text").orEmpty()
                }?.trim().orEmpty()
                val duration = renderer.pathString(
                    "fixedColumns.0.musicResponsiveListItemFixedColumnRenderer.text.runs.0.text"
                ).orEmpty()
                val thumbnail = renderer.pathArray(
                    "thumbnail.musicThumbnailRenderer.thumbnail.thumbnails"
                )?.lastOrNull()?.asJsonObjectOrNull()?.string("url")
                output[videoId] = DesktopYouTubeLibraryTrack(
                    videoId = videoId,
                    title = title,
                    artist = artist.ifBlank { "Unknown artist" },
                    durationMs = parseDurationMillis(duration),
                    thumbnailUrl = thumbnail
                )
            }
        }

        val sections = firstArray(
            response,
            "contents.singleColumnBrowseResultsRenderer.tabs.0.tabRenderer.content.sectionListRenderer.contents",
            "contents.twoColumnBrowseResultsRenderer.secondaryContents.sectionListRenderer.contents",
            "contents.sectionListRenderer.contents"
        )
        if (sections != null) {
            sections.forEach { element ->
                val section = element.asJsonObjectOrNull() ?: return@forEach
                val shelf = section.obj("musicShelfRenderer")
                    ?: section.obj("musicPlaylistShelfRenderer")
                collect(shelf?.getAsJsonArray("contents"))
            }
        } else {
            collect(firstArray(
                response,
                "contents.singleColumnBrowseResultsRenderer.tabs.0.tabRenderer.content.sectionListRenderer.contents.0.musicShelfRenderer.contents",
                "contents.twoColumnBrowseResultsRenderer.secondaryContents.sectionListRenderer.contents.0.musicShelfRenderer.contents",
                "contents.sectionListRenderer.contents.0.musicShelfRenderer.contents"
            ))
        }
        return output.values.take(maxItems.coerceIn(1, 1000)).toList()
    }

    private fun parseDurationMillis(value: String): Long {
        val parts = value.trim().split(':')
        val seconds = runCatching {
            when (parts.size) {
                2 -> parts[0].toLong() * 60L + parts[1].toLong()
                3 -> parts[0].toLong() * 3600L + parts[1].toLong() * 60L + parts[2].toLong()
                else -> 0L
            }
        }.getOrDefault(0L)
        return seconds.coerceAtLeast(0L) * 1000L
    }

    private fun collectPlaylistItems(
        response: JsonObject,
        output: MutableMap<String, DesktopYouTubePlaylistOption>
    ) {
        val items = firstArray(
            response,
            "contents.singleColumnBrowseResultsRenderer.tabs.0.tabRenderer.content.sectionListRenderer.contents.0.gridRenderer.items",
            "contents.twoColumnBrowseResultsRenderer.tabs.0.tabRenderer.content.sectionListRenderer.contents.0.gridRenderer.items",
            "contents.sectionListRenderer.contents.0.gridRenderer.items",
            "contents.singleColumnBrowseResultsRenderer.tabs.0.tabRenderer.content.musicGridRenderer.items",
            "contents.sectionListRenderer.contents.0.musicGridRenderer.items",
            "contents.singleColumnBrowseResultsRenderer.tabs.0.tabRenderer.content.sectionListRenderer.contents.0.musicShelfRenderer.contents",
            "contents.sectionListRenderer.contents.0.musicShelfRenderer.contents"
        ) ?: return
        parsePlaylistItems(items, output)
    }

    private fun collectContinuationPlaylistItems(
        response: JsonObject,
        output: MutableMap<String, DesktopYouTubePlaylistOption>
    ) {
        val items = firstArray(
            response,
            "continuationContents.gridContinuation.items",
            "continuationContents.musicGridContinuation.items",
            "continuationContents.musicShelfContinuation.contents"
        ) ?: return
        parsePlaylistItems(items, output)
    }

    private fun parsePlaylistItems(
        items: JsonArray,
        output: MutableMap<String, DesktopYouTubePlaylistOption>
    ) {
        items.forEach { element ->
            val root = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
            val twoRow = root.obj("musicTwoRowItemRenderer")
            val responsive = root.obj("musicResponsiveListItemRenderer")
            val title: String
            val browseId: String
            val thumbnail: String?
            val count: String?
            if (twoRow != null) {
                title = twoRow.pathString("title.runs.0.text") ?: return@forEach
                browseId = twoRow.pathString("navigationEndpoint.browseEndpoint.browseId") ?: return@forEach
                thumbnail = twoRow.pathArray("thumbnailRenderer.musicThumbnailRenderer.thumbnail.thumbnails")
                    ?.lastOrNull()?.asJsonObject?.string("url")
                val subtitleRuns = twoRow.pathArray("subtitle.runs")
                count = subtitleRuns?.joinToString("") { run ->
                    run.asJsonObjectOrNull()?.string("text").orEmpty()
                }?.split(" • ")?.lastOrNull()
            } else if (responsive != null) {
                title = responsive.pathString("flexColumns.0.musicResponsiveListItemFlexColumnRenderer.text.runs.0.text")
                    ?: return@forEach
                browseId = responsive.pathString("navigationEndpoint.browseEndpoint.browseId")
                    ?: responsive.pathString("flexColumns.0.musicResponsiveListItemFlexColumnRenderer.text.runs.0.navigationEndpoint.browseEndpoint.browseId")
                    ?: return@forEach
                thumbnail = responsive.pathArray("thumbnail.musicThumbnailRenderer.thumbnail.thumbnails")
                    ?.lastOrNull()?.asJsonObject?.string("url")
                count = null
            } else return@forEach

            val id = browseId.removePrefix("VL")
            if (id.isBlank() || id.equals("LM", true)) return@forEach
            output[id] = DesktopYouTubePlaylistOption(id, title, thumbnail, count)
        }
    }

    private fun extractPlaylistContinuation(response: JsonObject): String? =
        response.pathString("contents.singleColumnBrowseResultsRenderer.tabs.0.tabRenderer.content.sectionListRenderer.contents.0.gridRenderer.continuations.0.nextContinuationData.continuation")
            ?: response.pathString("contents.singleColumnBrowseResultsRenderer.tabs.0.tabRenderer.content.musicGridRenderer.continuations.0.nextContinuationData.continuation")
            ?: response.pathString("contents.singleColumnBrowseResultsRenderer.tabs.0.tabRenderer.content.sectionListRenderer.contents.0.musicShelfRenderer.continuations.0.nextContinuationData.continuation")
            ?: response.pathString("contents.sectionListRenderer.contents.0.gridRenderer.continuations.0.nextContinuationData.continuation")
            ?: response.pathString("contents.sectionListRenderer.contents.0.musicGridRenderer.continuations.0.nextContinuationData.continuation")
            ?: response.pathString("contents.sectionListRenderer.contents.0.musicShelfRenderer.continuations.0.nextContinuationData.continuation")

    private fun extractContinuation(response: JsonObject): String? =
        response.pathString("continuationContents.gridContinuation.continuations.0.nextContinuationData.continuation")
            ?: response.pathString("continuationContents.musicGridContinuation.continuations.0.nextContinuationData.continuation")
            ?: response.pathString("continuationContents.musicShelfContinuation.continuations.0.nextContinuationData.continuation")

    private fun firstArray(root: JsonObject, vararg paths: String): JsonArray? =
        paths.firstNotNullOfOrNull { root.pathArray(it) }

    private fun JsonObject.obj(key: String): JsonObject? =
        runCatching { getAsJsonObject(key) }.getOrNull()

    private fun JsonObject.pathArray(path: String): JsonArray? =
        runCatching { pathElement(path)?.asJsonArray }.getOrNull()

    private fun JsonObject.pathString(path: String): String? =
        runCatching { pathElement(path)?.takeIf { !it.isJsonNull }?.asString }.getOrNull()

    private fun JsonObject.pathElement(path: String): com.google.gson.JsonElement? {
        var current: com.google.gson.JsonElement = this
        for (segment in path.split('.')) {
            current = when {
                current.isJsonObject -> current.asJsonObject.get(segment) ?: return null
                current.isJsonArray -> segment.toIntOrNull()?.let { index ->
                    if (index in 0 until current.asJsonArray.size()) current.asJsonArray[index] else null
                } ?: return null
                else -> return null
            }
        }
        return current
    }

    private fun com.google.gson.JsonElement.asJsonObjectOrNull(): JsonObject? =
        takeIf { it.isJsonObject }?.asJsonObject

    fun deletePlaylist(playlistId: String) {
        require(playlistId.isNotBlank()) { "YouTube playlist ID is missing." }
        val body = JsonObject().apply {
            add("context", webRemixContext())
            addProperty("playlistId", playlistId)
        }
        val response = post("playlist/delete", body)
        ensureMutationSucceeded(response, "YouTube Music could not delete the playlist.")
    }

    private fun ensureMutationSucceeded(response: JsonObject, fallback: String) {
        val error = response.getAsJsonObject("error")?.string("message")
        if (!error.isNullOrBlank()) throw IllegalStateException(error.take(280))
        if (response.entrySet().isEmpty()) throw IllegalStateException(fallback)
    }

    private fun webRemixContext(): JsonObject {
        val clientObject = JsonObject().apply {
            addProperty("clientName", "WEB_REMIX")
            addProperty("clientVersion", CLIENT_VERSION)
            addProperty("platform", "DESKTOP")
            addProperty("userAgent", USER_AGENT)
            addProperty("hl", Locale.getDefault().language.ifBlank { "en" })
            addProperty("gl", Locale.getDefault().country.ifBlank { "US" })
        }
        return JsonObject().apply { add("client", clientObject) }
    }

    private fun post(endpoint: String, body: JsonObject): JsonObject {
        val cookie = DesktopAccountSession.cookieHeaderOrNull()
            ?: throw IllegalStateException("Connect your YouTube Music account in Settings first.")
        val cookies = cookie.split(';').mapNotNull { item ->
            val parts = item.trim().split('=', limit = 2)
            if (parts.size != 2) null else parts[0].trim() to parts[1].trim()
        }.toMap()
        val sapisid = cookies["SAPISID"] ?: cookies["__Secure-3PAPISID"]
            ?: throw IllegalStateException("The saved YouTube Music session is missing its authorization cookie.")
        val timestamp = System.currentTimeMillis() / 1000L
        val auth = "SAPISIDHASH ${timestamp}_${sha1("$timestamp $sapisid https://music.youtube.com")}"

        val request = HttpRequest.newBuilder(
            URI.create("$BASE_URL/$endpoint?key=$API_KEY&prettyPrint=false")
        )
            .timeout(Duration.ofSeconds(24))
            .header("Content-Type", "application/json; charset=UTF-8")
            .header("Accept-Language", Locale.getDefault().language + ",en;q=0.9")
            .header("User-Agent", USER_AGENT)
            .header("Origin", "https://music.youtube.com")
            .header("Referer", "https://music.youtube.com/")
            .header("X-Origin", "https://music.youtube.com")
            .header("X-Goog-Api-Format-Version", "1")
            .header("X-YouTube-Client-Name", "67")
            .header("X-YouTube-Client-Version", CLIENT_VERSION)
            .header("X-Goog-AuthUser", "0")
            .header("Cookie", cookie)
            .header("Authorization", auth)
            .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
            .build()

        val response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
        val raw = response.body().take(MAX_RESPONSE_CHARS)
        val parsed = runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull()
            ?: throw IllegalStateException("YouTube Music returned an unreadable playlist response.")
        if (response.statusCode() !in 200..299) {
            val detail = parsed.getAsJsonObject("error")?.string("message")
            throw IllegalStateException(
                detail?.takeIf { it.isNotBlank() }?.take(220)
                    ?: "YouTube Music playlist request failed (HTTP ${response.statusCode()})."
            )
        }
        return parsed
    }

    private fun sha1(value: String): String =
        MessageDigest.getInstance("SHA-1")
            .digest(value.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun JsonObject.string(name: String): String? =
        runCatching { get(name)?.takeIf { !it.isJsonNull }?.asString }.getOrNull()
}
