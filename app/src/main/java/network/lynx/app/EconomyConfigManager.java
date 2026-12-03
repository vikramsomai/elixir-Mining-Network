package network.lynx.app;

import android.util.Log;

import androidx.annotation.NonNull;

import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

/**
 * EconomyConfigManager — Production 10-year dynamic economy configuration.
 *
 * Fetches /config/economy ONCE per app session (or with a 10-minute in-memory cache)
 * via addListenerForSingleValueEvent.
 *
 * Provides safe hardcoded fallback defaults:
 * - baseRatePerHour: 0.50 LYX/h (halvable remotely to 0.25, 0.125, etc.)
 * - referralBonusLyx: 150.0 LYX (profitable unit economics)
 * - minFirstPayoutLyx: 50,000.0 LYX
 * - minActiveDaysForCashout: 14 days
 */
public class EconomyConfigManager {
    private static final String TAG = "EconomyConfigManager";
    private static final long CACHE_TTL_MS = 10 * 60 * 1000L; // 10 minutes

    public static final double DEFAULT_BASE_RATE_PER_HOUR = 0.50;
    public static final double DEFAULT_REFERRAL_BONUS_LYX = 150.0;
    public static final double DEFAULT_MIN_FIRST_PAYOUT_LYX = 50000.0;
    public static final int DEFAULT_MIN_ACTIVE_DAYS_FOR_CASHOUT = 60;

    private static volatile EconomyConfigManager instance;

    private double baseRatePerHour = DEFAULT_BASE_RATE_PER_HOUR;
    private double referralBonusLyx = DEFAULT_REFERRAL_BONUS_LYX;
    private double minFirstPayoutLyx = DEFAULT_MIN_FIRST_PAYOUT_LYX;
    private int minActiveDaysForCashout = DEFAULT_MIN_ACTIVE_DAYS_FOR_CASHOUT;

    private long lastFetchTime = 0L;
    private boolean isFetching = false;

    private EconomyConfigManager() {
        fetchConfig();
    }

    public static EconomyConfigManager getInstance() {
        if (instance == null) {
            synchronized (EconomyConfigManager.class) {
                if (instance == null) {
                    instance = new EconomyConfigManager();
                }
            }
        }
        return instance;
    }

    public void fetchConfig() {
        if (isFetching || (lastFetchTime > 0 && System.currentTimeMillis() - lastFetchTime < CACHE_TTL_MS)) {
            return;
        }

        try {
            isFetching = true;
            DatabaseReference configRef = FirebaseDatabase.getInstance().getReference("config").child("economy");
            configRef.addListenerForSingleValueEvent(new ValueEventListener() {
                @Override
                public void onDataChange(@NonNull DataSnapshot snapshot) {
                    isFetching = false;
                    lastFetchTime = System.currentTimeMillis();

                    if (snapshot.exists()) {
                        Double rBaseRate = snapshot.child("baseRatePerHour").getValue(Double.class);
                        Double rRefBonus = snapshot.child("referralBonusLyx").getValue(Double.class);
                        Double rMinFirstPayout = snapshot.child("minFirstPayoutLyx").getValue(Double.class);
                        Integer rMinActiveDays = snapshot.child("minActiveDaysForCashout").getValue(Integer.class);

                        if (rBaseRate != null && rBaseRate > 0) baseRatePerHour = rBaseRate;
                        if (rRefBonus != null && rRefBonus >= 0) referralBonusLyx = rRefBonus;
                        if (rMinFirstPayout != null && rMinFirstPayout > 0) minFirstPayoutLyx = rMinFirstPayout;
                        if (rMinActiveDays != null && rMinActiveDays > 0) minActiveDaysForCashout = rMinActiveDays;

                        Log.d(TAG, "Economy config loaded: BaseRate=" + baseRatePerHour + ", RefBonus=" + referralBonusLyx);
                    }
                }

                @Override
                public void onCancelled(@NonNull DatabaseError error) {
                    isFetching = false;
                    Log.w(TAG, "Failed to load /config/economy: " + error.getMessage() + ", using defaults.");
                }
            });
        } catch (Throwable t) {
            isFetching = false;
        }
    }

    public double getBaseRatePerHour() {
        return baseRatePerHour > 0 ? baseRatePerHour : DEFAULT_BASE_RATE_PER_HOUR;
    }

    public double getReferralBonusLyx() {
        return referralBonusLyx >= 0 ? referralBonusLyx : DEFAULT_REFERRAL_BONUS_LYX;
    }

    public double getMinFirstPayoutLyx() {
        return minFirstPayoutLyx > 0 ? minFirstPayoutLyx : DEFAULT_MIN_FIRST_PAYOUT_LYX;
    }

    public int getMinActiveDaysForCashout() {
        return minActiveDaysForCashout > 0 ? minActiveDaysForCashout : DEFAULT_MIN_ACTIVE_DAYS_FOR_CASHOUT;
    }

    // ==================== Test hooks (package-private, for unit tests only) ====================

    void setBaseRateForTesting(double value) {
        this.baseRatePerHour = value;
    }

    void setReferralBonusForTesting(double value) {
        this.referralBonusLyx = value;
    }

    void setMinFirstPayoutForTesting(double value) {
        this.minFirstPayoutLyx = value;
    }

    void setMinActiveDaysForTesting(int value) {
        this.minActiveDaysForCashout = value;
    }
}
