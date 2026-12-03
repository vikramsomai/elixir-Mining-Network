package network.lynx.app;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * ReferralEligibility.isInviterRewardEligible() is the fraud gate for the ONLY live path that
 * credits an inviter's +500 LYX referral reward (AntiFarmingReferralManager.
 * reconcileFromReferredBy). Before this fix, a multi-account-flagged or email-unverified
 * invitee could still trigger the inviter's payout purely by racking up v2ActiveDays >= 3 -
 * these tests pin down that a flagged device or an unverified email must always block payout,
 * regardless of how "active" the invitee looks.
 */
public class ReferralEligibilityTest {

    @Test
    public void multiAccountFlagged_alwaysBlocksPayout_evenWithThreeActiveDays() {
        boolean eligible = ReferralEligibility.isInviterRewardEligible(
                true, true, false, null, 10L);
        assertFalse("a flagged device must never qualify for the inviter reward", eligible);
    }

    @Test
    public void unverifiedEmail_alwaysBlocksPayout_evenWithThreeActiveDays() {
        boolean eligible = ReferralEligibility.isInviterRewardEligible(
                false, false, false, null, 10L);
        assertFalse("an unverified email must never qualify for the inviter reward", eligible);
    }

    @Test
    public void flaggedAndVerifiedStatus_stillBlocked() {
        // Even if some other path had set referralStatus="verified", a flagged device still
        // must not pay out - the fraud gate is checked first and short-circuits everything else.
        boolean eligible = ReferralEligibility.isInviterRewardEligible(
                true, true, true, "verified", 30L);
        assertFalse(eligible);
    }

    @Test
    public void notFlagged_emailVerified_threeActiveDays_isEligible() {
        boolean eligible = ReferralEligibility.isInviterRewardEligible(
                false, true, false, null, 3L);
        assertTrue(eligible);
    }

    @Test
    public void notFlagged_emailVerified_belowThreeActiveDays_notYetEligible() {
        boolean eligible = ReferralEligibility.isInviterRewardEligible(
                false, true, false, null, 2L);
        assertFalse(eligible);
    }

    @Test
    public void explicitVerifiedFlag_qualifiesIndependentlyOfActiveDays() {
        boolean eligible = ReferralEligibility.isInviterRewardEligible(
                false, true, true, null, 0L);
        assertTrue(eligible);
    }

    @Test
    public void explicitVerifiedStatusString_qualifiesIndependentlyOfActiveDays() {
        boolean eligible = ReferralEligibility.isInviterRewardEligible(
                false, true, false, "VERIFIED", 0L);
        assertTrue(eligible);
    }

    @Test
    public void notFlagged_emailVerified_zeroActiveDays_noVerifiedFlag_notEligible() {
        boolean eligible = ReferralEligibility.isInviterRewardEligible(
                false, true, false, "pending", 0L);
        assertFalse(eligible);
    }
}
