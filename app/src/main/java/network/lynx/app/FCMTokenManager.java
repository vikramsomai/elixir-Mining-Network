package network.lynx.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.annotation.NonNull;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.firestore.FieldValue;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.messaging.FirebaseMessaging;

import java.util.HashMap;
import java.util.Map;

/**
 * FCMTokenManager — Manages FCM token lifecycle and storage.
 *
 * Responsibilities:
 * 1. Retrieve and cache FCM token
 * 2. Store token in Firestore (for Cloud Function targeting)
 * 3. Store token in Realtime DB (for quick lookups)
 * 4. Handle token refresh automatically
 * 5. Subscribe to topic channels for broadcast notifications
 *
 * Firestore path: fcmTokens/{userId}
 *   ├── token: "..."
 *   ├── platform: "android"
 *   ├── updatedAt: <server_timestamp>
 *   ├── appVersion: "4.0"
 *   └── topics: ["mining", "turbo_hour", "updates"]
 *
 * Realtime DB path: users/{userId}/fcmToken: "..."
 */
public class FCMTokenManager {
    private static final String TAG = "FCMTokenManager";
    private static final String PREFS_NAME = "fcm_token_prefs";

    // Topics for broadcast notifications
    public static final String TOPIC_ALL_USERS = "all_users";
    public static final String TOPIC_ALL_PIONEERS = "all_pioneers";
    public static final String TOPIC_TURBO_HOUR = "turbo_hour";
    public static final String TOPIC_APP_UPDATES = "app_updates";
    public static final String TOPIC_PROMOTIONS = "promotions";
    public static final String TOPIC_ANNOUNCEMENTS = "lynx_announcements";

    private static volatile FCMTokenManager instance;
    private final Context context;
    private final SharedPreferences prefs;
    private String cachedToken;

    private FCMTokenManager(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        this.cachedToken = prefs.getString("fcm_token", null);
    }

    public static FCMTokenManager getInstance(Context context) {
        if (instance == null) {
            synchronized (FCMTokenManager.class) {
                if (instance == null) {
                    instance = new FCMTokenManager(context);
                }
            }
        }
        return instance;
    }

    /**
     * Initialize token: retrieve, store, subscribe to topics.
     * Should be called after user login.
     */
    public void initializeToken() {
        FirebaseMessaging.getInstance().getToken()
                .addOnCompleteListener(task -> {
                    if (!task.isSuccessful()) {
                        Log.w(TAG, "FCM token retrieval failed", task.getException());
                        return;
                    }

                    String token = task.getResult();
                    if (token != null) {
                        onTokenReceived(token);
                    }
                });
    }

    /**
     * Handle new or refreshed token.
     * Called from both initializeToken() and LynxFirebaseMessagingService.onNewToken().
     */
    public void onTokenReceived(@NonNull String token) {
        String userId = getCurrentUserId();
        long now = System.currentTimeMillis();
        String lastUid = prefs.getString("fcm_last_uid", null);
        long lastSyncedAt = prefs.getLong("fcm_last_synced_at", 0L);
        boolean sameToken = token.equals(cachedToken);
        boolean sameUser = userId != null && userId.equals(lastUid);
        boolean withinTtl = lastSyncedAt > 0L && (now - lastSyncedAt) < 7L * 24 * 60 * 60 * 1000L;
        if (sameToken && sameUser && withinTtl) {
            return;
        }

        Log.d(TAG, "FCM Token synced: " + token.substring(0, Math.min(10, token.length())) + "...");

        // Cache locally
        cachedToken = token;
        SharedPreferences.Editor ed = prefs.edit()
                .putString("fcm_token", token)
                .putLong("fcm_last_synced_at", now);
        if (userId != null) ed.putString("fcm_last_uid", userId);
        ed.apply();

        // Store in Firebase
        storeTokenInFirestore(token);
        storeTokenInRealtimeDB(token);

        // Subscribe to global topics
        subscribeToTopics();
    }

    private void storeTokenInFirestore(@NonNull String token) {
        String userId = getCurrentUserId();
        if (userId == null) return;

        FirebaseFirestore db = FirebaseFirestore.getInstance();

        Map<String, Object> tokenData = new HashMap<>();
        tokenData.put("token", token);
        tokenData.put("platform", "android");
        tokenData.put("updatedAt", FieldValue.serverTimestamp());
        tokenData.put("appVersion", getAppVersion());
        tokenData.put("userId", userId);

        db.collection("fcmTokens").document(userId)
                .set(tokenData)
                .addOnSuccessListener(aVoid -> Log.d(TAG, "FCM token stored in Firestore"))
                .addOnFailureListener(e -> Log.e(TAG, "Failed to store token in Firestore", e));

        // Also store in user's notification preferences
        Map<String, Object> notifPrefs = new HashMap<>();
        notifPrefs.put("fcmToken", token);
        notifPrefs.put("notificationsEnabled", true);
        notifPrefs.put("lastTokenUpdate", FieldValue.serverTimestamp());

        db.collection("users").document(userId)
                .collection("settings").document("notifications")
                .set(notifPrefs, com.google.firebase.firestore.SetOptions.merge())
                .addOnFailureListener(e -> Log.e(TAG, "Failed to update notification prefs", e));
    }

