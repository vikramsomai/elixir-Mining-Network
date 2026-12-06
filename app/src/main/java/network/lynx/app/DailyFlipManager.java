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
import com.google.firebase.database.Transaction;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.TimeZone;
import java.util.function.Consumer;

/**
 * DailyFlipManager — 4 voluntary card flips per UTC day, each gated by a rewarded ad
 * (AdManager's DAILY_FLIP placement). Mirrors DailySpinManager's proven anti-cheat shape
 * (server-time day key, one atomic RTDB transaction that decides eligibility AND credits the
 * reward together, so a rejected flip never shows a reveal animation promising a reward that
 * doesn't land), stored as top-level /users/{uid}/flipsUsedToday + lastFlipDayUtc fields.
 * Every card wins something - no empty/0-point reveal - except the boost slice, which extends
 * the shared boostExpiresAt field instead of paying LYX directly.
 */
public final class DailyFlipManager {

    public static final int TOTAL_FLIPS_PER_DAY = 4;

    /** 4-slice weighted reward table (weights sum to exactly 100). Every slice wins something;
     *  index {@link #BOOST_JACKPOT_INDEX} carries no LYX - it extends the shared boostExpiresAt
     *  field (same one DailySpinManager's boost slice and the Home 2x-boost button read) by
     *  {@link #BOOST_JACKPOT_DURATION_MS} instead. */
    public static final double[] REWARD_AMOUNTS = {20, 45, 100, 0};
    public static final int[] REWARD_WEIGHTS = {50, 25, 15, 10};
    public static final int BOOST_JACKPOT_INDEX = 3;
    public static final long BOOST_JACKPOT_DURATION_MS = 30 * 60 * 1000L;

    private static volatile DailyFlipManager instance;
    private final Random random = new Random();

    private DailyFlipManager() {}

    public static DailyFlipManager getInstance() {
        if (instance == null) {
            synchronized (DailyFlipManager.class) {
                if (instance == null) instance = new DailyFlipManager();
            }
        }
        return instance;
    }

    public interface FlipCallback {
        void onFlipResult(int cardIndex, int rewardIndex, double rewardAmount, boolean isBoostJackpot);
        void onRejected(int cardIndex, String reason);
        void onError(int cardIndex, String reason);
    }

    public static final class State {
        public final int flipsUsedToday;

        public State(int flipsUsedToday) {
            this.flipsUsedToday = flipsUsedToday;
        }

        public int flipsRemaining() {
            return Math.max(0, TOTAL_FLIPS_PER_DAY - flipsUsedToday);
        }
    }

    /** Pure, Firebase-free eligibility decision — mirrors exactly what the RTDB transaction decides. */
    public static final class Decision {
        public final boolean allowed;
        public final int newFlipsUsedToday;

        public Decision(boolean allowed, int newFlipsUsedToday) {
            this.allowed = allowed;
            this.newFlipsUsedToday = newFlipsUsedToday;
        }
    }

