package network.lynx.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * NetworkStatsManager - Network statistics with smart simulation
 *
 * Shows realistic live data for engagement while minimizing Firebase reads.
 * User-specific data (referrals) is fetched from Firebase.
 * Global stats are simulated locally for performance.
 */
public class NetworkStatsManager {
    private static final String TAG = "NetworkStatsManager";
    private static final String PREFS_NAME = "NetworkStatsPrefs";

    private static NetworkStatsManager instance;
    private final Context context;
    private final SharedPreferences prefs;
    private final DatabaseReference dbRef;
    private final String currentUserId;
    private final Handler handler;

    // Cached stats
    private int activeMinersCount = 0;
    private long totalPioneers = 0;   // stats/network/totalUsers
    private long activeWeek = 0;      // stats/network/activeWeek: mined in the last 7 days
    private long totalTokensMined = 0;
    private int userReferralCount = 0;
    private int activeReferralsCount = 0;
    private double referralBonus = 0;
    private long halvingTimestamp = 0;
    private int currentPhase = 1;

    // Listeners
    private final List<NetworkStatsListener> listeners = new ArrayList<>();
    private ValueEventListener userReferralsListener;
    private boolean isRunning = false;

    public interface NetworkStatsListener {
        void onNetworkStatsUpdated(int activeMiners, long totalMined);
        void onUserTeamStatsUpdated(int referralCount, int activeReferrals, double bonus);
        void onHalvingInfoUpdated(long halvingTimestamp, int phase);
    }

    private NetworkStatsManager(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        this.dbRef = FirebaseDatabase.getInstance().getReference();
        this.handler = new Handler(Looper.getMainLooper());

        if (FirebaseAuth.getInstance().getCurrentUser() != null) {
            this.currentUserId = FirebaseAuth.getInstance().getCurrentUser().getUid();
        } else {
            this.currentUserId = null;
        }

        loadCachedStats();
        initializeSimulatedStats();
        startPeriodicUpdates();
        loadUserReferralsFromFirebase();
    }

    public static synchronized NetworkStatsManager getInstance(Context context) {
        String uid = FirebaseAuth.getInstance().getCurrentUser() != null
                ? FirebaseAuth.getInstance().getCurrentUser().getUid() : null;
        if (instance != null && !java.util.Objects.equals(instance.currentUserId, uid)) {
            // Account changed since the singleton was created: drop the old user's listener and
            // stats, but keep UI listeners attached so the screen updates with the new account.
            List<NetworkStatsListener> carried = new ArrayList<>(instance.listeners);
            instance.cleanup();
            instance = new NetworkStatsManager(context);
            for (NetworkStatsListener l : carried) instance.addListener(l);
        }
        if (instance == null) {
            instance = new NetworkStatsManager(context);
        }
        return instance;
    }

    /** Called on logout: detaches the old user's Firebase listener and forgets their stats. */
    public static synchronized void resetInstance() {
        if (instance != null) {
            instance.cleanup();
            instance = null;
        }
    }

    private void loadCachedStats() {
        try {
            // Cached referral stats belong to one account; ignore them for any other uid.
            String cachedUid = prefs.getString("cachedUid", null);
            boolean sameUser = currentUserId != null && currentUserId.equals(cachedUid);
            userReferralCount = sameUser ? prefs.getInt("referralCount", 0) : 0;
            activeReferralsCount = sameUser ? prefs.getInt("activeReferrals", 0) : 0;
            referralBonus = sameUser ? prefs.getFloat("referralBonus", 0f) : 0;
            halvingTimestamp = prefs.getLong("halvingTimestamp", 0);
            currentPhase = prefs.getInt("currentPhase", 1);
        } catch (Exception e) {
            Log.e(TAG, "Error loading cached stats", e);
        }
    }

    private void saveCachedStats() {
        try {
            prefs.edit()
                .putString("cachedUid", currentUserId)
                .putInt("referralCount", userReferralCount)
                .putInt("activeReferrals", activeReferralsCount)
                .putFloat("referralBonus", (float) referralBonus)
                .putLong("halvingTimestamp", halvingTimestamp)
                .putInt("currentPhase", currentPhase)
                .apply();
        } catch (Exception e) {
            Log.e(TAG, "Error saving cached stats", e);
        }
    }

    private void initializeSimulatedStats() {
        // Last real values seen from /stats/network (written by economy.js updateNetworkStats);
        // 0 until the first read, never made-up numbers.
        activeMinersCount = prefs.getInt("netActiveMiners", 0);
        totalPioneers = prefs.getLong("netTotalPioneers", 0L);
        activeWeek = prefs.getLong("netActiveWeek", 0L);
        totalTokensMined = prefs.getLong("netTotalMined", 0L);

        if (halvingTimestamp <= System.currentTimeMillis()) {
            halvingTimestamp = System.currentTimeMillis() + (30L * 24 * 60 * 60 * 1000);
            currentPhase = 1;
        }
    }

    private ValueEventListener networkStatsDbListener;

