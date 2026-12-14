package com.dsann.quantune.windows

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import javafx.application.Platform
import javafx.embed.swing.JFXPanel
import javafx.concurrent.Worker
import javafx.scene.web.WebEngine
import javafx.scene.web.WebView
import netscape.javascript.JSObject
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.swing.SwingUtilities

data class DesktopWebRemixPoTokens(
    val visitorData: String,
    val playerRequestPoToken: String,
    val streamingDataPoToken: String
)

/** Local WEB_REMIX BotGuard token generator. Tokens are generated in JavaFX WebView on this PC. */
class DesktopWebRemixPoTokenProvider {
    companion object {
        private const val CREATE_URL = "https://www.youtube.com/api/jnn/v1/Create"
        private const val GENERATE_IT_URL = "https://www.youtube.com/api/jnn/v1/GenerateIT"
        private const val BOTGUARD_API_KEY = "AIzaSyDyT5W0Jh49F30Pqqtyfdf7pDLFKLJoAnw"
        private const val REQUEST_KEY = "O43z0dpjhgX20SCx4KAo"
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        private const val BRIDGE_NAME = "QuantunePoTokenBridge"
        private const val MAX_RESPONSE_CHARS = 1_000_000
        private val toolkitLock = Any()
        @Volatile private var toolkitReady = false

        private fun ensureToolkit() {
            if (toolkitReady) return
            synchronized(toolkitLock) {
                if (toolkitReady) return
                if (SwingUtilities.isEventDispatchThread()) JFXPanel()
                else SwingUtilities.invokeAndWait { JFXPanel() }
                Platform.setImplicitExit(false)
                toolkitReady = true
            }
        }
    }

    private class Waiter<T : Any> {
        private val latch = CountDownLatch(1)
        private val result = AtomicReference<T?>()
        private val failure = AtomicReference<Throwable?>()
        fun complete(value: T) {
            if (latch.count == 0L) return
            result.set(value)
            latch.countDown()
        }
        fun fail(error: Throwable) {
            if (latch.count == 0L) return
            failure.set(error)
            latch.countDown()
        }
        fun await(seconds: Long): T {
            if (!latch.await(seconds, TimeUnit.SECONDS)) throw TimeoutException("BotGuard timed out.")
            failure.get()?.let { throw it }
            return result.get() ?: throw IllegalStateException("BotGuard returned no result.")
        }
    }

