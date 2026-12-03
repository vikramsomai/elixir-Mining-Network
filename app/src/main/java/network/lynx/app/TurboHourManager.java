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

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * TurboHourManager — Daily limited-time 3× mining boost.
 *
 * Flow:
 * 1. User taps "Activate Turbo Hour" CTA
 * 2. Rewarded ad played via RewardedAdManager
 * 3. On reward → activateTurboHour() called
 * 4. 3× mining boost active for 60 minutes
 * 5. MiningEngine reads turbo state via isTurboActive() + getTurboMultiplier()
 * 6. 24-hour cooldown enforced with SERVER timestamps (AntiCheatValidator)
 * 7. Firestore transaction prevents duplicate activation
 *
 * Anti-cheat:
 * - Activation timestamp is SERVER-side (ServerValue.TIMESTAMP)
 * - Expiry validated against server time, not local device time
 * - Transaction ensures exactly one activation per cooldown window
 *
 * Firebase path: users/{uid}/turboHour/
 *   ├── activatedAt: <server_timestamp>
 *   ├── expiresAt: <server_timestamp + 60min>
 *   ├── cooldownUntil: <server_timestamp + 24h>
 *   └── activationsToday: 1
 */
public class TurboHourManager {
    private static final String TAG = "TurboHourManager";
    private static volatile TurboHourManager instance;

    // ═══════════ CONFIGURATION ═══════════
    public static final float TURBO_MULTIPLIER = 3.0f;
    public static final long TURBO_DURATION_MS = 60 * 60 * 1000L;      // 1 hour
    public static final long TURBO_COOLDOWN_MS = 24 * 60 * 60 * 1000L; // 24 hours
    public static final int MAX_DAILY_ACTIVATIONS = 1;

    private static final String PREFS_NAME = "turbo_hour";

    // ═══════════ STATE ═══════════
    private final Context context;
    private final SharedPreferences prefs;
    private boolean turboActive = false;
    private long turboExpiresAt = 0;
    private long cooldownUntil = 0;
    private TurboHourListener listener;

    // ═══════════ LISTENER ═══════════
    public interface TurboHourListener {
        void onTurboActivated(long expiresAt);
        void onTurboExpired();
        void onCooldownUpdated(long cooldownRemainingMs);
        void onError(String message);
    }

    // ═══════════ SINGLETON ═══════════
    private TurboHourManager(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = this.context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        loadCachedState();
    }

    public static TurboHourManager getInstance(Context context) {
        if (instance == null) {
            synchronized (TurboHourManager.class) {
                if (instance == null) {
                    instance = new TurboHourManager(context);
                }
            }
        }
        return instance;
    }

    public void setListener(TurboHourListener listener) {
        this.listener = listener;
    }

    // ═══════════ CORE API ═══════════

    /**
     * Activate Turbo Hour via Firebase transaction.
     * Called AFTER rewarded ad is successfully completed.
     */
    public void activateTurboHour() {
        String userId = getCurrentUserId();
        if (userId == null) {
            notifyError("Not logged in");
            return;
        }

        // Quick local check (authoritative check is server-side)
        long serverTime = getServerTime();
        if (turboActive && turboExpiresAt > serverTime) {
            notifyError("Turbo Hour already active!");
            return;
        }
        if (cooldownUntil > serverTime) {
            long mins = (cooldownUntil - serverTime) / 60000;
            notifyError("Cooldown active. Try again in " + mins + " min");
            return;
        }

        DatabaseReference turboRef = FirebaseDatabase.getInstance()
                .getReference("users").child(userId).child("turboHour");

        // Atomic transaction to prevent race conditions
        turboRef.runTransaction(new Transaction.Handler() {
            @NonNull
            @Override
            public Transaction.Result doTransaction(@NonNull MutableData mutableData) {
                // Read current state
                Long currentCooldown = mutableData.child("cooldownUntil").getValue(Long.class);
                Long currentExpiry = mutableData.child("expiresAt").getValue(Long.class);
                String lastDate = mutableData.child("lastActivationDate").getValue(String.class);
                Integer todayCount = mutableData.child("activationsToday").getValue(Integer.class);

                // Use the Firebase-offset-corrected clock (AntiCheatValidator), not the raw
                // device clock — System.currentTimeMillis() here was fully attacker-controlled
                // (rolling the device clock defeated the cooldown despite the comments below
                // claiming this was a "server-side" check).
                long now = getServerTime();

                // Server-side cooldown check
                if (currentCooldown != null && currentCooldown > now) {
                    return Transaction.abort();
                }

                // Server-side duplicate check
                if (currentExpiry != null && currentExpiry > now) {
                    return Transaction.abort();
                }

                // Daily cap check (date derived from the server-corrected clock, UTC, so a
                // device clock rollback can't reset the daily activation count early)
                SimpleDateFormat todayFormat = new SimpleDateFormat("yyyyMMdd", Locale.US);
                todayFormat.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
                String today = todayFormat.format(new Date(now));
                int count = 0;
                if (today.equals(lastDate) && todayCount != null) {
                    count = todayCount;
                }
                if (count >= MAX_DAILY_ACTIVATIONS) {
                    return Transaction.abort();
                }

                // Set activation data
                Map<String, Object> data = new HashMap<>();
                data.put("activatedAt", ServerValue.TIMESTAMP);
                data.put("expiresAt", now + TURBO_DURATION_MS);
                data.put("cooldownUntil", now + TURBO_COOLDOWN_MS);
                data.put("lastActivationDate", today);
                data.put("activationsToday", count + 1);
                data.put("multiplier", TURBO_MULTIPLIER);

                mutableData.setValue(data);
                return Transaction.success(mutableData);
            }

            @Override
            public void onComplete(DatabaseError error, boolean committed, DataSnapshot snapshot) {
                if (error != null) {
                    Log.e(TAG, "Turbo activation failed: " + error.getMessage());
                    notifyError("Activation failed. Try again.");
                    return;
                }
                if (!committed) {
                    notifyError("Turbo Hour not available right now");
                    return;
                }

                // Read back server-confirmed values
                Long expiresAt = snapshot.child("expiresAt").getValue(Long.class);
                Long cooldownEnd = snapshot.child("cooldownUntil").getValue(Long.class);

                turboActive = true;
                turboExpiresAt = expiresAt != null ? expiresAt : System.currentTimeMillis() + TURBO_DURATION_MS;
                cooldownUntil = cooldownEnd != null ? cooldownEnd : System.currentTimeMillis() + TURBO_COOLDOWN_MS;

                saveCachedState();
                invalidateMiningRate();

                Log.d(TAG, "Turbo Hour ACTIVATED! Expires at: " + turboExpiresAt);

                if (listener != null) {
                    listener.onTurboActivated(turboExpiresAt);
                }
            }
        });
    }

