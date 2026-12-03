package network.lynx.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.firebase.auth.FirebaseAuth;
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
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * MiningRepository — Single gateway to Firebase for all mining-related data.
 *
 * Architectural decisions:
 * 1. ALL Firebase reads/writes for mining go through here — no direct DB access from
 *    ViewModels, Fragments, or Managers.
 * 2. Atomic balance updates via runTransaction() to prevent race conditions
 *    when multiple devices or features update totalcoins simultaneously.
 * 3. SharedPreferences caching for offline resilience (mirrors existing app pattern).
 * 4. Managed listeners with automatic cleanup to prevent memory leaks.
 * 5. Batched writes for multi-field updates (mining state + balance in one call).
 *
 * Firebase cost optimization:
 * - Single ValueEventListener for balance (not per-fragment)
 * - SingleValueEvent for one-shot reads
 * - Batch updates reduce write operations
 * - Cache-first reads with TTL
 */
public class MiningRepository {
    private static final String TAG = "MiningRepository";
    private static volatile MiningRepository instance;

    private static final String CACHE_PREFS = "mining_repo_cache";
    private static final long BALANCE_CACHE_TTL = 30_000L; // 30 seconds

    private final Context context;
    private final SharedPreferences cachePrefs;
    private final FirebaseDatabase database;
    private final MiningLogger logger;

    // Active listeners (managed lifecycle)
    private ValueEventListener balanceListener;
    private DatabaseReference balanceRef;
    private final CopyOnWriteArrayList<BalanceObserver> balanceObservers = new CopyOnWriteArrayList<>();

    // Cached values
    private double cachedBalance = 0.0;
    private long balanceCacheTime = 0;
    private boolean balanceListenerActive = false;

    // ==================== INTERFACES ====================

    public interface BalanceObserver {
        void onBalanceUpdated(double balance);
    }

    public interface TransactionCallback {
        void onSuccess(double newBalance);
        void onFailure(Exception e);
    }

    public interface OperationCallback {
        void onSuccess();
        void onFailure(Exception e);
    }

    public interface DataCallback<T> {
        void onSuccess(T data);
        void onFailure(Exception e);
    }

    // ==================== SINGLETON ====================

    private MiningRepository(Context context) {
        this.context = context.getApplicationContext();
        this.cachePrefs = this.context.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE);
        this.database = FirebaseDatabase.getInstance();
        this.logger = MiningLogger.getInstance(this.context);

