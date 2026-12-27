package com.dsann.music

import android.app.Application
import android.content.ComponentCallbacks2
import android.util.Log
import androidx.appcompat.app.AppCompatDelegate
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import coil.request.CachePolicy
import com.bumptech.glide.Glide
import com.bumptech.glide.GlideBuilder
import com.dsann.music.data.innertube.InnerTubeClient
import com.dsann.music.data.innertube.NewPipeStreamExtractor
import com.dsann.music.util.CacheManager
import dagger.hilt.android.HiltAndroidApp

/**
 * Keep Android/AppCompat resources in sync with the app's visible theme choice.
 * MODE_NIGHT_FOLLOW_SYSTEM is essential: resolving System to a saved boolean
 * pins the app to yesterday's device theme and prevents future system changes.
 */
internal fun applyDsmusicNightMode(themeMode: String?) {
    val appCompatMode = when (themeMode?.lowercase()) {
        "dark" -> AppCompatDelegate.MODE_NIGHT_YES
        "light" -> AppCompatDelegate.MODE_NIGHT_NO
        else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
    }
    AppCompatDelegate.setDefaultNightMode(appCompatMode)
}

@HiltAndroidApp
class DsmusicApplication : Application(), ImageLoaderFactory {

    companion object {
        lateinit var instance: DsmusicApplication
            private set

    }

    @Volatile
    private var activeImageLoader: ImageLoader? = null

    override fun newImageLoader(): ImageLoader {
        val builder = ImageLoader.Builder(this)
            .okHttpClient { InnerTubeClient.httpClient }
            .memoryCache {
                MemoryCache.Builder(this)
                    // Keep decoded artwork bounded on low-memory devices; Glide is also used by
                    // legacy/widget paths, so avoid reserving a large second image cache.
                    .maxSizePercent(0.12)
                    .strongReferencesEnabled(true)
                    .weakReferencesEnabled(true)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache"))
                    .maxSizeBytes(96L * 1024L * 1024L)
                    .build()
            }
            // Liquid Glass (BlurView) captures the Activity root into a software Canvas.
            // Hardware-backed Coil bitmaps cannot be drawn into that snapshot and crash
            // the main thread when Explore artwork is visible. Software bitmaps still
            // render normally in the hardware-accelerated UI; keep the shared loader safe
            // for every screen that can sit behind a Liquid Glass surface.
            .allowHardware(false)
            .allowRgb565(true)
            .diskCachePolicy(CachePolicy.ENABLED)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .networkCachePolicy(CachePolicy.ENABLED)

        // Avoid retaining both old and new artwork bitmaps during every transition.
        builder.crossfade(false)

        return builder.build().also { activeImageLoader = it }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // RUNNING_LOW may arrive while the player/feed is still foregrounded.
        // Purging active covers here forces avoidable decode/reload work during scrolling.
        // Release the cache when the UI is hidden, or immediately for critical pressure.
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        ) {
            activeImageLoader?.memoryCache?.clear()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        activeImageLoader?.memoryCache?.clear()
    }

    private fun applyGaplessPlaybackUpgrade() {
        val state = getSharedPreferences("DsmusicInstallState", MODE_PRIVATE)
        val migrationKey = "gapless_playback_enabled_v1_9_0_migration_applied"
        if (state.getBoolean(migrationKey, false)) return

        val packageInfo = try {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0)
        } catch (error: Exception) {
            Log.w("DsmusicApplication", "Could not read app version for gapless migration", error)
            return
        }

        // versionCode 109 is Quantune 1.9.0. Fresh installs get the enabled default
        // from FreshInstallAppSettings; mark them migrated so a later update does not
        // overwrite a user's choice. Existing installs are enabled only on their upgrade.
        val isVersion190OrNewer = packageInfo.versionCode >= 109
        if (!isVersion190OrNewer) return
        val isUpgrade = packageInfo.lastUpdateTime > packageInfo.firstInstallTime
        if (!isUpgrade) {
            state.edit().putBoolean(migrationKey, true).apply()
            return
        }

        val appSettings = getSharedPreferences("AppSettings", MODE_PRIVATE)
        val saved = appSettings.edit()
            .putBoolean("gapless_playback_enabled", true)
            .putBoolean("crossfade_enabled", false)
            .commit()
        if (saved) {
            state.edit().putBoolean(migrationKey, true).apply()
            Log.i("DsmusicApplication", "Enabled gapless playback for the 1.9.0 upgrade")
        } else {
            Log.w("DsmusicApplication", "Could not persist the gapless playback upgrade; will retry")
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        // Capture fatal exceptions and main-thread ANRs before normal app startup continues.
        CrashDiagnostics.install(this)
        // Seed the requested profile before any Settings or player ViewModel reads preferences.
        FreshInstallAppSettings.apply(this)
        // Enable gapless playback by default on fresh installs and once for existing
        // installations upgrading to Quantune 1.9.0+ (versionCode 109).
        applyGaplessPlaybackUpgrade()
        // Defer stream extractor and cache maintenance initialization until after first draw.
        val appContext = applicationContext
        Thread({
            try {
                InnerTubeClient.initialize(appContext)
                NewPipeStreamExtractor.init(appContext)
                CacheManager.clearOldCache(appContext)
            } catch (error: Exception) {
                Log.e("DsmusicApplication", "Background startup initialization failed", error)
            }
        }, "D.S-Music-Startup").start()

        val prefs = getSharedPreferences("AppSettings", MODE_PRIVATE)
        // Do not turn "system" into a one-time light/dark snapshot. Android must
        // remain subscribed to device night-mode changes for this preference.
        applyDsmusicNightMode(prefs.getString("theme_mode", "system"))

        // Load saved YouTube Music cookies for account-backed features.
        prefs.getString("yt_cookies", null)?.let { InnerTubeClient.cookie = it }

        // Glide remains available for legacy image call sites; Compose artwork uses Coil above.
        Glide.init(this, GlideBuilder().setLogLevel(Log.ERROR))
    }
}
