package network.lynx.app;

import android.app.Activity;
import android.content.Context;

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

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Random;
import java.util.TimeZone;
import java.util.function.Consumer;

/**
 * DailySpinManager — 5 voluntary spins per UTC day: 1 free + 4 via rewarded ads (AdManager's
 * LUCKY_SPIN placement). Supersedes the previous 3-spin (1 free + 2 ad) system that lived inline
 * inside SpinActivity.
 *
 * Mirrors SpinActivity's proven anti-cheat shape (server-time day key, one atomic RTDB
 * transaction that decides eligibility AND credits the reward together, so a rejected claim
 * never shows an animation promising a reward that doesn't land) but collapses the old
 * two-counter spinFreeUsed/spinAdSpinsUsed schema into a single nested
 * /users/{uid}/spinState/{dayKey, spinsUsedToday, lastSpinTimestamp} node: spin #1 each day is
 * free, spins #2-5 require a watched rewarded ad AND a 15-minute cooldown since the last spin.
 */
public final class DailySpinManager {

    public static final int TOTAL_SPINS_PER_DAY = 5;
    public static final long AD_SPIN_COOLDOWN_MS = 15 * 60 * 1000L;

    /**
     * 8-slice weighted reward table (weights sum to exactly 100). Index
     * {@link #BOOST_JACKPOT_INDEX} carries no LYX — it extends the shared boostExpiresAt field
     * (the same one the Home 2x-boost button and MiningFragment's rate display already read)
     * by {@link #BOOST_JACKPOT_DURATION_MS} instead.
     */
    public static final double[] REWARD_AMOUNTS = {15, 25, 40, 60, 100, 150, 250, 0};
    public static final int[] REWARD_WEIGHTS = {25, 25, 20, 12, 8, 5, 3, 2};
    public static final int BOOST_JACKPOT_INDEX = 7;
    public static final long BOOST_JACKPOT_DURATION_MS = 2 * 60 * 60 * 1000L;

    private static volatile DailySpinManager instance;
    private final Random random = new Random();

    private DailySpinManager() {}

    public static DailySpinManager getInstance() {
        if (instance == null) {
            synchronized (DailySpinManager.class) {
                if (instance == null) instance = new DailySpinManager();
            }
        }
        return instance;
    }

    public interface SpinCallback {
        void onSpinResult(int rewardIndex, double rewardAmount, boolean isBoostJackpot);
        void onRejected(String reason);
        void onError(String reason);
    }

    public static final class State {
        public final int spinsUsedToday;
        public final long lastSpinTimestamp;

        public State(int spinsUsedToday, long lastSpinTimestamp) {
            this.spinsUsedToday = spinsUsedToday;
            this.lastSpinTimestamp = lastSpinTimestamp;
        }

        public int spinsRemaining() {
            return Math.max(0, TOTAL_SPINS_PER_DAY - spinsUsedToday);
        }

        public boolean nextSpinIsFree() {
            return spinsUsedToday == 0;
        }

        public long cooldownRemainingMs(long serverNow) {
            if (nextSpinIsFree() || lastSpinTimestamp <= 0) return 0L;
            return Math.max(0L, AD_SPIN_COOLDOWN_MS - (serverNow - lastSpinTimestamp));
        }
    }

    /** Pure, Firebase-free eligibility decision — mirrors exactly what the RTDB transaction decides. */
    public static final class Decision {
        public final boolean allowed;
        public final int newSpinsUsedToday;

        public Decision(boolean allowed, int newSpinsUsedToday) {
            this.allowed = allowed;
            this.newSpinsUsedToday = newSpinsUsedToday;
        }
    }

    /**
     * @param storedDayKey        day key currently stored server-side (may be stale/absent)
     * @param todayKey            today's server-time-derived UTC date key
     * @param storedSpinsUsed     server-side spins-used count for storedDayKey
     * @param storedLastSpinAt    server-side last-spin timestamp (ms), 0 if none yet today
     * @param serverNow           server time (ms) the attempt is being evaluated at
     * @param requestedAsFreeSpin true if the caller believes this is the free (1st) spin of the day
     */
    public static Decision decide(@Nullable String storedDayKey, @NonNull String todayKey,
                                   int storedSpinsUsed, long storedLastSpinAt, long serverNow,
                                   boolean requestedAsFreeSpin) {
        // A day that doesn't match today's server-derived key is stale - treat it as a fresh
        // day regardless of what the stale counters say (clock-rewind-harmless by construction,
        // same guarantee as the SpinEligibility class this supersedes).
        boolean sameDay = todayKey.equals(storedDayKey);
        int spinsUsed = sameDay ? storedSpinsUsed : 0;
        long lastSpinAt = sameDay ? storedLastSpinAt : 0L;

        if (spinsUsed >= TOTAL_SPINS_PER_DAY) {
            return new Decision(false, spinsUsed);
        }
        boolean isFreeSlot = spinsUsed == 0;
        if (requestedAsFreeSpin != isFreeSlot) {
            // Caller's intent (free vs ad-gated) doesn't match the actual next slot - reject so
            // the caller resyncs instead of silently consuming the wrong kind of spin.
            return new Decision(false, spinsUsed);
        }
        if (!isFreeSlot && (serverNow - lastSpinAt) < AD_SPIN_COOLDOWN_MS) {
            return new Decision(false, spinsUsed);
        }
        return new Decision(true, spinsUsed + 1);
    }

