package network.lynx.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * MiningEngine — The single source of truth for all mining rate calculations.
 *
 * ╔══════════════════════════════════════════════════════════════╗
 * ║  ARCHITECTURE: Every rate calculation in the app MUST       ║
 * ║  go through MiningEngine. No other class should compute     ║
 * ║  mining rates or multipliers independently.                 ║
 * ╚══════════════════════════════════════════════════════════════╝
 *
 * Rate formula:
 *   effectiveRate = BASE_RATE * adMultiplier * permanentMultiplier
 *                   * temporaryMultiplier * twitterMultiplier
 *                   * dailyCheckinMultiplier * streakMultiplier
 *                   * (1 + achievementBoost) * referralMultiplier
 *
 * Design decisions:
 * 1. MiningEngine does NOT manage boost state — that's BoostManager's job.
 *    It only READS boost state to compute rates.
 * 2. All time comparisons use AntiCheatValidator.getServerTime()
 * 3. Duplicate boost stacking is prevented via activeBoostTypes set
 * 4. Rate changes are logged via MiningLogger
 * 5. Thread-safe singleton with double-checked locking
 * 6. Cached rate with dirty flag — recalculated only when boosts change
 *
 * Dependencies:
 * - BoostManager: boost activation state
 * - MiningStreakManager: streak multiplier
 * - AchievementManager: achievement bonus
 * - AntiCheatValidator: server time
 * - MiningLogger: event logging
 */
public class MiningEngine {
    private static final String TAG = "MiningEngine";
    private static volatile MiningEngine instance;

    // ==================== RATE CONSTANTS (Single source of truth) ====================

    /** Base mining rate: ~0.833 LYX/hour = 20 LYX/24h session (Lynx 2.0 Profitable Economy) */
    public static final float BASE_RATE_PER_SECOND = 0.0002315f;

    /** 2x multiplier when user watches a rewarded ad before mining */
    public static final float AD_BOOST_MULTIPLIER = 2.0f;

    /** 1.5x multiplier from temporary boost (watching boost ad) */
    public static final float TEMPORARY_BOOST_MULTIPLIER = 1.5f;

    /** 1.2x multiplier from Twitter/social follow task */
    public static final float TWITTER_BOOST_MULTIPLIER = 1.2f;

    /** 1.1x multiplier from daily check-in */
    public static final float DAILY_CHECKIN_MULTIPLIER = 1.1f;

    public static final float TELEGRAM_BOOST_MULTIPLIER = 1.15f;
    public static final float DISCORD_BOOST_MULTIPLIER = 1.15f;
    public static final float YOUTUBE_BOOST_MULTIPLIER = 1.15f;
    public static final float SHARE_BOOST_MULTIPLIER = 1.10f;

    /** Per-referral bonus: +5% per active referral, capped at 50% (10 referrals max) */
    public static final float REFERRAL_BONUS_PER_USER = 0.05f;

    /** Maximum referral bonus cap (+50% for 10 active teammates) */
    public static final float MAX_REFERRAL_BONUS = 0.50f;

    /** Mining session duration: 24 hours */
    public static final long MINING_DURATION_MS = 24 * 60 * 60 * 1000L;

    /** Maximum allowed single-session earning (anti-cheat cap) */
    public static final double MAX_SESSION_EARNING = 500.0;

    // ==================== BOOST TYPE IDENTIFIERS ====================

    public static final String BOOST_AD = "AD_BOOST";
    public static final String BOOST_TEMPORARY = "TEMPORARY_BOOST";
    public static final String BOOST_PERMANENT = "PERMANENT_BOOST";
    public static final String BOOST_TWITTER = "TWITTER_BOOST";
    public static final String BOOST_DAILY_CHECKIN = "DAILY_CHECKIN_BOOST";
    public static final String BOOST_TELEGRAM = "TELEGRAM_BOOST";
    public static final String BOOST_DISCORD = "DISCORD_BOOST";
    public static final String BOOST_YOUTUBE = "YOUTUBE_BOOST";
    public static final String BOOST_SHARE = "SHARE_BOOST";
    public static final String BOOST_STREAK = "STREAK_MULTIPLIER";
    public static final String BOOST_ACHIEVEMENT = "ACHIEVEMENT_BONUS";
    public static final String BOOST_REFERRAL = "REFERRAL_BONUS";
    public static final String BOOST_TURBO_HOUR = "TURBO_HOUR";
    public static final String BOOST_LEVEL = "LEVEL_BONUS";
    public static final String BOOST_SPIN = "SPIN_SPEED_BOOST";
    public static final String BOOST_SECURITY_CIRCLE = "SECURITY_CIRCLE";
    public static final String BOOST_TEAM = "TEAM_MINING";
    public static final String BOOST_PHASE = "MINING_PHASE";
    public static final String BOOST_EVENT = "COUNTDOWN_EVENT";

