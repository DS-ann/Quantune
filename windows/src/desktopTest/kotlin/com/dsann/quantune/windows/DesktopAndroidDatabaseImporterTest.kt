package com.dsann.quantune.windows

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DesktopAndroidDatabaseImporterTest {
    @Test
    fun importsOnlyMappedAudioFilesFromAndroidDownloadManifest() {
        val root = Files.createTempDirectory("quantune-android-download-import").toFile()
        try {
            val audioDirectory = File(root, "copied-downloads").apply { mkdirs() }
            val audioFile = File(audioDirectory, "Night Drive - Sample Artist.m4a")
            audioFile.writeBytes(ByteArray(20_000))

            val manifest = File(root, "dsmusic_downloaded_track_uris.xml")
            manifest.writeText(
                """
                <?xml version="1.0" encoding="utf-8"?>
                <map>
                    <string name="name_abcdefghijk">Night Drive - Sample Artist.m4a</string>
                    <string name="uri_abcdefghijk">content://media/external/audio/media/123</string>
                    <string name="name_abcdefghijl">missing-track.mp3</string>
                    <string name="name_badid">ignored.mp3</string>
                </map>
                """.trimIndent()
            )

            val report = DesktopAndroidDatabaseImporter.importDownloadManifest(manifest, audioDirectory)

            assertEquals(1, report.tracks.size)
            assertEquals("abcdefghijk", report.tracks.single().remoteId)
            assertEquals("Night Drive", report.tracks.single().title)
            assertEquals("Sample Artist", report.tracks.single().artist)
            assertEquals(audioFile.canonicalFile, report.tracks.single().file.canonicalFile)
            assertEquals(1, report.skippedEntries)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsXmlThatIsNotARegularManifestFile() {
        val root = Files.createTempDirectory("quantune-android-download-invalid").toFile()
        try {
            val folder = File(root, "downloads").apply { mkdirs() }
            val invalid = File(root, "not-xml.txt").apply { writeText("not a manifest") }
            val failure = runCatching {
                DesktopAndroidDatabaseImporter.importDownloadManifest(invalid, folder)
            }.exceptionOrNull()
            assertTrue(failure != null)
        } finally {
            root.deleteRecursively()
        }
    }
}
