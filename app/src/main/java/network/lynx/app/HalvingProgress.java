package network.lynx.app;

/**
 * Pure halving-scarcity-bar math — no Firebase/Context dependency, shared by the
 * Home and Network halving progress bars and their unit tests.
 */
public final class HalvingProgress {

    private HalvingProgress() {}

    /** Clamped 0-100 percent progress of currentUsersCount toward nextHalvingAt. */
    public static int computePercent(long currentUsersCount, long nextHalvingAt) {
        if (nextHalvingAt <= 0) return 0;
        long pct = Math.round(100.0 * currentUsersCount / nextHalvingAt);
        return (int) Math.max(0L, Math.min(100L, pct));
    }
}
