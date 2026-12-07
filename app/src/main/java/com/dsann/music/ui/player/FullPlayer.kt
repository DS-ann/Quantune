package com.dsann.music.ui.player

import com.dsann.music.ui.theme.DsmusicIconButton
import com.dsann.music.ui.theme.DsmusicSurface
import com.dsann.music.ui.theme.DsmusicTextButton
import android.annotation.SuppressLint
import android.app.Activity
import android.Manifest
import android.content.pm.PackageManager
import android.content.Context
import android.content.SharedPreferences
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.Slider
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.ThumbDown
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import com.dsann.music.ui.theme.Icon
import com.dsann.music.ui.theme.IconButton
import com.dsann.music.ui.theme.DsmusicTheme
import com.dsann.music.ui.theme.rememberLyricsInternetAvailable
import com.dsann.music.ui.theme.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dsann.music.MainActivity
import com.dsann.music.ui.SettingsViewModel
import com.dsann.music.ui.explore.QueueSongActionsBottomSheet
import com.dsann.music.R
import com.dsann.music.data.lyrics.LyricLine
import com.dsann.music.data.features.AiLyricsTranslationSettings
import com.dsann.music.data.features.AiLyricsTranslationSettingsStore
import com.dsann.music.data.features.AiLyricsTranslationSession
import com.dsann.music.data.lyrics.LineSyncedLyricTimeline
import com.dsann.music.data.lyrics.LyricsResult
import com.dsann.music.data.collaboration.DsmusicListenTogetherSession
import com.dsann.music.model.SongItem
import com.dsann.music.viewmodel.PlayerSharedViewModel
import com.dsann.music.data.innertube.YouTubeMusic
import com.dsann.music.data.innertube.OnlineArtistRef
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.material.icons.rounded.ChevronRight
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow

/**
 * Compact one-line lyric preview for the portrait full player.
 *
 * Ordinary synced lyrics advance at the next line timestamp. Karaoke lines are
 * presented as whole lines and advance only after the outgoing line's final timed
 * word has completed, reusing the already selected/cached lyric payload.
 */
@Composable
private fun PortraitSyncedLyricPreview(
    lyrics: List<LyricLine>,
    currentSong: SongItem?,
    currentPositionProvider: () -> Int,
    isPlaying: Boolean,
    contentColor: Color,
    accentColor: Color,
    lyricsColorStyle: String,
    lyricsAlignment: String,
    compact: Boolean,
    onLineBoundsChanged: (Rect?) -> Unit,
    onLineNeedsMoreSpace: () -> Unit
) {
    var preparedDisplayTimeline by remember(lyrics) {
        mutableStateOf<List<LineSyncedLyricTimeline.Entry>?>(null)
    }
    LaunchedEffect(lyrics) {
        preparedDisplayTimeline = null
        preparedDisplayTimeline = withContext(Dispatchers.Default) {
            LineSyncedLyricTimeline.build(lyrics)
        }
    }
    val displayTimeline = preparedDisplayTimeline.orEmpty()
    val displayLines = remember(displayTimeline) {
        displayTimeline.map { it.line }
    }
    val isKaraokeLyrics = remember(displayLines) {
        displayLines.any { it.isWordByWord && it.words.isNotEmpty() }
    }
    val timedPositionProvider: () -> Int = remember(currentPositionProvider, isKaraokeLyrics) {
        if (isKaraokeLyrics) {
            {
                (currentPositionProvider().toLong() + DEFAULT_KARAOKE_TIMING_BASE_OFFSET_MS)
                    .coerceIn(0L, Int.MAX_VALUE.toLong())
                    .toInt()
            }
        } else {
            currentPositionProvider
        }
    }
    val songKey = currentSong?.videoId?.takeIf { it.isNotBlank() }
        ?: currentSong?.path?.takeIf { it.isNotBlank() }
        ?: currentSong?.id?.toString()
    val songDurationMs = currentSong?.duration?.takeIf { it > 0L }
    // Queue, widgets and portrait preview share this same first-word/last-word
    // boundary calculation, so karaoke sources advance as whole synced lines.
    val lineCompletionTimes = remember(displayTimeline) {
        displayTimeline.map { it.completionTimeMs }
    }
    val finalWordEndMs = remember(displayTimeline) {
        displayTimeline.lastOrNull()?.lastWordEndMs
    }

    val activeLine by produceState<LineSyncedLyricTimeline.Entry?>(
        initialValue = null,
        songKey,
        displayLines,
        displayTimeline,
        lineCompletionTimes,
        finalWordEndMs,
        songDurationMs,
        isPlaying,
        timedPositionProvider
    ) {
        if (displayLines.isEmpty()) {
            value = null
            return@produceState
        }

        // Retain the active index across clock polls. Re-scan only after a backwards seek.
        var targetIndex = -1
        var previousPositionMs = -1L
        while (true) {
            val positionMs = timedPositionProvider().coerceAtLeast(0).toLong()
            val hasPassedFinalLine =
                (songDurationMs != null && positionMs >= songDurationMs) ||
                    (finalWordEndMs != null && positionMs > finalWordEndMs + 1000L)

            if (positionMs < displayTimeline.first().startTimeMs || hasPassedFinalLine) {
                targetIndex = -1
            } else {
                if (targetIndex < 0 || positionMs < previousPositionMs) {
                    targetIndex = 0
                }
                while (
                    targetIndex < displayLines.lastIndex &&
                    positionMs >= lineCompletionTimes[targetIndex]
                ) {
                    targetIndex += 1
                }
            }
            previousPositionMs = positionMs

            val nextLine = displayTimeline.getOrNull(targetIndex)
            if (value != nextLine) value = nextLine

            // Poll the native playback clock without driving per-frame recomposition.
            delay(
                if (android.os.Build.VERSION.SDK_INT <= android.os.Build.VERSION_CODES.M) {
                    84L
                } else if (isPlaying) {
                    48L
                } else {
                    84L
                }
            )
        }
    }

    val activeLineText = activeLine?.line?.content?.trim()?.takeIf { it.isNotEmpty() }
    val previewTextAlign = when (lyricsAlignment) {
        "Left" -> androidx.compose.ui.text.style.TextAlign.Start
        "Center" -> androidx.compose.ui.text.style.TextAlign.Center
        else -> if (activeLine?.line?.isRightAligned == true) {
            androidx.compose.ui.text.style.TextAlign.End
        } else {
            androidx.compose.ui.text.style.TextAlign.Start
        }
    }

    LaunchedEffect(activeLineText) {
        if (activeLineText.isNullOrBlank()) onLineBoundsChanged(null)
    }

    if (!activeLineText.isNullOrBlank()) {
        val baseFontSize = if (compact) 13f else 16f
        // Let Compose derive the line box from the selected font's real metrics.
        // A manually constrained line height combined with disabled font padding can
        // clip descenders and the lower edge of glyphs on some Android font renderers.
        val previewTextStyle = DsmusicTheme.typography.bodyLarge.copy(
            fontWeight = FontWeight.SemiBold,
            fontSize = baseFontSize.sp,
            textAlign = previewTextAlign,
            brush = if (lyricsColorStyle == "Home Studio Gradient") {
                dsmusicKaraokeHighlightBrush(DsmusicTheme.colorScheme.background)
            } else {
                null
            }
        )
        BoxWithConstraints(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp),
            contentAlignment = Alignment.Center
        ) {
            val textMeasurer = rememberTextMeasurer()
            val density = LocalDensity.current
            val availableWidthPx = with(density) {
                maxWidth.roundToPx()
            }.coerceAtLeast(1)
            val availableHeightPx = with(density) {
                maxHeight.roundToPx()
            }.coerceAtLeast(1)

            // Check the preferred size before rendering. If the current weighted slot
            // is too short, the parent reallocates space from the spacer above the title.
            val preferredLineHeightPx = remember(
                activeLineText,
                availableWidthPx,
                lyricsColorStyle,
                contentColor,
                compact,
                previewTextAlign
            ) {
                textMeasurer.measure(
                    text = activeLineText.orEmpty(),
                    style = previewTextStyle,
                    constraints = Constraints(maxWidth = availableWidthPx),
                    softWrap = false,
                    maxLines = 1,
                    overflow = TextOverflow.Clip
                ).size.height
            }
            LaunchedEffect(activeLineText, availableHeightPx, preferredLineHeightPx, compact) {
                if (
                    !compact &&
                    !activeLineText.isNullOrBlank() &&
                    preferredLineHeightPx > availableHeightPx
                ) {
                    onLineNeedsMoreSpace()
                }
            }

            // Fit to both the real width and height of the lyric slot. This prevents
            // clipping even when the player is shown in a short or resized window.
            val fittedText = remember(
                activeLineText,
                availableWidthPx,
                availableHeightPx,
                lyricsColorStyle,
                contentColor,
                compact,
                previewTextAlign
            ) {
                // Start from the normal preview size, then adapt to the actual
                // measured slot height. This handles short windows and unusual font/
                // display scaling without allowing the lyric to extend into controls.
                val heightFitSize = (baseFontSize *
                    (availableHeightPx.toFloat() /
                        with(density) { baseFontSize.sp.toPx() }.coerceAtLeast(1f))
                    .coerceAtMost(1f)).coerceIn(9f, baseFontSize)
                var candidateSize = heightFitSize
                fun measureAt(size: Float) = textMeasurer.measure(
                    text = activeLineText.orEmpty(),
                    style = previewTextStyle.copy(fontSize = size.sp),
                    constraints = Constraints(
                        maxWidth = availableWidthPx,
                        maxHeight = availableHeightPx
                    ),
                    softWrap = false,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                var measured = measureAt(candidateSize)
                // Long text is kept on one line; reduce the font progressively
                // before relying on ellipsis, while preserving a readable lower bound.
                while (measured.hasVisualOverflow && candidateSize > 9f) {
                    candidateSize = (candidateSize - 0.5f).coerceAtLeast(9f)
                    measured = measureAt(candidateSize)
                }
                candidateSize to (availableWidthPx > 0 && availableHeightPx > 0)
            }
            LaunchedEffect(activeLineText, fittedText.second) {
                if (activeLineText.isNullOrBlank() || !fittedText.second) {
                    onLineBoundsChanged(null)
                }
            }

            val activeLyricsTextLayout = remember(activeLineText, fittedText.first, availableWidthPx) {
                androidx.compose.runtime.mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null)
            }

            if (fittedText.second) LyricsText(
                text = activeLineText.orEmpty(),
                style = previewTextStyle.copy(fontSize = fittedText.first.sp),
                color = when (lyricsColorStyle) {
                    "Home Studio Gradient" -> Color.Unspecified
                    "UI Matching" -> uiMatchingLyricsColor(
                        accentColor,
                        DsmusicTheme.colorScheme.background
                    )
                    "White" -> if (DsmusicTheme.colorScheme.background.luminance() >= 0.5f) {
                        DsmusicTheme.colorScheme.onSurface
                    } else Color.White
                    else -> contentColor
                },
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                outlineWidth = 0.dp,
                onTextLayout = { activeLyricsTextLayout.value = it },
                textAlign = previewTextAlign,
                modifier = Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth()
                    .onGloballyPositioned { coordinates ->
                    val position = coordinates.positionInRoot()
                    onLineBoundsChanged(
                        Rect(
                            position.x,
                            position.y,
                            position.x + coordinates.size.width.toFloat(),
                            position.y + coordinates.size.height.toFloat()
                        )
                    )
                }
            )
        }
    }
}

