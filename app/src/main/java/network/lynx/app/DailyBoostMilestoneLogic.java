package network.lynx.app;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Pure, JVM-testable state machine for the voluntary Daily Boost Milestone.
 *
 * Policy: watching 5 voluntary 2x boost ads in a server (UTC) day unlocks a
 * one-time in-app reward: +250 LYX and a +15% session rate multiplier for 24h.
 * Virtual in-app currency only; no monetary or chance-based mechanics exist here.
 *
 * REWARD_LYX is sized relative to EarningFormula's tier-1 base rate (25.0 LYX/hr) — roughly
 * 10 hours of passive baseline earning, a deliberately strong incentive for 5 active ad-watches
 * (and symmetric with the spin wheel's own top jackpot value).
 */
public final class DailyBoostMilestoneLogic {

    public static final int TARGET = 5;
    public static final double REWARD_LYX = 250.0;
    public static final double MULTIPLIER = 0.15;
    public static final long BOOST_DURATION_MS = 24L * 60L * 60L * 1000L;
    public static final int MAX_DAILY_BOOSTS = 10;

    private DailyBoostMilestoneLogic() {}

    /** Mutable per-day state. */
    public static final class State {
        public int watched;
        public boolean claimed;
        public long boostUntil;

        public State(int watched, boolean claimed, long boostUntil) {
            this.watched = watched;
            this.claimed = claimed;
            this.boostUntil = boostUntil;
        }
    }

    /** Outcome of applying one completed voluntary boost ad. */
    public static final class Result {
        public final int watched;
        public final boolean claimed;
        public final long boostUntil;
        public final boolean milestoneGranted;

        public Result(int watched, boolean claimed, long boostUntil, boolean milestoneGranted) {
            this.watched = watched;
            this.claimed = claimed;
            this.boostUntil = boostUntil;
            this.milestoneGranted = milestoneGranted;
        }
    }

    /** UTC server-day key (yyyy-MM-dd). */
    public static String todayUtc(long now) {
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        sdf.setTimeZone(TimeZone.getTimeZone("UTC"));
        return sdf.format(new Date(now));
    }

    public static boolean isNewDay(String storedDayKey, long now) {
        return !todayUtc(now).equals(storedDayKey);
    }

    /**
     * Apply one completed voluntary 2x boost ad.
     * Increments the daily counter (capped at MAX_DAILY_BOOSTS) and, the first
     * time the counter reaches TARGET, grants the milestone exactly once.
     */
    public static Result onBoostCompleted(State s, long now) {
        int watched = Math.min(MAX_DAILY_BOOSTS, s.watched + 1);
        boolean claimed = s.claimed;
        long boostUntil = s.boostUntil;
        boolean granted = false;

        if (watched >= TARGET && !claimed) {
            claimed = true;
            boostUntil = now + BOOST_DURATION_MS;
            granted = true;
        }
        return new Result(watched, claimed, boostUntil, granted);
    }

    /** Effective rate multiplier (1.15 while the 24h Daily Pro boost is active). */
    public static double multiplierFor(long boostUntil, long now) {
        return boostUntil > now ? (1.0 + MULTIPLIER) : 1.0;
    }

    /** Number of filled segments for the 0/5..5/5 indicator. */
    public static int filledSegments(int watched) {
        return Math.max(0, Math.min(TARGET, watched));
    }

    public static boolean isComplete(int watched) {
        return watched >= TARGET;
    }
}