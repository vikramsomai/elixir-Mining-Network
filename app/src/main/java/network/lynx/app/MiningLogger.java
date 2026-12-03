package network.lynx.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * MiningLogger — Structured logging for all mining-related events.
 *
 * Design decisions:
 * - Wraps android.util.Log with structured key-value pairs
 * - Maintains a circular buffer (last 100 events) in SharedPreferences for debug inspection
 * - Each event has: timestamp, event type, user ID, and payload
 * - Events are categorized by severity: INFO, WARN, ALERT
 * - No Firebase writes — this is local-only to avoid cost
 * - Can be read from the debug menu or exported for support tickets
 *
 * Usage:
 *   MiningLogger.getInstance(ctx).logBoostActivated("TEMPORARY", 1.5f, expiryTime);
 *   MiningLogger.getInstance(ctx).logRateChanged(oldRate, newRate, "AD_BOOST_ACTIVATED");
 */
public class MiningLogger {
    private static final String TAG = "MiningLogger";
    private static final String PREFS_NAME = "mining_event_log";
    private static final String KEY_EVENTS = "events";
    private static final int MAX_EVENTS = 100;

    private static volatile MiningLogger instance;

    private final SharedPreferences prefs;
    private final SimpleDateFormat dateFormat;

    // Event type constants
    public static final String EVENT_MINING_STARTED = "MINING_STARTED";
    public static final String EVENT_MINING_STOPPED = "MINING_STOPPED";
    public static final String EVENT_MINING_COMPLETED = "MINING_COMPLETED";
    public static final String EVENT_BOOST_ACTIVATED = "BOOST_ACTIVATED";
    public static final String EVENT_BOOST_DEACTIVATED = "BOOST_DEACTIVATED";
    public static final String EVENT_BOOST_EXPIRED = "BOOST_EXPIRED";
    public static final String EVENT_RATE_CHANGED = "RATE_CHANGED";
    public static final String EVENT_REWARD_CLAIMED = "REWARD_CLAIMED";
    public static final String EVENT_REWARD_CLAIM_FAILED = "REWARD_CLAIM_FAILED";
    public static final String EVENT_CHEAT_DETECTED = "CHEAT_DETECTED";
    public static final String EVENT_SYNC_COMPLETED = "SYNC_COMPLETED";
    public static final String EVENT_SYNC_FAILED = "SYNC_FAILED";
    public static final String EVENT_TRANSACTION_SUCCESS = "TRANSACTION_SUCCESS";
    public static final String EVENT_TRANSACTION_FAILED = "TRANSACTION_FAILED";

    // Severity levels
    public static final String SEVERITY_INFO = "INFO";
    public static final String SEVERITY_WARN = "WARN";
    public static final String SEVERITY_ALERT = "ALERT";

