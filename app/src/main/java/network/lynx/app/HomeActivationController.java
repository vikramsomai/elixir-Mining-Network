package network.lynx.app;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.Window;
import android.widget.EditText;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.button.MaterialButton;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.database.FirebaseDatabase;

import java.util.Locale;

/**
 * Encapsulates all First-60-Second activation logic (Phase 1) so HomeFragment
 * stays lean. UI side-effects are delegated to {@link Host}; the pure decision
 * logic lives in {@link #plan(ActivationInput)} and is unit-testable without
 * Android or Firebase.
 *
 * LYX is an in-app loyalty / progression points balance (no cash value).
 */
public final class HomeActivationController {

    private static final String PREFS = "home_prefs";
    private static final String KEY_FIRST_SESSION_CELEBRATED = "first_session_celebrated";
    private static final String KEY_ONBOARDING_COMPLETE = "home_onboarding_complete";
    private static final String KEY_DAY1_STREAK_AUTO_CLAIMED = "day1_streak_auto_claimed";

    /** UI side-effects the host (HomeFragment) provides. */
    public interface Host {
        @Nullable Activity activity();

        void startFirstSession();

        /** Animate the balance from {@code fromBalance} by {@code earned} and show the celebration banner. */
        void playBalanceCelebration(double fromBalance, double earned);

        /** True when this is the user's very first session (no prior completed session). */
        boolean isFirstSession();
    }

    /** Immutable inputs to the pure decision function. */
    public static final class ActivationInput {
        public final boolean onboardingCompleted;
        public final boolean firstSessionCelebrated;
        public final boolean day1StreakClaimed;
        public final boolean oneTapEnabled;
        public final boolean day1AutoEnabled;
        public final boolean celebrationEnabled;

        public ActivationInput(boolean onboardingCompleted, boolean firstSessionCelebrated,
                               boolean day1StreakClaimed, boolean oneTapEnabled,
                               boolean day1AutoEnabled, boolean celebrationEnabled) {
            this.onboardingCompleted = onboardingCompleted;
            this.firstSessionCelebrated = firstSessionCelebrated;
            this.day1StreakClaimed = day1StreakClaimed;
            this.oneTapEnabled = oneTapEnabled;
            this.day1AutoEnabled = day1AutoEnabled;
            this.celebrationEnabled = celebrationEnabled;
        }
    }

    /** Pure decision result. */
    public static final class Plan {
        public final boolean showOnboarding;
        public final boolean autoDay1Streak;
        public final boolean celebrateFirstSession;

        public Plan(boolean showOnboarding, boolean autoDay1Streak, boolean celebrateFirstSession) {
            this.showOnboarding = showOnboarding;
            this.autoDay1Streak = autoDay1Streak;
            this.celebrateFirstSession = celebrateFirstSession;
        }
    }

    /**
     * Pure, side-effect-free decision. Unit-tested in HomeActivationControllerTest.
     */
    public static Plan plan(ActivationInput in) {
        boolean showOnboarding = !in.onboardingCompleted && in.oneTapEnabled;
        boolean autoDay1Streak = in.day1AutoEnabled && !in.day1StreakClaimed;
        boolean celebrateFirstSession = in.celebrationEnabled && !in.firstSessionCelebrated;
        return new Plan(showOnboarding, autoDay1Streak, celebrateFirstSession);
    }

    private final Context context;
    private final Host host;
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean onboardingShownThisSession = false;

    public HomeActivationController(@NonNull Context context, @NonNull Host host) {
        this.context = context.getApplicationContext();
        this.host = host;
    }

    /** Entry point invoked once the home screen is ready. */
    public void onHomeReady() {
        FirebaseUser fb = FirebaseAuth.getInstance().getCurrentUser();
        if (fb == null) return;
        RemoteConfigManager rc = RemoteConfigManager.getInstance(context);
        Plan p = plan(new ActivationInput(
                isOnboardingCompleted(),
                isFirstSessionCelebrated(),
                isDay1StreakClaimed(),
                rc.isOneTapOnboardingEnabled(),
                rc.isDay1AutoStreakEnabled(),
                rc.isFirstSessionCelebrationEnabled()));

        if (p.showOnboarding && !onboardingShownThisSession) {
            onboardingShownThisSession = true;
            showOnboardingDialog();
        }
        // autoDay1Streak + celebrate are applied on first session claim (see onFirstSessionClaimed).
    }

    /** Called from the session-claim success path with the amount just credited. */
    public void onFirstSessionClaimed(double earned) {
        FirebaseUser fb = FirebaseAuth.getInstance().getCurrentUser();
        if (fb == null) return;
        RemoteConfigManager rc = RemoteConfigManager.getInstance(context);
        Plan p = plan(new ActivationInput(
                isOnboardingCompleted(),
                isFirstSessionCelebrated(),
                isDay1StreakClaimed(),
                rc.isOneTapOnboardingEnabled(),
                rc.isDay1AutoStreakEnabled(),
                rc.isFirstSessionCelebrationEnabled()));

        if (p.autoDay1Streak && host.isFirstSession()) {
            autoGrantDay1Streak();
        }
        if (p.celebrateFirstSession && host.isFirstSession()) {
            markFirstSessionCelebrated();
            AnalyticsManager.getInstance(context).logFirstSessionCelebrated(earned);
            double from = Math.max(0.0, UserRepository.getInstance().getCurrentUser().balance - earned);
            main.post(() -> host.playBalanceCelebration(from, earned));
        }
    }

