package network.lynx.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Centralized Session Manager
 *
 * SENIOR DEVELOPER BEST PRACTICES:
 * - Single source of truth for user session
 * - Secure credential storage
 * - Session timeout handling
 * - Multi-device session management
 * - Automatic token refresh
 */
public class SessionManager {
    private static final String TAG = "SessionManager";
    private static final String PREFS_NAME = "user_session";

    // Session keys
    private static final String KEY_USER_ID = "user_id";
    private static final String KEY_USER_EMAIL = "user_email";
    private static final String KEY_USER_NAME = "user_name";
    private static final String KEY_REFERRAL_CODE = "referral_code";
    private static final String KEY_LOGIN_TIME = "login_time";
    private static final String KEY_LAST_ACTIVE = "last_active";
    private static final String KEY_IS_LOGGED_IN = "is_logged_in";
    private static final String KEY_TOTAL_COINS = "total_coins";
    private static final String KEY_HAS_PERMANENT_BOOST = "has_permanent_boost";
    private static final String KEY_REFERRAL_COUNT = "referral_count";

    // Session timeout (30 days)
    private static final long SESSION_TIMEOUT_MS = 30L * 24 * 60 * 60 * 1000;

    private static SessionManager instance;
    private final SharedPreferences prefs;
    private final Context context;

