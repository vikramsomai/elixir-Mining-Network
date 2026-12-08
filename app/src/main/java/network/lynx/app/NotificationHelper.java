package network.lynx.app;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.core.app.ActivityCompat;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;

import java.util.HashSet;
import java.util.Set;

/**
 * NotificationHelper — Centralized notification builder for all push/local notifications.
 *
 * Responsibilities:
 * 1. Create & manage all notification channels (Android 8+)
 * 2. Build notifications with proper deep links
 * 3. Anti-spam: dedup by notificationId + cooldown per type
 * 4. Handle foreground vs background display
 * 5. Track notification delivery for analytics
 *
 * Channels:
 *  - mining_complete: High priority, mining session finished
 *  - boost_expiring: High priority, boost about to end
 *  - daily_reminder: Default priority, 24h inactivity
 *  - app_update: Low priority, new version available
 *  - turbo_hour: High priority, special boost event
 *  - offerwall: Default priority, new earn opportunities
 *  - engagement: Default priority, general engagement
 */
public class NotificationHelper {
    private static final String TAG = "NotificationHelper";

    // ═══════════ CHANNEL IDs ═══════════
    public static final String CHANNEL_MINING_COMPLETE = "mining_complete";
    public static final String CHANNEL_BOOST_EXPIRING = "boost_expiring";
    public static final String CHANNEL_DAILY_REMINDER = "daily_reminder";
    public static final String CHANNEL_APP_UPDATE = "app_update";
    public static final String CHANNEL_TURBO_HOUR = "turbo_hour_notif";
    public static final String CHANNEL_OFFERWALL = "offerwall_notif";
    public static final String CHANNEL_ENGAGEMENT = "engagement_general";
    public static final String CHANNEL_REFERRAL = "referral_notif";
    public static final String CHANNEL_REWARD = "rewards_notif";
    public static final String CHANNEL_MINING_ACTIVE = "mining_active";

    // ═══════════ NEW ADVANCED CHANNELS ═══════════
    public static final String CHANNEL_SESSION = "channel_session";
    public static final String CHANNEL_SQUAD = "channel_squad";
    public static final String CHANNEL_STREAK = "channel_streak";
    public static final String CHANNEL_NEWS = "channel_news";
    public static final String CHANNEL_ANNOUNCEMENTS = "lynx_announcements_channel";

    // ═══════════ NOTIFICATION IDs ═══════════
    public static final int NOTIF_MINING_COMPLETE = 2001;
    public static final int NOTIF_BOOST_EXPIRING = 2002;
    public static final int NOTIF_DAILY_REMINDER = 2003;
    public static final int NOTIF_APP_UPDATE = 2004;
    public static final int NOTIF_TURBO_HOUR = 2005;
    public static final int NOTIF_OFFERWALL = 2006;
    public static final int NOTIF_REFERRAL_INACTIVE = 2007;
    public static final int NOTIF_INACTIVITY_LOCK = 2008;
    public static final int NOTIF_SECURITY_CIRCLE = 2009;
    public static final int NOTIF_REWARD_EARNED = 2010;
    public static final int NOTIF_MINING_STARTED = 2011;
    public static final int NOTIF_SQUAD_PING = 2012;
    public static final int NOTIF_NETWORK_NEWS = 2013;
    public static final int NOTIF_SEASON_ROLLOVER = 2014;
    public static final int NOTIF_SESSION_START = 2015;
    public static final int NOTIF_SESSION_END = 2016;
    public static final int NOTIF_STREAK_RESCUE = 2017;

    // ═══════════ NEW NOTIFICATION IDs ═══════════
    public static final int NOTIF_SESSION_READY = 2018;
    public static final int NOTIF_INACTIVITY_FOMO_24H = 2019;
    public static final int NOTIF_INACTIVITY_FOMO_48H = 2020;
    public static final int NOTIF_INACTIVITY_FOMO_72H = 2021;
    public static final int NOTIF_REFERRAL_JOINED = 2022;
    public static final int NOTIF_REFERRAL_VERIFIED = 2023;
    public static final int NOTIF_BONUS_MILESTONE = 2024; // was 2022, colliding with NOTIF_REFERRAL_JOINED
    public static final int NOTIF_ANNOUNCEMENTS = 2025;

    // ═══════════ ANTI-SPAM ═══════════
    private static final long MIN_INTERVAL_MINING_MS = 30 * 1000L;            // 30 sec debounce
    private static final long MIN_INTERVAL_BOOST_MS = 10 * 60 * 1000L;        // 10 min
    private static final long MIN_INTERVAL_DAILY_MS = 6 * 60 * 60 * 1000L;    // 6 hours
    private static final long MIN_INTERVAL_UPDATE_MS = 24 * 60 * 60 * 1000L;  // 24 hours
    private static final long MIN_INTERVAL_TURBO_MS = 2 * 60 * 60 * 1000L;    // 2 hours
    private static final long MIN_INTERVAL_OFFERWALL_MS = 6 * 60 * 60 * 1000L;// 6 hours
    private static final int MAX_DAILY_NOTIFICATIONS = 50;

    private static final String PREFS_NAME = "notification_helper";

    private static volatile NotificationHelper instance;
    private final Context context;
    private final SharedPreferences prefs;
    private final NotificationManagerCompat notifManager;

    private NotificationHelper(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        this.notifManager = NotificationManagerCompat.from(this.context);
        createAllChannels();
    }

    public static NotificationHelper getInstance(Context context) {
        if (instance == null) {
            synchronized (NotificationHelper.class) {
                if (instance == null) {
                    instance = new NotificationHelper(context);
                }
            }
        }
        return instance;
    }

    // ═══════════ CHANNEL CREATION ═══════════

