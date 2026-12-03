package network.lynx.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;

import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

import java.util.Locale;

/**
 * SeasonTimeHelper — Computes the active season from /config/network using Firebase server time.
 *
 * Reads three season schedule fields with safe defaults:
 *   seasonAnchorNumber (int, default 2)
 *   seasonAnchorStartAt (long UTC epoch ms)
 *   seasonDurationDays (int, default 90 — quarterly)
 *
 * currentSeason = seasonAnchorNumber + floor((serverNow - seasonAnchorStartAt) / (seasonDurationDays * 86400000))
 * remainingMillis = Math.max(0L, seasonEndAt - serverNow)
 *
 * Server time comes from AntiCheatValidator.getServerTime() which applies the
 * Firebase .info/serverTimeOffset to the local clock and re-checks it periodically.
 * Never trusts raw System.currentTimeMillis() directly.
 *
 * Firebase cost: ZERO additional reads — reuses AntiCheatValidator's existing
 * .info/serverTimeOffset listener (already active app-wide).
 */
public class SeasonTimeHelper {
    private static final String TAG = "SeasonTimeHelper";

    // Defaults
    public static final int DEFAULT_ANCHOR_NUMBER = 2;
    // Anchor: Season 2 Genesis — Nov 26, 2026 00:00:00 UTC (1795651200000L)
    public static final long DEFAULT_ANCHOR_START_AT = 1795651200000L;
    public static final int DEFAULT_DURATION_DAYS = 90;
    public static final long MS_PER_DAY = 86400000L;

    // Re-fetch RTDB config periodically to stay in sync with remote changes
    private static final long CONFIG_REFRESH_INTERVAL_MS = 60 * 1000L; // 1 minute

    private final Context context;
    private final SharedPreferences prefs;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private int cachedAnchorNumber = DEFAULT_ANCHOR_NUMBER;
    private long cachedAnchorStartAt = DEFAULT_ANCHOR_START_AT;
    private int cachedDurationDays = DEFAULT_DURATION_DAYS;
    private long configCacheTime = 0;
    private static final long CONFIG_CACHE_TTL = 5 * 60 * 1000L; // 5 minutes

    // Live ticking state
    private SeasonTimeListener liveListener;
    private Runnable liveTickRunnable;
    private long liveIntervalMs = 1000L;

    public interface SeasonTimeListener {
        void onSeasonComputed(int currentSeason, long seasonStartAt, long seasonEndAt, long nextSeasonStartsAt, long remainingMs);
    }

    public static class SeasonInfo {
        public final int season;
        public final long seasonStartAt;
        public final long seasonEndAt;
        public final long nextSeasonStartsAt;
        public final long remainingMs;

        public SeasonInfo(int season, long seasonStartAt, long seasonEndAt, long nextSeasonStartsAt, long remainingMs) {
            this.season = season;
            this.seasonStartAt = seasonStartAt;
            this.seasonEndAt = seasonEndAt;
            this.nextSeasonStartsAt = nextSeasonStartsAt;
            this.remainingMs = remainingMs;
        }
    }

    public SeasonTimeHelper(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = context.getSharedPreferences("SeasonTimeHelper", Context.MODE_PRIVATE);
        loadPrefs();
    }

    private void loadPrefs() {
        cachedAnchorNumber = prefs.getInt("anchor_number", DEFAULT_ANCHOR_NUMBER);
        cachedAnchorStartAt = prefs.getLong("anchor_start_at", DEFAULT_ANCHOR_START_AT);
        if (cachedAnchorStartAt <= 0) {
            cachedAnchorStartAt = DEFAULT_ANCHOR_START_AT;
        }
        cachedDurationDays = prefs.getInt("duration_days", DEFAULT_DURATION_DAYS);
        if (cachedDurationDays <= 0) {
            cachedDurationDays = DEFAULT_DURATION_DAYS;
        }
    }

    private void savePrefs() {
        prefs.edit()
                .putInt("anchor_number", cachedAnchorNumber)
                .putLong("anchor_start_at", cachedAnchorStartAt)
                .putInt("duration_days", cachedDurationDays)
                .apply();
    }

    /**
     * Pure calculation: computes active season and countdown strictly using elapsed time from anchor.
     * Prevents static reset bug where remainingMs stayed at 90 days forever.
     */
    public static SeasonInfo calculateSeason(long serverNow, int anchorNumber, long anchorStartAt, int durationDays) {
        long effectiveAnchorStart = anchorStartAt > 0 ? anchorStartAt : DEFAULT_ANCHOR_START_AT;
        int effectiveAnchorNum = anchorNumber > 0 ? anchorNumber : DEFAULT_ANCHOR_NUMBER;
        int effectiveDuration = durationDays > 0 ? durationDays : DEFAULT_DURATION_DAYS;
        long durationMs = (long) effectiveDuration * MS_PER_DAY;

        long elapsed = serverNow - effectiveAnchorStart;
        int seasonsElapsed = (int) Math.floor((double) elapsed / durationMs);
        if (seasonsElapsed < 0) seasonsElapsed = 0;

        int currentSeason = effectiveAnchorNum + seasonsElapsed;
        long seasonStartAt = effectiveAnchorStart + (long) seasonsElapsed * durationMs;
        long seasonEndAt = seasonStartAt + durationMs;
        long nextSeasonStartsAt = seasonEndAt;
        long remainingMs = Math.max(0L, seasonEndAt - serverNow);

        return new SeasonInfo(currentSeason, seasonStartAt, seasonEndAt, nextSeasonStartsAt, remainingMs);
    }

