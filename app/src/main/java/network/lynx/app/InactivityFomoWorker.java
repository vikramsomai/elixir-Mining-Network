package network.lynx.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import com.google.android.gms.tasks.Tasks;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.FirebaseDatabase;

import java.util.concurrent.TimeUnit;

/**
 * InactivityFomoWorker — Periodic local fallback for session + streak reminders.
 *
 * Runs every 1 hour (WorkManager minimum is 15 min) and checks local conditions:
 * 1. Session ended but not restarted → Session Ready nudge
 * 2. Streak due for check-in → Streak Rescue nudge
 *
 * This complements FCM (server-driven) by guaranteeing delivery even when push
 * is unreliable on some OEMs. Uses unique periodic work (REPLACE policy) so
 * only one instance is ever pending — no duplicate notifications stack.
 *
 * Strategy:
 * - PRIMARY: FCM data messages (Cloud Function triggered)
 * - SECONDARY: WorkManager periodic checks (this worker)
 */
public class InactivityFomoWorker extends Worker {
    private static final String TAG = "InactivityFomoWorker";
    private static final String UNIQUE_WORK_NAME = "lynx_inactivity_fomo";
    private static final String PREFS_NAME = "inactivity_fomo_prefs";
    private static final String KEY_LAST_SESSION_NUDGE_AT = "last_session_ready_nudge_at";
    private static final String KEY_LAST_STREAK_SPIN_NUDGE_AT = "last_streak_spin_fomo_at";
    // Policy-safe daily cap: each distinct nudge fires at most once per 24h, even though this
    // worker's own check runs hourly — without this, a condition that stays true (e.g. a
    // finished session the user hasn't restarted) would re-fire every single hourly tick.
    private static final long NUDGE_COOLDOWN_MS = 24L * 60L * 60L * 1000L;

    public InactivityFomoWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    @NonNull
    @Override
    public Result doWork() {
        try {
            FirebaseUser fUser = FirebaseAuth.getInstance().getCurrentUser();
            if (fUser == null) {
                Log.d(TAG, "No user logged in, skipping checks");
                return Result.success();
            }

            Log.d(TAG, "Running inactivity FOMO checks...");

            // Only the 6 fields used: this runs hourly on every device, and reading
            // users/{uid} itself downloaded the user's whole record (ledger and history too).
            UserFields snapshot = Tasks.await(
                    UserFields.fetch(fUser.getUid(), "isSessionActive", "sessionEndAt",
                            "sessionEffectiveRate", "streakCount", "lastStreakClaimAt", "lastActiveAt"),
                    10, TimeUnit.SECONDS);
            if (snapshot == null || !snapshot.exists()) {
                return Result.success();
            }

            Context appCtx = getApplicationContext();
            NotificationHelper helper = NotificationHelper.getInstance(appCtx);
            SharedPreferences prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);

            long now = AntiCheatValidator.getInstance(appCtx).getServerTime();
            boolean isSessionActive = snapshot.getBoolean("isSessionActive", false);
            long sessionEndAt = snapshot.getLong("sessionEndAt", 0L);
            double sessionEffectiveRate = snapshot.getDouble("sessionEffectiveRate", 0.0);
            int streakCount = (int) snapshot.getLong("streakCount", 0L);
            long lastStreakClaimAt = snapshot.getLong("lastStreakClaimAt", 0L);
            long lastActiveAt = snapshot.getLong("lastActiveAt", 0L);

            // 1. Session Expiry / Ready Alert — capped to once per 24h
            long lastSessionNudgeAt = prefs.getLong(KEY_LAST_SESSION_NUDGE_AT, 0L);
            if (sessionEndAt > 0 && now >= sessionEndAt
                    && (now - lastSessionNudgeAt) >= NUDGE_COOLDOWN_MS) {
                if (isSessionActive) {
                    double estimatedEarned = Math.max(0.0, Math.min(sessionEffectiveRate * 24.0, 500.0));
                    helper.showMiningComplete(estimatedEarned);
                } else {
                    helper.showSessionReadyNudge();
                }
                prefs.edit().putLong(KEY_LAST_SESSION_NUDGE_AT, now).apply();
                Log.d(TAG, "Session ready/complete nudge triggered (local fallback)");
            }

            // 2. Daily Streak Rescue Reminder — 20h cooldown elapsed since lastStreakClaimAt
            long lastStreakSpinNudgeAt = prefs.getLong(KEY_LAST_STREAK_SPIN_NUDGE_AT, 0L);
            if (streakCount > 0 && lastStreakClaimAt > 0
                    && (now - lastStreakClaimAt) >= DailyStreakManager.COOLDOWN_MS
                    && (now - lastStreakSpinNudgeAt) >= NUDGE_COOLDOWN_MS) {
                helper.showStreakRescue(streakCount);
                prefs.edit().putLong(KEY_LAST_STREAK_SPIN_NUDGE_AT, now).apply();
                Log.d(TAG, "Streak rescue nudge triggered (local fallback)");
            }

            // 3. Tiered Inactivity FOMO Nudge (24h / 48h / 72h)
            if (lastActiveAt > 0 && (now - lastActiveAt) >= NUDGE_COOLDOWN_MS) {
                int inactiveHours = (int) ((now - lastActiveAt) / (60L * 60L * 1000L));
                // Bucket into the 24/48/72 tiers showInactivityFomoNudge() supports. Passing the
                // raw hour count produced a new cooldown key ("inactivity_fomo_25", "_26", ...)
                // every hourly run, bypassing the per-tier 24h cooldown.
                int tier = inactiveHours >= 72 ? 72 : inactiveHours >= 48 ? 48 : 24;
                helper.showInactivityFomoNudge(tier);
                Log.d(TAG, "Inactivity FOMO nudge triggered (" + inactiveHours + "h)");
            }

            return Result.success();
        } catch (Exception e) {
            Log.e(TAG, "Inactivity FOMO check failed", e);
            return Result.retry();
        }
    }

    // ═══════════ SCHEDULING ═══════════

    /**
     * Schedule the periodic inactivity FOMO check.
     * Call from LynxApplication.scheduleBackgroundWorkers().
     */
    public static void schedule(Context context) {
        Constraints constraints = new Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build();

        PeriodicWorkRequest workRequest = new PeriodicWorkRequest.Builder(
                InactivityFomoWorker.class, 1, TimeUnit.HOURS)
                .setConstraints(constraints)
                .setInitialDelay(15, TimeUnit.MINUTES)
                .build();

        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE, // UPDATE so changed specs from app updates take effect
                workRequest);

        Log.d(TAG, "Inactivity FOMO worker scheduled (1h interval)");
    }

    /**
     * Cancel the periodic check (e.g. on logout).
     */
    public static void cancel(Context context) {
        WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_WORK_NAME);
        Log.d(TAG, "Inactivity FOMO worker cancelled");
    }
}
