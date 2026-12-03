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
import com.google.firebase.database.ValueEventListener;

/**
 * AntiCheatValidator — Server-time gatekeeper for the mining system.
 *
 * Design decisions:
 * - Uses Firebase RTDB ".info/serverTimeOffset" which is a single long value
 *   that Firebase keeps in sync automatically. No extra reads required.
 * - Stores last verified server time in SharedPreferences per user.
 * - Detects time rollback by comparing current corrected time against last verified.
 * - Tolerance window of 60 seconds to account for minor clock drift.
 * - All mining-critical code paths should use getServerTime() instead of
 *   System.currentTimeMillis().
 *
 * Firebase cost: ZERO additional reads — ".info/serverTimeOffset" is a local value
 * maintained by the Firebase SDK connection.
 */
public class AntiCheatValidator {
    private static final String TAG = "AntiCheatValidator";
    private static volatile AntiCheatValidator instance;

    // Tolerance for minor clock drift (60 seconds)
    private static final long TIME_TOLERANCE_MS = 60_000L;

    // Maximum allowed forward jump (2 hours) — catches emulator fast-forward
    private static final long MAX_FORWARD_JUMP_MS = 2 * 60 * 60 * 1000L;

    // How often to re-verify offset from Firebase (every 10 minutes)
    private static final long OFFSET_REFRESH_INTERVAL_MS = 10 * 60 * 1000L;

    private final Context context;
    private final SharedPreferences prefs;

    // Cached server time offset (Firebase updates this automatically)
    private long serverTimeOffset = 0;
    private boolean offsetInitialized = false;
    private long lastOffsetFetchTime = 0;

    // Per-user validation state
    private long lastVerifiedServerTime = 0;
    private int rollbackCount = 0;

    // Listener for offset updates
    private ValueEventListener offsetListener;
    private DatabaseReference offsetRef;

    private AntiCheatValidator(Context context) {
        this.context = context.getApplicationContext();

        String userId = getCurrentUserId();
        String prefsKey = "AntiCheat_" + (userId != null ? userId : "unknown");
        this.prefs = this.context.getSharedPreferences(prefsKey, Context.MODE_PRIVATE);

        loadPersistedState();
        initializeServerTimeOffset();
    }

    public static AntiCheatValidator getInstance(Context context) {
        if (instance == null) {
            synchronized (AntiCheatValidator.class) {
                if (instance == null) {
                    instance = new AntiCheatValidator(context);
                }
            }
        }
        return instance;
    }

    // ==================== CORE API ====================

    /**
     * Returns the best estimate of current server time.
     * Uses Firebase server time offset applied to local clock.
     * This is the ONLY time source mining code should use.
     */
    public long getServerTime() {
        return System.currentTimeMillis() + serverTimeOffset;
    }

    /**
     * Validates that a given timestamp is plausible.
     * Rejects timestamps that are:
     * - In the future beyond tolerance
     * - Before last verified server time minus tolerance (rollback)
     *
     * @param timestamp The timestamp to validate (should be server-corrected)
     * @return ValidationResult with status and reason
     */
    public ValidationResult validateTimestamp(long timestamp) {
        long serverNow = getServerTime();

        // Check for extreme future timestamp (fast-forward cheat)
        if (timestamp > serverNow + MAX_FORWARD_JUMP_MS) {
            rollbackCount++;
            persistState();
            Log.w(TAG, "CHEAT DETECTED: Future timestamp. Claimed=" + timestamp
                    + ", ServerNow=" + serverNow + ", Diff=" + (timestamp - serverNow) + "ms");
            return new ValidationResult(false, "FUTURE_TIMESTAMP",
                    "Timestamp is too far in the future");
        }

        // Check for rollback (time going backwards)
        if (lastVerifiedServerTime > 0 && timestamp < lastVerifiedServerTime - TIME_TOLERANCE_MS) {
            rollbackCount++;
            persistState();
            Log.w(TAG, "CHEAT DETECTED: Time rollback. Claimed=" + timestamp
                    + ", LastVerified=" + lastVerifiedServerTime
                    + ", Diff=" + (lastVerifiedServerTime - timestamp) + "ms"
                    + ", RollbackCount=" + rollbackCount);
            return new ValidationResult(false, "TIME_ROLLBACK",
                    "Device time appears to have been rolled back");
        }

        // Valid — update last verified
        lastVerifiedServerTime = serverNow;
        persistState();

        return new ValidationResult(true, "OK", null);
    }

