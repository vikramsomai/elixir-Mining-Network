package network.lynx.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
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
import java.util.List;
import java.util.Map;

/**
 * MiningSyncManager - World-class cross-device and offline-first mining synchronizer.
 *
 * Capabilities:
 * 1. Offline-First: Full offline support. Users can start mining offline, continue mining offline,
 *    and collect earnings offline. State is cached in SharedPreferences immediately.
 * 2. Cross-Device Real-Time Sync: Continuous WebSocket-backed Firebase listener on `users/{userId}/mining`.
 *    When User starts mining on Device A, Device B immediately reflects active mining with
 *    matching timer and progress.
 * 3. Multi-Device Simultaneous Safety: Atomic Firebase transactions prevent race conditions and
 *    guarantee exactly-once token payout, even if multiple devices reach the 24h expiration at
 *    the exact same millisecond.
 * 4. Automatic Network Reconnect Reconciliation: Monitors `.info/connected` to automatically
 *    flush pending offline sessions and start events as soon as connection is re-established.
 */
public class MiningSyncManager {
    private static final String TAG = "MiningSyncManager";

    // Mining duration: 24 hours
    public static final long MINING_DURATION_MS = 24 * 60 * 60 * 1000L;

    private static volatile MiningSyncManager instance;

    private final Context context;
    private final SharedPreferences prefs;
    private final String userId;
    private final DatabaseReference userRef;
    private final DatabaseReference miningRef;
    private final DatabaseReference totalCoinsRef;
    private final DatabaseReference connectedRef;
    private final Handler mainHandler;

    // Device identification
    private final String deviceId;

    // Cached mining state
    private volatile boolean isMiningActive = false;
    private volatile long miningStartTime = 0;
    private volatile double cachedTotalCoins = 0.0;
    private volatile String activeDeviceId;
    private volatile long lastSyncTime = 0;

    // Listeners
    private final List<MiningSyncListener> listeners = new java.util.concurrent.CopyOnWriteArrayList<>();
    private ValueEventListener miningListener;
    private ValueEventListener totalCoinsListener;
    private ValueEventListener connectedListener;

    public interface MiningSyncListener {
        void onMiningStateChanged(boolean isActive, long startTime, long remainingTime);
        void onMiningConflict(String message);
        void onTotalCoinsUpdated(double totalCoins);
        void onSyncComplete(boolean success);
    }

    private MiningSyncManager(Context context) {
        this.context = context.getApplicationContext();

        FirebaseAuth auth = FirebaseAuth.getInstance();
        if (auth.getCurrentUser() == null) {
            throw new IllegalStateException("No user logged in, cannot create MiningSyncManager");
        }

        this.userId = auth.getCurrentUser().getUid();
        this.prefs = this.context.getSharedPreferences("MiningSync_" + userId, Context.MODE_PRIVATE);
        this.userRef = FirebaseDatabase.getInstance().getReference("users").child(userId);
        this.miningRef = userRef.child("mining");
        this.totalCoinsRef = userRef.child("totalcoins");
        this.connectedRef = FirebaseDatabase.getInstance().getReference(".info/connected");
        this.mainHandler = new Handler(Looper.getMainLooper());

        this.deviceId = getOrCreateDeviceId();

        // 1. Load cached state immediately (works 100% offline)
        loadCachedState();

        // 2. Setup real-time listeners for live cross-device sync and reconnect flush
        setupRealtimeListeners();
    }

    /**
     * Server-corrected "now". All elapsed/remaining-time math in this class must use this
     * instead of System.currentTimeMillis() - a device clock wound forward or backward
     * cannot be used to fabricate or erase mining duration.
     */
    private long serverNow() {
        return AntiCheatValidator.getInstance(context).getServerTime();
    }

    public static MiningSyncManager getInstance(Context context) {
        if (instance == null) {
            synchronized (MiningSyncManager.class) {
                if (instance == null) {
                    instance = new MiningSyncManager(context);
                }
            }
        }
        return instance;
    }

