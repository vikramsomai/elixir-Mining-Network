package network.lynx.app;

/**
 * Squad-boost percentage, exactly as the server pays it (economy.js effectiveRate):
 * +5% per verified teammate mining right now, counting at most 10 (50 for ambassadors).
 * No Firebase/Context dependency, so it is unit-tested directly.
 */
public final class SquadBoostMath {

    public static final int CAP = 10;
    public static final int AMBASSADOR_CAP = 50;
    public static final double PCT_PER_MEMBER = EarningFormula.SQUAD_BOOST_PER_MEMBER * 100.0;

    private SquadBoostMath() {}

    /** Boost % from {@code miningNow} verified teammates mining right now. */
    public static double computeBoostPct(int miningNow, boolean isAmbassador) {
        int cap = isAmbassador ? AMBASSADOR_CAP : CAP;
        return Math.min(Math.max(0, miningNow), cap) * PCT_PER_MEMBER;
    }

    /** Extra boost % the squad would get if {@code idleCount} more verified teammates mined. */
    public static double computeIdleLossPct(int miningNow, int idleCount, boolean isAmbassador) {
        if (idleCount <= 0) return 0.0;
        return computeBoostPct(miningNow + idleCount, isAmbassador) - computeBoostPct(miningNow, isAmbassador);
    }
}
