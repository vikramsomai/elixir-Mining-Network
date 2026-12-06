package network.lynx.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;

import java.util.Map;

/**
 * LynxFirebaseMessagingService — Handles all FCM messages (foreground + background).
 *
 * Message Types (via data payload):
 *  1. mining_complete   → Mining session finished
 *  2. boost_expiring    → Boost about to expire
 *  3. daily_reminder    → 24h inactivity reminder
 *  4. app_update        → New version available
 *  5. turbo_hour        → Special boost hour started
 *  6. offerwall_task    → New earning opportunity
 *  7. referral_inactive → Referral team member inactive
 *  8. inactivity_lock   → Mining lock warning
 *  9. custom            → Custom server message
 *
 * Architecture:
 * - Uses DATA-ONLY payloads for guaranteed background delivery
 * - Firebase notification payloads are NOT used (they don't trigger onMessageReceived
 *   when app is killed)
 * - All display logic goes through NotificationHelper
 * - Deep link info is embedded in data payload
 * - Deduplication via notification tracking in Firestore
 */
public class LynxFirebaseMessagingService extends FirebaseMessagingService {
    private static final String TAG = "LynxFCMService";

    @Override
    public void onNewToken(@NonNull String token) {
        super.onNewToken(token);
        Log.d(TAG, "FCM token refreshed");

        // Store the new token
        FCMTokenManager.getInstance(getApplicationContext()).onTokenReceived(token);
    }

    @Override
    public void onMessageReceived(@NonNull RemoteMessage remoteMessage) {
        super.onMessageReceived(remoteMessage);
        Log.d(TAG, "FCM message received from: " + remoteMessage.getFrom());

        // Process data payload (works in background + foreground)
        Map<String, String> data = remoteMessage.getData();
        if (data.isEmpty()) {
            // Fallback: if server sent notification payload instead of data
            if (remoteMessage.getNotification() != null) {
                handleNotificationPayload(remoteMessage.getNotification());
            }
            return;
        }

        String type = data.get("type");
        String target = data.get("target");
        String notificationId = data.get("notificationId");

        if (type == null && target != null && !target.trim().isEmpty()) {
            type = "announcement";
        }

        if (type == null) {
            if (remoteMessage.getNotification() != null) {
                handleNotificationPayload(remoteMessage.getNotification());
                return;
            }
            Log.w(TAG, "FCM message missing 'type' and 'target' field");
            return;
        }

        // Deduplication check
        if (notificationId != null && isDuplicate(notificationId)) {
            Log.d(TAG, "Duplicate notification suppressed: " + notificationId);
            return;
        }

        // Track this notification
        if (notificationId != null) {
            markNotificationReceived(notificationId);
        }

        // Route to appropriate handler
        NotificationHelper helper = NotificationHelper.getInstance(getApplicationContext());

        // Phase 2: unified frequency cap + dedupe across all notification senders.
        // Exempt critical user-triggered session completion alerts and broadcast announcements.
        boolean isBroadcastAnnouncement = "announcement".equalsIgnoreCase(type)
                || "announcements".equalsIgnoreCase(type)
                || "squad_leaderboard".equalsIgnoreCase(type)
                || (target != null && !target.trim().isEmpty());
        String gateId = notificationId != null ? notificationId : type;
        if (!"mining_complete".equals(type)
                && !isBroadcastAnnouncement
                && !NotificationOrchestrator.getInstance(getApplicationContext()).tryNotify(gateId)) {
            Log.d(TAG, "Notification suppressed by orchestrator: " + gateId);
            return;
        }

        switch (type) {
            case "mining_complete":
                handleMiningComplete(data, helper);
                break;

            case "boost_expiring":
                handleBoostExpiring(data, helper);
                break;

            case "daily_reminder":
                handleDailyReminder(data, helper);
                break;

            case "app_update":
                handleAppUpdate(data, helper);
                break;

            case "turbo_hour":
                handleTurboHour(data, helper);
                break;

            case "offerwall_task":
                handleOfferwallTask(data, helper);
                break;

            case "referral_inactive":
                handleReferralInactive(data, helper);
                break;

            case "inactivity_lock":
                handleInactivityLock(data, helper);
                break;

            case "squad_ping":
                handleSquadPing(data, helper);
                break;

            case "referral_joined":
                handleReferralJoined(data, helper);
                break;

            case "referral_verified":
                handleReferralVerified(data, helper);
                break;

            case "network_news":
                handleNetworkNews(data, helper, remoteMessage.getNotification());
                break;

            case "announcement":
            case "announcements":
            case "squad_leaderboard":
            case "weekly_reward":
            case "monthly_reward":
                handleAnnouncementTarget(data, helper, remoteMessage.getNotification());
                break;

            case "season_rollover":
                handleSeasonRollover(data, helper);
                break;

            case "inactivity_fomo_24h":
                helper.showInactivityFomoNudge(24);
                break;

            case "inactivity_fomo_48h":
                helper.showInactivityFomoNudge(48);
                break;

            case "inactivity_fomo_72h":
                helper.showInactivityFomoNudge(72);
                break;

            case "bonus_milestone":
                helper.showBonusMilestoneAlert(data.get("title"), data.get("body"));
                break;

            case "custom":
                handleCustomMessage(data, helper);
                break;

            default:
                Log.w(TAG, "Unknown notification type: " + type);
        }

        // Store notification in user's notification inbox
        storeNotificationInFirebase(data);
    }

