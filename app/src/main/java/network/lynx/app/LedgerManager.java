package network.lynx.app;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.MutableData;
import com.google.firebase.database.ServerValue;
import com.google.firebase.database.Transaction;

import java.util.HashMap;
import java.util.Map;

/**
 * Writes itemized LYX ledger entries under /users/{uid}/ledger and performs
 * the one-time, two-sided invite bonus atomically.
 *
 * Ledger entry types: SESSION_CLAIM, STREAK, SPIN, BOOST_MILESTONE,
 * WELCOME_GRANT, INVITE_BONUS.
 */
public final class LedgerManager {

    public static final String TYPE_SESSION_CLAIM = "SESSION_CLAIM";
    public static final String TYPE_STREAK = "STREAK";
    public static final String TYPE_SPIN = "SPIN";
    public static final String TYPE_BOOST_MILESTONE = "BOOST_MILESTONE";
    public static final String TYPE_WELCOME_GRANT = "WELCOME_GRANT";
    public static final String TYPE_INVITE_BONUS = "INVITE_BONUS";
    public static final String TYPE_STREAK_SHIELD = "STREAK_SHIELD";
    public static final String TYPE_WEEKLY_CHALLENGE = "WEEKLY_CHALLENGE";

    private static final double INVITE_BONUS_AMOUNT = 10.0;
    private static final double WELCOME_GRANT_AMOUNT = 10.0;
    private static final int LEDGER_CAP = 50;

    private static LedgerManager instance;

    private LedgerManager() {}

    public static LedgerManager getInstance() {
        if (instance == null) instance = new LedgerManager();
        return instance;
    }

    private DatabaseReference root() {
        return FirebaseDatabase.getInstance().getReference("users");
    }

    /** Appends a single ledger entry (bounded client-side read at 50). */
    public void writeEntry(@NonNull String uid, @NonNull String type,
                           double amount, @Nullable String note) {
        Map<String, Object> entry = new HashMap<>();
        entry.put("type", type);
        entry.put("amount", amount);
        entry.put("ts", ServerValue.TIMESTAMP);
        if (note != null) entry.put("note", note);
        root().child(uid).child("ledger").push().setValue(entry)
                .addOnFailureListener(e -> {
                    com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance()
                            .setCustomKey("operation", "ledger_write_entry");
                    com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance().recordException(e);
                    ToastUtils.showOnMainThread(LynxApplication.getAppContext(),
                            "Unable to sync right now. Please try again.");
                });
    }

    /**
     * One-time verified-pioneer welcome grant. Credits +10 LYX once when
     * welcomeGrantClaimed is not yet true.
     *
     * Atomic: the claimed-check and the credit+flag-set happen inside a single RTDB
     * transaction on the user's own node, so two near-simultaneous calls (duplicate
     * lifecycle invocation, retry after a transient error) cannot both observe
     * claimed=false and both credit - only one transaction attempt can win the write.
     */
    public void maybeGrantWelcomeGrant(@NonNull String uid) {
        final boolean[] granted = {false};
        root().child(uid).runTransaction(new Transaction.Handler() {
            @NonNull
            @Override
            public Transaction.Result doTransaction(@NonNull MutableData currentData) {
                granted[0] = false;
                Boolean claimed = currentData.child("welcomeGrantClaimed").getValue(Boolean.class);
                if (claimed != null && claimed) {
                    return Transaction.success(currentData);
                }
                double coins = UserDataSanitizer.coerceDouble(currentData.child("totalcoins").getValue(), 0.0);
                double season = UserDataSanitizer.coerceDouble(currentData.child("seasonCoins").getValue(), 0.0);
                currentData.child("totalcoins").setValue(coins + WELCOME_GRANT_AMOUNT);
                currentData.child("seasonCoins").setValue(season + WELCOME_GRANT_AMOUNT);
                currentData.child("welcomeGrantClaimed").setValue(true);
                granted[0] = true;
                return Transaction.success(currentData);
            }

            @Override
            public void onComplete(DatabaseError error, boolean committed, DataSnapshot snapshot) {
                if (error != null) {
                    com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance()
                            .setCustomKey("operation", "welcome_grant");
                    com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance().recordException(error.toException());
                    return;
                }
                if (committed && granted[0]) {
                    writeEntry(uid, TYPE_WELCOME_GRANT, WELCOME_GRANT_AMOUNT,
                            "Verified pioneer welcome grant");
                }
            }
        });
    }

