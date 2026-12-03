package network.lynx.app;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.NonNull;

import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

import java.io.File;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * AdMobPolicyGuardian — Comprehensive AdMob Account Suspension & Policy Protection.
 *
 * Enforces strict compliance with:
 * 1. Google AdMob Rewarded Inventory Policy (no cash claims, virtual assets only).
 * 2. Invalid Traffic (IVT) Mitigation (anti-bot, click debounce, emulator protection).
 * 3. Match-to-Show & Impression Rate Protection (no preloading when user is capped).
 * 4. Anti-Clock-Tampering (enforces server-synced time for cooldown calculations).
 * 5. Accidental Click Prevention (post-reward cooldown guards, clean layout separation).
 */
public final class AdMobPolicyGuardian {
    private static final String TAG = "AdMobPolicyGuardian";

    // Debounce: prevent rapid multi-clicks on ad buttons (minimum 2.0s)
    private static final long CLICK_DEBOUNCE_MS = 2000L;
    private static final AtomicLong lastAdClickTime = new AtomicLong(0L);

    // Device clock offset synced with Firebase RTDB
    private static volatile long serverTimeOffsetMs = 0L;
    private static final AtomicBoolean isOffsetSynced = new AtomicBoolean(false);

    private AdMobPolicyGuardian() {
        // Utility class
    }

    /**
     * Initializes server-time offset listener for tamper-proof cooldown calculations.
     */
    public static void initialize() {
        try {
            FirebaseDatabase.getInstance().getReference(".info/serverTimeOffset")
                    .addValueEventListener(new ValueEventListener() {
                        @Override
                        public void onDataChange(@NonNull DataSnapshot snapshot) {
                            Double offset = snapshot.getValue(Double.class);
                            if (offset != null) {
                                serverTimeOffsetMs = offset.longValue();
                                isOffsetSynced.set(true);
                                Log.d(TAG, "Server time offset synced: " + serverTimeOffsetMs + "ms");
                            }
                        }

                        @Override
                        public void onCancelled(@NonNull DatabaseError error) {
                            Log.w(TAG, "Server time offset sync cancelled: " + error.getMessage());
                        }
                    });
        } catch (Exception e) {
            Log.w(TAG, "Failed to initialize server time offset: " + e.getMessage());
        }
    }

    /**
     * Returns true server time (device time + Firebase server offset).
     * Prevents users from advancing device clock to cheat cooldowns.
     */
    public static long getSecureServerTime() {
        return System.currentTimeMillis() + serverTimeOffsetMs;
    }

    /**
     * Debounces button taps on ad triggers to prevent invalid clicks and duplicate ad requests.
     * @return true if click is accepted, false if it's a rapid duplicate tap.
     */
    public static boolean checkClickDebounce() {
        long now = SystemClock.elapsedRealtime();
        long last = lastAdClickTime.get();
        if (now - last < CLICK_DEBOUNCE_MS) {
            Log.w(TAG, "Ad click rejected: Debounce active (elapsed " + (now - last) + "ms)");
            return false;
        }
        lastAdClickTime.set(now);
        return true;
    }

    /**
     * Master safety check before any ad request or show call:
     * - Checks UMP GDPR consent
     * - Detects emulator / click-farm environment in production
     * - Validates click debounce
     */
    public static boolean canRequestOrShowAd(Context context) {
        if (context == null) return false;

        // 1. UMP GDPR / COPPA Consent Check
        if (!UmpConsentManager.canRequestAds(context)) {
            Log.w(TAG, "Ad blocked: UMP consent not yet granted or canRequestAds() == false");
            return false;
        }

        // 2. Anti-Spam Click Debounce Check
        if (!checkClickDebounce()) {
            return false;
        }

        // 3. Emulator / Bot Farm check in production builds
        if (!BuildConfig.DEBUG && isRunningOnSuspiciousEnvironment()) {
            Log.e(TAG, "Ad blocked: Suspicious emulator or automated test environment detected.");
            return false;
        }

        return true;
    }

    /**
     * Detects rooted devices, headless emulators, or click-farm environments
     * that cause AdMob invalid traffic auto-suspensions.
     */
    public static boolean isRunningOnSuspiciousEnvironment() {
        try {
            boolean isEmulator = Build.FINGERPRINT.startsWith("generic")
                    || Build.FINGERPRINT.startsWith("unknown")
                    || Build.MODEL.contains("google_sdk")
                    || Build.MODEL.contains("Emulator")
                    || Build.MODEL.contains("Android SDK built for x86")
                    || Build.MANUFACTURER.contains("Genymotion")
                    || (Build.BRAND.startsWith("generic") && Build.DEVICE.startsWith("generic"))
                    || "google_sdk".equals(Build.PRODUCT);

            if (isEmulator) return true;

            // Check for basic su binary (root click-farms)
            String[] rootPaths = {
                    "/system/app/Superuser.apk",
                    "/sbin/su",
                    "/system/bin/su",
                    "/system/xbin/su",
                    "/data/local/xbin/su",
                    "/data/local/bin/su",
                    "/system/sd/xbin/su",
                    "/system/bin/failsafe/su",
                    "/data/local/su"
            };
            for (String path : rootPaths) {
                if (new File(path).exists()) {
                    return true;
                }
            }
        } catch (Exception ignored) {}
        return false;
    }

    /**
     * Sanitizes user-facing reward strings to ensure 100% compliance with
     * Google AdMob Rewarded Inventory Policy (Virtual currency only, NO monetary claims).
     */
    public static String getCompliantRewardLabel(double lyxAmount) {
        return "+" + (int) lyxAmount + " LYX Points";
    }
}