    // ---- Day-1 auto streak (no rewarded ad gate) ----

    private void autoGrantDay1Streak() {
        try {
            // Mark attempted immediately (before the async result lands) - the claim itself is
            // idempotent/cooldown-protected server-side regardless, but this stops onHomeReady()
            // and onFirstSessionClaimed() from both firing the Callable for the same first session.
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putBoolean(KEY_DAY1_STREAK_AUTO_CLAIMED, true).apply();
            DailyStreakManager.getInstance().claim(context, new DailyStreakManager.ClaimCallback() {
                @Override
                public void onClaimed(double reward, int newStreak, double nextReward, long nextClaimAt, long expiresAt) {
                    AnalyticsManager.getInstance(context).logStreakAutoClaimD1();
                }

                @Override
                public void onCooldown(int currentStreak, double nextReward, long nextClaimAt) {
                    // Already claimed - non-fatal, no user-facing noise.
                }

                @Override
                public void onError(String reason) {
                    // Offline or not signed in yet - non-fatal, no user-facing noise.
                }

                @Override
                public void onNeedSession(int currentStreak, double reward) {
                    // No session yet: allow the auto-claim to run again once one has started.
                    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                            .edit().putBoolean(KEY_DAY1_STREAK_AUTO_CLAIMED, false).apply();
                }
            });
        } catch (Exception e) {
            com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance().recordException(e);
        }
    }

    // ---- One-tap onboarding dialog ----

    private void showOnboardingDialog() {
        Activity activity = host.activity();
        if (activity == null || activity.isFinishing()) return;
        final Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        View view = LayoutInflater.from(activity).inflate(R.layout.home_onboarding_dialog, null);
        dialog.setContentView(view);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
            window.setWindowAnimations(R.style.WelcomeDialogAnimation);

            // 90% of screen width, capped at 400dp - matches the redesign's dialog-sizing spec.
            int screenWidth = activity.getResources().getDisplayMetrics().widthPixels;
            int maxWidthPx = (int) (400 * activity.getResources().getDisplayMetrics().density);
            int widthPx = Math.min((int) (screenWidth * 0.9f), maxWidthPx);
            window.setLayout(widthPx, android.view.WindowManager.LayoutParams.WRAP_CONTENT);
        }

        final EditText username = view.findViewById(R.id.onboardingUsername);
        MaterialButton start = view.findViewById(R.id.onboardingStartButton);
        String existing = UserRepository.getInstance().getCurrentUser().username;
        if (!TextUtils.isEmpty(existing)) username.setText(existing);

        start.setOnClickListener(v -> {
            String name = username.getText() != null ? username.getText().toString().trim() : "";
            completeOnboarding(name);
            DialogUtils.dismissSafe(dialog);
            host.startFirstSession();
        });
        DialogUtils.showSafe(dialog);
    }

    private void completeOnboarding(String username) {
        try {
            android.content.SharedPreferences prefs =
                    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            prefs.edit().putBoolean(KEY_ONBOARDING_COMPLETE, true).apply();

            FirebaseUser fb = FirebaseAuth.getInstance().getCurrentUser();
            if (fb != null) {
                com.google.firebase.database.DatabaseReference uRef = FirebaseDatabase.getInstance()
                        .getReference("users").child(fb.getUid());
                if (!TextUtils.isEmpty(username)) {
                    uRef.child("username").setValue(username);
                    UserRepository.getInstance().getCurrentUser().username = username;
                }
                uRef.child("onboardingCompleted").setValue(true);
            }
            AnalyticsManager.getInstance(context).logOnboardingComplete();
        } catch (Exception e) {
            com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance().recordException(e);
        }
    }

    // ---- state readers ----

    private boolean isOnboardingCompleted() {
        try {
            android.content.SharedPreferences prefs =
                    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            return prefs.getBoolean(KEY_ONBOARDING_COMPLETE, false);
        } catch (Exception e) {
            return false;
        }
    }

    private boolean isFirstSessionCelebrated() {
        try {
            android.content.SharedPreferences prefs =
                    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            return prefs.getBoolean(KEY_FIRST_SESSION_CELEBRATED, false);
        } catch (Exception e) {
            return false;
        }
    }

    private void markFirstSessionCelebrated() {
        try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putBoolean(KEY_FIRST_SESSION_CELEBRATED, true).apply();
        } catch (Exception ignored) {
        }
    }

    private boolean isDay1StreakClaimed() {
        try {
            return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getBoolean(KEY_DAY1_STREAK_AUTO_CLAIMED, false);
        } catch (Exception e) {
            return false;
        }
    }
}