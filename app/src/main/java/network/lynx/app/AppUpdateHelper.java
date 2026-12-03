package network.lynx.app;

import android.app.Activity;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.Window;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.gms.tasks.Task;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.snackbar.Snackbar;
import com.google.android.play.core.appupdate.AppUpdateInfo;
import com.google.android.play.core.appupdate.AppUpdateManager;
import com.google.android.play.core.appupdate.AppUpdateManagerFactory;
import com.google.android.play.core.appupdate.AppUpdateOptions;
import com.google.android.play.core.install.InstallStateUpdatedListener;
import com.google.android.play.core.install.model.AppUpdateType;
import com.google.android.play.core.install.model.InstallStatus;
import com.google.android.play.core.install.model.UpdateAvailability;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

/**
 * AppUpdateHelper handles dual-layer Google Play Store and Firebase in-app updates:
 * 1. Official Google Play In-App Updates library (com.google.android.play:app-update:2.1.0).
 * 2. Remote Firebase RTDB Version Check (/config/app with /appConfig/latestVersion fallback).
 * 3. Swiss-minimalist Light/Dark theme dialog fallback with 24h snooze throttling.
 */
public class AppUpdateHelper {
    private static final String TAG = "AppUpdateHelper";
    public static final int REQUEST_CODE_APP_UPDATE = 8801;
    public static final String PREFS_UPDATE = "lynx_update_prefs";
    public static final String KEY_LAST_SNOOZE = "last_update_snooze_time";
    public static final long SNOOZE_DURATION_MS = 24 * 60 * 60 * 1000L; // 24 hours
    // Play Console in-app update priority (0-5) at or above which the update blocks the app.
    // Set it per release with the Play Developer API (inAppUpdatePriority).
    private static final int CRITICAL_UPDATE_PRIORITY = 4;

    private static AppUpdateHelper instance;
    private AppUpdateManager appUpdateManager;
    private InstallStateUpdatedListener installStateUpdatedListener;
    private Dialog activeUpdateDialog;
    private boolean isGooglePlayUpdateStarted = false;

    private AppUpdateHelper() {}

    public static synchronized AppUpdateHelper getInstance() {
        if (instance == null) {
            instance = new AppUpdateHelper();
        }
        return instance;
    }

