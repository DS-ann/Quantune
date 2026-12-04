package com.dsann.music;

import android.annotation.SuppressLint;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Shader;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.view.animation.AlphaAnimation;
import android.view.animation.Animation;
import android.view.animation.AnimationSet;
import android.view.animation.ScaleAnimation;
import android.widget.TextView;

import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.google.android.material.color.DynamicColors;

import dagger.hilt.android.AndroidEntryPoint;

@AndroidEntryPoint
@SuppressLint("CustomSplashScreen")
public class SplashActivity extends androidx.activity.ComponentActivity {

    private static final long SPLASH_DURATION = 1650;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        DynamicColors.applyToActivityIfAvailable(this);
        super.onCreate(savedInstanceState);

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

        TextView wordmark = findViewById(R.id.splash_wordmark);
        if (wordmark != null) {
            wordmark.post(() -> {
                float width = wordmark.getPaint().measureText(wordmark.getText().toString());
                if (width > 0f) {
                    wordmark.getPaint().setShader(new LinearGradient(
                            0f, 0f, width, 0f,
                            new int[] {
                                    Color.rgb(65, 220, 255),
                                    Color.rgb(130, 105, 255),
                                    Color.rgb(255, 92, 190),
                                    Color.rgb(255, 178, 82)
                            },
                            null,
                            Shader.TileMode.CLAMP));
                    wordmark.invalidate();
                }
            });

            AlphaAnimation pulse = new AlphaAnimation(0.28f, 1.0f);
            pulse.setDuration(1150);
            pulse.setRepeatCount(Animation.INFINITE);
            pulse.setRepeatMode(Animation.REVERSE);
            pulse.setStartOffset(300);
            pulse.setInterpolator(new AccelerateDecelerateInterpolator());
            wordmark.startAnimation(pulse);
        }

        new Handler(Looper.getMainLooper()).postDelayed(this::openMainActivity, SPLASH_DURATION);
    }

    private void openMainActivity() {
        startActivity(new Intent(SplashActivity.this, MainActivity.class));
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
        finish();
    }

    private void setupFullScreen() {
        // Android 15/16 enforces edge-to-edge for target-SDK 35+ apps. Explicitly
        // mark this short-lived launch activity fullscreen as well, so the splash
        // content is laid out from the physical top edge instead of leaving a
        // status-bar-sized strip above the gradient.
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        WindowInsetsControllerCompat controller =
                WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        controller.hide(WindowInsetsCompat.Type.systemBars());
        controller.setSystemBarsBehavior(
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
    }
}
