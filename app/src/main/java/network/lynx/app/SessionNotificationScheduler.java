package network.lynx.app;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.work.ExistingWorkPolicy;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import java.util.concurrent.TimeUnit;

/**
 * SessionNotificationScheduler — Schedules the session-end notification using WorkManager
 * (OneTimeWorkRequest) instead of AlarmManager.
 *
 * Responsibilities:
 * 1. Schedule a session-end notification 24h after a 24h cloud session starts
 * 2. Cancel that notification if the session is claimed/reset before it fires
 *
 * (The old streak-rescue half of this class was a dead, superseded duplicate of
 * SmartReminderScheduler.scheduleStreakExpiryWarning() — which is the real, live streak
 * reminder, already wired into HomeFragment.claimStreak()'s success path. Removed rather
 * than revived, to avoid firing two separate reminders for the same event.)
 */
public class SessionNotificationScheduler {
    private static final String TAG = "SessionNotifScheduler";
    private static final String PREFS_NAME = "session_notif_scheduler";

    // Work names
    private static final String WORK_SESSION_END = "session_end_work";

    // 24 hours in milliseconds — package-visible so SessionNotificationSchedulerTest can
    // assert against it directly (guards against a wrong duration constant regression).
    static final long SESSION_DURATION_MS = 24L * 60L * 60L * 1000L;

    // ═══════════ WORKER ═══════════

    public static class SessionEndWorker extends Worker {
        public SessionEndWorker(@NonNull Context context, @NonNull WorkerParameters params) {
            super(context, params);
        }

        @NonNull
        @Override
        public Result doWork() {
            Log.d(TAG, "SessionEndWorker executing — re-verifying live session state before notifying");
            try { LynxWidgetProvider.updateAll(getApplicationContext()); } catch (Exception ignored) {}
            try {
                // This delay was armed once, 24h ago, at session start - cancelSessionEnd() is
                // supposed to cancel it if the session is claimed/reset early, but if that ever
                // gets missed (or the work survives a race with it), this would otherwise fire
                // an unconditional "session complete" notification for a session that's no
                // longer active. Re-check the live server state before notifying instead of
                // trusting the delay alone.
                com.google.firebase.auth.FirebaseUser fbUser =
                        com.google.firebase.auth.FirebaseAuth.getInstance().getCurrentUser();
                if (fbUser == null) return Result.success();

                com.google.firebase.database.DataSnapshot snapshot = com.google.android.gms.tasks.Tasks.await(
                        com.google.firebase.database.FirebaseDatabase.getInstance()
                                .getReference("users").child(fbUser.getUid()).get(),
                        10, TimeUnit.SECONDS);
                boolean isSessionActive = UserDataSanitizer.getBooleanSafe(snapshot, "isSessionActive", false);
                if (!isSessionActive) {
                    Log.d(TAG, "Session already claimed/reset - suppressing stale notification");
                    return Result.success();
                }

                double sessionEffectiveRate = UserDataSanitizer.getDoubleSafe(snapshot, "sessionEffectiveRate", 0.0);
                double estimatedEarned = Math.max(0.0, Math.min(sessionEffectiveRate * 24.0, 500.0));
                NotificationHelper helper = NotificationHelper.getInstance(getApplicationContext());
                helper.showSessionComplete(estimatedEarned);

                // Credit the finished session now, even if the app is closed. Idempotent:
                // guarded by the lastSettledSessionStartTime transaction, so the app's own
                // settlement on next open becomes a no-op.
                // Wait (bounded) for the credit to land: returning immediately lets the OS kill
                // this background process between the settle transaction committing and the
                // wallet credit being queued, which would mark the session paid with no coins.
                try {
                    final java.util.concurrent.CountDownLatch settled = new java.util.concurrent.CountDownLatch(1);
                    UserRepository.getInstance().settleExpiredSessionIfDue(getApplicationContext(),
                            (start, credited) -> settled.countDown());
                    settled.await(20, TimeUnit.SECONDS);
                } catch (Exception settleError) {
                    Log.w(TAG, "Background session settlement failed; will settle on next app open", settleError);
                }
            } catch (Exception e) {
                // Typically a Tasks.await timeout because the device had no network the moment
                // the delay elapsed. Swallowing it meant the session-complete notification was
                // silently lost; retry (with backoff) a few times instead.
                Log.e(TAG, "SessionEndWorker failed", e);
                if (getRunAttemptCount() < 5) return Result.retry();
            }
            return Result.success();
        }
    }

