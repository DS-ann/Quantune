package com.dsann.quantune.windows

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.Locale

internal data class DesktopLibraryFolderScanResult(
    val files: List<File>,
    val skippedHiddenCount: Int,
    val skippedShortAudioCount: Int,
    val skippedExcludedCount: Int,
    val visitedCount: Int
)

/** Safe, bounded folder scanner for supported local audio formats. */
internal object DesktopLibraryFolderScanner {
    val supportedExtensions = setOf(
        "mp3", "wav", "aiff", "aif", "au", "flac", "m4a", "aac", "ogg", "ape"
    )

    fun scan(
        folder: File,
        ignoreHidden: Boolean = true,
        ignoreShortAudio: Boolean = false,
        minimumDurationMs: Long = 30_000L,
        excludedFolders: List<File> = emptyList(),
        maxFiles: Int = 5_000,
        maxVisited: Int = 100_000
    ): DesktopLibraryFolderScanResult {
        require(folder.isDirectory) { "Choose an existing music folder." }
        require(maxFiles in 1..50_000 && maxVisited in maxFiles..250_000) {
            "The folder scan limits are invalid."
        }
        val root = folder.canonicalFile.toPath()
        val excludedPaths = excludedFolders.mapNotNull { excluded ->
            runCatching { excluded.canonicalFile.toPath() }.getOrNull()
        }
        val files = ArrayList<File>()
        var skippedHidden = 0
        var skippedShort = 0
        var skippedExcluded = 0
        var visited = 0

        Files.walk(root, 20).use { stream ->
            val iterator = stream.iterator()
            while (iterator.hasNext() && visited < maxVisited && files.size < maxFiles) {
                val path = iterator.next()
                visited++
                if (path == root || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) continue
                if (excludedPaths.any { path.startsWith(it) }) {
                    skippedExcluded++
                    continue
                }
                if (ignoreHidden) {
                    val relative = root.relativize(path)
                    val hiddenSegment = relative.any { segment ->
                        segment.fileName?.toString()?.startsWith(".") == true
                    }
                    if (hiddenSegment || runCatching { Files.isHidden(path) }.getOrDefault(false)) {
                        skippedHidden++
                        continue
                    }
                }
                val file = path.toFile()
                if (file.extension.lowercase(Locale.ROOT) !in supportedExtensions) continue
                if (ignoreShortAudio) {
                    val duration = runCatching { DesktopMediaMetadataService.read(file)?.durationMs ?: 0L }
                        .getOrDefault(0L)
                    if (duration in 1 until minimumDurationMs.coerceAtLeast(0L)) {
                        skippedShort++
                        continue
                    }
                }
                files += file
            }
        }
        return DesktopLibraryFolderScanResult(
            files = files.sortedBy { it.absolutePath.lowercase(Locale.ROOT) },
            skippedHiddenCount = skippedHidden,
            skippedShortAudioCount = skippedShort,
            skippedExcludedCount = skippedExcluded,
            visitedCount = visited
        )
    }
}
