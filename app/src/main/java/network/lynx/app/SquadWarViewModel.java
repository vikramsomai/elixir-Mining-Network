package network.lynx.app;

/**
 * Pure presentation logic for the Squad War screen (Phase 3): tabular season
 * countdown and top-3 bonus pool preview. No Android / Firebase deps — unit-tested
 * in SquadWarViewModelTest.
 */
public final class SquadWarViewModel {

    private SquadWarViewModel() {}

    public static final class Countdown {
        public final int days;
        public final int hours;
        public final int minutes;
        public final boolean ended;

        public Countdown(int days, int hours, int minutes, boolean ended) {
            this.days = days;
            this.hours = hours;
            this.minutes = minutes;
            this.ended = ended;
        }
    }

    /** Compute a DDd HHh MMm countdown between {@code now} and {@code seasonEndsAt}. */
    public static Countdown computeCountdown(long now, long seasonEndsAt) {
        long remaining = seasonEndsAt - now;
        if (remaining <= 0) return new Countdown(0, 0, 0, true);
        long totalMinutes = remaining / 60000L;
        int days = (int) (totalMinutes / (60L * 24L));
        int hours = (int) ((totalMinutes / 60L) % 24L);
        int minutes = (int) (totalMinutes % 60L);
        return new Countdown(days, hours, minutes, false);
    }

    /** "Season Ends in: 12d 05h 30m" (tabular tnum applied in the view). */
    public static String formatCountdown(Countdown c) {
        if (c.ended) return "Season ended";
        return String.format(java.util.Locale.US, "Season Ends in: %02dd %02dh %02dm",
                c.days, c.hours, c.minutes);
    }

    /** Top-3 split of a bonus pool: 50% / 30% / 20%. */
    public static double[] top3Bonuses(double pool) {
        if (pool <= 0) return new double[]{0, 0, 0};
        return new double[]{pool * 0.50, pool * 0.30, pool * 0.20};
    }
}