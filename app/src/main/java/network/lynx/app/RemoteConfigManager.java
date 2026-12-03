package network.lynx.app;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;

import com.google.firebase.remoteconfig.FirebaseRemoteConfig;
import com.google.firebase.remoteconfig.FirebaseRemoteConfigSettings;

import java.util.HashMap;
import java.util.Map;

/**
 * Lightweight Remote Config wrapper for Phase 0 / Phase 1 feature flags.
 *
 * All flags have safe local defaults so the app behaves correctly even before
 * the first successful fetch (offline / first launch). Call {@link #fetchAndActivate()}
 * once on app start; getters never block and never throw.
 */
public final class RemoteConfigManager {
    private static final String TAG = "RemoteConfigManager";

    public static final String KEY_ENABLE_DAY1_AUTO_STREAK = "enable_day1_auto_streak";
    public static final String KEY_ENABLE_ONE_TAP_ONBOARDING = "enable_one_tap_onboarding";
    public static final String KEY_ENABLE_FIRST_SESSION_CELEBRATION = "enable_first_session_celebration";
    public static final String KEY_ENABLE_LYX_SINKS = "enable_lyx_sinks";
    public static final String KEY_ENABLE_STREAK_RESURRECTION = "enable_streak_resurrection";
    public static final String KEY_ENABLE_WEEKLY_RECAP = "enable_weekly_recap";
    public static final String KEY_ENABLE_SQUAD_WARS = "enable_squad_wars";
    public static final String KEY_ENABLE_RANK_CARDS = "enable_rank_cards";
    public static final String KEY_ENABLE_INTEGRITY = "enable_integrity";
    public static final String KEY_ENABLE_LEADERBOARD_CACHE = "enable_leaderboard_cache";

    public static final String KEY_AMBASSADOR_SPRINT_ACTIVE = "ambassador_sprint_active";
    public static final String KEY_AMBASSADOR_SPRINT_TITLE = "ambassador_sprint_title";
    public static final String KEY_AMBASSADOR_SPRINT_SUBTITLE = "ambassador_sprint_subtitle";
    public static final String KEY_AMBASSADOR_YOUTUBE_URL = "ambassador_youtube_url";
    public static final String KEY_DAILY_SPIN_MAX_PER_DAY = "daily_spin_max_per_day";
    public static final String KEY_MAINTENANCE_NOTICE_ACTIVE = "maintenance_notice_active";
    public static final String KEY_MAINTENANCE_NOTICE_TEXT = "maintenance_notice_text";
    public static final String KEY_WHITEPAPER_URL = "whitepaper_url";

    private static final String DEFAULT_AMBASSADOR_SPRINT_TITLE = "250,000 LYX Ambassador Sprint";
    private static final String DEFAULT_AMBASSADOR_SPRINT_SUBTITLE =
            "Invite friends who complete 3 daily 24h sessions to climb the Top 10.";
    private static final String DEFAULT_WHITEPAPER_URL = AppConfig.WHITEPAPER_URL;

    private static volatile RemoteConfigManager instance;
    private final FirebaseRemoteConfig remoteConfig;

    private RemoteConfigManager(@NonNull Context context) {
        remoteConfig = FirebaseRemoteConfig.getInstance();
        applyDefaults();
        try {
            FirebaseRemoteConfigSettings settings = new FirebaseRemoteConfigSettings.Builder()
                    .setMinimumFetchIntervalInSeconds(BuildConfig.DEBUG ? 0 : 3600)
                    .build();
            remoteConfig.setConfigSettingsAsync(settings);
        } catch (Exception e) {
            Log.w(TAG, "setConfigSettings failed: " + e.getMessage());
        }
    }

    public static RemoteConfigManager getInstance(@NonNull Context context) {
        if (instance == null) {
            synchronized (RemoteConfigManager.class) {
                if (instance == null) {
                    instance = new RemoteConfigManager(context);
                }
            }
        }
        return instance;
    }

    /**
     * Pure, Firebase-free construction of the defaults map - kept separate from
     * {@link #applyDefaults()} so the exact default value and type for every key is directly
     * unit-testable without a live FirebaseRemoteConfig/FirebaseApp instance.
     */
    static Map<String, Object> buildDefaults() {
        Map<String, Object> defaults = new HashMap<>();
        defaults.put(KEY_ENABLE_DAY1_AUTO_STREAK, true);
        defaults.put(KEY_ENABLE_ONE_TAP_ONBOARDING, true);
        defaults.put(KEY_ENABLE_FIRST_SESSION_CELEBRATION, true);
        defaults.put(KEY_ENABLE_LYX_SINKS, true);
        defaults.put(KEY_ENABLE_STREAK_RESURRECTION, true);
        defaults.put(KEY_ENABLE_WEEKLY_RECAP, true);
        defaults.put(KEY_ENABLE_SQUAD_WARS, true);
        defaults.put(KEY_ENABLE_RANK_CARDS, true);
        defaults.put(KEY_ENABLE_INTEGRITY, true);
        defaults.put(KEY_ENABLE_LEADERBOARD_CACHE, true);
        defaults.put(KEY_AMBASSADOR_SPRINT_ACTIVE, false);
        defaults.put(KEY_AMBASSADOR_SPRINT_TITLE, DEFAULT_AMBASSADOR_SPRINT_TITLE);
        defaults.put(KEY_AMBASSADOR_SPRINT_SUBTITLE, DEFAULT_AMBASSADOR_SPRINT_SUBTITLE);
        defaults.put(KEY_AMBASSADOR_YOUTUBE_URL, "");
        defaults.put(KEY_DAILY_SPIN_MAX_PER_DAY, 3L);
        defaults.put(KEY_MAINTENANCE_NOTICE_ACTIVE, false);
        defaults.put(KEY_MAINTENANCE_NOTICE_TEXT, "");
        defaults.put(KEY_WHITEPAPER_URL, DEFAULT_WHITEPAPER_URL);
        return defaults;
    }

