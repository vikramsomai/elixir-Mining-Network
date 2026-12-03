package network.lynx.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.telephony.TelephonyManager;
import android.util.Log;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * GeoRewardOptimizer — Country-tier detection and reward value scaling.
 *
 * eCPM varies dramatically by country:
 *   T1 (US/UK/AU/CA/DE): $15-40 eCPM → reward generously (users are worth more)
 *   T2 (BR/IN/MX/TR/ID): $3-8 eCPM  → standard rewards
 *   T3 (rest):            $0.5-3 eCPM → slightly lower rewards
 *
 * Strategy:
 * - Detect country via SIM card (most reliable) → Locale fallback
 * - Scale reward VALUE (not frequency) by tier
 * - T1 users get higher base rewards because their eCPM pays for it
 * - This improves perceived value in high-CPM markets → better retention → higher LTV
 *
 * Example:
 *   Base reward = 10 LYX
 *   T1 user (US): 10 × 1.5 = 15 LYX  (still profitable at $25 eCPM)
 *   T2 user (IN): 10 × 1.0 = 10 LYX  (baseline)
 *   T3 user (NG): 10 × 0.7 = 7 LYX   (keeps economy balanced)
 */
public class GeoRewardOptimizer {
    private static final String TAG = "GeoRewardOptimizer";
    private static volatile GeoRewardOptimizer instance;

    private static final String PREFS_NAME = "geo_reward_prefs";

    // ═══════════ TIER CLASSIFICATION ═══════════

    public enum GeoTier {
        TIER_1(1.5f, "Premium"),     // High eCPM markets
        TIER_2(1.0f, "Standard"),    // Medium eCPM markets
        TIER_3(0.7f, "Emerging");    // Low eCPM markets

        public final float rewardMultiplier;
        public final String label;

        GeoTier(float rewardMultiplier, String label) {
            this.rewardMultiplier = rewardMultiplier;
            this.label = label;
        }
    }

    // T1: High eCPM ($15-40)
    private static final Set<String> TIER_1_COUNTRIES = new HashSet<>(Arrays.asList(
            "us", "gb", "ca", "au", "de", "fr", "jp", "kr", "no", "se",
            "dk", "fi", "ch", "at", "nl", "be", "ie", "nz", "sg", "il"
    ));

    // T2: Medium eCPM ($3-8)
    private static final Set<String> TIER_2_COUNTRIES = new HashSet<>(Arrays.asList(
            "br", "in", "mx", "tr", "id", "ph", "th", "vn", "co", "ar",
            "za", "my", "pl", "cz", "ro", "hu", "cl", "pe", "ua", "eg",
            "tw", "hk", "pt", "es", "it", "gr", "sa", "ae", "qa"
    ));

    // Everything else = T3

    // ═══════════ STATE ═══════════

    private final SharedPreferences prefs;
    private String detectedCountry = "";
    private GeoTier detectedTier = GeoTier.TIER_2;
    private boolean initialized = false;

    // ═══════════ SINGLETON ═══════════

    private GeoRewardOptimizer(Context context) {
        this.prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        detectCountry(context);
    }

    public static GeoRewardOptimizer getInstance(Context context) {
        if (instance == null) {
            synchronized (GeoRewardOptimizer.class) {
                if (instance == null) {
                    instance = new GeoRewardOptimizer(context);
                }
            }
        }
        return instance;
    }

    // ═══════════ CORE API ═══════════

    /**
     * Get the reward multiplier for the current user's country.
     */
    public float getRewardMultiplier() {
        return detectedTier.rewardMultiplier;
    }

    /**
     * Scale a base reward value by the user's geo tier.
     *
     * @param baseValue The default reward value
     * @return Scaled value (e.g., 10 × 1.5 = 15 for T1)
     */
    public float scaleRewardValue(float baseValue) {
        return baseValue * detectedTier.rewardMultiplier;
    }

    /**
     * Get the detected country tier.
     */
    public GeoTier getCountryTier() {
        return detectedTier;
    }

    /**
     * Get the detected 2-letter country code.
     */
    public String getDetectedCountry() {
        return detectedCountry;
    }

    /**
     * Whether this user is from a high-eCPM country (worth showing more valuable rewards).
     */
    public boolean isHighValueMarket() {
        return detectedTier == GeoTier.TIER_1;
    }

    /**
     * Get recommended ad frequency for this tier.
     * High-eCPM users can be shown fewer, higher-value ads.
     */
    public int getRecommendedDailyCap() {
        switch (detectedTier) {
            case TIER_1: return 4;  // Fewer ads, higher eCPM each
            case TIER_2: return 5;  // Balanced
            case TIER_3: return 6;  // More volume to compensate lower eCPM
            default:     return 5;
        }
    }

    /**
     * Get recommended cooldown between ads for this tier.
     */
    public long getRecommendedCooldownMs() {
        switch (detectedTier) {
            case TIER_1: return 25 * 60 * 1000L;  // 25 min (protect high-value users)
            case TIER_2: return 20 * 60 * 1000L;  // 20 min
            case TIER_3: return 15 * 60 * 1000L;  // 15 min (more opportunities)
            default:     return 20 * 60 * 1000L;
        }
    }

    // ═══════════ DETECTION ═══════════

    /**
     * Detect user country using SIM card → Locale fallback.
     * SIM card is most reliable (can't be spoofed easily).
     */
    private void detectCountry(Context context) {
        String country = "";

        // Method 1: SIM card country (most reliable)
        try {
            TelephonyManager tm = (TelephonyManager)
                    context.getSystemService(Context.TELEPHONY_SERVICE);
            if (tm != null) {
                String simCountry = tm.getSimCountryIso();
                if (simCountry != null && simCountry.length() == 2) {
                    country = simCountry.toLowerCase(Locale.US);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "SIM country detection failed", e);
        }

        // Method 2: Network country (works on devices without SIM)
        if (country.isEmpty()) {
            try {
                TelephonyManager tm = (TelephonyManager)
                        context.getSystemService(Context.TELEPHONY_SERVICE);
                if (tm != null) {
                    String networkCountry = tm.getNetworkCountryIso();
                    if (networkCountry != null && networkCountry.length() == 2) {
                        country = networkCountry.toLowerCase(Locale.US);
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "Network country detection failed", e);
            }
        }

        // Method 3: Locale fallback (less reliable but works on WiFi-only)
        if (country.isEmpty()) {
            try {
                country = Locale.getDefault().getCountry().toLowerCase(Locale.US);
            } catch (Exception e) {
                Log.w(TAG, "Locale country detection failed", e);
            }
        }

        // Classify
        detectedCountry = country;
        if (TIER_1_COUNTRIES.contains(country)) {
            detectedTier = GeoTier.TIER_1;
        } else if (TIER_2_COUNTRIES.contains(country)) {
            detectedTier = GeoTier.TIER_2;
        } else {
            detectedTier = GeoTier.TIER_3;
        }

        // Persist for analytics
        prefs.edit()
                .putString("country", detectedCountry)
                .putString("tier", detectedTier.name())
                .apply();

        initialized = true;
        Log.d(TAG, "Country detected: " + detectedCountry + " → " + detectedTier.label
                + " (multiplier: " + detectedTier.rewardMultiplier + "×)");
    }

    /**
     * Force re-detect country (e.g., after SIM swap).
     */
    public void refresh(Context context) {
        detectCountry(context);
    }

    public static synchronized void resetInstance() {
        instance = null;
    }
}

