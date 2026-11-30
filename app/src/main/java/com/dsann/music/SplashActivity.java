package com.dsann.music;

import android.annotation.SuppressLint;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Window;
import android.view.View;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.view.animation.AlphaAnimation;
import android.view.animation.Animation;
import android.view.animation.AnimationSet;
import android.view.animation.ScaleAnimation;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.google.android.material.color.DynamicColors;

import dagger.hilt.android.AndroidEntryPoint;

@AndroidEntryPoint
@SuppressLint("CustomSplashScreen")
public class SplashActivity extends AppCompatActivity {

    private static final long SPLASH_DURATION = 1050;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        DynamicColors.applyToActivityIfAvailable(this);
        super.onCreate(savedInstanceState);

        // Android 12+ already renders the system splash. Avoid stacking a second one.
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            openMainActivity();
            return;
        }

        // Older Android versions use this lightweight, animated compatibility splash.
        setupFullScreen();
        setContentView(R.layout.activity_splash);
        View logo = findViewById(R.id.splash_logo);
        if (logo != null) {
            AnimationSet entrance = new AnimationSet(true);
            entrance.setInterpolator(new AccelerateDecelerateInterpolator());
            ScaleAnimation scale = new ScaleAnimation(
                    0.78f, 1.0f, 0.78f, 1.0f,
                    Animation.RELATIVE_TO_SELF, 0.5f,
                    Animation.RELATIVE_TO_SELF, 0.5f);
            scale.setDuration(620);
            AlphaAnimation fade = new AlphaAnimation(0.35f, 1.0f);
            fade.setDuration(620);
            entrance.addAnimation(scale);
            entrance.addAnimation(fade);
            logo.startAnimation(entrance);
        }

        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            openMainActivity();
        }, SPLASH_DURATION);
    }

    private void openMainActivity() {
        startActivity(new Intent(SplashActivity.this, MainActivity.class));
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
        finish();
    }

    private void setupFullScreen() {
        Window window = getWindow();
        WindowCompat.setDecorFitsSystemWindows(window, false);

        WindowInsetsControllerCompat controller = WindowCompat.getInsetsController(window, window.getDecorView());
        controller.hide(WindowInsetsCompat.Type.systemBars());
        controller.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
    }
}
