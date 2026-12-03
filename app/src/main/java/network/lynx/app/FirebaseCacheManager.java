package network.lynx.app;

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
import com.google.firebase.database.ServerValue;
import com.google.firebase.database.ValueEventListener;

import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * FirebaseCacheManager - Centralized Firebase data caching to reduce database calls
 *
 * Features:
 * - Single source of truth for user data
 * - Smart caching with TTL (time-to-live)
 * - Debounced refresh to prevent excessive reads
 * - Real-time listener for critical data only
 * - Offline support with local cache fallback
 */
public class FirebaseCacheManager {
    private static final String TAG = "FirebaseCacheManager";
    private static final String PREFS_NAME = "firebase_cache";

    // Cache TTL settings
    private static final long BALANCE_CACHE_TTL = 30 * 1000L; // 30 seconds for balance
    private static final long USER_DATA_CACHE_TTL = 60 * 1000L; // 1 minute for user data
    private static final long STATS_CACHE_TTL = 5 * 60 * 1000L; // 5 minutes for stats
    private static final long MIN_REFRESH_INTERVAL = 10 * 1000L; // Min 10 seconds between refreshes

    private static FirebaseCacheManager instance;
    private final Context context;
    private final SharedPreferences prefs;

    // Cached data
    private double cachedBalance = 0;
    private long balanceCacheTime = 0;
    private String cachedUsername = "";
    private String cachedReferralCode = "";
    private boolean cachedIsOgLegend = false;
    private boolean cachedIsAmbassador = false;
    private int cachedStreakCount = 0;
    private double cachedTotalStreak = 0;

    // Season data cache
    private Integer cachedActiveSeason = null;
    private double cachedSeasonCoins = 0;
    private double cachedLegacyTotalCoins = 0;
    private int cachedVerifiedReferrals = 0;
    private int cachedCoreCircleCount = 0;

    // Badges cache — badgeId -> unlocked
    private final Map<String, Boolean> cachedBadges = new HashMap<>();

    private long userDataCacheTime = 0;

    // Network config cache (/config/network) - read-only, no Firebase Admin writes from client
    private double cachedBaseRate = 1.25;
    private long cachedCurrentUsersCount = 0;
    private long cachedNextHalvingAt = 0L;
    private long networkConfigCacheTime = 0;
    private static final long NETWORK_CONFIG_CACHE_TTL = 5 * 60 * 1000L; // 5 minutes

    // Mining state cache
    private boolean cachedMiningActive = false;
    private long cachedMiningStartTime = 0;
    private long miningStateCacheTime = 0;

    // Refresh tracking
    private long lastRefreshTime = 0;
    private boolean isRefreshing = false;

    // Listeners
    private final List<BalanceUpdateListener> balanceListeners = new CopyOnWriteArrayList<>();
    private final List<UserDataUpdateListener> userDataListeners = new CopyOnWriteArrayList<>();
    private final List<BadgeUpdateListener> badgeListeners = new CopyOnWriteArrayList<>();

    // Firebase references
    private DatabaseReference userRef;
    private ValueEventListener balanceListener;
    private String currentUserId;

    public interface BalanceUpdateListener {
        void onBalanceUpdated(double balance);
    }

    public interface UserDataUpdateListener {
        void onUserDataUpdated(String username, int streakCount, double totalStreak);
    }

    public interface BadgeUpdateListener {
        void onBadgeUnlocked(String badgeId, String badgeTitle);
    }

    private FirebaseCacheManager(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        loadCacheFromPrefs();
        setupAuthListener();
    }

    public static synchronized FirebaseCacheManager getInstance(Context context) {
        if (instance == null) {
            instance = new FirebaseCacheManager(context);
        }
        return instance;
    }