    // ==================== DEPENDENCIES ====================

    private final Context context;
    private final SharedPreferences prefs;
    private AntiCheatValidator antiCheat;
    private MiningLogger logger;

    // Cached rate — invalidated when any boost changes
    private float cachedRatePerSecond = -1f;
    private volatile boolean rateDirty = true;
    // Time-based boosts (temporary, spin, turbo, comeback, milestone) expire without
    // anyone calling invalidateRate(), so the cache must also expire on its own.
    private static final long RATE_CACHE_TTL_MS = 15_000L;
    private volatile long cachedAtMs = 0L;

    // Active boost tracking (prevents duplicate stacking)
    private final Set<String> activeBoostTypes = Collections.synchronizedSet(new HashSet<>());

    // Referral count (updated from Firebase via BoostManager or MiningFragment)
    private int activeReferralCount = 0;

    // Rate change listeners
    private final List<RateChangeListener> rateListeners = new ArrayList<>();

    // ==================== INTERFACES ====================

    public interface RateChangeListener {
        void onRateChanged(float newRatePerHour, float totalMultiplier, String rateBreakdown);
    }

    // ==================== SINGLETON ====================

    private MiningEngine(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = this.context.getSharedPreferences("MiningEngine", Context.MODE_PRIVATE);

        // Load persisted referral count
        activeReferralCount = prefs.getInt("activeReferralCount", 0);

        try {
            this.antiCheat = AntiCheatValidator.getInstance(this.context);
        } catch (Exception e) {
            Log.w(TAG, "AntiCheatValidator not available, using local time", e);
        }

        try {
            this.logger = MiningLogger.getInstance(this.context);
        } catch (Exception e) {
            Log.w(TAG, "MiningLogger not available", e);
        }
    }

    public static MiningEngine getInstance(Context context) {
        if (instance == null) {
            synchronized (MiningEngine.class) {
                if (instance == null) {
                    instance = new MiningEngine(context);
                }
            }
        }
        return instance;
    }

    // ==================== CORE RATE CALCULATION ====================

    public float getBaseRatePerSecond() {
        double ratePerHour = EconomyConfigManager.getInstance().getBaseRatePerHour();
        if (ratePerHour > 0) {
            return (float) (ratePerHour / 3600.0);
        }
        return BASE_RATE_PER_SECOND;
    }

    public float getBaseRatePerHour() {
        double ratePerHour = EconomyConfigManager.getInstance().getBaseRatePerHour();
        if (ratePerHour > 0) {
            return (float) ratePerHour;
        }
        return BASE_RATE_PER_SECOND * 3600f;
    }

