package network.lynx.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Pure unit tests for {@link ReferralStatusHelper} pending/verified + milestones. */
public class ReferralStatusHelperTest {

    @Test
    public void compute_splitsPendingAndVerified() {
        ReferralStatusHelper.Status s = ReferralStatusHelper.compute(2, 4);
        assertEquals(2, s.pending);
        assertEquals(4, s.verified);
        assertEquals(3, s.achievedMilestone); // highest milestone <= 4 is 3
    }

    @Test
    public void compute_noMilestoneBelowOne() {
        ReferralStatusHelper.Status s = ReferralStatusHelper.compute(1, 0);
        assertEquals(0, s.achievedMilestone);
    }

    @Test
    public void hitMilestone_crossingThree() {
        assertTrue(ReferralStatusHelper.hitMilestone(2, 3));
    }

    @Test
    public void hitMilestone_noCrossing() {
        assertFalse(ReferralStatusHelper.hitMilestone(3, 4));
    }

    @Test
    public void hitMilestone_crossingFive() {
        assertTrue(ReferralStatusHelper.hitMilestone(4, 5));
    }
}