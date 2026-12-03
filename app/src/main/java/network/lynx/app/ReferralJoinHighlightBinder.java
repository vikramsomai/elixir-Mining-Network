package network.lynx.app;

import android.app.Activity;
import android.view.View;
import android.widget.TextView;

import androidx.annotation.NonNull;

import java.util.List;

/**
 * Shared view-binding for the "New Squad Member Joined" highlight banner
 * (view_referral_join_highlight.xml), included on both HomeFragment and
 * ReferralFragment. Pure UI binding only — no RTDB access of its own, so it
 * never adds a second listener on top of UserRepository's single /users/{uid}
 * listener (recentReferralJoins is already parsed from that same snapshot).
 */
final class ReferralJoinHighlightBinder {

    private ReferralJoinHighlightBinder() {}

    static void bind(@NonNull Activity activity, @NonNull View includeRoot,
                      @NonNull List<UserRepository.ReferralJoin> joins) {
        UserRepository.ReferralJoin next = ReferralJoinFilter.firstUnseen(joins);

        if (next == null) {
            includeRoot.setVisibility(View.GONE);
            return;
        }

        final UserRepository.ReferralJoin entry = next;
        includeRoot.setVisibility(View.VISIBLE);

        TextView subtitle = includeRoot.findViewById(R.id.referralJoinSubtitle);
        if (subtitle != null) {
            String name = entry.inviteeUsername.isEmpty() ? "A new pioneer" : entry.inviteeUsername;
            subtitle.setText(name + " joined your network (+5% rate boost once active)");
        }

        View dismiss = includeRoot.findViewById(R.id.referralJoinDismiss);
        if (dismiss != null) {
            dismiss.setOnClickListener(v -> {
                UserRepository.getInstance().markReferralJoinSeen(entry.pushId);
                includeRoot.setVisibility(View.GONE);
            });
        }

        View inviteMore = includeRoot.findViewById(R.id.referralJoinInviteMore);
        if (inviteMore != null) {
            inviteMore.setOnClickListener(v ->
                    ShareCardGenerator.share(activity, ShareCardGenerator.buildRateCardData(activity)));
        }
    }
}
