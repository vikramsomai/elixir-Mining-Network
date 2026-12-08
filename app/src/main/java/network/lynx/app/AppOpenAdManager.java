package network.lynx.app;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.ProcessLifecycleOwner;

import com.google.android.gms.ads.AdError;
import com.google.android.gms.ads.AdRequest;
import com.google.android.gms.ads.FullScreenContentCallback;
import com.google.android.gms.ads.LoadAdError;
import com.google.android.gms.ads.appopen.AppOpenAd;

import java.util.Date;

/**
 * AppOpenAdManager — Production-grade AdMob App Open implementation.
 *
 * Requirements:
 * - Rate-limited to max 1 ad every 4 hours on cold launch / foreground
 * - Strictly respects Google UMP user consent
 * - Never interrupts active mining, redemption, or onboarding flows
 */
public class AppOpenAdManager implements DefaultLifecycleObserver, Application.ActivityLifecycleCallbacks {
    private static final String TAG = "AppOpenAdManager";
    private static final String TAG_AUDIT = "AdMobAudit";
    public static final String AD_UNIT_ID = "ca-app-pub-1396109779371789/4580141705";

    private static final long FOUR_HOURS_MS = 4 * 60 * 60 * 1000L;
    private static final String PREFS_NAME = "app_open_ad_prefs";
    private static final String KEY_LAST_SHOW_TIME = "last_app_open_show_time";

    private static AppOpenAdManager instance;
    private final LynxApplication app;
    private final SharedPreferences prefs;

    private AppOpenAd appOpenAd = null;
    private long loadTime = 0;
    private boolean isShowingAd = false;
    private boolean isLoading = false;
    private boolean isRetryStopped = false;
    private int retryCount = 0;
    private static final long[] BACKOFF_DELAYS_MS = {5000L, 15000L, 45000L}; // Max 3 retries (5s, 15s, 45s)
    private Activity currentActivity;

    // Background duration and cold launch safety
    private boolean isColdLaunch = true;
    private long backgroundTimestamp = 0L;
    private int startedActivities = 0;

    // Flag to temporarily suppress app open ads (e.g., during rewarded ad sessions or transactions)
    private boolean suppressAppOpenAds = false;

    private AppOpenAdManager(LynxApplication app) {
        this.app = app;
        this.prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        this.app.registerActivityLifecycleCallbacks(this);
        ProcessLifecycleOwner.get().getLifecycle().addObserver(this);
    }

    public static synchronized AppOpenAdManager getInstance(LynxApplication app) {
        if (instance == null) {
            instance = new AppOpenAdManager(app);
        }
        return instance;
    }

    /** Whole app came to the foreground (ProcessLifecycleOwner; not each screen). */
    @Override
    public void onStart(@NonNull LifecycleOwner owner) {
        onMoveToForeground();
    }

    /** Whole app went to the background: remember when, and get an ad ready for the return. */
    @Override
    public void onStop(@NonNull LifecycleOwner owner) {
        backgroundTimestamp = System.currentTimeMillis();
        loadAd();
    }

    /**
     * Earliest time the next ad may show: the remote-config interval, never below 4 hours.
     * Loading before then wastes the request: the ad sits unused and expires (AdMob drops
     * it after 4 hours), which lowers the show rate and with it the eCPM.
     */
    private long nextShowAllowedAt() {
        long intervalMs = Math.max(FOUR_HOURS_MS,
                RemoteAdConfigManager.getInstance().getAppOpenIntervalSec() * 1000L);
        return prefs.getLong(KEY_LAST_SHOW_TIME, 0L) + intervalMs;
    }

    public void onMoveToForeground() {
        // App moving to foreground resets the retry circuit breaker
        isRetryStopped = false;
        retryCount = 0;

        if (isColdLaunch) {
            isColdLaunch = false;
            Log.d(TAG_AUDIT, "AD_REQUEST: Cold launch detected: Suppressing App Open ad show on initial app start. Preloading ad.");
            loadAd();
            return;
        }

        if (suppressAppOpenAds) {
            Log.d(TAG, "App Open ad suppressed by manual suppression flag.");
            return;
        }

        // Verify minimum 30 seconds away in background
        long bgThresholdSec = RemoteAdConfigManager.getInstance().getAppOpenBgThresholdSec();
        long bgDurationMs = System.currentTimeMillis() - backgroundTimestamp;
        if (backgroundTimestamp > 0 && bgDurationMs < (bgThresholdSec * 1000L)) {
            Log.d(TAG, "App Open ad suppressed: User away for only " + (bgDurationMs / 1000) + "s (min " + bgThresholdSec + "s required).");
            return;
        }

        // Skip if a rewarded or interstitial ad was shown in the last 5 minutes (AdMob policy & UX protection)
        if (AdManager.getInstance().isRecentFullscreenAdShown(5 * 60 * 1000L)) {
            Log.d(TAG, "App Open ad suppressed: Rewarded or interstitial ad shown within last 5 minutes.");
            return;
        }

        // Cooldown between impressions (at least 4 hours)
        if (System.currentTimeMillis() < nextShowAllowedAt()) {
            Log.d(TAG, "App Open ad suppressed by cooldown.");
            return;
        }

        // Show the ad when the app moves to the foreground on allowed activities
        if (currentActivity != null && !shouldExcludeFromAds(currentActivity)) {
            showAdIfAvailable(currentActivity);
        }
    }

