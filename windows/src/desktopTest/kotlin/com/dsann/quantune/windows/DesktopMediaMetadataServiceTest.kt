package com.dsann.quantune.windows

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertNull
import kotlin.test.assertEquals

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
    @Test
    fun acceptsImageFormatsSupportedByImageIoRatherThanOnlyJpegAndPng() {
        val image = BufferedImage(4, 3, BufferedImage.TYPE_INT_ARGB)
        val bytes = ByteArrayOutputStream().use { output ->
            assertTrue(ImageIO.write(image, "png", output))
            output.toByteArray()
        }
        assertTrue(DesktopMediaMetadataService.isSupportedImage(bytes))
    }

    @Test
    fun rejectsMalformedAndOversizedArtworkPayloads() {
        assertFalse(DesktopMediaMetadataService.isSupportedImage(byteArrayOf(1, 2, 3, 4)))
        assertFalse(DesktopMediaMetadataService.isSupportedImage(ByteArray(8 * 1024 * 1024 + 1)))
    }

    @Test
    fun trackModelRetainsEmbeddedGenreMetadata() {
        val file = File.createTempFile("quantune-genre-track-", ".mp3")
        try {
            val track = Track(
                file = file,
                title = "Night Drive",
                artist = "Sample Artist",
                album = "City Lights",
                genre = "Electronic"
            )
            assertEquals("Electronic", track.genre)
            assertEquals("Electronic", track.copy(title = "Night Drive (Edit)").genre)
        } finally {
            file.delete()
        }
    }

}
