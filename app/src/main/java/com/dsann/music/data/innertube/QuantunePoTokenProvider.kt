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
internal object QuantunePoTokenProvider : PoTokenProvider {
    private const val TAG = "QuantunePoToken"
    private const val CREATE_URL = "https://www.youtube.com/api/jnn/v1/Create"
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
    private var streamingPoToken: String? = null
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

    /** Supplies the real WEB BotGuard tokens for the WEB_REMIX player and GVS URLs. */
    fun getWebRemixPoToken(videoId: String): PoTokenResult? = getWebClientPoToken(videoId)

    override fun getWebClientPoToken(videoId: String): PoTokenResult? {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            Log.w(TAG, "Skipping synchronous PO token generation on the main thread")
            return null
        }
        return try {
            synchronized(lock) {
                if (webViewDisabled) return null
                val visitor = visitorData ?: fetchVisitorData().also { visitorData = it }
                ensureReady()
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

    private fun ensureReady() {
        if (webView != null && initialization?.isSuccessful == true &&
            System.currentTimeMillis() < expiresAtMs
        ) return

        val future = Waiter<Unit>()
        initialization = future
        val context = appContext ?: throw IllegalStateException("Application context is unavailable")

        runOnMain {
            try {
                destroyWebView()
                challengeStarted.set(false)
                visitorData = null
                streamingPoToken = null
                val view = WebView(context)
                webView = view
                view.settings.javaScriptEnabled = true
                view.settings.domStorageEnabled = false
                // Keep the WebView identity identical to the WEB_REMIX player request.
                view.settings.userAgentString = USER_AGENT
                // BotGuard loads its signed interpreter from YouTube. Blocking network loads
                // prevents the challenge from ever completing and silently disables PO tokens.
                view.settings.blockNetworkLoads = false
                view.addJavascriptInterface(Bridge(), BRIDGE_NAME)
                view.webChromeClient = object : WebChromeClient() {
                    override fun onConsoleMessage(message: android.webkit.ConsoleMessage): Boolean {
                        if (message.message().contains("Uncaught", ignoreCase = true)) {
                            failInitialization(IllegalStateException("WebView JavaScript error: ${message.message()}"))
                        }
                        return super.onConsoleMessage(message)
                    }
                }
                view.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String) {
                        if (challengeStarted.compareAndSet(false, true)) {
                            QuantunePoTokenProvider.executor.execute { requestBotGuardChallenge() }
                        }
                    }
                }
                val html = context.assets.open("quantune_po_token.html").bufferedReader().use { it.readText() }
                view.loadDataWithBaseURL("https://www.youtube.com", html, "text/html", "UTF-8", null)
            } catch (t: Throwable) {
                QuantunePoTokenProvider.failInitialization(t)
            }
        }

        future.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
    }

    private fun requestBotGuardChallenge() {
        try {
            val response = postBotGuard(CREATE_URL, "[\"$REQUEST_KEY\"]")
            val challenge = parseChallengeData(response)
            val script = """
                try {
                    window.runBotGuard($challenge).then(function(result) {
                        window.webPoSignalOutput = result.webPoSignalOutput;
                        window.$BRIDGE_NAME.onBotGuardResult(result.botguardResponse);
                    }, function(error) {
                        window.$BRIDGE_NAME.onInitializationError(String(error) + "\\n" + (error.stack || ""));
                    });
                } catch (error) {
                    window.$BRIDGE_NAME.onInitializationError(String(error) + "\\n" + (error.stack || ""));
                }
            """.trimIndent()
            evaluate(script)
        } catch (t: Throwable) {
            failInitialization(t)
        }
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

    private fun parseChallengeData(raw: String): String {
        val outer = JsonParser.parseString(raw).asJsonArray
        val challenge = if (outer.size() > 1 && outer[1].isJsonPrimitive &&
            outer[1].asJsonPrimitive.isString
        ) {
            JsonParser.parseString(descramble(outer[1].asString)).asJsonArray
        } else {
            outer[0].asJsonArray
        }
        val safeScript = firstString(challenge.get(1) as? JsonArray)
        val trustedUrl = firstString(challenge.get(2) as? JsonArray)
        val interpreterJavascript = JsonObject().apply {
            addProperty("privateDoNotAccessOrElseSafeScriptWrappedValue", safeScript)
            addProperty("privateDoNotAccessOrElseTrustedResourceUrlWrappedValue", trustedUrl)
        }
        return JsonObject().apply {
            addProperty("messageId", challenge[0].asString)
            add("interpreterJavascript", interpreterJavascript)
            addProperty("interpreterHash", challenge[3].asString)
            addProperty("program", challenge[4].asString)
            addProperty("globalName", challenge[5].asString)
            addProperty("clientExperimentsStateBlob", challenge[7].asString)
        }.toString()
    }

    private fun firstString(array: JsonArray?): String? =
        array?.firstOrNull { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    private fun parseIntegrityToken(raw: String): Pair<String, Long> {
        val data = JsonParser.parseString(raw).asJsonArray
        return base64ToUint8Array(data[0].asString) to data[1].asLong
    }

    private fun descramble(value: String): String {
        val bytes = decodeYoutubeBase64(value)
        val descrambled = ByteArray(bytes.size) { index -> (bytes[index].toInt() + 97).toByte() }
        return String(descrambled, StandardCharsets.UTF_8)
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
