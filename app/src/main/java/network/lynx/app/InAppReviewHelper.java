package network.lynx.app;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.annotation.NonNull;

import com.google.android.gms.tasks.Task;
import com.google.android.play.core.review.ReviewInfo;
import com.google.android.play.core.review.ReviewManager;
import com.google.android.play.core.review.ReviewManagerFactory;

/**
 * InAppReviewHelper — Manages Google Play In-App Review prompt.
 *
 * Policy Compliance:
 * - Triggered silently ONLY at organic celebration milestones:
 *   1. streakCount == 3 (consistent daily check-in)
 *   2. Viewing a "Paid" redemption in Payout History
 * - NEVER triggered on cold app launch
 * - NEVER incentivized with LYX points or coins
 * - Rate-limited to request review at most once every 30 days
 */
public class InAppReviewHelper {
    private static final String TAG = "InAppReviewHelper";
    private static final String PREF_NAME = "play_review_prefs";
    private static final String KEY_LAST_REVIEW_TIME = "last_review_prompt_time";
    private static final long COOLDOWN_DAYS_MS = 30L * 24L * 60L * 60L * 1000L; // 30 days

    public static void requestReviewIfEligible(@NonNull Activity activity, @NonNull String triggerReason) {
        if (activity.isFinishing() || activity.isDestroyed()) return;

        SharedPreferences prefs = activity.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        long lastTime = prefs.getLong(KEY_LAST_REVIEW_TIME, 0L);
        if (System.currentTimeMillis() - lastTime < COOLDOWN_DAYS_MS) {
            Log.d(TAG, "In-app review suppressed by 30-day cooldown.");
            return;
        }

        Log.d(TAG, "Requesting Google Play In-App Review for trigger: " + triggerReason);

        try {
            ReviewManager manager = ReviewManagerFactory.create(activity);
            Task<ReviewInfo> request = manager.requestReviewFlow();
            request.addOnCompleteListener(task -> {
                if (task.isSuccessful() && task.getResult() != null) {
                    ReviewInfo reviewInfo = task.getResult();
                    Task<Void> flow = manager.launchReviewFlow(activity, reviewInfo);
                    flow.addOnCompleteListener(flowTask -> {
                        // The flow has finished. The API does not indicate whether the user
                        // reviewed or not, or even whether the review dialog was shown.
                        prefs.edit().putLong(KEY_LAST_REVIEW_TIME, System.currentTimeMillis()).apply();
                        Log.d(TAG, "In-app review flow completed for trigger: " + triggerReason);
                    });
                } else {
                    Log.w(TAG, "In-app review request failed or skipped: " +
                            (task.getException() != null ? task.getException().getMessage() : "unknown"));
                }
            });
        } catch (Exception e) {
            Log.e(TAG, "Error invoking In-App Review", e);
        }
    }
}
