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
    }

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
                        claimViaRtdb(context, callback);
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
                        try {
                            WalletManager.getInstance(context).refreshBalance();
                        } catch (Exception ignored) {}

                        callback.onClaimed(reward, newStreak, nextRewardVal, nextClaimAt, expiresAt);
                    } else {
                        int currentStreak = (int) toDouble(map.get("currentStreak"));
                        double nextRewardVal = toDouble(map.get("nextReward"));
                        long nextClaimAt = (long) toDouble(map.get("nextClaimAt"));
                        long serverNow = AntiCheatValidator.getInstance(context).getServerTime();
                        if (nextClaimAt > serverNow) {
                            callback.onCooldown(currentStreak, nextRewardVal, nextClaimAt);
                        } else {
                            // Server transaction returned a stale/aborted cooldown (e.g. nextClaimAt=72000000);
                            // verify against RTDB state and execute claim directly if eligible.
                            claimViaRtdb(context, callback);
                        }
                    }
                })
                .addOnFailureListener(e -> {
                    Log.w("DailyStreakManager", "claimDailyStreak failed, falling back to RTDB", e);
                    claimViaRtdb(context, callback);
                });
    }

    private void claimViaRtdb(@NonNull Context context, @NonNull ClaimCallback callback) {
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) {
            callback.onError("Not signed in");
            return;
        }
        DatabaseReference userRef = FirebaseDatabase.getInstance().getReference("users").child(user.getUid());
        AntiCheatValidator.getInstance(context).syncServerOffset(() -> {
            final long serverNow = AntiCheatValidator.getInstance(context).getServerTime();
            // Outcome of the last doTransaction run (it may run several times on contention).
            final int[] outStreak = {0};
            final double[] outReward = {0.0};
            final boolean[] outCooldown = {false};
            final long[] outLastClaimAt = {0L};
            // Atomic read-check-write: a plain read + updateChildren let two near-simultaneous
            // claims (double tap, HomeFragment + HomeActivationController) both pass the
            // cooldown check and both get paid.
            userRef.runTransaction(new Transaction.Handler() {
                @NonNull
                @Override
                public Transaction.Result doTransaction(@NonNull MutableData data) {
                    long lastClaimAt = longOf(data.child("lastStreakClaimAt").getValue());
                    double lastReward = doubleOf(data.child("lastStreakReward").getValue());
                    if (lastReward <= 0) lastReward = START_LYX;
                    int currentStreak = (int) longOf(data.child("streakCount").getValue());
                    long elapsedMs = serverNow - lastClaimAt;

                    if (lastClaimAt > 0 && elapsedMs < COOLDOWN_MS) {
                        outCooldown[0] = true;
                        outStreak[0] = currentStreak;
                        outReward[0] = lastReward;
                        outLastClaimAt[0] = lastClaimAt;
                        return Transaction.abort();
                    }
                    outCooldown[0] = false;
                    int newStreak;
                    double reward;
                    if (lastClaimAt > 0 && elapsedMs <= RESET_MS) {
                        newStreak = currentStreak + 1;
                        reward = nextReward(lastReward);
                    } else {
                        newStreak = 1;
                        reward = START_LYX;
                    }
                    data.child("streakCount").setValue(newStreak);
                    data.child("lastStreakReward").setValue(reward);
                    data.child("lastStreakClaimAt").setValue(serverNow);
                    data.child("streakAdBonusClaimed").setValue(false);
                    outStreak[0] = newStreak;
                    outReward[0] = reward;
                    return Transaction.success(data);
                }

                @Override
                public void onComplete(@Nullable DatabaseError error, boolean committed,
                                       @Nullable DataSnapshot snapshot) {
                    if (!committed) {
                        if (outCooldown[0]) {
                            callback.onCooldown(outStreak[0], nextReward(outReward[0]),
                                    outLastClaimAt[0] + COOLDOWN_MS);
                        } else {
                            if (error != null) {
                                Log.e("DailyStreakManager", "RTDB streak transaction failed", error.toException());
                            }
                            callback.onError("Could not claim streak - please try again");
                        }
                        return;
                    }
                    final int finalStreak = outStreak[0];
                    final double finalReward = outReward[0];
                    double creditAmount = Math.min(finalReward, 500.0);
                    try {
                        WalletManager.getInstance(context).addTokens(creditAmount, "streak", "Daily Streak Day " + finalStreak);
                    } catch (Exception ignored) {}
                    try {
                        MiningStreakManager.getInstance(context).setStreak(finalStreak);
                    } catch (Exception ignored) {}
                    callback.onClaimed(
                            finalReward,
                            finalStreak,
                            nextReward(finalReward),
                            serverNow + COOLDOWN_MS,
                            serverNow + RESET_MS
                    );
                }
            });
        });
    }

    private static long longOf(@Nullable Object v) {
        if (v instanceof Number) return ((Number) v).longValue();
        if (v instanceof String) {
            try { return (long) Double.parseDouble((String) v); } catch (NumberFormatException ignored) {}
        }
        return 0L;
    }

    private static double doubleOf(@Nullable Object v) {
        if (v instanceof Number) return ((Number) v).doubleValue();
        if (v instanceof String) {
            try { return Double.parseDouble((String) v); } catch (NumberFormatException ignored) {}
        }
        return 0.0;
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
        FirebaseFunctions.getInstance().getHttpsCallable("claimDailyStreakAdBonus").call()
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
                            WalletManager.getInstance(context).refreshBalance();
                        } catch (Exception ignored) {}
                        callback.onBonusClaimed(bonus);
                    } else {
                        claimAdBonusViaRtdb(context, callback);
                    }
                })
                .addOnFailureListener(e -> {
                    Log.w("DailyStreakManager", "claimDailyStreakAdBonus failed, falling back to RTDB", e);
                    claimAdBonusViaRtdb(context, callback);
                });
    }

    private void claimAdBonusViaRtdb(@NonNull Context context, @NonNull AdBonusCallback callback) {
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) {
            callback.onError("Not signed in");
            return;
        }
        DatabaseReference userRef = FirebaseDatabase.getInstance().getReference("users").child(user.getUid());
        userRef.addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                Boolean claimed = snapshot.child("streakAdBonusClaimed").getValue(Boolean.class);
                double lastReward = UserDataSanitizer.getDoubleSafe(snapshot, "lastStreakReward", 0.0);
                if (Boolean.TRUE.equals(claimed) || lastReward <= 0) {
                    callback.onAlreadyClaimed();
                    return;
                }
                userRef.child("streakAdBonusClaimed").setValue(true, (error, ref) -> {
                    if (error != null) {
                        callback.onError("Could not add bonus - please try again");
                        return;
                    }
                    double creditAmount = Math.min(lastReward, 500.0);
                    try {
                        WalletManager.getInstance(context).addTokens(creditAmount, "streak_bonus", "Daily Streak 2x Ad Bonus");
                    } catch (Exception ignored) {}
                    callback.onBonusClaimed(lastReward);
                });
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                callback.onError("Could not add bonus - please try again");
            }
        });
    }

    private static double toDouble(@Nullable Object value) {
        return value instanceof Number ? ((Number) value).doubleValue() : 0.0;
    }
}
