package network.lynx.app;

import androidx.annotation.NonNull;

import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;

/**
 * Where a user's LYX ledger lives: /userLedger/{uid}/{id} (written only by Cloud Functions).
 *
 * It used to be /users/{uid}/ledger, inside the user record, so every server transaction and
 * full read of the record downloaded it again. Read it with a live listener (removed when the
 * screen closes), not a one-off read: offline persistence can answer a one-off read with a
 * stale cached copy, while a live listener updates as soon as the server answers.
 */
final class LedgerStore {
    static final int SHOW_MAX = 50;

    private LedgerStore() {}

    static DatabaseReference ref(@NonNull String uid) {
        return FirebaseDatabase.getInstance().getReference("userLedger").child(uid);
    }
}
