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
import com.google.firebase.database.ServerValue;
import com.google.firebase.database.ValueEventListener;
import com.google.firebase.firestore.DocumentReference;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.SetOptions;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * PassiveMiningManager — Manages offline passive points per hour, 4-hour max accumulation,
 * and coin-sink rig upgrades (Level 1 to 10).
 */
public class PassiveMiningManager {
    private static final String TAG = "PassiveMiningManager";
    public static final double MAX_OFFLINE_HOURS = 24.0; // Capped at 24 hours max offline accrual

    // Background thread + main-thread poster so loadPassiveData() never touches disk or
    // parses payloads on the UI thread (a cause of the MainActivity ANR in 4.6).
    private static final ExecutorService IO_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    public static class PassiveRig {
        public final int level;
        public final String name;
        public final double cost; // In LYX
        public final double ratePerHour; // In LYX/h
        public final String iconEmoji;

        public PassiveRig(int level, String name, double cost, double ratePerHour, String iconEmoji) {
            this.level = level;
            this.name = name;
            this.cost = cost;
            this.ratePerHour = ratePerHour;
            this.iconEmoji = iconEmoji;
        }

        public double getMaxCapEarnings() {
            return ratePerHour * MAX_OFFLINE_HOURS;
        }
    }

    private static final List<PassiveRig> RIG_CATALOG = new ArrayList<>();

    static {
        // Passive rig rates reduced 50% (economy rebalance v2.1)
        RIG_CATALOG.add(new PassiveRig(1, "Nano Harvester", 0.0, 2.5, ""));
        RIG_CATALOG.add(new PassiveRig(2, "Dual-GPU Solder", 500.0, 6.0, ""));
        RIG_CATALOG.add(new PassiveRig(3, "Quadro Rig Unit", 1500.0, 12.5, ""));
    }

    public static List<PassiveRig> getCatalog() {
        return new ArrayList<>(RIG_CATALOG);
    }

    public static PassiveRig getRigByLevel(int level) {
        if (level < 1) level = 1;
        if (level > RIG_CATALOG.size()) level = RIG_CATALOG.size();
        return RIG_CATALOG.get(level - 1);
    }

    public interface OnPassiveDataLoadedListener {
        void onDataLoaded(int currentLevel, double ratePerHour, double claimablePoints, double progressPercent, long lastClaimAt);
    }

    public interface OnPassiveClaimListener {
        void onSuccess(double pointsClaimed, double newBalance);
        void onFailure(String error);
    }

    public interface OnPassiveUpgradeListener {
        void onSuccess(PassiveRig upgradedRig, double newBalance);
        void onFailure(String error);
    }

