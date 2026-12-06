package network.lynx.app;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;

import java.util.Locale;

/**
 * Small, one-time explanations shown right after a session starts:
 *  - First session ever: what is happening, when LYX arrives, what to do tomorrow. New users
 *    who don't understand the 24h loop on day 1 are the ones who uninstall.
 *  - Win-back: the server granted a 2x comeback boost (startSession returned comebackBoost).
 */
public final class SessionStartGuide {

    private static final String PREFS = "session_start_guide";
    /** Set by UserRepository when the last startSession response carried comebackBoost. */
    static volatile boolean pendingComeback = false;

    private SessionStartGuide() {}

    /** Call from a session-started callback, on the UI thread, with a live activity. */
    public static void maybeShow(@NonNull Activity activity) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        UserRepository.UserProfile u = UserRepository.getInstance().getCurrentUser();
        String uid = u != null ? u.uid : null;
        if (uid == null) return;
        double rate = UserRepository.getInstance().getCurrentSessionRate(activity);

        if (pendingComeback) {
            pendingComeback = false;
            SwissDialogs.confirm(activity, "Welcome back: 2x boost on",
                    String.format(Locale.US,
                            "This session mines at double speed (%.1f LYX/hr) for the full 24 hours. "
                                    + "Your LYX is added automatically when it ends.", rate),
                    "Got it", null, true, DialogUtils::dismissSafe);
            return;
        }

        SharedPreferences p = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String key = "first_" + uid;
        if (p.getBoolean(key, false)) return;
        // Only for genuinely new miners: no session has ever been settled for this account.
        if (u.lastSettledSessionStartTime > 0) {
            p.edit().putBoolean(key, true).apply();
            return;
        }
        p.edit().putBoolean(key, true).apply();
        SwissDialogs.confirm(activity, "Your first session is running",
                "You'll earn 500 LYX over the next 24 hours. You can close the app: mining keeps "
                        + "going and the LYX is added to your balance automatically.\n\n"
                        + "Now claim your daily streak while a session is running, invite active "
                        + "friends in Squad, and check Announcements for Weekly & Monthly updates.",
                "View Full Guide", "Got it", true, dialog -> {
                    DialogUtils.dismissSafe(dialog);
                    if (!activity.isFinishing() && !activity.isDestroyed()) {
                        activity.startActivity(new android.content.Intent(activity, EconomyGuideActivity.class));
                    }
                });
    }
}
