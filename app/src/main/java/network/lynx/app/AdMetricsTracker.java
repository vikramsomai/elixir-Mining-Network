package network.lynx.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * AdMetricsTracker — Firebase-backed ad revenue analytics.
 *
 * Tracks per-placement and per-user metrics to optimize eCPM and ARPDAU:
 *
 * Firebase RTDB schema:
 *   ad_metrics/{userId}/{date}/
 *     ├── totalImpressions: 5
 *     ├── totalCompletions: 4
 *     ├── completionRate: 0.8
 *     ├── sessionTimeMs: 1800000
 *     ├── geoTier: "TIER_1"
 *     ├── country: "us"
 *     ├── placements/
 *     │   ├── mining_2x_speed/
 *     │   │   ├── impressions: 2
 *     │   │   ├── completions: 2
 *     │   │   ├── avgLoadTimeMs: 1200
 *     │   │   └── loadFailures: 0
 *     │   ├── turbo_boost/
 *     │   │   ├── ...
 *     │   └── ...
 *     └── hourlyBreakdown/
 *         ├── 14/ (2PM)
 *         │   ├── impressions: 1
 *         │   └── completions: 1
 *         └── 18/ (6PM)
 *             ├── impressions: 2
 *             └── completions: 2
 *
 * Design:
 * - Writes are batched and debounced (max 1 write per 30 seconds)
 * - Session metrics flushed on app background
 * - All writes are non-blocking (fire-and-forget)
 * - No reads from this path (write-only for analytics)
 */
public class AdMetricsTracker {
    private static final String TAG = "AdMetricsTracker";
    private static volatile AdMetricsTracker instance;

    private static final String PREFS_NAME = "ad_metrics_tracker";
    private static final long MIN_WRITE_INTERVAL_MS = 30_000; // Debounce writes to 30s

    // ═══════════ STATE ═══════════

    private final Context context;
    private final SharedPreferences prefs;

    // Session counters (in-memory, flushed periodically)
    private final AtomicInteger sessionImpressions = new AtomicInteger(0);
    private final AtomicInteger sessionCompletions = new AtomicInteger(0);
    private final AtomicInteger sessionLoadFailures = new AtomicInteger(0);
    private final AtomicLong sessionStartTime = new AtomicLong(0);

    // Per-placement counters
    private final Map<String, AtomicInteger> placementImpressions = new HashMap<>();
    private final Map<String, AtomicInteger> placementCompletions = new HashMap<>();
    private final Map<String, AtomicInteger> placementLoadFailures = new HashMap<>();
    private final Map<String, AtomicLong> placementTotalLoadTimeMs = new HashMap<>();
    private final Map<String, AtomicInteger> placementLoadSuccesses = new HashMap<>();

    // Write debounce
    private long lastWriteTime = 0;
    private boolean hasPendingData = false;

    // ═══════════ SINGLETON ═══════════

    private AdMetricsTracker(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = this.context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        this.sessionStartTime.set(System.currentTimeMillis());

        // Initialize counters for all placements
        for (RewardedPlacement placement : RewardedPlacement.values()) {
            String id = placement.placementId;
            placementImpressions.put(id, new AtomicInteger(0));
            placementCompletions.put(id, new AtomicInteger(0));
            placementLoadFailures.put(id, new AtomicInteger(0));
            placementTotalLoadTimeMs.put(id, new AtomicLong(0));
            placementLoadSuccesses.put(id, new AtomicInteger(0));
        }
    }

    public static AdMetricsTracker getInstance(Context context) {
        if (instance == null) {
            synchronized (AdMetricsTracker.class) {
                if (instance == null) {
                    instance = new AdMetricsTracker(context);
                }
            }
        }
        return instance;
    }

    // ═══════════ EVENT TRACKING ═══════════

    /**
     * Track an ad impression (ad was shown to user).
     */
    public void trackImpression(RewardedPlacement placement) {
        sessionImpressions.incrementAndGet();
        AtomicInteger counter = placementImpressions.get(placement.placementId);
        if (counter != null) counter.incrementAndGet();
        hasPendingData = true;
        debouncedFlush();

        Log.d(TAG, "Impression tracked: " + placement.placementId
                + " (session total: " + sessionImpressions.get() + ")");
    }

