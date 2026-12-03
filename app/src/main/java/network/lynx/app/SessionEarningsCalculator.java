package network.lynx.app;

/**
 * Pure session-claim math shared by HomeFragment.claimSessionRewards() - no Firebase/Context
 * access, so it's safe to unit test directly and to call from any screen that needs to
 * preview or verify a session payout.
 *
 * EffectiveRate = BaseRate * (1 + boosts) * Ad2xMultiplier; earned = rate * elapsedHours,
 * clamped to [0, maxSessionEarning]. elapsedMs is clamped to [0, sessionMs] so a session
 * read back after being active far longer than sessionMs (e.g. device was off) never pays
 * out more than one session's worth, and startAt<=0 or non-positive elapsed both
 * short-circuit to 0 (nothing to claim) rather than a negative/garbage result.
 */
public final class SessionEarningsCalculator {

    private SessionEarningsCalculator() {}

    /** Shared 24h session duration, so the settle-before-start transaction and both
     *  fragments' own session-length math never drift apart. */
    public static final long SESSION_DURATION_MS = 24L * 60L * 60L * 1000L;
    /** Shared per-session earning cap, previously duplicated as a private constant in both
     *  HomeFragment and MiningFragment. */
    public static final double MAX_SESSION_EARNING = 500.0;

    /**
     * Settles a *previous* session using the flat rate that was stored when that session
     * started (sessionEffectiveRate) - distinct from computeSessionEarnedLyx below, which
     * decomposes a session's rate from its individual boost components at claim time. This
     * is the simpler "elapsed hours * stored rate" formula used when a new session's start
     * overwrites a not-yet-settled previous one.
     */
    public static double computeAccruedFromStoredRate(long startAt, long now, long maxDurationMs,
                                                       double ratePerHour, double maxEarning) {
        if (startAt <= 0 || ratePerHour <= 0) return 0.0;
        long elapsedMs = Math.min(Math.max(0L, now - startAt), maxDurationMs);
        if (elapsedMs <= 0) return 0.0;
        double earned = (elapsedMs / 3_600_000.0) * ratePerHour;
        return Math.max(0.0, Math.min(earned, maxEarning));
    }

    /**
     * Pure settlement-needed predicate: a previous session exists (prevStart > 0) and it
     * hasn't already been settled (prevStart != lastSettled). Mirrors the guard used inside
     * UserRepository.startNewCloudSession()'s runTransaction, extracted here so the condition
     * itself is unit-testable without Firebase.
     */
    public static boolean needsSettlement(long prevStart, long lastSettled) {
        return prevStart > 0 && prevStart != lastSettled;
    }

    public static double computeSessionEarnedLyx(long startAt, long serverNow, long sessionMs,
                                                   double baseRatePerHour, double ogBoost,
                                                   double coreCircleBoost, double activeSquadBoost,
                                                   double trustCircleBoost, double ad2xMultiplier,
                                                   double milestoneMultiplier, double maxSessionEarning) {
        if (startAt <= 0) return 0.0;
        long elapsedMs = Math.min(Math.max(0, serverNow - startAt), sessionMs);
        if (elapsedMs <= 0) return 0.0;

        double rate = baseRatePerHour;
        if (rate <= 0) rate = 0.50; // safe fallback when economy config hasn't loaded
        double milestoneMult = milestoneMultiplier > 0 ? milestoneMultiplier : 1.0;

        double effectiveRatePerHour = rate * (1.0 + ogBoost + coreCircleBoost + activeSquadBoost + trustCircleBoost)
                * ad2xMultiplier * milestoneMult;
        double earnedLyx = effectiveRatePerHour * (elapsedMs / (3600.0 * 1000.0));
        return Math.max(0, Math.min(earnedLyx, maxSessionEarning));
    }
}