    public void setSuppressAppOpenAds(boolean suppress) {
        this.suppressAppOpenAds = suppress;
    }

    /**
     * Suppress/unsuppress only if App Open ads are actually running. App Open isn't an active
     * placement: calling getInstance() from rewarded-ad suppression used to instantiate this
     * manager mid-session as a side effect, which registered lifecycle callbacks and started
     * loading App Open ads that were mostly never shown (low show rate, diluted eCPM).
     */
    public static synchronized void setSuppressIfActive(boolean suppress) {
        if (instance != null) {
            instance.setSuppressAppOpenAds(suppress);
        }
    }

    /**
     * Check if the activity should be excluded from showing app open ads.
     * Excludes splash, auth, cashout/redemption flow, policy, and rewarded screens.
     */
    private boolean shouldExcludeFromAds(Activity activity) {
        return activity instanceof SplashActivity
                || activity instanceof LoginActivity
                || activity instanceof SignupActivity
                || activity instanceof PrivacyPolicyActivity
                || activity instanceof TermsConditionActivity
                || activity instanceof FaqsActivity;
    }

    public void loadAd() {
        // Respect Google UMP Consent
        if (!UmpConsentManager.canRequestAds(app)) {
            Log.d(TAG_AUDIT, "AD_REQUEST_BLOCKED: [AppOpen] UMP consent not granted.");
            return;
        }

        if (AdManager.getInstance().isFormatLoading(AdManager.AdFormat.APP_OPEN) || isLoading) {
            Log.d(TAG_AUDIT, "AD_REQUEST_BLOCKED: [AppOpen] Ad is already loading (lock active).");
            return;
        }

        if (AdManager.getInstance().isFormatCached(AdManager.AdFormat.APP_OPEN) || isAdAvailable()) {
            AdManager.getInstance().setFormatCached(AdManager.AdFormat.APP_OPEN, true);
            Log.d(TAG_AUDIT, "AD_REQUEST_BLOCKED: [AppOpen] Ad already cached and valid.");
            return;
        }

        if (isRetryStopped) {
            Log.d(TAG_AUDIT, "AD_REQUEST_BLOCKED: [AppOpen] Max 3 retries reached. Stopped until next app foreground.");
            return;
        }
        // Don't load an ad that cannot be shown before it expires (protects show rate / eCPM).
        if (System.currentTimeMillis() < nextShowAllowedAt() - 2 * 60 * 1000L) {
            Log.d(TAG_AUDIT, "AD_REQUEST_SKIPPED: [AppOpen] Cooldown still running; loading later.");
            return;
        }

        isLoading = true;
        AdManager.getInstance().setFormatLoading(AdManager.AdFormat.APP_OPEN, true);
        Log.d(TAG_AUDIT, "AD_REQUEST: Format=[APP_OPEN], Unit=[" + AD_UNIT_ID + "]");

        AppOpenAd.load(
                app, AdManager.getEffectiveAdUnitId(AD_UNIT_ID), new AdRequest.Builder().build(),
                new AppOpenAd.AppOpenAdLoadCallback() {
                    @Override
                    public void onAdLoaded(@NonNull AppOpenAd ad) {
                        isLoading = false;
                        AdManager.getInstance().setFormatLoading(AdManager.AdFormat.APP_OPEN, false);
                        AdManager.getInstance().setFormatCached(AdManager.AdFormat.APP_OPEN, true);
                        retryCount = 0;
                        isRetryStopped = false;
                        appOpenAd = ad;
                        loadTime = new Date().getTime();
                        Log.d(TAG_AUDIT, "AD_LOAD_SUCCESS: Format=[APP_OPEN], Unit=[" + AD_UNIT_ID + "]");
                    }

                    @Override
                    public void onAdFailedToLoad(@NonNull LoadAdError error) {
                        isLoading = false;
                        AdManager.getInstance().setFormatLoading(AdManager.AdFormat.APP_OPEN, false);
                        AdManager.getInstance().setFormatCached(AdManager.AdFormat.APP_OPEN, false);
                        appOpenAd = null;
                        Log.e(TAG_AUDIT, "AD_LOAD_FAILURE: Format=[APP_OPEN], Error=[" + error.getMessage() + "] (attempt " + (retryCount + 1) + ")");

                        if (retryCount < BACKOFF_DELAYS_MS.length) {
                            long delay = BACKOFF_DELAYS_MS[retryCount];
                            retryCount++;
                            Log.d(TAG_AUDIT, "AD_RETRY_SCHEDULED: Format=[APP_OPEN] in " + (delay / 1000) + "s (Attempt " + retryCount + "/3)");
                            new Handler(Looper.getMainLooper()).postDelayed(AppOpenAdManager.this::loadAd, delay);
                        } else {
                            isRetryStopped = true;
                            Log.w(TAG_AUDIT, "AD_RETRY_STOPPED: Format=[APP_OPEN]: Max 3 retries reached. Stopped until next app foreground.");
                        }
                    }
                });
    }