@Composable
private fun LandscapePlayerDetailsPane(
    modifier: Modifier = Modifier,
    syncedLyrics: List<LyricLine>?,
    plainLyrics: String?,
    isLyricsLoading: Boolean,
    lyricsError: Throwable?,
    currentSong: SongItem?,
    currentPositionProvider: () -> Int,
    playbackSpeedProvider: () -> Float,
    isPlaying: Boolean,
    contentColor: Color,
    secondaryColor: Color,
    accentColor: Color,
    selectedProvider: String?,
    providerResults: Map<String, LyricsResult>,
    sourcePickerBackgroundBrush: Brush,
    lyricsColorStyle: String = "Home Studio Gradient",
    onProviderSelected: (String) -> Unit,
    onSeekTo: (Int) -> Unit,
    onFetchLyrics: () -> Unit,
    onRetryLyrics: () -> Unit
) {
    var showProviderPicker by remember { mutableStateOf(false) }
    var landscapeLyricsContentReady by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(120L)
        landscapeLyricsContentReady = true
    }
    val panelShape = RoundedCornerShape(24.dp)

    val context = LocalContext.current
    val translationSettingsStore = remember(context) {
        AiLyricsTranslationSettingsStore(context)
    }
    var translationSettings by remember(translationSettingsStore) {
        mutableStateOf(AiLyricsTranslationSettings(enabled = false))
    }
    var translationEnabled by remember { mutableStateOf(false) }
    LaunchedEffect(translationSettingsStore) {
        val loadedSettings = withContext(Dispatchers.IO) {
            translationSettingsStore.load()
        }
        translationSettings = loadedSettings
        translationEnabled = loadedSettings.enabled
    }
    // Do not join and hash the entire lyrics payload on the UI thread while the
    // two-pane player is being created after a rotation.
    var translationSource by remember { mutableStateOf("") }
    var translationKey by remember { mutableStateOf<String?>(null) }
    var translationSourceReady by remember { mutableStateOf(false) }
    val translationCache by AiLyricsTranslationSession.entries.collectAsStateWithLifecycle()
    val cachedTranslation = translationKey?.let { translationCache[it] }
    val translationPreferences = remember(context) {
        context.applicationContext.getSharedPreferences(
            "lyrics_translation_settings",
            Context.MODE_PRIVATE
        )
    }

    LaunchedEffect(
        currentSong?.id,
        syncedLyrics,
        plainLyrics,
        translationSettings,
        translationEnabled
    ) {
        translationSourceReady = false
        translationSource = ""
        translationKey = null
        if (!translationEnabled) {
            translationSourceReady = true
            return@LaunchedEffect
        }

        val prepared = withContext(Dispatchers.Default) {
            val source = when {
                !syncedLyrics.isNullOrEmpty() -> syncedLyrics.joinToString("\n") { line ->
                    line.content.ifBlank { line.words.joinToString("") { word -> word.text } }
                }
                !plainLyrics.isNullOrBlank() -> plainLyrics.orEmpty()
                else -> ""
            }
            val key = currentSong?.id?.takeIf { source.isNotBlank() }?.let { songId ->
                AiLyricsTranslationSession.cacheKey(songId, source, translationSettings)
            }
            source to key
        }
        translationSource = prepared.first
        translationKey = prepared.second
        translationSourceReady = true
    }

    var translatedSyncedLyrics by remember(currentSong?.id) {
        mutableStateOf<List<LyricLine>?>(null)
    }
    LaunchedEffect(currentSong?.id, syncedLyrics, cachedTranslation) {
        translatedSyncedLyrics = if (cachedTranslation != null) {
            withContext(Dispatchers.Default) {
                AiLyricsTranslationSession.mapToSyncedLines(
                    syncedLyrics,
                    cachedTranslation.translatedText
                )
            }
        } else {
            null
        }
    }

    var showTranslatedLyrics by remember(currentSong?.id, translationKey) {
        mutableStateOf(cachedTranslation != null)
    }
    var translationBusy by remember { mutableStateOf(false) }
    var translationMessage by remember { mutableStateOf("") }
    val translationScope = rememberCoroutineScope()

    DisposableEffect(translationPreferences) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { preferences, key ->
            if (key == "enabled") {
                translationEnabled = preferences.getBoolean("enabled", true)
                if (!translationEnabled) {
                    showTranslatedLyrics = false
                    translationMessage = ""
                }
            }
        }
        translationPreferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose {
            translationPreferences.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }
    LaunchedEffect(cachedTranslation) {
        if (cachedTranslation != null) {
            showTranslatedLyrics = true
        }
    }
    val requestTranslation: () -> Unit = {
        when {
            !translationEnabled -> translationMessage = "Enable translation in Settings → Playback."
            translationBusy -> Unit
            !translationSourceReady -> translationMessage = "Preparing lyrics for translation…"
            cachedTranslation != null -> showTranslatedLyrics = !showTranslatedLyrics
            currentSong == null || translationSource.isBlank() ->
                translationMessage = "Load lyrics before translating."
            else -> {
                translationBusy = true
                translationMessage = "Translating…"
                translationScope.launch {
                    try {
                        val result = AiLyricsTranslationSession.translate(
                            context = context,
                            songId = currentSong.id,
                            source = translationSource
                        )
                        showTranslatedLyrics = true
                        translationMessage = "Translated with ${result.provider}."
                    } catch (error: Exception) {
                        translationMessage = error.message ?: "Lyrics translation failed."
                    } finally {
                        translationBusy = false
                    }
                }
            }
        }
    }
    Column(
        modifier = modifier
            .background(contentColor.copy(alpha = 0.035f), panelShape)
            .padding(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "LYRICS",
                color = accentColor,
                fontWeight = FontWeight.Bold,
                style = DsmusicTheme.typography.labelLarge
            )
            Spacer(Modifier.weight(1f))
            if (translationEnabled) {
                DsmusicIconButton(
                    onClick = requestTranslation,
                    enabled = !translationBusy
                ) {
                    Icon(
                        Icons.Rounded.Translate,
                        contentDescription = if (showTranslatedLyrics) "Show original lyrics" else "Translate lyrics",
                        tint = if (showTranslatedLyrics) accentColor else contentColor
                    )
                }
            }
            DsmusicIconButton(onClick = { showProviderPicker = true }) {
                Icon(Icons.Rounded.MoreVert, contentDescription = "Choose lyrics source")
            }
            Text(
                text = currentSong?.artist.orEmpty(),
                color = secondaryColor,
                style = DsmusicTheme.typography.labelSmall,
                maxLines = 1
            )
        }

        if (translationMessage.isNotBlank()) {
            Text(
                translationMessage,
                color = secondaryColor,
                style = DsmusicTheme.typography.labelSmall,
                maxLines = 1
            )
        }
        Spacer(Modifier.height(10.dp))

        PlayerLyricsContent(
            currentSong = currentSong,
            syncedLyrics = if (showTranslatedLyrics) translatedSyncedLyrics else syncedLyrics,
            plainLyrics = if (showTranslatedLyrics && translatedSyncedLyrics == null) {
                cachedTranslation?.translatedText ?: plainLyrics
            } else {
                plainLyrics
            },
            isLoading = isLyricsLoading,
            isPlaying = isPlaying,
            lyricsError = lyricsError,
            currentPositionProvider = currentPositionProvider,
            playbackSpeedProvider = playbackSpeedProvider,
            contentReady = landscapeLyricsContentReady,
            contentColor = contentColor,
            dynamicAccentColor = accentColor,
            lyricsColorStyle = lyricsColorStyle,
            onRetryLyrics = onRetryLyrics,
            onFetchLyrics = onFetchLyrics,
            onSeekTo = onSeekTo,
            selectedProvider = selectedProvider,
            providerResults = providerResults,
            modifier = Modifier.fillMaxSize()
        )
    }

    if (showProviderPicker) {
        LyricsProviderPickerSheet(
            providerResults = providerResults,
            selectedProvider = selectedProvider,
            onProviderSelected = onProviderSelected,
            onRefindClick = onRetryLyrics,
            accentColor = accentColor,
            contentColor = contentColor,
            backgroundBrush = sourcePickerBackgroundBrush,
            onDismissRequest = { showProviderPicker = false }
        )
    }
}

/**
 * Stateful wrapper for the FullPlayer UI component.
 * Decouples the UI component from ViewModel, Activity, and direct permission handling.
 */

@Composable
fun FullPlayerScreen(
    activity: MainActivity,
    viewModel: PlayerSharedViewModel,
    uiState: PlayerUiState,
    songList: List<SongItem>,
    accentColor: Color,
    context: Context,
    onCollapse: () -> Unit,
    onNavigateToListenTogether: () -> Unit,
    dragModifier: Modifier = Modifier,
    isPlayerVisible: Boolean,
    modifier: Modifier = Modifier,
    onVisualizerVisibilityChanged: (Boolean) -> Unit = {},
    onPlayPauseCenterY: (Float) -> Unit = {},
    onHalfPaneArtworkBoundsChanged: (Rect?) -> Unit = {}
) {
    val listenTogetherRole by DsmusicListenTogetherSession.client.role.collectAsStateWithLifecycle()
    val queueSongs by viewModel.songList.collectAsStateWithLifecycle()
    val activeQueueSong by viewModel.currentSong.collectAsStateWithLifecycle()
    val shuffleEnabled by viewModel.isShuffleEnabled.collectAsStateWithLifecycle()
    val repeatMode by viewModel.repeatMode.collectAsStateWithLifecycle()
    val queueNavigationRevision by viewModel.queueNavigationRevision.collectAsStateWithLifecycle()
    val canSkipPrevious = remember(
        listenTogetherRole, queueSongs, activeQueueSong, shuffleEnabled, repeatMode,
        queueNavigationRevision
    ) {
        listenTogetherRole != "GUEST" && viewModel.canPlayPreviousSong()
    }
    val canSkipNext = remember(
        listenTogetherRole, queueSongs, activeQueueSong, shuffleEnabled, repeatMode,
        queueNavigationRevision
    ) {
        listenTogetherRole != "GUEST" && viewModel.canPlayNextSong()
    }
    val isLyricsModeEnabled by viewModel.isLyricsModeEnabled.collectAsStateWithLifecycle()
    val syncedLyrics by viewModel.syncedLyrics.collectAsStateWithLifecycle()
    val plainLyrics by viewModel.plainLyrics.collectAsStateWithLifecycle()
    val isLyricsLoading by viewModel.isLyricsLoading.collectAsStateWithLifecycle()
    val lyricsError by viewModel.lyricsError.collectAsStateWithLifecycle()
    val providerResults by viewModel.providerResults.collectAsStateWithLifecycle()
    val selectedProvider by viewModel.selectedProvider.collectAsStateWithLifecycle()
    // Read the service's live ExoPlayer clock for lyrics only. The general-purpose
    // currentPosition StateFlow remains throttled on older devices to protect UI performance.
    val lyricsAudioService by viewModel.audioServiceState.collectAsStateWithLifecycle()
    val currentPositionProvider: () -> Int = remember(viewModel, lyricsAudioService) {
        { lyricsAudioService?.getCurrentPositionForLyrics() ?: viewModel.currentPosition.value }
    }
    val playbackSpeedProvider: () -> Float = remember(lyricsAudioService) {
        { lyricsAudioService?.getPlaybackSpeedForLyrics() ?: 1f }
    }
    val customizeViewModel: SettingsViewModel =
        androidx.lifecycle.viewmodel.compose.viewModel(viewModelStoreOwner = activity)
    val playerLayout by customizeViewModel.playerLayout.collectAsStateWithLifecycle()
    val playerArtworkScale by customizeViewModel.playerArtworkScale.collectAsStateWithLifecycle()
    val playerButtonsPill by customizeViewModel.playerButtonsPill.collectAsStateWithLifecycle()
    val playerButtons by customizeViewModel.playerButtons.collectAsStateWithLifecycle()
    val playerTitleAlign by customizeViewModel.playerTitleAlign.collectAsStateWithLifecycle()
    val playerTitleSize by customizeViewModel.playerTitleSize.collectAsStateWithLifecycle()
    val playerTitleWeight by customizeViewModel.playerTitleWeight.collectAsStateWithLifecycle()
    val playerTitleScroll by customizeViewModel.playerTitleScroll.collectAsStateWithLifecycle()
    val playerTimes by customizeViewModel.playerTimes.collectAsStateWithLifecycle()
    val scrubberStyle by customizeViewModel.scrubberStyle.collectAsStateWithLifecycle()
    val scrubberColor by customizeViewModel.scrubberColor.collectAsStateWithLifecycle()
    val visualizerStyle by customizeViewModel.visualizerStyle.collectAsStateWithLifecycle()
    val visualizerColorStyle by customizeViewModel.visualizerColorStyle.collectAsStateWithLifecycle()
    val playerBackgroundStyle by customizeViewModel.playerBackgroundStyle.collectAsStateWithLifecycle()
    val playerButtonStyle by customizeViewModel.playerButtonStyle.collectAsStateWithLifecycle()
    val scrubberThickness by customizeViewModel.scrubberThickness.collectAsStateWithLifecycle()
    val scrubberThumbStyle by customizeViewModel.scrubberThumbStyle.collectAsStateWithLifecycle()
    val lyricsColorStyle by customizeViewModel.lyricsColorStyle.collectAsStateWithLifecycle()
    val lyricsAlignment by customizeViewModel.lyricsAlignment.collectAsStateWithLifecycle()
    val lyricsFontFamily by customizeViewModel.lyricsFontFamily.collectAsStateWithLifecycle()
    val showSyncedLyricsInPlayer by customizeViewModel.showSyncedLyricsInPlayer.collectAsStateWithLifecycle()

    // Legacy layout values are normalized to Standard; lyrics are entered only through
    // the explicit Lyrics action, never by opening the mini player.

    // Handle back button when lyrics mode is enabled
    BackHandler(enabled = isLyricsModeEnabled) {
        viewModel.setLyricsModeEnabled(false)
    }

    FullPlayer(
        viewModel = viewModel,
        uiState = uiState,
        songList = songList,
        accentColor = accentColor,
        isLyricsModeEnabled = isLyricsModeEnabled,
        syncedLyrics = syncedLyrics,
        plainLyrics = plainLyrics,
        isLyricsLoading = isLyricsLoading,
        lyricsError = lyricsError,
        providerResults = providerResults,
        selectedProvider = selectedProvider,
        playerLayout = playerLayout,
        playerArtworkScale = playerArtworkScale,
        playerButtonsPill = playerButtonsPill,
        playerButtons = playerButtons,
        playerTitleAlign = playerTitleAlign,
        playerTitleSize = playerTitleSize,
        playerTitleWeight = playerTitleWeight,
        playerTitleScroll = playerTitleScroll,
        playerTimes = playerTimes,
        scrubberStyle = scrubberStyle,
        scrubberColor = scrubberColor,
        visualizerStyle = visualizerStyle,
        visualizerColorStyle = visualizerColorStyle,
        onVisualizerStyleChange = { customizeViewModel.setVisualizerStyle(it) },
        onVisualizerColorStyleChange = { customizeViewModel.setVisualizerColorStyle(it) },
        playerBackgroundStyle = playerBackgroundStyle,
        playerButtonStyle = playerButtonStyle,
        lyricsColorStyle = lyricsColorStyle,
        lyricsAlignment = lyricsAlignment,
        lyricsFontFamily = lyricsFontFamily,
        scrubberThickness = scrubberThickness,
        scrubberThumbStyle = scrubberThumbStyle,
        showSyncedLyricsInPlayer = showSyncedLyricsInPlayer,
        onProviderSelected = { viewModel.selectLyricsProvider(it) },
        currentPositionProvider = currentPositionProvider,
        playbackSpeedProvider = playbackSpeedProvider,
        currentPositionFlow = viewModel.currentPosition,
        isPlayerVisible = isPlayerVisible,
        onCollapse = onCollapse,
        onNavigateToListenTogether = onNavigateToListenTogether,
        onPlayPauseClick = {
            if (uiState.isPlaying) viewModel.pauseAudio() else viewModel.playAudio()
        },
        onPreviousClick = {
            viewModel.playPreviousSong()
        },
        onNextClick = {
            viewModel.playNextSong(force = true, allowAutoplayIfNoNext = false)
        },
        onLyricsModeChanged = { enabled ->
            viewModel.setLyricsModeEnabled(enabled)
        },
        onFetchLyrics = {
            viewModel.fetchLyricsForCurrentSong()
        },
        onRetryLyrics = {
            viewModel.retryLyrics()
        },
        onSeekTo = { position ->
            viewModel.seekTo(position)
        },
        onFavoriteClick = {
            viewModel.toggleFavorite()
        },
        onDislikeClick = {
            viewModel.toggleDislike()
        },
        onArtistClick = { artistId, artistName ->
            onCollapse()
            activity.showArtistPage(artistId, artistName)
        },
        dragModifier = dragModifier,
        modifier = modifier,
        onVisualizerVisibilityChanged = onVisualizerVisibilityChanged,
        onPlayPauseCenterY = onPlayPauseCenterY,
        onHalfPaneArtworkBoundsChanged = onHalfPaneArtworkBoundsChanged,
        canSkipPrevious = canSkipPrevious,
        canSkipNext = canSkipNext
    )
}

