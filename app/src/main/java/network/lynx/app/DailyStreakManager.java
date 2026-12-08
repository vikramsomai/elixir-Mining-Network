package network.lynx.app;

import android.app.Activity;
import android.content.Context;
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
import com.google.firebase.database.Transaction;
import com.google.firebase.database.ValueEventListener;
import com.google.firebase.functions.FirebaseFunctions;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

/**
 * DailyStreakManager — client wrapper around the server-authoritative "Daily Doubling Streak"
 * (5 -> 10 -> 20 -> 40 -> 80 -> ... LYX, doubling every consecutive claim with no upper cap -
 * an active user's reward keeps growing the longer the streak runs - resets to 5 after 48h idle).
 *
 * Unlike the old StreakManager, no eligibility decision or totalcoins credit happens on-device
 * at all - cooldown/doubling/reset and the credit itself live entirely inside the
 * claimDailyStreak Callable Cloud Function (serverNow = Date.now(), one atomic RTDB
 * transaction). This class only renders what the server already decided, plus a cheap local
 * read of the last-known state for the card's initial paint before a claim is attempted.
 */
public final class DailyStreakManager {

    public static final double START_LYX = 5.0;
    public static final long COOLDOWN_MS = 20L * 60L * 60L * 1000L;
    public static final long RESET_MS = 48L * 60L * 60L * 1000L;

    private static volatile DailyStreakManager instance;

    private DailyStreakManager() {}

    public static DailyStreakManager getInstance() {
        if (instance == null) {
            synchronized (DailyStreakManager.class) {
                if (instance == null) instance = new DailyStreakManager();
            }
        }
        return instance;
    }

    /** Highest reward the doubling ladder reaches (mirrors STREAK_MAX_LYX server-side). */
    public static final double MAX_LYX = 320.0;

    /** Pure doubling-ladder step, mirrors exactly what claimDailyStreak computes server-side:
     *  doubles each claim, capped at {@link #MAX_LYX}. */
    public static double nextReward(double lastReward) {
        return Math.min(lastReward * 2.0, MAX_LYX);
    }

    /** Last-known local mirror of server state, for the card's initial paint only. */
    public static final class State {
        public final int streakCount;
        public final double lastStreakReward;
        public final long lastStreakClaimAt;

        public State(int streakCount, double lastStreakReward, long lastStreakClaimAt) {
            this.streakCount = streakCount;
            this.lastStreakReward = lastStreakReward;
            this.lastStreakClaimAt = lastStreakClaimAt;
        }

        /** True if claiming right now (per this stale local snapshot) would reset to Day 1. */
        public boolean wouldResetIfClaimedNow(long now) {
            return lastStreakClaimAt <= 0 || (now - lastStreakClaimAt) > RESET_MS;
        }

        /** What a claim right now would pay, per this stale local snapshot - display preview only. */
        public double previewClaimAmount(long now) {
            if (wouldResetIfClaimedNow(now)) return START_LYX;
            return nextReward(lastStreakReward > 0 ? lastStreakReward : START_LYX);
        }

        public long cooldownRemainingMs(long now) {
            if (lastStreakClaimAt <= 0) return 0L;
            return Math.max(0L, COOLDOWN_MS - (now - lastStreakClaimAt));
        }
    }

