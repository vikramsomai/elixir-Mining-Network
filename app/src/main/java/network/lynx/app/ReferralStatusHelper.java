package network.lynx.app;

/**
 * Pure referral status math (Phase 3): separates Pending Verification from
 * Verified referrals and detects milestone crossings (1, 3, 5). Unit-tested in
 * ReferralStatusHelperTest.
 */
public final class ReferralStatusHelper {

    private ReferralStatusHelper() {}

    public static final int[] MILESTONES = {1, 3, 5};

    public static final class Status {
        public final int pending;
        public final int verified;
        public final int achievedMilestone; // 0 if none

        public Status(int pending, int verified, int achievedMilestone) {
            this.pending = pending;
            this.verified = verified;
            this.achievedMilestone = achievedMilestone;
        }
    }

    public static Status compute(int pending, int verified) {
        int achieved = 0;
        for (int m : MILESTONES) {
            if (verified >= m) achieved = m;
        }
        return new Status(Math.max(0, pending), Math.max(0, verified), achieved);
    }

    /** True if crossing from {@code prevVerified} to {@code verified} hits a new milestone. */
    public static boolean hitMilestone(int prevVerified, int verified) {
        for (int m : MILESTONES) {
            if (prevVerified < m && verified >= m) return true;
        }
        return false;
    }
}