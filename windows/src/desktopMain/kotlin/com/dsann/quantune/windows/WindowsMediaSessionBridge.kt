package com.dsann.quantune.windows

import com.google.gson.JsonObject
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.ptr.IntByReference
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.Closeable
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import javax.swing.SwingUtilities

/**
 * Owns the WinRT System Media Transport Controls sidecar.
 * It binds to Quantune's real HWND via GetForWindow, so Windows can display
 * current media metadata and route lock-screen/taskbar transport actions.
 */
internal class WindowsMediaSessionBridge(
    private val player: DesktopPlayer,
    private val onPlay: () -> Unit,
    private val onPause: () -> Unit,
    private val onNext: () -> Unit,
    private val onPrevious: () -> Unit,
    private val onSeek: (Long) -> Unit
) : Closeable {
    private val scheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "Quantune Windows media session").apply { isDaemon = true }
    }
    private val lock = Any()
    @Volatile private var process: Process? = null
    @Volatile private var writer: BufferedWriter? = null
    @Volatile private var started = false

    fun start() {
        if (!isWindows() || started) return
        started = true
        scheduler.scheduleWithFixedDelay(
            {
                runCatching {
                    ensureProcess()
                    sendCurrentMetadata()
                }
            },
            0L,
            1L,
            TimeUnit.SECONDS
        )
    }

    fun refresh() {
        if (!started) return
        scheduler.execute { runCatching { ensureProcess(); sendCurrentMetadata() } }
    }

    private fun ensureProcess() {
        val existing = process
        if (existing?.isAlive == true && writer != null) return
        synchronized(lock) {
            val active = process
            if (active?.isAlive == true && writer != null) return
            runCatching { active?.destroyForcibly() }
            process = null
            writer = null

            val hwnd = findQuantuneWindow() ?: return
            val executable = extractSidecar() ?: return
            val child = ProcessBuilder(
                executable.absolutePath,
                Pointer.nativeValue(hwnd.pointer).toString()
            )
                .redirectErrorStream(true)
                .start()
            process = child
            writer = BufferedWriter(OutputStreamWriter(child.outputStream, StandardCharsets.UTF_8))
            Thread({
                try {
                    BufferedReader(InputStreamReader(child.inputStream, StandardCharsets.UTF_8)).use { reader ->
                        while (true) {
                            val line = reader.readLine() ?: break
                            handleEvent(line)
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    synchronized(lock) {
                        if (process === child) {
                            process = null
                            writer = null
                        }
                    }
                }
            }, "Quantune Windows media-session events").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun findQuantuneWindow(): WinDef.HWND? {
        val currentProcessId = Kernel32.INSTANCE.GetCurrentProcessId()
        var matched: WinDef.HWND? = null
        val callback = object : WinUser.WNDENUMPROC {
            override fun callback(window: WinDef.HWND, data: Pointer?): Boolean {
                val pid = IntByReference()
                User32.INSTANCE.GetWindowThreadProcessId(window, pid)
                if (pid.value == currentProcessId) {
                    val title = CharArray(512)
                    User32.INSTANCE.GetWindowText(window, title, title.size)
                    if (Native.toString(title).contains("Quantune", ignoreCase = true)) {
                        matched = window
                        return false
                    }
                }
                return true
            }
        }
        runCatching { User32.INSTANCE.EnumWindows(callback, null) }
        return matched
    }

    private fun extractSidecar(): java.io.File? = runCatching {
        val bytes = WindowsMediaSessionBridge::class.java.getResourceAsStream("/native/QuantuneSmtc.exe")
            ?.use { it.readBytes() } ?: return null
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            .take(8).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val root = java.io.File(
            System.getenv("LOCALAPPDATA")?.let { java.io.File(it, "Quantune/Native").path }
                ?: java.io.File(System.getProperty("user.home"), ".Quantune/Native").path
        )
        if (!root.exists() && !root.mkdirs()) return null
        val executable = java.io.File(root, "QuantuneSmtc-$digest.exe")
        if (!executable.isFile || executable.length() != bytes.size.toLong()) {
            val temporary = java.io.File(root, executable.name + ".tmp")
            Files.write(temporary.toPath(), bytes)
            try {
                Files.move(
                    temporary.toPath(),
                    executable.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: Exception) {
                Files.move(
                    temporary.toPath(),
                    executable.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING
                )
            }
        }
        executable
    }.getOrNull()

    private fun sendCurrentMetadata() {
        val track = player.currentTrack
        val json = JsonObject().apply {
            addProperty("title", track?.title ?: "Quantune")
            addProperty("artist", track?.artist.orEmpty())
            addProperty("album", track?.album.orEmpty())
            addProperty("durationMs", player.durationMs.coerceAtLeast(0L))
            addProperty("positionMs", player.positionMs.coerceAtLeast(0L))
            addProperty("isPlaying", player.isPlaying)
            addProperty("shuffle", player.shuffle)
            addProperty("repeatOne", player.repeatOne)
            add("sessionButtons", com.google.gson.JsonArray().apply {
                player.sessionButtons.forEach { add(it) }
            })
            val artwork = track?.let(DesktopArtworkCache::cachedFile)
            if (artwork != null) addProperty("thumbnailPath", artwork.absolutePath)
        }
        synchronized(lock) {
            val target = writer ?: return
            runCatching {
                target.write(json.toString())
                target.newLine()
                target.flush()
            }.onFailure {
                writer = null
                process?.destroyForcibly()
                process = null
            }
        }
    }

    private fun handleEvent(line: String) {
        val parts = line.split('|', limit = 2)
        if (parts.isEmpty()) return
        SwingUtilities.invokeLater {
            when (parts[0]) {
                "button" -> when (parts.getOrNull(1)) {
                    "play" -> onPlay()
                    "pause", "stop" -> onPause()
                    "toggle" -> player.togglePlayPause()
                    "next" -> onNext()
                    "previous" -> onPrevious()
                    "back10" -> player.performSessionButton("back10")
                    "ahead30" -> player.performSessionButton("ahead30")
                }
                "seek" -> parts.getOrNull(1)?.toLongOrNull()?.let(onSeek)
                "shuffle" -> parts.getOrNull(1)?.toBooleanStrictOrNull()?.let(player::updateShuffleFromMediaSession)
                "repeat" -> parts.getOrNull(1)?.let { mode ->
                    player.updateRepeatFromMediaSession(mode.equals("Track", ignoreCase = true) || mode.equals("List", ignoreCase = true))
                }
            }
        }
    }

    private fun isWindows(): Boolean =
        System.getProperty("os.name").orEmpty().startsWith("Windows", ignoreCase = true)

    override fun close() {
        started = false
        scheduler.shutdownNow()
        synchronized(lock) {
            runCatching {
                writer?.write("quit")
                writer?.newLine()
                writer?.flush()
            }
            writer = null
            runCatching { process?.destroy() }
            process = null
        }
    }
}
