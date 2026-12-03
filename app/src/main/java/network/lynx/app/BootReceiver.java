package network.lynx.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import java.util.concurrent.Executors;

/**
 * BootReceiver — Reschedules background workers after device reboot or app update.
 * Uses goAsync() + background executor so WorkManager SQLite writes never block the
 * main thread during the 10s BroadcastReceiver ANR window on budget devices.
 */
public class BootReceiver extends BroadcastReceiver {
    private static final String TAG = "BootReceiver";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null || intent.getAction() == null) return;

        String action = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action) ||
                Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {

            Log.d(TAG, "Boot/Update received: " + action);
            final Context appContext = context.getApplicationContext();
            final PendingResult pendingResult = goAsync();
            Executors.newSingleThreadExecutor().execute(() -> {
                try {
                    BackgroundNotificationWorker.schedule(appContext);
                    SmartNotificationScheduler.scheduleSmartNotifications(appContext);
                    ActivityCheckWorker.scheduleDaily(appContext);
                    FCMTokenManager.getInstance(appContext).initializeToken();
                    InactivityFomoWorker.schedule(appContext);
                    // Re-arm the session-complete notification from the live server session.
                    SessionNotificationScheduler.syncWithServer(appContext);
                    Log.d(TAG, "All workers rescheduled after boot/update");
                } catch (Throwable t) {
                    Log.e(TAG, "Error rescheduling workers", t);
                } finally {
                    try {
                        pendingResult.finish();
                    } catch (Throwable ignored) {}
                }
            });
        }
    }
}

