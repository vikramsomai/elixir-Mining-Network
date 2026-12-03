package network.lynx.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;


import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Centralized Error Handler & Crash Reporter
 *
 * SENIOR DEVELOPER BEST PRACTICES:
 * - Catches uncaught exceptions
 * - Logs errors to Firebase for debugging
 * - Provides user-friendly error messages
 * - Prevents app crashes where possible
 * - Tracks error patterns for optimization
 */
public class ErrorHandler implements Thread.UncaughtExceptionHandler {
    private static final String TAG = "ErrorHandler";
    private static final String PREFS_NAME = "error_handler";
    private static final int MAX_LOCAL_ERRORS = 50;
    private static final String KEY_CLEAR_PERSISTENCE = "clear_firebase_persistence";

    private static ErrorHandler instance;
    private final Context context;
    private final Thread.UncaughtExceptionHandler defaultHandler;
    private final SharedPreferences prefs;
    private final Handler mainHandler;

    // Error categories
    public enum ErrorCategory {
        NETWORK,
        FIREBASE,
        MINING,
        ADS,
        UI,
        AUTHENTICATION,
        UNKNOWN
    }

    private ErrorHandler(Context context) {
        this.context = context.getApplicationContext();
        this.defaultHandler = Thread.getDefaultUncaughtExceptionHandler();
        this.prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        this.mainHandler = new Handler(Looper.getMainLooper());

        // Set as default handler
        Thread.setDefaultUncaughtExceptionHandler(this);
    }

    public static synchronized void initialize(Context context) {
        if (instance == null) {
            instance = new ErrorHandler(context);
            Log.d(TAG, "ErrorHandler initialized");
        }
    }

    public static ErrorHandler getInstance() {
        return instance;
    }

    @Override
    public void uncaughtException(Thread thread, Throwable throwable) {
        // ANR fix: this handler used to build the stack trace 3x, write to Firebase and call
        // System.gc() on the crashing thread before delegating. Under memory pressure each of
        // those blocks on GC (ANRs in ErrorHandler.uncaughtException / reportToFirebase and
        // art::gc::Heap::WaitForGcToComplete). Crashlytics (defaultHandler) already reports
        // every crash, so this now does only cheap, allocation-light work, then delegates.
        boolean shouldDelegate = true;
        try {
            boolean isOOM = throwable instanceof OutOfMemoryError;
            boolean isMainThread = Looper.getMainLooper() != null && Looper.getMainLooper().getThread() == thread;

            // Never swallow OOM: a process that survives an OOM keeps thrashing the GC and
            // freezes the UI (ANR) instead of restarting cleanly. Let it crash and be reported.
            if (isOOM) {
                return;
            }

            String stackTrace = getStackTraceString(throwable);
            saveCrashLocally(thread, stackTrace);

            boolean isFirebasePersistence = stackTrace.contains("DefaultPersistenceManager")
                    || stackTrace.contains("com.google.firebase.database.core.persistence")
                    || stackTrace.contains("SqlPersistenceStorageEngine");
            if (isFirebasePersistence) {
                // The SQLite cache is open right now; deleting it here corrupts it further.
                // Flag it so LynxApplication clears it before Firebase opens it next launch.
                prefs.edit().putBoolean(KEY_CLEAR_PERSISTENCE, true).commit();
            }

            boolean isAdInternal = stackTrace.contains("com.google.android.gms.policy_ads") ||
                    stackTrace.contains("com.google.android.gms.ads") ||
                    stackTrace.contains("com.unity3d.services");

            boolean isBadToken = throwable instanceof android.view.WindowManager.BadTokenException
                    || stackTrace.contains("WindowManager$BadTokenException");

            // Deliberately narrow: BadTokenException is the one truly benign case (showing a
            // dialog/toast right as its window is torn down — a harmless race, not a real bug).
            // NPE/IllegalStateException/IllegalArgumentException/IndexOutOfBoundsException/
            // ClassCastException used to be included here too, but swallowing those and
            // resuming Looper.loop() left the interrupted method's remaining statements
            // (re-enabling a button, clearing a spinner, finishing a balance update) never
            // executed — trading a clean crash-and-restart for a silently stuck, half-updated
            // UI that recurs on the next identical tap and never surfaces as a fatal crash in
            // Crashlytics. Let those crash normally so they get fixed instead of hidden.
            boolean isRecoverableUi = isBadToken;

            // A background-thread crash inside Firebase persistence or the ads SDK doesn't take
            // the UI down; keep the session alive but still record it in Crashlytics.
            if (!isMainThread && (isFirebasePersistence || isAdInternal)) {
                Log.w(TAG, "Prevented background thread crash from terminating process (" + thread.getName() + ")");
                shouldDelegate = false;
                try {
                    com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance().recordException(throwable);
                } catch (Throwable ignored) {}
                return;
            }

            // If a BadTokenException occurred on the Main Thread, keep Main Looper alive to
            // protect the user from a crash dialog over a genuinely harmless window race.
            if (isMainThread && isRecoverableUi) {
                Log.w(TAG, "Rescuing MainLooper after non-fatal UI exception: " + throwable.getClass().getSimpleName());
                shouldDelegate = false;
                while (true) {
                    try {
                        Looper.loop();
                    } catch (Throwable t) {
                        Log.e(TAG, "Caught exception inside resumed MainLooper", t);
                        String nestedStack = getStackTraceString(t);
                        boolean nestedRecoverable = (t instanceof android.view.WindowManager.BadTokenException)
                                || nestedStack.contains("WindowManager$BadTokenException");
                        if (!nestedRecoverable) {
                            if (defaultHandler != null) {
                                defaultHandler.uncaughtException(thread, t);
                            }
                            return;
                        }
                    }
                }
            }

        } catch (Throwable e) {
            Log.e(TAG, "Error in error handler", e);
        } finally {
            if (shouldDelegate && defaultHandler != null) {
                defaultHandler.uncaughtException(thread, throwable);
            }
        }
    }