    /**
     * Validates a duration claim (e.g., mining session).
     * Ensures the claimed start time + duration matches reality.
     *
     * @param claimedStartTime When the session supposedly started
     * @param claimedDurationMs How long the session supposedly lasted
     * @return ValidationResult
     */
    public ValidationResult validateDuration(long claimedStartTime, long claimedDurationMs) {
        long serverNow = getServerTime();
        long actualElapsed = serverNow - claimedStartTime;

        // Allow 10% tolerance + 60 second buffer for network delays
        long maxAllowedDuration = (long) (actualElapsed * 1.1) + TIME_TOLERANCE_MS;

        if (claimedDurationMs > maxAllowedDuration) {
            Log.w(TAG, "CHEAT DETECTED: Duration inflation. Claimed=" + claimedDurationMs
                    + "ms, MaxAllowed=" + maxAllowedDuration + "ms, ActualElapsed=" + actualElapsed + "ms");
            return new ValidationResult(false, "DURATION_INFLATION",
                    "Claimed duration exceeds actual elapsed time");
        }

        if (claimedStartTime > serverNow + TIME_TOLERANCE_MS) {
            return new ValidationResult(false, "FUTURE_START",
                    "Start time is in the future");
        }

        return new ValidationResult(true, "OK", null);
    }

    /**
     * Validates that a boost expiration time is reasonable.
     *
     * @param expirationTime The claimed expiration timestamp
     * @param maxBoostDurationMs Maximum allowed boost duration
     * @return true if the expiration is within acceptable bounds
     */
    public boolean validateBoostExpiration(long expirationTime, long maxBoostDurationMs) {
        long serverNow = getServerTime();

        // Expiration must be in the future
        if (expirationTime <= serverNow) {
            return false;
        }

        // Expiration must not exceed max duration from now
        if (expirationTime > serverNow + maxBoostDurationMs + TIME_TOLERANCE_MS) {
            Log.w(TAG, "Suspicious boost expiration: " + expirationTime
                    + ", maxAllowed=" + (serverNow + maxBoostDurationMs));
            return false;
        }

        return true;
    }

    /**
     * @return Number of detected rollback/cheat attempts for this user
     */
    public int getRollbackCount() {
        return rollbackCount;
    }

    /**
     * @return true if the server time offset has been initialized from Firebase
     */
    public boolean isOffsetInitialized() {
        return offsetInitialized;
    }

    /**
     * @return Current server time offset in milliseconds
     */
    public long getServerTimeOffset() {
        return serverTimeOffset;
    }

    // ==================== INITIALIZATION ====================

    private void initializeServerTimeOffset() {
        try {
            offsetRef = FirebaseDatabase.getInstance().getReference(".info/serverTimeOffset");

            offsetListener = new ValueEventListener() {
                @Override
                public void onDataChange(@NonNull DataSnapshot snapshot) {
                    Long offset = snapshot.getValue(Long.class);
                    if (offset != null) {
                        serverTimeOffset = offset;
                        offsetInitialized = true;
                        lastOffsetFetchTime = System.currentTimeMillis();

                        // Update last verified time on fresh offset
                        lastVerifiedServerTime = getServerTime();
                        persistState();

                        Log.d(TAG, "Server time offset updated: " + offset + "ms"
                                + " (ServerTime=" + getServerTime() + ")");
                    }
                }

                @Override
                public void onCancelled(@NonNull DatabaseError error) {
                    Log.e(TAG, "Failed to get server time offset", error.toException());
                    // Fall back to local time (offset stays 0)
                }
            };

            // Use addValueEventListener so offset stays in sync
            offsetRef.addValueEventListener(offsetListener);

        } catch (Exception e) {
            Log.e(TAG, "Error initializing server time offset", e);
        }
    }

