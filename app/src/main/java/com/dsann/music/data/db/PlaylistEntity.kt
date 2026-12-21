package com.dsann.music.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val createdAt: Long = System.currentTimeMillis(),
    val thumbnailUrl: String? = null,
    /** YouTube Music playlist ID after this local playlist has been uploaded. */
    val youtubePlaylistId: String? = null,
    /** Permanent local history: stays true even if the remote playlist is deleted. */
    @ColumnInfo(defaultValue = "0")
    val hasBeenUploadedToYouTube: Boolean = false,
    /** This playlist represents a downloaded online album/playlist or cache snapshot. */
    @ColumnInfo(defaultValue = "0")
    val isDownloadedCollection: Boolean = false,
    /** Folder name under Quantune's normal Downloads destination. */
    val downloadFolderName: String? = null
)