    /** Validates a rolled slice index/amount against the canonical reward table before crediting. */
    public static boolean isValidReward(int index, double amount) {
        if (index < 0 || index >= REWARD_AMOUNTS.length) return false;
        return Double.compare(REWARD_AMOUNTS[index], amount) == 0;
    }

    /** Weighted random slice pick. The transaction below re-validates the result before crediting. */
    public int rollWeightedIndex() {
        int roll = random.nextInt(100);
        int cumulative = 0;
        for (int i = 0; i < REWARD_WEIGHTS.length; i++) {
            cumulative += REWARD_WEIGHTS[i];
            if (roll < cumulative) return i;
        }
        return REWARD_WEIGHTS.length - 1;
    }

    private String serverUtcDayKey(Context context) {
        long serverNow = AntiCheatValidator.getInstance(context).getServerTime();
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        sdf.setTimeZone(TimeZone.getTimeZone("UTC"));
        return sdf.format(new Date(serverNow));
    }

    /** Single-value read of today's spin state (already day-rollover-aware). */
    public void getSpinState(@NonNull Context context, @NonNull Consumer<State> onLoaded) {
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) {
            onLoaded.accept(new State(0, 0));
            return;
        }
        String today = serverUtcDayKey(context);
        FirebaseDatabase.getInstance().getReference("users").child(user.getUid()).child("spinState")
                .addListenerForSingleValueEvent(new com.google.firebase.database.ValueEventListener() {
                    @Override
                    public void onDataChange(@NonNull DataSnapshot snapshot) {
                        String dayKey = snapshot.child("dayKey").getValue(String.class);
                        boolean sameDay = today.equals(dayKey);
                        long spinsUsed = sameDay ? UserDataSanitizer.getLongSafe(snapshot, "spinsUsedToday", 0L) : 0L;
                        long lastSpinAt = sameDay ? UserDataSanitizer.getLongSafe(snapshot, "lastSpinTimestamp", 0L) : 0L;
                        onLoaded.accept(new State((int) spinsUsed, lastSpinAt));
                    }

                    @Override
                    public void onCancelled(@NonNull DatabaseError error) {
                        onLoaded.accept(new State(0, 0));
                    }
                });
    }

    /** Claims the free (1st) spin of the day — no ad involved. */
    public void requestFreeSpin(@NonNull Context context, @NonNull SpinCallback callback) {
        claim(context, true, callback);
    }

    /**
     * Shows a rewarded ad via the shared AdManager state machine (IDLE/LOADING/READY/SHOWING/
     * COOLDOWN); only claims the spin from {@code onRewardEarned} — never on load, show, or
     * early-dismiss, so a skipped/failed ad never grants a spin.
     */
    public void requestAdGatedSpin(@NonNull Activity activity, @NonNull SpinCallback callback) {
        // onAdDismissedFullScreenContent always fires, whether or not the reward was
        // earned — track reward state locally so a post-reward dismiss doesn't also
        // reject the spin that already landed.
        final boolean[] rewardEarned = {false};
        AdManager.getInstance().showRewardedAd(activity, AdManager.RewardedPlacementType.LUCKY_SPIN,
                new AdManager.RewardedAdCallback() {
                    @Override
                    public void onAdShowed() {}

                    @Override
                    public void onRewardEarned(AdManager.RewardedPlacementType placement, double rewardAmount) {
                        rewardEarned[0] = true;
                        claim(activity, false, callback);
                    }

                    @Override
                    public void onAdDismissed() {
                        // Ad closed before onRewardEarned fired — no spin was claimed.
                        // Reset the caller's UI state immediately instead of leaving it stuck.
                        if (!rewardEarned[0]) {
                            callback.onRejected("Watch the full ad to spin");
                        }
                    }

                    @Override
                    public void onAdNotAvailable(String reason) {
                        callback.onError(reason);
                    }

                    @Override
                    public void onAdLoading() {}
                });
    }

    /** The server (economy.js claimSpin) rolls the wheel, enforces limits/cooldown and credits it. */
    private void claim(@NonNull Context context, boolean isFreeSpin, @NonNull SpinCallback callback) {
        if (FirebaseAuth.getInstance().getCurrentUser() == null) {
            callback.onError("Not signed in");
            return;
        }
        final Context app = context.getApplicationContext();
        java.util.Map<String, Object> req = new java.util.HashMap<>();
        req.put("free", isFreeSpin);
        EconomyApi.call("claimSpin", req, new EconomyApi.Callback() {
            @Override
            public void onSuccess(@NonNull java.util.Map<String, Object> r) {
                if (!"OK".equals(EconomyApi.s(r, "status"))) {
                    String msg = EconomyApi.s(r, "message");
                    callback.onRejected(msg != null ? msg : "That spin was already used today.");
                    return;
                }
                int index = (int) EconomyApi.l(r, "index");
                double amount = EconomyApi.d(r, "amount");
                boolean boost = EconomyApi.b(r, "boost");
                try { WalletManager.getInstance(app).refreshBalance(); } catch (Exception ignored) {}
                callback.onSpinResult(index, boost ? 0 : amount, boost);
            }

            @Override
            public void onError(@NonNull String message) {
                callback.onError(message);
            }
        });
    }
}