    private MiningLogger(Context context) {
        this.prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        this.dateFormat = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US);
    }

    public static MiningLogger getInstance(Context context) {
        if (instance == null) {
            synchronized (MiningLogger.class) {
                if (instance == null) {
                    instance = new MiningLogger(context);
                }
            }
        }
        return instance;
    }

    // ==================== PUBLIC LOGGING METHODS ====================

    /**
     * Log when mining session starts
     */
    public void logMiningStarted(String userId, long serverTimestamp, boolean adWatched) {
        JSONObject payload = new JSONObject();
        try {
            payload.put("userId", maskUserId(userId));
            payload.put("serverTimestamp", serverTimestamp);
            payload.put("adWatched", adWatched);
            payload.put("formattedTime", dateFormat.format(new Date(serverTimestamp)));
        } catch (JSONException e) {
            Log.e(TAG, "Error building payload", e);
        }
        logEvent(EVENT_MINING_STARTED, SEVERITY_INFO, payload);
    }

    /**
     * Log when mining session stops (user action or completion)
     */
    public void logMiningStopped(String userId, long durationMs, double tokensEarned, String reason) {
        JSONObject payload = new JSONObject();
        try {
            payload.put("userId", maskUserId(userId));
            payload.put("durationMs", durationMs);
            payload.put("durationHours", String.format(Locale.US, "%.2f", durationMs / 3600000.0));
            payload.put("tokensEarned", String.format(Locale.US, "%.6f", tokensEarned));
            payload.put("reason", reason);
        } catch (JSONException e) {
            Log.e(TAG, "Error building payload", e);
        }
        logEvent(EVENT_MINING_STOPPED, SEVERITY_INFO, payload);
    }

    /**
     * Log when a boost is activated
     */
    public void logBoostActivated(String boostType, float multiplier, long expirationTime) {
        JSONObject payload = new JSONObject();
        try {
            payload.put("boostType", boostType);
            payload.put("multiplier", multiplier);
            payload.put("expirationTime", expirationTime);
            payload.put("durationMs", expirationTime - System.currentTimeMillis());
            payload.put("expiresAt", dateFormat.format(new Date(expirationTime)));
        } catch (JSONException e) {
            Log.e(TAG, "Error building payload", e);
        }
        logEvent(EVENT_BOOST_ACTIVATED, SEVERITY_INFO, payload);
    }

    /**
     * Log when a boost is deactivated or expires
     */
    public void logBoostDeactivated(String boostType, String reason) {
        JSONObject payload = new JSONObject();
        try {
            payload.put("boostType", boostType);
            payload.put("reason", reason);
        } catch (JSONException e) {
            Log.e(TAG, "Error building payload", e);
        }
        String eventType = "EXPIRED".equals(reason) ? EVENT_BOOST_EXPIRED : EVENT_BOOST_DEACTIVATED;
        logEvent(eventType, SEVERITY_INFO, payload);
    }

    /**
     * Log when mining rate changes
     */
    public void logRateChanged(float oldRatePerHour, float newRatePerHour, String reason) {
        JSONObject payload = new JSONObject();
        try {
            payload.put("oldRate", String.format(Locale.US, "%.4f", oldRatePerHour));
            payload.put("newRate", String.format(Locale.US, "%.4f", newRatePerHour));
            payload.put("change", String.format(Locale.US, "%.4f", newRatePerHour - oldRatePerHour));
            payload.put("reason", reason);
        } catch (JSONException e) {
            Log.e(TAG, "Error building payload", e);
        }
        logEvent(EVENT_RATE_CHANGED, SEVERITY_INFO, payload);
    }

    /**
     * Log when rewards are successfully claimed
     */
    public void logRewardClaimed(double amount, double totalAfter, String source) {
        JSONObject payload = new JSONObject();
        try {
            payload.put("amount", String.format(Locale.US, "%.6f", amount));
            payload.put("totalAfter", String.format(Locale.US, "%.6f", totalAfter));
            payload.put("source", source);
        } catch (JSONException e) {
            Log.e(TAG, "Error building payload", e);
        }
        logEvent(EVENT_REWARD_CLAIMED, SEVERITY_INFO, payload);
    }

    /**
     * Log when reward claim fails
     */
    public void logRewardClaimFailed(double amount, String reason) {
        JSONObject payload = new JSONObject();
        try {
            payload.put("amount", String.format(Locale.US, "%.6f", amount));
            payload.put("reason", reason);
        } catch (JSONException e) {
            Log.e(TAG, "Error building payload", e);
        }
        logEvent(EVENT_REWARD_CLAIM_FAILED, SEVERITY_WARN, payload);
    }

    /**
     * Log cheat detection events
     */
    public void logCheatDetected(String cheatType, String details, int rollbackCount) {
        JSONObject payload = new JSONObject();
        try {
            payload.put("cheatType", cheatType);
            payload.put("details", details);
            payload.put("rollbackCount", rollbackCount);
        } catch (JSONException e) {
            Log.e(TAG, "Error building payload", e);
        }
        logEvent(EVENT_CHEAT_DETECTED, SEVERITY_ALERT, payload);
    }

    /**
     * Log Firebase transaction results
     */
    public void logTransaction(boolean success, String operation, String details) {
        JSONObject payload = new JSONObject();
        try {
            payload.put("operation", operation);
            payload.put("details", details);
        } catch (JSONException e) {
            Log.e(TAG, "Error building payload", e);
        }
        String eventType = success ? EVENT_TRANSACTION_SUCCESS : EVENT_TRANSACTION_FAILED;
        String severity = success ? SEVERITY_INFO : SEVERITY_WARN;
        logEvent(eventType, severity, payload);
    }

    /**
     * Log sync events
     */
    public void logSync(boolean success, String details) {
        JSONObject payload = new JSONObject();
        try {
            payload.put("details", details);
        } catch (JSONException e) {
            Log.e(TAG, "Error building payload", e);
        }
        String eventType = success ? EVENT_SYNC_COMPLETED : EVENT_SYNC_FAILED;
        logEvent(eventType, success ? SEVERITY_INFO : SEVERITY_WARN, payload);
    }

    // ==================== EVENT LOG ACCESS ====================

    /**
     * Get all logged events as a JSON array string (for debug display)
     */
    public String getEventLogJson() {
        return prefs.getString(KEY_EVENTS, "[]");
    }

    /**
     * Get the last N events
     */
    public String getRecentEvents(int count) {
        try {
            JSONArray allEvents = new JSONArray(prefs.getString(KEY_EVENTS, "[]"));
            if (allEvents.length() <= count) {
                return allEvents.toString(2);
            }
            JSONArray recent = new JSONArray();
            for (int i = allEvents.length() - count; i < allEvents.length(); i++) {
                recent.put(allEvents.get(i));
            }
            return recent.toString(2);
        } catch (JSONException e) {
            return "[]";
        }
    }

    /**
     * Get human-readable log output
     */
    public String getReadableLog() {
        StringBuilder sb = new StringBuilder();
        sb.append("=== MINING EVENT LOG ===\n\n");
        try {
            JSONArray events = new JSONArray(prefs.getString(KEY_EVENTS, "[]"));
            for (int i = events.length() - 1; i >= 0; i--) {
                JSONObject event = events.getJSONObject(i);
                sb.append(event.optString("time", "?"))
                        .append(" [").append(event.optString("severity", "?")).append("] ")
                        .append(event.optString("event", "?"))
                        .append("\n  ").append(event.optString("payload", "{}"))
                        .append("\n\n");
            }
        } catch (JSONException e) {
            sb.append("Error reading log: ").append(e.getMessage());
        }
        return sb.toString();
    }

    /**
     * Clear the event log
     */
    public void clearLog() {
        prefs.edit().remove(KEY_EVENTS).apply();
    }

    // ==================== INTERNAL ====================

    private void logEvent(String eventType, String severity, JSONObject payload) {
        // Log to Android logcat
        String logMsg = "[" + eventType + "] " + (payload != null ? payload.toString() : "{}");
        switch (severity) {
            case SEVERITY_ALERT:
                Log.e(TAG, logMsg);
                break;
            case SEVERITY_WARN:
                Log.w(TAG, logMsg);
                break;
            default:
                Log.d(TAG, logMsg);
                break;
        }

        // Persist to circular buffer
        try {
            JSONObject event = new JSONObject();
            event.put("time", dateFormat.format(new Date()));
            event.put("ts", System.currentTimeMillis());
            event.put("event", eventType);
            event.put("severity", severity);
            event.put("payload", payload != null ? payload.toString() : "{}");

            JSONArray events;
            try {
                events = new JSONArray(prefs.getString(KEY_EVENTS, "[]"));
            } catch (JSONException e) {
                events = new JSONArray();
            }

            events.put(event);

            // Trim to max size (circular buffer)
            while (events.length() > MAX_EVENTS) {
                events.remove(0);
            }

            prefs.edit().putString(KEY_EVENTS, events.toString()).apply();

        } catch (JSONException e) {
            Log.e(TAG, "Error persisting event", e);
        }
    }

    /**
     * Mask user ID for logging (privacy)
     */
    private String maskUserId(String userId) {
        if (userId == null || userId.length() < 8) return "***";
        return userId.substring(0, 4) + "..." + userId.substring(userId.length() - 4);
    }

    public static synchronized void resetInstance() {
        instance = null;
    }
}

