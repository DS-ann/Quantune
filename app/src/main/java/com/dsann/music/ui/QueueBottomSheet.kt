package com.dsann.music.ui

import com.dsann.music.ui.explore.SongArtistWithViews

import com.dsann.music.ui.theme.DsmusicCard
import com.dsann.music.ui.theme.DsmusicSurface
import com.dsann.music.ui.theme.DsmusicButton
import com.dsann.music.ui.theme.DsmusicOutlinedButton
import com.dsann.music.ui.theme.DsmusicTextButton
import com.dsann.music.ui.theme.DsmusicFilterChip
import com.dsann.music.ui.theme.DsmusicSwitchControl
import android.annotation.SuppressLint
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import com.dsann.music.ui.theme.HorizontalDivider
import com.dsann.music.ui.theme.Icon
import com.dsann.music.ui.theme.IconButton
import com.dsann.music.ui.theme.ListItem
import com.dsann.music.ui.theme.ListItemDefaults
import com.dsann.music.ui.theme.ListItemShapes
import com.dsann.music.ui.theme.DsmusicTheme
import com.dsann.music.ui.theme.Surface
import com.dsann.music.ui.theme.Text
import com.dsann.music.ui.theme.Checkbox
import com.dsann.music.ui.theme.DropdownMenu
import com.dsann.music.ui.theme.DropdownMenuItem
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.fragment.app.FragmentActivity
import com.dsann.music.util.FavoritesManager
import coil.compose.AsyncImage
import com.dsann.music.R
import com.dsann.music.model.SongItem
import com.dsann.music.data.lyrics.LineSyncedLyricTimeline
import androidx.compose.runtime.produceState
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.dsann.music.ui.theme.DsmusicAppThemeFromPreferences
import com.dsann.music.viewmodel.PlayerSharedViewModel
import com.dsann.music.util.SongDownloader
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor


class QueueBottomSheet : BottomSheetDialogFragment() {

    private lateinit var viewModel: PlayerSharedViewModel

    override fun onStart() {
        super.onStart()
        val sheetDialog = dialog as? com.google.android.material.bottomsheet.BottomSheetDialog ?: return
        val sheetContainer = sheetDialog.findViewById<View>(
            com.google.android.material.R.id.design_bottom_sheet
        ) ?: return

        // The Compose queue surface is borderless; keep Material's dialog container
        // transparent so its default drawable cannot draw a second white perimeter.
        sheetDialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        sheetContainer.setBackgroundColor(android.graphics.Color.TRANSPARENT)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        viewModel = ViewModelProvider(requireActivity())[PlayerSharedViewModel::class.java]
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        return ComposeView(requireContext()).apply {
            setContent {
                val currentSong by viewModel.currentSong.collectAsStateWithLifecycle()
                val playerBackgroundColor by viewModel.playerBackgroundColor.collectAsStateWithLifecycle()
                DsmusicAppThemeFromPreferences(
                    dynamicAlbumColor = if (currentSong != null) playerBackgroundColor else null
                ) {
                    QueueBottomSheetContent(
                        viewModel = viewModel,
                        onSongLongClick = { song, queueIndex ->
                            showQueueSongActions(requireContext(), song, queueIndex, viewModel)
                        }
                    )
                }
            }
        }
    }
}

/**
 * A queue row during drag preview. The dragged song is temporarily replaced by one
 * stable placeholder; all remaining songs keep their own keys and animate into place.
 */
internal data class QueueDisplayEntry(
    val song: SongItem,
    /** Index in the canonical queue. This distinguishes repeated copies of one track. */
    val sourceIndex: Int,
    /** Bundle-saveable, unique key for this occurrence of a track in the queue. */
    val stableKey: String
)

internal fun buildQueueDisplayEntries(
    songs: List<SongItem>,
    draggedEntryKey: String?,
    targetIndex: Int?
): List<QueueDisplayEntry> {
    // SongItem.id is not unique per queue occurrence: online IDs use String.hashCode(),
    // and the same track may intentionally be queued more than once. Give each occurrence
    // a deterministic key while keeping that key attached to its row during drag preview.
    val occurrenceCounts = HashMap<Long, Int>()
    val entries = songs.mapIndexed { index, song ->
        val occurrence = occurrenceCounts[song.id] ?: 0
        occurrenceCounts[song.id] = occurrence + 1
        QueueDisplayEntry(
            song = song,
            sourceIndex = index,
            stableKey = "queue:" + song.id + ":" + occurrence
        )
    }

    if (draggedEntryKey == null || targetIndex == null || entries.isEmpty()) {
        return entries
    }
    val fromIndex = entries.indexOfFirst { it.stableKey == draggedEntryKey }
    if (fromIndex < 0) return entries
    val safeTarget = targetIndex.coerceIn(0, entries.lastIndex)
    return com.dsann.music.util.OrderUtils.move(entries, fromIndex, safeTarget)
}

/**
 * Queue overflow menu shared by the standalone sheet and the expanded player queue.
 * Entering selection mode changes the vertical-ellipsis control into a three-line menu.
 */
@Composable
internal fun QueueManagementMenu(
    selectionMode: Boolean,
    selectedCount: Int,
    queueSize: Int,
    isBusy: Boolean,
    onSelect: () -> Unit,
    onDownloadQueue: () -> Unit,
    onConvertQueueToPlaylist: () -> Unit,
    onSelectAll: () -> Unit,
    onDownloadSelected: () -> Unit,
    onAddSelectedToPlaylist: () -> Unit,
    onDone: () -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(
            onClick = { expanded = true },
            enabled = queueSize > 0 || selectionMode
        ) {
            Icon(
                imageVector = if (selectionMode) Icons.Rounded.Menu else Icons.Rounded.MoreVert,
                contentDescription = if (selectionMode) "Queue selection actions" else "Queue actions",
                tint = DsmusicTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp)
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            if (!selectionMode) {
                DropdownMenuItem(
                    text = { Text("Select") },
                    leadingIcon = { Icon(Icons.Rounded.Check, null) },
                    enabled = queueSize > 0 && !isBusy,
                    onClick = {
                        expanded = false
                        onSelect()
                    }
                )
                DropdownMenuItem(
                    text = { Text("Download full queue") },
                    leadingIcon = { Icon(Icons.Rounded.Download, null) },
                    enabled = queueSize > 0 && !isBusy,
                    onClick = {
                        expanded = false
                        onDownloadQueue()
                    }
                )
                DropdownMenuItem(
                    text = { Text("Convert to playlist") },
                    leadingIcon = { Icon(Icons.Rounded.PlaylistAdd, null) },
                    enabled = queueSize > 0 && !isBusy,
                    onClick = {
                        expanded = false
                        onConvertQueueToPlaylist()
                    }
                )
            } else {
                DropdownMenuItem(
                    text = { Text("Select all") },
                    leadingIcon = { Icon(Icons.Rounded.Check, null) },
                    enabled = queueSize > 0 && !isBusy,
                    onClick = {
                        expanded = false
                        onSelectAll()
                    }
                )
                DropdownMenuItem(
                    text = { Text("Download selected ($selectedCount)") },
                    leadingIcon = { Icon(Icons.Rounded.Download, null) },
                    enabled = selectedCount > 0 && !isBusy,
                    onClick = {
                        expanded = false
                        onDownloadSelected()
                    }
                )
                DropdownMenuItem(
                    text = { Text("Add to playlist / Create") },
                    leadingIcon = { Icon(Icons.Rounded.PlaylistAdd, null) },
                    enabled = selectedCount > 0 && !isBusy,
                    onClick = {
                        expanded = false
                        onAddSelectedToPlaylist()
                    }
                )
                DropdownMenuItem(
                    text = { Text("Cancel selection") },
                    leadingIcon = { Icon(Icons.Rounded.Close, null) },
                    enabled = true,
                    onClick = {
                        expanded = false
                        onDone()
                    }
                )
            }
        }
    }
}

