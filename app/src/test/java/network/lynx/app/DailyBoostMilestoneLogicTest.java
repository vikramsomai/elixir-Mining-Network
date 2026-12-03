package network.lynx.app;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * Verifies the voluntary Daily Boost Milestone state machine:
 * 0/5 -> 5/5 progression, once-per-day +25 LYX + +15% 24h activation,
 * and clean reset on the next server (UTC) day.
 */
public class DailyBoostMilestoneLogicTest {

    private static final long DAY = 24L * 60L * 60L * 1000L;
    private static final long T0 = 1_700_000_000_000L; // fixed instant

    @Test
    public void progressesZeroToFive_thenStopsGranting() {
        DailyBoostMilestoneLogic.State s = new DailyBoostMilestoneLogic.State(0, false, 0L);

        // Ads 1..4: counter advances, no grant yet.
        for (int expected = 1; expected <= 4; expected++) {
            DailyBoostMilestoneLogic.Result r = DailyBoostMilestoneLogic.onBoostCompleted(s, T0);
            s = new DailyBoostMilestoneLogic.State(r.watched, r.claimed, r.boostUntil);
            assertEquals(expected, r.watched);
            assertFalse(r.milestoneGranted);
            assertEquals(0L, r.boostUntil);
        }

        // 5th ad: milestone granted once.
        DailyBoostMilestoneLogic.Result fifth = DailyBoostMilestoneLogic.onBoostCompleted(s, T0);
        assertEquals(5, fifth.watched);
        assertTrue(fifth.milestoneGranted);
        assertTrue(fifth.claimed);
        assertEquals(T0 + DAY, fifth.boostUntil);

        // 6th+ ads: counter caps at 10, never grants again.
        DailyBoostMilestoneLogic.State s5 = new DailyBoostMilestoneLogic.State(fifth.watched, fifth.claimed, fifth.boostUntil);
        for (int i = 0; i < 8; i++) {
            DailyBoostMilestoneLogic.Result r = DailyBoostMilestoneLogic.onBoostCompleted(s5, T0);
            s5 = new DailyBoostMilestoneLogic.State(r.watched, r.claimed, r.boostUntil);
            assertFalse(r.milestoneGranted);
        }
        assertEquals(DailyBoostMilestoneLogic.MAX_DAILY_BOOSTS, s5.watched);
    }

    @Test
    public void multiplierIs115WhileActive_thenOne() {
        long boostUntil = T0 + DAY;
        assertEquals(1.15, DailyBoostMilestoneLogic.multiplierFor(boostUntil, T0 + 1000L), 1e-9);
        assertEquals(1.0, DailyBoostMilestoneLogic.multiplierFor(boostUntil, boostUntil + 1L), 1e-9);
    }

    @Test
    public void filledSegmentsClampZeroToFive() {
        assertEquals(0, DailyBoostMilestoneLogic.filledSegments(0));
        assertEquals(3, DailyBoostMilestoneLogic.filledSegments(3));
        assertEquals(5, DailyBoostMilestoneLogic.filledSegments(5));
        assertEquals(5, DailyBoostMilestoneLogic.filledSegments(9));
    }

    @Test
    public void resetsOnNextServerDay() {
        String day1 = DailyBoostMilestoneLogic.todayUtc(T0);
        String day2 = DailyBoostMilestoneLogic.todayUtc(T0 + DAY);
        assertFalse(day1.equals(day2));
        assertTrue(DailyBoostMilestoneLogic.isNewDay(day1, T0 + DAY));
        assertFalse(DailyBoostMilestoneLogic.isNewDay(day1, T0 + 60_000L));
    }

    @Test
    public void rewardConstantsArePolicySafe() {
        assertEquals(250.0, DailyBoostMilestoneLogic.REWARD_LYX, 1e-9);
        assertEquals(0.15, DailyBoostMilestoneLogic.MULTIPLIER, 1e-9);
        assertEquals(5, DailyBoostMilestoneLogic.TARGET);
        assertEquals(DAY, DailyBoostMilestoneLogic.BOOST_DURATION_MS);
    }
}