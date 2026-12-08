package network.lynx.app;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.gms.ads.rewarded.RewardedAd;
import com.google.android.gms.ads.rewarded.ServerSideVerificationOptions;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * AdMob server-side verification (see cloud-functions/adVerify.js).
 *
 * Before a rewarded ad is shown, {@link #prepare} tags it with the user's uid and a fresh
 * nonce. When the reward is earned, Google calls the admobSsv Cloud Function with both,
 * signed. The next ad-gated server call carries the same nonce as "adNonce" (added by
 * {@link #attach}), so the server can match the claim to a verified ad.
 */
final class AdRewardVerifier {

    /** Server calls that grant a reward for a watched ad (claimSpin only for paid spins). */
    static final Set<String> AD_GATED = new HashSet<>(Arrays.asList(
            "recordBoostAd", "claimFlip", "claimSpin", "claimLoginCalendar", "claimDailyStreakAdBonus"));

    private static volatile String pendingNonce;

    private AdRewardVerifier() {}

    /** Call right before RewardedAd.show(). Safe to call with no signed-in user. */
    static void prepare(@Nullable RewardedAd ad) {
        if (ad == null) return;
        try {
            FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
            if (user == null) return;
            String nonce = UUID.randomUUID().toString().replace("-", "");
            ad.setServerSideVerificationOptions(new ServerSideVerificationOptions.Builder()
                    .setUserId(user.getUid())
                    .setCustomData(nonce)
                    .build());
            pendingNonce = nonce;
        } catch (Exception ignored) {
            // Verification is best effort on the client; the server decides what it accepts.
        }
    }

    /** Adds the pending nonce (once) to an ad-gated call's data. */
    static void attach(@NonNull String function, @NonNull Map<String, Object> data) {
        if (!AD_GATED.contains(function) || data.containsKey("adNonce")) return;
        if ("claimSpin".equals(function) && Boolean.TRUE.equals(data.get("free"))) return;
        String nonce = pendingNonce;
        pendingNonce = null;
        if (nonce != null) data.put("adNonce", nonce);
    }

    /**
     * Puts the nonce back after a failed or rejected claim, so retrying still carries the
     * ad the user already watched (the server frees it again on failure). A newer ad's
     * nonce is never overwritten.
     */
    static void restore(@Nullable Map<String, Object> data) {
        if (data == null) return;
        Object nonce = data.get("adNonce");
        if (nonce instanceof String && pendingNonce == null) pendingNonce = (String) nonce;
    }
}
