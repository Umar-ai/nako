package com.umar.nako.ui;

import android.animation.ValueAnimator;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityOptionsCompat;
import androidx.core.splashscreen.SplashScreen;
import androidx.core.view.WindowCompat;

import com.umar.nako.data.SessionManager;
import com.umar.nako.databinding.ActivitySplashBinding;

/**
 * Launcher screen. The system splash (Android 12+ SplashScreen API) shows the orb core, then this
 * in-app splash takes over with the pulsing orb and the letter-by-letter NAKO wordmark.
 * After about 2.2 seconds it routes to Home (logged in) or Login (logged out).
 * <p>
 * Startup notes: the animation starts in onStart(), before the first frame, with no lead-in delay.
 * Do NOT add SplashScreen.setOnExitAnimationListener(): it makes the system wait for the app to
 * take over the splash view and adds a visible delay on Android 12+.
 * All animation runs through animators; no work blocks the UI thread.
 */
public class SplashActivity extends AppCompatActivity {

    // Timeline in milliseconds. Letters start immediately.
    private static final long LETTERS_START_MS = 0L;
    private static final long LETTER_STAGGER_MS = 200L;
    private static final long LETTER_DURATION_MS = 500L;
    private static final long EXIT_START_MS = 1800L;
    private static final long EXIT_DURATION_MS = 350L;
    private static final long TOTAL_MS = 2150L;
    private static final long REDUCED_MOTION_TOTAL_MS = 800L;

    private static final float LETTER_RISE_DP = 14f;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable navigateRunnable = this::navigateNext;

    private ActivitySplashBinding binding;
    private View[] letters;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        // Must run before super.onCreate(): hands off from the launch theme to Theme.NAKO.
        SplashScreen.installSplashScreen(this);
        super.onCreate(savedInstanceState);
        WindowCompat.enableEdgeToEdge(getWindow());

        binding = ActivitySplashBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        letters = new View[]{binding.letterN, binding.letterA, binding.letterK, binding.letterO};
    }

    @Override
    protected void onStart() {
        super.onStart();
        startSequence();
    }

    @Override
    protected void onStop() {
        // Never navigate while in the background (background activity starts are blocked).
        cancelSequence();
        super.onStop();
    }

    private void startSequence() {
        boolean animate = ValueAnimator.areAnimatorsEnabled();
        float rise = LETTER_RISE_DP * getResources().getDisplayMetrics().density;

        binding.getRoot().setAlpha(1f);
        binding.orb.start();

        for (int i = 0; i < letters.length; i++) {
            View letter = letters[i];
            if (animate) {
                letter.setAlpha(0f);
                letter.setTranslationY(rise);
                letter.animate()
                        .alpha(1f)
                        .translationY(0f)
                        .setStartDelay(LETTERS_START_MS + i * LETTER_STAGGER_MS)
                        .setDuration(LETTER_DURATION_MS)
                        .setInterpolator(new DecelerateInterpolator())
                        .start();
            } else {
                // Animations disabled in system settings: show the final state right away.
                letter.setAlpha(1f);
                letter.setTranslationY(0f);
            }
        }

        if (animate) {
            binding.getRoot().animate()
                    .alpha(0f)
                    .setStartDelay(EXIT_START_MS)
                    .setDuration(EXIT_DURATION_MS)
                    .setInterpolator(new AccelerateInterpolator())
                    .start();
            handler.postDelayed(navigateRunnable, TOTAL_MS);
        } else {
            handler.postDelayed(navigateRunnable, REDUCED_MOTION_TOTAL_MS);
        }
    }

    private void cancelSequence() {
        handler.removeCallbacks(navigateRunnable);
        binding.getRoot().animate().cancel();
        for (View letter : letters) {
            letter.animate().cancel();
        }
        binding.orb.stop();
    }

    private void navigateNext() {
        if (isFinishing()) {
            return;
        }
        Class<?> target = SessionManager.isLoggedIn() ? HomeActivity.class : LoginActivity.class;
        ActivityOptionsCompat options = ActivityOptionsCompat.makeCustomAnimation(
                this, android.R.anim.fade_in, android.R.anim.fade_out);
        startActivity(new Intent(this, target), options.toBundle());
        finish();
    }
}
