package network.lynx.app;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * SquadBoostMath is the pure core of ReferralFragment's "Active Squad Boost" banner:
 * tiered +5%/+2% active boost, and the idle-loss clause showing what inactive teammates
 * are currently costing the squad.
 */
public class SquadBoostMathTest {

    @Test
    public void computeBoostPct_belowTenActive_fivePercentEach() {
        assertEquals(15.0, SquadBoostMath.computeBoostPct(3), 0.001);
    }

    @Test
    public void computeBoostPct_exactlyTenActive_fiftyPercent() {
        assertEquals(50.0, SquadBoostMath.computeBoostPct(10), 0.001);
    }

    @Test
    public void computeBoostPct_beyondTenActive_tieredToTwoPercent() {
        // 10 * 5 + 5 * 2 = 60
        assertEquals(60.0, SquadBoostMath.computeBoostPct(15), 0.001);
    }

    @Test
    public void computeBoostPct_zeroOrNegative_isZero() {
        assertEquals(0.0, SquadBoostMath.computeBoostPct(0), 0.001);
        assertEquals(0.0, SquadBoostMath.computeBoostPct(-3), 0.001);
    }

    @Test
    public void computeIdleLossPct_noIdleMembers_isZero() {
        assertEquals(0.0, SquadBoostMath.computeIdleLossPct(3, 0), 0.001);
    }

    @Test
    public void computeIdleLossPct_belowTenTotal_fivePercentPerIdle() {
        // 3 active + 2 idle: boost(5) - boost(3) = 25 - 15 = 10
        assertEquals(10.0, SquadBoostMath.computeIdleLossPct(3, 2), 0.001);
    }

    @Test
    public void computeIdleLossPct_crossingTenBoundary_usesTieredMarginalRate() {
        // 8 active + 4 idle: boost(12) - boost(8) = (50+4) - 40 = 14
        assertEquals(14.0, SquadBoostMath.computeIdleLossPct(8, 4), 0.001);
    }
}
