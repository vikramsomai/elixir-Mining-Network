package network.lynx.app;

import android.animation.ObjectAnimator;
import android.content.Intent;
import android.content.res.Configuration;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.animation.PathInterpolator;

import androidx.activity.EdgeToEdge;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.splashscreen.SplashScreen;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.google.firebase.auth.FirebaseAuth;

/**
 * SplashActivity — calm, Swiss-minimalist launch screen for Lynx Network 2.0.
 *
 * Startup flow:
 *  1. UMP consent is requested (non-blocking, GDPR/EEA compliance).
 *  2. A fixed timeout guarantees navigation always proceeds even if consent/auth
 *     hangs on a slow network.
 *  3. Routes to MainActivity (signed in) or LoginActivity (signed out), then
 *     finishes so the Back button never returns to the splash.
 *
 * No App Open ad is shown on the splash screen. No banned words in any copy.
 */
public class SplashActivity extends AppCompatActivity {

    private static final int SPLASH_TIMEOUT_MS = 750;
    private final java.util.concurrent.atomic.AtomicBoolean navigated = new java.util.concurrent.atomic.AtomicBoolean(false);
    private Handler timeoutHandler;
    private Runnable timeoutRunnable;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        // Must be called before super.onCreate(): hands the OS-level SplashScreen
        // (icon + brand surface, painted instantly at process start) off to our
        // SplashTheme content below with a short fade instead of the default slide-up.
        // Guarded: installSplashScreen() has been observed to NPE on some OEM ROMs
        // when the window/theme isn't in the state it expects, and it must not take
        // onCreate down with it.
        SplashScreen splashScreen = null;
        try {
            splashScreen = SplashScreen.installSplashScreen(this);
        } catch (Throwable ignored) {}
        super.onCreate(savedInstanceState);

        if (splashScreen != null) {
            try {
                splashScreen.setOnExitAnimationListener(provider -> {
                    ObjectAnimator fade = ObjectAnimator.ofFloat(
                            provider.getView(), View.ALPHA, 1f, 0f);
                    fade.setDuration(220);
                    fade.setInterpolator(new PathInterpolator(0.4f, 0f, 0.2f, 1f));
                    fade.addListener(new android.animation.AnimatorListenerAdapter() {
                        @Override
                        public void onAnimationEnd(android.animation.Animator animation) {
                            provider.remove();
                        }
                    });
                    fade.start();
                });
            } catch (Throwable ignored) {}
        }

        try {
            EdgeToEdge.enable(this);
        } catch (Throwable ignored) {}

        try {
            setContentView(R.layout.activity_splash);
        } catch (Throwable t) {
            // Inflation failed outright — don't strand the user on a broken splash,
            // route them onward immediately.
            proceedAfterConsent();
            return;
        }