    private void storeTokenInRealtimeDB(@NonNull String token) {
        String userId = getCurrentUserId();
        if (userId == null) return;

        DatabaseReference userRef = FirebaseDatabase.getInstance()
                .getReference("users").child(userId);

        Map<String, Object> updates = new HashMap<>();
        updates.put("fcmToken", token);
        updates.put("fcmTokenUpdatedAt", com.google.firebase.database.ServerValue.TIMESTAMP);

        userRef.updateChildren(updates)
                .addOnSuccessListener(aVoid -> Log.d(TAG, "FCM token stored in RTDB"))
                .addOnFailureListener(e -> Log.e(TAG, "Failed to store token in RTDB", e));
    }

    /**
     * Subscribe to relevant FCM topics for broadcast notifications.
     */
    private void subscribeToTopics() {
        FirebaseMessaging messaging = FirebaseMessaging.getInstance();

        messaging.subscribeToTopic(TOPIC_ALL_USERS)
                .addOnCompleteListener(task -> {
                    if (task.isSuccessful()) {
                        Log.d(TAG, "Subscribed to: " + TOPIC_ALL_USERS);
                    }
                });

        messaging.subscribeToTopic(TOPIC_ALL_PIONEERS)
                .addOnCompleteListener(task -> {
                    if (task.isSuccessful()) {
                        Log.d(TAG, "Subscribed to: " + TOPIC_ALL_PIONEERS);
                    }
                });

        messaging.subscribeToTopic(TOPIC_TURBO_HOUR)
                .addOnCompleteListener(task -> {
                    if (task.isSuccessful()) {
                        Log.d(TAG, "Subscribed to: " + TOPIC_TURBO_HOUR);
                    }
                });

        messaging.subscribeToTopic(TOPIC_APP_UPDATES)
                .addOnCompleteListener(task -> {
                    if (task.isSuccessful()) {
                        Log.d(TAG, "Subscribed to: " + TOPIC_APP_UPDATES);
                    }
                });

        subscribeToAnnouncementsTopic();
    }

    /**
     * Subscribes this device to the broadcast announcements & weekly/monthly reward topic.
     */
    public void subscribeToAnnouncementsTopic() {
        FirebaseMessaging.getInstance().subscribeToTopic(TOPIC_ANNOUNCEMENTS)
                .addOnCompleteListener(task -> {
                    if (task.isSuccessful()) {
                        Log.d(TAG, "Subscribed to: " + TOPIC_ANNOUNCEMENTS);
                    }
                });
    }

    /**
     * Unsubscribe from all topics (on logout).
     */
    public void unsubscribeAll() {
        FirebaseMessaging messaging = FirebaseMessaging.getInstance();
        messaging.unsubscribeFromTopic(TOPIC_ALL_USERS);
        messaging.unsubscribeFromTopic(TOPIC_ALL_PIONEERS);
        messaging.unsubscribeFromTopic(TOPIC_TURBO_HOUR);
        messaging.unsubscribeFromTopic(TOPIC_APP_UPDATES);
        messaging.unsubscribeFromTopic(TOPIC_PROMOTIONS);
        messaging.unsubscribeFromTopic(TOPIC_ANNOUNCEMENTS);

        // Clear cached token
        cachedToken = null;
        prefs.edit().remove("fcm_token").apply();

        Log.d(TAG, "Unsubscribed from all FCM topics");
    }

    /**
     * Detach this device's token from the signed-in user's server records (call on logout,
     * while still authenticated). The FCM token itself is per-device and is NOT rotated, so
     * without this the previous account's targeted pushes kept arriving on this device after
     * someone else logged in.
     */
    public void clearServerTokenForCurrentUser() {
        String userId = getCurrentUserId();
        if (userId == null) return;
        try {
            FirebaseFirestore.getInstance().collection("fcmTokens").document(userId).delete();
        } catch (Exception e) {
            Log.w(TAG, "Failed to remove Firestore token", e);
        }
        try {
            FirebaseDatabase.getInstance().getReference("users")
                    .child(userId).child("fcmToken").removeValue();
        } catch (Exception e) {
            Log.w(TAG, "Failed to remove RTDB token", e);
        }
    }

    /**
     * Delete token and remove from server (on account deletion or logout).
     */
    public void deleteToken() {
        String userId = getCurrentUserId();

        // Remove from Firestore
        if (userId != null) {
            FirebaseFirestore.getInstance().collection("fcmTokens")
                    .document(userId).delete();
        }

        // Remove from RTDB
        if (userId != null) {
            FirebaseDatabase.getInstance().getReference("users")
                    .child(userId).child("fcmToken").removeValue();
        }

        // Delete FCM token
        FirebaseMessaging.getInstance().deleteToken()
                .addOnCompleteListener(task -> {
                    Log.d(TAG, "FCM token deleted: " + task.isSuccessful());
                });

        unsubscribeAll();
    }

    public String getCachedToken() {
        return cachedToken;
    }

    private String getCurrentUserId() {
        return FirebaseAuth.getInstance().getCurrentUser() != null
                ? FirebaseAuth.getInstance().getCurrentUser().getUid()
                : null;
    }

    private String getAppVersion() {
        try {
            return context.getPackageManager()
                    .getPackageInfo(context.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "unknown";
        }
    }

    public static void resetInstance() {
        instance = null;
    }
}