/** Local playlist destination picker used for both the full queue and a selection. */
@Composable
internal fun QueuePlaylistActionDialog(
    viewModel: PlayerSharedViewModel,
    songs: List<SongItem>,
    show: Boolean,
    onDismiss: () -> Unit,
    onComplete: () -> Unit
) {
    if (!show || songs.isEmpty()) return
    val playlists by viewModel.localPlaylistsFlow.collectAsStateWithLifecycle(emptyList())
    val scope = rememberCoroutineScope()
    val youtubeVideoIds = remember(songs) {
        songs.mapNotNull { song ->
            song.videoId?.trim()?.takeIf { videoId ->
                videoId.length == 11 &&
                    videoId.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '_' || it == '-' }
            }
        }.distinct()
    }
    var showDestinationPicker by remember(show) {
        mutableStateOf(youtubeVideoIds.isNotEmpty())
    }
    var showLocalPlaylistPicker by remember(show) {
        mutableStateOf(youtubeVideoIds.isEmpty())
    }
    var showYouTubePlaylistPicker by remember(show) { mutableStateOf(false) }
    var creatingPlaylist by remember(show) { mutableStateOf(false) }
    var createInProgress by remember(show) { mutableStateOf(false) }

    if (showDestinationPicker && !creatingPlaylist) {
        PlaylistDestinationPickerDialog(
            showYouTubeMusicOption = youtubeVideoIds.isNotEmpty(),
            onQuantunePlaylistSelected = {
                showDestinationPicker = false
                showLocalPlaylistPicker = true
            },
            onYouTubeMusicSelected = {
                showDestinationPicker = false
                showYouTubePlaylistPicker = true
            },
            onDismiss = onDismiss
        )
    }

    if (showLocalPlaylistPicker && !creatingPlaylist) {
        LocalPlaylistPickerDialog(
            playlists = playlists,
            onCreateNew = {
                showLocalPlaylistPicker = false
                creatingPlaylist = true
            },
            onPlaylistSelected = { playlist ->
                viewModel.addSongsToLocalPlaylist(playlist.id, songs)
                SnackbarController.showMessage(
                    "Added ${songs.size} tracks to ${playlist.title}"
                )
                onComplete()
            },
            onDismiss = onDismiss
        )
    }

    if (showYouTubePlaylistPicker && youtubeVideoIds.isNotEmpty()) {
        YouTubeMusicPlaylistPickerDialog(
            videoIds = youtubeVideoIds,
            onPlaylistAdded = { playlistTitle ->
                SnackbarController.showMessage(
                    "Added ${youtubeVideoIds.size} tracks to YouTube Music playlist: $playlistTitle"
                )
                onComplete()
            },
            onDismiss = onDismiss
        )
    }

    if (creatingPlaylist) {
        CreateLocalPlaylistDialog(
            onConfirm = { name ->
                if (!createInProgress) {
                    createInProgress = true
                    scope.launch {
                        try {
                            viewModel.createLocalPlaylistWithSongs(name, songs)
                            SnackbarController.showMessage(
                                "Created playlist and added ${songs.size} tracks"
                            )
                            onComplete()
                        } catch (error: Exception) {
                            SnackbarController.showMessage(
                                error.message ?: "Couldn't create the playlist."
                            )
                        } finally {
                            createInProgress = false
                        }
                    }
                }
            },
            onDismiss = {
                if (!createInProgress) {
                    creatingPlaylist = false
                    if (youtubeVideoIds.isNotEmpty()) showDestinationPicker = true
                    else showLocalPlaylistPicker = true
                }
            }
        )
    }
}

/**
 * Start only downloads that are not already running or complete. Calling downloadSong on
 * an active item would cancel it, so active IDs must be filtered before dispatching a batch.
 */