    /**
     * Calculate the current mining rate per second.
     * This is the AUTHORITATIVE rate calculation for the entire app.
     *
     * Uses cached value unless invalidated by invalidateRate().
     */
    public float getCurrentRatePerSecond() {
        if (!rateDirty && cachedRatePerSecond >= 0
                && System.currentTimeMillis() - cachedAtMs < RATE_CACHE_TTL_MS) {
            return cachedRatePerSecond;
        }

        float rate = getBaseRatePerSecond();
        activeBoostTypes.clear();

        try {
            BoostManager boostManager = BoostManager.getInstance();

            // 1. Ad boost (2x)
            if (boostManager.isAdWatched()) {
                rate *= AD_BOOST_MULTIPLIER;
                activeBoostTypes.add(BOOST_AD);
            }

            // 2. Permanent boost (invite 3 friends)
            if (boostManager.hasPermanentBoost()) {
                float permMultiplier = boostManager.getPermanentBoostMultiplier();
                if (permMultiplier > 1.0f && permMultiplier <= 5.0f) { // Sanity check
                    rate *= permMultiplier;
                    activeBoostTypes.add(BOOST_PERMANENT);
                }
            }

            // 2b. OG Founder Permanent Boost (+15%)
            boolean isOgFounder = false;
            if (context != null) {
                SharedPreferences userPrefs = context.getSharedPreferences("userData", Context.MODE_PRIVATE);
                if (userPrefs != null) {
                    isOgFounder = userPrefs.getBoolean("isOgFounder", false);
                }
            }
            if (isOgFounder) {
                rate *= 1.15f;
                activeBoostTypes.add("OG_FOUNDER_BOOST");
            }

            // 2c. Hardware Rig Synergy Boost (Lv.2: +5%, Lv.3: +10%)
            int rigLevel = 1;
            if (context != null) {
                SharedPreferences userPrefs = context.getSharedPreferences("userData", Context.MODE_PRIVATE);
                if (userPrefs != null) {
                    rigLevel = userPrefs.getInt("rigLevel", userPrefs.getInt("passive_mining_level", 1));
                }
            }
            if (rigLevel >= 3) {
                rate *= 1.10f;
                activeBoostTypes.add("RIG_SYNERGY_L3");
            } else if (rigLevel >= 2) {
                rate *= 1.05f;
                activeBoostTypes.add("RIG_SYNERGY_L2");
            }

            // 3. Temporary boost (1.5x default, or 2x/3x/5x/10x from a Boost ad tier)
            if (boostManager.isTemporaryBoostActive()) {
                rate *= boostManager.getTemporaryBoostMultiplier();
                activeBoostTypes.add(BOOST_TEMPORARY);
            }

            // 4. Twitter boost (1.2x)
            if (boostManager.isTwitterBoostActive()) {
                rate *= TWITTER_BOOST_MULTIPLIER;
                activeBoostTypes.add(BOOST_TWITTER);
            }

            // 5. Daily check-in boost (1.1x)
            if (boostManager.isDailyCheckinBoostActive()) {
                rate *= DAILY_CHECKIN_MULTIPLIER;
                activeBoostTypes.add(BOOST_DAILY_CHECKIN);
            }

            // 6. Telegram boost (1.15x)
            if (boostManager.isTelegramBoostActive()) {
                rate *= TELEGRAM_BOOST_MULTIPLIER;
                activeBoostTypes.add(BOOST_TELEGRAM);
            }

            // 7. Discord boost (1.15x)
            if (boostManager.isDiscordBoostActive()) {
                rate *= DISCORD_BOOST_MULTIPLIER;
                activeBoostTypes.add(BOOST_DISCORD);
            }

            // 8. YouTube boost (1.15x)
            if (boostManager.isYouTubeBoostActive()) {
                rate *= YOUTUBE_BOOST_MULTIPLIER;
                activeBoostTypes.add(BOOST_YOUTUBE);
            }

            // 9. App Share boost (1.10x)
            if (boostManager.isShareBoostActive()) {
                rate *= SHARE_BOOST_MULTIPLIER;
                activeBoostTypes.add(BOOST_SHARE);
            }

        } catch (IllegalStateException e) {
            // BoostManager not initialized yet — use base rate
            Log.w(TAG, "BoostManager not initialized, using base rate");
        }

        // 6. Mining streak multiplier
        try {
            MiningStreakManager streakManager = MiningStreakManager.getInstance(context);
            float streakMultiplier = streakManager.getCurrentMultiplier();
            if (streakMultiplier > 1.0f) {
                rate *= streakMultiplier;
                activeBoostTypes.add(BOOST_STREAK);
            }
        } catch (Exception e) {
            // MiningStreakManager not initialized
        }

        // 6b. Daily Boost Milestone Pro multiplier (+15% for 24h after 5 voluntary boosts)
        try {
            double milestoneMult = DailyBoostMilestoneManager.getInstance()
                    .getMultiplier(context, System.currentTimeMillis());
            if (milestoneMult > 1.0) {
                rate *= (float) milestoneMult;
                activeBoostTypes.add("DAILY_PRO_15");
            }
        } catch (Exception ignored) {}

        // 7. Achievement bonus (additive, not multiplicative)
        try {
            AchievementManager achievementManager = AchievementManager.getInstance(context);
            float achievementBoost = achievementManager.getTotalAchievementBoost();
            if (achievementBoost > 0 && achievementBoost <= 1.0f) { // Cap at 100%
                rate *= (1 + achievementBoost);
                activeBoostTypes.add(BOOST_ACHIEVEMENT);
            }
        } catch (Exception e) {
            // AchievementManager not initialized
        }

        // 8. Referral bonus (5% per active referral, capped at 25%)
        if (activeReferralCount > 0) {
            float referralBonus = Math.min(
                    activeReferralCount * REFERRAL_BONUS_PER_USER,
                    MAX_REFERRAL_BONUS);
            rate *= (1 + referralBonus);
            activeBoostTypes.add(BOOST_REFERRAL);
        }

        // 9. Turbo Hour (3x boost from TurboHourManager)
        try {
            TurboHourManager turboMgr = TurboHourManager.getInstance(context);
            if (turboMgr.isTurboActive()) {
                rate *= TurboHourManager.TURBO_MULTIPLIER;
                activeBoostTypes.add(BOOST_TURBO_HOUR);
            }
        } catch (Exception e) {
            // TurboHourManager not initialized
        }

        // 10. Mining Level bonus (2% per level above 1, from MiningLevelManager)
        try {
            MiningLevelManager levelMgr = MiningLevelManager.getInstance(context);
            float levelBonus = levelMgr.getLevelMiningBonus();
            if (levelBonus > 0) {
                rate *= (1 + levelBonus);
                activeBoostTypes.add(BOOST_LEVEL);
            }
        } catch (Exception e) {
            // MiningLevelManager not initialized
        }

        // 11. Spin speed boost (temporary from LuckySpinRewardManager)
        try {
            android.content.SharedPreferences spinPrefs = context.getSharedPreferences(
                    "spin_speed_boost", Context.MODE_PRIVATE);
            long spinExpiry = spinPrefs.getLong("expiresAt", 0);
            if (spinExpiry > System.currentTimeMillis()) {
                float spinMultiplier = spinPrefs.getFloat("boostMultiplier", 1.0f);
                if (spinMultiplier > 1.0f && spinMultiplier <= 2.0f) {
                    rate *= spinMultiplier;
                    activeBoostTypes.add(BOOST_SPIN);
                }
            }
        } catch (Exception e) {
            // Spin boost prefs not available
        }

        // 12. Security Circle boost (+10% per active circle member, max 50%)
        try {
            SecurityCircleManager securityMgr = SecurityCircleManager.getInstance(context);
            if (securityMgr != null) {
                float circleBoost = securityMgr.getBoostMultiplier();
                if (circleBoost > 1.0f) {
                    rate *= circleBoost;
                    activeBoostTypes.add(BOOST_SECURITY_CIRCLE);
                }
            }
        } catch (Exception ignored) {}

        // 13. Team Mining boost
        try {
            TeamMiningManager teamMgr = TeamMiningManager.getInstance(context);
            if (teamMgr != null && teamMgr.hasTeam()) {
                float teamBoost = teamMgr.getTeamBoost();
                if (teamBoost > 1.0f) {
                    rate *= teamBoost;
                    activeBoostTypes.add(BOOST_TEAM);
                }
            }
        } catch (Exception ignored) {}

        // 14. Mining Phase multiplier (early adopter bonus)
        try {
            MiningPhaseManager phaseMgr = MiningPhaseManager.getInstance(context);
            if (phaseMgr != null) {
                float phaseMultiplier = phaseMgr.getTotalPhaseMultiplier();
                if (phaseMultiplier > 1.0f) {
                    rate *= phaseMultiplier;
                    activeBoostTypes.add(BOOST_PHASE);
                }
            }
        } catch (Exception ignored) {}

        // 15. Event multiplier (flash events, happy hour, etc.)
        // Events removed in zero-payout model

        // 16. Lynex 2.0 Comeback 2x Multiplier (48h active boost)
        try {
            SharedPreferences cbPrefs = context.getSharedPreferences("userData", Context.MODE_PRIVATE);
            long boostExpiresAt = cbPrefs.getLong("comeback_boost_expires_at", 0);
            if (boostExpiresAt > System.currentTimeMillis()) {
                rate *= 2.0f;
                activeBoostTypes.add("COMEBACK_2X_BOOST");
            }
        } catch (Exception ignored) {}

        cachedRatePerSecond = rate;
        cachedAtMs = System.currentTimeMillis();
        rateDirty = false;

        return rate;
    }

