package com.dsann.music.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.ScrollView
import android.widget.FrameLayout
import androidx.core.app.NotificationCompat
import com.dsann.music.MainActivity
import com.dsann.music.R
import com.dsann.music.data.lyrics.LyricLine
import com.dsann.music.model.SongItem
import com.bumptech.glide.Glide
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

data class FloatingLyricsSnapshot(
    val song: SongItem?,
    val playing: Boolean,
    val positionMs: Int,
    val synced: List<LyricLine>,
    val plain: String?
)

/**
 * A small, independent WindowManager surface. It reads the live player clock and lyric
 * state from AudioPlaybackService; it never creates a second player or lyric fetcher.
 */
class FloatingLyricsOverlayService : Service() {
    companion object {
        const val ACTION_SHOW = "com.dsann.music.FLOATING_LYRICS_SHOW"
        const val ACTION_HIDE = "com.dsann.music.FLOATING_LYRICS_HIDE"
        private const val CHANNEL_ID = "floating_lyrics_overlay"
        private const val NOTIFICATION_ID = 7318
    }

    private lateinit var windowManager: WindowManager
    private var panel: LinearLayout? = null
    private var params: WindowManager.LayoutParams? = null
    private var artwork: ImageView? = null
    private var title: TextView? = null
    private var artist: TextView? = null
    private var lyrics: TextView? = null
    private var playButton: ImageButton? = null
    private var sizeLabel: TextView? = null
    private val handler = Handler(Looper.getMainLooper())
    private val refresh = object : Runnable {
        override fun run() {
            updateContent()
            if (panel != null) handler.postDelayed(this, 180L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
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
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(8))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.rgb(34, 39, 53), Color.rgb(17, 22, 34))
            ).apply {
                cornerRadius = dp(22).toFloat()
                setStroke(dp(1), 0x55FFFFFF)
            }
            elevation = dp(12).toFloat()
        }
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
            setTextColor(Color.WHITE)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
        }
        artist = TextView(this).apply {
            setTextColor(0xFFB7C1D2.toInt())
            textSize = 11f
            maxLines = 1
        }
        metadata.addView(title)
        metadata.addView(artist)
        header.addView(metadata, LinearLayout.LayoutParams(0, -2, 1f))
        val close = ImageButton(this).apply {
            setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
            setColorFilter(Color.WHITE)
            background = transparentButton()
            contentDescription = "Close floating lyrics"
            setOnClickListener { stopSelf() }
        }
        header.addView(close, LinearLayout.LayoutParams(dp(34), dp(38)))
        header.setOnTouchListener(DragTouchListener())
        root.addView(header)

        lyrics = TextView(this).apply {
            setTextColor(0xFFDCE5F4.toInt())
            textSize = 16f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(6), dp(10), dp(6), dp(8))
            maxLines = 1000
        }
        val lyricScroll = ScrollView(this).apply {
            isFillViewport = true
            addView(lyrics, FrameLayout.LayoutParams(-1, -2))
        }
        root.addView(lyricScroll, LinearLayout.LayoutParams(-1, 0, 1f))

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        fun control(icon: Int, description: String, action: () -> Unit): ImageButton =
            ImageButton(this).apply {
                setImageResource(icon)
                setColorFilter(Color.WHITE)
                background = transparentButton()
                contentDescription = description
                setOnClickListener { action() }
            }
        controls.addView(control(android.R.drawable.ic_media_previous, "Previous", {
            AudioPlaybackService.getActiveService()?.playPrevious()
        }), LinearLayout.LayoutParams(dp(48), dp(42)))
        playButton = control(android.R.drawable.ic_media_pause, "Play or pause", {
            val service = AudioPlaybackService.getActiveService()
            if (service != null) {
                val snapshot = service.floatingLyricsSnapshot()
                if (snapshot.playing) service.pause() else service.play()
            }
        })
        controls.addView(playButton, LinearLayout.LayoutParams(dp(56), dp(42)))
        controls.addView(control(android.R.drawable.ic_media_next, "Next", {
            AudioPlaybackService.getActiveService()?.playNext()
        }), LinearLayout.LayoutParams(dp(48), dp(42)))
        sizeLabel = TextView(this).apply {
            text = "↘"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(0xFFB7C1D2.toInt())
            contentDescription = "Resize floating lyrics"
            setOnTouchListener(ResizeTouchListener())
        }
        controls.addView(sizeLabel, LinearLayout.LayoutParams(dp(42), dp(42)))
        root.addView(controls)

        panel = root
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

    private fun transparentButton() = GradientDrawable().apply {
        setColor(Color.TRANSPARENT)
        cornerRadius = dp(24).toFloat()
    }

    private inner class DragTouchListener : View.OnTouchListener {
        private var startX = 0
        private var startY = 0
        private var touchX = 0f
        private var touchY = 0f
        override fun onTouch(view: View, event: MotionEvent): Boolean {
            val p = params ?: return false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = p.x; startY = p.y
                    touchX = event.rawX; touchY = event.rawY
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    p.x = startX + (event.rawX - touchX).toInt()
                    p.y = startY + (event.rawY - touchY).toInt()
                    panel?.let { target -> runCatching { windowManager.updateViewLayout(target, p) } }
                    return true
                }
                MotionEvent.ACTION_UP -> saveGeometry()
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
            getSharedPreferences("FloatingLyricsOverlay", MODE_PRIVATE).edit()
                .putInt("width", p.width).putInt("height", p.height)
                .putInt("x", p.x).putInt("y", p.y).apply()
        }
    }

    private fun updateContent() {
        val service = AudioPlaybackService.getActiveService() ?: return
        val state = service.floatingLyricsSnapshot()
        val song = state.song
        title?.text = song?.title ?: "Quantune"
        artist?.text = song?.artist ?: "Nothing playing"
        playButton?.setImageResource(
            if (state.playing) android.R.drawable.ic_media_pause
            else android.R.drawable.ic_media_play
        )
        if (song != null) {
            val uri = song.getAlbumArtUri()
            if (uri != null && artwork?.tag != uri.toString()) {
                artwork?.tag = uri.toString()
                runCatching { artwork?.let { Glide.with(applicationContext).load(uri).centerCrop().into(it) } }
            }
        } else {
            artwork?.setImageDrawable(null)
        }
        val lines = state.synced
        if (lines.isNotEmpty()) {
            val position = state.positionMs.toLong()
            val index = lines.indexOfLast { it.startTimeMs <= position }.coerceAtLeast(0)
            val line = lines[index]
            val text = android.text.SpannableString(line.content)
            if (line.isWordByWord && line.words.isNotEmpty()) {
                line.words.forEach { word ->
                    val start = word.charRange.first.coerceIn(0, text.length)
                    val end = (word.charRange.last + 1).coerceIn(start, text.length)
                    if (end > start) {
                        val active = position >= word.absoluteStartTimeMs &&
                            position < word.absoluteStartTimeMs + max(1L, word.durationMs)
                        text.setSpan(
                            android.text.style.ForegroundColorSpan(
                                if (active) 0xFF8DE6D4.toInt() else 0xFFB8C3D5.toInt()
                            ), start, end, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                        )
                        if (active) text.setSpan(
                            android.text.style.StyleSpan(Typeface.BOLD), start, end,
                            android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                        )
                    }
                }
            } else {
                text.setSpan(
                    android.text.style.ForegroundColorSpan(0xFF8DE6D4.toInt()),
                    0, text.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            lyrics?.text = text
        } else {
            val plainLines = state.plain.orEmpty().lineSequence().filter { it.isNotBlank() }.toList()
            if (plainLines.isEmpty()) {
                lyrics?.text = if (song == null) "Start playing a song" else "Lyrics not available"
            } else {
                val upcoming = plainLines.take(4).joinToString("\n")
                lyrics?.text = upcoming
            }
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
        saveGeometry()
    }

    override fun onDestroy() {
        removePanel()
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE)
        else @Suppress("DEPRECATION") stopForeground(true)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