/**
 * Purely stateless UI representation of the Full Player.
 * Does not depend on ViewModels or Activities, ensuring great previewability and testability.
 */
@SuppressLint("ConfigurationScreenWidthHeight")

@Composable
fun FullPlayer(
    viewModel: PlayerSharedViewModel,
    uiState: PlayerUiState,
    songList: List<SongItem>,
    accentColor: Color,
    isLyricsModeEnabled: Boolean,
    syncedLyrics: List<LyricLine>?,
    plainLyrics: String?,
    isLyricsLoading: Boolean,
    lyricsError: Throwable?,
    currentPositionProvider: () -> Int,
    playbackSpeedProvider: () -> Float,
    currentPositionFlow: StateFlow<Int>,
    isPlayerVisible: Boolean,
    onCollapse: () -> Unit,
    onNavigateToListenTogether: () -> Unit,
    onPlayPauseClick: () -> Unit,
    onPreviousClick: () -> Unit,
    onNextClick: () -> Unit,
    onLyricsModeChanged: (Boolean) -> Unit,
    onFetchLyrics: () -> Unit,
    onRetryLyrics: () -> Unit,
    onSeekTo: (Int) -> Unit,
    onFavoriteClick: () -> Unit,
    onDislikeClick: () -> Unit,
    providerResults: Map<String, LyricsResult>,
    selectedProvider: String?,
    playerLayout: String = "Standard",
    playerArtworkScale: Float = 1f,
    playerButtonsPill: Boolean = true,
    playerButtons: List<String> = listOf(
        "lyrics", "video", "queue", "share", "download", "listen_together", "repeat", "visualizer"
    ),
    playerTitleAlign: String = "Left",
    playerTitleSize: String = "Medium",
    playerTitleWeight: String = "Bold",
    playerTitleScroll: Boolean = true,
    playerTimes: String = "Both",
    scrubberStyle: String = "Waveform",
    scrubberColor: String = "Accent",
    visualizerStyle: String = "Bars (16)",
    visualizerColorStyle: String = "Gradient (Horizontal)",
    onVisualizerStyleChange: (String) -> Unit = {},
    onVisualizerColorStyleChange: (String) -> Unit = {},
    playerBackgroundStyle: String = "Artwork",
    playerButtonStyle: String = "Pill",
    lyricsColorStyle: String = "Home Studio Gradient",
    lyricsAlignment: String = "Original",
    lyricsFontFamily: String = "Sans",
    scrubberThickness: Float = 1.5f,
    scrubberThumbStyle: String = "Auto",
    showSyncedLyricsInPlayer: Boolean = true,
    onProviderSelected: (String) -> Unit,
    onArtistClick: (String?, String) -> Unit = { _, _ -> },
    dragModifier: Modifier = Modifier,
    modifier: Modifier = Modifier,
    onVisualizerVisibilityChanged: (Boolean) -> Unit = {},
    onPlayPauseCenterY: (Float) -> Unit = {},
    onHalfPaneArtworkBoundsChanged: (Rect?) -> Unit = {},
    canSkipPrevious: Boolean = true,
    canSkipNext: Boolean = true
) {
    val isDark = DsmusicTheme.colorScheme.background.luminance() < 0.5f
    val contentColor = if (isDark) Color.White else Color.Black
    // Light mode uses black glyphs on white control surfaces; dark mode reverses them.
    val playerButtonColor = if (isDark) Color.Black else Color.White
    val playerButtonContentColor = if (isDark) Color.White else Color.Black
    val contentSecondary = contentColor.copy(alpha = 0.6f)
    var showFullScreenVisualizer by remember { mutableStateOf(false) }
    var showPlainLyricsPage by remember { mutableStateOf(false) }
    // Use the ViewModel's artwork-tap mode directly in this frame. Mirroring it
    // through LaunchedEffect used to add an unnecessary composition turn before the
    // fullscreen page appeared, which made cover taps feel inconsistent on slower devices.
    val showLyricsPage = showPlainLyricsPage || isLyricsModeEnabled

    // Orientation changes on low-memory Android devices can stall the first hardware
    // redraw. Stop the player's continuous vsync-driven updates until the new window
    // geometry has settled, then resume the normal playback clock.
    val windowOrientation = androidx.compose.ui.platform.LocalConfiguration.current.orientation
    var settledWindowOrientation by remember { mutableStateOf(windowOrientation) }
    var suppressQueueForRotation by remember { mutableStateOf(false) }
    val orientationChangeDetected = settledWindowOrientation != windowOrientation
    val orientationTransitionActive = orientationChangeDetected || suppressQueueForRotation
    LaunchedEffect(windowOrientation) {
        if (settledWindowOrientation != windowOrientation) {
            if (windowOrientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) {
                // Landscape is the player-only layout: dismiss any lyrics surface carried
                // over from portrait and leave the player in its normal playback mode.
                showPlainLyricsPage = false
                onLyricsModeChanged(false)
            }
            suppressQueueForRotation = true
            viewModel.setQueueExpanded(false)
            delay(450L)
            settledWindowOrientation = windowOrientation
            suppressQueueForRotation = false
        }
    }

    val playerFrameTimeNanos = rememberAppAnimationFrameTimeNanos(
        // Stop hidden overlays and pause frame-driven recompositions during rotation.
        active = isPlayerVisible && uiState.isPlaying &&
            !showFullScreenVisualizer && !isLyricsModeEnabled && !showPlainLyricsPage &&
            !orientationTransitionActive
    )
    val artistOptions = remember(
        uiState.currentSong?.artistRefs,
        uiState.currentSong?.artist,
        uiState.currentSong?.artistId
    ) {
        val current = uiState.currentSong
        val linked = current?.artistRefs.orEmpty().filter { it.name.isNotBlank() }
        if (linked.isNotEmpty()) {
            linked.distinctBy { it.id ?: it.name.trim().lowercase() }
        } else {
            val names = current?.artist.orEmpty().split(
                Regex(",\\s*|\\s*•\\s*|\\s*&\\s*|\\s+and\\s+|\\s+feat\\.?\\s+|\\s+ft\\.?\\s+", RegexOption.IGNORE_CASE)
            ).map { it.trim() }.filter { it.isNotBlank() }.distinctBy { it.lowercase() }
            names.mapIndexed { index, name ->
                OnlineArtistRef(name, if (index == 0) current?.artistId else null)
            }
        }
    }
    var showArtistPicker by remember(uiState.currentSong?.id) { mutableStateOf(false) }

    val dynamicAccentColor = remember(accentColor, isDark) {
        val hsl = FloatArray(3)
        androidx.core.graphics.ColorUtils.colorToHSL(accentColor.toArgb(), hsl)
        if (hsl[1] < 0.08f) {
            // Monochromatic / Grayscale
            if (isDark) Color.White else Color(0xFF1C1B1F)
        } else {
            if (isDark) {
                accentColor
            } else {
                hsl[2] = hsl[2].coerceAtMost(0.45f)
                hsl[1] = hsl[1].coerceAtLeast(0.6f)
                Color(androidx.core.graphics.ColorUtils.HSLToColor(hsl))
            }
        }
    }
    val lyricsTextColor = when (lyricsColorStyle) {
        "White" -> Color.White
        "UI Matching" -> DsmusicTheme.colorScheme.onSurface
        else -> contentColor
    }
    val lyricsSecondaryColor = lyricsTextColor.copy(alpha = if (lyricsColorStyle == "White") 0.68f else 0.58f)
    val lyricsAccentColor = when (lyricsColorStyle) {
        "White" -> Color.White
        "UI Matching" -> DsmusicTheme.colorScheme.primary
        else -> dynamicAccentColor
    }

    // Matching Theme mode uses a neutral grey player surface in both theme variants.
    val themePlayerBackground = if (isDark) Color(0xFF484848) else Color(0xFFE8E8E8)
    val backgroundBrush = remember(
        uiState.playerBackgroundColor,
        isDark,
        playerBackgroundStyle,
        themePlayerBackground
    ) {
        val playerColor = Color(uiState.playerBackgroundColor)
        val finalColor = deriveArtworkSurfaceColor(
            sourceColor = playerColor,
            isDark = isDark,
            darkLightness = 0.235f,
            lightLightness = 0.835f,
            darkSaturationRange = 0.32f..0.54f,
            lightSaturationRange = 0.30f..0.48f
        )
        if (playerBackgroundStyle == "Theme") {
            androidx.compose.ui.graphics.SolidColor(themePlayerBackground)
        } else {
            androidx.compose.ui.graphics.SolidColor(finalColor)
        }
    }

    val playerProgressBackgroundColor = remember(
        uiState.playerBackgroundColor,
        isDark,
        playerBackgroundStyle,
        themePlayerBackground
    ) {
        val derivedArtworkSurface = deriveArtworkSurfaceColor(
            sourceColor = Color(uiState.playerBackgroundColor),
            isDark = isDark,
            darkLightness = 0.235f,
            lightLightness = 0.835f,
            darkSaturationRange = 0.32f..0.54f,
            lightSaturationRange = 0.30f..0.48f
        )
        if (playerBackgroundStyle == "Theme") themePlayerBackground else derivedArtworkSurface
    }

    val hasLyrics = !syncedLyrics.isNullOrEmpty() || !plainLyrics.isNullOrBlank()
    val currentSongId = uiState.currentSong?.id
    val audioService by viewModel.audioServiceState.collectAsStateWithLifecycle()
    val isVideoMode by viewModel.isVideoMode.collectAsStateWithLifecycle()
    val videoPlaybackMetadata by viewModel.videoPlaybackMetadata.collectAsStateWithLifecycle()
    var showSongInfoDialog by remember { mutableStateOf(false) }
    var selectedQueueSongForMenu by remember { mutableStateOf<SongItem?>(null) }
    val context = LocalContext.current
    val playerOnlineStreamMetadata by produceState<OnlineStreamMetadata?>(
        initialValue = null,
        key1 = listOf(
            currentSongId,
            uiState.currentSong?.videoId,
            isVideoMode,
            uiState.currentSong?.isCachedTrack,
            uiState.currentSong?.isDownloadedOffline
        )
    ) {
        value = null
        val song = uiState.currentSong
        val videoId = song?.videoId?.takeIf { it.isNotBlank() }
        if (!isVideoMode && videoId != null &&
            song?.isDownloadedOffline != true && song?.isCachedTrack != true
        ) {
            value = withContext(Dispatchers.IO) {
                OnlineStreamMetadataReader.read(videoId)
            }
        }
    }

    // Keep lyric timing corrections per track. A positive value delays lyric
    // activation; a negative value advances it. Audio position and seeking remain untouched.
    val lyricsSyncPreferences = remember(context) {
        context.applicationContext.getSharedPreferences("lyrics_sync_offsets", Context.MODE_PRIVATE)
    }
    val lyricsSyncOffsetState = remember(currentSongId, lyricsSyncPreferences) {
        mutableStateOf(currentSongId?.let { lyricsSyncPreferences.getInt(it.toString(), 0) } ?: 0)
    }
    val lyricsSyncOffsetMs by lyricsSyncOffsetState
    val updateLyricsSyncOffset: (Int) -> Unit = { requested ->
        val corrected = requested.coerceIn(-30_000, 30_000)
        lyricsSyncOffsetState.value = corrected
        currentSongId?.let { songId ->
            lyricsSyncPreferences.edit().putInt(songId.toString(), corrected).apply()
        }
    }
    // Read the state holder at invocation time so press-and-hold repeats accumulate
    // instead of repeatedly applying a stale captured value.
    val stepLyricsSyncOffset: (Int) -> Unit = { delta ->
        updateLyricsSyncOffset(lyricsSyncOffsetState.value + delta)
    }
    val lyricsPositionProvider: () -> Int = remember(currentPositionProvider, lyricsSyncOffsetMs) {
        {
            (currentPositionProvider().toLong() - lyricsSyncOffsetMs.toLong())
                .coerceIn(0L, Int.MAX_VALUE.toLong())
                .toInt()
        }
    }

    // One translation controller is shared by the inline preview and full-screen page.
    val lyricsTranslationSettingsStore = remember(context) {
        AiLyricsTranslationSettingsStore(context)
    }
    var lyricsTranslationSettings by remember(lyricsTranslationSettingsStore) {
        mutableStateOf(AiLyricsTranslationSettings(enabled = false))
    }
    var lyricsTranslationEnabled by remember { mutableStateOf(false) }
    LaunchedEffect(lyricsTranslationSettingsStore) {
        val loaded = withContext(Dispatchers.IO) {
            lyricsTranslationSettingsStore.load()
        }
        lyricsTranslationSettings = loaded
        lyricsTranslationEnabled = loaded.enabled
    }

    var translationSource by remember(currentSongId) { mutableStateOf("") }
    var translationKey by remember(currentSongId) { mutableStateOf<String?>(null) }
    var translationSourceReady by remember(currentSongId) { mutableStateOf(false) }
    val translationCache by AiLyricsTranslationSession.entries.collectAsStateWithLifecycle()
    val cachedTranslation = translationKey?.let { translationCache[it] }
    val lyricsTranslationPreferences = remember(context) {
        context.applicationContext.getSharedPreferences(
            "lyrics_translation_settings",
            Context.MODE_PRIVATE
        )
    }

    LaunchedEffect(
        currentSongId,
        syncedLyrics,
        plainLyrics,
        lyricsTranslationSettings,
        lyricsTranslationEnabled
    ) {
        translationSourceReady = false
        translationSource = ""
        translationKey = null
        if (!lyricsTranslationEnabled) {
            translationSourceReady = true
            return@LaunchedEffect
        }

        val prepared = withContext(Dispatchers.Default) {
            val source = when {
                !syncedLyrics.isNullOrEmpty() -> syncedLyrics.joinToString("\n") { line ->
                    line.content.ifBlank { line.words.joinToString("") { word -> word.text } }
                }
                !plainLyrics.isNullOrBlank() -> plainLyrics.orEmpty()
                else -> ""
            }
            val key = currentSongId?.takeIf { source.isNotBlank() }?.let { songId ->
                AiLyricsTranslationSession.cacheKey(songId, source, lyricsTranslationSettings)
            }
            source to key
        }
        translationSource = prepared.first
        translationKey = prepared.second
        translationSourceReady = true
    }

    var translatedSyncedLyrics by remember(currentSongId) {
        mutableStateOf<List<LyricLine>?>(null)
    }
    LaunchedEffect(currentSongId, syncedLyrics, cachedTranslation) {
        translatedSyncedLyrics = if (cachedTranslation != null) {
            withContext(Dispatchers.Default) {
                AiLyricsTranslationSession.mapToSyncedLines(
                    syncedLyrics,
                    cachedTranslation.translatedText
                )
            }
        } else {
            null
        }
    }

    var showTranslatedLyrics by remember(currentSongId, translationKey) {
        mutableStateOf(cachedTranslation != null)
    }
    var translationBusy by remember(currentSongId) { mutableStateOf(false) }
    var translationMessage by remember(currentSongId) { mutableStateOf("") }
    val translationScope = rememberCoroutineScope()

    DisposableEffect(lyricsTranslationPreferences) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { preferences, key ->
            if (key == "enabled") {
                lyricsTranslationEnabled = preferences.getBoolean("enabled", true)
                if (!lyricsTranslationEnabled) {
                    showTranslatedLyrics = false
                    translationMessage = ""
                }
            }
        }
        lyricsTranslationPreferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose {
            lyricsTranslationPreferences.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }

    LaunchedEffect(cachedTranslation) {
        if (cachedTranslation != null) showTranslatedLyrics = true
    }

    val requestLyricsTranslation: () -> Unit = {
        val translationSong = uiState.currentSong
        when {
            !lyricsTranslationEnabled ->
                translationMessage = "Enable translation in Settings → Playback."
            translationBusy -> Unit
            !translationSourceReady ->
                translationMessage = "Preparing lyrics for translation…"
            cachedTranslation != null ->
                showTranslatedLyrics = !showTranslatedLyrics
            translationSong == null || translationSource.isBlank() ->
                translationMessage = "Load lyrics before translating."
            else -> {
                translationBusy = true
                translationMessage = "Translating…"
                translationScope.launch {
                    try {
                        val result = AiLyricsTranslationSession.translate(
                            context = context,
                            songId = translationSong.id,
                            source = translationSource
                        )
                        showTranslatedLyrics = true
                        translationMessage = "Translated with ${result.provider}."
                    } catch (error: Exception) {
                        translationMessage = error.message ?: "Lyrics translation failed."
                    } finally {
                        translationBusy = false
                    }
                }
            }
        }
    }

    val visibleSyncedLyrics = if (showTranslatedLyrics) translatedSyncedLyrics else syncedLyrics
    val visiblePlainLyrics = if (showTranslatedLyrics) {
        cachedTranslation?.translatedText ?: plainLyrics
    } else {
        plainLyrics
    }

    var visualizerCaptureRequested by remember(audioService) { mutableStateOf(false) }
    val visualizerPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted && visualizerCaptureRequested) {
            audioService?.startPlaybackVisualizer()
        }
    }
    // FFT capture is allocated only while the dedicated full-screen visualizer is open.
    val needsPlaybackVisualizer = showFullScreenVisualizer

    LaunchedEffect(showFullScreenVisualizer) {
        onVisualizerVisibilityChanged(showFullScreenVisualizer)
    }

    DisposableEffect(Unit) {
        onDispose { onVisualizerVisibilityChanged(false) }
    }

    LaunchedEffect(audioService, needsPlaybackVisualizer) {
        visualizerCaptureRequested = needsPlaybackVisualizer
        if (needsPlaybackVisualizer) {
            delay(250L)
            if (!visualizerCaptureRequested) return@LaunchedEffect
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            ) {
                audioService?.startPlaybackVisualizer()
            } else {
                visualizerPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        } else {
            audioService?.stopPlaybackVisualizer()
        }
    }

    DisposableEffect(audioService) {
        onDispose { audioService?.stopPlaybackVisualizer() }
    }

    // The player may be hosted in a resizable split-screen/freeform window on tablets.
    // Re-evaluate this with the window constraints so the compact layout follows resizing.
    val isMultiWindowMode = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N &&
        (context as? Activity)?.isInMultiWindowMode == true
    
    // Sliding Queue Drawer State
    val isQueueExpanded by viewModel.isQueueExpanded.collectAsStateWithLifecycle()
    val queueExpandedForUi = isQueueExpanded &&
        !orientationChangeDetected &&
        !suppressQueueForRotation
    val isShuffleEnabled by viewModel.isShuffleEnabled.collectAsStateWithLifecycle()
    val repeatMode by viewModel.repeatMode.collectAsStateWithLifecycle()
    val currentSongIndex by viewModel.currentSongIndex.collectAsStateWithLifecycle()
    // Back dismisses the plain-text page, then the queue, then live synced lyrics.
    BackHandler(enabled = showLyricsPage || queueExpandedForUi) {
        when {
            showLyricsPage -> {
                showPlainLyricsPage = false
                onLyricsModeChanged(false)
            }
            queueExpandedForUi -> viewModel.setQueueExpanded(false)
            else -> onLyricsModeChanged(false)
        }
    }

    // Sleep Timer State & Controller Dialog state
    var showSleepTimerDialog by remember { mutableStateOf(false) }
    val sleepTimerMode by viewModel.sleepTimerMode.collectAsStateWithLifecycle()
    val sleepTimerEndTime by viewModel.sleepTimerEndTime.collectAsStateWithLifecycle()
    
    val lyricsBackgroundColor = remember(uiState.playerBackgroundColor, isDark) {
        deriveArtworkSurfaceColor(
            sourceColor = Color(uiState.playerBackgroundColor),
            isDark = isDark,
            darkLightness = 0.145f,
            lightLightness = 0.825f,
            darkSaturationRange = 0.32f..0.54f,
            lightSaturationRange = 0.30f..0.48f
        )
    }
    val lyricsBackgroundBrush = remember(lyricsBackgroundColor) {
        androidx.compose.ui.graphics.SolidColor(lyricsBackgroundColor)
    }

    if (!showFullScreenVisualizer && showArtistPicker && artistOptions.size > 1) {
        Dialog(onDismissRequest = { showArtistPicker = false }) {
            DsmusicSurface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                color = DsmusicTheme.colorScheme.surfaceContainerHigh,
                tonalElevation = 8.dp
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "Choose an artist",
                        style = DsmusicTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = DsmusicTheme.colorScheme.onSurface
                    )
                    Text(
                        "Open the artist page directly.",
                        style = DsmusicTheme.typography.bodySmall,
                        color = DsmusicTheme.colorScheme.onSurfaceVariant
                    )
                    artistOptions.forEach { artist ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .clickable {
                                    showArtistPicker = false
                                    onArtistClick(artist.id, artist.name)
                                }
                                .padding(horizontal = 12.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                artist.name,
                                modifier = Modifier.weight(1f),
                                style = DsmusicTheme.typography.bodyLarge,
                                color = DsmusicTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Icon(
                                Icons.Rounded.ChevronRight,
                                contentDescription = null,
                                tint = DsmusicTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    DsmusicTextButton(
                        onClick = { showArtistPicker = false },
                        modifier = Modifier.align(Alignment.End)
                    ) {
                        Text("Cancel")
                    }
                }
            }
        }
    }

    if (!showFullScreenVisualizer) {
    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(backgroundBrush)
            .then(if (queueExpandedForUi || isLyricsModeEnabled) Modifier else dragModifier) // Drag down anywhere to collapse
    ) {
        // Use the actual player window constraints, not the physical display metrics.
        // Split-screen/freeform windows can be much smaller than LocalConfiguration's device size.
        val screenHeight = maxHeight
        val isPhysicalLandscapeWindow = maxWidth > maxHeight
        // In landscape, size every player calculation against the left half so the
        // existing portrait composition keeps its original proportions.
        val screenWidth = if (isPhysicalLandscapeWindow) maxWidth * 0.5f else maxWidth
        // The artwork preference scales only the floating cover layer. The reserved
        // artwork slot remains constant so title, slider and transport controls do not move.
        // Keep the reserved slot identical to the shared artwork layer in
        // PlayerBottomSheetCompose. A mismatch lets the title enter the cover's area.
        val albumArtScale = when (playerLayout) {
            "Cover" -> 0.98f
            "Minimal" -> 0.68f
            "Vinyl", "Cassette" -> 0.82f
            else -> 0.9f
        }
        // Landscape deliberately uses the portrait composition in a half-width pane.
        val isLandscapeWindow = !isPhysicalLandscapeWindow && screenWidth > screenHeight
        val useWidePlayer = !isPhysicalLandscapeWindow && (screenWidth >= 840.dp ||
            (screenWidth >= 600.dp && isLandscapeWindow))
        // A portrait tablet window can be much shorter or narrower than the full display.
        // Keep the standard phone/full-screen layout untouched; compact only resized windows.
        val isCompactPortraitMultiWindow = isMultiWindowMode &&
            !isLandscapeWindow &&
            (screenWidth < 720.dp || screenHeight < 900.dp)
        // Narrow phones need a dedicated lyric-friendly layout from the first frame.
        // Waiting for a text-measurement callback is too late when the weighted slot
        // initially collapses to zero height.
        val compactPhoneLyricsPreview = showSyncedLyricsInPlayer &&
            !isPhysicalLandscapeWindow &&
            !isLandscapeWindow &&
            !useWidePlayer &&
            screenWidth < 480.dp

        // Track the visible lyric line and action row in root coordinates. Older devices
        // and unusual display scales can make text metrics exceed the weighted preview
        // slot even when the nominal screen size says the standard layout should fit.
        var portraitLyricLineBounds by remember(screenWidth, screenHeight, currentSongId) {
            mutableStateOf<Rect?>(null)
        }
        var portraitActionRowBounds by remember(screenWidth, screenHeight, currentSongId) {
            mutableStateOf<Rect?>(null)
        }
        var compactPortraitLayout by remember(screenWidth, screenHeight, currentSongId) {
            mutableStateOf(false)
        }
        val collisionClearancePx = with(LocalDensity.current) { 8.dp.toPx() }

        LaunchedEffect(
            portraitLyricLineBounds,
            portraitActionRowBounds,
            isLandscapeWindow,
            isLyricsModeEnabled,
            showSyncedLyricsInPlayer,
            syncedLyrics
        ) {
            if (
                isLandscapeWindow ||
                isLyricsModeEnabled ||
                !showSyncedLyricsInPlayer ||
                syncedLyrics.isNullOrEmpty()
            ) {
                compactPortraitLayout = false
                portraitLyricLineBounds = null
            } else {
                val lyricBounds = portraitLyricLineBounds
                val actionBounds = portraitActionRowBounds
                if (lyricBounds != null && actionBounds != null) {
                    val horizontalOverlap =
                        lyricBounds.left < actionBounds.right &&
                            lyricBounds.right > actionBounds.left
                    val verticalCollision =
                        lyricBounds.bottom + collisionClearancePx > actionBounds.top &&
                            lyricBounds.top < actionBounds.bottom
                    if (horizontalOverlap && verticalCollision) {
                        // Latch the denser layout for this song/window size after either
                        // a height shortage or a lyric/action collision; do not toggle it off
                        // again when the updated geometry clears the original condition.
                        compactPortraitLayout = true
                    }
                }
            }
        }
        val compactPortraitLyrics = !isLandscapeWindow &&
            (isCompactPortraitMultiWindow || compactPortraitLayout || compactPhoneLyricsPreview)

        // When the queue opens on a tablet-sized landscape layout, reserve its left pane
        // instead of letting the queue cover the player controls.
        val animatedQueueDockInset by animateDpAsState(
            targetValue = if (
                useWidePlayer &&
                isLandscapeWindow &&
                isPlayerVisible &&
                queueExpandedForUi
            ) screenWidth * 0.42f else 0.dp,
            animationSpec = spring(dampingRatio = 0.85f, stiffness = 300f),
            label = "QueueDockInset"
        )
        // A spring can undershoot its zero target. Compose padding rejects negative values,
        // so clamp the animated inset before passing it to Modifier.padding.
        val queueDockInset = animatedQueueDockInset.coerceAtLeast(0.dp)
        // Fetch only for a surface that is actually showing lyrics. The landscape
        // right pane is an opener, not a lyrics renderer, so do not start provider fan-out
        // simply because the device rotates while the player is open.
        val portraitLyricsPreviewVisible = isPlayerVisible &&
            !isLandscapeWindow &&
            showSyncedLyricsInPlayer &&
            !isLyricsModeEnabled
        // Keep lyrics active while the landscape details pane is visible.
        val landscapeLyricsPaneVisible = isPlayerVisible && isPhysicalLandscapeWindow
        val lyricsSurfaceVisible = isLyricsModeEnabled ||
            portraitLyricsPreviewVisible ||
            showPlainLyricsPage ||
            landscapeLyricsPaneVisible
        val hasValidatedLyricsInternet = rememberLyricsInternetAvailable()
        // Song-change fetching has one owner: PlayerSharedViewModel's lifecycle-scoped
        // currentSong observer. Do not start a second provider sweep from this composable;
        // duplicate requests cancel each other during fast queue transitions. Keep only
        // the offline -> online retry here, since this surface observes validated network
        // state and can request a fresh attempt after connectivity returns.
        var previousLyricsInternetAvailable by remember {
            mutableStateOf(hasValidatedLyricsInternet)
        }
        LaunchedEffect(hasValidatedLyricsInternet) {
            val reconnected = !previousLyricsInternetAvailable && hasValidatedLyricsInternet
            previousLyricsInternetAvailable = hasValidatedLyricsInternet
            if (
                reconnected &&
                lyricsSurfaceVisible &&
                !hasLyrics &&
                !isLyricsLoading
            ) {
                onFetchLyrics()
            }
        }

        // Dense controls are used for landscape and short-height resized player windows.
        val compactLandscape = isPhysicalLandscapeWindow || isLandscapeWindow ||
            screenHeight < 760.dp || isCompactPortraitMultiWindow
        // Scale the complete landscape control pane against its measured height and
        // half-width on phones and tablets. Do not leave wide tablets at a fixed 1x
        // scale when their available landscape height is constrained.
        val playerContentScale = if (isPhysicalLandscapeWindow) {
            minOf(
                (screenHeight.value / 500f).coerceIn(0.76f, 1f),
                (screenWidth.value / 320f).coerceIn(0.76f, 1f)
            )
        } else 1f
        // Compact vertical gaps against the actual resizable player-window height.
        // Artwork, typography, controls and the queue opener retain their dimensions.
        val verticalGapScale = ((screenHeight.value - 480f) / 280f).coerceIn(0.58f, 1f)
        // Move the title group down and reduce the gap before the action chips while
        // keeping their shared vertical anchor unchanged. Preserve landscape spacing.
        val titleToActionsSpacerWeight = when {
            // In the half-pane landscape layout, use the same fixed 8dp clearance
            // below the title group as the action-row-to-progress-bar clearance.
            // This removes the oversized flexible gap and lets the artwork/title
            // composition fit the available pane height without moving lower controls.
            isLandscapeWindow -> 0f
            isPhysicalLandscapeWindow -> 0f
            else -> 0.6f
        }
        val titleGroupTopSpacerWeight = when {
            // The cover is already reserved directly below the Now Playing header.
            // Do not insert another weighted gap before the song title in physical
            // landscape; the post-art spacer now mirrors the header-to-art gap.
            isPhysicalLandscapeWindow -> 0f
            isLandscapeWindow -> 0.75f
            else -> 0.35f
        }
        // When the inline lyric line is disabled, move 60% of the blank
        // visualizer-to-controls spacer above the title/visualizer group. Keeping
        // the combined weight constant leaves the action row at its existing anchor.
        val reduceEmptyLyricsGap = !isPhysicalLandscapeWindow && !isLandscapeWindow && !showSyncedLyricsInPlayer
        val effectiveTitleToActionsSpacerWeight =
            if (reduceEmptyLyricsGap) titleToActionsSpacerWeight * 0.4f
            else titleToActionsSpacerWeight
        val effectiveTitleGroupTopSpacerWeight =
            if (reduceEmptyLyricsGap) {
                titleGroupTopSpacerWeight + titleToActionsSpacerWeight * 0.6f
            } else {
                titleGroupTopSpacerWeight
            }
        // Keep this calculation identical to the shared artwork layer in
        // PlayerBottomSheetCompose. Different target sizes can resize the cover while
        // its shared-element transition is running, leaving it short of its endpoint.
        val compactPhoneLyricsArtwork = showSyncedLyricsInPlayer &&
            !isLandscapeWindow &&
            !useWidePlayer &&
            maxWidth < 480.dp
        val portraitArtHeightFactor = when {
            screenHeight < 680.dp -> if (compactPhoneLyricsArtwork) 0.30f else 0.35f
            screenHeight < 760.dp -> if (compactPhoneLyricsArtwork) 0.33f else 0.39f
            else -> if (compactPhoneLyricsArtwork) 0.43f else 0.52f
        }
        val landscapeArtHeightFactor = when {
            screenHeight < 520.dp -> 0.22f
            screenHeight < 640.dp -> 0.27f
            else -> 0.34f
        }
        val widePortraitArtHeightFactor =
            if (screenHeight < 760.dp) 0.34f else 0.50f
        val portraitArtHeightLimit = screenHeight * portraitArtHeightFactor

        val density = androidx.compose.ui.platform.LocalDensity.current
        val statusBarTopDp = with(density) { androidx.compose.foundation.layout.WindowInsets.statusBars.getTop(this).toDp() }
        // Shared-artwork target: keep the portrait and landscape player content
        // slightly lower to avoid the top-heavy layout reported on compact phones.
        // Header (40dp), top inset (8dp), and the post-art gap (12dp) all
        // use playerContentScale. The shared artwork must use that same combined
        // anchor; a fixed 60dp offset leaves the cover too low on compact phones.
        val minTopOffset = statusBarTopDp + when {
            isPhysicalLandscapeWindow -> 60.dp * playerContentScale
            isLandscapeWindow && useWidePlayer -> 84.dp
            isLandscapeWindow -> 60.dp
            else -> 76.dp
        }
        // Preserve the shared-artwork vertical anchor; only the transport spacing compacts
        // when a portrait window becomes short.
        val headerHeight = when {
            isPhysicalLandscapeWindow -> 40.dp * playerContentScale
            isLandscapeWindow -> 44.dp
            else -> 68.dp
        }

        // Reserve less fixed space for lower controls so portrait artwork can
        // grow into the vertical room reclaimed from the old action-to-progress gap.
        // Any remaining flexible space is placed above the title, not below the actions.
        val portraitArtworkSpace = (
            screenHeight -
                minTopOffset -
                10.dp -
                84.dp -
                (if (showSyncedLyricsInPlayer) 32.dp else 4.dp) -
                180.dp
            ).coerceAtLeast(0.dp)
        val albumArtSlotSize = if (isPhysicalLandscapeWindow) {
            minOf(screenHeight * landscapeArtHeightFactor, maxWidth * 0.36f) *
                (albumArtScale / 0.9f)
        } else if (isLandscapeWindow) {
            minOf(screenHeight * landscapeArtHeightFactor, screenWidth * 0.30f) *
                (albumArtScale / 0.9f)
        } else if (useWidePlayer) {
            minOf(screenHeight * widePortraitArtHeightFactor, screenWidth * 0.42f) *
                (albumArtScale / 0.9f)
        } else {
            // Match the shared cover's height-derived slot exactly. The previous
            // portraitArtworkSpace formula produced a different transition endpoint,
            // particularly while the one-line lyric preview was enabled.
            minOf(
                screenWidth * (albumArtScale / 0.9f) * 0.98f,
                portraitArtHeightLimit
            )
        }

        // Use the same wide-landscape anchor as the shared ArtworkPager. The physical
        // landscape player reserves a fixed left-side controls pane.
        val useSharedWideArtworkAnchor = isPhysicalLandscapeWindow && maxWidth >= 600.dp
        val topOffset = when {
            isLandscapeWindow || useSharedWideArtworkAnchor -> minTopOffset
            // All portrait widths use the same height-derived artwork anchor.
            // Width can reduce the square cover size, but cannot move the vertical
            // position of the artwork or any content group below it.
            else -> ((screenHeight - portraitArtHeightLimit) / 2f - 220.dp)
                .coerceAtLeast(minTopOffset)
        }
        // Portrait gaps are fixed from the available window height, never from
        // remaining Column space (which changes when artwork is width-constrained).
        // Keep portrait vertical spacing width-independent. A narrower display
        // changes available artwork width, not the vertical distance between groups.
        // Artwork-to-title spacing is fixed at 10dp in portrait, independent
        // of screen size, window resizing and display density.
        val portraitTitleTopGap = 10.dp
        // Exact portrait spacing: a single 32dp lyric line when enabled, otherwise
        // a 4dp separation between the title block and action row.
        val portraitLyricPreviewHeight = 32.dp
        val portraitTitleActionsGap = 4.dp
        val playerColumnTopPadding = (if (compactLandscape) 8.dp else 12.dp) * playerContentScale
        val playerColumnBottomPadding = if (compactLandscape) 0.dp else 2.dp * playerContentScale

        val playerControlsContent: @Composable ColumnScope.() -> Unit = {
            // Header Row (Nav controls + collapse) - Symmetric centering
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(headerHeight)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onCollapse
                    ),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier.size(46.dp * playerContentScale)
                        .clip(CircleShape)
                        .background(contentColor.copy(alpha = 0.08f))
                        .clickable(onClick = onCollapse),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_keyboard_arrow_down),
                        contentDescription = "Collapse Player",
                        tint = contentColor.copy(alpha = 0.8f),
                        modifier = Modifier.size(28.dp * playerContentScale)
                    )
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "NOW PLAYING",
                        style = DsmusicTheme.typography.labelLarge.copy(fontSize = 10.sp * playerContentScale),
                        fontWeight = FontWeight.Bold,
                        color = contentSecondary
                    )
                    Text(
                        text = uiState.currentSong?.playbackContextName?.takeIf { it.isNotBlank() }
                            ?: uiState.currentSong?.albumName?.takeIf { it.isNotBlank() }
                            ?: "Random",
                        style = DsmusicTheme.typography.labelSmall.copy(fontSize = 9.sp * playerContentScale),
                        color = contentSecondary.copy(alpha = 0.78f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Spacer(modifier = Modifier.size(48.dp * playerContentScale))
            }

            // Portrait artwork gets the real flexible region between the header
            // and title. The two fixed 10dp gaps define its exact vertical bounds.
            // Landscape keeps its existing measured half-pane anchor.
            if (isLandscapeWindow || isPhysicalLandscapeWindow) {
                Spacer(
                    modifier = Modifier.height(
                        (topOffset - (statusBarTopDp + playerColumnTopPadding + headerHeight)).coerceAtLeast(0.dp)
                    )
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .onGloballyPositioned { coordinates ->
                            val position = coordinates.positionInRoot()
                            onHalfPaneArtworkBoundsChanged(
                                Rect(
                                    position.x,
                                    position.y,
                                    position.x + coordinates.size.width,
                                    position.y + coordinates.size.height
                                )
                            )
                        }
                )
            } else {
                Spacer(modifier = Modifier.height(10.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .onGloballyPositioned { coordinates ->
                            val position = coordinates.positionInRoot()
                            onHalfPaneArtworkBoundsChanged(
                                Rect(
                                    position.x,
                                    position.y,
                                    position.x + coordinates.size.width,
                                    position.y + coordinates.size.height
                                )
                            )
                        }
                )
            }

            // The portrait title's 10dp top gap below is the lower artwork clearance.

            // Keep the visible artwork equally separated from the Now Playing
            // header and the title group's reserved region in physical landscape.
            Spacer(modifier = Modifier.height(
                (if (isPhysicalLandscapeWindow) 12.dp else 0.dp) *
                    playerContentScale * verticalGapScale
            ))
            // Reallocate one quarter of the title/visualizer-to-action gap above the
            // title group. The total weighted space stays constant, so action buttons
            // retain their exact vertical position while the group moves down.
            if (isLandscapeWindow || isPhysicalLandscapeWindow) {
                if (effectiveTitleGroupTopSpacerWeight > 0f) {
                    Spacer(
                        modifier = Modifier.weight(
                            effectiveTitleGroupTopSpacerWeight,
                            fill = true
                        )
                    )
                }
            } else {
                Spacer(modifier = Modifier.height(portraitTitleTopGap))
            }

            // Keep the title block symmetric around the player while respecting the saved
            // left/center alignment, independently of the trailing song-info control.
            val titleIsLeftAligned = playerTitleAlign == "Left"
            val titleTextAlignment = if (titleIsLeftAligned) {
                androidx.compose.ui.text.style.TextAlign.Start
            } else {
                androidx.compose.ui.text.style.TextAlign.Center
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = if (titleIsLeftAligned) 0.dp else 48.dp,
                            end = 48.dp
                        ),
                    horizontalAlignment = if (titleIsLeftAligned) Alignment.Start else Alignment.CenterHorizontally
                ) {
                    val titleSize = when {
                        isPhysicalLandscapeWindow -> 18.sp * playerContentScale
                        playerTitleSize == "Small" -> 23.sp
                        playerTitleSize == "Large" -> 34.sp
                        else -> 29.sp
                    }
                    val titleWeight = when (playerTitleWeight) {
                        "Light" -> FontWeight.Light
                        "Regular" -> FontWeight.Normal
                        else -> FontWeight.Bold
                    }
                    Text(
                        text = if (isVideoMode) {
                            videoPlaybackMetadata?.title?.takeIf { it.isNotBlank() }
                                ?: uiState.currentSong?.title ?: "Unknown Title"
                        } else {
                            uiState.currentSong?.title ?: "Unknown Title"
                        },
                        style = DsmusicTheme.typography.headlineMediumEmphasized,
                        fontSize = titleSize,
                        fontWeight = titleWeight,
                        color = contentColor,
                        maxLines = 1,
                        textAlign = titleTextAlignment,
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(
                                if (playerTitleScroll && isPlayerVisible) {
                                    Modifier.basicMarqueeWithFadedEdges()
                                } else {
                                    Modifier
                                }
                            )
                    )
                    Spacer(modifier = Modifier.height(4.dp * playerContentScale))
                    Text(
                        text = if (isVideoMode) {
                            videoPlaybackMetadata?.uploader?.takeIf { it.isNotBlank() }
                                ?: uiState.currentSong?.artist?.takeIf { it.isNotBlank() && !it.equals("Unknown Artist", true) }
                                ?: "Unknown Artist"
                        } else {
                            uiState.currentSong?.artist?.takeIf {
                                it.isNotBlank() && !it.equals("Unknown Artist", true) && !it.equals("<unknown>", true)
                            } ?: playerOnlineStreamMetadata?.artist?.takeIf { it.isNotBlank() }
                                ?: "Unknown Artist"
                        },
                        style = DsmusicTheme.typography.bodyMedium,
                        fontSize = if (isPhysicalLandscapeWindow) 12.sp * playerContentScale else DsmusicTheme.typography.bodyMedium.fontSize,
                        color = contentSecondary,
                        maxLines = 1,
                        textAlign = titleTextAlignment,
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(
                                if (playerTitleScroll && isPlayerVisible) {
                                    Modifier.basicMarqueeWithFadedEdges()
                                } else {
                                    Modifier
                                }
                            )
                            .clickable {
                                val song = uiState.currentSong
                                if (song != null) {
                                    when {
                                        artistOptions.size > 1 -> showArtistPicker = true
                                        artistOptions.size == 1 -> {
                                            val artist = artistOptions.first()
                                            onArtistClick(artist.id ?: song.artistId, artist.name)
                                        }
                                        else -> onArtistClick(
                                            song.artistId,
                                            song.artist.takeIf { it.isNotBlank() && !it.equals("Unknown Artist", true) }
                                                ?: playerOnlineStreamMetadata?.artist.orEmpty()
                                        )
                                    }
                                }
                            }
                    )
                }
                DsmusicIconButton(
                    onClick = { showSongInfoDialog = true },
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .size(44.dp * playerContentScale)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Info,
                        contentDescription = "Song information",
                        tint = contentSecondary,
                        modifier = Modifier.size(24.dp * playerContentScale)
                    )
                }
            }

            Spacer(
                modifier = Modifier.height(
                    (when {
                        isLandscapeWindow -> 0.dp
                        isPhysicalLandscapeWindow -> 8.dp * playerContentScale * verticalGapScale
                        else -> 4.dp
                    })
                )
            )


            // Keep the action row at its existing vertical anchor. In portrait mode,
            // use this free gap for one active synced lyric line. Karaoke lines advance
            // only when the outgoing line's final timed word has completed.
            if (
                showSyncedLyricsInPlayer &&
                !isPhysicalLandscapeWindow &&
                !isLandscapeWindow &&
                !isLyricsModeEnabled
            ) {
                // The portrait player reserves this slot whenever the setting is on.
                // Missing/loading lyrics must not collapse the layout or move controls.
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(portraitLyricPreviewHeight),
                    contentAlignment = Alignment.Center
                ) {
                    if (!visibleSyncedLyrics.isNullOrEmpty()) {
                        PortraitSyncedLyricPreview(
                            lyrics = visibleSyncedLyrics,
                            currentSong = uiState.currentSong,
                            currentPositionProvider = lyricsPositionProvider,
                            isPlaying = uiState.isPlaying,
                            contentColor = lyricsTextColor,
                            accentColor = lyricsAccentColor,
                            lyricsColorStyle = lyricsColorStyle,
                            lyricsAlignment = lyricsAlignment,
                            compact = compactPortraitLyrics,
                            onLineBoundsChanged = { bounds ->
                                if (portraitLyricLineBounds != bounds) {
                                    portraitLyricLineBounds = bounds
                                }
                            },
                            onLineNeedsMoreSpace = {
                                if (!compactPortraitLyrics) {
                                    compactPortraitLayout = true
                                }
                            }
                        )
                    }
                }
            } else if (isLandscapeWindow || isPhysicalLandscapeWindow) {
                if (effectiveTitleToActionsSpacerWeight > 0f) {
                    Spacer(
                        modifier = Modifier.weight(
                            effectiveTitleToActionsSpacerWeight,
                            fill = true
                        )
                    )
                } else {
                    Spacer(modifier = Modifier.height(0.dp))
                }
            } else {
                Spacer(modifier = Modifier.height(portraitTitleActionsGap))
            }
            // Keep a consistent clearance between the clipped lyric slot and controls.
            Spacer(modifier = Modifier.height(
                if (isPhysicalLandscapeWindow || isLandscapeWindow) {
                    8.dp * playerContentScale * verticalGapScale
                } else {
                    4.dp
                }
            ))

            // Reorderable action chips. The selected order is saved by Customize.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .onGloballyPositioned { coordinates ->
                        val position = coordinates.positionInRoot()
                        val bounds = Rect(
                            position.x,
                            position.y,
                            position.x + coordinates.size.width.toFloat(),
                            position.y + coordinates.size.height.toFloat()
                        )
                        if (portraitActionRowBounds != bounds) {
                            portraitActionRowBounds = bounds
                        }
                    }
                    .clip(if (playerButtonsPill) CircleShape else RoundedCornerShape(0.dp))
                    .background(
                        if (playerButtonsPill) contentColor.copy(alpha = if (isDark) 0.075f else 0.055f)
                        else Color.Transparent
                    )
                    // Let horizontalScroll own the viewport. The previous custom layout
                    // expanded and negatively offset the row, which could clip the last chip.
                    .horizontalScroll(rememberScrollState())
                    .padding(
                        horizontal = if (playerButtonsPill) 8.dp * playerContentScale else 0.dp,
                        vertical = if (playerButtonsPill) 5.dp * playerContentScale else 0.dp
                    ),
                horizontalArrangement = Arrangement.spacedBy(10.dp * playerContentScale),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Spacer(modifier = Modifier.width(12.dp * playerContentScale))

                val songForActions = uiState.currentSong
                val downloadedVideoIds by com.dsann.music.util.SongDownloader.downloadedVideoIds.collectAsStateWithLifecycle()
                LaunchedEffect(songForActions?.videoId, songForActions?.title, songForActions?.artist) {
                    songForActions?.let {
                        com.dsann.music.util.SongDownloader.refreshDownloadedStatus(context, it)
                    }
                }
                val realDownloaded = uiState.isCurrentSongDownloaded ||
                    (songForActions?.videoId?.let { it in downloadedVideoIds } == true)
                val realDownloadProgress = uiState.currentSongDownloadProgress
                val isDownloading = realDownloadProgress != null ||
                    com.dsann.music.util.SongDownloader.isDownloading(songForActions?.videoId)

                // Treat the legacy "lyrics" action as an alias of the new plain-lyrics
                // action, then deduplicate saved layouts that contain both keys.
                val orderedButtons = playerButtons
                    .map { action -> if (action == "lyrics") "plain_lyrics" else action }
                    .distinct()
                // Video is a playback-mode control. Keep it visible while video is active,
                // even when it is outside the user-selected action order.
                val showVideoSwitch = isVideoMode || !songForActions?.videoId.isNullOrBlank()
                val playerButtonsWithVideo = if (
                    showVideoSwitch && "video" !in orderedButtons
                ) orderedButtons + "video" else orderedButtons
                // The visualizer button is always available; its renderer is selected in Settings.
                val playerButtonsForDisplay = if ("visualizer" !in playerButtonsWithVideo) {
                    playerButtonsWithVideo + "visualizer"
                } else {
                    playerButtonsWithVideo
                }
                playerButtonsForDisplay.forEach { action ->
                    when (action) {
                        "plain_lyrics" -> if (!isLandscapeWindow) PillChip(
                            style = if (isPhysicalLandscapeWindow) "CompactPill" else playerButtonStyle,
                            icon = painterResource(id = R.drawable.ic_lyrics),
                            label = "Lyrics",
                            isSelected = showLyricsPage,
                            onClick = {
                                viewModel.setQueueExpanded(false)
                                showPlainLyricsPage = true
                            },
                            contentColor = contentColor,
                            accentColor = dynamicAccentColor,
                            isDark = isDark,

                            sizeScale = playerContentScale * (if (isPhysicalLandscapeWindow) 1.2f else 1f)
                        )
                        "video" -> if (showVideoSwitch) {
                            PillChip(
                            style = if (isPhysicalLandscapeWindow) "CompactPill" else playerButtonStyle,
                                icon = painterResource(id = R.drawable.ic_youtube),
                                label = if (isVideoMode) "Audio" else "Video",
                                isSelected = isVideoMode,
                                onClick = { audioService?.setVideoMode(!isVideoMode) },
                                contentColor = contentColor,
                                accentColor = dynamicAccentColor,
                                isDark = isDark,

                                sizeScale = playerContentScale
                            )
                        }
                        "queue" -> PillChip(
                            style = if (isPhysicalLandscapeWindow) "CompactPill" else playerButtonStyle,
                            icon = painterResource(id = R.drawable.ic_keyboard_arrow_down),
                            label = "Up next",
                            isSelected = queueExpandedForUi,
                            onClick = {
                                if (queueExpandedForUi) {
                                    viewModel.setQueueExpanded(false)
                                } else {
                                    onLyricsModeChanged(false)
                                    viewModel.setQueueExpanded(true)
                                }
                            },
                            contentColor = contentColor,
                            accentColor = dynamicAccentColor,
                            isDark = isDark,

                            sizeScale = playerContentScale
                        )
                        "share" -> PillChip(
                            style = if (isPhysicalLandscapeWindow) "CompactPill" else playerButtonStyle,
                            icon = painterResource(id = R.drawable.ic_share),
                            label = "Share",
                            onClick = {
                                val shareIntent = Intent().apply {
                                    this.action = Intent.ACTION_SEND
                                    putExtra(Intent.EXTRA_TEXT, "Listening on Quantune. Check out: https://music.youtube.com/watch?v=${songForActions?.videoId.orEmpty()}")
                                    type = "text/plain"
                                }
                                context.startActivity(Intent.createChooser(shareIntent, "Share Track"))
                            },
                            contentColor = contentColor,
                            accentColor = dynamicAccentColor,
                            isDark = isDark,

                            sizeScale = playerContentScale
                        )
                        "download" -> {
                            val downloadLabel = when {
                                isDownloading -> "Cancel download"
                                realDownloaded -> "Downloaded"
                                else -> "Download"
                            }
                            val downloadIcon: Any = when {
                                isDownloading -> painterResource(id = R.drawable.ic_close)
                                realDownloaded -> painterResource(id = R.drawable.ic_downloaded)
                                else -> painterResource(id = R.drawable.ic_download)
                            }
                            PillChip(
                            style = if (isPhysicalLandscapeWindow) "CompactPill" else playerButtonStyle,
                                icon = downloadIcon,
                                label = downloadLabel,
                                isSelected = realDownloaded || isDownloading,
                                progress = if (isDownloading) (realDownloadProgress ?: 0) / 100f else null,
                                onClick = {
                                    val currentSong = songForActions
                                    if (currentSong != null) {
                                        when {
                                            isDownloading ->
                                                com.dsann.music.util.SongDownloader.cancelDownload(context, currentSong)
                                            !realDownloaded ->
                                                com.dsann.music.util.SongDownloader.downloadSong(context, currentSong)
                                            else ->
                                                com.dsann.music.ui.SnackbarController.showMessage("Already downloaded")
                                        }
                                    }
                                },
                                contentColor = contentColor,
                                accentColor = dynamicAccentColor,
                                isDark = isDark,

                                sizeScale = playerContentScale
                            )
                        }
                        "like" -> PillChip(
                            style = if (isPhysicalLandscapeWindow) "CompactPill" else playerButtonStyle,
                            icon = if (uiState.isCurrentSongFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            label = "Like",
                            isSelected = uiState.isCurrentSongFavorite,
                            onClick = onFavoriteClick,
                            contentColor = contentColor,
                            accentColor = dynamicAccentColor,
                            isDark = isDark,

                            sizeScale = playerContentScale
                        )
                        "dislike" -> PillChip(
                            style = if (isPhysicalLandscapeWindow) "CompactPill" else playerButtonStyle,
                            icon = Icons.Rounded.ThumbDown,
                            label = "Not for me",
                            isSelected = uiState.isCurrentSongDisliked,
                            onClick = onDislikeClick,
                            contentColor = contentColor,
                            accentColor = dynamicAccentColor,
                            isDark = isDark,

                            sizeScale = playerContentScale
                        )
                        "sleep" -> PillChip(
                            style = if (isPhysicalLandscapeWindow) "CompactPill" else playerButtonStyle,
                            icon = Icons.Rounded.NightsStay,
                            label = "Sleep timer",
                            isSelected = sleepTimerEndTime != null,
                            onClick = { showSleepTimerDialog = true },
                            contentColor = contentColor,
                            accentColor = dynamicAccentColor,
                            isDark = isDark,

                            sizeScale = playerContentScale
                        )
                        "shuffle" -> PillChip(
                            style = if (isPhysicalLandscapeWindow) "CompactPill" else playerButtonStyle,
                            icon = Icons.Rounded.Shuffle,
                            label = "Shuffle",
                            isSelected = isShuffleEnabled,
                            onClick = { viewModel.toggleShuffle() },
                            contentColor = contentColor,
                            accentColor = dynamicAccentColor,
                            isDark = isDark,

                            sizeScale = playerContentScale
                        )
                        "listen_together" -> PillChip(
                            style = if (isPhysicalLandscapeWindow) "CompactPill" else playerButtonStyle,
                            icon = Icons.Rounded.Groups,
                            label = "Listen Together",
                            onClick = {
                                // Commit navigation before starting the player collapse.
                                // Collapsing first can dispose the expanded player action tree
                                // while the destination request is being propagated.
                                onNavigateToListenTogether()
                                onCollapse()
                            },
                            contentColor = contentColor,
                            accentColor = dynamicAccentColor,
                            isDark = isDark,

                            sizeScale = playerContentScale
                        )
                        "visualizer" -> PillChip(
                            style = if (isPhysicalLandscapeWindow) "CompactPill" else playerButtonStyle,
                            icon = Icons.Rounded.GraphicEq,
                            label = "Visualizer",
                            onClick = { showFullScreenVisualizer = true },
                            contentColor = contentColor,
                            accentColor = dynamicAccentColor,
                            isDark = isDark,

                            sizeScale = playerContentScale
                        )
                        "repeat" -> PillChip(
                            style = if (isPhysicalLandscapeWindow) "CompactPill" else playerButtonStyle,
                            icon = when (repeatMode) {
                                PlayerSharedViewModel.REPEAT_ONCE ->
                                    painterResource(id = R.drawable.ic_repeat_one)
                                PlayerSharedViewModel.REPEAT_INFINITY ->
                                    painterResource(id = R.drawable.ic_repeat_infinity)
                                else -> Icons.Rounded.Repeat
                            },
                            label = when (repeatMode) {
                                PlayerSharedViewModel.REPEAT_ONCE -> "Repeat once"
                                PlayerSharedViewModel.REPEAT_INFINITY -> "Repeat infinity"
                                else -> "No repeat"
                            },
                            isSelected = repeatMode != PlayerSharedViewModel.REPEAT_OFF,
                            onClick = { viewModel.toggleLoopMode() },
                            contentColor = contentColor,
                            accentColor = dynamicAccentColor,
                            isDark = isDark,

                            sizeScale = playerContentScale
                        )
                    }
                }

                Spacer(modifier = Modifier.width(12.dp))
            }

            if (isPhysicalLandscapeWindow || isLandscapeWindow) {
                Spacer(modifier = Modifier.height(
                    (if (compactLandscape) 8.dp else 24.dp) *
                        playerContentScale * verticalGapScale
                ))
            }

            // Premium Wavy Seek Bar (Isolated)
            WavySliderWithLabels(
                currentPositionProvider = currentPositionProvider,
                currentPositionFlow = currentPositionFlow,
                frameTimeNanos = playerFrameTimeNanos,
                isPlayerVisible = isPlayerVisible,
                duration = uiState.duration,
                isPlaying = uiState.isPlaying,
                onSeekTo = onSeekTo,
                dynamicAccentColor = dynamicAccentColor,
                contentColor = contentColor,
                contentSecondary = contentSecondary,
                isDark = isDark,
                scrubberStyle = scrubberStyle,
                scrubberColor = scrubberColor,
                playerTimes = playerTimes,
                scrubberThickness = scrubberThickness,
                scrubberThumbStyle = scrubberThumbStyle,
                coverDerivedColor = Color(uiState.playerBackgroundColor),
                backgroundSurfaceColor = playerProgressBackgroundColor,
                reduceAnimationLoad = false,
                sizeScale = playerContentScale
            )

            // Portrait uses the fixed 8dp clearance below the progress bar.
            Spacer(modifier = Modifier.height(
                if (isPhysicalLandscapeWindow || isLandscapeWindow) {
                    (if (compactLandscape) 6.dp else 16.dp) *
                        playerContentScale * verticalGapScale
                } else {
                    10.dp
                }
            ))

            val noTransportBackground = playerButtonStyle == "None"
            val roundTransport = playerButtonStyle == "Round"
            val transportSize = if (isPhysicalLandscapeWindow) 44.dp * playerContentScale else if (compactLandscape) 60.dp else 76.dp
            val transportShape = when (playerButtonStyle) {
                "Round", "Pill" -> CircleShape
                "Square" -> RoundedCornerShape(5.dp)
                else -> RoundedCornerShape(0.dp)
            }
            val transportSizeModifier = if (roundTransport) {
                Modifier.size(transportSize)
            } else {
                Modifier.height(transportSize)
            }
            val sideControlColor = if (noTransportBackground) Color.Transparent else playerButtonColor
            val sideIconColor = playerButtonContentColor
            val centerControlColor = if (noTransportBackground) Color.Transparent else playerButtonColor
            val centerIconColor = playerButtonContentColor

            // D.S Launcher-style transport controls: flat rounded touch targets with
            // independent sizing and no Material ButtonGroup indicator/elevation layers.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp * playerContentScale),
                horizontalArrangement = if (roundTransport) {
                    Arrangement.spacedBy(24.dp * playerContentScale, Alignment.CenterHorizontally)
                } else {
                    Arrangement.spacedBy(12.dp * playerContentScale)
                },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .then(if (roundTransport) transportSizeModifier else Modifier.weight(1f).then(transportSizeModifier))
                        .clip(transportShape)
                        .background(sideControlColor.copy(alpha = sideControlColor.alpha * if (canSkipPrevious) 1f else 0.38f))
                        .clickable(enabled = canSkipPrevious, onClick = onPreviousClick),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_skip_previous),
                        contentDescription = "Previous Song",
                        modifier = Modifier.size(34.dp * playerContentScale),
                        tint = sideIconColor.copy(alpha = sideIconColor.alpha * if (canSkipPrevious) 1f else 0.38f)
                    )
                }

                Box(
                    modifier = Modifier
                        .then(if (roundTransport) transportSizeModifier else Modifier.weight(1.2f).then(transportSizeModifier))
                        .onGloballyPositioned { coordinates ->
                            if (isPhysicalLandscapeWindow) {
                                onPlayPauseCenterY(coordinates.positionInRoot().y + coordinates.size.height / 2f)
                            }
                        }
                        .clip(transportShape)
                        .background(centerControlColor)
                        .clickable(enabled = !uiState.isLoading) { onPlayPauseClick() },
                    contentAlignment = Alignment.Center
                ) {
                    if (uiState.isLoading) {
                        com.dsann.music.ui.theme.LoadingIndicator(
                            modifier = Modifier.size(30.dp * playerContentScale),
                            color = centerIconColor
                        )
                    } else {
                        Icon(
                            painter = painterResource(
                                id = if (uiState.isPlaying) R.drawable.ic_pause else R.drawable.ic_play
                            ),
                            contentDescription = if (uiState.isPlaying) "Pause" else "Play",
                            modifier = Modifier.size(40.dp * playerContentScale),
                            tint = centerIconColor
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .then(if (roundTransport) transportSizeModifier else Modifier.weight(1f).then(transportSizeModifier))
                        .clip(transportShape)
                        .background(sideControlColor.copy(alpha = sideControlColor.alpha * if (canSkipNext) 1f else 0.38f))
                        .clickable(enabled = canSkipNext, onClick = onNextClick),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_skip_next),
                        contentDescription = "Next Song",
                        modifier = Modifier.size(34.dp),
                        tint = sideIconColor.copy(alpha = sideIconColor.alpha * if (canSkipNext) 1f else 0.38f)
                    )
                }
            }

            if (isPhysicalLandscapeWindow) {
                Spacer(modifier = Modifier.height(4.dp * playerContentScale))

                // Landscape keeps the queue opener in the controls column.
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(24.dp * playerContentScale)
                        .pointerInput(Unit) {
                            detectVerticalDragGestures { _, dragAmount ->
                                if (dragAmount < -10f && !queueExpandedForUi && !isLyricsModeEnabled) {
                                    viewModel.setQueueExpanded(true)
                                }
                            }
                        }
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {
                            viewModel.setQueueExpanded(!queueExpandedForUi)
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_keyboard_arrow_down),
                        contentDescription = "Open Queue",
                        tint = contentColor.copy(alpha = 0.5f),
                        modifier = Modifier
                            .size(20.dp * playerContentScale)
                            .graphicsLayer { rotationZ = 180f }
                    )
                }
            }
        }

        if (isPhysicalLandscapeWindow) {
            // Keep controls and lyrics in balanced side-by-side panes. Apply system
            // insets to the complete row so a right-edge navigation bar cannot clip
            // the lyrics pane.
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(0.5f)
                        .padding(horizontal = 20.dp * playerContentScale)
                        .padding(
                            top = playerColumnTopPadding,
                            bottom = playerColumnBottomPadding
                        )
                        .clipToBounds(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    content = playerControlsContent
                )
                PlainLyricsSideView(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .padding(start = 8.dp, end = 14.dp, top = 12.dp, bottom = 12.dp),
                    currentSong = uiState.currentSong,
                    syncedLyrics = visibleSyncedLyrics,
                    plainLyrics = visiblePlainLyrics,
                    isLoading = isLyricsLoading,
                    lyricsError = lyricsError,
                    backgroundBrush = lyricsBackgroundBrush,
                    contentColor = lyricsTextColor,
                    secondaryColor = lyricsSecondaryColor,
                    accentColor = lyricsAccentColor,
                    lyricsColorStyle = lyricsColorStyle,
                    lyricsFontFamily = lyricsFontFamily,
                    lyricsAlignment = lyricsAlignment,
                    currentPositionProvider = lyricsPositionProvider,
                    playbackSpeedProvider = playbackSpeedProvider,
                    isPlaying = uiState.isPlaying,
                    onSeekTo = onSeekTo,
                    translationEnabled = lyricsTranslationEnabled,
                    showTranslatedLyrics = showTranslatedLyrics,
                    isTranslating = translationBusy,
                    onTranslateLyrics = requestLyricsTranslation,
                    syncOffsetMs = lyricsSyncOffsetMs,
                    onSyncOffsetStep = stepLyricsSyncOffset,
                    onResetSyncOffset = { updateLyricsSyncOffset(0) },
                    onZoom = {
                        viewModel.setQueueExpanded(false)
                        showPlainLyricsPage = true
                    },
                    providerResults = providerResults,
                    selectedProvider = selectedProvider,
                    onProviderSelected = onProviderSelected,
                    onRetryLyrics = onRetryLyrics,
                    onFetchLyrics = onFetchLyrics
                )
            }
        } else if (useWidePlayer && !isLandscapeWindow) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(top = playerColumnTopPadding, bottom = playerColumnBottomPadding)
                    .padding(start = queueDockInset),
                horizontalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                Column(
                    modifier = Modifier
                        .weight(0.54f)
                        .fillMaxHeight()
                        .clipToBounds(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    content = playerControlsContent
                )
                LandscapeLyricsOpener(
                    modifier = Modifier.weight(0.46f).fillMaxHeight(),
                    contentColor = contentColor,
                    secondaryColor = contentSecondary,
                    accentColor = lyricsAccentColor,
                    onClick = {
                        viewModel.setQueueExpanded(false)
                        showPlainLyricsPage = true
                    }
                )
            }
        } else {
            // Keep the queue opener pinned inside the navigation-bar-safe bottom edge.
            // The controls column reserves its 48dp touch area plus a fixed 10dp gap.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 20.dp)
                        .padding(
                            top = (if (compactLandscape) 8.dp else 12.dp) * verticalGapScale,
                            bottom = 58.dp
                        ),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    content = playerControlsContent
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(58.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .height(48.dp)
                            .pointerInput(Unit) {
                                detectVerticalDragGestures { _, dragAmount ->
                                    if (dragAmount < -10f && !queueExpandedForUi && !isLyricsModeEnabled) {
                                        viewModel.setQueueExpanded(true)
                                    }
                                }
                            }
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) {
                                viewModel.setQueueExpanded(!queueExpandedForUi)
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_keyboard_arrow_down),
                            contentDescription = "Open Queue",
                            tint = contentColor.copy(alpha = 0.5f),
                            modifier = Modifier
                                .size(32.dp)
                                .graphicsLayer { rotationZ = 180f }
                        )
                    }
                }
            }
        }
        // The same immersive lyrics dialog must be available in landscape too.
        // The dialog requests MATCH_PARENT width/height, so it can use the full
        // inset-adjusted display instead of remaining confined to the right pane.
        if (showLyricsPage) {
            PlainLyricsPage(
                currentSong = uiState.currentSong,
                syncedLyrics = visibleSyncedLyrics,
                currentPositionProvider = lyricsPositionProvider,
                playbackSpeedProvider = playbackSpeedProvider,
                isPlaying = uiState.isPlaying,
                onSeekTo = onSeekTo,
                onPlayPauseClick = onPlayPauseClick,
                onPreviousClick = onPreviousClick,
                onNextClick = onNextClick,
                canSkipPrevious = canSkipPrevious,
                canSkipNext = canSkipNext,
                plainLyrics = visiblePlainLyrics,
                isLoading = isLyricsLoading,
                lyricsError = lyricsError,
                backgroundBrush = lyricsBackgroundBrush,
                backgroundColor = lyricsBackgroundColor,
                contentColor = lyricsTextColor,
                secondaryColor = lyricsSecondaryColor,
                accentColor = lyricsAccentColor,
                lyricsColorStyle = lyricsColorStyle,
                lyricsFontFamily = lyricsFontFamily,
                lyricsAlignment = lyricsAlignment,
                showTranslatedLyrics = showTranslatedLyrics,
                isTranslating = translationBusy,
                translationMessage = translationMessage,
                onTranslateLyrics = requestLyricsTranslation,
                syncOffsetMs = lyricsSyncOffsetMs,
                onSyncOffsetStep = stepLyricsSyncOffset,
                onResetSyncOffset = { updateLyricsSyncOffset(0) },
                providerResults = providerResults,
                selectedProvider = selectedProvider,
                onProviderSelected = onProviderSelected,
                onRetryLyrics = onRetryLyrics,
                onFetchLyrics = onFetchLyrics,
                onDismiss = {
                    showPlainLyricsPage = false
                    onLyricsModeChanged(false)
                }
            )
        }

        // --- CUSTOM EMBEDDED SLIDING PLAY QUEUE ---
        SlidingQueueDrawer(
            // Do not reveal or shift the queue until the player frame has fully settled.
            isQueueExpanded = queueExpandedForUi && isPlayerVisible,
            onQueueExpandedChange = { viewModel.setQueueExpanded(it) },
            songList = songList,
            currentSongIndex = currentSongIndex,
            isShuffleEnabled = isShuffleEnabled,
            repeatMode = repeatMode,
            sleepTimerMode = sleepTimerMode,
            onReorderQueue = { from, to ->
                viewModel.reorderQueue(from, to, syncPlaybackService = false)
            },
            onReorderFinished = { viewModel.syncQueueWithPlaybackService() },
            onPlaySongAtIndex = { index -> viewModel.playSongAtIndex(index) },
            onToggleShuffle = { viewModel.toggleShuffle() },
            onToggleLoopMode = { viewModel.toggleLoopMode() },
            onShowSleepTimerDialog = { showSleepTimerDialog = true },
            playerBackgroundColor = uiState.playerBackgroundColor,
            dynamicAccentColor = dynamicAccentColor,
            isDark = isDark,
            onSongLongClick = { song -> selectedQueueSongForMenu = song },
            onRemoveFromQueue = { song -> viewModel.removeFromQueue(song.id) },
            playerSharedViewModel = viewModel
        )

        selectedQueueSongForMenu?.let { queueSong ->
            QueueSongActionsBottomSheet(
                song = queueSong,
                playerSharedViewModel = viewModel,
                onDismissRequest = { selectedQueueSongForMenu = null }
            )
        }

        // --- Standalone Sleep Timer Bottom Sheet ---
        if (showSleepTimerDialog) {
            SleepTimerBottomSheet(
                onDismissRequest = { showSleepTimerDialog = false },
                sleepTimerEndTime = sleepTimerEndTime,
                sleepTimerMode = sleepTimerMode,
                onStartTimer = { mins ->
                    viewModel.startCustomSleepTimer(mins)
                },
                onCancelTimer = {
                    viewModel.cancelSleepTimer()
                },
                onSetEndOfSong = { enable ->
                    if (enable) viewModel.setSleepTimerMode(PlayerSharedViewModel.SleepTimerMode.END_OF_SONG)
                    else viewModel.cancelSleepTimer()
                }
            )
        }

        if (showSongInfoDialog) {
            val song = uiState.currentSong
            if (song != null) {
                // Use the actual URI installed in Media3 for the current song. The queue
                // SongItem can retain its original local MediaStore URI while gapless playback
                // is already playing the resolved YouTube network stream.
                val activePlaybackUri = audioService?.getCurrentPlaybackUriForSong(
                    song.id.toString(),
                    song.videoId
                )
                val songFileMetadata by produceState(
                    initialValue = SongFileMetadata(
                        isRemote = SongFileMetadataReader.isRemoteSong(song, activePlaybackUri)
                    ),
                    key1 = song.id,
                    key2 = song.path,
                    key3 = listOf(
                        song.data,
                        song.contentUri.toString(),
                        song.isCachedTrack,
                        song.isDownloadedOffline,
                        song.videoId,
                        activePlaybackUri?.toString(),
                        audioService
                    )
                ) {
                    value = withContext(Dispatchers.IO) {
                        SongFileMetadataReader.read(
                            context.applicationContext,
                            song,
                            activePlaybackUri
                        )
                    }
                }
                val streamFormat by produceState(
                    initialValue = audioService?.getCurrentAudioFormatDetails(song.id.toString()),
                    key1 = audioService,
                    key2 = song.id
                ) {
                    // Track formats and media duration may arrive shortly after opening the dialog.
                    repeat(20) {
                        val latest = audioService?.getCurrentAudioFormatDetails(song.id.toString())
                        if (latest != null) value = latest
                        if (latest?.bitrateBps != null && latest.durationMs != null) return@produceState
                        delay(250L)
                    }
                }
                val onlinePlaybackResolver by produceState<String?>(
                    initialValue = null,
                    key1 = listOf(
                        song.videoId,
                        isVideoMode,
                        songFileMetadata.isRemote,
                        song.isDownloadedOffline,
                        song.isCachedTrack
                    )
                ) {
                    value = null
                    val isOnlineAudio = !isVideoMode &&
                        !song.videoId.isNullOrBlank() &&
                        songFileMetadata.isRemote &&
                        !song.isDownloadedOffline
                    if (isOnlineAudio) {
                        repeat(24) {
                            val resolver = YouTubeMusic.getPlaybackResolverInfo(song.videoId)
                            if (!resolver.isNullOrBlank()) {
                                value = resolver
                                return@produceState
                            }
                            delay(250L)
                        }
                    }
                }
                val onlineStreamMetadata by produceState<OnlineStreamMetadata?>(
                    initialValue = null,
                    key1 = song.videoId,
                    key2 = isVideoMode,
                    key3 = listOf(song.isCachedTrack, songFileMetadata.isRemote)
                ) {
                    value = if (
                        !isVideoMode &&
                        !song.videoId.isNullOrBlank() &&
                        (!song.isCachedTrack || songFileMetadata.isRemote) &&
                        !song.isDownloadedOffline
                    ) {
                        withContext(Dispatchers.IO) {
                            OnlineStreamMetadataReader.read(song.videoId!!)
                        }
                    } else null
                }
                val streamBitrateBps = if (isVideoMode) null else {
                    streamFormat?.bitrateBps?.takeIf { it > 0 } ?: onlineStreamMetadata?.bitrateBps
                }
                val durationMs = when {
                    isVideoMode && (videoPlaybackMetadata?.durationMs ?: 0L) > 0L ->
                        videoPlaybackMetadata?.durationMs ?: 0L
                    song.duration > 0L -> song.duration
                    (streamFormat?.durationMs ?: 0L) > 0L -> streamFormat?.durationMs ?: 0L
                    (onlineStreamMetadata?.durationMs ?: 0L) > 0L -> onlineStreamMetadata?.durationMs ?: 0L
                    (songFileMetadata.durationMs ?: 0L) > 0L -> songFileMetadata.durationMs ?: 0L
                    else -> 0L
                }
                val estimatedStreamSizeBytes = if (
                    songFileMetadata.isRemote && streamBitrateBps != null && durationMs > 0L
                ) {
                    (streamBitrateBps.toDouble() * durationMs.toDouble() / 8000.0)
                        .takeIf { it > 0.0 && it < Long.MAX_VALUE.toDouble() }
                        ?.toLong()
                } else null
                val reportedOnlineStreamBytes = onlineStreamMetadata?.contentLengthBytes
                val reportedVideoStreamBytes = videoPlaybackMetadata?.contentLengthBytes
                    ?.takeIf { isVideoMode && it > 0L }
                val estimatedVideoStreamBytes = videoPlaybackMetadata?.bitrateBps
                    ?.takeIf { isVideoMode && it > 0L && durationMs > 0L }
                    ?.let { bitrate ->
                        (bitrate.toDouble() * durationMs.toDouble() / 8000.0)
                            .takeIf { it > 0.0 && it.isFinite() && it < Long.MAX_VALUE.toDouble() }
                            ?.toLong()
                    }
                val totalSeconds = durationMs.coerceAtLeast(0L) / 1000L
                val durationText = if (durationMs > 0L) {
                    if (totalSeconds >= 3600L) {
                        java.lang.String.format(java.util.Locale.getDefault(), "%d:%02d:%02d",
                            totalSeconds / 3600L, (totalSeconds % 3600L) / 60L, totalSeconds % 60L)
                    } else {
                        java.lang.String.format(java.util.Locale.getDefault(), "%d:%02d",
                            totalSeconds / 60L, totalSeconds % 60L)
                    }
                } else "Duration unavailable until the stream finishes preparing"
                val fileSizeBytes = songFileMetadata.sizeBytes
                val fileBitrateBps = songFileMetadata.bitrateBps
                val estimatedFileBitrateBps = songFileMetadata.estimatedBitrateBps
                val sizeText = if (isVideoMode) {
                    when {
                        reportedVideoStreamBytes != null ->
                            android.text.format.Formatter.formatFileSize(context, reportedVideoStreamBytes)
                        estimatedVideoStreamBytes != null ->
                            "About " + android.text.format.Formatter.formatFileSize(context, estimatedVideoStreamBytes) +
                                " (estimated from the selected stream bitrate and duration)"
                        else -> "Video stream size is not exposed by the selected source"
                    }
                } else when {
                    fileSizeBytes != null ->
                        android.text.format.Formatter.formatFileSize(context, fileSizeBytes)
                    reportedOnlineStreamBytes != null ->
                        android.text.format.Formatter.formatFileSize(context, reportedOnlineStreamBytes) + " (reported audio stream length)"
                    estimatedStreamSizeBytes != null ->
                        "About " + android.text.format.Formatter.formatFileSize(context, estimatedStreamSizeBytes) +
                            " (estimated from stream bitrate and duration)"
                    songFileMetadata.isRemote ->
                        "Streaming source; full-file size varies with the selected audio stream"
                    else -> "File provider does not expose the byte length"
                }
                val bitrateText = if (isVideoMode) {
                    videoPlaybackMetadata?.bitrateBps?.takeIf { it > 0L }?.let {
                        "${(it + 500L) / 1000L} kb/s (selected video stream)"
                    } ?: "Video bitrate is not exposed by the selected stream metadata"
                } else when {
                    fileBitrateBps != null ->
                        "${(fileBitrateBps + 500L) / 1000L} kb/s (file metadata)"
                    streamBitrateBps != null ->
                        "${(streamBitrateBps + 500) / 1000} kb/s (active stream format)"
                    estimatedFileBitrateBps != null ->
                        "${(estimatedFileBitrateBps + 500L) / 1000L} kb/s (estimated from file size and duration)"
                    songFileMetadata.isRemote -> "Stream bitrate is not exposed by the current audio format"
                    else -> "Bitrate metadata is absent; no estimate can be calculated"
                }
                val formatText = if (isVideoMode) {
                    videoPlaybackMetadata?.mimeType?.takeIf { it.isNotBlank() }
                        ?: "Video format not exposed by selected stream"
                } else {
                    songFileMetadata.mimeType
                        ?: streamFormat?.mimeType
                        ?: onlineStreamMetadata?.mimeType
                        ?: songFileMetadata.fileName?.substringAfterLast('.', "")
                            ?.takeIf { it.isNotBlank() }
                            ?.uppercase(java.util.Locale.ROOT)
                            ?.plus(" (file extension)")
                        ?: if (songFileMetadata.isRemote) "Streaming audio (codec not identified yet)"
                           else "Audio format not exposed by file provider"
                }
                val sourceText = when {
                    song.isDownloadedOffline -> "Downloaded audio file (offline)"
                    song.isCachedTrack && !songFileMetadata.isRemote -> "Quantune cache (cached audio stream)"
                    !song.videoId.isNullOrBlank() && songFileMetadata.isRemote -> "YouTube Music stream"
                    songFileMetadata.isRemote -> "Remote audio stream"
                    else -> "Device audio file"
                }
                val displayTitle = (
                    if (isVideoMode) videoPlaybackMetadata?.title?.takeIf { it.isNotBlank() }
                    else null
                ) ?: song.title.takeIf { it.isNotBlank() && !it.equals("Unknown Title", true) }
                    ?: onlineStreamMetadata?.title
                    ?: "Title not supplied by source"
                val displayArtist = (
                    if (isVideoMode) videoPlaybackMetadata?.uploader?.takeIf { it.isNotBlank() }
                    else null
                ) ?: song.artist.takeIf { it.isNotBlank() && !it.equals("Unknown Artist", true) }
                    ?: onlineStreamMetadata?.artist
                    ?: "Artist not supplied by source"
                val details = mutableListOf(
                    "Title" to displayTitle,
                    (if (isVideoMode) "Uploader" else "Artist") to displayArtist,
                    "Album" to if (isVideoMode) {
                        "Not supplied by the video source"
                    } else {
                        song.albumName?.takeIf { it.isNotBlank() && !it.equals("<unknown>", true) }
                            ?: streamFormat?.albumTitle
                            ?: songFileMetadata.album
                            ?: if (song.albumId > 0L) "Album ID ${song.albumId} (title unavailable)" else "Album title unavailable in source metadata"
                    },
                    "Duration" to durationText,
                    "Source" to if (isVideoMode) "YouTube video stream" else sourceText,
                    (if (isVideoMode) "Video size" else "Song size") to sizeText,
                    (if (isVideoMode) "Video bitrate" else "Bitrate") to bitrateText,
                    (if (isVideoMode) "Video format" else "Format") to formatText
                )
                if (isVideoMode) {
                    videoPlaybackMetadata?.resolution?.takeIf { it.isNotBlank() }?.let {
                        details.add("Resolution" to it)
                    }
                    videoPlaybackMetadata?.viewCount?.takeIf { it > 0L }?.let {
                        details.add("Views" to java.text.NumberFormat.getIntegerInstance()
                            .format(it) + " views")
                    }
                    videoPlaybackMetadata?.likeCount?.takeIf { it > 0L }?.let {
                        details.add("Likes" to java.text.NumberFormat.getIntegerInstance().format(it))
                    }
                    videoPlaybackMetadata?.uploadDate?.takeIf { it.isNotBlank() }?.let {
                        details.add("Uploaded" to it)
                    }
                    videoPlaybackMetadata?.description?.takeIf { it.isNotBlank() }?.let {
                        details.add("Description" to it)
                    }
                    videoPlaybackMetadata?.uploaderUrl?.takeIf { it.isNotBlank() }?.let {
                        details.add("Uploader URL" to it)
                    }
                    song.videoId?.takeIf { it.isNotBlank() }?.let {
                        details.add("Video URL" to "https://www.youtube.com/watch?v=$it")
                    }
                } else {
                    onlineStreamMetadata?.audioQuality?.let { details.add("Source audio quality" to it) }
                    onlinePlaybackResolver?.let { details.add("Resolver" to it) }
                    streamFormat?.sampleRateHz?.takeIf { it > 0 }?.let {
                        details.add("Sample rate" to "${it} Hz")
                    }
                }
                details.add((if (isVideoMode) "Queue track ID" else "Song ID") to song.id.toString())
                if (!isVideoMode) {
                    if (song.albumId > 0L) details.add("Album ID" to song.albumId.toString())
                    songFileMetadata.fileName?.let { details.add("File name" to it) }
                    songFileMetadata.filePath?.let { details.add("File path" to it) }
                    if (!songFileMetadata.isRemote && song.dateAdded > 0L) {
                        details.add("Added to device library" to java.text.DateFormat.getDateTimeInstance()
                            .format(java.util.Date(song.dateAdded * 1000L)))
                    }
                }
                if (!song.videoId.isNullOrBlank()) details.add("Video ID" to song.videoId!!)
                if (!isVideoMode) {
                    if (!song.artistId.isNullOrBlank()) details.add("Artist ID" to song.artistId!!)
                    song.lufs?.let { details.add("LUFS" to it.toString()) }
                        ?: details.add("Loudness" to "Not analyzed")
                }
                com.dsann.music.ui.theme.AlertDialog(
                    onDismissRequest = { showSongInfoDialog = false },
                    title = { Text(if (isVideoMode) "Video information" else "Song information", style = DsmusicTheme.typography.titleLarge, fontWeight = FontWeight.Bold) },
                    text = {
                        Column(
                            modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp)
                                .verticalScroll(androidx.compose.foundation.rememberScrollState()),
                            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp)
                        ) {
                            var playbackSpeed by remember(audioService, song.id) {
                                mutableStateOf(
                                    (audioService?.getPlaybackSpeedForLyrics() ?: 1f)
                                        .coerceIn(0.5f, 1.5f)
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    "Playback speed",
                                    style = DsmusicTheme.typography.labelLarge,
                                    color = DsmusicTheme.colorScheme.onSurface
                                )
                                DsmusicTextButton(
                                    onClick = {
                                        playbackSpeed = 1f
                                        audioService?.setPlaybackSpeed(1f)
                                    },
                                    enabled = audioService != null
                                ) {
                                    Text("Reset")
                                }
                            }
                            Text(
                                String.format(java.util.Locale.US, "%.2f×", playbackSpeed),
                                style = DsmusicTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = DsmusicTheme.colorScheme.primary
                            )
                            Slider(
                                value = playbackSpeed,
                                onValueChange = { selectedSpeed ->
                                    val normalizedSpeed = kotlin.math.round(selectedSpeed * 100f) / 100f
                                    playbackSpeed = normalizedSpeed.coerceIn(0.5f, 1.5f)
                                    audioService?.setPlaybackSpeed(playbackSpeed)
                                },
                                valueRange = 0.5f..1.5f,
                                steps = 99,
                                enabled = audioService != null
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("0.5×", style = DsmusicTheme.typography.labelSmall,
                                    color = DsmusicTheme.colorScheme.onSurfaceVariant)
                                Text("1.5×", style = DsmusicTheme.typography.labelSmall,
                                    color = DsmusicTheme.colorScheme.onSurfaceVariant)
                            }
                            details.forEach { (label, value) ->
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                                    Text(label, modifier = Modifier.width(100.dp),
                                        style = DsmusicTheme.typography.labelMedium,
                                        color = DsmusicTheme.colorScheme.onSurfaceVariant)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(value, modifier = Modifier.weight(1f),
                                        style = DsmusicTheme.typography.bodySmall,
                                        color = DsmusicTheme.colorScheme.onSurface)
                                }
                            }
                        }
                    },
                    confirmButton = {
                        DsmusicTextButton(onClick = { showSongInfoDialog = false }) { Text("Close") }
                    }
                )
            }
        }
    }
    }

    if (showFullScreenVisualizer) {
        FullscreenAudioVisualizerDialog(
            audioService = audioService,
            visualizerStyle = visualizerStyle,
            lyricsAccentColor = lyricsAccentColor,
            lyricsTextColor = lyricsTextColor,
            visualizerColorStyle = visualizerColorStyle,
            syncedLyrics = syncedLyrics,
            currentSong = uiState.currentSong,
            currentPositionProvider = currentPositionProvider,
            isPlaying = uiState.isPlaying,
            onVisualizerStyleChange = onVisualizerStyleChange,
            onVisualizerColorStyleChange = onVisualizerColorStyleChange,
            onDismissRequest = { showFullScreenVisualizer = false }
        )
    }
}