internal fun startQueueDownloads(
    scope: CoroutineScope,
    context: Context,
    songs: List<SongItem>,
    onFinished: (started: Int, skipped: Int, error: Throwable?) -> Unit
) {
    scope.launch {
        try {
            val uniqueSongs = songs.distinctBy { song ->
                song.videoId?.takeIf { it.isNotBlank() } ?: "local:${song.id}"
            }
            val eligible = withContext(Dispatchers.IO) {
                uniqueSongs.filter { song ->
                    val videoId = song.videoId?.takeIf { it.isNotBlank() }
                        ?: return@filter false
                    !SongDownloader.isDownloading(videoId) &&
                        !SongDownloader.isSongDownloaded(context.applicationContext, song)
                }
            }
            var started = 0
            var skipped = uniqueSongs.size - eligible.size
            eligible.forEach { song ->
                if (SongDownloader.startDownloadIfNotActive(context.applicationContext, song)) {
                    started += 1
                } else {
                    skipped += 1
                }
            }
            onFinished(started, skipped, null)
        } catch (error: Exception) {
            onFinished(0, songs.size, error)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun QueueBottomSheetContent(
    viewModel: PlayerSharedViewModel,
    onSongLongClick: (SongItem, Int) -> Unit = { _, _ -> }
) {
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    val songList by viewModel.songListFlow.collectAsStateWithLifecycle()
    val currentSongIndex by viewModel.currentSongIndexFlow.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val queueActionScope = rememberCoroutineScope()
    val selectionEntries = remember(songList) { buildQueueDisplayEntries(songList, null, null) }
    val selectionKeys = remember(selectionEntries) { selectionEntries.map { it.stableKey } }
    var selectionMode by remember { mutableStateOf(false) }
    var selectedQueueKeys by remember { mutableStateOf(emptySet<String>()) }
    var queuePlaylistSongs by remember { mutableStateOf(emptyList<SongItem>()) }
    var showQueuePlaylistDialog by remember { mutableStateOf(false) }
    var isBulkDownloadRunning by remember { mutableStateOf(false) }

    LaunchedEffect(selectionKeys) {
        selectedQueueKeys = selectedQueueKeys.intersect(selectionKeys.toSet())
        if (selectionKeys.isEmpty()) {
            selectionMode = false
            selectedQueueKeys = emptySet()
        }
    }
    val selectedQueueSongs = remember(selectionEntries, selectedQueueKeys) {
        selectionEntries.filter { it.stableKey in selectedQueueKeys }.map { it.song }
    }
    val requestQueueDownloads: (List<SongItem>) -> Unit = { requestedSongs ->
        if (!isBulkDownloadRunning) {
            isBulkDownloadRunning = true
            startQueueDownloads(queueActionScope, context, requestedSongs) { started, skipped, error ->
                isBulkDownloadRunning = false
                if (error != null) {
                    SnackbarController.showMessage(error.message ?: "Couldn't start queue downloads.")
                } else if (started > 0) {
                    SnackbarController.showMessage(
                        "Started $started downloads" +
                            if (skipped > 0) " • skipped $skipped already downloaded, active, or local" else ""
                    )
                } else {
                    SnackbarController.showMessage("No new downloads to start. The queue is already available offline or downloading.")
                }
                selectionMode = false
                selectedQueueKeys = emptySet()
            }
        }
    }
    val toggleQueueSelection: (String) -> Unit = { key ->
        selectedQueueKeys = if (key in selectedQueueKeys) selectedQueueKeys - key
        else selectedQueueKeys + key
    }
    val exitQueueSelection: () -> Unit = {
        selectionMode = false
        selectedQueueKeys = emptySet()
    }
    val openFullQueuePlaylist: () -> Unit = {
        queuePlaylistSongs = songList.toList()
        selectedQueueKeys = emptySet()
        showQueuePlaylistDialog = queuePlaylistSongs.isNotEmpty()
    }
    val openSelectedQueuePlaylist: () -> Unit = {
        queuePlaylistSongs = selectedQueueSongs.toList()
        showQueuePlaylistDialog = queuePlaylistSongs.isNotEmpty()
    }

    // The queue stays in its original order while dragging. Only the dragged card
    // follows the finger; the final reorder is applied when the gesture is released.
    val displayedSongs = songList

    val lazyListState = rememberLazyListState()
    val dragHandleWidthPx = with(LocalDensity.current) { 48.dp.toPx() }
    val dragHandleTrailingInsetPx = with(LocalDensity.current) { 26.dp.toPx() }
    val dragDropState = rememberDragDropState(
        lazyListState = lazyListState,
        onDragFinished = { from, to, commit ->
            if (commit && from in songList.indices && to in songList.indices && from != to) {
                viewModel.reorderQueue(from, to, syncPlaybackService = false)
                viewModel.syncQueueWithPlaybackService()
            }
        }
    )
    val draggedEntryKey = dragDropState.draggedItemKey as? String
    val displayEntries = remember(songList, draggedEntryKey, dragDropState.currentIndexOfDraggedItem) {
        buildQueueDisplayEntries(songList, draggedEntryKey, dragDropState.currentIndexOfDraggedItem)
    }
    ClearRecentDraggedItemAnimationSkip(dragDropState)

    // Auto-scroll to currently playing track on initial load
    LaunchedEffect(currentSongIndex) {
        if (dragDropState.currentIndexOfDraggedItem != null) return@LaunchedEffect
        if (currentSongIndex in displayedSongs.indices) {
            val distance = abs(lazyListState.firstVisibleItemIndex - currentSongIndex)
            if (distance > 24) {
                lazyListState.scrollToItem(currentSongIndex)
            } else {
                lazyListState.animateScrollToItem(currentSongIndex)
            }
        }
    }

    DsmusicSurface(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (isLandscape) Modifier.fillMaxHeight(0.9f) else Modifier.wrapContentHeight()),
        shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
        color = DsmusicTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 6.dp,
        showBorder = false
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 16.dp, bottom = 24.dp)
                .then(if (isLandscape) Modifier.padding(start = 88.dp, end = 24.dp) else Modifier),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Drag Handle
            Box(
                modifier = Modifier
                    .width(48.dp)
                    .height(6.dp)
                    .clip(CircleShape)
                    .background(DsmusicTheme.colorScheme.outlineVariant)
            )

            if (!isLandscape) {
                // PORTRAIT: Standard Flow Layout
                Spacer(modifier = Modifier.height(20.dp))

                // Title & Counter Strip
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Up Next",
                        style = DsmusicTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = DsmusicTheme.colorScheme.onSurface
                    )

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = if (selectionMode) "${selectedQueueKeys.size} selected" else "${displayedSongs.size} tracks",
                            style = DsmusicTheme.typography.labelMedium,
                            color = DsmusicTheme.colorScheme.onSurfaceVariant,
                            fontWeight = FontWeight.Bold
                        )
                        if (!selectionMode && displayedSongs.size > 1 && draggedEntryKey == null) {
                            IconButton(onClick = { viewModel.clearQueueExceptCurrentSong() }) {
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_delete),
                                    contentDescription = "Clear queue except playing song",
                                    modifier = Modifier.size(20.dp),
                                    tint = DsmusicTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        QueueManagementMenu(
                            selectionMode = selectionMode,
                            selectedCount = selectedQueueKeys.size,
                            queueSize = displayedSongs.size,
                            isBusy = isBulkDownloadRunning,
                            onSelect = { selectionMode = true; selectedQueueKeys = emptySet() },
                            onDownloadQueue = { requestQueueDownloads(songList) },
                            onConvertQueueToPlaylist = openFullQueuePlaylist,
                            onSelectAll = { selectedQueueKeys = selectionKeys.toSet() },
                            onDownloadSelected = { requestQueueDownloads(selectedQueueSongs) },
                            onAddSelectedToPlaylist = openSelectedQueuePlaylist,
                            onDone = exitQueueSelection
                        )
                    }
                }

                QueueSyncedLyricPreview(
                    viewModel = viewModel,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 4.dp, bottom = 8.dp)
                )

                HorizontalDivider(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    color = DsmusicTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                )

                // Content Area
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 520.dp)
                        .then(
                            if (selectionMode) Modifier else Modifier.queueDragHandleInput(
                                dragDropState = dragDropState,
                                handleWidthPx = dragHandleWidthPx,
                                trailingInsetPx = dragHandleTrailingInsetPx
                            )
                        )
                ) {
                    if (displayedSongs.isEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(vertical = 64.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_queue_music),
                                contentDescription = null,
                                modifier = Modifier.size(72.dp),
                                tint = DsmusicTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(
                                "Your queue is empty",
                                style = DsmusicTheme.typography.titleMedium,
                                color = DsmusicTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        LazyColumn(
                            state = lazyListState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 32.dp),
                            verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)
                        ) {
                            itemsIndexed(
                                items = displayEntries,
                                key = { _, entry -> entry.stableKey },
                                contentType = { _, _ -> "queue-song" }
                            ) { displayIndex, entry ->
                                val recentlyDropped = entry.stableKey == dragDropState.recentlyDraggedItemKey
                                val animatedModifier = if (
                                    recentlyDropped
                                ) Modifier else Modifier.animateItem(
                                    fadeInSpec = null,
                                    fadeOutSpec = null,
                                    placementSpec = spring(
                                        dampingRatio = Spring.DampingRatioNoBouncy,
                                        stiffness = 1_600f
                                    )
                                )
                                QueueDisplayRow(
                                    entry = entry,
                                    displayIndex = displayIndex,
                                    songs = displayedSongs,
                                    currentSongIndex = currentSongIndex,
                                    dragDropState = dragDropState,
                                    itemModifier = animatedModifier,
                                    selectionMode = selectionMode,
                                    isSelected = entry.stableKey in selectedQueueKeys,
                                    onToggleSelection = { toggleQueueSelection(entry.stableKey) },
                                    onLongClick = onSongLongClick,
                                    onSwipeRemove = { index -> viewModel.removeFromQueueAt(index) },
                                    onPlaySongAtIndex = { index -> viewModel.playSongAtIndex(index) }
                                )
                            }
                        }
                        QueueDraggedSongOverlay(
                            songs = displayedSongs,
                            displayEntries = displayEntries,
                            currentSongIndex = currentSongIndex,
                            dragDropState = dragDropState,
                            contentPadding = PaddingValues(start = 20.dp, end = 20.dp),
                            selectionMode = selectionMode,
                            onToggleSelection = toggleQueueSelection,
                            onSongLongClick = onSongLongClick,
                            onSwipeRemove = { index -> viewModel.removeFromQueueAt(index) },
                            onPlaySongAtIndex = { index -> viewModel.playSongAtIndex(index) }
                        )
                    }
                }
            } else {
                // LANDSCAPE: Split-Screen Dashboard
                Spacer(modifier = Modifier.height(24.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(28.dp)
                ) {
                    // LEFT PANE: Sidebar Selector (40%)
                    Column(
                        modifier = Modifier
                            .weight(0.4f)
                            .fillMaxHeight()
                            .padding(bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column {
                                Text(
                                    text = "Audio Queue",
                                    style = DsmusicTheme.typography.headlineSmall.copy(
                                        fontWeight = FontWeight.ExtraBold,
                                        letterSpacing = (-0.5).sp
                                    ),
                                    color = DsmusicTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = if (selectionMode) "${selectedQueueKeys.size} selected" else "${displayedSongs.size} tracks loaded",
                                    style = DsmusicTheme.typography.bodySmall,
                                    color = DsmusicTheme.colorScheme.onSurfaceVariant,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            if (!selectionMode && displayedSongs.size > 1 && draggedEntryKey == null) {
                                IconButton(onClick = { viewModel.clearQueueExceptCurrentSong() }) {
                                    Icon(
                                        painter = painterResource(id = R.drawable.ic_delete),
                                        contentDescription = "Clear queue except playing song",
                                        modifier = Modifier.size(20.dp),
                                        tint = DsmusicTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            QueueManagementMenu(
                                selectionMode = selectionMode,
                                selectedCount = selectedQueueKeys.size,
                                queueSize = displayedSongs.size,
                                isBusy = isBulkDownloadRunning,
                                onSelect = { selectionMode = true; selectedQueueKeys = emptySet() },
                                onDownloadQueue = { requestQueueDownloads(songList) },
                                onConvertQueueToPlaylist = openFullQueuePlaylist,
                                onSelectAll = { selectedQueueKeys = selectionKeys.toSet() },
                                onDownloadSelected = { requestQueueDownloads(selectedQueueSongs) },
                                onAddSelectedToPlaylist = openSelectedQueuePlaylist,
                                onDone = exitQueueSelection
                            )
                        }

                        QueueSyncedLyricPreview(
                            viewModel = viewModel,
                            modifier = Modifier.fillMaxWidth()
                        )

                        HorizontalDivider(color = DsmusicTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))

                        Text(
                            text = "VIEW SOURCE",
                            style = DsmusicTheme.typography.labelSmall.copy(letterSpacing = 1.5.sp),
                            fontWeight = FontWeight.Bold,
                            color = DsmusicTheme.colorScheme.primary
                        )

                        QueueSidebarItem(
                            label = "Up Next",
                            isSelected = true,
                            icon = { 
                                Icon(
                                    imageVector = Icons.Rounded.PlayArrow, 
                                    contentDescription = null,
                                    modifier = Modifier.size(22.dp)
                                ) 
                            },
                            onClick = {}
                        )
                    }

                    // RIGHT PANE: Native Segmented LazyColumn (60%)
                    Box(
                        modifier = Modifier
                            .weight(0.6f)
                            .fillMaxHeight()
                            .then(
                                if (selectionMode) Modifier else Modifier.queueDragHandleInput(
                                    dragDropState = dragDropState,
                                    handleWidthPx = dragHandleWidthPx,
                                    trailingInsetPx = dragHandleTrailingInsetPx
                                )
                            )
                    ) {
                        if (displayedSongs.isEmpty()) {
                            Column(
                                modifier = Modifier.fillMaxSize(),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_queue_music),
                                    contentDescription = null,
                                    modifier = Modifier.size(60.dp),
                                    tint = DsmusicTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                                )
                                Spacer(modifier = Modifier.height(12.dp))
                                Text(
                                    "Queue is empty",
                                    style = DsmusicTheme.typography.titleMedium,
                                    color = DsmusicTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        } else {
                            LazyColumn(
                                state = lazyListState,
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(end = 20.dp, bottom = 24.dp),
                                verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)
                            ) {
                                itemsIndexed(
                                    items = displayEntries,
                                    key = { _, entry -> entry.stableKey },
                                    contentType = { _, _ -> "queue-song" }
                                ) { displayIndex, entry ->
                                    val recentlyDropped = entry.stableKey == dragDropState.recentlyDraggedItemKey
                                    val animatedModifier = if (
                                    recentlyDropped
                                ) Modifier else Modifier.animateItem(
                                        fadeInSpec = null,
                                        fadeOutSpec = null,
                                        placementSpec = spring(
                                            dampingRatio = Spring.DampingRatioNoBouncy,
                                            stiffness = 1_600f
                                        )
                                    )
                                    QueueDisplayRow(
                                        entry = entry,
                                        displayIndex = displayIndex,
                                        songs = displayedSongs,
                                        currentSongIndex = currentSongIndex,
                                        dragDropState = dragDropState,
                                        itemModifier = animatedModifier,
                                        selectionMode = selectionMode,
                                        isSelected = entry.stableKey in selectedQueueKeys,
                                        onToggleSelection = { toggleQueueSelection(entry.stableKey) },
                                        onLongClick = onSongLongClick,
                                        onSwipeRemove = { index -> viewModel.removeFromQueueAt(index) },
                                        onPlaySongAtIndex = { index -> viewModel.playSongAtIndex(index) }
                                    )
                                }
                            }
                            QueueDraggedSongOverlay(
                                songs = displayedSongs,
                                displayEntries = displayEntries,
                                currentSongIndex = currentSongIndex,
                                dragDropState = dragDropState,
                                contentPadding = PaddingValues(end = 20.dp),
                                selectionMode = selectionMode,
                                onToggleSelection = toggleQueueSelection,
                                onSongLongClick = onSongLongClick,
                                onSwipeRemove = { index -> viewModel.removeFromQueueAt(index) },
                                onPlaySongAtIndex = { index -> viewModel.playSongAtIndex(index) }
                            )
                        }
                    }
                }
            }
        }
    }

    QueuePlaylistActionDialog(
        viewModel = viewModel,
        songs = queuePlaylistSongs,
        show = showQueuePlaylistDialog,
        onDismiss = {
            showQueuePlaylistDialog = false
            queuePlaylistSongs = emptyList()
        },
        onComplete = {
            showQueuePlaylistDialog = false
            queuePlaylistSongs = emptyList()
            exitQueueSelection()
        }
    )
}


@Composable
internal fun QueueSyncedLyricPreview(
    viewModel: PlayerSharedViewModel,
    modifier: Modifier = Modifier
) {
    val lyrics by viewModel.syncedLyrics.collectAsStateWithLifecycle()
    val currentSong by viewModel.currentSong.collectAsStateWithLifecycle()
    val currentPosition by viewModel.currentPosition.collectAsStateWithLifecycle()
    val duration by viewModel.duration.collectAsStateWithLifecycle()
    val isPlaying by viewModel.isPlaying.collectAsStateWithLifecycle()
    val audioService by viewModel.audioServiceState.collectAsStateWithLifecycle()
    var preparedTimeline by remember(lyrics) {
        mutableStateOf<List<LineSyncedLyricTimeline.Entry>?>(null)
    }
    LaunchedEffect(lyrics) {
        preparedTimeline = null
        preparedTimeline = withContext(Dispatchers.Default) {
            LineSyncedLyricTimeline.build(lyrics.orEmpty())
        }
    }
    val timeline = preparedTimeline.orEmpty()
    val songKey = currentSong?.videoId?.takeIf { it.isNotBlank() }
        ?: currentSong?.path?.takeIf { it.isNotBlank() }
        ?: currentSong?.id?.toString()
    val positionProvider = remember(audioService, viewModel) {
        {
            audioService?.getCurrentPositionForLyrics()
                ?: viewModel.currentPosition.value
        }
    }
    val activeLine by produceState<String?>(
        initialValue = null,
        songKey,
        timeline,
        duration,
        isPlaying,
        positionProvider,
        currentPosition
    ) {
        while (true) {
            val positionMs = positionProvider().coerceAtLeast(0).toLong()
            val index = LineSyncedLyricTimeline.activeIndexAt(
                timeline = timeline,
                positionMs = positionMs,
                durationMs = duration.toLong().coerceAtLeast(0L)
            )
            val nextText = timeline.getOrNull(index)?.line?.content?.trim()
                ?.takeIf { it.isNotEmpty() }
            if (value != nextText) value = nextText
            delay(
                if (android.os.Build.VERSION.SDK_INT <= android.os.Build.VERSION_CODES.M) 84L
                else if (isPlaying) 48L else 84L
            )
        }
    }

    if (!activeLine.isNullOrBlank()) {
        Row(
            modifier = modifier
                .clip(RoundedCornerShape(12.dp))
                .background(DsmusicTheme.colorScheme.primaryContainer.copy(alpha = 0.54f))
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_lyrics),
                contentDescription = "Current lyric",
                tint = DsmusicTheme.colorScheme.primary,
                modifier = Modifier.size(15.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = activeLine.orEmpty(),
                style = DsmusicTheme.typography.bodySmall.copy(
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = 17.sp
                ),
                color = DsmusicTheme.colorScheme.onSurface,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun QueueListItem(
    song: SongItem,
    isPlaying: Boolean,
    shapes: ListItemShapes,
    dragDropState: DragDropState? = null,
    index: Int = -1,
    showDivider: Boolean = true,
    onLongClick: () -> Unit = {},
    onSwipeRemove: () -> Unit = {},
    rowKey: String = song.id.toString(),
    selectionMode: Boolean = false,
    isSelected: Boolean = false,
    isDragging: Boolean = false,
    onToggleSelection: () -> Unit = {},
    @SuppressLint("ModifierParameter") modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val latestSwipeRemove = rememberUpdatedState(onSwipeRemove)
    val swipeThresholdPx = with(LocalDensity.current) { 88.dp.toPx() }
    val swipeOffset = remember(rowKey) { Animatable(0f) }
    var swipeDragOffset by remember(rowKey) { mutableFloatStateOf(0f) }
    val swipeAnimationScope = rememberCoroutineScope()
    val rowInteractionSource = remember(rowKey) { MutableInteractionSource() }
    val taperedDividersEnabled = rememberTaperedSongDividersEnabled()

    Row(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                val distance = abs(swipeOffset.value + swipeDragOffset)
                translationX = swipeOffset.value + swipeDragOffset
                // A small fade and compression make the row feel like it is leaving,
                // while the horizontal translation remains the primary dismissal cue.
                val fade = (distance / (swipeThresholdPx * 3f)).coerceIn(0f, 0.65f)
                alpha = 1f - fade
                scaleY = 1f - fade * 0.06f
            }
            .pointerInput(rowKey, swipeThresholdPx, selectionMode) {
                if (!selectionMode) {
                val dismissalWidthPx = size.width.toFloat().coerceAtLeast(swipeThresholdPx)
                var horizontalTravel = 0f
                var dismissing = false
                detectHorizontalDragGestures(
                    onDragStart = {
                        horizontalTravel = 0f
                        if (!dismissing) swipeDragOffset = 0f
                    },
                    onHorizontalDrag = { change, dragAmount ->
                        if (!dismissing) {
                            horizontalTravel += dragAmount
                            change.consume()
                            swipeDragOffset = (swipeDragOffset + dragAmount).coerceIn(
                                -dismissalWidthPx,
                                dismissalWidthPx
                            )
                        }
                    },
                    onDragEnd = {
                        val releasedOffset = swipeDragOffset
                        when {
                            !dismissing && abs(horizontalTravel) >= swipeThresholdPx -> {
                                dismissing = true
                                val direction = if (horizontalTravel < 0f) -1f else 1f
                                val targetOffset = direction * (dismissalWidthPx + swipeThresholdPx)
                                swipeAnimationScope.launch {
                                    swipeOffset.snapTo(releasedOffset)
                                    swipeDragOffset = 0f
                                    swipeOffset.animateTo(
                                        targetOffset,
                                        animationSpec = tween(durationMillis = 190)
                                    )
                                    latestSwipeRemove.value()
                                }
                            }
                            !dismissing -> {
                                swipeAnimationScope.launch {
                                    swipeOffset.snapTo(releasedOffset)
                                    swipeDragOffset = 0f
                                    swipeOffset.animateTo(
                                        0f,
                                        animationSpec = spring(
                                            dampingRatio = Spring.DampingRatioNoBouncy,
                                            stiffness = Spring.StiffnessMedium
                                        )
                                    )
                                }
                            }
                        }
                        horizontalTravel = 0f
                    },
                    onDragCancel = {
                        horizontalTravel = 0f
                        if (!dismissing) {
                            val releasedOffset = swipeDragOffset
                            swipeAnimationScope.launch {
                                swipeOffset.snapTo(releasedOffset)
                                swipeDragOffset = 0f
                                swipeOffset.animateTo(
                                    0f,
                                    animationSpec = spring(
                                        dampingRatio = Spring.DampingRatioNoBouncy,
                                        stiffness = Spring.StiffnessMedium
                                    )
                                )
                            }
                        }
                    }
                )
                }
            }
            .clip(shapes.shape)
            .background(
                when {
                    isDragging -> DsmusicTheme.colorScheme.primaryContainer.copy(alpha = 0.42f)
                    isPlaying -> DsmusicTheme.colorScheme.primary.copy(alpha = 0.18f)
                    else -> Color.Transparent
                }
            )
            .taperedSongDivider(
                enabled = taperedDividersEnabled && showDivider,
                color = DsmusicTheme.colorScheme.outlineVariant.copy(alpha = 0.24f)
            )
            .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (selectionMode) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onToggleSelection),
                contentAlignment = Alignment.Center
            ) {
                Checkbox(
                    checked = isSelected,
                    onCheckedChange = { onToggleSelection() }
                )
            }
            Spacer(modifier = Modifier.width(4.dp))
        }

        Row(
            modifier = Modifier
                .weight(1f)
                .combinedClickable(
                    interactionSource = rowInteractionSource,
                    indication = null,
                    onClick = {
                        if (selectionMode) onToggleSelection() else onClick()
                    },
                    onLongClick = {
                        if (!selectionMode) onLongClick()
                    }
                )
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val albumArtModel = remember(song.id, song.thumbnailUrl, song.albumId, song.path) {
                song.getAlbumArtUri() ?: R.drawable.default_album_art
            }
            Box(
                modifier = Modifier.size(52.dp),
                contentAlignment = Alignment.Center
            ) {
                AsyncImage(
                    model = albumArtModel,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(12.dp))
                )
                if (isPlaying) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.Black.copy(alpha = 0.5f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = "Playing",
                            tint = Color.White,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = song.title,
                    fontWeight = if (isPlaying) FontWeight.ExtraBold else FontWeight.SemiBold,
                    fontSize = 16.sp,
                    color = if (isPlaying) DsmusicTheme.colorScheme.primary else DsmusicTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                SongArtistWithViews(
                    artist = song.artist,
                    videoId = song.videoId,
                    initialViewCount = song.viewCount,
                    style = DsmusicTheme.typography.bodySmall.copy(fontSize = 13.sp),
                    color = if (isPlaying) DsmusicTheme.colorScheme.primary.copy(alpha = 0.8f)
                        else DsmusicTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
        }

        Spacer(modifier = Modifier.width(4.dp))

        if (!selectionMode) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clickable(
                        interactionSource = remember(rowKey) { MutableInteractionSource() },
                        indication = null,
                        onClick = {}
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "=",
                    color = DsmusicTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                    fontSize = 27.sp,
                    fontWeight = FontWeight.Bold,
                    lineHeight = 27.sp
                )
            }
        } else {
            Spacer(modifier = Modifier.width(48.dp))
        }
    }
}

