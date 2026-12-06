package network.lynx.app;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.view.View;
import android.widget.RemoteViews;

import androidx.annotation.NonNull;

import java.util.Locale;

/**
 * Home-screen widget: LYX balance, a live countdown of the running 24h session (a
 * Chronometer, so it ticks without waking the app) and a one-tap "Start 24h session" once
 * the session has ended. State is cached by {@link #saveState} whenever user data changes.
 */
public class LynxWidgetProvider extends AppWidgetProvider {

    private static final String PREFS = "lynx_widget";

    /** Called from UserRepository on every user-data change; redraws only on real changes. */
    public static void saveState(@NonNull Context ctx, double balance, long sessionEndAt, boolean active) {
        SharedPreferences p = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long end = active ? sessionEndAt : 0L;
        String bal = String.format(Locale.US, "%.2f", balance);
        if (bal.equals(p.getString("balance", null)) && p.getLong("end", -1L) == end) return;
        p.edit().putString("balance", bal).putLong("end", end).apply();
        updateAll(ctx);
    }

    public static void updateAll(@NonNull Context ctx) {
        Context app = ctx.getApplicationContext();
        AppWidgetManager mgr = AppWidgetManager.getInstance(app);
        int[] ids = mgr.getAppWidgetIds(new ComponentName(app, LynxWidgetProvider.class));
        if (ids == null || ids.length == 0) return;
        for (int id : ids) mgr.updateAppWidget(id, build(app));
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager mgr, int[] ids) {
        for (int id : ids) mgr.updateAppWidget(id, build(context.getApplicationContext()));
    }

    private static RemoteViews build(Context app) {
        SharedPreferences p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        RemoteViews v = new RemoteViews(app.getPackageName(), R.layout.widget_lynx);

        String bal = p.getString("balance", null);
        v.setTextViewText(R.id.widgetBalance, bal != null ? bal + " LYX" : "Lynx Network");

        long end = p.getLong("end", 0L);
        long remaining = end - System.currentTimeMillis();
        if (remaining > 0) {
            v.setTextViewText(R.id.widgetStatus, "Mining · ");
            v.setViewVisibility(R.id.widgetCountdown, View.VISIBLE);
            v.setChronometer(R.id.widgetCountdown, SystemClock.elapsedRealtime() + remaining, null, true);
            v.setChronometerCountDown(R.id.widgetCountdown, true);
            v.setViewVisibility(R.id.widgetStart, View.GONE);
        } else {
            v.setTextViewText(R.id.widgetStatus, end > 0 ? "Session complete" : "Not mining");
            v.setViewVisibility(R.id.widgetCountdown, View.GONE);
            v.setViewVisibility(R.id.widgetStart, View.VISIBLE);
            v.setOnClickPendingIntent(R.id.widgetStart, StartSessionReceiver.pendingIntent(app, -1));
        }

        Intent open = new Intent(app, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        open.putExtra("target_tab", R.id.navMining);
        v.setOnClickPendingIntent(R.id.widgetRoot, PendingIntent.getActivity(app, 8801, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        return v;
    }
}
