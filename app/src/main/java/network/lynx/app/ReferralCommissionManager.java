package network.lynx.app;

import android.util.Log;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.MutableData;
import com.google.firebase.database.Transaction;
import com.google.firebase.database.ValueEventListener;
import java.util.HashMap;
import java.util.Map;

public class ReferralCommissionManager {

    private static final double COMMISSION_RATE = 0.10; // 10% commission
    private static final String TAG = "ReferralCommission";

    /**
     * Credits the referrer's 10% mining commission atomically. The old implementation read
     * referrerRef.child("totalcoins") via a single-value listener, computed newTotal in Java,
     * then setValue()'d it - a classic lost-update race against any other concurrent credit to
     * the same referrer (another referral's commission, a session claim, a CPX postback), and
     * it also used getValue(Double.class) which returns null (silently treated as 0) for a
     * balance stored as a Long/Integer, which would have wiped the referrer's real balance
     * down to just this commission amount.
     */
    public static void distributeMiningCommission(String minerId, double minedAmount) {
        DatabaseReference userRef = FirebaseDatabase.getInstance().getReference("users").child(minerId);

        userRef.child("referredBy").addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (!snapshot.exists()) return;
                String referrerId = snapshot.getValue(String.class);
                if (referrerId == null || referrerId.isEmpty() || referrerId.equals(minerId)) return;

                double commissionAmount = minedAmount * COMMISSION_RATE;
                if (commissionAmount <= 0) return;

                DatabaseReference referrerRef = FirebaseDatabase.getInstance()
                        .getReference("users").child(referrerId);

                referrerRef.runTransaction(new Transaction.Handler() {
                    @NonNull
                    @Override
                    public Transaction.Result doTransaction(@NonNull MutableData currentData) {
                        double current = UserDataSanitizer.coerceDouble(currentData.child("totalcoins").getValue(), 0.0);
                        double currentSeason = UserDataSanitizer.coerceDouble(currentData.child("seasonCoins").getValue(), 0.0);
                        currentData.child("totalcoins").setValue(current + commissionAmount);
                        currentData.child("seasonCoins").setValue(currentSeason + commissionAmount);
                        return Transaction.success(currentData);
                    }

                    @Override
                    public void onComplete(@Nullable DatabaseError error, boolean committed, @Nullable DataSnapshot snapshot) {
                        if (error != null) {
                            Log.e(TAG, "Failed to update referrer coins", error.toException());
                            try {
                                com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance()
                                        .setCustomKey("operation", "referral_commission");
                                com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance().recordException(error.toException());
                            } catch (Exception ignored) {}
                            return;
                        }
                        if (!committed) return;

                        String commissionId = referrerRef.child("commissions").push().getKey();
                        if (commissionId != null) {
                            Map<String, Object> commissionData = new HashMap<>();
                            commissionData.put("amount", commissionAmount);
                            commissionData.put("fromUser", minerId);
                            commissionData.put("timestamp", System.currentTimeMillis());
                            commissionData.put("type", "mining_commission");
                            referrerRef.child("commissions").child(commissionId).setValue(commissionData);
                        }
                        Log.d(TAG, "Commission distributed: " + commissionAmount + " to " + referrerId);
                    }
                });
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                Log.e(TAG, "Failed to get referrer info", error.toException());
            }
        });
    }
}