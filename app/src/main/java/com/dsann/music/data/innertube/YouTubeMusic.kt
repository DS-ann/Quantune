@file:OptIn(DelicateCoroutinesApi::class)
@file:Suppress("DeferredResultUnused")

package com.dsann.music.data.innertube

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.milliseconds

/**
 * High-level YouTube Music API facade.
 * Provides clean, type-safe methods for all YouTube Music operations.
 * This is the main entry point for online music features.
 */
object YouTubeMusic {

    private const val TAG = "YouTubeMusic"

    // Intelligent Streaming Performance Caches
    private val streamUrlCache = ConcurrentHashMap<String, Pair<String, Long>>()
    private val streamUrlClientCache = ConcurrentHashMap<String, String>()
    private val streamUrlResolverDetailCache = ConcurrentHashMap<String, String>()
    private val pendingPlaybackClients = ConcurrentHashMap<String, String>()
    private const val PLAYBACK_RESOLVER_KEY = "playback_resolver"
    private const val PLAYBACK_CLIENT_PREFS = "AppSettings"
    private const val PLAYBACK_CLIENT_KEY = "preferred_playback_client"
    private const val NETWORK_ROUTE_PREFIX = "playback_route_network:"
    private const val MAX_REMEMBERED_NETWORKS = 20
    private val pendingPlaybackNetworks = ConcurrentHashMap<String, String>()
    // Fresh-install Auto order prioritizes the NewPipe/InnerTube routes used most reliably by playback; the selected route is persisted after Media3 reaches READY.
    private val playbackRoutes = listOf("NEWPIPE", "INNERTUBE", "VISIONOS", "WEB_REMIX", "ACCOUNT", "COMPATIBLE")

    private fun appPreferences() =
        com.dsann.music.DsmusicApplication.instance.getSharedPreferences(
            PLAYBACK_CLIENT_PREFS, android.content.Context.MODE_PRIVATE
        )

    /** Scope a successful route to Android's current network handle, not a single global preference. */
    private fun currentPlaybackNetworkKey(): String? = runCatching {
        val manager = com.dsann.music.DsmusicApplication.instance
            .getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
        manager?.activeNetwork?.toString()?.takeIf { it.isNotBlank() }
    }.getOrNull()

    private fun rememberedNetworkRoute(): String? = runCatching {
        val network = currentPlaybackNetworkKey() ?: return@runCatching null
        val prefs = appPreferences()
        val key = NETWORK_ROUTE_PREFIX + network
        val parts = prefs.getString(key, null)?.split('|') ?: return@runCatching null
        val route = parts.getOrNull(0)
        if (route == null || route !in playbackRoutes) {
            prefs.edit().remove(key).apply()
            null
        } else route
    }.getOrNull()

    /** A null value means this is a fresh install with no successful playback route yet. */
    private fun storedPreferredPlaybackClient(): String? = runCatching {
        val prefs = appPreferences()
        val stored = prefs.getString(PLAYBACK_CLIENT_KEY, null)?.uppercase()
        when {
            stored == null -> null
            stored in playbackRoutes -> stored
            else -> {
                prefs.edit().remove(PLAYBACK_CLIENT_KEY).apply()
                null
            }
        }
    }.getOrNull()

    fun hasRememberedPlaybackClient(): Boolean =
        runCatching { storedPreferredPlaybackClient() != null || rememberedNetworkRoute() != null }
            .getOrDefault(false)

    private fun preferredPlaybackClient(): String =
        storedPreferredPlaybackClient() ?: "NEWPIPE"

    private val resolverPreferences = listOf("AUTO", "VISIONOS", "NEWPIPE", "ACCOUNT", "WEB_REMIX", "INNERTUBE", "COMPATIBLE")

    fun getPlaybackResolverPreference(): String = runCatching {
        appPreferences().getString(PLAYBACK_RESOLVER_KEY, "AUTO")
            ?.uppercase()?.takeIf { it in resolverPreferences } ?: "AUTO"
    }.getOrDefault("AUTO")

    fun setPlaybackResolverPreference(value: String) {
        val safe = value.uppercase().takeIf { it in resolverPreferences } ?: "AUTO"
        appPreferences().edit().putString(PLAYBACK_RESOLVER_KEY, safe).apply()
        invalidateAllStreamUrls()
    }

    /** Actual resolver used for this track's current/most recent online stream. */
    fun getPlaybackResolverInfo(videoId: String?): String? {
        if (videoId.isNullOrBlank()) return null
        val route = streamUrlClientCache[videoId] ?: return null
        return streamUrlResolverDetailCache[videoId] ?: when (route) {
            "VISIONOS" -> "VISIONOS"
            "NEWPIPE" -> "NewPipe"
            "ACCOUNT" -> "Signed-in clients"
            "WEB_REMIX" -> "Web Remix"
            "INNERTUBE" -> "InnerTube"
            "COMPATIBLE" -> "Compatible fallback"
            else -> route
        }
    }

    private fun recordResolvedPlaybackClient(videoId: String, client: String, detail: String? = null) {
        pendingPlaybackClients[videoId] = client
        currentPlaybackNetworkKey()?.let { pendingPlaybackNetworks[videoId] = it }
            ?: pendingPlaybackNetworks.remove(videoId)
        streamUrlClientCache[videoId] = client
        if (!detail.isNullOrBlank()) streamUrlResolverDetailCache[videoId] = detail
        else streamUrlResolverDetailCache.remove(videoId)
        Log.d(TAG, "Resolved $videoId using playback client=$client; awaiting Media3 READY")
    }

    private fun cacheResolvedPlaybackUrl(videoId: String, client: String, url: String) {
        val now = System.currentTimeMillis()
        val signedExpiry = runCatching {
            android.net.Uri.parse(url).getQueryParameter("expire")?.toLongOrNull()?.times(1000L)
        }.getOrNull()
        val expiry = signedExpiry?.let { minOf(now + CACHE_TTL, it - 60_000L) } ?: (now + CACHE_TTL)
        if (expiry > now) {
            streamUrlCache[videoId] = url to expiry
            // Keep the actual inner route when NewPipe internally fell back to InnerTube.
            streamUrlClientCache[videoId] = streamUrlClientCache[videoId] ?: client
        }
    }

    private fun rememberRouteForNetwork(network: String, client: String) {
        if (client !in playbackRoutes) return
        runCatching {
            val prefs = appPreferences()
            val now = System.currentTimeMillis()
            prefs.edit().putString(NETWORK_ROUTE_PREFIX + network, "$client|$now").apply()
            val entries = prefs.all.entries
                .filter { it.key.startsWith(NETWORK_ROUTE_PREFIX) }
                .mapNotNull { entry ->
                    val parts = (entry.value as? String)?.split('|') ?: return@mapNotNull null
                    Triple(entry.key, parts.getOrNull(1)?.toLongOrNull() ?: 0L, parts.getOrNull(0))
                }
                .sortedByDescending { it.second }
            entries.drop(MAX_REMEMBERED_NETWORKS).forEach { prefs.edit().remove(it.first).apply() }
        }.onFailure { Log.w(TAG, "Could not persist network playback route", it) }
    }

    /** Persist only after Media3 confirms that the resolved stream is playable. */
    fun rememberSuccessfulPlaybackClient(videoId: String?) {
        if (videoId.isNullOrBlank()) return
        val client = pendingPlaybackClients.remove(videoId) ?: return
        val network = pendingPlaybackNetworks.remove(videoId)
        runCatching {
            appPreferences().edit().putString(PLAYBACK_CLIENT_KEY, client).apply()
            if (!network.isNullOrBlank()) rememberRouteForNetwork(network, client)
        }.onSuccess {
            Log.i(TAG, "Saved preferred playback client=$client after successful playback of $videoId")
        }.onFailure {
            Log.w(TAG, "Could not persist successful playback client=$client", it)
        }
    }

