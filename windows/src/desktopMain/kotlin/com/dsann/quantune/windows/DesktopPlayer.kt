package com.dsann.quantune.windows

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.dsann.music.data.lyrics.LyricLine
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.Timer
import java.util.TimerTask
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.prefs.Preferences
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioInputStream
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.Clip
import javax.sound.sampled.LineEvent
import javax.sound.sampled.UnsupportedAudioFileException
import javax.swing.SwingUtilities
import javax.imageio.ImageIO
import kotlin.math.log10

data class Track(
    val file: File,
    val title: String,
    val artist: String,
    val album: String? = null,
    val durationMs: Long = 0L,
    val remoteId: String? = null,
    val sourceUrl: String? = null,
    val thumbnailUrl: String? = null,
    val genre: String? = null
) {
    companion object {
        fun fromFile(file: File): Track {
            val name = file.nameWithoutExtension
            val parts = name.split(" - ", limit = 2)
            return if (parts.size == 2) {
                Track(file, parts[1].trim().ifBlank { name }, parts[0].trim().ifBlank { "Unknown artist" })
            } else Track(file, name, "Unknown artist")
        }
    }
    val identity: String get() = remoteId?.let { "youtube:" + it }
        ?: file.absoluteFile.toPath().normalize().toString()
}

data class DesktopListeningHistoryEvent(
    val timestamp: Long,
    val identity: String,
    val title: String,
    val artist: String,
    val thumbnailUrl: String? = null
)

data class DesktopPlaylist(
    val id: String,
    val name: String,
    val trackPaths: List<String>,
    val createdAt: Long = System.currentTimeMillis(),
    val thumbnailUrl: String? = null,
    val youtubePlaylistId: String? = null,
    /** Permanent local history; remains true even after the linked online copy is deleted. */
    val hasBeenUploadedToYouTube: Boolean = false,
    /** True when this is a locally downloaded album, playlist, or cache snapshot. */
    val isDownloadedCollection: Boolean = false,
    /** Absolute folder containing this collection's offline audio files. */
    val downloadFolderPath: String? = null
)

/**
 * Windows desktop library/player. User data is stored per Windows account in
 * Java Preferences, independently of Android MediaStore and Media3 services.
 */
