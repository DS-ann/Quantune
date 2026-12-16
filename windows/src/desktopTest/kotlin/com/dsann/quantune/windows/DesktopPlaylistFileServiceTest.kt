package com.dsann.quantune.windows

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DesktopPlaylistFileServiceTest {
    @Test
    fun importsRelativePathsAndPreservesRepeatedPlaylistEntries() {
        val root = Files.createTempDirectory("quantune-m3u-relative-").toFile()
        try {
            val music = File(root, "music").apply { mkdirs() }
            val playlistDirectory = File(root, "playlists").apply { mkdirs() }
            val song = File(music, "song one.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val playlist = File(playlistDirectory, "mix.m3u8")
            val relative = "../music/song one.mp3"
            playlist.writeText("#EXTM3U\n#EXTINF:180,Artist - Song\n" + relative + "\n" + relative + "\n")

            val imported = DesktopPlaylistFileService.readEntries(playlist)
            assertEquals(2, imported.size)
            assertTrue(imported.all { it.canonicalFile == song.canonicalFile })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun skipsRemoteAndUnsupportedUrisButImportsFileUris() {
        val root = Files.createTempDirectory("quantune-m3u-uri-").toFile()
        try {
            val song = File(root, "local.mp3").apply { writeBytes(byteArrayOf(4, 5, 6)) }
            val playlist = File(root, "mix.m3u").apply {
                writeText(
                    "#EXTM3U\n" +
                        "https://example.invalid/audio.mp3\n" +
                        "content://media/external/audio/1\n" +
                        song.toURI().toString() + "\n"
                )
            }
            val imported = DesktopPlaylistFileService.readEntries(playlist)
            assertEquals(listOf(song.canonicalFile), imported.map { it.canonicalFile })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun exportedPlaylistContainsActualNamesAndRelativePaths() {
        val root = Files.createTempDirectory("quantune-m3u-export-").toFile()
        try {
            val music = File(root, "music").apply { mkdirs() }
            val song = File(music, "track.mp3").apply { writeBytes(byteArrayOf(7, 8, 9)) }
            val destination = File(root, "exported.m3u")
            val track = Track(song, title = "Night Drive", artist = "Sample Artist", durationMs = 123_000L)

            val output = DesktopPlaylistFileService.encode("Road Trip", listOf(track), destination)
            assertTrue(output.contains("#PLAYLIST:Road Trip"))
            assertTrue(output.contains("#EXTINF:123,Sample Artist - Night Drive"))
            assertTrue(output.contains("music" + File.separator + "track.mp3"))
            destination.writeText(output)

            val imported = DesktopPlaylistFileService.readEntries(destination)
            assertEquals(listOf(song.canonicalFile), imported.map { it.canonicalFile })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun recognizesWindowsDrivePathsBeforeUriSchemeParsing() {
        val root = Files.createTempDirectory("quantune-m3u-drive-").toFile()
        try {
            val song = File(root, "drive path.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val slashPath = song.absolutePath.replace('\\', '/')
            if (slashPath.length >= 3 && slashPath[1] == ':') {
                val playlist = File(root, "drive.m3u").apply {
                    writeText("#EXTM3U\n" + slashPath + "\n")
                }
                val imported = DesktopPlaylistFileService.readEntries(playlist)
                assertEquals(listOf(song.canonicalFile), imported.map { it.canonicalFile })
            }
        } finally {
            root.deleteRecursively()
        }
    }
}
