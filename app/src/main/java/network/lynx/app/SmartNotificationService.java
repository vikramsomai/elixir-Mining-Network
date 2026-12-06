package network.lynx.app;

import android.app.IntentService;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.os.Build;
import android.util.Log;
import androidx.core.app.NotificationCompat;
import android.content.pm.PackageManager;
import androidx.core.content.ContextCompat;
import com.google.android.gms.tasks.Tasks;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import java.util.Random;
import java.util.concurrent.TimeUnit;

public class SmartNotificationService extends IntentService {
    private static final String TAG = "SmartNotificationService";
    private static final String CHANNEL_ID = "lynx_smart_notifications";

    // Dynamic notification messages for better engagement
    private static final String[][] NOTIFICATION_MESSAGES = {
            // Mining reminders
            {
                    "Your session is ready",
                    "Start earning LYX tokens now - your daily session awaits",
                    "Time to earn some LYX",
                    "Your session is ready. Start earning now",
                    "Daily session opportunity",
                    "Don't miss out - start your session today"
            },
            // Streak bonuses
            {
                    "Keep the streak alive",
                    "Your daily streak bonus is waiting. Log in now",
                    "Streak power activated",
                    "Maintain your winning streak - bonus rewards inside",
                    "Daily streak challenge",
                    "Your consistency pays off - claim your streak bonus"
            },
            // Referral rewards
            {
                    "Referral rewards pending",
                    "You've earned rewards from referrals. Claim them now",
                    "Your network is growing",
                    "New referral rewards are ready for collection",
                    "Passive income unlocked",
                    "Your referrals are earning you LYX tokens"
            },
            // Boost available
            {
                    "Boost your session power",
                    "Increase your earning rate by 20% - boost available now",
                    "Supercharge your session",
                    "Limited time boost available - maximize your earnings",
                    "Power up your session",
                    "Boost your session speed and earn more LYX tokens"
            },
            // Weekly challenge
            {
                    "New weekly challenge",
                    "Complete this week's challenge for bonus rewards",
                    "Challenge accepted?",
                    "New weekly mission available - extra rewards await",
                    "Weekly goal unlocked",
                    "Take on this week's challenge and earn big"
            },
            // Comeback reminder
            {
                    "We miss you",
                    "Your LYX tokens are waiting - come back and claim them",
                    "Special comeback bonus",
                    "We've prepared something special for your return",
                    "Your account needs attention",
                    "Don't let your streak break - come back now"
            },
            // Achievement unlock
            {
                    "Achievement unlocked",
                    "You've reached a new milestone - claim your reward",
                    "New badge earned",
                    "Your progress has unlocked a special achievement",
                    "Milestone reached",
                    "Congratulations. You've earned a new achievement"
            }
    };

    public SmartNotificationService() {
        super("SmartNotificationService");
    }

    @Override
    protected void onHandleIntent(Intent intent) {
        if (intent != null) {
            handle(this, intent.getIntExtra("notification_type", -1));
        }
    }

    /**
     * Runs the smart-notification logic synchronously on the calling (background) thread.
     * Called directly by SmartNotificationWorker: starting this IntentService from a
     * background worker throws IllegalStateException (background service start restriction,
     * API 26+), and the service was not declared in the manifest either, so the old
     * startService() path never delivered a notification.
     */
    public static void handle(Context ctx, int notificationType) {
        if (ctx == null) return;
        ctx = ctx.getApplicationContext();
        createNotificationChannel(ctx);
        handleSmartNotification(ctx, notificationType);
    }

    private static void handleSmartNotification(Context ctx, int notificationType) {
        // Check if user should receive this notification
        if (!shouldSendNotification(ctx, notificationType)) {
            Log.d(TAG, "Notification skipped based on smart logic: " + notificationType);
            return;
        }

        switch (notificationType) {
            case SmartNotificationScheduler.MINING_REMINDER:
                checkAndSendMiningReminder(ctx);
                break;
            case SmartNotificationScheduler.STREAK_BONUS:
                checkAndSendStreakReminder(ctx);
                break;
            case SmartNotificationScheduler.REFERRAL_REWARD:
                checkAndSendReferralReminder(ctx);
                break;
            case SmartNotificationScheduler.BOOST_AVAILABLE:
                checkAndSendBoostReminder(ctx);
                break;
            case SmartNotificationScheduler.WEEKLY_CHALLENGE:
                sendFromGroup(ctx, 4, SmartNotificationScheduler.WEEKLY_CHALLENGE, "weekly_challenge");
                break;
            case SmartNotificationScheduler.COMEBACK_REMINDER:
                sendFromGroup(ctx, 5, SmartNotificationScheduler.COMEBACK_REMINDER, "comeback_reminder");
                break;
            case SmartNotificationScheduler.ACHIEVEMENT_UNLOCK:
                sendFromGroup(ctx, 6, SmartNotificationScheduler.ACHIEVEMENT_UNLOCK, "achievement_unlock");
                break;
        }
    }