    private void createAllChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;

        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) return;

        // Mining Complete - High priority with sound
        NotificationChannel miningChannel = new NotificationChannel(
                CHANNEL_MINING_COMPLETE,
                "Mining Complete",
                NotificationManager.IMPORTANCE_HIGH
        );
        miningChannel.setDescription("Notifies when your mining session finishes");
        miningChannel.enableLights(true);
        miningChannel.setLightColor(Color.parseColor("#00E676"));
        miningChannel.enableVibration(true);
        miningChannel.setVibrationPattern(new long[]{0, 300, 100, 300});
        manager.createNotificationChannel(miningChannel);

        // Boost Expiring - High priority
        NotificationChannel boostChannel = new NotificationChannel(
                CHANNEL_BOOST_EXPIRING,
                "Boost Expiring",
                NotificationManager.IMPORTANCE_HIGH
        );
        boostChannel.setDescription("Alerts when your mining boost is about to expire");
        boostChannel.enableLights(true);
        boostChannel.setLightColor(Color.parseColor("#FF9800"));
        manager.createNotificationChannel(boostChannel);

        // Daily Reminder - Default
        NotificationChannel dailyChannel = new NotificationChannel(
                CHANNEL_DAILY_REMINDER,
                "Daily Reminders",
                NotificationManager.IMPORTANCE_DEFAULT
        );
        dailyChannel.setDescription("Daily mining and streak reminders");
        manager.createNotificationChannel(dailyChannel);

        // App Update - Low
        NotificationChannel updateChannel = new NotificationChannel(
                CHANNEL_APP_UPDATE,
                "App Updates",
                NotificationManager.IMPORTANCE_LOW
        );
        updateChannel.setDescription("Notifications about new app versions");
        manager.createNotificationChannel(updateChannel);

        // Turbo Hour - High
        NotificationChannel turboChannel = new NotificationChannel(
                CHANNEL_TURBO_HOUR,
                "Turbo Hour",
                NotificationManager.IMPORTANCE_HIGH
        );
        turboChannel.setDescription("Special boost hour alerts");
        turboChannel.enableLights(true);
        turboChannel.setLightColor(Color.parseColor("#FF5722"));
        turboChannel.enableVibration(true);
        manager.createNotificationChannel(turboChannel);

        // Offerwall - Default
        NotificationChannel offerwallChannel = new NotificationChannel(
                CHANNEL_OFFERWALL,
                "Earning Opportunities",
                NotificationManager.IMPORTANCE_DEFAULT
        );
        offerwallChannel.setDescription("New earning tasks and offers");
        manager.createNotificationChannel(offerwallChannel);

        // Engagement - Default
        NotificationChannel engagementChannel = new NotificationChannel(
                CHANNEL_ENGAGEMENT,
                "General Updates",
                NotificationManager.IMPORTANCE_DEFAULT
        );
        engagementChannel.setDescription("General app updates and tips");
        manager.createNotificationChannel(engagementChannel);

        // Referral - Default
        NotificationChannel referralChannel = new NotificationChannel(
                CHANNEL_REFERRAL,
                "Referral Updates",
                NotificationManager.IMPORTANCE_HIGH
        );
        referralChannel.setDescription("Updates about your referral network and squad pings");
        referralChannel.enableLights(true);
        referralChannel.setLightColor(Color.parseColor("#FF5722"));
        referralChannel.enableVibration(true);
        referralChannel.setVibrationPattern(new long[]{0, 300, 150, 300});
        manager.createNotificationChannel(referralChannel);

        // Rewards & Earnings - High Priority
        NotificationChannel rewardChannel = new NotificationChannel(
                CHANNEL_REWARD,
                "Rewards & Streaks",
                NotificationManager.IMPORTANCE_HIGH
        );
        rewardChannel.setDescription("Notifications for daily check-in, spin rewards, and bonuses");
        rewardChannel.enableLights(true);
        rewardChannel.setLightColor(Color.parseColor("#FFD700"));
        rewardChannel.enableVibration(true);
        rewardChannel.setVibrationPattern(new long[]{0, 250, 100, 250});
        manager.createNotificationChannel(rewardChannel);

        // Mining Active Status - Default
        NotificationChannel miningActiveChannel = new NotificationChannel(
                CHANNEL_MINING_ACTIVE,
                "Mining Session Status",
                NotificationManager.IMPORTANCE_DEFAULT
        );
        miningActiveChannel.setDescription("Active mining session rates and status");
        miningActiveChannel.enableLights(true);
        miningActiveChannel.setLightColor(Color.parseColor("#00E676"));
        manager.createNotificationChannel(miningActiveChannel);

        // Session & Streak - High importance
        NotificationChannel sessionChannel = new NotificationChannel(
                CHANNEL_SESSION,
                context.getString(R.string.notif_channel_session),
                NotificationManager.IMPORTANCE_HIGH
        );
        sessionChannel.setDescription(context.getString(R.string.notif_channel_session_desc));
        sessionChannel.enableLights(true);
        sessionChannel.setLightColor(Color.parseColor("#00D4AA"));
        sessionChannel.enableVibration(true);
        sessionChannel.setVibrationPattern(new long[]{0, 300, 100, 300});
        manager.createNotificationChannel(sessionChannel);

        // Squad & Social - High importance
        NotificationChannel squadChannel = new NotificationChannel(
                CHANNEL_SQUAD,
                context.getString(R.string.notif_channel_squad),
                NotificationManager.IMPORTANCE_HIGH
        );
        squadChannel.setDescription(context.getString(R.string.notif_channel_squad_desc));
        squadChannel.enableLights(true);
        squadChannel.setLightColor(Color.parseColor("#FF5722"));
        squadChannel.enableVibration(true);
        squadChannel.setVibrationPattern(new long[]{0, 300, 150, 300});
        manager.createNotificationChannel(squadChannel);

        // Streak Alerts - Default importance
        NotificationChannel streakChannel = new NotificationChannel(
                CHANNEL_STREAK,
                context.getString(R.string.notif_channel_streak),
                NotificationManager.IMPORTANCE_DEFAULT
        );
        streakChannel.setDescription(context.getString(R.string.notif_channel_streak_desc));
        streakChannel.enableLights(true);
        streakChannel.setLightColor(Color.parseColor("#FFD700"));
        streakChannel.enableVibration(true);
        streakChannel.setVibrationPattern(new long[]{0, 250, 100, 250});
        manager.createNotificationChannel(streakChannel);

        // Network News - Low importance
        NotificationChannel newsChannel = new NotificationChannel(
                CHANNEL_NEWS,
                context.getString(R.string.notif_channel_news),
                NotificationManager.IMPORTANCE_LOW
        );
        newsChannel.setDescription(context.getString(R.string.notif_channel_news_desc));
        newsChannel.enableLights(true);
        newsChannel.setLightColor(Color.parseColor("#5856D6"));
        manager.createNotificationChannel(newsChannel);

        // Announcements & Weekly/Monthly Updates - High importance
        NotificationChannel announcementsChannel = new NotificationChannel(
                CHANNEL_ANNOUNCEMENTS,
                context.getString(R.string.notif_channel_announcements),
                NotificationManager.IMPORTANCE_HIGH
        );
        announcementsChannel.setDescription(context.getString(R.string.notif_channel_announcements_desc));
        announcementsChannel.enableLights(true);
        announcementsChannel.setLightColor(Color.parseColor("#FF6B00"));
        announcementsChannel.enableVibration(true);
        announcementsChannel.setVibrationPattern(new long[]{0, 250, 100, 250});
        manager.createNotificationChannel(announcementsChannel);

        Log.d(TAG, "All notification channels created");
    }

    // ═══════════ NOTIFICATION BUILDERS ═══════════

    /**
     * Mining Active Started notification.
     */
    public void showMiningStarted(double hashrate) {
        if (!canSend("mining_started", 10000L)) return;

        String formattedRate = String.format(java.util.Locale.US, "%.2f", hashrate);

        Intent intent = new Intent(context, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        intent.putExtra("deepLink", "mining");
        intent.putExtra("target_tab", R.id.navProfile);
        intent.putExtra("notifType", "mining_started");

        PendingIntent pi = PendingIntent.getActivity(context, NOTIF_MINING_STARTED,
                intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_MINING_ACTIVE)
                .setSmallIcon(R.drawable.ic_stat_lynx)
                .setContentTitle("Session Active")
                .setContentText("Earning at " + formattedRate + " LYX/h. Session ends in 24 hours.")
                .setStyle(new NotificationCompat.BigTextStyle()
                        .bigText("Your 24-hour session is currently active at " + formattedRate + " LYX/h. We'll alert you the moment your tokens are ready to collect"))
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .setColor(Color.parseColor("#00E676"));

        safeSend(NOTIF_MINING_STARTED, builder, "mining_started");
    }

    /**
     * Mining Complete notification with deep link to claim screen.
     */
    public void showMiningComplete(double earnedAmount) {
        if (!canSend("mining_complete", MIN_INTERVAL_MINING_MS)) return;

        String formattedAmount = String.format(java.util.Locale.US, "%.2f", earnedAmount);

        Intent intent = new Intent(context, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        intent.putExtra("deepLink", "mining_claim");
        intent.putExtra("target_tab", R.id.navMining);
        intent.putExtra("notifType", "mining_complete");

        PendingIntent pi = PendingIntent.getActivity(context, NOTIF_MINING_COMPLETE,
                intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_MINING_COMPLETE)
                .setSmallIcon(R.drawable.ic_stat_lynx)
                .setContentTitle("Your session is complete")
                .setContentText(earnedAmount > 0 ? "About " + formattedAmount + " LYX credited automatically. Start your next session" : "Your LYX was credited automatically. Start your next session")
                .setStyle(new NotificationCompat.BigTextStyle()
                        .bigText(earnedAmount > 0
                                ? "Your 24-hour session finished: about " + formattedAmount + " LYX was credited automatically. Start a new session now to keep your streak alive."
                                : "Your 24-hour session finished and your LYX was credited automatically. Start a new session now to keep your streak alive."))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .addAction(R.drawable.ic_stat_lynx, "Start next session",
                        StartSessionReceiver.pendingIntent(context, NOTIF_MINING_COMPLETE))
                .setColor(Color.parseColor("#00E676"))
                .setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION))
                .setVibrate(new long[]{0, 300, 100, 300});

        safeSend(NOTIF_MINING_COMPLETE, builder, "mining_complete");

        // Sync to in-app notification center as well
        try {
            com.google.firebase.auth.FirebaseUser user = com.google.firebase.auth.FirebaseAuth.getInstance().getCurrentUser();
            if (user != null) {
                createInAppNotification(
                        user.getUid(),
                        "mining_complete",
                        "Session complete",
                        earnedAmount > 0
                                ? "Your 24-hour session finished: about " + formattedAmount
                                        + " LYX is credited automatically. Start your next session now."
                                : "Your 24-hour session finished and your LYX is credited automatically. Start your next session now.",
                        "open_mining",
                        "Start next session"
                );
            }
        } catch (Exception ignored) {}
    }

    /**
     * Reward Earned notification for daily streak, lucky spin, etc.
     */
    public void showRewardEarned(String title, double amount, String source) {
        if (!canSend("reward_earned", 3000L)) return;

        String formattedAmount = String.format(java.util.Locale.US, "%.2f", amount);

        Intent intent = new Intent(context, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        intent.putExtra("deepLink", "home");
        intent.putExtra("target_tab", R.id.navHome);
        intent.putExtra("notifType", "reward_earned");

        PendingIntent pi = PendingIntent.getActivity(context, NOTIF_REWARD_EARNED,
                intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_REWARD)
                .setSmallIcon(R.drawable.ic_stat_lynx)
                .setContentTitle(title)
                .setContentText("+" + formattedAmount + " LYX earned from " + source + "!")
                .setStyle(new NotificationCompat.BigTextStyle()
                        .bigText("Congratulations. You earned +" + formattedAmount + " LYX from " + source + ". Stay active daily to maximize your bonus multiplier"))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .setColor(Color.parseColor("#FFD700"))
                .setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION))
                .setVibrate(new long[]{0, 250, 100, 250});

        safeSend(NOTIF_REWARD_EARNED, builder, "reward_earned");
    }

    /**
     * Squad Ping Received notification when a squad member reminds the user to mine.
     */
    public void showSquadPingReceived(String pingMessage) {
        if (!canSend("squad_ping", 5000L)) return;

        Intent intent = new Intent(context, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        intent.putExtra("deepLink", "mining");
        intent.putExtra("target_tab", R.id.navProfile);
        intent.putExtra("notifType", "squad_ping");

        PendingIntent pi = PendingIntent.getActivity(context, NOTIF_SQUAD_PING,
                intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        String message = (pingMessage != null && !pingMessage.isEmpty())
                ? pingMessage : "A squad teammate pinged you to resume mining";

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_REFERRAL)
                .setSmallIcon(R.drawable.ic_stat_lynx)
                .setContentTitle("Squad Session Alert")
                .setContentText(message)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(message))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .setColor(Color.parseColor("#FF5722"))
                .setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION))
                .setVibrate(new long[]{0, 300, 150, 300});

        safeSend(NOTIF_SQUAD_PING, builder, "squad_ping");
    }

    /**
     * Boost Expiring notification - 5 min before boost ends.
     */
    public void showBoostExpiring(String boostName, long minutesRemaining) {
        if (!canSend("boost_expiring", MIN_INTERVAL_BOOST_MS)) return;

        Intent intent = new Intent(context, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        intent.putExtra("deepLink", "boost_extend");
        intent.putExtra("notifType", "boost_expiring");

        PendingIntent pi = PendingIntent.getActivity(context, NOTIF_BOOST_EXPIRING,
                intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_BOOST_EXPIRING)
                .setSmallIcon(R.drawable.ic_stat_lynx)
                .setContentTitle(boostName + " expiring soon")
                .setContentText("Your boost ends in " + minutesRemaining + " min. Watch an ad to extend it")
                .setStyle(new NotificationCompat.BigTextStyle()
                        .bigText("Your " + boostName + " is expiring in " + minutesRemaining +
                                " minutes. Watch a quick ad to extend your boost and keep earning at maximum speed."))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .setColor(Color.parseColor("#FF9800"));

        safeSend(NOTIF_BOOST_EXPIRING, builder, "boost_expiring");
    }

    /**
     * Daily Reminder - if inactive 24h.
     */
    public void showDailyReminder(int currentStreak) {
        if (!canSend("daily_reminder", MIN_INTERVAL_DAILY_MS)) return;

        Intent intent = new Intent(context, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        intent.putExtra("deepLink", "home");
        intent.putExtra("notifType", "daily_reminder");

        PendingIntent pi = PendingIntent.getActivity(context, NOTIF_DAILY_REMINDER,
                intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        String streakText = currentStreak > 0
                ? "You have a " + currentStreak + " day streak. Don't let it break."
                : "Start mining today to begin building your streak";

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_DAILY_REMINDER)
                .setSmallIcon(R.drawable.ic_stat_lynx)
                .setContentTitle("Your daily session awaits")
                .setContentText(streakText)
                .setStyle(new NotificationCompat.BigTextStyle()
                        .bigText(streakText + " Active pioneers earn up to 2x more with streak bonuses. " +
                                "Tap to start your session now"))
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .setColor(Color.parseColor("#2196F3"));

        safeSend(NOTIF_DAILY_REMINDER, builder, "daily_reminder");
    }

    /**
     * App Update notification.
     */
    public void showAppUpdate(String newVersion, String changelog) {
        if (!canSend("app_update", MIN_INTERVAL_UPDATE_MS)) return;

        // Open Play Store link
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setData(Uri.parse("https://play.google.com/store/apps/details?id=" + context.getPackageName()));
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);

        PendingIntent pi = PendingIntent.getActivity(context, NOTIF_APP_UPDATE,
                intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_APP_UPDATE)
                .setSmallIcon(R.drawable.ic_stat_lynx)
                .setContentTitle("Update available: v" + newVersion)
                .setContentText(changelog != null ? changelog : "New features and improvements")
                .setStyle(new NotificationCompat.BigTextStyle()
                        .bigText(changelog != null ? changelog :
                                "A new version of Lynx Network is available with exciting features and improvements. " +
                                        "Update now for the best experience"))
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .setColor(Color.parseColor("#9C27B0"));

        safeSend(NOTIF_APP_UPDATE, builder, "app_update");
    }

    /**
     * Turbo Hour notification.
     */
    public void showTurboHourStarted() {
        if (!canSend("turbo_hour", MIN_INTERVAL_TURBO_MS)) return;

        Intent intent = new Intent(context, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        intent.putExtra("deepLink", "mining_turbo");
        intent.putExtra("notifType", "turbo_hour");

        PendingIntent pi = PendingIntent.getActivity(context, NOTIF_TURBO_HOUR,
                intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_TURBO_HOUR)
                .setSmallIcon(R.drawable.ic_stat_lynx)
                .setContentTitle("TURBO HOUR is LIVE")
                .setContentText("3x session speed for the next 60 minutes. Activate now")
                .setStyle(new NotificationCompat.BigTextStyle()
                        .bigText("Turbo Hour has started. Get 3x session speed for the next 60 minutes. " +
                                "Watch a quick ad to activate your turbo boost and maximize earnings"))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .setColor(Color.parseColor("#FF5722"))
                .setVibrate(new long[]{0, 500, 200, 500});

        safeSend(NOTIF_TURBO_HOUR, builder, "turbo_hour");
    }

    /**
     * Offerwall new task available.
     */
    public void showOfferwallTask(String taskTitle, double rewardAmount) {
        if (!canSend("offerwall", MIN_INTERVAL_OFFERWALL_MS)) return;

        String formattedReward = String.format(java.util.Locale.US, "%.0f", rewardAmount);

        Intent intent = new Intent(context, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        intent.putExtra("deepLink", "offerwall");
        intent.putExtra("notifType", "offerwall");

        PendingIntent pi = PendingIntent.getActivity(context, NOTIF_OFFERWALL,
                intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_OFFERWALL)
                .setSmallIcon(R.drawable.ic_stat_lynx)
                .setContentTitle("Earn " + formattedReward + " LYX")
                .setContentText(taskTitle)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .setColor(Color.parseColor("#4CAF50"));

        safeSend(NOTIF_OFFERWALL, builder, "offerwall");
    }

    /**
     * Referral inactive reminder.
     */
    public void showReferralInactive(String referralName, int inactiveCount) {
        if (!canSend("referral_inactive", MIN_INTERVAL_DAILY_MS)) return;

        Intent intent = new Intent(context, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        intent.putExtra("deepLink", "referral");
        intent.putExtra("notifType", "referral_inactive");

        PendingIntent pi = PendingIntent.getActivity(context, NOTIF_REFERRAL_INACTIVE,
                intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        String text = inactiveCount > 1
                ? inactiveCount + " of your referrals are inactive. Remind them to mine"
                : referralName + " hasn't mined today. Send them a reminder";

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_REFERRAL)
                .setSmallIcon(R.drawable.ic_stat_lynx)
                .setContentTitle("Referral Activity Alert")
                .setContentText(text)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .setColor(Color.parseColor("#00BCD4"));

        safeSend(NOTIF_REFERRAL_INACTIVE, builder, "referral_inactive");
    }

    /**
     * New Squad Member Joined — one distinct event per referral, so this intentionally
     * skips the canSend() per-type debounce (that would wrongly suppress a second friend's
     * join if it lands within the same window). Already capped globally by
     * NotificationOrchestrator's 2/24h gate and deduped by notificationId upstream.
     */
    public void showReferralJoined(String inviteeUsername) {
        Intent intent = new Intent(context, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        intent.putExtra("deepLink", "referral");
        intent.putExtra("notifType", "referral_joined");

        PendingIntent pi = PendingIntent.getActivity(context, NOTIF_REFERRAL_JOINED,
                intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        String text = inviteeUsername + " joined your Lynx Squad. Invite more friends before the next rate halving.";

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_REFERRAL)
                .setSmallIcon(R.drawable.ic_stat_lynx)
                .setContentTitle("New Squad Member Joined")
                .setContentText(text)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .setColor(Color.parseColor("#F2542D"));

        safeSend(NOTIF_REFERRAL_JOINED, builder, "referral_joined");
    }

    /** Day-3 verified referral — same one-event-per-referral reasoning as showReferralJoined(). */
    public void showReferralVerified(String inviteeUsername) {
        Intent intent = new Intent(context, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        intent.putExtra("deepLink", "referral");
        intent.putExtra("notifType", "referral_verified");

        PendingIntent pi = PendingIntent.getActivity(context, NOTIF_REFERRAL_VERIFIED,
                intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        String text = inviteeUsername + " is now Verified — your +5% Squad Boost is locked in";

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_REFERRAL)
                .setSmallIcon(R.drawable.ic_stat_lynx)
                .setContentTitle("Squad Boost Locked In")
                .setContentText(text)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .setColor(Color.parseColor("#F2542D"));

        safeSend(NOTIF_REFERRAL_VERIFIED, builder, "referral_verified");
    }

    /**
     * Inactivity lock warning.
     */
    public void showInactivityLockWarning(int hoursUntilLock) {
        if (!canSend("inactivity_lock", MIN_INTERVAL_DAILY_MS)) return;

        Intent intent = new Intent(context, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        intent.putExtra("deepLink", "mining_claim");
        intent.putExtra("notifType", "inactivity_lock");

        PendingIntent pi = PendingIntent.getActivity(context, NOTIF_INACTIVITY_LOCK,
                intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_DAILY_REMINDER)
                .setSmallIcon(R.drawable.ic_stat_lynx)
                .setContentTitle("Session Lock Warning")
                .setContentText("Your session will be locked in " + hoursUntilLock + "h due to inactivity")
                .setStyle(new NotificationCompat.BigTextStyle()
                        .bigText("You haven't earned in a while. Your account will be locked in " +
                                hoursUntilLock + " hours if you don't start a mining session. " +
                                "Tap now to keep your account active and your streak alive"))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .setColor(Color.parseColor("#F44336"));

        safeSend(NOTIF_INACTIVITY_LOCK, builder, "inactivity_lock");
    }

    // ═══════════ ANTI-SPAM LOGIC ═══════════

    /**
     * Check if we can send this notification type based on cooldown + daily cap.
     */
    private boolean canSend(String type, long minIntervalMs) {
        long now = System.currentTimeMillis();

        // Check per-type cooldown
        long lastSent = prefs.getLong("last_sent_" + type, 0);
        if (now - lastSent < minIntervalMs) {
            Log.d(TAG, "Notification suppressed (cooldown): " + type);
            return false;
        }

        // Check daily cap
        String today = String.valueOf(now / (24 * 60 * 60 * 1000));
        String lastDay = prefs.getString("notif_day", "");
        int dailyCount = prefs.getInt("daily_count", 0);

        if (!today.equals(lastDay)) {
            // New day, reset counter
            prefs.edit()
                    .putString("notif_day", today)
                    .putInt("daily_count", 0)
                    .apply();
            dailyCount = 0;
        }

        if (dailyCount >= MAX_DAILY_NOTIFICATIONS) {
            Log.d(TAG, "Notification suppressed (daily cap): " + type);
            return false;
        }

        // Check dedup: same notification ID in last 5 minutes
        Set<String> recentIds = prefs.getStringSet("recent_notifs", new HashSet<>());
        String dedupKey = type + "_" + (now / (5 * 60 * 1000)); // 5 min bucket
        if (recentIds.contains(dedupKey)) {
            Log.d(TAG, "Notification suppressed (dedup): " + type);
            return false;
        }

        return true;
    }

    /**
     * Safely send notification with permission check + analytics tracking.
     */
    private void safeSend(int notifId, NotificationCompat.Builder builder, String type) {
        try {
            // POST_NOTIFICATIONS is only a runtime permission on API 33+. On API 24-32 it does not
            // exist, so checkSelfPermission() always reports DENIED there - checking it
            // unconditionally silently dropped every notification on Android 12 and below.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                    && ActivityCompat.checkSelfPermission(context,
                    android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                Log.w(TAG, "POST_NOTIFICATIONS permission not granted");
                return;
            }
            if (!notifManager.areNotificationsEnabled()) {
                Log.w(TAG, "Notifications disabled for app in system settings");
                return;
            }
            // Channels are normally created in the constructor; re-assert them cheaply in case the
            // process was started for background work before anything else touched this helper.
            createAllChannels();

            notifManager.notify(notifId, builder.build());

            // Record send time + increment daily count
            long now = System.currentTimeMillis();
            int dailyCount = prefs.getInt("daily_count", 0);
            Set<String> recentIds = new HashSet<>(prefs.getStringSet("recent_notifs", new HashSet<>()));
            String dedupKey = type + "_" + (now / (5 * 60 * 1000));
            recentIds.add(dedupKey);

            // Keep only recent dedup keys (last 20)
            if (recentIds.size() > 20) {
                recentIds.clear();
                recentIds.add(dedupKey);
            }

            prefs.edit()
                    .putLong("last_sent_" + type, now)
                    .putInt("daily_count", dailyCount + 1)
                    .putStringSet("recent_notifs", recentIds)
                    .apply();

            Log.d(TAG, "Notification sent: " + type + " (id=" + notifId + ")");
        } catch (SecurityException e) {
            Log.e(TAG, "Permission denied for notification: " + type, e);
        } catch (Exception e) {
            Log.e(TAG, "Failed to send notification: " + type, e);
        }
    }

    /**
     * Cancel a specific notification.
     */
    public void cancel(int notifId) {
        notifManager.cancel(notifId);
    }

    /**
     * Cancel all notifications.
     */
    public void cancelAll() {
        notifManager.cancelAll();
    }

    /**
     * Creates an in-app notification in Firebase and updates the user's unread count
     */
    public static void createInAppNotification(String userId, String type, String title, String message, String actionType, String actionLabel) {
        if (userId == null || userId.isEmpty()) return;
        try {
            com.google.firebase.database.DatabaseReference usersRef = com.google.firebase.database.FirebaseDatabase.getInstance().getReference("users").child(userId);
            com.google.firebase.database.DatabaseReference notifsRef = usersRef.child("notifications");
            String notifId = notifsRef.push().getKey();
            if (notifId == null) notifId = String.valueOf(System.currentTimeMillis());

            NotificationInfo info = new NotificationInfo(
                    notifId,
                    type,
                    title,
                    message,
                    "system",
                    "Lynx Network",
                    System.currentTimeMillis(),
                    false,
                    actionType,
                    actionLabel
            );

            notifsRef.child(notifId).setValue(info).addOnSuccessListener(aVoid -> {
                usersRef.child("unreadNotifications").addListenerForSingleValueEvent(new com.google.firebase.database.ValueEventListener() {
                    @Override
                    public void onDataChange(@NonNull com.google.firebase.database.DataSnapshot snapshot) {
                        Integer count = snapshot.getValue(Integer.class);
                        if (count == null) count = 0;
                        usersRef.child("unreadNotifications").setValue(count + 1);
                    }

                    @Override
                    public void onCancelled(@NonNull com.google.firebase.database.DatabaseError error) {}
                });
            });
        } catch (Exception e) {
            Log.e(TAG, "Error creating in-app notification", e);
        }
    }

    public static void resetInstance() {
        instance = null;
    }

    // ═══════════ NEW ADVANCED NOTIFICATION BUILDERS ═══════════

    /**
     * Session Started notification — fires when user taps "Start 24h Cloud Session".
     */
    public void showSessionStarted() {
        if (!canSend("session_started", 30000L)) return;

        Intent intent = new Intent(context, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        intent.putExtra("deepLink", "home");
        intent.putExtra("target_tab", R.id.navHome);
        intent.putExtra("notifType", "session_started");

        PendingIntent pi = PendingIntent.getActivity(context, NOTIF_SESSION_START,
                intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_SESSION)
                .setSmallIcon(R.drawable.ic_stat_lynx)
                .setContentTitle(context.getString(R.string.notif_session_start_title))
                .setContentText(context.getString(R.string.notif_session_start_body))
                .setStyle(new NotificationCompat.BigTextStyle()
                        .bigText(context.getString(R.string.notif_session_start_body) +
                                " Keep the app running or close it — mining continues in the cloud."))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .setColor(Color.parseColor("#00D4AA"));

        safeSend(NOTIF_SESSION_START, builder, "session_started");
    }

    /**
     * Session Complete notification — fires when the 24h session ends.
     */
    public void showSessionComplete(double earnedAmount) {
        if (!canSend("session_complete", MIN_INTERVAL_MINING_MS)) return;

        String formattedAmount = String.format(java.util.Locale.US, "%.2f", earnedAmount);

        Intent intent = new Intent(context, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        intent.putExtra("deepLink", "mining_claim");
        intent.putExtra("target_tab", R.id.navMining);
        intent.putExtra("notifType", "session_complete");

        PendingIntent pi = PendingIntent.getActivity(context, NOTIF_SESSION_END,
                intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_SESSION)
                .setSmallIcon(R.drawable.ic_stat_lynx)
                .setContentTitle(context.getString(R.string.notif_session_end_title))
                .setContentText(earnedAmount > 0 ? "About " + formattedAmount + " LYX credited automatically. Start your next session" : "Your LYX was credited automatically. Start your next session")
                .setStyle(new NotificationCompat.BigTextStyle()
                        .bigText(earnedAmount > 0
                                ? "Your 24-hour session finished: about " + formattedAmount + " LYX was credited automatically. Start a new session now to keep your streak alive."
                                : "Your 24-hour session finished and your LYX was credited automatically. Start a new session now to keep your streak alive."))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .addAction(R.drawable.ic_stat_lynx, "Start next session",
                        StartSessionReceiver.pendingIntent(context, NOTIF_SESSION_END))
                .setColor(Color.parseColor("#00D4AA"))
                .setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION))
                .setVibrate(new long[]{0, 300, 100, 300});

        safeSend(NOTIF_SESSION_END, builder, "session_complete");
    }

    /**
     * Streak Rescue notification — fires when streak is about to expire.
     */
    public void showStreakRescue(int currentStreak) {
        if (!canSend("streak_rescue", MIN_INTERVAL_DAILY_MS)) return;

        Intent intent = new Intent(context, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        intent.putExtra("deepLink", "home");
        intent.putExtra("target_tab", R.id.navHome);
        intent.putExtra("notifType", "streak_rescue");

        PendingIntent pi = PendingIntent.getActivity(context, NOTIF_STREAK_RESCUE,
                intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_STREAK)
                .setSmallIcon(R.drawable.ic_stat_lynx)
                .setContentTitle(context.getString(R.string.notif_streak_rescue_title))
                .setContentText("You have a " + currentStreak + " day streak. Start mining now")
                .setStyle(new NotificationCompat.BigTextStyle()
                        .bigText("Your " + currentStreak + "-day streak is about to break " +
                                "Start a mining session now to keep it alive and keep earning bonuses."))
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .setColor(Color.parseColor("#FFD700"))
                .setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION))
                .setVibrate(new long[]{0, 250, 100, 250});

        safeSend(NOTIF_STREAK_RESCUE, builder, "streak_rescue");
    }

    /**
     * Network News notification — fires for server-broadcast news.
     */
    public void showNetworkNews(String title, String body) {
        if (!canSend("network_news", 24 * 60 * 60 * 1000L)) return;

        Intent intent = new Intent(context, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        intent.putExtra("deepLink", "news");
        intent.putExtra("target_tab", R.id.navHome);
        intent.putExtra("notifType", "network_news");

        PendingIntent pi = PendingIntent.getActivity(context, NOTIF_NETWORK_NEWS,
                intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_NEWS)
                .setSmallIcon(R.drawable.ic_stat_lynx)
                .setContentTitle(title != null ? title : context.getString(R.string.notif_network_news_title))
                .setContentText(body != null ? body : "")
                .setStyle(new NotificationCompat.BigTextStyle()
                        .bigText(body != null ? body : ""))
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .setColor(Color.parseColor("#5856D6"));

        safeSend(NOTIF_NETWORK_NEWS, builder, "network_news");
    }

    /**
     * Season Rollover notification — fires when a new season begins.
     */
    public void showSeasonRollover(int newSeason) {
        if (!canSend("season_rollover", 24 * 60 * 60 * 1000L)) return;

        Intent intent = new Intent(context, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        intent.putExtra("deepLink", "home");
        intent.putExtra("target_tab", R.id.navProfile);
        intent.putExtra("notifType", "season_rollover");

        PendingIntent pi = PendingIntent.getActivity(context, NOTIF_SEASON_ROLLOVER,
                intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_NEWS)
                .setSmallIcon(R.drawable.ic_stat_lynx)
                .setContentTitle(context.getString(R.string.notif_season_rollover_title))
                .setContentText("Season " + newSeason + " has begun. Your legacy balance is preserved.")
                .setStyle(new NotificationCompat.BigTextStyle()
                        .bigText("Season " + newSeason + " has begun. Your legacy balance is preserved " +
                                "and will never be reset. Start mining in the new season to earn rewards."))
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .setColor(Color.parseColor("#5856D6"));

        safeSend(NOTIF_SEASON_ROLLOVER, builder, "season_rollover");
    }

    // ═══════════ SWITCH GUARD ═══════════

    /**
     * Returns true if the user has enabled the switch for this notification channel.
     * Maps channel IDs to preference keys.
     */
    private static boolean isSwitchEnabled(Context context, String channelId) {
        String key;
        switch (channelId) {
            case CHANNEL_SESSION:
                key = NotificationPreferenceManager.KEY_NOTIF_SESSION;
                break;
            case CHANNEL_STREAK:
                key = NotificationPreferenceManager.KEY_NOTIF_STREAK;
                break;
            case CHANNEL_SQUAD:
            case CHANNEL_REFERRAL:
                key = NotificationPreferenceManager.KEY_NOTIF_SQUAD;
                break;
            case CHANNEL_NEWS:
            default:
                key = NotificationPreferenceManager.KEY_NOTIF_NEWS;
                break;
        }
        return NotificationPreferenceManager.isEnabled(context, key);
    }

    // ═══════════ NEW ADVANCED NOTIFICATION BUILDERS ═══════════

    /**
     * Session Ready notification — fires when a new 24h session can be started
     * (previous session completed, user is idle).
     * Channel: channel_session (switch: notif_session)
     */
    public void showSessionReadyNudge() {
        if (!isSwitchEnabled(context, CHANNEL_SESSION)) return;
        if (!canSend("session_ready", 30000L)) return;

        Intent intent = new Intent(context, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        intent.putExtra("deepLink", "home");
        intent.putExtra("target_tab", R.id.navHome);
        intent.putExtra("notifType", "session_ready");

        PendingIntent pi = PendingIntent.getActivity(context, NOTIF_SESSION_READY,
                intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_SESSION)
                .setSmallIcon(R.drawable.ic_stat_lynx)
                .setContentTitle(context.getString(R.string.notif_session_ready_title))
                .setContentText(context.getString(R.string.notif_session_ready_body))
                .setStyle(new NotificationCompat.BigTextStyle()
                        .bigText(context.getString(R.string.notif_session_ready_body) +
                                " Your daily session and daily 2x speed boosts are ready."))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .setColor(Color.parseColor("#00D4AA"));

        safeSend(NOTIF_SESSION_READY, builder, "session_ready");
    }

    /**
     * Inactivity FOMO nudge — tiered copy based on hours inactive.
     * Channel: channel_session (switch: notif_session)
     * Max 1 per 24h per user enforced by caller (Cloud Function) + canSend cooldown.
     */
    public void showInactivityFomoNudge(int hoursInactive) {
        if (!isSwitchEnabled(context, CHANNEL_SESSION)) return;

        String typeKey = "inactivity_fomo_" + hoursInactive;
        if (!canSend(typeKey, 24 * 60 * 60 * 1000L)) return;

        Intent intent = new Intent(context, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        intent.putExtra("deepLink", "home");
        intent.putExtra("target_tab", R.id.navHome);
        intent.putExtra("notifType", typeKey);

        PendingIntent pi = PendingIntent.getActivity(context,
                hoursInactive == 24 ? NOTIF_INACTIVITY_FOMO_24H :
                hoursInactive == 48 ? NOTIF_INACTIVITY_FOMO_48H : NOTIF_INACTIVITY_FOMO_72H,
                intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        String title;
        String body;
        String bigText;
        int color;

        if (hoursInactive >= 72) {
            title = context.getString(R.string.notif_fomo_72h_title);
            body = context.getString(R.string.notif_fomo_72h_body);
            bigText = context.getString(R.string.notif_fomo_72h_bigtext);
            color = Color.parseColor("#F44336");
        } else if (hoursInactive >= 48) {
            title = context.getString(R.string.notif_fomo_48h_title);
            body = context.getString(R.string.notif_fomo_48h_body);
            bigText = context.getString(R.string.notif_fomo_48h_bigtext);
            color = Color.parseColor("#FF9800");
        } else {
            title = context.getString(R.string.notif_fomo_24h_title);
            body = context.getString(R.string.notif_fomo_24h_body);
            bigText = context.getString(R.string.notif_fomo_24h_bigtext);
            color = Color.parseColor("#00D4AA");
        }

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_SESSION)
                .setSmallIcon(R.drawable.ic_stat_lynx)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(bigText))
                .setPriority(hoursInactive >= 48 ? NotificationCompat.PRIORITY_HIGH : NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .setColor(color)
                .setVibrate(new long[]{0, 300, 100, 300});

        int notifId = hoursInactive == 24 ? NOTIF_INACTIVITY_FOMO_24H :
                hoursInactive == 48 ? NOTIF_INACTIVITY_FOMO_48H : NOTIF_INACTIVITY_FOMO_72H;
        safeSend(notifId, builder, typeKey);
    }

    /**
     * Bonus / Milestone Alert — notifies when a bonus window or streak milestone
     * is ready to claim.
     * Channel: channel_news (switch: notif_news)
     */
    public void showBonusMilestoneAlert(String title, String body) {
        if (!isSwitchEnabled(context, CHANNEL_NEWS)) return;
        if (!canSend("bonus_milestone", 6 * 60 * 60 * 1000L)) return;

        Intent intent = new Intent(context, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        intent.putExtra("deepLink", "home");
        intent.putExtra("target_tab", R.id.navHome);
        intent.putExtra("notifType", "bonus_milestone");

        PendingIntent pi = PendingIntent.getActivity(context, NOTIF_BONUS_MILESTONE,
                intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_NEWS)
                .setSmallIcon(R.drawable.ic_stat_lynx)
                .setContentTitle(title != null ? title : context.getString(R.string.notif_bonus_milestone_title))
                .setContentText(body != null ? body : context.getString(R.string.notif_bonus_milestone_body))
                .setStyle(new NotificationCompat.BigTextStyle()
                        .bigText(body != null ? body : context.getString(R.string.notif_bonus_milestone_body)))
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .setColor(Color.parseColor("#5856D6"));

        safeSend(NOTIF_BONUS_MILESTONE, builder, "bonus_milestone");
    }

    /**
     * High-importance announcement or weekly/monthly squad highlight notification.
     * Routes directly to AnnouncementsActivity or SquadLeaderboardActivity based on target.
     */
    public void showAnnouncementNotification(String title, String body, String target, int notifId) {
        if (!isSwitchEnabled(context, CHANNEL_NEWS)) return;

        Intent intent;
        if ("squad_leaderboard".equalsIgnoreCase(target)) {
            intent = new Intent(context, SquadLeaderboardActivity.class);
        } else if ("announcements".equalsIgnoreCase(target)) {
            intent = new Intent(context, AnnouncementsActivity.class);
        } else {
            intent = new Intent(context, MainActivity.class);
        }
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        if (target != null && !target.trim().isEmpty()) {
            intent.putExtra("target", target.trim());
        }
        intent.putExtra("notifType", "announcement");

        int resolvedId = notifId > 0 ? notifId : NOTIF_ANNOUNCEMENTS;
        PendingIntent pi;
        if ("squad_leaderboard".equalsIgnoreCase(target) || "announcements".equalsIgnoreCase(target)) {
            androidx.core.app.TaskStackBuilder stackBuilder = androidx.core.app.TaskStackBuilder.create(context);
            stackBuilder.addNextIntent(new Intent(context, MainActivity.class)
                    .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
            stackBuilder.addNextIntent(intent);
            pi = stackBuilder.getPendingIntent(resolvedId,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        } else {
            pi = PendingIntent.getActivity(context, resolvedId,
                    intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        }

        String safeTitle = (title != null && !title.trim().isEmpty())
                ? title.trim() : "Lynx Network Announcement";
        String safeBody = (body != null && !body.trim().isEmpty())
                ? body.trim() : "Tap to view the latest Season 2 update";

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_ANNOUNCEMENTS)
                .setSmallIcon(R.drawable.ic_stat_lynx)
                .setContentTitle(safeTitle)
                .setContentText(safeBody)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(safeBody))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .setColor(Color.parseColor("#FF6B00"))
                .setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION))
                .setVibrate(new long[]{0, 250, 100, 250});

        safeSend(resolvedId, builder, "announcement_" + resolvedId);
    }
}

