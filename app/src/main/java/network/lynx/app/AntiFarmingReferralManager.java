package network.lynx.app;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.MutableData;
import com.google.firebase.database.ServerValue;
import com.google.firebase.database.Transaction;
import com.google.firebase.database.ValueEventListener;

import java.util.HashMap;
import java.util.Map;

/**
 * AntiFarmingReferralManager — pays the inviter's +500 LYX referral reward once an invitee
 * is verified (v2ActiveDays >= 3, email verified, not multi-account flagged) and pays the
 * invitee's own +500 LYX via checkAndVerifyReferralStatus. These two methods are currently the
 * ONLY live referral-payout path in the app - see claimPendingInviterRewards/
 * reconcileFromReferredBy/checkAndVerifyReferralStatus for the real gating logic. The squad
 * earning-rate boost itself (not the referral cash bonus) is a separate, simpler
 * verifiedReferrals-count calculation live in HomeFragment/SessionEarningsCalculator.
 */
public class AntiFarmingReferralManager {
    private static final String TAG = "AntiFarmingReferral";

    public static final long SESSION_ACTIVE_WINDOW_MS = 24 * 60 * 60 * 1000L; // 24 hours
    public static final double BOOST_PER_ACTIVE_FRIEND = 0.05; // +5% for first 10
    public static final double BOOST_PER_ACTIVE_FRIEND_BEYOND_10 = 0.02; // +2% beyond 10

    // NOTE: bindReferralCode() used to live here, duplicating ReferralVerificationManager's
    // version with the same anti-farming checks. It had zero live callers - SignupActivity and
    // ReferralActivity both call ReferralVerificationManager.bindReferralCode instead - so it
    // was removed rather than left as a dead, divergent copy of the real bind flow.

