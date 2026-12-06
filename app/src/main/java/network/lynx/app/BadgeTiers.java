package network.lynx.app;

/**
 * Lifetime-LYX badge tiers. Single source of truth for the home badge pill and the
 * Badges leaderboard tab so both always agree on who holds which badge.
 */
public final class BadgeTiers {
    private BadgeTiers() {}

    public static final String[] TITLES = {"Seedling", "Bronze", "Silver", "Gold", "Platinum", "Diamond", "Legend"};
    public static final double[] THRESHOLDS = {0, 100, 500, 1000, 5000, 10000, 25000};
    public static final int[] ICONS = {R.drawable.ic_badge_tier_bronze, R.drawable.ic_badge_tier_bronze,
            R.drawable.ic_badge_tier_silver, R.drawable.ic_badge_tier_gold,
            R.drawable.ic_badge_tier_platinum, R.drawable.ic_badge_tier_diamond,
            R.drawable.ic_badge_tier_legend};

    public static int tierFor(double lifetimeLyx) {
        int cur = 0;
        for (int i = 0; i < THRESHOLDS.length; i++) if (lifetimeLyx >= THRESHOLDS[i]) cur = i;
        return cur;
    }

    public static String titleFor(double lifetimeLyx) {
        return TITLES[tierFor(lifetimeLyx)];
    }
}
