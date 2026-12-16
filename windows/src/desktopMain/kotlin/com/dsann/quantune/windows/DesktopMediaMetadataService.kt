package com.dsann.quantune.windows

import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.images.StandardArtwork
import java.io.File
import javax.imageio.ImageIO

data class DesktopAudioMetadata(
    val title: String?,
    val artist: String?,
    val album: String?,
    val durationMs: Long,
    val genre: String? = null
)

/**
 * Reads and writes embedded audio tags on Windows. This adapter uses jaudiotagger
 * directly against filesystem files; it does not use Android MediaStore.
 */
object DesktopMediaMetadataService {
    fun read(file: File): DesktopAudioMetadata? {
        if (!file.isFile) return null
        return try {
            val audioFile = AudioFileIO.read(file)
            val tag = audioFile.tag
            val lengthSeconds = runCatching { audioFile.audioHeader.trackLength }.getOrDefault(0)
            fun first(key: FieldKey): String? =
                runCatching { tag?.getFirst(key)?.trim() }
                    .getOrNull()
                    ?.takeIf { !it.isNullOrBlank() && !it.equals("<unknown>", true) }

            val result = DesktopAudioMetadata(
                title = first(FieldKey.TITLE),
                artist = first(FieldKey.ARTIST),
                album = first(FieldKey.ALBUM),
                durationMs = lengthSeconds.coerceAtLeast(0) * 1000L,
                genre = first(FieldKey.GENRE)
            )
            if (result.title == null && result.artist == null && result.album == null && result.genre == null && result.durationMs == 0L) {
                null
            } else {
                result
            }
        } catch (_: Exception) {
            null
        }
    }

    fun readArtwork(file: File): ByteArray? {
        if (!file.isFile) return null
        return runCatching {
            val audioFile = AudioFileIO.read(file)
            val bytes = audioFile.tag?.artworkList?.firstOrNull()?.binaryData
                ?.takeIf { it.isNotEmpty() && it.size <= MAX_ARTWORK_BYTES }
                ?: return null
            if (isSupportedImage(bytes)) bytes else null
        }.getOrNull()
    }

    private const val MAX_ARTWORK_BYTES = 8 * 1024 * 1024
    private const val MAX_ARTWORK_PIXELS = 40_000_000L

    internal fun isSupportedImage(bytes: ByteArray): Boolean = runCatching {
        if (bytes.isEmpty() || bytes.size > MAX_ARTWORK_BYTES) return false
        ImageIO.createImageInputStream(bytes.inputStream()).use { stream ->
            val readers = ImageIO.getImageReaders(stream)
            if (!readers.hasNext()) return false
            val reader = readers.next()
            try {
                reader.input = stream
                val width = reader.getWidth(0)
                val height = reader.getHeight(0)
                width > 0 && height > 0 && width.toLong() * height.toLong() <= MAX_ARTWORK_PIXELS
            } finally {
                reader.dispose()
            }
        }
    }.getOrDefault(false)

    fun write(
        file: File,
        title: String,
        artist: String,
        album: String,
        coverArtBytes: ByteArray? = null,
        genre: String = ""
    ) {
        require(file.isFile) { "The audio file no longer exists." }
        require(title.isNotBlank()) { "Song title cannot be empty." }
        require(artist.isNotBlank()) { "Artist cannot be empty." }

        val audioFile = AudioFileIO.read(file)
        val tag = audioFile.tagOrCreateAndSetDefault
        tag.setField(FieldKey.TITLE, title.trim())
        tag.setField(FieldKey.ARTIST, artist.trim())
        if (album.isNotBlank()) {
            tag.setField(FieldKey.ALBUM, album.trim())
        } else {
            runCatching { tag.deleteField(FieldKey.ALBUM) }
        }
        if (genre.isNotBlank()) {
            tag.setField(FieldKey.GENRE, genre.trim())
        } else {
            runCatching { tag.deleteField(FieldKey.GENRE) }
        }

        if (coverArtBytes != null) {
            require(isSupportedImage(coverArtBytes)) {
                "Cover artwork must be a supported image no larger than 8 MB and 40 megapixels."
            }
            val artwork = StandardArtwork().apply {
                binaryData = coverArtBytes
            }
            tag.deleteArtworkField()
            tag.setField(artwork)
        }

        audioFile.commit()
    }
}