        // Edge-to-edge: only the bottom caption needs to clear the navigation bar. The root
        // is NOT padded: status-bar padding pushed the centred logo ~40px below where the
        // system splash drew it, so the logo visibly jumped at hand-off.
        View splashRoot = findViewById(R.id.splashRoot);
        View splashBottom = findViewById(R.id.splashBottomGroup);
        if (splashRoot != null && splashBottom != null) {
            try {
                final int baseBottom = splashBottom.getPaddingBottom();
                ViewCompat.setOnApplyWindowInsetsListener(splashRoot, (v, insets) -> {
                    Insets nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars());
                    splashBottom.setPadding(splashBottom.getPaddingLeft(), splashBottom.getPaddingTop(),
                            splashBottom.getPaddingRight(), baseBottom + nav.bottom);
                    return insets;
                });
            } catch (Throwable ignored) {}
        }

        try {
            enforceStatusBarIconPolarity();
        } catch (Throwable ignored) {}

        try {
            playEntranceAnimation();
        } catch (Throwable ignored) {}

        try {
            initializeAndRoute();
        } catch (Throwable t) {
            // Absolute fallback: if consent/routing setup throws, still navigate so the
            // user is never stranded on the splash (and onCreate never crashes).
            proceedAfterConsent();
        }
    }

    /**
     * Calm, brief entrance for the brand block once SplashTheme content takes over
     * from the OS splash — a gentle scale + fade rather than anything bouncy, kept
     * under 350ms so it reads as instant rather than a loading step.
     */
    private void playEntranceAnimation() {
        View centerGroup = findViewById(R.id.splashCenterGroup);
        View bottomGroup = findViewById(R.id.splashBottomGroup);
        PathInterpolator easeOut = new PathInterpolator(0.2f, 0f, 0f, 1f);

        if (centerGroup != null) {
            centerGroup.setAlpha(0f);
            centerGroup.setScaleX(0.96f);
            centerGroup.setScaleY(0.96f);
            centerGroup.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(320)
                    .setInterpolator(easeOut)
                    .start();
        }
        if (bottomGroup != null) {
            bottomGroup.setAlpha(0f);
            bottomGroup.animate()
                    .alpha(1f)
                    .setStartDelay(120)
                    .setDuration(280)
                    .setInterpolator(easeOut)
                    .start();
        }
    }

    /**
     * Enforce light/dark status bar icons based on current night mode so icons
     * always contrast against the (transparent) status bar background.
     */
    private void enforceStatusBarIconPolarity() {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) {
            return;
        }
        if (getWindow() == null || getWindow().getDecorView() == null) {
            return;
        }
        WindowInsetsControllerCompat controller =
                ViewCompat.getWindowInsetsController(getWindow().getDecorView());
        if (controller == null) {
            return;
        }
        boolean isNightMode =
                (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                        == Configuration.UI_MODE_NIGHT_YES;
        controller.setAppearanceLightStatusBars(!isNightMode);
    }

    /**
     * Kick off UMP consent initialization with a timeout fallback so navigation
     * always proceeds, even on slow networks or if the consent flow never resolves.
     */
    private void initializeAndRoute() {
        // Defer UMP SharedPreferences/IPC until after first frame so low-RAM devices never
        // stall onCreate() during cold launch; the 750ms timeout guarantees navigation proceeds.
        View decor = getWindow() != null ? getWindow().getDecorView() : null;
        if (decor != null) {
            decor.post(() -> {
                if (isFinishing() || isDestroyed() || navigated.get()) return;
                try {
                    UmpConsentManager.requestConsentAndInitializeAds(this, this::proceedAfterConsent);
                } catch (Throwable ignored) {
                    proceedAfterConsent();
                }
            });
        }

        timeoutHandler = new Handler(Looper.getMainLooper());
        timeoutRunnable = () -> {
            if (!navigated.get()) {
                proceedAfterConsent();
            }
        };
        timeoutHandler.postDelayed(timeoutRunnable, SPLASH_TIMEOUT_MS);
    }

    /**
     * Single navigation decision point. Guarded by {@link #navigated} so the
     * timeout callback and the UMP callback cannot both launch an activity.
     */
    private void proceedAfterConsent() {
        if (!navigated.compareAndSet(false, true)) {
            return;
        }

        if (timeoutHandler != null && timeoutRunnable != null) {
            timeoutHandler.removeCallbacks(timeoutRunnable);
        }

        if (isFinishing() || isDestroyed()) {
            return;
        }

        final boolean loggedIn =
                SessionManager.getInstance(this).isLoggedIn()
                        && FirebaseAuth.getInstance().getCurrentUser() != null;

        final Intent intent =
                new Intent(this, loggedIn ? MainActivity.class : LoginActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(intent);
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
        finish();
    }

    @Override
    protected void onDestroy() {
        if (timeoutHandler != null && timeoutRunnable != null) {
            timeoutHandler.removeCallbacks(timeoutRunnable);
        }
        super.onDestroy();
    }
}