class DesktopPlayer {
    private val preferences = Preferences.userRoot().node("com/dsann/quantune/windows")
    private val appearanceLookStore = DesktopAppearanceLookStore(preferences)
    private val lyricsService = DesktopLyricsService()
    private val songRecognitionService = DesktopSongRecognitionService()
    private val lyricsRequested = ConcurrentHashMap.newKeySet<String>()
    private val metadataScans = ConcurrentHashMap.newKeySet<String>()
    private val youtubeService = DesktopYouTubeService()
    private val youtubePlaylistService = DesktopYouTubePlaylistService()
    private val innerTubeService = DesktopInnerTubeService()
    private val localRoomFileServer = DesktopRoomFileServer()
    private val localRoomTransferExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "Quantune local room file transfer").apply { isDaemon = true }
    }
    private val onlineCacheDirectory = File(
        System.getenv("LOCALAPPDATA")?.let { File(it, "Quantune/Cache/YouTube").path }
            ?: File(System.getProperty("user.home"), ".cache/Quantune/YouTube").path
    )
    private val temporaryPlaybackDirectory = File(
        System.getProperty("java.io.tmpdir"),
        "Quantune/Playback-" + java.util.UUID.randomUUID().toString().replace("-", "")
    )
    private fun onlinePlaybackCacheDirectory(): File =
        if (onlineAudioCacheEnabled) onlineCacheDirectory else temporaryPlaybackDirectory

    private fun onlineAudioCacheLimitBytes(): Long =
        onlineAudioCacheLimitGb.coerceIn(1, 10).toLong() * 1024L * 1024L * 1024L
    private val defaultDownloadsDirectoryPath =
        System.getenv("LOCALAPPDATA")?.let { File(it, "Quantune/Downloads").path }
            ?: File(System.getProperty("user.home"), "Quantune/Downloads").path
    @Volatile private var downloadsDirectory = File(
        preferences.get("download_folder", defaultDownloadsDirectoryPath)
    )
    @Volatile private var remoteStreamPlayer = DesktopRemoteStreamPlayer()
    @Volatile private var localRoomExpectedHostAddress: String? = null
    @Volatile private var audioStreamProxy: DesktopAudioStreamProxy? = null
    @Volatile private var activeProxySessionId: String? = null
    @Volatile private var isRemoteStreaming = false
    @Volatile private var preparedRemoteStreamPlayer: DesktopRemoteStreamPlayer? = null
    @Volatile private var preparedRemoteSessionId: String? = null
    @Volatile private var preparedRemoteTrack: Track? = null
    @Volatile private var preparedRemoteForIdentity: String? = null
    @Volatile private var preparedRemoteDurationMs = 0L
    @Volatile private var preparedRemoteResolver: String? = null
    @Volatile private var remoteCrossfadePreviousPlayer: DesktopRemoteStreamPlayer? = null
    @Volatile private var remoteCrossfadePreviousSessionId: String? = null
    @Volatile private var remoteCrossfadeStartedAtMs = 0L
    @Volatile private var remotePreloadGeneration = 0L
    private var remoteCrossfadeTimer: Timer? = null
    private val downloadCancelFlags = ConcurrentHashMap<String, AtomicBoolean>()
    private val pendingDownloadDirectories = ConcurrentHashMap<String, File>()
    private val userCancelledDownloads = ConcurrentHashMap.newKeySet<String>()
    private val downloadExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "Quantune Windows download queue").apply { isDaemon = true }
    }
    private val downloadScheduleExecutor = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "Quantune scheduled download coordinator").apply { isDaemon = true }
    }
    @Volatile private var onlineSearchGeneration = 0L
    private val playbackPreparationExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "Quantune playback preloader").apply { isDaemon = true }
    }
    private val waveformExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "Quantune waveform analyzer").apply { isDaemon = true }
    }
    private var waveformGeneration = 0L
    @Volatile private var preloadGeneration = 0L
    @Volatile private var preparedClip: Clip? = null
    @Volatile private var preparedTrack: Track? = null
    @Volatile private var preparedForIdentity: String? = null
    @Volatile private var crossfadeOutgoingClip: Clip? = null
    private var crossfadeIncomingGain = 1f
    private var crossfadeOutgoingGain = 0f
    @Volatile private var remoteCrossfadeIncomingGain = 1f
    @Volatile private var remoteCrossfadeOutgoingGain = 0f
    private var activeOnlineRequestId = 0L

    val library = mutableStateListOf<Track>()
    val libraryFolderPaths = mutableStateListOf<String>()
    val hiddenLibraryFolderPaths = mutableStateListOf<String>()
    var ignoreHiddenLibraryFolders by mutableStateOf(preferences.getBoolean("ignore_hidden_library_folders", true))
    var downloadFolderPath by mutableStateOf(downloadsDirectory.absolutePath)
    var ignoreShortAudio by mutableStateOf(preferences.getBoolean("ignore_short_audio", false))
    var minimumAudioDurationSeconds by mutableIntStateOf(preferences.getInt("minimum_audio_duration_seconds", 30).coerceIn(1, 300))
    var isScanningLibraryFolders by mutableStateOf(false)
    var libraryScanStatus by mutableStateOf("Add music folders to keep your local library organised.")
    private val libraryFolderScanRunning = AtomicBoolean(false)
    private val libraryFolderScanExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "Quantune Windows music folder scanner").apply { isDaemon = true }
    }
    val queue = mutableStateListOf<Track>()
    val lyrics = mutableStateListOf<LyricLine>()
    val likedPaths = mutableStateListOf<String>()
    val dislikedPaths = mutableStateListOf<String>()
    val historyPaths = mutableStateListOf<String>()
    val listeningHistoryEvents = mutableStateListOf<DesktopListeningHistoryEvent>()
    private val maxListeningHistoryEvents = 10_000
    private var nextListeningHistorySlot = preferences.getInt("historyEvents.next", 0)
        .coerceIn(0, maxListeningHistoryEvents - 1)
    private var storedListeningHistoryCount = preferences.getInt("historyEvents.count", 0)
        .coerceIn(0, maxListeningHistoryEvents)
    val playlists = mutableStateListOf<DesktopPlaylist>()
    val appearanceLooks = mutableStateListOf<DesktopAppearanceLook>()
    val onlineResults = mutableStateListOf<Track>()
    val onlineBrowseResults = mutableStateListOf<DesktopOnlineSearchItem>()
    val recentOnlineSearches = mutableStateListOf<String>()
    val exploreSections = mutableStateListOf<DesktopExploreSection>()
    val exploreCategories = mutableStateListOf<DesktopExploreCategory>()
    val downloadedTracks = mutableStateListOf<Track>()
    val downloadingTrackIds = mutableStateListOf<String>()
    val pendingDownloadTracks = mutableStateListOf<Track>()
    val downloadProgress = mutableStateMapOf<String, Float>()

    var page by mutableStateOf(DesktopPage.EXPLORE)
    var pageBeforePlayer by mutableStateOf(DesktopPage.EXPLORE)
    var currentTrack by mutableStateOf<Track?>(null)
    var isPlaying by mutableStateOf(false)
    var positionMs by mutableLongStateOf(0L)
    var durationMs by mutableLongStateOf(0L)
    var volumeLevel by mutableStateOf(0.72f)
    var isDark by mutableStateOf(
        when (preferences.get("theme_mode", "system")) {
            "light" -> false
            "dark" -> true
            else -> preferences.getBoolean("darkTheme", true)
        }
    )
    var keyboardShortcutsEnabled by mutableStateOf(preferences.getBoolean("keyboardShortcutsEnabled", true))
    var coverSwipeUpAction by mutableStateOf(preferences.get("cover_swipe_up", "QUEUE"))
    var coverSwipeLeftAction by mutableStateOf(preferences.get("cover_swipe_left", "NEXT"))
    var coverSwipeRightAction by mutableStateOf(preferences.get("cover_swipe_right", "PREVIOUS"))
    var coverDoubleTapLeftAction by mutableStateOf(preferences.get("cover_double_tap_left", "SEEK_SIDES"))
    var coverDoubleTapRightAction by mutableStateOf(preferences.get("cover_double_tap_right", "SEEK_SIDES"))
    var coverLongPressAction by mutableStateOf(preferences.get("cover_long_press", "NONE"))
    var miniSwipeLeftAction by mutableStateOf(preferences.get("mini_swipe_left", "NEXT"))
    var miniSwipeRightAction by mutableStateOf(preferences.get("mini_swipe_right", "PREVIOUS"))
    var miniSwipeDownAction by mutableStateOf(preferences.get("mini_swipe_down", "STOP"))
    var doubleTapSeekSeconds by mutableIntStateOf(preferences.getInt("double_tap_seek_seconds", 10).coerceIn(3, 30))

    // Android AppSettings-compatible appearance, player and navigation preferences.
    // These keys intentionally match the Android client so backups and settings exports
    // can move between platforms without a lossy translation layer.
    var themeMode by mutableStateOf(preferences.get("theme_mode", "system").lowercase(Locale.ROOT).takeIf { it in setOf("system", "light", "dark") } ?: "system")
    var appearancePreset by mutableStateOf(preferences.get("appearance_preset", "Violet").takeIf { it in setOf("Ocean", "Violet", "Emerald", "Amber", "Rose", "Monochrome", "Crimson", "Teal", "Cyan", "Indigo", "Lime", "Graphite", "Custom") } ?: "Violet")
    var customAccentColor by mutableStateOf(preferences.get("custom_accent_color", "#000000").takeIf { it.matches(Regex("#[0-9A-Fa-f]{6}")) } ?: "#000000")
    var dynamicAlbumTheme by mutableStateOf(preferences.getBoolean("dynamic_album_theme", true))
    var dynamicAlbumAccentArgb by mutableIntStateOf(0)
    var amoledBlack by mutableStateOf(preferences.getBoolean("amoled_black", false))
    var genreGradientStyle by mutableStateOf(preferences.get("genre_card_gradient_style", "Sunset").takeIf { it in setOf("Theme", "Aurora", "Ocean", "Sunset", "Forest", "Berry") } ?: "Sunset")
    var uiCornerStyle by mutableStateOf(preferences.get("ui_corner_style", "Soft").takeIf { it in setOf("Tight", "Soft", "Round") } ?: "Soft")
    var playerArtworkShape by mutableStateOf(preferences.get("player_artwork_shape", "Cookie").takeIf { it in setOf("Rounded", "Square", "Circle", "Squircle", "Flower", "Cookie", "Arch", "Slanted") } ?: "Cookie")
    var playerArtworkScale by mutableFloatStateOf(preferences.getFloat("player_artwork_scale", 1f).coerceIn(0.65f, 1f))
    var playerBackgroundStyle by mutableStateOf(preferences.get("player_background_style", "Artwork").takeIf { it in setOf("Artwork", "Theme") } ?: "Artwork")
    var nowPlayingCoverAnimation by mutableStateOf(preferences.get("now_playing_cover_animation", "Bars").takeIf { it in setOf("None", "Bars", "Wave", "Pulse", "Vinyl") } ?: "Bars")
    var miniPlayerStyle by mutableStateOf(preferences.get("mini_player_style", "Pill").takeIf { it in setOf("Card", "Flat", "Compact", "Pill") } ?: "Pill")
    var miniPlayerControlShape by mutableStateOf(preferences.get("mini_player_control_shape", "Rounded").takeIf { it in setOf("Circle", "Rounded", "Pill", "None") } ?: "Rounded")
    var miniPlayerControlIcons by mutableStateOf(preferences.get("mini_player_control_icons", "Classic").takeIf { it in setOf("Classic", "Chevron", "Seek") } ?: "Classic")
    var miniPlayerProgressStyle by mutableStateOf(preferences.get("mini_player_progress", "Fill").takeIf { it in setOf("Ring", "Line", "Fill", "Matching cover", "None") } ?: "Fill")
    var minimizerBackgroundStyle by mutableStateOf(preferences.get("minimizer_background_style", "Theme").takeIf { it in setOf("Theme", "Artwork") } ?: "Theme")
    var minimizerCompactArtworkSize by mutableFloatStateOf(preferences.getInt("minimizer_compact_artwork_size", 38).coerceIn(20, 70).toFloat())
    var playerLayout by mutableStateOf(preferences.get("player_layout", "Standard").takeIf { it in setOf("Standard", "Vinyl", "Cassette") } ?: "Standard")
    var playerButtonsPill by mutableStateOf(preferences.getBoolean("player_buttons_pill", true))
    var playerButtonStyle by mutableStateOf(preferences.get("player_button_style", "Pill").takeIf { it in setOf("Round", "Pill", "None", "Square") } ?: "Pill")
    var playerButtons by mutableStateOf(
        preferences.get("player_buttons", "share,download,queue,lyrics,plain_lyrics,video,repeat")
            .split(',').map { it.trim().lowercase(Locale.ROOT) }
            .filter { it in setOf("lyrics", "plain_lyrics", "video", "queue", "share", "download", "like", "dislike", "sleep", "shuffle", "listen_together", "repeat", "visualizer") }
            .distinct()
            .let { saved ->
                val defaults = listOf("lyrics", "plain_lyrics", "video", "queue", "share", "download", "listen_together", "repeat", "visualizer")
                val normalized = if ("visualizer" in saved) saved else saved.take(8) + "visualizer"
                (normalized + defaults).distinct().take(9)
            }
    )
    var sessionButtons by mutableStateOf(
        preferences.get("session_buttons", "like,repeat").split(',').map { it.trim().lowercase(Locale.ROOT) }
            .filter { it in setOf("like", "repeat") }.distinct().take(2)
    )
    var playerTitleAlign by mutableStateOf(preferences.get("player_title_align", "Centered").takeIf { it in setOf("Left", "Centered") } ?: "Centered")
    var playerTitleSize by mutableStateOf(preferences.get("player_title_size", "Large").takeIf { it in setOf("Small", "Medium", "Large") } ?: "Large")
    var playerTitleWeight by mutableStateOf(preferences.get("player_title_weight", "Light").takeIf { it in setOf("Light", "Regular", "Bold") } ?: "Light")
    var playerTitleScroll by mutableStateOf(preferences.getBoolean("player_title_scroll", true))
    var playerTimes by mutableStateOf(preferences.get("player_times", "Both").takeIf { it in setOf("Both", "Elapsed", "Time left", "None") } ?: "Both")
    var scrubberStyle by mutableStateOf(preferences.get("scrubber_style", "Segmented Block").takeIf { it in setOf("Hairline", "Line", "Waveform", "Segmented Block") } ?: "Segmented Block")
    var scrubberColor by mutableStateOf(preferences.get("scrubber_color", "Cover").takeIf { it in setOf("Accent", "White", "Cover") } ?: "Cover")
    var scrubberThickness by mutableFloatStateOf(preferences.getFloat("scrubber_thickness", 1.1481087f).coerceIn(0.5f, 2f))
    var scrubberThumbStyle by mutableStateOf(preferences.get("scrubber_thumb_style", "Ring").takeIf { it in setOf("Dot", "Line", "Ring", "None") } ?: "Ring")
    var lyricsTextSize by mutableStateOf(preferences.get("lyrics_text_size", "Medium").takeIf { it in setOf("Smaller", "Small", "Medium", "Large", "Larger") } ?: "Medium")
    var lyricsCadenceEnabled by mutableStateOf(preferences.getBoolean("lyrics_cadence_enabled", false))
    var showSyncedLyricsInPlayer by mutableStateOf(preferences.getBoolean("show_synced_lyrics_in_player", true))
    var lyricsAlignment by mutableStateOf(preferences.get("lyrics_alignment", "Center").takeIf { it in setOf("Original", "Left", "Center") } ?: "Center")
    var lyricsFontFamily by mutableStateOf(preferences.get("lyrics_font_family", "Mono").takeIf { it in setOf("Rounded", "Sans", "Serif", "Mono") } ?: "Mono")
    var lyricsColorStyle by mutableStateOf(preferences.get("lyrics_color_style", "Dynamic (Gradient)").takeIf { it in setOf("Dynamic (Gradient)", "Home Studio Gradient", "Gradient", "UI Matching", "White") } ?: "Dynamic (Gradient)")
    var uiDensity by mutableStateOf(preferences.get("ui_density", "Comfortable").takeIf { it in setOf("Compact", "Comfortable", "Large") } ?: "Comfortable")
    var taperedSongDividers by mutableStateOf(preferences.getBoolean("tapered_song_dividers", true))
    var uiFontFamily by mutableStateOf(preferences.get("ui_font_family", "Serif").takeIf { it in setOf("Cursive", "Roboto", "Sans", "Serif", "Monospace") } ?: "Serif")
    var uiFontScale by mutableFloatStateOf(preferences.getFloat("ui_font_scale", 0.9547876f).coerceIn(0.85f, 1.30f))
    var uiFontWeight by mutableStateOf(preferences.get("ui_font_weight", "Lighter").takeIf { it in setOf("Default", "Lighter", "Bolder") } ?: "Lighter")
    var uiLetterSpacing by mutableStateOf(preferences.get("ui_letter_spacing", "Normal").takeIf { it in setOf("Tight", "Normal", "Wide") } ?: "Normal")
    var navLabelsMode by mutableStateOf(preferences.get("nav_label_mode", "Always").takeIf { it in setOf("Always", "Selected", "Never") } ?: "Always")
    var navBarStyle by mutableStateOf(preferences.get("nav_bar_style", "Floating").takeIf { it in setOf("Floating", "Docked", "Minimal") } ?: "Floating")
    var navBarSize by mutableStateOf(preferences.get("nav_bar_size", "Standard").takeIf { it in setOf("Compact", "Standard", "Tall") } ?: "Standard")
    var pageTransitionSpeed by mutableFloatStateOf(preferences.getFloat("page_transition_speed", 1f).coerceIn(0.5f, 1.5f))
    var playerFrameRate by mutableIntStateOf(preferences.getInt("player_animation_frame_rate", 0).takeIf { it in setOf(0, 20, 30, 40, 60) } ?: 0)
    var autoplayEnabled by mutableStateOf(preferences.getBoolean("autoplay_enabled", true))
    var audioFocusEnabled by mutableStateOf(preferences.getBoolean("audio_focus", true))
    var audioQuality by mutableStateOf(preferences.get("audio_quality", "160 kbps").takeIf { it in setOf("Auto", "64 kbps", "96 kbps", "128 kbps", "160 kbps", "192 kbps", "256 kbps", "320 kbps") } ?: "160 kbps")
    var downloadAudioFormat by mutableStateOf(preferences.get("download_audio_format", "m4a").lowercase(Locale.ROOT).takeIf { it in setOf("m4a", "mp3", "opus", "flac") } ?: "m4a")
    var downloadBitrate by mutableStateOf(preferences.get("download_bitrate", "128 kbps").takeIf { it in setOf("64 kbps", "96 kbps", "128 kbps", "160 kbps", "192 kbps", "256 kbps", "320 kbps") } ?: "128 kbps")
    var includeListeningHistoryInBackup by mutableStateOf(preferences.getBoolean("backup_include_history", true))
    var onlineAudioCacheEnabled by mutableStateOf(preferences.getBoolean("onlineAudioCacheEnabled", true))
    var onlineAudioCacheLimitGb by mutableIntStateOf(preferences.getInt("onlineAudioCacheLimitGb", 2).coerceIn(1, 10))
    var dataSaverEnabled by mutableStateOf(preferences.getBoolean("dataSaver", false))
    var pauseListeningHistory by mutableStateOf(preferences.getBoolean("pauseListeningHistory", false))
    var isBackupInProgress by mutableStateOf(false)
    var backupStatus by mutableStateOf("Export settings and library data to a portable Quantune backup.")
    var backupDirectory by mutableStateOf<File?>(null)
    var isRestoreInProgress by mutableStateOf(false)
    var restoreStatus by mutableStateOf("Restore a Quantune Windows backup or import Android data.")
    var isFeedbackSending by mutableStateOf(false)
    var feedbackStatus by mutableStateOf("")
    var feedbackCategory by mutableStateOf("Bug report")
    var feedbackMessage by mutableStateOf("")
    var feedbackEmail by mutableStateOf("")
    var repeatOne by mutableStateOf(preferences.getBoolean("repeatOne", false))
    var shuffle by mutableStateOf(preferences.getBoolean("shuffle", false))
    var equalizerEnabled by mutableStateOf(preferences.getBoolean("equalizerEnabled", false))
    var gaplessPlaybackEnabled by mutableStateOf(preferences.getBoolean("gaplessPlaybackEnabled", true))
    var crossfadeEnabled by mutableStateOf(preferences.getBoolean("crossfadeEnabled", false))
    var crossfadeDurationMs by mutableLongStateOf(
        preferences.getLong("crossfadeDurationMs", 4000L).coerceIn(1000L, 12000L)
    )
    var visualizerEnabled by mutableStateOf(preferences.getBoolean("visualizerEnabled", true))
    var visualizerStyle by mutableStateOf(preferences.get("visualizerStyle", "BARS"))
    var visualizerColorStyle by mutableStateOf(preferences.get("player_visualizer_color_style", "Gradient (Horizontal)"))
    var visualizerBars by mutableStateOf(List(48) { 0f })
    val equalizerBands = mutableStateListOf<Float>().apply {
        repeat(DesktopEqualizer.BAND_FREQUENCIES_HZ.size) { index ->
            add(preferences.getFloat("equalizerBand.$index", 0f).coerceIn(-12f, 12f))
        }
    }
    var searchQuery by mutableStateOf("")
    var onlineSearchQuery by mutableStateOf("")
    /** Incremented only when a search is submitted, not while the user edits the query. */
    var onlineSearchRequestVersion by mutableStateOf(0)
    var onlineSearchCategory by mutableStateOf(preferences.get("onlineSearchCategory", "TOP").takeIf {
        it in setOf("TOP", "SONGS", "VIDEOS", "ALBUMS", "ARTISTS", "FEATURED_PLAYLISTS", "PLAYLISTS", "PODCASTS", "EPISODES", "LIVE")
    } ?: "TOP")
    var sleepTimerMode by mutableStateOf("OFF")
    var sleepTimerEndTime by mutableLongStateOf(0L)
    var onlineSearchStatus by mutableStateOf("Search YouTube Music to discover tracks.")
    var playbackResolverPreference by mutableStateOf(
        preferences.get("playbackResolverPreference", "AUTO").uppercase(Locale.ROOT)
            .takeIf { it in setOf("AUTO", "ACCOUNT", "NEWPIPE", "INNERTUBE", "VISIONOS", "WEB_REMIX", "COMPATIBLE") }
            ?: "AUTO"
    )
    var lastSuccessfulPlaybackResolver by mutableStateOf(
        preferences.get("lastSuccessfulPlaybackResolver", "").take(40)
    )
    var playbackResolverStatus by mutableStateOf(
        "Auto resolver · " + (lastSuccessfulPlaybackResolver.ifBlank { "No successful route recorded yet" })
    )
    var exploreStatus by mutableStateOf("Loading recommendations from YouTube Music…")
    var isExploreLoading by mutableStateOf(false)
    var exploreContinuationToken by mutableStateOf<String?>(null)
    var isExploreLoadingMore by mutableStateOf(false)
    var selectedExploreBrowseId by mutableStateOf<String?>(null)
    var selectedExploreTitleFallback by mutableStateOf("")
    var exploreDetailPage by mutableStateOf(DesktopExplorePage())
    var exploreDetailStatus by mutableStateOf("")
    var isExploreDetailLoading by mutableStateOf(false)
    var isExploreDetailLoadingMore by mutableStateOf(false)
    private var exploreRequestGeneration = 0L
    private var exploreDetailRequestGeneration = 0L
    var isOnlineSearching by mutableStateOf(false)
    var isOnlineLoading by mutableStateOf(false)
    var onlineDownloadProgress by mutableStateOf(0f)
    var downloadStatusMessage by mutableStateOf("Downloads are saved separately from the temporary online playback cache.")
    var errorMessage by mutableStateOf<String?>(null)
    var lyricsStatus by mutableStateOf("Local .lrc files are checked first, then YouTube Music and the synced-first online provider chain.")
    var isLyricsLoading by mutableStateOf(false)
    var lyricsAreSynced by mutableStateOf(true)
    var lyricsTranslationSettings by mutableStateOf(DesktopAiLyricsTranslationSettingsStore.load())
    var lyricsTranslationStatus by mutableStateOf("AI lyrics translation is optional. Configure a provider and API key in Settings.")
    var isLyricsTranslating by mutableStateOf(false)
    var showTranslatedLyrics by mutableStateOf(false)
    val translatedLyrics = mutableStateListOf<LyricLine>()
    private var translatedLyricsTrackIdentity: String? = null
    private var translatedLyricsSourceHash: String? = null
    private var lyricsTranslationGeneration = 0L

    val hasTranslatedLyricsForCurrentTrack: Boolean
        get() = translatedLyricsTrackIdentity == currentTrack?.identity && translatedLyrics.isNotEmpty()

    val displayedLyrics: List<LyricLine>
        get() = if (showTranslatedLyrics && hasTranslatedLyricsForCurrentTrack) translatedLyrics else lyrics
    var selectedPlaylistId by mutableStateOf<String?>(null)
    var playlistUploadInProgress by mutableStateOf(false)
    var playlistActionMessage by mutableStateOf<String?>(null)
    var isLoadingYouTubePlaylists by mutableStateOf(false)
    val youtubePlaylistChoices = mutableStateListOf<DesktopYouTubePlaylistOption>()
    val youtubeLibraryCollections = mutableStateListOf<DesktopYouTubeLibraryCollection>()
    val youtubeLikedTracks = mutableStateListOf<Track>()
    val youtubeAccountHistory = mutableStateListOf<Track>()
    var isLoadingYouTubeAccountHistory by mutableStateOf(false)
    var youtubeAccountHistoryStatus by mutableStateOf("Connect YouTube Music to load your account listening history.")
    private var youtubeAccountHistoryLoaded = false
    var isLoadingYouTubeLikedTracks by mutableStateOf(false)
    var youtubeLikedTracksStatus by mutableStateOf("Connect YouTube Music to load your liked songs.")
    private var youtubeLikedTracksLoaded = false
    var isLoadingYouTubeLibraryCollections by mutableStateOf(false)
    var youtubeLibraryCollectionsStatus by mutableStateOf("Connect YouTube Music to load saved albums, artists and podcasts.")
    private var youtubeLibraryCollectionsLoaded = false
    var showMiniPlayerWindow by mutableStateOf(false)
    var showLyricsOverlay by mutableStateOf(false)
    var isHiddenToTray by mutableStateOf(false)
    var isRoomGuest by mutableStateOf(false)
    var onRoomTrackChanged: ((Track) -> Unit)? = null
    var onRoomPlaybackChanged: ((Boolean, Long) -> Unit)? = null
    var onRoomSeek: ((Long) -> Unit)? = null
    var onRoomQueueChanged: (() -> Unit)? = null
    private var applyingRoomPlayback = false
    private var lastAppliedRoomSequence = 0L
    private var pendingRoomStart: Pair<Long, Boolean>? = null
    var isRecognizing by mutableStateOf(false)
    var recognitionStatus by mutableStateOf("Use the microphone to identify music playing nearby.")
    var recognizedSong by mutableStateOf<RecognizedSong?>(null)

    var onTrackChanged: ((Track) -> Unit)? = null

    private var clip: Clip? = null
    private var progressTimer: Timer? = null
    private var completionHandled = AtomicBoolean(false)
    private var sleepTimerFuture: java.util.concurrent.ScheduledFuture<*>? = null
    private val supportedExtensions = setOf(
        "mp3", "wav", "aiff", "aif", "au",
        "flac", "m4a", "aac", "ogg", "ape"
    )

    init {
        DesktopArtworkCache.setDataSaverEnabled(dataSaverEnabled)
        library.addAll(readTrackPaths("library"))
        val savedFolderCount = preferences.getInt("libraryFolder.count", 0).coerceIn(0, 100)
        libraryFolderPaths.addAll((0 until savedFolderCount).mapNotNull { index ->
            preferences.get("libraryFolder.$index", null)
                ?.let { runCatching { File(it).canonicalPath }.getOrNull() }
                ?.takeIf { File(it).isDirectory }
        }.distinct())
        val hiddenFolderCount = preferences.getInt("hiddenLibraryFolder.count", 0).coerceIn(0, 500)
        hiddenLibraryFolderPaths.addAll((0 until hiddenFolderCount).mapNotNull { index ->
            preferences.get("hiddenLibraryFolder.$index", null)
                ?.let { runCatching { File(it).canonicalPath }.getOrNull() }
                ?.takeIf { File(it).isDirectory }
        }.distinct())
        downloadFolderPath = runCatching { File(downloadFolderPath).canonicalPath }.getOrDefault(downloadFolderPath)
        downloadsDirectory = File(downloadFolderPath).apply { mkdirs() }
        queue.addAll(readTrackPaths("queue"))
        if (queue.isEmpty()) queue.addAll(library)
        likedPaths.addAll(readPaths("liked").filter { it.startsWith("youtube:") || File(it).isFile })
        dislikedPaths.addAll(readPaths("disliked").filter { it.startsWith("youtube:") || File(it).isFile })
        historyPaths.addAll(readPaths("history").filter { it.startsWith("youtube:") || File(it).isFile })
        restoreListeningHistoryEvents()
        downloadedTracks.addAll(readTrackPaths("downloads"))
        restorePlaylists()
        appearanceLooks.addAll(appearanceLookStore.list())
        val searchHistoryCount = preferences.getInt("onlineSearchHistory.count", 0).coerceIn(0, 12)
        recentOnlineSearches.addAll((0 until searchHistoryCount).mapNotNull { index ->
            preferences.get("onlineSearchHistory." + index, null)?.trim()?.takeIf { it.isNotEmpty() }
        }.distinctBy { it.lowercase(Locale.ROOT) })
        restorePendingDownloads()
        currentTrack = preferences.get("lastTrack", null)?.let(::trackFromPath) ?: queue.firstOrNull()
        currentTrack?.let {
            loadLyrics(it, fetchOnline = true)
            refreshDynamicAlbumAccent(it)
        }
        refreshMetadataAsync(library + queue)
        if (libraryFolderPaths.isNotEmpty()) rescanLibraryFolders()
        refreshExplore()
        if (pendingDownloadTracks.isNotEmpty()) {
            val restoredQueue = pendingDownloadTracks.toList().sortedBy(::pendingDownloadQueuedAt)
            SwingUtilities.invokeLater {
                val now = System.currentTimeMillis()
                restoredQueue
                    .filter { pendingDownloadScheduledAt(it) <= 0L || pendingDownloadScheduledAt(it) <= now }
                    .forEach(::downloadTrack)
            }
        }
        // Scheduled entries remain persisted while Quantune is closed and start when due.
        downloadScheduleExecutor.scheduleAtFixedRate({
            SwingUtilities.invokeLater {
                val now = System.currentTimeMillis()
                pendingDownloadTracks.toList()
                    .filter { track ->
                        val dueAt = pendingDownloadScheduledAt(track)
                        dueAt > 0L && dueAt <= now && !isDownloading(track)
                    }
                    .sortedBy(::pendingDownloadQueuedAt)
                    .forEach(::downloadTrack)
            }
        }, 10L, 10L, TimeUnit.SECONDS)
    }

    private fun persistLibraryFolderPaths() {
        val previousCount = preferences.getInt("libraryFolder.count", 0).coerceIn(0, 200)
        repeat(previousCount) { index -> preferences.remove("libraryFolder.$index") }
        preferences.putInt("libraryFolder.count", libraryFolderPaths.size.coerceAtMost(100))
        libraryFolderPaths.take(100).forEachIndexed { index, path ->
            preferences.put("libraryFolder.$index", path)
        }
        preferences.putBoolean("ignore_hidden_library_folders", ignoreHiddenLibraryFolders)
        preferences.putBoolean("ignore_short_audio", ignoreShortAudio)
        preferences.putInt("minimum_audio_duration_seconds", minimumAudioDurationSeconds.coerceIn(1, 300))
        preferences.putInt("hiddenLibraryFolder.count", hiddenLibraryFolderPaths.size.coerceAtMost(500))
        hiddenLibraryFolderPaths.take(500).forEachIndexed { index, path ->
            preferences.put("hiddenLibraryFolder.$index", path)
        }
        preferences.put("download_folder", downloadFolderPath)
        runCatching { preferences.flush() }
    }

    fun addLibraryFolder(folder: File) {
        val normalized = runCatching { folder.canonicalFile }.getOrNull()
        if (normalized == null || !normalized.isDirectory) {
            errorMessage = "Choose an existing music folder."
            return
        }
        val path = normalized.absolutePath
        if (libraryFolderPaths.any { it.equals(path, ignoreCase = true) }) {
            libraryScanStatus = "This folder is already in your music library."
            return
        }
        if (libraryFolderPaths.size >= 100) {
            errorMessage = "You can add up to 100 music folders."
            return
        }
        if (hiddenLibraryFolderPaths.any { path ->
                val hidden = runCatching { File(path).canonicalFile.toPath() }.getOrNull()
                val candidate = runCatching { normalized.toPath() }.getOrNull()
                hidden != null && candidate != null && candidate.startsWith(hidden)
            }
        ) {
            errorMessage = "This folder is inside a hidden library folder. Remove that exclusion first."
            return
        }
        libraryFolderPaths.add(path)
        persistLibraryFolderPaths()
        scanLibraryFolders(listOf(path))
    }

    fun removeLibraryFolder(path: String) {
        if (libraryFolderPaths.removeAll { it.equals(path, ignoreCase = true) }) {
            persistLibraryFolderPaths()
            libraryScanStatus = "Folder source removed. Tracks already in your library are kept."
        }
    }

    fun addHiddenLibraryFolder(folder: File) {
        val normalized = runCatching { folder.canonicalFile }.getOrNull()
        if (normalized == null || !normalized.isDirectory) {
            errorMessage = "Choose an existing folder to hide."
            return
        }
        val path = normalized.absolutePath
        if (hiddenLibraryFolderPaths.any { it.equals(path, ignoreCase = true) }) return
        if (hiddenLibraryFolderPaths.size >= 500) {
            errorMessage = "You can hide up to 500 folders."
            return
        }
        hiddenLibraryFolderPaths.add(path)
        val hiddenPath = normalized.toPath()
        val toRemove = library.filter { track ->
            track.remoteId == null && runCatching { track.file.canonicalFile.toPath().startsWith(hiddenPath) }.getOrDefault(false)
        }
        library.removeAll(toRemove.toSet())
        queue.removeAll(toRemove.toSet())
        persistTracks("library", library)
        persistTracks("queue", queue)
        persistLibraryFolderPaths()
        libraryScanStatus = "Hidden folder added. Local tracks from this folder were removed from the visible library."
        rescanLibraryFolders()
    }

    fun removeHiddenLibraryFolder(path: String) {
        if (hiddenLibraryFolderPaths.removeAll { it.equals(path, ignoreCase = true) }) {
            persistLibraryFolderPaths()
            libraryScanStatus = "Folder exclusion removed. Rescan the library to include its audio again."
        }
    }

    fun updateDownloadFolder(folder: File) {
        val target = runCatching { folder.canonicalFile }.getOrNull()
        if (target == null || (!target.exists() && !target.mkdirs()) || !target.isDirectory) {
            errorMessage = "Quantune could not use that download folder."
            return
        }
        val previous = downloadsDirectory
        if (runCatching { previous.canonicalPath.equals(target.canonicalPath, true) }.getOrDefault(false)) return

        val updates = mutableListOf<Pair<Track, Track>>()
        downloadedTracks.toList().forEach { track ->
            val oldFile = track.file.takeIf { it.isFile }
                ?: findDownloadedFile(track.remoteId.orEmpty())
                ?: return@forEach
            val newFile = File(target, oldFile.name)
            val copied = runCatching {
                if (oldFile.canonicalFile != newFile.canonicalFile && !newFile.exists()) {
                    Files.copy(oldFile.toPath(), newFile.toPath(), StandardCopyOption.COPY_ATTRIBUTES)
                }
                newFile.isFile
            }.getOrDefault(false)
            if (copied) updates += track to track.copy(file = newFile)
        }

        downloadsDirectory = target
        downloadFolderPath = target.absolutePath
        updates.forEach { (oldTrack, newTrack) ->
            downloadedTracks.removeAll { it.identity == oldTrack.identity }
            downloadedTracks.add(newTrack)
            replaceTrackReferences(oldTrack.identity, newTrack)
            if (currentTrack?.identity == oldTrack.identity) currentTrack = newTrack
        }
        persistTracks("downloads", downloadedTracks)
        persistLibraryFolderPaths()
        downloadStatusMessage = "Download folder changed to " + target.absolutePath
    }

    fun updateDataSaverEnabled(enabled: Boolean) {
        dataSaverEnabled = enabled
        preferences.putBoolean("dataSaver", enabled)
        runCatching { preferences.flush() }
        DesktopArtworkCache.setDataSaverEnabled(enabled)
    }

    fun updatePauseListeningHistory(enabled: Boolean) {
        pauseListeningHistory = enabled
        preferences.putBoolean("pauseListeningHistory", enabled)
        runCatching { preferences.flush() }
    }

    fun streamingAudioQuality(): String {
        if (!dataSaverEnabled) return audioQuality
        val requested = audioQuality.substringBefore(' ').toIntOrNull()
        return if (requested == null || requested > 128) "128 kbps" else audioQuality
    }

    fun updateSessionButtons(selected: List<String>) {
        val allowed = setOf("like", "shuffle", "repeat", "dislike", "back10", "ahead30")
        val safe = selected.filter { it in allowed }.distinct().take(2)
        sessionButtons = safe
        preferences.put("session_buttons", safe.joinToString(","))
        runCatching { preferences.flush() }
    }

    fun moveSessionButton(from: Int, to: Int) {
        if (from !in sessionButtons.indices || to !in sessionButtons.indices) return
        val next = sessionButtons.toMutableList()
        val moving = next.removeAt(from)
        next.add(to, moving)
        updateSessionButtons(next)
    }

    fun updatePlayerButtons(selected: List<String>) {
        val allowed = setOf(
            "lyrics", "plain_lyrics", "video", "queue", "share", "download", "like",
            "dislike", "sleep", "shuffle", "listen_together", "repeat", "visualizer"
        )
        val safe = selected.filter { it in allowed }.distinct().take(8).toMutableList()
        if ("visualizer" !in safe) safe.add("visualizer")
        val defaults = listOf("lyrics", "plain_lyrics", "video", "queue", "share", "download", "listen_together", "repeat", "visualizer")
        while (safe.size < 3) {
            val candidate = defaults.firstOrNull { it !in safe } ?: break
            safe.add(candidate)
        }
        playerButtons = safe
        preferences.put("player_buttons", safe.joinToString(","))
        runCatching { preferences.flush() }
    }

    fun movePlayerButton(from: Int, to: Int) {
        if (from !in playerButtons.indices || to !in playerButtons.indices) return
        val next = playerButtons.toMutableList()
        val moving = next.removeAt(from)
        next.add(to, moving)
        updatePlayerButtons(next)
    }

    fun performSessionButton(action: String) {
        when (action) {
            "like" -> currentTrack?.let(::toggleLiked)
            "dislike" -> currentTrack?.let(::toggleDisliked)
            "shuffle" -> { shuffle = !shuffle; persistSettings() }
            "repeat" -> { repeatOne = !repeatOne; persistSettings() }
            "back10" -> seek((positionMs - 10_000L).coerceAtLeast(0L))
            "ahead30" -> seek((positionMs + 30_000L).coerceAtMost(durationMs))
        }
    }

    fun updateShuffleFromMediaSession(enabled: Boolean) {
        if (shuffle == enabled) return
        shuffle = enabled
        persistSettings()
    }

    fun updateRepeatFromMediaSession(enabled: Boolean) {
        if (repeatOne == enabled) return
        repeatOne = enabled
        persistSettings()
    }

    fun updateGesturePreference(key: String, action: String) {
        val allowedKeys = setOf(
            "cover_swipe_up", "cover_swipe_left", "cover_swipe_right",
            "cover_double_tap_left", "cover_double_tap_right", "cover_long_press",
            "mini_swipe_left", "mini_swipe_right", "mini_swipe_down"
        )
        val allowedActions = setOf(
            "NEXT", "PREVIOUS", "SEEK_BACK", "SEEK_AHEAD", "SEEK_SIDES",
            "PLAY_PAUSE", "LIKE", "QUEUE", "LYRICS", "VIDEO", "STOP", "OPEN", "NONE"
        )
        if (key !in allowedKeys || action !in allowedActions) return
        when (key) {
            "cover_swipe_up" -> coverSwipeUpAction = action
            "cover_swipe_left" -> coverSwipeLeftAction = action
            "cover_swipe_right" -> coverSwipeRightAction = action
            "cover_double_tap_left" -> coverDoubleTapLeftAction = action
            "cover_double_tap_right" -> coverDoubleTapRightAction = action
            "cover_long_press" -> coverLongPressAction = action
            "mini_swipe_left" -> miniSwipeLeftAction = action
            "mini_swipe_right" -> miniSwipeRightAction = action
            "mini_swipe_down" -> miniSwipeDownAction = action
        }
        preferences.put(key, action)
        runCatching { preferences.flush() }
    }

    fun updateDoubleTapSeekSeconds(seconds: Int) {
        doubleTapSeekSeconds = seconds.coerceIn(3, 30)
        preferences.putInt("double_tap_seek_seconds", doubleTapSeekSeconds)
        runCatching { preferences.flush() }
    }

    fun restoreDefaultGestures() {
        coverSwipeUpAction = "QUEUE"
        coverSwipeLeftAction = "NEXT"
        coverSwipeRightAction = "PREVIOUS"
        coverDoubleTapLeftAction = "SEEK_SIDES"
        coverDoubleTapRightAction = "SEEK_SIDES"
        coverLongPressAction = "NONE"
        miniSwipeLeftAction = "NEXT"
        miniSwipeRightAction = "PREVIOUS"
        miniSwipeDownAction = "STOP"
        doubleTapSeekSeconds = 10
        listOf(
            "cover_swipe_up" to coverSwipeUpAction,
            "cover_swipe_left" to coverSwipeLeftAction,
            "cover_swipe_right" to coverSwipeRightAction,
            "cover_double_tap_left" to coverDoubleTapLeftAction,
            "cover_double_tap_right" to coverDoubleTapRightAction,
            "cover_long_press" to coverLongPressAction,
            "mini_swipe_left" to miniSwipeLeftAction,
            "mini_swipe_right" to miniSwipeRightAction,
            "mini_swipe_down" to miniSwipeDownAction
        ).forEach { (key, value) -> preferences.put(key, value) }
        preferences.putInt("double_tap_seek_seconds", doubleTapSeekSeconds)
        runCatching { preferences.flush() }
    }

    fun performConfiguredGesture(action: String, direction: Int = 0) {
        when (action) {
            "NEXT" -> next()
            "PREVIOUS" -> previous()
            "SEEK_BACK" -> seek((positionMs - 10_000L).coerceAtLeast(0L))
            "SEEK_AHEAD" -> seek((positionMs + 10_000L).coerceAtMost(durationMs))
            "SEEK_SIDES" -> if (direction != 0) {
                seek((positionMs + direction * doubleTapSeekSeconds * 1000L).coerceIn(0L, durationMs))
            }
            "PLAY_PAUSE" -> togglePlayPause()
            "LIKE" -> currentTrack?.let(::toggleLiked)
            "QUEUE" -> page = DesktopPage.QUEUE
            "LYRICS" -> page = DesktopPage.LYRICS
            "VIDEO" -> {
                val track = currentTrack
                val url = track?.sourceUrl ?: track?.remoteId?.let { "https://www.youtube.com/watch?v=" + it }
                if (url == null) errorMessage = "This track has no online video."
                else runCatching {
                    java.awt.Desktop.getDesktop().browse(java.net.URI(url))
                }.onFailure { errorMessage = it.message ?: "Could not open the video." }
            }
            "STOP" -> {
                showMiniPlayerWindow = false
                closeFullPlayer()
            }
            "OPEN" -> openFullPlayer()
            else -> Unit
        }
    }

    fun updateOnlineAudioCacheEnabled(enabled: Boolean) {
        onlineAudioCacheEnabled = enabled
        preferences.putBoolean("onlineAudioCacheEnabled", enabled)
        runCatching { preferences.flush() }
        audioStreamProxy?.updateCachePolicy(enabled, onlineAudioCacheLimitBytes(), currentTrack?.remoteId)
        onlineSearchStatus = if (enabled) {
            "Online audio caching is enabled. Cached tracks are reused for faster playback."
        } else {
            "Online audio will stream without saving a reusable cache copy."
        }
    }

    fun updateOnlineAudioCacheLimit(gigabytes: Int) {
        onlineAudioCacheLimitGb = gigabytes.coerceIn(1, 10)
        preferences.putInt("onlineAudioCacheLimitGb", onlineAudioCacheLimitGb)
        runCatching { preferences.flush() }
        val limit = onlineAudioCacheLimitBytes()
        audioStreamProxy?.updateCachePolicy(onlineAudioCacheEnabled, limit, currentTrack?.remoteId)
        youtubeService.applyOnlineCacheLimit(onlineCacheDirectory, limit)
    }

    fun updateIgnoreHiddenLibraryFolders(enabled: Boolean) {
        if (ignoreHiddenLibraryFolders == enabled) return
        ignoreHiddenLibraryFolders = enabled
        persistLibraryFolderPaths()
        rescanLibraryFolders()
    }

    fun updateIgnoreShortAudio(enabled: Boolean) {
        if (ignoreShortAudio == enabled) return
        ignoreShortAudio = enabled
        persistLibraryFolderPaths()
        rescanLibraryFolders()
    }

    fun updateMinimumAudioDuration(seconds: Int) {
        minimumAudioDurationSeconds = seconds.coerceIn(1, 300)
        persistLibraryFolderPaths()
        if (ignoreShortAudio) rescanLibraryFolders()
    }

    fun rescanLibraryFolders() {
        scanLibraryFolders(libraryFolderPaths.toList())
    }

    private fun scanLibraryFolders(paths: List<String>) {
        val folders = paths.map(::File).filter { it.isDirectory }.distinctBy { folder ->
            runCatching { folder.canonicalPath.lowercase(Locale.ROOT) }
                .getOrDefault(folder.absolutePath.lowercase(Locale.ROOT))
        }
        if (folders.isEmpty()) {
            libraryScanStatus = "No available music folders to scan."
            return
        }
        if (!libraryFolderScanRunning.compareAndSet(false, true)) {
            libraryScanStatus = "A folder scan is already running."
            return
        }
        isScanningLibraryFolders = true
        libraryScanStatus = "Scanning " + folders.size + " music folder(s)…"
        val skipHidden = ignoreHiddenLibraryFolders
        val skipShort = ignoreShortAudio
        val minimumDuration = minimumAudioDurationSeconds * 1000L
        val excludedFolders = hiddenLibraryFolderPaths.toList().map(::File)
        libraryFolderScanExecutor.execute {
            val scans = folders.mapNotNull { folder ->
                runCatching {
                    DesktopLibraryFolderScanner.scan(
                        folder = folder,
                        ignoreHidden = skipHidden,
                        ignoreShortAudio = skipShort,
                        minimumDurationMs = minimumDuration,
                        excludedFolders = excludedFolders,
                        maxFiles = 5_000,
                        maxVisited = 100_000
                    )
                }.getOrNull()
            }
            val files = scans.flatMap { it.files }
                .distinctBy { file ->
                    runCatching { file.canonicalPath.lowercase(Locale.ROOT) }
                        .getOrDefault(file.absolutePath.lowercase(Locale.ROOT))
                }
                .take(20_000)
            val visited = scans.sumOf { it.visitedCount }
            val hiddenSkipped = scans.sumOf { it.skippedHiddenCount }
            val shortSkipped = scans.sumOf { it.skippedShortAudioCount }
            SwingUtilities.invokeLater {
                libraryFolderScanRunning.set(false)
                isScanningLibraryFolders = false
                if (files.isNotEmpty()) addFiles(files)
                libraryScanStatus = buildString {
                    append("Scanned ").append(visited).append(" entries · ")
                    append(files.size).append(" supported audio files found.")
                    if (hiddenSkipped > 0) append(" Hidden skipped: ").append(hiddenSkipped).append(".")
                    if (shortSkipped > 0) append(" Short audio skipped: ").append(shortSkipped).append(".")
                    if (scans.size < folders.size) append(" Some folders could not be read.")
                }
            }
        }
    }

    fun addFiles(files: List<File>) {
        val accepted = files.filter {
            it.isFile && it.extension.lowercase(Locale.ROOT) in supportedExtensions
        }.distinctBy { it.absoluteFile.toPath().normalize().toString() }

        val newlyAdded = mutableListOf<Track>()
        accepted.forEach { file ->
            val track = Track.fromFile(file)
            if (library.none { it.identity == track.identity }) {
                library.add(track)
                newlyAdded.add(track)
            }
        }
        if (newlyAdded.isEmpty()) {
            errorMessage = "No new supported audio files were selected. Current formats: MP3, WAV, AIFF, AU, FLAC, M4A, AAC, Ogg Vorbis and APE."
            return
        }
        if (queue.isEmpty()) queue.addAll(library)
        persistAll()
        refreshMetadataAsync(newlyAdded)
        if (currentTrack == null) {
            currentTrack = queue.firstOrNull()
            currentTrack?.let { loadLyrics(it, fetchOnline = true) }
        }
    }

    private fun mergeExploreSections(
        target: MutableList<DesktopExploreSection>,
        additions: List<DesktopExploreSection>
    ) {
        additions.forEach { incoming ->
            val index = target.indexOfFirst { it.title.equals(incoming.title, ignoreCase = true) }
            if (index < 0) {
                target.add(incoming)
            } else {
                val existing = target[index]
                target[index] = existing.copy(
                    tracks = (existing.tracks + incoming.tracks).distinctBy { it.id },
                    browseId = incoming.browseId ?: existing.browseId,
                    params = incoming.params ?: existing.params,
                    continuationToken = incoming.continuationToken,
                    links = (existing.links + incoming.links).distinctBy { it.browseId }
                )
            }
        }
    }

    fun trackForExplore(item: OnlineTrack): Track = toDesktopTrack(item)

    fun refreshExplore() {
        if (isExploreLoading) return
        val generation = ++exploreRequestGeneration
        isExploreLoading = true
        exploreStatus = "Loading recommendations from YouTube Music…"
        Thread({
            val result = runCatching { innerTubeService.homePage() }
            SwingUtilities.invokeLater {
                if (generation != exploreRequestGeneration) return@invokeLater
                isExploreLoading = false
                result.onSuccess { page ->
                    exploreSections.clear()
                    mergeExploreSections(exploreSections, page.sections)
                    exploreCategories.clear()
                    exploreCategories.addAll(page.categories)
                    exploreContinuationToken = page.continuationToken
                    exploreStatus = when {
                        page.sections.isEmpty() && page.categories.isEmpty() ->
                            "YouTube Music did not return any recommendation sections."
                        else -> "Updated from YouTube Music."
                    }
                }.onFailure { error ->
                    exploreStatus = error.message ?: "Could not load the YouTube Music home feed."
                }
            }
        }, "Quantune Windows Explore feed").apply { isDaemon = true; start() }
    }

    fun loadMoreExplore() {
        val token = exploreContinuationToken?.takeIf { it.isNotBlank() } ?: return
        if (isExploreLoading || isExploreLoadingMore) return
        isExploreLoadingMore = true
        exploreStatus = "Loading more recommendations…"
        Thread({
            val result = runCatching { innerTubeService.homeContinuation(token) }
            SwingUtilities.invokeLater {
                isExploreLoadingMore = false
                result.onSuccess { page ->
                    mergeExploreSections(exploreSections, page.sections)
                    exploreCategories.addAll(
                        page.categories.filterNot { category ->
                            exploreCategories.any { it.browseId == category.browseId && it.params == category.params }
                        }
                    )
                    exploreContinuationToken = page.continuationToken?.takeIf { it != token }
                    exploreStatus = if (page.sections.isEmpty()) {
                        "No additional recommendation sections were returned."
                    } else {
                        "More recommendations loaded."
                    }
                }.onFailure { error ->
                    exploreStatus = error.message ?: "Could not load more recommendations."
                }
            }
        }, "Quantune Windows Explore continuation").apply { isDaemon = true; start() }
    }

    fun loadMoreExploreSection(sectionTitle: String) {
        val index = exploreSections.indexOfFirst { it.title == sectionTitle }
        if (index < 0 || isExploreLoadingMore) return
        val section = exploreSections[index]
        val token = section.continuationToken?.takeIf { it.isNotBlank() } ?: return
        isExploreLoadingMore = true
        Thread({
            val result = runCatching { innerTubeService.homeContinuation(token) }
            SwingUtilities.invokeLater {
                isExploreLoadingMore = false
                result.onSuccess { page ->
                    val additional = page.sections.firstOrNull { it.title.equals(sectionTitle, true) }
                        ?.tracks ?: page.sections.flatMap { it.tracks }
                    val currentIndex = exploreSections.indexOfFirst { it.title == sectionTitle }
                    if (currentIndex >= 0) {
                        val current = exploreSections[currentIndex]
                        val nextToken = page.sections.firstOrNull { it.title.equals(sectionTitle, true) }
                            ?.continuationToken ?: page.continuationToken
                        exploreSections[currentIndex] = current.copy(
                            tracks = (current.tracks + additional).distinctBy { it.id },
                            continuationToken = nextToken?.takeIf { it != token }
                        )
                    }
                    exploreStatus = if (additional.isEmpty()) {
                        "No more tracks were returned for $sectionTitle."
                    } else {
                        "More tracks loaded for $sectionTitle."
                    }
                }.onFailure { error ->
                    exploreStatus = error.message ?: "Could not load more tracks for $sectionTitle."
                }
            }
        }, "Quantune Windows Explore shelf continuation").apply { isDaemon = true; start() }
    }

    fun openExploreDestination(browseId: String, title: String, params: String? = null) {
        val cleanId = browseId.trim()
        if (cleanId.isBlank() || cleanId.length > 500) return
        val generation = ++exploreDetailRequestGeneration
        selectedExploreBrowseId = cleanId
        selectedExploreTitleFallback = title
        exploreDetailPage = DesktopExplorePage(title = title)
        exploreDetailStatus = "Loading $title…"
        isExploreDetailLoading = true
        isExploreDetailLoadingMore = false
        Thread({
            val result = runCatching { innerTubeService.browsePage(cleanId, params) }
            SwingUtilities.invokeLater {
                if (generation != exploreDetailRequestGeneration) return@invokeLater
                isExploreDetailLoading = false
                result.onSuccess { page ->
                    exploreDetailPage = page.copy(title = page.title?.takeIf { it.isNotBlank() } ?: title)
                    exploreDetailStatus = if (page.sections.isEmpty()) {
                        "YouTube Music returned no playable tracks for this page."
                    } else {
                        "Loaded from YouTube Music."
                    }
                }.onFailure { error ->
                    exploreDetailStatus = error.message ?: "Could not load this YouTube Music page."
                }
            }
        }, "Quantune Windows browse detail").apply { isDaemon = true; start() }
    }


    /**
     * Load every continuation page before saving a playlist/album. The button must not
     * create a partial offline collection just because the first browse page is visible.
     */
    fun downloadCurrentExploreCollection() {
        if (isExploreDetailLoading || isExploreDetailLoadingMore) return
        val initialPage = exploreDetailPage
        if (initialPage.sections.isEmpty()) {
            errorMessage = "There are no tracks to download from this collection."
            return
        }
        val generation = exploreDetailRequestGeneration
        isExploreDetailLoadingMore = true
        exploreDetailStatus = "Loading the complete collection…"
        Thread({
            val result = runCatching {
                var sections = initialPage.sections
                var continuation = initialPage.continuationToken
                val seenTokens = HashSet<String>()
                var pageCount = 0
                while (!continuation.isNullOrBlank() && pageCount < 250) {
                    check(seenTokens.add(continuation)) {
                        "YouTube Music repeated a collection continuation. The download was stopped to avoid creating an incomplete playlist."
                    }
                    val nextPage = innerTubeService.homeContinuation(continuation)
                    sections = mergeExploreSectionSnapshots(sections, nextPage.sections)
                    continuation = nextPage.continuationToken
                    pageCount++
                }
                check(continuation.isNullOrBlank()) {
                    "This collection is larger than the automatic 250-page download limit. Load more results and retry."
                }
                val tracks = sections.flatMap { it.tracks }.distinctBy { it.id }
                check(tracks.isNotEmpty()) { "No downloadable tracks were returned for this collection." }
                sections to tracks
            }
            SwingUtilities.invokeLater {
                if (generation != exploreDetailRequestGeneration) return@invokeLater
                isExploreDetailLoadingMore = false
                result.onSuccess { (sections, onlineTracks) ->
                    exploreDetailPage = exploreDetailPage.copy(
                        sections = sections,
                        continuationToken = null
                    )
                    val offlineTracks = onlineTracks.map(::trackForExplore)
                    downloadCollection(
                        title = exploreDetailPage.title
                            ?: selectedExploreTitleFallback.ifBlank { "Downloaded collection" },
                        tracks = offlineTracks,
                        thumbnailUrl = offlineTracks.firstOrNull()?.thumbnailUrl
                    )
                }.onFailure { error ->
                    exploreDetailStatus = error.message ?: "Could not load the complete collection."
                    errorMessage = exploreDetailStatus
                }
            }
        }, "Quantune Windows complete collection download").apply {
            isDaemon = true
            start()
        }
    }

    fun closeExploreDestination() {
        exploreDetailRequestGeneration++
        selectedExploreBrowseId = null
        selectedExploreTitleFallback = ""
        exploreDetailPage = DesktopExplorePage()
        exploreDetailStatus = ""
        isExploreDetailLoading = false
        isExploreDetailLoadingMore = false
    }

    fun loadMoreExploreDetail() {
        val token = exploreDetailPage.continuationToken?.takeIf { it.isNotBlank() } ?: return
        if (isExploreDetailLoading || isExploreDetailLoadingMore) return
        val generation = exploreDetailRequestGeneration
        isExploreDetailLoadingMore = true
        exploreDetailStatus = "Loading more…"
        Thread({
            val result = runCatching { innerTubeService.homeContinuation(token) }
            SwingUtilities.invokeLater {
                if (generation != exploreDetailRequestGeneration) return@invokeLater
                isExploreDetailLoadingMore = false
                result.onSuccess { next ->
                    exploreDetailPage = exploreDetailPage.copy(
                        sections = mergeExploreSectionSnapshots(exploreDetailPage.sections, next.sections),
                        continuationToken = next.continuationToken?.takeIf { it != token },
                        categories = (exploreDetailPage.categories + next.categories)
                            .distinctBy { it.browseId + "|" + it.params.orEmpty() }
                    )
                    exploreDetailStatus = if (next.sections.isEmpty()) {
                        "No additional tracks were returned."
                    } else {
                        "More tracks loaded."
                    }
                }.onFailure { error ->
                    exploreDetailStatus = error.message ?: "Could not load more tracks."
                }
            }
        }, "Quantune Windows browse continuation").apply { isDaemon = true; start() }
    }

    private fun mergeExploreSectionSnapshots(
        existing: List<DesktopExploreSection>,
        additions: List<DesktopExploreSection>
    ): List<DesktopExploreSection> {
        val merged = existing.toMutableList()
        mergeExploreSections(merged, additions)
        return merged
    }

    fun searchOnlineSongs(query: String = onlineSearchQuery) {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) {
            onlineSearchStatus = "Enter a song, artist, album or playlist to search."
            return
        }
        onlineSearchQuery = cleanQuery
        recentOnlineSearches.removeAll { it.equals(cleanQuery, ignoreCase = true) }
        recentOnlineSearches.add(0, cleanQuery.take(160))
        while (recentOnlineSearches.size > 12) recentOnlineSearches.removeAt(recentOnlineSearches.lastIndex)
        preferences.putInt("onlineSearchHistory.count", recentOnlineSearches.size)
        recentOnlineSearches.forEachIndexed { index, value ->
            preferences.put("onlineSearchHistory." + index, value)
        }
        preferences.put("onlineSearchCategory", onlineSearchCategory)
        runCatching { preferences.flush() }
        // Each submitted query supersedes older in-flight searches. Never silently
        // discard a history click or a new query just because an earlier request is busy.
        val requestGeneration = ++onlineSearchGeneration
        onlineSearchRequestVersion++
        val category = onlineSearchCategory
        isOnlineSearching = true
        onlineSearchStatus = "Searching YouTube Music " + category.lowercase(Locale.ROOT) + "…"
        onlineResults.clear()
        onlineBrowseResults.clear()

        Thread({
            val result = runCatching {
                when (category) {
                    "SONGS" -> {
                        val innerTubeItems = innerTubeService.searchSongs(cleanQuery, 35)
                        if (innerTubeItems.isNotEmpty()) {
                            Triple(innerTubeItems, emptyList<DesktopOnlineSearchItem>(), "YouTube Music")
                        } else {
                            Triple(youtubeService.searchSongs(cleanQuery, 35), emptyList(), "NewPipe fallback")
                        }
                    }
                    "TOP" -> {
                        val browseItems = youtubeService.searchTopBrowseItems(cleanQuery, 70)
                        Triple(browseItems.mapNotNull { it.track }, browseItems, "YouTube Music · Top results")
                    }
                    else -> {
                        val browseItems = youtubeService.searchBrowseItems(cleanQuery, category, 35)
                        Triple(browseItems.mapNotNull { it.track }, browseItems, "YouTube Music")
                    }
                }
            }
            SwingUtilities.invokeLater {
                // An older network response must not overwrite results for a newer query.
                if (requestGeneration != onlineSearchGeneration) return@invokeLater
                isOnlineSearching = false
                result.onSuccess { (tracks, browseItems, source) ->
                    onlineResults.clear()
                    onlineResults.addAll(tracks.map(::toDesktopTrack))
                    onlineBrowseResults.clear()
                    onlineBrowseResults.addAll(browseItems)
                    val count = if (category == "SONGS") tracks.size else browseItems.size
                    onlineSearchStatus = if (count == 0) {
                        "No " + category.lowercase(Locale.ROOT) + " results were found."
                    } else {
                        count.toString() + " results from " + source + "."
                    }
                }.onFailure { error ->
                    onlineSearchStatus = error.message ?: "YouTube Music search failed."
                }
            }
        }, "Quantune Windows online search").apply { isDaemon = true; start() }
    }

    fun artworkTrackForSearchResult(item: DesktopOnlineSearchItem): Track {
        val safeName = item.url.hashCode().toUInt().toString(16)
        return Track(
            file = File(onlineCacheDirectory, "search-artwork-" + safeName + ".pending"),
            title = item.title,
            artist = item.subtitle,
            thumbnailUrl = item.thumbnailUrl
        )
    }

    fun openOnlineBrowseResult(item: DesktopOnlineSearchItem) {
        val track = item.track
        if (track != null) {
            play(toDesktopTrack(track))
            return
        }
        val browseId = item.browseId?.takeIf { it.isNotBlank() }
        if (browseId != null) {
            page = DesktopPage.EXPLORE
            openExploreDestination(browseId, item.title)
            return
        }
        runCatching {
            val uri = java.net.URI(item.url)
            require(uri.scheme == "https" || uri.scheme == "http")
            if (java.awt.Desktop.isDesktopSupported()) java.awt.Desktop.getDesktop().browse(uri)
        }.onFailure { error ->
            errorMessage = error.message ?: "Could not open this YouTube Music result."
        }
    }

    fun clearOnlineSearchHistory() {
        recentOnlineSearches.clear()
        val oldCount = preferences.getInt("onlineSearchHistory.count", 0).coerceIn(0, 100)
        repeat(oldCount) { index -> preferences.remove("onlineSearchHistory." + index) }
        preferences.putInt("onlineSearchHistory.count", 0)
        runCatching { preferences.flush() }
    }

    fun openFullPlayer() {
        if (page != DesktopPage.PLAYER) pageBeforePlayer = page
        page = DesktopPage.PLAYER
    }

    fun closeFullPlayer() {
        page = pageBeforePlayer.takeIf { it != DesktopPage.PLAYER } ?: DesktopPage.EXPLORE
    }

    private fun toDesktopTrack(item: OnlineTrack): Track {
        val node = preferences.node("onlineTracks").node(item.id)
        node.put("title", item.title.take(500))
        node.put("artist", item.artist.take(500))
        node.put("album", item.album.orEmpty().take(500))
        node.put("url", item.url.take(4000))
        node.put("thumbnail", item.thumbnailUrl.orEmpty().take(4000))
        node.putLong("durationMs", item.durationMs.coerceAtLeast(0L))
        runCatching { node.flush() }
        val cached = findDownloadedFile(item.id) ?: findOnlineCache(item.id)
        return Track(
            file = cached ?: File(onlineCacheDirectory, item.id + ".pending"),
            title = item.title,
            artist = item.artist,
            album = item.album,
            durationMs = item.durationMs,
            remoteId = item.id,
            sourceUrl = item.url,
            thumbnailUrl = item.thumbnailUrl
        )
    }

    private fun findOnlineCache(id: String): File? {
        val safeId = id.filter { it.isLetterOrDigit() || it == '_' || it == '-' }
        val cutoff = System.currentTimeMillis() - 7L * 24L * 60L * 60L * 1000L
        return onlineCacheDirectory.listFiles()
            ?.firstOrNull { file ->
                file.isFile &&
                    file.name.startsWith(safeId + ".") &&
                    !file.name.endsWith(".part", ignoreCase = true) &&
                    file.length() > 16_384L &&
                    file.lastModified() >= cutoff &&
                    file.extension.lowercase(Locale.ROOT) in supportedExtensions
            }
    }

    private fun restoreOnlineTrack(id: String): Track? {
        val safeId = id.filter { it.isLetterOrDigit() || it == '_' || it == '-' }
        if (safeId.length != 11) return null
        val node = runCatching { preferences.node("onlineTracks").node(safeId) }.getOrNull() ?: return null
        val title = node.get("title", "").takeIf { it.isNotBlank() } ?: return null
        val artist = node.get("artist", "Unknown artist")
        val album = node.get("album", "").takeIf { it.isNotBlank() }
        val url = node.get("url", "")
        val thumb = node.get("thumbnail", "").takeIf { it.isNotBlank() }
        val duration = node.getLong("durationMs", 0L).coerceAtLeast(0L)
        return Track(
            file = findDownloadedFile(safeId) ?: findOnlineCache(safeId) ?: File(onlineCacheDirectory, safeId + ".pending"),
            title = title,
            artist = artist,
            album = album,
            durationMs = duration,
            remoteId = safeId,
            sourceUrl = url,
            thumbnailUrl = thumb
        )
    }

    fun updatePlaybackResolverPreference(value: String) {
        val safe = value.uppercase(Locale.ROOT).takeIf {
            it in setOf("AUTO", "ACCOUNT", "NEWPIPE", "INNERTUBE", "VISIONOS", "WEB_REMIX", "COMPATIBLE")
        } ?: "AUTO"
        playbackResolverPreference = safe
        preferences.put("playbackResolverPreference", safe)
        runCatching { preferences.flush() }
        playbackResolverStatus = if (safe == "AUTO") {
            "Auto resolver · next playback will use the adaptive Windows fallback order."
        } else {
            "Preferred resolver · " + safe + " · other routes remain available as fallback."
        }
    }

    private fun rememberSuccessfulPlaybackResolver(videoId: String) {
        val route = youtubeService.lastResolvedResolver(videoId) ?: return
        lastSuccessfulPlaybackResolver = route
        preferences.put("lastSuccessfulPlaybackResolver", route)
        runCatching { preferences.flush() }
        playbackResolverStatus = "Last successful route: " + route + ". It will be tried first next time."
    }

    private fun getAudioStreamProxy(): DesktopAudioStreamProxy? {
        audioStreamProxy?.let { return it }
        return synchronized(this) {
            audioStreamProxy ?: runCatching {
                DesktopAudioStreamProxy(
                    cacheDirectory = onlineCacheDirectory,
                    cacheEnabled = onlineAudioCacheEnabled,
                    cacheLimitBytes = onlineAudioCacheLimitBytes()
                ) { trackId, file ->
                    SwingUtilities.invokeLater {
                        val existing = currentTrack?.takeIf { it.remoteId == trackId }
                            ?: queue.firstOrNull { it.remoteId == trackId }
                            ?: library.firstOrNull { it.remoteId == trackId }
                        if (existing != null) {
                            youtubeService.onStreamCacheCompleted(file, onlineAudioCacheLimitBytes())
                            replaceTrackReferences(existing.identity, existing.copy(file = file))
                        }
                    }
                }.also { audioStreamProxy = it }
            }.getOrNull()
        }
    }

    private fun fallbackToCachedOnlineAudio(
        track: Track,
        requestId: Long,
        streamError: Throwable
    ) {
        if (activeOnlineRequestId != requestId || currentTrack?.identity != track.identity) return
        val resumeAt = positionMs
        isRemoteStreaming = false
        cancelRemoteCrossfadeImmediately()
        discardPreparedRemoteStream()
        remoteStreamPlayer.stop()
        audioStreamProxy?.closeSession(activeProxySessionId)
        activeProxySessionId = null
        isOnlineLoading = true
        playbackResolverStatus = "Direct streaming failed; switching to the Windows decoder and cache…"
        onlineSearchStatus = playbackResolverStatus

        Thread({
            val online = OnlineTrack(
                id = track.remoteId.orEmpty(),
                title = track.title,
                artist = track.artist,
                url = track.sourceUrl.orEmpty(),
                durationMs = track.durationMs,
                thumbnailUrl = track.thumbnailUrl,
                album = track.album
            )
            val result = runCatching {
                youtubeService.downloadAudio(
                    track = online,
                    cacheDirectory = onlinePlaybackCacheDirectory(),
                    resolverPreference = playbackResolverPreference,
                    preferredResolver = lastSuccessfulPlaybackResolver,
                    preferredAudioQuality = streamingAudioQuality(),
                    preferredAudioFormat = "m4a",
                    cacheLimitBytes = onlineAudioCacheLimitBytes(),
                    onResolverStatus = { message ->
                        SwingUtilities.invokeLater {
                            if (activeOnlineRequestId == requestId) {
                                playbackResolverStatus = message
                                onlineSearchStatus = message
                            }
                        }
                    }
                )
            }
            SwingUtilities.invokeLater {
                if (activeOnlineRequestId != requestId || currentTrack?.identity != track.identity) return@invokeLater
                isOnlineLoading = false
                result.onSuccess { audioFile ->
                    val updated = track.copy(file = audioFile)
                    replaceTrackReferences(track.identity, updated)
                    play(updated)
                    if (resumeAt > 0L && isPlaying) seek(resumeAt)
                    if (isPlaying) track.remoteId?.let(::rememberSuccessfulPlaybackResolver)
                    onlineSearchStatus = "Playing the cached Windows audio copy."
                }.onFailure { error ->
                    onlineSearchStatus = "Direct stream failed: " +
                        (streamError.message ?: streamError.javaClass.simpleName) +
                        ". Cache fallback failed: " + (error.message ?: error.javaClass.simpleName)
                    errorMessage = onlineSearchStatus
                    isPlaying = false
                }
            }
        }, "Quantune Windows cached playback fallback").apply { isDaemon = true; start() }
    }

    private fun downloadAndPlayOnline(track: Track) {
        val remoteId = track.remoteId ?: return
        stopAndRelease()
        val requestId = ++activeOnlineRequestId
        isOnlineLoading = true
        isPlaying = false
        onlineDownloadProgress = 0f
        onlineSearchStatus = "Resolving a direct Windows audio stream…"
        Thread({
            val online = OnlineTrack(
                id = remoteId,
                title = track.title,
                artist = track.artist,
                url = track.sourceUrl.orEmpty(),
                durationMs = track.durationMs,
                thumbnailUrl = track.thumbnailUrl,
                album = track.album
            )
            val result = runCatching {
                val resolved = youtubeService.resolveAudio(
                    track = online,
                    resolverPreference = playbackResolverPreference,
                    preferredResolver = lastSuccessfulPlaybackResolver,
                    preferredAudioQuality = audioQuality,
                    preferredAudioFormat = "m4a"
                ) { message ->
                    SwingUtilities.invokeLater {
                        if (activeOnlineRequestId == requestId) {
                            playbackResolverStatus = message
                            onlineSearchStatus = message
                        }
                    }
                }
                val route = youtubeService.lastResolvedResolver(remoteId)
                    ?: throw IllegalStateException("The resolver did not report which route succeeded.")
                val proxy = getAudioStreamProxy()
                    ?: throw IllegalStateException("The Windows loopback audio proxy could not start.")
                val source = proxy.open(online, resolved, route)
                Triple(source, route, resolved)
            }
            SwingUtilities.invokeLater {
                if (activeOnlineRequestId != requestId || currentTrack?.identity != track.identity) {
                    result.getOrNull()?.first?.let { audioStreamProxy?.closeSession(it.sessionId) }
                    return@invokeLater
                }
                result.onSuccess { (source, route, resolved) ->
                    activeProxySessionId = source.sessionId
                    onlineSearchStatus = "Opening direct audio stream…"
                    playbackResolverStatus = "Resolved with " + resolved.extractor + "."
                    val activeEngine = DesktopRemoteStreamPlayer()
                    remoteStreamPlayer = activeEngine
                    activeEngine.play(
                        streamUrl = source.url,
                        volume = volumeLevel,
                        onReady = { mediaDuration ->
                            SwingUtilities.invokeLater {
                                if (activeOnlineRequestId != requestId || currentTrack?.identity != track.identity) return@invokeLater
                                isOnlineLoading = false
                                isRemoteStreaming = true
                                durationMs = mediaDuration.takeIf { it > 0L } ?: track.durationMs
                                positionMs = 0L
                                isPlaying = true
                                rememberSuccessfulPlaybackResolver(remoteId)
                                if (visualizerEnabled) visualizerBars = List(48) { 0.02f }
                                onlineSearchStatus = "Streaming directly from YouTube Music · caching in the background."
                                val pending = pendingRoomStart
                                if (pending != null && currentTrack?.remoteId == remoteId) {
                                    pendingRoomStart = null
                                    val bounded = pending.first.coerceIn(0L, durationMs.coerceAtLeast(0L))
                                    activeEngine.seek(bounded)
                                    positionMs = bounded
                                    if (!pending.second) {
                                        remoteStreamPlayer.pause()
                                        isPlaying = false
                                    }
                                }
                                if (!applyingRoomPlayback) onRoomPlaybackChanged?.invoke(isPlaying, positionMs)
                                prepareNextRemoteTrack(track)
                            }
                        },
                        onPosition = { position, mediaDuration ->
                            SwingUtilities.invokeLater {
                                if (activeOnlineRequestId != requestId ||
                                    remoteStreamPlayer !== activeEngine ||
                                    !isRemoteStreaming
                                ) return@invokeLater
                                if (mediaDuration > 0L) durationMs = mediaDuration
                                positionMs = position.coerceIn(0L, durationMs.coerceAtLeast(0L))
                                advanceRemoteCrossfadeIfNeeded()
                            }
                        },
                        onEnd = {
                            SwingUtilities.invokeLater {
                                if (activeOnlineRequestId != requestId || remoteStreamPlayer !== activeEngine) return@invokeLater
                                val completedTrack = currentTrack ?: return@invokeLater
                                if (isPreparedRemoteFor(completedTrack) && activatePreparedRemote(crossfade = false)) return@invokeLater
                                isRemoteStreaming = false
                                isPlaying = false
                                audioStreamProxy?.closeSession(activeProxySessionId)
                                activeProxySessionId = null
                                onTrackCompleted(completedTrack)
                            }
                        },
                        onError = { error ->
                            SwingUtilities.invokeLater {
                                if (activeOnlineRequestId == requestId && remoteStreamPlayer === activeEngine) {
                                    fallbackToCachedOnlineAudio(currentTrack ?: track, requestId, error)
                                }
                            }
                        },
                        onSpectrum = { samples ->
                            if (visualizerEnabled) {
                                SwingUtilities.invokeLater {
                                    if (activeOnlineRequestId == requestId && remoteStreamPlayer === activeEngine &&
                                        currentTrack != null && visualizerEnabled
                                    ) {
                                        visualizerBars = samples
                                    }
                                }
                            }
                        }
                    )
                }.onFailure { error ->
                    fallbackToCachedOnlineAudio(track, requestId, error)
                }
            }
        }, "Quantune Windows direct online stream").apply { isDaemon = true; start() }
    }

    private fun nextOnlineCandidate(track: Track): Track? {
        if (repeatOne || queue.isEmpty()) return null
        val index = queue.indexOfFirst { it.identity == track.identity }
        if (index < 0) return null
        val nextIndex = if (shuffle && queue.size > 1) {
            queue.indices.filter { it != index }.random()
        } else index + 1
        return queue.getOrNull(nextIndex)?.takeIf {
            it.remoteId?.matches(Regex("[A-Za-z0-9_-]{11}")) == true && !it.file.isFile
        }
    }

    private fun isPreparedRemoteFor(track: Track): Boolean {
        val prepared = preparedRemoteTrack ?: return false
        if (preparedRemoteStreamPlayer?.isActive() != true || preparedRemoteForIdentity != track.identity) return false
        if (queue.none { it.identity == prepared.identity }) return false
        if (!shuffle) {
            val index = queue.indexOfFirst { it.identity == track.identity }
            return index >= 0 && queue.getOrNull(index + 1)?.identity == prepared.identity
        }
        return true
    }

    private fun discardPreparedRemoteStream() {
        remotePreloadGeneration++
        val prepared = preparedRemoteStreamPlayer
        val session = preparedRemoteSessionId
        preparedRemoteStreamPlayer = null
        preparedRemoteSessionId = null
        preparedRemoteTrack = null
        preparedRemoteForIdentity = null
        preparedRemoteDurationMs = 0L
        preparedRemoteResolver = null
        runCatching { prepared?.stop() }
        runCatching { prepared?.close() }
        audioStreamProxy?.closeSession(session)
    }

    private fun prepareNextRemoteTrack(track: Track) {
        discardPreparedRemoteStream()
        if ((!gaplessPlaybackEnabled && !crossfadeEnabled) || currentTrack?.identity != track.identity) return
        val next = nextOnlineCandidate(track) ?: return
        val generation = remotePreloadGeneration
        val remoteId = next.remoteId ?: return

        playbackPreparationExecutor.execute {
            var sessionId: String? = null
            var engine: DesktopRemoteStreamPlayer? = null
            val result = runCatching {
                val online = OnlineTrack(
                    id = remoteId,
                    title = next.title,
                    artist = next.artist,
                    url = next.sourceUrl.orEmpty(),
                    durationMs = next.durationMs,
                    thumbnailUrl = next.thumbnailUrl,
                    album = next.album
                )
                val resolved = youtubeService.resolveAudio(
                    track = online,
                    resolverPreference = playbackResolverPreference,
                    preferredResolver = lastSuccessfulPlaybackResolver,
                    preferredAudioQuality = audioQuality,
                    preferredAudioFormat = "m4a"
                ) { message ->
                    SwingUtilities.invokeLater {
                        if (remotePreloadGeneration == generation && currentTrack?.identity == track.identity) {
                            playbackResolverStatus = "Next track · " + message
                        }
                    }
                }
                val route = youtubeService.lastResolvedResolver(remoteId)
                    ?: throw IllegalStateException("The next-track resolver did not identify its route.")
                val proxy = getAudioStreamProxy()
                    ?: throw IllegalStateException("The Windows audio proxy is unavailable for next-track preloading.")
                val source = proxy.open(online, resolved, route)
                sessionId = source.sessionId
                engine = DesktopRemoteStreamPlayer()
                engine!!.play(
                    streamUrl = source.url,
                    volume = 0f,
                    onReady = { mediaDuration ->
                        SwingUtilities.invokeLater {
                            if (
                                remotePreloadGeneration != generation ||
                                currentTrack?.identity != track.identity ||
                                (!gaplessPlaybackEnabled && !crossfadeEnabled) ||
                                isRemoteStreaming.not()
                            ) {
                                runCatching { engine?.close() }
                                audioStreamProxy?.closeSession(sessionId)
                            } else {
                                preparedRemoteStreamPlayer = engine
                                preparedRemoteSessionId = sessionId
                                preparedRemoteTrack = next
                                preparedRemoteForIdentity = track.identity
                                preparedRemoteDurationMs = mediaDuration.takeIf { it > 0L } ?: next.durationMs
                                preparedRemoteResolver = route
                                playbackResolverStatus = "Next track is preloaded for a gapless transition."
                            }
                        }
                    },
                    onPosition = { position, _ ->
                        SwingUtilities.invokeLater {
                            if (currentTrack?.identity == next.identity && remoteStreamPlayer === engine) {
                                positionMs = position.coerceIn(0L, durationMs.coerceAtLeast(0L))
                            }
                        }
                    },
                    onEnd = {
                        SwingUtilities.invokeLater {
                            if (currentTrack?.identity == next.identity && remoteStreamPlayer === engine) {
                                onTrackCompleted(next)
                            }
                        }
                    },
                    onError = { error ->
                        SwingUtilities.invokeLater {
                            if (preparedRemoteStreamPlayer === engine) {
                                discardPreparedRemoteStream()
                            } else if (currentTrack?.identity == next.identity && remoteStreamPlayer === engine) {
                                fallbackToCachedOnlineAudio(next, activeOnlineRequestId, error)
                            } else {
                                runCatching { engine?.close() }
                                audioStreamProxy?.closeSession(sessionId)
                            }
                        }
                    },
                    onSpectrum = { samples ->
                        if (visualizerEnabled && currentTrack?.identity == next.identity) {
                            SwingUtilities.invokeLater {
                                if (currentTrack?.identity == next.identity && remoteStreamPlayer === engine) {
                                    visualizerBars = samples
                                }
                            }
                        }
                    },
                    autoPlay = false
                )
            }
            result.onFailure { error ->
                runCatching { engine?.close() }
                audioStreamProxy?.closeSession(sessionId)
                SwingUtilities.invokeLater {
                    if (remotePreloadGeneration == generation && currentTrack?.identity == track.identity) {
                        playbackResolverStatus = "Next-track preload unavailable; playback will continue normally."
                    }
                }
            }
        }
    }

    private fun activatePreparedRemote(crossfade: Boolean): Boolean {
        val sourceTrack = currentTrack ?: return false
        val nextTrack = preparedRemoteTrack ?: return false
        val nextPlayer = preparedRemoteStreamPlayer ?: return false
        val nextSession = preparedRemoteSessionId ?: return false
        if (preparedRemoteForIdentity != sourceTrack.identity || !isPreparedRemoteFor(sourceTrack)) {
            discardPreparedRemoteStream()
            return false
        }

        val previousPlayer = remoteStreamPlayer
        val previousSession = activeProxySessionId
        val nextDuration = preparedRemoteDurationMs.takeIf { it > 0L } ?: nextTrack.durationMs
        val nextRoute = preparedRemoteResolver
        remotePreloadGeneration++
        preparedRemoteStreamPlayer = null
        preparedRemoteSessionId = null
        preparedRemoteTrack = null
        preparedRemoteForIdentity = null
        preparedRemoteDurationMs = 0L
        preparedRemoteResolver = null

        remoteStreamPlayer = nextPlayer
        activeProxySessionId = nextSession
        currentTrack = nextTrack
        durationMs = nextDuration
        positionMs = 0L
        isRemoteStreaming = true
        isPlaying = true
        preferences.put("lastTrack", nextTrack.identity)
        addToHistory(nextTrack)
        onTrackChanged?.invoke(nextTrack)
        if (!applyingRoomPlayback) onRoomTrackChanged?.invoke(nextTrack)
        loadLyrics(nextTrack, fetchOnline = true)
        requestWaveform(nextTrack)

        if (crossfade) {
            remoteCrossfadePreviousPlayer = previousPlayer
            remoteCrossfadePreviousSessionId = previousSession
            remoteCrossfadeStartedAtMs = System.currentTimeMillis()
            remoteCrossfadeIncomingGain = 0f
            remoteCrossfadeOutgoingGain = 1f
            nextPlayer.setVolume(0f)
            previousPlayer.setVolume(volumeLevel)
            nextPlayer.resume()
            startRemoteCrossfadeTimer()
        } else {
            remoteCrossfadePreviousPlayer = null
            remoteCrossfadePreviousSessionId = null
            remoteCrossfadeIncomingGain = 1f
            remoteCrossfadeOutgoingGain = 0f
            nextPlayer.setVolume(volumeLevel)
            nextPlayer.resume()
            runCatching { previousPlayer.stop() }
            runCatching { previousPlayer.close() }
            audioStreamProxy?.closeSession(previousSession)
            prepareNextRemoteTrack(nextTrack)
        }

        nextTrack.remoteId?.let(::rememberSuccessfulPlaybackResolver)
        playbackResolverStatus = if (crossfade) {
            "Crossfading into " + nextTrack.title + "."
        } else {
            "Gapless transition · " + nextTrack.title
        }
        if (!applyingRoomPlayback) onRoomPlaybackChanged?.invoke(true, 0L)
        return true
    }

    private fun startRemoteCrossfadeTimer() {
        remoteCrossfadeTimer?.cancel()
        val duration = crossfadeDurationMs.coerceIn(1000L, 12000L)
        val nextPlayer = remoteStreamPlayer
        val previousPlayer = remoteCrossfadePreviousPlayer ?: return
        remoteCrossfadeTimer = Timer("Quantune online crossfade", true).apply {
            scheduleAtFixedRate(object : TimerTask() {
                override fun run() {
                    val elapsed = (System.currentTimeMillis() - remoteCrossfadeStartedAtMs).coerceAtLeast(0L)
                    val fraction = (elapsed.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
                    SwingUtilities.invokeLater {
                        if (remoteStreamPlayer !== nextPlayer || remoteCrossfadePreviousPlayer !== previousPlayer) return@invokeLater
                        val incomingGain = kotlin.math.sin(fraction * (Math.PI.toFloat() / 2f))
                        val outgoingGain = kotlin.math.cos(fraction * (Math.PI.toFloat() / 2f))
                        remoteCrossfadeIncomingGain = incomingGain
                        remoteCrossfadeOutgoingGain = outgoingGain
                        nextPlayer.setVolume(volumeLevel * remoteCrossfadeIncomingGain)
                        previousPlayer.setVolume(volumeLevel * remoteCrossfadeOutgoingGain)
                        if (fraction >= 1f) {
                            remoteCrossfadeTimer?.cancel()
                            remoteCrossfadeTimer = null
                            val oldSession = remoteCrossfadePreviousSessionId
                            remoteCrossfadePreviousPlayer = null
                            remoteCrossfadePreviousSessionId = null
                            remoteCrossfadeIncomingGain = 1f
                            remoteCrossfadeOutgoingGain = 0f
                            runCatching { previousPlayer.stop() }
                            runCatching { previousPlayer.close() }
                            audioStreamProxy?.closeSession(oldSession)
                            nextPlayer.setVolume(volumeLevel)
                            currentTrack?.let(::prepareNextRemoteTrack)
                        }
                    }
                }
            }, 0L, 80L)
        }
    }

    private fun cancelRemoteCrossfadeImmediately() {
        remoteCrossfadeTimer?.cancel()
        remoteCrossfadeTimer = null
        val previous = remoteCrossfadePreviousPlayer
        val session = remoteCrossfadePreviousSessionId
        remoteCrossfadePreviousPlayer = null
        remoteCrossfadePreviousSessionId = null
        remoteCrossfadeIncomingGain = 1f
        remoteCrossfadeOutgoingGain = 0f
        runCatching { previous?.stop() }
        runCatching { previous?.close() }
        audioStreamProxy?.closeSession(session)
        if (isRemoteStreaming) remoteStreamPlayer.setVolume(volumeLevel)
    }

    private fun advanceRemoteCrossfadeIfNeeded() {
        if (!crossfadeEnabled || remoteCrossfadePreviousPlayer != null) return
        val activeTrack = currentTrack ?: return
        if (!isPreparedRemoteFor(activeTrack)) return
        val remaining = (durationMs - positionMs).coerceAtLeast(0L)
        if (remaining <= crossfadeDurationMs.coerceIn(1000L, 12000L)) {
            activatePreparedRemote(crossfade = true)
        }
    }

    private fun replaceTrackReferences(identity: String, updated: Track) {
        val libraryIndex = library.indexOfFirst { it.identity == identity }
        if (libraryIndex >= 0) library[libraryIndex] = updated
        queue.indices.filter { queue[it].identity == identity }.forEach { index -> queue[index] = updated }
        if (currentTrack?.identity == identity) currentTrack = updated
        persistTracks("queue", queue)
    }

    fun removeFromQueue(track: Track) {
        if (isRoomGuest) return
        queue.removeAll { it.identity == track.identity }
        if (currentTrack?.identity == track.identity) {
            activeOnlineRequestId++
            isOnlineLoading = false
            stopAndRelease()
            currentTrack = null
            lyrics.clear()
            preferences.remove("lastTrack")
        }
        persistTracks("queue", queue)
        if (!applyingRoomPlayback) onRoomQueueChanged?.invoke()
    }

    fun clearQueue() {
        if (isRoomGuest) return
        activeOnlineRequestId++
        isOnlineLoading = false
        stopAndRelease()
        queue.clear()
        currentTrack = null
        lyrics.clear()
        lyricsStatus = "Queue cleared."
        isLyricsLoading = false
        preferences.remove("lastTrack")
        persistTracks("queue", emptyList())
        if (!applyingRoomPlayback) onRoomQueueChanged?.invoke()
    }

    fun moveTrack(index: Int, offset: Int) {
        if (isRoomGuest) return
        val target = index + offset
        if (index !in queue.indices || target !in queue.indices) return
        val item = queue.removeAt(index)
        queue.add(target, item)
        persistTracks("queue", queue)
        if (!applyingRoomPlayback) onRoomQueueChanged?.invoke()
    }

    fun removeFromLibrary(track: Track) {
        library.removeAll { it.identity == track.identity }
        likedPaths.removeAll { it == track.identity }
        dislikedPaths.removeAll { it == track.identity }
        queue.removeAll { it.identity == track.identity }
        playlists.indices.forEach { index ->
            val playlist = playlists[index]
            playlists[index] = playlist.copy(trackPaths = playlist.trackPaths.filterNot { it == track.identity })
        }
        if (currentTrack?.identity == track.identity) {
            stopAndRelease()
            currentTrack = null
            lyrics.clear()
            lyricsStatus = "Track removed from library."
            preferences.remove("lastTrack")
        }
        persistAll()
    }

    fun play(track: Track) {
        if (isRoomGuest && !applyingRoomPlayback) {
            errorMessage = "The room host controls track changes and the shared queue."
            return
        }
        val sameTrack = currentTrack?.identity == track.identity
        if (!sameTrack) {
            activeOnlineRequestId++
            isOnlineLoading = false
        }
        if (queue.none { it.identity == track.identity }) {
            queue.clear()
            if (track.remoteId != null) {
                val resultIndex = onlineResults.indexOfFirst { it.identity == track.identity }
                if (resultIndex >= 0) queue.addAll(onlineResults.drop(resultIndex))
                else queue.add(track)
            } else {
                val libraryIndex = library.indexOfFirst { it.identity == track.identity }
                if (libraryIndex >= 0) queue.addAll(library.drop(libraryIndex)) else queue.add(track)
            }
            persistTracks("queue", queue)
            if (!applyingRoomPlayback) onRoomQueueChanged?.invoke()
        }

        currentTrack = track
        preferences.put("lastTrack", track.identity)
        if (!sameTrack) {
            lyricsTranslationGeneration++
            translatedLyrics.clear()
            translatedLyricsTrackIdentity = null
            translatedLyricsSourceHash = null
            showTranslatedLyrics = false
            isLyricsTranslating = false
            lyricsTranslationStatus = "AI translation is ready when lyrics are loaded."
            addToHistory(track)
            onTrackChanged?.invoke(track)
            if (!applyingRoomPlayback) onRoomTrackChanged?.invoke(track)
            refreshDynamicAlbumAccent(track)
            loadLyrics(track, fetchOnline = true)
            requestWaveform(track)
        }

        if (track.remoteId != null && !track.file.isFile) {
            if (isRemoteStreaming && sameTrack) {
                remoteStreamPlayer.resume()
                isPlaying = true
                if (!applyingRoomPlayback) onRoomPlaybackChanged?.invoke(true, positionMs)
                return
            }
            if (isOnlineLoading && sameTrack) return
            downloadAndPlayOnline(track)
            return
        }

        if (sameTrack && clip != null) {
            val active = clip ?: return
            if (active.microsecondPosition >= active.microsecondLength && active.microsecondLength > 0L) {
                active.microsecondPosition = 0L
            }
            active.start()
            runCatching { crossfadeOutgoingClip?.start() }
            isPlaying = true
            if (!applyingRoomPlayback) onRoomPlaybackChanged?.invoke(true, positionMs)
            return
        }

        stopAndRelease()
        try {
            val openedClip = createClipForTrack(track)
            clip = openedClip
            completionHandled = AtomicBoolean(false)
            attachCompletionListener(openedClip, track)
            durationMs = openedClip.microsecondLength / 1000L
            positionMs = 0L
            applyVolume()
            openedClip.start()
            isPlaying = true
            val pendingRoom = pendingRoomStart
            if (pendingRoom != null && currentTrack?.remoteId == track.remoteId && track.remoteId != null) {
                pendingRoomStart = null
                val bounded = pendingRoom.first.coerceIn(0L, durationMs)
                openedClip.microsecondPosition = bounded * 1000L
                positionMs = bounded
                if (pendingRoom.second) {
                    if (!openedClip.isRunning) openedClip.start()
                    isPlaying = true
                } else {
                    openedClip.stop()
                    isPlaying = false
                }
            } else if (!applyingRoomPlayback) {
                onRoomPlaybackChanged?.invoke(true, positionMs)
            }
            startProgressTimer(openedClip)
            prepareNextLocalTrack(track)
        } catch (error: Exception) {
            stopAndRelease()
            isPlaying = false
            errorMessage = "Quantune could not play " + track.file.name + ". " +
                (error.message ?: error.javaClass.simpleName) +
                "\n\nThis build supports MP3, WAV, AIFF, AU, FLAC, AAC/M4A, Ogg Vorbis and APE where a compatible Java Sound decoder is available."
        }
    }

    fun updateSleepTimerMode(mode: String) {
        val normalized = mode.uppercase(Locale.ROOT).takeIf {
            it in setOf("OFF", "END_OF_SONG", "END_OF_QUEUE", "CUSTOM")
        } ?: "OFF"
        sleepTimerMode = normalized
        if (normalized != "CUSTOM") {
            sleepTimerFuture?.cancel(false)
            sleepTimerFuture = null
            sleepTimerEndTime = 0L
        }
    }

    fun startCustomSleepTimer(minutes: Int) {
        val boundedMinutes = minutes.coerceIn(1, 300)
        sleepTimerFuture?.cancel(false)
        val endAt = System.currentTimeMillis() + boundedMinutes * 60_000L
        sleepTimerMode = "CUSTOM"
        sleepTimerEndTime = endAt
        sleepTimerFuture = downloadScheduleExecutor.schedule({
            SwingUtilities.invokeLater {
                if (sleepTimerMode == "CUSTOM" && sleepTimerEndTime == endAt) {
                    pauseForSleepTimer()
                    updateSleepTimerMode("OFF")
                }
            }
        }, boundedMinutes.toLong(), TimeUnit.MINUTES)
    }

    private fun pauseForSleepTimer() {
        if (isRemoteStreaming) {
            remoteStreamPlayer.pause()
            remoteCrossfadePreviousPlayer?.pause()
        } else {
            runCatching { clip?.stop() }
        }
        isPlaying = false
        if (!applyingRoomPlayback) onRoomPlaybackChanged?.invoke(false, positionMs)
    }

    private fun nextAutoplayRecommendation(current: Track): Track? {
        val recentlyPlayed = historyPaths.toHashSet()
        val currentId = current.identity
        val candidate = exploreSections.asSequence()
            .flatMap { it.tracks.asSequence() }
            .distinctBy { it.id }
            .firstOrNull { item ->
                val identity = "youtube:" + item.id
                identity != currentId && identity !in recentlyPlayed
            }
            ?: exploreSections.asSequence().flatMap { it.tracks.asSequence() }
                .firstOrNull { it.id != current.remoteId }
        return candidate?.let(::toDesktopTrack)
    }

    fun togglePlayPause() {
        if (isOnlineLoading) return
        if (isRemoteStreaming) {
            if (isPlaying) {
                remoteStreamPlayer.pause()
                remoteCrossfadePreviousPlayer?.pause()
                isPlaying = false
            } else {
                remoteStreamPlayer.resume()
                remoteCrossfadePreviousPlayer?.resume()
                isPlaying = true
            }
            if (!applyingRoomPlayback) onRoomPlaybackChanged?.invoke(isPlaying, positionMs)
            return
        }
        val active = clip
        if (active == null) {
            currentTrack?.let(::play)
            return
        }
        if (active.isRunning) {
            active.stop()
            runCatching { crossfadeOutgoingClip?.stop() }
            isPlaying = false
            if (!applyingRoomPlayback) onRoomPlaybackChanged?.invoke(false, positionMs)
        } else {
            if (active.microsecondLength > 0L && active.microsecondPosition >= active.microsecondLength) {
                active.microsecondPosition = 0L
            }
            active.start()
            isPlaying = true
            if (!applyingRoomPlayback) onRoomPlaybackChanged?.invoke(true, positionMs)
        }
    }

    fun next() {
        if (isRoomGuest) return
        val current = currentTrack ?: return
        if (queue.isEmpty()) return
        if (isRemoteStreaming && isPreparedRemoteFor(current) && activatePreparedRemote(crossfade = false)) return
        if (isPreparedFor(current) && activatePreparedClip(crossfade = false)) return
        val index = queue.indexOfFirst { it.identity == current.identity }
        val nextIndex = if (shuffle && queue.size > 1) queue.indices.filter { it != index }.random() else index + 1
        when {
            nextIndex in queue.indices -> play(queue[nextIndex])
            repeatOne -> play(current)
            else -> { isPlaying = false; positionMs = durationMs }
        }
    }


    private fun createClipForTrack(track: Track, forPreload: Boolean = false): Clip {
        val source = AudioSystem.getAudioInputStream(track.file)
        val originalFormat = source.format
        val pcmStream = if (
            originalFormat.encoding == AudioFormat.Encoding.PCM_SIGNED &&
            originalFormat.sampleSizeInBits == 16 &&
            !originalFormat.isBigEndian
        ) {
            source
        } else {
            val rate = originalFormat.sampleRate.takeIf { it.isFinite() && it > 0f } ?: 44100f
            val channels = originalFormat.channels.coerceIn(1, 2)
            val target = AudioFormat(AudioFormat.Encoding.PCM_SIGNED, rate, 16, channels, channels * 2, rate, false)
            if (!AudioSystem.isConversionSupported(target, originalFormat)) {
                source.close()
                throw UnsupportedAudioFileException("No PCM decoder is available for this audio format.")
            }
            AudioSystem.getAudioInputStream(target, source)
        }

        try {
            if (forPreload) {
                val frameLength = pcmStream.frameLength
                val frameSize = pcmStream.format.frameSize.coerceAtLeast(1)
                val estimatedFrames = if (frameLength > 0L) frameLength else {
                    val rate = pcmStream.format.sampleRate.takeIf { it.isFinite() && it > 0f } ?: 44100f
                    (rate * (track.durationMs.coerceAtLeast(0L) / 1000.0)).toLong()
                }
                if (estimatedFrames <= 0L) {
                    throw IllegalStateException("Track duration is unavailable for safe preloading.")
                }
                val estimatedBytes = estimatedFrames * frameSize.toLong()
                if (estimatedBytes > MAX_PRELOAD_PCM_BYTES) {
                    throw IllegalStateException("Track is too large for safe preloading.")
                }
            }

            val openedClip = AudioSystem.getClip()
            var filteredStream: AudioInputStream? = null
            try {
                val streamToOpen = if (
                    equalizerEnabled &&
                    equalizerBands.any { kotlin.math.abs(it) >= 0.01f }
                ) {
                    val pcmBytes = pcmStream.readBytes()
                    DesktopEqualizer.applyInPlace(pcmBytes, pcmStream.format, equalizerBands.toList())
                    val frameSize = pcmStream.format.frameSize.coerceAtLeast(1)
                    AudioInputStream(
                        ByteArrayInputStream(pcmBytes),
                        pcmStream.format,
                        (pcmBytes.size / frameSize).toLong()
                    ).also { filteredStream = it }
                } else pcmStream
                openedClip.open(streamToOpen)
                return openedClip
            } catch (error: Throwable) {
                runCatching { openedClip.close() }
                throw error
            } finally {
                runCatching { filteredStream?.close() }
            }
        } finally {
            runCatching { pcmStream.close() }
            if (pcmStream !== source) runCatching { source.close() }
        }
    }

    private fun attachCompletionListener(activeClip: Clip, track: Track) {
        val handled = AtomicBoolean(false)
        activeClip.addLineListener { event ->
            if (
                event.type == LineEvent.Type.STOP &&
                activeClip.microsecondLength > 0L &&
                activeClip.microsecondPosition >= activeClip.microsecondLength - 90_000L &&
                handled.compareAndSet(false, true)
            ) {
                SwingUtilities.invokeLater {
                    if (clip === activeClip) {
                        if (isPreparedFor(track) && activatePreparedClip(crossfade = false)) {
                            return@invokeLater
                        }
                        onTrackCompleted(track)
                    }
                }
            }
        }
    }

    private fun nextLocalCandidate(track: Track): Track? {
        if (repeatOne || queue.isEmpty()) return null
        val index = queue.indexOfFirst { it.identity == track.identity }
        if (index < 0) return null
        val nextIndex = if (shuffle && queue.size > 1) {
            queue.indices.filter { it != index }.random()
        } else index + 1
        return queue.getOrNull(nextIndex)?.takeIf { it.file.isFile }
    }

    private fun isPreparedFor(track: Track): Boolean {
        val prepared = preparedTrack ?: return false
        if (preparedClip == null || preparedForIdentity != track.identity) return false
        if (queue.none { it.identity == prepared.identity }) return false
        if (!shuffle) {
            val index = queue.indexOfFirst { it.identity == track.identity }
            return index >= 0 && queue.getOrNull(index + 1)?.identity == prepared.identity
        }
        return true
    }

    private fun discardPreparedClip() {
        val old = preparedClip
        preparedClip = null
        preparedTrack = null
        preparedForIdentity = null
        runCatching { old?.stop() }
        runCatching { old?.close() }
    }

    private fun cancelPlaybackPreparation() {
        preloadGeneration++
        discardPreparedClip()
    }

    private fun prepareNextLocalTrack(track: Track) {
        val generation = ++preloadGeneration
        discardPreparedClip()
        if ((!gaplessPlaybackEnabled && !crossfadeEnabled) || track.identity != currentTrack?.identity) return
        val next = nextLocalCandidate(track) ?: return
        playbackPreparationExecutor.execute {
            val prepared = runCatching { createClipForTrack(next, forPreload = true) }.getOrNull() ?: return@execute
            SwingUtilities.invokeLater {
                if (
                    generation != preloadGeneration ||
                    currentTrack?.identity != track.identity ||
                    (!gaplessPlaybackEnabled && !crossfadeEnabled) ||
                    isRemoteStreaming
                ) {
                    runCatching { prepared.close() }
                } else {
                    discardPreparedClip()
                    preparedClip = prepared
                    preparedTrack = next
                    preparedForIdentity = track.identity
                }
            }
        }
    }

    private fun activatePreparedClip(crossfade: Boolean): Boolean {
        val sourceTrack = currentTrack ?: return false
        val next = preparedClip ?: return false
        val nextTrack = preparedTrack ?: return false
        if (preparedForIdentity != sourceTrack.identity || !isPreparedFor(sourceTrack)) {
            discardPreparedClip()
            return false
        }

        preparedClip = null
        preparedTrack = null
        preparedForIdentity = null
        preloadGeneration++

        val previousClip = clip
        val alreadyFading = crossfadeOutgoingClip
        if (alreadyFading != null) {
            runCatching { alreadyFading.stop() }
            runCatching { alreadyFading.close() }
        }

        clip = next
        completionHandled = AtomicBoolean(false)
        attachCompletionListener(next, nextTrack)
        durationMs = next.microsecondLength / 1000L
        positionMs = 0L
        crossfadeOutgoingClip = if (crossfade) previousClip else null
        crossfadeIncomingGain = if (crossfade) 0f else 1f
        crossfadeOutgoingGain = if (crossfade) 1f else 0f

        if (!crossfade) {
            runCatching { previousClip?.stop() }
            runCatching { previousClip?.close() }
        }

        applyVolume()
        next.start()
        isPlaying = true
        currentTrack = nextTrack
        preferences.put("lastTrack", nextTrack.identity)
        addToHistory(nextTrack)
        onTrackChanged?.invoke(nextTrack)
        if (!applyingRoomPlayback) onRoomTrackChanged?.invoke(nextTrack)
        loadLyrics(nextTrack, fetchOnline = true)
        requestWaveform(nextTrack)
        applyVolume()
        startProgressTimer(next)

        if (crossfade) {
            if (!applyingRoomPlayback) onRoomPlaybackChanged?.invoke(true, 0L)
        } else {
            prepareNextLocalTrack(nextTrack)
            if (!applyingRoomPlayback) onRoomPlaybackChanged?.invoke(true, 0L)
        }
        return true
    }

    private fun advanceCrossfadeIfNeeded(activeClip: Clip) {
        if (!isPlaying) return
        val outgoing = crossfadeOutgoingClip
        if (outgoing != null) {
            val duration = crossfadeDurationMs.coerceIn(1000L, 12000L)
            val elapsed = (activeClip.microsecondPosition / 1000L).coerceAtLeast(0L)
            val fraction = (elapsed.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
            crossfadeIncomingGain = kotlin.math.sin(fraction * (Math.PI.toFloat() / 2f))
            crossfadeOutgoingGain = kotlin.math.cos(fraction * (Math.PI.toFloat() / 2f))
            applyVolume()
            if (fraction >= 1f) {
                runCatching { outgoing.stop() }
                runCatching { outgoing.close() }
                crossfadeOutgoingClip = null
                crossfadeIncomingGain = 1f
                crossfadeOutgoingGain = 0f
                applyVolume()
                currentTrack?.let(::prepareNextLocalTrack)
            }
            return
        }

        if (!crossfadeEnabled || !isPreparedFor(currentTrack ?: return)) return
        val remaining = (durationMs - activeClip.microsecondPosition / 1000L).coerceAtLeast(0L)
        if (remaining <= crossfadeDurationMs.coerceIn(1000L, 12000L)) {
            activatePreparedClip(crossfade = true)
        }
    }

    private fun cancelCrossfadeImmediately() {
        val outgoing = crossfadeOutgoingClip
        crossfadeOutgoingClip = null
        crossfadeIncomingGain = 1f
        crossfadeOutgoingGain = 0f
        runCatching { outgoing?.stop() }
        runCatching { outgoing?.close() }
        applyVolume()
    }

    private fun requestWaveform(track: Track) {
        val generation = ++waveformGeneration
        if (!visualizerEnabled || !track.file.isFile) {
            visualizerBars = List(48) { 0f }
            return
        }
        waveformExecutor.execute {
            val samples = runCatching { DesktopWaveformAnalyzer.analyze(track.file, 48) }.getOrDefault(emptyList())
            SwingUtilities.invokeLater {
                if (
                    generation == waveformGeneration &&
                    visualizerEnabled &&
                    currentTrack?.identity == track.identity
                ) {
                    visualizerBars = samples
                }
            }
        }
    }

    companion object {
        private const val MAX_PRELOAD_PCM_BYTES = 96L * 1024L * 1024L
    }


    fun previous() {
        if (isRoomGuest) return
        val active = clip
        if ((active != null && active.microsecondPosition > 3_000_000L) ||
            (isRemoteStreaming && positionMs > 3_000L)
        ) {
            seek(0L)
            return
        }
        val current = currentTrack ?: return
        val index = queue.indexOfFirst { it.identity == current.identity }
        if (index - 1 in queue.indices) play(queue[index - 1]) else seek(0L)
    }

    fun seek(targetMs: Long) {
        if (isRoomGuest && !applyingRoomPlayback) return
        val bounded = targetMs.coerceIn(0L, durationMs.coerceAtLeast(0L))
        if (isRemoteStreaming) {
            cancelCrossfadeImmediately()
            cancelRemoteCrossfadeImmediately()
            discardPreparedRemoteStream()
            remoteStreamPlayer.seek(bounded)
            positionMs = bounded
            if (!applyingRoomPlayback) onRoomSeek?.invoke(bounded)
            return
        }
        val active = clip ?: return
        active.microsecondPosition = bounded * 1000L
        positionMs = bounded
        if (!applyingRoomPlayback) onRoomSeek?.invoke(bounded)
    }

    fun updateVolume(value: Float) {
        volumeLevel = value.coerceIn(0f, 1f)
        applyVolume()
    }

    fun toSharedRoomTrack(track: Track, includeLocalFiles: Boolean = false): DesktopSharedTrack? {
        val remoteId = track.remoteId?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{11}")) }
        if (remoteId != null) {
            return DesktopSharedTrack(
                id = remoteId,
                title = track.title,
                artist = track.artist,
                album = track.album.orEmpty(),
                durationMs = track.durationMs,
                thumbnail = track.thumbnailUrl.orEmpty()
            )
        }
        if (!includeLocalFiles || !track.file.isFile) return null
        val sharedFile = runCatching { localRoomFileServer.share(track.file) }.getOrElse {
            errorMessage = it.message ?: "This local file could not be shared over the network."
            return null
        }
        return DesktopSharedTrack(
            id = "local-file:" + sharedFile.id,
            title = track.title,
            artist = track.artist,
            album = track.album.orEmpty(),
            durationMs = track.durationMs,
            thumbnail = track.thumbnailUrl.orEmpty(),
            localFileUrl = sharedFile.url,
            localFileName = sharedFile.fileName
        )
    }

    fun upcomingArtworkTracks(): List<Track> {
        val current = currentTrack ?: return queue.take(4)
        val index = queue.indexOfFirst { it.identity == current.identity }
        if (index < 0) return queue.take(4)
        val priority = buildList {
            queue.getOrNull(index + 1)?.let(::add)
            queue.getOrNull(index + 2)?.let(::add)
            if (index > 0) queue[index - 1].let(::add)
            add(current)
        }
        return priority.distinctBy { it.identity }
    }

    fun upcomingSharedRoomQueue(includeLocalFiles: Boolean = false): List<DesktopSharedTrack> {
        val current = currentTrack ?: return emptyList()
        val index = queue.indexOfFirst { it.identity == current.identity }
        if (index < 0) return emptyList()
        return queue.drop(index + 1).mapNotNull { toSharedRoomTrack(it, includeLocalFiles) }
    }

    fun shareCurrentRoomPlayback(room: DesktopListenTogetherClient) {
        if (room.role != "HOST") return
        val current = currentTrack?.let { toSharedRoomTrack(it, includeLocalFiles = room.isLocalRoom) }
        if (current == null) {
            errorMessage = "The current track could not be shared. Check that the local file is readable."
            return
        }
        room.sendTrackChange(
            current,
            positionMs,
            upcomingSharedRoomQueue(includeLocalFiles = room.isLocalRoom)
        )
        room.sendHostPlayback(isPlaying, current, positionMs)
    }

    fun setLocalRoomExpectedHostAddress(address: String?) {
        localRoomExpectedHostAddress = address?.trim()?.takeIf { it.isNotBlank() }
    }

    fun applyRemoteRoomPlayback(state: DesktopRemotePlaybackState) {
        if (state.sequence <= lastAppliedRoomSequence || state.track == null) return
        lastAppliedRoomSequence = state.sequence
        val allShared = (listOf(state.track) + state.queue).distinctBy { it.id }
        val localFiles = allShared.filter { !it.localFileUrl.isNullOrBlank() }

        if (localFiles.isNotEmpty()) {
            localRoomTransferExecutor.execute {
                val resolved = mutableMapOf<String, Track>()
                val failures = mutableListOf<String>()
                localFiles.forEach { shared ->
                    runCatching {
                        val downloaded = localRoomFileServer.download(shared, localRoomExpectedHostAddress)
                        Track(
                            file = downloaded,
                            title = shared.title.ifBlank { downloaded.nameWithoutExtension },
                            artist = shared.artist.ifBlank { "Unknown artist" },
                            album = shared.album.takeIf { it.isNotBlank() },
                            durationMs = shared.durationMs,
                            thumbnailUrl = shared.thumbnail.takeIf { it.isNotBlank() }
                        )
                    }.onSuccess { resolved[shared.id] = it }
                        .onFailure { failures += shared.title + ": " + (it.message ?: "download failed") }
                }
                SwingUtilities.invokeLater {
                    if (state.sequence != lastAppliedRoomSequence) return@invokeLater
                    val currentShared = state.track ?: return@invokeLater
                    val currentTrack = if (!currentShared.localFileUrl.isNullOrBlank()) {
                        resolved[currentShared.id]
                    } else if (currentShared.id.matches(Regex("[A-Za-z0-9_-]{11}"))) {
                        toDesktopRemoteTrack(currentShared)
                    } else null
                    if (currentTrack == null) {
                        errorMessage = failures.firstOrNull()
                            ?: "The shared local audio file could not be received."
                        return@invokeLater
                    }
                    val sharedQueue = state.queue.mapNotNull { item ->
                        when {
                            !item.localFileUrl.isNullOrBlank() -> resolved[item.id]
                            item.id.matches(Regex("[A-Za-z0-9_-]{11}")) -> toDesktopRemoteTrack(item)
                            else -> null
                        }
                    }
                    applyRemoteRoomTracks(state, currentTrack, sharedQueue)
                    if (failures.isNotEmpty()) {
                        errorMessage = "Some local queue files could not be received: " + failures.take(3).joinToString("; ")
                    }
                }
            }
            return
        }

        if (!state.track.id.matches(Regex("[A-Za-z0-9_-]{11}"))) {
            errorMessage = "The shared track is not a supported YouTube Music track."
            return
        }
        val track = toDesktopRemoteTrack(state.track)
        val sharedQueue = state.queue.filter { it.id.matches(Regex("[A-Za-z0-9_-]{11}")) }
            .map(::toDesktopRemoteTrack)
        applyRemoteRoomTracks(state, track, sharedQueue)
    }

    private fun applyRemoteRoomTracks(
        state: DesktopRemotePlaybackState,
        track: Track,
        sharedQueue: List<Track>
    ) {
        applyingRoomPlayback = true
        try {
            queue.clear()
            queue.add(track)
            sharedQueue.filterNot { it.identity == track.identity }.forEach { queue.add(it) }
            persistTracks("queue", queue)

            val current = currentTrack
            if (current?.identity != track.identity || (clip == null && !isRemoteStreaming)) {
                pendingRoomStart = state.positionMs to state.isPlaying
                play(track)
            } else {
                seek(state.positionMs)
                val active = clip
                if (active != null) {
                    if (state.isPlaying) {
                        if (!active.isRunning) active.start()
                        isPlaying = true
                    } else {
                        if (active.isRunning) active.stop()
                        isPlaying = false
                    }
                }
            }
        } finally {
            applyingRoomPlayback = false
        }
    }

    private fun toDesktopRemoteTrack(shared: DesktopSharedTrack): Track {
        val online = OnlineTrack(
            id = shared.id,
            title = shared.title,
            artist = shared.artist,
            url = "https://www.youtube.com/watch?v=" + shared.id,
            durationMs = shared.durationMs,
            thumbnailUrl = shared.thumbnail.takeIf { it.isNotBlank() }
        )
        return toDesktopTrack(online).copy(
            album = shared.album.takeIf { it.isNotBlank() }
        )
    }

    fun isInLibrary(track: Track): Boolean = library.any { it.identity == track.identity }

    fun addOnlineToLibrary(track: Track) {
        if (track.remoteId == null) return
        if (library.none { it.identity == track.identity }) {
            library.add(track)
            persistTracks("library", library)
        }
    }

    fun onlineCacheSizeBytes(): Long =
        onlineCacheDirectory.listFiles()
            ?.asSequence()
            ?.filter { it.isFile && !it.name.endsWith(".part", ignoreCase = true) }
            ?.sumOf { it.length() } ?: 0L

    fun onlineCachedTracks(): List<Track> {
        val ids = onlineCacheDirectory.listFiles()
            ?.asSequence()
            ?.filter { file ->
                file.isFile &&
                    !file.name.endsWith(".part", ignoreCase = true) &&
                    file.length() > 16_384L &&
                    file.extension.lowercase(Locale.ROOT) in supportedExtensions
            }
            ?.map { it.name.substringBefore('.') }
            ?.filter { it.matches(Regex("[A-Za-z0-9_-]{11}")) }
            ?.distinct()
            ?.toList()
            .orEmpty()
        return ids.mapNotNull { id ->
            val cached = findOnlineCache(id) ?: return@mapNotNull null
            restoreOnlineTrack(id)?.copy(file = cached)
        }.sortedByDescending { it.file.lastModified() }
    }

    fun removeOnlineCacheTrack(track: Track) {
        val id = track.remoteId?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{11}")) } ?: return
        val cache = findOnlineCache(id) ?: return
        val active = currentTrack
        if (active?.remoteId == id && active.file.parentFile?.canonicalFile == onlineCacheDirectory.canonicalFile) {
            stopAndRelease()
            val placeholder = active.copy(file = File(onlineCacheDirectory, id + ".pending"))
            replaceTrackReferences(active.identity, placeholder)
            currentTrack = placeholder
            preferences.put("lastTrack", placeholder.identity)
        }
        onlineCacheDirectory.listFiles()
            ?.filter { it.isFile && it.name.startsWith(id + ".") }
            ?.forEach { runCatching { it.delete() } }
        onlineSearchStatus = "Removed cached audio for " + track.title + "."
    }

    fun onlineCacheFileFor(track: Track): File? =
        track.remoteId?.let(::findOnlineCache)


    private fun findDownloadedFile(id: String): File? {
        val safeId = id.filter { it.isLetterOrDigit() || it == '_' || it == '-' }
        if (safeId.length != 11) return null
        return downloadsDirectory.walkTopDown()
            .filter { file ->
                file.isFile &&
                    file.name.startsWith(safeId + ".") &&
                    !file.name.endsWith(".part", ignoreCase = true) &&
                    file.length() > 16_384L &&
                    file.extension.lowercase(Locale.ROOT) in supportedExtensions
            }
            .maxByOrNull { it.lastModified() }
    }

    fun isDownloaded(track: Track): Boolean =
        track.remoteId != null && downloadedTracks.any { it.remoteId == track.remoteId } &&
            findDownloadedFile(track.remoteId) != null

    fun isDownloading(track: Track): Boolean =
        track.remoteId?.let { it in downloadingTrackIds } == true

    fun downloadProgressFor(track: Track): Float =
        track.remoteId?.let { downloadProgress[it] ?: 0f } ?: 0f

    private fun pendingDownloadNode(id: String) = preferences.node("pendingDownloads").node(id)

    private fun pendingDownloadQueuedAt(track: Track): Long =
        track.remoteId?.let { id ->
            runCatching { pendingDownloadNode(id).getLong("queuedAt", 0L) }.getOrDefault(0L)
        } ?: 0L

    private fun pendingDownloadScheduledAt(track: Track): Long =
        track.remoteId?.let { id ->
            runCatching { pendingDownloadNode(id).getLong("scheduledAt", 0L) }.getOrDefault(0L)
        } ?: 0L

    fun isDownloadScheduled(track: Track): Boolean =
        pendingDownloadScheduledAt(track) > System.currentTimeMillis()

    fun scheduleDownload(track: Track, delayMinutes: Long) {
        val id = track.remoteId?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{11}")) } ?: run {
            errorMessage = "Only YouTube Music tracks can be scheduled for offline download."
            return
        }
        if (isDownloaded(track)) {
            downloadStatusMessage = "This track is already available offline."
            return
        }
        if (delayMinutes !in 1L..(7L * 24L * 60L)) {
            errorMessage = "Choose a schedule within the next seven days."
            return
        }
        persistPendingDownload(track)
        runCatching {
            val node = pendingDownloadNode(id)
            node.putLong("scheduledAt", System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(delayMinutes))
            node.flush()
            preferences.flush()
        }.onFailure { error ->
            errorMessage = "Could not save the download schedule: " + (error.message ?: error.javaClass.simpleName)
            return
        }
        downloadStatusMessage = "Scheduled offline download for " + track.title + "."
    }

    private fun restorePendingDownloads() {
        runCatching {
            val root = preferences.node("pendingDownloads")
            root.childrenNames().take(500).forEach { id ->
                if (!id.matches(Regex("[A-Za-z0-9_-]{11}"))) return@forEach
                val node = root.node(id)
                val title = node.get("title", "").take(500)
                if (title.isBlank()) {
                    runCatching { node.removeNode() }
                    return@forEach
                }
                val completedFile = findDownloadedFile(id)
                val track = Track(
                    file = completedFile ?: findOnlineCache(id) ?: File(onlineCacheDirectory, id + ".pending"),
                    title = title,
                    artist = node.get("artist", "Unknown artist").take(500),
                    album = node.get("album", "").take(500).takeIf { it.isNotBlank() },
                    durationMs = node.getLong("durationMs", 0L).coerceAtLeast(0L),
                    remoteId = id,
                    sourceUrl = node.get("url", "").take(4000),
                    thumbnailUrl = node.get("thumbnail", "").take(4000).takeIf { it.isNotBlank() }
                )
                if (completedFile != null) {
                    if (downloadedTracks.none { it.remoteId == id }) downloadedTracks.add(track)
                    if (library.none { it.identity == track.identity }) library.add(track)
                    runCatching { node.removeNode() }
                } else {
                    val destination = node.get("destinationDirectory", "").takeIf { it.isNotBlank() }?.let(::File)
                    if (destination != null && runCatching {
                            destination.canonicalPath.startsWith(downloadsDirectory.canonicalPath + File.separator) ||
                                destination.canonicalFile == downloadsDirectory.canonicalFile
                        }.getOrDefault(false)
                    ) pendingDownloadDirectories[id] = destination
                    if (pendingDownloadTracks.none { it.remoteId == id }) pendingDownloadTracks.add(track)
                }
            }
            root.flush()
        }
    }

    private fun persistPendingDownload(track: Track, destinationDirectory: File = downloadsDirectory) {
        val id = track.remoteId?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{11}")) } ?: return
        runCatching {
            val node = preferences.node("pendingDownloads").node(id)
            node.put("destinationDirectory", destinationDirectory.absolutePath.take(7000))
            node.put("title", track.title.take(500))
            node.put("artist", track.artist.take(500))
            node.put("album", track.album.orEmpty().take(500))
            node.put("url", track.sourceUrl.orEmpty().take(4000))
            node.put("thumbnail", track.thumbnailUrl.orEmpty().take(4000))
            node.putLong("durationMs", track.durationMs.coerceAtLeast(0L))
            if (node.getLong("queuedAt", 0L) <= 0L) node.putLong("queuedAt", System.currentTimeMillis())
            node.flush()
            preferences.flush()
        }
        if (pendingDownloadTracks.none { it.remoteId == id }) pendingDownloadTracks.add(track)
    }

    private fun clearPendingDownload(id: String) {
        pendingDownloadDirectories.remove(id)
        runCatching {
            val root = preferences.node("pendingDownloads")
            if (root.nodeExists(id)) root.node(id).removeNode()
            root.flush()
            preferences.flush()
        }
        pendingDownloadTracks.removeAll { it.remoteId == id }
    }

    private fun createDownloadCollectionFolder(name: String): File? {
        if (!downloadsDirectory.exists() && !downloadsDirectory.mkdirs()) return null
        val safeName = name.trim()
            .replace(Regex("[^a-zA-Z0-9._ \\(\\)\\[\\]-]"), "_")
            .trim()
            .trimEnd('.', ' ')
            .take(80)
            .ifBlank { "Downloaded collection" }
        var candidate = File(downloadsDirectory, safeName)
        var suffix = 2
        while (candidate.exists()) {
            candidate = File(downloadsDirectory, "$safeName ($suffix)")
            suffix++
        }
        return candidate.takeIf { it.mkdirs() }
    }

    /**
     * Saves an entire online album/playlist into one folder under the normal Downloads folder
     * and creates a persistent Library playlist entry with a downloaded marker.
     */
    fun downloadCollection(title: String, tracks: List<Track>, thumbnailUrl: String? = null): Boolean {
        val collectionTracks = tracks
            .filter { !it.remoteId.isNullOrBlank() }
            .distinctBy { it.remoteId }
        if (collectionTracks.isEmpty()) {
            errorMessage = "This collection has no downloadable online tracks."
            return false
        }
        val folder = createDownloadCollectionFolder(title) ?: run {
            errorMessage = "Quantune could not create the collection folder in Downloads."
            return false
        }
        val playlist = DesktopPlaylist(
            id = java.util.UUID.randomUUID().toString(),
            name = title.trim().take(64).ifBlank { "Downloaded collection" },
            trackPaths = collectionTracks.map { it.identity },
            thumbnailUrl = thumbnailUrl ?: collectionTracks.firstOrNull()?.thumbnailUrl,
            isDownloadedCollection = true,
            downloadFolderPath = folder.absolutePath
        )
        playlists.add(playlist)
        persistPlaylists()

        collectionTracks.forEach { track ->
            val id = track.remoteId ?: return@forEach
            val existing = findDownloadedFile(id)
            if (existing != null) {
                val destination = File(folder, existing.name)
                val copyResult = runCatching {
                    if (existing.canonicalFile != destination.canonicalFile && !destination.exists()) {
                        java.nio.file.Files.copy(existing.toPath(), destination.toPath())
                    }
                }
                if (copyResult.isSuccess && destination.isFile) {
                    val saved = track.copy(file = destination)
                    downloadedTracks.removeAll { it.remoteId == id }
                    downloadedTracks.add(saved)
                    replaceTrackReferences(track.identity, saved)
                    if (library.none { it.identity == saved.identity }) library.add(saved)
                } else if (copyResult.isFailure) {
                    downloadStatusMessage = "Could not add an existing download to " + folder.name + "."
                }
            } else {
                downloadTrack(track, folder)
            }
        }
        persistTracks("downloads", downloadedTracks)
        persistTracks("library", library)
        downloadStatusMessage = "Downloading " + collectionTracks.size + " tracks to Downloads/" + folder.name
        return true
    }

    /**
     * Converts the persistent stream cache into a normal offline collection folder and
     * a downloaded playlist in the Windows Library. The source cache is left untouched.
     */
    fun downloadOnlineCacheAsPlaylist(): Boolean {
        val cacheTracks = onlineCachedTracks()
        if (cacheTracks.isEmpty()) {
            downloadStatusMessage = "There are no complete cached tracks to download."
            return false
        }
        val folder = createDownloadCollectionFolder("Downloaded cache") ?: run {
            errorMessage = "Quantune could not create the cache download folder."
            return false
        }
        val savedTracks = mutableListOf<Track>()
        cacheTracks.forEach { cached ->
            val source = cached.file
            if (!source.isFile || source.length() <= 16_384L) return@forEach
            val target = File(folder, source.name)
            runCatching { java.nio.file.Files.copy(source.toPath(), target.toPath()) }
                .onSuccess { savedTracks.add(cached.copy(file = target)) }
        }
        if (savedTracks.isEmpty()) {
            folder.deleteRecursively()
            downloadStatusMessage = "No cached tracks could be copied into Downloads."
            return false
        }
        val playlist = DesktopPlaylist(
            id = java.util.UUID.randomUUID().toString(),
            name = "Downloaded cache",
            trackPaths = savedTracks.map { it.identity },
            thumbnailUrl = savedTracks.firstOrNull()?.thumbnailUrl,
            isDownloadedCollection = true,
            downloadFolderPath = folder.absolutePath
        )
        playlists.add(playlist)
        savedTracks.forEach { saved ->
            downloadedTracks.removeAll { it.remoteId == saved.remoteId }
            downloadedTracks.add(saved)
            if (library.none { it.identity == saved.identity }) library.add(saved)
            saved.remoteId?.let { id -> clearPendingDownload(id) }
        }
        persistPlaylists()
        persistTracks("downloads", downloadedTracks)
        persistTracks("library", library)
        downloadStatusMessage = "Saved " + savedTracks.size + " cached tracks to Downloads/" + folder.name
        return true
    }

    fun downloadTrack(track: Track, destinationDirectory: File? = null) {
        val id = track.remoteId ?: run {
            errorMessage = "Only online tracks can be downloaded from YouTube Music."
            return
        }
        if (isDownloaded(track) || isDownloading(track)) return
        val targetDirectory = destinationDirectory ?: pendingDownloadDirectories.remove(id) ?: downloadsDirectory
        if (!targetDirectory.exists() && !targetDirectory.mkdirs()) {
            errorMessage = "Quantune could not create the download destination."
            return
        }
        persistPendingDownload(track, targetDirectory)
        runCatching {
            val node = pendingDownloadNode(id)
            node.putLong("scheduledAt", 0L)
            node.flush()
        }
        val cancelFlag = AtomicBoolean(false)
        downloadCancelFlags[id] = cancelFlag
        downloadingTrackIds.add(id)
        downloadProgress[id] = 0f
        downloadStatusMessage = "Downloading " + track.title + "…"

        downloadExecutor.execute {
            val online = OnlineTrack(
                id = id,
                title = track.title,
                artist = track.artist,
                url = track.sourceUrl.orEmpty(),
                durationMs = track.durationMs,
                thumbnailUrl = track.thumbnailUrl
            )
            val result = runCatching {
                if (cancelFlag.get()) throw java.util.concurrent.CancellationException("Download cancelled.")
                youtubeService.downloadAudio(
                    track = online,
                    cacheDirectory = targetDirectory,
                    persistent = true,
                    shouldCancel = { cancelFlag.get() },
                    resolverPreference = playbackResolverPreference,
                    preferredResolver = lastSuccessfulPlaybackResolver,
                    preferredAudioQuality = downloadBitrate,
                    preferredAudioFormat = downloadAudioFormat,
                    onResolverStatus = { message ->
                        SwingUtilities.invokeLater {
                            if (!cancelFlag.get()) downloadStatusMessage = message
                        }
                    },
                    onProgress = { downloaded, total ->
                        if (total != null && total > 0L) {
                            val progress = (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                            SwingUtilities.invokeLater {
                                if (!cancelFlag.get()) downloadProgress[id] = progress
                            }
                        }
                    }
                )
            }

            SwingUtilities.invokeLater {
                downloadCancelFlags.remove(id)
                downloadingTrackIds.remove(id)
                downloadProgress.remove(id)
                val userCancelled = userCancelledDownloads.remove(id)
                result.onSuccess { file ->
                    clearPendingDownload(id)
                    val saved = track.copy(file = file)
                    downloadedTracks.removeAll { it.remoteId == id }
                    downloadedTracks.add(saved)
                    if (library.none { it.identity == saved.identity }) library.add(saved)
                    replaceTrackReferences(track.identity, saved)
                    persistTracks("downloads", downloadedTracks)
                    persistTracks("library", library)
                    downloadStatusMessage = "Saved offline: " + track.title
                }.onFailure { error ->
                    downloadStatusMessage = if (userCancelled) {
                        clearPendingDownload(id)
                        "Download cancelled: " + track.title
                    } else {
                        "Download paused: " + track.title + ". " +
                            (error.message ?: "The partial file is retained for a later retry.")
                    }
                }
            }
        }
    }

    fun cancelDownload(track: Track) {
        val id = track.remoteId ?: return
        val activeCancellation = downloadCancelFlags[id]
        if (activeCancellation == null) {
            clearPendingDownload(id)
            userCancelledDownloads.remove(id)
            downloadStatusMessage = "Cancelled scheduled download: " + track.title
            return
        }
        userCancelledDownloads.add(id)
        activeCancellation.set(true)
        downloadStatusMessage = "Cancelling download…"
    }

    fun removeDownloadedTrack(track: Track) {
        val id = track.remoteId ?: return
        if (currentTrack?.identity == track.identity && isPlaying) {
            errorMessage = "Stop playback before removing this downloaded file."
            return
        }
        val file = findDownloadedFile(id)
        downloadedTracks.removeAll { it.remoteId == id }
        persistTracks("downloads", downloadedTracks)
        if (file != null && !runCatching { file.delete() }.getOrDefault(false)) {
            errorMessage = "Quantune could not delete the downloaded file. Check file permissions."
            return
        }
        val replacement = findOnlineCache(id) ?: File(onlineCacheDirectory, id + ".pending")
        val updated = track.copy(file = replacement)
        replaceTrackReferences(track.identity, updated)
        if (currentTrack?.identity == track.identity) currentTrack = updated
        downloadStatusMessage = "Removed offline download: " + track.title
    }

    fun downloadsSizeBytes(): Long =
        downloadsDirectory.walkTopDown()
            .filter { it.isFile && !it.name.endsWith(".part", ignoreCase = true) }
            .sumOf { it.length() }

    fun clearOnlineCache() {
        activeOnlineRequestId++
        isOnlineLoading = false
        val active = currentTrack?.takeIf { it.remoteId != null }
        if (active != null && findDownloadedFile(active.remoteId!!) == null) {
            stopAndRelease()
            val placeholder = active.copy(
                file = File(onlineCacheDirectory, active.remoteId + ".pending")
            )
            replaceTrackReferences(active.identity, placeholder)
            currentTrack = placeholder
            preferences.put("lastTrack", placeholder.identity)
        }
        onlineCacheDirectory.listFiles()?.forEach { file ->
            if (file.isFile) runCatching { file.delete() }
        }
        onlineSearchStatus = "Online stream cache cleared."
        onlineDownloadProgress = 0f
    }

    fun isLiked(track: Track): Boolean = likedPaths.contains(track.identity)

    fun toggleLiked(track: Track) {
        if (isLiked(track)) {
            likedPaths.remove(track.identity)
        } else {
            likedPaths.add(track.identity)
            dislikedPaths.remove(track.identity)
        }
        persistPaths("liked", likedPaths)
        persistPaths("disliked", dislikedPaths)
    }

    fun isDisliked(track: Track): Boolean = dislikedPaths.contains(track.identity)

    fun toggleDisliked(track: Track) {
        if (isDisliked(track)) dislikedPaths.remove(track.identity)
        else {
            dislikedPaths.add(track.identity)
            likedPaths.remove(track.identity)
        }
        persistPaths("disliked", dislikedPaths)
        persistPaths("liked", likedPaths)
    }

    fun createPlaylist(name: String): Boolean {
        val clean = name.trim().take(64)
        if (clean.isBlank() || playlists.any { it.name.equals(clean, ignoreCase = true) }) return false
        playlists.add(DesktopPlaylist(java.util.UUID.randomUUID().toString(), clean, emptyList()))
        persistPlaylists()
        return true
    }

    fun addToPlaylist(playlistId: String, track: Track) {
        val index = playlists.indexOfFirst { it.id == playlistId }
        if (index < 0) return
        val playlist = playlists[index]
        if (track.identity !in playlist.trackPaths) {
            playlists[index] = playlist.copy(trackPaths = playlist.trackPaths + track.identity)
            persistPlaylists()
        }
    }

    fun removeFromPlaylist(playlistId: String, track: Track) {
        val index = playlists.indexOfFirst { it.id == playlistId }
        if (index < 0) return
        val playlist = playlists[index]
        playlists[index] = playlist.copy(trackPaths = playlist.trackPaths.filterNot { it == track.identity })
        persistPlaylists()
    }

    fun removePlaylist(playlistId: String) {
        playlists.removeAll { it.id == playlistId }
        if (selectedPlaylistId == playlistId) selectedPlaylistId = null
        runCatching {
            preferences.node("playlists").node(playlistId).removeNode()
            preferences.flush()
        }
    }

    fun uploadPlaylistToYouTube(playlistId: String) {
        if (playlistUploadInProgress) return
        if (!DesktopAccountSession.isConnected) {
            errorMessage = "Connect your YouTube Music account in Settings before uploading a playlist."
            return
        }
        val playlist = playlists.firstOrNull { it.id == playlistId } ?: return
        if (!playlist.youtubePlaylistId.isNullOrBlank()) {
            playlistActionMessage = "This device playlist is already linked to YouTube Music."
            return
        }
        val tracks = tracksFor(playlist)
        val videoIds = tracks.mapNotNull { it.remoteId?.takeIf { id -> id.matches(Regex("[A-Za-z0-9_-]{11}")) } }
        if (tracks.isEmpty() || videoIds.size != tracks.size) {
            errorMessage = "This playlist contains local-only files. Only YouTube Music tracks can be uploaded."
            return
        }
        playlistUploadInProgress = true
        playlistActionMessage = "Uploading device playlist to YouTube Music…"
        Thread({
            val result = runCatching { youtubePlaylistService.uploadNewPlaylist(playlist.name, videoIds) }
            SwingUtilities.invokeLater {
                playlistUploadInProgress = false
                result.onSuccess { remoteId ->
                    val index = playlists.indexOfFirst { it.id == playlistId }
                    if (index >= 0) {
                        playlists[index] = playlists[index].copy(
                            youtubePlaylistId = remoteId,
                            hasBeenUploadedToYouTube = true
                        )
                        persistPlaylists()
                    }
                    playlistActionMessage = "Uploaded to YouTube Music. Your device playlist remains available."
                }.onFailure { error ->
                    playlistActionMessage = error.message ?: "YouTube Music playlist upload failed."
                }
            }
        }, "Quantune YouTube playlist upload").apply { isDaemon = true; start() }
    }

    fun deleteUploadedYouTubePlaylist(playlistId: String) {
        if (playlistUploadInProgress) return
        val playlist = playlists.firstOrNull { it.id == playlistId } ?: return
        val remoteId = playlist.youtubePlaylistId?.takeIf { it.isNotBlank() } ?: return
        if (!DesktopAccountSession.isConnected) {
            errorMessage = "Reconnect your YouTube Music account before deleting the linked playlist."
            return
        }
        playlistUploadInProgress = true
        playlistActionMessage = "Deleting the linked YouTube Music playlist…"
        Thread({
            val result = runCatching { youtubePlaylistService.deletePlaylist(remoteId) }
            SwingUtilities.invokeLater {
                playlistUploadInProgress = false
                result.onSuccess {
                    removeLinkedLocalPlaylist(remoteId)
                    playlistActionMessage = "Online playlist deleted. Its linked offline playlist was removed too."
                }.onFailure { error ->
                    playlistActionMessage = error.message ?: "YouTube Music could not delete the linked playlist."
                }
            }
        }, "Quantune YouTube playlist delete").apply { isDaemon = true; start() }
    }

    private fun removeLinkedLocalPlaylist(remotePlaylistId: String): Int {
        val normalized = remotePlaylistId.trim()
        if (normalized.isEmpty()) return 0
        val removed = playlists.filter { it.youtubePlaylistId == normalized }
        if (removed.isEmpty()) return 0
        val removedIds = removed.map { it.id }.toSet()
        playlists.removeAll { it.id in removedIds }
        if (selectedPlaylistId?.let { it in removedIds } == true) selectedPlaylistId = null
        runCatching {
            val root = preferences.node("playlists")
            removedIds.forEach { id ->
                if (root.nodeExists(id)) root.node(id).removeNode()
            }
            persistPlaylists()
        }
        return removed.size
    }

    private fun reconcileDeletedYouTubePlaylists(remote: List<DesktopYouTubePlaylistOption>): Int {
        val remoteIds = remote.map { it.id }.toHashSet()
        val missing = playlists.mapNotNull { playlist ->
            playlist.youtubePlaylistId?.takeIf { it.isNotBlank() && it !in remoteIds }
        }.distinct()
        return missing.sumOf(::removeLinkedLocalPlaylist)
    }

    fun loadYouTubeMusicPlaylists() {
        if (!DesktopAccountSession.isConnected) {
            youtubePlaylistChoices.clear()
            return
        }
        if (isLoadingYouTubePlaylists) return
        val requestedSessionVersion = DesktopAccountSession.sessionVersion
        isLoadingYouTubePlaylists = true
        Thread({
            val result = runCatching { youtubePlaylistService.listLibraryPlaylists() }
            SwingUtilities.invokeLater {
                isLoadingYouTubePlaylists = false
                if (!DesktopAccountSession.isConnected ||
                    DesktopAccountSession.sessionVersion != requestedSessionVersion
                ) {
                    youtubePlaylistChoices.clear()
                    return@invokeLater
                }
                result.onSuccess { remote ->
                    youtubePlaylistChoices.clear()
                    youtubePlaylistChoices.addAll(remote)
                    val removedOfflineMirrors = reconcileDeletedYouTubePlaylists(remote)
                    playlistActionMessage = when {
                        removedOfflineMirrors > 0 ->
                            "Synced your YouTube Music playlist library. Removed $removedOfflineMirrors offline playlist mirror(s) whose online playlist was deleted."
                        remote.isEmpty() ->
                            "No YouTube Music playlists were found in this account."
                        else ->
                            "Choose a YouTube Music playlist."
                    }
                }.onFailure { error ->
                    playlistActionMessage = error.message ?: "Could not load your YouTube Music playlists."
                }
            }
        }, "Quantune YouTube playlist library").apply { isDaemon = true; start() }
    }


    fun clearYouTubeMusicLibraryData() {
        youtubePlaylistChoices.clear()
        youtubeLibraryCollections.clear()
        youtubeLikedTracks.clear()
        youtubeAccountHistory.clear()
        youtubeAccountHistoryLoaded = false
        isLoadingYouTubeAccountHistory = false
        youtubeAccountHistoryStatus = "Connect YouTube Music to load your account listening history."
        youtubeLibraryCollectionsLoaded = false
        youtubeLikedTracksLoaded = false
        isLoadingYouTubePlaylists = false
        isLoadingYouTubeLibraryCollections = false
        isLoadingYouTubeLikedTracks = false
        youtubeLibraryCollectionsStatus = "Connect YouTube Music to load saved albums, artists and podcasts."
        youtubeLikedTracksStatus = "Connect YouTube Music to load your liked songs."
    }

    fun loadYouTubeMusicLibraryCollections(forceRefresh: Boolean = false) {
        if (!DesktopAccountSession.isConnected) {
            youtubeLibraryCollections.clear()
            youtubeLibraryCollectionsLoaded = false
            youtubeLibraryCollectionsStatus = "Connect YouTube Music to load saved albums, artists and podcasts."
            return
        }
        if (isLoadingYouTubeLibraryCollections || (youtubeLibraryCollectionsLoaded && !forceRefresh)) return
        val requestedSessionVersion = DesktopAccountSession.sessionVersion
        isLoadingYouTubeLibraryCollections = true
        youtubeLibraryCollectionsStatus = "Loading saved albums, artists and podcasts…"
        Thread({
            val loaded = mutableListOf<DesktopYouTubeLibraryCollection>()
            val failures = mutableListOf<String>()
            listOf("ALBUMS", "ARTISTS", "PODCASTS").forEach { category ->
                runCatching { youtubePlaylistService.listLibraryCollections(category) }
                    .onSuccess { loaded.addAll(it) }
                    .onFailure { failures.add(category + ": " + (it.message ?: "request failed")) }
            }
            SwingUtilities.invokeLater {
                isLoadingYouTubeLibraryCollections = false
                if (!DesktopAccountSession.isConnected ||
                    DesktopAccountSession.sessionVersion != requestedSessionVersion
                ) {
                    youtubeLibraryCollections.clear()
                    youtubeLibraryCollectionsLoaded = false
                    return@invokeLater
                }
                youtubeLibraryCollections.clear()
                youtubeLibraryCollections.addAll(loaded.distinctBy { it.kind + ":" + it.browseId })
                youtubeLibraryCollectionsLoaded = loaded.isNotEmpty() || failures.isEmpty()
                youtubeLibraryCollectionsStatus = when {
                    loaded.isNotEmpty() && failures.isEmpty() ->
                        "Synced " + loaded.size + " saved YouTube Music collections."
                    loaded.isNotEmpty() ->
                        "Loaded " + loaded.size + " saved items. Some categories could not be refreshed."
                    failures.isNotEmpty() ->
                        failures.first().take(220)
                    else ->
                        "No saved albums, artists or podcasts were found."
                }
            }
        }, "Quantune YouTube Music saved library").apply { isDaemon = true; start() }
    }


    fun loadYouTubeMusicLikedSongs(forceRefresh: Boolean = false) {
        if (!DesktopAccountSession.isConnected) {
            youtubeLikedTracks.clear()
            youtubeLikedTracksLoaded = false
            youtubeLikedTracksStatus = "Connect YouTube Music to load your liked songs."
            return
        }
        if (isLoadingYouTubeLikedTracks || (youtubeLikedTracksLoaded && !forceRefresh)) return
        val requestedSessionVersion = DesktopAccountSession.sessionVersion
        isLoadingYouTubeLikedTracks = true
        youtubeLikedTracksStatus = "Loading your YouTube Music liked songs…"
        Thread({
            val result = runCatching { youtubePlaylistService.listLikedSongs(1000) }
            SwingUtilities.invokeLater {
                isLoadingYouTubeLikedTracks = false
                if (!DesktopAccountSession.isConnected ||
                    DesktopAccountSession.sessionVersion != requestedSessionVersion
                ) {
                    youtubeLikedTracks.clear()
                    youtubeLikedTracksLoaded = false
                    return@invokeLater
                }
                result.onSuccess { songs ->
                    youtubeLikedTracks.clear()
                    youtubeLikedTracks.addAll(songs.map { song ->
                        Track(
                            file = File(""),
                            title = song.title,
                            artist = song.artist,
                            durationMs = song.durationMs,
                            remoteId = song.videoId,
                            sourceUrl = "https://www.youtube.com/watch?v=" + song.videoId,
                            thumbnailUrl = song.thumbnailUrl
                        )
                    })
                    youtubeLikedTracksLoaded = true
                    youtubeLikedTracksStatus = if (songs.isEmpty()) {
                        "No liked songs were returned by YouTube Music."
                    } else {
                        "Loaded " + songs.size + " liked songs from your account."
                    }
                }.onFailure { error ->
                    youtubeLikedTracksStatus = error.message ?: "Could not load YouTube Music liked songs."
                }
            }
        }, "Quantune YouTube Music liked songs").apply { isDaemon = true; start() }
    }


    fun loadYouTubeMusicHistory(forceRefresh: Boolean = false) {
        if (!DesktopAccountSession.isConnected) {
            youtubeAccountHistory.clear()
            youtubeAccountHistoryLoaded = false
            youtubeAccountHistoryStatus = "Connect YouTube Music to load your account listening history."
            return
        }
        if (isLoadingYouTubeAccountHistory || (youtubeAccountHistoryLoaded && !forceRefresh)) return
        val requestedSessionVersion = DesktopAccountSession.sessionVersion
        isLoadingYouTubeAccountHistory = true
        youtubeAccountHistoryStatus = "Loading your YouTube Music history…"
        Thread({
            val result = runCatching { youtubePlaylistService.listListeningHistory(200) }
            SwingUtilities.invokeLater {
                isLoadingYouTubeAccountHistory = false
                if (!DesktopAccountSession.isConnected ||
                    DesktopAccountSession.sessionVersion != requestedSessionVersion
                ) {
                    youtubeAccountHistory.clear()
                    youtubeAccountHistoryLoaded = false
                    return@invokeLater
                }
                result.onSuccess { items ->
                    youtubeAccountHistory.clear()
                    youtubeAccountHistory.addAll(items.map { item ->
                        Track(
                            file = File(""),
                            title = item.title,
                            artist = item.artist,
                            durationMs = item.durationMs,
                            remoteId = item.videoId,
                            sourceUrl = "https://www.youtube.com/watch?v=" + item.videoId,
                            thumbnailUrl = item.thumbnailUrl
                        )
                    })
                    youtubeAccountHistoryLoaded = true
                    youtubeAccountHistoryStatus = if (items.isEmpty()) {
                        "YouTube Music did not return any account history."
                    } else {
                        "Loaded " + items.size + " recently played tracks from your account."
                    }
                }.onFailure { error ->
                    youtubeAccountHistoryStatus = error.message ?: "Could not load YouTube Music history."
                }
            }
        }, "Quantune YouTube Music account history").apply { isDaemon = true; start() }
    }

    fun addQueueToYouTubePlaylist(remotePlaylistId: String, remotePlaylistTitle: String) {
        if (playlistUploadInProgress) return
        if (!DesktopAccountSession.isConnected) {
            errorMessage = "Connect your YouTube Music account in Settings first."
            return
        }
        val snapshot = queue.toList()
        if (snapshot.isEmpty()) {
            errorMessage = "The queue is empty."
            return
        }
        val videoIds = snapshot.mapNotNull { track ->
            track.remoteId?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{11}")) }
        }
        if (videoIds.size != snapshot.size) {
            errorMessage = "This queue contains local-only files. YouTube Music playlists can only accept YouTube tracks."
            return
        }
        playlistUploadInProgress = true
        playlistActionMessage = "Adding queue tracks to " + remotePlaylistTitle + "…"
        Thread({
            val result = runCatching { youtubePlaylistService.addToPlaylist(remotePlaylistId, videoIds) }
            SwingUtilities.invokeLater {
                playlistUploadInProgress = false
                result.onSuccess {
                    playlistActionMessage = "Added " + videoIds.size + " tracks to " + remotePlaylistTitle + "."
                }.onFailure { error ->
                    playlistActionMessage = error.message ?: "Could not add tracks to the YouTube Music playlist."
                }
            }
        }, "Quantune add queue to YouTube playlist").apply { isDaemon = true; start() }
    }

    fun createPlaylistFromQueue(name: String, destination: String) {
        val clean = name.trim().take(64)
        if (clean.isBlank()) {
            errorMessage = "Enter a playlist name."
            return
        }
        val snapshot = queue.toList()
        if (snapshot.isEmpty()) {
            errorMessage = "The queue is empty."
            return
        }
        when (destination.uppercase(Locale.ROOT)) {
            "DEVICE" -> {
                if (playlists.any { it.name.equals(clean, ignoreCase = true) }) {
                    errorMessage = "A device playlist with that name already exists."
                    return
                }
                val newId = java.util.UUID.randomUUID().toString()
                playlists.add(DesktopPlaylist(newId, clean, snapshot.map { it.identity }))
                persistPlaylists()
                selectedPlaylistId = newId
                page = DesktopPage.PLAYLIST_DETAIL
                playlistActionMessage = "Saved " + snapshot.size + " queue entries to a device playlist."
            }
            "YOUTUBE" -> {
                if (!DesktopAccountSession.isConnected) {
                    errorMessage = "Connect your YouTube Music account in Settings first."
                    return
                }
                val ids = snapshot.mapNotNull { it.remoteId?.takeIf { id -> id.matches(Regex("[A-Za-z0-9_-]{11}")) } }
                if (ids.size != snapshot.size) {
                    errorMessage = "This queue contains local-only files. YouTube Music playlists can only contain YouTube tracks."
                    return
                }
                playlistUploadInProgress = true
                playlistActionMessage = "Creating a YouTube Music playlist from the queue…"
                Thread({
                    val result = runCatching { youtubePlaylistService.uploadNewPlaylist(clean, ids) }
                    SwingUtilities.invokeLater {
                        playlistUploadInProgress = false
                        result.onSuccess { remoteId ->
                            val localId = java.util.UUID.randomUUID().toString()
                            playlists.add(
                                DesktopPlaylist(
                                    id = localId,
                                    name = clean,
                                    trackPaths = snapshot.map { it.identity },
                                    youtubePlaylistId = remoteId,
                                    hasBeenUploadedToYouTube = true
                                )
                            )
                            persistPlaylists()
                            selectedPlaylistId = localId
                            page = DesktopPage.PLAYLIST_DETAIL
                            playlistActionMessage = "Created a linked YouTube Music playlist and kept a device copy."
                        }.onFailure { error ->
                            playlistActionMessage = error.message ?: "Could not create the YouTube Music playlist."
                        }
                    }
                }, "Quantune queue playlist upload").apply { isDaemon = true; start() }
            }
            else -> errorMessage = "Choose a playlist destination."
        }
    }

    fun importAndroidDatabase(source: File) {
        if (!source.isFile) {
            errorMessage = "Choose a readable Android Quantune database file."
            return
        }
        Thread({
            val result = runCatching {
                val report = DesktopAndroidDatabaseImporter.importDatabase(source)
                (report.playlists.flatMap { it.tracks } + report.history)
                    .distinctBy { it.id }
                    .forEach(::toDesktopTrack)
                report
            }
            SwingUtilities.invokeLater {
                result.onSuccess { report ->
                    val allTracks = (report.playlists.flatMap { it.tracks } + report.history)
                        .distinctBy { it.id }

                    report.playlists.forEach { imported ->
                        val stableId = "android-room-" + imported.id
                        val oldIndex = playlists.indexOfFirst { it.id == stableId }
                        val nameBase = imported.title.trim().take(64).ifBlank { "Imported playlist" }
                        val uniqueName = if (oldIndex >= 0) {
                            playlists[oldIndex].name
                        } else {
                            var candidate = nameBase
                            var suffix = 1
                            while (playlists.any { it.name.equals(candidate, ignoreCase = true) }) {
                                suffix++
                                val ending = " (Android $suffix)"
                                candidate = nameBase.take((64 - ending.length).coerceAtLeast(1)) + ending
                            }
                            candidate
                        }
                        val value = DesktopPlaylist(
                            id = stableId,
                            name = uniqueName,
                            trackPaths = imported.tracks.map { "youtube:" + it.id }.distinct(),
                            createdAt = imported.createdAt,
                            thumbnailUrl = imported.thumbnailUrl,
                            youtubePlaylistId = imported.youtubePlaylistId,
                            hasBeenUploadedToYouTube = !imported.youtubePlaylistId.isNullOrBlank()
                        )
                        if (oldIndex >= 0) playlists[oldIndex] = value else playlists.add(value)
                    }

                    val importedHistory = report.history
                        .map { "youtube:" + it.id }
                        .filterNot { it in historyPaths }
                    historyPaths.addAll(0, importedHistory)
                    if (historyPaths.size > 10_000) historyPaths.subList(10_000, historyPaths.size).clear()
                    persistAll()

                    val localNote = if (report.skippedLocalTrackCount > 0) {
                        " " + report.skippedLocalTrackCount +
                            " Android-local entries were skipped because the database stores Android media IDs, not PC file paths."
                    } else ""
                    errorMessage = "Imported " + report.playlists.size + " playlists, " +
                        allTracks.size + " YouTube tracks and " + importedHistory.size +
                        " history entries from Android." + localNote
                }.onFailure { error ->
                    errorMessage = "Android database import failed: " +
                        (error.message ?: error.javaClass.simpleName)
                }
            }
        }, "Quantune Android database importer").apply { isDaemon = true; start() }
    }

    fun importAndroidDownloads(manifestXml: File, copiedAudioDirectory: File) {
        if (!manifestXml.isFile || !copiedAudioDirectory.isDirectory) {
            errorMessage = "Choose the Android downloaded-track preferences XML and the folder containing the copied audio files."
            return
        }
        Thread({
            val result = runCatching {
                DesktopAndroidDatabaseImporter.importDownloadManifest(manifestXml, copiedAudioDirectory)
            }
            SwingUtilities.invokeLater {
                result.onSuccess { report ->
                    report.tracks.forEach { imported ->
                        downloadedTracks.removeAll { it.remoteId == imported.remoteId }
                        downloadedTracks.add(imported)
                        library.removeAll { it.remoteId == imported.remoteId }
                        library.add(imported)
                    }
                    persistTracks("downloads", downloadedTracks)
                    persistTracks("library", library)
                    refreshMetadataAsync(report.tracks)
                    val skippedNote = if (report.skippedEntries > 0) {
                        " " + report.skippedEntries + " entries had no matching copied audio file."
                    } else ""
                    errorMessage = "Imported " + report.tracks.size +
                        " Android offline downloads." + skippedNote
                }.onFailure { error ->
                    errorMessage = "Android download migration failed: " +
                        (error.message ?: error.javaClass.simpleName)
                }
            }
        }, "Quantune Android download migration").apply { isDaemon = true; start() }
    }

    fun importPlaylistFile(source: File): Boolean {
        val importedTracks = DesktopPlaylistFileService.readEntries(source).map(Track::fromFile)
        if (importedTracks.isEmpty()) return false

        importedTracks.forEach { track ->
            if (library.none { it.identity == track.identity }) library.add(track)
        }
        val baseName = source.nameWithoutExtension.ifBlank { "Imported playlist" }
        val uniqueName = generateSequence(baseName) { current -> "$current (imported)" }
            .first { candidate -> playlists.none { it.name.equals(candidate, ignoreCase = true) } }
            .take(64)
        playlists.add(
            DesktopPlaylist(
                id = java.util.UUID.randomUUID().toString(),
                name = uniqueName,
                trackPaths = importedTracks.map { it.identity }
            )
        )
        if (queue.isEmpty()) queue.addAll(library)
        persistAll()
        refreshMetadataAsync(importedTracks)
        return true
    }

    fun exportPlaylistFile(playlistId: String, destination: File): Boolean {
        val playlist = playlists.firstOrNull { it.id == playlistId } ?: return false
        val existingTracks = tracksFor(playlist)
        if (existingTracks.isEmpty()) return false

        return runCatching {
            val output = DesktopPlaylistFileService.encode(playlist.name, existingTracks, destination)
            destination.writeText(output, Charsets.UTF_8)
            true
        }.getOrDefault(false)
    }

    fun tracksFor(playlist: DesktopPlaylist): List<Track> = playlist.trackPaths.mapNotNull(::trackFromPath)
    fun tracksForPaths(paths: List<String>): List<Track> = paths.mapNotNull(::trackFromPath)

    fun reloadLyrics() {
        currentTrack?.let { loadLyrics(it, fetchOnline = true, force = true) }
    }

    fun updateTrackMetadata(
        track: Track,
        title: String,
        artist: String,
        album: String,
        coverArtBytes: ByteArray? = null,
        genre: String = ""
    ) {
        if (title.isBlank() || artist.isBlank()) {
            errorMessage = "Title and artist are required."
            return
        }
        Thread({
            val result = runCatching {
                DesktopMediaMetadataService.write(track.file, title, artist, album, coverArtBytes, genre)
                DesktopMediaMetadataService.read(track.file)
                    ?: DesktopAudioMetadata(title.trim(), artist.trim(), album.trim().takeIf { it.isNotBlank() }, track.durationMs, genre.trim().takeIf { it.isNotBlank() })
            }
            SwingUtilities.invokeLater {
                result.onSuccess { metadata ->
                    applyMetadata(track.identity, metadata)
                    errorMessage = "Audio tags saved successfully."
                }.onFailure { error ->
                    errorMessage = "Could not write audio tags: " + (error.message ?: error.javaClass.simpleName)
                }
            }
        }, "Quantune audio tag writer").apply {
            isDaemon = true
            start()
        }
    }

    private fun refreshMetadataAsync(tracks: List<Track>) {
        val pending = tracks.distinctBy { it.identity }
            .filter { metadataScans.add(it.identity) }
        if (pending.isEmpty()) return
        Thread({
            pending.forEach { track ->
                try {
                    val metadata = DesktopMediaMetadataService.read(track.file)
                    if (metadata != null) {
                        SwingUtilities.invokeLater { applyMetadata(track.identity, metadata) }
                    }
                } finally {
                    metadataScans.remove(track.identity)
                }
            }
        }, "Quantune library metadata scanner").apply {
            isDaemon = true
            start()
        }
    }

    private fun applyMetadata(identity: String, metadata: DesktopAudioMetadata) {
        fun merge(track: Track): Track = track.copy(
            title = metadata.title ?: track.title,
            artist = metadata.artist ?: track.artist,
            album = metadata.album ?: track.album,
            durationMs = metadata.durationMs.takeIf { it > 0L } ?: track.durationMs,
            genre = metadata.genre ?: track.genre
        )

        val libraryIndex = library.indexOfFirst { it.identity == identity }
        if (libraryIndex >= 0) library[libraryIndex] = merge(library[libraryIndex])
        val queueIndex = queue.indexOfFirst { it.identity == identity }
        if (queueIndex >= 0) queue[queueIndex] = merge(queue[queueIndex])

        val active = currentTrack
        if (active?.identity == identity) {
            currentTrack = merge(active)
            if (lyrics.isEmpty()) {
                currentTrack?.let { loadLyrics(it, fetchOnline = true, force = true) }
            }
        }
    }

    fun startSongRecognition() {
        if (isRecognizing) return
        isRecognizing = true
        recognizedSong = null
        recognitionStatus = "Preparing microphone…"
        Thread({
            val result = runCatching {
                songRecognitionService.recognize { stage ->
                    SwingUtilities.invokeLater { recognitionStatus = stage }
                }
            }
            SwingUtilities.invokeLater {
                isRecognizing = false
                result.onSuccess { match ->
                    recognizedSong = match
                    recognitionStatus = "Song identified."
                }.onFailure { error ->
                    recognitionStatus = error.message ?: "Song recognition failed. Please try again."
                }
            }
        }, "Quantune Windows song recognition").apply {
            isDaemon = true
            start()
        }
    }

    fun refreshDynamicAlbumAccent(track: Track? = currentTrack) {
        val target = track
        if (!dynamicAlbumTheme || target == null) {
            dynamicAlbumAccentArgb = 0
            return
        }
        DesktopArtworkCache.loadAsync(target) { bytes ->
            if (bytes == null) {
                SwingUtilities.invokeLater {
                    if (currentTrack?.identity == target.identity) dynamicAlbumAccentArgb = 0
                }
                return@loadAsync
            }
            runCatching {
                waveformExecutor.execute {
                    val extracted = runCatching {
                        val image = ImageIO.read(ByteArrayInputStream(bytes)) ?: return@runCatching 0
                        val stepX = (image.width / 48).coerceAtLeast(1)
                        val stepY = (image.height / 48).coerceAtLeast(1)
                        var red = 0.0
                        var green = 0.0
                        var blue = 0.0
                        var totalWeight = 0.0
                        var count = 0
                        var y = 0
                        while (y < image.height) {
                            var x = 0
                            while (x < image.width) {
                                val rgb = image.getRGB(x, y)
                                val r = (rgb ushr 16) and 0xFF
                                val g = (rgb ushr 8) and 0xFF
                                val b = rgb and 0xFF
                                val hsb = java.awt.Color.RGBtoHSB(r, g, b, null)
                                val brightness = hsb[2]
                                val saturation = hsb[1]
                                if (brightness in 0.16f..0.94f && saturation > 0.17f) {
                                    val weight = 0.25 + saturation.toDouble() * 1.5
                                    red += r * weight
                                    green += g * weight
                                    blue += b * weight
                                    totalWeight += weight
                                    count++
                                }
                                x += stepX
                            }
                            y += stepY
                        }
                        if (count < 4 || totalWeight <= 0.0) 0
                        else {
                            val r = (red / totalWeight).toInt().coerceIn(0, 255)
                            val g = (green / totalWeight).toInt().coerceIn(0, 255)
                            val b = (blue / totalWeight).toInt().coerceIn(0, 255)
                            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                        }
                    }.getOrDefault(0)
                    SwingUtilities.invokeLater {
                        if (dynamicAlbumTheme && currentTrack?.identity == target.identity) {
                            dynamicAlbumAccentArgb = extracted
                        }
                    }
                }
            }
        }
    }

    fun saveAppearanceLook(name: String): Boolean {
        return runCatching {
            val look = appearanceLookStore.save(name)
            appearanceLooks.add(0, look)
            true
        }.getOrElse { error ->
            errorMessage = error.message ?: "Could not save this appearance look."
            false
        }
    }

    fun applyAppearanceLook(id: String): Boolean {
        return runCatching {
            appearanceLookStore.apply(id)
            appearanceLooks.clear()
            appearanceLooks.addAll(appearanceLookStore.list())
            refreshSettingsAfterRestore()
            true
        }.getOrElse { error ->
            errorMessage = error.message ?: "Could not apply this appearance look."
            false
        }
    }

    fun deleteAppearanceLook(id: String): Boolean {
        val deleted = runCatching { appearanceLookStore.delete(id) }.getOrDefault(false)
        if (deleted) appearanceLooks.removeAll { it.id == id }
        return deleted
    }

    fun updateThemeMode(mode: String) {
        themeMode = mode.lowercase(Locale.ROOT).takeIf { it in setOf("system", "light", "dark") } ?: "system"
        isDark = when (themeMode) {
            "dark" -> true
            "light" -> false
            else -> runCatching {
                val color = javax.swing.UIManager.getColor("Panel.background")
                color != null && (color.red * 0.299 + color.green * 0.587 + color.blue * 0.114) < 128
            }.getOrDefault(isDark)
        }
        persistSettings()
    }

    fun refreshSettingsAfterRestore() {
        themeMode = preferences.get("theme_mode", "system").takeIf { it in setOf("system", "light", "dark") } ?: "system"
        isDark = when (themeMode) {
            "dark" -> true
            "light" -> false
            else -> preferences.getBoolean("darkTheme", isDark)
        }
        appearancePreset = preferences.get("appearance_preset", "Violet")
        customAccentColor = preferences.get("custom_accent_color", "#000000")
        dynamicAlbumTheme = preferences.getBoolean("dynamic_album_theme", true)
        amoledBlack = preferences.getBoolean("amoled_black", false)
        genreGradientStyle = preferences.get("genre_card_gradient_style", "Sunset")
        uiCornerStyle = preferences.get("ui_corner_style", "Soft")
        playerArtworkShape = preferences.get("player_artwork_shape", "Cookie")
        playerArtworkScale = preferences.getFloat("player_artwork_scale", 1f).coerceIn(0.65f, 1f)
        playerBackgroundStyle = preferences.get("player_background_style", "Artwork")
        nowPlayingCoverAnimation = preferences.get("now_playing_cover_animation", "Bars")
        miniPlayerStyle = preferences.get("mini_player_style", "Pill")
        miniPlayerControlShape = preferences.get("mini_player_control_shape", "Rounded")
        miniPlayerControlIcons = preferences.get("mini_player_control_icons", "Classic")
        miniPlayerProgressStyle = preferences.get("mini_player_progress", "Fill")
        minimizerBackgroundStyle = preferences.get("minimizer_background_style", "Theme")
        minimizerCompactArtworkSize = preferences.getInt("minimizer_compact_artwork_size", 38).coerceIn(20, 70).toFloat()
        playerLayout = preferences.get("player_layout", "Standard")
        playerButtonsPill = preferences.getBoolean("player_buttons_pill", true)
        playerButtonStyle = preferences.get("player_button_style", "Pill")
        playerButtons = preferences.get("player_buttons", "share,download,queue,plain_lyrics,video,repeat")
            .split(',').map { it.trim().lowercase(Locale.ROOT) }.distinct()
        sessionButtons = preferences.get("session_buttons", "like,repeat")
            .split(',').map { it.trim().lowercase(Locale.ROOT) }.distinct().take(2)
        playerTitleAlign = preferences.get("player_title_align", "Centered")
        playerTitleSize = preferences.get("player_title_size", "Large")
        playerTitleWeight = preferences.get("player_title_weight", "Light")
        playerTitleScroll = preferences.getBoolean("player_title_scroll", true)
        playerTimes = preferences.get("player_times", "Both")
        scrubberStyle = preferences.get("scrubber_style", "Segmented Block")
        scrubberColor = preferences.get("scrubber_color", "Cover")
        scrubberThickness = preferences.getFloat("scrubber_thickness", 1.1481087f).coerceIn(0.5f, 2f)
        scrubberThumbStyle = preferences.get("scrubber_thumb_style", "Ring")
        lyricsTextSize = preferences.get("lyrics_text_size", "Medium")
        lyricsCadenceEnabled = preferences.getBoolean("lyrics_cadence_enabled", false)
        showSyncedLyricsInPlayer = preferences.getBoolean("show_synced_lyrics_in_player", true)
        lyricsAlignment = preferences.get("lyrics_alignment", "Center")
        lyricsFontFamily = preferences.get("lyrics_font_family", "Mono")
        lyricsColorStyle = preferences.get("lyrics_color_style", "Dynamic (Gradient)")
        uiDensity = preferences.get("ui_density", "Comfortable")
        taperedSongDividers = preferences.getBoolean("tapered_song_dividers", true)
        uiFontFamily = preferences.get("ui_font_family", "Serif")
        uiFontScale = preferences.getFloat("ui_font_scale", 0.9547876f).coerceIn(0.85f, 1.30f)
        uiFontWeight = preferences.get("ui_font_weight", "Lighter")
        uiLetterSpacing = preferences.get("ui_letter_spacing", "Normal")
        navLabelsMode = preferences.get("nav_label_mode", "Always")
        navBarStyle = preferences.get("nav_bar_style", "Floating")
        navBarSize = preferences.get("nav_bar_size", "Standard")
        pageTransitionSpeed = preferences.getFloat("page_transition_speed", 1f).coerceIn(0.5f, 1.5f)
        playerFrameRate = preferences.getInt("player_animation_frame_rate", 0)
        autoplayEnabled = preferences.getBoolean("autoplay_enabled", true)
        audioFocusEnabled = preferences.getBoolean("audio_focus", true)
        audioQuality = preferences.get("audio_quality", "160 kbps")
        downloadAudioFormat = preferences.get("download_audio_format", "m4a")
        downloadBitrate = preferences.get("download_bitrate", "128 kbps")
        includeListeningHistoryInBackup = preferences.getBoolean("backup_include_history", true)
        onlineAudioCacheEnabled = preferences.getBoolean("onlineAudioCacheEnabled", true)
        onlineAudioCacheLimitGb = preferences.getInt("onlineAudioCacheLimitGb", 2).coerceIn(1, 10)
        coverSwipeUpAction = preferences.get("cover_swipe_up", "QUEUE")
        coverSwipeLeftAction = preferences.get("cover_swipe_left", "NEXT")
        coverSwipeRightAction = preferences.get("cover_swipe_right", "PREVIOUS")
        coverDoubleTapLeftAction = preferences.get("cover_double_tap_left", "SEEK_SIDES")
        coverDoubleTapRightAction = preferences.get("cover_double_tap_right", "SEEK_SIDES")
        coverLongPressAction = preferences.get("cover_long_press", "NONE")
        miniSwipeLeftAction = preferences.get("mini_swipe_left", "NEXT")
        miniSwipeRightAction = preferences.get("mini_swipe_right", "PREVIOUS")
        miniSwipeDownAction = preferences.get("mini_swipe_down", "STOP")
        doubleTapSeekSeconds = preferences.getInt("double_tap_seek_seconds", 10).coerceIn(3, 30)
        dataSaverEnabled = preferences.getBoolean("dataSaver", false)
        pauseListeningHistory = preferences.getBoolean("pauseListeningHistory", false)
        DesktopArtworkCache.setDataSaverEnabled(dataSaverEnabled)
        audioStreamProxy?.updateCachePolicy(onlineAudioCacheEnabled, onlineAudioCacheLimitBytes())
        youtubeService.applyOnlineCacheLimit(onlineCacheDirectory, onlineAudioCacheLimitBytes())
        visualizerEnabled = preferences.getBoolean("visualizerEnabled", true)
        visualizerStyle = preferences.get("visualizerStyle", "BARS")
        visualizerColorStyle = preferences.get("player_visualizer_color_style", "Gradient (Horizontal)")
        libraryFolderPaths.clear()
        val restoredFolderCount = preferences.getInt("libraryFolder.count", 0).coerceIn(0, 100)
        libraryFolderPaths.addAll((0 until restoredFolderCount).mapNotNull { index ->
            preferences.get("libraryFolder.$index", null)
                ?.let { runCatching { File(it).canonicalPath }.getOrNull() }
                ?.takeIf { File(it).isDirectory }
        }.distinct())
        hiddenLibraryFolderPaths.clear()
        val restoredHiddenCount = preferences.getInt("hiddenLibraryFolder.count", 0).coerceIn(0, 500)
        hiddenLibraryFolderPaths.addAll((0 until restoredHiddenCount).mapNotNull { index ->
            preferences.get("hiddenLibraryFolder.$index", null)
                ?.let { runCatching { File(it).canonicalPath }.getOrNull() }
                ?.takeIf { File(it).isDirectory }
        }.distinct())
        downloadFolderPath = preferences.get("download_folder", downloadFolderPath)
        downloadsDirectory = File(downloadFolderPath).apply { mkdirs() }
        ignoreHiddenLibraryFolders = preferences.getBoolean("ignore_hidden_library_folders", true)
        ignoreShortAudio = preferences.getBoolean("ignore_short_audio", false)
        minimumAudioDurationSeconds = preferences.getInt("minimum_audio_duration_seconds", 30).coerceIn(1, 300)
        ignoreHiddenLibraryFolders = preferences.getBoolean("ignore_hidden_library_folders", true)
        ignoreShortAudio = preferences.getBoolean("ignore_short_audio", false)
        minimumAudioDurationSeconds = preferences.getInt("minimum_audio_duration_seconds", 30).coerceIn(1, 300)
        library.clear()
        library.addAll(readTrackPaths("library"))
        queue.clear()
        queue.addAll(readTrackPaths("queue").ifEmpty { library.toList() })
        likedPaths.clear()
        likedPaths.addAll(readPaths("liked"))
        dislikedPaths.clear()
        dislikedPaths.addAll(readPaths("disliked"))
        historyPaths.clear()
        historyPaths.addAll(readPaths("history"))
        playlists.clear()
        restorePlaylists()
        appearanceLooks.clear()
        appearanceLooks.addAll(appearanceLookStore.list())
        persistSettings()
        refreshDynamicAlbumAccent(currentTrack)
    }

    fun persistSettings() {
        preferences.putBoolean("darkTheme", isDark)
        preferences.putBoolean("keyboardShortcutsEnabled", keyboardShortcutsEnabled)
        preferences.put("cover_swipe_up", coverSwipeUpAction)
        preferences.put("cover_swipe_left", coverSwipeLeftAction)
        preferences.put("cover_swipe_right", coverSwipeRightAction)
        preferences.put("cover_double_tap_left", coverDoubleTapLeftAction)
        preferences.put("cover_double_tap_right", coverDoubleTapRightAction)
        preferences.put("cover_long_press", coverLongPressAction)
        preferences.put("mini_swipe_left", miniSwipeLeftAction)
        preferences.put("mini_swipe_right", miniSwipeRightAction)
        preferences.put("mini_swipe_down", miniSwipeDownAction)
        preferences.putInt("double_tap_seek_seconds", doubleTapSeekSeconds.coerceIn(3, 30))
        preferences.put("theme_mode", themeMode)
        preferences.put("appearance_preset", appearancePreset)
        preferences.put("custom_accent_color", customAccentColor)
        preferences.putBoolean("dynamic_album_theme", dynamicAlbumTheme)
        preferences.putBoolean("amoled_black", amoledBlack)
        preferences.put("genre_card_gradient_style", genreGradientStyle)
        preferences.put("ui_corner_style", uiCornerStyle)
        preferences.put("player_artwork_shape", playerArtworkShape)
        preferences.putFloat("player_artwork_scale", playerArtworkScale.coerceIn(0.65f, 1f))
        preferences.put("player_background_style", playerBackgroundStyle)
        preferences.put("now_playing_cover_animation", nowPlayingCoverAnimation)
        preferences.put("mini_player_style", miniPlayerStyle)
        preferences.put("mini_player_control_shape", miniPlayerControlShape)
        preferences.put("mini_player_control_icons", miniPlayerControlIcons)
        preferences.put("mini_player_progress", miniPlayerProgressStyle)
        preferences.put("minimizer_background_style", minimizerBackgroundStyle)
        preferences.putInt("minimizer_compact_artwork_size", minimizerCompactArtworkSize.toInt().coerceIn(20, 70))
        preferences.put("player_layout", playerLayout)
        preferences.putBoolean("player_buttons_pill", playerButtonsPill)
        preferences.put("player_button_style", playerButtonStyle)
        preferences.put("player_buttons", playerButtons.joinToString(","))
        preferences.put("session_buttons", sessionButtons.joinToString(","))
        preferences.put("player_title_align", playerTitleAlign)
        preferences.put("player_title_size", playerTitleSize)
        preferences.put("player_title_weight", playerTitleWeight)
        preferences.putBoolean("player_title_scroll", playerTitleScroll)
        preferences.put("player_times", playerTimes)
        preferences.put("scrubber_style", scrubberStyle)
        preferences.put("scrubber_color", scrubberColor)
        preferences.putFloat("scrubber_thickness", scrubberThickness.coerceIn(0.5f, 2f))
        preferences.put("scrubber_thumb_style", scrubberThumbStyle)
        preferences.put("lyrics_text_size", lyricsTextSize)
        preferences.putBoolean("lyrics_cadence_enabled", lyricsCadenceEnabled)
        preferences.putBoolean("show_synced_lyrics_in_player", showSyncedLyricsInPlayer)
        preferences.put("lyrics_alignment", lyricsAlignment)
        preferences.put("lyrics_font_family", lyricsFontFamily)
        preferences.put("lyrics_color_style", lyricsColorStyle)
        preferences.put("ui_density", uiDensity)
        preferences.putBoolean("tapered_song_dividers", taperedSongDividers)
        preferences.put("ui_font_family", uiFontFamily)
        preferences.putFloat("ui_font_scale", uiFontScale.coerceIn(0.85f, 1.30f))
        preferences.put("ui_font_weight", uiFontWeight)
        preferences.put("ui_letter_spacing", uiLetterSpacing)
        preferences.put("nav_label_mode", navLabelsMode)
        preferences.put("nav_bar_style", navBarStyle)
        preferences.put("nav_bar_size", navBarSize)
        preferences.putFloat("page_transition_speed", pageTransitionSpeed.coerceIn(0.5f, 1.5f))
        preferences.putInt("player_animation_frame_rate", playerFrameRate)
        preferences.putBoolean("autoplay_enabled", autoplayEnabled)
        preferences.putBoolean("audio_focus", audioFocusEnabled)
        preferences.put("audio_quality", audioQuality)
        preferences.put("download_audio_format", downloadAudioFormat)
        preferences.put("download_bitrate", downloadBitrate)
        preferences.putBoolean("backup_include_history", includeListeningHistoryInBackup)
        preferences.putBoolean("onlineAudioCacheEnabled", onlineAudioCacheEnabled)
        preferences.putInt("onlineAudioCacheLimitGb", onlineAudioCacheLimitGb.coerceIn(1, 10))
        preferences.putBoolean("dataSaver", dataSaverEnabled)
        preferences.putBoolean("pauseListeningHistory", pauseListeningHistory)
        preferences.putBoolean("repeatOne", repeatOne)
        preferences.putBoolean("shuffle", shuffle)
        preferences.putBoolean("equalizerEnabled", equalizerEnabled)
        preferences.putBoolean("gaplessPlaybackEnabled", gaplessPlaybackEnabled)
        preferences.putBoolean("crossfadeEnabled", crossfadeEnabled)
        preferences.putLong("crossfadeDurationMs", crossfadeDurationMs.coerceIn(1000L, 12000L))
        preferences.putBoolean("visualizerEnabled", visualizerEnabled)
        preferences.put("visualizerStyle", visualizerStyle)
        preferences.put("player_visualizer_color_style", visualizerColorStyle)
        equalizerBands.forEachIndexed { index, gain ->
            preferences.putFloat("equalizerBand.$index", gain.coerceIn(-12f, 12f))
        }
        runCatching { preferences.flush() }
    }

    fun setEqualizerBand(index: Int, gainDb: Float) {
        if (index !in equalizerBands.indices) return
        equalizerBands[index] = gainDb.coerceIn(-12f, 12f)
        persistSettings()
        // The slider can emit dozens of values per second. Invalidate the stale
        // preloaded PCM now; the UI rebuilds it once the drag operation finishes.
        cancelPlaybackPreparation()
    }

    fun refreshPlaybackPreload() {
        currentTrack?.let(::prepareNextLocalTrack)
    }

    fun updateEqualizerEnabled(enabled: Boolean) {
        equalizerEnabled = enabled
        persistSettings()
        currentTrack?.let(::prepareNextLocalTrack)
    }

    fun updateGaplessPlaybackEnabled(enabled: Boolean) {
        gaplessPlaybackEnabled = enabled
        persistSettings()
        currentTrack?.let(::prepareNextLocalTrack)
    }

    fun updateCrossfadeEnabled(enabled: Boolean) {
        crossfadeEnabled = enabled
        persistSettings()
        currentTrack?.let(::prepareNextLocalTrack)
    }

    fun setCrossfadeDuration(valueMs: Long) {
        crossfadeDurationMs = valueMs.coerceIn(1000L, 12000L)
        persistSettings()
    }

    fun updateVisualizerEnabled(enabled: Boolean) {
        visualizerEnabled = enabled
        persistSettings()
        if (enabled) currentTrack?.let(::requestWaveform)
        else visualizerBars = List(48) { 0f }
    }

    fun updateVisualizerStyle(style: String) {
        visualizerStyle = style.uppercase(Locale.ROOT)
            .takeIf { it in setOf("BARS", "MIRROR", "LINE") } ?: "BARS"
        persistSettings()
    }

    fun applyEqualizerPreset(name: String) {
        val values = when (name.lowercase(Locale.ROOT)) {
            "bass" -> listOf(8f, 7f, 5f, 2f, 0f, -1f, 0f, 1f, 2f, 2f)
            "rock" -> listOf(5f, 4f, 2f, -1f, -2f, 1f, 4f, 5f, 5f, 4f)
            "vocal" -> listOf(-3f, -2f, -1f, 2f, 4f, 5f, 4f, 2f, 0f, -1f)
            "treble" -> listOf(-4f, -3f, -2f, -1f, 0f, 1f, 3f, 5f, 7f, 8f)
            else -> List(10) { 0f }
        }
        equalizerBands.indices.forEach { equalizerBands[it] = values[it] }
        persistSettings()
    }

    fun saveLyricsTranslationSettings(settings: DesktopAiLyricsTranslationSettings) {
        runCatching {
            DesktopAiLyricsTranslationSettingsStore.save(settings)
            lyricsTranslationSettings = settings
            lyricsTranslationStatus = if (settings.enabled) {
                "Translation provider: ${settings.provider} · ${settings.targetLanguage}"
            } else {
                "AI lyrics translation is disabled."
            }
        }.onFailure { error ->
            lyricsTranslationStatus = error.message ?: "Could not save translation settings."
        }
    }

    fun showOriginalLyrics() {
        showTranslatedLyrics = false
        lyricsTranslationStatus = "Showing the original lyrics."
    }

    fun translateLyrics() {
        val track = currentTrack
        if (track == null) {
            lyricsTranslationStatus = "Start a track before translating lyrics."
            return
        }
        if (!lyricsTranslationSettings.enabled) {
            lyricsTranslationStatus = "Enable AI lyrics translation in Settings first."
            return
        }
        if (lyrics.isEmpty()) {
            lyricsTranslationStatus = "Load lyrics before requesting a translation."
            return
        }
        if (isLyricsTranslating) return

        val settings = lyricsTranslationSettings
        val originalLines = lyrics.toList()
        val source = originalLines.joinToString("\n") { line ->
            line.content.ifBlank { line.words.joinToString("") { it.text } }
        }
        val trackIdentity = track.identity
        val sourceHash = translationSourceHash(trackIdentity, source, settings)
        if (
            translatedLyricsTrackIdentity == trackIdentity &&
            translatedLyricsSourceHash == sourceHash &&
            translatedLyrics.isNotEmpty()
        ) {
            showTranslatedLyrics = true
            lyricsTranslationStatus = "Showing cached translation · ${settings.targetLanguage}"
            return
        }

        val generation = ++lyricsTranslationGeneration
        isLyricsTranslating = true
        showTranslatedLyrics = false
        lyricsTranslationStatus = "Translating lyrics into ${settings.targetLanguage} with ${settings.provider}…"
        Thread({
            val result = runCatching {
                val key = DesktopAiLyricsTranslationSecretStore.read(settings.provider)
                require(key.isNotBlank()) {
                    "Save an API key for ${settings.provider} in Settings → AI lyrics translation first."
                }
                val translatedText = DesktopAiLyricsTranslationService.translate(source, settings, key)
                DesktopAiLyricsTranslationService.mapToSyncedLines(originalLines, translatedText)
            }
            SwingUtilities.invokeLater {
                if (generation != lyricsTranslationGeneration) return@invokeLater
                isLyricsTranslating = false
                if (currentTrack?.identity != trackIdentity) {
                    lyricsTranslationStatus = "Translation discarded because the current track changed."
                    return@invokeLater
                }
                result.onSuccess { mapped ->
                    translatedLyrics.clear()
                    translatedLyrics.addAll(mapped)
                    translatedLyricsTrackIdentity = trackIdentity
                    translatedLyricsSourceHash = sourceHash
                    showTranslatedLyrics = true
                    lyricsTranslationStatus = "Translated into ${settings.targetLanguage} · ${settings.provider}"
                }.onFailure { error ->
                    lyricsTranslationStatus = error.message ?: "Lyrics translation failed."
                }
            }
        }, "Quantune AI lyrics translation").apply {
            isDaemon = true
            start()
        }
    }

    private fun translationSourceHash(
        trackIdentity: String,
        source: String,
        settings: DesktopAiLyricsTranslationSettings
    ): String {
        val input = listOf(
            trackIdentity,
            source,
            settings.provider,
            settings.model,
            settings.customEndpoint,
            settings.targetLanguage,
            settings.mode,
            settings.deeplFormality,
            settings.systemPrompt
        ).joinToString("\u001f")
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun loadLyrics(track: Track, fetchOnline: Boolean, force: Boolean = false) {
        if (force) {
            lyricsRequested.remove(track.identity)
            lyricsTranslationGeneration++
            translatedLyrics.clear()
            translatedLyricsTrackIdentity = null
            translatedLyricsSourceHash = null
            showTranslatedLyrics = false
            isLyricsTranslating = false
        }
        val sidecar = File(track.file.parentFile, track.file.nameWithoutExtension + ".lrc")
        if (sidecar.isFile) {
            val local = lyricsService.parseLrc(runCatching { sidecar.readText(Charsets.UTF_8) }.getOrDefault(""))
            if (local.isNotEmpty()) {
                lyrics.clear()
                lyrics.addAll(local)
                lyricsAreSynced = true
                lyricsStatus = "Local synced lyrics · " + sidecar.name
                isLyricsLoading = false
                return
            }
        }

        lyrics.clear()
        if (!fetchOnline || !lyricsRequested.add(track.identity)) {
            lyricsStatus = "No local lyrics found."
            isLyricsLoading = false
            return
        }

        isLyricsLoading = true
        lyricsStatus = "Searching YouTube Music and online lyrics providers…"
        Thread({
            val result = runCatching { lyricsService.fetch(track) }.getOrNull()
            SwingUtilities.invokeLater {
                if (currentTrack?.identity != track.identity) return@invokeLater
                isLyricsLoading = false
                if (result != null && result.lines.isNotEmpty()) {
                    lyrics.clear()
                    lyrics.addAll(result.lines)
                    lyricsAreSynced = result.synced
                    lyricsStatus = (if (result.synced) "Synced lyrics · " else "Plain lyrics · ") + result.providerName
                } else {
                    lyricsStatus = "No matching online lyrics were found."
                }
            }
        }, "Quantune desktop lyrics lookup").apply { isDaemon = true; start() }
    }

    private fun addToHistory(track: Track) {
        if (pauseListeningHistory) return
        historyPaths.remove(track.identity)
        historyPaths.add(0, track.identity)
        while (historyPaths.size > 500) historyPaths.removeAt(historyPaths.lastIndex)
        persistPaths("history", historyPaths)

        val event = DesktopListeningHistoryEvent(
            timestamp = System.currentTimeMillis(),
            identity = track.identity,
            title = track.title.take(300),
            artist = track.artist.take(300),
            thumbnailUrl = track.thumbnailUrl?.take(2_000)
        )
        listeningHistoryEvents.add(0, event)
        if (listeningHistoryEvents.size > maxListeningHistoryEvents) {
            listeningHistoryEvents.removeAt(listeningHistoryEvents.lastIndex)
        }
        persistNewListeningHistoryEvent(event)
    }

    private fun restoreListeningHistoryEvents() {
        val count = storedListeningHistoryCount
        if (count <= 0) return
        val oldestSlot = if (count < maxListeningHistoryEvents) 0 else nextListeningHistorySlot
        val restored = (0 until count).mapNotNull { offset ->
            val slot = (oldestSlot + offset) % maxListeningHistoryEvents
            val prefix = "historyEvents." + slot + "."
            val timestamp = preferences.getLong(prefix + "timestamp", 0L)
            val identity = preferences.get(prefix + "identity", null)
            if (timestamp <= 0L || identity.isNullOrBlank()) return@mapNotNull null
            DesktopListeningHistoryEvent(
                timestamp = timestamp,
                identity = identity,
                title = preferences.get(prefix + "title", "Unknown title") ?: "Unknown title",
                artist = preferences.get(prefix + "artist", "Unknown artist") ?: "Unknown artist",
                thumbnailUrl = preferences.get(prefix + "thumbnail", null)
            )
        }
        listeningHistoryEvents.addAll(restored.sortedByDescending { it.timestamp })
    }

    private fun persistNewListeningHistoryEvent(event: DesktopListeningHistoryEvent) {
        val slot = nextListeningHistorySlot
        val prefix = "historyEvents." + slot + "."
        preferences.putLong(prefix + "timestamp", event.timestamp)
        preferences.put(prefix + "identity", event.identity.take(7_000))
        preferences.put(prefix + "title", event.title.take(300))
        preferences.put(prefix + "artist", event.artist.take(300))
        if (event.thumbnailUrl.isNullOrBlank()) preferences.remove(prefix + "thumbnail")
        else preferences.put(prefix + "thumbnail", event.thumbnailUrl.take(2_000))
        nextListeningHistorySlot = (slot + 1) % maxListeningHistoryEvents
        storedListeningHistoryCount = (storedListeningHistoryCount + 1).coerceAtMost(maxListeningHistoryEvents)
        preferences.putInt("historyEvents.next", nextListeningHistorySlot)
        preferences.putInt("historyEvents.count", storedListeningHistoryCount)
        runCatching { preferences.flush() }
    }

    private fun readPaths(key: String): List<String> {
        val count = preferences.getInt("$key.count", 0).coerceIn(0, 20_000)
        return (0 until count).mapNotNull { preferences.get("$key.$it", null) }
    }

    private fun readTrackPaths(key: String): List<Track> =
        readPaths(key).mapNotNull(::trackFromPath).distinctBy { it.identity }

    private fun trackFromPath(path: String): Track? {
        if (path.startsWith("youtube:")) return restoreOnlineTrack(path.substringAfter("youtube:"))
        return runCatching {
        val file = File(path)
        if (file.isFile && file.extension.lowercase(Locale.ROOT) in supportedExtensions) Track.fromFile(file) else null
        }.getOrNull()
    }

    private fun persistPaths(key: String, paths: List<String>) {
        val safe = paths.distinct().take(20_000)
        val previousCount = preferences.getInt("$key.count", 0).coerceIn(0, 20_000)
        safe.forEachIndexed { index, path -> preferences.put("$key.$index", path.take(7000)) }
        for (index in safe.size until previousCount) preferences.remove("$key.$index")
        preferences.putInt("$key.count", safe.size)
        runCatching { preferences.flush() }
    }

    private fun persistTracks(key: String, tracks: List<Track>) =
        persistPaths(key, tracks.map { it.identity })

    private fun restorePlaylists() {
        runCatching {
            val root = preferences.node("playlists")
            root.childrenNames().forEach { id ->
                val node = root.node(id)
                val name = node.get("name", "").take(64)
                val count = node.getInt("count", 0).coerceIn(0, 20_000)
                val paths = (0 until count).mapNotNull { node.get("track.$it", null) }
                    .filter { it.startsWith("youtube:") || File(it).isFile }
                if (name.isNotBlank()) {
                    playlists.add(
                        DesktopPlaylist(
                            id = id,
                            name = name,
                            trackPaths = paths,
                            createdAt = node.getLong("createdAt", 0L).takeIf { it > 0L } ?: 0L,
                            thumbnailUrl = node.get("thumbnailUrl", "").takeIf { it.isNotBlank() },
                            youtubePlaylistId = node.get("youtubePlaylistId", "").takeIf { it.isNotBlank() },
                            hasBeenUploadedToYouTube = node.getBoolean(
                                "hasBeenUploadedToYouTube",
                                node.get("youtubePlaylistId", "").isNotBlank()
                            ),
                            isDownloadedCollection = node.getBoolean("isDownloadedCollection", false),
                            downloadFolderPath = node.get("downloadFolderPath", "").takeIf { it.isNotBlank() }
                        )
                    )
                }
            }
        }
    }

    private fun persistPlaylists() {
        runCatching {
            val root = preferences.node("playlists")
            val keep = playlists.map { it.id }.toSet()
            root.childrenNames().filterNot { it in keep }.forEach { root.node(it).removeNode() }
            playlists.forEach { playlist ->
                val node = root.node(playlist.id)
                node.put("name", playlist.name.take(64))
                node.putLong("createdAt", playlist.createdAt.coerceAtLeast(0L))
                if (playlist.thumbnailUrl.isNullOrBlank()) node.remove("thumbnailUrl")
                else node.put("thumbnailUrl", playlist.thumbnailUrl.take(4000))
                if (playlist.youtubePlaylistId.isNullOrBlank()) node.remove("youtubePlaylistId")
                else node.put("youtubePlaylistId", playlist.youtubePlaylistId.take(256))
                node.putBoolean(
                    "hasBeenUploadedToYouTube",
                    playlist.hasBeenUploadedToYouTube
                )
                node.putBoolean("isDownloadedCollection", playlist.isDownloadedCollection)
                if (playlist.downloadFolderPath.isNullOrBlank()) node.remove("downloadFolderPath")
                else node.put("downloadFolderPath", playlist.downloadFolderPath.take(7000))
                // A queue-created playlist preserves repeated entries and their order.
                val paths = playlist.trackPaths.take(20_000)
                val oldCount = node.getInt("count", 0).coerceIn(0, 20_000)
                paths.forEachIndexed { index, path -> node.put("track.$index", path.take(7000)) }
                for (index in paths.size until oldCount) node.remove("track.$index")
                node.putInt("count", paths.size)
            }
            preferences.flush()
        }
    }

    private fun persistAll() {
        persistLibraryFolderPaths()
        persistTracks("library", library)
        persistTracks("queue", queue)
        persistPaths("liked", likedPaths)
        persistPaths("disliked", dislikedPaths)
        persistPaths("history", historyPaths)
        persistTracks("downloads", downloadedTracks)
        persistPlaylists()
    }

    private fun applyVolume() {
        if (isRemoteStreaming) {
            remoteStreamPlayer.setVolume(volumeLevel * remoteCrossfadeIncomingGain)
        }
        remoteCrossfadePreviousPlayer?.setVolume(volumeLevel * remoteCrossfadeOutgoingGain)
        applyClipVolume(clip, crossfadeIncomingGain)
        applyClipVolume(crossfadeOutgoingClip, crossfadeOutgoingGain)
    }

    private fun applyClipVolume(target: Clip?, transitionGain: Float) {
        target ?: return
        val effective = (volumeLevel * transitionGain).coerceIn(0f, 1f)
        val master = runCatching {
            target.getControl(javax.sound.sampled.FloatControl.Type.MASTER_GAIN) as? javax.sound.sampled.FloatControl
        }.getOrNull()
        if (master != null) {
            master.value = if (effective <= 0.001f) master.minimum
            else (20f * log10(effective)).coerceIn(master.minimum, master.maximum)
            return
        }
        val linear = runCatching {
            target.getControl(javax.sound.sampled.FloatControl.Type.VOLUME) as? javax.sound.sampled.FloatControl
        }.getOrNull()
        if (linear != null) linear.value = effective.coerceIn(linear.minimum, linear.maximum)
    }

    private fun startProgressTimer(activeClip: Clip) {
        progressTimer?.cancel()
        progressTimer = Timer("Quantune playback clock", true).apply {
            scheduleAtFixedRate(object : TimerTask() {
                override fun run() {
                    val now = activeClip.microsecondPosition / 1000L
                    SwingUtilities.invokeLater {
                        if (clip === activeClip) {
                            positionMs = now.coerceIn(0L, durationMs)
                            advanceCrossfadeIfNeeded(activeClip)
                        }
                    }
                }
            }, 0L, when (playerFrameRate) {
                20 -> 50L
                30 -> 33L
                40 -> 25L
                60 -> 16L
                else -> 33L
            })
        }
    }

    private fun onTrackCompleted(track: Track) {
        val queueIndex = queue.indexOfFirst { it.identity == track.identity }
        val atQueueEnd = queue.isEmpty() || queueIndex < 0 || queueIndex >= queue.lastIndex

        if (sleepTimerMode == "END_OF_SONG") {
            isPlaying = false
            if (isRemoteStreaming) remoteStreamPlayer.pause()
            updateSleepTimerMode("OFF")
            if (!applyingRoomPlayback) onRoomPlaybackChanged?.invoke(false, positionMs)
            return
        }
        if (sleepTimerMode == "END_OF_QUEUE" && atQueueEnd) {
            isPlaying = false
            if (isRemoteStreaming) remoteStreamPlayer.pause()
            updateSleepTimerMode("OFF")
            if (!applyingRoomPlayback) onRoomPlaybackChanged?.invoke(false, positionMs)
            return
        }
        if (repeatOne) {
            play(track)
            return
        }
        if (!atQueueEnd) {
            next()
            return
        }
        if (autoplayEnabled) {
            nextAutoplayRecommendation(track)?.let {
                play(it)
                return
            }
        }
        isPlaying = false
        if (isRemoteStreaming) remoteStreamPlayer.pause()
        if (!applyingRoomPlayback) onRoomPlaybackChanged?.invoke(false, positionMs)
    }

    private fun stopAndRelease() {
        progressTimer?.cancel()
        progressTimer = null
        cancelPlaybackPreparation()
        cancelCrossfadeImmediately()
        cancelRemoteCrossfadeImmediately()
        discardPreparedRemoteStream()
        isRemoteStreaming = false
        remoteStreamPlayer.stop()
        audioStreamProxy?.closeSession(activeProxySessionId)
        activeProxySessionId = null
        val oldClip = clip
        clip = null
        runCatching { oldClip?.stop() }
        runCatching { oldClip?.close() }
        isPlaying = false
        positionMs = 0L
        durationMs = 0L
    }

    fun close() {
        activeOnlineRequestId++
        isOnlineLoading = false
        downloadCancelFlags.values.forEach { it.set(true) }
        sleepTimerFuture?.cancel(false)
        sleepTimerFuture = null
        downloadScheduleExecutor.shutdownNow()
        libraryFolderScanExecutor.shutdownNow()
        runCatching { temporaryPlaybackDirectory.deleteRecursively() }
        downloadExecutor.shutdownNow()
        playbackPreparationExecutor.shutdownNow()
        waveformExecutor.shutdownNow()
        localRoomTransferExecutor.shutdownNow()
        localRoomFileServer.close()
        persistAll()
        persistSettings()
        stopAndRelease()
        remoteStreamPlayer.close()
        remoteCrossfadePreviousPlayer?.close()
        remoteCrossfadePreviousPlayer = null
        audioStreamProxy?.close()
        audioStreamProxy = null
    }
}
