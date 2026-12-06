package network.lynx.app;

import android.content.Context;
import android.content.Intent;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * DeepLinkHandler — Routes deep link intents to the correct screen/fragment.
 *
 * Deep link payload (in Intent extras):
 *   deepLink = "mining_claim" | "boost_extend" | "home" | "referral" |
 *              "mining_turbo" | "offerwall" | "profile" | "play_store"
 *   notifType = type of notification that triggered this (for analytics)
 *
 * Usage:
 *   Called from MainActivity.onCreate() and onNewIntent() to handle:
 *   - FCM notification taps
 *   - Local notification taps
 *   - External deep links
 */
public class DeepLinkHandler {
    private static final String TAG = "DeepLinkHandler";

    public static final String EXTRA_DEEP_LINK = "deepLink";
    public static final String EXTRA_NOTIF_TYPE = "notifType";
    public static final String EXTRA_TARGET = "target";

    // Deep link destinations
    public static final String LINK_ANNOUNCEMENTS = "announcements";
    public static final String LINK_SQUAD_LEADERBOARD = "squad_leaderboard";
    public static final String LINK_MINING_CLAIM = "mining_claim";
    public static final String LINK_BOOST_EXTEND = "boost_extend";
    public static final String LINK_HOME = "home";
    public static final String LINK_REFERRAL = "referral";
    public static final String LINK_MINING_TURBO = "mining_turbo";
    public static final String LINK_OFFERWALL = "offerwall";
    public static final String LINK_PROFILE = "profile";
    public static final String LINK_PLAY_STORE = "play_store";

