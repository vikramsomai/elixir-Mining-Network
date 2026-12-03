package network.lynx.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.Calendar;
import java.util.Locale;

/**
 * AD REVENUE OPTIMIZER
 *
 * This class implements industry best practices to maximize CPM and ad revenue:
 *
 * 1. Time-based optimization - Show ads during peak CPM hours
 * 2. User segmentation - Identify high-value users
 * 3. Smart frequency - Balance impressions vs user experience
 * 4. Viewability optimization - Ensure ads are fully visible
 * 5. Ad refresh strategies - Keep ads fresh for better fill rates
 *
 * CPM typically varies by:
 * - Time of day (peak: 6-9 PM local time)
 * - Day of week (weekends often higher)
 * - Season (Q4 holiday season is highest)
 * - User engagement level
 * - Geographic location
 */
public class AdRevenueOptimizer {
    private static final String TAG = "AdRevenueOptimizer";
    private static AdRevenueOptimizer instance;

    private static final String PREFS_NAME = "ad_revenue_optimizer";

    // Peak hours for higher CPM (typically evenings)
    private static final int PEAK_HOUR_START = 18; // 6 PM
    private static final int PEAK_HOUR_END = 22; // 10 PM

    // User engagement thresholds
    private static final int HIGH_VALUE_USER_THRESHOLD = 100;
    private static final int MEDIUM_VALUE_USER_THRESHOLD = 30;

    private Context context;
    private SharedPreferences prefs;

    // Metrics tracking
    private int dailyImpressions = 0;
    private int dailyClicks = 0;
    private float estimatedRevenue = 0f;
    private int userEngagementScore = 0;

    private AdRevenueOptimizer() {}

    public static synchronized AdRevenueOptimizer getInstance() {
        if (instance == null) {
            instance = new AdRevenueOptimizer();
        }
        return instance;
    }

    public void initialize(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        loadDailyMetrics();
        Log.d(TAG, "AdRevenueOptimizer initialized");
    }

    /**
     * Check if current time is optimal for showing ads (higher CPM)
     */
    public boolean isPeakCPMTime() {
        Calendar cal = Calendar.getInstance();
        int hour = cal.get(Calendar.HOUR_OF_DAY);
        return hour >= PEAK_HOUR_START && hour <= PEAK_HOUR_END;
    }

    /**
     * Check if it's a high CPM day (weekends, holidays)
     */
    public boolean isHighCPMDay() {
        Calendar cal = Calendar.getInstance();
        int dayOfWeek = cal.get(Calendar.DAY_OF_WEEK);
        int month = cal.get(Calendar.MONTH);

        // Weekends typically have higher CPM
        boolean isWeekend = (dayOfWeek == Calendar.SATURDAY || dayOfWeek == Calendar.SUNDAY);

        // Q4 (Oct-Dec) has highest CPMs due to holiday advertising
        boolean isQ4 = (month >= Calendar.OCTOBER && month <= Calendar.DECEMBER);

        return isWeekend || isQ4;
    }

    /**
     * Get recommended ad frequency based on user value
     */
    public int getRecommendedAdFrequencyMinutes() {
        if (userEngagementScore >= HIGH_VALUE_USER_THRESHOLD) {
            // High-value users: show ads less frequently to maintain engagement
            return 3;
        } else if (userEngagementScore >= MEDIUM_VALUE_USER_THRESHOLD) {
            return 2;
        } else {
            // New/low-engagement users: standard frequency
            return 1;
        }
    }

    /**
     * Calculate optimal ad placement score (0-100)
     * Higher score = better time to show ads
     */
    public int getAdPlacementScore() {
        int score = 50; // Base score

        // Time bonus
        if (isPeakCPMTime()) {
            score += 20;
        }

        // Day bonus
        if (isHighCPMDay()) {
            score += 15;
        }

        // Engagement bonus
        if (userEngagementScore >= HIGH_VALUE_USER_THRESHOLD) {
            score += 15;
        } else if (userEngagementScore >= MEDIUM_VALUE_USER_THRESHOLD) {
            score += 10;
        }

        return Math.min(100, score);
    }

    /**
     * Update user engagement score based on actions
     */
    public void recordUserAction(UserAction action) {
        switch (action) {
            case APP_OPEN:
                userEngagementScore += 1;
                break;
            case FEATURE_USE:
                userEngagementScore += 5;
                break;
            case AD_WATCHED_COMPLETE:
                userEngagementScore += 10;
                break;
            case AD_CLICKED:
                userEngagementScore += 15;
                break;
            case PURCHASE:
                userEngagementScore += 50;
                break;
            case SESSION_5_MIN:
                userEngagementScore += 3;
                break;
            case SESSION_15_MIN:
                userEngagementScore += 10;
                break;
        }

        saveEngagementScore();
        Log.d(TAG, "User engagement score: " + userEngagementScore + " (action: " + action + ")");
    }

