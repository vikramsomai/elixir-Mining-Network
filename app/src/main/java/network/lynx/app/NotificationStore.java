package network.lynx.app;

import androidx.annotation.NonNull;

import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;

/**
 * Where in-app notifications live: /userNotifications/{uid}/{id}.
 *
 * They used to sit inside /users/{uid}/notifications, where they were about half of an active
 * user's record. Every server transaction and every full read of /users/{uid} downloaded them
 * again, so moving them out cuts that download roughly in half.
 */
final class NotificationStore {
    private NotificationStore() {}

    static DatabaseReference ref(@NonNull String uid) {
        return FirebaseDatabase.getInstance().getReference("userNotifications").child(uid);
    }

    /**
     * Call once the user is known (app start). Keeps the list synced: the offline cache could
     * otherwise answer the Notifications screen and the unread counts with a stale copy.
     * (Notifications left at the old path, users/{uid}/notifications, were moved by
     * scripts/move_history_out_of_users.js; the database rules block new writes there.)
     */
    static void start(@NonNull String uid) {
        ref(uid).keepSynced(true);
    }
}