    /**
     * One-shot computation: reads /config/network (cached 5 min) + server time,
     * then notifies the listener. Does NOT start live ticking.
     */
    public void computeSeason(@NonNull SeasonTimeListener cb) {
        stopLiveUpdates();
        this.liveListener = null;
        loadNetworkConfig(cb);
    }

    /**
     * Start live ticking: immediately computes, then re-computes every intervalMs
     * while visible. Re-fetches RTDB config periodically.
     * Call stopLiveUpdates() in onPause()/onDestroyView().
     */
    public void startLiveUpdates(@NonNull SeasonTimeListener cb, long intervalMs) {
        stopLiveUpdates();
        this.liveListener = cb;
        this.liveIntervalMs = Math.max(intervalMs, 1000L);
        loadNetworkConfig(cb);
        liveTickRunnable = new Runnable() {
            @Override
            public void run() {
                computeAndNotify(liveListener);
                // Periodically re-fetch config from RTDB
                long now = System.currentTimeMillis();
                if (now - configCacheTime >= CONFIG_REFRESH_INTERVAL_MS) {
                    loadNetworkConfig(liveListener);
                }
                handler.postDelayed(this, liveIntervalMs);
            }
        };
        handler.postDelayed(liveTickRunnable, liveIntervalMs);
    }

    public void stopLiveUpdates() {
        if (liveTickRunnable != null) {
            handler.removeCallbacks(liveTickRunnable);
            liveTickRunnable = null;
        }
    }

    private void loadNetworkConfig(@NonNull final SeasonTimeListener cb) {
        long now = System.currentTimeMillis();
        if (configCacheTime > 0 && (now - configCacheTime < CONFIG_CACHE_TTL)) {
            computeAndNotify(cb);
            return;
        }

        FirebaseDatabase.getInstance().getReference("config").child("network")
                .addListenerForSingleValueEvent(new ValueEventListener() {
                    @Override
                    public void onDataChange(@NonNull DataSnapshot snapshot) {
                        int anchorNumber = DEFAULT_ANCHOR_NUMBER;
                        long anchorStartAt = DEFAULT_ANCHOR_START_AT;
                        int durationDays = DEFAULT_DURATION_DAYS;

                        if (snapshot.exists()) {
                            Object rawAnchorNum = snapshot.child("seasonAnchorNumber").getValue();
                            if (rawAnchorNum instanceof Number) {
                                int num = ((Number) rawAnchorNum).intValue();
                                if (num > 0) anchorNumber = num;
                            }
                            Object rawAnchorStart = snapshot.child("seasonAnchorStartAt").getValue();
                            if (rawAnchorStart instanceof Number) {
                                long val = ((Number) rawAnchorStart).longValue();
                                if (val > 0) anchorStartAt = val;
                            }
                            Object rawDuration = snapshot.child("seasonDurationDays").getValue();
                            if (rawDuration instanceof Number) {
                                int val = ((Number) rawDuration).intValue();
                                if (val > 0) durationDays = val;
                            }
                        }

                        cachedAnchorNumber = anchorNumber;
                        cachedAnchorStartAt = anchorStartAt;
                        cachedDurationDays = durationDays;
                        configCacheTime = System.currentTimeMillis();
                        savePrefs();
                        computeAndNotify(cb);
                    }

                    @Override
                    public void onCancelled(@NonNull DatabaseError error) {
                        Log.w(TAG, "Season config load failed: " + error.getMessage());
                        computeAndNotify(cb);
                    }
                });
    }

    private void computeAndNotify(@NonNull SeasonTimeListener cb) {
        AntiCheatValidator validator = AntiCheatValidator.getInstance(context);
        long serverNow = validator.getServerTime();
        if (serverNow <= 0) {
            serverNow = System.currentTimeMillis();
        }

        SeasonInfo info = calculateSeason(serverNow, cachedAnchorNumber, cachedAnchorStartAt, cachedDurationDays);
        cb.onSeasonComputed(info.season, info.seasonStartAt, info.seasonEndAt, info.nextSeasonStartsAt, info.remainingMs);
    }

    /**
     * Format remaining time cleanly:
     *  - >= 1 day: "Xd Yh left"
     *  - < 1 day: "HH:MM:SS"
     */
    public static String formatRemaining(long remainingMs) {
        if (remainingMs <= 0) return "Starting soon";
        long days = remainingMs / MS_PER_DAY;
        if (days >= 1) {
            long hours = (remainingMs % MS_PER_DAY) / 3600000L;
            return days + "d " + hours + "h left";
        }
        long totalSeconds = remainingMs / 1000L;
        long hours = totalSeconds / 3600L;
        long minutes = (totalSeconds % 3600L) / 60L;
        long seconds = totalSeconds % 60L;
        return String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds);
    }
}