    private val lock = Any()
    private val http = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(12))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()
    private val executor = java.util.concurrent.Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "Quantune Windows BotGuard").apply { isDaemon = true }
    }
    private val sequence = AtomicLong()
    private val pending = ConcurrentHashMap<String, Waiter<String>>()

    @Volatile private var engine: WebEngine? = null
    @Volatile private var view: WebView? = null
    @Volatile private var initialization: Waiter<Unit>? = null
    @Volatile private var expiryMs = 0L
    @Volatile private var cachedVisitor: String? = null
    @Volatile private var cachedStreamingToken: String? = null
    @Volatile private var disabled = false

    fun generate(videoId: String, visitorData: String): DesktopWebRemixPoTokens {
        require(videoId.matches(Regex("[A-Za-z0-9_-]{11}"))) { "Invalid YouTube video ID." }
        require(visitorData.isNotBlank()) { "YouTube visitor data is missing." }
        check(!Platform.isFxApplicationThread()) { "BotGuard must run off the JavaFX thread." }
        synchronized(lock) {
            if (disabled) throw IllegalStateException("The local BotGuard WebView is disabled.")
            ensureMinter(visitorData)
            val streaming = if (cachedVisitor == visitorData && !cachedStreamingToken.isNullOrBlank()) {
                cachedStreamingToken!!
            } else {
                mint(visitorData).also {
                    cachedVisitor = visitorData
                    cachedStreamingToken = it
                }
            }
            return DesktopWebRemixPoTokens(visitorData, mint(videoId), streaming)
        }
    }

    private fun ensureMinter(visitorData: String) {
        if (engine != null &&
            initialization?.let { runCatching { it.await(1) }.isSuccess } == true &&
            System.currentTimeMillis() < expiryMs &&
            cachedVisitor == visitorData
        ) return

        val waiter = Waiter<Unit>()
        initialization = waiter
        cachedVisitor = null
        cachedStreamingToken = null
        expiryMs = 0L
        val challenge = parseChallenge(postBotGuard(CREATE_URL, "[\"" + REQUEST_KEY + "\"]"))
        ensureToolkit()

        Platform.runLater {
            try {
                runCatching { engine?.load("about:blank") }
                val webView = WebView()
                val webEngine = webView.engine
                webEngine.userAgent = USER_AGENT
                view = webView
                engine = webEngine
                var started = false
                webEngine.loadWorker.stateProperty().addListener { _, _, state ->
                    if (state == Worker.State.FAILED) {
                        waiter.fail(webEngine.loadWorker.exception ?: IllegalStateException("YouTube WebView load failed."))
                    } else if (state == Worker.State.SUCCEEDED && !started) {
                        started = true
                        runCatching {
                            val html = DesktopWebRemixPoTokenProvider::class.java
                                .getResource("/quantune_po_token.html")?.readText()
                                ?: throw IllegalStateException("quantune_po_token.html is missing.")
                            webEngine.executeScript(
                                "document.open();document.write(" + com.google.gson.Gson().toJson(html) + ");document.close();"
                            )
                            val window = webEngine.executeScript("window") as? JSObject
                                ?: throw IllegalStateException("JavaFX WebView bridge could not be created.")
                            window.setMember(BRIDGE_NAME, Bridge())
                            val script = """
                                window.runBotGuard(__CHALLENGE__).then(function(result) {
                                    window.webPoSignalOutput = result.webPoSignalOutput;
                                    window.$BRIDGE_NAME.onBotGuardResult(result.botguardResponse);
                                }).catch(function(error) {
                                    window.$BRIDGE_NAME.onInitializationError(String(error) + "\n" + (error.stack || ""));
                                });
                            """.trimIndent().replace("__CHALLENGE__", challenge.toString())
                            webEngine.executeScript(script)
                        }.onFailure { waiter.fail(it) }
                    }
                }
                webEngine.load("https://www.youtube.com/")
            } catch (error: Throwable) {
                waiter.fail(error)
            }
        }

        try {
            waiter.await(45)
        } catch (error: Throwable) {
            runCatching { Platform.runLater { runCatching { engine?.load("about:blank") }; engine = null; view = null } }
            if (error.message?.contains("SyntaxError", ignoreCase = true) == true) disabled = true
            throw error
        }
    }

    inner class Bridge {
        fun onBotGuardResult(botguardResponse: String) {
            executor.execute {
                try {
                    val raw = postBotGuard(
                        GENERATE_IT_URL,
                        "[\"" + REQUEST_KEY + "\"," + com.google.gson.Gson().toJson(botguardResponse) + "]"
                    )
                    val (integrityJs, expiresInSeconds) = parseIntegrity(raw)
                    val safeExpiry = (expiresInSeconds - 600L).coerceAtLeast(60L)
                    expiryMs = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(safeExpiry)
                    evaluate(
                        """
                        window.integrityToken = __INTEGRITY_JS__;
                        window.createPoTokenMinter(window.webPoSignalOutput, window.integrityToken)
                            .then(function() { window.$BRIDGE_NAME.onMinterCreated(); })
                            .catch(function(error) {
                                window.$BRIDGE_NAME.onInitializationError(String(error) + "\n" + (error.stack || ""));
                            });
                        """.trimIndent().replace("__INTEGRITY_JS__", integrityJs)
                    )
                } catch (error: Throwable) {
                    initialization?.fail(error)
                }
            }
        }

        fun onMinterCreated() {
            initialization?.complete(Unit)
        }

        fun onInitializationError(message: String) {
            initialization?.fail(IllegalStateException(message.take(1200)))
        }

        fun onPoTokenResult(id: String, bytesCsv: String) {
            pending.remove(id)?.complete(csvToBase64(bytesCsv))
        }

        fun onPoTokenError(id: String, message: String) {
            pending.remove(id)?.fail(IllegalStateException(message.take(1200)))
        }
    }

    private fun mint(identifier: String): String {
        val id = sequence.incrementAndGet().toString()
        val waiter = Waiter<String>()
        pending[id] = waiter
        val bytes = identifier.toByteArray(StandardCharsets.UTF_8)
        val jsBytes = "new Uint8Array([" +
            bytes.joinToString(",") { (it.toInt() and 0xff).toString() } + "])"
        try {
            evaluate(
                """
                window.obtainPoToken($jsBytes).then(function(tokenBytes) {
                    var tokenCsv = Array.prototype.join.call(tokenBytes, ",");
                    window.$BRIDGE_NAME.onPoTokenResult("$id", tokenCsv);
                }).catch(function(error) {
                    window.$BRIDGE_NAME.onPoTokenError("$id", String(error) + "\n" + (error.stack || ""));
                });
                """.trimIndent()
            )
            return waiter.await(18)
        } finally {
            pending.remove(id)
        }
    }

    private fun evaluate(script: String) {
        val latch = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>()
        Platform.runLater {
            try {
                val activeEngine = engine ?: throw IllegalStateException("BotGuard WebView is unavailable.")
                activeEngine.executeScript(script)
            } catch (error: Throwable) {
                failure.set(error)
            } finally {
                latch.countDown()
            }
        }
        if (!latch.await(8, TimeUnit.SECONDS)) throw TimeoutException("JavaFX script execution timed out.")
        failure.get()?.let { throw it }
    }

    private fun postBotGuard(url: String, body: String): String {
        val request = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(22))
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .header("Origin", "https://www.youtube.com")
            .header("Referer", "https://www.youtube.com/")
            .header("Content-Type", "application/json+protobuf")
            .header("x-goog-api-key", BOTGUARD_API_KEY)
            .header("x-user-agent", "grpc-web-javascript/0.1")
            .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
            .build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
        if (response.statusCode() != 200) {
            throw IllegalStateException("YouTube BotGuard HTTP " + response.statusCode() + ".")
        }
        return response.body().take(MAX_RESPONSE_CHARS).takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("YouTube BotGuard returned an empty response.")
    }

    private fun parseChallenge(raw: String): JsonObject {
        val outer = JsonParser.parseString(raw).asJsonArray
        val challenge = if (
            outer.size() > 1 && outer[1].isJsonPrimitive && outer[1].asJsonPrimitive.isString
        ) {
            JsonParser.parseString(descramble(outer[1].asString)).asJsonArray
        } else outer[0].asJsonArray

        val interpreter = JsonObject().apply {
            addProperty("privateDoNotAccessOrElseSafeScriptWrappedValue", firstString(challenge.get(1) as? JsonArray))
            addProperty("privateDoNotAccessOrElseTrustedResourceUrlWrappedValue", firstString(challenge.get(2) as? JsonArray))
        }
        return JsonObject().apply {
            addProperty("messageId", challenge[0].asString)
            add("interpreterJavascript", interpreter)
            addProperty("interpreterHash", challenge[3].asString)
            addProperty("program", challenge[4].asString)
            addProperty("globalName", challenge[5].asString)
            addProperty("clientExperimentsStateBlob", challenge[7].asString)
        }
    }

    private fun parseIntegrity(raw: String): Pair<String, Long> {
        val data = JsonParser.parseString(raw).asJsonArray
        val bytes = decodeYoutubeBase64(data[0].asString)
        val jsArray = "new Uint8Array([" +
            bytes.joinToString(",") { (it.toInt() and 0xff).toString() } + "])"
        return jsArray to data[1].asLong
    }

    private fun firstString(array: JsonArray?): String? =
        array?.firstOrNull { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    private fun descramble(value: String): String {
        val bytes = decodeYoutubeBase64(value)
        return String(ByteArray(bytes.size) { index -> (bytes[index].toInt() + 97).toByte() }, StandardCharsets.UTF_8)
    }

    private fun decodeYoutubeBase64(value: String): ByteArray {
        var normalized = value.replace('-', '+').replace('_', '/').replace('.', '=')
            .filterNot { it.isWhitespace() }
        while (normalized.length % 4 != 0) normalized += "="
        return Base64.getDecoder().decode(normalized)
    }

    private fun csvToBase64(csv: String): String {
        val bytes = csv.split(',').filter { it.isNotBlank() }
            .map { it.trim().toInt().also { value -> require(value in 0..255) }.toByte() }
            .toByteArray()
        return Base64.getUrlEncoder().encodeToString(bytes)
    }
}
