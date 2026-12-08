package network.lynx.app;

import android.util.Log;

import androidx.annotation.NonNull;

import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Keeps users/{uid}/notifications from growing forever: keep 30 days, at most 50 entries
 * (the Notifications screen shows the newest 50). Every read of users/{uid} downloads this
 * list, so its size multiplies the cost of those reads. Same policy as the server-side
 * cloud-functions/historyTrim.js.
 *
 * Push IDs start with 8 characters encoding their creation time, so "older than T" is a key
 * range query that never downloads the entries being kept.
 */
final class HistoryTrimmer {

    private static final String TAG = "HistoryTrimmer";
    private static final String PUSH_CHARS =
            "-0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ_abcdefghijklmnopqrstuvwxyz";
    private static final Pattern PUSH_KEY = Pattern.compile("^[-0-9A-Za-z_]{20}$");
    private static final long DAY_MS = 24L * 60L * 60L * 1000L;
    static final long NOTIFICATIONS_KEEP_MS = 30L * DAY_MS;
    static final int NOTIFICATIONS_KEEP_MAX = 50;

    private HistoryTrimmer() {}

    /** The 8-character push-ID prefix for a time: keys below it were created before it. */
    static String pushKeyPrefix(long ms) {
        long t = Math.max(0L, ms);
        char[] out = new char[8];
        for (int i = 7; i >= 0; i--) {
            out[i] = PUSH_CHARS.charAt((int) (t % 64));
            t /= 64;
        }
        return new String(out);
    }

    private static DatabaseReference notificationsRef(String uid) {
        return FirebaseDatabase.getInstance().getReference("users").child(uid).child("notifications");
    }

    /**
     * Deletes notifications older than 30 days. Call on app start: when nothing is that old
     * (the usual case) the query returns nothing and costs next to nothing.
     */
    static void trimOldNotifications(String uid) {
        if (uid == null || uid.isEmpty()) return;
        long cutoff = System.currentTimeMillis() - NOTIFICATIONS_KEEP_MS;
        deleteBefore(notificationsRef(uid), pushKeyPrefix(cutoff));
    }

    /**
     * Enforces the 50 cap. Call with the newest-50 snapshot the Notifications screen already
     * loaded: when it is full, everything older than its oldest key is deleted.
     */
    static void capNotifications(String uid, @NonNull DataSnapshot newest) {
        if (uid == null || uid.isEmpty() || newest.getChildrenCount() < NOTIFICATIONS_KEEP_MAX) return;
        String oldestKept = null;
        for (DataSnapshot c : newest.getChildren()) {
            oldestKept = c.getKey();
            break;
        }
        if (oldestKept != null) deleteBefore(notificationsRef(uid), oldestKept);
    }

    private static void deleteBefore(DatabaseReference ref, String boundaryKey) {
        try {
            ref.orderByKey().endBefore(boundaryKey).limitToFirst(500).get()
                    .addOnSuccessListener(snap -> {
                        Map<String, Object> drop = new HashMap<>();
                        for (DataSnapshot c : snap.getChildren()) {
                            String k = c.getKey();
                            if (k != null && PUSH_KEY.matcher(k).matches()) drop.put(k, null);
                        }
                        if (!drop.isEmpty()) {
                            ref.updateChildren(drop);
                            Log.d(TAG, "Trimmed " + drop.size() + " old entries from " + ref);
                        }
                    })
                    .addOnFailureListener(e -> Log.w(TAG, "Trim read failed: " + e.getMessage()));
        } catch (Exception e) {
            Log.w(TAG, "Trim failed", e);
        }
    }
}
