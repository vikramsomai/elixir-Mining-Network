package network.lynx.app;

/**
 * RewardedPlacement — Configuration for each rewarded ad placement in Lynx 2.0.
 *
 * Strict Policy Rules:
 * - Never label as "Watch ad for money/cash".
 * - Only in-app virtual perks (Multipliers, Streak Bonus, Season Pool Tickets).
 * - Hard-capped at 5 rewarded ads per UTC day (max 3× 2x Speed Boost).
 */
public enum RewardedPlacement {

    // ═══════════════════════════════════════════
    // LYNX 2.0 3-AD DAILY POLICY-COMPLIANT LOOP
    // ═══════════════════════════════════════════

    /**
     * Ad 1: Session 2x Boost
     * Activates 2x earning multiplier for current 24-hour session.
     */
    SESSION_2X_BOOST(
            "ca-app-pub-1396109779371789/9096627942",
            "session_2x_boost",
            RewardType.SESSION_2X_BOOST,
            2.0f,
            24 * 60 * 60 * 1000L,
            30 * 1000L, // 30-sec anti-rapid click cooldown
            100,
            3
    ),

    /**
     * Ad 2: Daily Streak Unlock
     * Claims repeating 7-day streak bonus (Day 1: 5 ... Day 7: 25 LYX max).
     */
    DAILY_STREAK_UNLOCK(
            "ca-app-pub-1396109779371789/7595812194",
            "daily_streak_unlock",
            RewardType.DAILY_STREAK_UNLOCK,
            1.0f,
            0L,
            30 * 1000L,
            95,
            1
    ),

    /**
     * Ad 3: Squad Boost Ticket
     * Grants +1 Squad Boost for the active season.
     */
    MONTHLY_POOL_TICKET(
            "ca-app-pub-1396109779371789/5731483027",
            "monthly_pool_ticket",
            RewardType.MONTHLY_POOL_TICKET,
            1.0f,
            0L,
            30 * 1000L,
            90,
            1
    ),

    // ═══════════════════════════════════════════
    // LEGACY ALIASES (Preserving backward compatibility)
    // ═══════════════════════════════════════════
    MINING_2X_SPEED(
            "ca-app-pub-1396109779371789/9096627942",
            "session_2x_boost",
            RewardType.MINING_SPEED_BOOST,
            2.0f,
            24 * 60 * 60 * 1000L,
            30 * 1000L,
            100,
            3
    ),

    TURBO_BOOST(
            "ca-app-pub-1396109779371789/9096627942",
            "turbo_boost",
            RewardType.TURBO_BOOST,
            2.0f,
            24 * 60 * 60 * 1000L,
            30 * 1000L,
            85,
            1
    ),

    INSTANT_CLAIM(
            "ca-app-pub-1396109779371789/9096627942",
            "instant_claim",
            RewardType.INSTANT_CLAIM,
            1.0f,
            0L,
            30 * 1000L,
            80,
            1
    ),

    PROTECT_STREAK(
            "ca-app-pub-1396109779371789/9096627942",
            "protect_streak",
            RewardType.STREAK_PROTECTION,
            1.0f,
            0L,
            30 * 1000L,
            95,
            1
    ),

    REFERRAL_BOOSTER(
            "ca-app-pub-1396109779371789/9096627942",
            "referral_booster",
            RewardType.REFERRAL_BOOST,
            1.5f,
            0L,
            30 * 1000L,
            70,
            1
    ),

    SPIN_WHEEL(
            "ca-app-pub-1396109779371789/5731483027",
            "spin_wheel",
            RewardType.MONTHLY_POOL_TICKET,
            1.0f,
            0L,
            30 * 1000L,
            60,
            1
    );

    public enum RewardType {
        SESSION_2X_BOOST,      // 2x Session rate boost
        DAILY_STREAK_UNLOCK,   // Repeating streak claim bonus
        MONTHLY_POOL_TICKET,   // +1 Squad Boost ticket
        MINING_SPEED_BOOST,
        TURBO_BOOST,
        INSTANT_CLAIM,
        STREAK_PROTECTION,
        REFERRAL_BOOST
    }

    public final String adUnitId;
    public final String placementId;
    public final RewardType rewardType;
    public final float baseRewardValue;
    public final long rewardDurationMs;
    public final long cooldownMs;
    public final int priority;
    public final int maxDailyCount;

    RewardedPlacement(String adUnitId, String placementId, RewardType rewardType,
                      float baseRewardValue, long rewardDurationMs, long cooldownMs,
                      int priority, int maxDailyCount) {
        this.adUnitId = adUnitId;
        this.placementId = placementId;
        this.rewardType = rewardType;
        this.baseRewardValue = baseRewardValue;
        this.rewardDurationMs = rewardDurationMs;
        this.cooldownMs = cooldownMs;
        this.priority = priority;
        this.maxDailyCount = maxDailyCount;
    }

    /** Lynx 2.0 Daily Cap: 5 organic ad touchpoints per UTC day (max 3× 2x Speed Boost + 2 others) */
    public static final int GLOBAL_DAILY_CAP = 5;

    /** Universal Anti-Rapid Tap Cooldown: 30 Seconds */
    public static final long COOLDOWN_BETWEEN_ADS_MS = 30 * 1000L;

    /** Anti-fatigue threshold */
    public static final int FATIGUE_THRESHOLD = 5;

    public int getWeightedPriority() {
        return priority;
    }

    public boolean hasCountdownTimer() {
        return rewardDurationMs > 0;
    }

    public String getCtaLabel() {
        switch (this) {
            case SESSION_2X_BOOST:
            case MINING_2X_SPEED:
                return "Activate 2x Session Boost";
            case DAILY_STREAK_UNLOCK:
                return "Unlock Daily Streak";
            case MONTHLY_POOL_TICKET:
                return "Claim Squad Boost";
            default:
                return "Claim In-App Perk";
        }
    }

    public String getRewardDescription() {
        switch (this) {
            case SESSION_2X_BOOST:
            case MINING_2X_SPEED:
                return "Watch ad to boost session speed 2x for this 24h session";
            case DAILY_STREAK_UNLOCK:
                return "Watch ad to claim today's streak LYX bonus";
            case MONTHLY_POOL_TICKET:
                return "Watch ad to get +1 Squad Boost for this season";
            default:
                return "Watch ad for virtual in-app perk";
        }
    }
}