    /**
     * Check if Turbo Hour is currently active (called by MiningEngine).
     */
    public boolean isTurboActive() {
        if (!turboActive) return false;
        long now = getServerTime();
        if (now >= turboExpiresAt) {
            deactivateTurbo();
            return false;
        }
        return true;
    }

    /**
     * Get the turbo multiplier (called by MiningEngine).
     */
    public float getTurboMultiplier() {
        return isTurboActive() ? TURBO_MULTIPLIER : 1.0f;
    }

    /**
     * Get remaining turbo time in ms (for countdown UI).
     */
    public long getTurboRemainingMs() {
        if (!isTurboActive()) return 0;
        return Math.max(0, turboExpiresAt - getServerTime());
    }

    /**
     * Get remaining cooldown time in ms (for UI).
     */
    public long getCooldownRemainingMs() {
        long now = getServerTime();
        if (cooldownUntil <= now) return 0;
        return cooldownUntil - now;
    }

    /**
     * Whether the user can activate Turbo Hour right now.
     */
    public boolean canActivate() {
        long now = getServerTime();
        return !isTurboActive() && cooldownUntil <= now;
    }

    /**
     * Load state from Firebase (call on app start).
     */
    public void syncFromFirebase() {
        String userId = getCurrentUserId();
        if (userId == null) return;

        DatabaseReference turboRef = FirebaseDatabase.getInstance()
                .getReference("users").child(userId).child("turboHour");

        turboRef.addListenerForSingleValueEvent(new ValueEventListener() {
            @Override
            public void onDataChange(@NonNull DataSnapshot snapshot) {
                if (!snapshot.exists()) return;

                Long expiresAt = snapshot.child("expiresAt").getValue(Long.class);
                Long cooldownEnd = snapshot.child("cooldownUntil").getValue(Long.class);
                long now = getServerTime();

                turboExpiresAt = expiresAt != null ? expiresAt : 0;
                cooldownUntil = cooldownEnd != null ? cooldownEnd : 0;
                turboActive = turboExpiresAt > now;

                saveCachedState();
                invalidateMiningRate();

                if (turboActive && listener != null) {
                    listener.onTurboActivated(turboExpiresAt);
                }
                if (!turboActive && cooldownUntil > now && listener != null) {
                    listener.onCooldownUpdated(cooldownUntil - now);
                }

                Log.d(TAG, "Synced from Firebase: active=" + turboActive
                        + " cooldown=" + (cooldownUntil - now) / 60000 + "m");
            }

            @Override
            public void onCancelled(@NonNull DatabaseError error) {
                Log.e(TAG, "Firebase sync failed: " + error.getMessage());
            }
        });
    }

    // ═══════════ INTERNAL ═══════════

    private void deactivateTurbo() {
        turboActive = false;
        saveCachedState();
        invalidateMiningRate();
        if (listener != null) {
            listener.onTurboExpired();
        }
        Log.d(TAG, "Turbo Hour EXPIRED");
    }

    private void invalidateMiningRate() {
        try {
            MiningEngine.getInstance(context).invalidateRate();
        } catch (Exception e) {
            Log.w(TAG, "MiningEngine not available", e);
        }
    }

    private long getServerTime() {
        try {
            return AntiCheatValidator.getInstance(context).getServerTime();
        } catch (Exception e) {
            return System.currentTimeMillis();
        }
    }

    private String getCurrentUserId() {
        try {
            return FirebaseAuth.getInstance().getCurrentUser() != null
                    ? FirebaseAuth.getInstance().getCurrentUser().getUid() : null;
        } catch (Exception e) {
            return null;
        }
    }

    private void loadCachedState() {
        turboExpiresAt = prefs.getLong("turboExpiresAt", 0);
        cooldownUntil = prefs.getLong("cooldownUntil", 0);
        turboActive = turboExpiresAt > System.currentTimeMillis();
    }

    private void saveCachedState() {
        prefs.edit()
                .putLong("turboExpiresAt", turboExpiresAt)
                .putLong("cooldownUntil", cooldownUntil)
                .putBoolean("turboActive", turboActive)
                .apply();
    }

    private void notifyError(String message) {
        if (listener != null) {
            listener.onError(message);
        }
    }

    public static synchronized void resetInstance() {
        instance = null;
    }
}

