package network.lynx.app;

import android.util.Log;

import androidx.annotation.NonNull;

import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

import java.util.HashMap;
import java.util.Map;

/**
 * Where in-app notifications live: /userNotifications/{uid}/{id}.
 *
 * They used to sit inside /users/{uid}/notifications, where they were about half of an active
 * user's record. Every server transaction and every full read of /users/{uid} downloaded them
 * again, so moving them out cuts that download roughly in half.
 */
final class NotificationStore {
    private static final String TAG = "NotificationStore";
    private static final int MOVE_MAX = 50;  // the Notifications screen shows the newest 50

    private NotificationStore() {}

    static DatabaseReference ref(@NonNull String uid) {
        return FirebaseDatabase.getInstance().getReference("userNotifications").child(uid);
    }

    /**
     * Call once the user is known (app start). Keeps the list synced, as it was when it lived
     * inside /users/{uid} (which the app keeps a listener on): without that, the offline cache
     * can answer the Notifications screen and the unread counts with a stale copy. Then moves
     * any notifications still at the old path.
     */
    static void start(@NonNull String uid) {
        ref(uid).keepSynced(true);
        moveLegacy(uid);
    }

    private static String watchedUid;
    private static boolean moving;

    /**
     * Moves notifications at the old path (from before this version, or written later by an old
     * app version on another device) to the new one. A live listener, not a one-off read: a
     * one-off read can be answered by a stale offline-cache copy and miss them. The location
     * sits inside /users/{uid}, which the app already syncs, so this adds next to no download.
     * Each move is one atomic multi-path update: the newest 50 are copied and the old list is
     * removed in the same write, so nothing is lost or doubled.
     */
    private static synchronized void moveLegacy(@NonNull String uid) {
        if (uid.equals(watchedUid)) return;  // already watching for this user
        watchedUid = uid;
        FirebaseDatabase.getInstance().getReference("users").child(uid).child("notifications")
                .orderByKey().limitToLast(MOVE_MAX)
                .addValueEventListener(new ValueEventListener() {
                    @Override
                    public void onDataChange(@NonNull DataSnapshot snap) {
                        if (!snap.exists() || moving) return;
                        Map<String, Object> update = new HashMap<>();
                        for (DataSnapshot c : snap.getChildren()) {
                            if (c.getKey() != null && c.getValue() != null) {
                                update.put("userNotifications/" + uid + "/" + c.getKey(), c.getValue());
                            }
                        }
                        update.put("users/" + uid + "/notifications", null);
                        moving = true;
                        FirebaseDatabase.getInstance().getReference().updateChildren(update)
                                .addOnSuccessListener(v -> Log.i(TAG, "Moved " + (update.size() - 1) + " notifications"))
                                .addOnFailureListener(e -> Log.w(TAG, "Move failed, will retry", e))
                                .addOnCompleteListener(t -> moving = false);
                    }

                    @Override
                    public void onCancelled(@NonNull DatabaseError error) {
                        Log.w(TAG, "Old notifications path not readable: " + error.getMessage());
                    }
                });
    }
}
