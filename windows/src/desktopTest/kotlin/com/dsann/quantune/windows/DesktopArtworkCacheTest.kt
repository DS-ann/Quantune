package com.dsann.quantune.windows

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopArtworkCacheTest {
    @Test
    fun acceptsValidPngArtwork() {
        val image = BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB)
        val bytes = ByteArrayOutputStream().use { output ->
            assertTrue(ImageIO.write(image, "png", output))
            output.toByteArray()
        }
        assertTrue(DesktopArtworkCache.isValidImage(bytes))
    }

    @Test
    fun rejectsMalformedAndOverLimitArtwork() {
        assertFalse(DesktopArtworkCache.isValidImage(byteArrayOf(1, 2, 3)))
        assertFalse(DesktopArtworkCache.isValidImage(ByteArray(8 * 1024 * 1024 + 1)))
    }
}
