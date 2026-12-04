package com.dsann.music.data.innertube

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.services.youtube.InnertubeClientRequestInfo
import org.schabi.newpipe.extractor.services.youtube.PoTokenProvider
import org.schabi.newpipe.extractor.services.youtube.PoTokenResult
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Web-client PO token generation for NewPipe Extractor.
 *
 * The token is generated locally by YouTube's BotGuard challenge inside an isolated WebView.
 * No token is hard-coded, fabricated, or sent to a third-party token service.
 */
internal data class WebRemixPoTokenResult(
    val visitorData: String,
    val gvsPoToken: String
)

internal object QuantunePoTokenProvider : PoTokenProvider {
    private const val TAG = "QuantunePoToken"
    private const val GENERATE_IT_URL = "https://www.youtube.com/api/jnn/v1/GenerateIT"
    private const val BOTGUARD_API_KEY = "AIzaSyDyT5W0Jh49F30Pqqtyfdf7pDLFKLJoAnw"
    private const val REQUEST_KEY = "O43z0dpjhgX20SCx4KAo"
    private const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    private const val BRIDGE_NAME = "QuantunePoTokenBridge"
    private const val TIMEOUT_SECONDS = 35L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val requestIds = AtomicLong()
    private val challengeStarted = AtomicBoolean(false)
    private val pendingTokens = ConcurrentHashMap<String, Waiter<String>>()
    private val lock = Any()

    @Volatile private var appContext: Context? = null
    private var webView: WebView? = null
    private var initialization: Waiter<Unit>? = null
    private var visitorData: String? = null
    private var challengeVideoId: String? = null
    private var challengeVisitorData: String? = null
    private var challengeCookie: String? = null
    private var streamingPoToken: String? = null
    private var webRemixGvsPoToken: String? = null
    private var webRemixGvsVideoId: String? = null
    private var expiresAtMs: Long = 0L
    private var webViewDisabled = false

    /** CountDownLatch is used instead of CompletableFuture to retain Android 6/API 23 support. */
    private class Waiter<T : Any> {
        private val latch = CountDownLatch(1)
        @Volatile private var finished = false
        @Volatile private var result: T? = null
        @Volatile private var failure: Throwable? = null
        val isSuccessful: Boolean get() = finished && failure == null
        @Synchronized fun complete(value: T) {
            if (finished) return
            result = value
            finished = true
            latch.countDown()
        }
        @Synchronized fun fail(error: Throwable) {
            if (finished) return
            failure = error
            finished = true
            latch.countDown()
        }
        fun await(timeout: Long, unit: TimeUnit): T {
            if (!latch.await(timeout, unit)) throw TimeoutException("Timed out waiting for PO token generation")
            failure?.let { throw it }
            return result ?: throw IllegalStateException("PO token operation completed without a result")
        }
    }

    fun initialize(context: Context) {
        appContext = context.applicationContext
    }

