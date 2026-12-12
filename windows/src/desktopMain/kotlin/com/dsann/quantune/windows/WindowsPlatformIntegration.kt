package com.dsann.quantune.windows

import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinUser
import java.awt.MenuItem
import java.awt.PopupMenu
import java.awt.SystemTray
import java.awt.Toolkit
import java.awt.TrayIcon
import java.awt.image.BufferedImage
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import javax.imageio.ImageIO

/**
 * Desktop equivalents for Android's notification and media-session service:
 * tray transport actions, Windows media keys and playback that survives hiding
 * the main window. Native APIs are active only on Windows.
 */
class WindowsPlatformIntegration(
    private val player: DesktopPlayer,
    private val showMainWindow: () -> Unit,
    private val exitApplication: () -> Unit
) : Closeable {
    private var trayIcon: TrayIcon? = null
    private val mediaKeys = WindowsMediaKeys(
        onPlayPause = player::togglePlayPause,
        onNext = player::next,
        onPrevious = player::previous
    )

    fun install(): Boolean {
        val trayInstalled = installTray()
        mediaKeys.start()
        return trayInstalled
    }

    fun notifyTrackChanged(track: Track) {
        val icon = trayIcon ?: return
        if (player.isHiddenToTray) {
            icon.displayMessage("Now playing · Quantune", track.title + " — " + track.artist, TrayIcon.MessageType.INFO)
        }
    }

    private fun installTray(): Boolean {
        if (!SystemTray.isSupported()) return false
        return runCatching {
            val menu = PopupMenu()
            fun add(label: String, action: () -> Unit) {
                val item = MenuItem(label)
                item.addActionListener { action() }
                menu.add(item)
            }
            add("Show Quantune", showMainWindow)
            menu.addSeparator()
            add("Play / Pause", player::togglePlayPause)
            add("Previous track", player::previous)
            add("Next track", player::next)
            add("Floating mini-player") { player.showMiniPlayerWindow = !player.showMiniPlayerWindow }
            add("Floating lyrics") { player.showLyricsOverlay = !player.showLyricsOverlay }
            menu.addSeparator()
            add("Exit Quantune", exitApplication)

            val image = runCatching {
                WindowsPlatformIntegration::class.java.getResourceAsStream("/quantune-logo.png")?.use { ImageIO.read(it) }
            }.getOrNull() ?: BufferedImage(24, 24, BufferedImage.TYPE_INT_ARGB)
            val icon = TrayIcon(image, "Quantune", menu).apply {
                isImageAutoSize = true
                addActionListener { showMainWindow() }
            }
            SystemTray.getSystemTray().add(icon)
            trayIcon = icon
            true
        }.getOrDefault(false)
    }

    override fun close() {
        mediaKeys.close()
        runCatching { trayIcon?.let { SystemTray.getSystemTray().remove(it) } }
        trayIcon = null
    }
}

/** Register Windows multimedia virtual keys. Occupied keys are skipped safely. */
private class WindowsMediaKeys(
    private val onPlayPause: () -> Unit,
    private val onNext: () -> Unit,
    private val onPrevious: () -> Unit
) : Closeable {
    private val running = AtomicBoolean(false)
    private var threadId: Int = 0
    private var thread: Thread? = null

    fun start() {
        if (!System.getProperty("os.name", "").contains("Windows", ignoreCase = true)) return
        if (!running.compareAndSet(false, true)) return

        thread = Thread({
            threadId = Kernel32.INSTANCE.GetCurrentThreadId()
            val keyMappings = listOf(1 to 0xB3, 2 to 0xB0, 3 to 0xB1)
            val registered = keyMappings.filter { (id, key) ->
                User32.INSTANCE.RegisterHotKey(null, id, WinUser.MOD_NOREPEAT, key)
            }.map { it.first }

            if (registered.isEmpty()) {
                running.set(false)
                return@Thread
            }

            val message = WinUser.MSG()
            try {
                while (running.get()) {
                    val result = User32.INSTANCE.GetMessage(message, null, 0, 0)
                    if (result <= 0) break
                    if (message.message == WinUser.WM_HOTKEY) {
                        when (message.wParam.toInt()) {
                            1 -> onPlayPause()
                            2 -> onNext()
                            3 -> onPrevious()
                        }
                    } else {
                        User32.INSTANCE.TranslateMessage(message)
                        User32.INSTANCE.DispatchMessage(message)
                    }
                }
            } finally {
                registered.forEach { User32.INSTANCE.UnregisterHotKey(null, it) }
                running.set(false)
            }
        }, "Quantune Windows media keys").apply {
            isDaemon = true
            start()
        }
    }

    override fun close() {
        if (!running.compareAndSet(true, false)) return
        val id = threadId
        if (id != 0) {
            runCatching {
                User32.INSTANCE.PostThreadMessage(
                    id,
                    WinUser.WM_QUIT,
                    WinDef.WPARAM(0),
                    WinDef.LPARAM(0)
                )
            }
        }
    }
}
