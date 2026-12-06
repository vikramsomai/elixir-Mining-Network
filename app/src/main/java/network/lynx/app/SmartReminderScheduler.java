package network.lynx.app;

import android.Manifest;
import android.app.Activity;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.core.app.ActivityCompat;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import androidx.work.Data;
import androidx.work.ExistingWorkPolicy;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import java.util.Calendar;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * SmartReminderScheduler — State-Aware Local Notification System for Lynx Network 2.0.
 *
 * Capabilities:
 *  1. WorkManager-backed scheduling with cancel/reschedule on activity.
 *  2. Android 13+ POST_NOTIFICATIONS permission requested ONLY after the user starts
 *     their first 24h session (never on cold launch).
 *  3. Distinct NotificationChannels:
 *     - session_alerts (High priority)
 *     - streak_reminders (Default priority)
 *     - squad_updates (Default priority)
 *  4. Session Complete Alert: fired at sessionEndTime.
 *  5. Streak Expiry Warning: scheduled 3 hours before streak reset deadline.
 *  6. Smart Quiet Hours (22:00–08:00 local time deferred to 08:30).
 *  7. Frequency Cap: at most 2 reminders per 24 hours.
 *  8. Auto-Backoff: after 3 ignored cycles, stops daily alerts and schedules a single
 *     Day-7 win-back reminder.
 */
public class SmartReminderScheduler {
    private static final String TAG = "SmartReminderScheduler";
    private static final String PREFS_NAME = "smart_reminder_prefs";

    public static final String CHANNEL_STREAK_REMINDERS = "streak_reminders";
    public static final String CHANNEL_SQUAD_UPDATES = "squad_updates";

    public static final String UNIQUE_WORK_STREAK = "work_streak_expiry";
    public static final String UNIQUE_WORK_WINBACK = "work_streak_winback";

    public static final int NOTIF_ID_STREAK = 4002;
    public static final int NOTIF_ID_WINBACK = 4003;

    private static final String KEY_NOTIF_TS_1 = "notif_ts_1";
    private static final String KEY_NOTIF_TS_2 = "notif_ts_2";
    private static final String KEY_IGNORED_CYCLES = "ignored_cycles";
    private static final String KEY_PERMISSION_REQUESTED = "permission_requested_after_session";

    public static final int REQ_CODE_POST_NOTIFICATIONS = 8081;