@Composable
internal fun QueueDisplayRow(
    entry: QueueDisplayEntry,
    displayIndex: Int,
    songs: List<SongItem>,
    currentSongIndex: Int,
    dragDropState: DragDropState,
    itemModifier: Modifier,
    selectionMode: Boolean = false,
    isSelected: Boolean = false,
    onToggleSelection: () -> Unit = {},
    onLongClick: (SongItem, Int) -> Unit,
    onSwipeRemove: (Int) -> Unit,
    onPlaySongAtIndex: (Int) -> Unit
) {
    val song = entry.song
    val originalIndex = entry.sourceIndex
    val isPlaying = currentSongIndex == originalIndex &&
        songs.getOrNull(currentSongIndex)?.id == song.id
    val isDragged = entry.stableKey == dragDropState.draggedItemKey
    val shapes = ListItemDefaults.segmentedShapes(index = displayIndex, count = songs.size)

    // Keep this keyed item composed so its long-press pointer gesture survives
    // reordering. The visible copy is rendered by QueueDraggedSongOverlay.
    Box(
        itemModifier
            .fillMaxWidth()
            .graphicsLayer { alpha = if (isDragged) 0f else 1f }
    ) {
        QueueListItem(
            song = song,
            isPlaying = isPlaying,
            shapes = shapes,
            dragDropState = dragDropState,
            index = originalIndex,
            showDivider = displayIndex < songs.lastIndex,
            rowKey = entry.stableKey,
            selectionMode = selectionMode,
            isSelected = isSelected,
            onToggleSelection = onToggleSelection,
            onLongClick = { onLongClick(song, originalIndex) },
            onSwipeRemove = { onSwipeRemove(originalIndex) },
            onClick = { if (originalIndex >= 0) onPlaySongAtIndex(originalIndex) }
        )
    }
}

