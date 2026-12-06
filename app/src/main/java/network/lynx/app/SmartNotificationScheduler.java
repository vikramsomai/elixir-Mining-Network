package network.lynx.app;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

public class SmartNotificationScheduler {
    private static final String TAG = "SmartNotificationScheduler";
    private static final String PREFS_NAME = "smart_notification_prefs";
    private static final String KEY_LAST_NOTIFICATION_DATE = "last_notification_date";
    private static final String KEY_STREAK_EXPIRY_AT = "streak_expiry_at";

    // Notification type constants (kept for SmartNotificationService switch compatibility)
    public static final int MINING_REMINDER = 1001;
    public static final int STREAK_BONUS = 1002;
    public static final int REFERRAL_REWARD = 1003;
    public static final int BOOST_AVAILABLE = 1004;
    public static final int WEEKLY_CHALLENGE = 1005;
    public static final int COMEBACK_REMINDER = 1006;
    public static final int ACHIEVEMENT_UNLOCK = 1007;

    // One smart notification per day max (loss aversion / retention, not churn)
    private static final int NOTIFICATION_REQUEST_CODE = 2001;
    private static final long STREAK_EXPIRY_WINDOW_MS = 3L * 60L * 60L * 1000L; // 3 hours

    public static void scheduleSmartNotifications(Context context) {
        if (context == null) return;
        // 1 smart notification per day cap. Only fire when triggered by session end
        // or streak-expiry-soon; no more fixed daily reminder spam.
        if (!canSendToday(context)) return;

        // If an active streak is within 3 hours of expiring, send a loss-aversion nudge.
        long streakExpiryAt = getStoredLong(context, KEY_STREAK_EXPIRY_AT, 0L);
        if (streakExpiryAt > 0) {
            long now = System.currentTimeMillis();
            long remaining = streakExpiryAt - now;
            if (remaining > 0 && remaining <= STREAK_EXPIRY_WINDOW_MS) {
                scheduleNotificationAtTime(context, now + remaining, STREAK_BONUS);
                return;
            }
        }
        // Otherwise: no default scheduled reminder (opt-in engagement only).
    }

    /**
     * Call when a 24h mining/session finishes. Schedules one notification today (cap respected).
     */
    public static void onSessionFinished(Context context) {
        if (context == null || !canSendToday(context)) return;
        // MINING_REMINDER (not STREAK_BONUS): the handler only notifies if the user still
        // hasn't started a new session 30 min after the old one ended.
        scheduleNotificationAtTime(context, System.currentTimeMillis() + 30L * 60L * 1000L, MINING_REMINDER);
    }

    /**
     * Call when an active streak is within 3 hours of expiring. Schedules one notification today (cap respected).
     */
    public static void onStreakExpiringSoon(Context context, long streakExpiresAtMillis) {
        if (context == null || !canSendToday(context)) return;
        long now = System.currentTimeMillis();
        long delay = streakExpiresAtMillis - now;
        if (delay <= 0) delay = 5L * 60L * 1000L;
        scheduleNotificationAtTime(context, now + delay, STREAK_BONUS);
    }

    public static void storeStreakExpiry(Context context, long expiryAtMillis) {
        if (context == null) return;
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putLong(KEY_STREAK_EXPIRY_AT, expiryAtMillis).apply();
    }

    private static boolean canSendToday(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String today = todayUtcDate();
        String last = prefs.getString(KEY_LAST_NOTIFICATION_DATE, "");
        return !today.equals(last);
    }

    private static void markSentToday(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        prefs.edit().putString(KEY_LAST_NOTIFICATION_DATE, todayUtcDate()).apply();
    }

    private static long getStoredLong(Context context, String key, long def) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getLong(key, def);
    }

    private static void scheduleNotificationAtTime(Context context, long triggerAtMillis, int notificationType) {
        markSentToday(context);
        cancelPrevious(context);
        AlarmManager alarmManager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (alarmManager == null) return;
        Intent intent = new Intent(context, SmartNotificationReceiver.class);
        intent.putExtra("notification_type", notificationType);
        PendingIntent pendingIntent = PendingIntent.getBroadcast(
                context, NOTIFICATION_REQUEST_CODE, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        if (triggerAtMillis <= System.currentTimeMillis()) {
            triggerAtMillis = System.currentTimeMillis() + 5L * 60L * 1000L;
        }
        alarmManager.set(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent);
        Log.d(TAG, "Scheduled 1 smart notification for today at " + triggerAtMillis);
    }

    private static void cancelPrevious(Context context) {
        AlarmManager alarmManager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (alarmManager == null) return;
        Intent intent = new Intent(context, SmartNotificationReceiver.class);
        PendingIntent pendingIntent = PendingIntent.getBroadcast(
                context, NOTIFICATION_REQUEST_CODE, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        alarmManager.cancel(pendingIntent);
    }

    public static void cancelAllNotifications(Context context) {
        if (context == null) return;
        AlarmManager alarmManager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (alarmManager == null) return;
        Intent intent = new Intent(context, SmartNotificationReceiver.class);
        PendingIntent pendingIntent = PendingIntent.getBroadcast(
                context, NOTIFICATION_REQUEST_CODE, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        alarmManager.cancel(pendingIntent);
    }

    private static String todayUtcDate() {
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        sdf.setTimeZone(TimeZone.getTimeZone("UTC"));
        return sdf.format(new Date());
    }
}
