package com.dsann.music.data.db

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface PlaylistDao {

    @Query("SELECT * FROM playlists ORDER BY createdAt DESC")
    fun getAllPlaylists(): Flow<List<PlaylistEntity>>

    @Query("SELECT * FROM playlists WHERE id = :id LIMIT 1")
    suspend fun getPlaylistById(id: Long): PlaylistEntity?

    @Query("SELECT * FROM playlists WHERE isDownloadedCollection = 1 AND downloadFolderName = :folderName LIMIT 1")
    suspend fun getDownloadedCollectionByFolder(folderName: String): PlaylistEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlaylist(playlist: PlaylistEntity): Long

    @Update
    suspend fun updatePlaylist(playlist: PlaylistEntity)

    /** Remove the upload relationship when its remote YouTube Music playlist is deleted. */
    @Query("UPDATE playlists SET youtubePlaylistId = NULL, hasBeenUploadedToYouTube = 0 WHERE youtubePlaylistId = :youtubePlaylistId")
    suspend fun clearUploadedStateForYouTubePlaylist(youtubePlaylistId: String)

    @Delete
    suspend fun deletePlaylist(playlist: PlaylistEntity)

    @Query("SELECT * FROM playlist_songs WHERE playlistId = :playlistId ORDER BY position ASC, addedAt ASC")
    fun getSongsForPlaylist(playlistId: Long): Flow<List<PlaylistSongEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlaylistSong(song: PlaylistSongEntity): Long

    @Query("DELETE FROM playlist_songs WHERE playlistId = :playlistId AND songId = :songId")
    suspend fun deletePlaylistSong(playlistId: Long, songId: String)

    @Query("UPDATE playlist_songs SET lufs = :lufs WHERE songId = :songId")
    suspend fun updateSongLufs(songId: String, lufs: Float)

    @Query("DELETE FROM playlist_songs WHERE playlistId = :playlistId")
    suspend fun deleteAllSongsInPlaylist(playlistId: Long)

    @Query("SELECT COUNT(*) FROM playlist_songs WHERE playlistId = :playlistId")
    suspend fun getSongCountForPlaylistSync(playlistId: Long): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertHistoryEvent(event: HistoryEventEntity): Long

    @Query("SELECT * FROM history_events ORDER BY timestamp DESC")
    fun getAllHistoryEventsFlow(): Flow<List<HistoryEventEntity>>

    @Query("DELETE FROM history_events")
    suspend fun clearAllHistory()

    @Query("DELETE FROM playlist_songs")
    suspend fun clearAllPlaylistSongs()

    @Query("DELETE FROM playlists")
    suspend fun clearAllPlaylists()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlaylists(playlists: List<PlaylistEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlaylistSongs(songs: List<PlaylistSongEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertHistoryEvents(events: List<HistoryEventEntity>)

    /**
     * Restore a complete library snapshot in one transaction. A null history list means
     * the source backup predates history export, so keep the device's existing history.
     */
    @Transaction
    suspend fun restoreBackupLibrary(
        playlists: List<PlaylistEntity>,
        songs: List<PlaylistSongEntity>,
        historyEvents: List<HistoryEventEntity>?
    ) {
        clearAllPlaylistSongs()
        clearAllPlaylists()
        insertPlaylists(playlists)
        insertPlaylistSongs(songs)
        if (historyEvents != null) {
            clearAllHistory()
            insertHistoryEvents(historyEvents)
        }
    }
}
