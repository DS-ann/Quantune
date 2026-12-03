package com.dsann.music.viewmodel.lyrics

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.LruCache
import com.dsann.music.data.lyrics.LrcParser
import com.dsann.music.data.lyrics.LyricLine
import com.dsann.music.data.lyrics.LyricsRepository
import com.dsann.music.data.lyrics.LyricsResult
import com.dsann.music.data.lyrics.LyricsState
import com.dsann.music.model.SongItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executors

/**
 * Handles lyrics state, fetch, and retry flows for player view models.
 * Kotlin + StateFlow implementation for modern reactive architecture.
 */
class PlayerLyricsStateController(private val logTag: String) {
    private companion object {
        const val DEFAULT_PROVIDER = "KuGou"

        // Parsing stays off the UI thread. A single daemon worker avoids spawning
        // competing CPU-heavy parser threads on memory-constrained devices.
        val LYRICS_PARSE_EXECUTOR = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "DSMusicLyricsParser").apply { isDaemon = true }
        }

        // Constructing LyricsRepository also constructs the provider router and its
        // provider instances. Keep first-use initialization away from the main thread.
        val LYRICS_REPOSITORY_EXECUTOR = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "DSMusicLyricsRepositoryInit").apply { isDaemon = true }
        }
    }

    @Volatile private var activeLyricsSongId: Long? = null
    @Volatile private var providerResultsSongId: Long? = null
    @Volatile private var providerSelectionGeneration: Long = 0L
    @Volatile private var lyricsRequestGeneration: Long = 0L
    private val mainHandler = Handler(Looper.getMainLooper())
    private val parsedLyricsCache = object : LruCache<String, List<LyricLine>>(512 * 1024) {
        override fun sizeOf(key: String, value: List<LyricLine>): Int {
            val lineBytes = value.sumOf { line ->
                96L + line.content.length * 2L + line.words.size * 48L
            }
            return (key.length * 2L + lineBytes)
                .coerceAtMost(Int.MAX_VALUE.toLong())
                .toInt()
                .coerceAtLeast(1)
        }
    }

    private fun beginLyricsRequest(): Long {
        lyricsRequestGeneration += 1L
        return lyricsRequestGeneration
    }

    private val _syncedLyrics = MutableStateFlow<List<LyricLine>?>(null)
    val syncedLyrics: StateFlow<List<LyricLine>?> = _syncedLyrics.asStateFlow()

    private val _plainLyrics = MutableStateFlow<String?>(null)
    val plainLyrics: StateFlow<String?> = _plainLyrics.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _error = MutableStateFlow<Throwable?>(null)
    val error: StateFlow<Throwable?> = _error.asStateFlow()

    private val _isLyricsModeEnabled = MutableStateFlow(false)
    val isLyricsModeEnabled: StateFlow<Boolean> = _isLyricsModeEnabled.asStateFlow()

    private val _lyricsState = MutableStateFlow(LyricsState.IDLE)
    val lyricsState: StateFlow<LyricsState> = _lyricsState.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)

    private val _providerResults = MutableStateFlow<Map<String, LyricsResult>>(emptyMap())
    val providerResults: StateFlow<Map<String, LyricsResult>> = _providerResults.asStateFlow()

    private val _selectedProvider = MutableStateFlow<String?>(null)
    val selectedProvider: StateFlow<String?> = _selectedProvider.asStateFlow()

    // Provider whose payload is currently rendered. Kept separate from the user's
    // explicit provider selection so automatic upgrades do not stop provider ranking.
    private val _displayedProvider = MutableStateFlow<String?>(null)
    val displayedProvider: StateFlow<String?> = _displayedProvider.asStateFlow()

    val shouldShowLyrics: Boolean get() = _isLyricsModeEnabled.value

    fun setLyricsModeEnabled(enabled: Boolean) {
        _isLyricsModeEnabled.value = enabled
    }

    fun clearForSongChange(song: SongItem? = null) {
        beginLyricsRequest()
        activeLyricsSongId = song?.id
        providerResultsSongId = song?.id
        providerSelectionGeneration += 1L
        _syncedLyrics.value = null
        _plainLyrics.value = null
        _error.value = null
        _isLoading.value = false
        _lyricsState.value = LyricsState.IDLE
        _statusMessage.value = null
        _providerResults.value = emptyMap()
        _selectedProvider.value = null
        _displayedProvider.value = null
    }

    fun fetchLyrics(
        context: Context,
        song: SongItem?,
        bypassNegativeCache: Boolean = false
    ) {
        if (song == null) return

        val requestGeneration = beginLyricsRequest()
        activeLyricsSongId = song.id
        providerResultsSongId = song.id
        providerSelectionGeneration += 1L

        // Reset and expose the loading state immediately. Repository initialization is
        // deliberately deferred because it builds all lyric providers synchronously.
        _lyricsState.value = LyricsState.IDLE
        _syncedLyrics.value = null
        _plainLyrics.value = null
        _error.value = null
        _providerResults.value = emptyMap()
        _selectedProvider.value = null

        setLyricsState(LyricsState.FETCHING)
        _statusMessage.value = "Searching for lyrics..."

        val callback = createCallback(
            requestSongId = song.id,
            keepExistingLyricsOnNotFound = true,
            instrumentalMessage = "Instrumental track - no vocals",
            logUpgrades = true,
            requestGeneration = requestGeneration
        )
        val appContext = context.applicationContext

        LYRICS_REPOSITORY_EXECUTOR.execute {
            try {
                if (!isActiveCallback(song.id, null, requestGeneration)) {
                    return@execute
                }
                val repository = LyricsRepository.getInstance(appContext)
                // A newer song/request may have arrived while the provider graph was built.
                if (!isActiveCallback(song.id, null, requestGeneration)) {
                    return@execute
                }
                repository.cancelCurrent()
                repository.fetchLyrics(
                    song.title,
                    song.artist,
                    song.albumName,
                    song.duration,
                    song.path,
                    callback,
                    song.videoId,
                    bypassNegativeCache
                )
            } catch (error: Exception) {
                mainHandler.post {
                    if (!isActiveCallback(song.id, null, requestGeneration)) {
                        return@post
                    }
                    _lyricsState.value = LyricsState.FAILED
                    _isLoading.value = false
                    _error.value = error
                    _statusMessage.value = null
                }
            }
        }
    }

    fun retryLyrics(context: Context, song: SongItem?) {
        if (song == null) return

        val requestGeneration = beginLyricsRequest()
        activeLyricsSongId = song.id
        providerResultsSongId = song.id
        providerSelectionGeneration += 1L

        // Reset state immediately; repository construction and provider setup stay off-main.
        _syncedLyrics.value = null
        _plainLyrics.value = null
        _error.value = null
        _lyricsState.value = LyricsState.IDLE
        _providerResults.value = emptyMap()
        _selectedProvider.value = null

        setLyricsState(LyricsState.FETCHING)
        _statusMessage.value = "Retrying all sources..."

        val callback = createCallback(
            requestSongId = song.id,
            keepExistingLyricsOnNotFound = false,
            instrumentalMessage = "Instrumental track",
            logUpgrades = false,
            requestGeneration = requestGeneration
        )
        val appContext = context.applicationContext
        LYRICS_REPOSITORY_EXECUTOR.execute {
            try {
                if (!isActiveCallback(song.id, null, requestGeneration)) {
                    return@execute
                }
                val repository = LyricsRepository.getInstance(appContext)
                if (!isActiveCallback(song.id, null, requestGeneration)) {
                    return@execute
                }
                repository.cancelProviderFetch()
                repository.retryLyrics(
                    song.title,
                    song.artist,
                    song.albumName,
                    song.duration,
                    song.path,
                    callback,
                    song.videoId
                )
            } catch (error: Exception) {
                mainHandler.post {
                    if (!isActiveCallback(song.id, null, requestGeneration)) {
                        return@post
                    }
                    _lyricsState.value = LyricsState.FAILED
                    _isLoading.value = false
                    _error.value = error
                    _statusMessage.value = null
                }
            }
        }
    }

    fun selectProvider(context: Context, song: SongItem?, providerName: String) {
        if (song == null || providerName.isBlank()) return
        // Never apply a provider payload that belongs to a different track. The
        // picker can briefly outlive a queue transition while Compose is recomposing.
        if (providerResultsSongId != song.id) {
            providerResultsSongId = song.id
            _providerResults.value = emptyMap()
            _selectedProvider.value = null
        }
        val result = _providerResults.value[providerName]

        // Reuse an in-memory result only when its payload is still present. Results marked as
        // payloadClearedForMemory deliberately go through the single-provider fetch below.
        if (result != null && result.hasLyrics() && !result.payloadClearedForMemory) {
            val requestGeneration = beginLyricsRequest()
            activeLyricsSongId = song.id
            providerSelectionGeneration += 1L
            val selectionRequestGeneration = providerSelectionGeneration
            // The cached result can be displayed immediately. Cancel any background provider
            // sweep asynchronously so a cold repository cannot block this selection tap.
            val appContext = context.applicationContext
            LYRICS_REPOSITORY_EXECUTOR.execute {
                runCatching {
                    LyricsRepository.getInstance(appContext).cancelProviderFetch()
                }.onFailure {
                    Log.w(logTag, "Could not cancel background lyrics provider fetch", it)
                }
            }
            val compacted = _providerResults.value.toMutableMap()
            clearInactiveProviderPayloads(compacted, providerName)
            _providerResults.value = compacted

            _syncedLyrics.value = null
            _plainLyrics.value = null
            _selectedProvider.value = providerName
            applyLyricsResult(
                result = result,
                requestSongId = song.id,
                selectionRequestGeneration = selectionRequestGeneration,
                requestGeneration = requestGeneration
            ) {
                _lyricsState.value = LyricsState.SUCCESS
                _isLoading.value = false
                _error.value = null
                _statusMessage.value = "Lyrics from ${result.providerName ?: providerName}"
            }
            return
        }

        // A null result is selectable too: a row may not have completed during the initial sweep.
        // Fetch only this source and invalidate any older selection request.
        if (_selectedProvider.value == providerName && _isLoading.value) return
        val requestGeneration = beginLyricsRequest()
        activeLyricsSongId = song.id
        providerSelectionGeneration += 1L
        val selectionRequestGeneration = providerSelectionGeneration
        _selectedProvider.value = providerName
        _syncedLyrics.value = null
        _plainLyrics.value = null
        _error.value = null
        _isLoading.value = true
        setLyricsState(LyricsState.FETCHING)
        _statusMessage.value = "Fetching lyrics from $providerName…"

        val callback = createCallback(
            requestSongId = song.id,
            keepExistingLyricsOnNotFound = false,
            instrumentalMessage = "Instrumental track",
            logUpgrades = false,
            selectionRequestGeneration = selectionRequestGeneration,
            requestGeneration = requestGeneration
        )
        val appContext = context.applicationContext
        LYRICS_REPOSITORY_EXECUTOR.execute {
            try {
                if (!isActiveCallback(song.id, selectionRequestGeneration, requestGeneration)) {
                    return@execute
                }
                val repository = LyricsRepository.getInstance(appContext)
                if (!isActiveCallback(song.id, selectionRequestGeneration, requestGeneration)) {
                    return@execute
                }
                repository.cancelProviderFetch()
                repository.fetchProviderLyrics(
                    song.title,
                    song.artist,
                    song.albumName,
                    song.duration,
                    song.path,
                    providerName,
                    callback,
                    song.videoId
                )
            } catch (error: Exception) {
                mainHandler.post {
                    if (!isActiveCallback(song.id, selectionRequestGeneration, requestGeneration)) {
                        return@post
                    }
                    _lyricsState.value = LyricsState.FAILED
                    _isLoading.value = false
                    _error.value = error
                    _statusMessage.value = null
                }
            }
        }
    }

    /**
     * The selector needs only provider identity/status for inactive sources. Removing their large
     * raw lyric strings keeps one source payload resident instead of retaining every catalogue's
     * full result. The UI can refetch if the user wants to switch back to a cleared source.
     */
    private fun clearInactiveProviderPayloads(
        results: MutableMap<String, LyricsResult>,
        activeProviderName: String
    ) {
        results.toMap().forEach { (name, item) ->
            if (name != activeProviderName && item.hasLyrics()) {
                results[name] = item.copy(
                    syncedLyrics = null,
                    plainLyrics = null,
                    // Preserve the source's lyric type after dropping its raw text.
                    payloadClearedForMemory = true
                )
            }
        }
    }

    fun determineBestResult(results: Map<String, LyricsResult>): LyricsResult? {
        // Failed providers are represented by empty confidence=-1 sentinels. Ignore them.
        val candidates = results.values.filter { it.hasLyrics() && it.confidence >= 0f }

        fun preferKugouWithinTier(items: List<LyricsResult>): LyricsResult? =
            items.maxWithOrNull(
                compareBy<LyricsResult> {
                    it.providerName.equals(DEFAULT_PROVIDER, ignoreCase = true)
                }.thenBy { it.confidence }
            )

        // Karaoke source priority is fixed: LyricsPlus first, KuGou second, Bini third.
        // Other karaoke sources remain eligible after these three, with confidence as the tie-break.
        fun preferKaraokeSource(items: List<LyricsResult>): LyricsResult? =
            items.minWithOrNull(
                compareBy<LyricsResult> {
                    when {
                        it.providerName.equals("LyricsPlus", ignoreCase = true) -> 0
                        it.providerName.equals("KuGou", ignoreCase = true) -> 1
                        it.providerName.equals("Bini", ignoreCase = true) -> 2
                        else -> 3
                    }
                }.thenByDescending { it.confidence }
            )

        // Preserve the quality hierarchy: karaoke, then line-synchronized, then plain text.
        val karaokeCandidates = candidates.filter { it.isWordByWord }
        if (karaokeCandidates.isNotEmpty()) return preferKaraokeSource(karaokeCandidates)

        val syncedCandidates = candidates.filter { it.isSynced }
        if (syncedCandidates.isNotEmpty()) return preferKugouWithinTier(syncedCandidates)

        val plainCandidates = candidates.filter { !it.isSynced && !it.isWordByWord && !it.isInstrumental }
        if (plainCandidates.isNotEmpty()) return preferKugouWithinTier(plainCandidates)

        return candidates.firstOrNull { it.isInstrumental }
    }

    private fun createCallback(
        requestSongId: Long,
        keepExistingLyricsOnNotFound: Boolean,
        instrumentalMessage: String,
        logUpgrades: Boolean,
        selectionRequestGeneration: Long? = null,
        requestGeneration: Long = lyricsRequestGeneration
    ): LyricsRepository.ExtendedLyricsCallback {
        var providerSweepCompleted = false
        var pendingLyricsPreparation = 0
        fun finishLyricsPreparation() {
            pendingLyricsPreparation = (pendingLyricsPreparation - 1).coerceAtLeast(0)
            if (providerSweepCompleted && pendingLyricsPreparation == 0) {
                _isLoading.value = false
            }
        }
        return object : LyricsRepository.ExtendedLyricsCallback {
            override fun onProvidersCompleted() {
                if (!isActiveCallback(requestSongId, selectionRequestGeneration, requestGeneration)) return
                providerSweepCompleted = true
                if (pendingLyricsPreparation == 0) _isLoading.value = false
            }

            override fun onLyricsFound(result: LyricsResult) {
                if (!isActiveCallback(requestSongId, selectionRequestGeneration, requestGeneration)) return

                if (_selectedProvider.value == null) {
                    pendingLyricsPreparation += 1
                    applyLyricsResult(
                        result = result,
                        requestSongId = requestSongId,
                        selectionRequestGeneration = selectionRequestGeneration,
                        requestGeneration = requestGeneration
                    ) {
                        _lyricsState.value = LyricsState.SUCCESS
                        _error.value = null
                        _statusMessage.value = "Lyrics from ${result.providerName}"
                        finishLyricsPreparation()
                    }
                }
            }

            override fun onLyricsUpgraded(betterResult: LyricsResult) {
                if (!isActiveCallback(requestSongId, selectionRequestGeneration, requestGeneration)) return

                val syncedPayload = betterResult.syncedLyrics
                if (_selectedProvider.value == null && !syncedPayload.isNullOrEmpty()) {
                    pendingLyricsPreparation += 1
                    parseLyricsCandidatesAsync(
                        candidates = listOf(syncedPayload),
                        requestSongId = requestSongId,
                        selectionRequestGeneration = selectionRequestGeneration,
                        requestGeneration = requestGeneration
                    ) { lines ->
                        if (!lines.isNullOrEmpty()) {
                            _displayedProvider.value = betterResult.providerName
                            _syncedLyrics.value = lines
                            _plainLyrics.value = null
                            _lyricsState.value = LyricsState.SUCCESS
                            if (logUpgrades) {
                                _statusMessage.value = "Upgraded to synced lyrics from ${betterResult.providerName}"
                                Log.d(logTag, "Lyrics upgraded to synced from ${betterResult.providerName}")
                            }
                        } else {
                            Log.w(logTag, "Ignoring unparseable synced lyrics from ${betterResult.providerName}")
                        }
                        finishLyricsPreparation()
                    }
                }
            }

            override fun onLyricsNotFound(reason: String) {
                if (!isActiveCallback(requestSongId, selectionRequestGeneration, requestGeneration)) return
                if (selectionRequestGeneration == null && _selectedProvider.value != null && _isLoading.value) return

                if (keepExistingLyricsOnNotFound && hasLyricsData()) return

                if (_syncedLyrics.value.isNullOrEmpty() && _plainLyrics.value.isNullOrEmpty()) {
                    _lyricsState.value = LyricsState.FAILED
                    _error.value = Exception(reason)
                    _statusMessage.value = null
                }
            }

            override fun onInstrumental() {
                if (!isActiveCallback(requestSongId, selectionRequestGeneration, requestGeneration)) return
                if (selectionRequestGeneration == null && _selectedProvider.value != null && _isLoading.value) return

                if (_syncedLyrics.value.isNullOrEmpty() && _plainLyrics.value.isNullOrEmpty()) {
                    _lyricsState.value = LyricsState.FAILED
                    _isLoading.value = false
                    _error.value = Exception(instrumentalMessage)
                    _statusMessage.value = null
                }
            }

            override fun onSearchStatus(message: String) {
                if (!isActiveCallback(requestSongId, selectionRequestGeneration, requestGeneration)) return
                if (selectionRequestGeneration == null && _selectedProvider.value != null && _isLoading.value) return

                _statusMessage.value = message
            }

            override fun onProviderResult(providerName: String, result: LyricsResult?) {
                if (!isActiveCallback(requestSongId, selectionRequestGeneration, requestGeneration)) return

                val selectedBeforeCallback = _selectedProvider.value
                val currentMap = _providerResults.value.toMutableMap()
                currentMap[providerName] = when {
                    result == null -> LyricsResult(providerName = providerName, confidence = -1f)
                    selectedBeforeCallback != null && selectedBeforeCallback != providerName && result.hasLyrics() ->
                        result.copy(
                            syncedLyrics = null,
                            plainLyrics = null,
                            // Keep type metadata even when this inactive provider's payload is released.
                            payloadClearedForMemory = true
                        )
                    else -> result
                }
                _providerResults.value = currentMap

                // During the full multi-provider sweep, collect every provider result
                // without publishing intermediate lyrics. onLyricsFound carries the
                // final ranked result after searchAll has returned.
                if (selectionRequestGeneration == null) return

                // Continue recording initial provider statuses, but never let a late callback
                // from that sweep stop an explicit single-source request.
                if (selectionRequestGeneration == null &&
                    _selectedProvider.value != null && _isLoading.value
                ) return

                val selected = _selectedProvider.value
                if (selected != null) {
                    // Re-apply only updates from the active source; discard raw payloads from other sources.
                    if (selected == providerName && result != null && result.hasLyrics()) {
                        currentMap[providerName] = result
                        clearInactiveProviderPayloads(currentMap, selected)
                        _providerResults.value = currentMap
                        _syncedLyrics.value = null
                        _plainLyrics.value = null
                        pendingLyricsPreparation += 1
                        applyLyricsResult(
                            result = result,
                            requestSongId = requestSongId,
                            selectionRequestGeneration = selectionRequestGeneration,
                            requestGeneration = requestGeneration
                        ) {
                            _lyricsState.value = LyricsState.SUCCESS
                            _error.value = null
                            finishLyricsPreparation()
                        }
                    }
                } else {
                    val best = determineBestResult(currentMap)
                    if (best != null && best.hasLyrics()) {
                        // Do not lock KuGou while LyricsPlus is still being checked.
                        // Once the highest available karaoke source is confirmed, release
                        // the inactive payloads to keep lyrics memory usage bounded.
                        val confirmedKaraokeSource = when {
                            best.isWordByWord &&
                                best.providerName.equals("LyricsPlus", ignoreCase = true) ->
                                "LyricsPlus"
                            best.isWordByWord &&
                                best.providerName.equals("KuGou", ignoreCase = true) &&
                                currentMap.containsKey("LyricsPlus") ->
                                "KuGou"
                            best.isWordByWord &&
                                best.providerName.equals("Bini", ignoreCase = true) &&
                                currentMap.containsKey("LyricsPlus") &&
                                currentMap.containsKey("KuGou") ->
                                "Bini"
                            else -> null
                        }
                        if (confirmedKaraokeSource != null) {
                            _selectedProvider.value = confirmedKaraokeSource
                            clearInactiveProviderPayloads(currentMap, confirmedKaraokeSource)
                            _providerResults.value = currentMap
                        }
                        _syncedLyrics.value = null
                        _plainLyrics.value = null
                        applyLyricsResult(
                            result = best,
                            requestSongId = requestSongId,
                            selectionRequestGeneration = selectionRequestGeneration,
                            requestGeneration = requestGeneration
                        ) {
                            _lyricsState.value = LyricsState.SUCCESS
                            _isLoading.value = false
                            _error.value = null
                        }
                    } else if (best != null && best.isInstrumental) {
                        _syncedLyrics.value = null
                        _plainLyrics.value = null
                        _lyricsState.value = LyricsState.FAILED
                        _isLoading.value = false
                        _error.value = Exception(instrumentalMessage)
                    }
                }
            }
        }
    }

    private fun isActiveCallback(
        requestSongId: Long,
        selectionRequestGeneration: Long?,
        requestGeneration: Long? = null
    ): Boolean {
        return activeLyricsSongId == requestSongId &&
            (selectionRequestGeneration == null || selectionRequestGeneration == providerSelectionGeneration) &&
            (requestGeneration == null || requestGeneration == lyricsRequestGeneration)
    }

    private fun applyLyricsResult(
        result: LyricsResult,
        requestSongId: Long,
        selectionRequestGeneration: Long?,
        requestGeneration: Long,
        onApplied: () -> Unit
    ) {
        // Result strings may contain a complete TTML/LRC document. Even trim(), format
        // checks, regex cleanup and cache sizing are linear in the payload, so keep the
        // whole preparation path on the parser worker rather than only the parser call.
        _isLoading.value = true
        LYRICS_PARSE_EXECUTOR.execute {
            if (!isActiveCallback(
                    requestSongId,
                    selectionRequestGeneration,
                    requestGeneration
                )
            ) return@execute

            val synced = result.syncedLyrics?.takeIf { it.isNotBlank() }
            val plain = result.plainLyrics?.takeIf { it.isNotBlank() }
            val rawPlain = plain?.trim()
            val plainIsTtml = rawPlain != null && (
                rawPlain.contains("<tt", ignoreCase = true) ||
                    rawPlain.contains("<?xml", ignoreCase = true) ||
                    rawPlain.contains("<p begin=", ignoreCase = true)
                )

            val parseCandidates = buildList {
                synced?.let(::add)
                if (plainIsTtml && rawPlain != synced) rawPlain?.let(::add)
            }
            val parsedLines = parseLyricsCandidatesOnWorker(parseCandidates)
            val normalizedPlain = if (parsedLines.isNullOrEmpty() && !plain.isNullOrBlank()) {
                runCatching { sanitizePlainLyrics(plain.trim()) }
                    .getOrDefault(plain.trim())
                    .takeIf { it.isNotBlank() }
            } else {
                null
            }

            mainHandler.post {
                if (!isActiveCallback(
                        requestSongId,
                        selectionRequestGeneration,
                        requestGeneration
                    )
                ) return@post

                _displayedProvider.value = result.providerName
                if (!parsedLines.isNullOrEmpty()) {
                    _syncedLyrics.value = parsedLines
                    _plainLyrics.value = null
                } else {
                    if (synced != null) {
                        Log.w(logTag, "Synced lyrics could not be parsed; trying plain lyrics fallback")
                    }
                    _syncedLyrics.value = null
                    _plainLyrics.value = normalizedPlain
                }
                onApplied()
            }
        }
    }

    /**
     * Parse provider payloads on one worker. Cache access and LRU size accounting also
     * stay on that worker; otherwise a cache hit/put can hash or walk an entire song
     * while the UI thread is opening the lyrics screen.
     */
    private fun parseLyricsCandidatesAsync(
        candidates: List<String>,
        requestSongId: Long,
        selectionRequestGeneration: Long?,
        requestGeneration: Long,
        onParsed: (List<LyricLine>?) -> Unit
    ) {
        LYRICS_PARSE_EXECUTOR.execute {
            if (!isActiveCallback(
                    requestSongId,
                    selectionRequestGeneration,
                    requestGeneration
                )
            ) return@execute

            val parsed = parseLyricsCandidatesOnWorker(candidates)
            mainHandler.post {
                if (isActiveCallback(
                        requestSongId,
                        selectionRequestGeneration,
                        requestGeneration
                    )
                ) {
                    onParsed(parsed)
                }
            }
        }
    }

    /** Must only be called from LYRICS_PARSE_EXECUTOR. */
    private fun parseLyricsCandidatesOnWorker(
        candidates: List<String>
    ): List<LyricLine>? {
        for (candidate in candidates) {
            val cached = parsedLyricsCache.get(candidate)
            if (cached != null) {
                if (cached.isNotEmpty()) return cached
                continue
            }

            val parsed = runCatching { LrcParser.parse(candidate) }
                .getOrDefault(emptyList())
            // LruCache.sizeOf walks every line/word; put on this worker, never Main.
            parsedLyricsCache.put(candidate, parsed)
            if (parsed.isNotEmpty()) return parsed
        }
        return null
    }

    /**
     * Strip provider wrappers and XML tags so malformed provider payloads never appear
     * as raw markup in the lyrics view.
     */
    private fun sanitizePlainLyrics(plain: String): String {
        var text = plain.trim()
        if (text.startsWith("{") && text.endsWith("}")) {
            try {
                val json = com.google.gson.JsonParser.parseString(text).asJsonObject
                for (key in listOf("lyrics", "plainLyrics", "content", "data", "text", "ttml", "syncedLyrics")) {
                    val value = json.get(key)
                    if (value != null && value.isJsonPrimitive && value.asJsonPrimitive.isString) {
                        text = value.asString.trim()
                        break
                    }
                }
            } catch (_: Exception) {
                // Leave non-JSON text untouched for the sanitizer below.
            }
        }
        if (text.contains("<tt", ignoreCase = true) ||
            text.contains("<?xml", ignoreCase = true) ||
            text.contains("<p", ignoreCase = true)) {
            val paragraphText = Regex(
                """<p\b[^>]*>(.*?)</p>""",
                setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
            ).findAll(text)
                .map { it.groupValues[1].replace(Regex("<[^>]+>"), "").trim() }
                .filter { it.isNotEmpty() }
                .joinToString("\n")
            if (paragraphText.isNotBlank()) text = paragraphText
            else text = text.replace(Regex("<[^>]+>"), " ").trim()
        } else {
            text = text.replace(Regex("<[^>]+>"), " ").trim()
        }
        return text
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace(Regex("[ \\t]+"), " ")
            .trim()
    }

    private fun hasLyricsData(): Boolean {
        val synced = _syncedLyrics.value
        val plain = _plainLyrics.value
        return !synced.isNullOrEmpty() || !plain.isNullOrEmpty()
    }

    private fun setLyricsState(newState: LyricsState) {
        val current = _lyricsState.value
        if (!current.canTransitionTo(newState)) {
            Log.w(logTag, "Invalid lyrics state transition: $current -> $newState. Blocked.")
            return
        }
        _lyricsState.value = newState
        _isLoading.value = newState.isLoading
    }
}
