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
import java.util.Random;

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
    private final Random random;

    // Cached stats
    private int activeMinersCount = 0;
    private long totalTokensMined = 0;
    private int userReferralCount = 0;
    private int activeReferralsCount = 0;
    private double referralBonus = 0;
    private long halvingTimestamp = 0;
    private int currentPhase = 1;

    // Listeners
    private final List<NetworkStatsListener> listeners = new ArrayList<>();
    private ValueEventListener userReferralsListener;
    private Runnable statsUpdateRunnable;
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
        this.random = new Random();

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
        if (instance == null) {
            instance = new NetworkStatsManager(context);
        }
        return instance;
    }

    private void loadCachedStats() {
        try {
            userReferralCount = prefs.getInt("referralCount", 0);
            activeReferralsCount = prefs.getInt("activeReferrals", 0);
            referralBonus = prefs.getFloat("referralBonus", 0f);
            halvingTimestamp = prefs.getLong("halvingTimestamp", 0);
            currentPhase = prefs.getInt("currentPhase", 1);
        } catch (Exception e) {
            Log.e(TAG, "Error loading cached stats", e);
        }
    }

    private void saveCachedStats() {
        try {
            prefs.edit()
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
        int hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
        int baseMiners = 8000 + (hour >= 8 && hour <= 22 ? hour * 400 : hour * 100);
        activeMinersCount = baseMiners + random.nextInt(2000);

        long daysSinceLaunch = 30;
        totalTokensMined = (long) (daysSinceLaunch * 50000 + random.nextInt(100000));

        if (halvingTimestamp <= System.currentTimeMillis()) {
            halvingTimestamp = System.currentTimeMillis() + (30L * 24 * 60 * 60 * 1000);
            currentPhase = 1;
        }
    }

    private void startPeriodicUpdates() {
        if (isRunning) return;
        isRunning = true;

        statsUpdateRunnable = new Runnable() {
            @Override
            public void run() {
                if (!isRunning) return;
                try {
                    int prevMiners = activeMinersCount;
                    long prevMined = totalTokensMined;
                    updateSimulatedStats();
                    if (activeMinersCount != prevMiners || totalTokensMined != prevMined) {
                        notifyNetworkStatsUpdated();
                    }
                } catch (Exception e) {
                    Log.e(TAG, "Error updating simulated stats", e);
                }
                handler.postDelayed(this, 60000);
            }
        };
        handler.post(statsUpdateRunnable);
    }

    private void updateSimulatedStats() {
        int variance = random.nextInt(100) - 50;
        activeMinersCount = Math.max(5000, activeMinersCount + variance);
        totalTokensMined += random.nextInt(50) + 10;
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
        if (statsUpdateRunnable != null) handler.removeCallbacks(statsUpdateRunnable);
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