    /**
     * Checks for app updates via Google Play Store In-App Updates first,
     * with Firebase RTDB remote config (/config/app) as an instant fallback.
     */
    public void checkForUpdate(@NonNull Activity activity, boolean isManualCheck) {
        if (activity.isFinishing() || activity.isDestroyed()) return;

        Context appContext = activity.getApplicationContext();
        if (appUpdateManager == null) {
            appUpdateManager = AppUpdateManagerFactory.create(appContext);
        }

        // Setup listener for flexible update download completion
        setupInstallListener(activity);

        // Check official Google Play In-App Updates
        Task<AppUpdateInfo> appUpdateInfoTask = appUpdateManager.getAppUpdateInfo();
        appUpdateInfoTask.addOnSuccessListener(appUpdateInfo -> {
            if (activity.isFinishing() || activity.isDestroyed()) return;

            int updateAvailability = appUpdateInfo.updateAvailability();
            Log.d(TAG, "Google Play UpdateAvailability: " + updateAvailability + ", availableVersionCode: " + appUpdateInfo.availableVersionCode());

            if (updateAvailability == UpdateAvailability.UPDATE_AVAILABLE) {
                // Only block the app with a full-screen IMMEDIATE update when the release was
                // published with in-app update priority >= 4 (critical fix). Every other release
                // uses the non-blocking FLEXIBLE flow: forcing IMMEDIATE on every rollout locked
                // users out (and failed on low-storage devices), driving uninstalls after 4.2/4.6.
                boolean critical = appUpdateInfo.updatePriority() >= CRITICAL_UPDATE_PRIORITY;
                boolean snoozed = !isManualCheck && isSnoozed(
                        activity.getSharedPreferences(PREFS_UPDATE, Context.MODE_PRIVATE)
                                .getLong(KEY_LAST_SNOOZE, 0L),
                        System.currentTimeMillis());

                if (!critical && snoozed) {
                    // User declined recently; the Firebase check below still enforces minVersionCode.
                    Log.d(TAG, "Optional Play update snoozed (24h throttle active)");
                } else if (critical && appUpdateInfo.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE)) {
                    try {
                        isGooglePlayUpdateStarted = true;
                        appUpdateManager.startUpdateFlowForResult(
                                appUpdateInfo,
                                activity,
                                AppUpdateOptions.newBuilder(AppUpdateType.IMMEDIATE).build(),
                                REQUEST_CODE_APP_UPDATE
                        );
                        Log.d(TAG, "Started Google Play IMMEDIATE update flow");
                        return;
                    } catch (Exception e) {
                        Log.e(TAG, "Error starting immediate update flow", e);
                    }
                } else if (appUpdateInfo.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE)) {
                    try {
                        isGooglePlayUpdateStarted = true;
                        appUpdateManager.startUpdateFlowForResult(
                                appUpdateInfo,
                                activity,
                                AppUpdateOptions.newBuilder(AppUpdateType.FLEXIBLE).build(),
                                REQUEST_CODE_APP_UPDATE
                        );
                        Log.d(TAG, "Started Google Play FLEXIBLE update flow");
                        return;
                    } catch (Exception e) {
                        Log.e(TAG, "Error starting flexible update flow", e);
                    }
                }
            }

            // Fallback to Firebase Remote Config check (/config/app)
            checkFirebaseRemoteUpdate(activity, isManualCheck);
        }).addOnFailureListener(e -> {
            Log.w(TAG, "Google Play In-App Update check failed: " + e.getMessage() + ", falling back to Firebase");
            checkFirebaseRemoteUpdate(activity, isManualCheck);
        });
    }

    /**
     * Call from onActivityResult for REQUEST_CODE_APP_UPDATE. A declined optional update is
     * snoozed for 24h so the Play prompt doesn't reappear on every launch.
     */
    public void onUpdateFlowResult(@NonNull Context context, int resultCode) {
        if (resultCode == Activity.RESULT_CANCELED) {
            context.getSharedPreferences(PREFS_UPDATE, Context.MODE_PRIVATE)
                    .edit().putLong(KEY_LAST_SNOOZE, System.currentTimeMillis()).apply();
        }
    }

    /**
     * Resumes in-progress updates on Activity onResume
     */
    public void onResume(@NonNull Activity activity) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        if (appUpdateManager == null) return;

        appUpdateManager.getAppUpdateInfo().addOnSuccessListener(appUpdateInfo -> {
            if (activity.isFinishing() || activity.isDestroyed()) return;

            if (appUpdateInfo.installStatus() == InstallStatus.DOWNLOADED) {
                notifyUserUpdateDownloaded(activity);
            } else if (appUpdateInfo.updateAvailability() == UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS) {
                try {
                    appUpdateManager.startUpdateFlowForResult(
                            appUpdateInfo,
                            activity,
                            AppUpdateOptions.newBuilder(AppUpdateType.IMMEDIATE).build(),
                            REQUEST_CODE_APP_UPDATE
                    );
                } catch (Exception e) {
                    Log.e(TAG, "Error resuming immediate update flow", e);
                }
            }
        });
    }

    /**
     * Cleans up listener on Activity onDestroy
     */
    public void onDestroy() {
        if (appUpdateManager != null && installStateUpdatedListener != null) {
            try {
                appUpdateManager.unregisterListener(installStateUpdatedListener);
            } catch (Exception ignored) {}
            installStateUpdatedListener = null;
        }
        if (activeUpdateDialog != null && activeUpdateDialog.isShowing()) {
            activeUpdateDialog.dismiss();
            activeUpdateDialog = null;
        }
    }

    private void setupInstallListener(Activity activity) {
        if (installStateUpdatedListener != null) return;

        installStateUpdatedListener = state -> {
            if (state.installStatus() == InstallStatus.DOWNLOADED) {
                notifyUserUpdateDownloaded(activity);
            }
        };
        appUpdateManager.registerListener(installStateUpdatedListener);
    }

    /**
     * Shows a banner / snackbar notifying user that the update has downloaded and ready to install
     */
    private void notifyUserUpdateDownloaded(Activity activity) {
        if (activity.isFinishing() || activity.isDestroyed()) return;

        View rootView = activity.findViewById(android.R.id.content);
        if (rootView != null) {
            Snackbar snackbar = Snackbar.make(
                    rootView,
                    "An update has just been downloaded.",
                    Snackbar.LENGTH_INDEFINITE
            );
            snackbar.setAction("RESTART", v -> {
                if (appUpdateManager != null) {
                    appUpdateManager.completeUpdate();
                }
            });
            snackbar.setActionTextColor(Color.parseColor("#F2542D"));
            snackbar.show();
        }
    }

    /**
     * Check Firebase Realtime Database for app update configuration (/config/app with /appConfig/latestVersion fallback)
     */
    private void checkFirebaseRemoteUpdate(@NonNull Activity activity, boolean isManualCheck) {
        DatabaseReference configAppRef = FirebaseDatabase.getInstance()
                .getReference("config")
                .child("app");

        configAppRef.addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (activity.isFinishing() || activity.isDestroyed()) return;

                if (snapshot.exists()) {
                    processConfigAppSnapshot(activity, snapshot, isManualCheck);
                } else {
                    // Try legacy path /appConfig/latestVersion
                    checkLegacyAppConfigUpdate(activity, isManualCheck);
                }
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                Log.w(TAG, "Error checking /config/app: " + error.getMessage() + ", trying legacy fallback");
                checkLegacyAppConfigUpdate(activity, isManualCheck);
            }
        });
    }

    private void processConfigAppSnapshot(@NonNull Activity activity, @NonNull DataSnapshot snapshot, boolean isManualCheck) {
        int currentVersionCode = BuildConfig.VERSION_CODE;
        String currentVersionName = BuildConfig.VERSION_NAME;

        int latestVersionCode = readIntField(snapshot, "latestVersionCode", currentVersionCode);
        int minVersionCode = readIntField(snapshot, "minVersionCode", currentVersionCode);
        String updateTitle = snapshot.child("updateTitle").getValue(String.class);
        String updateNotes = snapshot.child("updateNotes").getValue(String.class);
        String versionName = snapshot.child("versionName").getValue(String.class);
        String playStoreUrl = snapshot.child("playStoreUrl").getValue(String.class);

        if (versionName == null || versionName.trim().isEmpty()) {
            versionName = "v" + latestVersionCode;
        }

        evaluateAndShowUpdate(
                activity,
                currentVersionCode,
                currentVersionName,
                latestVersionCode,
                minVersionCode,
                versionName,
                updateTitle,
                updateNotes,
                playStoreUrl,
                isManualCheck
        );
    }

    private void checkLegacyAppConfigUpdate(@NonNull Activity activity, boolean isManualCheck) {
        DatabaseReference legacyRef = FirebaseDatabase.getInstance()
                .getReference("appConfig")
                .child("latestVersion");

        legacyRef.addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (activity.isFinishing() || activity.isDestroyed()) return;

                int currentVersionCode = BuildConfig.VERSION_CODE;
                String currentVersionName = BuildConfig.VERSION_NAME;

                if (!snapshot.exists()) {
                    if (isManualCheck) {
                        ToastUtils.showInfo(activity, "You have the latest version (v" + currentVersionName + ")");
                    }
                    return;
                }

                int latestVersionCode = readIntField(snapshot, "versionCode", currentVersionCode);
                int minVersionCode = readIntField(snapshot, "minSupportedVersionCode", currentVersionCode);
                Boolean force = snapshot.child("forceUpdate").getValue(Boolean.class);
                if (force != null && force) {
                    minVersionCode = latestVersionCode;
                }
                String versionName = snapshot.child("versionName").getValue(String.class);
                String updateNotes = snapshot.child("changelog").getValue(String.class);
                String playStoreUrl = snapshot.child("playStoreUrl").getValue(String.class);

                evaluateAndShowUpdate(
                        activity,
                        currentVersionCode,
                        currentVersionName,
                        latestVersionCode,
                        minVersionCode,
                        versionName != null ? versionName : ("v" + latestVersionCode),
                        null,
                        updateNotes,
                        playStoreUrl,
                        isManualCheck
                );
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                Log.w(TAG, "Legacy update check cancelled: " + error.getMessage());
                if (isManualCheck && !activity.isFinishing()) {
                    ToastUtils.showInfo(activity, "Version v" + BuildConfig.VERSION_NAME + " is up to date");
                }
            }
        });
    }

    private void evaluateAndShowUpdate(
            @NonNull Activity activity,
            int currentVersionCode,
            String currentVersionName,
            int latestVersionCode,
            int minVersionCode,
            String versionName,
            @Nullable String updateTitle,
            @Nullable String updateNotes,
            @Nullable String playStoreUrl,
            boolean isManualCheck
    ) {
        boolean isMandatory = isMandatoryUpdate(currentVersionCode, minVersionCode);
        boolean isOptional = isOptionalUpdate(currentVersionCode, latestVersionCode);

        if (isMandatory) {
            String title = (updateTitle != null && !updateTitle.trim().isEmpty()) ? updateTitle : "Update Required";
            showUpdateDialog(activity, versionName, title, updateNotes, true, playStoreUrl);
        } else if (isOptional) {
            // Check 24-hour snooze for optional update
            SharedPreferences prefs = activity.getSharedPreferences(PREFS_UPDATE, Context.MODE_PRIVATE);
            long lastSnooze = prefs.getLong(KEY_LAST_SNOOZE, 0L);
            long now = System.currentTimeMillis();

            if (!isManualCheck && isSnoozed(lastSnooze, now)) {
                Log.d(TAG, "Optional update is snoozed (24h throttle active)");
                return;
            }

            String title = (updateTitle != null && !updateTitle.trim().isEmpty()) ? updateTitle : "Update Available";
            showUpdateDialog(activity, versionName, title, updateNotes, false, playStoreUrl);
        } else if (isManualCheck) {
            ToastUtils.showInfo(activity, "You have the latest version (v" + currentVersionName + ")");
        }
    }

    /**
     * Pure business logic helper: returns true if current version is below minimum supported.
     */
    public static boolean isMandatoryUpdate(int currentVersionCode, int minVersionCode) {
        return currentVersionCode < minVersionCode;
    }

    /**
     * Pure business logic helper: returns true if a newer version is available.
     */
    public static boolean isOptionalUpdate(int currentVersionCode, int latestVersionCode) {
        return currentVersionCode < latestVersionCode;
    }

    /**
     * Pure business logic helper: returns true if 24h snooze duration is still active.
     */
    public static boolean isSnoozed(long lastSnoozeTimeMs, long currentTimeMs) {
        return (currentTimeMs - lastSnoozeTimeMs) < SNOOZE_DURATION_MS;
    }

    private int readIntField(DataSnapshot snapshot, String fieldName, int fallback) {
        Object val = snapshot.child(fieldName).getValue();
        if (val instanceof Number) {
            return ((Number) val).intValue();
        }
        if (val instanceof String) {
            try {
                return Integer.parseInt((String) val);
            } catch (Exception ignored) {}
        }
        return fallback;
    }

    /**
     * Shows the Swiss-minimalist in-app update dialog
     */
    public void showUpdateDialog(
            @NonNull Activity activity,
            @NonNull String versionName,
            @Nullable String title,
            @Nullable String changelog,
            boolean forceUpdate,
            @Nullable String playStoreUrl
    ) {
        if (activity.isFinishing() || activity.isDestroyed()) return;

        new Handler(Looper.getMainLooper()).post(() -> {
            if (activeUpdateDialog != null && activeUpdateDialog.isShowing()) {
                return;
            }

            try {
                Dialog dialog = new Dialog(activity);
                dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

                View view = LayoutInflater.from(activity).inflate(R.layout.dialog_app_update, null);
                dialog.setContentView(view);

                if (dialog.getWindow() != null) {
                    dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                    dialog.getWindow().setLayout(
                            (int) (activity.getResources().getDisplayMetrics().widthPixels * 0.90),
                            android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                    );
                }

                dialog.setCancelable(!forceUpdate);
                dialog.setCanceledOnTouchOutside(!forceUpdate);

                TextView txtTitle = view.findViewById(R.id.txtUpdateTitle);
                TextView txtVersion = view.findViewById(R.id.txtUpdateVersion);
                TextView txtChangelog = view.findViewById(R.id.txtUpdateChangelog);
                MaterialButton btnUpdateNow = view.findViewById(R.id.btnUpdateNow);
                MaterialButton btnUpdateLater = view.findViewById(R.id.btnUpdateLater);

                if (txtTitle != null) {
                    txtTitle.setText(title != null && !title.trim().isEmpty() ? title : (forceUpdate ? "Update Required" : "Update Available"));
                }

                if (txtVersion != null && versionName != null) {
                    txtVersion.setText("Lynx Network " + (versionName.startsWith("v") ? versionName : "v" + versionName));
                }

                if (txtChangelog != null && changelog != null && !changelog.trim().isEmpty()) {
                    txtChangelog.setText(changelog);
                }

                if (btnUpdateLater != null) {
                    btnUpdateLater.setVisibility(forceUpdate ? View.GONE : View.VISIBLE);
                    btnUpdateLater.setOnClickListener(v -> {
                        // Snooze for 24 hours
                        SharedPreferences prefs = activity.getSharedPreferences(PREFS_UPDATE, Context.MODE_PRIVATE);
                        prefs.edit().putLong(KEY_LAST_SNOOZE, System.currentTimeMillis()).apply();
                        dialog.dismiss();
                    });
                }

                if (btnUpdateNow != null) {
                    btnUpdateNow.setOnClickListener(v -> {
                        openPlayStore(activity, playStoreUrl);
                        if (!forceUpdate) {
                            dialog.dismiss();
                        }
                    });
                }

                dialog.setOnDismissListener(d -> activeUpdateDialog = null);
                activeUpdateDialog = dialog;
                dialog.show();
            } catch (Exception e) {
                Log.e(TAG, "Error displaying update dialog", e);
            }
        });
    }

    /**
     * Backward-compatible overload for existing callers
     */
    public void showUpdateDialog(
            @NonNull Activity activity,
            String versionName,
            String changelog,
            boolean forceUpdate,
            String playStoreUrl
    ) {
        showUpdateDialog(activity, versionName, null, changelog, forceUpdate, playStoreUrl);
    }

    /**
     * Opens the app's listing directly in Google Play Store app (or browser fallback)
     */
    public static void openPlayStore(@NonNull Context context, @Nullable String customUrl) {
        String packageName = context.getPackageName();
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + packageName));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
        } catch (ActivityNotFoundException e) {
            String url = (customUrl != null && !customUrl.trim().isEmpty())
                    ? customUrl
                    : "https://play.google.com/store/apps/details?id=" + packageName;
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
        }
    }
}
