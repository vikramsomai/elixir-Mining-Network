package network.lynx.app;

import android.app.Application;
import android.app.Activity;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.os.Bundle;
import android.os.StrictMode;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.gms.ads.MobileAds;
import com.google.android.gms.ads.initialization.AdapterStatus;
import com.google.firebase.appcheck.FirebaseAppCheck;
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory;
import com.google.firebase.appcheck.playintegrity.PlayIntegrityAppCheckProviderFactory;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.crashlytics.FirebaseCrashlytics;
import com.google.firebase.database.FirebaseDatabase;
import com.makeopinion.cpxresearchlib.CPXResearch;
import com.makeopinion.cpxresearchlib.models.CPXConfiguration;
import com.makeopinion.cpxresearchlib.models.CPXConfigurationBuilder;
import com.makeopinion.cpxresearchlib.models.CPXStyleConfiguration;
import com.makeopinion.cpxresearchlib.models.SurveyPosition;

import android.os.Handler;
import android.os.Looper;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public class LynxApplication extends Application {
    private static final String TAG = "LynxApplication";
    private static Context appContext;

    public static Context getAppContext() {
        return appContext;
    }

    public volatile UserActivityTracker activityTracker;
    private final AtomicBoolean adsBootstrapped = new AtomicBoolean(false);
    // Dedicated background thread to keep the heavyweight MobileAds.initialize() off the
    // main UI thread (a known cause of cold-start jank / ANRs in release 4.2 (23)).
    private final ExecutorService adInitExecutor = Executors.newSingleThreadExecutor();
    // Background thread for cold-start warm-up (prefs/Firebase singletons) and worker scheduling.
    private final ExecutorService startupExecutor = Executors.newSingleThreadExecutor();
    private AdManager adManager;
    private AdManagerPro adManagerPro;  // NEW: Production-grade ad manager
    private NativeAdManager nativeAdManager;  // Native ads for higher CPM
    private InterstitialAdManager interstitialAdManager;  // Interstitial ads
    private AdRevenueOptimizer adRevenueOptimizer;  // Revenue optimization
    private NetworkUtils networkUtils;
    private volatile SessionManager sessionManager;
    private volatile AnalyticsManager analyticsManager;

    // CPX Research survey SDK (initialized once a FirebaseUser is signed in).
    private static final String CPX_APP_ID = "38124";
    private CPXResearch cpxResearch;
    private String cpxInitializedUid;
    private FirebaseAuth.AuthStateListener cpxAuthListener;
    private FirebaseAuth.AuthStateListener crashlyticsAuthListener;

    public CPXResearch getCpxResearch() {
        return cpxResearch;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        appContext = this;
        Log.d(TAG, "=== App Started - LynxApplication onCreate() ===");

        // STEP 0: In debug builds only, surface main-thread disk/network stalls via
        // logcat so ANR-prone code paths are caught during testing. NOTE: do NOT use
        // detectAll() here — its incorrect-context/visual-service check fires on EVERY
        // frame (AdMob native-ad views use the application context) and the penaltyLog
        // stack-trace build on the main thread is itself a major jank source.
        if (BuildConfig.DEBUG) {
            StrictMode.setThreadPolicy(new StrictMode.ThreadPolicy.Builder()
                    .detectDiskReads()
                    .detectDiskWrites()
                    .detectNetwork()
                    .penaltyLog()
                    .build());
            StrictMode.setVmPolicy(new StrictMode.VmPolicy.Builder()
                    .detectLeakedSqlLiteObjects()
                    .detectLeakedClosableObjects()
                    .penaltyLog()
                    .build());
        }

        // STEP 1: Initialize Error Handler FIRST (catches all crashes)
        ErrorHandler.initialize(this);
        Log.d(TAG, "✅ ErrorHandler initialized");

        // STEP 1.5: Initialize Theme Manager (Dark / Light / System Default)
        ThemeManager.initTheme(this);

        // STEP 1.6: Install the App Check provider BEFORE any RTDB/Functions call - once
        // enforcement is turned on in the Firebase Console, every request needs a token
        // attached, and tokens are only attached for requests made after this install.
        initializeAppCheck();

        // STEP 2: Initialize Firebase with offline persistence
        initializeFirebase();

        // STEP 3: Initialize Network Utils for connectivity monitoring (cheap, main thread)
        initializeNetworkUtils();

        // STEP 4-9: Everything below reads SharedPreferences (a disk read per file on a cold
        // start) and/or touches Firebase. Running ~10 of these on the main thread before the
        // first frame caused cold-start ANRs on low-end devices (realme/Infinix/Itel). The
        // singletons are thread-safe (volatile double-checked / synchronized getInstance), so
        // they are warmed on one background thread in the same order as before; any screen
        // that needs one earlier simply gets it via getInstance().
        startupExecutor.execute(() -> {
            runStartupStep("AdMobPolicyGuardian", AdMobPolicyGuardian::initialize);
            runStartupStep("SessionManager", this::initializeSessionManager);
            runStartupStep("DataMigration", () -> DataMigrationUtil.migrateReferralDataIfNeeded(this));
            runStartupStep("MiningInfrastructure", this::initializeMiningInfrastructure);
            // MiningSyncManager reads prefs in its constructor; first use was on the main
            // thread from HomeFragment (ANR in getOrCreateDeviceId). Warm it here instead.
            runStartupStep("MiningSync", () -> {
                if (FirebaseAuth.getInstance().getCurrentUser() != null) {
                    MiningSyncManager.getInstance(this);
                }
            });
            runStartupStep("ActivityTracker", this::initializeActivityTracker);
            runStartupStep("Analytics", this::initializeAnalytics);
            runStartupStep("RemoteConfig", this::initializeRemoteConfig);
        });

        // STEP 6 & 7: Request GDPR/UMP consent on the first Activity, then (and only then)
        // initialize Mobile Ads and the AdManagers. This must run before MobileAds.initialize()
        // or any ad request, per Google's UMP/GDPR requirements.
        bootstrapAdsAfterConsent();

        // STEP 9.1: Initialize Crashlytics (stays on main so crashes are attributed early)
        initializeCrashlytics();

        // STEP 9.5: Initialize CPX Research surveys after Application.onCreate() yields
        // so Koin/Retrofit/SharedPreferences setup never stalls cold start on budget devices.
        new Handler(Looper.getMainLooper()).post(this::initializeCpxResearch);

        // STEP 10: Schedule background workers
        scheduleBackgroundWorkers();

        // STEP 11: Lock app activities to Portrait orientation (skip third-party/AdActivity windows)
        registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks() {
            @Override
            public void onActivityCreated(@NonNull Activity activity, @Nullable Bundle savedInstanceState) {
                try {
                    if (activity.getComponentName() != null
                            && getPackageName().equals(activity.getComponentName().getPackageName())) {
                        activity.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
                    }
                } catch (Throwable ignored) {}
            }
            @Override public void onActivityStarted(@NonNull Activity activity) {}
            @Override public void onActivityResumed(@NonNull Activity activity) {}
            @Override public void onActivityPaused(@NonNull Activity activity) {}
            @Override public void onActivityStopped(@NonNull Activity activity) {}
            @Override public void onActivitySaveInstanceState(@NonNull Activity activity, @NonNull Bundle outState) {}
            @Override public void onActivityDestroyed(@NonNull Activity activity) {}
        });

        Log.d(TAG, "=== LynxApplication initialization complete ===");
    }

    /**
     * Installing a provider here does not enforce anything by itself - RTDB/Functions calls
     * behave identically until "Enforce" is switched on per-product in the Firebase Console.
     * Debug builds use the Debug provider so local/emulator testing keeps working without a
     * Play Integrity token (which requires a real Play-signed install); release builds use
     * Play Integrity.
     */
    private void initializeAppCheck() {
        try {
            FirebaseAppCheck appCheck = FirebaseAppCheck.getInstance();
            if (BuildConfig.DEBUG) {
                appCheck.installAppCheckProviderFactory(DebugAppCheckProviderFactory.getInstance());
            } else {
                appCheck.installAppCheckProviderFactory(PlayIntegrityAppCheckProviderFactory.getInstance());
            }
            Log.d(TAG, "✅ App Check provider installed (" + (BuildConfig.DEBUG ? "Debug" : "Play Integrity") + ")");
        } catch (Exception e) {
            Log.w(TAG, "App Check init failed: " + e.getMessage());
        }
    }

    private void initializeFirebase() {
        // A persistence crash last session (corrupt SQLite cache → SQLiteException /
        // DefaultPersistenceManager.runInTransaction) flags the cache for removal. It must be
        // deleted here, before FirebaseDatabase opens it; the data re-syncs from the server.
        try {
            if (ErrorHandler.consumeClearPersistenceFlag(this)) {
                java.io.File dbDir = getDatabasePath("x").getParentFile();
                java.io.File[] files = dbDir == null ? null
                        : dbDir.listFiles((dir, name) -> name.contains("firebase"));
                if (files != null) {
                    for (java.io.File f : files) {
                        //noinspection ResultOfMethodCallIgnored
                        f.delete();
                    }
                }
                Log.w(TAG, "Cleared corrupt Firebase persistence cache");
            }
        } catch (Throwable t) {
            Log.w(TAG, "Persistence cache cleanup failed: " + t.getMessage());
        }

        try {
            FirebaseDatabase db = FirebaseDatabase.getInstance();
            // Cap persistence cache to 10MB to avoid SQLite unbounded file growth, disk exhaustion, and OOM crashes
            db.setPersistenceCacheSizeBytes(10 * 1024 * 1024);
            db.setPersistenceEnabled(true);
            Log.d(TAG, "✅ Firebase persistence enabled with 10MB cache limit");
        } catch (Throwable e) {
            // Already enabled, initialized, or corrupt SQLite cache
            Log.w(TAG, "Firebase persistence init issue: " + e.getMessage());
        }
    }

    /**
     * Initialize the centralized mining infrastructure.
     * Order matters: AntiCheat → Logger → Repository → Engine
     * These are lazy singletons so they only connect to Firebase when a user is logged in.
     */
    private void initializeMiningInfrastructure() {
        try {
            // AntiCheatValidator: server time offset (zero-cost Firebase read via .info/serverTimeOffset)
            AntiCheatValidator.getInstance(this);
            Log.d(TAG, "✅ AntiCheatValidator initialized");

            // MiningLogger: local-only structured logging
            MiningLogger.getInstance(this);
            Log.d(TAG, "✅ MiningLogger initialized");

            // MiningRepository: single gateway to Firebase for mining data
            MiningRepository.getInstance(this);
            Log.d(TAG, "✅ MiningRepository initialized");

            // MiningEngine: single source of truth for rate calculations
            MiningEngine.getInstance(this);
            Log.d(TAG, "✅ MiningEngine initialized");

            // Feature Managers (lazy singletons, safe to init here)
            Log.d(TAG, "✅ Feature Managers initialized");

        } catch (Exception e) {
            Log.w(TAG, "Mining infrastructure init deferred (user not logged in yet)", e);
            // This is fine — singletons will init lazily when user logs in
        }
    }

    private void initializeNetworkUtils() {
        networkUtils = NetworkUtils.getInstance(this);
        networkUtils.startMonitoring();
        Log.d(TAG, "✅ NetworkUtils initialized and monitoring");
    }

    private void initializeSessionManager() {
        sessionManager = SessionManager.getInstance(this);

        // Sync session from Firebase if user is logged in
        if (sessionManager.isLoggedIn()) {
            sessionManager.syncFromFirebase();
            sessionManager.updateActivity();
            Log.d(TAG, "✅ Session restored for user: " + sessionManager.getUserId());
        } else {
            Log.d(TAG, "✅ SessionManager initialized (no active session)");
        }
    }

    /**
     * Gates ad SDK initialization behind Google UMP consent. UMP needs an Activity to present
     * the consent form in, so this hooks the first Activity created this process (normally the
     * splash screen, but works for any entry point, e.g. a deep link straight into MainActivity).
     */
    private void bootstrapAdsAfterConsent() {
        registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks() {
            @Override
            public void onActivityCreated(@NonNull Activity activity, @Nullable Bundle savedInstanceState) {
                if (!adsBootstrapped.compareAndSet(false, true)) return;
                unregisterActivityLifecycleCallbacks(this);
                // Defer consent + ad init until AFTER the first frame is drawn. The UMP SDK
                // reads SharedPreferences synchronously (~1s cold) on the calling thread;
                // running it inline here blocked onActivityCreated and stalled cold start.
                activity.getWindow().getDecorView().post(() -> {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    try {
                        UmpConsentManager.requestConsentAndInitializeAds(activity, () -> {
                            try {
                                if (!UmpConsentManager.canRequestAds(LynxApplication.this)) {
                                    Log.w(TAG, "UMP consent not granted; skipping ad SDK initialization for this session.");
                                    return;
                                }
                                initializeMobileAds();
                            } catch (Exception e) {
                                // Never let an ad SDK hiccup take down the app — ads are not critical path.
                                Log.e(TAG, "Error initializing ad SDK after consent", e);
                            }
                        });
                    } catch (Exception e) {
                        Log.e(TAG, "Error starting UMP consent flow", e);
                    }
                });
            }
            @Override public void onActivityStarted(@NonNull Activity activity) {}
            @Override public void onActivityResumed(@NonNull Activity activity) {}
            @Override public void onActivityPaused(@NonNull Activity activity) {}
            @Override public void onActivityStopped(@NonNull Activity activity) {}
            @Override public void onActivitySaveInstanceState(@NonNull Activity activity, @NonNull Bundle outState) {}
            @Override public void onActivityDestroyed(@NonNull Activity activity) {}
        });
    }

    private void initializeMobileAds() {
        // Offload MobileAds.initialize() to a dedicated background thread; only return to
        // the main thread to preload/load ads once initialization has completed.
        adInitExecutor.execute(() -> {
            try {
                MobileAds.initialize(this, initializationStatus -> {
                    Map<String, AdapterStatus> statusMap = initializationStatus.getAdapterStatusMap();
                    for (Map.Entry<String, AdapterStatus> entry : statusMap.entrySet()) {
                        Log.d("AdAdapter", entry.getKey() + ": " + entry.getValue().getDescription());
                    }
                    Log.d(TAG, "✅ MobileAds initialized");
                });
            } catch (Exception e) {
                Log.e(TAG, "Error initializing MobileAds off the main thread", e);
            }
            // Initialization is underway; kick off ad preloads back on the UI thread.
            new Handler(Looper.getMainLooper()).post(() -> {
                try {
                    initializeAdManager();
                } catch (Exception e) {
                    Log.e(TAG, "Error initializing AdManagers", e);
                }
            });
        });
    }

    private void initializeAdManager() {
        // Central Singleton AdManager
        adManager = AdManager.getInstance();
        adManager.startSession();

        // Native & Interstitial managers initialized for on-demand use
        nativeAdManager = NativeAdManager.getInstance();
        interstitialAdManager = InterstitialAdManager.getInstance();
        interstitialAdManager.resetSession();

        // Ad Revenue Optimizer for smart ad timing
        adRevenueOptimizer = AdRevenueOptimizer.getInstance();
        adRevenueOptimizer.initialize(this);
        adRevenueOptimizer.recordUserAction(AdRevenueOptimizer.UserAction.APP_OPEN);

        // Unified Rewarded Ad Manager
        RewardedAdManager.getInstance().initialize(this);

        Log.d(TAG, "All Ad Managers initialized with eCPM optimization");
        Log.d(TAG, "Ad placement score: " + adRevenueOptimizer.getAdPlacementScore());
        Log.d(TAG, "Peak CPM time: " + adRevenueOptimizer.isPeakCPMTime());
    }

    private void initializeActivityTracker() {
        activityTracker = new UserActivityTracker(this);
        Log.d(TAG, "✅ UserActivityTracker initialized");
    }

    private void initializeAnalytics() {
        analyticsManager = AnalyticsManager.getInstance(this);
        analyticsManager.startSession();
        Log.d(TAG, "✅ AnalyticsManager initialized");
    }

    /**
     * Initializes Crashlytics (Phase 0 observability) and Remote Config feature
     * flags. Crashlytics user id is kept in sync with the signed-in user so
     * crashes are attributable; it is cleared on sign-out.
     */
    private void initializeRemoteConfig() {
        // Feature flags (safe defaults baked into RemoteConfigManager).
        RemoteConfigManager.getInstance(this).fetchAndActivate();
    }

    private void runStartupStep(String name, Runnable step) {
        try {
            step.run();
        } catch (Throwable t) {
            // A failed warm-up must never kill the process: each singleton re-inits lazily.
            Log.e(TAG, "Startup step failed: " + name, t);
            try {
                FirebaseCrashlytics.getInstance().recordException(t);
            } catch (Throwable ignored) {}
        }
    }

    private void initializeCrashlytics() {
        try {
            FirebaseCrashlytics.getInstance().setCrashlyticsCollectionEnabled(true);
        } catch (Exception e) {
            Log.w(TAG, "Crashlytics init deferred: " + e.getMessage());
        }

        // Keep Crashlytics user id aligned with auth state.
        try {
            FirebaseAuth auth = FirebaseAuth.getInstance();
            syncCrashlyticsUser(auth.getCurrentUser());
            crashlyticsAuthListener = fa -> syncCrashlyticsUser(fa.getCurrentUser());
            auth.addAuthStateListener(crashlyticsAuthListener);
        } catch (Exception e) {
            Log.w(TAG, "Crashlytics auth listener deferred: " + e.getMessage());
        }
    }

    private void syncCrashlyticsUser(FirebaseUser user) {
        try {
            FirebaseCrashlytics crashlytics = FirebaseCrashlytics.getInstance();
            if (user != null) {
                crashlytics.setUserId(user.getUid());
                crashlytics.setCustomKey("user_id", user.getUid());
            } else {
                crashlytics.setUserId("");
                crashlytics.setCustomKey("user_id", "signed_out");
            }
        } catch (Exception e) {
            Log.w(TAG, "syncCrashlyticsUser failed: " + e.getMessage());
        }
    }

    /**
     * Initializes the CPX Research SDK for the signed-in user and re-initializes
     * cleanly on auth state changes. The secure hash comes from BuildConfig
     * (sourced from local.properties), never hardcoded.
     */
    private void initializeCpxResearch() {
        try {
            FirebaseAuth auth = FirebaseAuth.getInstance();
            initCpxForUser(auth.getCurrentUser());
            cpxAuthListener = firebaseAuth -> initCpxForUser(firebaseAuth.getCurrentUser());
            auth.addAuthStateListener(cpxAuthListener);
        } catch (Exception e) {
            Log.w(TAG, "CPX Research init deferred: " + e.getMessage());
        }
    }

    private void initCpxForUser(FirebaseUser user) {
        if (user == null) return;
        // The auth listener fires immediately with the current user, so this can be
        // called twice for the same user. Guard to avoid double-init (leaks a
        // CPXResearch instance and can duplicate survey cards/listeners).
        if (cpxResearch != null && user.getUid().equals(cpxInitializedUid)) return;
        cpxInitializedUid = user.getUid();
        try {
            CPXStyleConfiguration style = new CPXStyleConfiguration(
                    SurveyPosition.SideRightNormal,
                    "Answer short surveys to earn LYX loyalty points",
                    20,
                    "#ffffff",
                    "#F2542D",
                    true);
            CPXConfiguration config = new CPXConfigurationBuilder(
                    CPX_APP_ID,
                    user.getUid(),
                    BuildConfig.CPX_SECURITY_HASH,
                    style)
                    .build();
            cpxResearch = CPXResearch.Companion.init(config);
            if (BuildConfig.DEBUG) {
                try {
                    cpxResearch.setLogMode(true);
                    Log.d(TAG, "CPX debug logging enabled");
                } catch (Exception ignored) {}
            }
            Log.d(TAG, "✅ CPX Research initialized for user");
        } catch (Throwable e) {
            Log.w(TAG, "CPX Research init failed: " + e.getMessage());
        }
    }

    private void scheduleBackgroundWorkers() {
        // Notification channels must be initialized on main thread early
        NotificationHelper.getInstance(this);

        // All WorkManager schedules, FCM tokens, and SDK initializations run safely on background thread
        // to prevent main-thread cold-start blockages and ANRs
        startupExecutor.execute(() -> {
            try {
                // Schedule daily activity check
                ActivityCheckWorker.scheduleDaily(this);

                // Schedule smart notifications
                SmartNotificationScheduler.scheduleSmartNotifications(this);

                // Schedule background notification worker (hourly checks)
                BackgroundNotificationWorker.schedule(this);

                // Schedule inactivity FOMO worker (hourly fallback)
                InactivityFomoWorker.schedule(this);

                // Initialize FCM token manager
                if (SessionManager.getInstance(this).isLoggedIn()) {
                    FCMTokenManager.getInstance(this).initializeToken();
                }

                // Initialize inactivity lock manager
                InactivityLockManager.getInstance(this);

                // Initialize daily mining activation manager
                DailyMiningActivationManager.getInstance(this);

                Log.d(TAG, "✅ Background workers and notification system scheduled asynchronously");
            } catch (Exception e) {
                Log.e(TAG, "Error in background worker scheduling", e);
            }
        });
    }

    @Override
    public void onTerminate() {
        super.onTerminate();

        // Cleanup
        if (networkUtils != null) {
            networkUtils.stopMonitoring();
        }

        if (adManager != null) {
            adManager.clearCache();
        }

        if (adManagerPro != null) {
            adManagerPro.release();
        }

        // Cleanup native ads
        if (nativeAdManager != null) {
            nativeAdManager.cleanup();
        }

        // Sync analytics before termination
        if (analyticsManager != null) {
            analyticsManager.endSession();
            analyticsManager.syncToFirebase();
        }

        // Cleanup mining infrastructure
        MiningEngine.resetInstance();
        MiningRepository.resetInstance();
        AntiCheatValidator.resetInstance();

        // Cleanup rewarded ad manager
        RewardedAdManager.resetInstance();
        AdMetricsTracker.resetInstance();
        GeoRewardOptimizer.resetInstance();

        // Cleanup notification & engagement managers
        NotificationHelper.resetInstance();
        FCMTokenManager.resetInstance();
        InactivityLockManager.resetInstance();
        DailyMiningActivationManager.resetInstance();

        Log.d(TAG, "App terminated - cleanup complete");
    }

    @Override
    public void onLowMemory() {
        super.onLowMemory();
        Log.w(TAG, "Low memory warning");

        // Clear ad cache to free memory
        if (adManager != null) {
            adManager.cleanupExpiredAds();
        }
    }

    // ============================================
    // PUBLIC ACCESSORS
    // ============================================

    public AdManager getAdManager() {
        return adManager;
    }

    public AdManagerPro getAdManagerPro() {
        return adManagerPro;
    }

    public NativeAdManager getNativeAdManager() {
        return nativeAdManager;
    }

    public InterstitialAdManager getInterstitialAdManager() {
        return interstitialAdManager;
    }

    public AdRevenueOptimizer getAdRevenueOptimizer() {
        return adRevenueOptimizer;
    }

    public NetworkUtils getNetworkUtils() {
        return networkUtils;
    }

    public SessionManager getSessionManager() {
        return sessionManager;
    }

    public AnalyticsManager getAnalyticsManager() {
        return analyticsManager;
    }
}