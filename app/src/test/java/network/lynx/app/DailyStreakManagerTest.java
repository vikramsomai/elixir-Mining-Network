package network.lynx.app;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * DailyStreakManager.nextReward() and State's cooldown/reset math are the pure
 * (Firebase/Context-free) client-side mirror of what the claimDailyStreak Cloud Function
 * computes server-side: the 5->10->20->40->80->160->320 doubling ladder (capped at 320 LYX),
 * the 20h claim cooldown, and the 48h reset-to-Day-1 window.
 */
public class DailyStreakManagerTest {

    // ==================== Doubling ladder (capped at 320) ====================

    @Test
    public void doublingSequence_doublesThenHoldsAtCap() {
        double reward = DailyStreakManager.START_LYX;
        double[] expected = {10, 20, 40, 80, 160, 320, 320, 320, 320};
        for (double exp : expected) {
            reward = DailyStreakManager.nextReward(reward);
            assertEquals(exp, reward, 0.001);
        }
    }

    @Test
    public void nextReward_neverExceedsCap() {
        assertEquals(320.0, DailyStreakManager.nextReward(160.0), 0.001);
        assertEquals(320.0, DailyStreakManager.nextReward(200.0), 0.001);
        // Users already above the cap from the uncapped era are clamped back to it.
        assertEquals(320.0, DailyStreakManager.nextReward(1000.0), 0.001);
    }

    @Test
    public void nextReward_fromZero_doublesToZero_notUsedAsStartingPoint() {
        // Guards against accidentally seeding the ladder from 0 instead of START_LYX elsewhere.
        assertEquals(0.0, DailyStreakManager.nextReward(0.0), 0.001);
    }

    // ==================== Cooldown boundary (20h) ====================

    @Test
    public void cooldown_justUnder20h_blocksClaim() {
        long now = 1_000_000_000L;
        long lastClaimAt = now - DailyStreakManager.COOLDOWN_MS + 1;
        DailyStreakManager.State state = new DailyStreakManager.State(3, 40.0, lastClaimAt);
        assertTrue(state.cooldownRemainingMs(now) > 0);
    }

    @Test
    public void cooldown_exactlyAt20h_clears() {
        long now = 1_000_000_000L;
        long lastClaimAt = now - DailyStreakManager.COOLDOWN_MS;
        DailyStreakManager.State state = new DailyStreakManager.State(3, 40.0, lastClaimAt);
        assertEquals(0L, state.cooldownRemainingMs(now));
    }

    @Test
    public void cooldown_justOver20h_clears() {
        long now = 1_000_000_000L;
        long lastClaimAt = now - DailyStreakManager.COOLDOWN_MS - 1;
        DailyStreakManager.State state = new DailyStreakManager.State(3, 40.0, lastClaimAt);
        assertEquals(0L, state.cooldownRemainingMs(now));
    }

    // ==================== Reset boundary (48h) ====================

    @Test
    public void reset_justUnder48h_streakContinues() {
        long now = 1_000_000_000L;
        long lastClaimAt = now - DailyStreakManager.RESET_MS + 1;
        DailyStreakManager.State state = new DailyStreakManager.State(5, 80.0, lastClaimAt);
        assertFalse(state.wouldResetIfClaimedNow(now));
        assertEquals(160.0, state.previewClaimAmount(now), 0.001);
    }

    @Test
    public void reset_exactlyAt48h_streakContinues() {
        // Resets only when the elapsed window exceeds RESET_MS, not when it equals it.
        long now = 1_000_000_000L;
        long lastClaimAt = now - DailyStreakManager.RESET_MS;
        DailyStreakManager.State state = new DailyStreakManager.State(5, 80.0, lastClaimAt);
        assertFalse(state.wouldResetIfClaimedNow(now));
        assertEquals(160.0, state.previewClaimAmount(now), 0.001);
    }

    @Test
    public void reset_justOver48h_streakResetsToDayOne() {
        long now = 1_000_000_000L;
        long lastClaimAt = now - DailyStreakManager.RESET_MS - 1;
        DailyStreakManager.State state = new DailyStreakManager.State(5, 80.0, lastClaimAt);
        assertTrue(state.wouldResetIfClaimedNow(now));
        assertEquals(DailyStreakManager.START_LYX, state.previewClaimAmount(now), 0.001);
    }

    @Test
    public void neverClaimed_alwaysResets() {
        DailyStreakManager.State state = new DailyStreakManager.State(0, 0.0, 0L);
        long now = 1_000_000_000L;
        assertTrue(state.wouldResetIfClaimedNow(now));
        assertEquals(DailyStreakManager.START_LYX, state.previewClaimAmount(now), 0.001);
        assertEquals(0L, state.cooldownRemainingMs(now));
    }
}