    private SessionManager(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static synchronized SessionManager getInstance(Context context) {
        if (instance == null) {
            instance = new SessionManager(context);
        }
        return instance;
    }

    // ============================================
    // LOGIN / LOGOUT
    // ============================================

    /**
     * Create session after successful login
     */
    public void createSession(String userId, String email, String name, String referralCode) {
        prefs.edit()
                .putString(KEY_USER_ID, userId)
                .putString(KEY_USER_EMAIL, email)
                .putString(KEY_USER_NAME, name)
                .putString(KEY_REFERRAL_CODE, referralCode)
                .putLong(KEY_LOGIN_TIME, System.currentTimeMillis())
                .putLong(KEY_LAST_ACTIVE, System.currentTimeMillis())
                .putBoolean(KEY_IS_LOGGED_IN, true)
                .apply();

        Log.d(TAG, "Session created for user: " + userId);
    }

    /**
     * Update session activity timestamp
     */
    public void updateActivity() {
        if (isLoggedIn()) {
            prefs.edit().putLong(KEY_LAST_ACTIVE, System.currentTimeMillis()).apply();
        }
    }

    private static final AtomicBoolean isLoggingOut = new AtomicBoolean(false);

    public static boolean isLoggingOut() {
        return isLoggingOut.get();
    }

    /**
     * Unified, single-point-of-truth logout.
     * Prevents duplicate simultaneous transitions to LoginActivity.
     */
    public void performLogout(Activity currentActivity) {
        if (!isLoggingOut.compareAndSet(false, true)) {
            Log.d(TAG, "Logout already in progress. Ignoring redundant call.");
            return;
        }

        try {
            Context ctx = currentActivity != null ? currentActivity : context;
            String userId = getUserId();
            if (userId == null && FirebaseAuth.getInstance().getCurrentUser() != null) {
                userId = FirebaseAuth.getInstance().getCurrentUser().getUid();
            }

            // 1. Reset all singleton managers to prevent cross-account data leaks
            try {
                BoostManager.resetInstance();
                MiningSyncManager.resetInstance();
                MiningStreakManager.resetInstance();
                AchievementManager.resetInstance();
                WalletManager.resetInstance();
                BadgeService.resetInstance();
                EngagementFeaturesManager.resetInstance();
                AntiCheatValidator.resetInstance();
                AdManager.getInstance().clearCache();
                UserRepository.getInstance().clearOnSignOut();
                // These hold the previous user's balance / referral count / level in memory and
                // in non-uid-scoped prefs, so the next account briefly (or offline: persistently)
                // saw the old user's balance and mining rate.
                MiningEngine.resetInstance();
                MiningLevelManager.resetInstance();
                InactivityLockManager.resetInstance(); // in-memory isLocked of the old account
                NetworkStatsManager.resetInstance(); // previous user's referral/team stats
                Log.d(TAG, "All singleton managers reset for logout");
            } catch (Exception e) {
                Log.e(TAG, "Error resetting managers", e);
            }

            // Reset per-launch season rollover flag for next login
            try {
                SeasonRolloverService.getInstance(ctx).resetLaunchFlag();
            } catch (Exception ignored) {}

            // 2. Unsubscribe FCM
            try {
                FCMTokenManager.getInstance(ctx).clearServerTokenForCurrentUser();
            } catch (Exception ignored) {}
            try {
                FCMTokenManager.getInstance(ctx).unsubscribeAll();
            } catch (Exception ignored) {}

            // 3. Clear session preferences
            prefs.edit().clear().apply();

            // 4. Clear ALL user-scoped and app SharedPreferences
            try {
                if (userId != null && !userId.isEmpty()) {
                    ctx.getSharedPreferences("user_checkin_" + userId, Context.MODE_PRIVATE).edit().clear().apply();
                    ctx.getSharedPreferences("MiningSync_" + userId, Context.MODE_PRIVATE).edit().clear().apply();
                    ctx.getSharedPreferences("TokenPrefs_" + userId, Context.MODE_PRIVATE).edit().clear().apply();
                    ctx.getSharedPreferences("BoostManager_" + userId, Context.MODE_PRIVATE).edit().clear().apply();
                    ctx.getSharedPreferences("Achievements_" + userId, Context.MODE_PRIVATE).edit().clear().apply();
                    ctx.getSharedPreferences("HourlyBonus_" + userId, Context.MODE_PRIVATE).edit().clear().apply();
                    ctx.getSharedPreferences("LuckyNumber_" + userId, Context.MODE_PRIVATE).edit().clear().apply();
                    ctx.getSharedPreferences("ScratchCard_" + userId, Context.MODE_PRIVATE).edit().clear().apply();
                    ctx.getSharedPreferences("MiningStreak_" + userId, Context.MODE_PRIVATE).edit().clear().apply();
                    ctx.getSharedPreferences("TaskManager_" + userId, Context.MODE_PRIVATE).edit().clear().apply();
                    ctx.getSharedPreferences("spinPrefs_" + userId, Context.MODE_PRIVATE).edit().clear().apply();
                    ReferralUtils.clearUserPrefs(ctx, userId);
                }
                ctx.getSharedPreferences("userData", Context.MODE_PRIVATE).edit().clear().apply();
                ctx.getSharedPreferences("spinPrefs", Context.MODE_PRIVATE).edit().clear().apply();
                ctx.getSharedPreferences("mining_prefs", Context.MODE_PRIVATE).edit().clear().apply();
                ctx.getSharedPreferences("inactivity_lock", Context.MODE_PRIVATE).edit().clear().apply();
                ctx.getSharedPreferences("mining_repo_cache", Context.MODE_PRIVATE).edit().clear().apply();
                ctx.getSharedPreferences("MiningEngine", Context.MODE_PRIVATE).edit().clear().apply();
                ctx.getSharedPreferences("mining_level", Context.MODE_PRIVATE).edit().clear().apply();
                Log.d(TAG, "All user and app preferences cleared for logout");
            } catch (Exception e) {
                Log.e(TAG, "Error clearing preferences", e);
            }

            // 5. Firebase sign out
            try {
                if (FirebaseAuth.getInstance().getCurrentUser() != null) {
                    FirebaseAuth.getInstance().signOut();
                }
            } catch (Exception ignored) {}
            signOutGoogle(context);

            // 6. Single clean navigation to LoginActivity
            Context launchCtx = currentActivity != null ? currentActivity : context;
            Intent intent = new Intent(launchCtx, LoginActivity.class);
            intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            launchCtx.startActivity(intent);

            if (currentActivity != null && !currentActivity.isFinishing()) {
                currentActivity.finish();
            }
        } finally {
            // Reset flag after transition completes
            new Handler(Looper.getMainLooper()).postDelayed(() -> isLoggingOut.set(false), 1500);
        }
    }

    /**
     * Forget the Google account cached by Google Sign-In. Firebase signOut() alone left it
     * cached, so after logout "Continue with Google" silently signed the same account back in
     * instead of showing the account picker.
     */
    public static void signOutGoogle(@androidx.annotation.Nullable Context ctx) {
        if (ctx == null) return;
        try {
            com.google.android.gms.auth.api.signin.GoogleSignIn.getClient(ctx.getApplicationContext(),
                    com.google.android.gms.auth.api.signin.GoogleSignInOptions.DEFAULT_SIGN_IN).signOut();
        } catch (Exception e) {
            Log.w(TAG, "Google sign-out failed", e);
        }
    }

    /**
     * End session (logout)
     */
    public void endSession() {
        String userId = getUserId();

        prefs.edit()
                .remove(KEY_USER_ID)
                .remove(KEY_USER_EMAIL)
                .remove(KEY_USER_NAME)
                .remove(KEY_REFERRAL_CODE)
                .remove(KEY_LOGIN_TIME)
                .remove(KEY_IS_LOGGED_IN)
                .remove(KEY_TOTAL_COINS)
                .remove(KEY_HAS_PERMANENT_BOOST)
                .remove(KEY_REFERRAL_COUNT)
                .apply();

        // Sign out from Firebase
        try {
            FirebaseAuth.getInstance().signOut();
        } catch (Exception e) {
            Log.e(TAG, "Error signing out from Firebase", e);
        }
        signOutGoogle(context);

        // Reset managers
        try {
            MiningSyncManager.resetInstance();
        } catch (Exception e) {
            Log.e(TAG, "Error resetting MiningSyncManager", e);
        }
        try {
            UserRepository.getInstance().clearOnSignOut();
        } catch (Exception e) {
            Log.e(TAG, "Error detaching UserRepository listener", e);
        }

        Log.d(TAG, "Session ended for user: " + userId);
    }

    // ============================================
    // SESSION VALIDATION
    // ============================================

    /**
     * Check if user is logged in with valid session
     */
    public boolean isLoggedIn() {
        if (!prefs.getBoolean(KEY_IS_LOGGED_IN, false)) {
            return false;
        }

        // Check Firebase auth state
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) {
            // Firebase session expired, clear local session
            endSession();
            return false;
        }

        // Check session timeout
        long lastActive = prefs.getLong(KEY_LAST_ACTIVE, 0);
        if (System.currentTimeMillis() - lastActive > SESSION_TIMEOUT_MS) {
            Log.d(TAG, "Session timed out");
            endSession();
            return false;
        }

        return true;
    }

