package com.dsann.music.data.innertube

import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import okhttp3.Cache
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Low-level HTTP client for YouTube Music's InnerTube API.
 * Handles request construction, authentication, and raw HTTP communication.
 */
@OptIn(DelicateCoroutinesApi::class)
object InnerTubeClient {

    private const val TAG = "InnerTubeClient"
    private const val BASE_URL = "https://music.youtube.com/youtubei/v1"
    private const val YOUTUBE_BASE_URL = "https://www.youtube.com/youtubei/v1"
    private const val JSON_MEDIA_TYPE = "application/json; charset=utf-8"
    private const val VISIONOS_VERSION = "1.02"
    private const val TV_CLIENT_VERSION = "7.20260707.07.00"
    private const val TV_OLD_CLIENT_VERSION = "5.20260707"
    private const val WEB_EMBEDDED_CLIENT_VERSION = "2.20260708.00.00"
    private const val TV_SAMSUNG_UA = "Mozilla/5.0 (SMART-TV; Linux; Tizen 2.4.0) AppleWebKit/538.1 (KHTML, like Gecko) Version/2.4.0 TV Safari/538.1"
    private const val TV_OLD_UA = "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version"
    private const val TV_UA = "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/25.lts.30.1034943-gold (unlike Gecko), Unknown_TV_Unknown_0/Unknown (Unknown, Unknown)"
    private const val WEB_EMBEDDED_UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/15.5 Safari/605.1.15,gzip(gfe)"
    private const val DEFAULT_WEB_REMIX_VERSION = "1.20260707.12.00"
    @Volatile private var webRemixClientVersion = DEFAULT_WEB_REMIX_VERSION
    @Volatile private var webRemixApiKey = INNER_TUBE_API_KEY
    @Volatile private var youtubeApiKey = INNER_TUBE_API_KEY
    @Volatile private var youtubeApiKeyFetchedAtMs = 0L
    @Volatile private var webRemixIdentityFetchedAtMs = 0L
    private val webRemixIdentityLock = kotlinx.coroutines.sync.Mutex()
    @Volatile private var visionOsVisitorData: String? = null
    private val visionOsVisitorLock = kotlinx.coroutines.sync.Mutex()


    private val gson = Gson()

    private fun buildClient(cacheDir: File? = null): OkHttpClient {
        // Android 6's older platform TLS/ALPN implementation can fail while negotiating
        // HTTP/2 with modern Google endpoints. HTTP/1.1 is supported by the same API and
        // avoids making Explore depend on ALPN on API 23.
        val isAndroid6 = android.os.Build.VERSION.SDK_INT <= android.os.Build.VERSION_CODES.M
        val builder = OkHttpClient.Builder()
            .connectionPool(ConnectionPool(20, 10, TimeUnit.MINUTES))
            .protocols(
                if (isAndroid6) {
                    listOf(okhttp3.Protocol.HTTP_1_1)
                } else {
                    listOf(okhttp3.Protocol.HTTP_2, okhttp3.Protocol.HTTP_1_1)
                }
            )
            .retryOnConnectionFailure(true)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .followRedirects(true)

        // HTTP/2 keep-alive pings are useful on newer devices; API 23 is forced to HTTP/1.1.
        if (!isAndroid6) {
            builder.pingInterval(15, TimeUnit.SECONDS)
        }
        
        // Enable 100MB dynamic disk cache for player manifests & repetitive metadata responses
        cacheDir?.let {
            try {
                val httpCache = File(it, "http_cache_innertube")
                builder.cache(Cache(httpCache, 100L * 1024 * 1024)) // 100 MB
            } catch (_: Exception) { /* non-fatal cache fail */ }
        }
        
        return builder.build()
    }

    var httpClient = buildClient()
        private set

    /**
     * Binds runtime context to initialize core HTTP disk caching and shared state hooks.
     * Recommended execution target: Application.onCreate().
     */
    @JvmStatic
    fun initialize(context: android.content.Context) {
        // Re-instantiate full persistence client with application storage context available
        httpClient = buildClient(context.applicationContext.cacheDir)
        Log.d(TAG, "InnerTube client initialized with localized dynamic disk cache.")
    }

    // ========== Client Configurations ==========

    /**
     * WEB_REMIX client — used for search, browse, next (YouTube Music Web)
     */
    private fun webRemixContext(): JsonObject {
        val client = JsonObject().apply {
            addProperty("clientName", "WEB_REMIX")
            addProperty("clientVersion", webRemixClientVersion)
            addProperty("platform", "DESKTOP")
            addProperty("userAgent", WEB_REMIX_UA)
            addProperty("hl", Locale.getDefault().language)
            addProperty("gl", Locale.getDefault().country.ifEmpty { "US" })
            visitorData?.let { addProperty("visitorData", it) }
        }
        return JsonObject().apply { add("client", client) }
    }

    /**
     * WEB client — used for standard YouTube Web requests (e.g. nextYoutubeWeb)
     */
    private fun webContext(): JsonObject {
        val client = JsonObject().apply {
            addProperty("clientName", "WEB")
            addProperty("clientVersion", "2.20250310.01.00")
            addProperty("hl", Locale.getDefault().language)
            addProperty("gl", Locale.getDefault().country.ifEmpty { "US" })
            visitorData?.let { addProperty("visitorData", it) }
        }
        return JsonObject().apply { add("client", client) }
    }

    /**
     * ANDROID client — Core modern YouTube client for resilient logged-out streaming.
     */
    private fun androidContext(): JsonObject {
        val client = JsonObject().apply {
            addProperty("clientName", "ANDROID")
            addProperty("clientVersion", "21.26.364")
            addProperty("androidSdkVersion", 30)
            addProperty("osName", "Android")
            addProperty("osVersion", "11")
            addProperty("platform", "MOBILE")
            addProperty("hl", Locale.getDefault().language)
            addProperty("gl", Locale.getDefault().country.ifEmpty { "US" })
            visitorData?.let { addProperty("visitorData", it) }
        }
        return JsonObject().apply { add("client", client) }
    }

