package network.lynx.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.annotation.NonNull;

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

/**
 * InactivityLockManager — Locks mining if user is inactive for 48 hours.
 * <p>
 * This creates urgency to return daily (like Pi Network / Bee Network).
 * <p>
 * Flow:
 * 1. Every time user starts mining or opens app → record activity
 * 2. If 48h pass without activity → lock mining
 * 3. To unlock: user must open app + tap "Unlock Mining" → optional rewarded ad
 * 4. Cloud Function also checks and sets lock flag
 * <p>
 * Firebase path: users/{uid}/activityLock/
 *   ├── lastActivityTime: {@literal <server_timestamp>}
 *   ├── isLocked: false
 *   ├── lockReason: "48h_inactivity"
 *   ├── lockedAt: {@literal <server_timestamp>}
 *   └── unlockCount: 3
 */
public class InactivityLockManager {
    private static final String TAG = "InactivityLockMgr";
    private static volatile InactivityLockManager instance;

    private static final String PREFS_NAME = "inactivity_lock";
    public static final long INACTIVITY_THRESHOLD_MS = 48 * 60 * 60 * 1000L; // 48 hours
    public static final long WARNING_THRESHOLD_MS = 36 * 60 * 60 * 1000L;    // 36 hours (warn at 36h)

    // Interfaces declared before fields that reference them
    public interface LockStateListener {
        void onMiningLocked(String reason);
        void onMiningUnlocked();
        void onInactivityWarning(int hoursUntilLock);
    }

    public interface UnlockCallback {
        void onSuccess();
        void onError(String message);
    }

    private final Context context;
    private final SharedPreferences prefs;

    private boolean isLocked = false;
    private long lastActivityTime = 0;
    private LockStateListener listener;


    private InactivityLockManager(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        loadCachedState();
    }

    public static InactivityLockManager getInstance(Context context) {
        if (instance == null) {
            synchronized (InactivityLockManager.class) {
                if (instance == null) {
                    instance = new InactivityLockManager(context);
                }
            }
        }
        return instance;
    }

    public void setListener(LockStateListener listener) {
        this.listener = listener;
    }

    // ═══════════ CORE API ═══════════

    /**
     * Record user activity. Call this whenever user:
     * - Opens the app
     * - Starts mining
     * - Watches an ad
     * - Interacts with any feature
     */
    public void recordActivity() {
        String userId = getCurrentUserId();
        if (userId == null) return;

        long now = System.currentTimeMillis();
        lastActivityTime = now;
        prefs.edit().putLong("lastActivityTime", now).apply();

        DatabaseReference lockRef = FirebaseDatabase.getInstance()
                .getReference("users").child(userId).child("activityLock");

        Map<String, Object> updates = new HashMap<>();
        updates.put("lastActivityTime", ServerValue.TIMESTAMP);

        // If was locked, don't auto-unlock here (requires explicit unlock)
        if (!isLocked) {
            lockRef.updateChildren(updates);
        }
    }