@Composable
internal fun QueueDraggedSongOverlay(
    songs: List<SongItem>,
    displayEntries: List<QueueDisplayEntry>,
    currentSongIndex: Int,
    dragDropState: DragDropState,
    contentPadding: PaddingValues,
    selectionMode: Boolean = false,
    onToggleSelection: (String) -> Unit = {},
    onSongLongClick: (SongItem, Int) -> Unit,
    onSwipeRemove: (Int) -> Unit,
    onPlaySongAtIndex: (Int) -> Unit
) {
    val draggedEntryKey = dragDropState.draggedItemKey as? String ?: return
    val entry = displayEntries.firstOrNull { it.stableKey == draggedEntryKey } ?: return
    val song = entry.song
    val y = dragDropState.draggedItemOffset ?: return
    val targetIndex = dragDropState.currentIndexOfDraggedItem
        ?.coerceIn(0, (songs.size - 1).coerceAtLeast(0)) ?: return
    val originalIndex = entry.sourceIndex
    if (originalIndex !in songs.indices) return
    val isPlaying = currentSongIndex == originalIndex &&
        songs.getOrNull(currentSongIndex)?.id == song.id
    val shapes = ListItemDefaults.segmentedShapes(index = targetIndex, count = songs.size)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(contentPadding)
            .zIndex(20f)
            .graphicsLayer {
                translationY = y
                scaleX = 1f
                scaleY = 1f
                shadowElevation = 0f
                shape = RoundedCornerShape(18.dp)
            }
    ) {
        QueueListItem(
            song = song,
            isPlaying = isPlaying,
            shapes = shapes,
            dragDropState = null,
            index = targetIndex,
            showDivider = targetIndex < songs.lastIndex,
            rowKey = entry.stableKey,
            selectionMode = selectionMode,
            isDragging = true,
            onToggleSelection = { onToggleSelection(entry.stableKey) },
            onLongClick = { onSongLongClick(song, originalIndex) },
            onSwipeRemove = { onSwipeRemove(originalIndex) },
            modifier = Modifier.fillMaxWidth(),
            onClick = { onPlaySongAtIndex(originalIndex) }
        )
    }
}