    /**
     * Resolve with the last client that reached Media3 STATE_READY first. Keep every
     * alternative route available so a stale or newly blocked client cannot stop playback.
     */
    suspend fun getStreamUrlForPlayback(
        videoId: String?,
        promptForFormatChoice: Boolean = false,
        skipRememberedClient: Boolean = false,
        onResolverTrace: ((String) -> Unit)? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        val id = videoId?.takeIf { it.isNotBlank() }
            ?: return@withContext Result.failure(IllegalArgumentException("Video ID is blank"))
        cleanExpiredCache()
        val explicitFormat = NewPipeStreamExtractor.getPlaybackAudioFormat() != "auto"
        val canUseCachedUrl = !promptForFormatChoice || !explicitFormat
        if (!skipRememberedClient && canUseCachedUrl) {
            val cached = streamUrlCache[id]
            if (cached != null && cached.second > System.currentTimeMillis()) {
                val cachedClient = streamUrlClientCache[id] ?: preferredPlaybackClient()
                recordResolvedPlaybackClient(id, cachedClient)
                return@withContext Result.success(cached.first)
            }
        }
        val preferred = storedPreferredPlaybackClient()
        val networkPreferred = rememberedNetworkRoute()
        val configuredResolver = getPlaybackResolverPreference()
        val rememberedRoutes = listOfNotNull(networkPreferred, preferred).distinct()
        // Once a successful route is saved, try it before the fresh-install fallback ladder.
        // With no saved route, preserve the requested first-play order exactly.
        val automaticOrder = if (skipRememberedClient) {
            playbackRoutes.filterNot { it in rememberedRoutes }
        } else {
            rememberedRoutes + playbackRoutes.filterNot { it in rememberedRoutes }
        }
        val order = if (configuredResolver != "AUTO" && !skipRememberedClient) {
            // Manual selections are first, but every other route remains available as fallback.
            listOf(configuredResolver) + automaticOrder.filterNot { it == configuredResolver }
        } else {
            // Keep the format chooser attached to the NewPipe attempt without moving NewPipe
            // ahead of VISIONOS on a fresh install or ahead of a remembered successful route.
            automaticOrder
        }
        Log.i(
            TAG,
            "Playback resolver order for $id: configured=$configuredResolver, " +
                "remembered=${preferred ?: "none"}, network=$networkPreferred, " +
                "formatChooser=$promptForFormatChoice, order=${order.joinToString(" -> ")}"
        )
        var lastFailure: Throwable? = null
        val failedResolvers = ArrayList<String>()
        for (client in order) {
            val result = when (client) {
                "VISIONOS" -> getStreamUrlFromVisionOS(id)
                "ACCOUNT" -> getStreamUrlFromSignedInClients(id)
                "WEB_REMIX" -> getStreamUrlFromWebRemix(id)
                "INNERTUBE" -> getStreamUrlFromInnerTube(id)
                "COMPATIBLE" -> getCompatibleFallbackStreamUrl(id)
                else -> getStreamUrl(id, promptForFormatChoice)
            }
            if (result.isSuccess) {
                // NewPipe can internally fall back to InnerTube; persist/report the actual
                // producer of the URL instead of the outer resolver wrapper.
                val actualResolver = streamUrlClientCache[id] ?: client
                if (streamUrlClientCache[id] == null) {
                    recordResolvedPlaybackClient(id, actualResolver)
                }
                cacheResolvedPlaybackUrl(id, actualResolver, result.getOrThrow())
                Log.d(TAG, "Playback resolver selected $actualResolver (network preference=$networkPreferred, global preference=${preferred ?: "none"})")
                if (failedResolvers.isNotEmpty()) {
                    onResolverTrace?.invoke("${failedResolvers.joinToString(", ")} failed · using $client")
                }
                return@withContext result
            }
            val failure = result.exceptionOrNull()
            if (failure is AudioFormatSelectionCancelledException) return@withContext result
            failedResolvers.add(client)
            if (failure != null) lastFailure = failure
            Log.w(TAG, "Playback client $client failed for $id: ${failure?.message}")
        }
        if (failedResolvers.isNotEmpty()) {
            onResolverTrace?.invoke("${failedResolvers.joinToString(", ")} failed")
        }
        Result.failure(lastFailure ?: IllegalStateException("All playback clients failed for $id"))
    }
    private data class ActiveStreamRequest(
        val generation: Long,
        val deferred: Deferred<Result<String>>
    )
    private val activeStreamRequests = ConcurrentHashMap<String, ActiveStreamRequest>()
    private val streamSelectionGeneration = AtomicLong(0L)
    // Signed YouTube URLs may expire earlier than a long-lived process cache assumes.
    // Refresh well before expiry; NewPipe additionally honours the URL's explicit expire= value.
    private const val CACHE_TTL = 15L * 60L * 1000L

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun cleanExpiredCache() {
        val now = System.currentTimeMillis()
        // ConcurrentHashMap entry removeIf is API 24+ on Android. Conditional
        // remove(key, value) is available on API 23 and remains race-safe.
        for ((key, value) in streamUrlCache.entries) {
            if (value.second < now) {
                streamUrlCache.remove(key, value)
            }
        }
    }

    /**
     * Proactively resolve and cache the streaming URL in the background.
     * Eliminates click-to-play lag entirely for predicted next tracks.
     */
    @JvmStatic
    fun prefetch(videoId: String?) {
        if (videoId.isNullOrEmpty()) return
        // Prefetch through the same adaptive route order used by foreground playback.
        appScope.launch {
            try {
                getStreamUrlForPlayback(videoId)
                Log.d(TAG, "Successfully prefetched playback route and stream cache for: $videoId")
            } catch (_: Exception) {
                // Prefetch failures are non-critical, silent ignore
            }
        }
    }

    // ========== Search ==========

    /**
     * Search YouTube Music for songs, albums, artists, playlists.
     * Returns mixed results (all types) when no filter is specified.
     */
    suspend fun search(query: String, filter: SearchFilter? = null): Result<SearchResult> = withContext(Dispatchers.IO) {
        runCatching {
            // Live broadcasts come from standard YouTube search; every other category comes from YouTube Music.
            kotlinx.coroutines.withTimeout(15000L.milliseconds) {
                val response = if (filter == SearchFilter.LIVE) {
                    InnerTubeClient.liveSearch(query.trim(), anonymous = true)
                } else {
                    InnerTubeClient.search(query.trim(), filter?.value, anonymous = true)
                }
                if (response.entrySet().isEmpty()) {
                    throw IllegalStateException(
                        "YouTube Music search returned an empty response; check InnerTubeClient HTTP/network logs"
                    )
                }
                val parsed = if (filter == SearchFilter.LIVE) {
                    InnerTubeParser.parseLiveSearchResponse(response)
                } else {
                    InnerTubeParser.parseSearchResponse(response)
                }
                val typedItems = when (filter) {
                    SearchFilter.VIDEOS -> parsed.items.map { item ->
                        if (item is SearchItem.Song) SearchItem.Song(item.song.copy(isVideo = true)) else item
                    }
                    SearchFilter.EPISODES -> parsed.items.map { item ->
                        if (item is SearchItem.Song) SearchItem.Song(item.song.copy(isEpisode = true)) else item
                    }
                    SearchFilter.PODCASTS -> parsed.items.map { item ->
                        if (item is SearchItem.Playlist) SearchItem.Playlist(item.playlist.copy(isPodcast = true)) else item
                    }
                    else -> parsed.items
                }
                if (typedItems.isEmpty()) {
                    Log.w(TAG, "Search returned a response but no parsed items for query: $query filter=$filter")
                }
                parsed.copy(items = typedItems)
            }
        }
    }

    /**
     * Top results: request each YouTube Music category independently, then keep
     * the result groups separate so the UI can show songs as rows and browseable collections
     * as horizontal shelves. The unfiltered response supplies an extra best-match candidate.
     */
    suspend fun searchTop(query: String): Result<SearchResult> = withContext(Dispatchers.IO) {
        runCatching {
            kotlinx.coroutines.withTimeout(30000L.milliseconds) {
                coroutineScope {
                    val normalizedQuery = query.trim()
                    require(normalizedQuery.isNotEmpty()) { "Enter a search query." }

                    // Use independent searches for each result kind, plus
                    // YouTube Music's own unfiltered Top result card. Do not let a mixed,
                    // trend-heavy shelf decide what the query means.
                    val cardRequest = async(Dispatchers.IO) {
                        runCatching {
                            InnerTubeClient.search(normalizedQuery, anonymous = true)
                                .let(InnerTubeParser::parseTopSearchCard)
                        }.getOrNull()
                    }
                    val requests = SearchFilter.values().map { filter ->
                        filter to async(Dispatchers.IO) {
                            search(normalizedQuery, filter).getOrNull()?.items.orEmpty()
                        }
                    }

                    val results = requests.map { (filter, deferred) -> filter to deferred.await() }
                    val card = cardRequest.await()
                    if (results.all { it.second.isEmpty() } && card == null) {
                        throw IllegalStateException("No results were returned for this search.")
                    }

                    val ranked = SearchRank.rank(normalizedQuery, results, card)
                    ranked
                }
            }
        }
    }