    /** Real network stats, refreshed server-side every 15 minutes. */
    private void startPeriodicUpdates() {
        if (isRunning) return;
        isRunning = true;
        networkStatsDbListener = new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                Object miners = snapshot.child("activeMiners").getValue();
                Object mined = snapshot.child("totalMined").getValue();
                if (miners instanceof Number) activeMinersCount = ((Number) miners).intValue();
                if (mined instanceof Number) totalTokensMined = ((Number) mined).longValue();
                Object users = snapshot.child("totalUsers").getValue();
                Object week = snapshot.child("activeWeek").getValue();
                if (users instanceof Number) totalPioneers = ((Number) users).longValue();
                if (week instanceof Number) activeWeek = ((Number) week).longValue();
                prefs.edit().putInt("netActiveMiners", activeMinersCount)
                        .putLong("netTotalMined", totalTokensMined)
                        .putLong("netTotalPioneers", totalPioneers)
                        .putLong("netActiveWeek", activeWeek).apply();
                notifyNetworkStatsUpdated();
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                Log.w(TAG, "Network stats read failed: " + error.getMessage());
            }
        };
        dbRef.child("stats").child("network").addValueEventListener(networkStatsDbListener);
    }

    private void loadUserReferralsFromFirebase() {
        if (currentUserId == null) {
            notifyUserTeamStatsUpdated();
            return;
        }

        try {
            userReferralsListener = dbRef.child("users").child(currentUserId).child("referrals")
                .addValueEventListener(new ValueEventListener() {
                    @Override
                    public void onDataChange(@NonNull DataSnapshot snapshot) {
                        if (instance != NetworkStatsManager.this) return; // stale (account changed)
                        try {
                            userReferralCount = (int) snapshot.getChildrenCount();
                            activeReferralsCount = 0;
                            long now = System.currentTimeMillis();
                            long dayAgo = now - (24 * 60 * 60 * 1000);

                            for (DataSnapshot ref : snapshot.getChildren()) {
                                try {
                                    Object lastActiveObj = ref.child("lastMiningTime").getValue();
                                    long lastActive = 0;
                                    if (lastActiveObj instanceof Long) {
                                        lastActive = (Long) lastActiveObj;
                                    } else if (lastActiveObj instanceof Integer) {
                                        lastActive = ((Integer) lastActiveObj).longValue();
                                    } else if (lastActiveObj instanceof Double) {
                                        lastActive = ((Double) lastActiveObj).longValue();
                                    }
                                    if (lastActive > dayAgo) {
                                        activeReferralsCount++;
                                    }
                                } catch (Exception e) {
                                    // Ignore individual referral errors
                                }
                            }

                            referralBonus = Math.min(activeReferralsCount * 5.0, 50.0);
                            saveCachedStats();
                            notifyUserTeamStatsUpdated();
                        } catch (Exception e) {
                            Log.e(TAG, "Error processing referrals", e);
                        }
                    }

                    @Override
                    public void onCancelled(@NonNull DatabaseError error) {
                        Log.e(TAG, "Failed to load referrals", error.toException());
                    }
                });
        } catch (Exception e) {
            Log.e(TAG, "Error setting up referrals listener", e);
        }
    }

    public int getActiveMinersCount() { return Math.max(activeMinersCount, 0); }
    public long getTotalPioneers() { return Math.max(totalPioneers, 0L); }
    public long getActiveWeek() { return Math.max(activeWeek, 0L); }
    public long getTotalTokensMined() { return totalTokensMined; }
    public int getUserReferralCount() { return userReferralCount; }
    public int getActiveReferralsCount() { return activeReferralsCount; }
    public double getReferralBonusPercent() { return referralBonus; }
    public long getHalvingTimestamp() { return halvingTimestamp; }
    public int getCurrentPhase() { return currentPhase; }
    public boolean hasTeamMembers() { return userReferralCount > 0; }

    public void addListener(NetworkStatsListener listener) {
        if (listener == null) return;
        try {
            if (!listeners.contains(listener)) {
                listeners.add(listener);
                handler.post(() -> {
                    try {
                        listener.onNetworkStatsUpdated(activeMinersCount, totalTokensMined);
                        listener.onUserTeamStatsUpdated(userReferralCount, activeReferralsCount, referralBonus);
                        listener.onHalvingInfoUpdated(halvingTimestamp, currentPhase);
                    } catch (Exception e) {
                        Log.e(TAG, "Error notifying listener", e);
                    }
                });
            }
        } catch (Exception e) {
            Log.e(TAG, "Error adding listener", e);
        }
    }

    public void removeListener(NetworkStatsListener listener) {
        try { listeners.remove(listener); } catch (Exception e) { }
    }

    private void notifyNetworkStatsUpdated() {
        handler.post(() -> {
            for (NetworkStatsListener listener : new ArrayList<>(listeners)) {
                try { listener.onNetworkStatsUpdated(activeMinersCount, totalTokensMined); } catch (Exception e) { }
            }
        });
    }

    private void notifyUserTeamStatsUpdated() {
        handler.post(() -> {
            for (NetworkStatsListener listener : new ArrayList<>(listeners)) {
                try { listener.onUserTeamStatsUpdated(userReferralCount, activeReferralsCount, referralBonus); } catch (Exception e) { }
            }
        });
    }

    public void stopUpdates() {
        isRunning = false;
        if (networkStatsDbListener != null) {
            dbRef.child("stats").child("network").removeEventListener(networkStatsDbListener);
            networkStatsDbListener = null;
        }
    }

    public void cleanup() {
        try {
            stopUpdates();
            if (userReferralsListener != null && currentUserId != null) {
                dbRef.child("users").child(currentUserId).child("referrals").removeEventListener(userReferralsListener);
            }
            listeners.clear();
        } catch (Exception e) { }
    }
}
