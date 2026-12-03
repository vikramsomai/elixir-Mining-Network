package network.lynx.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;

public class SmartNotificationReceiver extends BroadcastReceiver {
    private static final String TAG = "SmartNotificationReceiver";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;

        int notificationType = intent.getIntExtra("notification_type", -1);
        Log.d(TAG, "Smart notification triggered for type: " + notificationType);

        // This receiver fires from an AlarmManager PendingIntent scheduled well ahead of time,
        // specifically meant to run while the app is backgrounded. A plain
        // context.startService() call in that state throws
        // BackgroundServiceStartNotAllowedException on API 26+ - route through WorkManager,
        // whose job-execution context is exempt from that restriction, instead.
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(SmartNotificationWorker.class)
                .setInputData(SmartNotificationWorker.buildInputData(notificationType))
                .build();
        WorkManager.getInstance(context.getApplicationContext()).enqueue(request);
    }
}