    /**
     * WEB_REMIX currently requires a video-bound token on GVS URLs only.
     * It must not reuse the NewPipe WEB player's visitor-bound and player-request tokens.
     */
    fun getWebRemixPoToken(videoId: String): WebRemixPoTokenResult? {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            Log.w(TAG, "Skipping synchronous WEB_REMIX PO token generation on the main thread")
            return null
        }
        return try {
            synchronized(lock) {
                if (webViewDisabled) return null
                val currentCookie = InnerTubeClient.cookie
                if (challengeCookie != currentCookie && challengeVideoId != null) {
                    visitorData = null
                    streamingPoToken = null
                    webRemixGvsPoToken = null
                    webRemixGvsVideoId = null
                }
                val visitor = visitorData?.takeIf { it.isNotBlank() }
                    ?: fetchVisitorData().also { visitorData = it }
                ensureReady(videoId, visitor, currentCookie)
                val gvsToken = if (webRemixGvsVideoId == videoId) {
                    webRemixGvsPoToken
                } else {
                    null
                } ?: generateToken(videoId).also {
                    webRemixGvsPoToken = it
                    webRemixGvsVideoId = videoId
                }
                WebRemixPoTokenResult(visitor, gvsToken)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "WEB_REMIX GVS PO token generation failed", t)
            null
        }
    }

    override fun getWebClientPoToken(videoId: String): PoTokenResult? {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            Log.w(TAG, "Skipping synchronous PO token generation on the main thread")
            return null
        }
        return try {
            synchronized(lock) {
                if (webViewDisabled) return null
                val currentCookie = InnerTubeClient.cookie
                if (challengeCookie != currentCookie && challengeVideoId != null) {
                    visitorData = null
                    streamingPoToken = null
                    webRemixGvsPoToken = null
                    webRemixGvsVideoId = null
                }
                val visitor = visitorData?.takeIf { it.isNotBlank() }
                    ?: fetchVisitorData().also { visitorData = it }
                ensureReady(videoId, visitor, currentCookie)
                val streaming = streamingPoToken ?: generateToken(visitor).also { streamingPoToken = it }
                val player = generateToken(videoId)
                PoTokenResult(visitor, player, streaming)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Web PO token generation failed; NewPipe will continue best-effort", t)
            null
        }
    }

    // This provider intentionally does not claim Android/iOS attestation tokens.
    override fun getAndroidClientPoToken(videoId: String): PoTokenResult? = null
    override fun getIosClientPoToken(videoId: String): PoTokenResult? = null
    override fun getWebEmbedClientPoToken(videoId: String): PoTokenResult? = null

    private fun ensureReady(videoId: String, visitor: String, cookie: String?) {
        // A minter is session-bound to visitor data and the account cookie, not to one track.
        // Reuse it across tracks; only its video-bound GVS tokens change per video ID.
        if (webView != null && initialization?.isSuccessful == true &&
            System.currentTimeMillis() < expiresAtMs &&
            challengeVisitorData == visitor && challengeCookie == cookie
        ) return

        val future = Waiter<Unit>()
        initialization = future
        val context = appContext ?: throw IllegalStateException("Application context is unavailable")

        runOnMain {
            try {
                destroyWebView()
                challengeStarted.set(false)
                streamingPoToken = null
                webRemixGvsPoToken = null
                challengeVideoId = videoId
                challengeVisitorData = visitor
                challengeCookie = cookie
                expiresAtMs = 0L
                streamingPoToken = null
                webRemixGvsPoToken = null
                webRemixGvsVideoId = null

                val view = WebView(context)
                webView = view
                view.settings.javaScriptEnabled = true
                view.settings.domStorageEnabled = false
                view.settings.userAgentString = USER_AGENT
                view.settings.blockNetworkLoads = false
                view.addJavascriptInterface(Bridge(), BRIDGE_NAME)
                view.webChromeClient = object : WebChromeClient() {
                    override fun onConsoleMessage(message: android.webkit.ConsoleMessage): Boolean {
                        if (message.message().contains("Uncaught", ignoreCase = true)) {
                            failInitialization(
                                IllegalStateException("WebView JavaScript error: " + message.message())
                            )
                        }
                        return super.onConsoleMessage(message)
                    }
                }
                view.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String) {
                        if (challengeStarted.compareAndSet(false, true)) {
                            executor.execute {
                                requestBotGuardChallenge(videoId, visitor)
                            }
                        }
                    }
                }
                val html = context.assets.open("quantune_po_token.html").bufferedReader().use { it.readText() }
                view.loadDataWithBaseURL("https://www.youtube.com", html, "text/html", "UTF-8", null)
            } catch (t: Throwable) {
                failInitialization(t)
            }
        }
        future.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
    }

    private fun requestBotGuardChallenge(videoId: String, visitor: String) {
        try {
            val watchPage = fetchWatchPage(videoId, visitor)
            val pageContext = QuantuneBotGuardPageParser.parsePage(watchPage)
            val interpreterUrl = QuantuneBotGuardPageParser.interpreterUrl(pageContext.attestationJson)
            val interpreter = fetchInterpreter(interpreterUrl)
            val challenge = QuantuneBotGuardPageParser.buildChallengeData(
                pageContext.attestationJson,
                interpreter
            )
            val encodedEventId = com.google.gson.Gson().toJson(pageContext.eventId)

            val script = StringBuilder()
                .append("try {\n")
                .append("globalThis.yt = { config_: { EVENT_ID: ")
                .append(encodedEventId)
                .append(" } };\n")
                .append("window.yt = globalThis.yt;\n")
                .append("window.runBotGuard(")
                .append(challenge)
                .append(").then(function(result) {\n")
                .append("window.webPoSignalOutput = result.webPoSignalOutput;\n")
                .append("window.").append(BRIDGE_NAME)
                .append(".onBotGuardResult(result.botguardResponse);\n")
                .append("}).catch(function(error) {\n")
                .append("window.").append(BRIDGE_NAME)
                .append(".onInitializationError(String(error) + \"\\\\n\" + (error.stack || \"\"));\n")
                .append("});\n")
                .append("} catch (error) {\n")
                .append("window.").append(BRIDGE_NAME)
                .append(".onInitializationError(String(error) + \"\\\\n\" + (error.stack || \"\"));\n")
                .append("}")
                .toString()
            evaluate(script)
            Log.d(TAG, "Page-bound BotGuard challenge loaded for video " + videoId)
        } catch (t: Throwable) {
            failInitialization(t)
        }
    }

    private fun fetchWatchPage(videoId: String, visitor: String): String {
        val cookieHeader = listOfNotNull(
            InnerTubeClient.cookie?.takeIf { it.isNotBlank() },
            "SOCS=CAI"
        ).joinToString("; ")
        val headers = mapOf(
            "User-Agent" to listOf(USER_AGENT),
            "Accept" to listOf("text/html"),
            "X-Goog-Visitor-Id" to listOf(visitor),
            "Cookie" to listOf(cookieHeader)
        )
        val url = "https://www.youtube.com/watch?v=" +
            android.net.Uri.encode(videoId) + "&app=desktop"
        val response = NewPipeDownloader.getInstance().get(url, headers)
        if (response.responseCode() != 200) {
            throw IllegalStateException(
                "BotGuard watch page returned HTTP " + response.responseCode()
            )
        }
        val body = response.responseBody()?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("BotGuard watch page was empty")
        require(body.length <= 4 * 1024 * 1024) { "BotGuard watch page exceeded its size limit" }
        return body
    }

    private fun fetchInterpreter(url: String): String {
        val uri = android.net.Uri.parse(url)
        val host = uri.host.orEmpty().lowercase()
        val path = uri.path.orEmpty()
        val trustedHost = host == "www.google.com" || host == "www.gstatic.com"
        val trustedPath = path == "/botguard.js" ||
            (host == "www.google.com" &&
                Regex("^/js/th/[A-Za-z0-9_-]{20,256}\\.js$").matches(path))
        require(
            uri.scheme.equals("https", ignoreCase = true) &&
                (uri.port == -1 || uri.port == 443) &&
                trustedHost && trustedPath && uri.userInfo == null
        ) { "BotGuard returned an untrusted interpreter URL" }

        val response = NewPipeDownloader.getInstance().get(
            url, mapOf("User-Agent" to listOf(USER_AGENT))
        )
        if (response.responseCode() != 200) {
            throw IllegalStateException(
                "BotGuard interpreter returned HTTP " + response.responseCode()
            )
        }
        val body = response.responseBody()?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("BotGuard interpreter was empty")
        require(body.length <= 8 * 1024 * 1024) { "BotGuard interpreter exceeded its size limit" }
        return body
    }

    class Bridge {
        @JavascriptInterface
        fun onBotGuardResult(botguardResponse: String) {
            QuantunePoTokenProvider.executor.execute {
                try {
                    // Current BotGuard minters are asynchronous: await the factory before
                    // declaring the provider ready, then await each per-video token mint.
                    val encodedResponse = com.google.gson.Gson().toJson(botguardResponse)
                    val raw = QuantunePoTokenProvider.postBotGuard(
                        QuantunePoTokenProvider.GENERATE_IT_URL,
                        "[\"${QuantunePoTokenProvider.REQUEST_KEY}\",$encodedResponse]"
                    )
                    val integrity = QuantunePoTokenProvider.parseIntegrityToken(raw)
                    val safeExpiry = (integrity.second - 600L).coerceAtLeast(60L)
                    QuantunePoTokenProvider.expiresAtMs =
                        System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(safeExpiry)
                    QuantunePoTokenProvider.evaluate(
                        """
                        window.integrityToken = ${integrity.first};
                        window.createPoTokenMinter(window.webPoSignalOutput, window.integrityToken)
                            .then(function() {
                                window.QuantunePoTokenBridge.onMinterCreated();
                            })
                            .catch(function(error) {
                                window.QuantunePoTokenBridge.onInitializationError(String(error) + "\\n" + (error.stack || ""));
                            });
                        """.trimIndent()
                    )
                } catch (t: Throwable) {
                    QuantunePoTokenProvider.failInitialization(t)
                }
            }
        }

        @JavascriptInterface
        fun onMinterCreated() {
            QuantunePoTokenProvider.initialization?.complete(Unit)
        }

        @JavascriptInterface
        fun onInitializationError(message: String) {
            QuantunePoTokenProvider.failInitialization(IllegalStateException(message.take(1200)))
        }

        @JavascriptInterface
        fun onPoTokenResult(requestId: String, bytes: String) {
            QuantunePoTokenProvider.pendingTokens.remove(requestId)?.complete(QuantunePoTokenProvider.bytesToBase64(bytes))
        }

        @JavascriptInterface
        fun onPoTokenError(requestId: String, message: String) {
            QuantunePoTokenProvider.pendingTokens.remove(requestId)?.fail(
                IllegalStateException(message.take(1200))
            )
        }
    }

    private fun generateToken(identifier: String): String {
        val id = requestIds.incrementAndGet().toString()
        val result = Waiter<String>()
        pendingTokens[id] = result
        val byteArray = identifier.toByteArray(StandardCharsets.UTF_8)
        val jsBytes = "new Uint8Array([" + byteArray.joinToString(",") { (it.toInt() and 0xff).toString() } + "])"
        val script = """
            window.obtainPoToken($jsBytes).then(function(tokenBytes) {
                var tokenCsv = Array.prototype.join.call(tokenBytes, ",");
                window.$BRIDGE_NAME.onPoTokenResult("$id", tokenCsv);
            }).catch(function(error) {
                window.$BRIDGE_NAME.onPoTokenError("$id", String(error) + "\\n" + (error.stack || ""));
            });
        """.trimIndent()
        evaluate(script)
        return try {
            result.await(15, TimeUnit.SECONDS)
        } finally {
            pendingTokens.remove(id)
        }
    }

    private fun fetchVisitorData(): String {
        val requestInfo = InnertubeClientRequestInfo.ofWebClient()
        requestInfo.clientInfo.clientVersion = YoutubeParsingHelper.getClientVersion()
        return YoutubeParsingHelper.getVisitorDataFromInnertube(
            requestInfo,
            NewPipe.getPreferredLocalization(),
            NewPipe.getPreferredContentCountry(),
            YoutubeParsingHelper.getYouTubeHeaders(),
            YoutubeParsingHelper.YOUTUBEI_V1_URL,
            null,
            false
        )
    }

    private fun postBotGuard(url: String, body: String): String {
        val headers = mapOf(
            "User-Agent" to listOf(USER_AGENT),
            "Accept" to listOf("application/json"),
            "Content-Type" to listOf("application/json+protobuf"),
            "x-goog-api-key" to listOf(BOTGUARD_API_KEY),
            "x-user-agent" to listOf("grpc-web-javascript/0.1")
        )
        val response = NewPipeDownloader.getInstance().post(url, headers, body.toByteArray(StandardCharsets.UTF_8))
        if (response.responseCode() != 200) {
            throw IllegalStateException("BotGuard endpoint returned HTTP ${response.responseCode()}")
        }
        return response.responseBody() ?: throw IllegalStateException("BotGuard endpoint returned an empty body")
    }

    private fun parseIntegrityToken(raw: String): Pair<String, Long> {
        val data = JsonParser.parseString(raw).asJsonArray
        return base64ToUint8Array(data[0].asString) to data[1].asLong
    }

    private fun base64ToUint8Array(value: String): String {
        val bytes = decodeYoutubeBase64(value)
        return "new Uint8Array([" + bytes.joinToString(",") { (it.toInt() and 0xff).toString() } + "])"
    }

    private fun decodeYoutubeBase64(value: String): ByteArray {
        var normalized = value.replace('-', '+').replace('_', '/').replace('.', '=')
        while (normalized.length % 4 != 0) normalized += "="
        return Base64.decode(normalized, Base64.DEFAULT)
    }

    private fun bytesToBase64(csv: String): String {
        val bytes = csv.split(',').filter { it.isNotBlank() }
            .map { it.trim().toInt().also { n -> require(n in 0..255) }.toByte() }
            .toByteArray()
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
            .replace('+', '-')
            .replace('/', '_')
    }

    private fun evaluate(script: String, callback: (() -> Unit)? = null) {
        runOnMain {
            val view = webView ?: throw IllegalStateException("PO token WebView was destroyed")
            view.evaluateJavascript(script) { callback?.invoke() }
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block()
        else if (!mainHandler.post(Runnable { block() })) throw IllegalStateException("Could not post to main thread")
    }

    private fun failInitialization(error: Throwable) {
        Log.w(TAG, "BotGuard initialization failed", error)
        webViewDisabled = error.message?.contains("SyntaxError", ignoreCase = true) == true
        initialization?.fail(error)
    }

    private fun destroyWebView() {
        webView?.let { view ->
            runCatching {
                view.loadUrl("about:blank")
                view.stopLoading()
                view.removeJavascriptInterface(BRIDGE_NAME)
                view.removeAllViews()
                view.destroy()
            }
        }
        webView = null
    }
}
