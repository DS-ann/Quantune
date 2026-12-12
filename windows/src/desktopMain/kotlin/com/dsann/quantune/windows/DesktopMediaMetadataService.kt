package com.dsann.quantune.windows

import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.images.StandardArtwork
import java.io.File

data class DesktopAudioMetadata(
    val title: String?,
    val artist: String?,
    val album: String?,
    val durationMs: Long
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
                durationMs = lengthSeconds.coerceAtLeast(0) * 1000L
            )
            if (result.title == null && result.artist == null && result.album == null && result.durationMs == 0L) {
                null
            } else {
                result
            }
        } catch (_: Exception) {
            null
        }
    }

    fun write(
        file: File,
        title: String,
        artist: String,
        album: String,
        coverArtBytes: ByteArray? = null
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

        if (coverArtBytes != null && coverArtBytes.isNotEmpty()) {
            val artwork = StandardArtwork().apply {
                binaryData = coverArtBytes
            }
            tag.deleteArtworkField()
            tag.setField(artwork)
        }

        audioFile.commit()
    }
}
