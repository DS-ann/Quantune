package com.dsann.music.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Canvas
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.animation.ValueAnimator
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.view.animation.OvershootInterpolator
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.dsann.music.MainActivity
import com.dsann.music.R
import com.dsann.music.data.lyrics.LyricLine
import com.dsann.music.data.lyrics.LyricsResult
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxSize
import com.dsann.music.ui.theme.DsmusicAppThemeFromPreferences
import com.dsann.music.ui.theme.DsmusicTheme
import com.dsann.music.ui.player.FloatingLyricsPopupContent
import com.dsann.music.model.SongItem
import com.bumptech.glide.Glide
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition
import androidx.palette.graphics.Palette
import androidx.core.graphics.ColorUtils
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

data class FloatingLyricsSnapshot(
    val song: SongItem?,
    val playing: Boolean,
    val positionMs: Int,
    val synced: List<LyricLine>,
    val plain: String?,
    val loading: Boolean = false,
    val errorMessage: String? = null,
    val selectedProvider: String? = null,
    val providerResults: Map<String, LyricsResult> = emptyMap(),
    val canPrevious: Boolean = false,
    val canNext: Boolean = false
)

/**
 * A small, independent WindowManager surface. It reads the live player clock and lyric
 * state from AudioPlaybackService; it never creates a second player or lyric fetcher.
 */
class FloatingLyricsOverlayService : Service(), LifecycleOwner, SavedStateRegistryOwner {
    private val serviceLifecycle = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = serviceLifecycle
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry
    companion object {
        const val ACTION_SHOW = "com.dsann.music.FLOATING_LYRICS_SHOW"
        const val ACTION_HIDE = "com.dsann.music.FLOATING_LYRICS_HIDE"
        const val EXTRA_ACCENT_COLOR = "floating_lyrics_accent_color"
        const val EXTRA_CONTENT_COLOR = "floating_lyrics_content_color"
        const val EXTRA_BACKGROUND_COLOR = "floating_lyrics_background_color"
        private const val CHANNEL_ID = "floating_lyrics_overlay"
        private const val NOTIFICATION_ID = 7318
    }

