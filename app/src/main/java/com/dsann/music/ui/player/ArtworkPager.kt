package com.dsann.music.ui.player

import android.content.Context
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import com.dsann.music.ui.theme.Icon
import com.dsann.music.ui.theme.DsmusicTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import coil.compose.rememberAsyncImagePainter
import coil.imageLoader
import coil.size.Precision
import coil.compose.AsyncImagePainter
import coil.request.ImageRequest
import com.dsann.music.R
import com.dsann.music.model.SongItem
import com.dsann.music.viewmodel.PlayerSharedViewModel
import com.dsann.music.ui.theme.observeKey
import kotlinx.coroutines.flow.collect
import kotlin.math.roundToInt

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ArtworkPager(
    viewModel: PlayerSharedViewModel,
    currentSong: SongItem,
    songList: List<SongItem>,
    currentSongIndex: Int,
    context: Context,
    modifier: Modifier = Modifier,
    userScrollEnabled: Boolean = true
) {
    val artworkShapeName by context
        .getSharedPreferences("AppSettings", Context.MODE_PRIVATE)
        .observeKey("player_artwork_shape", "Rounded")
    val playerLayout by context
        .getSharedPreferences("AppSettings", Context.MODE_PRIVATE)
        .observeKey("player_layout", "Standard")
    val embeddedCurrentArtwork by viewModel.currentSongArtwork.collectAsStateWithLifecycle()
    val artworkShape = remember(artworkShapeName, playerLayout) {
        DsmCoverShapes.forPlayerLayout(playerLayout, artworkShapeName)
    }

    // Decode covers close to their display size with the same ceiling on every Android
    // version. Full-resolution artwork beyond the display scale wastes memory bandwidth.
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    // A consistent decode ceiling avoids oversized bitmaps and repeated resampling
    // across all devices, without disabling artwork features based on a RAM heuristic.
    val artworkTargetSizePx = remember(
        configuration.screenWidthDp,
        configuration.screenHeightDp,
        density.density
    ) {
        (minOf(configuration.screenWidthDp, configuration.screenHeightDp) * density.density)
            .roundToInt()
            .coerceIn(256, 768)
    }

    // Keep adjacent covers warm on modern devices. On API 23, speculative decoding
    // competes with local audio-file reads; the selected page still loads its own cover.
    val neighborArtworkUrls = remember(songList, currentSong, currentSongIndex) {
        // Warm the selected cover as soon as the queue index changes, not only its
        // neighbours. The pager can then reveal a decoded image instead of a blank frame.
        buildList {
            // Warm the upcoming track first: it is the page the skip animation reveals.
            // Keep one additional upcoming cover ready for rapid consecutive skips.
            addAll(listOf(currentSongIndex + 1, currentSongIndex + 2, currentSongIndex - 1)
                .mapNotNull { songList.getOrNull(it) })
            add(currentSong)
        }
            .distinctBy { it.id }
            .mapNotNull(::resolveArtworkUrl)
    }
    LaunchedEffect(neighborArtworkUrls, artworkTargetSizePx) {
        val loader = context.imageLoader
        neighborArtworkUrls.forEach { url ->
            val request = ImageRequest.Builder(context)
                .data(url.toUri())
                .size(artworkTargetSizePx, artworkTargetSizePx)
                .precision(Precision.INEXACT)
                // Keep prefetch and visible-page requests consistent. A crossfading
                // prefetch can race the pager and briefly reveal a stale bitmap.
                .crossfade(false)
                .build()
            loader.enqueue(request)
        }
    }

    val pagerState = rememberPagerState(
        initialPage = currentSongIndex.coerceAtLeast(0)
    ) {
        songList.size.coerceAtLeast(1)
    }

    // Queue restoration and playback can continue while the activity is stopped. Never
    // animate the artwork pager in the background: on return, snap it to the service's
    // authoritative current song instead of replaying a stale partial page transition.
    val lifecycleOwner = LocalLifecycleOwner.current
    var isHostResumed by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    var resumeRevision by remember(lifecycleOwner) { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        var hasBeenStopped = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    hasBeenStopped = true
                    isHostResumed = false
                }
                Lifecycle.Event.ON_RESUME -> {
                    if (hasBeenStopped || !isHostResumed) {
                        resumeRevision++
                    }
                    hasBeenStopped = false
                    isHostResumed = true
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // The restored song, queue and index can arrive in separate StateFlow emissions.
    // Do not move the pager until all three identify the same queue entry.
    val selectionIsConsistent = currentSongIndex >= 0 &&
        songList.getOrNull(currentSongIndex)?.id == currentSong.id
    var hasEstablishedInitialPage by remember { mutableStateOf(false) }
    var lastHandledResumeRevision by remember { mutableIntStateOf(resumeRevision) }

    // Establish the restored page without an opening animation. If playback advances or the
    // queue is restored while the app is backgrounded, also snap on resume. Only genuine
    // foreground track changes use the animated cover transition.
    LaunchedEffect(
        currentSong.id,
        currentSongIndex,
        pagerState.pageCount,
        selectionIsConsistent,
        isHostResumed,
        resumeRevision
    ) {
        if (!isHostResumed || !selectionIsConsistent || currentSongIndex !in 0 until pagerState.pageCount) {
            return@LaunchedEffect
        }

        val isFirstPositioning = !hasEstablishedInitialPage
        val isResumeSync = resumeRevision != lastHandledResumeRevision
        if (pagerState.currentPage != currentSongIndex ||
            pagerState.currentPageOffsetFraction != 0f
        ) {
            if (isFirstPositioning || isResumeSync) {
                pagerState.scrollToPage(currentSongIndex)
            } else {
                pagerState.animateScrollToPage(
                    page = currentSongIndex,
                    pageOffsetFraction = 0f,
                    animationSpec = tween(
                        durationMillis = 220,
                        easing = FastOutSlowInEasing
                    )
                )
            }
        }

        hasEstablishedInitialPage = true
        lastHandledResumeRevision = resumeRevision
    }

    // Retain the last successfully decoded cover while the next track's image
    // request is loading. This prevents a one-frame placeholder flash during skips.
    var lastReadyArtworkPainter by remember { mutableStateOf<Painter?>(null) }

    // A page may change the playing song only after a real drag interaction settles.
    // Programmatic pager synchronization (including track changes while backgrounded) can
    // therefore never be mistaken for a user swipe and fed back into the ViewModel.
    val latestIsHostResumed by rememberUpdatedState(isHostResumed)
    val latestCurrentSongIndex by rememberUpdatedState(currentSongIndex)
    val latestSelectionIsConsistent by rememberUpdatedState(selectionIsConsistent)
    val latestSongCount by rememberUpdatedState(songList.size)
    var userDragPending by remember(pagerState) { mutableStateOf(false) }
    var userDragObservedScroll by remember(pagerState) { mutableStateOf(false) }

    LaunchedEffect(pagerState) {
        pagerState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start && latestIsHostResumed) {
                userDragPending = true
                userDragObservedScroll = false
            }
        }
    }

    LaunchedEffect(pagerState, isHostResumed) {
        if (!isHostResumed) {
            userDragPending = false
            userDragObservedScroll = false
            return@LaunchedEffect
        }

        // Observe scroll state independently from drag events. This handles both a quick
        // flick and a long drag without waiting forever if the activity is stopped mid-gesture.
        snapshotFlow { pagerState.isScrollInProgress to userDragPending }
            .collect { (isScrolling, hasPendingUserDrag) ->
                if (hasPendingUserDrag && isScrolling) {
                    userDragObservedScroll = true
                }
                if (hasPendingUserDrag && userDragObservedScroll && !isScrolling) {
                    userDragPending = false
                    userDragObservedScroll = false
                    val destinationPage = pagerState.settledPage
                    if (
                        latestIsHostResumed &&
                        latestSelectionIsConsistent &&
                        destinationPage in 0 until latestSongCount &&
                        destinationPage != latestCurrentSongIndex
                    ) {
                        viewModel.playSongAtIndex(destinationPage)
                    }
                }
            }
    }

    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center
    ) {
        HorizontalPager(
            state = pagerState,
            // Keep page identity stable when queue positions change during a skip.
            key = { page -> songList.getOrNull(page)?.id ?: currentSong.id },
            userScrollEnabled = userScrollEnabled,
            // Neighbour covers are already prefetched into Coil; compose only the visible page.
            beyondViewportPageCount = 0,
            modifier = Modifier.fillMaxSize().clip(artworkShape)
        ) { page ->
            // Queue entries are authoritative for pager pages. currentSong and
            // currentSongIndex can be published in separate StateFlow emissions, so
            // never replace a page's queue item with the temporarily stale currentSong.
            val song = songList.getOrNull(page) ?: currentSong
            val videoId = song.videoId
            val artworkUrl = remember(song.id, song.thumbnailUrl, song.albumId, song.path, videoId) {
                resolveArtworkUrl(song)
            }
            // Cached tracks keep their cover in D.S Music's persistent artwork store.
            // Downloaded-file covers still use the ViewModel bytes on Android 6, where Coil
            // cannot reliably decode embedded artwork from the active file URI.
            val savedArtworkForPage = if (
                song.id == currentSong.id &&
                (song.isCachedTrack || (
                    android.os.Build.VERSION.SDK_INT <= android.os.Build.VERSION_CODES.M &&
                    song.isDownloadedOffline
                ))
            ) {
                embeddedCurrentArtwork?.takeIf { it.isNotEmpty() }
            } else {
                null
            }
            val artworkModel: Any? = savedArtworkForPage ?: artworkUrl?.toUri()
            val imageRequest = remember(context, artworkModel, artworkTargetSizePx) {
                artworkModel?.let {
                    ImageRequest.Builder(context)
                        .data(it)
                        .size(artworkTargetSizePx, artworkTargetSizePx)
                        .precision(Precision.INEXACT)
                        // The pager provides the smooth track transition. A second
                        // image crossfade inside each moving page can layer the outgoing
                        // bitmap over the incoming cover and leave a remnant after a skip.
                        .crossfade(false)
                        .build()
                }
            }

            val imagePainter = rememberAsyncImagePainter(model = imageRequest)
            val loadedPainter = (imagePainter.state as? AsyncImagePainter.State.Success)?.painter
            val imageFailed = imagePainter.state is AsyncImagePainter.State.Error

            // Only the selected song may replace the shared fallback painter. An
            // outgoing page completing late must never overwrite the incoming cover.
            LaunchedEffect(song.id, loadedPainter, currentSong.id, selectionIsConsistent) {
                if (
                    loadedPainter != null &&
                    song.id == currentSong.id &&
                    selectionIsConsistent
                ) {
                    lastReadyArtworkPainter = loadedPainter
                }
            }

            val visiblePainter = when {
                loadedPainter != null -> loadedPainter
                imageRequest != null && !imageFailed -> lastReadyArtworkPainter
                else -> null
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(artworkShape)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                DsmusicTheme.colorScheme.surfaceVariant,
                                DsmusicTheme.colorScheme.surfaceContainerHighest
                            )
                        )
                    )
                    .drawWithContent {
                        drawContent()
                        val side = size.minDimension
                        when (playerLayout) {
                            "Vinyl" -> {
                                // Pressed-record grooves and a centre label.
                                val ringColor = androidx.compose.ui.graphics.Color.White
                                listOf(0.28f, 0.38f, 0.47f).forEach { fraction ->
                                    drawCircle(
                                        color = ringColor.copy(alpha = 0.16f),
                                        radius = side * fraction,
                                        style = androidx.compose.ui.graphics.drawscope.Stroke(
                                            width = (side * 0.004f).coerceAtLeast(1f)
                                        )
                                    )
                                }
                                drawCircle(
                                    color = androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.45f),
                                    radius = side * 0.105f
                                )
                                drawCircle(
                                    color = ringColor.copy(alpha = 0.55f),
                                    radius = side * 0.105f,
                                    style = androidx.compose.ui.graphics.drawscope.Stroke(
                                        width = (side * 0.006f).coerceAtLeast(1f)
                                    )
                                )
                                drawCircle(
                                    color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.7f),
                                    radius = side * 0.012f
                                )
                            }
                            "Cassette" -> {
                                // Tape window, twin reels, and a shell outline.
                                val shell = androidx.compose.ui.graphics.Color.White
                                drawRoundRect(
                                    color = androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.36f),
                                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(side * 0.045f),
                                    style = androidx.compose.ui.graphics.drawscope.Stroke(
                                        width = (side * 0.018f).coerceAtLeast(1.5f)
                                    )
                                )
                                drawRoundRect(
                                    color = androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.34f),
                                    topLeft = androidx.compose.ui.geometry.Offset(size.width * 0.12f, size.height * 0.16f),
                                    size = androidx.compose.ui.geometry.Size(size.width * 0.76f, size.height * 0.19f),
                                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(side * 0.025f)
                                )
                                listOf(0.34f, 0.66f).forEach { x ->
                                    val reelCenter = androidx.compose.ui.geometry.Offset(size.width * x, size.height * 0.68f)
                                    drawCircle(
                                        color = androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.45f),
                                        radius = side * 0.115f,
                                        center = reelCenter
                                    )
                                    drawCircle(
                                        color = shell.copy(alpha = 0.64f),
                                        radius = side * 0.115f,
                                        center = reelCenter,
                                        style = androidx.compose.ui.graphics.drawscope.Stroke(
                                            width = (side * 0.012f).coerceAtLeast(1f)
                                        )
                                    )
                                    drawCircle(
                                        color = shell.copy(alpha = 0.52f),
                                        radius = side * 0.035f,
                                        center = reelCenter
                                    )
                                }
                                drawRoundRect(
                                    color = shell.copy(alpha = 0.54f),
                                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(side * 0.045f),
                                    style = androidx.compose.ui.graphics.drawscope.Stroke(
                                        width = (side * 0.006f).coerceAtLeast(1f)
                                    )
                                )
                            }
                            else -> Unit
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                if (visiblePainter != null) {
                    Image(
                        painter = visiblePainter,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize().clip(artworkShape),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_music_note),
                        contentDescription = null,
                        tint = DsmusicTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                        modifier = Modifier.size(96.dp)
                    )
                }
            }
        }
    }
}


private fun resolveArtworkUrl(song: SongItem): String? {
    val thumbnail = song.thumbnailUrl?.takeIf { it.isNotBlank() }
    val videoId = song.videoId
    return when {
        thumbnail != null -> SongItem.enhanceThumbnailUrl(thumbnail)
        !videoId.isNullOrBlank() -> "https://img.youtube.com/vi/$videoId/hqdefault.jpg"
        song.albumId > 0L -> song.getAlbumArtUri()?.toString()
        !song.path.isNullOrBlank() &&
            !song.path!!.startsWith("http://", ignoreCase = true) &&
            !song.path!!.startsWith("https://", ignoreCase = true) &&
            !song.path!!.contains("://") -> song.getAlbumArtUri()?.toString()
        else -> null
    }
}
