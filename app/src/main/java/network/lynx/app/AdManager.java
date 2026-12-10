package network.lynx.app;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowMetrics;

import androidx.annotation.NonNull;

import com.google.android.gms.ads.AdError;
import com.google.android.gms.ads.AdRequest;
import com.google.android.gms.ads.FullScreenContentCallback;
import com.google.android.gms.ads.LoadAdError;
import com.google.android.gms.ads.interstitial.InterstitialAd;
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback;
import com.google.android.gms.ads.rewarded.RewardItem;
import com.google.android.gms.ads.rewarded.RewardedAd;
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ServerValue;
import com.google.firebase.firestore.DocumentReference;
import com.google.firebase.firestore.FieldValue;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.SetOptions;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;

/**
 * AdManager — Centralized singleton service for all AdMob formats:
 * - Rewarded Ads (Daily Streak 2x, Mining Session Boost, Lucky Spin, Quick LYX Boost)
 * - Interstitial Ads (Natural transitions only, 3m cooldown, 4/day max, 5m guard after rewarded)
 * - App Open Ad coordination & suppression
 *
 * Enforces exponential backoff retry: [10000, 30000] ms (max 2 attempts).
 * Preloads ONLY when user is eligible under daily caps and cooldowns.
 * Enforces zero ad loads/shows before UmpConsentManager.canRequestAds().
 * Single-write Firestore updates preserving Spark daily quotas.
 */
public class AdManager {
    private static final String TAG = "AdManager";
    private static final String TAG_AUDIT = "AdMobAudit";
    private static volatile AdManager instance;

    // Production Ad Units
    public static final String AD_UNIT_CHECK_IN = "ca-app-pub-1396109779371789/7595812194";
    public static final String AD_UNIT_SPIN = "ca-app-pub-1396109779371789/5731483027";
    public static final String AD_UNIT_MINING = "ca-app-pub-1396109779371789/9096627942";
    public static final String AD_UNIT_BOOST = "ca-app-pub-1396109779371789/1961329212";
    public static final String AD_UNIT_BOOST_TIER2 = "ca-app-pub-1396109779371789/5731483027";
    public static final String AD_UNIT_BOOST_TIER3 = "ca-app-pub-1396109779371789/9096627942";
    public static final String AD_UNIT_BOOST_TIER4 = "ca-app-pub-1396109779371789/7595812194";

    public static final String AD_UNIT_INTERSTITIAL = "ca-app-pub-1396109779371789/1569314991";
    public static final String AD_UNIT_APP_OPEN = "ca-app-pub-1396109779371789/4580141705";

    // Google official test ad unit IDs — automatically active when BuildConfig.DEBUG == true
    // These always return test ads and never trigger invalid traffic.
    private static final String TEST_AD_UNIT_APP_OPEN = "ca-app-pub-3940256099942544/3419835294";
    private static final String TEST_AD_UNIT_REWARDED = "ca-app-pub-3940256099942544/5224354917";
    private static final String TEST_AD_UNIT_NATIVE = "ca-app-pub-3940256099942544/2247696110";
    private static final String TEST_AD_UNIT_INTERSTITIAL = "ca-app-pub-3940256099942544/1033173712";

    /**
     * Returns the effective ad unit ID for a given production unit ID.
     * In debug builds, returns Google's official test ad unit ID to avoid invalid traffic.
     * In release builds, returns the production ID.
     */
    public static String getEffectiveAdUnitId(String productionId) {
        if (BuildConfig.DEBUG) {
            // Already a Google test unit (e.g. the retry path re-passes the mapped id):
            // keep it, otherwise it would fall through to the NATIVE test unit below.
            if (productionId != null && productionId.startsWith("ca-app-pub-3940256099942544/")) return productionId;
            if (AD_UNIT_APP_OPEN.equals(productionId)) return TEST_AD_UNIT_APP_OPEN;
            if (AD_UNIT_BOOST.equals(productionId) || AD_UNIT_MINING.equals(productionId)
                    || AD_UNIT_CHECK_IN.equals(productionId) || AD_UNIT_SPIN.equals(productionId)) {
                return TEST_AD_UNIT_REWARDED;
            }
            if (AD_UNIT_INTERSTITIAL.equals(productionId)) return TEST_AD_UNIT_INTERSTITIAL;
            return TEST_AD_UNIT_NATIVE;
        }
        return productionId;
    }

    // Exponential Backoff Retry Delays in ms: [5000, 15000, 45000] (Capped to Max 3 attempts)
    private static final long[] BACKOFF_DELAYS_MS = {5000L, 15000L, 45000L};
    private static final long AD_EXPIRY_TIME_MS = 50 * 60 * 1000L; // 50 minutes
    private static final long CLICK_DEBOUNCE_TIME_MS = 1500L;
    private static final long MIN_REWARDED_SHOW_INTERVAL_MS = 30 * 1000L; // 30s anti-rapid clicking

    // Preferences
    private static final String PREFS_NAME = "ad_manager_prefs";
    private static final String KEY_DAILY_REQUESTS = "daily_requests";
    private static final String KEY_LAST_DATE = "last_date";
    private static final String KEY_LAST_REWARDED_SHOW = "last_rewarded_show";
    private static final String KEY_LAST_INTERSTITIAL_SHOW = "last_interstitial_show";
    private static final String KEY_DAILY_INTERSTITIAL_COUNT = "daily_interstitial_count";

    // Ad Formats
    public enum AdFormat {
        REWARDED,
        REWARDED_INTERSTITIAL,
        APP_OPEN
    }

    // Format-level locks & cache states
    private final Map<AdFormat, Boolean> formatLoadingLocks = new ConcurrentHashMap<>();
    private final Map<AdFormat, Boolean> formatCachedLocks = new ConcurrentHashMap<>();

    // Ad Placement State Machine: IDLE | LOADING | READY | SHOWING | COOLDOWN
    public enum AdState {
        IDLE,
        LOADING,
        READY,
        SHOWING,
        COOLDOWN
    }

    private final Map<String, AdState> placementStates = new ConcurrentHashMap<>();
    private final Map<String, Long> cooldownUntilMs = new ConcurrentHashMap<>();

