package com.dsann.quantune.windows

import java.io.File
import java.net.URI

/**
 * M3U/M3U8 path handling kept independent from the player so imports and exports
 * can be tested without starting the audio engine or touching user preferences.
 */
internal object DesktopPlaylistFileService {
    fun readEntries(source: File): List<File> {
        if (!source.isFile ||
            (!source.extension.equals("m3u", ignoreCase = true) &&
                !source.extension.equals("m3u8", ignoreCase = true))
        ) return emptyList()

        return runCatching {
            source.readLines(Charsets.UTF_8)
                .asSequence()
                .map(String::trim)
                .filter { it.isNotBlank() && !it.startsWith("#") }
                .mapNotNull { resolveEntry(source, it) }
                .filter { it.isFile }
                .toList()
        }.getOrDefault(emptyList())
    }

    internal fun resolveEntry(source: File, raw: String): File? {
        val value = raw.trim()
        if (value.isEmpty() || value.startsWith("#")) return null

        // URI considers "C:/..." to have a one-letter scheme. Windows drive paths
        // must be recognized before URI parsing so they are not discarded.
        val isDrivePath = value.length >= 3 &&
            value[0].isLetter() && value[1] == ':' &&
            (value[2] == '\\' || value[2] == '/')
        val isUncPath = value.startsWith("\\\\") || value.startsWith("//")
        if (isDrivePath || isUncPath) return File(value)

        val parsed = runCatching { URI(value) }.getOrNull()
        if (parsed?.scheme != null) {
            return when (parsed.scheme.lowercase()) {
                "http", "https" -> null
                "file" -> runCatching { File(parsed) }.getOrNull()
                else -> null
            }
        }

        val entry = File(value)
        if (entry.isAbsolute) return entry
        val parent = source.absoluteFile.parentFile ?: return null
        return File(parent, value)
    }

    fun encode(playlistName: String, tracks: List<Track>, destination: File): String {
        val directory = destination.absoluteFile.parentFile
            ?: throw IllegalArgumentException("Choose a valid destination folder.")
        val base = directory.toPath().toAbsolutePath().normalize()
        return buildString {
            appendLine("#EXTM3U")
            appendLine("#PLAYLIST:" + sanitize(playlistName))
            tracks.forEach { track ->
                val seconds = if (track.durationMs > 0L) track.durationMs / 1000L else -1L
                val description = sanitize(listOf(track.artist, track.title).filter { it.isNotBlank() }.joinToString(" - "))
                appendLine("#EXTINF:" + seconds + "," + description)
                val path = track.file.absoluteFile.toPath().normalize()
                val storedPath = runCatching { base.relativize(path).toString() }
                    .getOrElse { path.toString() }
                appendLine(storedPath)
            }
        }
    }

    private fun sanitize(value: String): String =
        value.replace('\r', ' ').replace('\n', ' ').trim()
}
