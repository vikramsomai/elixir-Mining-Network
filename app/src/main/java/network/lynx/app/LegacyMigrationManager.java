package network.lynx.app;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.MutableData;
import com.google.firebase.database.ServerValue;
import com.google.firebase.database.Transaction;
import com.google.firebase.database.ValueEventListener;

import java.util.HashMap;
import java.util.Map;

/**
 * LegacyMigrationManager — "OG Founder Vault"
 * Atomic, exploit-proof legacy user migration for Lynx Network 2.0.
 *
 * Safely migrates legacy v1 users (e.g. 632,000+ coins) without breaking
 * v2 season reward economics ($1.00 = 10,000 LYX) while preserving historical balance
 * snapshots in the OG Vault and granting permanent OG perks without race conditions
 * or double-migration risk.
 */
public class LegacyMigrationManager {
    private static final String TAG = "LegacyMigrationManager";

    // Prefs keys
    public static final String PREF_IS_OG_FOUNDER = "isOgFounder";
    public static final String PREF_OG_TIER = "ogTier";
    public static final String PREF_LEGACY_COINS_SNAPSHOT = "legacyCoinsSnapshot";
    public static final String PREF_V2_MIGRATED = "v2Migrated";
    public static final String PREF_OG_WELCOME_SHOWN = "ogWelcomeShown";

    // OG Tiers
    public static final String TIER_DIAMOND = "DIAMOND_OG";
    public static final String TIER_GOLD = "GOLD_OG";
    public static final String TIER_FOUNDER = "FOUNDER_OG";
    public static final String TIER_NONE = "NONE";

    // Thresholds & Limits
    public static final double TIER_DIAMOND_THRESHOLD = 500000.0;
    public static final double TIER_GOLD_THRESHOLD = 100000.0;
    public static final double MAX_STARTER_LYX = 5000.0; // Max $0.50 starter grant

    public interface MigrationCallback {
        void onMigrationComplete(boolean success, boolean isOg, double starterLyx, double legacyCoins);
    }