    private void applyDefaults() {
        try {
            remoteConfig.setDefaultsAsync(buildDefaults());
        } catch (Exception e) {
            Log.w(TAG, "setDefaults failed: " + e.getMessage());
        }
    }

    /** Fetch + activate. Safe to call once on app start; failures keep local defaults. */
    public void fetchAndActivate() {
        try {
            remoteConfig.fetchAndActivate().addOnCompleteListener(task -> {
                if (task.isSuccessful()) {
                    Log.d(TAG, "RemoteConfig activated=" + task.getResult());
                } else {
                    Log.w(TAG, "RemoteConfig fetch failed: " + task.getException());
                }
            });
        } catch (Exception e) {
            Log.w(TAG, "fetchAndActivate error: " + e.getMessage());
        }
    }

    public boolean isDay1AutoStreakEnabled() {
        try {
            return remoteConfig.getBoolean(KEY_ENABLE_DAY1_AUTO_STREAK);
        } catch (Exception e) {
            return true;
        }
    }

    public boolean isOneTapOnboardingEnabled() {
        try {
            return remoteConfig.getBoolean(KEY_ENABLE_ONE_TAP_ONBOARDING);
        } catch (Exception e) {
            return true;
        }
    }

    public boolean isFirstSessionCelebrationEnabled() {
        try {
            return remoteConfig.getBoolean(KEY_ENABLE_FIRST_SESSION_CELEBRATION);
        } catch (Exception e) {
            return true;
        }
    }

    public boolean isLyxSinksEnabled() {
        try {
            return remoteConfig.getBoolean(KEY_ENABLE_LYX_SINKS);
        } catch (Exception e) {
            return true;
        }
    }

    public boolean isStreakResurrectionEnabled() {
        try {
            return remoteConfig.getBoolean(KEY_ENABLE_STREAK_RESURRECTION);
        } catch (Exception e) {
            return true;
        }
    }

    public boolean isWeeklyRecapEnabled() {
        try {
            return remoteConfig.getBoolean(KEY_ENABLE_WEEKLY_RECAP);
        } catch (Exception e) {
            return true;
        }
    }

    public boolean isSquadWarsEnabled() {
        try {
            return remoteConfig.getBoolean(KEY_ENABLE_SQUAD_WARS);
        } catch (Exception e) {
            return true;
        }
    }

    public boolean isRankCardsEnabled() {
        try {
            return remoteConfig.getBoolean(KEY_ENABLE_RANK_CARDS);
        } catch (Exception e) {
            return true;
        }
    }

    public boolean isIntegrityEnabled() {
        try {
            return remoteConfig.getBoolean(KEY_ENABLE_INTEGRITY);
        } catch (Exception e) {
            return true;
        }
    }

    public boolean isLeaderboardCacheEnabled() {
        try {
            return remoteConfig.getBoolean(KEY_ENABLE_LEADERBOARD_CACHE);
        } catch (Exception e) {
            return true;
        }
    }

    public boolean isAmbassadorSprintActive() {
        try {
            return remoteConfig.getBoolean(KEY_AMBASSADOR_SPRINT_ACTIVE);
        } catch (Exception e) {
            return false;
        }
    }

    public String getAmbassadorSprintTitle() {
        try {
            String v = remoteConfig.getString(KEY_AMBASSADOR_SPRINT_TITLE);
            return v.isEmpty() ? DEFAULT_AMBASSADOR_SPRINT_TITLE : v;
        } catch (Exception e) {
            return DEFAULT_AMBASSADOR_SPRINT_TITLE;
        }
    }

    public String getAmbassadorSprintSubtitle() {
        try {
            String v = remoteConfig.getString(KEY_AMBASSADOR_SPRINT_SUBTITLE);
            return v.isEmpty() ? DEFAULT_AMBASSADOR_SPRINT_SUBTITLE : v;
        } catch (Exception e) {
            return DEFAULT_AMBASSADOR_SPRINT_SUBTITLE;
        }
    }

    public String getAmbassadorYoutubeUrl() {
        try {
            return remoteConfig.getString(KEY_AMBASSADOR_YOUTUBE_URL);
        } catch (Exception e) {
            return "";
        }
    }

    public long getDailySpinMaxPerDay() {
        try {
            long v = remoteConfig.getLong(KEY_DAILY_SPIN_MAX_PER_DAY);
            return v > 0 ? v : 3L;
        } catch (Exception e) {
            return 3L;
        }
    }

    public boolean isMaintenanceNoticeActive() {
        try {
            return remoteConfig.getBoolean(KEY_MAINTENANCE_NOTICE_ACTIVE);
        } catch (Exception e) {
            return false;
        }
    }

    public String getMaintenanceNoticeText() {
        try {
            return remoteConfig.getString(KEY_MAINTENANCE_NOTICE_TEXT);
        } catch (Exception e) {
            return "";
        }
    }

    public String getWhitepaperUrl() {
        try {
            String url = remoteConfig.getString(KEY_WHITEPAPER_URL);
            return (url == null || url.trim().isEmpty()) ? DEFAULT_WHITEPAPER_URL : url.trim();
        } catch (Exception e) {
            return DEFAULT_WHITEPAPER_URL;
        }
    }
}