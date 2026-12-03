package network.lynx.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.annotation.NonNull;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.MutableData;
import com.google.firebase.database.ServerValue;
import com.google.firebase.database.Transaction;
import com.google.firebase.database.ValueEventListener;

import java.util.Calendar;
import java.util.Locale;
import java.util.TimeZone;

/**
 * WeeklyChallengeManager — Manages the Weekly 5-Session Challenge.
 *
 * Requirements:
 * 1. Resets every Monday 00:00 UTC.
 * 2. Complete 5 Sessions This Week -> +15.0 LYX & Weekly Badge.
 * 3. 5-step segmented progress bar (0/5 to 5/5).
 * 4. Atomic RTDB update credits reward once per week.
 */
public class WeeklyChallengeManager {
    private static final String TAG = "WeeklyChallengeManager";
    private static volatile WeeklyChallengeManager instance;

    public static final int TARGET_SESSIONS = 5;
    public static final double REWARD_LYX = 15.0;

    private static final String PREFS_NAME = "weekly_challenge_prefs";
    private static final String KEY_WEEK_KEY = "wc_week_key";
    private static final String KEY_SESSION_COUNT = "wc_session_count";
    private static final String KEY_CLAIMED = "wc_claimed";

    private final Context context;
    private final SharedPreferences prefs;

    public static class ChallengeStatus {
        public final String weekKey;
        public final int sessionCount;
        public final boolean isClaimed;
        public final String timeRemainingText;

        public ChallengeStatus(String weekKey, int sessionCount, boolean isClaimed, String timeRemainingText) {
            this.weekKey = weekKey;
            this.sessionCount = sessionCount;
            this.isClaimed = isClaimed;
            this.timeRemainingText = timeRemainingText;
        }

        public boolean isCompleted() {
            return sessionCount >= TARGET_SESSIONS;
        }

        public float getProgressFraction() {
            return Math.min(1.0f, (float) sessionCount / TARGET_SESSIONS);
        }
    }

    @FunctionalInterface
    public interface ChallengeCallback {
        void onProgress(ChallengeStatus status, boolean justRewarded);
        default void onError(String message) {}
    }

    private WeeklyChallengeManager(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = this.context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static WeeklyChallengeManager getInstance(Context context) {
        if (instance == null) {
            synchronized (WeeklyChallengeManager.class) {
                if (instance == null) {
                    instance = new WeeklyChallengeManager(context);
                }
            }
        }
        return instance;
    }

    /**
     * Calculates the ISO week key in UTC (e.g. "2026_W48").
     */
    public static String getCurrentWeekKey(long timestampMs) {
        Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US);
        cal.setTimeInMillis(timestampMs);
        cal.setFirstDayOfWeek(Calendar.MONDAY);
        cal.setMinimalDaysInFirstWeek(4);
        int year = cal.getWeekYear();
        int week = cal.get(Calendar.WEEK_OF_YEAR);
        return String.format(Locale.US, "%d_W%02d", year, week);
    }

    /**
     * Returns human-readable time remaining until next Monday 00:00:00 UTC.
     */
    public static String getTimeRemainingText(long nowMs) {
        Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US);
        cal.setTimeInMillis(nowMs);
        cal.setFirstDayOfWeek(Calendar.MONDAY);