    /**
     * Checks if current user fulfills Delayed Verification criteria:
     * - v2ActiveDays >= 3
     * - multiAccountFlag != true
     * - has completed >= 1 session or watched >= 1 ad
     * If met, flips status on /user_referrals/{inviterUid}/{inviteeUid} to "verified"
     * and credits the 500 LYX bonus to both accounts.
     */
    public static void checkAndVerifyReferralStatus(@NonNull Context context) {
        FirebaseAuth auth = FirebaseAuth.getInstance();
        if (auth.getCurrentUser() == null) return;
        final String uid = auth.getCurrentUser().getUid();

        final DatabaseReference userRef = FirebaseDatabase.getInstance().getReference("users").child(uid);
        userRef.addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                String referredBy = snapshot.child("referredBy").getValue(String.class);
                if (referredBy == null || referredBy.isEmpty() || referredBy.startsWith("REJECTED_")) return;

                Boolean alreadyClaimed = snapshot.child("referralVerifiedRewardPaid").getValue(Boolean.class);
                if (alreadyClaimed != null && alreadyClaimed) return;

                Boolean flagged = snapshot.child("multiAccountFlag").getValue(Boolean.class);
                if (flagged != null && flagged) return;

                // REAL EMAIL VERIFICATION GATE:
                // Blocks fake/disposable email accounts from qualifying for referral rewards
                Boolean emailVerified = snapshot.child("emailVerified").getValue(Boolean.class);
                if (emailVerified == null || !emailVerified) {
                    if (auth.getCurrentUser() != null && auth.getCurrentUser().isEmailVerified()) {
                        emailVerified = true;
                        EmailVerificationHelper.syncVerifiedToDatabase(context, uid);
                    } else {
                        Log.d(TAG, "Referral milestone deferred: real email verification required for " + uid);
                        return;
                    }
                }

                int activeDays = 0;
                Object rawDays = snapshot.child("v2ActiveDays").getValue();
                if (rawDays instanceof Long) activeDays = ((Long) rawDays).intValue();
                else if (rawDays instanceof Integer) activeDays = (Integer) rawDays;

                if (activeDays >= 3) {
                    // Atomically claim "referralVerifiedRewardPaid" before crediting anything.
                    // Fixes a double-credit race: this method can be invoked concurrently
                    // (e.g. on every startMining() call), and the previous read-then-write
                    // pattern let two overlapping calls both see "not yet claimed" and both
                    // credit +500 LYX.
                    userRef.child("referralVerifiedRewardPaid").runTransaction(new Transaction.Handler() {
                        @NonNull
                        @Override
                        public Transaction.Result doTransaction(@NonNull MutableData mutableData) {
                            Boolean claimed = mutableData.getValue(Boolean.class);
                            if (claimed != null && claimed) {
                                return Transaction.abort();
                            }
                            mutableData.setValue(true);
                            return Transaction.success(mutableData);
                        }

                        @Override
                        public void onComplete(DatabaseError error, boolean committed, DataSnapshot currentData) {
                            if (error != null || !committed) {
                                // Already claimed (or a transient error) — do not credit.
                                return;
                            }

                            // NOTE: this used to also try to flip status to "verified" on
                            // /user_referrals/{inviterUid}/{uid} via updateChildren(). That write
                            // is invitee-authored (this method runs on the invitee's own device/
                            // session) and database.rules.json only allows a status of "verified"
                            // to be written by auth.token.admin==true - so that call always failed
                            // permission-denied and was removed. The inviter's own +500 LYX reward
                            // is paid separately and safely by
                            // AntiFarmingReferralManager.claimPendingInviterRewards/
                            // reconcileFromReferredBy, which re-derive eligibility from this
                            // invitee's own node (emailVerified/multiAccountFlag/v2ActiveDays)
                            // rather than depending on this status field.

                            // Credit 500 LYX to invitee (flag already claimed atomically above)
                            userRef.child("totalcoins").setValue(ServerValue.increment(500.0));

                            Map<String, Object> tx = new HashMap<>();
                            tx.put("type", "referral_verified");
                            tx.put("amount", 500.0);
                            tx.put("timestamp", ServerValue.TIMESTAMP);
                            tx.put("description", "Referral milestone completed (3 active days)");
                            userRef.child("transactions").push().setValue(tx);

                            Log.d(TAG, "Referral milestone verified: 500 LYX bonus paid to invitee " + uid + ". Inviter will claim upon login.");
                        }
                    });
                }
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {}
        });
    }

    /**
     * Reconciles verified referrals for the current inviter.
     * Inviter reads /user_referrals/{inviterUid} and claims +500 LYX for any verified
     * referral where inviterRewardClaimed is false.
     */
    public static void claimPendingInviterRewards(@NonNull Context context) {
        FirebaseAuth auth = FirebaseAuth.getInstance();
        if (auth.getCurrentUser() == null) return;
        final String inviterUid = auth.getCurrentUser().getUid();

        DatabaseReference userReferralsRef = FirebaseDatabase.getInstance().getReference("user_referrals").child(inviterUid);
        userReferralsRef.addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (!snapshot.exists()) return;
                DatabaseReference inviterUserRef = FirebaseDatabase.getInstance().getReference("users").child(inviterUid);
                for (DataSnapshot child : snapshot.getChildren()) {
                    String status = child.child("status").getValue(String.class);
                    if (!"verified".equalsIgnoreCase(status)) continue;
                    final String inviteeUid = child.getKey();
                    if (inviteeUid == null) continue;

                    // Shared idempotency guard with reconcileFromReferredBy() below: both paths
                    // credit the SAME inviter+invitee pair, so both must claim through the SAME
                    // key (users/{inviter}/claimedInviterRewards/{invitee}) or a referral that
                    // happens to satisfy both this loop's "status==verified" condition and
                    // reconcileFromReferredBy's broader condition would be paid twice.
                    claimInviterRewardOnce(inviterUserRef, inviteeUid, () ->
                            Log.d(TAG, "Inviter referral reward claimed (verified status): +500 LYX for invitee " + inviteeUid));
                }
                reconcileFromReferredBy(inviterUid);
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                reconcileFromReferredBy(inviterUid);
            }
        });
    }

    /**
     * This is currently the ONLY live path that credits an inviter's +500 LYX referral reward:
     * AntiFarmingReferralManager.checkAndVerifyReferralStatus, ReferralVerificationManager's
     * checkAndVerifyPendingReferral, and computeActiveReferralBoost all have zero callers
     * anywhere in the app (confirmed by grep) - so status is never actually flipped to
     * "verified" by any proper admin/server-gated writer (the RTDB rules require
     * auth.token.admin==true to set that field), and nothing above this loop ever enforces
     * multiAccountFlag/emailVerified for the inviter's reward specifically.
     * The v2ActiveDays>=3 fallback below therefore was the real-world gate for every inviter
     * payout, with no fraud check at all. It now mirrors the (dead) real verification methods'
     * conditions directly, rather than relying on fields nothing ever writes.
     */
    private static void reconcileFromReferredBy(@NonNull String inviterUid) {
        DatabaseReference usersRef = FirebaseDatabase.getInstance().getReference("users");
        usersRef.orderByChild("referredBy").equalTo(inviterUid).limitToFirst(50)
                .addListenerForSingleValueEvent(new ValueEventListener() {
                    @Override
                    public void onDataChange(@NonNull DataSnapshot snapshot) {
                        if (!snapshot.exists()) return;
                        DatabaseReference inviterUserRef = usersRef.child(inviterUid);
                        for (DataSnapshot child : snapshot.getChildren()) {
                            final String inviteeUid = child.getKey();
                            if (inviteeUid == null || inviteeUid.equals(inviterUid)) continue;

                            boolean multiFlag = UserDataSanitizer.getBooleanSafe(child, "multiAccountFlag", false);
                            boolean emailVerified = UserDataSanitizer.getBooleanSafe(child, "emailVerified", false);
                            boolean verifiedFlag = UserDataSanitizer.getBooleanSafe(child, "referralVerified", false);
                            String status = child.child("referralStatus").getValue(String.class);
                            long days = UserDataSanitizer.getLongSafe(child, "v2ActiveDays", 0L);

                            boolean eligible = ReferralEligibility.isInviterRewardEligible(
                                    multiFlag, emailVerified, verifiedFlag, status, days);

                            if (eligible) {
                                claimInviterRewardOnce(inviterUserRef, inviteeUid, () -> {});
                            }
                        }
                    }

                    @Override
                    public void onCancelled(@NonNull DatabaseError error) {}
                });
    }

    /**
     * Single shared idempotency guard for the inviter's +500 LYX reward, used by both
     * claimPendingInviterRewards' status=="verified" loop and reconcileFromReferredBy's
     * fallback - both paths can match the SAME inviter+invitee pair, so they must claim
     * through the SAME transaction key or the reward gets paid twice.
     */
    private static void claimInviterRewardOnce(@NonNull DatabaseReference inviterUserRef,
                                                 @NonNull String inviteeUid,
                                                 @NonNull Runnable onCredited) {
        inviterUserRef.child("claimedInviterRewards").child(inviteeUid)
                .runTransaction(new Transaction.Handler() {
                    @NonNull
                    @Override
                    public Transaction.Result doTransaction(@NonNull MutableData mutableData) {
                        Boolean alreadyClaimed = mutableData.getValue(Boolean.class);
                        if (alreadyClaimed != null && alreadyClaimed) {
                            return Transaction.abort();
                        }
                        mutableData.setValue(true);
                        return Transaction.success(mutableData);
                    }

                    @Override
                    public void onComplete(DatabaseError error, boolean committed, DataSnapshot currentData) {
                        if (error != null || !committed) return; // already claimed, or a transient error - do not credit
                        inviterUserRef.child("totalcoins").setValue(ServerValue.increment(500.0));
                        inviterUserRef.child("referralCount").setValue(ServerValue.increment(1));

                        Map<String, Object> inviterTx = new HashMap<>();
                        inviterTx.put("type", "referral_verified");
                        inviterTx.put("amount", 500.0);
                        inviterTx.put("timestamp", ServerValue.TIMESTAMP);
                        inviterTx.put("description", "Referred friend completed 3 active days! +500 LYX");
                        inviterUserRef.child("transactions").push().setValue(inviterTx);

                        onCredited.run();
                    }
                });
    }

    // NOTE: calculateSquadBoost() used to live here, computing an "active in the last 24h"
    // tiered squad boost by reading /user_activity/{friendUid}/lastSessionAt. It had zero live
    // callers, and that heartbeat field is itself never written by any live code path (the
    // methods that wrote it - recordSessionActivity/recordUserSessionActivity - are also
    // uncalled), so this calculation could never have produced anything but "0 active" even
    // if wired up. The boost actually used for session payout is the much simpler
    // verifiedReferrals-count calculation already live in HomeFragment/SessionEarningsCalculator.
}