    /** Single-value read of the last-known streak state (already day-rollover-aware via now). */
    public void getState(@NonNull Context context, @NonNull Consumer<State> onLoaded) {
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) {
            onLoaded.accept(new State(0, 0.0, 0L));
            return;
        }
        AntiCheatValidator.getInstance(context).syncServerOffset(() ->
                FirebaseDatabase.getInstance().getReference("users").child(user.getUid())
                        .addListenerForSingleValueEvent(new ValueEventListener() {
                            @Override
                            public void onDataChange(@NonNull DataSnapshot snapshot) {
                                int streakCount = (int) UserDataSanitizer.getLongSafe(snapshot, "streakCount", 0L);
                                double lastReward = UserDataSanitizer.getDoubleSafe(snapshot, "lastStreakReward", 0.0);
                                long lastClaimAt = UserDataSanitizer.getLongSafe(snapshot, "lastStreakClaimAt", 0L);
                                Log.d("DailyStreakManager", "getState: streak=" + streakCount + " lastReward=" + lastReward + " lastClaimAt=" + lastClaimAt + " serverNow=" + AntiCheatValidator.getInstance(context).getServerTime());
                                onLoaded.accept(new State(streakCount, lastReward, lastClaimAt));
                            }

                            @Override
                            public void onCancelled(@NonNull DatabaseError error) {
                                onLoaded.accept(new State(0, 0.0, 0L));
                            }
                        }));
    }

    public interface ClaimCallback {
        void onClaimed(double reward, int newStreak, double nextReward, long nextClaimAt, long expiresAt);
        void onCooldown(int currentStreak, double nextReward, long nextClaimAt);
        void onError(String reason);

        /** Server refused: today's 24h session isn't running yet (claimDailyStreak NEED_SESSION). */
        default void onNeedSession(int currentStreak, double reward) {
            onError(NEED_SESSION_MESSAGE);
        }
    }

    public static final String NEED_SESSION_MESSAGE =
            "Start today's mining session to unlock your streak reward.";

    /** Calls the claimDailyStreak Callable first, with RTDB fallback if the server
     *  transaction aborts (e.g. legacy null lastStreakClaimAt or App Check / function failure). */
    public void claim(@NonNull Context context, @NonNull ClaimCallback callback) {
        if (FirebaseAuth.getInstance().getCurrentUser() == null) {
            callback.onError("Not signed in");
            return;
        }
        FirebaseFunctions.getInstance().getHttpsCallable("claimDailyStreak").call()
                .addOnSuccessListener(result -> {
                    Object data = result.getData();
                    if (!(data instanceof Map)) {
                        callback.onError("Could not claim streak - please try again");
                        return;
                    }
                    @SuppressWarnings("unchecked")
                    Map<String, Object> map = (Map<String, Object>) data;
                    String status = String.valueOf(map.get("status"));
                    if ("CLAIMED".equals(status)) {
                        double reward = toDouble(map.get("reward"));
                        int newStreak = (int) toDouble(map.get("newStreak"));
                        double nextRewardVal = toDouble(map.get("nextReward"));
                        long nextClaimAt = (long) toDouble(map.get("nextClaimAt"));
                        long expiresAt = (long) toDouble(map.get("expiresAt"));

                        try {
                            MiningStreakManager.getInstance(context).setStreak(newStreak);
                        } catch (Exception ignored) {}
                        // Server pays any streak milestone this claim reached (exactly once).
                        EconomyApi.fire("claimStreakMilestones");
                        try {
                            UserRepository.getInstance().setLastActiveAt(System.currentTimeMillis(), true);
                        } catch (Exception ignored) {}
                        try {
                            WalletManager.getInstance(context).refreshBalance();
                        } catch (Exception ignored) {}

                        callback.onClaimed(reward, newStreak, nextRewardVal, nextClaimAt, expiresAt);
                    } else if ("NEED_SESSION".equals(status)) {
                        callback.onNeedSession((int) toDouble(map.get("currentStreak")),
                                toDouble(map.get("nextReward")));
                    } else {
                        int currentStreak = (int) toDouble(map.get("currentStreak"));
                        double nextRewardVal = toDouble(map.get("nextReward"));
                        long nextClaimAt = (long) toDouble(map.get("nextClaimAt"));
                        long serverNow = AntiCheatValidator.getInstance(context).getServerTime();
                        if (nextClaimAt > serverNow) {
                            callback.onCooldown(currentStreak, nextRewardVal, nextClaimAt);
                        } else {
                            callback.onError("Could not claim streak - please try again");
                        }
                    }
                })
                .addOnFailureListener(e -> {
                    Log.w("DailyStreakManager", "claimDailyStreak failed", e);
                    callback.onError("Could not claim streak - please try again");
                });
    }

    public interface AdBonusCallback {
        void onBonusClaimed(double bonus);
        void onAlreadyClaimed();
        void onError(String reason);
    }

    /**
     * Shows a rewarded ad via the shared AdManager state machine; only calls the ad-bonus
     * Callable from onRewardEarned — never on load, show, or early-dismiss, so a skipped/
     * failed ad never doubles the claim.
     */
    public void requestAdGatedDouble(@NonNull Activity activity, @NonNull AdBonusCallback callback) {
        final boolean[] rewardEarned = {false};
        AdManager.getInstance().showRewardedAd(activity, AdManager.RewardedPlacementType.DAILY_STREAK_2X,
                new AdManager.RewardedAdCallback() {
                    @Override
                    public void onAdShowed() {}

                    @Override
                    public void onRewardEarned(AdManager.RewardedPlacementType placement, double rewardAmount) {
                        rewardEarned[0] = true;
                        claimAdBonus(activity, callback);
                    }

                    @Override
                    public void onAdDismissed() {
                        if (!rewardEarned[0]) {
                            callback.onError("Watch the full ad to double today's claim");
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

    private void claimAdBonus(@NonNull Context context, @NonNull AdBonusCallback callback) {
        if (FirebaseAuth.getInstance().getCurrentUser() == null) {
            callback.onError("Not signed in");
            return;
        }
        final java.util.Map<String, Object> payload = adBonusPayload();
        FirebaseFunctions.getInstance().getHttpsCallable("claimDailyStreakAdBonus").call(payload)
                .addOnSuccessListener(result -> {
                    Object data = result.getData();
                    if (!(data instanceof Map)) {
                        callback.onError("Unexpected response");
                        return;
                    }
                    @SuppressWarnings("unchecked")
                    Map<String, Object> map = (Map<String, Object>) data;
                    String status = String.valueOf(map.get("status"));
                    Log.d("DailyStreakManager", "claimDailyStreak response: " + map);
                    if ("CLAIMED".equals(status)) {
                        double bonus = toDouble(map.get("bonus"));
                        try {
                            UserRepository.getInstance().setLastActiveAt(System.currentTimeMillis(), true);
                        } catch (Exception ignored) {}
                        try {
                            WalletManager.getInstance(context).refreshBalance();
                        } catch (Exception ignored) {}
                        callback.onBonusClaimed(bonus);
                    } else {
                        callback.onAlreadyClaimed();
                    }
                })
                .addOnFailureListener(e -> {
                    AdRewardVerifier.restore(payload);
                    Log.w("DailyStreakManager", "claimDailyStreakAdBonus failed", e);
                    callback.onError("Could not add bonus - please try again");
                });
    }

    private static double toDouble(@Nullable Object value) {
        return value instanceof Number ? ((Number) value).doubleValue() : 0.0;
    }

    /** Carries the rewarded ad's verification nonce (AdRewardVerifier / adVerify.js). */
    private static java.util.Map<String, Object> adBonusPayload() {
        java.util.Map<String, Object> data = new java.util.HashMap<>();
        AdRewardVerifier.attach("claimDailyStreakAdBonus", data);
        return data;
    }
}
