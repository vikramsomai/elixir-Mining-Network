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
        if (FirebaseAuth.getInstance().getCurrentUser() == null) {
            callback.onError("Please sign in to bind a referral code");
            return;
        }
        String code = enteredCode.trim();
        if (code.isEmpty()) {
            callback.onError("Please enter a referral code");
            return;
        }
        // The server (economy.js bindReferral) looks up the inviter (users can't read other
        // users' data), checks self-referral, the 24h window and device reuse, then binds.
        java.util.Map<String, Object> req = new java.util.HashMap<>();
        req.put("code", code);
        req.put("deviceId", DeviceSecurityManager.getInstance(context).getDeviceId());
        EconomyApi.call("bindReferral", req, new EconomyApi.Callback() {
            @Override
            public void onSuccess(@NonNull java.util.Map<String, Object> r) {
                String msg = EconomyApi.s(r, "message");
                if (EconomyApi.b(r, "ok")) {
                    callback.onSuccess(msg != null ? msg : "Referral linked.");
                } else {
                    callback.onError(msg != null ? msg : "Unable to link referral right now. Please try again.");
                }
            }

            @Override
            public void onError(@NonNull String message) {
                callback.onError(message);
            }
        });
    }
}
