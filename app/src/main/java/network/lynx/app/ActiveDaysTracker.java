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

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/**
 * ActiveDaysTracker — Tracks unique UTC active days (`v2ActiveDays`)
 * under `/users/{uid}/daily_active_days/{utcDate}` for anti-bot & cashout gating.
 */
public class ActiveDaysTracker {
    private static final String TAG = "ActiveDaysTracker";

    public interface OnActiveDaysCheckListener {
        void onResult(int activeDaysCount, boolean isEligibleForCashout);
    }

    public static String getTodayUtcDate() {
        return formatUtcDate(System.currentTimeMillis());
    }

    private static String formatUtcDate(long epochMillis) {
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        sdf.setTimeZone(TimeZone.getTimeZone("UTC"));
        return sdf.format(new Date(epochMillis));
    }

    /**
     * Records the user's active day if not recorded today,
     * and increments the counter `v2ActiveDays`.
     *
     * The "today" date is derived from Firebase's server-time offset, not the device
     * clock: `getTodayUtcDate()`/`new Date()` would let a user advance their device
     * clock across a UTC day boundary, call this repeatedly, and farm v2ActiveDays
     * (which gates the referral bonus and 14-day cashout eligibility) far faster than
     * one credit per real day. `.info/serverTimeOffset` is maintained by the Firebase
     * SDK via round-trips against the actual server clock, so local_time + offset is
     * the true time regardless of what the device's clock is set to.
     */
    public static void recordActiveDay() {
        FirebaseAuth auth = FirebaseAuth.getInstance();
        if (auth.getCurrentUser() == null) return;
        String uid = auth.getCurrentUser().getUid();

        FirebaseDatabase.getInstance().getReference(".info/serverTimeOffset")
                .addListenerForSingleValueEvent(new ValueEventListener() {
                    @Override
                    public void onDataChange(@NonNull DataSnapshot offsetSnapshot) {
                        Double offset = offsetSnapshot.getValue(Double.class);
                        long serverNow = System.currentTimeMillis() + (offset != null ? offset.longValue() : 0L);
                        String utcDate = formatUtcDate(serverNow);

                        DatabaseReference userRef = FirebaseDatabase.getInstance().getReference("users").child(uid);
                        DatabaseReference dayRef = userRef.child("daily_active_days").child(utcDate);

                        dayRef.addListenerForSingleValueEvent(new ValueEventListener() {
                            @Override
                            public void onDataChange(@NonNull DataSnapshot snapshot) {
                                if (!snapshot.exists()) {
                                    // New active day!
                                    Map<String, Object> updates = new HashMap<>();
                                    updates.put("daily_active_days/" + utcDate, ServerValue.TIMESTAMP);
                                    updates.put("v2ActiveDays", ServerValue.increment(1));
                                    userRef.updateChildren(updates);
                                    Log.d(TAG, "Recorded new active day for user: " + utcDate);
                                }
                            }

                            @Override
                            public void onCancelled(@NonNull DatabaseError error) {}
                        });
                    }

                    @Override
                    public void onCancelled(@NonNull DatabaseError error) {}
                });
    }

    /**
     * Checks if user has >= 60 active days (or remote config) for direct cashout gating.
     */
    public static void checkCashoutEligibility(@NonNull OnActiveDaysCheckListener listener) {
        FirebaseAuth auth = FirebaseAuth.getInstance();
        if (auth.getCurrentUser() == null) {
            listener.onResult(0, false);
            return;
        }

        String uid = auth.getCurrentUser().getUid();
        DatabaseReference userRef = FirebaseDatabase.getInstance().getReference("users").child(uid);

        userRef.addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                int count = 0;
                Object raw = snapshot.child("v2ActiveDays").getValue();
                if (raw instanceof Long) count = ((Long) raw).intValue();
                else if (raw instanceof Integer) count = (Integer) raw;

                if (count == 0 && snapshot.child("daily_active_days").exists()) {
                    count = (int) snapshot.child("daily_active_days").getChildrenCount();
                }

                int requiredDays = EconomyConfigManager.getInstance().getMinActiveDaysForCashout();
                boolean eligible = count >= requiredDays;
                listener.onResult(count, eligible);
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                listener.onResult(0, false);
            }
        });
    }
}