    /**
     * Track an ad completion (user watched full ad and earned reward).
     */
    public void trackCompletion(RewardedPlacement placement) {
        sessionCompletions.incrementAndGet();
        AtomicInteger counter = placementCompletions.get(placement.placementId);
        if (counter != null) counter.incrementAndGet();
        hasPendingData = true;
        debouncedFlush();

        float completionRate = sessionImpressions.get() > 0
                ? (float) sessionCompletions.get() / sessionImpressions.get()
                : 0f;

        Log.d(TAG, "Completion tracked: " + placement.placementId
                + " (rate: " + String.format(Locale.US, "%.1f%%", completionRate * 100) + ")");
    }

    /**
     * Track a successful ad load.
     */
    public void trackLoadSuccess(RewardedPlacement placement, long loadTimeMs) {
        AtomicLong totalTime = placementTotalLoadTimeMs.get(placement.placementId);
        AtomicInteger successCount = placementLoadSuccesses.get(placement.placementId);
        if (totalTime != null) totalTime.addAndGet(loadTimeMs);
        if (successCount != null) successCount.incrementAndGet();
        hasPendingData = true;
    }

    /**
     * Track a failed ad load.
     */
    public void trackLoadFailure(RewardedPlacement placement) {
        sessionLoadFailures.incrementAndGet();
        AtomicInteger counter = placementLoadFailures.get(placement.placementId);
        if (counter != null) counter.incrementAndGet();
        hasPendingData = true;
    }

    // ═══════════ QUERYING ═══════════

    /**
     * Get session completion rate.
     */
    public float getSessionCompletionRate() {
        int imps = sessionImpressions.get();
        return imps > 0 ? (float) sessionCompletions.get() / imps : 0f;
    }

    /**
     * Get session impression count.
     */
    public int getSessionImpressions() {
        return sessionImpressions.get();
    }

    /**
     * Get per-placement completion rate.
     */
    public float getPlacementCompletionRate(RewardedPlacement placement) {
        AtomicInteger imps = placementImpressions.get(placement.placementId);
        AtomicInteger comps = placementCompletions.get(placement.placementId);
        if (imps == null || comps == null || imps.get() == 0) return 0f;
        return (float) comps.get() / imps.get();
    }

    /**
     * Get average load time for a placement.
     */
    public long getAverageLoadTimeMs(RewardedPlacement placement) {
        AtomicLong total = placementTotalLoadTimeMs.get(placement.placementId);
        AtomicInteger count = placementLoadSuccesses.get(placement.placementId);
        if (total == null || count == null || count.get() == 0) return 0;
        return total.get() / count.get();
    }

    /**
     * Get session duration in ms.
     */
    public long getSessionDurationMs() {
        long start = sessionStartTime.get();
        return start > 0 ? System.currentTimeMillis() - start : 0;
    }

    // ═══════════ FIREBASE SYNC ═══════════

    /**
     * Debounced flush — writes at most once per MIN_WRITE_INTERVAL_MS.
     */
    private void debouncedFlush() {
        long now = System.currentTimeMillis();
        if (now - lastWriteTime < MIN_WRITE_INTERVAL_MS) return;
        flushToFirebase();
    }

