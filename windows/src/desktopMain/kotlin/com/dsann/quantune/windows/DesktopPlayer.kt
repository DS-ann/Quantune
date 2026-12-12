package com.dsann.quantune.windows

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.dsann.music.data.lyrics.LyricLine
import java.io.File
import java.util.Locale
import java.util.Timer
import java.util.TimerTask
import java.util.concurrent.atomic.AtomicBoolean
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.Clip
import javax.sound.sampled.LineEvent
import javax.sound.sampled.UnsupportedAudioFileException
import javax.swing.SwingUtilities
import kotlin.math.log10

data class Track(
    val file: File,
    val title: String,
    val artist: String
) {
    companion object {
        fun fromFile(file: File): Track {
            val baseName = file.nameWithoutExtension
            val split = baseName.split(" - ", limit = 2)
            return if (split.size == 2) {
                Track(file, split[1].trim().ifBlank { baseName }, split[0].trim().ifBlank { "Unknown artist" })
            } else {
                Track(file, baseName, "Unknown artist")
            }
        }
    }
}

/**
 * Initial Windows playback backend.
 *
 * Java Sound plus the MP3 SPI handles common local desktop formats. The engine is
 * intentionally separate from Android Media3: Android services and MediaSession
 * objects are not desktop-compatible.
 */
class DesktopPlayer {
    val queue = mutableStateListOf<Track>()
    val lyrics = mutableStateListOf<LyricLine>()

    var page by mutableStateOf(DesktopPage.EXPLORE)
    var currentTrack by mutableStateOf<Track?>(null)
    var isPlaying by mutableStateOf(false)
    var positionMs by mutableLongStateOf(0L)
    var durationMs by mutableLongStateOf(0L)
    var volume by mutableStateOf(0.72f)
    var isDark by mutableStateOf(true)
    var repeatOne by mutableStateOf(false)
    var shuffle by mutableStateOf(false)
    var searchQuery by mutableStateOf("")
    var errorMessage by mutableStateOf<String?>(null)

    private var clip: Clip? = null
    private var progressTimer: Timer? = null
    private var completionHandled = AtomicBoolean(false)
    private val supportedExtensions = setOf("mp3", "wav", "aiff", "aif", "au")

    fun addFiles(files: List<File>) {
        val accepted = files
            .filter { it.isFile && it.extension.lowercase(Locale.ROOT) in supportedExtensions }
            .distinctBy { it.absoluteFile.toPath().normalize().toString() }
        var added = 0
        accepted.forEach { file ->
            val path = file.absoluteFile.toPath().normalize().toString()
            if (queue.none { it.file.absoluteFile.toPath().normalize().toString() == path }) {
                queue.add(Track.fromFile(file))
                added++
            }
        }
        if (added == 0) {
            errorMessage = "No new supported audio files were selected. The Windows preview currently accepts MP3, WAV, AIFF and AU files."
        } else if (currentTrack == null) {
            currentTrack = queue.firstOrNull()
            currentTrack?.let(::loadLocalLyrics)
        }
    }

    fun clearQueue() {
        stopAndRelease()
        queue.clear()
        currentTrack = null
        lyrics.clear()
        positionMs = 0L
        durationMs = 0L
        isPlaying = false
    }

    fun moveTrack(index: Int, offset: Int) {
        val target = index + offset
        if (index !in queue.indices || target !in queue.indices) return
        val item = queue.removeAt(index)
        queue.add(target, item)
    }

    fun play(track: Track) {
        val sameTrack = currentTrack?.file?.absolutePath == track.file.absolutePath
        currentTrack = track
        loadLocalLyrics(track)
        if (sameTrack && clip != null) {
            val active = clip ?: return
            if (active.microsecondPosition >= active.microsecondLength && active.microsecondLength > 0L) {
                active.microsecondPosition = 0L
            }
            active.start()
            isPlaying = true
            return
        }

        stopAndRelease()
        try {
            val source = AudioSystem.getAudioInputStream(track.file)
            val originalFormat = source.format
            val pcmStream = if (
                originalFormat.encoding == AudioFormat.Encoding.PCM_SIGNED &&
                originalFormat.sampleSizeInBits == 16 &&
                !originalFormat.isBigEndian
            ) {
                source
            } else {
                val sampleRate = originalFormat.sampleRate.takeIf { it.isFinite() && it > 0f } ?: 44100f
                val channels = originalFormat.channels.coerceAtLeast(1)
                val targetFormat = AudioFormat(
                    AudioFormat.Encoding.PCM_SIGNED,
                    sampleRate,
                    16,
                    channels,
                    channels * 2,
                    sampleRate,
                    false
                )
                if (!AudioSystem.isConversionSupported(targetFormat, originalFormat)) {
                    source.close()
                    throw UnsupportedAudioFileException("No PCM decoder is available for this audio format.")
                }
                AudioSystem.getAudioInputStream(targetFormat, source)
            }

            val openedClip = AudioSystem.getClip()
            try {
                openedClip.open(pcmStream)
            } finally {
                runCatching { pcmStream.close() }
                if (pcmStream !== source) runCatching { source.close() }
            }

            completionHandled = AtomicBoolean(false)
            openedClip.addLineListener { event ->
                if (
                    event.type == LineEvent.Type.STOP &&
                    openedClip.microsecondLength > 0L &&
                    openedClip.microsecondPosition >= openedClip.microsecondLength - 90_000L &&
                    completionHandled.compareAndSet(false, true)
                ) {
                    SwingUtilities.invokeLater {
                        if (clip === openedClip) onTrackCompleted(track)
                    }
                }
            }
            clip = openedClip
            durationMs = openedClip.microsecondLength / 1000L
            positionMs = 0L
            applyVolume()
            openedClip.start()
            isPlaying = true
            startProgressTimer(openedClip)
        } catch (error: Exception) {
            stopAndRelease()
            isPlaying = false
            errorMessage = "Quantune could not play " + track.file.name + ". " +
                (error.message ?: error.javaClass.simpleName) +
                "\n\nThe current desktop preview supports MP3, WAV, AIFF and AU decoding. Some codec variants may not be supported yet."
        }
    }

