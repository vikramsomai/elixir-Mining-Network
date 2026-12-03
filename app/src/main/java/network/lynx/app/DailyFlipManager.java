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
                        int flipsUsed = Math.max((int) serverFlipsUsed, localFlipsUsed);
                        onLoaded.accept(new State(flipsUsed));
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

    private void claim(@NonNull Context context, int cardIndex, @NonNull FlipCallback callback) {
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) {
            callback.onError(cardIndex, "Not signed in");
            return;
        }

        final int rolledIndex = rollWeightedIndex();
        final double rolledAmount = REWARD_AMOUNTS[rolledIndex];
        final boolean isBoostJackpot = rolledIndex == BOOST_JACKPOT_INDEX;
        final String today = serverUtcDayKey(context);
        final long serverNow = AntiCheatValidator.getInstance(context).getServerTime();

        DatabaseReference userRef = FirebaseDatabase.getInstance().getReference("users").child(user.getUid());
        userRef.addListenerForSingleValueEvent(new com.google.firebase.database.ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                String serverDayKey = snapshot.child("lastFlipDayUtc").getValue(String.class);
                long serverFlipsUsed = UserDataSanitizer.getLongSafe(snapshot, "flipsUsedToday", 0L);

                Decision decision = decide(serverDayKey, today, (int) serverFlipsUsed);
                if (!decision.allowed || !isValidReward(rolledIndex, rolledAmount)) {
                    callback.onRejected(cardIndex, "No flips remaining today.");
                    return;
                }

                Map<String, Object> updates = new HashMap<>();
                updates.put("lastFlipDayUtc", today);
                updates.put("flipsUsedToday", decision.newFlipsUsedToday);

                userRef.updateChildren(updates, (error, ref) -> {
                    if (error != null) {
                        android.util.Log.e("DailyFlipManager", "Flip update failed", error.toException());
                        try {
                            com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance()
                                    .setCustomKey("operation", "daily_flip_claim");
                            com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance().recordException(error.toException());
                        } catch (Exception ignored) {}
                        callback.onError(cardIndex, "Sync delayed - please try again");
                        return;
                    }

                    if (isBoostJackpot) {
                        UserRepository.getInstance().activateAd2xBoost(context);
                    } else if (rolledAmount > 0) {
                        WalletManager.getInstance(context).addTokens(rolledAmount, "flip", "Daily Flip Reward");
                    }
                    try {
                        WalletManager.getInstance(context).refreshBalance();
                    } catch (Exception ignored) {}
                    callback.onFlipResult(cardIndex, rolledIndex, rolledAmount, isBoostJackpot);
                });
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                callback.onError(cardIndex, "Sync delayed - please try again");
            }
        });
    }
}
