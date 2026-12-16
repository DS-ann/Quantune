package com.dsann.quantune.windows

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Duration
import java.util.Locale

/**
 * Windows/JVM implementation of Quantune's anonymous InnerTube playback clients.
 * This uses real endpoint responses and accepts only directly usable audio URLs.
 * It does not fabricate BotGuard / PO tokens or bypass stream attestation.
 */
internal class DesktopInnerTubePlaybackResolver {
    companion object {
        private const val YOUTUBE_API = "https://www.youtube.com/youtubei/v1"
        private const val MUSIC_API = "https://music.youtube.com/youtubei/v1"
        private const val API_KEY = "AIzaSyAO_JVGg4tq4r2T5Co2t8G3oG1d1dQ"
        private const val VISIONOS_VERSION = "1.02"
        private const val ANDROID_VERSION = "21.26.364"
        private const val IOS_VERSION = "21.26.4"
        private const val WEB_REMIX_DEFAULT_VERSION = "1.20260707.12.00"
        private const val MAX_JSON_CHARS = 4_000_000
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        private const val ANDROID_UA =
            "com.google.android.youtube/21.26.364 (Linux; U; Android 11) gzip"
        private const val IOS_UA =
            "com.google.ios.youtube/21.26.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
    }

    private val client = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(12))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()
    private val webRemixPoTokenProvider = DesktopWebRemixPoTokenProvider()

    @Volatile private var visionVisitorData: String? = null
    @Volatile private var webRemixClientVersion = WEB_REMIX_DEFAULT_VERSION
    @Volatile private var webRemixVisitorData: String? = null
    @Volatile private var webRemixIdentityUpdatedAt = 0L

    fun resolveInnerTube(videoId: String, durationMs: Long): ResolvedOnlineAudio {
        val android = runCatching {
            playerRequest(
                videoId, "ANDROID", ANDROID_VERSION, ANDROID_UA, YOUTUBE_API, true
            ) {
                addProperty("androidSdkVersion", 30)
                addProperty("osName", "Android")
                addProperty("osVersion", "11")
                addProperty("platform", "MOBILE")
            }
        }.getOrNull()
        if (android != null) {
            runCatching { chooseAudio(android, "InnerTube · Android", durationMs, videoId) }
                .getOrNull()?.let { return it }
        }

        val ios = playerRequest(
            videoId, "IOS", IOS_VERSION, IOS_UA, YOUTUBE_API, true
        ) {
            addProperty("deviceMake", "Apple")
            addProperty("deviceModel", "iPhone16,2")
            addProperty("osName", "iPhone")
            addProperty("osVersion", "18.3.2.22D82")
            addProperty("platform", "MOBILE")
        }
        return chooseAudio(ios, "InnerTube · iOS fallback", durationMs, videoId)
    }

    fun resolveVisionOS(videoId: String, durationMs: Long): ResolvedOnlineAudio {
        val body = JsonObject().apply {
            addProperty("videoId", videoId)
            addProperty("contentCheckOk", true)
            addProperty("racyCheckOk", true)
        }
        var response = visionOsPost("player", body, getVisionOsVisitorData())
        val status = response.getAsJsonObject("playabilityStatus")?.string("status")
        val reason = response.getAsJsonObject("playabilityStatus")?.string("reason").orEmpty()
        if (status == "LOGIN_REQUIRED" && reason.contains("bot", ignoreCase = true)) {
            visionVisitorData = null
            response = visionOsPost("player", body, getVisionOsVisitorData())
        }
        return chooseAudio(response, "VisionOS", durationMs, videoId)
    }

    /** WEB_REMIX player and GVS tokens are generated locally in JavaFX WebView. */
    fun resolveWebRemix(videoId: String, durationMs: Long): ResolvedOnlineAudio {
        refreshWebRemixIdentity()
        val visitor = webRemixVisitorData?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("WEB_REMIX did not return visitor data.")
        val poTokens = webRemixPoTokenProvider.generate(videoId, visitor)
        val context = JsonObject().apply {
            addProperty("clientName", "WEB_REMIX")
            addProperty("clientVersion", webRemixClientVersion)
            addProperty("platform", "DESKTOP")
            addProperty("userAgent", DESKTOP_UA)
            addProperty("hl", Locale.getDefault().language)
            addProperty("gl", Locale.getDefault().country.ifBlank { "US" })
            addProperty("visitorData", poTokens.visitorData)
        }
        val body = JsonObject().apply {
            add("context", JsonObject().apply { add("client", context) })
            add("serviceIntegrityDimensions", JsonObject().apply {
                addProperty("poToken", poTokens.playerRequestPoToken)
            })
            addProperty("videoId", videoId)
            addProperty("contentCheckOk", true)
            addProperty("racyCheckOk", true)
            runCatching {
                org.schabi.newpipe.extractor.services.youtube.YoutubeJavaScriptPlayerManager
                    .getSignatureTimestamp(videoId)
            }.getOrNull()?.let { signatureTimestamp ->
                add("playbackContext", JsonObject().apply {
                    add("contentPlaybackContext", JsonObject().apply {
                        addProperty("signatureTimestamp", signatureTimestamp)
                    })
                })
            }
        }
        val response = postJson(
            MUSIC_API + "/player?key=" + API_KEY + "&prettyPrint=false",
            body,
            DESKTOP_UA,
            mapOf(
                "Origin" to "https://music.youtube.com",
                "Referer" to "https://music.youtube.com/",
                "X-Origin" to "https://music.youtube.com",
                "X-Goog-Api-Format-Version" to "1",
                "X-YouTube-Client-Name" to "67",
                "X-YouTube-Client-Version" to webRemixClientVersion,
                "X-Goog-Visitor-Id" to poTokens.visitorData
            )
        )
        val resolved = chooseAudio(response, "Web Remix · local BotGuard PO token", durationMs, videoId)
        val streamToken = poTokens.streamingDataPoToken
            .takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("WEB_REMIX streaming PO token is missing.")
        return resolved.copy(
            url = appendQueryParameter(resolved.url, "pot", streamToken),
            extractor = "Web Remix · local BotGuard PO token"
        )
    }

    fun resolveSignedIn(videoId: String, durationMs: Long): ResolvedOnlineAudio {
        val cookieHeader = DesktopAccountSession.cookieHeaderOrNull()
            ?: throw IllegalStateException("Connect a YouTube Music account in Quantune Settings first.")
        val cookieMap = cookieHeader.split(';').mapNotNull { pair ->
            val parts = pair.trim().split('=', limit = 2)
            if (parts.size != 2) null else parts[0].trim() to parts[1].trim()
        }.toMap()
        val sapisid = cookieMap["SAPISID"] ?: cookieMap["__Secure-3PAPISID"]
            ?: throw IllegalStateException("The connected YouTube Music session has no SAPISID authorization cookie.")
        val timestamp = System.currentTimeMillis() / 1000L
        val origin = "https://www.youtube.com"
        val authorization = "SAPISIDHASH ${timestamp}_${sha1("$timestamp $sapisid $origin")}"

        data class Candidate(
            val clientName: String,
            val version: String,
            val userAgent: String,
            val label: String,
            val headersId: String
        )

        val candidates = listOf(
            Candidate(
                "TVHTML5", "5.20260707",
                "Mozilla/5.0 (SMART-TV; Linux; Tizen 2.4.0) AppleWebKit/538.1 (KHTML, like Gecko) Version/2.4.0 TV Safari/538.1",
                "Samsung TV", "7"
            ),
            Candidate(
                "WEB_EMBEDDED_PLAYER", "2.20260708.00.00",
                "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/15.5 Safari/605.1.15,gzip(gfe)",
                "Embedded web player", "56"
            ),
            Candidate(
                "TVHTML5", "5.20260707",
                "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version",
                "Legacy TV", "7"
            )
        )

        val failures = mutableListOf<String>()
        for (candidate in candidates) {
            try {
                val response = playerRequest(
                    videoId,
                    candidate.clientName,
                    candidate.version,
                    candidate.userAgent,
                    YOUTUBE_API,
                    true,
                    extraHeaders = mapOf(
                        "Cookie" to cookieHeader,
                        "Authorization" to authorization,
                        "X-Goog-AuthUser" to "0",
                        "X-YouTube-Client-Name" to candidate.headersId,
                        "X-YouTube-Client-Version" to candidate.version
                    )
                ) {
                    addProperty("userAgent", candidate.userAgent)
                    if (candidate.label == "Samsung TV") {
                        addProperty("deviceMake", "Samsung")
                        addProperty("deviceModel", "UKS9800")
                        addProperty("osName", "Tizen")
                        addProperty("osVersion", "2.4.0")
                    }
                }
                return chooseAudio(
                    response,
                    "Signed-in · ${candidate.label}",
                    durationMs,
                    videoId
                ).copy(extractor = "Signed-in clients · ${candidate.label}")
            } catch (error: Exception) {
                val detail = error.message.orEmpty()
                if (detail.contains("HTTP 401")) {
                    DesktopAccountSession.markSessionExpired()
                    throw IllegalStateException(
                        "Your YouTube Music session has expired. Reconnect the account in Settings; anonymous playback fallback remains available.",
                        error
                    )
                }
                failures += candidate.label + ": " + (error.message ?: error.javaClass.simpleName).take(150)
            }
        }
        throw IllegalStateException(
            "The connected YouTube Music session did not return playable audio. " +
                failures.joinToString(" · ")
        )
    }

    private fun playerRequest(
        videoId: String,
        clientName: String,
        clientVersion: String,
        userAgent: String,
        baseUrl: String,
        apiKey: Boolean,
        extraHeaders: Map<String, String> = emptyMap(),
        extraClient: JsonObject.() -> Unit
    ): JsonObject {
        val clientContext = JsonObject().apply {
            addProperty("clientName", clientName)
            addProperty("clientVersion", clientVersion)
            addProperty("hl", Locale.getDefault().language)
            addProperty("gl", Locale.getDefault().country.ifBlank { "US" })
            if (clientName == "TVHTML5" || clientName == "WEB_EMBEDDED_PLAYER") {
                addProperty("userAgent", userAgent)
            }
            extraClient()
        }
        val body = JsonObject().apply {
            add("context", JsonObject().apply { add("client", clientContext) })
            addProperty("videoId", videoId)
            addProperty("contentCheckOk", true)
            addProperty("racyCheckOk", true)
        }
        val url = baseUrl + "/player" +
            (if (apiKey) "?key=" + API_KEY + "&prettyPrint=false" else "?prettyPrint=false")
        return postJson(
            url, body, userAgent,
            mapOf(
                "Origin" to if (baseUrl.contains("music.youtube.com")) "https://music.youtube.com" else "https://www.youtube.com",
                "Referer" to if (baseUrl.contains("music.youtube.com")) "https://music.youtube.com/" else "https://www.youtube.com/",
                "X-Origin" to if (baseUrl.contains("music.youtube.com")) "https://music.youtube.com" else "https://www.youtube.com",
                "X-Goog-Api-Format-Version" to "1",
                "X-YouTube-Client-Name" to when (clientName) {
                    "ANDROID" -> "3"
                    "IOS" -> "5"
                    "TVHTML5" -> "7"
                    "WEB_EMBEDDED_PLAYER" -> "56"
                    else -> "1"
                },
                "X-YouTube-Client-Version" to clientVersion
            ).toMutableMap().apply { putAll(extraHeaders) }
        )
    }


    private fun sha1(value: String): String =
        MessageDigest.getInstance("SHA-1")
            .digest(value.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }

    private fun getVisionOsVisitorData(): String {
        visionVisitorData?.let { return it }
        synchronized(this) {
            visionVisitorData?.let { return it }
            val response = visionOsPost("visitor_id", JsonObject(), null)
            val value = response.getAsJsonObject("responseContext")?.string("visitorData")
                ?.takeIf { it.isNotBlank() }
                ?: throw IllegalStateException("VisionOS did not return visitor data.")
            visionVisitorData = value
            return value
        }
    }

    private fun visionOsPost(endpoint: String, body: JsonObject, visitor: String?): JsonObject {
        val region = Locale.getDefault().country.takeIf { it.matches(Regex("[A-Z]{2}")) } ?: "US"
        val userAgent =
            "com.google.visionos.youtube/" + VISIONOS_VERSION +
                "(RealityDevice14,1; U; CPU visionOS 25_6_0 like Mac OS X; " + region + ")"
        val context = JsonObject().apply {
            addProperty("clientName", "VISIONOS")
            addProperty("clientVersion", VISIONOS_VERSION)
            addProperty("clientScreen", "WATCH")
            addProperty("platform", "MOBILE")
            addProperty("deviceMake", "Apple")
            addProperty("deviceModel", "RealityDevice14,1")
            addProperty("osName", "visionOS")
            addProperty("osVersion", "25.6.0.23O471")
            addProperty("hl", Locale.getDefault().language)
            addProperty("gl", Locale.getDefault().country.ifBlank { "US" })
            addProperty("utcOffsetMinutes", 0)
            visitor?.let { addProperty("visitorData", it) }
        }
        val payload = JsonObject().apply {
            add("context", JsonObject().apply { add("client", context) })
            body.entrySet().forEach { (key, value) -> add(key, value) }
        }
        val headers = buildMap {
            put("X-Goog-Api-Format-Version", "2")
            put("X-YouTube-Client-Name", "101")
            put("X-YouTube-Client-Version", VISIONOS_VERSION)
            visitor?.let { put("X-Goog-Visitor-Id", it) }
        }
        return postJson(YOUTUBE_API + "/" + endpoint + "?prettyPrint=false", payload, userAgent, headers)
    }

    @Synchronized
    private fun refreshWebRemixIdentity() {
        if (System.currentTimeMillis() - webRemixIdentityUpdatedAt < 12L * 60L * 60L * 1000L) return
        runCatching {
            val request = HttpRequest.newBuilder(URI.create("https://music.youtube.com/"))
                .timeout(Duration.ofSeconds(12))
                .header("User-Agent", DESKTOP_UA)
                .header("Accept-Language", Locale.getDefault().language + ",en;q=0.9")
                .GET()
                .build()
            val response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
            if (response.statusCode() !in 200..299) return
            val html = response.body().take(MAX_JSON_CHARS * 2)
            Regex("\"INNERTUBE_CLIENT_VERSION\"\\s*:\\s*\"([^\"]+)\"")
                .find(html)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
                ?.let { webRemixClientVersion = it }
            Regex("\"VISITOR_DATA\"\\s*:\\s*\"([^\"]+)\"")
                .find(html)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
                ?.let { webRemixVisitorData = it }
            webRemixIdentityUpdatedAt = System.currentTimeMillis()
        }
    }

    private fun chooseAudio(
        response: JsonObject,
        route: String,
        durationMs: Long,
        videoId: String
    ): ResolvedOnlineAudio {
        val status = response.getAsJsonObject("playabilityStatus")?.string("status")
        val reason = response.getAsJsonObject("playabilityStatus")?.string("reason")
        if (status != "OK") {
            val detail = if (reason.isNullOrBlank()) "" else ": " + reason.take(220)
            throw IllegalStateException(
                route + " did not return playable audio (status=" + (status ?: "missing") + ")" + detail
            )
        }
        val streaming = response.getAsJsonObject("streamingData")
            ?: throw IllegalStateException(route + " returned no streaming data.")
        val formats = sequenceOf(
            streaming.getAsJsonArray("adaptiveFormats"),
            streaming.getAsJsonArray("formats")
        ).filterNotNull().flatMap { it.asSequence() }.toList()
        val candidates = formats.mapNotNull { element ->
            runCatching {
                val format = element.asJsonObject
                val mime = format.string("mimeType").orEmpty().substringBefore(';').trim()
                if (!mime.startsWith("audio/", ignoreCase = true)) return@runCatching null
                val fullMime = format.string("mimeType").orEmpty()
                val codec = Regex("codecs=\"?([^\";]+)")
                    .find(fullMime)?.groupValues?.getOrNull(1)?.trim()
                val url = playableUrl(format, videoId) ?: return@runCatching null
                if (!isWindowsDecodable(mime, codec)) return@runCatching null
                val bitrate = format.get("bitrate")?.takeIf { it.isJsonPrimitive }?.asLong ?: 0L
                ResolvedOnlineAudio(
                    url = url,
                    mimeType = mime,
                    codec = codec,
                    bitrateBps = bitrate.takeIf { it > 0L },
                    durationMs = durationMs,
                    extractor = route
                )
            }.getOrNull()
        }
        if (candidates.isEmpty()) {
            throw IllegalStateException(
                route + " returned no directly usable Windows audio URL. " +
                    "Encrypted signature-only formats and attestation-only streams are not used."
            )
        }
        val m4a = candidates.filter { isM4a(it.mimeType, it.codec) }
        val mp3 = candidates.filter { it.mimeType.contains("mpeg", true) }
        return (m4a.ifEmpty { mp3 }.ifEmpty { candidates })
            .maxByOrNull { it.bitrateBps ?: 0L } ?: candidates.first()
    }

    private fun playableUrl(format: JsonObject, videoId: String): String? {
        format.string("url")?.takeIf { it.startsWith("https://", ignoreCase = true) }?.let {
            return deobfuscateThrottling(videoId, it)
        }
        val cipher = format.string("signatureCipher") ?: format.string("cipher") ?: return null
        val params = parseQuery(cipher)
        val base = params["url"]?.takeIf { it.startsWith("https://", ignoreCase = true) } ?: return null
        val encryptedSignature = params["s"]?.takeIf { it.isNotBlank() }
        val clearSignature = params["sig"] ?: params["signature"]
        val signature = when {
            !encryptedSignature.isNullOrBlank() -> runCatching {
                org.schabi.newpipe.extractor.services.youtube.YoutubeJavaScriptPlayerManager
                    .deobfuscateSignature(videoId, encryptedSignature)
            }.getOrNull()
            else -> clearSignature
        }?.takeIf { it.isNotBlank() } ?: return null
        val parameter = params["sp"]?.takeIf { it.isNotBlank() } ?: "signature"
        val joiner = if (base.contains("?")) "&" else "?"
        val url = base + joiner + encode(parameter) + "=" + encode(signature)
        return deobfuscateThrottling(videoId, url)
    }

    private fun deobfuscateThrottling(videoId: String, url: String): String =
        runCatching {
            org.schabi.newpipe.extractor.services.youtube.YoutubeJavaScriptPlayerManager
                .getUrlWithThrottlingParameterDeobfuscated(videoId, url)
        }.getOrDefault(url)

    private fun appendQueryParameter(url: String, name: String, value: String): String {
        val query = URI(url).rawQuery.orEmpty()
        val hasParameter = query.split("&").any { part ->
            java.net.URLDecoder.decode(part.substringBefore("="), StandardCharsets.UTF_8) == name
        }
        if (hasParameter) return url
        return url + (if (url.contains("?")) "&" else "?") + encode(name) + "=" + encode(value)
    }

    private fun parseQuery(value: String): Map<String, String> =
        value.split("&").mapNotNull { pair ->
            val parts = pair.split("=", limit = 2)
            if (parts.size != 2) null else runCatching {
                java.net.URLDecoder.decode(parts[0], StandardCharsets.UTF_8) to
                    java.net.URLDecoder.decode(parts[1], StandardCharsets.UTF_8)
            }.getOrNull()
        }.toMap()

    private fun encode(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8)

    private fun isWindowsDecodable(mime: String, codec: String?): Boolean = when {
        mime.contains("audio/mp4", true) || mime.contains("audio/aac", true) -> true
        mime.contains("audio/mpeg", true) -> true
        mime.contains("audio/flac", true) -> true
        mime.contains("audio/ogg", true) -> codec.isNullOrBlank() || codec.contains("vorbis", true)
        else -> false
    }

    private fun isM4a(mime: String, codec: String?): Boolean =
        mime.contains("audio/mp4", true) || mime.contains("audio/aac", true) ||
            codec?.contains("mp4a", true) == true

    private fun postJson(
        url: String,
        body: JsonObject,
        userAgent: String,
        headers: Map<String, String>
    ): JsonObject {
        val builder = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(22))
            .header("Content-Type", "application/json; charset=UTF-8")
            .header("Accept-Language", Locale.getDefault().language + ",en;q=0.9")
            .header("User-Agent", userAgent)
            .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
        headers.forEach { (key, value) -> builder.header(key, value) }
        val response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
        if (response.statusCode() == 401) {
            throw IllegalStateException("YouTube player HTTP 401: the signed-in session is no longer authorized.")
        }
        val raw = response.body().take(MAX_JSON_CHARS)
        val parsed = runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull()
            ?: throw IllegalStateException("YouTube returned an unreadable player response.")
        if (response.statusCode() !in 200..299) {
            val error = parsed.getAsJsonObject("error")?.string("message")
            val detail = error?.takeIf { it.isNotBlank() }?.let { ": " + it.take(180) } ?: "."
            throw IllegalStateException("YouTube player HTTP " + response.statusCode() + detail)
        }
        return parsed
    }

    private fun JsonObject.string(name: String): String? =
        runCatching { get(name)?.takeIf { !it.isJsonNull }?.asString }.getOrNull()
}