package network.lynx.app;

import android.content.Context;
import android.content.SharedPreferences;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Tracks how many ads the user has actually been shown today, across every rewarded
 * placement (spin, mining-start, boost tiers, check-in, etc). Release 26 target is at
 * least MIN_ADS_PER_DAY ad views/day, reached organically through those existing
 * placements — this class only counts and exposes progress toward that floor; it never
 * shows an ad itself.
 */
public final class DailyAdFrequencyTracker {
    private static final String PREFS_NAME = "daily_ad_frequency";
    private static final String KEY_COUNT = "adsShownCount";
    private static final String KEY_DAY = "adsShownDay";
    public static final int MIN_ADS_PER_DAY = 5;

    private DailyAdFrequencyTracker() {}

    private static String todayKey() {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
    }

    public static void recordAdShown(Context context) {
        if (context == null) return;
        try {
            SharedPreferences prefs = context.getApplicationContext()
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            String today = todayKey();
            int count = today.equals(prefs.getString(KEY_DAY, "")) ? prefs.getInt(KEY_COUNT, 0) : 0;
            prefs.edit().putString(KEY_DAY, today).putInt(KEY_COUNT, count + 1).apply();
        } catch (Exception ignored) {}
    }

    public static int getAdsShownToday(Context context) {
        if (context == null) return 0;
        try {
            SharedPreferences prefs = context.getApplicationContext()
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            if (!todayKey().equals(prefs.getString(KEY_DAY, ""))) return 0;
            return prefs.getInt(KEY_COUNT, 0);
        } catch (Exception e) {
            return 0;
        }
    }

    public static int getRemainingToDailyMinimum(Context context) {
        return Math.max(0, MIN_ADS_PER_DAY - getAdsShownToday(context));
    }
}