@Composable
fun QueueSidebarItem(
    label: String,
    isSelected: Boolean,
    icon: @Composable () -> Unit,
    onClick: () -> Unit
) {
    DsmusicSurface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = if (isSelected) DsmusicTheme.colorScheme.secondaryContainer.copy(alpha = 0.8f) else Color.Transparent,
        contentColor = if (isSelected) DsmusicTheme.colorScheme.onSecondaryContainer else DsmusicTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth(),
        showBorder = false
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            icon()
            Text(
                text = label,
                style = DsmusicTheme.typography.bodyMedium,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

class DragDropState(
    val lazyListState: LazyListState,
    private val scope: CoroutineScope,
    private val edgeScrollThresholdPx: Float,
    private val maxAutoScrollSpeedPxPerSecond: Float,
    private val onDragFinished: (Int, Int, Boolean) -> Unit
) {
    var draggedDistance by mutableFloatStateOf(0f)
    var initiallyDraggedElement by mutableStateOf<LazyListItemInfo?>(null)
    var currentIndexOfDraggedItem by mutableStateOf<Int?>(null)
    private var pointerY by mutableFloatStateOf(0f)
    private var pointerOffsetWithinDraggedItem = 0f
    var recentlyDraggedItemKey: Any? by mutableStateOf(null)
        private set
    private var autoScrollDirection = 0f
    private var autoScrollIntensity = 0f
    private var autoScrollJob: Job? = null

    val draggedItemKey: Any?
        get() = initiallyDraggedElement?.key

    val isDragging: Boolean
        get() = currentIndexOfDraggedItem != null

    val draggedItemOffset: Float?
        get() = initiallyDraggedElement?.let {
            // The overlay stays directly under the pointer, even when the list is
            // auto-scrolling beneath a stationary finger.
            pointerY - pointerOffsetWithinDraggedItem
        }

    private fun beginDrag(item: LazyListItemInfo, initialIndex: Int, initialPointerY: Float) {
        stopAutoScroll()
        draggedDistance = 0f
        initiallyDraggedElement = item
        currentIndexOfDraggedItem = initialIndex
        pointerY = initialPointerY
        pointerOffsetWithinDraggedItem = initialPointerY - item.offset.toFloat()
    }

    fun hasVisibleRowAt(y: Float): Boolean =
        lazyListState.layoutInfo.visibleItemsInfo.any { y >= it.offset && y < it.offset + it.size }

    fun onDragStartAtPosition(
        position: Offset,
        containerWidthPx: Float,
        handleWidthPx: Float,
        trailingInsetPx: Float
    ): Boolean {
        val handleRight = containerWidthPx - trailingInsetPx
        val handleLeft = handleRight - handleWidthPx
        if (position.x !in handleLeft..handleRight) return false
        val item = lazyListState.layoutInfo.visibleItemsInfo.firstOrNull {
            position.y >= it.offset && position.y < it.offset + it.size
        } ?: return false
        beginDrag(item, item.index, position.y)
        return true
    }

    fun onDragStart(offset: Offset) {
        val item = lazyListState.layoutInfo.visibleItemsInfo.firstOrNull {
            offset.y.toInt() in it.offset..(it.offset + it.size)
        } ?: return
        beginDrag(item, item.index, offset.y)
    }

    /** Start from the row and the exact pointer position inside its drag handle. */
    fun onDragStartAtIndex(index: Int, handleLocalY: Float, handleHeightPx: Float) {
        val item = lazyListState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return
        val handleTopInRow = ((item.size - handleHeightPx) / 2f).coerceAtLeast(0f)
        beginDrag(
            item = item,
            initialIndex = item.index,
            initialPointerY = item.offset + handleTopInRow + handleLocalY
        )
    }

    fun onDragInterrupted(commit: Boolean) {
        val originalIndex = initiallyDraggedElement?.index ?: -1
        val targetIndex = currentIndexOfDraggedItem ?: originalIndex
        val shouldCommit = commit &&
            originalIndex >= 0 &&
            targetIndex >= 0 &&
            originalIndex != targetIndex

        recentlyDraggedItemKey = initiallyDraggedElement?.key.takeIf { shouldCommit }
        stopAutoScroll()

        // The callback commits at most once. On cancellation it only discards the
        // local preview; the canonical queue was never mutated during the drag.
        onDragFinished(originalIndex, targetIndex, shouldCommit)

        initiallyDraggedElement = null
        currentIndexOfDraggedItem = null
        draggedDistance = 0f
        pointerY = 0f
        pointerOffsetWithinDraggedItem = 0f
    }

    fun clearRecentlyDraggedItemKey(key: Any?) {
        if (recentlyDraggedItemKey == key) recentlyDraggedItemKey = null
    }

    /**
     * Find the insertion slot from the measured row bounds rather than multiplying
     * travel by one estimated row height. This handles variable-height rows and
     * long jumps in one pointer update without leaving the placeholder behind.
     *
     * The dragged occurrence is already represented at currentTarget in displayEntries.
     * Remove it conceptually, find the first remaining row below the dragged centre,
     * then translate that preview index back to the canonical queue insertion index.
     */
    private fun updateTargetFromPointer() {
        val anchor = initiallyDraggedElement ?: return
        val layoutInfo = lazyListState.layoutInfo
        // Use the placeholder's actually laid-out slot when Compose has not yet
        // applied the latest target update; pointer events can arrive faster than
        // a recomposition on a long drag.
        val renderedPlaceholderIndex = layoutInfo.visibleItemsInfo
            .firstOrNull { it.key == anchor.key }
            ?.index
        val currentTarget = renderedPlaceholderIndex
            ?: currentIndexOfDraggedItem
            ?: anchor.index
        val draggedCenter = pointerY - pointerOffsetWithinDraggedItem + anchor.size / 2f
        val rows = layoutInfo.visibleItemsInfo
            .filter { it.key != anchor.key }
            .sortedBy { it.offset + it.size / 2f }
        if (rows.isEmpty()) return

        val next = rows.firstOrNull {
            draggedCenter < it.offset + it.size / 2f
        }
        val previous = rows.lastOrNull {
            draggedCenter >= it.offset + it.size / 2f
        }
        val target = when {
            next != null -> {
                if (next.index < currentTarget) next.index else next.index - 1
            }
            previous != null -> {
                if (previous.index < currentTarget) previous.index + 1 else previous.index
            }
            else -> currentTarget
        }
        val lastIndex = (layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
        currentIndexOfDraggedItem = target.coerceIn(0, lastIndex)
    }

    /**
     * Track the pointer in the stable queue viewport's coordinate space instead of
     * accumulating deltas. This prevents drift when pointer events are coalesced and
     * keeps the dragged row directly under the finger during long moves and auto-scroll.
     */
    fun onDragToPosition(position: Offset) {
        if (initiallyDraggedElement == null) return
        val deltaY = position.y - pointerY
        if (kotlin.math.abs(deltaY) >= 0.01f) {
            draggedDistance += deltaY
            pointerY = position.y
        }
        updateTargetFromPointer()
        updateAutoScroll()
    }

    fun onDrag(dragAmount: Offset) {
        onDragToPosition(Offset(0f, pointerY + dragAmount.y))
    }

    private fun updateAutoScroll() {
        val layoutInfo = lazyListState.layoutInfo
        val viewportStart = layoutInfo.viewportStartOffset.toFloat()
        val viewportEnd = layoutInfo.viewportEndOffset.toFloat()
        val viewportHeight = (viewportEnd - viewportStart).coerceAtLeast(1f)
        val edgeSize = edgeScrollThresholdPx.coerceAtMost(viewportHeight / 3f).coerceAtLeast(1f)

        val topProximity = ((viewportStart + edgeSize - pointerY) / edgeSize).coerceIn(0f, 1f)
        val bottomProximity = ((pointerY - (viewportEnd - edgeSize)) / edgeSize).coerceIn(0f, 1f)
        val direction = when {
            topProximity > 0f -> -1f
            bottomProximity > 0f -> 1f
            else -> 0f
        }
        val proximity = when {
            topProximity > 0f -> topProximity
            bottomProximity > 0f -> bottomProximity
            else -> 0f
        }
        // Preserve the original linear edge-scroll response and full scroll speed.
        val intensity = proximity

        if (direction == 0f || currentIndexOfDraggedItem == null) {
            stopAutoScroll()
            return
        }

        autoScrollDirection = direction
        autoScrollIntensity = intensity
        if (autoScrollJob?.isActive == true) return

        autoScrollJob = scope.launch {
            var lastFrameNanos = 0L
            while (autoScrollDirection != 0f && currentIndexOfDraggedItem != null) {
                // Use display vsync directly. Decorative animation FPS caps must not
                // pause or starve a user-controlled drag scroll.
                val frameNanos = withFrameNanos { it }
                val elapsedNanos = if (lastFrameNanos > 0L && frameNanos > lastFrameNanos) {
                    (frameNanos - lastFrameNanos).coerceAtMost(50_000_000L)
                } else {
                    16_666_667L
                }
                lastFrameNanos = frameNanos

                val pixelsPerSecond = maxAutoScrollSpeedPxPerSecond * autoScrollIntensity
                val requested = autoScrollDirection * pixelsPerSecond *
                    (elapsedNanos / 1_000_000_000f)
                val consumed = lazyListState.scrollBy(requested)
                // Re-evaluate against the new measured row positions. This keeps the
                // placeholder aligned while auto-scroll moves the list under the pointer.
                if (kotlin.math.abs(consumed) >= 0.1f) updateTargetFromPointer()

                if (kotlin.math.abs(consumed) < 0.1f) {
                    // At the absolute list boundary. A new drag event can restart this
                    // loop if the user moves away from the boundary and re-enters.
                    autoScrollDirection = 0f
                    autoScrollIntensity = 0f
                    autoScrollJob = null
                    break
                }
            }
        }
    }

    private fun stopAutoScroll() {
        autoScrollDirection = 0f
        autoScrollIntensity = 0f
        autoScrollJob?.cancel()
        autoScrollJob = null
    }
}

@Composable
internal fun ClearRecentDraggedItemAnimationSkip(dragDropState: DragDropState) {
    val recentlyDraggedKey = dragDropState.recentlyDraggedItemKey
    LaunchedEffect(dragDropState, recentlyDraggedKey) {
        val key = recentlyDraggedKey ?: return@LaunchedEffect
        // Let the released row snap directly to its final slot for one composed frame.
        // Re-enabling animateItem before that frame can replay its old (pre-drag) position.
        withFrameNanos { _ -> Unit }
        dragDropState.clearRecentlyDraggedItemKey(key)
    }
}

@Composable
fun rememberDragDropState(
    lazyListState: LazyListState,
    onDragFinished: (Int, Int, Boolean) -> Unit = { _, _, _ -> }
): DragDropState {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    // Preserve the original edge zone and auto-scroll speed. The drop-slot
    // placement animation is accelerated separately so the gap keeps pace.
    val edgeScrollThresholdPx = with(density) { 104.dp.toPx() }
    val maxAutoScrollSpeedPxPerSecond = with(density) { 620.dp.toPx() }
    val currentOnDragFinished = rememberUpdatedState(onDragFinished)
    return remember(lazyListState, edgeScrollThresholdPx, maxAutoScrollSpeedPxPerSecond) {
        DragDropState(
            lazyListState = lazyListState,
            scope = scope,
            edgeScrollThresholdPx = edgeScrollThresholdPx,
            maxAutoScrollSpeedPxPerSecond = maxAutoScrollSpeedPxPerSecond,
            onDragFinished = { from, to, commit -> currentOnDragFinished.value(from, to, commit) }
        )
    }
}


/**
 * Keep queue drag pointer ownership outside LazyColumn's virtualized rows.
 *
 * A row-local pointerInput is cancelled when edge auto-scroll moves that row outside
 * LazyColumn's composition window. This stable viewport handler survives that scroll,
 * while accepting long-press starts only inside the trailing 48dp drag handle.
 */
fun Modifier.queueDragHandleInput(
    dragDropState: DragDropState,
    handleWidthPx: Float,
    trailingInsetPx: Float
): Modifier = pointerInput(dragDropState, handleWidthPx, trailingInsetPx) {
    awaitEachGesture {
        val down = awaitFirstDown(
            requireUnconsumed = false,
            pass = PointerEventPass.Initial
        )
        val handleRight = size.width.toFloat() - trailingInsetPx
        val handleLeft = handleRight - handleWidthPx
        val startsOnHandle = down.position.x in handleLeft..handleRight &&
            dragDropState.hasVisibleRowAt(down.position.y)

        if (!startsOnHandle) {
            // Observe but do not consume normal row taps, swipes or parent gestures.
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
            } while (event.changes.any { it.pressed })
        } else {
            var lastObservedPosition = down.position
            // Watch in the Initial pass so the child handle's no-op clickable cannot
            // consume the down before the stable parent sees the long-press timeout.
            val longPressReached = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id }
                        ?: return@withTimeoutOrNull false
                    if (!change.pressed) return@withTimeoutOrNull false
                    lastObservedPosition = change.position
                    if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                        // A pre-long-press move remains available to LazyColumn scrolling.
                        return@withTimeoutOrNull false
                    }
                }
                false
            } == null

            if (longPressReached) {
                val started = dragDropState.onDragStartAtPosition(
                    position = down.position,
                    containerWidthPx = size.width.toFloat(),
                    handleWidthPx = handleWidthPx,
                    trailingInsetPx = trailingInsetPx
                )
                if (started) {
                    // Include any small in-bounds finger drift during the long-press wait.
                    val initialDrift = lastObservedPosition - down.position
                    if (initialDrift != Offset.Zero) dragDropState.onDragToPosition(lastObservedPosition)

                    var pointerStillDown = true
                    while (pointerStillDown) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            pointerStillDown = false
                        } else {
                            val delta = change.position - change.previousPosition
                            if (delta != Offset.Zero) dragDropState.onDragToPosition(change.position)
                            change.consume()
                        }
                    }
                    dragDropState.onDragInterrupted(commit = true)
                }
            } else {
                // The gesture ended or moved before long-press; leave it to the row/list.
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                } while (event.changes.any { it.pressed })
            }
        }
    }
}