    /**
     * Initializes distinct notification channels on Android 8.0+.
     */
    public static void initChannels(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context == null) return;
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) return;

        // Streak reminders channel
        NotificationChannel streakChannel = new NotificationChannel(
                CHANNEL_STREAK_REMINDERS,
                "Streak Reminders",
                NotificationManager.IMPORTANCE_DEFAULT
        );
        streakChannel.setDescription("Timely reminders to keep your 7-day streak alive");

        // Squad updates channel
        NotificationChannel squadChannel = new NotificationChannel(
                CHANNEL_SQUAD_UPDATES,
                "Squad Updates",
                NotificationManager.IMPORTANCE_DEFAULT
        );
        squadChannel.setDescription("Updates from your squad and referrals");

        manager.createNotificationChannel(streakChannel);
        manager.createNotificationChannel(squadChannel);
    }

    /**
     * Adjusts a target epoch timestamp to respect Quiet Hours (22:00 to 08:00 local time).
     * If the target falls in quiet hours, it is deferred to 08:30 local time.
     */
    public static long adjustForQuietHours(long targetEpochMillis, Calendar localCalendar) {
        localCalendar.setTimeInMillis(targetEpochMillis);
        int hour = localCalendar.get(Calendar.HOUR_OF_DAY);

        if (hour >= 22) {
            // Late night -> defer to 08:30 next morning
            localCalendar.add(Calendar.DAY_OF_MONTH, 1);
            localCalendar.set(Calendar.HOUR_OF_DAY, 8);
            localCalendar.set(Calendar.MINUTE, 30);
            localCalendar.set(Calendar.SECOND, 0);
            localCalendar.set(Calendar.MILLISECOND, 0);
            return localCalendar.getTimeInMillis();
        } else if (hour < 8) {
            // Early morning -> defer to 08:30 same morning
            localCalendar.set(Calendar.HOUR_OF_DAY, 8);
            localCalendar.set(Calendar.MINUTE, 30);
            localCalendar.set(Calendar.SECOND, 0);
            localCalendar.set(Calendar.MILLISECOND, 0);
            return localCalendar.getTimeInMillis();
        }
        return targetEpochMillis;
    }

    public static long adjustForQuietHours(long targetEpochMillis) {
        return adjustForQuietHours(targetEpochMillis, Calendar.getInstance());
    }

    /**
     * Checks if sending is permitted under the 2 notifications per 24 hours cap.
     */
    public static boolean checkFrequencyCap(long ts1, long ts2, long nowMillis) {
        long window24h = 24L * 60L * 60L * 1000L;
        int count = 0;
        if (ts1 > 0 && (nowMillis - ts1) < window24h) count++;
        if (ts2 > 0 && (nowMillis - ts2) < window24h) count++;
        return count < 2;
    }

    public static boolean shouldTriggerWinBackOnly(int ignoredCycles) {
        return ignoredCycles >= 3;
    }

    /**
     * Records that the user actively opened the app or interacted with a session/streak.
     * Resets the auto-backoff ignored cycles counter.
     */
    public static void recordUserActivity(Context context) {
        if (context == null) return;
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        prefs.edit().putInt(KEY_IGNORED_CYCLES, 0).apply();
    }

    /**
     * Request notification permission on Android 13+ ONLY after the user starts their
     * first 24h session. Never prompts on cold launch.
     */
    public static void requestPermissionAfterFirstSession(Activity activity) {
        if (activity == null || activity.isFinishing()) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            SharedPreferences prefs = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            boolean alreadyRequested = prefs.getBoolean(KEY_PERMISSION_REQUESTED, false);
            if (!alreadyRequested && ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                prefs.edit().putBoolean(KEY_PERMISSION_REQUESTED, true).apply();
                ActivityCompat.requestPermissions(
                        activity,
                        new String[]{Manifest.permission.POST_NOTIFICATIONS},
                        REQ_CODE_POST_NOTIFICATIONS
                );
            }
        }
    }

    /**
     * Schedule Streak Expiry Warning (3 hours before 24h reset deadline).
     */
    public static void scheduleStreakExpiryWarning(Context context, int cycleDay, double rewardAmount, long deadlineMillis) {
        if (context == null) return;
        initChannels(context);

        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        int ignoredCycles = prefs.getInt(KEY_IGNORED_CYCLES, 0);

        // Auto-backoff check: after 3 ignored cycles, stop daily alerts and schedule only Day-7 win-back
        if (shouldTriggerWinBackOnly(ignoredCycles)) {
            scheduleWinbackReminder(context);
            return;
        }

        long now = System.currentTimeMillis();
        long warningTime = deadlineMillis - (3L * 60L * 60L * 1000L);
        if (warningTime <= now) {
            warningTime = now + (15L * 60L * 1000L); // 15 min buffer if deadline is close
        }
        warningTime = adjustForQuietHours(warningTime);
        long delay = warningTime - now;
        if (delay < 0) delay = 1000L;

        String formattedReward = String.format(Locale.US, "%.0f", rewardAmount);
        String message = "3 hours left to claim Day " + cycleDay + " (+" + formattedReward + " LYX) before your 7-day cycle resets.";

        Data inputData = new Data.Builder()
                .putString("channelId", CHANNEL_STREAK_REMINDERS)
                .putInt("notifId", NOTIF_ID_STREAK)
                .putString("title", "Streak Expiry Warning")
                .putString("message", message)
                .putBoolean("isStreakReminder", true)
                .build();

        OneTimeWorkRequest work = new OneTimeWorkRequest.Builder(ReminderWorker.class)
                .setInitialDelay(delay, TimeUnit.MILLISECONDS)
                .setInputData(inputData)
                .addTag(UNIQUE_WORK_STREAK)
                .build();

        WorkManager.getInstance(context)
                .enqueueUniqueWork(UNIQUE_WORK_STREAK, ExistingWorkPolicy.REPLACE, work);

        Log.d(TAG, "Scheduled streak expiry warning for Day " + cycleDay + " in " + (delay / 1000 / 60) + " min");
    }

    /**
     * Cancel pending streak expiry warnings (called immediately upon check-in).
     */
    public static void cancelStreakReminders(Context context) {
        if (context == null) return;
        try {
            WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_WORK_STREAK);
            WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_WORK_WINBACK);
        } catch (Exception ignored) {}
    }

    /**
     * Schedules a single Day-7 win-back reminder after auto-backoff triggers.
     */
    private static void scheduleWinbackReminder(Context context) {
        long now = System.currentTimeMillis();
        long winbackTarget = adjustForQuietHours(now + (7L * 24L * 60L * 60L * 1000L));
        long delay = winbackTarget - now;

        Data inputData = new Data.Builder()
                .putString("channelId", CHANNEL_STREAK_REMINDERS)
                .putInt("notifId", NOTIF_ID_WINBACK)
                .putString("title", "Your Streak is Waiting")
                .putString("message", "Your Lynx Network streak is paused. Come back to start a new 7-day cycle and keep mining.")
                .build();

        OneTimeWorkRequest work = new OneTimeWorkRequest.Builder(ReminderWorker.class)
                .setInitialDelay(delay, TimeUnit.MILLISECONDS)
                .setInputData(inputData)
                .addTag(UNIQUE_WORK_WINBACK)
                .build();

        WorkManager.getInstance(context)
                .enqueueUniqueWork(UNIQUE_WORK_WINBACK, ExistingWorkPolicy.KEEP, work);

        Log.d(TAG, "Auto-backoff active: scheduled single Day-7 winback reminder.");
    }

    /**
     * Background Worker executing the notification post.
     */
    public static class ReminderWorker extends Worker {
        public ReminderWorker(@NonNull Context context, @NonNull WorkerParameters workerParams) {
            super(context, workerParams);
        }

        @NonNull
        @Override
        public Result doWork() {
            Context context = getApplicationContext();
            SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);

            long now = System.currentTimeMillis();
            long ts1 = prefs.getLong(KEY_NOTIF_TS_1, 0);
            long ts2 = prefs.getLong(KEY_NOTIF_TS_2, 0);

            // Frequency cap: max 2 notifications per 24 hours
            if (!checkFrequencyCap(ts1, ts2, now)) {
                Log.w(TAG, "Notification suppressed by 24h frequency cap (max 2/24h)");
                return Result.success();
            }

            // Notification permission check (safe for Android 13+)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
                    Log.w(TAG, "POST_NOTIFICATIONS not granted, skipping notification");
                    return Result.success();
                }
            }

            String channelId = getInputData().getString("channelId");
            if (channelId == null) channelId = CHANNEL_STREAK_REMINDERS;
            int notifId = getInputData().getInt("notifId", NOTIF_ID_STREAK);
            String title = getInputData().getString("title");
            String message = getInputData().getString("message");
            boolean isStreakReminder = getInputData().getBoolean("isStreakReminder", false);

            if (title == null || message == null) {
                return Result.success();
            }

            // If streak reminder fired without user opening, track ignored cycle for auto-backoff
            if (isStreakReminder) {
                int ignored = prefs.getInt(KEY_IGNORED_CYCLES, 0) + 1;
                prefs.edit().putInt(KEY_IGNORED_CYCLES, ignored).apply();
            }

            // Ensure the target channel exists in this (possibly fresh) process before notify();
            // posting to a non-existent channel on API 26+ is silently dropped.
            initChannels(context);

            Intent tapIntent = new Intent(context, MainActivity.class);
            tapIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pendingIntent = PendingIntent.getActivity(
                    context,
                    notifId,
                    tapIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0)
            );

            NotificationCompat.Builder builder = new NotificationCompat.Builder(context, channelId)
                    .setSmallIcon(R.drawable.ic_lynx_logo_swiss)
                    .setContentTitle(title)
                    .setContentText(message)
                    .setStyle(new NotificationCompat.BigTextStyle().bigText(message))
                    .setColor(0xFFF2542D) // Swiss Flame Orange accent
                    .setAutoCancel(true)
                    .setContentIntent(pendingIntent)
                    .setPriority(NotificationCompat.PRIORITY_DEFAULT);

            try {
                NotificationManagerCompat.from(context).notify(notifId, builder.build());

                // Update frequency tracking timestamps
                prefs.edit()
                        .putLong(KEY_NOTIF_TS_2, ts1)
                        .putLong(KEY_NOTIF_TS_1, now)
                        .apply();

                Log.d(TAG, "Posted notification [" + notifId + "]: " + title);
            } catch (SecurityException e) {
                Log.w(TAG, "SecurityException while notifying: " + e.getMessage());
            } catch (Exception e) {
                Log.e(TAG, "Error notifying: " + e.getMessage(), e);
            }

            return Result.success();
        }
    }
}
