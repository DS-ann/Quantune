@file:Suppress("DEPRECATION")

package com.dsann.music

import android.Manifest
import android.app.AlertDialog
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.OpenableColumns
import android.util.Log
import android.view.View
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import com.dsann.music.ui.theme.DsmusicTheme
import com.dsann.music.ui.theme.Icon
import com.dsann.music.ui.theme.Text
import com.dsann.music.ui.theme.LocalPageTransitionDurationMillis
import com.dsann.music.ui.theme.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavController
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.dsann.music.data.collaboration.DsmusicListenTogetherSession
import com.dsann.music.model.SongItem
import com.dsann.music.service.AudioPlaybackService
import com.dsann.music.ui.CachedRootTabLifecycle
import com.dsann.music.ui.AudioFormatChoiceDialogHost
import com.dsann.music.ui.PlayerBottomSheetCompose
import com.dsann.music.ui.MiniPlayerHeight
import com.dsann.music.ui.ListenTogetherPlaybackBridge
import com.dsann.music.ui.SettingsScreenContent
import com.dsann.music.ui.SettingsViewModel
import com.dsann.music.ui.TagEditorScreenEntryPoint
import com.dsann.music.ui.explore.ExploreScreen
import com.dsann.music.ui.explore.ExploreHomePrecomposition
import com.dsann.music.ui.explore.GoogleSignInScreen
import com.dsann.music.ui.library.LibraryScreen
import com.dsann.music.ui.library.LocalMusicScreen
import com.dsann.music.ui.library.cancelLocalMusicScan
import com.dsann.music.ui.library.scanLocalFiles
import com.dsann.music.ui.theme.DsmusicNavigationBar
import com.dsann.music.ui.theme.DsmusicNavigationDestination
import com.dsann.music.ui.theme.DsmusicAppTheme
import com.dsann.music.ui.theme.SolidSystemNavigationBarBackground
import com.dsann.music.ui.theme.applySolidSystemNavigationBarColor
import com.dsann.music.ui.theme.rememberDsmusicDarkTheme
import com.dsann.music.ui.onboarding.OnboardingScreen
import android.content.Context
import com.dsann.music.update.GitHubReleaseClient
import com.dsann.music.update.UpdateManager
import com.dsann.music.update.VersionUtils
import com.dsann.music.viewmodel.ExploreViewModel
import com.dsann.music.viewmodel.PlayerSharedViewModel
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@AndroidEntryPoint
class MainActivity : AppCompatActivity() {

    private val playerViewModel: PlayerSharedViewModel by viewModels()
    private val exploreViewModel: ExploreViewModel by viewModels()
    private val searchViewModel: ExploreViewModel by lazy(LazyThreadSafetyMode.NONE) {
        ViewModelProvider(viewModelStore, defaultViewModelProviderFactory)
            .get("search", ExploreViewModel::class.java)
    }

    private var navController: NavController? = null
    private var previousDestination = "explore"
    private var isNavigating = false

    var audioService: AudioPlaybackService? = null
    var isServiceBound = false
    lateinit var updateManager: UpdateManager

    var isBottomNavVisible by mutableStateOf(true)
        private set

    fun hideBottomNavWithAnimation() {
        // Legacy nested-scroll callback: navigation is persistent now.
        isBottomNavVisible = true
    }

    fun showBottomNavWithAnimation() {
        isBottomNavVisible = true
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            Log.d(TAG, "Service connected")
            val binder = service as? AudioPlaybackService.LocalBinder
            val connectedService = binder?.getService()
            if (connectedService == null) {
                Log.e(TAG, "Playback service returned an invalid local binder; requesting a fresh binding")
                isServiceBound = false
                audioService = null
                audioServiceStartupRequested = false
                return
            }
            audioService = connectedService
            isServiceBound = true
            audioServiceStartupRequested = false
            playerViewModel.audioService = connectedService
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            Log.w(TAG, "Playback service disconnected; reconnecting the retained player")
            // Detach the dead binding before making a fresh one. This callback is also
            // delivered when MediaSessionService is stopped after its notification/session
            // is dismissed while MainActivity is still on screen.
            runCatching { unbindService(this) }
            isServiceBound = false
            audioServiceStartupRequested = false
            audioService = null
            playerViewModel.audioService = null
            playerViewModel.setIsPlaying(false)
            playerViewModel.setLoading(false)
            playerViewModel.setPlaybackReady(false)

            // Do not wait for another Activity onStart(): the user may already be looking
            // at the player and pressing Play. Recreate the service and bind it immediately.
            if (!isFinishing && !isDestroyed) {
                prepareAndStartAudioService()
            }
        }

        override fun onBindingDied(name: ComponentName?) {
            Log.e(TAG, "Playback service binding died; unbinding and requesting a new connection")
            runCatching { unbindService(this) }
            isServiceBound = false
            audioServiceStartupRequested = false
            audioService = null
            playerViewModel.audioService = null
            prepareAndStartAudioService()
        }

