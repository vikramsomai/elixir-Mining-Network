package network.lynx.app;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.work.Data;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

/**
 * Starts SmartNotificationService on WorkManager's behalf instead of SmartNotificationReceiver
 * calling Context.startService() directly. The receiver only fires from an AlarmManager
 * PendingIntent scheduled minutes-to-hours ahead specifically so it can run while the app is
 * backgrounded - on API 26+, a plain (non-foreground) Context.startService() call from an app
 * in that state throws BackgroundServiceStartNotAllowedException (an IllegalStateException).
 * WorkManager's own job-execution context is exempt from that restriction, so routing through
 * a Worker is the standard fix rather than trying to start the service directly.
 */
public class SmartNotificationWorker extends Worker {
    private static final String TAG = "SmartNotificationWorker";
    public static final String KEY_NOTIFICATION_TYPE = "notification_type";

    public SmartNotificationWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    @NonNull
    @Override
    public Result doWork() {
        int notificationType = getInputData().getInt(KEY_NOTIFICATION_TYPE, -1);
        try {
            // Run the logic directly on this worker thread. Context.startService() from a
            // background worker is still subject to the API 26+ background-service-start
            // restriction (it threw IllegalStateException), so the notification never posted.
            SmartNotificationService.handle(getApplicationContext(), notificationType);
            return Result.success();
        } catch (Exception e) {
            Log.e(TAG, "Failed to start SmartNotificationService", e);
            try {
                com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance()
                        .setCustomKey("operation", "smart_notification_start");
                com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance().recordException(e);
            } catch (Exception ignored) {}
            return Result.failure();
        }
    }

    public static Data buildInputData(int notificationType) {
        return new Data.Builder().putInt(KEY_NOTIFICATION_TYPE, notificationType).build();
    }
}