    private static boolean shouldSendNotification(Context ctx, int notificationType) {
        // Smart logic to prevent notification fatigue
        SharedPreferences prefs = ctx.getSharedPreferences("smart_notification_prefs", MODE_PRIVATE);

        // Own keys: SmartNotificationScheduler stores a "yyyy-MM-dd" string under
        // "last_notification_date" in this same prefs file; sharing that key made the two
        // classes keep overwriting each other's day marker.
        String today = String.valueOf(System.currentTimeMillis() / (24 * 60 * 60 * 1000));
        String lastNotificationDate = prefs.getString("svc_last_notification_day", "");
        int dailyNotificationCount = prefs.getInt("daily_notification_count", 0);

        if (!today.equals(lastNotificationDate)) {
            // Reset daily count
            prefs.edit()
                    .putString("svc_last_notification_day", today)
                    .putInt("daily_notification_count", 0)
                    .apply();
            dailyNotificationCount = 0;
        }

        // Limit to 1 notification per day (opt-in engagement only)
        if (dailyNotificationCount >= 1) {
            return false;
        }

        // Check if user recently engaged with the app
        long lastAppOpen = prefs.getLong("last_app_open", 0);
        long hoursSinceLastOpen = (System.currentTimeMillis() - lastAppOpen) / (60 * 60 * 1000);

        // Don't send notifications if user was active in the last 2 hours
        if (hoursSinceLastOpen < 2) {
            return false;
        }

        // Increment daily count
        prefs.edit().putInt("daily_notification_count", dailyNotificationCount + 1).apply();

        return true;
    }

    /** Server-first read, blocking the (background) caller thread for up to 10s. */
    private static DataSnapshot readBlocking(DatabaseReference ref) {
        try {
            return Tasks.await(ref.get(), 10, TimeUnit.SECONDS);
        } catch (Exception e) {
            Log.e(TAG, "RTDB read failed: " + ref, e);
            return null;
        }
    }

    private static void checkAndSendMiningReminder(Context ctx) {
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) return;

