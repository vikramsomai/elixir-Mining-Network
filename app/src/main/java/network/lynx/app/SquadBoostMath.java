package network.lynx.app;

/**
 * Pure squad-boost percentage math — no Firebase/Context dependency, shared by
 * ReferralFragment's "Active Squad Boost" banner and its unit tests.
 */
public final class SquadBoostMath {

    private SquadBoostMath() {}

    /** First 10 active teammates at +5% each, each beyond 10 at +2%, uncapped. */
    public static double computeBoostPct(int activeCount) {
        int active = Math.max(0, activeCount);
        return Math.min(active, 10) * 5.0 + Math.max(0, active - 10) * 2.0;
    }

    /**
     * Boost currently lost to idle teammates — the marginal boost they'd add if they
     * became active, using the same tiered formula (not a flat idleCount * 5).
     */
    public static double computeIdleLossPct(int activeCount, int idleCount) {
        if (idleCount <= 0) return 0.0;
        return computeBoostPct(activeCount + idleCount) - computeBoostPct(activeCount);
    }
}
