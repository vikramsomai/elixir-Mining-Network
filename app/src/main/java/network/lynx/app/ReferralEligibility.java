package network.lynx.app;

/**
 * Pure fraud-gate logic for whether an inviter's +500 LYX referral reward may be paid for a
 * given invitee - no Firebase/Context access, safe to unit test directly.
 *
 * This is the gate AntiFarmingReferralManager.reconcileFromReferredBy() applies: it is
 * currently the only LIVE path that ever credits an inviter (the "real" admin/server-verified
 * status flow has no live writer), so it must enforce the same anti-farming checks the dead
 * verification methods intended - a flagged device or an unverified email must never qualify,
 * regardless of how many "active days" the invitee has racked up.
 */
public final class ReferralEligibility {

    private ReferralEligibility() {}

    public static boolean isInviterRewardEligible(boolean multiAccountFlagged,
                                                     boolean emailVerified,
                                                     boolean referralVerifiedFlag,
                                                     String referralStatus,
                                                     long activeDays) {
        if (multiAccountFlagged) return false; // fraud gate: never pay for a flagged device
        if (!emailVerified) return false; // fraud gate: require a real verified email

        return referralVerifiedFlag
                || "verified".equalsIgnoreCase(referralStatus)
                || activeDays >= 3;
    }
}