    // ═══════════ MESSAGE HANDLERS ═══════════

    private void handleMiningComplete(Map<String, String> data, NotificationHelper helper) {
        double earned = parseDouble(data.get("earnedAmount"), 0);
        helper.showMiningComplete(earned);
        Log.d(TAG, "Mining complete notification: earned=" + earned);
    }

    private void handleBoostExpiring(Map<String, String> data, NotificationHelper helper) {
        String boostName = data.getOrDefault("boostName", "Mining Boost");
        long minutesLeft = parseLong(data.get("minutesRemaining"), 5);
        helper.showBoostExpiring(boostName, minutesLeft);
    }

    private void handleDailyReminder(Map<String, String> data, NotificationHelper helper) {
        int streak = parseInt(data.get("currentStreak"), 0);
        helper.showDailyReminder(streak);
    }

    private void handleAppUpdate(Map<String, String> data, NotificationHelper helper) {
        String version = data.getOrDefault("newVersion", "");
        String changelog = data.get("changelog");
        helper.showAppUpdate(version, changelog);
    }

    private void handleTurboHour(Map<String, String> data, NotificationHelper helper) {
        helper.showTurboHourStarted();
    }

    private void handleOfferwallTask(Map<String, String> data, NotificationHelper helper) {
        String taskTitle = data.getOrDefault("taskTitle", "New earning opportunity");
        double reward = parseDouble(data.get("rewardAmount"), 10);
        helper.showOfferwallTask(taskTitle, reward);
    }

    private void handleReferralInactive(Map<String, String> data, NotificationHelper helper) {
        String referralName = data.getOrDefault("referralName", "A referral");
        int inactiveCount = parseInt(data.get("inactiveCount"), 1);
        helper.showReferralInactive(referralName, inactiveCount);
    }

    private void handleInactivityLock(Map<String, String> data, NotificationHelper helper) {
        int hoursLeft = parseInt(data.get("hoursUntilLock"), 24);
        helper.showInactivityLockWarning(hoursLeft);
    }

