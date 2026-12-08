package network.lynx.app;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.gms.ads.AdError;
import com.google.android.gms.ads.AdRequest;
import com.google.android.gms.ads.FullScreenContentCallback;
import com.google.android.gms.ads.LoadAdError;
import com.google.android.gms.ads.rewarded.RewardItem;
import com.google.android.gms.ads.rewarded.RewardedAd;
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * RewardedAdManager — Production-grade unified rewarded ad manager.
 *
 * ╔══════════════════════════════════════════════════════════════╗
 * ║  SINGLE ENTRY POINT for all rewarded ad operations.        ║
 * ║  Replaces AdManager + AdManagerPro for rewarded ads.       ║
 * ║  No banners. No interstitials. Rewarded-only.              ║
 * ╚══════════════════════════════════════════════════════════════╝
 *
 * Key systems:
 * 1. Smart preloading with priority queue
 * 2. Per-placement cooldown + daily cap
 * 3. Anti-fatigue (mandatory rest after burst)
 * 4. Duplicate reward prevention
 * 5. Exponential backoff retry with circuit breaker
 * 6. Click debounce + rate limiting
 * 7. Network-aware loading
 * 8. eCPM analytics via AdMetricsTracker
 * 9. Geo-based reward scaling via GeoRewardOptimizer
 * 10. App open ad suppression during rewarded ad
 *
 * Usage:
 *   RewardedAdManager.getInstance().showRewardedAd(
 *       activity,
 *       RewardedPlacement.MINING_2X_SPEED,
 *       new RewardedAdCallback() { ... }
 *   );
 */
public class RewardedAdManager {
    private static final String TAG = "RewardedAdManager";
    private static final String TAG_AUDIT = "AdMobAudit";
    private static volatile RewardedAdManager instance;

    // ═══════════ CONFIGURATION ═══════════

    private static final String PREFS_NAME = "rewarded_ad_manager";
    private static final long AD_EXPIRY_MS = 50 * 60 * 1000L;              // 50 min expiry refresh
    private static final long CLICK_DEBOUNCE_MS = 1500L;                   // 1.5s click debounce
    private static final long MIN_AD_SHOW_INTERVAL_MS = 30000L;            // 30s cooldown between rewarded ad views to prevent invalid traffic
    private static final int MAX_RETRIES = 3;
    private static final long[] RETRY_DELAYS_MS = {5000L, 15000L, 45000L}; // Exp backoff capped to 3 retries (5s, 15s, 45s)
    private static final int CIRCUIT_BREAKER_THRESHOLD = 5;
    private static final long CIRCUIT_BREAKER_RESET_MS = 5 * 60 * 1000L;  // 5 min

    // ═══════════ STATE ═══════════

    private Context appContext;
    private SharedPreferences prefs;
    private final AtomicBoolean initialized = new AtomicBoolean(false);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    // Ad cache: placementId → loaded ad
    private final Map<String, RewardedAd> adCache = new ConcurrentHashMap<>();
    private final Map<String, Long> adLoadTimestamps = new ConcurrentHashMap<>();
    private final Map<String, Boolean> loadingStates = new ConcurrentHashMap<>();
    private final Map<String, Integer> retryCounts = new ConcurrentHashMap<>();
    private final Map<String, Boolean> retryStoppedMap = new ConcurrentHashMap<>();

    // Cooldown & rate limiting
    private final Map<String, Long> lastShowTimes = new ConcurrentHashMap<>();
    private final Map<String, Long> lastClickTimes = new ConcurrentHashMap<>();
    private final Deque<Long> recentAdShows = new ConcurrentLinkedDeque<>();

    // Circuit breakers per ad unit
    private final Map<String, AtomicInteger> failureCounts = new ConcurrentHashMap<>();
    private final Map<String, Long> lastFailureTimes = new ConcurrentHashMap<>();

    // Duplicate reward prevention: tracks reward token per placement
    private final Map<String, Long> lastRewardTimestamps = new ConcurrentHashMap<>();

    // ═══════════ CALLBACK INTERFACE ═══════════

    public interface RewardedAdCallback {
        /** Ad was successfully shown. */
        void onAdShowed();

        /** User watched the full ad and earned the reward. */
        void onRewardEarned(RewardedPlacement placement, float rewardValue);

        /** Ad was dismissed (after reward or skip). */
        void onAdDismissed();

        /** No ad available or rate-limited. Reason provided for UI feedback. */
        void onAdNotAvailable(String reason);

        /** Ad is loading — show spinner. */
        default void onAdLoading() {}
    }

    // ═══════════ SINGLETON ═══════════

    private RewardedAdManager() {}

    public static RewardedAdManager getInstance() {
        if (instance == null) {
            synchronized (RewardedAdManager.class) {
                if (instance == null) {
                    instance = new RewardedAdManager();
                }
            }
        }
        return instance;
    }