    private void setupAuthListener() {
        FirebaseAuth.getInstance().addAuthStateListener(auth -> {
            FirebaseUser user = auth.getCurrentUser();
            if (user != null) {
                if (!user.getUid().equals(currentUserId)) {
                    currentUserId = user.getUid();
                    setupRealtimeListener();
                    refreshAllData();
                }
            } else {
                currentUserId = null;
                removeRealtimeListener();
                clearCache();
            }
        });

        // Initialize if user already logged in
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user != null) {
            currentUserId = user.getUid();
            setupRealtimeListener();
        }
    }

    /**
     * Setup a single realtime listener for balance only (most critical data)
     * Other data uses single-value events to reduce bandwidth
     */
    private void setupRealtimeListener() {
        if (currentUserId == null) return;

        removeRealtimeListener();

        userRef = FirebaseDatabase.getInstance().getReference("users").child(currentUserId);

        // Only listen to balance in realtime - other data can be cached longer
        balanceListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (snapshot.exists()) {
                    // Update balance
                    Object balanceObj = snapshot.child("totalcoins").getValue();
                    if (balanceObj != null) {
                        double newBalance = parseDouble(balanceObj);
                        if (newBalance != cachedBalance) {
                            cachedBalance = newBalance;
                            balanceCacheTime = System.currentTimeMillis();
                            saveCacheToPrefs();
                            notifyBalanceListeners();
                            Log.d(TAG, "Balance updated from realtime listener: " + cachedBalance);
                        }
                    }

                    // Also cache other frequently accessed data
                    String username = snapshot.child("username").getValue(String.class);
                    if (username != null) cachedUsername = username;

                    String refCode = snapshot.child("referralCode").getValue(String.class);
                    if (refCode != null) cachedReferralCode = refCode;

                    Boolean og = snapshot.child("isOgLegend").getValue(Boolean.class);
                    if (og != null) cachedIsOgLegend = og;

                    Boolean ambassador = snapshot.child("isAmbassador").getValue(Boolean.class);
                    if (ambassador != null) cachedIsAmbassador = ambassador;

                    Integer streak = snapshot.child("streakCount").getValue(Integer.class);
                    if (streak != null) cachedStreakCount = streak;

                    Object totalStreakObj = snapshot.child("totalStreak").getValue();
                    if (totalStreakObj != null) cachedTotalStreak = parseDouble(totalStreakObj);

                    // Season data
                    Object activeSeasonObj = snapshot.child("activeSeason").getValue();
                    if (activeSeasonObj instanceof Number) {
                        cachedActiveSeason = ((Number) activeSeasonObj).intValue();
                    }

                    Object seasonCoinsObj = snapshot.child("seasonCoins").getValue();
                    if (seasonCoinsObj != null) {
                        cachedSeasonCoins = parseDouble(seasonCoinsObj);
                    }

                    Object legacyCoinsObj = snapshot.child("legacyTotalCoins").getValue();
                    if (legacyCoinsObj != null) {
                        cachedLegacyTotalCoins = parseDouble(legacyCoinsObj);
                    }

                    Object verifiedRefsObj = snapshot.child("verifiedReferrals").getValue();
                    if (verifiedRefsObj instanceof Number) {
                        cachedVerifiedReferrals = ((Number) verifiedRefsObj).intValue();
                    }

                    Object coreCircleObj = snapshot.child("coreCircleCount").getValue();
                    if (coreCircleObj instanceof Number) {
                        cachedCoreCircleCount = ((Number) coreCircleObj).intValue();
                    }

                    // Badges
                    DataSnapshot badgesSnapshot = snapshot.child("badges");
                    if (badgesSnapshot.exists()) {
                        cachedBadges.clear();
                        for (DataSnapshot badgeSnap : badgesSnapshot.getChildren()) {
                            Boolean unlocked = badgeSnap.getValue(Boolean.class);
                            if (unlocked != null && unlocked) {
                                cachedBadges.put(badgeSnap.getKey(), true);
                            }
                        }
                    }

                    // Mining state
                    Object miningActive = snapshot.child("mining/isMiningActive").getValue();
                    if (miningActive != null) {
                        cachedMiningActive = miningActive instanceof Boolean ? (Boolean) miningActive : false;
                    }

                    Object startTime = snapshot.child("mining/startTime").getValue();
                    if (startTime != null) {
                        cachedMiningStartTime = parseLong(startTime);
                    }

                    userDataCacheTime = System.currentTimeMillis();
                    miningStateCacheTime = System.currentTimeMillis();
                    saveCacheToPrefs();
                    notifyUserDataListeners();
                }
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                Log.e(TAG, "Realtime listener cancelled", error.toException());
            }
        };

        // Use addValueEventListener for realtime updates
        userRef.addValueEventListener(balanceListener);
        Log.d(TAG, "Realtime listener setup for user: " + currentUserId);
    }

    private void removeRealtimeListener() {
        if (userRef != null && balanceListener != null) {
            userRef.removeEventListener(balanceListener);
            balanceListener = null;
            Log.d(TAG, "Realtime listener removed");
        }
    }

    /**
     * Get balance - returns cached value if valid, otherwise triggers refresh
     */
    public double getBalance() {
        if (isBalanceCacheValid()) {
            return cachedBalance;
        }
        // Trigger async refresh but return cached value
        refreshBalanceAsync();
        return cachedBalance;
    }

    /**
     * Get balance synchronously from cache only (no Firebase call)
     */
    public double getCachedBalance() {
        return cachedBalance;
    }

    /**
     * Check if balance cache is still valid
     */
    public boolean isBalanceCacheValid() {
        return (System.currentTimeMillis() - balanceCacheTime) < BALANCE_CACHE_TTL;
    }

    /**
     * Get username from cache
     */
    public String getUsername() {
        return cachedUsername;
    }

    /**
     * Get referral code from cache
     */
    public String getReferralCode() {
        return cachedReferralCode;
    }

    /**
     * Get OG Legend status from cache.
     */
    public boolean getIsOgLegend() {
        return cachedIsOgLegend;
    }

    /**
     * Get Ambassador status from cache. Writable ONLY via Firebase Admin SDK — client only reads.
     */
    public boolean getIsAmbassador() {
        return cachedIsAmbassador;
    }

    /**
     * Get base hourly mining rate from /config/network cache.
     */
    public double getBaseRate() {
        return cachedBaseRate;
    }

    /**
     * Get current user count from /config/network cache.
     */
    public long getCurrentUsersCount() {
        return cachedCurrentUsersCount;
    }

    /**
     * Get next halving timestamp from /config/network cache.
     */
    public long getNextHalvingAt() {
        return cachedNextHalvingAt;
    }

    /**
     * Get squad cap: 50 for ambassadors, 10 for regular users.
     */
    public int getSquadCap() {
        return cachedIsAmbassador ? 50 : 10;
    }

    /**
     * Get streak count from cache
     */
    public int getStreakCount() {
        return cachedStreakCount;
    }

    /**
     * Get total streak from cache
     */
    public double getTotalStreak() {
        return cachedTotalStreak;
    }

    /**
     * Get active season from cache (null if not yet initialized)
     */
    public Integer getActiveSeason() {
        return cachedActiveSeason;
    }

    /**
     * Get season coins from cache (coins earned in current season)
     */
    public double getSeasonCoins() {
        return cachedSeasonCoins;
    }

    /**
     * Get legacy total coins from cache
     */
    public double getLegacyTotalCoins() {
        return cachedLegacyTotalCoins;
    }

    /**
     * Get verified referrals count from cache
     */
    public int getVerifiedReferrals() {
        return cachedVerifiedReferrals;
    }

    /**
     * Get core circle count from cache
     */
    public int getCoreCircleCount() {
        return cachedCoreCircleCount;
    }

    /**
     * Check if a specific badge is unlocked from cache
     */
    public boolean isBadgeUnlocked(String badgeId) {
        Boolean unlocked = cachedBadges.get(badgeId);
        return unlocked != null && unlocked;
    }

    /**
     * Get all unlocked badge IDs from cache
     */
    public Map<String, Boolean> getBadges() {
        return new HashMap<>(cachedBadges);
    }

    /**
     * Get mining state from cache
     */
    public boolean isMiningActive() {
        return cachedMiningActive;
    }

    /**
     * Get mining start time from cache
     */
    public long getMiningStartTime() {
        return cachedMiningStartTime;
    }

    /**
     * Refresh balance asynchronously (debounced)
     */
    public void refreshBalanceAsync() {
        if (!canRefresh()) {
            Log.d(TAG, "Refresh debounced - too soon since last refresh");
            return;
        }

        if (currentUserId == null) {
            Log.w(TAG, "Cannot refresh - no user logged in");
            return;
        }

        isRefreshing = true;
        lastRefreshTime = System.currentTimeMillis();

        FirebaseDatabase.getInstance().getReference("users")
            .child(currentUserId)
            .child("totalcoins")
            .addListenerForSingleValueEvent(new ValueEventListener() {
                @Override
                public void onDataChange(@NonNull DataSnapshot snapshot) {
                    isRefreshing = false;
                    if (snapshot.exists() && snapshot.getValue() != null) {
                        double newBalance = parseDouble(snapshot.getValue());
                        if (newBalance != cachedBalance) {
                            cachedBalance = newBalance;
                            balanceCacheTime = System.currentTimeMillis();
                            saveCacheToPrefs();
                            notifyBalanceListeners();
                            Log.d(TAG, "Balance refreshed: " + cachedBalance);
                        }
                    }
                }

                @Override
                public void onCancelled(@NonNull DatabaseError error) {
                    isRefreshing = false;
                    Log.e(TAG, "Balance refresh failed", error.toException());
                }
            });
    }

    /**
     * Refresh all user data (debounced)
     */
    public void refreshAllData() {
        if (!canRefresh()) {
            Log.d(TAG, "Refresh debounced");
            return;
        }

        if (currentUserId == null) return;

        isRefreshing = true;
        lastRefreshTime = System.currentTimeMillis();

        FirebaseDatabase.getInstance().getReference("users")
            .child(currentUserId)
            .addListenerForSingleValueEvent(new ValueEventListener() {
                @Override
                public void onDataChange(@NonNull DataSnapshot snapshot) {
                    isRefreshing = false;
                    if (snapshot.exists()) {
                        // Update all cached values
                        Object balanceObj = snapshot.child("totalcoins").getValue();
                        if (balanceObj != null) cachedBalance = parseDouble(balanceObj);

                        String username = snapshot.child("username").getValue(String.class);
                        if (username != null) cachedUsername = username;

                        String refCode = snapshot.child("referralCode").getValue(String.class);
                        if (refCode != null) cachedReferralCode = refCode;

                        Integer streak = snapshot.child("streakCount").getValue(Integer.class);
                        if (streak != null) cachedStreakCount = streak;

                        Object totalStreakObj = snapshot.child("totalStreak").getValue();
                        if (totalStreakObj != null) cachedTotalStreak = parseDouble(totalStreakObj);

                        // Season data
                        Object activeSeasonObj = snapshot.child("activeSeason").getValue();
                        if (activeSeasonObj instanceof Number) {
                            cachedActiveSeason = ((Number) activeSeasonObj).intValue();
                        }

                        Object seasonCoinsObj = snapshot.child("seasonCoins").getValue();
                        if (seasonCoinsObj != null) {
                            cachedSeasonCoins = parseDouble(seasonCoinsObj);
                        }

                        Object legacyCoinsObj = snapshot.child("legacyTotalCoins").getValue();
                        if (legacyCoinsObj != null) {
                            cachedLegacyTotalCoins = parseDouble(legacyCoinsObj);
                        }

                        Object verifiedRefsObj = snapshot.child("verifiedReferrals").getValue();
                        if (verifiedRefsObj instanceof Number) {
                            cachedVerifiedReferrals = ((Number) verifiedRefsObj).intValue();
                        }

                        Object coreCircleObj = snapshot.child("coreCircleCount").getValue();
                        if (coreCircleObj instanceof Number) {
                            cachedCoreCircleCount = ((Number) coreCircleObj).intValue();
                        }

                        // Badges
                        DataSnapshot badgesSnapshot = snapshot.child("badges");
                        if (badgesSnapshot.exists()) {
                            cachedBadges.clear();
                            for (DataSnapshot badgeSnap : badgesSnapshot.getChildren()) {
                                Boolean unlocked = badgeSnap.getValue(Boolean.class);
                                if (unlocked != null && unlocked) {
                                    cachedBadges.put(badgeSnap.getKey(), true);
                                }
                            }
                        }

                        // Mining state
                        Object miningActive = snapshot.child("mining/isMiningActive").getValue();
                        if (miningActive instanceof Boolean) {
                            cachedMiningActive = (Boolean) miningActive;
                        }

                        Object startTime = snapshot.child("mining/startTime").getValue();
                        if (startTime != null) {
                            cachedMiningStartTime = parseLong(startTime);
                        }

                        balanceCacheTime = System.currentTimeMillis();
                        userDataCacheTime = System.currentTimeMillis();
                        miningStateCacheTime = System.currentTimeMillis();
                        saveCacheToPrefs();

                        notifyBalanceListeners();
                        notifyUserDataListeners();

                        Log.d(TAG, "All data refreshed - balance: " + cachedBalance);
                    }
                }

                @Override
                public void onCancelled(@NonNull DatabaseError error) {
                    isRefreshing = false;
                    Log.e(TAG, "Data refresh failed", error.toException());
                }
            });
    }

    /**
     * Load network config from /config/network (baseRate, currentUsersCount, nextHalvingAt).
     * Read-only — client never writes to this path. 5-minute TTL cache.
     */
    public void loadNetworkConfig(@NonNull NetworkConfigListener listener) {
        long now = System.currentTimeMillis();
        if (cachedCurrentUsersCount > 0 && (now - networkConfigCacheTime < NETWORK_CONFIG_CACHE_TTL)) {
            listener.onNetworkConfigLoaded(cachedBaseRate, cachedCurrentUsersCount, cachedNextHalvingAt);
            return;
        }

        FirebaseDatabase.getInstance().getReference("config").child("network")
                .addListenerForSingleValueEvent(new ValueEventListener() {
                    @Override
                    public void onDataChange(@NonNull DataSnapshot snapshot) {
                        double baseRate = 1.25;
                        long currentUsers = 0L;
                        long nextHalving = 0L;

                        if (snapshot.exists()) {
                            Object rawRate = snapshot.child("baseRate").getValue();
                            if (rawRate instanceof Number) baseRate = ((Number) rawRate).doubleValue();
                            Object rawUsers = snapshot.child("currentUsersCount").getValue();
                            if (rawUsers instanceof Number) currentUsers = ((Number) rawUsers).longValue();
                            Object rawHalving = snapshot.child("nextHalvingAt").getValue();
                            if (rawHalving instanceof Number) nextHalving = ((Number) rawHalving).longValue();
                        }

                        cachedBaseRate = baseRate;
                        cachedCurrentUsersCount = currentUsers;
                        cachedNextHalvingAt = nextHalving;
                        networkConfigCacheTime = now;

                        listener.onNetworkConfigLoaded(baseRate, currentUsers, nextHalving);
                    }

                    @Override
                    public void onCancelled(@NonNull DatabaseError error) {
                        Log.w(TAG, "Network config load failed: " + error.getMessage());
                        listener.onNetworkConfigLoaded(cachedBaseRate, cachedCurrentUsersCount, cachedNextHalvingAt);
                    }
                });
    }

    public interface NetworkConfigListener {
        void onNetworkConfigLoaded(double baseRate, long currentUsersCount, long nextHalvingAt);
    }

    /**
     * Update balance locally and sync to Firebase
     */
    public void updateBalance(double newBalance) {
        cachedBalance = newBalance;
        balanceCacheTime = System.currentTimeMillis();
        saveCacheToPrefs();
        notifyBalanceListeners();

        // Sync to Firebase
        if (currentUserId != null) {
            FirebaseDatabase.getInstance().getReference("users")
                .child(currentUserId)
                .child("totalcoins")
                .setValue(newBalance)
                .addOnSuccessListener(v -> Log.d(TAG, "Balance synced to Firebase: " + newBalance))
                .addOnFailureListener(e -> Log.e(TAG, "Failed to sync balance", e));
        }
    }

    /**
     * Add balance (for mining rewards, etc.)
     */
    public void addBalance(double amount) {
        updateBalance(cachedBalance + amount);
    }

    /**
     * Update season coins locally and sync to Firebase
     */
    public void updateSeasonCoins(double newSeasonCoins) {
        cachedSeasonCoins = newSeasonCoins;
        saveCacheToPrefs();

        if (currentUserId != null) {
            FirebaseDatabase.getInstance().getReference("users")
                    .child(currentUserId)
                    .child("seasonCoins")
                    .setValue(newSeasonCoins)
                    .addOnFailureListener(e ->
                            Log.e(TAG, "Failed to sync seasonCoins", e));
        }
    }

    /**
     * Atomically increment BOTH totalcoins (lifetime) and seasonCoins (current season)
     * when a cloud mining session is claimed or updated. Single multi-path write so
     * the two counters stay in sync and never diverge.
     */
    public void claimSessionRewards(double minedAmount) {
        if (currentUserId == null || minedAmount <= 0) return;

        DatabaseReference userRef = FirebaseDatabase.getInstance().getReference("users")
                .child(currentUserId);

        Map<String, Object> updates = new HashMap<>();
        updates.put("totalcoins", ServerValue.increment(minedAmount));
        updates.put("seasonCoins", ServerValue.increment(minedAmount));

        userRef.updateChildren(updates)
                .addOnSuccessListener(v -> {
                    cachedBalance += minedAmount;
                    cachedSeasonCoins += minedAmount;
                    balanceCacheTime = System.currentTimeMillis();
                    saveCacheToPrefs();
                    notifyBalanceListeners();
                    notifyUserDataListeners();
                    Log.d(TAG, "Session rewards claimed: +" + minedAmount + " LYX (total + season)");
                })
                .addOnFailureListener(e ->
                        Log.e(TAG, "Failed to claim session rewards atomically", e));
    }

    private boolean canRefresh() {
        if (isRefreshing) return false;
        return (System.currentTimeMillis() - lastRefreshTime) >= MIN_REFRESH_INTERVAL;
    }

    private void loadCacheFromPrefs() {
        cachedBalance = Double.longBitsToDouble(prefs.getLong("balance", Double.doubleToLongBits(0)));
        balanceCacheTime = prefs.getLong("balance_time", 0);
        cachedUsername = prefs.getString("username", "");
        cachedReferralCode = prefs.getString("referral_code", "");
        cachedStreakCount = prefs.getInt("streak_count", 0);
        cachedTotalStreak = Double.longBitsToDouble(prefs.getLong("total_streak", Double.doubleToLongBits(0)));
        userDataCacheTime = prefs.getLong("user_data_time", 0);
        cachedMiningActive = prefs.getBoolean("mining_active", false);
        cachedMiningStartTime = prefs.getLong("mining_start_time", 0);
        miningStateCacheTime = prefs.getLong("mining_state_time", 0);

        // Season data
        int activeSeasonInt = prefs.getInt("active_season", -1);
        cachedActiveSeason = activeSeasonInt >= 0 ? activeSeasonInt : null;
        cachedSeasonCoins = Double.longBitsToDouble(prefs.getLong("season_coins", Double.doubleToLongBits(0)));
        cachedLegacyTotalCoins = Double.longBitsToDouble(prefs.getLong("legacy_total_coins", Double.doubleToLongBits(0)));
        cachedVerifiedReferrals = prefs.getInt("verified_referrals", 0);
        cachedCoreCircleCount = prefs.getInt("core_circle_count", 0);

        // Badges
        int badgeCount = prefs.getInt("badge_count", 0);
        cachedBadges.clear();
        for (int i = 0; i < badgeCount; i++) {
            String badgeId = prefs.getString("badge_" + i, null);
            Boolean unlocked = prefs.getBoolean("badge_unlocked_" + i, false);
            if (badgeId != null && unlocked) {
                cachedBadges.put(badgeId, true);
            }
        }

        Log.d(TAG, "Cache loaded from prefs - balance: " + cachedBalance);
    }

    private void saveCacheToPrefs() {
        prefs.edit()
            .putLong("balance", Double.doubleToLongBits(cachedBalance))
            .putLong("balance_time", balanceCacheTime)
            .putString("username", cachedUsername)
            .putString("referral_code", cachedReferralCode)
            .putBoolean("is_og_legend", cachedIsOgLegend)
            .putBoolean("is_ambassador", cachedIsAmbassador)
            .putInt("streak_count", cachedStreakCount)
            .putLong("total_streak", Double.doubleToLongBits(cachedTotalStreak))
            .putLong("user_data_time", userDataCacheTime)
            .putBoolean("mining_active", cachedMiningActive)
            .putLong("mining_start_time", cachedMiningStartTime)
            .putLong("mining_state_time", miningStateCacheTime)

            // Season data
            .putInt("active_season", cachedActiveSeason != null ? cachedActiveSeason : -1)
            .putLong("season_coins", Double.doubleToLongBits(cachedSeasonCoins))
            .putLong("legacy_total_coins", Double.doubleToLongBits(cachedLegacyTotalCoins))
            .putInt("verified_referrals", cachedVerifiedReferrals)
            .putInt("core_circle_count", cachedCoreCircleCount)

            // Badges
            .putInt("badge_count", cachedBadges.size())
            .apply();

        // Save badge entries individually (need separate edits for putString/putBoolean)
        SharedPreferences.Editor badgeEditor = prefs.edit();
        int i = 0;
        for (Map.Entry<String, Boolean> entry : cachedBadges.entrySet()) {
            badgeEditor.putString("badge_" + i, entry.getKey());
            badgeEditor.putBoolean("badge_unlocked_" + i, entry.getValue());
            i++;
        }
        badgeEditor.apply();
    }

    private void clearCache() {
        cachedBalance = 0;
        balanceCacheTime = 0;
        cachedUsername = "";
        cachedReferralCode = "";
        cachedIsOgLegend = false;
        cachedIsAmbassador = false;
        cachedStreakCount = 0;
        cachedTotalStreak = 0;
        userDataCacheTime = 0;
        cachedMiningActive = false;
        cachedMiningStartTime = 0;
        miningStateCacheTime = 0;

        // Season data
        cachedActiveSeason = null;
        cachedSeasonCoins = 0;
        cachedLegacyTotalCoins = 0;
        cachedVerifiedReferrals = 0;
        cachedCoreCircleCount = 0;
        cachedBadges.clear();

        prefs.edit().clear().apply();
    }

    // Listener management
    public void addBalanceListener(BalanceUpdateListener listener) {
        if (!balanceListeners.contains(listener)) {
            balanceListeners.add(listener);
            // Immediately notify with current value
            listener.onBalanceUpdated(cachedBalance);
        }
    }

    public void removeBalanceListener(BalanceUpdateListener listener) {
        balanceListeners.remove(listener);
    }

    public void addUserDataListener(UserDataUpdateListener listener) {
        if (!userDataListeners.contains(listener)) {
            userDataListeners.add(listener);
            // Immediately notify with current values
            listener.onUserDataUpdated(cachedUsername, cachedStreakCount, cachedTotalStreak);
        }
    }

    public void removeUserDataListener(UserDataUpdateListener listener) {
        userDataListeners.remove(listener);
    }

    private void notifyBalanceListeners() {
        for (BalanceUpdateListener listener : balanceListeners) {
            try {
                listener.onBalanceUpdated(cachedBalance);
            } catch (Exception e) {
                Log.e(TAG, "Error notifying balance listener", e);
            }
        }
    }

    private void notifyUserDataListeners() {
        for (UserDataUpdateListener listener : userDataListeners) {
            try {
                listener.onUserDataUpdated(cachedUsername, cachedStreakCount, cachedTotalStreak);
            } catch (Exception e) {
                Log.e(TAG, "Error notifying user data listener", e);
            }
        }
    }

    public void addBadgeListener(BadgeUpdateListener listener) {
        if (!badgeListeners.contains(listener)) {
            badgeListeners.add(listener);
        }
    }

    public void removeBadgeListener(BadgeUpdateListener listener) {
        badgeListeners.remove(listener);
    }

    private void notifyBadgeListeners(String badgeId, String badgeTitle) {
        for (BadgeUpdateListener listener : badgeListeners) {
            try {
                listener.onBadgeUnlocked(badgeId, badgeTitle);
            } catch (Exception e) {
                Log.e(TAG, "Error notifying badge listener", e);
            }
        }
    }

    // Helper methods for type conversion
    private double parseDouble(Object obj) {
        if (obj instanceof Double) return (Double) obj;
        if (obj instanceof Long) return ((Long) obj).doubleValue();
        if (obj instanceof Integer) return ((Integer) obj).doubleValue();
        if (obj instanceof String) {
            try { return Double.parseDouble((String) obj); } catch (Exception e) { return 0; }
        }
        return 0;
    }

    private long parseLong(Object obj) {
        if (obj instanceof Long) return (Long) obj;
        if (obj instanceof Integer) return ((Integer) obj).longValue();
        if (obj instanceof Double) return ((Double) obj).longValue();
        if (obj instanceof String) {
            try { return Long.parseLong((String) obj); } catch (Exception e) { return 0; }
        }
        return 0;
    }

    /**
     * Force refresh - bypasses debounce (use sparingly)
     */
    public void forceRefresh() {
        lastRefreshTime = 0;
        refreshAllData();
    }

    /**
     * Cleanup - call when app is destroyed
     */
    public void cleanup() {
        removeRealtimeListener();
        balanceListeners.clear();
        userDataListeners.clear();
        badgeListeners.clear();
    }
}
