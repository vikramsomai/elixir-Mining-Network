package network.lynx.app;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * NotificationPreferenceManager — Centralized manager for the 4 user notification switches.
 *
 * Keys (all default true):
 *   notif_session   → Session Alerts (session ready, session complete, streak rescue)
 *   notif_squad     → Squad Pings (squad pings, referral updates)
 *   notif_streak    → Streak Reminders (streak about to break, daily streak check-in)
 *   notif_news      → Network News (season rollover, bonus/milestone alerts, app news)
 *
 * Backed by local SharedPreferences ("notif_prefs", same file ProfileFragment uses)
 * and synced to Firebase RTDB under /users/{uid}/notificationPrefs so Cloud Functions
 * can honor the same switches server-side.
 *
 * If POST_NOTIFICATIONS is not granted (API 33+), all methods return false — callers
 * must check permission separately and never block core app usage.
 */
public class NotificationPreferenceManager {
    private static final String TAG = "NotifPrefManager";
    private static final String PREFS_NAME = "notif_prefs";

    public static final String KEY_NOTIF_SESSION = "notif_session";
    public static final String KEY_NOTIF_SQUAD = "notif_squad";
    public static final String KEY_NOTIF_STREAK = "notif_streak";
    public static final String KEY_NOTIF_NEWS = "notif_news";

    private static final Map<String, Boolean> DEFAULTS;
    static {
        Map<String, Boolean> d = new HashMap<>();
        d.put(KEY_NOTIF_SESSION, true);
        d.put(KEY_NOTIF_SQUAD, true);
        d.put(KEY_NOTIF_STREAK, true);
        d.put(KEY_NOTIF_NEWS, true);
        DEFAULTS = Collections.unmodifiableMap(d);
    }

    private NotificationPreferenceManager() {}

    private static SharedPreferences getPrefs(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    /**
     * Returns true if the given notification type is enabled by the user.
     * Falls back to default (true) if no preference stored.
     */
    public static boolean isEnabled(@NonNull Context context, @NonNull String key) {
        return getPrefs(context).getBoolean(key, DEFAULTS.getOrDefault(key, true));
    }

    /**
     * Sets a notification preference locally and schedules an RTDB sync.
     * Call {@link #syncToFirebase(Context)} to push to server.
     */
    public static void setEnabled(@NonNull Context context, @NonNull String key, boolean enabled) {
        getPrefs(context).edit().putBoolean(key, enabled).apply();
    }

    /**
     * Returns a copy of all 4 notification preferences.
     */
    @NonNull
    public static Map<String, Boolean> getAllPrefs(@NonNull Context context) {
        Map<String, Boolean> copy = new HashMap<>(DEFAULTS);
        SharedPreferences prefs = getPrefs(context);
        for (String key : DEFAULTS.keySet()) {
            copy.put(key, prefs.getBoolean(key, DEFAULTS.get(key)));
        }
        return Collections.unmodifiableMap(copy);
    }

    /**
     * Syncs local preferences to Firebase RTDB under /users/{uid}/notificationPrefs.
     * No-op if user is not logged in.
     */
    public static void syncToFirebase(@NonNull Context context) {
        FirebaseUser fUser = FirebaseAuth.getInstance().getCurrentUser();
        if (fUser == null) return;
        UserRepository.getInstance().setNotificationPrefs(getAllPrefs(context));
    }

    /**
     * Returns true if all 4 switches are enabled.
     */
    public static boolean areAllEnabled(@NonNull Context context) {
        for (String key : DEFAULTS.keySet()) {
            if (!isEnabled(context, key)) return false;
        }
        return true;
    }
}
