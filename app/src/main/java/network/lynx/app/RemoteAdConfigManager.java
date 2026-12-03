package network.lynx.app;

import android.util.Log;

import androidx.annotation.NonNull;

import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;
import com.google.firebase.remoteconfig.FirebaseRemoteConfig;
import com.google.firebase.remoteconfig.FirebaseRemoteConfigSettings;

import java.util.HashMap;
import java.util.Map;

/**
 * RemoteAdConfigManager — Central configuration reader integrating Firebase Remote Config
 * and RTDB fallback for dynamic ad frequency caps, cooldowns, and reward tuning without app releases.
 */
public class RemoteAdConfigManager {
    private static final String TAG = "RemoteAdConfigManager";
    private static final long CACHE_TTL_MS = 10 * 60 * 1000L; // 10 minutes

    // Remote Config Keys
    public static final String KEY_MAX_DAILY_REWARDED = "max_daily_rewarded";
    public static final String KEY_MAX_DAILY_INTERSTITIAL = "max_daily_interstitial";
    public static final String KEY_REWARDED_COOLDOWN_SEC = "rewarded_cooldown_sec";
    public static final String KEY_INTERSTITIAL_COOLDOWN_SEC = "interstitial_cooldown_sec";
    public static final String KEY_AD_REWARD_LYX = "ad_reward_lyx";
    public static final String KEY_SPIN_COOLDOWN_SEC = "spin_cooldown_sec";
    public static final String KEY_MAX_DAILY_SPINS = "max_daily_spins";
    public static final String KEY_MAX_DAILY_BOOSTS = "max_daily_boosts";
    public static final String KEY_APP_OPEN_INTERVAL_SEC = "app_open_interval_sec";
    public static final String KEY_APP_OPEN_BG_THRESHOLD_SEC = "app_open_bg_threshold_sec";

    // High-eCPM Waterfall Defaults
    public static final String DEFAULT_HIGH_UNIT_ID = "ca-app-pub-1396109779371789/9096627942";
    public static final String DEFAULT_MEDIUM_UNIT_ID = "ca-app-pub-1396109779371789/7595812194";
    public static final String DEFAULT_ALL_UNIT_ID = "ca-app-pub-1396109779371789/5731483027";

    private static volatile RemoteAdConfigManager instance;

    private String rewardedHighUnitId = DEFAULT_HIGH_UNIT_ID;
    private String rewardedMediumUnitId = DEFAULT_MEDIUM_UNIT_ID;
    private String rewardedAllUnitId = DEFAULT_ALL_UNIT_ID;

    private long lastFetchTime = 0L;
    private boolean isFetching = false;
    private FirebaseRemoteConfig remoteConfig;

    private RemoteAdConfigManager() {
        initRemoteConfig();
        fetchConfig();
    }

    public static RemoteAdConfigManager getInstance() {
        if (instance == null) {
            synchronized (RemoteAdConfigManager.class) {
                if (instance == null) {
                    instance = new RemoteAdConfigManager();
                }
            }
        }
        return instance;
    }

    private void initRemoteConfig() {
        try {
            remoteConfig = FirebaseRemoteConfig.getInstance();
            FirebaseRemoteConfigSettings configSettings = new FirebaseRemoteConfigSettings.Builder()
                    .setMinimumFetchIntervalInSeconds(BuildConfig.DEBUG ? 60 : 3600)
                    .build();
            remoteConfig.setConfigSettingsAsync(configSettings);

            Map<String, Object> defaults = new HashMap<>();
            defaults.put(KEY_MAX_DAILY_REWARDED, 25L);
            defaults.put(KEY_MAX_DAILY_INTERSTITIAL, 4L);
            defaults.put(KEY_REWARDED_COOLDOWN_SEC, 600L); // 10 minutes
            defaults.put(KEY_INTERSTITIAL_COOLDOWN_SEC, 180L); // 3 minutes
            defaults.put(KEY_AD_REWARD_LYX, 50.0);
            defaults.put(KEY_SPIN_COOLDOWN_SEC, 900L); // 15 minutes
            defaults.put(KEY_MAX_DAILY_SPINS, 4L); // ad-gated spins only; the 5th spin/day is free
            defaults.put(KEY_MAX_DAILY_BOOSTS, 5L);
            defaults.put(KEY_APP_OPEN_INTERVAL_SEC, 14400L); // 4 hours
            defaults.put(KEY_APP_OPEN_BG_THRESHOLD_SEC, 30L); // 30 seconds away

            remoteConfig.setDefaultsAsync(defaults);

            remoteConfig.fetchAndActivate().addOnCompleteListener(task -> {
                if (task.isSuccessful()) {
                    Log.d(TAG, "Firebase Remote Config parameters activated: " + task.getResult());
                } else {
                    Log.w(TAG, "Firebase Remote Config fetch failed, using defaults");
                }
            });
        } catch (Exception e) {
            Log.w(TAG, "RemoteConfig initialization error: " + e.getMessage());
        }
    }