    /**
     * Force a refresh of the server time offset.
     * Call this when resuming from background.
     */
    public void refreshOffset() {
        long timeSinceLastFetch = System.currentTimeMillis() - lastOffsetFetchTime;
        if (timeSinceLastFetch < OFFSET_REFRESH_INTERVAL_MS && offsetInitialized) {
            return; // Skip if recently fetched
        }

        // The listener is already active — just update our tracking
        lastOffsetFetchTime = System.currentTimeMillis();
        Log.d(TAG, "Offset refresh requested. Current offset=" + serverTimeOffset + "ms");
    }

    /**
     * Ensures the Firebase server time offset has been fetched before time-sensitive UI
     * computes countdowns (e.g. right after cache clear or fresh login).
     */
    public void syncServerOffset(@Nullable Runnable onSynced) {
        if (offsetInitialized) {
            if (onSynced != null) onSynced.run();
            return;
        }
        try {
            FirebaseDatabase.getInstance().getReference(".info/serverTimeOffset")
                    .addListenerForSingleValueEvent(new ValueEventListener() {
                        @Override
                        public void onDataChange(@NonNull DataSnapshot snapshot) {
                            Long offset = snapshot.getValue(Long.class);
                            if (offset != null) {
                                serverTimeOffset = offset;
                                offsetInitialized = true;
                                lastOffsetFetchTime = System.currentTimeMillis();
                                lastVerifiedServerTime = getServerTime();
                                persistState();
                            }
                            if (onSynced != null) onSynced.run();
                        }

                        @Override
                        public void onCancelled(@NonNull DatabaseError error) {
                            if (onSynced != null) onSynced.run();
                        }
                    });
        } catch (Exception e) {
            if (onSynced != null) onSynced.run();
        }
    }

    // ==================== PERSISTENCE ====================

    private void loadPersistedState() {
        lastVerifiedServerTime = prefs.getLong("lastVerifiedServerTime", 0);
        rollbackCount = prefs.getInt("rollbackCount", 0);
        serverTimeOffset = prefs.getLong("serverTimeOffset", 0);
        offsetInitialized = prefs.getBoolean("offsetInitialized", false);
    }

    private void persistState() {
        prefs.edit()
                .putLong("lastVerifiedServerTime", lastVerifiedServerTime)
                .putInt("rollbackCount", rollbackCount)
                .putLong("serverTimeOffset", serverTimeOffset)
                .putBoolean("offsetInitialized", offsetInitialized)
                .apply();
    }

    // ==================== CLEANUP ====================

    public void cleanup() {
        if (offsetListener != null && offsetRef != null) {
            offsetRef.removeEventListener(offsetListener);
            offsetListener = null;
        }
    }

    public static synchronized void resetInstance() {
        if (instance != null) {
            instance.cleanup();
            instance = null;
            Log.d(TAG, "AntiCheatValidator instance reset");
        }
    }

    // ==================== HELPERS ====================

    private String getCurrentUserId() {
        try {
            return FirebaseAuth.getInstance().getCurrentUser() != null
                    ? FirebaseAuth.getInstance().getCurrentUser().getUid()
                    : null;
        } catch (Exception e) {
            return null;
        }
    }

    // ==================== RESULT CLASS ====================

    public static class ValidationResult {
        public final boolean isValid;
        public final String code;
        public final String message;

        public ValidationResult(boolean isValid, String code, String message) {
            this.isValid = isValid;
            this.code = code;
            this.message = message;
        }

        @NonNull
        @Override
        public String toString() {
            return "ValidationResult{valid=" + isValid + ", code='" + code + "', msg='" + message + "'}";
        }
    }
}

