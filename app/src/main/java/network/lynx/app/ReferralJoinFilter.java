package network.lynx.app;

import androidx.annotation.Nullable;

import java.util.List;

/**
 * Pure unseen-highlight filtering — no Android View/Context dependency, shared by
 * ReferralJoinHighlightBinder and its unit tests.
 */
public final class ReferralJoinFilter {

    private ReferralJoinFilter() {}

    /** First entry with seen==false in list order, or null if every entry is already seen. */
    @Nullable
    public static UserRepository.ReferralJoin firstUnseen(List<UserRepository.ReferralJoin> joins) {
        if (joins == null) return null;
        for (UserRepository.ReferralJoin join : joins) {
            if (!join.seen) return join;
        }
        return null;
    }
}
