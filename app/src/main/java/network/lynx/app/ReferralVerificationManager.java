package network.lynx.app;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ServerValue;
import com.google.firebase.database.ValueEventListener;

import java.util.HashMap;
import java.util.Map;

/**
 * ReferralVerificationManager — binds a referral code at signup with anti-farming checks
 * (device-uniqueness via DeviceSecurityManager, self-referral lock, 24h signup window).
 * New referral is stored under /user_referrals/{inviterUid}/{inviteeUid} with status: "pending".
 *
 * The invitee's own +500 LYX verification bonus (once v2ActiveDays >= 3, email verified, not
 * multi-account flagged) and the inviter's own reward are both handled by
 * AntiFarmingReferralManager (checkAndVerifyReferralStatus / claimPendingInviterRewards), not
 * here - this class used to duplicate that logic in checkAndVerifyPendingReferral/
 * computeActiveReferralBoost, but neither had a live caller and both have been removed.
 */
public class ReferralVerificationManager {
    private static final String TAG = "ReferralVerification";

    public interface ReferralBindingCallback {
        void onSuccess(String message);
        void onError(String error);
    }

    /**
     * Records session start on /user_activity/{uid}/lastSessionAt.
     */
    public static void recordUserSessionActivity() {
        FirebaseAuth auth = FirebaseAuth.getInstance();
        if (auth.getCurrentUser() == null) return;
        String uid = auth.getCurrentUser().getUid();

        DatabaseReference actRef = FirebaseDatabase.getInstance().getReference("user_activity").child(uid);
        actRef.child("lastSessionAt").setValue(ServerValue.TIMESTAMP);
    }