    /**
     * Flush all pending metrics to Firebase RTDB.
     * Call this on app background, session end, or periodically.
     */
    public void flushToFirebase() {
        if (!hasPendingData) return;

        String userId = getCurrentUserId();
        if (userId == null) return;

        String today = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
        int currentHour = Integer.parseInt(new SimpleDateFormat("HH", Locale.US).format(new Date()));

        DatabaseReference ref = FirebaseDatabase.getInstance()
                .getReference("ad_metrics").child(userId).child(today);

        Map<String, Object> updates = new HashMap<>();

        // Session-level metrics
        updates.put("totalImpressions", sessionImpressions.get());
        updates.put("totalCompletions", sessionCompletions.get());
        updates.put("totalLoadFailures", sessionLoadFailures.get());
        updates.put("sessionTimeMs", getSessionDurationMs());

        float completionRate = sessionImpressions.get() > 0
                ? (float) sessionCompletions.get() / sessionImpressions.get() : 0f;
        updates.put("completionRate", Math.round(completionRate * 1000) / 1000f);

        // Geo info
        try {
            GeoRewardOptimizer geo = GeoRewardOptimizer.getInstance(context);
            updates.put("geoTier", geo.getCountryTier().name());
            updates.put("country", geo.getDetectedCountry());
        } catch (Exception e) {
            Log.w(TAG, "Geo info not available", e);
        }

        // Per-placement metrics
        for (RewardedPlacement placement : RewardedPlacement.values()) {
            String id = placement.placementId;
            AtomicInteger imps = placementImpressions.get(id);
            AtomicInteger comps = placementCompletions.get(id);
            AtomicInteger fails = placementLoadFailures.get(id);
            AtomicLong loadTime = placementTotalLoadTimeMs.get(id);
            AtomicInteger loadSucc = placementLoadSuccesses.get(id);

            if (imps != null && imps.get() > 0) {
                Map<String, Object> placementData = new HashMap<>();
                placementData.put("impressions", imps.get());
                placementData.put("completions", comps != null ? comps.get() : 0);
                placementData.put("loadFailures", fails != null ? fails.get() : 0);

                if (loadSucc != null && loadSucc.get() > 0 && loadTime != null) {
                    placementData.put("avgLoadTimeMs", loadTime.get() / loadSucc.get());
                }

                updates.put("placements/" + id, placementData);
            }
        }

        // Hourly breakdown (for peak-hour analysis)
        updates.put("hourlyBreakdown/" + currentHour + "/impressions",
                sessionImpressions.get());
        updates.put("hourlyBreakdown/" + currentHour + "/completions",
                sessionCompletions.get());

        // Last updated timestamp
        updates.put("lastUpdated", com.google.firebase.database.ServerValue.TIMESTAMP);

        // Fire-and-forget write
        ref.updateChildren(updates)
                .addOnSuccessListener(aVoid -> {
                    lastWriteTime = System.currentTimeMillis();
                    hasPendingData = false;
                    Log.d(TAG, "Metrics flushed to Firebase");
                })
                .addOnFailureListener(e -> {
                    Log.w(TAG, "Failed to flush metrics to Firebase", e);
                    // Will retry on next flush
                });
    }

    /**
     * Reset session counters (call on new session start).
     */
    public void resetSession() {
        // Flush existing data first
        flushToFirebase();

        sessionImpressions.set(0);
        sessionCompletions.set(0);
        sessionLoadFailures.set(0);
        sessionStartTime.set(System.currentTimeMillis());

        for (RewardedPlacement placement : RewardedPlacement.values()) {
            String id = placement.placementId;
            AtomicInteger imps = placementImpressions.get(id);
            AtomicInteger comps = placementCompletions.get(id);
            AtomicInteger fails = placementLoadFailures.get(id);
            AtomicLong loadTime = placementTotalLoadTimeMs.get(id);
            AtomicInteger loadSucc = placementLoadSuccesses.get(id);
            if (imps != null) imps.set(0);
            if (comps != null) comps.set(0);
            if (fails != null) fails.set(0);
            if (loadTime != null) loadTime.set(0);
            if (loadSucc != null) loadSucc.set(0);
        }

        hasPendingData = false;
        Log.d(TAG, "Session metrics reset");
    }

    // ═══════════ HELPERS ═══════════

    private String getCurrentUserId() {
        try {
            return FirebaseAuth.getInstance().getCurrentUser() != null
                    ? FirebaseAuth.getInstance().getCurrentUser().getUid()
                    : null;
        } catch (Exception e) {
            return null;
        }
    }

    public static synchronized void resetInstance() {
        if (instance != null) {
            instance.flushToFirebase();
            instance = null;
        }
    }
}