        // Advance to next Monday 00:00:00 UTC
        cal.add(Calendar.DAY_OF_YEAR, 1);
        while (cal.get(Calendar.DAY_OF_WEEK) != Calendar.MONDAY) {
            cal.add(Calendar.DAY_OF_YEAR, 1);
        }
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);

        long diffMs = Math.max(0, cal.getTimeInMillis() - nowMs);
        long days = diffMs / (24 * 60 * 60 * 1000L);
        long hours = (diffMs % (24 * 60 * 60 * 1000L)) / (60 * 60 * 1000L);

        if (days > 0) {
            return days + "d " + hours + "h left";
        } else {
            long mins = (diffMs % (60 * 60 * 1000L)) / (60 * 1000L);
            return hours + "h " + mins + "m left";
        }
    }

    public ChallengeStatus getCachedStatus() {
        long now = System.currentTimeMillis();
        String currentWeek = getCurrentWeekKey(now);
        String cachedWeek = prefs.getString(KEY_WEEK_KEY, "");

        int count = 0;
        boolean claimed = false;
        if (currentWeek.equals(cachedWeek)) {
            count = prefs.getInt(KEY_SESSION_COUNT, 0);
            claimed = prefs.getBoolean(KEY_CLAIMED, false);
        }

        return new ChallengeStatus(currentWeek, count, claimed, getTimeRemainingText(now));
    }

    /**
     * Records a completed session and atomically triggers +15 LYX and badge unlock
     * if the user achieves 5/5 this week.
     */
    public void recordCompletedSession(@NonNull String uid, ChallengeCallback callback) {
        long now = System.currentTimeMillis();
        String currentWeek = getCurrentWeekKey(now);

        DatabaseReference userRef = FirebaseDatabase.getInstance().getReference("users").child(uid);
        userRef.runTransaction(new Transaction.Handler() {
            private boolean justRewarded = false;
            private int newCount = 0;
            private boolean isClaimed = false;

            @NonNull
            @Override
            public Transaction.Result doTransaction(@NonNull MutableData currentData) {
                MutableData wcData = currentData.child("weeklyChallenge");
                String week = wcData.child("weekKey").getValue(String.class);
                Long countVal = wcData.child("sessionCount").getValue(Long.class);
                Boolean claimedVal = wcData.child("rewardClaimed").getValue(Boolean.class);

                int count = 0;
                boolean claimed = false;

                if (currentWeek.equals(week)) {
                    count = countVal != null ? countVal.intValue() : 0;
                    claimed = claimedVal != null && claimedVal;
                }

                // Increment session count (capped at TARGET_SESSIONS)
                count = Math.min(TARGET_SESSIONS, count + 1);
                newCount = count;

                wcData.child("weekKey").setValue(currentWeek);
                wcData.child("sessionCount").setValue(count);
                wcData.child("lastSessionAt").setValue(ServerValue.TIMESTAMP);

                // If hit 5 sessions and not yet claimed:
                if (count >= TARGET_SESSIONS && !claimed) {
                    claimed = true;
                    justRewarded = true;
                    wcData.child("rewardClaimed").setValue(true);
                    wcData.child("claimedAt").setValue(ServerValue.TIMESTAMP);

                    // Credit 15.0 LYX. coerceDouble (not getValue(Double.class)) because a
                    // type-mismatched totalcoins (e.g. stored as Long) makes getValue(Double.class)
                    // return null, and the old null->0.0 fallback here overwrote the user's
                    // entire balance with just REWARD_LYX instead of adding to it.
                    double total = UserDataSanitizer.coerceDouble(currentData.child("totalcoins").getValue(), 0.0);
                    currentData.child("totalcoins").setValue(total + REWARD_LYX);

                    double season = UserDataSanitizer.coerceDouble(currentData.child("seasonCoins").getValue(), 0.0);
                    currentData.child("seasonCoins").setValue(season + REWARD_LYX);

                    // Award Weekly Miner Badge
                    currentData.child("badges").child("weekly_miner").setValue(true);
                }

                isClaimed = claimed;
                return Transaction.success(currentData);
            }

            @Override
            public void onComplete(DatabaseError error, boolean committed, DataSnapshot snapshot) {
                if (committed) {
                    prefs.edit()
                            .putString(KEY_WEEK_KEY, currentWeek)
                            .putInt(KEY_SESSION_COUNT, newCount)
                            .putBoolean(KEY_CLAIMED, isClaimed)
                            .apply();

                    if (justRewarded) {
                        LedgerManager.getInstance().writeEntry(uid, LedgerManager.TYPE_WEEKLY_CHALLENGE,
                                REWARD_LYX, "Completed Weekly 5-Session Challenge");
                        try {
                            BadgeService.getInstance(context).unlockBadge(BadgeService.BadgeType.WEEKLY_MINER);
                        } catch (Throwable ignored) {}
                    }

                    if (callback != null) {
                        ChallengeStatus status = new ChallengeStatus(currentWeek, newCount, isClaimed, getTimeRemainingText(now));
                        callback.onProgress(status, justRewarded);
                    }
                } else if (callback != null) {
                    callback.onError(error != null ? error.getMessage() : "Transaction failed");
                }
            }
        });
    }

    /**
     * Syncs weekly challenge state from Firebase RTDB.
     */
    public void syncFromFirebase(@NonNull String uid, ChallengeCallback callback) {
        DatabaseReference wcRef = FirebaseDatabase.getInstance().getReference("users")
                .child(uid).child("weeklyChallenge");

        wcRef.addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                long now = System.currentTimeMillis();
                String currentWeek = getCurrentWeekKey(now);

                String week = snapshot.child("weekKey").getValue(String.class);
                Long countVal = snapshot.child("sessionCount").getValue(Long.class);
                Boolean claimedVal = snapshot.child("rewardClaimed").getValue(Boolean.class);

                int count = 0;
                boolean claimed = false;
                if (currentWeek.equals(week)) {
                    count = countVal != null ? countVal.intValue() : 0;
                    claimed = claimedVal != null && claimedVal;
                }

                prefs.edit()
                        .putString(KEY_WEEK_KEY, currentWeek)
                        .putInt(KEY_SESSION_COUNT, count)
                        .putBoolean(KEY_CLAIMED, claimed)
                        .apply();

                if (callback != null) {
                    ChallengeStatus status = new ChallengeStatus(currentWeek, count, claimed, getTimeRemainingText(now));
                    callback.onProgress(status, false);
                }
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                Log.w(TAG, "Failed to sync weekly challenge: " + error.getMessage());
            }
        });
    }

    public static synchronized void resetInstance() {
        instance = null;
    }
}