    private static String getStackTraceString(Throwable throwable) {
        if (throwable == null) return "";
        StringWriter sw = new StringWriter();
        PrintWriter pw = new PrintWriter(sw);
        throwable.printStackTrace(pw);
        return sw.toString();
    }

    /**
     * Log a non-fatal error
     */
    public static void logError(ErrorCategory category, String message, Throwable throwable) {
        String errorLog = String.format(Locale.US, "[%s] %s: %s - %s",
                new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date()),
                category.name(),
                message,
                throwable != null ? throwable.getMessage() : "No exception");

        Log.e(TAG, errorLog, throwable);

        if (instance != null) {
            instance.saveErrorLocally(category, message, throwable);
        }
    }

    /**
     * Log a non-fatal error without exception
     */
    public static void logError(ErrorCategory category, String message) {
        logError(category, message, null);
    }

    /**
     * Safe execution wrapper - prevents crashes
     */
    public static void safeExecute(Runnable action) {
        safeExecute(action, null);
    }

    /**
     * Safe execution wrapper with error callback
     */
    public static void safeExecute(Runnable action, ErrorCallback errorCallback) {
        try {
            action.run();
        } catch (Exception e) {
            logError(ErrorCategory.UNKNOWN, "Safe execution failed", e);
            if (errorCallback != null) {
                errorCallback.onError(e);
            }
        }
    }

    /**
     * Called by LynxApplication before FirebaseDatabase is first used. Returns true (and
     * clears the flag) if a persistence crash last session asked for the cache to be wiped.
     */
    public static boolean consumeClearPersistenceFlag(Context context) {
        SharedPreferences p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        if (!p.getBoolean(KEY_CLEAR_PERSISTENCE, false)) return false;
        p.edit().remove(KEY_CLEAR_PERSISTENCE).apply();
        return true;
    }

    private void saveCrashLocally(Thread thread, String stackTrace) {
        try {
            String crashInfo = "Thread: " + thread.getName()
                    + "\nTime: " + System.currentTimeMillis()
                    + "\nStack:\n" + stackTrace.substring(0, Math.min(stackTrace.length(), 5000));

            prefs.edit()
                    .putString("last_crash", crashInfo)
                    .putLong("last_crash_time", System.currentTimeMillis())
                    .apply();

        } catch (Exception e) {
            Log.e(TAG, "Failed to save crash locally", e);
        }
    }

    private void saveErrorLocally(ErrorCategory category, String message, Throwable throwable) {
        try {
            int errorCount = prefs.getInt("error_count", 0);

            // Rotate errors if too many
            if (errorCount >= MAX_LOCAL_ERRORS) {
                prefs.edit().putInt("error_count", 0).apply();
                errorCount = 0;
            }

            String key = "error_" + errorCount;
            String errorInfo = String.format(Locale.US, "%s|%s|%s|%s",
                    System.currentTimeMillis(),
                    category.name(),
                    message,
                    throwable != null ? throwable.getMessage() : "none");

            prefs.edit()
                    .putString(key, errorInfo)
                    .putInt("error_count", errorCount + 1)
                    .apply();

        } catch (Exception e) {
            Log.e(TAG, "Failed to save error locally", e);
        }
    }

    public interface ErrorCallback {
        void onError(Exception e);
    }
}

