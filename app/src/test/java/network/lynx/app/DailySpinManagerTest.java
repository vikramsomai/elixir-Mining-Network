package network.lynx.app;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * DailySpinManager.decide() is the pure (Firebase/Context-free) core of the spin-claim RTDB
 * transaction, covering the 5/day cap, UTC day-key rollover reset, the 15-minute ad-spin
 * cooldown, and the reward-table weight invariant. Mirrors SpinEligibilityTest's style for the
 * system this supersedes.
 */
public class DailySpinManagerTest {

    private static final long MIN_MS = 60_000L;

    // ==================== Daily cap ====================

    @Test
    public void freshDay_firstSpin_mustBeRequestedAsFree() {
        DailySpinManager.Decision d = DailySpinManager.decide(
                null, "2026-11-29", 0, 0L, 1_000_000_000L, true);
        assertTrue(d.allowed);
        assertEquals(1, d.newSpinsUsedToday);
    }

    @Test
    public void freshDay_requestingAdSpinBeforeFreeSpinUsed_isRejected() {
        // Spin #1 of the day is always the free slot - an ad-gated request for it must resync.
        DailySpinManager.Decision d = DailySpinManager.decide(
                null, "2026-11-29", 0, 0L, 1_000_000_000L, false);
        assertFalse(d.allowed);
        assertEquals(0, d.newSpinsUsedToday);
    }

    @Test
    public void fifthSpin_allowedWithCooldownElapsed() {
        long now = 1_000_000_000L;
        DailySpinManager.Decision d = DailySpinManager.decide(
                "2026-11-29", "2026-11-29", 4, now - DailySpinManager.AD_SPIN_COOLDOWN_MS - 1, now, false);
        assertTrue(d.allowed);
        assertEquals(5, d.newSpinsUsedToday);
    }

    @Test
    public void sixthSpinAttempt_dailyCapRejects() {
        long now = 1_000_000_000L;
        DailySpinManager.Decision d = DailySpinManager.decide(
                "2026-11-29", "2026-11-29", 5, now - DailySpinManager.AD_SPIN_COOLDOWN_MS - 1, now, false);
        assertFalse(d.allowed);
        assertEquals(5, d.newSpinsUsedToday);
    }

    // ==================== UTC day rollover ====================

    @Test
    public void mismatchedStoredDayKey_treatedAsFreshDay_evenIfCountersLookUsedUp() {
        // Stale counters from yesterday (or a clock-rewound client) must not block today's free spin.
        DailySpinManager.Decision d = DailySpinManager.decide(
                "2026-11-28", "2026-11-29", 5, 1_000_000_000L, 1_000_100_000L, true);
        assertTrue(d.allowed);
        assertEquals(1, d.newSpinsUsedToday);
    }

    @Test
    public void nullStoredDayKey_treatedAsFreshDay() {
        DailySpinManager.Decision d = DailySpinManager.decide(
                null, "2026-11-29", 3, 1_000_000_000L, 1_000_100_000L, true);
        assertTrue(d.allowed);
        assertEquals(1, d.newSpinsUsedToday);
    }

    // ==================== 15-minute ad-spin cooldown ====================

    @Test
    public void adSpin_cooldownNotElapsed_isRejected() {
        long now = 1_000_000_000L;
        long lastSpinAt = now - (DailySpinManager.AD_SPIN_COOLDOWN_MS - MIN_MS); // 1 minute short
        DailySpinManager.Decision d = DailySpinManager.decide(
                "2026-11-29", "2026-11-29", 1, lastSpinAt, now, false);
        assertFalse(d.allowed);
        assertEquals(1, d.newSpinsUsedToday);
    }

    @Test
    public void adSpin_cooldownExactlyElapsed_isAllowed() {
        long now = 1_000_000_000L;
        long lastSpinAt = now - DailySpinManager.AD_SPIN_COOLDOWN_MS;
        DailySpinManager.Decision d = DailySpinManager.decide(
                "2026-11-29", "2026-11-29", 1, lastSpinAt, now, false);
        assertTrue(d.allowed);
        assertEquals(2, d.newSpinsUsedToday);
    }

    @Test
    public void freeSpin_neverGatedByCooldown() {
        // The free slot (spinsUsed==0) has no preceding spin, so cooldown is irrelevant by
        // construction - this just asserts the free path never consults lastSpinTimestamp.
        long now = 1_000_000_000L;
        DailySpinManager.Decision d = DailySpinManager.decide(
                null, "2026-11-29", 0, now, now, true);
        assertTrue(d.allowed);
    }

    // ==================== Reward table ====================

    @Test
    public void rewardWeights_sumToExactlyOneHundred() {
        int sum = 0;
        for (int w : DailySpinManager.REWARD_WEIGHTS) sum += w;
        assertEquals(100, sum);
    }

    @Test
    public void rewardTable_hasEightSlices() {
        assertEquals(8, DailySpinManager.REWARD_AMOUNTS.length);
        assertEquals(8, DailySpinManager.REWARD_WEIGHTS.length);
    }

    @Test
    public void boostJackpotSlice_carriesNoLyx() {
        assertEquals(0.0, DailySpinManager.REWARD_AMOUNTS[DailySpinManager.BOOST_JACKPOT_INDEX], 0.0);
    }

    @Test
    public void isValidReward_matchingIndexAndAmount_isValid() {
        assertTrue(DailySpinManager.isValidReward(0, 15));
        assertTrue(DailySpinManager.isValidReward(6, 250));
    }

    @Test
    public void isValidReward_tamperedAmount_isRejected() {
        // Index 0's table amount is 15 - a client claiming 2500 for that index must be rejected.
        assertFalse(DailySpinManager.isValidReward(0, 2500));
    }

    @Test
    public void isValidReward_outOfRangeIndex_isRejected() {
        assertFalse(DailySpinManager.isValidReward(-1, 15));
        assertFalse(DailySpinManager.isValidReward(8, 15));
    }

    // ==================== State helpers ====================

    @Test
    public void state_spinsRemaining_computesFromUsedCount() {
        DailySpinManager.State state = new DailySpinManager.State(3, 0);
        assertEquals(2, state.spinsRemaining());
    }

    @Test
    public void state_cooldownRemaining_zeroWhenNextSpinIsFree() {
        DailySpinManager.State state = new DailySpinManager.State(0, 1_000_000_000L);
        assertEquals(0L, state.cooldownRemainingMs(1_000_000_000L));
    }

    @Test
    public void state_cooldownRemaining_countsDownFromLastSpin() {
        long lastSpinAt = 1_000_000_000L;
        DailySpinManager.State state = new DailySpinManager.State(2, lastSpinAt);
        long elapsed = 5 * MIN_MS;
        assertEquals(DailySpinManager.AD_SPIN_COOLDOWN_MS - elapsed,
                state.cooldownRemainingMs(lastSpinAt + elapsed));
    }
}
