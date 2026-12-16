package com.dsann.quantune.windows

import com.sun.jna.platform.win32.Crypt32Util
import javafx.application.Platform
import javafx.concurrent.Worker
import javafx.embed.swing.JFXPanel
import javafx.geometry.Insets
import javafx.geometry.Pos
import javafx.scene.Scene
import javafx.scene.control.Button
import javafx.scene.control.Label
import javafx.scene.layout.BorderPane
import javafx.scene.layout.HBox
import javafx.scene.layout.Priority
import javafx.scene.layout.VBox
import javafx.scene.web.WebView
import javafx.stage.Stage
import java.net.CookieHandler
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale
import java.util.prefs.Preferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.SwingUtilities

/**
 * Keeps the YouTube Music browser session local to this Windows user.
 *
 * The cookie header is only kept in memory while Quantune is running. The on-disk
 * copy is protected by Windows DPAPI; it is never written as plaintext preferences,
 * logs, UI text, or a source-controlled value.
 */
object DesktopAccountSession {
    private const val PREF_KEY = "youtubeMusicCookieDpapiV1"
    private const val DPAPI_UI_FORBIDDEN = 0x1
    private const val SIGN_IN_URL =
        "https://accounts.google.com/ServiceLogin?service=youtube&passive=true&continue=https://music.youtube.com/"
    private const val MUSIC_URL = "https://music.youtube.com/"
    private const val WEB_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val preferences = Preferences.userNodeForPackage(DesktopAccountSession::class.java)
    private val toolkitLock = Any()
    private val toolkitStarted = AtomicBoolean(false)
    private val dpapiEntropy =
        "com.dsann.quantune.windows.youtube-session.v1".toByteArray(StandardCharsets.UTF_8)

    @Volatile private var cookieHeader: String? = restoreProtectedCookie()
    @Volatile private var signInStage: Stage? = null
    private var revisionState by mutableIntStateOf(0)

    val sessionVersion: Int get() = revisionState

    val isConnected: Boolean
        get() = !cookieHeader.isNullOrBlank()

    val status: String
        get() = if (isConnected) "Connected to YouTube Music" else "Not connected"

    /** Internal playback-only access; callers must not log or display the returned value. */
    internal fun cookieHeaderOrNull(): String? = cookieHeader?.takeIf(::isValidYouTubeCookieHeader)

    @Synchronized
    fun disconnect() {
        cookieHeader = null
        runCatching { preferences.remove(PREF_KEY); preferences.flush() }
        revisionState += 1
    }

    /** Invalidates credentials only after an authoritative HTTP 401 from YouTube. */
    @Synchronized
    internal fun markSessionExpired() {
        if (cookieHeader == null) return
        cookieHeader = null
        runCatching { preferences.remove(PREF_KEY); preferences.flush() }
        revisionState += 1
    }

    fun openSignInWindow(onConnected: (Boolean) -> Unit = {}) {
        ensureJavaFx()
        Platform.runLater {
            runCatching {
                signInStage?.let { existing ->
                    if (existing.isShowing) {
                        existing.toFront()
                        return@runCatching
                    }
                }

                val stage = Stage()
                signInStage = stage
                stage.title = "Connect YouTube Music · Quantune"
                stage.minWidth = 780.0
                stage.minHeight = 560.0

                val browser = WebView()
                browser.isContextMenuEnabled = true
                browser.engine.userAgent = WEB_USER_AGENT

                val heading = Label("Connect your YouTube Music account")
                val explanation = Label(
                    "Sign in in this window. Quantune only receives the browser session after you press Continue."
                ).apply { isWrapText = true }
                val statusLabel = Label("Complete Google sign-in and let YouTube Music open.")
                    .apply { isWrapText = true }
                val continueButton = Button("Continue").apply { isDisable = true }
                val cancelButton = Button("Cancel")
                var pendingCookieHeader: String? = null

                fun inspectSession() {
                    val host = runCatching { URI(browser.engine.location).host?.lowercase(Locale.ROOT) }
                        .getOrNull()
                    if (host != "music.youtube.com") {
                        pendingCookieHeader = null
                        continueButton.isDisable = true
                        statusLabel.text = "Finish Google sign-in. YouTube Music must open before the session can be connected."
                        return
                    }

                    val current = readMusicCookieHeader()
                    if (current != null && isValidYouTubeCookieHeader(current)) {
                        pendingCookieHeader = current
                        continueButton.isDisable = false
                        statusLabel.text = "YouTube Music sign-in detected. Press Continue to connect it to Quantune."
                    } else {
                        pendingCookieHeader = null
                        continueButton.isDisable = true
                        statusLabel.text =
                            "YouTube Music opened, but the required signed-in session is not available yet. Complete sign-in and retry."
                    }
                }

                browser.engine.loadWorker.stateProperty().addListener { _, _, state ->
                    when (state) {
                        Worker.State.SUCCEEDED -> inspectSession()
                        Worker.State.FAILED -> {
                            continueButton.isDisable = true
                            statusLabel.text = browser.engine.loadWorker.exception?.message
                                ?.take(220)
                                ?: "The sign-in page could not be loaded."
                        }
                        else -> Unit
                    }
                }

                continueButton.setOnAction {
                    val latest = readMusicCookieHeader()
                    val confirmed = latest?.takeIf(::isValidYouTubeCookieHeader)
                        ?: pendingCookieHeader?.takeIf(::isValidYouTubeCookieHeader)
                    if (confirmed == null) {
                        pendingCookieHeader = null
                        continueButton.isDisable = true
                        statusLabel.text = "The YouTube Music session is no longer available. Finish sign-in and retry."
                    } else {
                        runCatching { saveProtectedCookie(confirmed) }
                            .onSuccess {
                                statusLabel.text = "Account connected securely."
                                signInStage = null
                                stage.close()
                                onConnected(true)
                            }
                            .onFailure { error ->
                                statusLabel.text = error.message
                                    ?: "Windows could not protect the account session."
                            }
                    }
                }
                cancelButton.setOnAction {
                    pendingCookieHeader = null
                    signInStage = null
                    stage.close()
                    onConnected(false)
                }

                val buttons = HBox(10.0, statusLabel, continueButton, cancelButton).apply {
                    alignment = Pos.CENTER_RIGHT
                    padding = Insets(12.0, 14.0, 12.0, 14.0)
                    HBox.setHgrow(statusLabel, Priority.ALWAYS)
                }
                val header = VBox(5.0, heading, explanation).apply {
                    padding = Insets(14.0)
                }
                val root = BorderPane().apply {
                    top = header
                    center = browser
                    bottom = buttons
                }
                stage.scene = Scene(root, 1040.0, 760.0)
                stage.setOnHidden {
                    if (signInStage === stage) signInStage = null
                }
                stage.show()
                browser.engine.load(SIGN_IN_URL)
            }.onFailure { error ->
                signInStage = null
                onConnected(false)
                throw error
            }
        }
    }