    private fun searchItemKey(item: SearchItem): String = when (item) {
        is SearchItem.Song -> "song:" + item.song.videoId
        is SearchItem.Album -> "album:" + item.album.browseId
        is SearchItem.Artist -> "artist:" + item.artist.browseId
        is SearchItem.Playlist -> "playlist:" + item.playlist.playlistId
    }

    private fun normalizeSearchText(value: String): String =
        java.text.Normalizer.normalize(value.lowercase(), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()

    /**
     * Load more search results using continuation token.
     */
    suspend fun searchContinuation(
        continuation: String,
        filter: SearchFilter? = null
    ): Result<SearchResult> = withContext(Dispatchers.IO) {
        runCatching {
            kotlinx.coroutines.withTimeout(9000L.milliseconds) {
                if (filter == SearchFilter.LIVE) {
                    InnerTubeParser.parseLiveSearchResponse(InnerTubeClient.liveSearch("", continuation))
                } else {
                    val response = InnerTubeClient.search("", filter?.value, continuation)
                    InnerTubeParser.parseSearchResponse(response)
                }
            }
        }
    }

    /**
     * Fetch both text completions and the songs, albums, artists or playlists YouTube attaches
     * to its suggestions response. Those entities are rendered as image rows while typing.
     */
    suspend fun searchSuggestionsWithItems(query: String): Result<SearchSuggestions> = withContext(Dispatchers.IO) {
        runCatching {
            kotlinx.coroutines.withTimeout(5000L.milliseconds) {
                InnerTubeParser.parseSearchSuggestions(InnerTubeClient.searchSuggestions(query))
            }
        }
    }

    /**
     * Get search suggestions as user types.
     */
    suspend fun searchSuggestions(query: String): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            kotlinx.coroutines.withTimeout(2500L.milliseconds) {
                val response = InnerTubeClient.searchSuggestions(query)
                val suggestions = mutableListOf<String>()

                val contents = response.path("contents")?.asJsonArray
                contents?.forEach { section ->
                    val renderer = section.asJsonObject
                        .getAsJsonObject("searchSuggestionsSectionRenderer")
                    val sectionContents = renderer?.getAsJsonArray("contents")
                    sectionContents?.forEach { item ->
                        val suggestion = item.asJsonObject
                            .getAsJsonObject("searchSuggestionRenderer")
                            ?.path("suggestion.runs")?.asJsonArray
                            ?.joinToString("") { it.asJsonObject.get("text")?.asString ?: "" }
                        suggestion?.let { suggestions.add(it) }
                    }
                }
                suggestions
            }
        }
    }

    // ========== Player & Streaming ==========

    suspend fun player(
        videoId: String?,
        metadataOnly: Boolean = false
    ): Result<PlayerResult> = withContext(Dispatchers.IO) {
        runCatching {
            if (videoId.isNullOrEmpty()) throw IllegalArgumentException("Invalid videoId")

            cleanExpiredCache()

            coroutineScope {
                val newPipeDeferred = async(Dispatchers.IO) {
                    try {
                        NewPipeStreamExtractor.getPlayerResult(videoId, metadataOnly = metadataOnly)
                    } catch (e: Exception) {
                        Log.e("YouTubeTelemetry", "NewPipe stream extraction failed for $videoId: ${e.message}", e)
                        null
                    }
                }

                val trackingDeferred = async(Dispatchers.IO) {
                    var pbUrl: String? = null
                    var wtUrl: String? = null
                    if (!InnerTubeClient.cookie.isNullOrBlank()) {
                        try {
                            val playerJson = InnerTubeClient.playerWebRemix(videoId)
                            Log.d("YouTubeTelemetry", "playerWebRemix keys: ${playerJson.keySet()}")
                            if (playerJson.has("playabilityStatus")) {
                                Log.d("YouTubeTelemetry", "playabilityStatus: ${playerJson.getAsJsonObject("playabilityStatus")}")
                            }
                            val tracking = playerJson.getAsJsonObject("playbackTracking")
                            pbUrl = tracking?.getAsJsonObject("videostatsPlaybackUrl")?.get("baseUrl")?.asString
                            wtUrl = tracking?.getAsJsonObject("videostatsWatchtimeUrl")?.get("baseUrl")?.asString
                            Log.d("YouTubeTelemetry", "Fetched watch history URLs from WebRemix player: playbackUrl=$pbUrl, watchtimeUrl=$wtUrl")
                        } catch (e: Exception) {
                            Log.e("YouTubeTelemetry", "Failed to fetch watch history URLs from WebRemix player: ${e.message}", e)
                        }
                    }
                    Pair(pbUrl, wtUrl)
                }

                val newPipeResult = newPipeDeferred.await()
                val (playbackUrl, watchtimeUrl) = trackingDeferred.await()

                newPipeResult?.copy(
                    playbackUrl = playbackUrl,
                    watchtimeUrl = watchtimeUrl
                ) ?: PlayerResult(
                    videoId = videoId,
                    title = "Unknown",
                    artist = "Unknown Artist",
                    thumbnailUrl = null,
                    durationMs = 0,
                    streams = emptyList(),
                    likesCount = null,
                    playbackUrl = playbackUrl,
                    watchtimeUrl = watchtimeUrl
                )
            }
        }
    }

    /**
     * Atomically acquires the best audio stream URL for a given video ID.
     * Implements absolute deduped parallelism prevention and automatic caching.
     */
    suspend fun getStreamUrl(
        videoId: String?,
        promptForFormatChoice: Boolean = false
    ): Result<String> = coroutineScope {
        if (videoId.isNullOrEmpty()) return@coroutineScope Result.failure(IllegalArgumentException("Video ID null"))

        cleanExpiredCache()
        val requestGeneration = streamSelectionGeneration.get()

        // A cached URL is valid only for the current quality-preference generation.
        val explicitFormat = NewPipeStreamExtractor.getPlaybackAudioFormat() != "auto"
        val canUseCachedUrl = !promptForFormatChoice || !explicitFormat
        val cached = if (canUseCachedUrl) streamUrlCache[videoId] else null
        if (cached != null && cached.second > System.currentTimeMillis() &&
            streamSelectionGeneration.get() == requestGeneration
        ) {
            recordResolvedPlaybackClient(videoId, streamUrlClientCache[videoId] ?: preferredPlaybackClient())
            return@coroutineScope Result.success(cached.first)
        }

        // Separate interactive and background requests so prefetch cannot consume a foreground
        // format-choice request before its dialog has a chance to appear.
        val id = videoId
        val requestKey = "$id#format-choice=$promptForFormatChoice"
        val activeTask = synchronized(activeStreamRequests) {
            val currentRequest = activeStreamRequests[requestKey]
            if (currentRequest != null && currentRequest.generation == requestGeneration) {
                currentRequest.deferred
            } else {
                val newDeferred = appScope.async(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                var extractionFailure: Throwable? = null
                try {
                    var resolvedClient = "NEWPIPE"
                    var bestUrl: String? = try {
                        NewPipeStreamExtractor.getStreamUrl(id, allowFormatChoice = promptForFormatChoice)
                    } catch (extractorEx: Exception) {
                        extractionFailure = extractorEx
                        if (extractorEx is AudioFormatSelectionCancelledException) throw extractorEx
                        // A missing Opus/M4A NewPipe result should still try the native InnerTube
                        // client, which may expose the M4A fallback even when NewPipe does not.
                        if (extractorEx is RequestedAudioFormatUnavailableException) {
                            Log.w(TAG, "NewPipe has no Opus/M4A playback stream for $id; checking InnerTube")
                        } else {
                            Log.e(TAG, "NewPipe extraction failed for $id; trying InnerTube fallback", extractorEx)
                        }
                        null
                    }

                    if (bestUrl.isNullOrEmpty()) {
                        resolvedClient = "INNERTUBE"
                        Log.d(TAG, "NewPipe extractor returned empty for $id. Falling back to native InnerTube player client...")
                        try {
                            val playerJson = InnerTubeClient.player(id)
                            val parsed = InnerTubeParser.parsePlayerResponse(playerJson)
                            bestUrl = chooseInnerTubeStream(parsed)
                            if (!bestUrl.isNullOrEmpty()) {
                                Log.d(TAG, "Successfully resolved fallback stream via InnerTube player for $id")
                            }
                        } catch (fallbackEx: Exception) {
                            extractionFailure = fallbackEx
                            if (fallbackEx is AudioFormatSelectionCancelledException ||
                                fallbackEx is RequestedAudioFormatUnavailableException
                            ) throw fallbackEx
                            Log.e(TAG, "InnerTube player fallback failed for $id: ${fallbackEx.message}")
                        }
                    }

                    val resolvedUrl = bestUrl
                    if (!resolvedUrl.isNullOrEmpty()) {
                        recordResolvedPlaybackClient(id, resolvedClient)
                        // Commit successfully resolved URL to memory cache
                        if (streamSelectionGeneration.get() == requestGeneration) {
                            val cachedAtMs = System.currentTimeMillis()
                            val signedExpiryMs = runCatching {
                                android.net.Uri.parse(resolvedUrl).getQueryParameter("expire")
                                    ?.toLongOrNull()?.times(1000L)
                            }.getOrNull()
                            val conservativeExpiryMs = cachedAtMs + CACHE_TTL
                            val expiresAtMs = signedExpiryMs?.let {
                                minOf(conservativeExpiryMs, it - 60_000L)
                            } ?: conservativeExpiryMs
                            if (expiresAtMs > cachedAtMs) {
                                streamUrlCache[id] = resolvedUrl to expiresAtMs
                            }
                        }
                        Result.success(resolvedUrl)
                    } else {
                        Result.failure(
                            extractionFailure
                                ?: IllegalStateException("Stream extraction total exhaustion")
                        )
                    }
                } catch (e: Exception) {
                    Result.failure(e)
                } finally {
                    // Remove only this request generation; retain newer work for the same song.
                    synchronized(activeStreamRequests) {
                        val active = activeStreamRequests[requestKey]
                        if (active != null && active.generation == requestGeneration) {
                            activeStreamRequests.remove(requestKey, active)
                        }
                    }
                }
                }
                val request = ActiveStreamRequest(requestGeneration, newDeferred)
                activeStreamRequests[requestKey] = request
                newDeferred.start()
                newDeferred
            }
        }

        return@coroutineScope activeTask.await()
    }


    private fun chooseInnerTubeStream(parsed: PlayerResult?): String? {
        val audio = parsed?.streams.orEmpty()
            .filter { it.mimeType.contains("audio", ignoreCase = true) && it.url.isNotBlank() }
        if (audio.isEmpty()) return null

        val requestedFormat = NewPipeStreamExtractor.getPlaybackAudioFormat()
        val targetKbps = NewPipeStreamExtractor.getTargetBitrateKbps()
        val matching = audio.filter {
            NewPipeStreamExtractor.matchesAudioFormat(
                it.mimeType,
                preferredFormat = requestedFormat
            )
        }
        val candidates = when {
            requestedFormat == "auto" -> audio.filter {
                it.mimeType.contains("audio/mp4", ignoreCase = true)
            }.ifEmpty { audio }
            matching.isNotEmpty() -> matching
            requestedFormat == "opus" -> audio.filter {
                NewPipeStreamExtractor.matchesAudioFormat(it.mimeType, preferredFormat = "m4a")
            }
            else -> emptyList()
        }

        // There is no interactive playback-format selector: Opus is preferred and M4A is
        // the only fallback. If neither is available, let stream resolution fail cleanly.
        if (candidates.isEmpty()) return null
        return candidates.minByOrNull { stream ->
            val kbps = if (stream.bitrate > 1000) stream.bitrate / 1000 else stream.bitrate
            if (kbps > 0) kotlin.math.abs(kbps - targetKbps) else Int.MAX_VALUE
        }?.url
    }

    /**
     * Use NewPipe's token-aware extractor only when a direct InnerTube client did not return
     * a usable audio URL. Record the actual resolver so song info never reports a client
     * that only returned metadata or formats that cannot be streamed.
     */
    /**
     * A valid player response is not enough: it must contain an audio URL that the app can
     * actually pass to Media3. Video-only, SABR-only and unsupported responses fall back safely.
     */
    private suspend fun resolvePlayerAudio(
        videoId: String,
        resolver: String,
        response: com.google.gson.JsonObject,
        detail: String = resolver,
        requireGvsPoToken: Boolean = false,
        streamingPoToken: String? = null
    ): String {
        // URL/signature deciphering uses NewPipe's JavaScript player manager. Avoid a race
        // with the app's asynchronous startup initialization on the first playback request.
        NewPipeStreamExtractor.init(com.dsann.music.DsmusicApplication.instance.applicationContext)
        val url = chooseInnerTubeStream(InnerTubeParser.parsePlayerResponse(response))
            ?.takeIf { candidate ->
                candidate.startsWith("https://", ignoreCase = true) &&
                    (!requireGvsPoToken || !streamingPoToken.isNullOrBlank() || runCatching {
                        !android.net.Uri.parse(candidate).getQueryParameter("pot").isNullOrBlank()
                    }.getOrDefault(false))
            }
        if (url == null) {
            throw IllegalStateException("$resolver returned no directly playable audio URL")
        }
        val existingPoToken = runCatching {
            android.net.Uri.parse(url).getQueryParameter("pot")
        }.getOrNull()
        val playableUrl = if (!streamingPoToken.isNullOrBlank() && existingPoToken.isNullOrBlank()) {
            android.net.Uri.parse(url).buildUpon()
                .appendQueryParameter("pot", streamingPoToken)
                .build().toString()
        } else url
        recordResolvedPlaybackClient(videoId, resolver, detail)
        return playableUrl
    }

    /** Resolve the fast anonymous VISIONOS route before NewPipe's broader extractor. */
    suspend fun getStreamUrlFromVisionOS(videoId: String?): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val id = videoId?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("Video ID is blank")
                val response = InnerTubeClient.playerVisionOS(id)
                resolvePlayerAudio(id, "VISIONOS", response)
            }
        }

    /** Try authenticated player clients, but never accept a response without usable audio. */
    private suspend fun getStreamUrlFromSignedInClients(videoId: String?): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val id = videoId?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("Video ID is blank")
                val accountResponse = InnerTubeClient.playerSignedIn(id)
                    ?: throw IllegalStateException("No signed-in session or playable signed-in response")
                val detail = "Signed-in ${accountResponse.second.replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() }}"
                resolvePlayerAudio(id, "ACCOUNT", accountResponse.first, detail)
            }
        }

    /** Resolve with the native ANDROID/IOS InnerTube player clients only. */
    suspend fun getStreamUrlFromInnerTube(videoId: String?): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val id = videoId?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("Video ID is blank")
                val response = InnerTubeClient.player(id)
                resolvePlayerAudio(id, "INNERTUBE", response)
            }
        }

    /**
     * WEB_REMIX requires BotGuard player and GVS tokens. Generate both from the local
     * WebView provider, send the player token in serviceIntegrityDimensions, and attach
     * the streaming token to the selected googlevideo URL.
     */
    suspend fun getStreamUrlFromWebRemix(videoId: String?): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val id = videoId?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("Video ID is blank")
                // WEB_REMIX may be selected before the background initialization task finishes.
                NewPipeStreamExtractor.init(com.dsann.music.DsmusicApplication.instance.applicationContext)
                val poToken = QuantunePoTokenProvider.getWebRemixPoToken(id)
                    ?: throw IllegalStateException("WEB_REMIX BotGuard PO token generation failed")
                val response = InnerTubeClient.playerWebRemix(id, poToken)
                resolvePlayerAudio(
                    id,
                    "WEB_REMIX",
                    response,
                    detail = "WEB_REMIX · BotGuard PO token",
                    requireGvsPoToken = true,
                    streamingPoToken = poToken.streamingDataPoToken
                        ?: throw IllegalStateException("WEB_REMIX streaming PO token is missing")
                )
            }
        }

    /** Prefer AAC for the compatibility route; use ordinary NewPipe audio if AAC is absent. */
    suspend fun getCompatibleFallbackStreamUrl(videoId: String?): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val id = videoId?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("Video ID is blank")
                val compatibleUrl = NewPipeStreamExtractor.getFallbackAudioStreamUrl(id)
                    ?.takeIf { it.startsWith("https://", ignoreCase = true) }
                    ?: throw IllegalStateException("NewPipe did not return a compatible AAC stream")
                recordResolvedPlaybackClient(id, "COMPATIBLE", "NewPipe compatible AAC route")
                compatibleUrl
            }
        }

    /**
     * Invalidate a possibly expired/broken stream URL so the next request re-runs extraction.
     */
    fun invalidateStreamUrl(videoId: String?) {
        if (videoId.isNullOrBlank()) return
        streamUrlCache.remove(videoId)
        streamUrlClientCache.remove(videoId)
        streamUrlResolverDetailCache.remove(videoId)
        pendingPlaybackClients.remove(videoId)
        pendingPlaybackNetworks.remove(videoId)
        NewPipeStreamExtractor.clearVideoCache(videoId)
    }

    /**
     * Invalidate all quality-dependent URLs and extracted formats after a bitrate preference change.
     */
    fun invalidateAllStreamUrls() {
        streamSelectionGeneration.incrementAndGet()
        streamUrlCache.clear()
        streamUrlClientCache.clear()
        streamUrlResolverDetailCache.clear()
        pendingPlaybackClients.clear()
        pendingPlaybackNetworks.clear()
        synchronized(activeStreamRequests) {
            activeStreamRequests.clear()
        }
        NewPipeStreamExtractor.clearCache()
    }

    /**
     * Extracts YouTube's native 'loudnessDb' parameter for a given video ID.
     * This metric indicates how much the track deviates from YouTube's target of -14 LUFS.
     */
    suspend fun getLoudnessDb(videoId: String): Result<Float> = withContext(Dispatchers.IO) {
        runCatching {
            android.util.Log.d("YouTubeMusic", "Fetching loudnessDb for videoId: $videoId via playerWebRemix")
            // Using playerWebRemix (Client 67) instead of player (Android/iOS) to bypass HTTP 400 blocks
            val playerJson = InnerTubeClient.playerWebRemix(videoId)
            val playerConfig = playerJson.getAsJsonObject("playerConfig")
            val audioConfig = playerConfig?.getAsJsonObject("audioConfig")
            val loudnessDb = audioConfig?.get("loudnessDb")?.asFloat
            
            if (loudnessDb == null) {
                android.util.Log.w("YouTubeMusic", "Loudness DB not found in playerWebRemix response for $videoId")
                throw Exception("Loudness DB not found in player response")
            } else {
                android.util.Log.d("YouTubeMusic", "Successfully fetched loudnessDb: $loudnessDb for $videoId")
                loudnessDb
            }
        }.onFailure { e ->
            android.util.Log.e("YouTubeMusic", "Failed to fetch loudnessDb for $videoId: ${e.message}", e)
        }
    }

    // ========== Home Feed ==========

    /**
     * Get the YouTube Music home page with personalized recommendations.
     */
    suspend fun home(): Result<HomePage> = withContext(Dispatchers.IO) {
        runCatching {
            kotlinx.coroutines.withTimeout(25000L.milliseconds) {
                val response = InnerTubeClient.browse(browseId = "FEmusic_home")
                InnerTubeParser.parseHomePage(response)
            }
        }
    }

    /**
     * Load more home page sections.
     */
    suspend fun homeContinuation(continuation: String): Result<HomePage> = withContext(Dispatchers.IO) {
        runCatching {
            kotlinx.coroutines.withTimeout(25000L.milliseconds) {
                val response = InnerTubeClient.browse(continuation = continuation)
                InnerTubeParser.parseHomePage(response)
            }
        }
    }

    /**
     * Get the Explore/Charts page.
     */
    suspend fun explore(): Result<HomePage> = withContext(Dispatchers.IO) {
        runCatching {
            kotlinx.coroutines.withTimeout(25000L.milliseconds) {
                val response = InnerTubeClient.browse(browseId = "FEmusic_explore")
                InnerTubeParser.parseHomePage(response)
            }
        }
    }

    /**
     * Load the dedicated YouTube Music moods-and-genres catalogue used by Search.
     * This browse surface is separate from Home's chips.
     */
    suspend fun moodsAndGenres(): Result<List<HomeCategory>> = withContext(Dispatchers.IO) {
        runCatching {
            kotlinx.coroutines.withTimeout(25000L.milliseconds) {
                val response = InnerTubeClient.browse(browseId = "FEmusic_moods_and_genres")
                val categories = InnerTubeParser.parseMoodsAndGenres(response)
                if (categories.isEmpty()) {
                    throw java.io.IOException("YouTube Music returned no moods or genres.")
                }
                categories
            }
        }
    }

    // ========== Albums ==========

    /**
     * Get an album's details and songs.
     */
    suspend fun album(browseId: String): Result<AlbumPage> = withContext(Dispatchers.IO) {
        runCatching {
            val response = InnerTubeClient.browse(browseId = browseId)
            InnerTubeParser.parseAlbumPage(response, browseId)
                ?: throw Exception("Failed to parse album $browseId")
        }
    }

    // ========== Artists ==========

    /**
     * Get an artist's page with songs, albums, etc.
     */
    suspend fun artist(browseId: String): Result<ArtistPage> = withContext(Dispatchers.IO) {
        runCatching {
            val response = InnerTubeClient.browse(browseId = browseId)

            // Parse artist header
            val header = response.path("header.musicImmersiveHeaderRenderer")?.asJsonObject
                ?: response.path("header.musicVisualHeaderRenderer")?.asJsonObject
                ?: response.path("header.musicHeaderRenderer")?.asJsonObject

            val title = header?.path("title.runs.0.text")?.asString ?: "Unknown Artist"
            val thumbnail = header?.path("thumbnail.musicThumbnailRenderer.thumbnail.thumbnails")
                ?.asJsonArray?.lastOrNull()?.asJsonObject?.get("url")?.asString
                ?: header?.path("foregroundThumbnail.musicThumbnailRenderer.thumbnail.thumbnails")
                    ?.asJsonArray?.lastOrNull()?.asJsonObject?.get("url")?.asString
                ?: header?.path("avatar.musicThumbnailRenderer.thumbnail.thumbnails")
                    ?.asJsonArray?.lastOrNull()?.asJsonObject?.get("url")?.asString
                ?: response.path("header.musicHeaderRenderer.thumbnail.musicThumbnailRenderer.thumbnail.thumbnails")
                    ?.asJsonArray?.lastOrNull()?.asJsonObject?.get("url")?.asString
                ?: response.path("header.musicHeaderRenderer.avatar.musicThumbnailRenderer.thumbnail.thumbnails")
                    ?.asJsonArray?.lastOrNull()?.asJsonObject?.get("url")?.asString
            val finalThumbnail = InnerTubeParser.getHighResThumbnailUrl(thumbnail)
            val description = header?.path("description.runs.0.text")?.asString

            val subCount = header?.path("subtitle.runs")?.asJsonArray
                ?.joinToString("") { run ->
                    run.takeIf { run.isJsonObject }?.asJsonObject?.get("text")?.asString ?: ""
                }?.takeIf { it.isNotBlank() }
                ?: header?.path("subscriptionButton.subscribeButtonRenderer.subscriberCountWithConfirm.runs.0.text")?.asString
                ?: header?.path("subscriptionButton.subscribeButtonRenderer.subscriberCountText.runs.0.text")?.asString

            val additionalInfo = header?.path("additionalInfo.runs")?.asJsonArray
                ?.joinToString("") { run ->
                    run.takeIf { run.isJsonObject }?.asJsonObject?.get("text")?.asString ?: ""
                }?.takeIf { it.isNotBlank() }

            var combinedSubCount = subCount ?: ""
            if (!additionalInfo.isNullOrEmpty()) {
                if (combinedSubCount.isNotEmpty() && !combinedSubCount.contains(additionalInfo)) {
                    combinedSubCount = "$combinedSubCount • $additionalInfo"
                } else if (combinedSubCount.isEmpty()) {
                    combinedSubCount = additionalInfo
                }
            }

            // Regex extraction from description as a solid fallback
            if (description != null && !combinedSubCount.lowercase().contains("monthly")) {
                val regex = Regex("([0-9a-zA-Z.,]+)\\s*(monthly listeners|monthly audience|listeners|audience)", RegexOption.IGNORE_CASE)
                val match = regex.find(description)
                if (match != null) {
                    val count = match.groupValues[1]
                    val label = match.groupValues[2]
                    val suffix = if (label.lowercase().contains("listener")) "Monthly Listeners" else "Monthly Audience"
                    combinedSubCount = if (combinedSubCount.isNotEmpty()) {
                        "$combinedSubCount • $count $suffix"
                    } else {
                        "$count $suffix"
                    }
                }
            }

            // Extract subscription status
            val isSubscribed = header?.path("subscriptionButton.subscribeButtonRenderer.subscribed")?.asBoolean ?: false

            // Parse content sections (reuse home section parser)
            val homePage = InnerTubeParser.parseHomePage(response)

            ArtistPage(
                artist = OnlineArtist(
                    browseId = browseId,
                    title = title,
                    thumbnailUrl = finalThumbnail,
                    subscriberCount = combinedSubCount.takeIf { it.isNotBlank() },
                    isSubscribed = isSubscribed
                ),
                sections = homePage.sections,
                description = description
            )
        }
    }

    // ========== Playlists ==========

    /**
     * Get a playlist's details and songs.
     */
    suspend fun playlist(playlistId: String): Result<PlaylistPage> = withContext(Dispatchers.IO) {
        runCatching {
            val isPodcast = playlistId.startsWith("MPSP")
            val browseId = if (isPodcast) playlistId else "VL$playlistId"
            val response = InnerTubeClient.browse(browseId = browseId)

            val editableHeader = InnerTubeParser.findFirstObject(response, "musicEditablePlaylistDetailHeaderRenderer")
            val editHeader = editableHeader?.let {
                InnerTubeParser.findFirstObject(it, "musicPlaylistEditHeaderRenderer")
            }
            val header = InnerTubeParser.findFirstObject(response, "musicResponsiveHeaderRenderer")
                ?: response.path(
                    "contents.twoColumnBrowseResultsRenderer.tabs.0.tabRenderer.content.sectionListRenderer.contents.0.musicEditablePlaylistDetailHeaderRenderer.header.musicResponsiveHeaderRenderer"
                )?.asJsonObject
                ?: response.path(
                    "contents.singleColumnBrowseResultsRenderer.tabs.0.tabRenderer.content.sectionListRenderer.contents.0.musicEditablePlaylistDetailHeaderRenderer.header.musicResponsiveHeaderRenderer"
                )?.asJsonObject

            val title = header?.path("title.runs.0.text")?.asString ?: "Playlist"
            val authorRun = header?.path("straplineTextOne.runs.0")?.asJsonObject
            val author = authorRun?.let {
                OnlineArtistRef(
                    name = it.get("text")?.asString ?: "",
                    id = it.path("navigationEndpoint.browseEndpoint.browseId")?.asString
                )
            }
            val thumbnail = InnerTubeParser.getHighResThumbnailUrl(
                header?.path("thumbnail.musicThumbnailRenderer.thumbnail.thumbnails")
                    ?.asJsonArray?.lastOrNull()?.asJsonObject?.get("url")?.asString
            )
            val songCount = header?.path("secondSubtitle.runs.0.text")?.asString

            // Parse songs
            var songContents = response.path(
                "contents.twoColumnBrowseResultsRenderer.secondaryContents.sectionListRenderer.contents.0.musicPlaylistShelfRenderer.contents"
            )?.asJsonArray
            if (songContents == null) {
                songContents = response.path(
                    "contents.singleColumnBrowseResultsRenderer.tabs.0.tabRenderer.content.sectionListRenderer.contents.0.musicPlaylistShelfRenderer.contents"
                )?.asJsonArray
            }

            val songs = mutableListOf<OnlineSong>()
            if (isPodcast) {
                songs.addAll(InnerTubeParser.parsePodcastEpisodes(response))
                if (songs.isEmpty()) {
                    songs.addAll(
                        InnerTubeParser.parseSearchResponse(response).items
                            .filterIsInstance<SearchItem.Song>()
                            .map { it.song }
                            .filter { it.isEpisode }
                    )
                }
            } else songContents?.forEach { item ->
                val obj = item.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                val renderer = obj.getAsJsonObject("musicResponsiveListItemRenderer") ?: return@forEach
                val flexColumns = renderer.getAsJsonArray("flexColumns")
                val songTitle = flexColumns.getOrNull(0)?.asJsonObject
                    ?.path("musicResponsiveListItemFlexColumnRenderer.text.runs.0.text")?.asString ?: return@forEach
                val videoId = renderer.path("overlay.musicItemThumbnailOverlayRenderer.content.musicPlayButtonRenderer.playNavigationEndpoint.watchEndpoint.videoId")?.asString
                    ?: renderer.path("navigationEndpoint.watchEndpoint.videoId")?.asString
                    ?: flexColumns.getOrNull(0)?.asJsonObject
                        ?.path("musicResponsiveListItemFlexColumnRenderer.text.runs.0.navigationEndpoint.watchEndpoint.videoId")?.asString
                    ?: return@forEach
                val subtitleRuns = flexColumns.getOrNull(1)?.asJsonObject
                    ?.path("musicResponsiveListItemFlexColumnRenderer.text.runs")?.asJsonArray
                val artistText = subtitleRuns?.joinToString("") { run ->
                    run.takeIf { it.isJsonObject }?.asJsonObject?.get("text")?.asString ?: ""
                } ?: ""
                val fixedColumns = renderer.getAsJsonArray("fixedColumns")
                val duration = fixedColumns?.getOrNull(0)?.asJsonObject
                    ?.path("musicResponsiveListItemFixedColumnRenderer.text.runs.0.text")?.asString
                val songThumbnail = InnerTubeParser.getHighResThumbnailUrl(
                    renderer.path("thumbnail.musicThumbnailRenderer.thumbnail.thumbnails")
                        ?.asJsonArray?.lastOrNull()?.asJsonObject?.get("url")?.asString
                )

                songs.add(OnlineSong(
                    videoId = videoId,
                    title = songTitle,
                    artist = artistText.trim(),
                    duration = duration,
                    durationMs = parseDuration(duration),
                    thumbnailUrl = songThumbnail,
                    viewCount = InnerTubeParser.extractViewCount(renderer)
                ))
            }

            var currentContinuation = response.path(
                "contents.twoColumnBrowseResultsRenderer.secondaryContents.sectionListRenderer.contents.0.musicPlaylistShelfRenderer.continuations.0.nextContinuationData.continuation"
            )?.asString
            if (currentContinuation == null) {
                currentContinuation = response.path(
                    "contents.singleColumnBrowseResultsRenderer.tabs.0.tabRenderer.content.sectionListRenderer.contents.0.musicPlaylistShelfRenderer.continuations.0.nextContinuationData.continuation"
                )?.asString
            }
            if (currentContinuation == null && isPodcast) {
                currentContinuation = InnerTubeParser.findFirstObject(response, "musicShelfRenderer")
                    ?.path("continuations.0.nextContinuationData.continuation")?.asString
            }

            val descriptionText = header?.path("description.runs")?.asJsonArray
                ?.joinToString("") { run ->
                    run.takeIf { it.isJsonObject }?.asJsonObject?.get("text")?.asString.orEmpty()
                }?.takeIf { it.isNotBlank() }
                ?: header?.path("description.simpleText")?.asString
                ?: header?.path("description.text")?.asString
            val editable = editableHeader != null && !InnerTubeClient.cookie.isNullOrBlank()
            val privacy = editHeader?.get("privacy")?.asString
                ?: editableHeader?.path("privacy")?.asString

            PlaylistPage(
                playlist = OnlinePlaylist(
                    playlistId = playlistId.removePrefix("VL"),
                    title = title,
                    author = author,
                    songCount = songCount ?: "${songs.size} songs",
                    thumbnailUrl = thumbnail,
                    isPodcast = isPodcast,
                    viewCount = InnerTubeParser.extractViewCount(header)
                ),
                songs = songs.distinctBy { it.videoId },
                continuation = currentContinuation,
                description = descriptionText,
                isOwned = editable,
                privacy = privacy
            )
        }
    }

    /**
     * Fetch the next page of a playlist's tracks.
     */
    suspend fun playlistContinuation(
        continuation: String
    ): Result<Pair<List<OnlineSong>, String?>> = withContext(Dispatchers.IO) {
        runCatching {
            require(continuation.isNotBlank()) { "Missing playlist continuation token" }
            val response = InnerTubeClient.browse(continuation = continuation)
            InnerTubeParser.parsePlaylistContinuationSongs(response)
        }
    }

    // ========== Lyrics ==========

    /**
     * Fetch lyrics for a song by first getting the lyrics browseId from the next endpoint,
     * then fetching the actual lyrics via browse.
     */
    suspend fun lyrics(videoId: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val nextResponse = InnerTubeClient.next(videoId)
            val tabs = nextResponse.path("contents.singleColumnMusicWatchNextResultsRenderer.tabbedRenderer.watchNextTabbedResultsRenderer.tabs")?.asJsonArray

            // Lyrics tab is typically the second tab (index 1)
            var lyricsBrowseId: String? = null
            tabs?.forEach { tab ->
                val tabRenderer = tab.asJsonObject?.getAsJsonObject("tabRenderer")
                val endpoint = tabRenderer?.path("endpoint.browseEndpoint")?.asJsonObject
                val browseId = endpoint?.get("browseId")?.asString
                if (browseId != null && browseId.startsWith("MPLYt")) {
                    lyricsBrowseId = browseId
                }
            }

            if (lyricsBrowseId == null) throw IllegalStateException("No lyrics available for $videoId")

            val lyricsResponse = InnerTubeClient.browse(lyricsBrowseId)
            InnerTubeParser.parseLyrics(lyricsResponse)
        }
    }

    // ========== Start Radio ==========

    /**
     * Start a radio (mix) based on a song, returning the full auto-generated playlist.
     */
    suspend fun startRadio(videoId: String): Result<List<OnlineSong>> = withContext(Dispatchers.IO) {
        runCatching {
            val playlistId = "RDAMVM$videoId"
            val response = InnerTubeClient.next(videoId, playlistId = playlistId)
            val songs = mutableListOf<OnlineSong>()

            val playlistContents = response.path("contents.singleColumnMusicWatchNextResultsRenderer.tabbedRenderer.watchNextTabbedResultsRenderer.tabs.0.tabRenderer.content.musicQueueRenderer.content.playlistPanelRenderer.contents")?.asJsonArray

            playlistContents?.forEach { content ->
                val renderer = content.asJsonObject.getAsJsonObject("playlistPanelVideoRenderer") ?: return@forEach
                val id = renderer.get("videoId")?.asString ?: return@forEach
                val titleText = renderer.path("title.runs.0.text")?.asString ?: return@forEach
                val shortByline = renderer.path("shortBylineText.runs")?.asJsonArray
                    ?.joinToString("") { it.asJsonObject.get("text")?.asString ?: "" } ?: ""
                val lengthText = renderer.path("lengthText.runs.0.text")?.asString
                val thumb = InnerTubeParser.getHighResThumbnailUrl(
                    renderer.path("thumbnail.thumbnails")
                        ?.asJsonArray?.lastOrNull()?.asJsonObject?.get("url")?.asString
                )

                songs.add(OnlineSong(
                    videoId = id,
                    title = titleText,
                    artist = shortByline.trim(),
                    duration = lengthText,
                    durationMs = parseDuration(lengthText),
                    thumbnailUrl = thumb,
                    viewCount = InnerTubeParser.extractViewCount(renderer)
                ))
            }
            songs
        }
    }

    // ========== Playlist Management ==========

    /**
     * Create a new playlist on the user's YouTube Music account.
     */
    suspend fun createPlaylist(
        title: String,
        description: String = "",
        privacyStatus: String = "PRIVATE",
        videoIds: List<String> = emptyList()
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val response = InnerTubeClient.createPlaylist(title, description, privacyStatus, videoIds)
            response.get("playlistId")?.asString ?: throw IllegalStateException("Failed to create playlist")
        }
    }

    /**
     * Edit title, description and visibility of a playlist owned by the connected account.
     */
    suspend fun editPlaylist(
        playlistId: String,
        title: String? = null,
        description: String? = null,
        privacyStatus: String? = null
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            check(!InnerTubeClient.cookie.isNullOrBlank()) { "Connect your YouTube Music account first." }
            InnerTubeClient.editPlaylist(playlistId, title, description, privacyStatus)
            Unit
        }
    }

    /**
     * Delete a playlist from the user's YouTube Music library.
     */
    suspend fun deletePlaylist(playlistId: String): Result<Boolean> = withContext(Dispatchers.IO) {
        runCatching {
            require(playlistId.isNotBlank()) { "Playlist ID is missing." }
            check(!InnerTubeClient.cookie.isNullOrBlank()) {
                "Connect your YouTube Music account first."
            }
            val response = InnerTubeClient.deletePlaylist(playlistId)
            response.getAsJsonObject("error")?.let { error ->
                throw IllegalStateException(
                    error.get("message")?.asString ?: "YouTube Music could not delete this playlist."
                )
            }
            if (response.entrySet().isEmpty()) {
                throw IllegalStateException("YouTube Music returned an empty delete response.")
            }
            true
        }
    }

    /**
     * Add songs to an existing YouTube Music playlist.
     */
    suspend fun addToPlaylist(playlistId: String, videoIds: List<String>): Result<Boolean> = withContext(Dispatchers.IO) {
        runCatching {
            val response = InnerTubeClient.addToPlaylist(playlistId, videoIds)
            response.has("status") || response.has("playlistEditResults") || response.has("responseContext")
        }
    }

    // ========== Subscriptions ==========

    suspend fun subscribeArtist(channelId: String): Result<Boolean> = withContext(Dispatchers.IO) {
        runCatching {
            val response = InnerTubeClient.subscribe(channelId)
            if (response.has("error")) {
                val errorMsg = response.getAsJsonObject("error")?.get("message")?.asString ?: "Subscription failed"
                throw Exception(errorMsg)
            }
            if (response.entrySet().isEmpty()) {
                throw Exception("Empty response from subscribe API")
            }
            true
        }
    }

    /**
     * Unsubscribe from an artist on YouTube Music.
     */
    suspend fun unsubscribeArtist(channelId: String): Result<Boolean> = withContext(Dispatchers.IO) {
        runCatching {
            val response = InnerTubeClient.unsubscribe(channelId)
            if (response.has("error")) {
                val errorMsg = response.getAsJsonObject("error")?.get("message")?.asString ?: "Unsubscription failed"
                throw Exception(errorMsg)
            }
            if (response.entrySet().isEmpty()) {
                throw Exception("Empty response from unsubscribe API")
            }
            true
        }
    }

    // ========== Related / Next ==========

    /**
     * Get related songs for a given video.
     */
    suspend fun relatedSongs(videoId: String): Result<List<OnlineSong>> = withContext(Dispatchers.IO) {
        runCatching {
            val response = InnerTubeClient.next(videoId)
            val songs = mutableListOf<OnlineSong>()

            val tabs = response.path("contents.singleColumnMusicWatchNextResultsRenderer.tabbedRenderer.watchNextTabbedResultsRenderer.tabs")?.asJsonArray
            val upNextTab = tabs?.getOrNull(0)?.asJsonObject
            val playlistContents = upNextTab?.path("tabRenderer.content.musicQueueRenderer.content.playlistPanelRenderer.contents")?.asJsonArray

            playlistContents?.forEach { content ->
                val renderer = content.asJsonObject.getAsJsonObject("playlistPanelVideoRenderer") ?: return@forEach
                val id = renderer.get("videoId")?.asString ?: return@forEach
                val titleText = renderer.path("title.runs.0.text")?.asString ?: return@forEach
                val shortByline = renderer.path("shortBylineText.runs")?.asJsonArray
                    ?.joinToString("") { it.asJsonObject.get("text")?.asString ?: "" } ?: ""
                val lengthText = renderer.path("lengthText.runs.0.text")?.asString
                val thumb = InnerTubeParser.getHighResThumbnailUrl(
                    renderer.path("thumbnail.thumbnails")
                        ?.asJsonArray?.lastOrNull()?.asJsonObject?.get("url")?.asString
                )

                songs.add(OnlineSong(
                    videoId = id,
                    title = titleText,
                    artist = shortByline.trim(),
                    duration = lengthText,
                    durationMs = parseDuration(lengthText),
                    thumbnailUrl = thumb,
                    viewCount = InnerTubeParser.extractViewCount(renderer)
                ))
            }
            songs
        }
    }

    // ========== Library & Account ==========

    /**
     * Browse a specific section using browseId and params.
     * Often returns a list of items similar to a playlist or artist page.
     * For simplicity, we can parse it as a PlaylistPage if it contains items.
     */
    suspend fun section(browseId: String, params: String?): Result<HomeSection> = withContext(Dispatchers.IO) {
        runCatching {
            val response = InnerTubeClient.browse(browseId = browseId, params = params)
            // A section often has the same structure as a playlist (a list of items)
            InnerTubeParser.parseSectionPage(response) ?: throw Exception("Failed to parse section")
        }
    }

    /**
     * Fetch the current user's profile details (name, avatar)
     */
    suspend fun accountProfile(): Result<UserProfile> = withContext(Dispatchers.IO) {
        runCatching {
            val response = InnerTubeClient.accountMenu()
            InnerTubeParser.parseAccountProfile(response)
                ?: throw Exception("Failed to parse user profile")
        }
    }

    /**
     * Fetch user's library playlists
     */
    suspend fun libraryPlaylists(): Result<List<OnlinePlaylist>> = withContext(Dispatchers.IO) {
        runCatching {
            val response = InnerTubeClient.browse(browseId = "FEmusic_liked_playlists")
            val list = InnerTubeParser.parseLibraryPlaylists(response).toMutableList()
            var continuation = InnerTubeParser.extractLibraryContinuation(response)
            var iterations = 0
            while (continuation != null && iterations < 25) {
                iterations++
                try {
                    val nextResponse = InnerTubeClient.browse(continuation = continuation)
                    val (items, nextToken) = InnerTubeParser.extractContinuationItemsAndNextToken(nextResponse)
                    if (items != null && items.size() > 0) {
                        list.addAll(InnerTubeParser.parseLibraryPlaylistsList(items))
                    }
                    continuation = nextToken
                } catch (e: Exception) {
                    Log.e("YouTubeMusic", "Error fetching playlist continuation", e)
                    break
                }
            }
            list
        }
    }

    /**
     * Fetch user's library artists (followed/subscribed artists)
     */
    suspend fun libraryArtists(): Result<List<OnlineArtist>> = withContext(Dispatchers.IO) {
        runCatching {
            val response = InnerTubeClient.browse(browseId = "FEmusic_library_corpus_artists")
            val list = InnerTubeParser.parseLibraryArtists(response).toMutableList()
            var continuation = InnerTubeParser.extractLibraryContinuation(response)
            var iterations = 0
            while (continuation != null && iterations < 25) {
                iterations++
                try {
                    val nextResponse = InnerTubeClient.browse(continuation = continuation)
                    val (items, nextToken) = InnerTubeParser.extractContinuationItemsAndNextToken(nextResponse)
                    if (items != null && items.size() > 0) {
                        list.addAll(InnerTubeParser.parseLibraryArtistsList(items))
                    }
                    continuation = nextToken
                } catch (e: Exception) {
                    Log.e("YouTubeMusic", "Error fetching artist continuation", e)
                    break
                }
            }
            list
        }
    }

    suspend fun libraryAlbums(): Result<List<OnlineAlbum>> = withContext(Dispatchers.IO) {
        runCatching {
            val response = InnerTubeClient.browse(browseId = "FEmusic_library_corpus_albums")
            val list = InnerTubeParser.parseLibraryAlbums(response).toMutableList()
            var continuation = InnerTubeParser.extractLibraryContinuation(response)
            var iterations = 0
            while (continuation != null && iterations < 25) {
                iterations++
                try {
                    val nextResponse = InnerTubeClient.browse(continuation = continuation)
                    val (items, nextToken) = InnerTubeParser.extractContinuationItemsAndNextToken(nextResponse)
                    if (items != null && items.size() > 0) {
                        list.addAll(InnerTubeParser.parseLibraryAlbumsList(items))
                    }
                    continuation = nextToken
                } catch (e: Exception) {
                    Log.e("YouTubeMusic", "Error fetching album continuation", e)
                    break
                }
            }
            list
        }
    }

    /**
     * Fetch user's library podcasts (subscribed podcasts)
     */
    suspend fun libraryPodcasts(): Result<List<OnlinePlaylist>> = withContext(Dispatchers.IO) {
        runCatching {
            val response = InnerTubeClient.browse(browseId = "FEmusic_library_corpus_podcasts")
            val list = InnerTubeParser.parseLibraryPlaylists(response).toMutableList()
            var continuation = InnerTubeParser.extractLibraryContinuation(response)
            var iterations = 0
            while (continuation != null && iterations < 25) {
                iterations++
                try {
                    val nextResponse = InnerTubeClient.browse(continuation = continuation)
                    val (items, nextToken) = InnerTubeParser.extractContinuationItemsAndNextToken(nextResponse)
                    if (items != null && items.size() > 0) {
                        list.addAll(InnerTubeParser.parseLibraryPlaylistsList(items))
                    }
                    continuation = nextToken
                } catch (e: Exception) {
                    Log.e("YouTubeMusic", "Error fetching podcast continuation", e)
                    break
                }
            }
            list
        }
    }

    /**
     * Prefetch a stream in background to speed up playback switches
     */
    fun prefetchStream(videoId: String?) {
        if (videoId.isNullOrEmpty()) return
        com.dsann.music.data.innertube.NewPipeStreamExtractor.prefetchBatch(
            listOf(videoId), 
            com.dsann.music.data.innertube.NewPipeStreamExtractor.PrefetchPriority.LOW
        )
    }

    /**
     * High level convenience to kick off pre-caching for upcoming track
     */
    fun preCacheNextSong(song: com.dsann.music.model.SongItem) {
        prefetchStream(song.videoId)
    }

    // ========== Auth / Account ==========

    /**
     * Fetch the authenticated user's YouTube Music listening history.
     */
    suspend fun history(): Result<List<OnlineSong>> = withContext(Dispatchers.IO) {
        runCatching {
            val response = InnerTubeClient.browse("FEmusic_history")
            InnerTubeParser.parseHistory(response)
        }
    }

    /**
     * Set authentication cookie for logged-in features.
     */
    fun setCookie(cookie: String?) {
        InnerTubeClient.cookie = cookie
    }

    // ========== Utility ==========

    private fun parseDuration(duration: String?): Long {
        if (duration == null) return 0
        return try {
            val parts = duration.split(":")
            when (parts.size) {
                2 -> (parts[0].toLong() * 60 + parts[1].toLong()) * 1000
                3 -> (parts[0].toLong() * 3600 + parts[1].toLong() * 60 + parts[2].toLong()) * 1000
                else -> 0
            }
        } catch (_: Exception) { 0 }
    }

    @JvmStatic
    fun fetchAndAppendRelatedSongs(viewModel: com.dsann.music.viewmodel.PlayerSharedViewModel, videoId: String) {
        if (!viewModel.isAutoplayEnabled()) return
        kotlinx.coroutines.CoroutineScope(Dispatchers.Main).launch {
            try {
                val result = relatedSongs(videoId)
                result.onSuccess { related ->
                    related.forEach { onlineSong ->
                        val songItem = com.dsann.music.model.SongItem.createOnlineSong(
                            onlineSong.videoId,
                            onlineSong.title,
                            onlineSong.artist,
                            "", // streamUrl placeholder
                            onlineSong.durationMs,
                            onlineSong.thumbnailUrl,
                            onlineSong.artistId,
                            viewCount = onlineSong.viewCount
                        ).apply {
                            isAutoplayRecommendation = true
                        }
                        viewModel.addToQueue(songItem)
                    }
                    Log.d(TAG, "Successfully auto-appended ${related.size} related songs to queue.")
                    viewModel.playNextSong(true)
                }
                result.onFailure { e ->
                    Log.e(TAG, "Failed to fetch related songs for auto-queue", e)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error fetching related songs", e)
            }
        }
    }

    enum class LikeStatus {
        LIKE, DISLIKE, INDIFFERENT
    }

    /**
     * Update the like status of a song on YouTube Music.
     */
    suspend fun updateLikeStatus(videoId: String, status: LikeStatus): Result<Boolean> = withContext(Dispatchers.IO) {
        runCatching {
            val response = when (status) {
                LikeStatus.LIKE -> InnerTubeClient.like(videoId)
                LikeStatus.DISLIKE -> InnerTubeClient.dislike(videoId)
                LikeStatus.INDIFFERENT -> InnerTubeClient.removeLike(videoId)
            }
            response.has("actions") || response.has("responseContext")
        }
    }

    /**
     * Fetch the user's authentic last watched position for a track to sync cross-device resumes.
     */
    suspend fun getPlaybackPosition(videoId: String): Result<Long> = withContext(Dispatchers.IO) {
        runCatching {
            val response = InnerTubeClient.playerWebRemix(videoId)
            val startSeconds = response.path("playerConfig.playbackStartConfig.startSeconds")?.asLong ?: 0L
            startSeconds * 1000L
        }
    }
}