    /**
     * Check if mining should be locked.
     * Call on app open and periodically.
     */
    public void checkLockStatus() {
        String userId = getCurrentUserId();
        if (userId == null) return;

        DatabaseReference lockRef = FirebaseDatabase.getInstance()
                .getReference("users").child(userId).child("activityLock");

        lockRef.addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                Boolean locked = snapshot.child("isLocked").getValue(Boolean.class);
                Long lastActivity = snapshot.child("lastActivityTime").getValue(Long.class);

                isLocked = locked != null && locked;
                lastActivityTime = lastActivity != null ? lastActivity : 0;

                prefs.edit()
                        .putBoolean("isLocked", isLocked)
                        .putLong("lastActivityTime", lastActivityTime)
                        .apply();

                if (isLocked) {
                    String reason = snapshot.child("lockReason").getValue(String.class);
                    if (listener != null) {
                        listener.onMiningLocked(reason != null ? reason : "Inactivity");
                    }
                    return;
                }

                // Check if should be locked based on time
                long now = System.currentTimeMillis();
                long timeSinceActivity = now - lastActivityTime;

                if (lastActivityTime > 0 && timeSinceActivity >= INACTIVITY_THRESHOLD_MS) {
                    // Lock mining
                    lockMining("48h_inactivity");
                } else if (lastActivityTime > 0 && timeSinceActivity >= WARNING_THRESHOLD_MS) {
                    // Send warning
                    int hoursUntilLock = (int) ((INACTIVITY_THRESHOLD_MS - timeSinceActivity) / (60 * 60 * 1000));
                    if (listener != null) {
                        listener.onInactivityWarning(Math.max(1, hoursUntilLock));
                    }

                    // Show notification warning
                    NotificationHelper.getInstance(context)
                            .showInactivityLockWarning(Math.max(1, hoursUntilLock));
                }
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                Log.e(TAG, "Failed to check lock status", error.toException());
            }
        });
    }

    /**
     * Lock mining.
     */
    private void lockMining(String reason) {
        String userId = getCurrentUserId();
        if (userId == null) return;

        isLocked = true;
        prefs.edit().putBoolean("isLocked", true).apply();

        DatabaseReference lockRef = FirebaseDatabase.getInstance()
                .getReference("users").child(userId).child("activityLock");

        Map<String, Object> lockData = new HashMap<>();
        lockData.put("isLocked", true);
        lockData.put("lockReason", reason);
        lockData.put("lockedAt", ServerValue.TIMESTAMP);

        lockRef.updateChildren(lockData);

        // Also stop mining
        DatabaseReference miningRef = FirebaseDatabase.getInstance()
                .getReference("users").child(userId).child("mining");
        miningRef.child("isMiningActive").setValue(false);

        if (listener != null) {
            listener.onMiningLocked(reason);
        }

        Log.d(TAG, "Mining LOCKED: " + reason);
    }

    /**
     * Unlock mining. Called after user taps "Unlock Mining" and optionally watches an ad.
     */
    public void unlockMining(UnlockCallback callback) {
        String userId = getCurrentUserId();
        if (userId == null) {
            callback.onError("Not logged in");
            return;
        }

        DatabaseReference lockRef = FirebaseDatabase.getInstance()
                .getReference("users").child(userId).child("activityLock");

        lockRef.runTransaction(new Transaction.Handler() {
            @NonNull
            @Override
            public Transaction.Result doTransaction(@NonNull MutableData mutableData) {
                Integer unlockCount = mutableData.child("unlockCount").getValue(Integer.class);
                int count = (unlockCount != null ? unlockCount : 0) + 1;

                Map<String, Object> data = new HashMap<>();
                data.put("isLocked", false);
                data.put("lockReason", null);
                data.put("lockedAt", null);
                data.put("lastActivityTime", ServerValue.TIMESTAMP);
                data.put("unlockCount", count);

                mutableData.setValue(data);
                return Transaction.success(mutableData);
            }

            @Override
            public void onComplete(DatabaseError error, boolean committed, DataSnapshot snapshot) {
                if (error != null || !committed) {
                    callback.onError("Unlock failed. Try again.");
                    return;
                }

                isLocked = false;
                lastActivityTime = System.currentTimeMillis();
                prefs.edit()
                        .putBoolean("isLocked", false)
                        .putLong("lastActivityTime", lastActivityTime)
                        .apply();

                if (listener != null) {
                    listener.onMiningUnlocked();
                }

                callback.onSuccess();
                Log.d(TAG, "Mining UNLOCKED");
            }
        });
    }

    public boolean isLocked() {
        return isLocked;
    }

    public long getLastActivityTime() {
        return lastActivityTime;
    }


    private void loadCachedState() {
        isLocked = prefs.getBoolean("isLocked", false);
        lastActivityTime = prefs.getLong("lastActivityTime", 0);
    }

    private String getCurrentUserId() {
        return FirebaseAuth.getInstance().getCurrentUser() != null
                ? FirebaseAuth.getInstance().getCurrentUser().getUid()
                : null;
    }

    public static void resetInstance() {
        instance = null;
    }
}