    /**
     * Check if session needs refresh
     */
    public boolean needsRefresh() {
        long lastActive = prefs.getLong(KEY_LAST_ACTIVE, 0);
        long timeSinceActive = System.currentTimeMillis() - lastActive;

        // Refresh if inactive for more than 1 hour
        return timeSinceActive > (60 * 60 * 1000);
    }

    // ============================================
    // GETTERS
    // ============================================

    public String getUserId() {
        return prefs.getString(KEY_USER_ID, null);
    }

    public String getUserEmail() {
        return prefs.getString(KEY_USER_EMAIL, null);
    }

    public String getUserName() {
        return prefs.getString(KEY_USER_NAME, null);
    }

    public String getReferralCode() {
        return prefs.getString(KEY_REFERRAL_CODE, null);
    }

    public long getLoginTime() {
        return prefs.getLong(KEY_LOGIN_TIME, 0);
    }

    public long getLastActive() {
        return prefs.getLong(KEY_LAST_ACTIVE, 0);
    }

    public float getTotalCoins() {
        return prefs.getFloat(KEY_TOTAL_COINS, 0f);
    }

    public boolean hasPermanentBoost() {
        return prefs.getBoolean(KEY_HAS_PERMANENT_BOOST, false);
    }

    public int getReferralCount() {
        return prefs.getInt(KEY_REFERRAL_COUNT, 0);
    }

    // ============================================
    // SETTERS (for caching)
    // ============================================

    public void setTotalCoins(float coins) {
        prefs.edit().putFloat(KEY_TOTAL_COINS, coins).apply();
    }

    public void setHasPermanentBoost(boolean hasBoost) {
        prefs.edit().putBoolean(KEY_HAS_PERMANENT_BOOST, hasBoost).apply();
    }

    public void setReferralCount(int count) {
        prefs.edit().putInt(KEY_REFERRAL_COUNT, count).apply();
    }

    public void setReferralCode(String code) {
        prefs.edit().putString(KEY_REFERRAL_CODE, code).apply();
    }

    public void setUserName(String name) {
        prefs.edit().putString(KEY_USER_NAME, name).apply();
    }

    // ============================================
    // SYNC WITH FIREBASE
    // ============================================

    /**
     * Update local session from Firebase user
     */
    public void syncFromFirebase() {
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) return;

        String currentUserId = getUserId();
        if (currentUserId != null && !currentUserId.equals(user.getUid())) {
            // User changed, clear old session
            endSession();
        }

        prefs.edit()
                .putString(KEY_USER_ID, user.getUid())
                .putString(KEY_USER_EMAIL, user.getEmail())
                .putString(KEY_USER_NAME, user.getDisplayName())
                .putLong(KEY_LAST_ACTIVE, System.currentTimeMillis())
                .putBoolean(KEY_IS_LOGGED_IN, true)
                .apply();

        Log.d(TAG, "Session synced from Firebase");
    }

    /**
     * Get session duration in milliseconds
     */
    public long getSessionDuration() {
        long loginTime = getLoginTime();
        if (loginTime == 0) return 0;
        return System.currentTimeMillis() - loginTime;
    }

    /**
     * Check if this is a new user (first day)
     */
    public boolean isNewUser() {
        long loginTime = getLoginTime();
        if (loginTime == 0) return true;

        long daysSinceLogin = (System.currentTimeMillis() - loginTime) / (24 * 60 * 60 * 1000);
        return daysSinceLogin < 1;
    }

    /**
     * Get user tier based on activity
     */
    public UserTier getUserTier() {
        int referrals = getReferralCount();
        float coins = getTotalCoins();

        if (referrals >= 10 && coins >= 1000) {
            return UserTier.PLATINUM;
        } else if (referrals >= 5 && coins >= 500) {
            return UserTier.GOLD;
        } else if (referrals >= 3 && coins >= 100) {
            return UserTier.SILVER;
        }
        return UserTier.BRONZE;
    }

    public enum UserTier {
        BRONZE(1.0f),
        SILVER(1.1f),
        GOLD(1.2f),
        PLATINUM(1.5f);

        public final float bonusMultiplier;

        UserTier(float multiplier) {
            this.bonusMultiplier = multiplier;
        }
    }
}