    // ═══════════ SCHEDULING ═══════════

    /**
     * Schedule a session-end notification 24h from now.
     * Call when the user taps "Start 24h Cloud Session".
     */
    public static void scheduleSessionEnd(Context context) {
        if (context == null) return;
        Log.d(TAG, "Scheduling session-end notification in 24h");

        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(SessionEndWorker.class)
                .setInitialDelay(SESSION_DURATION_MS, TimeUnit.MILLISECONDS)
                .build();

        WorkManager.getInstance(context)
                .enqueueUniqueWork(WORK_SESSION_END, ExistingWorkPolicy.REPLACE, request);

        // Record session start time for streak tracking
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putLong("session_started_at", System.currentTimeMillis())
                .apply();
    }

    /**
     * Schedule the session-end notification for an absolute server end time, using the
     * remaining time as the delay. No-op if the end time has already passed (the hourly
     * BackgroundNotificationWorker covers finished-but-unclaimed sessions).
     */
    public static void scheduleSessionEndAt(Context context, long sessionEndAtServerMillis) {
        if (context == null || sessionEndAtServerMillis <= 0) return;
        long serverNow = AntiCheatValidator.getInstance(context.getApplicationContext()).getServerTime();
        long remaining = sessionEndAtServerMillis - serverNow;
        if (remaining <= 0) return;
        if (remaining > SESSION_DURATION_MS + 60L * 60L * 1000L) remaining = SESSION_DURATION_MS;

        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(SessionEndWorker.class)
                .setInitialDelay(remaining, TimeUnit.MILLISECONDS)
                .build();
        WorkManager.getInstance(context)
                .enqueueUniqueWork(WORK_SESSION_END, ExistingWorkPolicy.REPLACE, request);
        Log.d(TAG, "Session-end notification (re)scheduled in " + (remaining / 60000L) + " min");
    }

    /**
     * Re-arm the session-end notification from the live server session state. Call on app
     * open and after boot: the one-shot work armed at session start can be lost (app
     * force-stopped, data cleared, scheduled from an older build, OEM task killers), and
     * without this the session-complete notification would then never arrive. Never cancels
     * anything, so it can't race with a session that is being started right now.
     */
    public static void syncWithServer(Context context) {
        if (context == null) return;
        final Context appCtx = context.getApplicationContext();
        try {
            com.google.firebase.auth.FirebaseUser fbUser =
                    com.google.firebase.auth.FirebaseAuth.getInstance().getCurrentUser();
            if (fbUser == null) return;
            com.google.firebase.database.FirebaseDatabase.getInstance()
                    .getReference("users").child(fbUser.getUid()).get()
                    .addOnSuccessListener(snapshot -> {
                        try {
                            if (!UserDataSanitizer.getBooleanSafe(snapshot, "isSessionActive", false)) return;
                            long endAt = UserDataSanitizer.getLongSafe(snapshot, "sessionEndAt", 0L);
                            if (endAt <= 0) {
                                long startAt = UserDataSanitizer.getLongSafe(snapshot, "sessionStartAt", 0L);
                                if (startAt > 0) endAt = startAt + SESSION_DURATION_MS;
                            }
                            scheduleSessionEndAt(appCtx, endAt);
                        } catch (Exception e) {
                            Log.e(TAG, "syncWithServer failed", e);
                        }
                    })
                    .addOnFailureListener(e -> Log.w(TAG, "syncWithServer read failed: " + e.getMessage()));
        } catch (Exception e) {
            Log.e(TAG, "syncWithServer error", e);
        }
    }

    /**
     * Cancel any pending session-end work (e.g. on logout or manual session end).
     */
    public static void cancelSessionEnd(Context context) {
        if (context == null) return;
        WorkManager.getInstance(context).cancelUniqueWork(WORK_SESSION_END);
    }
}