    /**
     * Handle deep link from intent. Call from MainActivity.
     *
     * @param activity The MainActivity instance
     * @param intent   The incoming intent
     * @return true if a deep link was handled
     */
    public static boolean handleIntent(@NonNull MainActivity activity, @Nullable Intent intent) {
        if (intent == null) return false;

        String deepLink = intent.getStringExtra(EXTRA_DEEP_LINK);
        String target = intent.getStringExtra(EXTRA_TARGET);
        String notifType = intent.getStringExtra(EXTRA_NOTIF_TYPE);

        if (target != null && !target.trim().isEmpty()) {
            String cleanTarget = target.trim();
            intent.removeExtra(EXTRA_TARGET);
            if ("announcements".equalsIgnoreCase(cleanTarget) || "news".equalsIgnoreCase(cleanTarget)) {
                if (notifType != null) trackNotificationEngagement(activity, notifType);
                activity.startActivity(new Intent(activity, AnnouncementsActivity.class));
                return true;
            } else if ("squad_leaderboard".equalsIgnoreCase(cleanTarget)
                    || "squad_winners".equalsIgnoreCase(cleanTarget)) {
                if (notifType != null) trackNotificationEngagement(activity, notifType);
                activity.startActivity(new Intent(activity, SquadLeaderboardActivity.class));
                return true;
            }
            if (deepLink == null) {
                deepLink = cleanTarget;
            }
        }

        // Check for URI data (e.g. lynxnetwork://join?ref=CODE or lynxnetwork://referral?code=CODE)
        if (intent.getData() != null) {
            android.net.Uri data = intent.getData();
            String host = data.getHost();
            String refCode = null;
            // getQueryParameter throws on opaque URIs (e.g. mailto:) sent to the exported activity.
            if (data.isHierarchical()) {
                refCode = data.getQueryParameter("ref");
                if (refCode == null || refCode.isEmpty()) {
                    refCode = data.getQueryParameter("code");
                }
            }

            if (refCode != null && !refCode.trim().isEmpty()) {
                activity.getSharedPreferences("referral_data", Context.MODE_PRIVATE)
                        .edit().putString("pending_referral_code", refCode.trim())
                        .apply();
                Log.d(TAG, "Extracted and saved pending referral code from deep link URI: " + refCode);
                deepLink = LINK_REFERRAL;
            } else if ("referral".equalsIgnoreCase(host) || "join".equalsIgnoreCase(host)) {
                deepLink = LINK_REFERRAL;
            } else if ("mine".equalsIgnoreCase(host) || "mining".equalsIgnoreCase(host)) {
                deepLink = "mining";
            }
        }

        // Check for Intent extras
        if (intent.hasExtra("ref") || intent.hasExtra("referralCode")) {
            String refCode = intent.hasExtra("ref") ? intent.getStringExtra("ref") : intent.getStringExtra("referralCode");
            if (refCode != null && !refCode.trim().isEmpty()) {
                activity.getSharedPreferences("referral_data", Context.MODE_PRIVATE)
                        .edit().putString("pending_referral_code", refCode.trim())
                        .apply();
                deepLink = LINK_REFERRAL;
            }
        }

        if (deepLink == null) {
            // Check for openFragment (backward compatibility)
            String openFragment = intent.getStringExtra("openFragment");
            if (openFragment != null) {
                deepLink = openFragment;
            }
        }

        if (deepLink == null) return false;

        Log.d(TAG, "Handling deep link: " + deepLink + " (from notif: " + notifType + ")");

        // Track notification engagement
        if (notifType != null) {
            trackNotificationEngagement(activity, notifType);
        }

        // Route to destination
        switch (deepLink) {
            case LINK_MINING_CLAIM:
            case "mining":
                // The standalone mining screen was retired (v1 earning mechanic,
                // superseded by the Home session card) - land on Home instead.
                activity.loadFragment(new HomeFragment());
                setNavItem(activity, R.id.navHome);
                return true;

            case LINK_BOOST_EXTEND:
                activity.startActivity(new Intent(activity, BoostActivity.class));
                return true;

            case LINK_HOME:
                activity.loadFragment(new HomeFragment());
                setNavItem(activity, R.id.navHome);
                return true;

            case LINK_REFERRAL:
                activity.loadFragment(new ReferralFragment());
                setNavItem(activity, R.id.navSquad);
                return true;

            case "network":
            case "open_network":
                activity.loadFragment(new NetworkFragment());
                setNavItem(activity, R.id.navNetwork);
                return true;

            case LINK_MINING_TURBO:
                activity.startActivity(new Intent(activity, BoostActivity.class));
                return true;

            case LINK_OFFERWALL:
                // Offerwall removed - redirect to Home (was: mining)
                activity.loadFragment(new HomeFragment());
                setNavItem(activity, R.id.navHome);
                return true;

            case LINK_PROFILE:
                activity.loadFragment(new ProfileFragment());
                setNavItem(activity, R.id.navProfile);
                return true;

            case LINK_ANNOUNCEMENTS:
            case "news":
                activity.startActivity(new Intent(activity, AnnouncementsActivity.class));
                return true;

            case LINK_SQUAD_LEADERBOARD:
            case "squad_winners":
                activity.startActivity(new Intent(activity, SquadLeaderboardActivity.class));
                return true;

            case LINK_PLAY_STORE:
                try {
                    Intent storeIntent = new Intent(Intent.ACTION_VIEW);
                    storeIntent.setData(android.net.Uri.parse(
                            "https://play.google.com/store/apps/details?id=" +
                                    activity.getPackageName()));
                    activity.startActivity(storeIntent);
                } catch (Exception e) {
                    Log.e(TAG, "Failed to open Play Store", e);
                }
                return true;

            default:
                Log.w(TAG, "Unknown deep link: " + deepLink);
                return false;
        }
    }

    private static void setNavItem(MainActivity activity, int itemId) {
        try {
            com.google.android.material.bottomnavigation.BottomNavigationView nav =
                    activity.findViewById(R.id.bottomview);
            if (nav != null) {
                nav.setSelectedItemId(itemId);
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to set nav item", e);
        }
    }

    /**
     * Track that user engaged with a notification (for analytics + smart scheduling).
     */
    private static void trackNotificationEngagement(Context context, String notifType) {
        try {
            android.content.SharedPreferences prefs =
                    context.getSharedPreferences("notification_analytics", Context.MODE_PRIVATE);
            int engaged = prefs.getInt("total_engaged", 0);
            prefs.edit()
                    .putInt("total_engaged", engaged + 1)
                    .putLong("last_engaged_" + notifType, System.currentTimeMillis())
                    .apply();

            // Track in Firebase
            String userId = com.google.firebase.auth.FirebaseAuth.getInstance().getCurrentUser() != null
                    ? com.google.firebase.auth.FirebaseAuth.getInstance().getCurrentUser().getUid()
                    : null;
            if (userId != null) {
                java.util.Map<String, Object> engagement = new java.util.HashMap<>();
                engagement.put("type", notifType);
                engagement.put("engagedAt", com.google.firebase.database.ServerValue.TIMESTAMP);
                engagement.put("action", "opened");

                com.google.firebase.database.FirebaseDatabase.getInstance()
                        .getReference("notificationAnalytics").child(userId)
                        .push().setValue(engagement);
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to track engagement", e);
        }
    }
}