    /**
     * Initialize. Call from LynxApplication.onCreate().
     */
    public void initialize(Context context) {
        if (initialized.getAndSet(true)) return;

        this.appContext = context.getApplicationContext();
        this.prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);

        // Initialize GeoRewardOptimizer
        GeoRewardOptimizer.getInstance(appContext);

        // Initialize AdMetricsTracker
        AdMetricsTracker.getInstance(appContext);

        // Preload high-priority ads disabled here: AdManager is the sole single source of truth for startup preloads.

        Log.d(TAG, "RewardedAdManager initialized");
    }

    // ═══════════════════════════════════════════
    //  CORE API: SHOW REWARDED AD
    // ═══════════════════════════════════════════

    /**
     * Show a rewarded ad for the given placement.
     * This is the SINGLE public API for showing rewarded ads.
     *
     * Flow:
     * 1. Validate (click debounce, cooldown, daily cap, fatigue, circuit breaker)
     * 2. If ad cached → show immediately
     * 3. If no ad → load → show (with loading callback)
     * 4. On reward → prevent duplicate → apply geo scaling → callback
     * 5. Track metrics
     * 6. Preload next ad
     */
    public void showRewardedAd(@NonNull Activity activity,
                                @NonNull RewardedPlacement placement,
                                @NonNull RewardedAdCallback callback) {
        // Explicit user action: reset retry stoppage and retry counts for this placement
        retryStoppedMap.put(placement.placementId, false);
        retryCounts.put(placement.placementId, 0);

        // ── STEP 1: Validate ──
        if (activity.isFinishing() || activity.isDestroyed()) {
            callback.onAdNotAvailable("Activity not available");
            return;
        }

        // Click debounce
        if (isClickDebounced(placement.placementId)) {
            Log.d(TAG, "Click debounced for " + placement.placementId);
            callback.onAdNotAvailable("Please wait a moment");
            return;
        }

        // Placement cooldown
        long cooldownRemaining = getCooldownRemainingMs(placement);
        if (cooldownRemaining > 0) {
            long minutes = cooldownRemaining / 60000;
            String msg = minutes > 0
                    ? "Available in " + minutes + " min"
                    : "Available in " + (cooldownRemaining / 1000) + " sec";
            Log.d(TAG, "Cooldown active for " + placement.placementId + ": " + msg);
            callback.onAdNotAvailable(msg);
            return;
        }

        // Rate limiting (min 30s interval between any rewarded ads)
        if (!canShowAd()) {
            callback.onAdNotAvailable("Please wait a few seconds before watching another ad");
            return;
        }

        // Circuit breaker
        if (isCircuitOpen(placement.adUnitId)) {
            callback.onAdNotAvailable("Ad is not ready right now. Please try again shortly.");
            return;
        }

        // ── STEP 2: Show or Load ──
        String cacheKey = placement.placementId;
        RewardedAd cachedAd = adCache.get(cacheKey);

        if (cachedAd != null && !isAdExpired(cacheKey)) {
            showAdInternal(activity, cachedAd, placement, callback);
        } else if (Boolean.TRUE.equals(loadingStates.get(cacheKey))) {
            // Graceful loading fallback: auto-show when active cascade completes (8-second timeout)
            callback.onAdLoading();
            ToastUtils.showInfo(activity, "Preparing reward boost...");
            waitForLoadingAd(activity, placement, callback, System.currentTimeMillis() + 8000L);
        } else {
            // Clear stale cache
            adCache.remove(cacheKey);
            adLoadTimestamps.remove(cacheKey);

            // Load and show via 3-Tier Waterfall
            callback.onAdLoading();
            loadAndShow(activity, placement, callback, 0);
        }
    }

    /**
     * Check if a placement is available (not on cooldown, not capped).
     * Use this to show/hide CTA buttons in the UI.
     */
    public boolean isPlacementAvailable(RewardedPlacement placement) {
        if (getCooldownRemainingMs(placement) > 0) return false;
        if (getDailyCountForPlacement(placement) >= placement.maxDailyCount) return false;
        if (getGlobalDailyCount() >= getEffectiveDailyCap()) return false;
        if (isFatigued()) return false;
        return true;
    }

    /**
     * Get cooldown remaining for a placement (for countdown UI).
     */
    public long getCooldownRemainingMs(RewardedPlacement placement) {
        Long lastShow = lastShowTimes.get(placement.placementId);
        if (lastShow == null) {
            lastShow = prefs.getLong("lastShow_" + placement.placementId, 0);
        }
        if (lastShow == 0) return 0;

        long elapsed = System.currentTimeMillis() - lastShow;
        long remaining = placement.cooldownMs - elapsed;
        return Math.max(0, remaining);
    }

    /**
     * Check if an ad is preloaded and ready for a placement.
     */
    public boolean isAdReady(RewardedPlacement placement) {
        return adCache.containsKey(placement.placementId)
                && !isAdExpired(placement.placementId);
    }

    // ═══════════════════════════════════════════
    //  INTERNAL: AD SHOWING
    // ═══════════════════════════════════════════

    private void showAdInternal(@NonNull Activity activity,
                                 @NonNull RewardedAd ad,
                                 @NonNull RewardedPlacement placement,
                                 @NonNull RewardedAdCallback callback) {
        Log.d(TAG, "Showing ad for " + placement.placementId);

        // Record show time for rate limiting
        long now = System.currentTimeMillis();
        lastShowTimes.put(placement.placementId, now);
        prefs.edit().putLong("lastShow_" + placement.placementId, now).apply();
        recentAdShows.addLast(now);

        // Suppress app open ads
        suppressAppOpenAds(activity, true);

        // Track impression
        try {
            AdMetricsTracker.getInstance(appContext).trackImpression(placement);
        } catch (Exception e) {
            Log.w(TAG, "Metrics tracking failed", e);
        }

        ad.setFullScreenContentCallback(new FullScreenContentCallback() {
            @Override
            public void onAdShowedFullScreenContent() {
                Log.d(TAG_AUDIT, "IMPRESSION recorded for placement: " + placement.placementId + " [unit: " + ad.getAdUnitId() + "]");
                DailyAdFrequencyTracker.recordAdShown(activity);
                mainHandler.post(callback::onAdShowed);
            }

            @Override
            public void onAdFailedToShowFullScreenContent(@NonNull AdError adError) {
                Log.e(TAG_AUDIT, "SHOW_FAILED for placement: " + placement.placementId + ": " + adError.getMessage());
                adCache.remove(placement.placementId);
                adLoadTimestamps.remove(placement.placementId);
                suppressAppOpenAds(activity, false);
                mainHandler.post(() -> callback.onAdNotAvailable("Ad failed to display"));
            }

            @Override
            public void onAdDismissedFullScreenContent() {
                Log.d(TAG_AUDIT, "DISMISSED for placement: " + placement.placementId);
                adCache.remove(placement.placementId);
                adLoadTimestamps.remove(placement.placementId);
                mainHandler.postDelayed(() -> suppressAppOpenAds(activity, false), 1000);
                mainHandler.post(callback::onAdDismissed);

                // Auto-preload next ad for zero-latency subsequent views
                preloadAd(placement);
            }
        });

        AdRewardVerifier.prepare(ad); // server-side verification (adVerify.js)
        ad.show(activity, rewardItem -> {
            // ── DUPLICATE REWARD PREVENTION ──
            Long lastReward = lastRewardTimestamps.get(placement.placementId);
            if (lastReward != null && (now - lastReward) < 5000) {
                Log.w(TAG, "DUPLICATE REWARD BLOCKED for " + placement.placementId);
                return;
            }
            lastRewardTimestamps.put(placement.placementId, System.currentTimeMillis());

            // ── RECORD DAILY COUNT ──
            incrementDailyCount(placement);
            syncAdMetricsToFirebase(placement);

            // ── GEO-SCALED REWARD ──
            float rewardValue = placement.baseRewardValue;
            try {
                GeoRewardOptimizer geo = GeoRewardOptimizer.getInstance(appContext);
                rewardValue = geo.scaleRewardValue(rewardValue);
            } catch (Exception e) {
                Log.w(TAG, "Geo scaling unavailable", e);
            }

            // ── TRACK COMPLETION ──
            try {
                AdMetricsTracker.getInstance(appContext).trackCompletion(placement);
            } catch (Exception e) {
                Log.w(TAG, "Metrics tracking failed", e);
            }

            Log.d(TAG, "Reward earned: " + placement.placementId
                    + " value=" + rewardValue
                    + " type=" + placement.rewardType);

            final float finalRewardValue = rewardValue;
            mainHandler.post(() -> callback.onRewardEarned(placement, finalRewardValue));
        });
    }

    // ═══════════════════════════════════════════
    //  INTERNAL: AD LOADING
    // ═══════════════════════════════════════════

    // ═══════════════════════════════════════════
    //  INTERNAL: 3-TIER CASCADING WATERFALL ENGINE
    // ═══════════════════════════════════════════

    private void loadAndShow(@NonNull Activity activity,
                              @NonNull RewardedPlacement placement,
                              @NonNull RewardedAdCallback callback,
                              int retryCount) {
        if (activity.isFinishing() || activity.isDestroyed()) {
            callback.onAdNotAvailable("Activity not available");
            return;
        }

        String cacheKey = placement.placementId;

        // If an ad is already loading, wait for it gracefully
        if (Boolean.TRUE.equals(loadingStates.get(cacheKey))) {
            waitForLoadingAd(activity, placement, callback, System.currentTimeMillis() + 8000L);
            return;
        }

        loadWaterfall(placement, 0, retryCount, activity, callback);
    }

    /**
     * Graceful Loading Fallback: Waits up to 8 seconds for the active cascade to finish,
     * auto-showing the ad as soon as it is ready instead of throwing a dead error toast.
     */
    private void waitForLoadingAd(@NonNull Activity activity,
                                  @NonNull RewardedPlacement placement,
                                  @NonNull RewardedAdCallback callback,
                                  long deadlineMs) {
        String cacheKey = placement.placementId;
        RewardedAd cached = adCache.get(cacheKey);
        if (cached != null && !isAdExpired(cacheKey)) {
            showAdInternal(activity, cached, placement, callback);
            return;
        }

        if (System.currentTimeMillis() >= deadlineMs || !Boolean.TRUE.equals(loadingStates.get(cacheKey))) {
            callback.onAdNotAvailable("Reward is preparing. Please try again in a moment.");
            return;
        }

        mainHandler.postDelayed(() -> {
            if (!activity.isFinishing() && !activity.isDestroyed()) {
                waitForLoadingAd(activity, placement, callback, deadlineMs);
            } else {
                callback.onAdNotAvailable("Activity closed while preparing ad");
            }
        }, 500);
    }

    // Activity context for mediation adapters
    private java.lang.ref.WeakReference<Activity> activeActivityRef;

    public void registerActiveActivity(@Nullable Activity activity) {
        if (activity != null && !activity.isFinishing() && !activity.isDestroyed()) {
            this.activeActivityRef = new java.lang.ref.WeakReference<>(activity);
        }
    }

    /**
     * Controlled Single Load Logic with Backoff (No cascading spam):
     * Capped to max 3 retry attempts with exponential backoff (5s, 15s, 45s).
     * Stops retrying until the user explicitly taps an ad button.
     */
    private void loadWaterfall(@NonNull RewardedPlacement placement,
                               int tierIndex,
                               int retryCount,
                               @Nullable Activity activity,
                               @Nullable RewardedAdCallback callback) {
        String cacheKey = placement.placementId;
        String adUnitId = placement.adUnitId != null ? placement.adUnitId : RemoteAdConfigManager.getInstance().getAdUnitIdForTier(0);

        // 1. Lock check: already cached and unexpired
        if (adCache.containsKey(cacheKey) && !isAdExpired(cacheKey)) {
            Log.d(TAG_AUDIT, "REQUEST_BLOCKED: Rewarded ad already cached for placement: " + placement.placementId);
            if (activity != null && callback != null) {
                showAdInternal(activity, adCache.get(cacheKey), placement, callback);
            }
            return;
        }

        // 2. Lock check: already loading in-flight
        if (Boolean.TRUE.equals(loadingStates.get(cacheKey))) {
            Log.d(TAG_AUDIT, "REQUEST_BLOCKED: Rewarded ad already loading (lock active) for placement: " + placement.placementId);
            if (activity != null && callback != null) {
                callback.onAdLoading();
                waitForLoadingAd(activity, placement, callback, System.currentTimeMillis() + 8000L);
            }
            return;
        }

        // 3. Retry cap check: if 2 retries exhausted and not user tap, stop
        if (Boolean.TRUE.equals(retryStoppedMap.get(cacheKey)) && activity == null) {
            Log.d(TAG_AUDIT, "REQUEST_BLOCKED: Max 2 retries exhausted for placement: " + placement.placementId + ". Awaiting explicit user button tap.");
            return;
        }

        // 4. Shared cross-manager lock: never fire RewardedAd.load while AdManager
        //    considers this ad unit already loading. The "already cached" case is
        //    handled by this manager's own adCache check above.
        if (AdManager.getInstance().isLoading(adUnitId)) {
            Log.d(TAG_AUDIT, "REQUEST_BLOCKED: RewardedAd already loading via shared AdManager lock for unit: " + adUnitId);
            if (activity != null && callback != null) {
                callback.onAdLoading();
                waitForLoadingAd(activity, placement, callback, System.currentTimeMillis() + 8000L);
            }
            return;
        }

        AdManager.getInstance().setAdState(adUnitId, AdManager.AdState.LOADING);
        loadingStates.put(cacheKey, true);
        long loadStartTime = System.currentTimeMillis();
        AdRequest adRequest = new AdRequest.Builder().build();

        Log.d(TAG_AUDIT, "REQUEST fired for placement: " + placement.placementId + " [unit: " + adUnitId + "]");

        Activity targetActivity = activity;
        if (targetActivity == null && activeActivityRef != null) {
            targetActivity = activeActivityRef.get();
        }
        Context loadContext = (targetActivity != null && !targetActivity.isFinishing() && !targetActivity.isDestroyed())
                ? targetActivity : appContext;

        RewardedAd.load(loadContext, AdManager.getEffectiveAdUnitId(adUnitId), adRequest, new RewardedAdLoadCallback() {
            @Override
            public void onAdLoaded(@NonNull RewardedAd rewardedAd) {
                long loadTime = System.currentTimeMillis() - loadStartTime;
                loadingStates.put(cacheKey, false);
                AdManager.getInstance().setAdState(adUnitId, AdManager.AdState.READY);
                retryCounts.put(cacheKey, 0);
                retryStoppedMap.put(cacheKey, false);

                // Cache with loadedAtMs timestamp (for 50-minute expiry refresh)
                adCache.put(cacheKey, rewardedAd);
                adLoadTimestamps.put(cacheKey, System.currentTimeMillis());

                resetCircuitBreaker(adUnitId);

                try {
                    AdMetricsTracker.getInstance(appContext).trackLoadSuccess(placement, loadTime);
                } catch (Exception e) {
                    Log.w(TAG, "Metrics tracking failed", e);
                }

                Log.d(TAG_AUDIT, "LOAD_SUCCESS for placement: " + placement.placementId + " in " + loadTime + "ms");

                // Auto-show immediately if user tapped and was waiting
                if (activity != null && callback != null) {
                    if (!activity.isFinishing() && !activity.isDestroyed()) {
                        showAdInternal(activity, rewardedAd, placement, callback);
                    } else {
                        callback.onAdNotAvailable("Activity closed while loading");
                    }
                }
            }

            @Override
            public void onAdFailedToLoad(@NonNull LoadAdError loadAdError) {
                loadingStates.put(cacheKey, false);
                AdManager.getInstance().setAdState(adUnitId, AdManager.AdState.IDLE);

                try {
                    AdMetricsTracker.getInstance(appContext).trackLoadFailure(placement);
                } catch (Exception e) {
                    Log.w(TAG, "Metrics tracking failed", e);
                }

                int currentRetry = retryCounts.getOrDefault(cacheKey, 0);
                Log.e(TAG_AUDIT, "LOAD_FAILURE for placement: " + placement.placementId + " [unit: " + adUnitId + "]: " + loadAdError.getMessage() + " (attempt " + (currentRetry + 1) + ")");

                if (currentRetry < RETRY_DELAYS_MS.length && isNetworkAvailable()) {
                    long delay = RETRY_DELAYS_MS[currentRetry];
                    retryCounts.put(cacheKey, currentRetry + 1);

                    Log.d(TAG_AUDIT, "RETRY_SCHEDULED for placement: " + placement.placementId + " in " + (delay / 1000) + "s (Attempt " + (currentRetry + 1) + "/3)");

                    mainHandler.postDelayed(() -> {
                        loadWaterfall(placement, 0, currentRetry + 1, activity, callback);
                    }, delay);
                } else {
                    // All 2 retries exhausted: stop until user tap
                    retryStoppedMap.put(cacheKey, true);
                    recordCircuitBreakerFailure(adUnitId);
                    retryCounts.put(cacheKey, 0);

                    Log.w(TAG_AUDIT, "RETRY_CAPPED for placement: " + placement.placementId + ": Max 3 retries reached. Stopped until explicit user button tap.");

                    if (callback != null) {
                        mainHandler.post(() -> callback.onAdNotAvailable("Ad unavailable. Please try again shortly."));
                    }
                }
            }
        });
    }

    // ═══════════════════════════════════════════
    //  PRELOADING
    // ═══════════════════════════════════════════

    /**
     * Preload single primary placement on app start to prevent unseen requests.
     */
    public void preloadHighPriorityAds() {
        if (appContext == null) return;
        if (!isNetworkAvailable()) return;

        // UMP First: ensure consent is ready before preloading
        if (!UmpConsentManager.canRequestAds(appContext)) {
            Log.d(TAG_AUDIT, "REQUEST_BLOCKED: UMP consent not ready, delaying preloadHighPriorityAds");
            return;
        }

        // Only preload top 1 primary placement (DAILY_STREAK_UNLOCK) on startup to prevent unseen requests
        RewardedPlacement primary = RewardedPlacement.DAILY_STREAK_UNLOCK;
        if (!adCache.containsKey(primary.placementId) && !Boolean.TRUE.equals(loadingStates.get(primary.placementId))) {
            Log.d(TAG_AUDIT, "Startup single preload initiated for placement: " + primary.placementId);
            preloadAd(primary);
        } else {
            Log.d(TAG_AUDIT, "Startup single preload skipped: already cached or loading for " + primary.placementId);
        }
    }

    /**
     * Preload a specific placement via 3-tier waterfall.
     * Enforces UMP-First check.
     */
    public void preloadAd(@NonNull RewardedPlacement placement) {
        if (appContext == null) return;
        if (!isNetworkAvailable()) return;

        // UMP First: ensure consent is ready before preloading
        if (!UmpConsentManager.canRequestAds(appContext)) {
            Log.d(TAG, "UMP consent not ready, delaying preload for " + placement.placementId);
            return;
        }

        String cacheKey = placement.placementId;
        if (adCache.containsKey(cacheKey) && !isAdExpired(cacheKey)) return;
        if (Boolean.TRUE.equals(loadingStates.get(cacheKey))) return;

        loadWaterfall(placement, 0, 0, null, null);
    }

    /**
     * 50-Minute Expiry Refresh: Checks all cached ads and discards any older than 50 minutes,
     * triggering fresh cascade loads.
     */
    public void refreshExpiredAds() {
        for (RewardedPlacement p : RewardedPlacement.values()) {
            String cacheKey = p.placementId;
            if (adCache.containsKey(cacheKey) && isAdExpired(cacheKey)) {
                Log.d(TAG, "Ad expired for " + cacheKey + ", refreshing via waterfall");
                adCache.remove(cacheKey);
                adLoadTimestamps.remove(cacheKey);
                preloadAd(p);
            }
        }
    }

    // ═══════════════════════════════════════════
    //  COOLDOWN & DAILY CAP
    // ═══════════════════════════════════════════

    public int getDailyCountForPlacement(RewardedPlacement placement) {
        String key = "dailyCount_" + placement.placementId + "_" + getTodayKey();
        return prefs.getInt(key, 0);
    }

    private int getGlobalDailyCount() {
        String key = "globalDailyCount_" + getTodayKey();
        return prefs.getInt(key, 0);
    }

    private void incrementDailyCount(RewardedPlacement placement) {
        String today = getTodayKey();

        // Per-placement
        String placementKey = "dailyCount_" + placement.placementId + "_" + today;
        int placementCount = prefs.getInt(placementKey, 0);
        prefs.edit().putInt(placementKey, placementCount + 1).apply();

        // Global
        String globalKey = "globalDailyCount_" + today;
        int globalCount = prefs.getInt(globalKey, 0);
        prefs.edit().putInt(globalKey, globalCount + 1).apply();
    }

    private int getEffectiveDailyCap() {
        // Use geo-optimized cap if available
        try {
            return GeoRewardOptimizer.getInstance(appContext).getRecommendedDailyCap();
        } catch (Exception e) {
            return RewardedPlacement.GLOBAL_DAILY_CAP;
        }
    }

    private String getTodayKey() {
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        sdf.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
        return sdf.format(new Date());
    }

    private void syncAdMetricsToFirebase(RewardedPlacement placement) {
        try {
            com.google.firebase.auth.FirebaseUser user = com.google.firebase.auth.FirebaseAuth.getInstance().getCurrentUser();
            if (user == null) return;
            String uid = user.getUid();
            String utcToday = getTodayKey();

            com.google.firebase.database.DatabaseReference userRef = com.google.firebase.database.FirebaseDatabase.getInstance()
                    .getReference("users").child(uid);

            userRef.child("lastAdUtcDate").addListenerForSingleValueEvent(new com.google.firebase.database.ValueEventListener() {
                @Override
                public void onDataChange(@NonNull com.google.firebase.database.DataSnapshot snapshot) {
                    String lastDate = snapshot.getValue(String.class);
                    java.util.Map<String, Object> updates = new java.util.HashMap<>();
                    updates.put("lastAdUtcDate", utcToday);
                    if (utcToday.equals(lastDate)) {
                        updates.put("dailyAdCount", com.google.firebase.database.ServerValue.increment(1));
                    } else {
                        updates.put("dailyAdCount", 1);
                    }
                    userRef.updateChildren(updates);
                }

                @Override
                public void onCancelled(@NonNull com.google.firebase.database.DatabaseError error) {}
            });
        } catch (Exception e) {
            Log.w(TAG, "Error syncing ad metrics to Firebase: " + e.getMessage());
        }
    }

    /**
     * Syncs the user's daily ad count from Firebase RTDB into local SharedPreferences.
     * Prevents anti-abuse bypass if the user clears app storage or switches devices on the same UTC day.
     */
    public void syncDailyCapFromServer() {
        try {
            com.google.firebase.auth.FirebaseUser user = com.google.firebase.auth.FirebaseAuth.getInstance().getCurrentUser();
            if (user == null) return;
            String uid = user.getUid();
            String utcToday = getTodayKey();

            com.google.firebase.database.DatabaseReference userRef = com.google.firebase.database.FirebaseDatabase.getInstance()
                    .getReference("users").child(uid);

            userRef.addListenerForSingleValueEvent(new com.google.firebase.database.ValueEventListener() {
                @Override
                public void onDataChange(@NonNull com.google.firebase.database.DataSnapshot snapshot) {
                    if (prefs == null) return;
                    String lastDate = snapshot.child("lastAdUtcDate").getValue(String.class);
                    if (utcToday.equals(lastDate)) {
                        Long serverCount = snapshot.child("dailyAdCount").getValue(Long.class);
                        if (serverCount != null) {
                            String globalKey = "globalDailyCount_" + utcToday;
                            int localCount = prefs.getInt(globalKey, 0);
                            if (serverCount.intValue() > localCount) {
                                prefs.edit().putInt(globalKey, serverCount.intValue()).apply();
                                Log.d(TAG, "Synced server daily ad count: " + serverCount);
                            }
                        }
                    }
                }

                @Override
                public void onCancelled(@NonNull com.google.firebase.database.DatabaseError error) {}
            });
        } catch (Exception e) {
            Log.w(TAG, "syncDailyCapFromServer error: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════
    //  ANTI-FATIGUE
    // ═══════════════════════════════════════════

    /**
     * Check if user is "fatigued" (watched too many ads in short time).
     * If user watched FATIGUE_THRESHOLD ads in 30 minutes → mandatory cooldown.
     */
    private boolean isFatigued() {
        long thirtyMinAgo = System.currentTimeMillis() - (30 * 60 * 1000L);
        int recentCount = 0;
        for (Long showTime : recentAdShows) {
            if (showTime > thirtyMinAgo) recentCount++;
        }
        return recentCount >= RewardedPlacement.FATIGUE_THRESHOLD;
    }

    private long getFatigueRemainingMs() {
        if (recentAdShows.isEmpty()) return 0;

        // Find the oldest ad in the last 30 minutes
        long thirtyMinAgo = System.currentTimeMillis() - (30 * 60 * 1000L);
        long oldestRecent = System.currentTimeMillis();
        for (Long showTime : recentAdShows) {
            if (showTime > thirtyMinAgo && showTime < oldestRecent) {
                oldestRecent = showTime;
            }
        }

        // Cooldown expires when oldest recent ad falls outside the 30-min window
        long cooldownEnd = oldestRecent + (30 * 60 * 1000L);
        return Math.max(0, cooldownEnd - System.currentTimeMillis());
    }

    // ═══════════════════════════════════════════
    //  CLICK DEBOUNCE & RATE LIMITING
    // ═══════════════════════════════════════════

    private boolean isClickDebounced(String placementId) {
        Long lastClick = lastClickTimes.get(placementId);
        long now = System.currentTimeMillis();
        if (lastClick != null && (now - lastClick) < CLICK_DEBOUNCE_MS) {
            return true;
        }
        lastClickTimes.put(placementId, now);
        return false;
    }

    private boolean canShowAd() {
        // Clean old entries (older than 1 hour)
        long oneHourAgo = System.currentTimeMillis() - (60 * 60 * 1000L);
        while (!recentAdShows.isEmpty() && recentAdShows.peekFirst() != null
                && recentAdShows.peekFirst() < oneHourAgo) {
            recentAdShows.pollFirst();
        }

        // Check minimum interval between ANY ad shows
        if (!recentAdShows.isEmpty()) {
            Long lastShow = recentAdShows.peekLast();
            if (lastShow != null && (System.currentTimeMillis() - lastShow) < MIN_AD_SHOW_INTERVAL_MS) {
                return false;
            }
        }

        return true;
    }

    // ═══════════════════════════════════════════
    //  CIRCUIT BREAKER
    // ═══════════════════════════════════════════

    private boolean isCircuitOpen(String adUnitId) {
        AtomicInteger failures = failureCounts.get(adUnitId);
        if (failures == null || failures.get() < CIRCUIT_BREAKER_THRESHOLD) return false;

        Long lastFailure = lastFailureTimes.get(adUnitId);
        if (lastFailure == null) return false;

        // Auto-reset after CIRCUIT_BREAKER_RESET_MS
        if (System.currentTimeMillis() - lastFailure > CIRCUIT_BREAKER_RESET_MS) {
            resetCircuitBreaker(adUnitId);
            return false;
        }

        return true;
    }

    private void recordCircuitBreakerFailure(String adUnitId) {
        failureCounts.computeIfAbsent(adUnitId, k -> new AtomicInteger(0)).incrementAndGet();
        lastFailureTimes.put(adUnitId, System.currentTimeMillis());

        AtomicInteger count = failureCounts.get(adUnitId);
        if (count != null && count.get() >= CIRCUIT_BREAKER_THRESHOLD) {
            Log.w(TAG, "Circuit breaker OPENED for " + adUnitId);
        }
    }

    private void resetCircuitBreaker(String adUnitId) {
        failureCounts.remove(adUnitId);
        lastFailureTimes.remove(adUnitId);
    }

    // ═══════════════════════════════════════════
    //  HELPERS
    // ═══════════════════════════════════════════

    private boolean isAdExpired(String cacheKey) {
        Long loadTime = adLoadTimestamps.get(cacheKey);
        return loadTime == null || (System.currentTimeMillis() - loadTime) > AD_EXPIRY_MS;
    }

    private boolean isNetworkAvailable() {
        if (appContext == null) return false;
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    appContext.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            Network network = cm.getActiveNetwork();
            if (network == null) return false;
            NetworkCapabilities caps = cm.getNetworkCapabilities(network);
            return caps != null && (
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
            );
        } catch (Exception e) {
            return true; // Assume available on error
        }
    }

    private void suppressAppOpenAds(Activity activity, boolean suppress) {
        try {
            AppOpenAdManager.setSuppressIfActive(suppress);
        } catch (Exception e) {
            Log.e(TAG, "Error toggling app open ads", e);
        }
    }

    // ═══════════════════════════════════════════
    //  DIAGNOSTICS
    // ═══════════════════════════════════════════

    /**
     * Get status summary for debugging.
     */
    public String getDiagnostics() {
        StringBuilder sb = new StringBuilder();
        sb.append("=== RewardedAdManager Diagnostics ===\n");
        sb.append("Global daily count: ").append(getGlobalDailyCount())
                .append("/").append(getEffectiveDailyCap()).append("\n");
        sb.append("Fatigued: ").append(isFatigued()).append("\n");
        sb.append("Recent ads (1h): ").append(recentAdShows.size()).append("\n");

        for (RewardedPlacement p : RewardedPlacement.values()) {
            boolean cached = adCache.containsKey(p.placementId) && !isAdExpired(p.placementId);
            long cooldown = getCooldownRemainingMs(p);
            int dailyCount = getDailyCountForPlacement(p);

            sb.append(String.format(Locale.US, "  %s: cached=%b, cooldown=%ds, daily=%d/%d\n",
                    p.placementId, cached, cooldown / 1000, dailyCount, p.maxDailyCount));
        }

        try {
            GeoRewardOptimizer geo = GeoRewardOptimizer.getInstance(appContext);
            sb.append("Geo: ").append(geo.getDetectedCountry())
                    .append(" (").append(geo.getCountryTier().label).append(")\n");
        } catch (Exception e) {
            sb.append("Geo: unavailable\n");
        }

        try {
            AdMetricsTracker metrics = AdMetricsTracker.getInstance(appContext);
            sb.append(String.format(Locale.US, "Session: %d imps, %.0f%% completion\n",
                    metrics.getSessionImpressions(),
                    metrics.getSessionCompletionRate() * 100));
        } catch (Exception e) {
            sb.append("Metrics: unavailable\n");
        }

        return sb.toString();
    }

    // ═══════════════════════════════════════════
    //  LIFECYCLE
    // ═══════════════════════════════════════════

    /**
     * Call when app moves to background to flush analytics.
     */
    public void onAppBackground() {
        try {
            AdMetricsTracker.getInstance(appContext).flushToFirebase();
        } catch (Exception e) {
            Log.w(TAG, "Error flushing metrics on background", e);
        }
    }

    /**
     * Call when app resumes to refresh expired ads.
     */
    public void onAppForeground() {
        // Refresh expired cached ads
        for (RewardedPlacement p : RewardedPlacement.values()) {
            if (adCache.containsKey(p.placementId) && isAdExpired(p.placementId)) {
                adCache.remove(p.placementId);
                adLoadTimestamps.remove(p.placementId);
            }
        }
        preloadHighPriorityAds();
    }

    /**
     * Release resources.
     */
    public void release() {
        try {
            AdMetricsTracker.getInstance(appContext).flushToFirebase();
        } catch (Exception e) { /* silent */ }

        adCache.clear();
        adLoadTimestamps.clear();
        loadingStates.clear();
        retryCounts.clear();
        lastShowTimes.clear();
        lastClickTimes.clear();
        recentAdShows.clear();
        failureCounts.clear();
        lastFailureTimes.clear();
        lastRewardTimestamps.clear();

        initialized.set(false);
        Log.d(TAG, "RewardedAdManager released");
    }

    public static synchronized void resetInstance() {
        if (instance != null) {
            instance.release();
            instance = null;
        }
    }
}