        // Load cached balance
        cachedBalance = Double.longBitsToDouble(
                cachePrefs.getLong("cachedBalance", Double.doubleToLongBits(0.0)));
    }

    public static MiningRepository getInstance(Context context) {
        if (instance == null) {
            synchronized (MiningRepository.class) {
                if (instance == null) {
                    instance = new MiningRepository(context);
                }
            }
        }
        return instance;
    }

    // ==================== USER HELPERS ====================

    @Nullable
    private String getUserId() {
        try {
            return FirebaseAuth.getInstance().getCurrentUser() != null
                    ? FirebaseAuth.getInstance().getCurrentUser().getUid()
                    : null;
        } catch (Exception e) {
            return null;
        }
    }

    @Nullable
    private DatabaseReference getUserRef() {
        String uid = getUserId();
        return uid != null ? database.getReference("users").child(uid) : null;
    }

    // ==================== BALANCE OPERATIONS ====================

    /**
     * Observe balance changes in real-time. Uses a single shared listener
     * regardless of how many observers register.
     * Replaces per-fragment ValueEventListeners on users/{uid}/totalcoins.
     */
    public void observeBalance(BalanceObserver observer) {
        if (!balanceObservers.contains(observer)) {
            balanceObservers.add(observer);
        }

        // Immediately deliver cached value
        observer.onBalanceUpdated(cachedBalance);

        // Start shared listener if not already active
        if (!balanceListenerActive) {
            startBalanceListener();
        }
    }

    /**
     * Stop observing balance changes
     */
    public void removeBalanceObserver(BalanceObserver observer) {
        balanceObservers.remove(observer);

        // Stop listener if no observers remain
        if (balanceObservers.isEmpty()) {
            stopBalanceListener();
        }
    }

    /**
     * Get cached balance (no Firebase read)
     */
    public double getCachedBalance() {
        return cachedBalance;
    }

    /**
     * ATOMIC reward claim using Firebase Transaction.
     * This is the ONLY way to add tokens to a user's balance.
     * Prevents race conditions when multiple sources (mining, spin, referral) add tokens.
     *
     * @param amount    Tokens to add (must be positive)
     * @param source    Description for logging (e.g., "MINING_SESSION", "SPIN_REWARD")
     * @param callback  Result callback
     */
    public void claimReward(double amount, String source, TransactionCallback callback) {
        String uid = getUserId();
        if (uid == null) {
            callback.onFailure(new IllegalStateException("User not authenticated"));
            return;
        }

        if (amount <= 0) {
            callback.onFailure(new IllegalArgumentException("Reward amount must be positive: " + amount));
            return;
        }

        // Cap single claim to prevent exploits (max 1000 tokens per claim)
        if (amount > 1000) {
            logger.logRewardClaimFailed(amount, "AMOUNT_EXCEEDS_MAX: " + amount);
            callback.onFailure(new IllegalArgumentException("Reward amount exceeds maximum"));
            return;
        }

        DatabaseReference coinsRef = database.getReference("users").child(uid).child("totalcoins");

        coinsRef.runTransaction(new Transaction.Handler() {
            @NonNull
            @Override
            public Transaction.Result doTransaction(@NonNull MutableData mutableData) {
                Object currentValue = mutableData.getValue();
                double currentBalance;

                if (currentValue == null) {
                    currentBalance = 0.0;
                } else if (currentValue instanceof Double) {
                    currentBalance = (Double) currentValue;
                } else if (currentValue instanceof Long) {
                    currentBalance = ((Long) currentValue).doubleValue();
                } else {
                    try {
                        currentBalance = Double.parseDouble(currentValue.toString());
                    } catch (NumberFormatException e) {
                        currentBalance = 0.0;
                    }
                }

                double newBalance = currentBalance + amount;
                mutableData.setValue(newBalance);
                return Transaction.success(mutableData);
            }

            @Override
            public void onComplete(@Nullable DatabaseError error,
                                   boolean committed,
                                   @Nullable DataSnapshot snapshot) {
                if (error != null) {
                    Log.e(TAG, "Transaction failed for " + source, error.toException());
                    logger.logRewardClaimFailed(amount, "TRANSACTION_ERROR: " + error.getMessage());
                    logger.logTransaction(false, "claimReward", source + ": " + error.getMessage());
                    callback.onFailure(error.toException());
                } else if (!committed) {
                    Log.w(TAG, "Transaction not committed for " + source);
                    logger.logRewardClaimFailed(amount, "TRANSACTION_NOT_COMMITTED");
                    logger.logTransaction(false, "claimReward", source + ": not committed");
                    callback.onFailure(new Exception("Transaction was not committed"));
                } else {
                    double newBalance = 0.0;
                    if (snapshot != null && snapshot.getValue() != null) {
                        try {
                            newBalance = Double.parseDouble(snapshot.getValue().toString());
                        } catch (NumberFormatException e) {
                            newBalance = cachedBalance + amount;
                        }
                    } else {
                        newBalance = cachedBalance + amount;
                    }

                    cachedBalance = newBalance;
                    persistBalanceCache();

                    Log.d(TAG, "Reward claimed: +" + amount + " (" + source + ") = " + newBalance);
                    logger.logRewardClaimed(amount, newBalance, source);
                    logger.logTransaction(true, "claimReward", source + ": +" + amount);

                    callback.onSuccess(newBalance);
                }
            }
        });
    }

    /**
     * Set balance directly (use sparingly — prefer claimReward for additions).
     * Used for syncing from server after conflict resolution.
     */
    public void setBalance(double balance, OperationCallback callback) {
        DatabaseReference ref = getUserRef();
        if (ref == null) {
            callback.onFailure(new IllegalStateException("User not authenticated"));
            return;
        }

        ref.child("totalcoins").setValue(balance)
                .addOnSuccessListener(aVoid -> {
                    cachedBalance = balance;
                    persistBalanceCache();
                    callback.onSuccess();
                })
                .addOnFailureListener(callback::onFailure);
    }

    // ==================== MINING STATE OPERATIONS ====================

    /**
     * Read mining state (single read, not a listener)
     */
    public void fetchMiningState(DataCallback<MiningState> callback) {
        DatabaseReference ref = getUserRef();
        if (ref == null) {
            callback.onFailure(new IllegalStateException("User not authenticated"));
            return;
        }

        ref.child("mining").addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                MiningState state = new MiningState();
                state.isMiningActive = getBoolValue(snapshot, "isMiningActive", false);
                state.startTime = getLongValue(snapshot, "startTime", 0);
                state.deviceId = snapshot.child("deviceId").getValue(String.class);
                state.lastUpdate = getLongValue(snapshot, "lastUpdate", 0);
                callback.onSuccess(state);
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                callback.onFailure(error.toException());
            }
        });
    }

    /**
     * Update mining state with server timestamp (batched write)
     */
    public void updateMiningState(boolean active, long startTime, String deviceId,
                                  OperationCallback callback) {
        DatabaseReference ref = getUserRef();
        if (ref == null) {
            callback.onFailure(new IllegalStateException("User not authenticated"));
            return;
        }

        Map<String, Object> updates = new HashMap<>();
        updates.put("mining/isMiningActive", active);
        updates.put("mining/startTime", startTime);
        updates.put("mining/deviceId", deviceId);
        updates.put("mining/lastUpdate", ServerValue.TIMESTAMP);

        ref.updateChildren(updates)
                .addOnSuccessListener(aVoid -> {
                    logger.logSync(true, "Mining state updated: active=" + active);
                    callback.onSuccess();
                })
                .addOnFailureListener(e -> {
                    logger.logSync(false, "Failed to update mining state: " + e.getMessage());
                    callback.onFailure(e);
                });
    }

    /**
     * Complete mining session atomically:
     * - Set mining inactive
     * - Add earned tokens via transaction
     * - Record completion timestamp
     */
    public void completeMiningSession(double earnedTokens, String source,
                                      TransactionCallback callback) {
        String uid = getUserId();
        if (uid == null) {
            callback.onFailure(new IllegalStateException("User not authenticated"));
            return;
        }

        // Anti-exploit: completeMiningSession has no server-side validation of its own
        // (unlike claimReward's amount check above), so a tampered client calling this
        // method directly with an arbitrary value must still be bounded by the same
        // ceiling MiningEngine itself enforces for a single session.
        if (earnedTokens <= 0 || earnedTokens > MiningEngine.MAX_SESSION_EARNING) {
            logger.logRewardClaimFailed(earnedTokens, "SESSION_AMOUNT_OUT_OF_RANGE: " + earnedTokens);
            callback.onFailure(new IllegalArgumentException(
                    "Session reward out of allowed range: " + earnedTokens));
            return;
        }

        DatabaseReference userRef = database.getReference("users").child(uid);

        // Atomically update balance AND mining state together to prevent double-claim across devices
        userRef.runTransaction(new Transaction.Handler() {
            @NonNull
            @Override
            public Transaction.Result doTransaction(@NonNull MutableData mutableData) {
                MutableData mining = mutableData.child("mining");
                Boolean isActive = mining.child("isMiningActive").getValue(Boolean.class);
                Long startTime = mining.child("startTime").getValue(Long.class);
                Long lastClaimed = mutableData.child("lastClaimedSessionStart").getValue(Long.class);
                if (lastClaimed == null) {
                    lastClaimed = mining.child("lastCompletedSession").getValue(Long.class);
                }

                // Anti-Double-Minting: verify this session hasn't already been claimed
                if (startTime != null && startTime > 0 && lastClaimed != null && lastClaimed.equals(startTime)) {
                    Log.d(TAG, "Mining session " + startTime + " already claimed.");
                    return Transaction.success(mutableData);
                }

                // If mining is already inactive and startTime is 0, session was already claimed by another device
                if (isActive != null && !isActive && (startTime == null || startTime == 0)) {
                    Log.d(TAG, "Mining session already completed by another device");
                    return Transaction.success(mutableData);
                }

                // Update mining state
                mining.child("isMiningActive").setValue(false);
                if (startTime != null && startTime > 0) {
                    mining.child("lastCompletedSession").setValue(startTime);
                    mutableData.child("lastClaimedSessionStart").setValue(startTime);
                }
                mining.child("startTime").setValue(0L);
                mining.child("completedAt").setValue(ServerValue.TIMESTAMP);
                mining.child("lastEarned").setValue(earnedTokens);

                // Atomically add tokens
                Object currentValue = mutableData.child("totalcoins").getValue();
                double currentBalance = parseDouble(currentValue, 0.0);
                mutableData.child("totalcoins").setValue(currentBalance + earnedTokens);

                return Transaction.success(mutableData);
            }

            @Override
            public void onComplete(@Nullable DatabaseError error,
                                   boolean committed,
                                   @Nullable DataSnapshot snapshot) {
                if (error != null || !committed) {
                    String reason = error != null ? error.getMessage() : "not committed";
                    logger.logTransaction(false, "completeMiningSession", reason);
                    callback.onFailure(error != null ? error.toException()
                            : new Exception("Transaction not committed"));
                    return;
                }

                double newBalance = 0.0;
                if (snapshot != null) {
                    newBalance = parseDouble(
                            snapshot.child("totalcoins").getValue(),
                            cachedBalance + earnedTokens);
                } else {
                    newBalance = cachedBalance + earnedTokens;
                }

                cachedBalance = newBalance;
                persistBalanceCache();

                logger.logRewardClaimed(earnedTokens, newBalance, source);
                logger.logTransaction(true, "completeMiningSession",
                        "+" + earnedTokens + " = " + newBalance);

                callback.onSuccess(newBalance);
            }
        });
    }

    // ==================== BOOST STATE OPERATIONS ====================

    /**
     * Fetch all boost states in a single read
     */
    public void fetchBoostStates(DataCallback<DataSnapshot> callback) {
        DatabaseReference ref = getUserRef();
        if (ref == null) {
            callback.onFailure(new IllegalStateException("User not authenticated"));
            return;
        }

        // Read activeBoosts and permanentBoosts in one go by reading parent
        ref.addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                callback.onSuccess(snapshot);
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                callback.onFailure(error.toException());
            }
        });
    }

    /**
     * Update boost state with server timestamp
     */
    public void updateBoostState(String boostPath, Map<String, Object> boostData,
                                 OperationCallback callback) {
        DatabaseReference ref = getUserRef();
        if (ref == null) {
            callback.onFailure(new IllegalStateException("User not authenticated"));
            return;
        }

        // Add server timestamp to boost data
        boostData.put("updatedAt", ServerValue.TIMESTAMP);

        ref.child(boostPath).updateChildren(boostData)
                .addOnSuccessListener(aVoid -> callback.onSuccess())
                .addOnFailureListener(callback::onFailure);
    }

    /**
     * Atomically claim a boost reward (prevents duplicate claims)
     */
    public void claimBoostReward(String boostType, double rewardAmount,
                                 TransactionCallback callback) {
        String uid = getUserId();
        if (uid == null) {
            callback.onFailure(new IllegalStateException("User not authenticated"));
            return;
        }

        DatabaseReference userRef = database.getReference("users").child(uid);
        DatabaseReference claimFlagRef = userRef.child("boostClaims").child(boostType);

        // Check if already claimed
        claimFlagRef.addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (snapshot.exists()) {
                    Long claimedAt = snapshot.child("claimedAt").getValue(Long.class);
                    if (claimedAt != null && claimedAt > 0) {
                        logger.logRewardClaimFailed(rewardAmount,
                                "DUPLICATE_CLAIM: " + boostType);
                        callback.onFailure(new IllegalStateException(
                                "Boost reward already claimed: " + boostType));
                        return;
                    }
                }

                // Set claim flag first, then add tokens
                Map<String, Object> claimData = new HashMap<>();
                claimData.put("claimedAt", ServerValue.TIMESTAMP);
                claimData.put("amount", rewardAmount);

                claimFlagRef.updateChildren(claimData)
                        .addOnSuccessListener(aVoid -> {
                            // Now atomically add the reward
                            claimReward(rewardAmount, "BOOST_" + boostType, callback);
                        })
                        .addOnFailureListener(callback::onFailure);
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                callback.onFailure(error.toException());
            }
        });
    }

    // ==================== BATCHED WRITES ====================

    /**
     * Perform a batched update on the user node
     */
    public void batchUpdate(Map<String, Object> updates, OperationCallback callback) {
        DatabaseReference ref = getUserRef();
        if (ref == null) {
            callback.onFailure(new IllegalStateException("User not authenticated"));
            return;
        }

        ref.updateChildren(updates)
                .addOnSuccessListener(aVoid -> callback.onSuccess())
                .addOnFailureListener(callback::onFailure);
    }

    // ==================== PRIVATE HELPERS ====================

    private void startBalanceListener() {
        String uid = getUserId();
        if (uid == null) return;

        balanceRef = database.getReference("users").child(uid).child("totalcoins");
        balanceListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                double balance = parseDouble(snapshot.getValue(), 0.0);
                cachedBalance = balance;
                balanceCacheTime = System.currentTimeMillis();
                persistBalanceCache();

                // Notify all observers
                for (BalanceObserver observer : balanceObservers) {
                    try {
                        observer.onBalanceUpdated(balance);
                    } catch (Exception e) {
                        Log.e(TAG, "Error notifying balance observer", e);
                    }
                }
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                Log.e(TAG, "Balance listener cancelled", error.toException());
            }
        };

        balanceRef.addValueEventListener(balanceListener);
        balanceListenerActive = true;
        Log.d(TAG, "Balance listener started for user " + uid);
    }

    private void stopBalanceListener() {
        if (balanceListener != null && balanceRef != null) {
            balanceRef.removeEventListener(balanceListener);
            balanceListener = null;
            balanceListenerActive = false;
            Log.d(TAG, "Balance listener stopped");
        }
    }

    private void persistBalanceCache() {
        cachePrefs.edit()
                .putLong("cachedBalance", Double.doubleToLongBits(cachedBalance))
                .putLong("balanceCacheTime", System.currentTimeMillis())
                .apply();
    }

    private static double parseDouble(Object value, double defaultValue) {
        if (value == null) return defaultValue;
        if (value instanceof Double) return (Double) value;
        if (value instanceof Long) return ((Long) value).doubleValue();
        if (value instanceof Integer) return ((Integer) value).doubleValue();
        try {
            return Double.parseDouble(value.toString());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    private static boolean getBoolValue(DataSnapshot snapshot, String child, boolean defaultValue) {
        Boolean val = snapshot.child(child).getValue(Boolean.class);
        return val != null ? val : defaultValue;
    }

    private static long getLongValue(DataSnapshot snapshot, String child, long defaultValue) {
        Long val = snapshot.child(child).getValue(Long.class);
        return val != null ? val : defaultValue;
    }

    // ==================== CLEANUP ====================

    public void cleanup() {
        stopBalanceListener();
        balanceObservers.clear();
    }

    public static synchronized void resetInstance() {
        if (instance != null) {
            instance.cleanup();
            instance = null;
            Log.d(TAG, "MiningRepository instance reset");
        }
    }

    // ==================== DATA CLASSES ====================

    public static class MiningState {
        public boolean isMiningActive;
        public long startTime;
        public String deviceId;
        public long lastUpdate;

        public long getRemainingTime(long serverNow) {
            if (!isMiningActive || startTime <= 0) return 0;
            long elapsed = serverNow - startTime;
            return Math.max(0, 24 * 60 * 60 * 1000L - elapsed);
        }
    }
}

