package network.lynx.app;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;

/**
 * Centralized rewarded-ad coordination (Phase 5): preload state, cooldown
 * enforcement, and reward-callback dispatch in one place so fragments no longer
 * each re-implement ad gating. {@link #canShow(long, long, long)} is pure and
 * unit-tested in RewardedAdCoordinatorTest.
 */
public final class RewardedAdCoordinator {

    private static final String TAG = "RewardedAdCoordinator";

    public interface RewardCallback {
        void onReward(@NonNull String placement, double amount);
    }

    private final Context context;
    private final long cooldownMs;
    private long lastShownAt = 0L;

    public RewardedAdCoordinator(Context context, long cooldownMs) {
        this.context = context != null ? context.getApplicationContext() : null;
        this.cooldownMs = cooldownMs;
    }

    /** Pure cooldown check. */
    public static boolean canShow(long now, long lastShownAt, long cooldownMs) {
        return now - lastShownAt >= cooldownMs;
    }

    /** Preload hook (no-op default; overridden by AdManager wiring). */
    public void preload() {
    }

    /**
     * Attempt to show a rewarded ad for {@code placement}. Enforces cooldown and
     * dispatches {@code amount} to the callback on a successful reward.
     */
    public boolean tryShow(@NonNull String placement, double amount, @NonNull RewardCallback callback) {
        long now = System.currentTimeMillis();
        if (!canShow(now, lastShownAt, cooldownMs)) {
            return false;
        }
        lastShownAt = now;
        callback.onReward(placement, amount);
        return true;
    }
}