package network.lynx.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.MutableData;
import com.google.firebase.database.ServerValue;
import com.google.firebase.database.Transaction;

import java.util.HashMap;
import java.util.Map;

/**
 * Voluntary Daily Boost Milestone (0/5 -> 5/5).
 *
 * Each completed, user-initiated 2x boost rewarded ad calls {@link #onBoostCompleted(Context)}.
 * The first time 5 ads are completed in a UTC server day, the user is credited
 * +250 LYX (atomically to totalcoins + seasonCoins via WalletManager) and a 24h
 * +15% in-app rate multiplier is activated. State resets cleanly on the next
 * server day. Virtual in-app currency only; no monetary or chance-based logic.
 */
public final class DailyBoostMilestoneManager {
    private static final String TAG = "DailyBoostMilestone";
    private static final String PREFS = "daily_boost_milestone";
    private static final String KEY_DAY = "day_key";
    private static final String KEY_WATCHED = "watched_today";
    private static final String KEY_CLAIMED = "claimed_today";
    private static final String KEY_BOOST_UNTIL = "boost_until";

    private static volatile DailyBoostMilestoneManager instance;

    private DailyBoostMilestoneManager() {}

    public static DailyBoostMilestoneManager getInstance() {
        if (instance == null) {
            synchronized (DailyBoostMilestoneManager.class) {
                if (instance == null) instance = new DailyBoostMilestoneManager();
            }
        }
        return instance;
    }

    public static DailyBoostMilestoneManager getInstance(@Nullable Context ctx) {
        return getInstance();
    }

    private SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Loads today's state, resetting if the stored day is not the current UTC day. */
    private DailyBoostMilestoneLogic.State loadState(Context ctx, long now) {
        SharedPreferences p = prefs(ctx);
        String today = DailyBoostMilestoneLogic.todayUtc(now);
        String storedDay = p.getString(KEY_DAY, "");
        if (!today.equals(storedDay)) {
            return new DailyBoostMilestoneLogic.State(0, false, 0L);
        }
        return new DailyBoostMilestoneLogic.State(
                p.getInt(KEY_WATCHED, 0),
                p.getBoolean(KEY_CLAIMED, false),
                p.getLong(KEY_BOOST_UNTIL, 0L));
    }

    private void saveState(Context ctx, String dayKey, DailyBoostMilestoneLogic.Result r) {
        prefs(ctx).edit()
                .putString(KEY_DAY, dayKey)
                .putInt(KEY_WATCHED, r.watched)
                .putBoolean(KEY_CLAIMED, r.claimed)
                .putLong(KEY_BOOST_UNTIL, r.boostUntil)
                .apply();
    }

    /**
     * Call ONLY after a rewarded ad's onUserEarnedReward fires (never on early
     * close or load failure). Applies progression and grants the milestone once.
     */
    public void onBoostCompleted(@Nullable Context ctx) {
        if (ctx == null) return;
        long now = AntiCheatValidator.getInstance(ctx).getServerTime();
        String today = DailyBoostMilestoneLogic.todayUtc(now);

        DailyBoostMilestoneLogic.State state = loadState(ctx, now);
        DailyBoostMilestoneLogic.Result result = DailyBoostMilestoneLogic.onBoostCompleted(state, now);
        saveState(ctx, today, result);

        mirrorToFirebase(ctx, today, result);

        if (result.milestoneGranted) {
            // currentStreak/watched/claimed above all live only in local SharedPreferences, so
            // clearing app data (or reinstalling) resets "claimed_today" to false and would
            // re-trigger this same milestone the next time 5 ads are watched that day. Gate the
            // actual +25 LYX payout on a server-side "already claimed for this UTC day" record,
            // same pattern as MiningStreakManager's milestone bonus, so a local-state reset
            // can't re-pay a milestone already credited server-side.
            FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
            if (user == null) return;
            DatabaseReference claimRef = FirebaseDatabase.getInstance().getReference("users")
                    .child(user.getUid()).child("claimedDailyBoostMilestones").child(today);

            claimRef.runTransaction(new Transaction.Handler() {
                @NonNull
                @Override
                public Transaction.Result doTransaction(@NonNull MutableData currentData) {
                    if (currentData.getValue() != null) {
                        return Transaction.abort(); // already claimed server-side for this day
                    }
                    currentData.setValue(ServerValue.TIMESTAMP);
                    return Transaction.success(currentData);
                }

                @Override
                public void onComplete(@Nullable DatabaseError error, boolean committed, @Nullable DataSnapshot snapshot) {
                    if (error != null) {
                        Log.e(TAG, "Daily boost milestone claim transaction failed", error.toException());
                        return;
                    }
                    if (!committed) {
                        Log.d(TAG, "Daily boost milestone for " + today + " already claimed server-side, skipping duplicate credit.");
                        return;
                    }

                    // Atomically credit +250 LYX to totalcoins AND seasonCoins.
                    WalletManager.getInstance(ctx).addTokens(
                            DailyBoostMilestoneLogic.REWARD_LYX,
                            "daily_milestone_5",
                            "Daily Boost Milestone (5/5)");
                    ToastUtils.showSuccess(ctx, "Milestone unlocked! +250 LYX and +15% rate for 24h");
                    Log.d(TAG, "Milestone granted: +250 LYX, +15% for 24h");
                }
            });
        }
    }

    private void mirrorToFirebase(Context ctx, String today, DailyBoostMilestoneLogic.Result r) {
        try {
            FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
            if (user == null) return;
            DatabaseReference ref = FirebaseDatabase.getInstance().getReference("users").child(user.getUid());
            Map<String, Object> updates = new HashMap<>();
            updates.put("lastBoostMilestoneDay", today);
            updates.put("dailyBoostAdsWatched", r.watched);
            updates.put("dailyMilestone5Claimed", r.claimed);
            updates.put("dailyMilestoneBoostUntil", r.boostUntil);
            ref.updateChildren(updates);
        } catch (Exception e) {
            Log.w(TAG, "mirrorToFirebase error: " + e.getMessage());
        }
    }

    public int getWatchedToday(@Nullable Context ctx) {
        if (ctx == null) return 0;
        return loadState(ctx, AntiCheatValidator.getInstance(ctx).getServerTime()).watched;
    }

    public boolean isClaimedToday(@Nullable Context ctx) {
        if (ctx == null) return false;
        return loadState(ctx, AntiCheatValidator.getInstance(ctx).getServerTime()).claimed;
    }

    public long getBoostUntil(@Nullable Context ctx) {
        if (ctx == null) return 0L;
        return loadState(ctx, AntiCheatValidator.getInstance(ctx).getServerTime()).boostUntil;
    }

    public int getFilledSegments(@Nullable Context ctx) {
        return DailyBoostMilestoneLogic.filledSegments(getWatchedToday(ctx));
    }

    /** Effective rate multiplier from the 24h Daily Pro boost (1.15 or 1.0). */
    public double getMultiplier(@Nullable Context ctx, long now) {
        if (ctx == null) return 1.0;
        return DailyBoostMilestoneLogic.multiplierFor(getBoostUntil(ctx), now);
    }

    public boolean isProActive(@Nullable Context ctx) {
        return ctx != null && getBoostUntil(ctx) > AntiCheatValidator.getInstance(ctx).getServerTime();
    }

    public static void resetInstance() {
        instance = null;
    }
}