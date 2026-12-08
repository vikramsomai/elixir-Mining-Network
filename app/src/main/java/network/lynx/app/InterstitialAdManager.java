package network.lynx.app;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;

import com.google.android.gms.ads.AdError;
import com.google.android.gms.ads.AdRequest;
import com.google.android.gms.ads.FullScreenContentCallback;
import com.google.android.gms.ads.LoadAdError;
import com.google.android.gms.ads.interstitial.InterstitialAd;
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * INTERSTITIAL AD MANAGER
 *
 * Interstitial ads have higher CPM than banners because:
 * - Full screen = maximum visibility
 * - Higher engagement and click rates
 * - Premium advertiser inventory
 *
 * CPM Optimization Strategies:
 * - Strategic placement (natural break points)
 * - Frequency capping to prevent user fatigue
 * - Smart preloading for instant display
 * - User engagement scoring for optimal timing
 */
public class InterstitialAdManager {
    private static final String TAG = "InterstitialAdManager";
    private static InterstitialAdManager instance;

    // Interstitial Ad Units
    public static final String INTERSTITIAL_TRANSITION = AdManager.AD_UNIT_INTERSTITIAL; // was a placeholder id that can never fill
    public static final String INTERSTITIAL_LEVEL_COMPLETE = AdManager.AD_UNIT_INTERSTITIAL; // was a placeholder id that can never fill

    // Cache for interstitial ads
    private final Map<String, InterstitialAd> adCache = new ConcurrentHashMap<>();
    private final Map<String, Long> adLoadTimes = new ConcurrentHashMap<>();
    private final Map<String, Boolean> loadingStates = new ConcurrentHashMap<>();

    // Frequency capping
    private static final String PREFS_NAME = "interstitial_prefs";
    private static final int MAX_INTERSTITIALS_PER_SESSION = 5;
    private static final long MIN_INTERVAL_BETWEEN_ADS = 60 * 1000; // 1 minute minimum
    private static final long AD_EXPIRY_TIME = 60 * 60 * 1000; // 1 hour

    private int sessionInterstitialCount = 0;
    private long lastInterstitialTime = 0;
    private int userEngagementScore = 0;

    // Metrics
    private int totalImpressions = 0;
    private int totalClicks = 0;

    private InterstitialAdManager() {}

    public static synchronized InterstitialAdManager getInstance() {
        if (instance == null) {
            instance = new InterstitialAdManager();
        }
        return instance;
    }

    /**
     * Reset session count - call on app start
     */
    public void resetSession() {
        sessionInterstitialCount = 0;
        userEngagementScore = 0;
        Log.d(TAG, "Session reset");
    }

    /**
     * Increase engagement score based on user actions
     * Higher engagement = more likely to watch ads completely = higher CPM
     */
    public void incrementEngagement(int points) {
        userEngagementScore += points;
        Log.d(TAG, "Engagement score: " + userEngagementScore);
    }

    /**
     * Load an interstitial ad
     */
    public void loadInterstitialAd(Context context, String adUnitId, InterstitialAdCallback callback) {
        if (context == null) {
            Log.e(TAG, "Context is null");
            if (callback != null) callback.onAdLoadFailed("Context is null");
            return;
        }

        // Check if we have a valid cached ad
        if (isAdReady(adUnitId)) {
            Log.d(TAG, "Interstitial ad already cached for " + adUnitId);
            if (callback != null) callback.onAdLoaded();
            return;
        }

        // Check if already loading
        if (loadingStates.getOrDefault(adUnitId, false)) {
            Log.d(TAG, "Already loading interstitial ad for " + adUnitId);
            return;
        }

        loadingStates.put(adUnitId, true);

        AdRequest adRequest = new AdRequest.Builder().build();

        InterstitialAd.load(context.getApplicationContext(), AdManager.getEffectiveAdUnitId(adUnitId), adRequest,
                new InterstitialAdLoadCallback() {
                    @Override
                    public void onAdLoaded(@NonNull InterstitialAd interstitialAd) {
                        adCache.put(adUnitId, interstitialAd);
                        adLoadTimes.put(adUnitId, System.currentTimeMillis());
                        loadingStates.put(adUnitId, false);

                        Log.d(TAG, "Interstitial ad loaded for " + adUnitId);
                        if (callback != null) callback.onAdLoaded();
                    }

                    @Override
                    public void onAdFailedToLoad(@NonNull LoadAdError loadAdError) {
                        loadingStates.put(adUnitId, false);
                        Log.e(TAG, "Interstitial ad failed to load: " + loadAdError.getMessage());
                        if (callback != null) callback.onAdLoadFailed(loadAdError.getMessage());
                    }
                });
    }

    /**
     * Check if ad is ready and not expired
     */
    public boolean isAdReady(String adUnitId) {
        InterstitialAd ad = adCache.get(adUnitId);
        Long loadTime = adLoadTimes.get(adUnitId);

        if (ad == null || loadTime == null) return false;

        // Check expiry
        if (System.currentTimeMillis() - loadTime > AD_EXPIRY_TIME) {
            adCache.remove(adUnitId);
            adLoadTimes.remove(adUnitId);
            return false;
        }

        return true;
    }