    // ========== User Agents ==========

    // Optimized with Zion's explicit compatibility strings
    // Must match the browser identity used by QuantunePoTokenProvider when minting
    // WEB_REMIX player/GVS PO tokens; mismatched user agents invalidate page-bound tokens.
    private const val WEB_REMIX_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    private const val ANDROID_UA = "com.google.android.youtube/21.26.364 (Linux; U; Android 11) gzip"
    private const val IOS_UA = "com.google.ios.youtube/21.26.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"

    // Restored standard public API key to authorize logged-in requests and bypass Gateway 400 failures
    private const val INNER_TUBE_API_KEY = "AIzaSyAO_JVGg4tq4r2T5Co2t8G3oG1d1dQ"

    // ========== Cookie / Auth ==========

    var cookie: String? = null
        set(value) {
            field = value
            visitorData = null // Auto-reset visitor data when cookie changes to prevent session conflicts
        }
    var visitorData: String? = null


    internal fun buildHeaders(clientType: ClientType, isYoutube: Boolean = false): Map<String, String> {
        val headers = mutableMapOf<String, String>()
        headers["Content-Type"] = JSON_MEDIA_TYPE
        headers["Accept-Language"] = "${Locale.getDefault().language},en;q=0.9"
        headers["X-Goog-Api-Format-Version"] = "1"
        if (isYoutube) {
            headers["X-Origin"] = "https://www.youtube.com"
            headers["Origin"] = "https://www.youtube.com"
            headers["Referer"] = "https://www.youtube.com/"
        } else {
            headers["X-Origin"] = "https://music.youtube.com"
            headers["Origin"] = "https://music.youtube.com"
            headers["Referer"] = "https://music.youtube.com/"
        }

        // Zion Signature: Explicit Internal Numeric IDs mapped into X-YouTube-Client-Name header!
        when (clientType) {
            ClientType.WEB_REMIX -> {
                headers["User-Agent"] = WEB_REMIX_UA
                headers["X-YouTube-Client-Name"] = "67"
                headers["X-YouTube-Client-Version"] = webRemixClientVersion
            }
            ClientType.WEB -> {
                headers["User-Agent"] = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
                headers["X-YouTube-Client-Name"] = "1"
                headers["X-YouTube-Client-Version"] = "2.20250310.01.00"
            }
            ClientType.ANDROID -> {
                headers["User-Agent"] = ANDROID_UA
                headers["X-YouTube-Client-Name"] = "3"
                headers["X-YouTube-Client-Version"] = "21.26.364"
            }
            ClientType.IOS -> {
                headers["User-Agent"] = IOS_UA
                headers["X-YouTube-Client-Name"] = "5"
                headers["X-YouTube-Client-Version"] = "21.26.4"
            }
            ClientType.TV_SAMSUNG -> {
                headers["User-Agent"] = TV_SAMSUNG_UA
                headers["X-YouTube-Client-Name"] = "7"
                headers["X-YouTube-Client-Version"] = TV_OLD_CLIENT_VERSION
            }
            ClientType.WEB_EMBEDDED -> {
                headers["User-Agent"] = WEB_EMBEDDED_UA
                headers["X-YouTube-Client-Name"] = "56"
                headers["X-YouTube-Client-Version"] = WEB_EMBEDDED_CLIENT_VERSION
            }
            ClientType.TV_OLD -> {
                headers["User-Agent"] = TV_OLD_UA
                headers["X-YouTube-Client-Name"] = "7"
                headers["X-YouTube-Client-Version"] = TV_OLD_CLIENT_VERSION
            }
            ClientType.TV -> {
                headers["User-Agent"] = TV_UA
                headers["X-YouTube-Client-Name"] = "7"
                headers["X-YouTube-Client-Version"] = TV_CLIENT_VERSION
            }
        }

        // Browser and TV clients accept the signed-in cookie/SAPISIDHASH session.
        // Mobile ANDROID/IOS and the anonymous VISIONOS route must not receive browser auth.
        if (clientType in setOf(
                ClientType.WEB_REMIX, ClientType.WEB,
                ClientType.TV_SAMSUNG, ClientType.WEB_EMBEDDED, ClientType.TV_OLD, ClientType.TV
            )
        ) {
            cookie?.let { rawCookie ->
                headers["Cookie"] = rawCookie
                // Important: Logged-in InnerTube demands the authorization signature hash 
                val cookieMap = parseCookieMap(rawCookie)
                val sapisid = cookieMap["SAPISID"] ?: cookieMap["__Secure-3PAPISID"]
                if (sapisid != null) {
                    val timestamp = System.currentTimeMillis() / 1000
                    val origin = if (isYoutube) "https://www.youtube.com" else "https://music.youtube.com"
                    val hashInput = "$timestamp $sapisid $origin"
                    val hash = sha1(hashInput)
                    headers["Authorization"] = "SAPISIDHASH ${timestamp}_$hash"
                }
                headers["X-Goog-AuthUser"] = "0"
            }
        }

        visitorData?.let { headers["X-Goog-Visitor-Id"] = it }

        return headers
    }



    // ========== API Endpoints ==========

    /**
     * Search YouTube Music
     */
    suspend fun search(
        query: String,
        filter: String? = null,
        continuation: String? = null,
        anonymous: Boolean = false
    ): JsonObject = withContext(Dispatchers.IO) {
        val body = JsonObject().apply {
            add("context", webRemixContext())
            if (continuation != null) {
                addProperty("continuation", continuation)
            } else {
                addProperty("query", query)
                filter?.let { addProperty("params", it) }
            }
        }
        post("$BASE_URL/search", body, ClientType.WEB_REMIX, anonymous = anonymous)
    }