    public void fetchConfig() {
        if (isFetching || (lastFetchTime > 0 && System.currentTimeMillis() - lastFetchTime < CACHE_TTL_MS)) {
            return;
        }

        isFetching = true;
        DatabaseReference adsRef = FirebaseDatabase.getInstance().getReference("config").child("ads");
        adsRef.addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                isFetching = false;
                lastFetchTime = System.currentTimeMillis();

                if (snapshot.exists()) {
                    String high = snapshot.child("rewardedHighUnitId").getValue(String.class);
                    if (high != null && !high.trim().isEmpty()) rewardedHighUnitId = high.trim();

                    String med = snapshot.child("rewardedMediumUnitId").getValue(String.class);
                    if (med != null && !med.trim().isEmpty()) rewardedMediumUnitId = med.trim();

                    String all = snapshot.child("rewardedAllUnitId").getValue(String.class);
                    if (all != null && !all.trim().isEmpty()) rewardedAllUnitId = all.trim();

                    Log.d(TAG, "Remote ads config fetched successfully: high=" + rewardedHighUnitId);
                } else {
                    Log.d(TAG, "No remote /config/ads node found, using production fallback unit IDs");
                }
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                isFetching = false;
                Log.w(TAG, "Remote ads config fetch cancelled: " + error.getMessage());
            }
        });

        if (remoteConfig != null) {
            try {
                remoteConfig.fetchAndActivate();
            } catch (Exception ignored) {}
        }
    }

    public int getMaxDailyRewarded() {
        if (remoteConfig != null) {
            long val = remoteConfig.getLong(KEY_MAX_DAILY_REWARDED);
            if (val > 0) return (int) Math.max(val, 25L);
        }
        return 25;
    }

    public int getMaxDailyInterstitial() {
        if (remoteConfig != null) {
            return (int) remoteConfig.getLong(KEY_MAX_DAILY_INTERSTITIAL);
        }
        return 4;
    }

    public long getRewardedCooldownMs() {
        if (remoteConfig != null) {
            return remoteConfig.getLong(KEY_REWARDED_COOLDOWN_SEC) * 1000L;
        }
        return 600 * 1000L; // 10 minutes
    }

    public long getRewardedCooldownSec() {
        if (remoteConfig != null) {
            return remoteConfig.getLong(KEY_REWARDED_COOLDOWN_SEC);
        }
        return 600L;
    }

    public long getInterstitialCooldownMs() {
        if (remoteConfig != null) {
            return remoteConfig.getLong(KEY_INTERSTITIAL_COOLDOWN_SEC) * 1000L;
        }
        return 180 * 1000L; // 3 minutes
    }

    public long getInterstitialCooldownSec() {
        if (remoteConfig != null) {
            return remoteConfig.getLong(KEY_INTERSTITIAL_COOLDOWN_SEC);
        }
        return 180L;
    }

    public double getAdRewardLyx() {
        if (remoteConfig != null) {
            return remoteConfig.getDouble(KEY_AD_REWARD_LYX);
        }
        return 50.0;
    }

    public long getSpinCooldownMs() {
        if (remoteConfig != null) {
            return remoteConfig.getLong(KEY_SPIN_COOLDOWN_SEC) * 1000L;
        }
        return 900 * 1000L; // 15 minutes
    }

    public long getSpinCooldownSec() {
        if (remoteConfig != null) {
            return remoteConfig.getLong(KEY_SPIN_COOLDOWN_SEC);
        }
        return 900L;
    }

    /** Ad-gated spins only (4/day); the 5th spin/day is free and isn't tracked here. */
    public int getMaxDailySpins() {
        if (remoteConfig != null) {
            return (int) remoteConfig.getLong(KEY_MAX_DAILY_SPINS);
        }
        return 4;
    }

    public int getMaxDailyBoosts() {
        if (remoteConfig != null) {
            return (int) remoteConfig.getLong(KEY_MAX_DAILY_BOOSTS);
        }
        return 5;
    }

    public long getAppOpenIntervalMs() {
        if (remoteConfig != null) {
            return remoteConfig.getLong(KEY_APP_OPEN_INTERVAL_SEC) * 1000L;
        }
        return 14400 * 1000L; // 4 hours
    }

    public long getAppOpenIntervalSec() {
        if (remoteConfig != null) {
            return remoteConfig.getLong(KEY_APP_OPEN_INTERVAL_SEC);
        }
        return 14400L;
    }

    public long getAppOpenBgThresholdMs() {
        if (remoteConfig != null) {
            return remoteConfig.getLong(KEY_APP_OPEN_BG_THRESHOLD_SEC) * 1000L;
        }
        return 30 * 1000L; // 30 seconds
    }

    public long getAppOpenBgThresholdSec() {
        if (remoteConfig != null) {
            return remoteConfig.getLong(KEY_APP_OPEN_BG_THRESHOLD_SEC);
        }
        return 30L;
    }

    public String getAdUnitIdForTier(int tier) {
        if (System.currentTimeMillis() - lastFetchTime > CACHE_TTL_MS) {
            fetchConfig();
        }

        switch (tier) {
            case 0:
                return rewardedHighUnitId;
            case 1:
                return rewardedMediumUnitId;
            case 2:
            default:
                return rewardedAllUnitId;
        }
    }

    public String getRewardedHighUnitId() {
        return rewardedHighUnitId;
    }

    public String getRewardedMediumUnitId() {
        return rewardedMediumUnitId;
    }

    public String getRewardedAllUnitId() {
        return rewardedAllUnitId;
    }
}
