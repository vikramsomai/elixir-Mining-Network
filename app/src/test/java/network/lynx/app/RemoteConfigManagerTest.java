package network.lynx.app;

import org.junit.Test;

import java.util.Map;

import static org.junit.Assert.*;

/**
 * RemoteConfigManager's getters require a live FirebaseRemoteConfig/FirebaseApp instance, which
 * isn't available in a plain JUnit test (this project has no Robolectric). buildDefaults() is a
 * pure, Firebase-free static method extracted specifically so the fallback/default values and
 * key naming can still be locked down here - mirrors DailySpinManagerTest/DailyStreakManagerTest's
 * style of testing the pure core of a Firebase-touching class.
 */
public class RemoteConfigManagerTest {

    @Test
    public void buildDefaults_containsExactlyEighteenKeys() {
        Map<String, Object> defaults = RemoteConfigManager.buildDefaults();
        assertEquals(18, defaults.size());
        assertEquals(AppConfig.WHITEPAPER_URL,
                defaults.get(RemoteConfigManager.KEY_WHITEPAPER_URL));
    }

    // ==================== Pre-existing feature flags (all default true) ====================

    @Test
    public void existingFeatureFlags_defaultToTrue() {
        Map<String, Object> defaults = RemoteConfigManager.buildDefaults();
        String[] keys = {
                RemoteConfigManager.KEY_ENABLE_DAY1_AUTO_STREAK,
                RemoteConfigManager.KEY_ENABLE_ONE_TAP_ONBOARDING,
                RemoteConfigManager.KEY_ENABLE_FIRST_SESSION_CELEBRATION,
                RemoteConfigManager.KEY_ENABLE_LYX_SINKS,
                RemoteConfigManager.KEY_ENABLE_STREAK_RESURRECTION,
                RemoteConfigManager.KEY_ENABLE_WEEKLY_RECAP,
                RemoteConfigManager.KEY_ENABLE_SQUAD_WARS,
                RemoteConfigManager.KEY_ENABLE_RANK_CARDS,
                RemoteConfigManager.KEY_ENABLE_INTEGRITY,
                RemoteConfigManager.KEY_ENABLE_LEADERBOARD_CACHE
        };
        for (String key : keys) {
            assertEquals(key + " must default to true", Boolean.TRUE, defaults.get(key));
        }
    }

    // ==================== New keys: values, types, and key naming ====================

    @Test
    public void ambassadorSprintActive_defaultsToFalse_asBoolean() {
        Object v = RemoteConfigManager.buildDefaults().get(RemoteConfigManager.KEY_AMBASSADOR_SPRINT_ACTIVE);
        assertTrue(v instanceof Boolean);
        assertEquals(Boolean.FALSE, v);
        assertEquals("ambassador_sprint_active", RemoteConfigManager.KEY_AMBASSADOR_SPRINT_ACTIVE);
    }

    @Test
    public void ambassadorSprintTitle_hasExpectedDefaultCopy() {
        Object v = RemoteConfigManager.buildDefaults().get(RemoteConfigManager.KEY_AMBASSADOR_SPRINT_TITLE);
        assertEquals("250,000 LYX Ambassador Sprint", v);
        assertEquals("ambassador_sprint_title", RemoteConfigManager.KEY_AMBASSADOR_SPRINT_TITLE);
    }

    @Test
    public void ambassadorSprintSubtitle_hasExpectedDefaultCopy() {
        Object v = RemoteConfigManager.buildDefaults().get(RemoteConfigManager.KEY_AMBASSADOR_SPRINT_SUBTITLE);
        assertEquals("Invite friends who complete 3 daily 24h sessions to climb the Top 10.", v);
        assertEquals("ambassador_sprint_subtitle", RemoteConfigManager.KEY_AMBASSADOR_SPRINT_SUBTITLE);
    }

    @Test
    public void ambassadorYoutubeUrl_defaultsToEmptyString() {
        Object v = RemoteConfigManager.buildDefaults().get(RemoteConfigManager.KEY_AMBASSADOR_YOUTUBE_URL);
        assertEquals("", v);
        assertEquals("ambassador_youtube_url", RemoteConfigManager.KEY_AMBASSADOR_YOUTUBE_URL);
    }

    @Test
    public void dailySpinMaxPerDay_defaultsToThree_asLong() {
        Object v = RemoteConfigManager.buildDefaults().get(RemoteConfigManager.KEY_DAILY_SPIN_MAX_PER_DAY);
        assertTrue(v instanceof Long);
        assertEquals(3L, v);
        assertEquals("daily_spin_max_per_day", RemoteConfigManager.KEY_DAILY_SPIN_MAX_PER_DAY);
    }

    @Test
    public void maintenanceNoticeActive_defaultsToFalse_asBoolean() {
        Object v = RemoteConfigManager.buildDefaults().get(RemoteConfigManager.KEY_MAINTENANCE_NOTICE_ACTIVE);
        assertTrue(v instanceof Boolean);
        assertEquals(Boolean.FALSE, v);
        assertEquals("maintenance_notice_active", RemoteConfigManager.KEY_MAINTENANCE_NOTICE_ACTIVE);
    }

    @Test
    public void maintenanceNoticeText_defaultsToEmptyString() {
        Object v = RemoteConfigManager.buildDefaults().get(RemoteConfigManager.KEY_MAINTENANCE_NOTICE_TEXT);
        assertEquals("", v);
        assertEquals("maintenance_notice_text", RemoteConfigManager.KEY_MAINTENANCE_NOTICE_TEXT);
    }
}