    private fun ensureJavaFx() {
        if (toolkitStarted.get()) return
        synchronized(toolkitLock) {
            if (toolkitStarted.get()) return
            if (SwingUtilities.isEventDispatchThread()) {
                JFXPanel()
            } else {
                SwingUtilities.invokeAndWait { JFXPanel() }
            }
            Platform.setImplicitExit(false)
            toolkitStarted.set(true)
        }
    }

    private fun readMusicCookieHeader(): String? = runCatching {
        val handler = CookieHandler.getDefault()
        if (handler == null) {
            null
        } else {
            val values = handler.get(URI(MUSIC_URL), emptyMap())
            values.entries.firstOrNull { it.key.equals("Cookie", ignoreCase = true) }
                ?.value
                ?.joinToString("; ")
                ?.takeIf { it.isNotBlank() }
        }
    }.getOrNull()

    private fun isValidYouTubeCookieHeader(value: String): Boolean {
        val cookies = value.split(';').mapNotNull { item ->
            val parts = item.trim().split('=', limit = 2)
            if (parts.size != 2) null else parts[0].trim() to parts[1].trim()
        }.toMap()
        val sapisid = cookies["SAPISID"] ?: cookies["__Secure-3PAPISID"]
        return !sapisid.isNullOrBlank() && !cookies["HSID"].isNullOrBlank()
    }

    @Synchronized
    private fun saveProtectedCookie(value: String) {
        require(isValidYouTubeCookieHeader(value)) {
            "The YouTube Music browser session is incomplete. Sign in again and retry."
        }
        check(isWindows()) { "Secure YouTube account storage requires Windows DPAPI." }
        val plain = value.toByteArray(StandardCharsets.UTF_8)
        try {
            val protected = Crypt32Util.cryptProtectData(
                plain,
                dpapiEntropy,
                DPAPI_UI_FORBIDDEN,
                "Quantune YouTube Music session",
                null
            )
            preferences.put(PREF_KEY, Base64.getEncoder().encodeToString(protected))
            preferences.flush()
            cookieHeader = value
            revisionState += 1
            protected.fill(0)
        } finally {
            plain.fill(0)
        }
    }

    private fun restoreProtectedCookie(): String? {
        if (!isWindows()) return null
        val stored = runCatching { preferences.get(PREF_KEY, null) }.getOrNull() ?: return null
        val protected = runCatching { Base64.getDecoder().decode(stored) }.getOrNull() ?: return null
        return try {
            val plain = Crypt32Util.cryptUnprotectData(
                protected,
                dpapiEntropy,
                DPAPI_UI_FORBIDDEN,
                null
            )
            try {
                String(plain, StandardCharsets.UTF_8)
                    .takeIf(::isValidYouTubeCookieHeader)
            } finally {
                plain.fill(0)
            }
        } catch (_: Throwable) {
            runCatching { preferences.remove(PREF_KEY); preferences.flush() }
            null
        } finally {
            protected.fill(0)
        }
    }

    private fun isWindows(): Boolean =
        System.getProperty("os.name").orEmpty().startsWith("Windows", ignoreCase = true)
}