    public AdState getAdState(String placementKey) {
        AdState state = placementStates.getOrDefault(placementKey, AdState.IDLE);
        if (state == AdState.COOLDOWN) {
            Long until = cooldownUntilMs.get(placementKey);
            if (until == null || System.currentTimeMillis() >= until) {
                placementStates.put(placementKey, AdState.IDLE);
                return AdState.IDLE;
            }
        }
        return state;
    }

    public synchronized void setAdState(String placementKey, AdState newState) {
        AdState old = placementStates.getOrDefault(placementKey, AdState.IDLE);
        placementStates.put(placementKey, newState);
        Log.d(TAG_AUDIT, "AD_STATE_CHANGE: Placement=[" + placementKey + "] " + old + " -> " + newState);
    }

    public boolean isFormatLoading(AdFormat format) {
        return Boolean.TRUE.equals(formatLoadingLocks.get(format));
    }

    public boolean isFormatCached(AdFormat format) {
        return Boolean.TRUE.equals(formatCachedLocks.get(format));
    }

    public void setFormatLoading(AdFormat format, boolean loading) {
        formatLoadingLocks.put(format, loading);
    }

    public void setFormatCached(AdFormat format, boolean cached) {
        formatCachedLocks.put(format, cached);
    }

    // Cache collections
    private final Map<String, RewardedAd> rewardedCache = new ConcurrentHashMap<>();
    private final Map<String, Long> rewardedLoadTimes = new ConcurrentHashMap<>();
    private final Map<String, Boolean> rewardedLoadingStates = new ConcurrentHashMap<>();
    private final Map<String, Integer> rewardedRetryCounts = new ConcurrentHashMap<>();
    private final Map<String, Boolean> retryStoppedMap = new ConcurrentHashMap<>();

    // Interstitial cache
    private InterstitialAd cachedInterstitialAd = null;
    private long interstitialLoadTime = 0L;
    private boolean isInterstitialLoading = false;
    private int interstitialRetryCount = 0;
    private boolean isInterstitialRetryStopped = false;

    // Click tracking and frequency safeguards
    private final Map<String, Long> lastClickTimes = new ConcurrentHashMap<>();
    private final ConcurrentLinkedDeque<Long> recentAdShows = new ConcurrentLinkedDeque<>();
    private long lastRewardedShowTime = 0L;
    private long lastInterstitialShowTime = 0L;

    // Session tracking
    private long sessionStartTime = 0L;
    private int sessionAdImpressions = 0;
    private int sessionAdCompletions = 0;

    // Placements enum
    public enum RewardedPlacementType {
        DAILY_STREAK_CLAIM(AD_UNIT_CHECK_IN, "streakClaimAdUsed", 1, 0L),
        DAILY_STREAK_2X(AD_UNIT_CHECK_IN, "streakAdUsed", 1, 0L),
        MINING_BOOST(AD_UNIT_BOOST, "miningBoostUsed", 10, 30 * 1000L),
        LUCKY_SPIN(AD_UNIT_SPIN, "spinAds", 4, 15 * 60 * 1000L),
        QUICK_BOOST(AD_UNIT_BOOST, "boostAds", 5, 10 * 60 * 1000L),
        SESSION_START(AD_UNIT_MINING, "sessionStartAdUsed", 1, 0L),
        DAILY_FLIP(AD_UNIT_BOOST, "dailyFlipAdUsed", 4, 0L);

        public final String effectiveAdUnitId;
        public final String fieldKey;
        public final int defaultMaxDaily;
        public final long defaultCooldownMs;

        RewardedPlacementType(String effectiveAdUnitId, String fieldKey, int defaultMaxDaily, long defaultCooldownMs) {
            this.effectiveAdUnitId = effectiveAdUnitId;
            this.fieldKey = fieldKey;
            this.defaultMaxDaily = defaultMaxDaily;
            this.defaultCooldownMs = defaultCooldownMs;
        }
    }

    public enum InterstitialTransition {
        SPIN_RESULT,
        STREAK_CLAIM,
        PREDICTION_SUBMIT
    }

    public interface RewardedAdCallback {
        void onAdShowed();
        void onRewardEarned(RewardedPlacementType placement, double rewardAmount);
        void onAdDismissed();
        void onAdNotAvailable(String reason);
        default void onAdLoading() {}
    }

    public interface AdLoadCallback {
        void onAdLoaded();
        void onAdLoadFailed(String error);
    }

    public interface AdShowCallback {
        void onAdShowed();
        void onAdShowFailed(String error);
        void onAdDismissed();
        void onAdNotAvailable();
        void onUserEarnedReward(RewardItem rewardItem);
    }

    private AdManager() {}

    public static AdManager getInstance() {
        if (instance == null) {
            synchronized (AdManager.class) {
                if (instance == null) {
                    instance = new AdManager();
                }
            }
        }
        return instance;
    }

    // =========================================================================
    // SESSION & METRICS TRACKING
    // =========================================================================

    public void startSession() {
        sessionStartTime = System.currentTimeMillis();
        sessionAdImpressions = 0;
        sessionAdCompletions = 0;
        Log.d(TAG, "AdManager session started");
    }

    public boolean isSessionOptimalForAd() {
        return (System.currentTimeMillis() - sessionStartTime) >= 15000L;
    }

    public float getSessionCompletionRate() {
        if (sessionAdImpressions == 0) return 0f;
        return (float) sessionAdCompletions / sessionAdImpressions;
    }

    public boolean isRecentFullscreenAdShown(long thresholdMs) {
        long now = System.currentTimeMillis();
        return (now - lastRewardedShowTime < thresholdMs) || (now - lastInterstitialShowTime < thresholdMs);
    }

    // =========================================================================
    // REWARDED ADS IMPLEMENTATION
    // =========================================================================

