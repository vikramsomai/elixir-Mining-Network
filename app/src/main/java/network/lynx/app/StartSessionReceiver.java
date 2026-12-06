package network.lynx.app;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import androidx.annotation.NonNull;
import androidx.core.app.NotificationManagerCompat;

import com.google.firebase.auth.FirebaseAuth;

/**
 * "Start next session" action on the session-complete notification: starts the next 24h
 * session on the server (economy.js startSession, which also settles the finished one)
 * without opening the app.
 */
public class StartSessionReceiver extends BroadcastReceiver {

    public static final String ACTION = "network.lynx.app.START_SESSION";
    public static final String EXTRA_NOTIFICATION_ID = "notificationId";

    /** Notification action that fires this receiver. */
    public static PendingIntent pendingIntent(@NonNull Context ctx, int notificationId) {
        Intent i = new Intent(ctx, StartSessionReceiver.class).setAction(ACTION);
        i.putExtra(EXTRA_NOTIFICATION_ID, notificationId);
        return PendingIntent.getBroadcast(ctx, 7000 + notificationId, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !ACTION.equals(intent.getAction())) return;
        Context app = context.getApplicationContext();
        int notifId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, -1);
        if (notifId != -1) NotificationManagerCompat.from(app).cancel(notifId);
        if (FirebaseAuth.getInstance().getCurrentUser() == null) {
            openApp(app);
            return;
        }
        final PendingResult pending = goAsync();
        UserRepository.getInstance().startNewCloudSession(app, 0.0, new UserRepository.SessionStartCallback() {
            @Override
            public void onStarted(long start, long end, double settledLyx) {
                try {
                    DailyMiningActivationManager.getInstance(app).activateDailyMining();
                    SessionNotificationScheduler.scheduleSessionEnd(app);
                    AnalyticsManager.getInstance(app).logSessionStart();
                    NotificationHelper.getInstance(app).showSessionStarted();
                    LynxWidgetProvider.updateAll(app);
                } catch (Exception ignored) {
                } finally {
                    pending.finish();
                }
            }

            @Override
            public void onError(Exception e) {
                // Already running (e.g. started on another device) or offline: open the app.
                try {
                    openApp(app);
                } finally {
                    pending.finish();
                }
            }
        });
    }

    private static void openApp(Context app) {
        Intent open = new Intent(app, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        open.putExtra("target_tab", R.id.navMining);
        try {
            app.startActivity(open);
        } catch (Exception ignored) {
            // Background activity starts can be blocked; the user can tap the app instead.
        }
    }
}
