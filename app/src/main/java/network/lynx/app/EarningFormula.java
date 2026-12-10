package network.lynx.app;

/**
 * EarningFormula — single source of truth for the cloud-session effective rate and the
 * user-count-driven halving schedule. Replaces 4 independent inline reimplementations of
 * the same formula that previously lived in UserRepository, MiningFragment, and HomeFragment
 * (each with its own hardcoded base-rate fallback literal).
 *
 * Pure static math only — no Firebase/Context dependency, so it's directly unit-testable.
 */
public final class EarningFormula {

    private EarningFormula() {}

    /** Default tier (<10,000 users) used whenever /config/network/baseRate hasn't been fetched. */
    public static final double DEFAULT_BASE_RATE = 25.0;

    public static final double OG_BOOST = 0.15;
    public static final double SQUAD_BOOST_PER_MEMBER = 0.05;

    /**
     * Deterministic halving-tier lookup keyed off the network's current active-user count.
     * <10,000 -> 25.0, 10,000-49,999 -> 12.5, 50,000-249,999 -> 6.25, 250,000+ -> 3.125 LYX/hr.
     */
    public static double rateForUserCount(long currentUsersCount) {
        if (currentUsersCount >= 250_000L) return 3.125;
        if (currentUsersCount >= 50_000L) return 6.25;
        if (currentUsersCount >= 10_000L) return 12.5;
        return DEFAULT_BASE_RATE;
    }

    /**
     * Resolves the effective base rate for a given network config snapshot: an explicit
     * admin-set /config/network/baseRate (> 0) always wins; otherwise falls back to the
     * halving-tier lookup derived from currentUsersCount.
     */
    /**
     * Base LYX/hour of a mining session, as the server pays it (economy.js SESSION_BASE_RATE:
     * a fixed 500 LYX base over 24h). Use this, not resolveBaseRate(), for anything that
     * estimates what a session earns; resolveBaseRate() is the network halving-tier rate.
     */
    public static final double SESSION_BASE_RATE = SessionEarningsCalculator.BASE_SESSION_LYX / 24.0;

    /** User counts at which the session base halves (economy.js HALVING_AT). */
    public static final long[] HALVING_AT = {10_000L, 50_000L, 250_000L};

    /** Halvings reached for this network size (0 below 10k users). */
    public static int halvingStep(UserRepository.NetworkConfig config) {
        long users = config != null ? config.currentUsersCount : 1L;
        int step = 0;
        for (long t : HALVING_AT) if (users >= t) step++;
        return step;
    }

    /** Session base LYX/hour a session starting now gets (economy.js sessionTerms). */
    public static double sessionBaseRate(UserRepository.NetworkConfig config) {
        return SESSION_BASE_RATE / Math.pow(2, halvingStep(config));
    }

    public static double resolveBaseRate(UserRepository.NetworkConfig config) {
        if (config != null && config.baseRate > 0) {
            return config.baseRate;
        }
        long currentUsersCount = config != null ? config.currentUsersCount : 1L;
        return rateForUserCount(currentUsersCount);
    }

    /**
     * User count at which the base rate halves next (the same tiers as rateForUserCount):
     * 10,000 -> 50,000 -> 250,000. Past the last tier there is no further halving scheduled,
     * so the last tier is returned.
     */
    public static long nextHalvingThreshold(long currentUsersCount) {
        if (currentUsersCount < 10_000L) return 10_000L;
        if (currentUsersCount < 50_000L) return 50_000L;
        return 250_000L;
    }

    /** Whether the shared 2x rate boost (Home boost button or spin-wheel jackpot) is active. */
    public static boolean isAd2xActive(long boostExpiresAt, long serverNow) {
        return boostExpiresAt > serverNow;
    }

    /**
     * EffectiveRate = BaseRate * (1 + OG_Boost + CoreCircle_Boost + ActiveSquad_Boost) * Ad2xMultiplier.
     *
     * @param baseRate         resolved via {@link #resolveBaseRate}
     * @param isOgLegend       adds a flat +0.15 boost
     * @param coreCircleBoost  e.g. UserRepository.getTrustCircleBoost() (+0.04/member, capped +0.20)
     * @param activeSquadBoost caller-computed activeSquad * 0.05, capped per ambassador/standard tier
     * @param ad2xActive       see {@link #isAd2xActive}
     */
    public static double calculateEffectiveRate(double baseRate, boolean isOgLegend,
                                                 double coreCircleBoost, double activeSquadBoost,
                                                 boolean ad2xActive) {
        double rate = baseRate > 0 ? baseRate : DEFAULT_BASE_RATE;
        double ogBoost = isOgLegend ? OG_BOOST : 0.0;
        double ad2xMultiplier = ad2xActive ? 2.0 : 1.0;
        return rate * (1.0 + ogBoost + coreCircleBoost + activeSquadBoost) * ad2xMultiplier;
    }
}
