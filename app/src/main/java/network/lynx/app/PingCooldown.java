package network.lynx.app;

/**
 * Pure 24h per-target squad-ping cooldown math — no Firebase/Context dependency, shared by
 * ReferralFragment's SquadAdapter ping button and its unit tests. The real enforcement is the
 * server-side .validate rule on /users/{uid}/pingCooldowns/{memberUid}; this mirrors that same
 * 24h window for the client-side button state (disabled + remaining-time label).
 */
public final class PingCooldown {

    public static final long COOLDOWN_MS = 24L * 60L * 60L * 1000L;

    private PingCooldown() {}

    /** Milliseconds remaining before another ping is allowed; 0 (or less) means ready now. */
    public static long remainingMs(long lastPingAt, long now) {
        if (lastPingAt <= 0) return 0L;
        return Math.max(0L, COOLDOWN_MS - (now - lastPingAt));
    }

    public static boolean isReady(long lastPingAt, long now) {
        return remainingMs(lastPingAt, now) <= 0L;
    }
}