fun Modifier.dragContainer(dragDropState: DragDropState, enabled: Boolean): Modifier {
    if (!enabled) return this
    return this.then(
        Modifier.pointerInput(dragDropState) {
            detectDragGesturesAfterLongPress(
                onDragStart = { offset -> dragDropState.onDragStart(offset) },
                onDragEnd = { dragDropState.onDragInterrupted(commit = true) },
                onDragCancel = { dragDropState.onDragInterrupted(commit = false) },
                onDrag = { change, dragAmount ->
                    change.consume()
                    dragDropState.onDrag(dragAmount)
                }
            )
        }
    )
}


/**
 * Opens the regular song action sheet from a queue row, excluding the redundant
 * "Add to queue" action because the track is already in the active queue.
 */
fun showQueueSongActions(
    context: Context,
    song: SongItem,
    queueIndex: Int,
    viewModel: PlayerSharedViewModel
) {
    val activity = context.findFragmentActivity() ?: return
    val fragmentManager = activity.supportFragmentManager
    if (fragmentManager.isStateSaved) return

    val sheet = SongActionsBottomSheet.newInstance(song, showAddToQueue = false, showRemoveFromQueue = true, showDelete = false, queueSongMode = true)
    sheet.setActionListener(object : SongActionsBottomSheet.ActionListener {
        override fun onPlay(song: SongItem) {
            viewModel.playSongAtIndex(queueIndex)
        }

        override fun onPlayNext(song: SongItem) {
            viewModel.addToQueueNext(song)
        }

        override fun onAddToQueue(song: SongItem) = Unit
        override fun onDelete(song: SongItem) { viewModel.removeFromQueueAt(queueIndex) }
        override fun onEdit(song: SongItem) = Unit

        override fun onFavorite(song: SongItem, isFav: Boolean) {
            FavoritesManager(context).setFavorite(song.id, isFav)
        }

        override fun onShare(song: SongItem) {
            runCatching {
                val shareText = song.videoId?.takeIf { it.isNotBlank() }
                    ?.let { "https://music.youtube.com/watch?v=$it" }
                    ?: song.contentUri.toString()
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, "Listen to ${song.title}: $shareText")
                }
                context.startActivity(Intent.createChooser(intent, "Share Song"))
            }
        }
    })
    sheet.show(fragmentManager, "QueueSongActionsBottomSheet")
}

private fun Context.findFragmentActivity(): FragmentActivity? {
    var current: Context = this
    while (current is ContextWrapper) {
        if (current is FragmentActivity) return current
        current = current.baseContext
    }
    return current as? FragmentActivity
}