    public boolean isPlacementEligibleForPreload(Context context, RewardedPlacementType placement) {
        if (!UmpConsentManager.canRequestAds(context)) {
            return false;
        }
        // Don't preload for a placement already used up today: the ad would sit unseen until it
        // expires (startup and post-watch preloads ignored the cap; AdMob show rate was 21%).
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        resetDailyCountersIfNeeded(prefs);
        if (prefs.getInt("count_" + placement.fieldKey, 0) >= placement.defaultMaxDaily) {
            return false;
        }
        // Only preload if within 60s of cooldown expiration or already ready
        long cooldownRemaining = getPlacementCooldownRemaining(context, placement);
        return cooldownRemaining <= 60000L;
    }

    public void smartPreloadRewardedAd(Context context, RewardedPlacementType placement) {
        if (context == null) return;
        if (!isPlacementEligibleForPreload(context, placement)) {
            Log.d(TAG, "Skipping preload for " + placement.name() + ": user not eligible under cap/cooldown");
            return;
        }
        loadRewardedAd(context, placement.effectiveAdUnitId, null);
    }

    public void loadRewardedAd(Context context, String adUnitId, AdLoadCallback callback) {
        if (context == null) return;
        // In debug builds, swap production IDs for Google's official test ad unit IDs
        final String effectiveAdUnitId = getEffectiveAdUnitId(adUnitId);
        final Context appContext = context.getApplicationContext();

        // Consent + environment check only. Do NOT use AdMobPolicyGuardian.canRequestOrShowAd()
        // here: it also consumes the shared 2s tap debounce, so a load that finished in <2s made
        // the follow-up show (same tap) fail with "Please wait a moment".
        if (!UmpConsentManager.canRequestAds(appContext)
                || (!BuildConfig.DEBUG && AdMobPolicyGuardian.isRunningOnSuspiciousEnvironment())) {
            Log.d(TAG_AUDIT, "AD_REQUEST_BLOCKED: Policy guardian or UMP consent check failed for unit: " + effectiveAdUnitId);
            if (callback != null) callback.onAdLoadFailed("Policy or consent check failed");
            return;
        }

        // Format-level lock: ensure no two rewarded ad requests are in flight concurrently
        if (isFormatLoading(AdFormat.REWARDED)) {
            Log.d(TAG_AUDIT, "AD_REQUEST_BLOCKED: Format [REWARDED] is already loading (format lock active).");
            if (callback != null) callback.onAdLoadFailed("Format REWARDED is already loading");
            return;
        }

        // Format-level cache check: if this unit is already cached and valid, do not request
        if (rewardedCache.containsKey(effectiveAdUnitId) && !isAdExpired(effectiveAdUnitId)) {
            setFormatCached(AdFormat.REWARDED, true);
            Log.d(TAG_AUDIT, "AD_REQUEST_BLOCKED: Unit [" + effectiveAdUnitId + "] is already cached and valid.");
            if (callback != null) callback.onAdLoaded();
            return;
        }

        // State Machine Check: must be IDLE to request
        AdState state = getAdState(effectiveAdUnitId);
        if (state == AdState.READY) {
            // Cache check above already failed, so READY is stale (ad expired/evicted, or shown
            // via a path that never resets state). Without this the unit could never load again.
            setAdState(effectiveAdUnitId, AdState.IDLE);
            state = AdState.IDLE;
        }
        if (state != AdState.IDLE) {
            Log.d(TAG_AUDIT, "AD_REQUEST_BLOCKED: Unit [" + effectiveAdUnitId + "] State is " + state + " (Must be IDLE to fire request)");
            if (state == AdState.READY && callback != null) {
                callback.onAdLoaded();
            }
            return;
        }

        // Retry cap check: if 3 retries exhausted, stop until user tap
        if (Boolean.TRUE.equals(retryStoppedMap.get(effectiveAdUnitId))) {
            Log.d(TAG_AUDIT, "AD_REQUEST_BLOCKED: Max 3 retries exhausted for unit: " + effectiveAdUnitId + ". Awaiting explicit user button tap.");
            if (callback != null) callback.onAdLoadFailed("Max retries reached. Tap button to retry.");
            return;
        }

        setFormatLoading(AdFormat.REWARDED, true);
        setAdState(effectiveAdUnitId, AdState.LOADING);
        rewardedLoadingStates.put(effectiveAdUnitId, true);
        final long loadStartTime = System.currentTimeMillis();
        AdRequest adRequest = new AdRequest.Builder().build();

        Log.d(TAG_AUDIT, "AD_REQUEST: Format=[REWARDED], Unit=[" + effectiveAdUnitId + "]");

        RewardedAd.load(appContext, effectiveAdUnitId, adRequest, new RewardedAdLoadCallback() {
            @Override
            public void onAdFailedToLoad(@NonNull LoadAdError loadAdError) {
                setFormatLoading(AdFormat.REWARDED, false);
                setFormatCached(AdFormat.REWARDED, false);
                rewardedLoadingStates.put(effectiveAdUnitId, false);
                int retries = rewardedRetryCounts.getOrDefault(effectiveAdUnitId, 0);

                Log.e(TAG_AUDIT, "AD_LOAD_FAILURE: Format=[REWARDED], Unit=[" + effectiveAdUnitId + "], Error=[" + loadAdError.getMessage() + "] (attempt " + (retries + 1) + ")");

                if (retries < BACKOFF_DELAYS_MS.length) {
                    long delay = BACKOFF_DELAYS_MS[retries];
                    rewardedRetryCounts.put(effectiveAdUnitId, retries + 1);
                    setAdState(effectiveAdUnitId, AdState.IDLE);
                    Log.d(TAG_AUDIT, "AD_RETRY_SCHEDULED: Format=[REWARDED], Unit=[" + effectiveAdUnitId + "] in " + (delay / 1000) + "s (Attempt " + (retries + 1) + "/3)");

                    new Handler(Looper.getMainLooper()).postDelayed(() -> {
                        loadRewardedAd(appContext, effectiveAdUnitId, callback);
                    }, delay);
                } else {
                    setAdState(effectiveAdUnitId, AdState.IDLE);
                    retryStoppedMap.put(effectiveAdUnitId, true);
                    Log.w(TAG_AUDIT, "AD_RETRY_STOPPED: Format=[REWARDED], Unit=[" + effectiveAdUnitId + "]: Max 3 retries reached. Stopped until explicit user button tap.");
                    rewardedRetryCounts.put(effectiveAdUnitId, 0);
                    if (callback != null) callback.onAdLoadFailed(loadAdError.getMessage());
                }
            }

            @Override
            public void onAdLoaded(@NonNull RewardedAd rewardedAd) {
                long latency = System.currentTimeMillis() - loadStartTime;
                setFormatLoading(AdFormat.REWARDED, false);
                setFormatCached(AdFormat.REWARDED, true);
                rewardedLoadingStates.put(effectiveAdUnitId, false);
                rewardedRetryCounts.put(effectiveAdUnitId, 0);
                retryStoppedMap.put(effectiveAdUnitId, false);
                rewardedCache.put(effectiveAdUnitId, rewardedAd);
                rewardedLoadTimes.put(effectiveAdUnitId, System.currentTimeMillis());
                setAdState(effectiveAdUnitId, AdState.READY);
                Log.d(TAG_AUDIT, "AD_LOAD_SUCCESS: Format=[REWARDED], Unit=[" + effectiveAdUnitId + "], Latency=[" + latency + "ms]");
                if (callback != null) callback.onAdLoaded();
            }
        });
    }