    private lateinit var windowManager: WindowManager
    private var panel: LinearLayout? = null
    private var params: WindowManager.LayoutParams? = null
    private var artwork: ImageView? = null
    private var title: TextView? = null
    private var artist: TextView? = null
    private var lyricsComposeView: ComposeView? = null
    private var overlaySnapshotState: MutableState<FloatingLyricsSnapshot>? = null
    private var accentColorOverride: Int? = null
    private var contentColorOverride: Int? = null
    private var backgroundColorOverride: Int? = null
    private var panelBackground: View? = null
    private var artworkDerivedBackground: Int? = null
    // Keep the unmodified palette sample so theme changes can derive a fresh tint.
    private var artworkPaletteBaseColor: Int? = null
    private val minimizerBackgroundColor = mutableStateOf(0xFF242528.toInt())
    // UI Matching lyrics and loading indicators follow the current track's artwork palette.
    private val minimizerAccentColor = mutableStateOf<Int?>(null)
    // Forces the overlay's Compose content to reread every AppSettings preference.
    private val appearanceRevision = mutableStateOf(0)
    private var artworkRequest: CustomTarget<Bitmap>? = null
    // Keep the decoded cover independently of Glide so a long pause or target
    // lifecycle callback cannot leave the minimizer and compact bubble blank.
    private var retainedArtworkBitmap: Bitmap? = null
    private var retainedArtworkKey: String? = null
    private var closeButton: TextView? = null
    private var minimizeButton: TextView? = null
    private var compactBubble: ImageView? = null
    private var compactBubbleTouchArea: FrameLayout? = null
    private fun compactTouchExtensionPx(sizePx: Int = compactArtworkSizePx()): Int =
        if (sizePx < dp(35)) dp(20) else 0
    private var compactMode = false
    private var modeTransitioning = false
    private val controlButtons = mutableListOf<ImageButton>()
    private var controlsRow: View? = null
    private var overlayFontScale = mutableStateOf(0.55f)
    private var playButton: ImageButton? = null
    private var previousButton: ImageButton? = null
    private var nextButton: ImageButton? = null
    private var sizeLabel: TextView? = null
    private val handler = Handler(Looper.getMainLooper())
    private val settingsPreferences by lazy {
        getSharedPreferences("AppSettings", Context.MODE_PRIVATE)
    }
    private val settingsChangeListener =
        android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            // Theme and artwork-matching preferences affect both Compose and the native
            // WindowManager shell. Re-derive the tint from the raw artwork sample rather
            // than reusing a tint calculated for the previous theme.
            handler.post {
                appearanceRevision.value++
                if (key == "theme_mode" || key == "minimizer_background_style") {
                    refreshArtworkDerivedBackground()
                }
                if (key == "minimizer_compact_artwork_size" && compactMode) {
                    resizeCompactBubble()
                }
                applyMinimizerBackground()
            }
        }
    private val refresh = object : Runnable {
        override fun run() {
            updateContent()
            // The lyric renderer owns its own playback-frame clock. Native controls and
            // metadata only need a modest fallback refresh while the overlay is open.
            if (panel != null) handler.postDelayed(this, 500L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        // A WindowManager overlay is not attached to an Activity decor view, so
        // Compose cannot inherit the Activity's saved-state owner. Give the service
        // its own registry and propagate it from the overlay root before attachment.
        savedStateController.performAttach()
        savedStateController.performRestore(null)
        serviceLifecycle.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        settingsPreferences.registerOnSharedPreferenceChangeListener(settingsChangeListener)
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        intent?.takeIf { it.hasExtra(EXTRA_ACCENT_COLOR) }?.let {
            accentColorOverride = it.getIntExtra(EXTRA_ACCENT_COLOR, 0)
        }
        intent?.takeIf { it.hasExtra(EXTRA_CONTENT_COLOR) }?.let {
            contentColorOverride = it.getIntExtra(EXTRA_CONTENT_COLOR, 0)
        }
        intent?.takeIf { it.hasExtra(EXTRA_BACKGROUND_COLOR) }?.let {
            backgroundColorOverride = it.getIntExtra(EXTRA_BACKGROUND_COLOR, 0)
        }
        if (serviceLifecycle.currentState == Lifecycle.State.CREATED) {
            serviceLifecycle.handleLifecycleEvent(Lifecycle.Event.ON_START)
        }
        when (intent?.action) {
            ACTION_HIDE -> {
                removePanel()
                stopSelf()
            }
            else -> {
                if (Build.VERSION.SDK_INT >= 23 &&
                    !android.provider.Settings.canDrawOverlays(this)
                ) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (panel == null) showPanel()
                handler.removeCallbacks(refresh)
                handler.post(refresh)
            }
        }
        return START_NOT_STICKY
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun showPanel() {
        val prefs = getSharedPreferences("FloatingLyricsOverlay", Context.MODE_PRIVATE)
        val width = prefs.getInt("width", dp(320)).coerceIn(dp(240), dp(520))
        val height = prefs.getInt("height", dp(250)).coerceIn(dp(170), dp(600))
        val x = prefs.getInt("x", dp(12))
        val y = prefs.getInt("y", dp(120))
        val root = LinearLayout(this).apply {
            // Compose resolves lifecycle ownership by walking the view tree from its
            // internal AndroidComposeView. Put the owner on the actual window root
            // before any child is attached (required on older Android releases).
            setViewTreeLifecycleOwner(this@FloatingLyricsOverlayService)
            setViewTreeSavedStateRegistryOwner(this@FloatingLyricsOverlayService)
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(7), dp(8), dp(6))
            background = GradientDrawable().apply {
                setColor(resolveMinimizerThemeBackground())
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), resolveMinimizerOutlineColor(resolveMinimizerThemeBackground()))
            }
            elevation = dp(12).toFloat()
        }
        panelBackground = root
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        artwork = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(0xFF30394A.toInt())
            }
            clipToOutline = true
        }
        header.addView(artwork, LinearLayout.LayoutParams(dp(46), dp(46)))
        val metadata = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), 0, dp(4), 0)
        }
        title = TextView(this).apply {
            setTextColor(contentColorOverride ?: Color.WHITE)
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
        }
        artist = TextView(this).apply {
            setTextColor((contentColorOverride ?: Color.WHITE).let { Color.argb(190, Color.red(it), Color.green(it), Color.blue(it)) })
            textSize = 12f
            maxLines = 1
        }
        metadata.addView(title)
        metadata.addView(artist)
        header.addView(metadata, LinearLayout.LayoutParams(0, -2, 1f))
        closeButton = TextView(this).apply {
            text = "×"
            textSize = 16f
            typeface = Typeface.DEFAULT
            gravity = Gravity.CENTER
            setTextColor(contentColorOverride ?: Color.WHITE)
            background = playerControlButtonBackground()
            contentDescription = "Close floating lyrics"
            setOnClickListener { stopSelf() }
        }
        minimizeButton = TextView(this).apply {
            text = "−"
            textSize = 16f
            typeface = Typeface.DEFAULT
            gravity = Gravity.CENTER
            setTextColor(contentColorOverride ?: Color.WHITE)
            background = playerControlButtonBackground()
            isClickable = false
            isFocusable = false
        }
        // Keep the visible minimize control 22dp wide, but extend its hit target
        // 20dp leftward into the header so it is easier to tap beside the close button.
        val minimizeTouchTarget = FrameLayout(this).apply {
            contentDescription = "Minimize to artwork bubble"
            isClickable = true
            isFocusable = true
            setOnClickListener { enterCompactMode() }
            addView(minimizeButton, FrameLayout.LayoutParams(dp(22), dp(26), Gravity.END or Gravity.CENTER_VERTICAL))
        }
        header.addView(minimizeTouchTarget, LinearLayout.LayoutParams(dp(42), dp(26)).apply {
            // Leave a true 3dp gap between the two circular control backgrounds.
            marginEnd = dp(3)
        })
        header.addView(closeButton, LinearLayout.LayoutParams(dp(22), dp(26)))
        header.setOnTouchListener(DragTouchListener())
        root.addView(header)

        val initialSnapshot = AudioPlaybackService.getActiveService()
            ?.floatingLyricsSnapshot()
            ?: FloatingLyricsSnapshot(null, false, 0, emptyList(), null)
        val snapshotState = mutableStateOf(initialSnapshot)
        overlaySnapshotState = snapshotState
        lyricsComposeView = ComposeView(this).apply {
            setViewTreeLifecycleOwner(this@FloatingLyricsOverlayService)
            setViewTreeSavedStateRegistryOwner(this@FloatingLyricsOverlayService)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                // Reading this state makes all preference-backed theme and lyrics
                // settings below reactive while the floating overlay remains open.
                val currentAppearanceRevision = appearanceRevision.value
                val snapshot = snapshotState.value
                DsmusicAppThemeFromPreferences {
                    val colors = DsmusicTheme.colorScheme
                    androidx.compose.runtime.SideEffect {
                        updateMinimizerNativeColors(
                            colors.onSurface.toArgb(),
                            colors.onSurfaceVariant.toArgb()
                        )
                    }
                    val density = LocalDensity.current
                    CompositionLocalProvider(
                        LocalDensity provides Density(
                            density = density.density,
                            fontScale = density.fontScale * overlayFontScale.value
                        )
                    ) {
                    val appPreferences = androidx.compose.ui.platform.LocalContext.current
                        .getSharedPreferences("AppSettings", Context.MODE_PRIVATE)
                    val lyricsStyle = when (
                        appPreferences.getString("lyrics_color_style", "Home Studio Gradient")
                    ) {
                        "Dynamic (Gradient)" -> "Home Studio Gradient"
                        "UI Matching" -> "UI Matching"
                        "White" -> "White"
                        else -> "Home Studio Gradient"
                    }
                    val fontFamily = appPreferences.getString("lyrics_font_family", "Sans")
                        ?: "Sans"
                    val alignment = appPreferences.getString("lyrics_alignment", "Original")
                        ?: "Original"
                    // Recreate track-scoped lyric timing/highlight state whenever the
                    // actual media identity changes, even if a provider reuses SongItem.id.
                    androidx.compose.runtime.key(
                        snapshot.song?.id,
                        snapshot.song?.videoId,
                        snapshot.song?.path
                    ) {
                    FloatingLyricsPopupContent(
                        lyrics = snapshot.synced,
                        plainLyrics = snapshot.plain,
                        currentSong = snapshot.song,
                        currentPositionProvider = {
                            AudioPlaybackService.getActiveService()
                                ?.getCurrentPositionForLyrics() ?: snapshot.positionMs
                        },
                        playbackSpeedProvider = {
                            AudioPlaybackService.getActiveService()
                                ?.getPlaybackSpeedForLyrics() ?: 1f
                        },
                        isPlaying = snapshot.playing,
                        isLoading = snapshot.loading,
                        lyricsErrorMessage = snapshot.errorMessage,
                        backgroundColor = androidx.compose.ui.graphics.Color(minimizerBackgroundColor.value),
                        contentColor = colors.onSurface,
                        accentColor = androidx.compose.ui.graphics.Color(
                            minimizerAccentColor.value ?: colors.primary.toArgb()
                        ),
                        secondaryColor = colors.onSurfaceVariant,
                        lyricsColorStyle = lyricsStyle,
                        lyricsFontFamily = fontFamily,
                        lyricsAlignment = alignment,
                        sourceLabel = snapshot.selectedProvider
                            ?: if (snapshot.loading) "Searching…" else "Lyrics",
                        onSeekTo = { position ->
                            AudioPlaybackService.getActiveService()?.seekTo(position)
                        }
                    )
                    }
                    }
                }
            }
        }
        root.addView(lyricsComposeView, LinearLayout.LayoutParams(-1, 0, 1f))

        val controls = FrameLayout(this).apply {
            // Keep the resize grip's full 48dp drawing/touch region inside this parent.
            // The rest of the strip remains a drag surface; child controls keep priority.
            clipChildren = false
            clipToPadding = false
            setOnTouchListener(PanelMoveTouchListener())
        }
        controlsRow = controls
        controlButtons.clear()
        fun control(icon: Int, description: String, action: () -> Unit): ImageButton =
            ImageButton(this).apply {
                setImageResource(icon)
                setColorFilter(contentColorOverride ?: Color.WHITE)
                background = playerControlButtonBackground()
                scaleType = ImageView.ScaleType.FIT_CENTER
                setPadding(dp(8), dp(8), dp(8), dp(8))
                contentDescription = description
                controlButtons += this
                setOnClickListener { action() }
                // A stationary touch still performs the transport action; a drag moves
                // the complete floating panel instead of activating the button.
                setOnTouchListener(PanelMoveTouchListener())
            }
        val centeredControls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        // Center the transport cluster against the complete overlay width. The resize
        // grip is independently anchored at the right edge and cannot shift the cluster.
        previousButton = control(R.drawable.widget_ic_previous, "Previous", {
            AudioPlaybackService.getActiveService()?.playPrevious()
        })
        centeredControls.addView(previousButton, LinearLayout.LayoutParams(dp(38), dp(38)).apply {
            marginEnd = dp(18)
        })
        playButton = control(R.drawable.widget_ic_pause, "Play or pause", {
            val service = AudioPlaybackService.getActiveService()
            if (service != null) {
                val snapshot = service.floatingLyricsSnapshot()
                if (snapshot.playing) service.pause() else service.play()
            }
        })
        centeredControls.addView(playButton, LinearLayout.LayoutParams(dp(42), dp(38)).apply {
            marginStart = dp(6)
            marginEnd = dp(6)
        })
        nextButton = control(R.drawable.widget_ic_next, "Next", {
            AudioPlaybackService.getActiveService()?.playNext()
        })
        centeredControls.addView(nextButton, LinearLayout.LayoutParams(dp(38), dp(38)).apply {
            marginStart = dp(18)
        })
        controls.addView(centeredControls, FrameLayout.LayoutParams(-2, -1, Gravity.CENTER))
        sizeLabel = TextView(this).apply {
            // Keep a full-size touch target, but inset the visible circle so the
            // resize affordance is visibly smaller than the transport controls.
            text = "↘"
            gravity = Gravity.CENTER
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(contentColorOverride ?: Color.WHITE)
            setPadding(0, 0, 0, 0)
            val tint = contentColorOverride ?: Color.WHITE
            background = resizeButtonBackground(tint)
            isClickable = true
            isFocusable = true
            contentDescription = "Resize floating lyrics"
            setOnTouchListener(ResizeTouchListener())
            elevation = dp(3).toFloat()
        }
        controls.addView(sizeLabel, FrameLayout.LayoutParams(dp(38), dp(38), Gravity.BOTTOM or Gravity.END))
        sizeLabel?.bringToFront()
        root.addView(controls, LinearLayout.LayoutParams(-1, dp(40)))

        panel = root
        root.addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
            updateResponsiveSizing(root, right - left, bottom - top)
        }
        val type = if (Build.VERSION.SDK_INT >= 26) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_PHONE
        }
        params = WindowManager.LayoutParams(
            width, height, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
        }
        runCatching { windowManager.addView(root, params) }.onFailure {
            panel = null
            stopSelf()
        }
    }

    private fun updateResponsiveSizing(root: LinearLayout, widthPx: Int, heightPx: Int) {
        if (widthPx <= 0 || heightPx <= 0) return
        val density = resources.displayMetrics.density
        val widthDp = widthPx / density
        val heightDp = heightPx / density
        val rawScale = min(widthDp / 320f, heightDp / 250f)
        // Keep the non-text controls on their existing compact sizing curve, but
        // give lyrics a separate curve that reaches 40% below the previous minimum.
        // The smallest allowed overlay (240x170dp) has rawScale ~= 0.68.
        val scale = (0.32f + ((rawScale - 0.58f) / 0.42f).coerceIn(0f, 1f) * 0.93f)
            .coerceIn(0.32f, 1.25f)
        // Map the full supported overlay-size range to the full lyrics-size range
        // with one constant slope. Avoid the previous early saturation and separate
        // progress clamp, which made font growth feel uneven while resizing.
        val minLyricsScale = 0.33f
        val maxLyricsScale = 1f
        // Lyrics font size follows horizontal resizing only. Changing overlay height
        // must not alter the font scale; width maps linearly across the supported range.
        val lyricsProgress = ((widthDp - 240f) / (520f - 240f)).coerceIn(0f, 1f)
        val lyricsScale = minLyricsScale +
            (maxLyricsScale - minLyricsScale) * lyricsProgress
        overlayFontScale.value = lyricsScale
        artwork?.layoutParams = artwork?.layoutParams?.apply {
            width = dp((46f * scale).toInt().coerceIn(24, 54))
            height = dp((46f * scale).toInt().coerceIn(24, 54))
        }
        title?.textSize = (15f * scale).coerceIn(7.5f, 16f)
        artist?.textSize = (12f * scale).coerceIn(6f, 13f)
        closeButton?.textSize = (16f * scale).coerceIn(10f, 16f)
        minimizeButton?.textSize = (16f * scale).coerceIn(10f, 16f)
        controlButtons.forEachIndexed { index, button ->
            val size = ((if (index == 1) 42f else 38f) * scale).toInt().coerceIn(24, 44)
            button.layoutParams = button.layoutParams?.apply {
                width = dp(size)
                height = dp((38f * scale).toInt().coerceIn(24, 40))
            }
            val inset = dp((8f * scale).toInt().coerceAtLeast(3))
            button.setPadding(inset, inset, inset, inset)
        }
        sizeLabel?.textSize = (14f * scale).coerceIn(9f, 14f)
        val controlsHeight = dp((40f * scale).toInt().coerceIn(30, 42))
        sizeLabel?.layoutParams = sizeLabel?.layoutParams?.apply {
            // Keep the hit target aligned with the transport row; the inset
            // drawable keeps the visible resize circle smaller than Play/Pause.
            width = dp((38f * scale).toInt().coerceIn(26, 40))
            height = max(dp(30), controlsHeight)
        }
        controlsRow?.layoutParams = controlsRow?.layoutParams?.apply {
            // The lower strip is exactly as tall as the transport buttons.
            height = max(dp(30), controlsHeight)
        }
        root.requestLayout()
    }

    private fun refreshArtworkDerivedBackground() {
        val baseColor = artworkPaletteBaseColor ?: run {
            artworkDerivedBackground = null
            return
        }
        val isLightTheme = ColorUtils.calculateLuminance(
            resolveMinimizerThemeBackground()
        ) >= 0.5
        artworkDerivedBackground = if (isLightTheme) {
            ColorUtils.blendARGB(baseColor, Color.WHITE, 0.76f)
        } else {
            ColorUtils.blendARGB(baseColor, Color.BLACK, 0.18f)
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // "System" theme changes do not necessarily modify AppSettings, so observe
        // Android's night-mode configuration change separately.
        handler.post {
            appearanceRevision.value++
            refreshArtworkDerivedBackground()
            applyMinimizerBackground()
        }
    }

    private fun resolveMinimizerThemeBackground(): Int {
        val mode = settingsPreferences.getString("theme_mode", "system") ?: "system"
        val isDark = when (mode) {
            "dark" -> true
            "light" -> false
            else -> (resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
        }
        return if (isDark) 0xFF242528.toInt() else 0xFFE7E7E7.toInt()
    }

    private fun resolveMinimizerOutlineColor(backgroundColor: Int): Int {
        // Keep a subtle 1dp edge that remains visible against both light and dark
        // minimizer surfaces, including artwork-derived colors.
        return if (ColorUtils.calculateLuminance(backgroundColor) < 0.5) {
            0x99FFFFFF.toInt()
        } else {
            0x66000000
        }
    }

    private fun applyMinimizerBackground() {
        val style = settingsPreferences.getString("minimizer_background_style", "Theme")
        val color = if (style == "Artwork") {
            artworkDerivedBackground ?: resolveMinimizerThemeBackground()
        } else {
            resolveMinimizerThemeBackground()
        }
        // The native shell and Compose lyrics surface intentionally share one exact
        // color so there is no visible seam between the outside panel and lyrics area.
        minimizerBackgroundColor.value = color
        (panelBackground?.background as? GradientDrawable)?.apply {
            setColor(minimizerBackgroundColor.value)
            setStroke(dp(1), resolveMinimizerOutlineColor(minimizerBackgroundColor.value))
        }
        panelBackground?.invalidate()
    }

    private fun updateMinimizerNativeColors(contentColor: Int, secondaryColor: Int) {
        title?.setTextColor(contentColor)
        artist?.setTextColor(Color.argb(
            190, Color.red(secondaryColor), Color.green(secondaryColor), Color.blue(secondaryColor)
        ))
        val isLightTheme = ColorUtils.calculateLuminance(contentColor) < 0.5
        // Keep the resize glyph itself black on light surfaces; its background
        // remains a subtle outline so the affordance does not become a dark disk.
        sizeLabel?.setTextColor(contentColor)
        sizeLabel?.background = resizeButtonBackground(contentColor)
        // The close control gets a solid dark backing in light mode so the white
        // multiplication sign remains legible against the light minimizer surface.
        closeButton?.setTextColor(if (isLightTheme) Color.WHITE else contentColor)
        closeButton?.background = if (isLightTheme) {
            solidControlButtonBackground(0xFF303238.toInt())
        } else {
            playerControlButtonBackground(contentColor)
        }
        minimizeButton?.setTextColor(contentColor)
        minimizeButton?.background = playerControlButtonBackground(contentColor)
        controlButtons.forEach { button ->
            button.setColorFilter(contentColor)
            button.background = playerControlButtonBackground(contentColor)
        }
    }

    private fun resizeButtonBackground(contentColor: Int) = InsetDrawable(
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.argb(24, Color.red(contentColor), Color.green(contentColor), Color.blue(contentColor)))
            setStroke(dp(1), Color.argb(96, Color.red(contentColor), Color.green(contentColor), Color.blue(contentColor)))
        },
        dp(7)
    )

    private fun solidControlButtonBackground(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(50).toFloat()
        setStroke(dp(1), ColorUtils.setAlphaComponent(Color.BLACK, 36))
    }

    private fun playerControlButtonBackground(contentColor: Int = Color.WHITE) = GradientDrawable().apply {
        setColor(Color.argb(24, Color.red(contentColor), Color.green(contentColor), Color.blue(contentColor)))
        cornerRadius = dp(50).toFloat()
        setStroke(dp(1), Color.argb(72, Color.red(contentColor), Color.green(contentColor), Color.blue(contentColor)))
    }

    private fun transparentButton() = GradientDrawable().apply {
        setColor(Color.TRANSPARENT)
        cornerRadius = dp(24).toFloat()
    }

    private inner class DragTouchListener : View.OnTouchListener {
        private var startX = 0
        private var startY = 0
        private var touchX = 0f
        private var touchY = 0f
        private var moved = false
        private val touchSlop = android.view.ViewConfiguration.get(this@FloatingLyricsOverlayService)
            .scaledTouchSlop

        override fun onTouch(view: View, event: MotionEvent): Boolean {
            val p = params ?: return false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = p.x
                    startY = p.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val deltaX = event.rawX - touchX
                    val deltaY = event.rawY - touchY
                    if (!moved && (kotlin.math.abs(deltaX) > touchSlop ||
                                kotlin.math.abs(deltaY) > touchSlop)
                    ) {
                        moved = true
                    }
                    if (moved) {
                        p.x = startX + deltaX.toInt()
                        p.y = startY + deltaY.toInt()
                        panel?.let { target ->
                            runCatching { windowManager.updateViewLayout(target, p) }
                        }
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) {
                        saveGeometry()
                    } else {
                        // A stationary tap on the header opens Quantune; dragging still
                        // moves the floating panel without launching the Activity.
                        val openApp = Intent(this@FloatingLyricsOverlayService, MainActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        runCatching { startActivity(openApp) }
                    }
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (moved) saveGeometry()
                    return true
                }
            }
            return true
        }
    }

    /**
     * Drag from the empty lower control strip or any transport button. Taps on
     * transport buttons are forwarded to performClick(), preserving their actions.
     */
    private inner class PanelMoveTouchListener : View.OnTouchListener {
        private var startX = 0
        private var startY = 0
        private var touchX = 0f
        private var touchY = 0f
        private var moved = false
        private val touchSlop = android.view.ViewConfiguration.get(this@FloatingLyricsOverlayService)
            .scaledTouchSlop

        override fun onTouch(view: View, event: MotionEvent): Boolean {
            val p = params ?: return false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = p.x
                    startY = p.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val deltaX = event.rawX - touchX
                    val deltaY = event.rawY - touchY
                    if (!moved && (kotlin.math.abs(deltaX) > touchSlop ||
                                kotlin.math.abs(deltaY) > touchSlop)
                    ) moved = true
                    if (moved) {
                        p.x = startX + deltaX.toInt()
                        p.y = startY + deltaY.toInt()
                        panel?.let { target ->
                            runCatching { windowManager.updateViewLayout(target, p) }
                        }
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) saveGeometry() else view.performClick()
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (moved) saveGeometry()
                    return true
                }
            }
            return true
        }
    }

    private inner class ResizeTouchListener : View.OnTouchListener {
        private var startW = 0
        private var startH = 0
        private var touchX = 0f
        private var touchY = 0f
        override fun onTouch(view: View, event: MotionEvent): Boolean {
            val p = params ?: return false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startW = p.width; startH = p.height
                    touchX = event.rawX; touchY = event.rawY
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    p.width = (startW + event.rawX - touchX).toInt().coerceIn(dp(240), dp(520))
                    p.height = (startH + event.rawY - touchY).toInt().coerceIn(dp(170), dp(600))
                    runCatching { windowManager.updateViewLayout(panel, p) }
                    return true
                }
                MotionEvent.ACTION_UP -> saveGeometry()
            }
            return true
        }
    }

    private fun saveGeometry() {
        params?.let { p ->
            val compactBubbleGravity = compactBubble?.layoutParams as? FrameLayout.LayoutParams
            val compactBubbleIsEndAligned = compactBubbleGravity?.gravity
                ?.and(Gravity.HORIZONTAL_GRAVITY_MASK) == Gravity.END
            val visibleBubbleX = if (compactMode && compactBubbleIsEndAligned) {
                p.x + compactTouchExtensionPx()
            } else {
                p.x
            }
            val edit = getSharedPreferences("FloatingLyricsOverlay", MODE_PRIVATE).edit()
                .putInt("x", visibleBubbleX).putInt("y", p.y)
            if (!compactMode) edit.putInt("width", p.width).putInt("height", p.height)
            edit.apply()
        }
    }

    private fun FrameLayout.updateViewLayoutParams(width: Int, height: Int) {
        layoutParams = FrameLayout.LayoutParams(width, height)
    }

    private fun compactArtworkSizePx(): Int =
        dp(settingsPreferences.getInt("minimizer_compact_artwork_size", 72).coerceIn(20, 70))

    /**
     * Draw a fine, artwork-derived complementary ring above the cover. Using a
     * foreground keeps the outline visible instead of letting the bitmap cover it.
     */
    private fun applyCompactBubbleOutline() {
        val bubble = compactBubble ?: return
        val source = minimizerAccentColor.value ?: artworkPaletteBaseColor
            ?: resolveMinimizerThemeBackground()
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(source, hsl)
        hsl[0] = (hsl[0] + 150f) % 360f
        hsl[1] = max(0.72f, hsl[1]).coerceAtMost(0.96f)
        hsl[2] = if (ColorUtils.calculateLuminance(source) < 0.42) 0.72f else 0.34f
        val outlineColor = ColorUtils.setAlphaComponent(ColorUtils.HSLToColor(hsl), 235)
        bubble.foreground = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.TRANSPARENT)
            setStroke(dp(1), outlineColor)
        }
        bubble.invalidate()
    }

    private fun enterCompactMode() {
        val p = params ?: return
        val expanded = panel ?: return
        if (compactMode || modeTransitioning) return
        // Preserve the expanded minimizer's origin separately: bubble edge-snapping
        // updates the ordinary x/y values while compact, but restore must morph back
        // to the exact position the user minimized from.
        getSharedPreferences("FloatingLyricsOverlay", MODE_PRIVATE).edit()
            .putInt("expanded_x", p.x)
            .putInt("expanded_y", p.y)
            .apply()
        saveGeometry()
        val bubbleSize = compactArtworkSizePx()
        val bubble = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(resolveMinimizerThemeBackground())
                setStroke(dp(1), resolveMinimizerOutlineColor(resolveMinimizerThemeBackground()))
            }
            clipToOutline = true
            // Foreground is refreshed after the track artwork palette is available.
            foreground = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.TRANSPARENT)
                setStroke(dp(1), 0xCCFFFFFF.toInt())
            }
            elevation = dp(12).toFloat()
            contentDescription = "Restore minimizer"
            setOnTouchListener(CompactBubbleTouchListener())
        }
        artwork?.drawable?.let { bubble.setImageDrawable(it) }
        // The first morph ends at the minimizer's own center. Only after the
        // minimizer has fully become a bubble do we slide that bubble to an edge.
        val screenWidth = resources.displayMetrics.widthPixels
        val screenHeight = resources.displayMetrics.heightPixels
        val bubbleVisibleX = (p.x + (p.width - bubbleSize) / 2)
            .coerceIn(0, (screenWidth - bubbleSize).coerceAtLeast(0))
        val bubbleVisibleY = (p.y + (p.height - bubbleSize) / 2)
            .coerceIn(0, (screenHeight - bubbleSize).coerceAtLeast(0))
        val extendTouchAreaToLeft = bubbleVisibleX + bubbleSize + compactTouchExtensionPx(bubbleSize) > screenWidth
        val bubbleWindowX = if (extendTouchAreaToLeft) {
            (bubbleVisibleX - compactTouchExtensionPx(bubbleSize)).coerceAtLeast(0)
        } else {
            bubbleVisibleX
        }
        val touchArea = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            setOnTouchListener(CompactBubbleTouchListener())
            addView(
                bubble,
                FrameLayout.LayoutParams(
                    bubbleSize,
                    bubbleSize,
                    (if (extendTouchAreaToLeft) Gravity.END else Gravity.START) or Gravity.CENTER_VERTICAL
                )
            )
        }
        compactBubble = bubble
        compactBubbleTouchArea = touchArea
        modeTransitioning = true

        val compactParams = WindowManager.LayoutParams(
            bubbleSize + compactTouchExtensionPx(bubbleSize),
            bubbleSize,
            p.type,
            p.flags,
            p.format
        ).apply {
            gravity = p.gravity
            x = bubbleWindowX
            y = bubbleVisibleY
            alpha = p.alpha
            dimAmount = p.dimAmount
            screenOrientation = p.screenOrientation
            softInputMode = p.softInputMode
            windowAnimations = p.windowAnimations
        }
        touchArea.layoutParams = FrameLayout.LayoutParams(
            compactParams.width,
            compactParams.height
        )
        bubble.pivotX = bubbleSize / 2f
        bubble.pivotY = bubbleSize / 2f
        bubble.scaleX = 0.18f
        bubble.scaleY = 0.18f
        bubble.alpha = 0f
        compactParams.alpha = 1f
        try {
            windowManager.addView(touchArea, compactParams)
            expanded.animate().cancel()
            bubble.animate().cancel()
            expanded.alpha = 1f
            expanded.visibility = View.VISIBLE
            expanded.scaleX = 1f
            expanded.scaleY = 1f

            params = compactParams
            compactMode = true

            val collapsedScaleX = bubbleSize.toFloat() / p.width.coerceAtLeast(1)
            val collapsedScaleY = bubbleSize.toFloat() / p.height.coerceAtLeast(1)
            val bubbleCenterX = bubbleVisibleX + bubbleSize / 2f
            val bubbleCenterY = bubbleVisibleY + bubbleSize / 2f
            expanded.pivotX = expanded.width / 2f
            expanded.pivotY = expanded.height / 2f
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 390L
                interpolator = DecelerateInterpolator()
                addUpdateListener { animator ->
                    val fraction = animator.animatedValue as Float
                    expanded.scaleX = 1f + ((collapsedScaleX - 1f) * fraction)
                    expanded.scaleY = 1f + ((collapsedScaleY - 1f) * fraction)
                    // Keep the bubble centered on the minimizer's exact midpoint
                    // throughout this first phase; do not move toward the screen edge yet.
                    expanded.translationX =
                        bubbleCenterX - p.x - expanded.pivotX
                    expanded.translationY =
                        bubbleCenterY - p.y - expanded.pivotY
                    expanded.alpha = 1f - fraction
                    bubble.alpha = fraction
                    bubble.scaleX = 0.18f + (0.82f * fraction)
                    bubble.scaleY = 0.18f + (0.82f * fraction)
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        expanded.alpha = 0f
                        expanded.translationX = 0f
                        expanded.translationY = 0f
                        expanded.visibility = View.INVISIBLE
                        runCatching { windowManager.removeView(expanded) }
                        bubble.alpha = 1f
                        bubble.scaleX = 1f
                        bubble.scaleY = 1f
                        modeTransitioning = false
                        // Phase two: now that the morph is complete, slide the bubble
                        // from the minimizer's center to the nearest screen edge.
                        animateCompactBubbleToNearestEdge()
                    }

                    override fun onAnimationCancel(animation: Animator) {
                        expanded.alpha = 0f
                        expanded.translationX = 0f
                        expanded.translationY = 0f
                        expanded.visibility = View.INVISIBLE
                        runCatching { windowManager.removeView(expanded) }
                        bubble.alpha = 1f
                        bubble.scaleX = 1f
                        bubble.scaleY = 1f
                        modeTransitioning = false
                    }
                })
                start()
            }
        } catch (_: Throwable) {
            runCatching { windowManager.removeView(touchArea) }
            params = p
            compactMode = false
            compactBubble = null
            compactBubbleTouchArea = null
            expanded.animate().cancel()
            bubble.animate().cancel()
            expanded.scaleX = 1f
            expanded.scaleY = 1f
            expanded.alpha = 1f
            modeTransitioning = false
        }
    }

    private fun resizeCompactBubble() {
        if (!compactMode) return
        val p = params ?: return
        compactBubble ?: return
        val touchArea = compactBubbleTouchArea ?: return
        val bubble = compactBubble ?: return
        val size = compactArtworkSizePx()
        val extension = compactTouchExtensionPx(size)
        val childParams = bubble.layoutParams as? FrameLayout.LayoutParams ?: return
        val endAligned = childParams.gravity and Gravity.HORIZONTAL_GRAVITY_MASK == Gravity.END
        // Recover the old extension from the current window and child widths before
        // applying the new threshold, so crossing 35dp does not shift the artwork.
        val oldExtension = (p.width - childParams.width).coerceAtLeast(0)
        val visibleX = p.x + if (endAligned) oldExtension else 0
        // Keep the visible artwork anchored at the same screen X while changing
        // the invisible touch extension and the actual ImageView dimensions.
        childParams.width = size
        childParams.height = size
        bubble.layoutParams = childParams
        p.width = size + extension
        p.height = size
        p.x = (visibleX - if (endAligned) extension else 0)
            .coerceIn(0, (resources.displayMetrics.widthPixels - p.width).coerceAtLeast(0))
        p.y = p.y.coerceIn(0, (resources.displayMetrics.heightPixels - size).coerceAtLeast(0))
        touchArea.updateViewLayoutParams(p.width, p.height)
        runCatching { windowManager.updateViewLayout(touchArea, p) }
    }

    private fun exitCompactMode() {
        if (!compactMode || modeTransitioning) return
        val p = params ?: return
        val bubble = compactBubble ?: return
        val touchArea = compactBubbleTouchArea ?: return
        val expanded = panel ?: return
        val prefs = getSharedPreferences("FloatingLyricsOverlay", MODE_PRIVATE)
        val expandedWidth = prefs.getInt("width", dp(320)).coerceIn(dp(240), dp(520))
        val expandedHeight = prefs.getInt("height", dp(250)).coerceIn(dp(170), dp(600))
        modeTransitioning = true

        // Place the restored minimizer beside the bubble at the same screen edge.
        // The bubble remains the visual origin of the morph; the expanded panel does
        // not travel back to an unrelated, previously saved screen position.
        val bubbleVisibleX = p.x + if (
            (bubble.layoutParams as? FrameLayout.LayoutParams)?.gravity?.and(Gravity.HORIZONTAL_GRAVITY_MASK) == Gravity.END
        ) compactTouchExtensionPx() else 0
        val screenWidth = resources.displayMetrics.widthPixels
        val screenHeight = resources.displayMetrics.heightPixels
        val onLeftEdge = bubbleVisibleX + compactArtworkSizePx() / 2 < screenWidth / 2
        val expandedX = if (onLeftEdge) 0 else (screenWidth - expandedWidth).coerceAtLeast(0)
        val bubbleSize = compactArtworkSizePx()
        val expandedY = (p.y - (expandedHeight - bubbleSize) / 2)
            .coerceIn(0, (screenHeight - expandedHeight).coerceAtLeast(0))
        val expandedParams = WindowManager.LayoutParams(
            expandedWidth,
            expandedHeight,
            p.type,
            p.flags,
            p.format
        ).apply {
            gravity = p.gravity
            x = expandedX
            y = expandedY
            alpha = p.alpha
            dimAmount = p.dimAmount
            screenOrientation = p.screenOrientation
            softInputMode = p.softInputMode
            windowAnimations = p.windowAnimations
        }
        // enterCompactMode() marks the expanded window INVISIBLE before removing
        // it. WindowManager preserves that View visibility when it is re-attached, so
        // the restore cross-fade would fade the bubble out over an invisible panel.
        // Make the panel visible before mounting it, then animate its alpha from zero.
        val collapsedScaleX = bubbleSize.toFloat() / expandedWidth.coerceAtLeast(1)
        val collapsedScaleY = bubbleSize.toFloat() / expandedHeight.coerceAtLeast(1)
        val bubbleCenterY = p.y + bubbleSize / 2f
        expanded.visibility = View.VISIBLE
        // Grow inward from the edge the bubble is attached to. On the right edge,
        // the panel expands leftward; on the left edge, it expands rightward.
        expanded.pivotX = if (onLeftEdge) 0f else expandedWidth.toFloat()
        // The reverse animation uses the same edge-midpoint anchor as minimize.
        expanded.pivotY = expandedHeight / 2f
        expanded.scaleX = collapsedScaleX
        expanded.scaleY = collapsedScaleY
        expanded.translationX = 0f
        expanded.translationY = 0f
        expanded.alpha = 0f
        bubble.pivotX = bubbleSize / 2f
        bubble.pivotY = bubbleSize / 2f
        bubble.scaleX = 1f
        bubble.scaleY = 1f
        bubble.alpha = 1f
        try {
            windowManager.addView(expanded, expandedParams)

            // Reverse the minimize morph: the minimizer grows out from the exact
            // bubble-sized footprint as the bubble contracts away.
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 390L
                interpolator = DecelerateInterpolator()
                addUpdateListener { animator ->
                    val fraction = animator.animatedValue as Float
                    expanded.scaleX = collapsedScaleX + ((1f - collapsedScaleX) * fraction)
                    expanded.scaleY = collapsedScaleY + ((1f - collapsedScaleY) * fraction)
                    expanded.alpha = fraction
                    bubble.scaleX = 1f - (0.82f * fraction)
                    bubble.scaleY = 1f - (0.82f * fraction)
                    bubble.alpha = 1f - fraction
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        runCatching { windowManager.removeView(touchArea) }
                        params = expandedParams
                        compactMode = false
                        compactBubble = null
                        compactBubbleTouchArea = null
                        expanded.scaleX = 1f
                        expanded.scaleY = 1f
                        expanded.translationX = 0f
                        expanded.translationY = 0f
                        expanded.alpha = 1f
                        expanded.pivotX = expanded.width / 2f
                        expanded.pivotY = expanded.height / 2f
                        saveGeometry()
                        prefs.edit().putInt("expanded_x", expandedParams.x)
                            .putInt("expanded_y", expandedParams.y).apply()
                        modeTransitioning = false
                    }
                })
                start()
            }
        } catch (_: Throwable) {
            runCatching { windowManager.removeView(expanded) }
            compactMode = true
            expanded.alpha = 1f
            expanded.scaleX = 1f
            expanded.scaleY = 1f
            expanded.translationX = 0f
            expanded.translationY = 0f
            bubble.scaleX = 1f
            bubble.scaleY = 1f
            bubble.alpha = 1f
            modeTransitioning = false
        }
    }

    /**
     * Snap the visible artwork (not its wider invisible touch target) to the
     * nearest left/right edge. Keep the bubble fully inside the display vertically.
     */
    private fun animateCompactBubbleToNearestEdge() {
        if (!compactMode || modeTransitioning) return
        val p = params ?: return
        val bubble = compactBubble ?: return
        val touchArea = compactBubbleTouchArea ?: return
        val bubbleSize = compactArtworkSizePx()
        val screenWidth = resources.displayMetrics.widthPixels
        val screenHeight = resources.displayMetrics.heightPixels
        val extension = compactTouchExtensionPx(bubbleSize)

        val childParams = bubble.layoutParams as? FrameLayout.LayoutParams ?: return
        val wasEndAligned =
            childParams.gravity and Gravity.HORIZONTAL_GRAVITY_MASK == Gravity.END
        val visibleX = p.x + if (wasEndAligned) extension else 0
        val maxVisibleX = (screenWidth - bubbleSize).coerceAtLeast(0)
        val targetVisibleX = if (visibleX + bubbleSize / 2 < screenWidth / 2) 0 else maxVisibleX
        val targetOnLeft = targetVisibleX == 0
        // Switch the touch target's inward extension to the new edge while
        // preserving the artwork's current screen position during the switch.
        childParams.gravity = (if (targetOnLeft) Gravity.START else Gravity.END) or Gravity.CENTER_VERTICAL
        bubble.layoutParams = childParams
        val startX = visibleX - if (targetOnLeft) 0 else extension
        p.x = startX
        val targetX = if (targetOnLeft) 0 else (screenWidth - bubbleSize - extension).coerceAtLeast(0)
        val targetY = p.y.coerceIn(0, (screenHeight - bubbleSize).coerceAtLeast(0))
        val startY = p.y

        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 220L
            interpolator = DecelerateInterpolator()
            addUpdateListener { animator ->
                val fraction = animator.animatedValue as Float
                p.x = (startX + (targetX - startX) * fraction).toInt()
                p.y = (startY + (targetY - startY) * fraction).toInt()
                runCatching { windowManager.updateViewLayout(touchArea, p) }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    p.x = targetX
                    p.y = targetY
                    runCatching { windowManager.updateViewLayout(touchArea, p) }
                    saveGeometry()
                }
            })
            start()
        }
    }

    private inner class CompactBubbleTouchListener : View.OnTouchListener {
        private var startX = 0
        private var startY = 0
        private var touchX = 0f
        private var touchY = 0f
        private var moved = false
        private val touchSlop = android.view.ViewConfiguration.get(this@FloatingLyricsOverlayService)
            .scaledTouchSlop

        override fun onTouch(view: View, event: MotionEvent): Boolean {
            // Ignore drags/taps until the cross-fade finishes. This prevents the
            // touch surface from moving while its two WindowManager views overlap.
            if (modeTransitioning) return true
            val p = params ?: return false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = p.x
                    startY = p.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - touchX
                    val dy = event.rawY - touchY
                    if (!moved && (kotlin.math.abs(dx) > touchSlop ||
                                kotlin.math.abs(dy) > touchSlop)) moved = true
                    if (moved) {
                        p.x = startX + dx.toInt()
                        p.y = startY + dy.toInt()
                        // The WindowManager owns the FrameLayout touch surface, not its ImageView child.
                        // Updating the child with WindowManager.LayoutParams replaces its
                        // FrameLayout.LayoutParams and crashes FrameLayout.measureChildWithMargins.
                        compactBubbleTouchArea?.let { touchArea ->
                            runCatching { windowManager.updateViewLayout(touchArea, p) }
                        }
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) animateCompactBubbleToNearestEdge() else exitCompactMode()
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (moved) animateCompactBubbleToNearestEdge()
                    return true
                }
            }
            return true
        }
    }

    private fun updateContent() {
        val service = AudioPlaybackService.getActiveService() ?: return
        val state = service.floatingLyricsSnapshot()
        val song = state.song
        title?.text = song?.title ?: "Quantune"
        artist?.text = song?.artist ?: "Nothing playing"
        playButton?.setImageResource(
            if (state.playing) R.drawable.widget_ic_pause
            else R.drawable.widget_ic_play
        )
        previousButton?.apply {
            isEnabled = state.canPrevious
            alpha = if (state.canPrevious) 1f else 0.34f
            contentDescription = if (state.canPrevious) "Previous" else "No previous song"
        }
        nextButton?.apply {
            isEnabled = state.canNext
            alpha = if (state.canNext) 1f else 0.34f
            contentDescription = if (state.canNext) "Next" else "No next song"
        }
        if (song != null) {
            // Track identity is independent of the artwork URI: some online/local
            // metadata sources temporarily return no URI after playback is paused.
            val artworkKey = "${song.id}|${song.videoId.orEmpty()}|${song.path.orEmpty()}"
            val uri = song.getAlbumArtUri()
            if (uri == null) {
                if (retainedArtworkKey != artworkKey) {
                    artwork?.tag = artworkKey
                    artwork?.setImageDrawable(null)
                    compactBubble?.setImageDrawable(null)
                    retainedArtworkBitmap = null
                    retainedArtworkKey = artworkKey
                    artworkPaletteBaseColor = null
                    artworkDerivedBackground = null
                    minimizerAccentColor.value = null
                    artworkRequest?.let { runCatching { Glide.with(applicationContext).clear(it) } }
                    artworkRequest = null
                } else {
                    retainedArtworkBitmap?.let { bitmap ->
                        if (artwork?.drawable == null) artwork?.setImageBitmap(bitmap)
                        if (compactBubble?.drawable == null) compactBubble?.setImageBitmap(bitmap)
                    }
                }
            } else {
                val requestKey = "$artworkKey|${uri}"
                if (artwork?.tag != requestKey) {
                    artwork?.tag = requestKey
                    if (retainedArtworkKey != artworkKey) {
                        retainedArtworkBitmap = null
                        retainedArtworkKey = artworkKey
                        artwork?.setImageDrawable(null)
                        compactBubble?.setImageDrawable(null)
                    } else {
                        retainedArtworkBitmap?.let {
                            artwork?.setImageBitmap(it)
                            compactBubble?.setImageBitmap(it)
                        }
                    }
                    minimizerAccentColor.value = null
                    artworkRequest?.let { runCatching { Glide.with(applicationContext).clear(it) } }
                    val target = object : CustomTarget<Bitmap>() {
                        override fun onResourceReady(resource: Bitmap, transition: Transition<in Bitmap>?) {
                            retainedArtworkBitmap = resource
                            retainedArtworkKey = artworkKey
                            artwork?.setImageBitmap(resource)
                            compactBubble?.setImageBitmap(resource)
                            val palette = runCatching {
                                Palette.from(resource).maximumColorCount(24).generate()
                            }.getOrNull()
                            val extracted = palette?.let {
                                it.getDarkVibrantColor(
                                    it.getDarkMutedColor(
                                        it.getDominantColor(0xFF343434.toInt())
                                    )
                                )
                            } ?: 0xFF343434.toInt()
                            artworkPaletteBaseColor = extracted
                            refreshArtworkDerivedBackground()
                            val isLightSurface = ColorUtils.calculateLuminance(
                                resolveMinimizerThemeBackground()
                            ) >= 0.5
                            val extractedAccent = if (isLightSurface) {
                                palette?.lightVibrantSwatch?.rgb
                                    ?: palette?.vibrantSwatch?.rgb
                                    ?: palette?.lightMutedSwatch?.rgb
                                    ?: palette?.mutedSwatch?.rgb
                                    ?: palette?.dominantSwatch?.rgb
                                    ?: 0xFF8294AE.toInt()
                            } else {
                                palette?.vibrantSwatch?.rgb
                                    ?: palette?.darkVibrantSwatch?.rgb
                                    ?: palette?.mutedSwatch?.rgb
                                    ?: palette?.darkMutedSwatch?.rgb
                                    ?: palette?.dominantSwatch?.rgb
                                    ?: 0xFF6C7A91.toInt()
                            }
                            minimizerAccentColor.value = if (isLightSurface) {
                                ColorUtils.blendARGB(extractedAccent, Color.WHITE, 0.18f)
                            } else extractedAccent
                            applyMinimizerBackground()
                        }
                        override fun onLoadCleared(placeholder: android.graphics.drawable.Drawable?) {
                            // Keep the last successfully decoded cover visible. Glide may
                            // clear a target while the overlay remains on screen.
                            retainedArtworkBitmap?.let {
                                artwork?.setImageBitmap(it)
                                compactBubble?.setImageBitmap(it)
                            } ?: artwork?.setImageDrawable(placeholder)
                        }
                    }
                    artworkRequest = target
                    runCatching { Glide.with(applicationContext).asBitmap().load(uri).into(target) }
                } else {
                    retainedArtworkBitmap?.let { bitmap ->
                        if (artwork?.drawable == null) artwork?.setImageBitmap(bitmap)
                        if (compactBubble?.drawable == null) compactBubble?.setImageBitmap(bitmap)
                    }
                }
            }
        } else {
            artwork?.setImageDrawable(null)
            compactBubble?.setImageDrawable(null)
            retainedArtworkBitmap = null
            retainedArtworkKey = null
            artworkPaletteBaseColor = null
            artworkDerivedBackground = null
            minimizerAccentColor.value = null
        }
        applyMinimizerBackground()
        applyCompactBubbleOutline()
        val previous = overlaySnapshotState?.value
        // Keep the renderer mounted while playback advances. It reads the authoritative
        // service clock on display frames; only payload/track/loading changes recompose it.
        if (
            previous == null ||
            previous.song?.id != state.song?.id ||
            previous.song?.videoId != state.song?.videoId ||
            previous.song?.path != state.song?.path ||
            previous.song?.title != state.song?.title ||
            previous.song?.artist != state.song?.artist ||
            previous.playing != state.playing ||
            previous.canPrevious != state.canPrevious ||
            previous.canNext != state.canNext ||
            previous.synced != state.synced ||
            previous.plain != state.plain ||
            previous.loading != state.loading ||
            previous.errorMessage != state.errorMessage ||
            previous.selectedProvider != state.selectedProvider ||
            previous.providerResults != state.providerResults
        ) {
            overlaySnapshotState?.value = state
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Floating lyrics", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun buildNotification(): Notification {
        val openApp = PendingIntent.getActivity(
            this, 7318, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_music)
            .setContentTitle("Quantune floating lyrics")
            .setContentText("Floating lyrics player is active")
            .setContentIntent(openApp)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun removePanel() {
        handler.removeCallbacks(refresh)
        panel?.let { runCatching { windowManager.removeView(it) } }
        panel = null
        artworkRequest?.let { runCatching { Glide.with(applicationContext).clear(it) } }
        artworkRequest = null
        panelBackground = null
        lyricsComposeView = null
        closeButton = null
        minimizeButton = null
        compactBubble?.let { runCatching { windowManager.removeView(it) } }
        compactBubble = null
        controlsRow = null
        previousButton = null
        nextButton = null
        playButton = null
        controlButtons.clear()
        overlaySnapshotState = null
        saveGeometry()
    }

    override fun onDestroy() {
        settingsPreferences.unregisterOnSharedPreferenceChangeListener(settingsChangeListener)
        handler.removeCallbacksAndMessages(null)
        removePanel()
        if (serviceLifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            serviceLifecycle.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        }
        serviceLifecycle.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE)
        else @Suppress("DEPRECATION") stopForeground(true)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