    /**
     * Calculates the user's unified live balance across the entire app.
     * Incorporates base Firebase balance plus real-time mined tokens if a mining session is currently active.
     */
    public static double getEffectiveUserBalance(Context context, double baseFirebaseBalance) {
        if (context == null) return baseFirebaseBalance;
        try {
            String uid = null;
            try {
                if (com.google.firebase.auth.FirebaseAuth.getInstance().getCurrentUser() != null) {
                    uid = com.google.firebase.auth.FirebaseAuth.getInstance().getCurrentUser().getUid();
                }
            } catch (Exception ignored) {}

            SharedPreferences userPrefs = context.getSharedPreferences("userData", Context.MODE_PRIVATE);
            if (uid == null && userPrefs != null) {
                uid = userPrefs.getString("userid", null);
            }

            SharedPreferences tokenPrefs = (uid != null)
                    ? context.getSharedPreferences("TokenPrefs_" + uid, Context.MODE_PRIVATE)
                    : null;

            MiningSyncManager syncManager = null;
            try {
                syncManager = MiningSyncManager.getInstance(context);
            } catch (Exception ignored) {}

            boolean isMining = false;
            long startTime = 0;

            if (syncManager != null) {
                // MiningSyncManager is the real-time cross-device source of truth
                isMining = syncManager.isMiningActive();
                startTime = syncManager.getMiningStartTime();
                if (baseFirebaseBalance <= 0) {
                    double syncCoins = syncManager.getCachedTotalCoins();
                    if (syncCoins > 0) {
                        baseFirebaseBalance = syncCoins;
                    }
                }
            } else {
                // Fallback only if syncManager is not yet initialized
                isMining = (tokenPrefs != null && tokenPrefs.getBoolean("isMiningActive", false))
                        || (userPrefs != null && userPrefs.getBoolean("isMiningActive", false));
                startTime = (tokenPrefs != null && tokenPrefs.getLong("startTime", 0) > 0)
                        ? tokenPrefs.getLong("startTime", 0)
                        : ((userPrefs != null) ? userPrefs.getLong("startTime", 0) : 0);

                if (!isMining || startTime <= 0) {
                    try {
                        SharedPreferences fbCache = context.getSharedPreferences("firebase_cache", Context.MODE_PRIVATE);
                        if (fbCache != null && fbCache.getBoolean("mining_active", false)) {
                            isMining = true;
                            if (startTime <= 0) {
                                startTime = fbCache.getLong("mining_start_time", 0);
                            }
                        }
                    } catch (Exception ignored) {}
                }
            }

            if (baseFirebaseBalance <= 0 && userPrefs != null) {
                baseFirebaseBalance = userPrefs.getFloat("baseTotalCoins", userPrefs.getFloat("totalCoins", 0f));
            }

            // CRITICAL: Only add mined tokens if mining is ACTUALLY active AND strictly within session duration!
            // When elapsed >= MINING_DURATION_MS, session has completed and will be credited to baseTotalCoins.
            // Adding mined tokens after expiration causes double-balance (e.g. 16 base + 16 mined = 32).
            if (isMining && startTime > 0) {
                long elapsed = System.currentTimeMillis() - startTime;
                if (elapsed > 0 && elapsed < MINING_DURATION_MS) {
                    double mined = getInstance(context).calculateMiningAmount(elapsed);
                    return baseFirebaseBalance + mined;
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Error computing effective balance", e);
        }
        return baseFirebaseBalance;
    }

    /**
     * Get current mining rate per hour.
     */
    public float getCurrentRatePerHour() {
        return getCurrentRatePerSecond() * 3600f;
    }

    /**
     * Calculate tokens earned for a given duration.
     *
     * @param durationMs Duration in milliseconds
     * @return Tokens earned (capped at MAX_SESSION_EARNING)
     */
    public double calculateMiningAmount(long durationMs) {
        if (durationMs <= 0) return 0;

        // Cap duration at mining session length
        durationMs = Math.min(durationMs, MINING_DURATION_MS);

        float ratePerSecond = getCurrentRatePerSecond();
        double earned = ratePerSecond * (durationMs / 1000.0);

        // Anti-cheat cap
        return Math.min(earned, MAX_SESSION_EARNING);
    }

    /**
     * Calculate the total multiplier being applied (for display purposes).
     */
    public float getTotalMultiplier() {
        float base = getBaseRatePerSecond();
        if (base <= 0) return 1.0f;
        return getCurrentRatePerSecond() / base;
    }

    /**
     * Get estimated daily mining amount (24 hours at current rate).
     */
    public float getDailyMiningEstimate() {
        return getCurrentRatePerHour() * 24f;
    }

    // ==================== BOOST STATE UPDATES ====================

    /**
     * Call this whenever any boost state changes.
     * Invalidates the cached rate and notifies listeners.
     */
    public void invalidateRate() {
        float oldRate = cachedRatePerSecond > 0 ? cachedRatePerSecond * 3600f : 0;
        rateDirty = true;

        float newRate = getCurrentRatePerHour();

        if (oldRate > 0 && Math.abs(newRate - oldRate) > 0.001f) {
            if (logger != null) {
                logger.logRateChanged(oldRate, newRate, "BOOST_STATE_CHANGED");
            }
            notifyRateChanged();
        }
    }

    /**
     * Update the active referral count.
     * Called from ReferralFragment or NetworkStatsManager when referral data updates.
     */
    public void setActiveReferralCount(int count) {
        if (count != activeReferralCount) {
            activeReferralCount = Math.max(0, count);
            prefs.edit().putInt("activeReferralCount", activeReferralCount).apply();
            invalidateRate();
        }
    }

    /**
     * Get current active referral count.
     */
    public int getActiveReferralCount() {
        return activeReferralCount;
    }

    // ==================== DISPLAY HELPERS ====================

    /**
     * Get human-readable boost info string for the UI.
     */
    public String getBoostInfo() {
        // Force recalculation
        getCurrentRatePerSecond();

        List<String> activeBoosts = new ArrayList<>();

        try {
            BoostManager bm = BoostManager.getInstance();

            if (bm.hasPermanentBoost()) {
                activeBoosts.add(String.format(Locale.US, "Permanent +%.0f%%",
                        (bm.getPermanentBoostMultiplier() - 1) * 100));
            }
            if (bm.isTemporaryBoostActive()) {
                long timeRemaining = bm.getTemporaryBoostTimeRemaining();
                activeBoosts.add(String.format(Locale.US, "Temporary +%.0f%% (%dm left)",
                        (bm.getTemporaryBoostMultiplier() - 1) * 100, timeRemaining / 60000));
            }
            if (bm.isTwitterBoostActive()) {
                activeBoosts.add(String.format(Locale.US, "Twitter +%.0f%%",
                        (TWITTER_BOOST_MULTIPLIER - 1) * 100));
            }
            if (bm.isDailyCheckinBoostActive()) {
                activeBoosts.add(String.format(Locale.US, "Daily +%.0f%%",
                        (DAILY_CHECKIN_MULTIPLIER - 1) * 100));
            }
            if (bm.isTelegramBoostActive()) {
                activeBoosts.add(String.format(Locale.US, "Telegram +%.0f%%",
                        (TELEGRAM_BOOST_MULTIPLIER - 1) * 100));
            }
            if (bm.isDiscordBoostActive()) {
                activeBoosts.add(String.format(Locale.US, "Discord +%.0f%%",
                        (DISCORD_BOOST_MULTIPLIER - 1) * 100));
            }
            if (bm.isYouTubeBoostActive()) {
                activeBoosts.add(String.format(Locale.US, "YouTube +%.0f%%",
                        (YOUTUBE_BOOST_MULTIPLIER - 1) * 100));
            }
            if (bm.isShareBoostActive()) {
                activeBoosts.add(String.format(Locale.US, "Share +%.0f%%",
                        (SHARE_BOOST_MULTIPLIER - 1) * 100));
            }
            if (bm.isAdWatched()) {
                activeBoosts.add("Ad Boost +100%");
            }
        } catch (Exception e) {
            // BoostManager not available
        }

        // Turbo Hour
        try {
            TurboHourManager turboMgr = TurboHourManager.getInstance(context);
            if (turboMgr.isTurboActive()) {
                long remaining = turboMgr.getTurboRemainingMs();
                activeBoosts.add(String.format(Locale.US, "Turbo +%.0f%% (%dm)",
                        (TurboHourManager.TURBO_MULTIPLIER - 1) * 100, remaining / 60000));
            }
        } catch (Exception e) { /* not init */ }

        // Level bonus
        try {
            MiningLevelManager levelMgr = MiningLevelManager.getInstance(context);
            float levelBonus = levelMgr.getLevelMiningBonus();
            if (levelBonus > 0) {
                activeBoosts.add(String.format(Locale.US, "Level %d +%.0f%%",
                        levelMgr.getCurrentLevel(), levelBonus * 100));
            }
        } catch (Exception e) { /* not init */ }

        if (activeReferralCount > 0) {
            float referralPercent = Math.min(activeReferralCount * REFERRAL_BONUS_PER_USER,
                    MAX_REFERRAL_BONUS) * 100;
            activeBoosts.add(String.format(Locale.US, "Referral +%.0f%%", referralPercent));
        }

        float hourlyRate = getCurrentRatePerHour();

        if (activeBoosts.isEmpty()) {
            return String.format(Locale.US, "No boosts active • %.0f LYX/day", hourlyRate * 24);
        } else if (activeBoosts.size() == 1) {
            return activeBoosts.get(0) + String.format(Locale.US, " • %.0f LYX/day", hourlyRate * 24);
        } else {
            return String.format(Locale.US, "%.1fx Total Boost • %.0f LYX/day",
                    getTotalMultiplier(), hourlyRate * 24);
        }
    }

    /**
     * Get compact boost indicator string (e.g., "+P+B+A").
     */
    public String getBoostIndicators() {
        StringBuilder indicators = new StringBuilder();
        for (String boost : activeBoostTypes) {
            switch (boost) {
                case BOOST_AD: indicators.append("+A"); break;
                case BOOST_PERMANENT: indicators.append("+P"); break;
                case BOOST_TEMPORARY: indicators.append("+B"); break;
                case BOOST_TWITTER: indicators.append("+S"); break;
                case BOOST_DAILY_CHECKIN: indicators.append("+D"); break;
                case BOOST_TELEGRAM: indicators.append("+TG"); break;
                case BOOST_DISCORD: indicators.append("+DC"); break;
                case BOOST_YOUTUBE: indicators.append("+YT"); break;
                case BOOST_SHARE: indicators.append("+SH"); break;
                case BOOST_STREAK: indicators.append("+K"); break;
                case BOOST_ACHIEVEMENT: indicators.append("+V"); break;
                case BOOST_REFERRAL: indicators.append("+R"); break;
                case BOOST_TURBO_HOUR: indicators.append("+T"); break;
                case BOOST_LEVEL: indicators.append("+L"); break;
                case BOOST_SPIN: indicators.append("+W"); break;
            }
        }
        return indicators.toString();
    }

    /**
     * Get a detailed rate breakdown for debugging.
     */
    public String getRateBreakdown() {
        StringBuilder sb = new StringBuilder();
        sb.append("=== MINING ENGINE RATE BREAKDOWN ===\n");
        sb.append(String.format(Locale.US, "Base rate: %.6f/sec (%.4f/hour)\n",
                BASE_RATE_PER_SECOND, BASE_RATE_PER_SECOND * 3600));

        try {
            BoostManager bm = BoostManager.getInstance();

            if (bm.isAdWatched()) {
                sb.append(String.format(Locale.US, "Ad boost: x%.1f (+%.0f%%)\n",
                        AD_BOOST_MULTIPLIER, (AD_BOOST_MULTIPLIER - 1) * 100));
            }
            if (bm.hasPermanentBoost()) {
                sb.append(String.format(Locale.US, "Permanent boost: x%.2f (+%.0f%%)\n",
                        bm.getPermanentBoostMultiplier(),
                        (bm.getPermanentBoostMultiplier() - 1) * 100));
            }
            if (bm.isTemporaryBoostActive()) {
                long remaining = bm.getTemporaryBoostTimeRemaining();
                float tempMultiplier = bm.getTemporaryBoostMultiplier();
                sb.append(String.format(Locale.US, "Temporary boost: x%.1f (+%.0f%%) - %dm left\n",
                        tempMultiplier, (tempMultiplier - 1) * 100,
                        remaining / 60000));
            }
            if (bm.isTwitterBoostActive()) {
                sb.append(String.format(Locale.US, "Twitter boost: x%.1f (+%.0f%%)\n",
                        TWITTER_BOOST_MULTIPLIER, (TWITTER_BOOST_MULTIPLIER - 1) * 100));
            }
            if (bm.isDailyCheckinBoostActive()) {
                sb.append(String.format(Locale.US, "Daily checkin: x%.1f (+%.0f%%)\n",
                        DAILY_CHECKIN_MULTIPLIER, (DAILY_CHECKIN_MULTIPLIER - 1) * 100));
            }
            if (bm.isTelegramBoostActive()) {
                sb.append(String.format(Locale.US, "Telegram boost: x%.2f (+%.0f%%)\n",
                        TELEGRAM_BOOST_MULTIPLIER, (TELEGRAM_BOOST_MULTIPLIER - 1) * 100));
            }
            if (bm.isDiscordBoostActive()) {
                sb.append(String.format(Locale.US, "Discord boost: x%.2f (+%.0f%%)\n",
                        DISCORD_BOOST_MULTIPLIER, (DISCORD_BOOST_MULTIPLIER - 1) * 100));
            }
            if (bm.isYouTubeBoostActive()) {
                sb.append(String.format(Locale.US, "YouTube boost: x%.2f (+%.0f%%)\n",
                        YOUTUBE_BOOST_MULTIPLIER, (YOUTUBE_BOOST_MULTIPLIER - 1) * 100));
            }
            if (bm.isShareBoostActive()) {
                sb.append(String.format(Locale.US, "Share boost: x%.2f (+%.0f%%)\n",
                        SHARE_BOOST_MULTIPLIER, (SHARE_BOOST_MULTIPLIER - 1) * 100));
            }
        } catch (Exception e) {
            sb.append("BoostManager unavailable\n");
        }

        // OG Founder Permanent Boost (+15%)
        try {
            boolean isOgFounder = false;
            if (context != null) {
                SharedPreferences userPrefs = context.getSharedPreferences("userData", Context.MODE_PRIVATE);
                if (userPrefs != null) {
                    isOgFounder = userPrefs.getBoolean("isOgFounder", false);
                }
            }
            if (isOgFounder) {
                sb.append("OG Founder boost: x1.15 (+15% permanent)\n");
            }
        } catch (Exception ignored) {}

        try {
            MiningStreakManager streakMgr = MiningStreakManager.getInstance(context);
            float streakMul = streakMgr.getCurrentMultiplier();
            if (streakMul > 1.0f) {
                sb.append(String.format(Locale.US, "Streak: x%.2f (+%.0f%%)\n",
                        streakMul, (streakMul - 1) * 100));
            }
        } catch (Exception e) { /* not init */ }

        try {
            AchievementManager am = AchievementManager.getInstance(context);
            float achBoost = am.getTotalAchievementBoost();
            if (achBoost > 0) {
                sb.append(String.format(Locale.US, "Achievements: +%.0f%%\n", achBoost * 100));
            }
        } catch (Exception e) { /* not init */ }

        if (activeReferralCount > 0) {
            float refBonus = Math.min(activeReferralCount * REFERRAL_BONUS_PER_USER,
                    MAX_REFERRAL_BONUS);
            sb.append(String.format(Locale.US, "Referrals (%d): +%.0f%%\n",
                    activeReferralCount, refBonus * 100));
        }

        sb.append("---\n");
        sb.append(String.format(Locale.US, "Total multiplier: x%.2f\n", getTotalMultiplier()));
        sb.append(String.format(Locale.US, "Final rate: %.6f/sec\n", getCurrentRatePerSecond()));
        sb.append(String.format(Locale.US, "Final rate: %.4f/hour\n", getCurrentRatePerHour()));
        sb.append(String.format(Locale.US, "Daily estimate: %.2f LYX/day\n", getDailyMiningEstimate()));
        sb.append(String.format(Locale.US, "Active boosts: %s\n", activeBoostTypes.toString()));
        sb.append("====================================");

        return sb.toString();
    }

    // ==================== SERVER TIME ====================

    /**
     * Get the current server time (via AntiCheatValidator).
     * Falls back to System.currentTimeMillis() if validator unavailable.
     */
    public long getServerTime() {
        if (antiCheat != null) {
            return antiCheat.getServerTime();
        }
        return System.currentTimeMillis();
    }

    /**
     * Validate a mining session claim.
     *
     * @param startTime  When the session started
     * @param durationMs How long it lasted
     * @return AntiCheatValidator.ValidationResult
     */
    public AntiCheatValidator.ValidationResult validateMiningClaim(long startTime, long durationMs) {
        if (antiCheat != null) {
            return antiCheat.validateDuration(startTime, durationMs);
        }
        return new AntiCheatValidator.ValidationResult(true, "NO_VALIDATOR", null);
    }

    // ==================== LISTENERS ====================

    public void addRateChangeListener(RateChangeListener listener) {
        if (!rateListeners.contains(listener)) {
            rateListeners.add(listener);
        }
    }

    public void removeRateChangeListener(RateChangeListener listener) {
        rateListeners.remove(listener);
    }

    private void notifyRateChanged() {
        float rate = getCurrentRatePerHour();
        float multiplier = getTotalMultiplier();
        String breakdown = getBoostInfo();

        for (RateChangeListener listener : rateListeners) {
            try {
                listener.onRateChanged(rate, multiplier, breakdown);
            } catch (Exception e) {
                Log.e(TAG, "Error notifying rate listener", e);
            }
        }
    }

    // ==================== CLEANUP ====================

    public void cleanup() {
        rateListeners.clear();
        activeBoostTypes.clear();
        cachedRatePerSecond = -1f;
        rateDirty = true;
    }

    public static synchronized void resetInstance() {
        if (instance != null) {
            instance.cleanup();
            instance = null;
            Log.d(TAG, "MiningEngine instance reset");
        }
    }
}


