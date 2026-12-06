package network.lynx.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;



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
            // Counters reset per UTC day, but the 24h +15% boost must survive midnight:
            // dropping boostUntil here ended a boost earned at 22:00 UTC after only 2h.
            return new DailyBoostMilestoneLogic.State(0, false, p.getLong(KEY_BOOST_UNTIL, 0L));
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
     * Call ONLY after a rewarded 2x-boost ad's onRewardEarned fires (never on early close or
     * load failure). The server (economy.js recordBoostAd) extends the 2x window, counts the
     * day's boosts and grants the 5/5 milestone exactly once; this only mirrors its answer
     * locally for the progress UI.
     */
    public void onBoostCompleted(@Nullable Context ctx) {
        onBoostCompleted(ctx, null);
    }

    public void onBoostCompleted(@Nullable Context ctx, @Nullable Runnable onUpdated) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext();
        EconomyApi.call("recordBoostAd", new EconomyApi.Callback() {
            @Override
            public void onSuccess(@NonNull java.util.Map<String, Object> r) {
                long now = AntiCheatValidator.getInstance(app).getServerTime();
                int watched = (int) EconomyApi.l(r, "watched");
                boolean granted = EconomyApi.b(r, "milestoneGranted");
                long boostUntil = EconomyApi.l(r, "milestoneBoostUntil");
                boolean claimed = watched >= DailyBoostMilestoneLogic.TARGET;
                saveState(app, DailyBoostMilestoneLogic.todayUtc(now),
                        new DailyBoostMilestoneLogic.Result(watched, claimed, boostUntil, granted));
                UserRepository.getInstance().applyServerBoostExpiry(EconomyApi.l(r, "boostExpiresAt"));
                if (granted) {
                    try { WalletManager.getInstance(app).refreshBalance(); } catch (Exception ignored) {}
                    ToastUtils.showSuccess(app, "Milestone unlocked · +250 LYX and +15% rate for 24h");
                }
                if (onUpdated != null) onUpdated.run();
            }

            @Override
            public void onError(@NonNull String message) {
                Log.w(TAG, "recordBoostAd failed: " + message);
                ToastUtils.showInfo(app, message);
                if (onUpdated != null) onUpdated.run();
            }
        });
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