    /**
     * Binds a referral code with anti-farming and device uniqueness checks.
     */
    public static void bindReferralCode(@NonNull Context context,
                                        @NonNull String enteredCode,
                                        @NonNull ReferralBindingCallback callback) {
        FirebaseAuth auth = FirebaseAuth.getInstance();
        if (auth.getCurrentUser() == null) {
            callback.onError("Please sign in to bind a referral code");
            return;
        }

        final String currentUid = auth.getCurrentUser().getUid();
        final String deviceId = DeviceSecurityManager.getInstance(context).getDeviceId();
        final DatabaseReference rootRef = FirebaseDatabase.getInstance().getReference();
        final DatabaseReference currentUserRef = rootRef.child("users").child(currentUid);

        currentUserRef.addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot userSnapshot) {
                // 1. Check if user already bound referredBy
                if (userSnapshot.child("referredBy").exists()) {
                    callback.onError("Referral code already bound to this account");
                    return;
                }

                // 2. Comprehensive check for self-referral across database, SharedPreferences, and session
                String ownCode = userSnapshot.child("referralCode").getValue(String.class);
                if (ownCode == null || ownCode.isEmpty()) {
                    ownCode = userSnapshot.child("referral_code").getValue(String.class);
                }
                if (ownCode == null || ownCode.isEmpty()) {
                    ownCode = context.getSharedPreferences("userData", Context.MODE_PRIVATE).getString("referralCode", null);
                }
                if (ownCode == null || ownCode.isEmpty()) {
                    ownCode = SessionManager.getInstance(context).getReferralCode();
                }
                if (ownCode == null || ownCode.isEmpty()) {
                    ownCode = context.getSharedPreferences("referral_data", Context.MODE_PRIVATE).getString("referral_code", null);
                }
                if (ownCode == null || ownCode.isEmpty()) {
                    try {
                        ownCode = LoginActivity.generateReferralCode(currentUid);
                    } catch (Exception ignored) {}
                }

                if (ownCode != null && ownCode.equalsIgnoreCase(enteredCode.trim())) {
                    callback.onError("You cannot use your own referral code");
                    return;
                }

                // 3. Check 24-hour signup window
                Long createdAt = userSnapshot.child("createdAt").getValue(Long.class);
                if (createdAt == null) createdAt = userSnapshot.child("joinedAt").getValue(Long.class);
                if (createdAt != null) {
                    long ageMs = System.currentTimeMillis() - createdAt;
                    if (ageMs > 24 * 60 * 60 * 1000L) {
                        callback.onError("Referral code must be entered within 24 hours of account creation");
                        return;
                    }
                }

                // 4. Verify Device Uniqueness via DeviceSecurityManager (with safe cloud rules fallback)
                DeviceSecurityManager.getInstance(context).verifyDeviceAndRegister(currentUid, isFlagged -> {
                    if (isFlagged) {
                        // DEVICE REUSE FARMING DETECTED!
                        currentUserRef.child("multiAccountFlag").setValue(true);
                        currentUserRef.child("referredBy").setValue("REJECTED_MULTI_DEVICE");
                        callback.onError("Device already registered to another account. Referral bonuses restricted.");
                        return;
                    }

                    // 5. Look up inviter by referralCode
                    lookupInviterAndBind(rootRef, currentUserRef, userSnapshot, currentUid, deviceId, enteredCode.trim(), callback);
                });
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                callback.onError("User check error: " + error.getMessage());
            }
        });
    }

    private static void lookupInviterAndBind(final DatabaseReference rootRef,
                                             final DatabaseReference currentUserRef,
                                             final DataSnapshot userSnapshot,
                                             final String currentUid,
                                             final String deviceId,
                                             final String enteredCode,
                                             final ReferralBindingCallback callback) {
        // 1. Try exact match
        rootRef.child("users").orderByChild("referralCode").equalTo(enteredCode)
                .addListenerForSingleValueEvent(new ValueEventListener() {
                    @Override
                    public void onDataChange(@NonNull DataSnapshot snap) {
                        if (!snap.exists() || !snap.hasChildren()) {
                            // 2. Try uppercase fallback
                            String upperCode = enteredCode.toUpperCase(java.util.Locale.US);
                            if (!upperCode.equals(enteredCode)) {
                                rootRef.child("users").orderByChild("referralCode").equalTo(upperCode)
                                        .addListenerForSingleValueEvent(new ValueEventListener() {
                                            @Override
                                            public void onDataChange(@NonNull DataSnapshot upperSnap) {
                                                if (upperSnap.exists() && upperSnap.hasChildren()) {
                                                    processInviterMatch(upperSnap, rootRef, currentUserRef, userSnapshot, currentUid, deviceId, upperCode, callback);
                                                } else {
                                                    // 3. Try lowercase fallback
                                                    tryLowercaseFallback(rootRef, currentUserRef, userSnapshot, currentUid, deviceId, enteredCode, callback);
                                                }
                                            }

                                            @Override
                                            public void onCancelled(@NonNull DatabaseError error) {
                                                tryLowercaseFallback(rootRef, currentUserRef, userSnapshot, currentUid, deviceId, enteredCode, callback);
                                            }
                                        });
                                return;
                            }
                            // 3. Try lowercase fallback
                            tryLowercaseFallback(rootRef, currentUserRef, userSnapshot, currentUid, deviceId, enteredCode, callback);
                            return;
                        }

                        processInviterMatch(snap, rootRef, currentUserRef, userSnapshot, currentUid, deviceId, enteredCode, callback);
                    }

                    @Override
                    public void onCancelled(@NonNull DatabaseError error) {
                        Log.w(TAG, "Inviter lookup notice: " + error.getMessage());
                        callback.onError("Unable to verify referral code at this time. Please try again.");
                    }
                });
    }

    private static void tryLowercaseFallback(final DatabaseReference rootRef,
                                             final DatabaseReference currentUserRef,
                                             final DataSnapshot userSnapshot,
                                             final String currentUid,
                                             final String deviceId,
                                             final String enteredCode,
                                             final ReferralBindingCallback callback) {
        String lowerCode = enteredCode.toLowerCase(java.util.Locale.US);
        if (!lowerCode.equals(enteredCode)) {
            rootRef.child("users").orderByChild("referralCode").equalTo(lowerCode)
                    .addListenerForSingleValueEvent(new ValueEventListener() {
                        @Override
                        public void onDataChange(@NonNull DataSnapshot lowerSnap) {
                            if (lowerSnap.exists() && lowerSnap.hasChildren()) {
                                processInviterMatch(lowerSnap, rootRef, currentUserRef, userSnapshot, currentUid, deviceId, lowerCode, callback);
                            } else {
                                callback.onError("Invalid referral code");
                            }
                        }

                        @Override
                        public void onCancelled(@NonNull DatabaseError error) {
                            callback.onError("Invalid referral code");
                        }
                    });
        } else {
            callback.onError("Invalid referral code");
        }
    }

    private static void processInviterMatch(DataSnapshot snap,
                                            DatabaseReference rootRef,
                                            DatabaseReference currentUserRef,
                                            DataSnapshot userSnapshot,
                                            String currentUid,
                                            String deviceId,
                                            String codeUsed,
                                            ReferralBindingCallback callback) {
        String inviterUid = null;
        for (DataSnapshot child : snap.getChildren()) {
            inviterUid = child.getKey();
            break;
        }

        if (inviterUid == null || inviterUid.equals(currentUid)) {
            callback.onError("You cannot use your own referral code");
            return;
        }

        final String finalInviterUid = inviterUid;
        final String currentUsername = userSnapshot.child("username").getValue(String.class);

        // Save referral under /user_referrals/{inviterUid}/{inviteeUid} with status: "pending"
        Map<String, Object> referralData = new HashMap<>();
        referralData.put("userId", currentUid);
        referralData.put("username", currentUsername != null ? currentUsername : "Lynx Node");
        referralData.put("joinDate", ServerValue.TIMESTAMP);
        referralData.put("joinMethod", "Referral Code");
        referralData.put("status", "pending");
        referralData.put("isActive", false);
        referralData.put("totalCommission", 0.0);
        referralData.put("deviceId", deviceId);

        rootRef.child("user_referrals").child(finalInviterUid).child(currentUid)
                .setValue(referralData, (error, ref) -> {
                    if (error != null) {
                        Log.w(TAG, "user_referrals write notice: " + error.getMessage());
                    }
                });

        // Also write to legacy users/{finalInviterUid}/referrals/{currentUid} as backup
        rootRef.child("users").child(finalInviterUid).child("referrals").child(currentUid)
                .setValue(referralData, (error, ref) -> {
                    if (error != null) {
                        Log.d(TAG, "legacy referrals write notice: " + error.getMessage());
                    }
                });

        // Set write-once referredBy on user profile. This is the authoritative field - the
        // RTDB rule only allows it to be written once (!data.exists()), so if a duplicate
        // submit raced this one and already set it, this write is rejected. onSuccess must
        // wait for this to actually land instead of firing optimistically beforehand, or the
        // UI would claim "Referral linked!" on a write the backend silently refused.
        Map<String, Object> userUpdates = new HashMap<>();
        userUpdates.put("referredBy", finalInviterUid);
        userUpdates.put("referredByCode", codeUsed);
        userUpdates.put("referralStatus", "pending");
        userUpdates.put("deviceId", deviceId);
        currentUserRef.updateChildren(userUpdates, (error, ref) -> {
            if (error != null) {
                Log.w(TAG, "referredBy update notice: " + error.getMessage());
                callback.onError("Unable to link referral right now. Please try again.");
                return;
            }
            callback.onSuccess("Referral linked! Complete 3 active days to unlock your 500 LYX bonus.");
        });
    }

    // NOTE: checkAndVerifyPendingReferral() and computeActiveReferralBoost() used to live here,
    // but both had zero live callers anywhere in the app - the invitee's own +500 LYX bonus
    // and the squad-boost calculation each ended up implemented a second, different way
    // elsewhere (AntiFarmingReferralManager.checkAndVerifyReferralStatus, now wired live from
    // MainActivity; and the simple verifiedReferrals-count boost used directly in
    // HomeFragment/SessionEarningsCalculator). Removed rather than left as dead duplicates that
    // disagreed with the live implementation (this version wrote referralVerified/referralStatus
    // fields nothing else ever read for payout, and tried to flip user_referrals status to
    // "verified" as a non-admin write, which database.rules.json always rejects).
}