    /**
     * Two-sided invite bonus: on the new user's first completed session, if they
     * were referred and have not yet claimed, credit +10 LYX to both the new
     * user and the referrer exactly once.
     *
     * Atomic in two stages: stage 1 (invitee's own node) atomically checks
     * inviteBonusClaimed and reads referredBy from the SAME node in one transaction,
     * so it can't race itself. Stage 2 (referrer's node) independently guards against
     * double-crediting the SAME invitee by checking a per-invitee marker inside its own
     * transaction, so a retried/duplicate stage-1 success can never credit the referrer twice.
     */
    public void maybeGrantInviteBonus(@NonNull String uid) {
        final boolean[] invoiceeGranted = {false};
        final String[] referrerHolder = {null};
        root().child(uid).runTransaction(new Transaction.Handler() {
            @NonNull
            @Override
            public Transaction.Result doTransaction(@NonNull MutableData currentData) {
                invoiceeGranted[0] = false;
                Boolean claimed = currentData.child("inviteBonusClaimed").getValue(Boolean.class);
                String referrer = currentData.child("referredBy").getValue(String.class);
                if ((claimed != null && claimed) || referrer == null || referrer.trim().isEmpty()) {
                    return Transaction.success(currentData);
                }
                double coins = UserDataSanitizer.coerceDouble(currentData.child("totalcoins").getValue(), 0.0);
                double season = UserDataSanitizer.coerceDouble(currentData.child("seasonCoins").getValue(), 0.0);
                currentData.child("totalcoins").setValue(coins + INVITE_BONUS_AMOUNT);
                currentData.child("seasonCoins").setValue(season + INVITE_BONUS_AMOUNT);
                currentData.child("inviteBonusClaimed").setValue(true);
                invoiceeGranted[0] = true;
                referrerHolder[0] = referrer.trim();
                return Transaction.success(currentData);
            }

            @Override
            public void onComplete(DatabaseError error, boolean committed, DataSnapshot snapshot) {
                if (error != null) {
                    com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance()
                            .setCustomKey("operation", "invite_bonus_invitee");
                    com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance().recordException(error.toException());
                    return;
                }
                if (!committed || !invoiceeGranted[0] || referrerHolder[0] == null) return;

                writeEntry(uid, TYPE_INVITE_BONUS, INVITE_BONUS_AMOUNT,
                        "Invite bonus (recruited a verified friend)");

                final String referrer = referrerHolder[0];
                final boolean[] referrerGranted = {false};
                // Per-invitee marker on the referrer's own node makes this stage idempotent
                // independent of invitee-side state, so it survives a retry of this whole method.
                root().child(referrer).runTransaction(new Transaction.Handler() {
                    @NonNull
                    @Override
                    public Transaction.Result doTransaction(@NonNull MutableData currentData) {
                        referrerGranted[0] = false;
                        Boolean alreadyGiven = currentData.child("inviteBonusGivenFor").child(uid).getValue(Boolean.class);
                        if (alreadyGiven != null && alreadyGiven) {
                            return Transaction.success(currentData);
                        }
                        double coins = UserDataSanitizer.coerceDouble(currentData.child("totalcoins").getValue(), 0.0);
                        double season = UserDataSanitizer.coerceDouble(currentData.child("seasonCoins").getValue(), 0.0);
                        currentData.child("totalcoins").setValue(coins + INVITE_BONUS_AMOUNT);
                        currentData.child("seasonCoins").setValue(season + INVITE_BONUS_AMOUNT);
                        currentData.child("inviteBonusGivenFor").child(uid).setValue(true);
                        referrerGranted[0] = true;
                        return Transaction.success(currentData);
                    }

                    @Override
                    public void onComplete(DatabaseError refError, boolean refCommitted, DataSnapshot refSnapshot) {
                        if (refError != null) {
                            com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance()
                                    .setCustomKey("operation", "invite_bonus_referrer");
                            com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance().recordException(refError.toException());
                            return;
                        }
                        if (refCommitted && referrerGranted[0]) {
                            writeEntry(referrer, TYPE_INVITE_BONUS, INVITE_BONUS_AMOUNT,
                                    "Invite bonus (friend joined & mined)");
                        }
                    }
                });
            }
        });
    }
}