    /**
     * Search regular YouTube for broadcasts that are live now. YouTube Music's search endpoint
     * does not expose a Live filter, so this uses the standard WEB client and its Live-only params.
     */
    suspend fun liveSearch(
        query: String,
        continuation: String? = null,
        anonymous: Boolean = false
    ): JsonObject = withContext(Dispatchers.IO) {
        val body = JsonObject().apply {
            add("context", webContext())
            if (continuation != null) {
                addProperty("continuation", continuation)
            } else {
                addProperty("query", query)
                addProperty("params", "EgJAAQ==")
            }
        }
        post("$YOUTUBE_BASE_URL/search", body, ClientType.WEB, anonymous = anonymous)
    }

    /**
     * Get search suggestions
     */
    suspend fun searchSuggestions(query: String): JsonObject = withContext(Dispatchers.IO) {
        val body = JsonObject().apply {
            add("context", webRemixContext())
            addProperty("input", query)
        }
        post("$BASE_URL/music/get_search_suggestions", body, ClientType.WEB_REMIX)
    }

    /**
     * Browse endpoint — home feed, artist pages, album pages, playlists
     */
    suspend fun browse(
        browseId: String? = null,
        params: String? = null,
        continuation: String? = null
    ): JsonObject = withContext(Dispatchers.IO) {
        val cleanBrowseId = browseId?.trim()
        val cleanContinuation = continuation?.trim()

        val finalContinuation = cleanContinuation.takeUnless {
            it.isNullOrEmpty() || it == "null" || it == "undefined"
        }
        val finalBrowseId = cleanBrowseId.takeUnless {
            it.isNullOrEmpty() || it == "null" || it == "undefined" || it == "VL" || it == "VLnull" || it == "VLundefined"
        }

        if (finalBrowseId == null && finalContinuation == null) {
            Log.e(TAG, "Aborting browse call: invalid or empty browseId ('$browseId') and continuation ('$continuation').")
            return@withContext JsonObject()
        }

        val body = JsonObject().apply {
            add("context", webRemixContext())
            if (finalContinuation != null) {
                addProperty("continuation", finalContinuation)
            } else {
                finalBrowseId?.let { addProperty("browseId", it) }
                params?.let { addProperty("params", it) }
            }
        }
        post("$BASE_URL/browse", body, ClientType.WEB_REMIX)
    }

