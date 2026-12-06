package network.lynx.app;

import androidx.annotation.Nullable;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Pure unseen-highlight filtering — no Android View/Context dependency, shared by
 * ReferralJoinHighlightBinder and its unit tests.
 */
public final class ReferralJoinFilter {

    private ReferralJoinFilter() {}

    /** First unique unseen entry in list order, or null if every entry is already seen. */
    @Nullable
    public static UserRepository.ReferralJoin firstUnseen(List<UserRepository.ReferralJoin> joins) {
        if (joins == null) return null;
        Set<String> seenKeys = new HashSet<>();
        for (UserRepository.ReferralJoin join : joins) {
            if (join == null) continue;
            String key = (join.inviteeUid != null && !join.inviteeUid.isEmpty())
                    ? ("u:" + join.inviteeUid)
                    : ("p:" + (join.pushId != null ? join.pushId : ""));
            if (!seenKeys.add(key)) continue;
            if (!join.seen) return join;
        }
        return null;
    }
}