    /**
     * Check if we can show an interstitial (frequency capping)
     */
    public boolean canShowInterstitial() {
        // Session limit check
        if (sessionInterstitialCount >= MAX_INTERSTITIALS_PER_SESSION) {
            Log.d(TAG, "Session limit reached");
            return false;
        }

        // Time interval check
        if (System.currentTimeMillis() - lastInterstitialTime < MIN_INTERVAL_BETWEEN_ADS) {
            Log.d(TAG, "Too soon since last interstitial");
            return false;
        }

        return true;
    }

    /**
     * Check if this is an optimal time to show interstitial based on engagement
     * Higher engagement users are more likely to watch complete ads = higher CPM
     */
    public boolean isOptimalTimeForAd() {
        // Show ads to engaged users (engagement score > 10)
        return userEngagementScore >= 10;
    }

    /**
     * Show interstitial ad with proper lifecycle management
     */
    public void showInterstitialAd(Activity activity, String adUnitId, InterstitialShowCallback callback) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            Log.w(TAG, "Invalid activity state");
            if (callback != null) callback.onAdNotAvailable();
            return;
        }

        // Frequency capping check
        if (!canShowInterstitial()) {
            Log.d(TAG, "Frequency cap reached");
            if (callback != null) callback.onAdNotAvailable();
            return;
        }

        InterstitialAd ad = adCache.get(adUnitId);

        if (ad == null || !isAdReady(adUnitId)) {
            Log.w(TAG, "No interstitial ad available");
            if (callback != null) callback.onAdNotAvailable();
            // Preload for next time
            loadInterstitialAd(activity, adUnitId, null);
            return;
        }

        // Set up callbacks
        ad.setFullScreenContentCallback(new FullScreenContentCallback() {
            @Override
            public void onAdShowedFullScreenContent() {
                totalImpressions++;
                sessionInterstitialCount++;
                lastInterstitialTime = System.currentTimeMillis();
                Log.d(TAG, "Interstitial showed. Session count: " + sessionInterstitialCount);
                if (callback != null) callback.onAdShowed();
            }

            @Override
            public void onAdFailedToShowFullScreenContent(@NonNull AdError adError) {
                adCache.remove(adUnitId);
                adLoadTimes.remove(adUnitId);
                Log.e(TAG, "Failed to show interstitial: " + adError.getMessage());
                if (callback != null) callback.onAdShowFailed(adError.getMessage());
            }

            @Override
            public void onAdDismissedFullScreenContent() {
                adCache.remove(adUnitId);
                adLoadTimes.remove(adUnitId);
                Log.d(TAG, "Interstitial dismissed");
                if (callback != null) callback.onAdDismissed();
                // Preload next ad
                new Handler(Looper.getMainLooper()).postDelayed(() -> {
                    loadInterstitialAd(activity.getApplicationContext(), adUnitId, null);
                }, 1000);
            }

            @Override
            public void onAdClicked() {
                totalClicks++;
                Log.d(TAG, "Interstitial clicked. Total clicks: " + totalClicks);
            }
        });

        // Show the ad
        ad.show(activity);
    }

    /**
     * Show interstitial at natural break point (e.g., between activities)
     */
    public void showAtNaturalBreak(Activity activity, String adUnitId, Runnable onComplete) {
        if (!canShowInterstitial() || !isOptimalTimeForAd()) {
            if (onComplete != null) onComplete.run();
            return;
        }

        showInterstitialAd(activity, adUnitId, new InterstitialShowCallback() {
            @Override
            public void onAdShowed() {}

            @Override
            public void onAdShowFailed(String error) {
                if (onComplete != null) onComplete.run();
            }

            @Override
            public void onAdDismissed() {
                if (onComplete != null) onComplete.run();
            }

            @Override
            public void onAdNotAvailable() {
                if (onComplete != null) onComplete.run();
            }
        });
    }

    /**
     * Preload all interstitial ad units
     */
    public void preloadAllAds(Context context) {
        String[] adUnits = {INTERSTITIAL_TRANSITION, INTERSTITIAL_LEVEL_COMPLETE};
        for (String adUnitId : adUnits) {
            if (!isAdReady(adUnitId) && !loadingStates.getOrDefault(adUnitId, false)) {
                loadInterstitialAd(context, adUnitId, null);
            }
        }
    }

    /**
     * Get eCPM estimate based on engagement
     */
    public String getEstimatedCPMTier() {
        if (userEngagementScore > 50) return "HIGH";
        if (userEngagementScore > 20) return "MEDIUM";
        return "LOW";
    }

    /**
     * Get CTR for analytics
     */
    public float getCTR() {
        if (totalImpressions == 0) return 0f;
        return (float) totalClicks / totalImpressions * 100;
    }

    // Callback interfaces
    public interface InterstitialAdCallback {
        void onAdLoaded();
        void onAdLoadFailed(String error);
    }

    public interface InterstitialShowCallback {
        void onAdShowed();
        void onAdShowFailed(String error);
        void onAdDismissed();
        void onAdNotAvailable();
    }
}