    private void handleCustomMessage(Map<String, String> data, NotificationHelper helper) {
        String target = data.get("target");
        if ("announcements".equalsIgnoreCase(target) || "squad_leaderboard".equalsIgnoreCase(target)) {
            handleAnnouncementTarget(data, helper, null);
            return;
        }
        // For admin-sent custom messages
        String title = data.getOrDefault("title", "Lynx Network");
        String body = data.getOrDefault("body", "");

        if (body != null && !body.isEmpty()) {
            Context ctx = getApplicationContext();
            android.app.PendingIntent pi = android.app.PendingIntent.getActivity(
                    ctx, 9999,
                    new android.content.Intent(ctx, MainActivity.class)
                            .setFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK |
                                    android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP)
                            .putExtra("deepLink", data.getOrDefault("deepLink", "home")),
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT |
                            android.app.PendingIntent.FLAG_IMMUTABLE);

            androidx.core.app.NotificationCompat.Builder builder =
                    new androidx.core.app.NotificationCompat.Builder(ctx,
                            NotificationHelper.CHANNEL_ENGAGEMENT)
                            .setSmallIcon(R.drawable.ic_stat_lynx)
                            .setContentTitle(title)
                            .setContentText(body)
                            .setPriority(androidx.core.app.NotificationCompat.PRIORITY_DEFAULT)
                            .setAutoCancel(true)
                            .setContentIntent(pi);

            try {
                androidx.core.app.NotificationManagerCompat.from(ctx)
                        .notify(9999, builder.build());
            } catch (SecurityException e) {
                Log.e(TAG, "No notification permission", e);
            }
        }
    }

    private void handleReferralJoined(Map<String, String> data, NotificationHelper helper) {
        String inviteeUsername = data.getOrDefault("inviteeUsername", "A new pioneer");
        helper.showReferralJoined(inviteeUsername);
        Log.d(TAG, "Referral joined notification: " + inviteeUsername);
    }

    private void handleReferralVerified(Map<String, String> data, NotificationHelper helper) {
        String inviteeUsername = data.getOrDefault("inviteeUsername", "Your friend");
        helper.showReferralVerified(inviteeUsername);
        Log.d(TAG, "Referral verified notification: " + inviteeUsername);
    }

    private void handleSquadPing(Map<String, String> data, NotificationHelper helper) {
        String pingMessage = data.getOrDefault("message", "A squad teammate pinged you to resume mining");
        helper.showSquadPingReceived(pingMessage);
        Log.d(TAG, "Squad ping notification: " + pingMessage);
    }

    private void handleNetworkNews(Map<String, String> data, NotificationHelper helper,
                                   RemoteMessage.Notification fallbackNotification) {
        String target = data.get("target");
        if ("announcements".equalsIgnoreCase(target) || "squad_leaderboard".equalsIgnoreCase(target)) {
            handleAnnouncementTarget(data, helper, fallbackNotification);
            return;
        }
        String title = data.get("title");
        if (title == null && fallbackNotification != null) title = fallbackNotification.getTitle();
        if (title == null) title = "Lynx Network News";
        String body = data.get("body");
        if (body == null && fallbackNotification != null) body = fallbackNotification.getBody();
        helper.showNetworkNews(title, body != null ? body : "");
        Log.d(TAG, "Network news notification: " + title);
    }

    private void handleAnnouncementTarget(Map<String, String> data, NotificationHelper helper,
                                          RemoteMessage.Notification fallbackNotification) {
        String title = data.get("title");
        if ((title == null || title.trim().isEmpty()) && fallbackNotification != null) {
            title = fallbackNotification.getTitle();
        }
        String body = data.get("body");
        if ((body == null || body.trim().isEmpty()) && fallbackNotification != null) {
            body = fallbackNotification.getBody();
        }
        String target = data.get("target");
        if (target == null || target.trim().isEmpty()) {
            String type = data.get("type");
            target = "squad_leaderboard".equalsIgnoreCase(type) ? "squad_leaderboard" : "announcements";
        }
        String notifIdStr = data.get("notificationId");
        int notifId = notifIdStr != null && !notifIdStr.isEmpty()
                ? (NotificationHelper.NOTIF_ANNOUNCEMENTS + Math.abs(notifIdStr.hashCode() % 500))
                : NotificationHelper.NOTIF_ANNOUNCEMENTS;
        helper.showAnnouncementNotification(title, body, target, notifId);
        Log.d(TAG, "Announcement notification routed: target=" + target);
    }

    private void handleSeasonRollover(Map<String, String> data, NotificationHelper helper) {
        int newSeason = parseInt(data.get("newSeason"), 2);
        helper.showSeasonRollover(newSeason);
        Log.d(TAG, "Season rollover notification: season=" + newSeason);
    }

    /**
     * Fallback handler for notification payloads (when server sends notification instead of data).
     * This only works when app is in foreground.
     */
    private void handleNotificationPayload(RemoteMessage.Notification notification) {
        Log.d(TAG, "Handling notification payload (foreground only)");

        String title = notification.getTitle();
        String body = notification.getBody();

        if (title != null && body != null) {
            Context ctx = getApplicationContext();
            android.app.PendingIntent pi = android.app.PendingIntent.getActivity(
                    ctx, 8888,
                    new android.content.Intent(ctx, MainActivity.class)
                            .setFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT |
                            android.app.PendingIntent.FLAG_IMMUTABLE);

            androidx.core.app.NotificationCompat.Builder builder =
                    new androidx.core.app.NotificationCompat.Builder(ctx,
                            NotificationHelper.CHANNEL_ENGAGEMENT)
                            .setSmallIcon(R.drawable.ic_stat_lynx)
                            .setContentTitle(title)
                            .setContentText(body)
                            .setPriority(androidx.core.app.NotificationCompat.PRIORITY_DEFAULT)
                            .setAutoCancel(true)
                            .setContentIntent(pi);

            try {
                androidx.core.app.NotificationManagerCompat.from(ctx)
                        .notify(8888, builder.build());
            } catch (SecurityException e) {
                Log.e(TAG, "No notification permission", e);
            }
        }
    }

    // ═══════════ DEDUPLICATION ═══════════

    private boolean isDuplicate(String notificationId) {
        SharedPreferences prefs = getApplicationContext().getSharedPreferences("fcm_dedup", Context.MODE_PRIVATE);
        return prefs.getBoolean("notif_" + notificationId, false);
    }

    private void markNotificationReceived(String notificationId) {
        SharedPreferences prefs = getApplicationContext().getSharedPreferences("fcm_dedup", Context.MODE_PRIVATE);
        prefs.edit().putBoolean("notif_" + notificationId, true).apply();

        // Clean up old entries periodically (keep last 200)
        int count = prefs.getInt("dedup_count", 0) + 1;
        if (count > 200) {
            prefs.edit().clear().putInt("dedup_count", 0).apply();
        } else {
            prefs.edit().putInt("dedup_count", count).apply();
        }
    }

    // ═══════════ FIREBASE NOTIFICATION INBOX ═══════════

    private void storeNotificationInFirebase(Map<String, String> data) {
        String userId = getCurrentUserId();
        if (userId == null) return;

        try {
            DatabaseReference notifRef = FirebaseDatabase.getInstance()
                    .getReference("users").child(userId).child("notificationInbox");

            Map<String, Object> notification = new java.util.HashMap<>();
            notification.put("type", data.get("type"));
            notification.put("title", data.getOrDefault("title", ""));
            notification.put("body", data.getOrDefault("body", ""));
            notification.put("receivedAt", com.google.firebase.database.ServerValue.TIMESTAMP);
            notification.put("read", false);
            notification.put("deepLink", data.getOrDefault("deepLink", "home"));

            notifRef.push().setValue(notification);
        } catch (Exception e) {
            Log.e(TAG, "Failed to store notification", e);
        }
    }

    // ═══════════ UTILS ═══════════

    private String getCurrentUserId() {
        return FirebaseAuth.getInstance().getCurrentUser() != null
                ? FirebaseAuth.getInstance().getCurrentUser().getUid()
                : null;
    }

    private double parseDouble(String value, double defaultVal) {
        try {
            return value != null ? Double.parseDouble(value) : defaultVal;
        } catch (NumberFormatException e) {
            return defaultVal;
        }
    }

    private long parseLong(String value, long defaultVal) {
        try {
            return value != null ? Long.parseLong(value) : defaultVal;
        } catch (NumberFormatException e) {
            return defaultVal;
        }
    }

    private int parseInt(String value, int defaultVal) {
        try {
            return value != null ? Integer.parseInt(value) : defaultVal;
        } catch (NumberFormatException e) {
            return defaultVal;
        }
    }
}

