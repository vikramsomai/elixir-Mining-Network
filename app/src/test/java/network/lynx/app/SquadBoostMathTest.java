package network.lynx.app;

import org.junit.Test;

import static org.junit.Assert.*;

/** SquadBoostMath must match economy.js effectiveRate: +5% per member mining now, capped. */
public class SquadBoostMathTest {

    @Test
    public void fivePercentPerMemberMiningNow() {
        assertEquals(15.0, SquadBoostMath.computeBoostPct(3, false), 0.001);
    }

    @Test
    public void cappedAtTen() {
        assertEquals(50.0, SquadBoostMath.computeBoostPct(10, false), 0.001);
        assertEquals(50.0, SquadBoostMath.computeBoostPct(15, false), 0.001);
    }

    @Test
    public void ambassadorsCappedAtFifty() {
        assertEquals(75.0, SquadBoostMath.computeBoostPct(15, true), 0.001);
        assertEquals(250.0, SquadBoostMath.computeBoostPct(60, true), 0.001);
    }

    @Test
    public void zeroOrNegativeIsZero() {
        assertEquals(0.0, SquadBoostMath.computeBoostPct(0, false), 0.001);
        assertEquals(0.0, SquadBoostMath.computeBoostPct(-3, false), 0.001);
    }

    @Test
    public void idleLoss_noIdleMembers_isZero() {
        assertEquals(0.0, SquadBoostMath.computeIdleLossPct(3, 0, false), 0.001);
    }

    @Test
    public void idleLoss_belowCap_fivePercentPerIdle() {
        assertEquals(10.0, SquadBoostMath.computeIdleLossPct(3, 2, false), 0.001);
    }

    @Test
    public void idleLoss_stopsAtCap() {
        // 8 mining + 4 idle: boost(10, capped) - boost(8) = 50 - 40 = 10
        assertEquals(10.0, SquadBoostMath.computeIdleLossPct(8, 4, false), 0.001);
    }
}
