package com.dsann.quantune.windows

import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet
import java.util.Locale
import java.nio.file.Files
import java.nio.file.LinkOption
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

data class ImportedAndroidPlaylist(
    val id: String,
    val title: String,
    val createdAt: Long,
    val thumbnailUrl: String?,
    val youtubePlaylistId: String?,
    val tracks: List<OnlineTrack>
)

data class AndroidDatabaseImportReport(
    val playlists: List<ImportedAndroidPlaylist>,
    val history: List<OnlineTrack>,
    val skippedLocalTrackCount: Int,
    val databaseVersion: Int
)

/**
 * Read-only importer for Quantune's Android Room music database.
 * Android MediaStore IDs are device-local and cannot identify a file path on this PC.
 */
object DesktopAndroidDatabaseImporter {
    private val youtubeId = Regex("[A-Za-z0-9_-]{11}")


data class AndroidDownloadManifestImportReport(
    val tracks: List<Track>,
    val skippedEntries: Int
)

/**
 * Imports the Android app's dsmusic_downloaded_track_uris SharedPreferences XML.
 * Android content:// URIs cannot be opened on Windows, so display-name mappings
 * reconnect files that the user has copied to a local folder. Paths in XML are
 * never trusted or opened.
 */
fun importDownloadManifest(manifestXml: File, copiedAudioDirectory: File): AndroidDownloadManifestImportReport {
    require(manifestXml.isFile && manifestXml.length() in 1L..(10L * 1024L * 1024L)) {
        "Choose the exported Android downloaded-track URI preferences XML file."
    }
    require(copiedAudioDirectory.isDirectory) {
        "Choose the folder containing the audio files copied from Android."
    }

    val factory = DocumentBuilderFactory.newInstance().apply {
        setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        setFeature("http://xml.org/sax/features/external-general-entities", false)
        setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        isXIncludeAware = false
        isExpandEntityReferences = false
    }
    val document = manifestXml.inputStream().use { factory.newDocumentBuilder().parse(it) }
    val namesByVideoId = LinkedHashMap<String, LinkedHashSet<String>>()
    val genericName = Regex("^name_([A-Za-z0-9_-]{11})$")
    val exportName = Regex("^export_name_[a-zA-Z0-9]+_([A-Za-z0-9_-]{11})$")

    val strings = document.getElementsByTagName("string")
    for (index in 0 until strings.length) {
        val element = strings.item(index) as? Element ?: continue
        val key = element.getAttribute("name").trim()
        val videoId = genericName.matchEntire(key)?.groupValues?.get(1)
            ?: exportName.matchEntire(key)?.groupValues?.get(1)
            ?: continue
        val filename = element.textContent?.trim().orEmpty()
        if (filename.isBlank() || filename.length > 512) continue
        namesByVideoId.getOrPut(videoId) { LinkedHashSet() }.add(filename)
    }

    val supported = setOf("mp3", "wav", "aiff", "aif", "au", "flac", "m4a", "aac", "ogg", "ape")
    val filesByName = HashMap<String, File>()
    Files.walk(copiedAudioDirectory.toPath()).use { paths ->
        val iterator = paths.iterator()
        var visited = 0
        while (iterator.hasNext() && visited < 50_000) {
            val path = iterator.next()
            visited++
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) continue
            val file = path.toFile()
            if (file.extension.lowercase(Locale.ROOT) in supported && file.length() > 16_384L) {
                filesByName.putIfAbsent(file.name, file)
            }
        }
    }

    val usedFiles = HashSet<String>()
    val imported = mutableListOf<Track>()
    var skipped = 0
    namesByVideoId.forEach { (videoId, filenames) ->
        val file = filenames.firstNotNullOfOrNull { filename ->
            if (filename != File(filename).name || filename.contains('/') || filename.contains('\\')) {
                null
            } else {
                filesByName[filename]
            }
        }
        if (file == null) {
            skipped++
            return@forEach
        }
        val canonical = runCatching { file.canonicalPath }.getOrNull()
        if (canonical == null || !usedFiles.add(canonical)) {
            skipped++
            return@forEach
        }

        val fallbackParts = file.nameWithoutExtension.split(" - ", limit = 2)
        val fallbackTitle = fallbackParts.firstOrNull().orEmpty().ifBlank { file.nameWithoutExtension }
        val fallbackArtist = fallbackParts.getOrNull(1)?.ifBlank { "Unknown artist" } ?: "Unknown artist"
        val metadata = DesktopMediaMetadataService.read(file)
        imported += Track(
            file = file,
            title = metadata?.title?.takeIf { it.isNotBlank() } ?: fallbackTitle.take(500),
            artist = metadata?.artist?.takeIf { it.isNotBlank() } ?: fallbackArtist.take(500),
            album = metadata?.album?.takeIf { it.isNotBlank() },
            durationMs = metadata?.durationMs?.coerceAtLeast(0L) ?: 0L,
            remoteId = videoId,
            sourceUrl = "https://www.youtube.com/watch?v=" + videoId
        )
    }