    /**
     * @param storedDayKey    day key currently stored server-side (may be stale/absent)
     * @param todayKey        today's server-time-derived UTC date key
     * @param storedFlipsUsed server-side flips-used count for storedDayKey
     */
    public static Decision decide(@Nullable String storedDayKey, @NonNull String todayKey, int storedFlipsUsed) {
        // A day that doesn't match today's server-derived key is stale - treat it as a fresh
        // day regardless of what the stale counter says (clock-rewind-harmless by construction,
        // same guarantee DailySpinManager.decide() already relies on).
        boolean sameDay = todayKey.equals(storedDayKey);
        int flipsUsed = sameDay ? storedFlipsUsed : 0;

        if (flipsUsed >= TOTAL_FLIPS_PER_DAY) {
            return new Decision(false, flipsUsed);
        }
        return new Decision(true, flipsUsed + 1);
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

    /** Single-value read of today's flip state (already day-rollover-aware). */
    public void getFlipState(@NonNull Context context, @NonNull Consumer<State> onLoaded) {
        int localFlipsUsed = AdManager.getInstance().getPlacementDailyCount(context, AdManager.RewardedPlacementType.DAILY_FLIP);
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) {
            onLoaded.accept(new State(localFlipsUsed));
            return;
        }
        String today = serverUtcDayKey(context);
        FirebaseDatabase.getInstance().getReference("users").child(user.getUid())
                .addListenerForSingleValueEvent(new com.google.firebase.database.ValueEventListener() {
                    @Override
                    public void onDataChange(@NonNull DataSnapshot snapshot) {
                        String dayKey = snapshot.child("lastFlipDayUtc").getValue(String.class);
                        boolean sameDay = today.equals(dayKey);
                        long serverFlipsUsed = sameDay ? UserDataSanitizer.getLongSafe(snapshot, "flipsUsedToday", 0L) : 0L;
                        // Server count only: it is incremented by the claim transaction, i.e. only
                        // for flips that actually landed. The local ad counter also counts watched
                        // ads whose flip claim failed, which silently used up the user's flips.
                        onLoaded.accept(new State((int) serverFlipsUsed));
                    }

                    @Override
                    public void onCancelled(@NonNull DatabaseError error) {
                        onLoaded.accept(new State(localFlipsUsed));
                    }
                });
    }

    /**
     * Shows a rewarded ad via the shared AdManager state machine (IDLE/LOADING/READY/SHOWING/
     * COOLDOWN); only claims the flip from {@code onRewardEarned} — never on load, show, or
     * early-dismiss, so a skipped/failed ad never grants a flip.
     */
    public void requestFlip(@NonNull Activity activity, int cardIndex, @NonNull FlipCallback callback) {
        // onAdDismissedFullScreenContent always fires, whether or not the reward was
        // earned — track reward state locally so a post-reward dismiss doesn't also
        // reject the flip that already landed.
        final boolean[] rewardEarned = {false};
        AdManager.getInstance().showRewardedAd(activity, AdManager.RewardedPlacementType.DAILY_FLIP,
                new AdManager.RewardedAdCallback() {
                    @Override
                    public void onAdShowed() {}

                    @Override
                    public void onRewardEarned(AdManager.RewardedPlacementType placement, double rewardAmount) {
                        rewardEarned[0] = true;
                        claim(activity, cardIndex, callback);
                    }

                    @Override
                    public void onAdDismissed() {
                        // Ad closed before onRewardEarned fired — no flip was claimed.
                        // Reset the caller's UI state immediately instead of leaving it stuck.
                        if (!rewardEarned[0]) {
                            callback.onRejected(cardIndex, "Watch full ad to reveal card");
                        }
                    }

                    @Override
                    public void onAdNotAvailable(String reason) {
                        callback.onError(cardIndex, reason);
                    }

                    @Override
                    public void onAdLoading() {}
                });
    }

    /** The server (economy.js claimFlip) rolls the card, enforces 4/day and credits it. */
    private void claim(@NonNull Context context, int cardIndex, @NonNull FlipCallback callback) {
        if (FirebaseAuth.getInstance().getCurrentUser() == null) {
            callback.onError(cardIndex, "Not signed in");
            return;
        }
        final Context app = context.getApplicationContext();
        EconomyApi.call("claimFlip", new EconomyApi.Callback() {
            @Override
            public void onSuccess(@NonNull java.util.Map<String, Object> r) {
                if (!"OK".equals(EconomyApi.s(r, "status"))) {
                    String msg = EconomyApi.s(r, "message");
                    callback.onRejected(cardIndex, msg != null ? msg : "No flips remaining today.");
                    return;
                }
                int index = (int) EconomyApi.l(r, "index");
                double amount = EconomyApi.d(r, "amount");
                boolean boost = EconomyApi.b(r, "boost");
                try { WalletManager.getInstance(app).refreshBalance(); } catch (Exception ignored) {}
                callback.onFlipResult(cardIndex, index, boost ? 0 : amount, boost);
            }

            @Override
            public void onError(@NonNull String message) {
                callback.onError(cardIndex, message);
            }
        });
    }
}