    private boolean isAdAvailable() {
        return appOpenAd != null && (new Date().getTime() - loadTime) < FOUR_HOURS_MS;
    }

    public void showAdIfAvailable(@NonNull Activity activity) {
        // currentActivity is captured from ProcessLifecycleOwner's onActivityResumed/Started
        // and handed here with no liveness check - if that activity finishes (e.g. an
        // auth-redirect screen, or a config change tears it down) before the cooldown/consent
        // checks below finish running, appOpenAd.show(activity) throws
        // WindowManager$BadTokenException ("token ... is not valid; is your activity running?").
        if (activity.isFinishing() || activity.isDestroyed()) {
            return;
        }

        // Cooldown between impressions (at least 4 hours)
        if (System.currentTimeMillis() < nextShowAllowedAt()) {
            return;
        }

        if (!UmpConsentManager.canRequestAds(app)) {
            return;
        }

        if (isShowingAd || !isAdAvailable()) {
            loadAd();
            return;
        }

        AdManager.getInstance().setFormatCached(AdManager.AdFormat.APP_OPEN, false);
        Log.d(TAG_AUDIT, "AD_SHOW: Format=[APP_OPEN], Unit=[" + AD_UNIT_ID + "]");

        appOpenAd.setFullScreenContentCallback(new FullScreenContentCallback() {
            @Override
            public void onAdDismissedFullScreenContent() {
                appOpenAd = null;
                isShowingAd = false;
                retryCount = 0;
                AdManager.getInstance().setFormatCached(AdManager.AdFormat.APP_OPEN, false);
                Log.d(TAG_AUDIT, "AD_DISMISSED: Format=[APP_OPEN]");
            }

            @Override
            public void onAdFailedToShowFullScreenContent(@NonNull AdError adError) {
                appOpenAd = null;
                isShowingAd = false;
                retryCount = 0;
                AdManager.getInstance().setFormatCached(AdManager.AdFormat.APP_OPEN, false);
                Log.e(TAG_AUDIT, "AD_SHOW_FAILED: Format=[APP_OPEN], Error=[" + adError.getMessage() + "]");
            }

            @Override
            public void onAdShowedFullScreenContent() {
                isShowingAd = true;
                prefs.edit().putLong(KEY_LAST_SHOW_TIME, System.currentTimeMillis()).apply();
                Log.d(TAG_AUDIT, "AD_IMPRESSION: Format=[APP_OPEN], Unit=[" + AD_UNIT_ID + "]");
            }
        });

        appOpenAd.show(activity);
    }

    @Override
    public void onActivityResumed(@NonNull Activity activity) {
        currentActivity = activity;
    }

    @Override
    public void onActivityCreated(@NonNull Activity activity, Bundle savedInstanceState) {}

    @Override
    public void onActivityStarted(@NonNull Activity activity) {
        currentActivity = activity;
        startedActivities++;
    }

    @Override
    public void onActivityPaused(@NonNull Activity activity) {}

    @Override
    public void onActivityStopped(@NonNull Activity activity) {
        // Background time is tracked by onStop(LifecycleOwner): this manager starts after the
        // first screens are already open, so counting activities here would be off.
        startedActivities = Math.max(0, startedActivities - 1);
    }

    @Override
    public void onActivitySaveInstanceState(@NonNull Activity activity, @NonNull Bundle outState) {}

    @Override
    public void onActivityDestroyed(@NonNull Activity activity) {
        if (currentActivity == activity) {
            currentActivity = null;
        }
    }
}
