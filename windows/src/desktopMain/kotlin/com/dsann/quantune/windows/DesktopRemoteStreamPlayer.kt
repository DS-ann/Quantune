package com.dsann.quantune.windows

import javafx.application.Platform
import javafx.embed.swing.JFXPanel
import javafx.scene.media.Media
import javafx.scene.media.MediaPlayer
import javafx.util.Duration
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.swing.SwingUtilities

/**
 * Streaming audio engine for Windows online tracks.
 *
 * JavaFX MediaPlayer consumes the loopback HTTP source directly, so the UI can start
 * playback as soon as the media is ready instead of waiting for a complete file download.
 * Local tracks continue to use the existing Java Sound / Clip engine.
 */
internal class DesktopRemoteStreamPlayer : Closeable {
    companion object {
        private val runtimeLock = Any()
        @Volatile private var runtimeReady = false
        @Volatile private var runtimeFailure: Throwable? = null

        private fun ensureRuntime() {
            if (runtimeReady) return
            runtimeFailure?.let { throw IllegalStateException("Windows media runtime is unavailable.", it) }
            synchronized(runtimeLock) {
                if (runtimeReady) return
                runtimeFailure?.let { throw IllegalStateException("Windows media runtime is unavailable.", it) }
                try {
                    if (SwingUtilities.isEventDispatchThread()) {
                        JFXPanel()
                    } else {
                        SwingUtilities.invokeAndWait { JFXPanel() }
                    }
                    Platform.setImplicitExit(false)
                    runtimeReady = true
                } catch (error: Throwable) {
                    runtimeFailure = error
                    throw IllegalStateException("Could not initialize the Windows streaming media runtime.", error)
                }
            }
        }
    }

    private val generation = AtomicLong(0L)
    @Volatile private var mediaPlayer: MediaPlayer? = null
    @Volatile private var active = false

    fun isActive(): Boolean = active

    fun play(
        streamUrl: String,
        volume: Float,
        onReady: (durationMs: Long) -> Unit,
        onPosition: (positionMs: Long, durationMs: Long) -> Unit,
        onEnd: () -> Unit,
        onError: (Throwable) -> Unit,
        onSpectrum: (List<Float>) -> Unit = { },
        autoPlay: Boolean = true
    ) {
        val request = generation.incrementAndGet()
        active = false
        try {
            ensureRuntime()
        } catch (error: Throwable) {
            onError(error)
            return
        }

        Platform.runLater {
            if (generation.get() != request) return@runLater
            releasePlayer()
            val errorReported = AtomicBoolean(false)
            val readyReported = AtomicBoolean(false)
            val lastPositionReportAt = AtomicLong(0L)

            fun reportError(error: Throwable?) {
                val failure = error ?: IllegalStateException("Windows could not open the online audio stream.")
                if (generation.get() == request && errorReported.compareAndSet(false, true)) {
                    active = false
                    onError(failure)
                }
            }

            try {
                val media = Media(streamUrl)
                media.setOnError {
                    reportError(media.error ?: IllegalStateException("The streaming source returned a media error."))
                }
                val created = MediaPlayer(media)
                mediaPlayer = created
                created.volume = volume.coerceIn(0f, 1f).toDouble()
                created.audioSpectrumNumBands = 48
                created.audioSpectrumInterval = 0.05
                created.audioSpectrumThreshold = -60
                created.setAudioSpectrumListener { _, _, magnitudes, _ ->
                    if (generation.get() == request && readyReported.get()) {
                        onSpectrum(
                            magnitudes.map { magnitude ->
                                ((magnitude + 60f) / 60f).coerceIn(0f, 1f)
                            }
                        )
                    }
                }

                created.setOnReady {
                    if (generation.get() != request || errorReported.get()) {
                        runCatching { created.dispose() }
                        return@setOnReady
                    }
                    if (readyReported.compareAndSet(false, true)) {
                        val duration = durationMs(created)
                        active = true
                        if (autoPlay) created.play()
                        onReady(duration)
                    }
                }

                created.currentTimeProperty().addListener { _, _, current ->
                    if (generation.get() != request || !readyReported.get()) return@addListener
                    val now = System.currentTimeMillis()
                    val previous = lastPositionReportAt.get()
                    if (now - previous >= 180L && lastPositionReportAt.compareAndSet(previous, now)) {
                        onPosition(
                            current?.toMillis()?.takeIf { it.isFinite() }?.toLong()?.coerceAtLeast(0L) ?: 0L,
                            durationMs(created)
                        )
                    }
                }

                created.setOnEndOfMedia {
                    if (generation.get() == request && readyReported.get()) {
                        active = false
                        onEnd()
                    }
                }
                created.setOnError {
                    reportError(created.error ?: media.error)
                }
            } catch (error: Throwable) {
                reportError(error)
            }
        }
    }

    fun pause() {
        onFx { mediaPlayer?.pause() }
    }

    fun resume() {
        onFx { mediaPlayer?.play() }
    }

    fun seek(positionMs: Long) {
        val bounded = positionMs.coerceAtLeast(0L)
        onFx {
            val player = mediaPlayer ?: return@onFx
            val total = durationMs(player)
            val safe = if (total > 0L) bounded.coerceAtMost(total) else bounded
            player.seek(Duration.millis(safe.toDouble()))
        }
    }

    fun setVolume(value: Float) {
        val safe = value.coerceIn(0f, 1f)
        onFx { mediaPlayer?.volume = safe.toDouble() }
    }

    private fun onFx(action: () -> Unit) {
        if (!active) return
        runCatching {
            Platform.runLater {
                if (active) runCatching(action)
            }
        }
    }

    private fun durationMs(player: MediaPlayer): Long {
        val value = runCatching { player.totalDuration.toMillis() }.getOrDefault(0.0)
        return if (value.isFinite() && value > 0.0) value.toLong() else 0L
    }

    private fun releasePlayer() {
        val old = mediaPlayer
        mediaPlayer = null
        active = false
        runCatching { old?.stop() }
        runCatching { old?.dispose() }
    }

    fun stop() {
        generation.incrementAndGet()
        active = false
        if (!runtimeReady) {
            mediaPlayer = null
            return
        }
        runCatching {
            Platform.runLater { releasePlayer() }
        }
    }

    override fun close() {
        stop()
        if (runtimeReady) {
            runCatching {
                Platform.runLater {
                    releasePlayer()
                    Platform.exit()
                }
            }
        }
    }
}