    /**
     * Loads current passive mining data from local cache and Firestore.
     */
    public static void loadPassiveData(Context context, OnPassiveDataLoadedListener listener) {
        if (context == null) return;
        final Context appContext = context.getApplicationContext();

        // Disk read + accrual math run off the UI thread; only the lightweight
        // listener callback is marshalled back to the main thread.
        IO_EXECUTOR.execute(() -> {
            SharedPreferences prefs = appContext.getSharedPreferences("userData", Context.MODE_PRIVATE);

            int cachedLevel = prefs.getInt("rigLevel", prefs.getInt("passive_mining_level", 1));
            if (cachedLevel < 1) cachedLevel = 1;
            if (cachedLevel > 3) cachedLevel = 3;
            double cachedRate = prefs.getFloat("passive_rate_per_hour", 5.0f);
            long lastClaimAt = prefs.getLong("last_passive_claim_at", 0);

            if (lastClaimAt <= 0) {
                lastClaimAt = System.currentTimeMillis();
                prefs.edit().putLong("last_passive_claim_at", lastClaimAt).apply();
            }

            long now = System.currentTimeMillis();
            long elapsedMs = Math.max(0, now - lastClaimAt);
            double elapsedHours = Math.min(MAX_OFFLINE_HOURS, (double) elapsedMs / (3600.0 * 1000.0));
            double claimable = Math.round(elapsedHours * cachedRate * 100.0) / 100.0;
            double progress = Math.min(100.0, (elapsedHours / MAX_OFFLINE_HOURS) * 100.0);

            final long fallbackClaimAt = lastClaimAt;
            final int finalCachedLevel = cachedLevel;
            final double finalCachedRate = cachedRate;
            final double finalClaimable = claimable;
            final double finalProgress = progress;
            if (listener != null) {
                MAIN_HANDLER.post(() ->
                        listener.onDataLoaded(finalCachedLevel, finalCachedRate, finalClaimable, finalProgress, fallbackClaimAt));
            }

            // Sync from remote Firestore
            FirebaseAuth auth = FirebaseAuth.getInstance();
            if (auth.getCurrentUser() == null) return;
            String uid = auth.getCurrentUser().getUid();

            FirebaseFirestore.getInstance().collection("users").document(uid).get()
                .addOnSuccessListener(snap -> {
                    if (snap.exists()) {
                        Long lvl = snap.getLong("passive_mining_level");
                        Double rate = snap.getDouble("passive_rate_per_hour");
                        Long claimTime = snap.getLong("last_passive_claim_at");

                        int lvlVal = (lvl != null && lvl > 0) ? lvl.intValue() : finalCachedLevel;
                        double rateVal = (rate != null && rate > 0) ? rate : getRigByLevel(lvlVal).ratePerHour;
                        long claimVal = (claimTime != null && claimTime > 0) ? claimTime : fallbackClaimAt;

                        prefs.edit()
                            .putInt("passive_mining_level", lvlVal)
                            .putFloat("passive_rate_per_hour", (float) rateVal)
                            .putLong("last_passive_claim_at", claimVal)
                            .apply();

                        long currentNow = System.currentTimeMillis();
                        long diff = Math.max(0, currentNow - claimVal);
                        double hrs = Math.min(MAX_OFFLINE_HOURS, (double) diff / (3600.0 * 1000.0));
                        double remoteClaimable = Math.round(hrs * rateVal * 100.0) / 100.0;
                        double remoteProgress = Math.min(100.0, (hrs / MAX_OFFLINE_HOURS) * 100.0);

                        if (listener != null) {
                            MAIN_HANDLER.post(() ->
                                    listener.onDataLoaded(lvlVal, rateVal, remoteClaimable, remoteProgress, claimVal));
                        }
                    }
                });
        });
    }