    return AndroidDownloadManifestImportReport(
        tracks = imported.distinctBy { it.remoteId },
        skippedEntries = skipped
    )
}

    fun importDatabase(file: File): AndroidDatabaseImportReport {
        require(file.isFile && file.length() in 4096L..(1024L * 1024L * 1024L)) {
            "The selected file is not a valid-sized SQLite database."
        }
        Class.forName("org.sqlite.JDBC")
        DriverManager.getConnection("jdbc:sqlite:" + file.absolutePath).use { connection ->
            connection.createStatement().use { it.execute("PRAGMA query_only = ON") }
            val tables = tableNames(connection)
            require("playlists" in tables && "playlist_songs" in tables) {
                "This is not a recognized Quantune Android Room music database."
            }
            val playlistColumns = columns(connection, "playlists")
            val songColumns = columns(connection, "playlist_songs")
            require("id" in playlistColumns && "title" in playlistColumns &&
                "playlistid" in songColumns && "songid" in songColumns &&
                "title" in songColumns && "artist" in songColumns
            ) {
                "The database schema is incomplete or from an unsupported version."
            }

            val tracksByPlaylist = LinkedHashMap<Long, MutableList<OnlineTrack>>()
            var skippedLocal = 0
            val songOrder = listOf("playlistId", "position", "addedAt", "id")
                .filter { it.lowercase(Locale.ROOT) in songColumns }
                .joinToString(", ").ifBlank { "rowid" }
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT * FROM playlist_songs ORDER BY $songOrder").use { rows ->
                    while (rows.next()) {
                        val playlistId = rows.longValue(songColumns, "playlistId") ?: continue
                        val track = rows.toOnlineTrack(songColumns)
                        if (track == null) {
                            skippedLocal++
                        } else {
                            val list = tracksByPlaylist.getOrPut(playlistId) { mutableListOf() }
                            if (list.none { it.id == track.id }) list += track
                        }
                    }
                }
            }

            val playlists = mutableListOf<ImportedAndroidPlaylist>()
            val playlistOrder = if ("createdat" in playlistColumns) "createdAt DESC, id DESC" else "id DESC"
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT * FROM playlists ORDER BY $playlistOrder LIMIT 5000").use { rows ->
                    while (rows.next()) {
                        val id = rows.longValue(playlistColumns, "id") ?: continue
                        val title = rows.stringValue(playlistColumns, "title").orEmpty().trim()
                        if (title.isBlank()) continue
                        playlists += ImportedAndroidPlaylist(
                            id = id.toString(),
                            title = title.take(64),
                            createdAt = rows.longValue(playlistColumns, "createdAt") ?: 0L,
                            thumbnailUrl = rows.stringValue(playlistColumns, "thumbnailUrl")?.take(4000),
                            youtubePlaylistId = rows.stringValue(playlistColumns, "youtubePlaylistId")?.take(256),
                            tracks = tracksByPlaylist[id].orEmpty()
                        )
                    }
                }
            }

            val history = mutableListOf<Pair<Long, OnlineTrack>>()
            if ("history_events" in tables) {
                val historyColumns = columns(connection, "history_events")
                if ("songid" in historyColumns && "title" in historyColumns && "artist" in historyColumns) {
                    val order = if ("timestamp" in historyColumns) {
                        if ("eventid" in historyColumns) "timestamp DESC, eventId DESC" else "timestamp DESC"
                    } else "rowid DESC"
                    connection.createStatement().use { statement ->
                        statement.executeQuery("SELECT * FROM history_events ORDER BY $order LIMIT 10000").use { rows ->
                            while (rows.next()) {
                                val track = rows.toOnlineTrack(historyColumns)
                                if (track == null) {
                                    skippedLocal++
                                } else {
                                    history += (rows.longValue(historyColumns, "timestamp") ?: 0L) to track
                                }
                            }
                        }
                    }
                }
            }
            val version = connection.createStatement().use { statement ->
                statement.executeQuery("PRAGMA user_version").use { rows ->
                    if (rows.next()) rows.getInt(1) else 0
                }
            }
            return AndroidDatabaseImportReport(
                playlists = playlists,
                history = history.sortedByDescending { it.first }.map { it.second }.distinctBy { it.id },
                skippedLocalTrackCount = skippedLocal,
                databaseVersion = version
            )
        }
    }

    private fun tableNames(connection: Connection): Set<String> =
        connection.createStatement().use { statement ->
            statement.executeQuery("SELECT name FROM sqlite_master WHERE type = 'table'").use { rows ->
                buildSet {
                    while (rows.next()) add(rows.getString(1).lowercase(Locale.ROOT))
                }
            }
        }

    private fun columns(connection: Connection, table: String): Set<String> =
        connection.createStatement().use { statement ->
            statement.executeQuery("PRAGMA table_info($table)").use { rows ->
                buildSet {
                    while (rows.next()) add(rows.getString("name").lowercase(Locale.ROOT))
                }
            }
        }

    private fun ResultSet.stringValue(columns: Set<String>, name: String): String? {
        if (name.lowercase(Locale.ROOT) !in columns) return null
        return runCatching { getString(name)?.trim()?.takeIf { it.isNotBlank() } }.getOrNull()
    }

    private fun ResultSet.longValue(columns: Set<String>, name: String): Long? {
        if (name.lowercase(Locale.ROOT) !in columns) return null
        return runCatching {
            val value = getLong(name)
            if (wasNull()) null else value
        }.getOrNull()
    }

    private fun ResultSet.toOnlineTrack(columns: Set<String>): OnlineTrack? {
        val rawId = stringValue(columns, "songId")?.removePrefix("youtube:") ?: return null
        if (!youtubeId.matches(rawId)) return null
        val title = stringValue(columns, "title")?.take(500).orEmpty()
        val artist = stringValue(columns, "artist")?.take(500).orEmpty()
        if (title.isBlank()) return null
        return OnlineTrack(
            id = rawId,
            title = title,
            artist = artist.ifBlank { "Unknown artist" },
            url = "https://www.youtube.com/watch?v=" + rawId,
            durationMs = (longValue(columns, "duration") ?: 0L).coerceAtLeast(0L),
            thumbnailUrl = stringValue(columns, "thumbnailUrl")?.take(4000),
            album = stringValue(columns, "album")?.take(500)
        )
    }
}