    /**
     * Record an ad impression for revenue tracking
     */
    public void recordImpression(AdType adType, boolean wasCompleted) {
        dailyImpressions++;

        // Estimate revenue based on ad type and completion
        float estimatedCPM = getEstimatedCPM(adType, wasCompleted);
        estimatedRevenue += estimatedCPM / 1000; // CPM is per 1000 impressions

        saveDailyMetrics();
        Log.d(TAG, String.format(Locale.US, "Impression recorded. Daily: %d, Est. Revenue: $%.4f",
                dailyImpressions, estimatedRevenue));
    }

    /**
     * Record an ad click
     */
    public void recordClick(AdType adType) {
        dailyClicks++;
        recordUserAction(UserAction.AD_CLICKED);
        saveDailyMetrics();
    }

    /**
     * Get estimated CPM based on ad type and context
     */
    private float getEstimatedCPM(AdType adType, boolean wasCompleted) {
        float baseCPM;

        switch (adType) {
            case REWARDED:
                baseCPM = wasCompleted ? 15.0f : 5.0f; // Rewarded ads have highest CPM
                break;
            case INTERSTITIAL:
                baseCPM = 8.0f;
                break;
            case NATIVE:
                baseCPM = 5.0f;
                break;
            case BANNER:
                baseCPM = 1.0f;
                break;
            case APP_OPEN:
                baseCPM = 10.0f;
                break;
            default:
                baseCPM = 2.0f;
        }

        // Apply time multiplier
        if (isPeakCPMTime()) {
            baseCPM *= 1.3f; // 30% higher during peak hours
        }

        // Apply day multiplier
        if (isHighCPMDay()) {
            baseCPM *= 1.2f; // 20% higher on weekends/Q4
        }

        return baseCPM;
    }

    /**
     * Get user value tier for analytics
     */
    public UserValueTier getUserValueTier() {
        if (userEngagementScore >= HIGH_VALUE_USER_THRESHOLD) {
            return UserValueTier.HIGH;
        } else if (userEngagementScore >= MEDIUM_VALUE_USER_THRESHOLD) {
            return UserValueTier.MEDIUM;
        }
        return UserValueTier.LOW;
    }

    /**
     * Get today's estimated revenue
     */
    public float getTodayEstimatedRevenue() {
        return estimatedRevenue;
    }

    /**
     * Get today's CTR
     */
    public float getTodayCTR() {
        if (dailyImpressions == 0) return 0f;
        return (float) dailyClicks / dailyImpressions * 100;
    }

    /**
     * Get today's impressions
     */
    public int getTodayImpressions() {
        return dailyImpressions;
    }

    /**
     * Get summary report
     */
    public String getDailySummary() {
        return String.format(Locale.US,
                "Daily Ad Report\n" +
                "Impressions: %d\n" +
                "Clicks: %d\n" +
                "CTR: %.2f%%\n" +
                "Est. Revenue: $%.4f\n" +
                "User Tier: %s\n" +
                "Peak Time: %s\n" +
                "High CPM Day: %s",
                dailyImpressions,
                dailyClicks,
                getTodayCTR(),
                estimatedRevenue,
                getUserValueTier(),
                isPeakCPMTime() ? "Yes ✓" : "No",
                isHighCPMDay() ? "Yes ✓" : "No"
        );
    }

    // Persistence methods
    private void loadDailyMetrics() {
        String today = getTodayKey();
        String savedDate = prefs.getString("last_date", "");

        if (today.equals(savedDate)) {
            dailyImpressions = prefs.getInt("daily_impressions", 0);
            dailyClicks = prefs.getInt("daily_clicks", 0);
            estimatedRevenue = prefs.getFloat("estimated_revenue", 0f);
        } else {
            // New day, reset metrics
            dailyImpressions = 0;
            dailyClicks = 0;
            estimatedRevenue = 0f;
            prefs.edit().putString("last_date", today).apply();
        }

        userEngagementScore = prefs.getInt("engagement_score", 0);
    }

    private void saveDailyMetrics() {
        prefs.edit()
                .putInt("daily_impressions", dailyImpressions)
                .putInt("daily_clicks", dailyClicks)
                .putFloat("estimated_revenue", estimatedRevenue)
                .apply();
    }

    private void saveEngagementScore() {
        prefs.edit().putInt("engagement_score", userEngagementScore).apply();
    }

    private String getTodayKey() {
        Calendar cal = Calendar.getInstance();
        return String.format(Locale.US, "%d-%02d-%02d",
                cal.get(Calendar.YEAR),
                cal.get(Calendar.MONTH) + 1,
                cal.get(Calendar.DAY_OF_MONTH));
    }

    // Enums
    public enum UserAction {
        APP_OPEN,
        FEATURE_USE,
        AD_WATCHED_COMPLETE,
        AD_CLICKED,
        PURCHASE,
        SESSION_5_MIN,
        SESSION_15_MIN
    }

    public enum AdType {
        REWARDED,
        INTERSTITIAL,
        NATIVE,
        BANNER,
        APP_OPEN
    }

    public enum UserValueTier {
        LOW, MEDIUM, HIGH
    }
}

