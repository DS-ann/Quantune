package com.dsann.quantune.windows

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DesktopLibraryFolderScannerTest {
    @Test
    fun findsAudioAndSkipsHiddenAndUnsupportedFiles() {
        val root = Files.createTempDirectory("quantune-library-scan").toFile()
        try {
            val visible = File(root, "Album/song.mp3").apply {
                parentFile.mkdirs()
                writeBytes(byteArrayOf(1, 2, 3))
            }
            File(root, "Album/cover.jpg").writeBytes(byteArrayOf(1, 2, 3))
            File(root, ".hidden/secret.mp3").apply {
                parentFile.mkdirs()
                writeBytes(byteArrayOf(1, 2, 3))
            }
            val result = DesktopLibraryFolderScanner.scan(root)
            assertEquals(listOf(visible.canonicalFile), result.files)
            assertTrue(result.skippedHiddenCount >= 1)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun canIncludeHiddenFoldersWhenRequested() {
        val root = Files.createTempDirectory("quantune-library-hidden").toFile()
        try {
            val visible = File(root, "normal.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val hidden = File(root, ".cache/hidden.mp3").apply {
                parentFile.mkdirs()
                writeBytes(byteArrayOf(1, 2, 3))
            }
            val result = DesktopLibraryFolderScanner.scan(root, ignoreHidden = false)
            assertEquals(setOf(visible.canonicalFile, hidden.canonicalFile), result.files.toSet())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun excludesExplicitlyHiddenSubfolders() {
        val root = Files.createTempDirectory("quantune-library-exclusions").toFile()
        try {
            val visible = File(root, "Album/visible.mp3").apply {
                parentFile.mkdirs()
                writeBytes(byteArrayOf(1, 2, 3))
            }
            val hiddenFolder = File(root, "Album/Private").apply { mkdirs() }
            File(hiddenFolder, "hidden.mp3").writeBytes(byteArrayOf(1, 2, 3))

            val result = DesktopLibraryFolderScanner.scan(
                root,
                ignoreHidden = false,
                excludedFolders = listOf(hiddenFolder)
            )

            assertEquals(listOf(visible.canonicalFile), result.files)
            assertEquals(1, result.skippedExcludedCount)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun limitsReturnedAudioAndRejectsMissingFolder() {
        val root = Files.createTempDirectory("quantune-library-limit").toFile()
        try {
            repeat(6) { index -> File(root, "track-$index.mp3").writeBytes(byteArrayOf(1, 2, 3)) }
            val result = DesktopLibraryFolderScanner.scan(root, maxFiles = 3, maxVisited = 20)
            assertEquals(3, result.files.size)
            assertTrue(runCatching { DesktopLibraryFolderScanner.scan(File(root, "missing")) }.isFailure)
        } finally {
            root.deleteRecursively()
        }
    }
}