    public void addListener(MiningSyncListener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
            final boolean active = isMiningActive();
            final long start = miningStartTime;
            final long remaining = getRemainingTime();
            final double coins = cachedTotalCoins;
            mainHandler.post(() -> {
                try {
                    listener.onMiningStateChanged(active, start, remaining);
                    if (coins > 0) {
                        listener.onTotalCoinsUpdated(coins);
                    }
                } catch (Exception ignored) {}
            });
        }
    }

    public void removeListener(MiningSyncListener listener) {
        if (listener != null) {
            listeners.remove(listener);
        }
    }

    public void removeListener() {
        listeners.clear();
    }

    public void setListener(MiningSyncListener listener) {
        if (listener != null) {
            addListener(listener);
        }
    }

    private String getOrCreateDeviceId() {
        String id = prefs.getString("device_id", null);
        if (id == null) {
            id = java.util.UUID.randomUUID().toString().substring(0, 8);
            prefs.edit().putString("device_id", id).apply();
        }
        return id;
    }

    /**
     * Load state from SharedPreferences immediately.
     * Evaluates whether a session has expired while offline.
     */
    private void loadCachedState() {
        isMiningActive = prefs.getBoolean("isMiningActive", false);
        miningStartTime = prefs.getLong("miningStartTime", 0);
        lastSyncTime = prefs.getLong("lastSyncTime", 0);
        activeDeviceId = prefs.getString("activeDeviceId", null);
        cachedTotalCoins = prefs.getFloat("cachedTotalCoins", 0.0f);

        // Also check global SharedPreferences for initial balance fallback
        if (cachedTotalCoins <= 0) {
            SharedPreferences appPrefs = context.getSharedPreferences("MiningEngine", Context.MODE_PRIVATE);
            float globalCoins = appPrefs.getFloat("totalCoins", 0.0f);
            if (globalCoins <= 0) {
                globalCoins = appPrefs.getFloat("cachedBalance", 0.0f);
            }
            if (globalCoins > 0) {
                cachedTotalCoins = globalCoins;
            }
        }

        // Check if mining session expired while app was closed or offline.
        // Server-time based: a wound-forward device clock cannot fabricate elapsed time here.
        if (isMiningActive && miningStartTime > 0) {
            long elapsed = serverNow() - miningStartTime;
            if (elapsed >= MINING_DURATION_MS) {
                Log.d(TAG, "Cached mining session expired while offline/closed. Completing session...");
                completeMiningLocally(miningStartTime);
            }
        }

        Log.d(TAG, "Loaded cached state: active=" + isMiningActive + ", startTime=" + miningStartTime + ", coins=" + cachedTotalCoins);
    }

    private void saveCachedState() {
        prefs.edit()
                .putBoolean("isMiningActive", isMiningActive)
                .putLong("miningStartTime", miningStartTime)
                .putLong("lastSyncTime", lastSyncTime)
                .putString("activeDeviceId", activeDeviceId)
                .putFloat("cachedTotalCoins", (float) cachedTotalCoins)
                .apply();

        // Cross-page and cross-device sync: update all shared preference namespaces
        try {
            SharedPreferences appPrefs = context.getSharedPreferences("MiningEngine", Context.MODE_PRIVATE);
            appPrefs.edit()
                    .putFloat("totalCoins", (float) cachedTotalCoins)
                    .putFloat("cachedBalance", (float) cachedTotalCoins)
                    .apply();

            SharedPreferences lynxPrefs = context.getSharedPreferences("lynx_prefs_" + userId, Context.MODE_PRIVATE);
            lynxPrefs.edit()
                    .putFloat("totalCoins", (float) cachedTotalCoins)
                    .putFloat("cachedBalance", (float) cachedTotalCoins)
                    .putBoolean("isMiningActive", isMiningActive)
                    .putLong("startTime", miningStartTime)
                    .apply();

            SharedPreferences userPrefs = context.getSharedPreferences("userData", Context.MODE_PRIVATE);
            userPrefs.edit()
                    .putBoolean("isMiningActive", isMiningActive)
                    .putLong("startTime", miningStartTime)
                    .putFloat("totalCoins", (float) cachedTotalCoins)
                    .putFloat("baseTotalCoins", (float) cachedTotalCoins)
                    .putFloat("cachedBalance", (float) cachedTotalCoins)
                    .apply();

            SharedPreferences tokenPrefs = context.getSharedPreferences("TokenPrefs_" + userId, Context.MODE_PRIVATE);
            tokenPrefs.edit()
                    .putBoolean("isMiningActive", isMiningActive)
                    .putLong("startTime", miningStartTime)
                    .putFloat("totalCoins", (float) cachedTotalCoins)
                    .putFloat("baseTotalCoins", (float) cachedTotalCoins)
                    .putFloat("cachedBalance", (float) cachedTotalCoins)
                    .apply();
        } catch (Exception ignored) {}
    }

    /**
     * Set up real-time Firebase listeners.
     * Keeps all devices in sync simultaneously and monitors online status.
     */
    private void setupRealtimeListeners() {
        stopRealtimeListeners();

        // 1. Real-time mining state listener (cross-device sync)
        miningListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                try {
                    handleServerMiningSnapshot(snapshot);
                } catch (Exception e) {
                    Log.e(TAG, "Error handling server mining snapshot", e);
                }
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                Log.w(TAG, "Mining listener cancelled: " + error.getMessage());
            }
        };
        miningRef.addValueEventListener(miningListener);

        // 2. Real-time totalcoins listener (cross-device balance sync)
        totalCoinsListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                try {
                    Double coins = null;
                    Object val = snapshot.getValue();
                    if (val instanceof Double) {
                        coins = (Double) val;
                    } else if (val instanceof Long) {
                        coins = ((Long) val).doubleValue();
                    } else if (val instanceof Integer) {
                        coins = ((Integer) val).doubleValue();
                    } else if (val instanceof String) {
                        try {
                            coins = Double.parseDouble((String) val);
                        } catch (NumberFormatException ignored) {}
                    }

                    if (coins != null) {
                        cachedTotalCoins = coins;
                        saveCachedState();
                        mainHandler.post(() -> {
                            for (MiningSyncListener l : listeners) {
                                try {
                                    l.onTotalCoinsUpdated(cachedTotalCoins);
                                } catch (Exception ignored) {}
                            }
                            try {
                                WalletManager.getInstance(context).refreshBalance();
                            } catch (Exception ignored) {}
                        });
                    }
                } catch (Exception e) {
                    Log.e(TAG, "Error parsing server totalcoins", e);
                }
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                Log.w(TAG, "Totalcoins listener cancelled: " + error.getMessage());
            }
        };
        totalCoinsRef.addValueEventListener(totalCoinsListener);

        // 3. Online/offline connection listener (.info/connected)
        connectedListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                Boolean connected = snapshot.getValue(Boolean.class);
                if (connected != null && connected) {
                    Log.d(TAG, "Internet connection re-established. Flushing pending offline sessions...");
                    flushPendingOfflineActions();
                }
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {}
        };
        connectedRef.addValueEventListener(connectedListener);
    }

    private void stopRealtimeListeners() {
        if (miningListener != null) {
            miningRef.removeEventListener(miningListener);
            miningListener = null;
        }
        if (totalCoinsListener != null) {
            totalCoinsRef.removeEventListener(totalCoinsListener);
            totalCoinsListener = null;
        }
        if (connectedListener != null) {
            connectedRef.removeEventListener(connectedListener);
            connectedListener = null;
        }
    }

    /**
     * Handle incoming real-time updates from `users/{userId}/mining`.
     * If another device started mining, this device instantly synchronizes!
     */
    private void handleServerMiningSnapshot(@NonNull DataSnapshot snapshot) {
        boolean serverActive = false;
        try {
            Object activeObj = snapshot.child("isMiningActive").getValue();
            if (activeObj instanceof Boolean) {
                serverActive = (Boolean) activeObj;
            } else if (activeObj instanceof String) {
                serverActive = "true".equalsIgnoreCase((String) activeObj);
            } else if (activeObj instanceof Number) {
                serverActive = ((Number) activeObj).intValue() == 1;
            }
        } catch (Exception ignored) {}

        long serverStartTime = 0L;
        try {
            Object startObj = snapshot.child("startTime").getValue();
            if (startObj instanceof Number) {
                serverStartTime = ((Number) startObj).longValue();
            } else if (startObj instanceof String) {
                try { serverStartTime = Long.parseLong((String) startObj); } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}

        String serverDeviceId = snapshot.child("deviceId").getValue(String.class);

        Log.d(TAG, "Server mining update received: active=" + serverActive + ", startTime=" + serverStartTime + ", deviceId=" + serverDeviceId);

        boolean isServerMining = serverActive && serverStartTime > 0;

        if (isServerMining) {
            long elapsed = serverNow() - serverStartTime;
            if (elapsed >= MINING_DURATION_MS) {
                // Session expired on server - complete it atomically
                completeMiningLocally(serverStartTime);
            } else {
                // Mining is active on server (from this or another device)
                boolean wasActive = isMiningActive;
                long oldStartTime = miningStartTime;

                isMiningActive = true;
                miningStartTime = serverStartTime;
                activeDeviceId = serverDeviceId;
                lastSyncTime = System.currentTimeMillis();
                saveCachedState();

                // If state changed or was started on another device, notify UI immediately
                if (!wasActive || oldStartTime != serverStartTime) {
                    Log.d(TAG, "Mining session synced from device: " + serverDeviceId);
                    notifyCurrentState();
                }
            }
        } else {
            // Server snapshot does not reflect active mining
            if (isMiningActive && miningStartTime > 0) {
                long elapsed = serverNow() - miningStartTime;
                if (elapsed >= MINING_DURATION_MS) {
                    // Mining session reached full 24-hour duration - complete it locally
                    completeMiningLocally(miningStartTime);
                } else {
                    // Mining is still active locally within the 24h cycle!
                    // NEVER stop or cancel local session prematurely: re-push local active state to server.
                    Log.d(TAG, "Local session active (" + (elapsed / 1000) + "s elapsed) - re-pushing active state to server");
                    pushMiningStateToServer();
                    notifyCurrentState();
                }
            }
        }

        for (MiningSyncListener l : listeners) {
            try {
                l.onSyncComplete(true);
            } catch (Exception ignored) {}
        }
    }

    /**
     * Start mining session:
     * - Works 100% offline: state saved and timer started immediately.
     * - Works online: pushes to Firebase so all other devices reflect the active session.
     */
    public synchronized void startMining(double currentTotalCoins) {
        if (isMiningActive && getRemainingTime() > 0) {
            Log.d(TAG, "Mining already active");
            return;
        }

        isMiningActive = true;
        miningStartTime = serverNow();
        activeDeviceId = deviceId;
        if (currentTotalCoins > 0) {
            cachedTotalCoins = currentTotalCoins;
        }
        lastSyncTime = serverNow();

        // Mark pending start sync in case device is currently offline
        prefs.edit().putBoolean("pendingStartSync", true).apply();
        saveCachedState();

        notifyCurrentState();

        // Push state to Firebase (Firebase SDK queues write offline if no network)
        pushMiningStateToServer();

        Log.d(TAG, "Mining started: startTime=" + miningStartTime + ", deviceId=" + deviceId);
    }

    private void pushMiningStateToServer() {
        Map<String, Object> miningState = new HashMap<>();
        miningState.put("isMiningActive", true);
        miningState.put("startTime", miningStartTime);
        miningState.put("deviceId", deviceId);
        miningState.put("lastUpdate", ServerValue.TIMESTAMP);

        miningRef.updateChildren(miningState)
                .addOnSuccessListener(aVoid -> {
                    Log.d(TAG, "Mining state pushed to server successfully");
                    prefs.edit().putBoolean("pendingStartSync", false).apply();
                    lastSyncTime = System.currentTimeMillis();
                })
                .addOnFailureListener(e -> {
                    Log.w(TAG, "Mining state push queued locally (offline): " + e.getMessage());
                });
    }

    /**
     * Complete mining session locally and atomically reconcile with server.
     * - Works 100% offline: credits tokens to local balance immediately so user can proceed.
     * - Multi-Device Safe: Uses Firebase transaction to prevent double crediting.
     */
    public synchronized void completeMiningLocally(long actualStartTime) {
        if (actualStartTime <= 0) {
            actualStartTime = miningStartTime;
        }
        if (actualStartTime <= 0) return;

        long lastCompleted = prefs.getLong("lastCompletedSession", 0);
        if (lastCompleted == actualStartTime) {
            Log.d(TAG, "Session " + actualStartTime + " already completed and credited locally");
            isMiningActive = false;
            miningStartTime = 0;
            saveCachedState();
            notifyCurrentState();
            return;
        }

        long elapsed = Math.min(Math.max(0, serverNow() - actualStartTime), MINING_DURATION_MS);
        double minedTokens = calculateMinedTokens(elapsed);

        // 1. Credit tokens to local balance immediately (offline resilience)
        isMiningActive = false;
        miningStartTime = 0;
        cachedTotalCoins += minedTokens;

        prefs.edit()
                .putBoolean("isMiningActive", false)
                .putLong("miningStartTime", 0)
                .putLong("lastCompletedSession", actualStartTime)
                .putFloat("cachedTotalCoins", (float) cachedTotalCoins)
                .putLong("pendingOfflineSessionStartTime", actualStartTime)
                .putFloat("pendingOfflineTokens", (float) minedTokens)
                .apply();

        saveCachedState();
        notifyCurrentState();

        for (MiningSyncListener l : listeners) {
            try {
                l.onTotalCoinsUpdated(cachedTotalCoins);
            } catch (Exception ignored) {}
        }

        try {
            WalletManager.getInstance(context).refreshBalance();
        } catch (Exception ignored) {}

        Log.d(TAG, "Mining completed locally: +" + minedTokens + " tokens. Total: " + cachedTotalCoins);

        // Distribute referral commission and check achievements on THIS path too — this is
        // the PRIMARY completion path (used whenever a MiningSyncManager instance exists,
        // i.e. for virtually every logged-in user), so skipping these here (as the previous
        // code did) meant commissions/achievements silently never fired for real users.
        try {
            String minerId = FirebaseAuth.getInstance().getCurrentUser() != null
                    ? FirebaseAuth.getInstance().getCurrentUser().getUid() : null;
            if (minerId != null) {
                ReferralCommissionManager.distributeMiningCommission(minerId, minedTokens);
            }
        } catch (Exception e) {
            Log.w(TAG, "Failed to distribute mining commission", e);
        }

        try {
            AchievementManager achievementManager = AchievementManager.getInstance(context);
            MiningStreakManager streakManager = MiningStreakManager.getInstance(context);
            int referrals = prefs.getInt("referralCount", 0);
            int streak = streakManager.getCurrentStreak();
            int spins = prefs.getInt("totalSpins", 0);
            achievementManager.checkAchievements(cachedTotalCoins, referrals, streak, spins);
        } catch (Exception e) {
            Log.w(TAG, "Failed to check achievements after mining", e);
        }

        // 2. Commit transaction to Firebase (multi-device safe)
        syncCompletedSessionToServer(actualStartTime, minedTokens);
    }

    /**
     * Multi-device atomic transaction on `users/{userId}`:
     * - Guarantees exactly-once token payout even across multiple devices simultaneously.
     */
    private void syncCompletedSessionToServer(final long sessionStartTime, final double rawMinedTokens) {
        // Defensive clamp at the actual write boundary: minedTokens may also arrive here
        // from SharedPreferences (flushPendingOperations' pendingOfflineTokens), which a
        // rooted/tampered client could edit directly, bypassing calculateMinedTokens entirely.
        // Second, independent bound: re-derive the max tokens a real server-time elapsed
        // duration since sessionStartTime could justify, right now. A wound-forward device
        // clock cannot inflate this because serverNow() is corrected against Firebase's
        // continuously-updated .info/serverTimeOffset, not the raw device clock.
        long justifiedElapsed = Math.min(Math.max(0, serverNow() - sessionStartTime), MINING_DURATION_MS);
        double justifiedTokens = calculateMinedTokens(justifiedElapsed);
        final double minedTokens = Math.min(Math.max(rawMinedTokens, 0),
                Math.min(MiningEngine.MAX_SESSION_EARNING, justifiedTokens));
        userRef.runTransaction(new Transaction.Handler() {
            @NonNull
            @Override
            public Transaction.Result doTransaction(@NonNull MutableData currentData) {
                MutableData mining = currentData.child("mining");
                Long serverStartTime = mining.child("startTime").getValue(Long.class);
                Long lastClaimedSessionStart = currentData.child("lastClaimedSessionStart").getValue(Long.class);
                if (lastClaimedSessionStart == null) {
                    lastClaimedSessionStart = mining.child("lastCompletedSession").getValue(Long.class);
                }
                Boolean serverActive = mining.child("isMiningActive").getValue(Boolean.class);

                // Anti-Double-Minting: Check if session was already completed & credited
                if (lastClaimedSessionStart != null && lastClaimedSessionStart.equals(sessionStartTime)) {
                    Log.d(TAG, "Server transaction: session " + sessionStartTime + " was already completed/claimed.");
                    return Transaction.success(currentData);
                }
                if (serverActive != null && !serverActive && (serverStartTime == null || serverStartTime == 0)) {
                    Log.d(TAG, "Server transaction: mining is already inactive.");
                    return Transaction.success(currentData);
                }

                // Mark session completed atomically. Only reset the live mining node if it still
                // belongs to THIS session: a late flush of an older offline session must not
                // kill a newer session that has since started (possibly on another device).
                boolean nodeIsThisSession = serverStartTime == null || serverStartTime == 0
                        || serverStartTime == sessionStartTime;
                if (nodeIsThisSession) {
                    mining.child("isMiningActive").setValue(false);
                    mining.child("startTime").setValue(0L);
                }
                mining.child("lastCompletedSession").setValue(sessionStartTime);
                currentData.child("lastClaimedSessionStart").setValue(sessionStartTime);
                mining.child("completedAt").setValue(ServerValue.TIMESTAMP);
                mining.child("lastEarned").setValue(minedTokens);

                // Add tokens to totalcoins atomically with safe number deserialization
                Object rawCoins = currentData.child("totalcoins").getValue();
                double currentCoins = 0.0;
                if (rawCoins instanceof Number) {
                    currentCoins = ((Number) rawCoins).doubleValue();
                } else if (rawCoins != null) {
                    try { currentCoins = Double.parseDouble(String.valueOf(rawCoins)); } catch (Exception ignored) {}
                }
                currentData.child("totalcoins").setValue(currentCoins + minedTokens);

                // Also credit seasonCoins atomically
                Object rawSeason = currentData.child("seasonCoins").getValue();
                double currentSeason = 0.0;
                if (rawSeason instanceof Number) {
                    currentSeason = ((Number) rawSeason).doubleValue();
                } else if (rawSeason != null) {
                    try { currentSeason = Double.parseDouble(String.valueOf(rawSeason)); } catch (Exception ignored) {}
                }
                currentData.child("seasonCoins").setValue(currentSeason + minedTokens);

                return Transaction.success(currentData);
            }

            @Override
            public void onComplete(@Nullable DatabaseError error, boolean committed, @Nullable DataSnapshot snapshot) {
                if (error != null) {
                    Log.w(TAG, "Server transaction queued/failed (will retry when online): " + error.getMessage());
                } else if (committed) {
                    Log.d(TAG, "Mining session completed on server atomically. Double-claim protected.");
                    prefs.edit()
                            .remove("pendingOfflineSessionStartTime")
                            .remove("pendingOfflineTokens")
                            .apply();

                    if (snapshot != null) {
                        Object rawFinal = snapshot.child("totalcoins").getValue();
                        if (rawFinal instanceof Number) {
                            cachedTotalCoins = ((Number) rawFinal).doubleValue();
                            saveCachedState();
                            mainHandler.post(() -> {
                                for (MiningSyncListener l : listeners) {
                                    try {
                                        l.onTotalCoinsUpdated(cachedTotalCoins);
                                    } catch (Exception ignored) {}
                                }
                            });
                        }
                    }
                }
            }
        });
    }

    /**
     * Flush any offline-started or offline-completed actions when reconnecting to network.
     */
    private void flushPendingOfflineActions() {
        // Flush pending completed session
        long pendingSession = prefs.getLong("pendingOfflineSessionStartTime", 0);
        float pendingTokens = prefs.getFloat("pendingOfflineTokens", 0.0f);
        if (pendingSession > 0 && pendingTokens > 0) {
            Log.d(TAG, "Flushing pending completed offline session: " + pendingSession);
            syncCompletedSessionToServer(pendingSession, pendingTokens);
        }

        // Flush pending mining start
        if (prefs.getBoolean("pendingStartSync", false) && isMiningActive && miningStartTime > 0) {
            Log.d(TAG, "Flushing pending offline start session...");
            pushMiningStateToServer();
        }
    }

    private double calculateMinedTokens(long elapsedMs) {
        double tokens;
        try {
            tokens = MiningEngine.getInstance(context).calculateMiningAmount(elapsedMs);
        } catch (Exception e) {
            try {
                tokens = BoostManager.getInstance().calculateMiningAmount(elapsedMs);
            } catch (Exception e2) {
                float baseRatePerSecond = MiningEngine.BASE_RATE_PER_SECOND;
                tokens = (elapsedMs / 1000.0) * baseRatePerSecond;
            }
        }
        // Belt-and-suspenders: whichever branch ran, never exceed the one session cap
        // MiningEngine itself enforces on its own (non-fallback) path.
        return Math.min(tokens, MiningEngine.MAX_SESSION_EARNING);
    }

    private void notifyCurrentState() {
        final boolean active = isMiningActive();
        final long start = miningStartTime;
        final long remaining = getRemainingTime();

        mainHandler.post(() -> {
            for (MiningSyncListener l : listeners) {
                try {
                    l.onMiningStateChanged(active, start, remaining);
                } catch (Exception ignored) {}
            }
        });
    }

    public boolean isMiningActive() {
        if (isMiningActive && miningStartTime > 0) {
            long elapsed = serverNow() - miningStartTime;
            if (elapsed >= MINING_DURATION_MS) {
                completeMiningLocally(miningStartTime);
                return false;
            }
        }
        return isMiningActive;
    }

    public long getMiningStartTime() {
        return miningStartTime;
    }

    public long getRemainingTime() {
        if (!isMiningActive || miningStartTime <= 0) return 0;
        long elapsed = serverNow() - miningStartTime;
        return Math.max(0, MINING_DURATION_MS - elapsed);
    }

    public double getCachedTotalCoins() {
        return cachedTotalCoins;
    }

    public void setCachedTotalCoins(double coins) {
        this.cachedTotalCoins = coins;
        saveCachedState();
        if (mainHandler != null) {
            mainHandler.post(() -> {
                for (MiningSyncListener l : listeners) {
                    try {
                        l.onTotalCoinsUpdated(cachedTotalCoins);
                    } catch (Exception ignored) {}
                }
            });
        }
    }

    public String getActiveDeviceId() {
        return activeDeviceId;
    }

    public boolean isActiveOnThisDevice() {
        return isMiningActive && deviceId.equals(activeDeviceId);
    }

    public void forceSync() {
        syncOnAppOpen();
    }

    public void syncOnAppOpen() {
        loadCachedState();
        notifyCurrentState();
        userRef.addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                try {
                    DataSnapshot miningSnapshot = snapshot.child("mining");
                    handleServerMiningSnapshot(miningSnapshot);

                    Object rawServerTotal = snapshot.child("totalcoins").getValue();
                    if (rawServerTotal instanceof Number) {
                        cachedTotalCoins = ((Number) rawServerTotal).doubleValue();
                        saveCachedState();
                        mainHandler.post(() -> {
                            for (MiningSyncListener l : listeners) {
                                try {
                                    l.onTotalCoinsUpdated(cachedTotalCoins);
                                } catch (Exception ignored) {}
                            }
                        });
                    }
                } catch (Exception e) {
                    Log.e(TAG, "Error in syncOnAppOpen", e);
                }
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                Log.w(TAG, "syncOnAppOpen cancelled (offline)");
            }
        });
    }

    /**
     * Stop/reset mining state.
     */
    public synchronized void stopMining() {
        Log.d(TAG, "Stopping mining - resetting state");
        isMiningActive = false;
        miningStartTime = 0;
        activeDeviceId = null;
        prefs.edit().putBoolean("pendingStartSync", false).apply();
        saveCachedState();

        Map<String, Object> state = new HashMap<>();
        state.put("isMiningActive", false);
        state.put("startTime", 0);
        state.put("lastUpdate", ServerValue.TIMESTAMP);
        miningRef.updateChildren(state);

        notifyCurrentState();
    }

    public void onAppBackground() {
        saveCachedState();
    }

    public void onAppForeground() {
        loadCachedState();
        notifyCurrentState();
        flushPendingOfflineActions();
    }

    /**
     * Reset the singleton instance on user logout.
     */
    public static synchronized void resetInstance() {
        if (instance != null) {
            instance.stopRealtimeListeners();
            instance.listeners.clear();
            instance = null;
            Log.d(TAG, "MiningSyncManager instance reset");
        }
    }
}