    /**
     * Player endpoint — get streaming data for a video.
     * Tries: Invidious → Piped → ANDROID (youtube.com) → ANDROID_MUSIC
     */
    /**
     * Refresh the WEB_REMIX client version and visitor identity from the live Music web app.
     * Dynamic version discovery avoids stale hard-coded browser client versions.
     */
    private suspend fun refreshWebRemixIdentity() = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        if (now - webRemixIdentityFetchedAtMs < TimeUnit.HOURS.toMillis(12)) return@withContext
        webRemixIdentityLock.withLock {
            if (System.currentTimeMillis() - webRemixIdentityFetchedAtMs < TimeUnit.HOURS.toMillis(12)) return@withLock
            try {
                val request = Request.Builder()
                    .url("https://music.youtube.com/")
                    .header("User-Agent", WEB_REMIX_UA)
                    .header("Accept-Language", "${Locale.getDefault().language},en;q=0.9")
                    .build()
                val response = httpClient.executeSuspended(request)
                response.use {
                    if (!it.isSuccessful) {
                        Log.w(TAG, "WEB_REMIX identity refresh returned HTTP ${it.code}; retaining cached identity")
                        return@use
                    }
                    val html = it.body.string()
                    Regex("\\\"INNERTUBE_CLIENT_VERSION\\\"\\s*:\\s*\\\"([^\\\"]+)\\\"")
                        .find(html)?.groupValues?.getOrNull(1)?.takeIf { value -> value.isNotBlank() }
                        ?.let { value -> webRemixClientVersion = value }
                    Regex("\\\"INNERTUBE_API_KEY\\\"\\s*:\\s*\\\"([^\\\"]+)\\\"")
                        .find(html)?.groupValues?.getOrNull(1)?.takeIf { value -> value.isNotBlank() }
                        ?.let { value -> webRemixApiKey = value }
                    Regex("\\\"VISITOR_DATA\\\"\\s*:\\s*\\\"([^\\\"]+)\\\"")
                        .find(html)?.groupValues?.getOrNull(1)?.takeIf { value -> value.isNotBlank() }
                        ?.let { value -> visitorData = value }
                    webRemixIdentityFetchedAtMs = System.currentTimeMillis()
                    Log.d(TAG, "WEB_REMIX identity refreshed: version=$webRemixClientVersion")
                }
            } catch (error: Exception) {
                Log.w(TAG, "WEB_REMIX identity refresh failed; retaining cached identity", error)
            }
        }
    }

    /** Refresh the standard YouTube web client's API key from its live page configuration. */
    private val youtubeApiKeyLock = kotlinx.coroutines.sync.Mutex()

    private suspend fun refreshYoutubeApiKey() = withContext(Dispatchers.IO) {
        if (System.currentTimeMillis() - youtubeApiKeyFetchedAtMs < TimeUnit.HOURS.toMillis(12)) {
            return@withContext
        }
        youtubeApiKeyLock.withLock {
            if (System.currentTimeMillis() - youtubeApiKeyFetchedAtMs < TimeUnit.HOURS.toMillis(12)) {
                return@withLock
            }
            try {
                val request = Request.Builder()
                    .url("https://www.youtube.com/")
                    .header("User-Agent", WEB_REMIX_UA)
                    .header("Accept-Language", Locale.getDefault().language + ",en;q=0.9")
                    .build()
                val response = httpClient.executeSuspended(request)
                response.use {
                    if (!it.isSuccessful) {
                        Log.w(TAG, "YouTube API-key refresh returned HTTP " + it.code + "; retaining cached key")
                        return@use
                    }
                    val html = it.body.string()
                    Regex("\\\"INNERTUBE_API_KEY\\\"\\s*:\\s*\\\"([^\\\"]+)\\\"")
                        .find(html)?.groupValues?.getOrNull(1)?.takeIf { value -> value.isNotBlank() }
                        ?.let { value -> youtubeApiKey = value }
                    youtubeApiKeyFetchedAtMs = System.currentTimeMillis()
                    Log.d(TAG, "YouTube web API key refreshed")
                }
            } catch (error: Exception) {
                Log.w(TAG, "YouTube API-key refresh failed; retaining cached key", error)
            }
        }
    }

    /**
     * Player endpoint specifically for fetching music configuration with WEB_REMIX
     * Used for retrieving authentic playback position (watch history resume).
     */
    suspend fun playerWebRemix(
        videoId: String,
        poToken: org.schabi.newpipe.extractor.services.youtube.PoTokenResult? = null
    ): JsonObject = withContext(Dispatchers.IO) {
        refreshWebRemixIdentity()
        val context = webRemixContext().apply {
            poToken?.visitorData?.takeIf { it.isNotBlank() }?.let {
                getAsJsonObject("client").addProperty("visitorData", it)
            }
        }
        val body = JsonObject().apply {
            add("context", context)
            poToken?.playerRequestPoToken?.takeIf { it.isNotBlank() }?.let { token ->
                add("serviceIntegrityDimensions", JsonObject().apply { addProperty("poToken", token) })
            }
            addProperty("videoId", videoId)
            
            // Add playbackContext containing signatureTimestamp to prevent HTTP 400/403
            val sigTimestamp = try {
                org.schabi.newpipe.extractor.services.youtube.YoutubeJavaScriptPlayerManager.getSignatureTimestamp(videoId)
            } catch (_: Exception) {
                null
            }
            sigTimestamp?.let { timestamp ->
                val contentContext = JsonObject().apply {
                    addProperty("signatureTimestamp", timestamp)
                }
                val playbackCtx = JsonObject().apply {
                    add("contentPlaybackContext", contentContext)
                }
                add("playbackContext", playbackCtx)
            }
        }
        post(
            "$BASE_URL/player",
            body,
            ClientType.WEB_REMIX,
            visitorDataOverride = poToken?.visitorData,
            includeApiKey = false
        )
    }

    /**
     * Player endpoint — get streaming data for a video.
     * Optimized sequence derived from ViMusic: pure ANDROID core -> IOS core fallback.
     * Fully authenticated via Zion headers to prevent HTTP 400 / LOGIN_REQUIRED cascades.
     */
    suspend fun player(videoId: String?, playlistId: String? = null): JsonObject = withContext(Dispatchers.IO) {
        if (videoId == null) return@withContext JsonObject()

        // Attempt 1: Standard YouTube ANDROID Client (Bypasses "Music" sign-in blocks)
        // CRITICAL: Dynamically fetch matching signature timestamp to pair with the cipher engine!
        val sigTimestamp = try {
            org.schabi.newpipe.extractor.services.youtube.YoutubeJavaScriptPlayerManager.getSignatureTimestamp(videoId)
        } catch (_: Exception) { null }

        val androidResult = playerWithClient(
            videoId, playlistId,
            clientType = ClientType.ANDROID,
            clientName = "ANDROID", clientVersion = "21.26.364",
            userAgent = ANDROID_UA,
            baseUrl = YOUTUBE_BASE_URL,
            signatureTimestamp = sigTimestamp,
            extraContext = { ctx ->
                ctx.addProperty("androidSdkVersion", 30)
                ctx.addProperty("osName", "Android")
                ctx.addProperty("osVersion", "11")
                ctx.addProperty("platform", "MOBILE")
            }
        )
        if (isPlayerResponseValid(androidResult)) {
            Log.d(TAG, "Player success with native ANDROID core client")
            return@withContext androidResult
        }
        logPlayerFailure("ANDROID", androidResult)

        // Attempt 2: Modern IOS core fallback
        val iosResult = playerWithClient(
            videoId, playlistId,
            clientType = ClientType.IOS,
            clientName = "IOS", clientVersion = "21.26.4",
            userAgent = IOS_UA,
            baseUrl = YOUTUBE_BASE_URL,
            signatureTimestamp = sigTimestamp, // Pass to iOS too for resilience
            extraContext = { ctx ->
                ctx.addProperty("deviceMake", "Apple")
                ctx.addProperty("deviceModel", "iPhone16,2")
                ctx.addProperty("osName", "iPhone")
                ctx.addProperty("osVersion", "18.3.2.22D82")
                ctx.addProperty("platform", "MOBILE")
            }
        )
        if (isPlayerResponseValid(iosResult)) {
            Log.d(TAG, "Player success with native IOS core client")
            return@withContext iosResult
        }
        logPlayerFailure("IOS", iosResult)

        Log.w(TAG, "Native InnerTube direct streams failing. Returning original payload for ultimate NewPipe fallback handling.")
        return@withContext if (androidResult.entrySet().isNotEmpty()) androidResult else iosResult
    }

    private suspend fun OkHttpClient.executeSuspended(request: Request): okhttp3.Response =
        kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
            val call = newCall(request)
            continuation.invokeOnCancellation {
                try {
                    call.cancel()
                } catch (_: Exception) { /* mute */ }
            }
            call.enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                    if (continuation.isActive) {
                        continuation.resumeWith(Result.failure(e))
                    }
                }

                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                    if (continuation.isActive) {
                        continuation.resumeWith(Result.success(response))
                    } else {
                        response.close()
                    }
                }
            })
        }

    /** Direct anonymous VISIONOS player route, using the visitor id required by YouTube. */
    private fun visionOsUserAgent(): String {
        // Match the native VisionOS app identity used by Prism/NewPipe rather than
        // impersonating desktop Safari. YouTube validates this identity as a set.
        val region = Locale.getDefault().country.takeIf { it.matches(Regex("[A-Z]{2}")) } ?: "US"
        return "com.google.visionos.youtube/$VISIONOS_VERSION(RealityDevice14,1; U; CPU visionOS 25_6_0 like Mac OS X; $region)"
    }

    private suspend fun visionOsPost(endpoint: String, body: JsonObject, visitor: String?): JsonObject =
        withContext(Dispatchers.IO) {
            val clientContext = JsonObject().apply {
                addProperty("clientName", "VISIONOS")
                addProperty("clientVersion", VISIONOS_VERSION)
                addProperty("clientScreen", "WATCH")
                addProperty("platform", "MOBILE")
                addProperty("deviceMake", "Apple")
                addProperty("deviceModel", "RealityDevice14,1")
                addProperty("osName", "visionOS")
                addProperty("osVersion", "25.6.0.23O471")
                addProperty("hl", Locale.getDefault().language)
                addProperty("gl", Locale.getDefault().country.ifEmpty { "US" })
                addProperty("utcOffsetMinutes", 0)
                visitor?.let { addProperty("visitorData", it) }
            }
            val payload = JsonObject().apply {
                add("context", JsonObject().apply { add("client", clientContext) })
                body.entrySet().forEach { (key, value) -> add(key, value) }
            }
            val request = Request.Builder()
                .url("$YOUTUBE_BASE_URL/$endpoint?prettyPrint=false")
                .post(gson.toJson(payload).toRequestBody(JSON_MEDIA_TYPE.toMediaType()))
                .header("User-Agent", visionOsUserAgent())
                .header("X-Goog-Api-Format-Version", "2")
                .header("X-YouTube-Client-Name", "101")
                .header("X-YouTube-Client-Version", VISIONOS_VERSION)
                .apply { visitor?.let { header("X-Goog-Visitor-Id", it) } }
                .build()
            val response = httpClient.executeSuspended(request)
            response.use {
                val responseText = it.body.string()
                if (!it.isSuccessful) throw IllegalStateException("VISIONOS $endpoint returned HTTP ${it.code}")
                JsonParser.parseString(responseText).asJsonObject
            }
        }

    private suspend fun getVisionOsVisitorData(): String {
        visionOsVisitorData?.let { return it }
        return visionOsVisitorLock.withLock {
            visionOsVisitorData ?: visionOsPost("visitor_id", JsonObject(), null)
                .getAsJsonObject("responseContext")?.get("visitorData")?.asString
                ?.takeIf { it.isNotBlank() }
                ?.also { visionOsVisitorData = it }
                ?: throw IllegalStateException("VISIONOS did not return visitor data")
        }
    }

    suspend fun playerVisionOS(videoId: String): JsonObject = withContext(Dispatchers.IO) {
        require(videoId.isNotBlank()) { "Video ID is blank" }
        val body = JsonObject().apply {
            addProperty("videoId", videoId)
            addProperty("contentCheckOk", true)
            addProperty("racyCheckOk", true)
        }
        var response = visionOsPost("player", body, getVisionOsVisitorData())
        val status = response.getAsJsonObject("playabilityStatus")?.get("status")?.asString
        val reason = response.getAsJsonObject("playabilityStatus")?.get("reason")?.asString.orEmpty()
        if (status == "LOGIN_REQUIRED" && reason.contains("bot", ignoreCase = true)) {
            visionOsVisitorData = null
            response = visionOsPost("player", body, getVisionOsVisitorData())
        }
        response
    }

    /**
     * Signed-in client ladder for tracks unavailable to anonymous playback.
     * Parsed formats are deciphered by the NewPipe JavaScript player manager already
     * shipped with Quantune, avoiding an extra JS runtime dependency on Android 6.
     */
    suspend fun playerSignedIn(videoId: String): Pair<JsonObject, String>? = withContext(Dispatchers.IO) {
        if (cookie.isNullOrBlank()) return@withContext null
        val signatureTimestamp = runCatching {
            org.schabi.newpipe.extractor.services.youtube.YoutubeJavaScriptPlayerManager.getSignatureTimestamp(videoId)
        }.getOrNull()
        val candidates = listOf(
            Triple(ClientType.TV_SAMSUNG, "TVHTML5", TV_OLD_CLIENT_VERSION),
            Triple(ClientType.WEB_EMBEDDED, "WEB_EMBEDDED_PLAYER", WEB_EMBEDDED_CLIENT_VERSION),
            Triple(ClientType.TV_OLD, "TVHTML5", TV_OLD_CLIENT_VERSION),
            Triple(ClientType.TV, "TVHTML5", TV_CLIENT_VERSION)
        )
        for ((type, name, version) in candidates) {
            val ua = buildHeaders(type, isYoutube = true)["User-Agent"] ?: continue
            suspend fun requestPlayer(): JsonObject =
                playerWithClient(
                    videoId = videoId,
                    playlistId = null,
                    clientType = type,
                    clientName = name,
                    clientVersion = version,
                    userAgent = ua,
                    baseUrl = YOUTUBE_BASE_URL,
                    signatureTimestamp = signatureTimestamp,
                    extraContext = { ctx ->
                        if (type == ClientType.TV_SAMSUNG) {
                            ctx.addProperty("deviceMake", "Samsung")
                            ctx.addProperty("deviceModel", "UKS9800")
                            ctx.addProperty("osName", "Tizen")
                            ctx.addProperty("osVersion", "2.4.0")
                        }
                    }
                )
            var response = requestPlayer()
            val retries = if (type == ClientType.TV_SAMSUNG || type == ClientType.TV_OLD) 1 else 0
            if (retries > 0 && response.getAsJsonObject("playabilityStatus")?.get("status")?.asString == "UNPLAYABLE") {
                kotlinx.coroutines.delay(300L)
                response = requestPlayer()
            }
            if (isPlayerResponseValid(response)) return@withContext response to type.name
            logPlayerFailure(name, response)
        }
        null
    }

    /**
     * Generic InnerTube player request with configurable client.
     */
    private suspend fun playerWithClient(
        videoId: String,
        playlistId: String?,
        clientType: ClientType,
        clientName: String,
        clientVersion: String,
        userAgent: String,
        baseUrl: String,
        signatureTimestamp: Int? = null,
        extraContext: (JsonObject) -> Unit = {}
    ): JsonObject = withContext(Dispatchers.IO) {
        val clientContext = JsonObject().apply {
            addProperty("clientName", clientName)
            addProperty("clientVersion", clientVersion)
            addProperty("hl", Locale.getDefault().language)
            addProperty("gl", Locale.getDefault().country.ifEmpty { "US" })
            visitorData?.let { addProperty("visitorData", it) }
            if (clientType in setOf(ClientType.TV_SAMSUNG, ClientType.WEB_EMBEDDED, ClientType.TV_OLD, ClientType.TV)) {
                addProperty("userAgent", userAgent)
            }
            extraContext(this)
        }
        val context = JsonObject().apply { add("client", clientContext) }

        val body = JsonObject().apply {
            add("context", context)
            addProperty("videoId", videoId)
            playlistId?.let { addProperty("playlistId", it) }
            addProperty("contentCheckOk", true)
            addProperty("racyCheckOk", true)
            
            // Inject official signature timestamp if available to generate valid, unblocked cipher URLs
            if (signatureTimestamp != null) {
                val contentContext = JsonObject().apply {
                    addProperty("html5Preference", "HTML5_PREF_WANTS")
                    addProperty("signatureTimestamp", signatureTimestamp)
                }
                val playbackCtx = JsonObject().apply {
                    add("contentPlaybackContext", contentContext)
                }
                add("playbackContext", playbackCtx)
            }
        }

        val mediaType = JSON_MEDIA_TYPE.toMediaType()
        val requestBody = gson.toJson(body).toRequestBody(mediaType)

        // Match Prism's player request shape: player calls use the client headers and
        // do not append the static API key used by general browse/search requests.
        val isYoutubeHost = baseUrl.contains("www.youtube.com", ignoreCase = true)
        val headerMap = buildHeaders(clientType, isYoutube = isYoutubeHost)

        val request = Request.Builder()
            .url("$baseUrl/player?prettyPrint=false")
            .post(requestBody)
            .apply {
                headerMap.forEach { (k, v) ->
                    // Prism does not send the legacy format-version override on player requests.
                    if (k != "X-Goog-Api-Format-Version") header(k, v)
                }
                // The selected client UA must be the single effective User-Agent.
                header("User-Agent", userAgent)
                // Mobile ANDROID/IOS clients do not support cookie/SAPISIDHASH auth.
                // buildHeaders() adds cookies only for WEB and WEB_REMIX clients.
                visitorData?.let { header("X-Goog-Visitor-Id", it) }
            }
            .build()

        return@withContext try {
            val response = httpClient.executeSuspended(request)
            response.use {
                val responseBody = it.body.string()
                val parsed = runCatching {
                    JsonParser.parseString(responseBody).asJsonObject
                }.getOrElse { parseError ->
                    Log.w(TAG, "Player $clientName returned non-JSON HTTP ${it.code}: ${parseError.message}")
                    JsonObject()
                }
                if (!it.isSuccessful) {
                    val message = parsed.getAsJsonObject("error")?.get("message")?.asString
                    Log.w(TAG, "Player $clientName HTTP ${it.code}: ${message ?: responseBody.take(240)}")
                }
                parsed
            }
        } catch (e: Exception) {
            Log.w(TAG, "Player $clientName failed: ${e.message}", e)
            JsonObject()
        }
    }


    // ========== Validation ==========

    private fun isPlayerResponseValid(response: JsonObject): Boolean {
        if (response.entrySet().isEmpty()) return false
        val status = response.getAsJsonObject("playabilityStatus")?.get("status")?.asString
        if (status != "OK") return false

        // Do not accept video-only or SABR-only responses as usable audio clients.
        // The native parser needs an ordinary audio format with a direct URL or decipherable cipher.
        val streamingData = response.getAsJsonObject("streamingData") ?: return false
        return sequenceOf(
            streamingData.getAsJsonArray("adaptiveFormats"),
            streamingData.getAsJsonArray("formats")
        ).filterNotNull().any { formats ->
            formats.any { element ->
                runCatching {
                    val format = element.asJsonObject
                    val mimeType = format.get("mimeType")?.asString.orEmpty()
                    mimeType.startsWith("audio/", ignoreCase = true) &&
                        (!format.get("url")?.asString.isNullOrBlank() ||
                            !format.get("signatureCipher")?.asString.isNullOrBlank() ||
                            !format.get("cipher")?.asString.isNullOrBlank())
                }.getOrDefault(false)
            }
        }
    }

    private fun logPlayerFailure(clientName: String, response: JsonObject) {
        val status = response.getAsJsonObject("playabilityStatus")?.get("status")?.asString
        val reason = response.getAsJsonObject("playabilityStatus")?.get("reason")?.asString
        val hasStreamingData = response.has("streamingData")
        val streamKeys = response.getAsJsonObject("streamingData")?.keySet()?.joinToString() ?: "none"
        val errorMessage = response.getAsJsonObject("error")?.get("message")?.asString
        Log.w(
            TAG,
            "$clientName player failed — status=$status, reason=$reason, error=$errorMessage, " +
                "hasStreamingData=$hasStreamingData, streamKeys=[$streamKeys]"
        )
    }

    /**
     * Next endpoint — get queue, related songs, lyrics endpoint
     */
    suspend fun next(
        videoId: String?,
        playlistId: String? = null,
        playlistSetVideoId: String? = null,
        index: Int? = null,
        params: String? = null,
        continuation: String? = null
    ): JsonObject = withContext(Dispatchers.IO) {
        val body = JsonObject().apply {
            add("context", webRemixContext())
            if (continuation != null) {
                addProperty("continuation", continuation)
            } else {
                videoId?.let { addProperty("videoId", it) }
                playlistId?.let { addProperty("playlistId", it) }
                playlistSetVideoId?.let { addProperty("playlistSetVideoId", it) }
                index?.let { addProperty("index", it) }
                params?.let { addProperty("params", it) }
            }
        }
        post("$BASE_URL/next", body, ClientType.WEB_REMIX)
    }

    /**
     * Next endpoint with standard ANDROID client for robust metadata/engagement parsing.
     */
    suspend fun nextAndroid(videoId: String? = null, continuation: String? = null): JsonObject = withContext(Dispatchers.IO) {
        val body = JsonObject().apply {
            add("context", androidContext())
            if (continuation != null) {
                addProperty("continuation", continuation)
            } else {
                videoId?.let { addProperty("videoId", it) }
            }
        }
        post("$YOUTUBE_BASE_URL/next", body, ClientType.ANDROID)
    }

    /**
     * Next endpoint using standard YouTube Web host for un-obfuscated guest likes count extraction.
     */
    suspend fun nextYoutubeWeb(videoId: String? = null, continuation: String? = null): JsonObject = withContext(Dispatchers.IO) {
        val body = JsonObject().apply {
            add("context", webContext())
            if (continuation != null) {
                addProperty("continuation", continuation)
            } else {
                videoId?.let { addProperty("videoId", it) }
            }
        }
        post("$YOUTUBE_BASE_URL/next", body, ClientType.WEB)
    }


    /**
     * Account menu endpoint — used to fetch user's profile data
     */
    suspend fun accountMenu(): JsonObject = withContext(Dispatchers.IO) {
        val body = JsonObject().apply {
            add("context", webRemixContext())
        }
        post("$BASE_URL/account/account_menu", body, ClientType.WEB_REMIX)
    }

    // ========== HTTP Layer ==========
 
    private suspend fun post(
        url: String,
        body: JsonObject,
        clientType: ClientType,
        anonymous: Boolean = false,
        visitorDataOverride: String? = null,
        includeApiKey: Boolean = true
    ): JsonObject = withContext(Dispatchers.IO) {
        val isYoutube = url.contains("www.youtube.com")
        if (includeApiKey) {
            if (isYoutube) refreshYoutubeApiKey()
            else if (clientType == ClientType.WEB_REMIX) refreshWebRemixIdentity()
        }
        val activeApiKey = when {
            isYoutube -> youtubeApiKey
            clientType == ClientType.WEB_REMIX -> webRemixApiKey
            else -> INNER_TUBE_API_KEY
        }
        val mediaType = JSON_MEDIA_TYPE.toMediaType()
        val requestBody = gson.toJson(body).toRequestBody(mediaType)
        val requestUrl = if (includeApiKey) {
            "$url?key=$activeApiKey&prettyPrint=false"
        } else {
            "$url?prettyPrint=false"
        }

        val requestBuilder = Request.Builder()
            .url(requestUrl)
            .post(requestBody)

        buildHeaders(clientType, isYoutube).forEach { (key, value) ->
            // Player endpoints omit the legacy format-version header, matching Prism's request shape.
            if (includeApiKey || key != "X-Goog-Api-Format-Version") {
                // Signed-out searches must not be biased by account search history.
                if (!anonymous || (key != "Cookie" && key != "Authorization")) {
                    requestBuilder.header(key, value)
                }
            }
        }
 
        visitorDataOverride?.takeIf { it.isNotBlank() }?.let {
            requestBuilder.header("X-Goog-Visitor-Id", it)
        }
        val request = requestBuilder.build()
 
        return@withContext try {
            val response = httpClient.executeSuspended(request)
            response.use {
                val responseBody = it.body.string()
                val parsed = runCatching {
                    JsonParser.parseString(responseBody).asJsonObject
                }.getOrElse { parseError ->
                    Log.w(TAG, "Invalid JSON from $url [${clientType.name}]: ${parseError.message}")
                    JsonObject()
                }

                if (!it.isSuccessful) {
                    val errorMessage = parsed.getAsJsonObject("error")?.get("message")?.asString
                    Log.w(
                        TAG,
                        "HTTP ${it.code} for $url [${clientType.name}]: " +
                            (errorMessage ?: responseBody.take(240))
                    )
                    parsed
                } else {
                    // Extract visitor data from response if available.
                    parsed.getAsJsonObject("responseContext")
                        ?.get("visitorData")?.asString?.let { returnedVisitor ->
                            if (visitorData == null) {
                                visitorData = returnedVisitor
                                Log.d(TAG, "Got visitor data from response")
                            }
                        }
                    parsed
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Request failed [${clientType.name}]: ${e.message}", e)
            JsonObject()
        }
    }

    /**
     * Like a video/song to influence preferences/recap on YouTube Music
     */
    suspend fun like(videoId: String): JsonObject = withContext(Dispatchers.IO) {
        val body = JsonObject().apply {
            add("context", webRemixContext())
            val target = JsonObject().apply {
                addProperty("videoId", videoId)
            }
            add("target", target)
        }
        post("$BASE_URL/like/like", body, ClientType.WEB_REMIX)
    }

    /**
     * Dislike a video/song on YouTube Music
     */
    suspend fun dislike(videoId: String): JsonObject = withContext(Dispatchers.IO) {
        val body = JsonObject().apply {
            add("context", webRemixContext())
            val target = JsonObject().apply {
                addProperty("videoId", videoId)
            }
            add("target", target)
        }
        post("$BASE_URL/like/dislike", body, ClientType.WEB_REMIX)
    }

    /**
     * Remove a like to sync preference state
     */
    suspend fun removeLike(videoId: String): JsonObject = withContext(Dispatchers.IO) {
        val body = JsonObject().apply {
            add("context", webRemixContext())
            val target = JsonObject().apply {
                addProperty("videoId", videoId)
            }
            add("target", target)
        }
        post("$BASE_URL/like/removelike", body, ClientType.WEB_REMIX)
    }

    // ========== Playlist Management ==========

    /**
     * Create a new playlist on the user's YouTube Music account.
     */
    suspend fun createPlaylist(
        title: String,
        description: String = "",
        privacyStatus: String = "PRIVATE", // PRIVATE, PUBLIC, UNLISTED
        videoIds: List<String> = emptyList()
    ): JsonObject = withContext(Dispatchers.IO) {
        val body = JsonObject().apply {
            add("context", webRemixContext())
            addProperty("title", title)
            addProperty("description", description)
            addProperty("privacyStatus", privacyStatus)
            // Include videoIds even for an empty playlist to keep the request shape consistent.
            val arr = com.google.gson.JsonArray()
            videoIds.forEach { arr.add(it) }
            add("videoIds", arr)
        }
        post("$BASE_URL/playlist/create", body, ClientType.WEB_REMIX)
    }

    /**
     * Delete a playlist from the user's YouTube Music library.
     */
    suspend fun deletePlaylist(playlistId: String): JsonObject = withContext(Dispatchers.IO) {
        val body = JsonObject().apply {
            add("context", webRemixContext())
            addProperty("playlistId", playlistId)
        }
        post("$BASE_URL/playlist/delete", body, ClientType.WEB_REMIX)
    }

    /**
     * Add songs to an existing playlist on YouTube Music.
     */
    suspend fun addToPlaylist(playlistId: String, videoIds: List<String>): JsonObject = withContext(Dispatchers.IO) {
        val actions = com.google.gson.JsonArray()
        videoIds.forEach { videoId ->
            val action = JsonObject().apply {
                addProperty("action", "ACTION_ADD_VIDEO")
                addProperty("addedVideoId", videoId)
                addProperty("dedupeOption", "DEDUPE_OPTION_SKIP")
            }
            actions.add(action)
        }
        val body = JsonObject().apply {
            add("context", webRemixContext())
            addProperty("playlistId", playlistId)
            add("actions", actions)
        }
        post("$BASE_URL/browse/edit_playlist", body, ClientType.WEB_REMIX)
    }

    /**
     * Edit an owned YouTube Music playlist. Privacy values are PRIVATE, UNLISTED or PUBLIC.
     * Each property is an independent ACTION_SET_* entry, matching YouTube Music's web client.
     */
    suspend fun editPlaylist(
        playlistId: String,
        title: String? = null,
        description: String? = null,
        privacyStatus: String? = null
    ): JsonObject = withContext(Dispatchers.IO) {
        require(playlistId.isNotBlank()) { "Playlist ID is missing." }
        require(privacyStatus == null || privacyStatus in setOf("PRIVATE", "UNLISTED", "PUBLIC")) {
            "Choose Private, Unlisted or Public."
        }
        val actions = com.google.gson.JsonArray()
        title?.takeIf { it.isNotBlank() }?.let { value ->
            actions.add(JsonObject().apply {
                addProperty("action", "ACTION_SET_PLAYLIST_NAME")
                addProperty("playlistName", value.trim())
            })
        }
        description?.let { value ->
            actions.add(JsonObject().apply {
                addProperty("action", "ACTION_SET_PLAYLIST_DESCRIPTION")
                addProperty("playlistDescription", value)
            })
        }
        privacyStatus?.let { value ->
            actions.add(JsonObject().apply {
                addProperty("action", "ACTION_SET_PLAYLIST_PRIVACY")
                addProperty("playlistPrivacy", value)
            })
        }
        require(actions.size() > 0) { "There are no playlist changes to save." }
        val body = JsonObject().apply {
            add("context", webRemixContext())
            addProperty("playlistId", playlistId.removePrefix("VL"))
            add("actions", actions)
        }
        post("$BASE_URL/browse/edit_playlist", body, ClientType.WEB_REMIX)
    }

    // ========== Subscriptions ==========

    /**
     * Subscribe to a YouTube Music artist channel.
     */
    suspend fun subscribe(channelId: String): JsonObject = withContext(Dispatchers.IO) {
        val channelIds = com.google.gson.JsonArray().apply { add(channelId) }
        val body = JsonObject().apply {
            add("context", webRemixContext())
            add("channelIds", channelIds)
        }
        post("$BASE_URL/subscription/subscribe", body, ClientType.WEB_REMIX)
    }

    /**
     * Unsubscribe from a YouTube Music artist channel.
     */
    suspend fun unsubscribe(channelId: String): JsonObject = withContext(Dispatchers.IO) {
        val channelIds = com.google.gson.JsonArray().apply { add(channelId) }
        val body = JsonObject().apply {
            add("context", webRemixContext())
            add("channelIds", channelIds)
        }
        post("$BASE_URL/subscription/unsubscribe", body, ClientType.WEB_REMIX)
    }

    private fun parseCookieMap(cookie: String): Map<String, String> {
        return cookie.split(";").mapNotNull {
            val parts = it.split("=", limit = 2)
            if (parts.size == 2) parts[0].trim() to parts[1].trim() else null
        }.toMap()
    }

    private fun sha1(input: String): String {
        val md = java.security.MessageDigest.getInstance("SHA-1")
        val bytes = md.digest(input.toByteArray())
        return bytes.joinToString("") { "%02x".format(it) }
    }

    enum class ClientType {
        WEB_REMIX,
        WEB,
        IOS,
        ANDROID,
        TV_SAMSUNG,
        WEB_EMBEDDED,
        TV_OLD,
        TV
    }
}