    /**
     * Claims accumulated passive earnings (capped at 4 hours max).
     */
    public static void claimPassiveEarnings(Context context, OnPassiveClaimListener listener) {
        if (context == null) {
            if (listener != null) listener.onFailure("Context is null");
            return;
        }

        FirebaseAuth auth = FirebaseAuth.getInstance();
        if (auth.getCurrentUser() == null) {
            if (listener != null) listener.onFailure("User not signed in");
            return;
        }

        String uid = auth.getCurrentUser().getUid();
        SharedPreferences prefs = context.getSharedPreferences("userData", Context.MODE_PRIVATE);

        int level = prefs.getInt("passive_mining_level", 1);
        double rate = prefs.getFloat("passive_rate_per_hour", 5.0f);
        long lastClaimAt = prefs.getLong("last_passive_claim_at", System.currentTimeMillis());

        long localNow = System.currentTimeMillis();
        long localElapsedMs = Math.max(0, localNow - lastClaimAt);
        double localElapsedHours = Math.min(MAX_OFFLINE_HOURS, (double) localElapsedMs / (3600.0 * 1000.0));
        double claimable = Math.round(localElapsedHours * rate * 100.0) / 100.0;

        if (claimable < 0.05) {
            if (listener != null) listener.onFailure("Accumulating... Check back soon!");
            return;
        }

        // The device clock cannot be trusted for "how much time has elapsed" - advancing it
        // forward, claiming, then setting it back would otherwise let this be claimed far more
        // often than once per MAX_OFFLINE_HOURS window. `.info/serverTimeOffset` is maintained
        // by the Firebase SDK via round-trips against the actual server clock, so
        // localNow + offset is the true time regardless of what the device's clock reads.
        FirebaseDatabase.getInstance().getReference(".info/serverTimeOffset")
                .addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot offsetSnapshot) {
                Double offset = offsetSnapshot.getValue(Double.class);
                long serverNow = System.currentTimeMillis() + (offset != null ? offset.longValue() : 0L);
                runClaimTransaction(context, uid, prefs, rate, lastClaimAt, claimable, serverNow, listener);
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                if (listener != null) listener.onFailure("Could not reach server, please try again.");
            }
        });
    }

    private static void runClaimTransaction(Context context, String uid, SharedPreferences prefs,
                                             double rate, long lastClaimAt, double claimable,
                                             long serverNow, OnPassiveClaimListener listener) {
        // 1. Multi-device atomic RTDB transaction on users/{uid}
        DatabaseReference rtdbRef = FirebaseDatabase.getInstance().getReference("users").child(uid);
        rtdbRef.runTransaction(new com.google.firebase.database.Transaction.Handler() {
            @NonNull
            @Override
            public com.google.firebase.database.Transaction.Result doTransaction(@NonNull com.google.firebase.database.MutableData currentData) {
                Long serverLastClaim = currentData.child("last_passive_claim_at").getValue(Long.class);
                if (serverLastClaim != null && (serverNow - serverLastClaim) < 60_000L) {
                    // Already claimed from this or another device within the last minute!
                    return com.google.firebase.database.Transaction.abort();
                }

                long effectiveLastClaim = serverLastClaim != null ? serverLastClaim : lastClaimAt;
                long effectiveElapsedMs = Math.max(0, serverNow - effectiveLastClaim);
                double effectiveHours = Math.min(MAX_OFFLINE_HOURS, (double) effectiveElapsedMs / (3600.0 * 1000.0));
                double verifiedClaimable = Math.round(effectiveHours * rate * 100.0) / 100.0;

                if (verifiedClaimable < 0.05) {
                    return com.google.firebase.database.Transaction.abort();
                }

                Object rawCoins = currentData.child("totalcoins").getValue();
                double currentCoins = 0.0;
                if (rawCoins instanceof Number) {
                    currentCoins = ((Number) rawCoins).doubleValue();
                } else if (rawCoins != null) {
                    try { currentCoins = Double.parseDouble(String.valueOf(rawCoins)); } catch (Exception ignored) {}
                }
                currentData.child("totalcoins").setValue(currentCoins + verifiedClaimable);
                currentData.child("last_passive_claim_at").setValue(serverNow);

                return com.google.firebase.database.Transaction.success(currentData);
            }

            @Override
            public void onComplete(DatabaseError error, boolean committed, DataSnapshot currentData) {
                if (committed && currentData != null) {
                    long claimTimestamp = serverNow;
                    prefs.edit().putLong("last_passive_claim_at", claimTimestamp).apply();

                    // Firestore sync (rig/claim metadata only — balance lives in RTDB totalcoins, never mirrored here)
                    try {
                        FirebaseFirestore db = FirebaseFirestore.getInstance();
                        DocumentReference userDoc = db.collection("users").document(uid);
                        Map<String, Object> fsUpdates = new HashMap<>();
                        fsUpdates.put("last_passive_claim_at", claimTimestamp);
                        userDoc.set(fsUpdates, SetOptions.merge());
                    } catch (Exception ignored) {}

                    try {
                        MiningSyncManager.getInstance(context).forceSync();
                    } catch (Exception ignored) {}

                    if (listener != null) {
                        listener.onSuccess(claimable, 0);
                    }
                } else {
                    if (listener != null) {
                        listener.onFailure("Already claimed from another device or accumulating!");
                    }
                }
            }
        });
    }

    /**
     * Upgrades the user's rig to the next level by spending existing points.
     */
    public static void upgradeRig(Context context, int targetLevel, OnPassiveUpgradeListener listener) {
        if (context == null) {
            if (listener != null) listener.onFailure("Context is null");
            return;
        }

        FirebaseAuth auth = FirebaseAuth.getInstance();
        if (auth.getCurrentUser() == null) {
            if (listener != null) listener.onFailure("User not signed in");
            return;
        }

        String uid = auth.getCurrentUser().getUid();
        if (targetLevel < 1 || targetLevel > 3) {
            if (listener != null) listener.onFailure("Invalid rig level (Max Level 3)");
            return;
        }

        PassiveRig targetRig = getRigByLevel(targetLevel);
        double cost = targetRig.cost;
        int expectedCurrentLevel = targetLevel - 1;

        DatabaseReference rtdbRef = FirebaseDatabase.getInstance().getReference("users").child(uid);

        // Verify current rig level first
        rtdbRef.addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot userSnapshot) {
                Integer existingLevel = userSnapshot.child("rigLevel").getValue(Integer.class);
                if (existingLevel == null) {
                    existingLevel = userSnapshot.child("passive_mining_level").getValue(Integer.class);
                }
                if (existingLevel == null) existingLevel = 1;

                if (existingLevel != expectedCurrentLevel) {
                    if (listener != null) listener.onFailure("Must upgrade rigs sequentially (Current Lv." + existingLevel + ")");
                    return;
                }

                // Atomic transaction on RTDB totalcoins
                rtdbRef.child("totalcoins").runTransaction(new com.google.firebase.database.Transaction.Handler() {
                    @Override
                    public com.google.firebase.database.Transaction.Result doTransaction(com.google.firebase.database.MutableData currentData) {
                        Object rawBal = currentData.getValue();
                        double balance = 0.0;
                        if (rawBal instanceof Number) {
                            balance = ((Number) rawBal).doubleValue();
                        } else if (rawBal != null) {
                            try { balance = Double.parseDouble(String.valueOf(rawBal)); } catch (Exception ignored) {}
                        }

                        if (balance < cost) {
                            return com.google.firebase.database.Transaction.abort();
                        }

                        currentData.setValue(balance - cost);
                        return com.google.firebase.database.Transaction.success(currentData);
                    }

                    @Override
                    public void onComplete(DatabaseError error, boolean committed, DataSnapshot currentData) {
                        if (!committed || error != null) {
                            if (listener != null) {
                                listener.onFailure("Insufficient LYX balance to upgrade");
                            }
                            return;
                        }

                        long now = System.currentTimeMillis();
                        Object updatedBal = currentData != null ? currentData.getValue() : null;
                        double safeBal = 0.0;
                        if (updatedBal instanceof Number) {
                            safeBal = ((Number) updatedBal).doubleValue();
                        }

                        // Update RTDB rig state
                        rtdbRef.child("rigLevel").setValue(targetLevel);
                        rtdbRef.child("passive_mining_level").setValue(targetLevel);
                        rtdbRef.child("passive_rate_per_hour").setValue(targetRig.ratePerHour);
                        rtdbRef.child("last_passive_claim_at").setValue(now);

                        // Record transaction
                        Map<String, Object> tx = new HashMap<>();
                        tx.put("type", "rig_upgrade");
                        tx.put("amount", -cost);
                        tx.put("timestamp", ServerValue.TIMESTAMP);
                        tx.put("description", "Upgraded Rig to Level " + targetLevel + " (" + targetRig.name + ")");
                        rtdbRef.child("transactions").push().setValue(tx);

                        // Update Firestore (rig metadata only — balance lives in RTDB totalcoins, never mirrored here)
                        try {
                            DocumentReference userDoc = FirebaseFirestore.getInstance().collection("users").document(uid);
                            Map<String, Object> fsUpdates = new HashMap<>();
                            fsUpdates.put("rigLevel", targetLevel);
                            fsUpdates.put("passive_mining_level", targetLevel);
                            fsUpdates.put("passive_rate_per_hour", targetRig.ratePerHour);
                            fsUpdates.put("last_passive_claim_at", now);
                            userDoc.set(fsUpdates, SetOptions.merge());
                        } catch (Exception ignored) {}

                        // Update local cache
                        SharedPreferences prefs = context.getSharedPreferences("userData", Context.MODE_PRIVATE);
                        prefs.edit()
                            .putInt("rigLevel", targetLevel)
                            .putInt("passive_mining_level", targetLevel)
                            .putFloat("passive_rate_per_hour", (float) targetRig.ratePerHour)
                            .putLong("last_passive_claim_at", now)
                            .putFloat("cachedBalance", (float) safeBal)
                            .apply();

                        try {
                            MiningEngine.getInstance(context).invalidateRate();
                        } catch (Exception ignored) {}

                        if (listener != null) {
                            listener.onSuccess(targetRig, safeBal);
                        }
                    }
                });
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                if (listener != null) listener.onFailure("Network error during upgrade");
            }
        });
    }
}