        // Current session state lives at users/{uid}/isSessionActive (the legacy
        // mining/isMiningActive flag is not written by the current session flow).
        DataSnapshot snapshot = readBlocking(FirebaseDatabase.getInstance()
                .getReference("users").child(user.getUid()));
        if (snapshot == null) return;
        boolean active = UserDataSanitizer.getBooleanSafe(snapshot, "isSessionActive", false)
                || Boolean.TRUE.equals(snapshot.child("mining").child("isMiningActive").getValue(Boolean.class));
        if (!active) {
            sendFromGroup(ctx, 0, SmartNotificationScheduler.MINING_REMINDER, "mining_reminder");
        }
    }

    private static void checkAndSendStreakReminder(Context ctx) {
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) return;

        DataSnapshot snapshot = readBlocking(FirebaseDatabase.getInstance()
                .getReference("users").child(user.getUid()));
        if (snapshot == null) return;
        String lastLoginDate = snapshot.child("lastLoginDate").getValue(String.class);
        String today = String.valueOf(System.currentTimeMillis() / (24 * 60 * 60 * 1000));

        if (lastLoginDate == null || !lastLoginDate.equals(today)) {
            sendFromGroup(ctx, 1, SmartNotificationScheduler.STREAK_BONUS, "streak_reminder");
        }
    }

    private static void checkAndSendReferralReminder(Context ctx) {
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) return;

        DataSnapshot snapshot = readBlocking(FirebaseDatabase.getInstance()
                .getReference("users").child(user.getUid()).child("pendingReferralRewards"));
        if (snapshot != null && snapshot.exists() && snapshot.getChildrenCount() > 0) {
            sendFromGroup(ctx, 2, SmartNotificationScheduler.REFERRAL_REWARD, "referral_reminder");
        }
    }

    private static void checkAndSendBoostReminder(Context ctx) {
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        SharedPreferences prefs = ctx.getSharedPreferences("TokenPrefs_" +
                (user != null ? user.getUid() : ""), MODE_PRIVATE);

        boolean isMiningActive = prefs.getBoolean("isMiningActive", false);
        boolean isBoostActive = prefs.getBoolean("isBoostActive", false);

        if (isMiningActive && !isBoostActive) {
            sendFromGroup(ctx, 3, SmartNotificationScheduler.BOOST_AVAILABLE, "boost_reminder");
        }
    }

    private static void sendFromGroup(Context ctx, int group, int notificationId, String analyticsType) {
        String[] messages = NOTIFICATION_MESSAGES[group];
        Random random = new Random();
        int pair = random.nextInt(messages.length / 2) * 2;
        sendSmartNotification(ctx, messages[pair], messages[pair + 1], notificationId);
        trackNotificationSent(ctx, analyticsType);
    }

    private static void sendSmartNotification(Context ctx, String title, String message, int notificationId) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "POST_NOTIFICATIONS not granted, skipping smart notification");
            return;
        }

        Intent intent = new Intent(ctx, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);

        PendingIntent pendingIntent = PendingIntent.getActivity(
                ctx, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Bitmap largeIcon = null;
        try {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = 2; // Downsample 2x to reduce memory usage
            options.inPreferredConfig = Bitmap.Config.RGB_565;
            largeIcon = BitmapFactory.decodeResource(ctx.getResources(), R.mipmap.ic_launcher_foreground, options);
        } catch (Throwable ignored) {}

        NotificationCompat.Builder builder = new NotificationCompat.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_lynx)
                .setLargeIcon(largeIcon)
                .setContentTitle(title)
                .setContentText(message)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(message))
                .setPriority(NotificationCompat.PRIORITY_DEFAULT) // Reduced priority for less intrusion
                .setAutoCancel(true)
                .setColor(Color.parseColor("#F2542D"))
                .setContentIntent(pendingIntent)
                .setCategory(NotificationCompat.CATEGORY_SOCIAL)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setVibrate(new long[]{0, 200, 100, 200}); // Gentler vibration

        NotificationManager notificationManager = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (notificationManager != null) {
            try {
                notificationManager.notify(notificationId, builder.build());
                Log.d(TAG, "Smart notification sent: " + title);
            } catch (SecurityException e) {
                Log.w(TAG, "Notification permission denied", e);
            }
        }
    }

    private static void createNotificationChannel(Context ctx) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "Smart Engagement",
                    NotificationManager.IMPORTANCE_DEFAULT // Reduced importance
            );
            channel.setDescription("Smart notifications based on your activity");
            channel.enableLights(true);
            channel.setLightColor(Color.BLUE);
            channel.enableVibration(true);
            channel.setVibrationPattern(new long[]{0, 200, 100, 200});

            NotificationManager notificationManager = ctx.getSystemService(NotificationManager.class);
            if (notificationManager != null) {
                notificationManager.createNotificationChannel(channel);
            }
        }
    }

    private static void trackNotificationSent(Context ctx, String notificationType) {
        SharedPreferences prefs = ctx.getSharedPreferences("notification_analytics", MODE_PRIVATE);
        int count = prefs.getInt(notificationType + "_sent", 0);
        prefs.edit().putInt(notificationType + "_sent", count + 1).apply();

        // Track in Firebase for analytics
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user != null) {
            DatabaseReference analyticsRef = FirebaseDatabase.getInstance()
                    .getReference("analytics")
                    .child("smart_notifications")
                    .child(user.getUid());

            String timestamp = String.valueOf(System.currentTimeMillis());
            analyticsRef.child(timestamp).setValue(notificationType);
        }
    }

    public static void recordAppOpen(Context context) {
        SharedPreferences prefs = context.getSharedPreferences("smart_notification_prefs", Context.MODE_PRIVATE);
        prefs.edit().putLong("last_app_open", System.currentTimeMillis()).apply();
    }
}
