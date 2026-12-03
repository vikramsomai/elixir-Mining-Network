package network.lynx.app;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * DailyFlipManager.decide() is the pure (Firebase/Context-free) core of the flip-claim RTDB
 * transaction, covering the 4/day cap, UTC day-key rollover reset, and the reward-table weight
 * invariant. Mirrors DailySpinManagerTest's style for the sibling daily-reward system.
 */
public class DailyFlipManagerTest {

    // ==================== Daily cap ====================

    @Test
    public void freshDay_firstFlip_isAllowed() {
        DailyFlipManager.Decision d = DailyFlipManager.decide(null, "2026-11-29", 0);
        assertTrue(d.allowed);
        assertEquals(1, d.newFlipsUsedToday);
    }

    @Test
    public void fourthFlip_allowed() {
        DailyFlipManager.Decision d = DailyFlipManager.decide("2026-11-29", "2026-11-29", 3);
        assertTrue(d.allowed);
        assertEquals(4, d.newFlipsUsedToday);
    }

    @Test
    public void fifthFlipAttempt_dailyCapRejects() {
        DailyFlipManager.Decision d = DailyFlipManager.decide("2026-11-29", "2026-11-29", 4);
        assertFalse(d.allowed);
        assertEquals(4, d.newFlipsUsedToday);
    }

    // ==================== UTC day rollover ====================

    @Test
    public void mismatchedStoredDayKey_treatedAsFreshDay_evenIfCounterLooksUsedUp() {
        // Stale counter from yesterday (or a clock-rewound client) must not block today's flips.
        DailyFlipManager.Decision d = DailyFlipManager.decide("2026-11-28", "2026-11-29", 4);
        assertTrue(d.allowed);
        assertEquals(1, d.newFlipsUsedToday);
    }

    @Test
    public void nullStoredDayKey_treatedAsFreshDay() {
        // Fresh account with no prior lastFlipDayUtc node at all - currentData.getValue() == null
        // equivalent, must not crash or reject.
        DailyFlipManager.Decision d = DailyFlipManager.decide(null, "2026-11-29", 0);
        assertTrue(d.allowed);
        assertEquals(1, d.newFlipsUsedToday);
    }

    // ==================== Reward table ====================

    @Test
    public void rewardWeights_sumToExactlyOneHundred() {
        int sum = 0;
        for (int w : DailyFlipManager.REWARD_WEIGHTS) sum += w;
        assertEquals(100, sum);
    }

    @Test
    public void rewardTable_hasFourSlices() {
        assertEquals(4, DailyFlipManager.REWARD_AMOUNTS.length);
        assertEquals(4, DailyFlipManager.REWARD_WEIGHTS.length);
    }

    @Test
    public void everyCardWins_noZeroPointSliceExceptTheBoostCard() {
        for (int i = 0; i < DailyFlipManager.REWARD_AMOUNTS.length; i++) {
            if (i == DailyFlipManager.BOOST_JACKPOT_INDEX) continue;
            assertTrue("slice " + i + " must pay LYX", DailyFlipManager.REWARD_AMOUNTS[i] > 0);
        }
    }

    @Test
    public void boostJackpotSlice_carriesNoLyx() {
        assertEquals(0.0, DailyFlipManager.REWARD_AMOUNTS[DailyFlipManager.BOOST_JACKPOT_INDEX], 0.0);
    }

    @Test
    public void isValidReward_matchingIndexAndAmount_isValid() {
        assertTrue(DailyFlipManager.isValidReward(0, 20));
        assertTrue(DailyFlipManager.isValidReward(2, 100));
    }

    @Test
    public void isValidReward_tamperedAmount_isRejected() {
        // Index 0's table amount is 20 - a client claiming 2500 for that index must be rejected.
        assertFalse(DailyFlipManager.isValidReward(0, 2500));
    }

    @Test
    public void isValidReward_outOfRangeIndex_isRejected() {
        assertFalse(DailyFlipManager.isValidReward(-1, 20));
        assertFalse(DailyFlipManager.isValidReward(4, 20));
    }

    @Test
    public void rollWeightedIndex_alwaysInRange() {
        DailyFlipManager mgr = DailyFlipManager.getInstance();
        for (int i = 0; i < 500; i++) {
            int idx = mgr.rollWeightedIndex();
            assertTrue(idx >= 0 && idx < DailyFlipManager.REWARD_AMOUNTS.length);
        }
    }

    // ==================== State helpers ====================

    @Test
    public void state_flipsRemaining_computesFromUsedCount() {
        DailyFlipManager.State state = new DailyFlipManager.State(3);
        assertEquals(1, state.flipsRemaining());
    }

    @Test
    public void state_flipsRemaining_neverNegative() {
        DailyFlipManager.State state = new DailyFlipManager.State(4);
        assertEquals(0, state.flipsRemaining());
    }
}