        override fun onNullBinding(name: ComponentName?) {
            Log.e(TAG, "Playback service returned a null binding")
            isServiceBound = false
            audioServiceStartupRequested = false
            audioService = null
            playerViewModel.audioService = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()

        super.onCreate(savedInstanceState)

        // A previous process may have died before it could show its diagnostic report.
        // Route to the recovery page before starting playback, navigation or network work.
        if (
            !intent.getBooleanExtra(CrashDiagnostics.EXTRA_SKIP_RECOVERY, false) &&
            CrashDiagnostics.hasPendingReport(this)
        ) {
            startActivity(Intent(this, CrashReportActivity::class.java))
            finish()
            return
        }

        setupSystemBars()

        // Version 1.8.0 migration: make the full-player progress bar segmented once.
        // The migration marker preserves any later manual style choice across launches.
        if (BuildConfig.VERSION_NAME == "1.8.0") {
            val appSettings = getSharedPreferences("AppSettings", Context.MODE_PRIVATE)
            val migrationKey = "v1_8_0_segmented_player_progress_migrated"
            if (!appSettings.getBoolean(migrationKey, false)) {
                appSettings.edit {
                    putString("scrubber_style", "Segmented Block")
                    putBoolean(migrationKey, true)
                }
            }
        }

        // Keep the live ViewModel position during a configuration change. Only read the
        // persisted checkpoint when creating a fresh playback ViewModel after process death.
        if (savedInstanceState == null || playerViewModel.currentSong.value == null) {
            playerViewModel.loadLastPlaybackState()
        }

        // Media3 cache index loading can be slow on cold/large caches. Prepare it off
        // the UI thread before creating the playback service.
        prepareAndStartAudioService()
        // Permissions are now handled in Onboarding Screen

        setContent {
            val prefs = remember { getSharedPreferences("AppSettings", Context.MODE_PRIVATE) }
            val isDarkTheme = rememberDsmusicDarkTheme()
            // Theme changes are handled by Compose without recreating MainActivity.
            // Re-apply system-bar icon contrast whenever the selected theme changes.
            LaunchedEffect(isDarkTheme) {
                setupSystemBars()
            }

            val currentSong by playerViewModel.currentSong.collectAsStateWithLifecycle()
            val measuredBottomNavHeightPx by playerViewModel.bottomNavHeight.collectAsStateWithLifecycle()
            val playerBackgroundColor by playerViewModel.playerBackgroundColor.collectAsStateWithLifecycle()
            val dynamicAlbumColor = if (currentSong != null) playerBackgroundColor else null

            DsmusicAppTheme(darkTheme = isDarkTheme, dynamicAlbumColor = dynamicAlbumColor) {
                ListenTogetherPlaybackBridge(viewModel = playerViewModel)
                // Observe room messages at the app root so notifications work on every screen,
                // not only while the Listen Together page is open.
                LaunchedEffect(Unit) {
                    DsmusicListenTogetherSession.client.incomingChatMessages.collect { message ->
                        com.dsann.music.ui.SnackbarController.showMessage(
                            "${message.senderName}: ${message.text}"
                        )
                    }
                }
                Box(modifier = Modifier.fillMaxSize()) {
                // The settings screen and the navigation chrome share the Activity-scoped
                // SettingsViewModel. Using the same StateFlows makes dock changes immediate
                // and prevents the dock from becoming stale while its root tab is cached.
                val navigationSettings: SettingsViewModel =
                    androidx.lifecycle.viewmodel.compose.viewModel(viewModelStoreOwner = this@MainActivity)
                val navLabelsMode by navigationSettings.navLabelsMode.collectAsStateWithLifecycle()
                val navBarStyle by navigationSettings.navBarStyle.collectAsStateWithLifecycle()
                val navBarSize by navigationSettings.navBarSize.collectAsStateWithLifecycle()
                val pageTransitionSpeed by navigationSettings.pageTransitionSpeed.collectAsStateWithLifecycle()
                // Use a wider duration range so each speed selection is perceptibly different:
                // 0.5x = 1000ms, 1.0x = 500ms, 1.5x = ~333ms.
                val pageTransitionDurationMillis = (500f / pageTransitionSpeed.coerceIn(0.5f, 1.5f))
                    .toInt().coerceIn(300, 1000)
                // Read synchronously before building NavHost. An observeKey(default=false)
                // subscription briefly routes returning users to Welcome before preferences load.
                val hasSeenOnboarding = remember(prefs) {
                    prefs.getBoolean("has_seen_onboarding_1_8", false)
                }

                val currentNavController = rememberNavController()
                val rootBackStackEntry by currentNavController.currentBackStackEntryAsState()
                val rootBackRoute = rootBackStackEntry?.destination?.route
                val rootTabRoutes = remember { setOf("explore", "search", "library", "local_music", "settings") }
                val bottomNavigationRoutes = rootTabRoutes
                val rootTabOrder = remember { listOf("explore", "search", "library", "local_music", "settings") }
                val rootTabIndices = remember { rootTabOrder.withIndex().associate { it.value to it.index } }
                val rootTabStateHolder = rememberSaveableStateHolder()
                // Keep Explore's lightweight placeholder mounted as a warm screen shell.
                // Only the selected root keeps its real UI, collectors and feed content composed;
                // every other tab still follows the memory-saving one-active-root policy.
                val isLegacyAndroid6 = Build.VERSION.SDK_INT <= Build.VERSION_CODES.M
                val visitedRootTabs = remember(hasSeenOnboarding) {
                    mutableStateListOf<String>().apply {
                        // Prepare the lightweight Explore shell in the very first app frame.
                        if (hasSeenOnboarding) add("explore")
                    }
                }
                var lastRootTab by remember { mutableStateOf("explore") }
                LaunchedEffect(currentNavController) {
                    navController = currentNavController
                }

                val isPlayerExpanded by playerViewModel.isPlayerExpanded.collectAsStateWithLifecycle()
                val playerExpansionFraction by playerViewModel.playerExpansionFraction.collectAsStateWithLifecycle()
                val isPlayerBackActive = isPlayerExpanded || playerExpansionFraction > 0.01f

                var editingSong by remember { mutableStateOf<SongItem?>(null) }
                var showSongRecognizerSubpage by remember { mutableStateOf(false) }
                var showSongRecognizerShortcutOnSearch by remember { mutableStateOf(false) }
                var showListenTogetherSubpage by remember { mutableStateOf(false) }
                val configuration = androidx.compose.ui.platform.LocalConfiguration.current
                val isLandscapeLayout = configuration.orientation ==
                    android.content.res.Configuration.ORIENTATION_LANDSCAPE
                // Use a side rail in landscape and on tablet-sized displays (600dp+),
                // including portrait tablets. Keep the bottom dock on portrait phones.
                val useNavigationRail =
                    configuration.screenWidthDp > configuration.screenHeightDp ||
                        configuration.screenWidthDp >= 600
                var rootTabSelectionVersion by remember { mutableStateOf(0) }

                SideEffect {
                    CrashDiagnostics.updateBaseScreen(buildString {
                        append("Root: ${rootBackRoute ?: "unknown"}")
                        if (isPlayerBackActive) append(" | Full Player")
                        if (showSongRecognizerSubpage) append(" | Song Recognizer")
                        if (showListenTogetherSubpage) append(" | Listen Together")
                    })
                }

                fun navigateToRootTab(route: String) {
                    rootTabSelectionVersion += 1
                    // A direct tab selection leaves any Library-origin detail context.
                    // Library cards set this flag again when they open an online detail.
                    exploreViewModel.cameFromLibrary = false
                    val activeRoute = currentNavController.currentDestination?.route
                    // Keep the Search tab's query and results when switching root tabs.
                    // Clearing them here forced a blank/reload flash on every return.
                    if (route == "explore" && activeRoute == "explore" && showListenTogetherSubpage) {
                        showListenTogetherSubpage = false
                    }
                    if (route != "search" || activeRoute == "search") {
                        showSongRecognizerSubpage = false
                    }
                    // Root screens are rendered and retained by rootTabStateHolder above.
                    // The NavHost routes are only selection anchors, so do not save/restore a
                    // second navigation stack here. Always normalize it to the requested tab;
                    // this also recovers cleanly if a nested Settings page was left active.
                    currentNavController.navigate(route) {
                        popUpTo(currentNavController.graph.findStartDestination().id) {
                            saveState = false
                        }
                        launchSingleTop = true
                        restoreState = false
                    }
                }

                Scaffold(
                    contentWindowInsets = WindowInsets(0, 0, 0, 0),
                    // The portrait dock floats above the screen. Keep the host behind
                    // its outline transparent so no full-width slab appears around it.
                    containerColor = androidx.compose.ui.graphics.Color.Transparent,
                    bottomBar = {}

                ) { paddingValues ->
                    androidx.compose.runtime.CompositionLocalProvider(
                        LocalPageTransitionDurationMillis provides pageTransitionDurationMillis
                    ) {
                    val navBackStackEntry by currentNavController.currentBackStackEntryAsState()
                    val currentDestination = navBackStackEntry?.destination
                    // Resolve the NavHost start route synchronously on the first composition.
                    // Before Navigation publishes its first back-stack entry, a null route
                    // incorrectly hides the dock while the restored mini-player is positioned.
                    // Using the known start destination keeps both layers aligned from frame one.
                    val currentRoute = currentDestination?.route
                        ?: if (hasSeenOnboarding) "explore" else "onboarding"
                    LaunchedEffect(currentRoute) {
                        if (currentRoute != null && currentRoute != "explore") {
                            showListenTogetherSubpage = false
                        }
                        if (currentRoute != null && currentRoute != "search") {
                            showSongRecognizerSubpage = false
                        }
                        if (currentRoute != null && currentRoute in rootTabRoutes) {
                            lastRootTab = currentRoute
                            // The incoming root is mounted by the transition effect after
                            // the outgoing root has been evicted, matching Android 6 behavior.
                        }
                    }
                    val activeCachedRootTab = when {
                        currentRoute != null && currentRoute in rootTabRoutes -> currentRoute
                        currentRoute == "tag_editor" || currentRoute == "google_signin" -> lastRootTab
                        else -> null
                    }

                    // Treat Explore as the settled first root on returning launches. This lets
                    // its lightweight shell occupy the first content frame alongside the rail,
                    // instead of starting off-screen and waiting for the transition effect.
                    var renderedRootTab by remember {
                        mutableStateOf<String?>(if (hasSeenOnboarding) "explore" else null)
                    }
                    // Keep the network-free Explore shell on screen for the first app frame.
                    // Its ViewModel is deliberately not created until after that frame, so cached
                    // YouTube feed parsing cannot delay the initial layout or restored mini-player.
                    var showInitialExplorePrecomposition by remember(hasSeenOnboarding) {
                        mutableStateOf(hasSeenOnboarding)
                    }
                    var incomingRootTab by remember { mutableStateOf<String?>(null) }
                    // Navigation updates currentRoute during composition, before LaunchedEffect
                    // gets a chance to initialise the animation. Derive the pending incoming
                    // tab immediately so it is never painted at the viewport origin for a frame.
                    val transitionIncomingRootTab = incomingRootTab
                        ?: activeCachedRootTab?.takeIf { it != renderedRootTab }
                    val transitionSlideDirection = if (transitionIncomingRootTab != null) {
                        val from = renderedRootTab?.let { rootTabIndices[it] } ?: 0
                        val to = rootTabIndices[transitionIncomingRootTab] ?: from
                        if (to >= from) 1f else -1f
                    } else 1f
                    var rootTabSlideDirection by remember { mutableStateOf(1f) }
                    val rootTabSlideProgress = remember { androidx.compose.animation.core.Animatable(1f) }
                    val rootTabOpacity = remember { androidx.compose.animation.core.Animatable(1f) }
                    val transitionSlideProgress = if (
                        incomingRootTab == null && transitionIncomingRootTab != null
                    ) 0f else rootTabSlideProgress.value
                    LaunchedEffect(activeCachedRootTab, rootTabSelectionVersion, pageTransitionDurationMillis) {
                        val targetRoute = activeCachedRootTab

                        // A route change cancels this effect, including an in-flight animation.
                        // Promote the previous incoming tab before handling the latest selection.
                        // This prevents a cancelled transition from leaving the tab track midway
                        // and makes rapid taps (including tapping back to the previous tab) work.
                        incomingRootTab?.let { interruptedTarget ->
                            renderedRootTab = interruptedTarget
                            incomingRootTab = null
                            rootTabSlideProgress.snapTo(1f)
                            rootTabOpacity.snapTo(1f)
                        }

                        if (targetRoute != null && targetRoute != renderedRootTab) {
                            val outgoingRoute = renderedRootTab
                            val outgoingIndex = outgoingRoute?.let { rootTabIndices[it] } ?: 0
                            val incomingIndex = rootTabIndices[targetRoute] ?: outgoingIndex
                            rootTabSlideDirection = if (incomingIndex >= outgoingIndex) 1f else -1f
                            if (outgoingRoute == null) {
                                visitedRootTabs.clear()
                                visitedRootTabs.add("explore")
                                if (targetRoute != "explore") visitedRootTabs.add(targetRoute)
                                renderedRootTab = targetRoute
                                incomingRootTab = null
                                rootTabSlideProgress.snapTo(1f)
                                rootTabOpacity.snapTo(1f)
                            } else {
                                if (targetRoute !in visitedRootTabs) {
                                    visitedRootTabs.add(targetRoute)
                                }
                                // Put the track at its off-screen start BEFORE publishing
                                // the incoming route to composition. Otherwise the newly
                                // selected page is briefly drawn at x=0 for one frame.
                                rootTabSlideProgress.snapTo(0f)
                                rootTabOpacity.snapTo(1f)
                                incomingRootTab = targetRoute
                                // Give Compose two frame boundaries to mount and measure the
                                // incoming cached tree while it remains parked off-screen.
                                androidx.compose.runtime.withFrameNanos { }
                                androidx.compose.runtime.withFrameNanos { }
                                // Keep the outgoing and incoming pages fully opaque during
                                // the slide. Fading both pages through a shared alpha created
                                // a visible brightness pulse at the start of every tab change.
                                rootTabOpacity.snapTo(1f)
                                rootTabSlideProgress.animateTo(
                                    1f,
                                    androidx.compose.animation.core.tween(
                                        durationMillis = pageTransitionDurationMillis,
                                        easing = androidx.compose.animation.core.FastOutSlowInEasing
                                    )
                                )
                                renderedRootTab = targetRoute
                                incomingRootTab = null
                                rootTabSlideProgress.snapTo(1f)
                                rootTabOpacity.snapTo(1f)
                                // Keep only Explore's placeholder plus the selected real root.
                                // Its actual screen is composed again when Explore is selected.
                                visitedRootTabs.clear()
                                visitedRootTabs.add("explore")
                                if (targetRoute != "explore") visitedRootTabs.add(targetRoute)
                            }
                        }
                    }

                    LaunchedEffect(currentDestination?.route) {
                        val isExploreActive = currentDestination?.route == "explore"
                        if (isExploreActive && showInitialExplorePrecomposition) {
                            // Let Android present the static shell and restored player before
                            // constructing ExploreViewModel and parsing its cached YT feed.
                            androidx.compose.runtime.withFrameNanos { }
                        }
                        exploreViewModel.setExplorePageActive(isExploreActive)
                        if (isExploreActive && showInitialExplorePrecomposition) {
                            // The first skeleton frame has now been drawn. Wait until the cached
                            // feed is available, loading has started, or an error is ready; then
                            // replace the shell with ExploreScreen without an empty-content flash.
                            kotlinx.coroutines.withTimeoutOrNull(1_500L) {
                                androidx.compose.runtime.snapshotFlow {
                                    exploreViewModel.uiState.value
                                }.first { state ->
                                    state.homeSections.isNotEmpty() ||
                                        state.isLoadingHome ||
                                        state.isRefreshing ||
                                        state.homeFeedError != null
                                }
                            }
                            showInitialExplorePrecomposition = false
                        }
                        // Search has its own ViewModel and loads only the dedicated moods/genres
                        // catalogue. It must not trigger a second copy of the Explore home feed.
                        searchViewModel.setExplorePageActive(
                            active = currentDestination?.route == "search",
                            loadHomeOnActivate = false
                        )
                    }
                    // Keep the tab viewport and navigation dock at their normal dimensions while the player expands.
                    // PlayerBottomSheetCompose is drawn later in this Box and overlays both surfaces.
                    // Use the resolved start route here too. currentDestination can be null
                    // during the first composition, even though currentRoute already falls
                    // back to Explore. Keeping the dock visible from frame one ensures the
                    // collapsed player reserves the dock space and never jumps upward later.
                    val showBottomBar = currentRoute in bottomNavigationRoutes
                    // Keep the rail persistent in wide layouts; scroll-driven bottom-bar hiding is phone-only.
                    val showNavigationRail = useNavigationRail && showBottomBar
                    val layoutDirection = LocalLayoutDirection.current
                    // Navigation-bar start inset also covers landscape side-mounted system bars.
                    val railSystemInset = WindowInsets.navigationBars
                        .asPaddingValues()
                        .calculateStartPadding(layoutDirection)
                    // Phone landscape commonly places the Android gesture/navigation bar
                    // on the trailing edge. Root tabs are edge-to-edge, so reserve it here.
                    val landscapeNavigationEndInset = if (isLandscapeLayout) {
                        WindowInsets.navigationBars.asPaddingValues()
                            .calculateEndPadding(layoutDirection)
                    } else 0.dp
                    // Reuse dock size/style customisation for the side rail. A Docked rail
                    // attaches to the screen edge; Floating keeps a margin and rounded shell;
                    // Minimal removes the shell surface.
                    val railWidth = when (navBarSize) {
                        "Compact" -> 60.dp
                        "Tall" -> 76.dp
                        else -> 68.dp
                    }
                    val railOuterGap = if (navBarStyle == "Floating") 12.dp else 0.dp
                    val railStartPadding = railSystemInset + railOuterGap
                    val railInsetState = animateDpAsState(
                        targetValue = if (showNavigationRail) railSystemInset + railWidth + railOuterGap else 0.dp,
                        animationSpec = if (isLegacyAndroid6) snap() else spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow),
                        label = "NavigationRailInset"
                    )
                    // Springs can overshoot their zero target slightly. Never feed a
                    // negative animated inset into Compose's non-negative padding modifier.
                    val railInset = railInsetState.value.coerceAtLeast(0.dp)

                    // The full player covers the navigation rail after expansion. Use a
                    // single state change instead of measuring the entire retained NavHost
                    // on every animation frame; the sheet itself owns the smooth transition.

                    val systemBottomInset = WindowInsets.navigationBars.asPaddingValues()
                        .calculateBottomPadding()
                    val miniPlayerHeight = if (
                        configuration.screenWidthDp > configuration.screenHeightDp
                    ) MiniPlayerHeight * 0.8f else MiniPlayerHeight

                    val configuredNavHeight = when (navBarSize) {
                        "Compact" -> 56.dp
                        "Tall" -> 76.dp
                        else -> 68.dp
                    }
                    // Keep the page viewport above the visible navigation dock at all times.
                    // The custom Scaffold draws the dock as an overlay, so its height must be
                    // reserved explicitly instead of relying on Scaffold's content padding.
                    val measuredBottomDockHeight = with(LocalDensity.current) {
                        measuredBottomNavHeightPx.toDp()
                    }
                    val bottomDockInset = when {
                        useNavigationRail -> systemBottomInset
                        currentRoute in bottomNavigationRoutes ->
                            measuredBottomDockHeight.takeIf { it > 0.dp }
                                ?: (configuredNavHeight + systemBottomInset)
                        else -> 0.dp
                    }
                    // The player and dock share the measured position used by
                    // PlayerBottomSheetCompose, so list-end clearance uses that same geometry.
                    val miniPlayerBottomGap = if (useNavigationRail) 8.dp else 4.dp
                    // Keep the last row fully scrollable above the mini-player capsule,
                    // its shadow, the bottom dock and the system gesture inset.
                    val exploreBottomContentPadding = bottomDockInset +
                        (if (currentSong != null) miniPlayerHeight + miniPlayerBottomGap else 0.dp) + 48.dp

                    Box(
                        modifier = Modifier.fillMaxSize()
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(
                                    start = railInset.coerceAtLeast(0.dp),
                                    end = landscapeNavigationEndInset,
                                    // Floating/freeform tablet windows can expose a bottom
                                    // system-navigation strip even while the app is edge-to-edge.
                                    // Keep every root tab above it, not just scrollable pages.
                                    bottom = if (useNavigationRail) systemBottomInset else 0.dp
                                )
                                // Keep the viewport beneath the floating controls so the page
                                // remains visible through the mini-player and dock outer gutters.
                                .background(
                                    if (isLandscapeLayout) androidx.compose.ui.graphics.Color.Transparent
                                    else DsmusicTheme.colorScheme.background
                                )
                                .clipToBounds()
                        ) {
                            // Only the active tab is retained on every Android version. Old roots
                            // are evicted to reduce layout, draw and memory work; the state holder
                            // restores their saveable UI state when the user returns.
                            visitedRootTabs.forEach { cachedRoute ->
                                val isOutgoingTab = cachedRoute == renderedRootTab
                                val isIncomingTab = cachedRoute == transitionIncomingRootTab
                                // Keep the incoming cached tree visually mounted but lifecycle-paused
                                // throughout the slide. Its Flow collectors and activation effects
                                // resume only after it becomes the settled root tab, preventing
                                // Library/Local Music from replacing the transition frame with
                                // loading, empty, or freshly scanned content mid-animation.
                                val tabIsActive = isOutgoingTab || isIncomingTab
                                val tabLifecycleActive = isOutgoingTab && !isIncomingTab
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .graphicsLayer {
                                            alpha = if (tabIsActive) rootTabOpacity.value else 0f
                                            val progress = transitionSlideProgress.coerceIn(0f, 1f)
                                            translationX = when {
                                                isOutgoingTab && incomingRootTab != null ->
                                                    -transitionSlideDirection * progress * size.width
                                                isIncomingTab ->
                                                    transitionSlideDirection * (1f - progress) * size.width
                                                else -> 0f
                                            }
                                        }
                                        .zIndex(if (isIncomingTab) 2f else if (isOutgoingTab) 1f else 0f)
                                        .pointerInput(tabIsActive) {
                                            if (!tabIsActive) {
                                                awaitPointerEventScope {
                                                    while (true) {
                                                        awaitPointerEvent().changes.forEach { it.consume() }
                                                    }
                                                }
                                            }
                                        }
                                ) {
                                    rootTabStateHolder.SaveableStateProvider(cachedRoute) {
                                        CachedRootTabLifecycle(active = tabLifecycleActive) {
                                            when (cachedRoute) {
                                        "explore" -> if (!tabIsActive || showInitialExplorePrecomposition) {
                                            // Keep a static Explore shell visible from the same
                                            // first frame as the navigation rail. It performs no
                                            // thumbnail, animation or network work.
                                            ExploreHomePrecomposition(Modifier.fillMaxSize())
                                        } else ExploreScreen(
                                            viewModel = exploreViewModel,
                                            playerSharedViewModel = playerViewModel,
                                            bottomContentPadding = exploreBottomContentPadding,
                                            onNavigateToListenTogether = {
                                                showListenTogetherSubpage = true
                                            },
                                            showListenTogetherSubpage = showListenTogetherSubpage,
                                            onCloseListenTogetherSubpage = {
                                                showListenTogetherSubpage = false
                                            },

onNavigateToLibrary = {
                                                // Pop the Library-origin detail above the existing Library
                                                // destination instead of navigating to a second Library route.
                                                // This avoids briefly rendering the Explore root on Back.
                                                if (!currentNavController.popBackStack("library", false)) {
                                                    navigateToRootTab("library")
                                                }
                                            }
                                        )
                                        "search" -> ExploreScreen(
                                            viewModel = searchViewModel,
                                            playerSharedViewModel = playerViewModel,
                                            bottomContentPadding = exploreBottomContentPadding,
                                            isSearchDestination = true,
                                            showSongRecognizerSubpage = showSongRecognizerSubpage,
                                            onCloseSongRecognizerSubpage = { showSongRecognizerSubpage = false },
                                            onSongRecognizerShortcutVisibilityChange = {
                                                showSongRecognizerShortcutOnSearch = it
                                            },
onNavigateToLibrary = {
                                                currentNavController.navigate("library") {
                                                    popUpTo(currentNavController.graph.findStartDestination().id) {
                                                        saveState = true
                                                    }
                                                    launchSingleTop = true
                                                    restoreState = true
                                                }
                                            },
                                            onLeaveSearchDestination = {
                                                // Use the same root-stack normalization as the tab dock.
                                                // This avoids a saved/restored Search route swallowing Back.
                                                navigateToRootTab("explore")
                                            }
                                        )
                                        "library" -> LibraryScreen(
                                            viewModel = playerViewModel,
                                            bottomContentPadding = exploreBottomContentPadding,
                                            onEditSong = { song ->
                                                editingSong = song
                                                currentNavController.navigate("tag_editor")
                                            },
                                            onNavigateToExplore = {
                                                currentNavController.navigate("explore") {
                                                    popUpTo(currentNavController.graph.findStartDestination().id) {
                                                        saveState = true
                                                    }
                                                    launchSingleTop = true
                                                    restoreState = true
                                                }
                                            }
                                        )
                                                "local_music" -> LocalMusicScreen(viewModel = playerViewModel)
"settings" -> SettingsScreenContent()
                                            }
                                        }
                                    }
                                }
                            }

                            NavHost(
                                navController = currentNavController,
                                startDestination = if (hasSeenOnboarding) "explore" else "onboarding",
                                modifier = Modifier.fillMaxSize(),
                                // Page pushes enter from the right; Back navigation enters from the left.
                                enterTransition = {
                                    val initialRoute = initialState.destination.route.orEmpty()
                                    val targetRoute = targetState.destination.route.orEmpty()
                                    val initialIndex = rootTabIndices[initialRoute]
                                    val targetIndex = rootTabIndices[targetRoute]
                                    if (initialIndex != null && targetIndex != null) {
                                        androidx.compose.animation.EnterTransition.None
                                    } else {
                                        val direction = when {
                                            initialRoute == "onboarding" -> 1
                                            initialIndex != null -> 1
                                            targetIndex != null -> -1
                                            else -> 1
                                        }
                                        androidx.compose.animation.slideInHorizontally(
                                            animationSpec = androidx.compose.animation.core.tween(
                                                durationMillis = pageTransitionDurationMillis,
                                                easing = androidx.compose.animation.core.FastOutSlowInEasing
                                            )
                                        ) { width -> direction * width } +
                                            androidx.compose.animation.fadeIn(
                                                initialAlpha = 0.5f,
                                                animationSpec = androidx.compose.animation.core.tween(
                                                    durationMillis = pageTransitionDurationMillis,
                                                    easing = androidx.compose.animation.core.FastOutSlowInEasing
                                                )
                                            )
                                    }
                                },
                                exitTransition = {
                                    val initialRoute = initialState.destination.route.orEmpty()
                                    val targetRoute = targetState.destination.route.orEmpty()
                                    val initialIndex = rootTabIndices[initialRoute]
                                    val targetIndex = rootTabIndices[targetRoute]
                                    if (initialIndex != null && targetIndex != null) {
                                        androidx.compose.animation.ExitTransition.None
                                    } else {
                                        val direction = when {
                                            initialRoute == "onboarding" -> 1
                                            initialIndex != null -> 1
                                            targetIndex != null -> -1
                                            else -> 1
                                        }
                                        androidx.compose.animation.slideOutHorizontally(
                                            animationSpec = androidx.compose.animation.core.tween(
                                                durationMillis = pageTransitionDurationMillis,
                                                easing = androidx.compose.animation.core.FastOutSlowInEasing
                                            )
                                        ) { width -> -direction * width } +
                                            androidx.compose.animation.fadeOut(
                                                targetAlpha = 0.5f,
                                                animationSpec = androidx.compose.animation.core.tween(
                                                    durationMillis = pageTransitionDurationMillis,
                                                    easing = androidx.compose.animation.core.FastOutSlowInEasing
                                                )
                                            )
                                    }
                                },
                                popEnterTransition = {
                                    val initialRoute = initialState.destination.route.orEmpty()
                                    val targetRoute = targetState.destination.route.orEmpty()
                                    val initialIndex = rootTabIndices[initialRoute]
                                    val targetIndex = rootTabIndices[targetRoute]
                                    if (initialIndex != null && targetIndex != null) {
                                        androidx.compose.animation.EnterTransition.None
                                    } else {
                                        val direction = when {
                                            initialRoute == "onboarding" -> 1
                                            initialIndex != null -> 1
                                            targetIndex != null -> -1
                                            else -> 1
                                        }
                                        androidx.compose.animation.slideInHorizontally(
                                            animationSpec = androidx.compose.animation.core.tween(
                                                durationMillis = pageTransitionDurationMillis,
                                                easing = androidx.compose.animation.core.FastOutSlowInEasing
                                            )
                                        ) { width -> direction * width } +
                                            androidx.compose.animation.fadeIn(
                                                initialAlpha = 0.5f,
                                                animationSpec = androidx.compose.animation.core.tween(
                                                    durationMillis = pageTransitionDurationMillis,
                                                    easing = androidx.compose.animation.core.FastOutSlowInEasing
                                                )
                                            )
                                    }
                                },
                                popExitTransition = {
                                    val initialRoute = initialState.destination.route.orEmpty()
                                    val targetRoute = targetState.destination.route.orEmpty()
                                    val initialIndex = rootTabIndices[initialRoute]
                                    val targetIndex = rootTabIndices[targetRoute]
                                    if (initialIndex != null && targetIndex != null) {
                                        androidx.compose.animation.ExitTransition.None
                                    } else {
                                        val direction = when {
                                            initialRoute == "onboarding" -> 1
                                            initialIndex != null -> 1
                                            targetIndex != null -> -1
                                            else -> 1
                                        }
                                        androidx.compose.animation.slideOutHorizontally(
                                            animationSpec = androidx.compose.animation.core.tween(
                                                durationMillis = pageTransitionDurationMillis,
                                                easing = androidx.compose.animation.core.FastOutSlowInEasing
                                            )
                                        ) { width -> -direction * width } +
                                            androidx.compose.animation.fadeOut(
                                                targetAlpha = 0.5f,
                                                animationSpec = androidx.compose.animation.core.tween(
                                                    durationMillis = pageTransitionDurationMillis,
                                                    easing = androidx.compose.animation.core.FastOutSlowInEasing
                                                )
                                            )
                                    }
                                },

                            ) {
                                composable("onboarding") {
                                    OnboardingScreen(
                                        onComplete = {
                                            currentNavController.navigate("explore") {
                                                popUpTo("onboarding") { inclusive = true }
                                            }
                                        }
                                    )
                                }
                                composable("explore") { }
                                composable("search") { }
                                composable("library") { }
                                composable("local_music") { }
                                composable("settings") { }
                                composable("tag_editor") {
                                    editingSong?.let { song ->
                                        TagEditorScreenEntryPoint(
                                            song = song,
                                            onNavigateUp = {
                                                currentNavController.navigateUp()
                                            }
                                        )
                                    }
                                }
                                composable("google_signin") {
                                    val accountViewModel: com.dsann.music.viewmodel.AccountViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
                                    GoogleSignInScreen(
                                        accountViewModel = accountViewModel,
                                        requireExplicitContinue = true,
                                        onSignInSuccess = {
                                            val returnRoute = currentNavController.previousBackStackEntry?.destination?.route
                                            if (returnRoute == "settings") {
                                                com.dsann.music.data.innertube.AccountManager
                                                    .getAuthCookie(this@MainActivity)
                                                    ?.let { cookies ->
                                                        ViewModelProvider(this@MainActivity)[SettingsViewModel::class.java]
                                                            .setYtCookies(cookies)
                                                    }
                                            }
                                            val returnedToPreviousTab = currentNavController.popBackStack()
                                            if (!returnedToPreviousTab) {
                                                currentNavController.navigate("explore") {
                                                    popUpTo(currentNavController.graph.findStartDestination().id) {
                                                        inclusive = true
                                                    }
                                                    launchSingleTop = true
                                                }
                                            }
                                            showBottomNavWithAnimation()
                                        },
                                        onNavigateUp = {
                                            val returnedToPreviousTab = currentNavController.popBackStack()
                                            if (!returnedToPreviousTab) {
                                                currentNavController.navigate("explore") {
                                                    popUpTo(currentNavController.graph.findStartDestination().id) {
                                                        inclusive = true
                                                    }
                                                    launchSingleTop = true
                                                }
                                            }
                                            showBottomNavWithAnimation()
                                        }
                                    )
                                }
                            }
                        }

                        if (showNavigationRail) {
                            val configuredRailIconSize = when (navBarSize) {
                                "Compact" -> 22.dp
                                "Tall" -> 30.dp
                                else -> 26.dp
                            }
                            val railIconSize by animateDpAsState(
                                configuredRailIconSize,
                                animationSpec = if (isLegacyAndroid6) snap() else spring(stiffness = Spring.StiffnessMediumLow),
                                label = "RailIconSize"
                            )
                            val isDockedRail = navBarStyle == "Docked"
                            val isFloatingRail = navBarStyle == "Floating"
                            val isMinimalRail = navBarStyle == "Minimal"
                            val railShape = when (navBarStyle) {
                                "Docked" -> RoundedCornerShape(topEnd = 18.dp, bottomEnd = 18.dp)
                                "Minimal" -> RoundedCornerShape(0.dp)
                                else -> RoundedCornerShape(26.dp)
                            }
                            val railSurface = DsmusicTheme.colorScheme.surfaceContainer
                            val railBorderBase = if (railSurface.luminance() > 0.5f) {
                                androidx.compose.ui.graphics.Color.Black
                            } else {
                                androidx.compose.ui.graphics.Color.White
                            }
                            val railBorder = railBorderBase.copy(alpha = 0.56f)
                            Column(
                                modifier = Modifier
                                    .align(Alignment.CenterStart)
                                    .padding(
                                        start = railStartPadding,
                                        top = if (isFloatingRail) 12.dp else 0.dp,
                                        bottom = if (isFloatingRail) 12.dp else 0.dp
                                    )
                                    .width(railWidth)
                                    .then(if (isDockedRail) Modifier.fillMaxHeight() else Modifier)
                                    .then(
                                        if (isFloatingRail) Modifier.shadow(12.dp, railShape, clip = false)
                                        else Modifier
                                    )
                                    .clip(railShape)
                                    .background(
                                        if (isMinimalRail) androidx.compose.ui.graphics.Color.Transparent
                                        else railSurface
                                    )
                                    .then(
                                        if (isMinimalRail) Modifier
                                        else Modifier.border(
                                            width = 0.75.dp,
                                            color = railBorder,
                                            shape = railShape
                                        )
                                    )
                                    .padding(
                                        vertical = when {
                                            isDockedRail -> if (navBarSize == "Compact") 12.dp else 18.dp
                                            navBarSize == "Compact" -> 6.dp
                                            else -> 8.dp
                                        },
                                        horizontal = if (isMinimalRail) 2.dp else 6.dp
                                    ),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = if (isDockedRail) Arrangement.Center else Arrangement.spacedBy(
                                    if (isFloatingRail) 6.dp else 4.dp
                                )
                            ) {
                                    val items = listOf(
                                        Triple("explore", "Explore", R.drawable.ic_explore),
                                        Triple("search", "Search", R.drawable.ic_search),
                                        Triple("library", "Library", R.drawable.ic_library_music),
                                        Triple("local_music", "Local Music", R.drawable.ic_music_note),
                                        Triple("settings", "Settings", R.drawable.ic_settings)
                                    )
                                    items.forEach { (route, label, iconResId) ->
                                        // Online details opened from Library are rendered by ExploreScreen,
                                        // but they remain part of the Library navigation context. Keep the
                                        // Library dock item selected until the detail is dismissed or the
                                        // user explicitly chooses another root tab.
                                        val showingLibraryDetail =
                                            currentDestination?.route == "explore" &&
                                                exploreViewModel.cameFromLibrary
                                        // A Library-origin online playlist/detail is rendered on the Explore route,
                                        // but it must replace Explore selection rather than add a second highlight.
                                        val selected = if (showingLibraryDetail) {
                                            route == "library"
                                        } else {
                                            currentDestination?.route == route
                                        }
                                        val tint = if (selected) DsmusicTheme.colorScheme.primary
                                            else DsmusicTheme.colorScheme.onSurfaceVariant
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(22.dp))
                                                .background(
                                                    if (selected) DsmusicTheme.colorScheme.primary.copy(alpha = 0.15f)
                                                    else androidx.compose.ui.graphics.Color.Transparent
                                                )
                                                .clickable {
                                                    navigateToRootTab(route)
                                                }
                                                .padding(
                                                    vertical = when {
                                                        navLabelsMode == "Never" && navBarSize == "Compact" -> 8.dp
                                                        navLabelsMode == "Never" -> 12.dp
                                                        navBarSize == "Compact" -> 5.dp
                                                        navBarSize == "Tall" -> 10.dp
                                                        else -> 8.dp
                                                    }
                                                ),
                                            horizontalAlignment = Alignment.CenterHorizontally
                                        ) {
                                            Image(
                                                painter = painterResource(id = iconResId),
                                                contentDescription = label,
                                                colorFilter = ColorFilter.tint(tint),
                                                modifier = Modifier.size(railIconSize)
                                            )
                                            if (navLabelsMode == "Always" || (navLabelsMode == "Selected" && selected)) {
                                                BasicText(
                                                    text = if (label == "Local Music") "Local\nMusic" else label,
                                                    style = DsmusicTheme.typography.labelSmall.copy(
                                                        color = tint,
                                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                                    ),
                                                    maxLines = 2,
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(top = 2.dp)
                                                )
                                            }
                                        }
                                    }
                            }
                        }

                        // Render the app dock in the same overlay parent as the player.
                        // This gives the player a real higher drawing layer while keeping
                        // the dock visible behind it during the expansion animation.
                        if (!useNavigationRail) {
                            val density = LocalDensity.current
                            val bottomPadding = WindowInsets.navigationBars
                                .asPaddingValues()
                                .calculateBottomPadding()
                            val navigationBarsHeightPx = with(density) { bottomPadding.toPx() }
                            val configuredNavHeight = when (navBarSize) {
                                "Compact" -> 56.dp
                                "Tall" -> 76.dp
                                else -> 68.dp
                            }
                            val bottomNavHeightPx = with(density) { configuredNavHeight.toPx() }
                            val totalSlideDistPx = bottomNavHeightPx + navigationBarsHeightPx
                            val baseTargetTranslation = if (showBottomBar) 0f else totalSlideDistPx
                            val animatedBaseTranslationState = animateFloatAsState(
                                targetValue = baseTargetTranslation,
                                animationSpec = if (isLegacyAndroid6) snap() else spring(
                                    dampingRatio = 0.85f,
                                    stiffness = Spring.StiffnessLow
                                ),
                                label = "BottomNavTranslationY"
                            )
                            val navBarHeight by animateDpAsState(
                                configuredNavHeight,
                                animationSpec = if (isLegacyAndroid6) snap() else spring(
                                    stiffness = Spring.StiffnessMediumLow
                                ),
                                label = "navBarHeight"
                            )
                            val configuredIconSize = when (navBarSize) {
                                "Compact" -> 22.dp
                                "Tall" -> 30.dp
                                else -> 26.dp
                            }
                            val navIconSize by animateDpAsState(
                                configuredIconSize,
                                animationSpec = if (isLegacyAndroid6) snap() else spring(
                                    stiffness = Spring.StiffnessMediumLow
                                ),
                                label = "navIconSize"
                            )
                            DsmusicNavigationBar(
                                destinations = listOf(
                                    DsmusicNavigationDestination("explore", "Explore", R.drawable.ic_explore),
                                    DsmusicNavigationDestination("search", "Search", R.drawable.ic_search),
                                    DsmusicNavigationDestination("library", "Library", R.drawable.ic_library_music),
                                    DsmusicNavigationDestination("local_music", "Local Music", R.drawable.ic_music_note),
                                    DsmusicNavigationDestination("settings", "Settings", R.drawable.ic_settings)
                                ),
                                currentRoute = if (
                                    currentDestination?.route == "explore" &&
                                    exploreViewModel.cameFromLibrary
                                ) "library" else currentDestination?.route,
                                labelsMode = navLabelsMode,
                                iconSize = navIconSize,
                                bottomInset = bottomPadding,
                                barStyle = navBarStyle,
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .graphicsLayer {
                                        val baseTranslation = animatedBaseTranslationState.value
                                            .coerceIn(0f, totalSlideDistPx)
                                        this.translationY = baseTranslation
                                        this.alpha = if (
                                            !showBottomBar ||
                                            baseTranslation >= totalSlideDistPx - 1f
                                        ) 0f else 1f
                                    }
                                    .height(navBarHeight + bottomPadding)
                                    .onGloballyPositioned { coordinates ->
                                        playerViewModel.setBottomNavHeight(coordinates.size.height.toFloat())
                                    }
                                    .zIndex(10f),
                                onNavigate = { route -> navigateToRootTab(route) }
                            )
                        }

                        PlayerBottomSheetCompose(
                            activity = this@MainActivity,
                            viewModel = playerViewModel,
                            bottomNavigationVisible = showBottomBar && !useNavigationRail,
                            navigationRailInset = if (useNavigationRail) railInset else 0.dp,
                            onNavigateToListenTogether = {
                                showListenTogetherSubpage = true
                                if (currentRoute != "explore") {
                                    currentNavController.navigate("explore") {
                                        popUpTo(currentNavController.graph.findStartDestination().id) {
                                            saveState = true
                                        }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                }
                            },
                            onNavigateToSongRecognizer = {
                                showSongRecognizerSubpage = true
                                if (currentRoute != "search") {
                                    currentNavController.navigate("search") {
                                        popUpTo(currentNavController.graph.findStartDestination().id) {
                                            saveState = true
                                        }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                }
                            },
                            showSongRecognizerShortcut = currentRoute == "search" &&
                                showSongRecognizerShortcutOnSearch && !showSongRecognizerSubpage,
                            modifier = Modifier.layout { measurable, constraints ->
                                // Portrait retains its existing rail inset behavior. In landscape,
                                // keep the player host full-width and morph only the collapsed capsule
                                // into the rail-excluded pane to prevent a final width/position snap.
                                val startInsetPx = if (
                                    useNavigationRail && !isLandscapeLayout &&
                                    railInset > 0.dp && !isPlayerBackActive
                                ) railInset.roundToPx().coerceAtLeast(0) else 0
                                val childMaxWidth = (constraints.maxWidth - startInsetPx).coerceAtLeast(0)
                                val childMinWidth = (constraints.minWidth - startInsetPx)
                                    .coerceAtLeast(0)
                                    .coerceAtMost(childMaxWidth)
                                val placeable = measurable.measure(
                                    constraints.copy(
                                        minWidth = childMinWidth,
                                        maxWidth = childMaxWidth
                                    )
                                )
                                val width = constraints.constrainWidth(placeable.width + startInsetPx)
                                val height = constraints.constrainHeight(placeable.height)
                                layout(width, height) {
                                    placeable.placeRelative(startInsetPx, 0)
                                }
                            }.fillMaxSize()
                                // Keep the player sheet above Scaffold's overlaid app navigation dock.
                                .zIndex(20f)
                        )
                        AudioFormatChoiceDialogHost()

                        // App-wide snackbar overlay. This is hosted by MainActivity rather
                        // than inside the player so it stays above root tabs, feature pages,
                        // and the full-screen player.
                        val snackbarHostState = remember { com.dsann.music.ui.theme.SnackbarHostState() }
                        LaunchedEffect(Unit) {
                            com.dsann.music.ui.SnackbarController.events.collect { event ->
                                snackbarHostState.showSnackbar(
                                    com.dsann.music.ui.CustomSnackbarVisuals(
                                        message = event.message,
                                        duration = event.duration,
                                        iconResId = event.iconResId,
                                        iconVector = event.iconVector,
                                        actionLabel = event.actionLabel,
                                        onAction = event.action
                                    )
                                )
                            }
                        }

                        val snackbarBottomPadding = when {
                            isPlayerBackActive -> 96.dp
                            currentSong != null && currentRoute != "onboarding" ->
                                miniPlayerHeight + miniPlayerBottomGap + bottomDockInset + 16.dp
                            currentRoute in rootTabRoutes -> bottomDockInset + 16.dp
                            else -> systemBottomInset + 16.dp
                        }

                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .zIndex(1000f)
                        ) {
                            com.dsann.music.ui.theme.SnackbarHost(
                                hostState = snackbarHostState,
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(bottom = snackbarBottomPadding)
                            ) { data ->
                                val customVisuals = data.visuals as? com.dsann.music.ui.CustomSnackbarVisuals
                            com.dsann.music.ui.theme.Snackbar(
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                    containerColor = DsmusicTheme.colorScheme.inverseSurface,
                                    contentColor = DsmusicTheme.colorScheme.inverseOnSurface,
                                    shape = RoundedCornerShape(12.dp),
                                    action = customVisuals?.actionLabel?.takeIf { it.isNotBlank() }?.let { actionLabel ->
                                        {
                                            Box(
                                                modifier = Modifier
                                                    .clickable {
                                                        customVisuals?.onAction?.run()
                                                        snackbarHostState.dismiss()
                                                    }
                                                    .padding(start = 12.dp, top = 4.dp, bottom = 4.dp)
                                            ) {
                                                Text(
                                                    text = actionLabel,
                                                    color = DsmusicTheme.colorScheme.inversePrimary,
                                                    fontWeight = FontWeight.SemiBold
                                                )
                                            }
                                        }
                                    }
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(vertical = 2.dp)
                                    ) {
                                        if (customVisuals?.iconVector != null) {
                                            Icon(
                                                imageVector = customVisuals.iconVector,
                                                contentDescription = null,
                                                modifier = Modifier.size(22.dp),
                                                tint = DsmusicTheme.colorScheme.inversePrimary
                                            )
                                            Spacer(modifier = Modifier.width(12.dp))
                                        } else if (customVisuals?.iconResId != null) {
                                            Icon(
                                                painter = painterResource(id = customVisuals.iconResId),
                                                contentDescription = null,
                                                modifier = Modifier.size(22.dp),
                                                tint = DsmusicTheme.colorScheme.inversePrimary
                                            )
                                            Spacer(modifier = Modifier.width(12.dp))
                                        }
                                        Text(
                                            text = data.visuals.message,
                                            style = DsmusicTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium
                                        )
                                    }
                                }
                            }
                        }
                    }
                    }
                }

                // Register above the complete Scaffold tree. This keeps player dismissal
                // higher priority than BackHandlers in every root tab and nested destination.
                androidx.activity.compose.BackHandler(
                    enabled = isPlayerBackActive
                ) {
                    playerViewModel.requestPlayerCollapseFromBack()
                }

                // Back from the Explore root exits the Activity instead of walking
                // through the previously visited bottom-navigation destinations.
                // Player collapse remains higher priority while the player is expanded.
                androidx.activity.compose.BackHandler(
                    enabled = rootBackRoute == "explore" && !isPlayerBackActive
                ) {
                    this@MainActivity.finish()
                }

                    // Keep the platform navigation area opaque on gesture and button navigation.
                    SolidSystemNavigationBarBackground()
                }
            }
        }

        handleIntent(intent)

        updateManager = UpdateManager(this)
        checkForUpdateOnLaunch()
    }

    fun navigateToSettings() {
        val controller = navController ?: return
        if (controller.currentDestination?.route != "settings") {
            controller.navigate("settings") {
                popUpTo(controller.graph.findStartDestination().id) {
                    saveState = true
                }
                launchSingleTop = true
                restoreState = true
            }
            previousDestination = "settings"
        }
    }

    fun navigateToGoogleSignIn() {
        val controller = navController ?: return
        if (controller.currentDestination?.route != "google_signin") {
            controller.navigate("google_signin")
        }
    }

    fun showArtistPage(artistId: String?, artistName: String?) {
        val controller = navController ?: return
        val cameFromOutside = controller.currentDestination?.route != "explore"
        
        if (cameFromOutside) {
            isNavigating = true
            if (controller.currentDestination?.route == "library") {
                // Keep Library below the Explore detail page, so Back returns to Library.
                controller.navigate("explore") {
                    launchSingleTop = true
                }
            } else {
                controller.navigate("explore") {
                    popUpTo(controller.graph.findStartDestination().id) {
                        saveState = true
                    }
                    launchSingleTop = true
                    restoreState = true
                }
            }
            previousDestination = "explore"
            isNavigating = false
        }

        if (!artistId.isNullOrBlank()) {
            if (cameFromOutside) {
                exploreViewModel.cameFromLibrary = true
            }
            exploreViewModel.loadArtist(artistId, fallbackArtistName = artistName)
        } else if (!artistName.isNullOrBlank() && artistName != "Unknown Artist") {
            if (cameFromOutside) {
                exploreViewModel.cameFromLibrary = true
            }
            exploreViewModel.loadArtistByName(artistName)
        }
    }

    private fun checkForUpdateOnLaunch() {
        if (!shouldCheckForUpdate()) {
            Log.d(TAG, "Update check skipped (checked recently)")
            return
        }

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val client = GitHubReleaseClient("DS-ann", "Quantune")
                val release = client.latestRelease ?: return@launch
                getSharedPreferences("update_prefs", MODE_PRIVATE).edit {
                    putLong("last_update_check", System.currentTimeMillis())
                }

                val currentVersion = BuildConfig.VERSION_NAME
                if (VersionUtils.isNewer(release.tagName, currentVersion)) {
                    withContext(Dispatchers.Main) {
                        showUpdateDialog(release)
                    }
                } else {
                    Log.d(TAG, "App is up to date (current: $currentVersion, latest: ${release.tagName})")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Update check failed", e)
            }
        }
    }

    private fun showUpdateDialog(release: GitHubReleaseClient.ReleaseInfo) {
        val message = StringBuilder("Version ${release.tagName} is now available!\n\n")
        release.changelog?.takeIf { it.isNotEmpty() }?.let { changelog ->
            val displayLog = if (changelog.length > 350) "${changelog.substring(0, 350)}..." else changelog
            message.append("What's New:\n").append(displayLog)
        }

        AlertDialog.Builder(this)
            .setTitle("Update Available")
            .setMessage(message.toString())
            .setCancelable(true)
            .setPositiveButton("Update Now") { _, _ ->
                val rootView = findViewById<View>(android.R.id.content)
                updateManager.downloadRelease(rootView, release)
            }
            .setNegativeButton("Later") { dialog, _ -> dialog.dismiss() }
            .setNeutralButton("Don't Show Again") { dialog, _ ->
                disableUpdateCheck()
                dialog.dismiss()
            }
            .show()
    }

    private fun shouldCheckForUpdate(): Boolean {
        val prefs = getSharedPreferences("update_prefs", MODE_PRIVATE)
        if (prefs.getBoolean("update_check_disabled", false)) return false

        val lastCheck = prefs.getLong("last_update_check", 0)
        val currentTime = System.currentTimeMillis()
        val oneDayMillis = 24 * 60 * 60 * 1000L

        // Record the timestamp only after GitHub returned a valid release.
        // A temporary network failure must not suppress the next launch's retry.
        return currentTime - lastCheck > oneDayMillis
    }

    private fun disableUpdateCheck() {
        getSharedPreferences("update_prefs", MODE_PRIVATE).edit {
            putBoolean("update_check_disabled", true)
        }
        Log.d(TAG, "Auto update check disabled by user")
    }

    private var audioServiceStartupRequested = false

    private fun prepareAndStartAudioService() {
        if (audioServiceStartupRequested || isServiceBound) return
        audioServiceStartupRequested = true

        lifecycleScope.launch {
            val cacheReady = withContext(Dispatchers.IO) {
                try {
                    AudioPlaybackService.getCache(applicationContext)
                    true
                } catch (firstError: Exception) {
                    Log.e(TAG, "Media cache initialization failed; retrying after clearing the damaged cache", firstError)
                    try {
                        AudioPlaybackService.clearMediaCache(applicationContext)
                        AudioPlaybackService.getCache(applicationContext)
                        true
                    } catch (retryError: Exception) {
                        Log.e(TAG, "Playback service start postponed because the media cache could not be opened", retryError)
                        false
                    }
                }
            }

            if (cacheReady && !isFinishing && !isDestroyed) {
                startAudioService()
            } else {
                audioServiceStartupRequested = false
            }
        }
    }

    private fun startAudioService() {
        val serviceIntent = Intent(this, AudioPlaybackService::class.java)
        try {
            startService(serviceIntent)
        } catch (e: Exception) {
            Log.w(TAG, "startService failed, relying on bind: ${e.message}")
        }
        bindService(serviceIntent, serviceConnection, BIND_AUTO_CREATE)
        Log.d(TAG, "Audio service started and bound")
    }

    private fun ensureServiceRunning() {
        // A service can still appear in ActivityManager while this Activity has lost its
        // binding (for example after the playback process/service was reclaimed and rebound).
        // Checking only getRunningServices() leaves the UI holding no usable player reference.
        // prepareAndStartAudioService() is guarded against duplicate starts/binds and also
        // reconnects to an already-running service.
        if (!isServiceBound || audioService == null) {
            prepareAndStartAudioService()
            return
        }

        val manager = getSystemService(ACTIVITY_SERVICE) as? ActivityManager ?: return
        val isRunning = manager.getRunningServices(Int.MAX_VALUE).any {
            it.service.className == AudioPlaybackService::class.java.name
        }
        if (!isRunning) {
            isServiceBound = false
            audioService = null
            prepareAndStartAudioService()
        }
    }

    private fun checkAudioPermission() {
        val requiredPermissions = getRequiredRuntimePermissions()
        val missingPermissions = requiredPermissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (missingPermissions.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missingPermissions.toTypedArray(), AUDIO_PERMISSION_REQUEST)
        }
    }

    private fun getRequiredRuntimePermissions(): Array<String> {
        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
                Manifest.permission.READ_MEDIA_AUDIO,
                Manifest.permission.POST_NOTIFICATIONS,
                Manifest.permission.RECORD_AUDIO
            )
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> arrayOf(
                Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.RECORD_AUDIO
            )
            else -> arrayOf(
                Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
                Manifest.permission.RECORD_AUDIO
            )
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Keep the existing Compose/NavHost trees alive across rotation. LocalConfiguration
        // then recomposes the active layouts without closing open subsections or menus.
        setupSystemBars()
    }

    override fun onResume() {
        super.onResume()
        // A FOLLOW_SYSTEM change can recreate this Activity while the ViewModelStore is
        // retained. Refresh the theme-dependent Settings controls from the new resources.
        ViewModelProvider(this)[SettingsViewModel::class.java].refreshSystemTheme()
        setupSystemBars()
        handlePendingUpdateInstall()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) setupSystemBars()
    }

    fun setupSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        applySolidSystemNavigationBarColor()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }

        val selectedThemeMode = getSharedPreferences("AppSettings", MODE_PRIVATE)
            .getString("theme_mode", "system")
        val isDarkMode = when (selectedThemeMode) {
            "dark" -> true
            "light" -> false
            else -> (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        }
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !isDarkMode
            isAppearanceLightNavigationBars = !isDarkMode
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_PREVIOUS_DESTINATION, previousDestination)
    }

    override fun onSupportNavigateUp(): Boolean {
        return navController?.navigateUp() == true || super.onSupportNavigateUp()
    }

    override fun onStart() {
        super.onStart()
        ensureServiceRunning()

        val activeRoute = navController?.currentDestination?.route
        if (activeRoute == "library" || activeRoute == "local_music") {
            lifecycleScope.launch {
                scanLocalFiles(applicationContext, playerViewModel, forceRefresh = false, owner = activeRoute ?: "library")
            }
        }
    }

    override fun onStop() {
        // Playback and widgets continue in the service, but a screen-only MediaStore scan
        // should not compete for storage I/O while the app is in the background.
        cancelLocalMusicScan(playerViewModel)
        super.onStop()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isServiceBound) {
            try {
                unbindService(serviceConnection)
            } catch (_: Exception) {
                Log.d(TAG, "Service not bound, skipping unbind")
            }
            isServiceBound = false
        }
    }
    fun showSnackbar(message: String, duration: Int) {
        com.dsann.music.ui.SnackbarController.showMessage(message)
    }

    @Deprecated("This method has been deprecated in favor of using the\n      {@link OnBackPressedDispatcher} via {@link #getOnBackPressedDispatcher()}.\n      The OnBackPressedDispatcher controls how back button events are dispatched\n      to one or more {@link OnBackPressedCallback} objects.")
    @SuppressLint("GestureBackNavigation")
    override fun onBackPressed() {
        super.onBackPressed()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
        handlePendingUpdateInstall()
    }

    private var updateInstallPermissionPrompted = false

    private fun handlePendingUpdateInstall() {
        val prefs = getSharedPreferences("update_prefs", MODE_PRIVATE)
        val uriString = prefs.getString("pending_update_uri", null) ?: return
        val sourceUri = try {
            Uri.parse(uriString)
        } catch (e: Exception) {
            Log.e(TAG, "Invalid downloaded update URI", e)
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !packageManager.canRequestPackageInstalls()
        ) {
            if (!updateInstallPermissionPrompted) {
                updateInstallPermissionPrompted = true
                AlertDialog.Builder(this)
                    .setTitle("Allow Quantune updates")
                    .setMessage("Android needs permission to install updates downloaded from GitHub Releases. Allow Quantune to install this update in the next screen.")
                    .setPositiveButton("Open Settings") { _, _ ->
                        try {
                            val settingsIntent = Intent(
                                android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:$packageName")
                            )
                            startActivity(settingsIntent)
                        } catch (e: Exception) {
                            Log.e(TAG, "Could not open install permission settings", e)
                        }
                    }
                    .setNegativeButton("Later", null)
                    .show()
            }
            return
        }

        try {
            val installerUri = if ("file".equals(sourceUri.scheme, ignoreCase = true)) {
                val path = sourceUri.path ?: throw IllegalArgumentException("Downloaded APK path is empty.")
                val apkFile = java.io.File(path)
                if (!apkFile.isFile || apkFile.length() <= 0L) {
                    throw IllegalStateException("Downloaded Quantune APK is missing or empty.")
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    androidx.core.content.FileProvider.getUriForFile(
                        this,
                        "$packageName.fileprovider",
                        apkFile
                    )
                } else {
                    Uri.fromFile(apkFile)
                }
            } else {
                sourceUri
            }

            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(installerUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(installIntent)
            prefs.edit().remove("pending_update_uri").apply()
            updateInstallPermissionPrompted = false
        } catch (e: Exception) {
            Log.e(TAG, "Could not open the Quantune update installer", e)
            com.dsann.music.ui.SnackbarController.showMessage(
                "The downloaded update could not be opened. Check the Downloads notification and try again."
            )
        }
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return

        if (Intent.ACTION_VIEW == intent.action || "android.intent.action.MUSIC_PLAYER" == intent.action) {
            intent.data?.let {
                playExternalUri(it)
                return
            }
        }

        if (navController != null && intent.getBooleanExtra(EXTRA_OPEN_PLAYER, false)) {
            try {
                navController?.navigate("library")
            } catch (e: Exception) {
                Log.e(TAG, "Navigation request failed in handleIntent", e)
            }
        }
    }

    private fun playExternalUri(uri: Uri) {
        var displayName = "External Track"
        if ("content" == uri.scheme) {
            try {
                contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (nameIndex != -1) {
                            cursor.getString(nameIndex)?.takeIf { it.isNotEmpty() }?.let {
                                displayName = it
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to query metadata for external uri", e)
            }
        } else if ("file" == uri.scheme) {
            displayName = uri.lastPathSegment ?: displayName
        }

        if (displayName.contains(".")) {
            val dotIdx = displayName.lastIndexOf('.')
            if (dotIdx > 0) displayName = displayName.substring(0, dotIdx)
        }

        val externalId = -System.currentTimeMillis()
        val externalSong = SongItem(
            externalId,
            displayName,
            "External Source",
            -1L,
            uri.toString(),
            0L,
            System.currentTimeMillis() / 1000
        ).apply { contentUri = uri }

        val triggerPlayTask = Runnable {
            playerViewModel.playSong(externalSong)
            navController?.let { controller ->
                try {
                    controller.navigate("library")
                } catch (e: Exception) {
                    Log.e(TAG, "Navigation route to PlayerFragment failed in playExternalUri", e)
                }
            }
        }

        if (!isServiceBound) {
            lifecycleScope.launch {
                playerViewModel.audioServiceState.collect { service ->
                    if (service != null) {
                        triggerPlayTask.run()
                        this@launch.coroutineContext[kotlinx.coroutines.Job]?.cancel()
                    }
                }
            }
        } else {
            triggerPlayTask.run()
        }
    }

    companion object {
        private const val TAG = "MainActivity"
        private const val AUDIO_PERMISSION_REQUEST = 100
        private const val KEY_PREVIOUS_DESTINATION = "key_previous_destination"
        const val EXTRA_OPEN_PLAYER = "open_player"
    }
}
