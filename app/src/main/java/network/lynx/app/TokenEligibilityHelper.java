package network.lynx.app;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * TokenEligibilityHelper — Deterministic future token eligibility evaluator.
 *
 * Eligibility requires ALL of:
 * 1. Email verified AND account not banned AND no multi-account flag
 * 2. Active participation (v2ActiveDays >= requiredActiveDays)
 * 3. Referral / squad activity (verifiedReferrals >= requiredReferrals)
 *
 * Zero emojis, zero cash/payout/raffle language.
 */
public class TokenEligibilityHelper {

    public static final int REQUIRED_ACTIVE_DAYS = 7;
    public static final int REQUIRED_REFERRALS = 3;

    public static class TokenEligibilityRequirement {
        public final String label;
        public final boolean isMet;
        public final int current;
        public final int required;

        public TokenEligibilityRequirement(String label, boolean isMet, int current, int required) {
            this.label = label;
            this.isMet = isMet;
            this.current = current;
            this.required = required;
        }
    }

    public static class TokenEligibilityResult {
        public final boolean isEligible;
        public final List<TokenEligibilityRequirement> requirements;
        public final double referralBalanceLyx;

        public TokenEligibilityResult(boolean isEligible,
                                      List<TokenEligibilityRequirement> requirements,
                                      double referralBalanceLyx) {
            this.isEligible = isEligible;
            this.requirements = requirements;
            this.referralBalanceLyx = referralBalanceLyx;
        }
    }

    /**
     * Evaluates eligibility from a UserProfile snapshot.
     */
    public static TokenEligibilityResult evaluateEligibility(UserRepository.UserProfile user) {
        List<TokenEligibilityRequirement> requirements = new ArrayList<>();

        // Requirement 1: Email verified + not banned + no multi-account flag
        boolean accountClear = user.emailVerified && !user.isBanned && !user.multiAccountFlag;
        requirements.add(new TokenEligibilityRequirement(
                "Account standing",
                accountClear,
                accountClear ? 1 : 0,
                1));

        // Requirement 2: Active participation (v2ActiveDays >= REQUIRED_ACTIVE_DAYS)
        boolean activeParticipation = user.v2ActiveDays >= REQUIRED_ACTIVE_DAYS;
        requirements.add(new TokenEligibilityRequirement(
                "Active session days",
                activeParticipation,
                user.v2ActiveDays,
                REQUIRED_ACTIVE_DAYS));

        // Requirement 3: Verified referrals (verifiedReferrals >= REQUIRED_REFERRALS)
        boolean squadActivity = user.verifiedReferrals >= REQUIRED_REFERRALS;
        requirements.add(new TokenEligibilityRequirement(
                "Verified referrals",
                squadActivity,
                user.verifiedReferrals,
                REQUIRED_REFERRALS));

        boolean isEligible = accountClear && activeParticipation && squadActivity;

        // Referral balance = actual referral earnings (0 when no one was invited),
        // never the mining balance.
        return new TokenEligibilityResult(isEligible, requirements, user.referralEarnings);
    }

    /**
     * Formats the referral balance as "X.XX LYX".
     */
    public static String formatBalance(double balanceLyx) {
        return String.format(Locale.US, "%.2f LYX", balanceLyx);
    }
}
