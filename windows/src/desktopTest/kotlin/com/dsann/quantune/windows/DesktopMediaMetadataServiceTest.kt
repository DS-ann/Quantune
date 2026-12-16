package com.dsann.quantune.windows

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class DesktopMediaMetadataServiceTest {
    @Test
    fun invalidAudioFilesDoNotCrashMetadataOrArtworkReads() {
        val file = Files.createTempFile("quantune-invalid-audio-", ".txt").toFile()
        try {
            file.writeText("This is not an audio file.")
            assertNull(DesktopMediaMetadataService.read(file))
            assertNull(DesktopMediaMetadataService.readArtwork(file))
        } finally {
            file.delete()
        }
    }

    @Test
    fun tagEditorRejectsBlankRequiredMetadataBeforeWriting() {
        val file = File.createTempFile("quantune-tag-validation-", ".audio")
        try {
            file.writeText("placeholder")
            assertFailsWith<IllegalArgumentException> {
                DesktopMediaMetadataService.write(
                    file = file,
                    title = " ",
                    artist = "Artist",
                    album = ""
                )
            }
        } finally {
            file.delete()
        }
    }
}