    fun togglePlayPause() {
        val active = clip
        if (active == null) {
            currentTrack?.let(::play)
            return
        }
        if (active.isRunning) {
            active.stop()
            isPlaying = false
        } else {
            if (active.microsecondLength > 0L && active.microsecondPosition >= active.microsecondLength) {
                active.microsecondPosition = 0L
            }
            active.start()
            isPlaying = true
        }
    }

    fun next() {
        val current = currentTrack
        if (current == null || queue.isEmpty()) return
        val currentIndex = queue.indexOfFirst { it.file.absolutePath == current.file.absolutePath }
        val nextIndex = if (shuffle && queue.size > 1) {
            (queue.indices.filter { it != currentIndex }).random()
        } else {
            currentIndex + 1
        }
        if (nextIndex in queue.indices) {
            play(queue[nextIndex])
        } else if (repeatOne) {
            play(current)
        } else {
            isPlaying = false
            positionMs = durationMs
        }
    }

    fun previous() {
        val active = clip
        if (active != null && active.microsecondPosition > 3_000_000L) {
            seek(0L)
            return
        }
        val current = currentTrack ?: return
        val index = queue.indexOfFirst { it.file.absolutePath == current.file.absolutePath }
        val previousIndex = index - 1
        if (previousIndex in queue.indices) {
            play(queue[previousIndex])
        } else {
            seek(0L)
        }
    }

    fun seek(targetMs: Long) {
        val active = clip ?: return
        val bounded = targetMs.coerceIn(0L, durationMs.coerceAtLeast(0L))
        active.microsecondPosition = bounded * 1000L
        positionMs = bounded
    }

    fun setVolume(value: Float) {
        volume = value.coerceIn(0f, 1f)
        applyVolume()
    }

    private fun applyVolume() {
        val gainControl = runCatching {
            clip?.getControl(javax.sound.sampled.FloatControl.Type.MASTER_GAIN) as? javax.sound.sampled.FloatControl
        }.getOrNull() ?: return
        val gain = if (volume <= 0.001f) {
            gainControl.minimum
        } else {
            (20f * log10(volume)).coerceIn(gainControl.minimum, gainControl.maximum)
        }
        gainControl.value = gain
    }

    private fun startProgressTimer(activeClip: Clip) {
        progressTimer?.cancel()
        progressTimer = Timer("Quantune playback clock", true).apply {
            scheduleAtFixedRate(object : TimerTask() {
                override fun run() {
                    val currentPosition = activeClip.microsecondPosition / 1000L
                    SwingUtilities.invokeLater {
                        if (clip === activeClip) {
                            positionMs = currentPosition.coerceIn(0L, durationMs)
                        }
                    }
                }
            }, 0L, 150L)
        }
    }

    private fun onTrackCompleted(track: Track) {
        if (repeatOne) play(track) else next()
    }

    private fun loadLocalLyrics(track: Track) {
        lyrics.clear()
        val sidecar = File(track.file.parentFile, track.file.nameWithoutExtension + ".lrc")
        if (!sidecar.isFile) return
        val timestampPattern = Regex("""\[(\d{1,2}):(\d{2})(?:[.:](\d{1,3}))?]""")
        val parsed = runCatching {
            sidecar.readLines(Charsets.UTF_8).flatMap { line ->
                val timestamps = timestampPattern.findAll(line).toList()
                val content = line.replace(timestampPattern, "").trim()
                if (timestamps.isEmpty() || content.isBlank()) {
                    emptyList()
                } else {
                    timestamps.mapNotNull { match ->
                        val minutes = match.groupValues[1].toLongOrNull() ?: return@mapNotNull null
                        val seconds = match.groupValues[2].toLongOrNull() ?: return@mapNotNull null
                        val fractionText = match.groupValues.getOrNull(3).orEmpty()
                        val fractionMs = when (fractionText.length) {
                            1 -> (fractionText.toLongOrNull() ?: 0L) * 100L
                            2 -> (fractionText.toLongOrNull() ?: 0L) * 10L
                            3 -> fractionText.toLongOrNull() ?: 0L
                            else -> 0L
                        }
                        LyricLine(
                            startTimeMs = minutes * 60_000L + seconds * 1_000L + fractionMs,
                            content = content
                        )
                    }
                }
            }.sortedBy { it.startTimeMs }
        }.getOrElse { emptyList() }
        lyrics.addAll(parsed)
    }

    private fun stopAndRelease() {
        progressTimer?.cancel()
        progressTimer = null
        val oldClip = clip
        clip = null
        runCatching { oldClip?.stop() }
        runCatching { oldClip?.close() }
        isPlaying = false
        positionMs = 0L
        durationMs = 0L
    }

    fun close() {
        stopAndRelease()
    }
}