    public void showRewardedAd(Activity activity, RewardedPlacementType placement, RewardedAdCallback callback) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            if (callback != null) callback.onAdNotAvailable("Please try again in a moment.");
            return;
        }

        String effectiveAdUnitId = getEffectiveAdUnitId(placement.effectiveAdUnitId);

        // Explicit user action: reset retry stoppage for this placement
        retryStoppedMap.put(effectiveAdUnitId, false);
        rewardedRetryCounts.put(effectiveAdUnitId, 0);

        if (!UmpConsentManager.canRequestAds(activity)) {
            if (callback != null) callback.onAdNotAvailable("Ad is not ready yet. Please try again in a moment.");
            return;
        }

        // State Machine check: allow SESSION_START and DAILY_STREAK_CLAIM anytime, apply brief cooldown for other placements
        if (placement != RewardedPlacementType.SESSION_START
                && placement != RewardedPlacementType.DAILY_STREAK_CLAIM
                && (getAdState(effectiveAdUnitId) == AdState.COOLDOWN
                    || System.currentTimeMillis() < cooldownUntilMs.getOrDefault(effectiveAdUnitId, 0L))) {
            if (callback != null) callback.onAdNotAvailable("Please wait a few seconds before watching another ad.");
            return;
        }

        // No per-placement daily cap here: the features behind these ads (spin, flip, streak)
        // already enforce their own daily quotas server-side, counted only on a successful
        // claim. A second, ad-side cap only blocked ads (and revenue) without protecting anything.

        long cooldown = getPlacementCooldownRemaining(activity, placement);
        if (cooldown > 0) {
            long mins = (cooldown + 59999L) / 60000L;
            if (callback != null) callback.onAdNotAvailable("Available again in " + mins + " min.");
            return;
        }

        RewardedAd cached = rewardedCache.get(effectiveAdUnitId);

        if (cached == null || isAdExpired(effectiveAdUnitId)) {
            if (isFormatLoading(AdFormat.REWARDED)) {
                // A (pre)load is already in flight (e.g. MainActivity's startup preload).
                // loadRewardedAd would reject this tap with "already loading" and the user saw
                // "Ad is not ready"; instead wait for the in-flight load and re-check.
                if (callback != null) callback.onAdLoading();
                new Handler(Looper.getMainLooper()).postDelayed(
                        () -> showRewardedAd(activity, placement, callback), 500L);
                return;
            }
            rewardedCache.remove(effectiveAdUnitId);
            rewardedLoadTimes.remove(effectiveAdUnitId);
            setAdState(effectiveAdUnitId, AdState.IDLE);
            loadRewardedAd(activity, placement.effectiveAdUnitId, new AdLoadCallback() {
                @Override
                public void onAdLoaded() {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    showRewardedAd(activity, placement, callback);
                }

                @Override
                public void onAdLoadFailed(String error) {
                    Log.w(TAG, "Rewarded ad load failed for " + placement.name() + ": " + error);
                    if (callback != null) callback.onAdNotAvailable("Ad is not ready right now. Please try again shortly.");
                }
            });
            if (callback != null) callback.onAdLoading();
            return;
        }

        // Debounce clicks & Policy Guardian check
        if (!AdMobPolicyGuardian.canRequestOrShowAd(activity) || shouldDebounceClick(effectiveAdUnitId)) {
            if (callback != null) callback.onAdNotAvailable("Please wait a moment and try again.");
            return;
        }

        suppressAppOpenAds(activity, true);
        lastRewardedShowTime = System.currentTimeMillis();
        sessionAdImpressions++;
        setFormatCached(AdFormat.REWARDED, false);
        setAdState(effectiveAdUnitId, AdState.SHOWING);
        Log.d(TAG_AUDIT, "AD_SHOW: Format=[REWARDED], Placement=[" + placement.name() + "], Unit=[" + effectiveAdUnitId + "]");

        cached.setFullScreenContentCallback(new FullScreenContentCallback() {
            @Override
            public void onAdShowedFullScreenContent() {
                rewardedCache.remove(effectiveAdUnitId);
                rewardedLoadTimes.remove(effectiveAdUnitId);
                setFormatCached(AdFormat.REWARDED, false);
                Log.d(TAG_AUDIT, "AD_IMPRESSION: Format=[REWARDED], Placement=[" + placement.name() + "], Unit=[" + effectiveAdUnitId + "]");
                if (callback != null) callback.onAdShowed();
            }

            @Override
            public void onAdFailedToShowFullScreenContent(@NonNull AdError adError) {
                rewardedCache.remove(effectiveAdUnitId);
                rewardedLoadTimes.remove(effectiveAdUnitId);
                suppressAppOpenAds(activity, false);
                setFormatCached(AdFormat.REWARDED, false);
                setAdState(effectiveAdUnitId, AdState.IDLE);
                Log.e(TAG_AUDIT, "AD_SHOW_FAILED: Format=[REWARDED], Placement=[" + placement.name() + "], Error=[" + adError.getMessage() + "]");
                if (callback != null) callback.onAdNotAvailable("Ad is not ready right now. Please try again shortly.");
            }

            @Override
            public void onAdDismissedFullScreenContent() {
                suppressAppOpenAds(activity, false);
                setFormatCached(AdFormat.REWARDED, false);
                Log.d(TAG_AUDIT, "AD_DISMISSED: Format=[REWARDED], Placement=[" + placement.name() + "]");
                if (callback != null) callback.onAdDismissed();

                // Enforce 30-second cooldown between rewarded impressions
                cooldownUntilMs.put(effectiveAdUnitId, System.currentTimeMillis() + 30000L);
                // Leave SHOWING to IDLE first: loadRewardedAd requires IDLE, so preloading while
                // still SHOWING was always blocked and the next ad never got preloaded.
                // The 30s show cooldown is enforced from cooldownUntilMs in showRewardedAd, so the
                // unit's load state can go straight to IDLE -> LOADING -> READY here.
                setAdState(effectiveAdUnitId, AdState.IDLE);
                smartPreloadRewardedAd(activity, placement);
            }
        });

        AdRewardVerifier.prepare(cached); // server-side verification (adVerify.js)
        cached.show(activity, rewardItem -> {
            sessionAdCompletions++;
            // Ads never credit LYX from the device: each placement's perk is granted by its
            // own server call (recordBoostAd, claimSpin, claimFlip, streak ad bonus).
            double rewardLyx = 0.0;
            // Grant immediately (we're on the main thread). Previously the grant waited for the
            // Firestore adStats write to be acknowledged by the server, so onAdDismissed could
            // ran first and every caller treated the ad as skipped ("Watch the full ad...",
            // flip/spin rejected) before the late reward arrived - or never arrived if the
            // write stayed pending. The stats write stays fire-and-forget.
            recordRewardedAdRewardInFirestore(activity, placement, rewardLyx, null);
            if (callback != null) {
                callback.onRewardEarned(placement, rewardLyx);
            }
        });
    }

    // Backward-compatible overloaded showRewardedAd for existing legacy callers
    public void showRewardedAd(Activity activity, String effectiveAdUnitId, AdShowCallback callback) {
        showRewardedAd(activity, effectiveAdUnitId, callback, false);
    }

    public void showRewardedAd(Activity activity, String effectiveAdUnitId, AdShowCallback callback, boolean force) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            if (callback != null) callback.onAdNotAvailable();
            return;
        }

        if (!UmpConsentManager.canRequestAds(activity)) {
            if (callback != null) callback.onAdNotAvailable();
            return;
        }

        RewardedAd cached = rewardedCache.get(effectiveAdUnitId);
        if (cached == null || isAdExpired(effectiveAdUnitId)) {
            rewardedCache.remove(effectiveAdUnitId);
            rewardedLoadTimes.remove(effectiveAdUnitId);
            loadRewardedAd(activity, effectiveAdUnitId, null);
            if (callback != null) callback.onAdNotAvailable();
            return;
        }

        suppressAppOpenAds(activity, true);
        lastRewardedShowTime = System.currentTimeMillis();
        sessionAdImpressions++;

        cached.setFullScreenContentCallback(new FullScreenContentCallback() {
            @Override
            public void onAdShowedFullScreenContent() {
                rewardedCache.remove(effectiveAdUnitId);
                rewardedLoadTimes.remove(effectiveAdUnitId);
                if (callback != null) callback.onAdShowed();
            }

            @Override
            public void onAdFailedToShowFullScreenContent(@NonNull AdError adError) {
                rewardedCache.remove(effectiveAdUnitId);
                rewardedLoadTimes.remove(effectiveAdUnitId);
                suppressAppOpenAds(activity, false);
                if (callback != null) callback.onAdShowFailed(adError.getMessage());
            }

            @Override
            public void onAdDismissedFullScreenContent() {
                suppressAppOpenAds(activity, false);
                if (callback != null) callback.onAdDismissed();
            }
        });

        AdRewardVerifier.prepare(cached); // server-side verification (adVerify.js)
        cached.show(activity, rewardItem -> {
            sessionAdCompletions++;
            recordLegacyReward(activity, effectiveAdUnitId, rewardItem);
            if (callback != null) callback.onUserEarnedReward(rewardItem);
        });
    }

    // =========================================================================
    // INTERSTITIAL ADS IMPLEMENTATION
    // =========================================================================

    public void preloadInterstitialAd(Context context) {
        if (context == null || !UmpConsentManager.canRequestAds(context)) return;

        // Verify cap & cooldown eligibility before preloading
        if (getDailyInterstitialCount(context) >= RemoteAdConfigManager.getInstance().getMaxDailyInterstitial()) {
            Log.d(TAG_AUDIT, "AD_REQUEST_BLOCKED: Interstitial user reached daily cap (4/4)");
            return;
        }

        if (isFormatLoading(AdFormat.REWARDED_INTERSTITIAL) || isInterstitialLoading) {
            Log.d(TAG_AUDIT, "AD_REQUEST_BLOCKED: Format=[INTERSTITIAL] already loading (lock active).");
            return;
        }

        if (isFormatCached(AdFormat.REWARDED_INTERSTITIAL) || (cachedInterstitialAd != null && (System.currentTimeMillis() - interstitialLoadTime < AD_EXPIRY_TIME_MS))) {
            setFormatCached(AdFormat.REWARDED_INTERSTITIAL, true);
            Log.d(TAG_AUDIT, "AD_REQUEST_BLOCKED: Format=[INTERSTITIAL] already cached and valid.");
            return;
        }

        if (isInterstitialRetryStopped) {
            Log.d(TAG_AUDIT, "AD_REQUEST_BLOCKED: Interstitial max 2 retries exhausted. Awaiting explicit user action.");
            return;
        }

        isInterstitialLoading = true;
        setFormatLoading(AdFormat.REWARDED_INTERSTITIAL, true);
        AdRequest adRequest = new AdRequest.Builder().build();
        Log.d(TAG_AUDIT, "AD_REQUEST: Format=[INTERSTITIAL], Unit=[" + AD_UNIT_INTERSTITIAL + "]");

        InterstitialAd.load(context.getApplicationContext(), getEffectiveAdUnitId(AD_UNIT_INTERSTITIAL), adRequest, new InterstitialAdLoadCallback() {
            @Override
            public void onAdLoaded(@NonNull InterstitialAd interstitialAd) {
                cachedInterstitialAd = interstitialAd;
                interstitialLoadTime = System.currentTimeMillis();
                isInterstitialLoading = false;
                setFormatLoading(AdFormat.REWARDED_INTERSTITIAL, false);
                setFormatCached(AdFormat.REWARDED_INTERSTITIAL, true);
                interstitialRetryCount = 0;
                isInterstitialRetryStopped = false;
                Log.d(TAG_AUDIT, "AD_LOAD_SUCCESS: Format=[INTERSTITIAL], Unit=[" + AD_UNIT_INTERSTITIAL + "]");
            }

            @Override
            public void onAdFailedToLoad(@NonNull LoadAdError loadAdError) {
                isInterstitialLoading = false;
                setFormatLoading(AdFormat.REWARDED_INTERSTITIAL, false);
                setFormatCached(AdFormat.REWARDED_INTERSTITIAL, false);
                cachedInterstitialAd = null;
                Log.e(TAG_AUDIT, "AD_LOAD_FAILURE: Format=[INTERSTITIAL], Error=[" + loadAdError.getMessage() + "] (attempt " + (interstitialRetryCount + 1) + ")");

                if (interstitialRetryCount < BACKOFF_DELAYS_MS.length) {
                    long delay = BACKOFF_DELAYS_MS[interstitialRetryCount];
                    interstitialRetryCount++;
                    Log.d(TAG_AUDIT, "AD_RETRY_SCHEDULED: Format=[INTERSTITIAL] in " + (delay / 1000) + "s (Attempt " + interstitialRetryCount + "/3)");
                    new Handler(Looper.getMainLooper()).postDelayed(() -> preloadInterstitialAd(context), delay);
                } else {
                    isInterstitialRetryStopped = true;
                    Log.w(TAG_AUDIT, "AD_RETRY_STOPPED: Format=[INTERSTITIAL]: Max 3 retries reached. Stopped until explicit user action.");
                }
            }
        });
    }

    public void showInterstitialAd(Activity activity, InterstitialTransition transition, Runnable onDismissed) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            if (onDismissed != null) onDismissed.run();
            return;
        }

        // Explicit user action: reset retry counter
        isInterstitialRetryStopped = false;
        interstitialRetryCount = 0;

        if (!AdMobPolicyGuardian.canRequestOrShowAd(activity)) {
            Log.d(TAG, "Interstitial suppressed: Policy guardian or UMP consent check failed");
            if (onDismissed != null) onDismissed.run();
            return;
        }

        // Daily cap enforcement (max 4/day)
        int maxDaily = (int) RemoteAdConfigManager.getInstance().getMaxDailyInterstitial();
        if (getDailyInterstitialCount(activity) >= maxDaily) {
            Log.d(TAG, "Interstitial suppressed: Daily cap reached (" + maxDaily + "/" + maxDaily + ")");
            if (onDismissed != null) onDismissed.run();
            return;
        }

        // Minimum cooldown enforcement (3 minutes)
        long cooldownMs = RemoteAdConfigManager.getInstance().getInterstitialCooldownSec() * 1000L;
        long now = System.currentTimeMillis();
        if (now - lastInterstitialShowTime < cooldownMs) {
            Log.d(TAG, "Interstitial suppressed: Minimum cooldown not met (" + (now - lastInterstitialShowTime) / 1000 + "s < " + (cooldownMs / 1000) + "s)");
            if (onDismissed != null) onDismissed.run();
            return;
        }

        // AdMob Policy Guard: NEVER show immediately before or after a rewarded ad (minimum 5-minute guard)
        if (now - lastRewardedShowTime < 5 * 60 * 1000L) {
            Log.d(TAG, "Interstitial suppressed: Rewarded ad was shown within last 5 minutes");
            if (onDismissed != null) onDismissed.run();
            return;
        }

        if (cachedInterstitialAd == null || (now - interstitialLoadTime > AD_EXPIRY_TIME_MS)) {
            cachedInterstitialAd = null;
            setFormatCached(AdFormat.REWARDED_INTERSTITIAL, false);
            preloadInterstitialAd(activity);
            if (onDismissed != null) onDismissed.run();
            return;
        }

        suppressAppOpenAds(activity, true);
        lastInterstitialShowTime = now;
        recordInterstitialShown(activity);
        setFormatCached(AdFormat.REWARDED_INTERSTITIAL, false);
        Log.d(TAG_AUDIT, "AD_SHOW: Format=[INTERSTITIAL], Transition=[" + transition.name() + "]");

        cachedInterstitialAd.setFullScreenContentCallback(new FullScreenContentCallback() {
            @Override
            public void onAdShowedFullScreenContent() {
                cachedInterstitialAd = null;
                setFormatCached(AdFormat.REWARDED_INTERSTITIAL, false);
                Log.d(TAG_AUDIT, "AD_IMPRESSION: Format=[INTERSTITIAL], Transition=[" + transition.name() + "]");
            }

            @Override
            public void onAdFailedToShowFullScreenContent(@NonNull AdError adError) {
                cachedInterstitialAd = null;
                suppressAppOpenAds(activity, false);
                setFormatCached(AdFormat.REWARDED_INTERSTITIAL, false);
                Log.e(TAG_AUDIT, "AD_SHOW_FAILED: Format=[INTERSTITIAL], Transition=[" + transition.name() + "]: " + adError.getMessage());
                if (onDismissed != null) onDismissed.run();
            }

            @Override
            public void onAdDismissedFullScreenContent() {
                cachedInterstitialAd = null;
                suppressAppOpenAds(activity, false);
                setFormatCached(AdFormat.REWARDED_INTERSTITIAL, false);
                Log.d(TAG_AUDIT, "AD_DISMISSED: Format=[INTERSTITIAL], Transition=[" + transition.name() + "]");
                if (onDismissed != null) onDismissed.run();
            }
        });

        cachedInterstitialAd.show(activity);
    }

    // =========================================================================
    // SPARK-FRIENDLY SINGLE-WRITE FIRESTORE TRACKING
    // =========================================================================

    public void recordRewardedAdRewardInFirestore(Context context, RewardedPlacementType placement, double lyxReward, Runnable onComplete) {
        recordLocalRewardedAdWatched(context, placement);

        FirebaseUser currentUser = FirebaseAuth.getInstance().getCurrentUser();
        if (currentUser == null) {
            if (onComplete != null) onComplete.run();
            return;
        }

        String uid = currentUser.getUid();
        String todayUtc = getTodayUtcDate();

        try {
            FirebaseFirestore db = FirebaseFirestore.getInstance();
            DocumentReference userDoc = db.collection("users").document(uid);

            // Balance lives in Realtime Database only (see totalcoins update below).
            // Firestore never stores balance — don't mirror it here.
            Map<String, Object> updates = new HashMap<>();
            updates.put("adStats.date", todayUtc);
            updates.put("adStats.rewardedTotal", FieldValue.increment(1));
            updates.put("adStats.lastRewardedAt", System.currentTimeMillis());

            if (placement == RewardedPlacementType.DAILY_STREAK_2X
                    || placement == RewardedPlacementType.DAILY_STREAK_CLAIM) {
                updates.put("adStats.streakAdUsed", true);
            } else if (placement == RewardedPlacementType.MINING_BOOST) {
                updates.put("adStats.miningBoostUsed", true);
            } else if (placement == RewardedPlacementType.LUCKY_SPIN) {
                updates.put("adStats.spinAds", FieldValue.increment(1));
            } else if (placement == RewardedPlacementType.QUICK_BOOST) {
                updates.put("adStats.boostAds", FieldValue.increment(1));
            } else if (placement == RewardedPlacementType.DAILY_FLIP) {
                updates.put("adStats.dailyFlipAdUsed", FieldValue.increment(1));
            }

            // Single update write to preserve Spark limits
            userDoc.update(updates).addOnFailureListener(e -> {
                // If fields or document were missing, fallback to merge
                userDoc.set(updates, SetOptions.merge());
            }).addOnCompleteListener(task -> {
                if (onComplete != null) {
                    new Handler(Looper.getMainLooper()).post(onComplete);
                }
            });

        } catch (Exception e) {
            Log.e(TAG, "Error performing single-write adStats update: " + e.getMessage(), e);
            if (onComplete != null) onComplete.run();
        }
    }

    private void recordLegacyReward(Context context, String effectiveAdUnitId, RewardItem rewardItem) {
        RewardedPlacementType placement = RewardedPlacementType.QUICK_BOOST;
        if (AD_UNIT_CHECK_IN.equals(effectiveAdUnitId)) placement = RewardedPlacementType.DAILY_STREAK_2X;
        else if (AD_UNIT_MINING.equals(effectiveAdUnitId)) placement = RewardedPlacementType.MINING_BOOST;
        else if (AD_UNIT_SPIN.equals(effectiveAdUnitId)) placement = RewardedPlacementType.LUCKY_SPIN;

        // Stats only, no direct LYX: the only caller (LoginCalendarActivity check-in) grants its
        // own reward in performClaim(). Crediting rewardItem.getAmount() here too paid an extra,
        // AdMob-console-defined amount on top of every check-in - and matches the main
        // showRewardedAd path, where only QUICK_BOOST pays balance directly.
        recordRewardedAdRewardInFirestore(context, placement, 0.0, null);
    }

    // =========================================================================
    // LOCAL COOLDOWN & FREQUENCY HELPERS
    // =========================================================================

    public int getPlacementDailyCount(Context context, RewardedPlacementType placement) {
        if (context == null) return 0;
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        resetDailyCountersIfNeeded(prefs);
        return prefs.getInt("count_" + placement.fieldKey, 0);
    }

    public int getPlacementMaxDaily(RewardedPlacementType placement) {
        RemoteAdConfigManager cfg = RemoteAdConfigManager.getInstance();
        if (placement == RewardedPlacementType.DAILY_STREAK_2X
                || placement == RewardedPlacementType.DAILY_STREAK_CLAIM) return 1;
        if (placement == RewardedPlacementType.MINING_BOOST) return 10;
        if (placement == RewardedPlacementType.LUCKY_SPIN) return (int) cfg.getMaxDailySpins();
        if (placement == RewardedPlacementType.QUICK_BOOST) return (int) cfg.getMaxDailyBoosts();
        return placement.defaultMaxDaily;
    }

    public long getPlacementCooldownRemaining(Context context, RewardedPlacementType placement) {
        if (context == null) return 0L;
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        long lastWatched = prefs.getLong("last_" + placement.fieldKey, 0L);

        long cooldownDuration = placement.defaultCooldownMs;
        RemoteAdConfigManager cfg = RemoteAdConfigManager.getInstance();
        if (placement == RewardedPlacementType.LUCKY_SPIN) {
            // DailySpinManager enforces the real spin cooldown from the last spin that actually
            // committed. Counting it here from the ad instead locked users out after a watched
            // ad whose spin claim failed.
            return 0L;
        } else if (placement == RewardedPlacementType.QUICK_BOOST) {
            cooldownDuration = cfg.getRewardedCooldownSec() * 1000L;
        }

        long elapsed = System.currentTimeMillis() - lastWatched;
        return Math.max(0L, cooldownDuration - elapsed);
    }

    public int getDailyRewardedTotal(Context context) {
        if (context == null) return 0;
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        resetDailyCountersIfNeeded(prefs);
        return prefs.getInt("rewardedTotal", 0);
    }

    private void recordLocalRewardedAdWatched(Context context, RewardedPlacementType placement) {
        if (context == null) return;
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        resetDailyCountersIfNeeded(prefs);

        int total = prefs.getInt("rewardedTotal", 0);
        int placementCount = prefs.getInt("count_" + placement.fieldKey, 0);

        prefs.edit()
                .putInt("rewardedTotal", total + 1)
                .putInt("count_" + placement.fieldKey, placementCount + 1)
                .putLong("last_" + placement.fieldKey, System.currentTimeMillis())
                .putLong(KEY_LAST_REWARDED_SHOW, System.currentTimeMillis())
                .apply();
    }

    public int getDailyInterstitialCount(Context context) {
        if (context == null) return 0;
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        resetDailyCountersIfNeeded(prefs);
        return prefs.getInt(KEY_DAILY_INTERSTITIAL_COUNT, 0);
    }

    private void recordInterstitialShown(Context context) {
        if (context == null) return;
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        resetDailyCountersIfNeeded(prefs);
        int count = prefs.getInt(KEY_DAILY_INTERSTITIAL_COUNT, 0);
        prefs.edit()
                .putInt(KEY_DAILY_INTERSTITIAL_COUNT, count + 1)
                .putLong(KEY_LAST_INTERSTITIAL_SHOW, System.currentTimeMillis())
                .apply();
    }

    private void resetDailyCountersIfNeeded(SharedPreferences prefs) {
        String today = getTodayUtcDate();
        String savedDate = prefs.getString(KEY_LAST_DATE, "");
        if (!today.equals(savedDate)) {
            SharedPreferences.Editor editor = prefs.edit();
            editor.putString(KEY_LAST_DATE, today);
            editor.putInt("rewardedTotal", 0);
            editor.putInt(KEY_DAILY_INTERSTITIAL_COUNT, 0);
            for (RewardedPlacementType p : RewardedPlacementType.values()) {
                editor.putInt("count_" + p.fieldKey, 0);
            }
            editor.apply();
        }
    }

    private String getTodayUtcDate() {
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        sdf.setTimeZone(TimeZone.getTimeZone("UTC"));
        return sdf.format(new Date());
    }

    private void suppressAppOpenAds(Activity activity, boolean suppress) {
        try {
            AppOpenAdManager.setSuppressIfActive(suppress);
        } catch (Exception ignored) {}
    }

    // =========================================================================
    // LEGACY COMPATIBILITY METHODS
    // =========================================================================

    public boolean isAdReady(String effectiveAdUnitId) {
        RewardedAd ad = rewardedCache.get(effectiveAdUnitId);
        Long loadTime = rewardedLoadTimes.get(effectiveAdUnitId);
        if (ad == null || loadTime == null) return false;
        return (System.currentTimeMillis() - loadTime) < AD_EXPIRY_TIME_MS;
    }

    public boolean isAdExpired(String effectiveAdUnitId) {
        Long loadTime = rewardedLoadTimes.get(effectiveAdUnitId);
        if (loadTime == null) return true;
        return (System.currentTimeMillis() - loadTime) >= AD_EXPIRY_TIME_MS;
    }

    public boolean shouldDebounceClick(String effectiveAdUnitId) {
        long now = System.currentTimeMillis();
        Long lastClick = lastClickTimes.get(effectiveAdUnitId);
        if (lastClick != null && (now - lastClick) < CLICK_DEBOUNCE_TIME_MS) {
            return true;
        }
        lastClickTimes.put(effectiveAdUnitId, now);
        return false;
    }

    public boolean canShowAd(String effectiveAdUnitId) {
        long now = System.currentTimeMillis();
        return (now - lastRewardedShowTime) >= MIN_REWARDED_SHOW_INTERVAL_MS;
    }

    public long getTimeUntilNextAd(String effectiveAdUnitId) {
        long elapsed = System.currentTimeMillis() - lastRewardedShowTime;
        return Math.max(0L, MIN_REWARDED_SHOW_INTERVAL_MS - elapsed);
    }

    public boolean isLoading(String effectiveAdUnitId) {
        return Boolean.TRUE.equals(rewardedLoadingStates.get(effectiveAdUnitId));
    }

    public void preloadAd(Context context, String effectiveAdUnitId) {
        smartPreloadAd(context, effectiveAdUnitId);
    }

    public void smartPreloadAd(Context context, String effectiveAdUnitId) {
        loadRewardedAd(context, effectiveAdUnitId, null);
    }

    public void recordFeatureUsage(Context context, String effectiveAdUnitId) {
        Log.d(TAG, "Feature usage recorded for: " + effectiveAdUnitId);
    }

    public void cleanupExpiredAds() {
        for (Map.Entry<String, Long> entry : rewardedLoadTimes.entrySet()) {
            if (System.currentTimeMillis() - entry.getValue() >= AD_EXPIRY_TIME_MS) {
                rewardedCache.remove(entry.getKey());
                rewardedLoadTimes.remove(entry.getKey());
            }
        }
    }

    public void clearCache() {
        rewardedCache.clear();
        rewardedLoadTimes.clear();
        rewardedLoadingStates.clear();
        rewardedRetryCounts.clear();
        cachedInterstitialAd = null;
    }

    public void forceReloadAd(Context context, String effectiveAdUnitId, AdLoadCallback callback) {
        rewardedCache.remove(effectiveAdUnitId);
        rewardedLoadTimes.remove(effectiveAdUnitId);
        loadRewardedAd(context, effectiveAdUnitId, callback);
    }

    public AdStats getAdStats(Context context) {
        int ready = 0;
        for (String key : rewardedCache.keySet()) {
            if (isAdReady(key)) ready++;
        }
        return new AdStats(getDailyRewardedTotal(context), 10, ready, 0, 0);
    }

    public static class AdStats {
        public final int dailyRequests;
        public final int maxDailyRequests;
        public final int readyAds;
        public final int loadingAds;
        public final int expiredAds;

        public AdStats(int dailyRequests, int maxDailyRequests, int readyAds, int loadingAds, int expiredAds) {
            this.dailyRequests = dailyRequests;
            this.maxDailyRequests = maxDailyRequests;
            this.readyAds = readyAds;
            this.loadingAds = loadingAds;
            this.expiredAds = expiredAds;
        }
    }
}