    /**
     * Entry point to guarantee migration runs right after authentication in MainActivity.
     */
    public static void migrateIfNeeded(@Nullable String uid, @Nullable MigrationCallback callback) {
        if (uid == null || uid.isEmpty()) {
            FirebaseUser u = FirebaseAuth.getInstance().getCurrentUser();
            if (u != null) uid = u.getUid();
        }
        if (uid == null || uid.isEmpty()) {
            if (callback != null) callback.onMigrationComplete(false, false, 0, 0);
            return;
        }

        final String finalUid = uid;
        final DatabaseReference userRef = FirebaseDatabase.getInstance().getReference("users").child(finalUid);

        userRef.runTransaction(new Transaction.Handler() {
            private boolean isNewMigration = false;
            private boolean migratedAsOg = false;
            private double snapshotBalance = 0.0;
            private double starterLyxGranted = 0.0;
            private String resolvedTier = TIER_NONE;

            @NonNull
            @Override
            public Transaction.Result doTransaction(@NonNull MutableData mutableData) {
                if (mutableData.getValue() == null) {
                    return Transaction.success(mutableData);
                }

                Boolean v2Migrated = mutableData.child("v2Migrated").getValue(Boolean.class);
                if (v2Migrated != null && v2Migrated) {
                    // Strictly idempotent: Already migrated on server, abort cleanly without changes
                    isNewMigration = false;
                    return Transaction.success(mutableData);
                }

                // First-time migration for this account
                isNewMigration = true;

                Object rawCoins = mutableData.child("totalcoins").getValue();
                if (rawCoins == null) rawCoins = mutableData.child("totalCoins").getValue();
                double oldTotalCoins = 0.0;
                if (rawCoins instanceof Number) {
                    oldTotalCoins = ((Number) rawCoins).doubleValue();
                } else if (rawCoins != null) {
                    try { oldTotalCoins = Double.parseDouble(rawCoins.toString()); } catch (Exception ignored) {}
                }

                if (oldTotalCoins > 50.0) {
                    // Case A: Legacy User (e.g. 632,000 legacy coins)
                    migratedAsOg = true;
                    snapshotBalance = oldTotalCoins;
                    starterLyxGranted = Math.min(MAX_STARTER_LYX, Math.floor(oldTotalCoins / 100.0));

                    if (oldTotalCoins >= TIER_DIAMOND_THRESHOLD) {
                        resolvedTier = TIER_DIAMOND;
                    } else if (oldTotalCoins >= TIER_GOLD_THRESHOLD) {
                        resolvedTier = TIER_GOLD;
                    } else {
                        resolvedTier = TIER_FOUNDER;
                    }

                    long legacySnapshotAt = System.currentTimeMillis();

                    Long existingV2Days = mutableData.child("v2ActiveDays").getValue(Long.class);
                    long activeDays = 1L;
                    if (existingV2Days != null && existingV2Days > 0) {
                        activeDays = existingV2Days;
                    }

                    // Save immutable snapshot & updated economy state
                    mutableData.child("legacyCoins").setValue(oldTotalCoins);
                    mutableData.child("legacyCoinsSnapshot").setValue(oldTotalCoins);
                    mutableData.child("legacySnapshotAt").setValue(legacySnapshotAt);
                    mutableData.child("totalcoins").setValue(starterLyxGranted);
                    mutableData.child("isOgFounder").setValue(true);
                    mutableData.child("ogTier").setValue(resolvedTier);
                    mutableData.child("v2Migrated").setValue(true);
                    mutableData.child("v2ActiveDays").setValue(activeDays);
                } else {
                    // Case B: New or very low balance user
                    migratedAsOg = false;
                    snapshotBalance = 0.0;
                    starterLyxGranted = 0.0;
                    resolvedTier = TIER_NONE;

                    mutableData.child("legacyCoins").setValue(0.0);
                    mutableData.child("legacyCoinsSnapshot").setValue(0.0);
                    mutableData.child("isOgFounder").setValue(false);
                    mutableData.child("ogTier").setValue(TIER_NONE);
                    mutableData.child("v2Migrated").setValue(true);
                }

                return Transaction.success(mutableData);
            }

            @Override
            public void onComplete(DatabaseError error, boolean committed, DataSnapshot currentData) {
                if (error != null) {
                    Log.e(TAG, "Legacy migration transaction failed: " + error.getMessage());
                    if (callback != null) callback.onMigrationComplete(false, false, 0, 0);
                    return;
                }

                if (!committed || currentData == null || !currentData.exists()) {
                    Log.w(TAG, "Legacy migration transaction was not committed.");
                    if (callback != null) callback.onMigrationComplete(false, false, 0, 0);
                    return;
                }

                Boolean isOg = currentData.child("isOgFounder").getValue(Boolean.class);
                boolean ogUser = isOg != null && isOg;

                String tier = currentData.child("ogTier").getValue(String.class);
                if (tier == null) tier = TIER_NONE;

                Object snapObj = currentData.child("legacyCoinsSnapshot").getValue();
                double snapCoins = 0.0;
                if (snapObj instanceof Number) {
                    snapCoins = ((Number) snapObj).doubleValue();
                } else {
                    Object legacyObj = currentData.child("legacyCoins").getValue();
                    if (legacyObj instanceof Number) snapCoins = ((Number) legacyObj).doubleValue();
                }

                Object currentCoinsObj = currentData.child("totalcoins").getValue();
                double currentLyx = 0.0;
                if (currentCoinsObj instanceof Number) {
                    currentLyx = ((Number) currentCoinsObj).doubleValue();
                }

                // Sync local application context and caches
                Context context = LynxApplication.getAppContext();
                if (context != null) {
                    SharedPreferences prefs = context.getSharedPreferences("userData", Context.MODE_PRIVATE);
                    prefs.edit()
                            .putBoolean(PREF_V2_MIGRATED, true)
                            .putBoolean(PREF_IS_OG_FOUNDER, ogUser)
                            .putString(PREF_OG_TIER, tier)
                            .putFloat(PREF_LEGACY_COINS_SNAPSHOT, (float) snapCoins)
                            .putFloat("baseTotalCoins", (float) currentLyx)
                            .putFloat("totalCoins", (float) currentLyx)
                            .putFloat("cachedBalance", (float) currentLyx)
                            .apply();

                    SharedPreferences enginePrefs = context.getSharedPreferences("MiningEngine", Context.MODE_PRIVATE);
                    enginePrefs.edit()
                            .putFloat("totalCoins", (float) currentLyx)
                            .putFloat("cachedBalance", (float) currentLyx)
                            .apply();

                    // Invalidate stale leaderboard cache containing 632k balance
                    SharedPreferences lbCache = context.getSharedPreferences("leaderboard_cache", Context.MODE_PRIVATE);
                    lbCache.edit().clear().apply();

                    try {
                        MiningSyncManager sm = MiningSyncManager.getInstance(context);
                        if (sm != null) {
                            sm.setCachedTotalCoins(currentLyx);
                        }
                    } catch (Exception ignored) {}
                }

                if (callback != null) {
                    callback.onMigrationComplete(true, ogUser, currentLyx, snapCoins);
                }
            }
        });
    }

    /**
     * UI helper called from Activities/Fragments. Runs migrateIfNeeded and presents
     * the celebratory modal if user is OG and modal hasn't been shown yet.
     */
    public static void checkAndMigrateUser(@NonNull Activity activity) {
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) return;

        final String uid = user.getUid();
        migrateIfNeeded(uid, (success, isOg, starterLyx, legacyCoins) -> {
            if (activity.isFinishing() || activity.isDestroyed()) return;

            SharedPreferences prefs = activity.getSharedPreferences("userData", Context.MODE_PRIVATE);
            boolean welcomeShown = prefs.getBoolean(PREF_OG_WELCOME_SHOWN, false);

            if (isOg && !welcomeShown) {
                // Ensure marked shown so it only displays once
                prefs.edit().putBoolean(PREF_OG_WELCOME_SHOWN, true).apply();
                FirebaseDatabase.getInstance().getReference("users").child(uid).child("ogWelcomeShown").setValue(true);

                String tier = prefs.getString(PREF_OG_TIER, TIER_FOUNDER);
                double finalSnap = legacyCoins > 0 ? legacyCoins : prefs.getFloat(PREF_LEGACY_COINS_SNAPSHOT, 0f);
                double finalStarter = starterLyx > 0 ? starterLyx : prefs.getFloat("totalCoins", 0f);

                activity.runOnUiThread(() -> OgWelcomeDialog.show(activity, finalSnap, finalStarter, tier));
            }
        });
    }
}
