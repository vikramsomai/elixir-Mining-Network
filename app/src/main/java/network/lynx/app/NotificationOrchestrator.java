package network.lynx.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.annotation.NonNull;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Single decision layer (Phase 2) that unifies the previously overlapping
 * notification senders (NotificationHelper, SmartNotificationService,
 * SmartReminderScheduler, FCM receiver) behind a strict frequency cap and
 * dedupe, to prevent spam uninstalls.
 *
 * Policy: at most {@link #MAX_PER_24H} notifications per rolling 24h window,
 * and no duplicate {@code dedupeId} within the same window.
 *
 * The cap/dedupe math is pure and unit-tested in NotificationOrchestratorTest.
 */
public final class NotificationOrchestrator {

    private static final String TAG = "NotificationOrchestrator";
    public static final int MAX_PER_24H = 2;
    private static final long DAY_MS = 24L * 60L * 60L * 1000L;
    private static final String PREFS = "notif_orchestrator";
    private static final String KEY_TIMES = "notif_times";
    // Entries are "dedupeId|shownAtMillis" so ids expire with the 24h window. The previous
    // "notif_ids" key stored bare ids that were never pruned, which permanently suppressed any
    // notification whose dedupeId repeats (e.g. FCM messages without a notificationId fall back
    // to their constant type string) after the first time it was shown. Using a new key also
    // discards those stale permanent ids for existing installs.
    private static final String KEY_IDS = "notif_id_entries";

    private static volatile NotificationOrchestrator instance;
    private final SharedPreferences prefs;

    private NotificationOrchestrator(Context context) {
        this.prefs = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static NotificationOrchestrator getInstance(Context context) {
        if (instance == null) {
            synchronized (NotificationOrchestrator.class) {
                if (instance == null) instance = new NotificationOrchestrator(context);
            }
        }
        return instance;
    }

    // ---- pure logic (unit-tested) ----

    /** True if fewer than {@link #MAX_PER_24H} timestamps fall within the last 24h of {@code now}. */
    public static boolean withinCap(List<Long> recentTimes, long now) {
        if (recentTimes == null) return true;
        int count = 0;
        long cutoff = now - DAY_MS;
        for (long t : recentTimes) {
            if (t > cutoff && t <= now) count++;
        }
        return count < MAX_PER_24H;
    }

    /** True if {@code dedupeId} is already present in {@code recentIds}. */
    public static boolean isDuplicate(Set<String> recentIds, String dedupeId) {
        return recentIds != null && dedupeId != null && recentIds.contains(dedupeId);
    }

    // ---- stateful gate ----

    /**
     * Returns true if a notification with {@code dedupeId} may be shown now,
     * and records it against the cap if so. {@code show} runs only when allowed.
     */
    public boolean notifyOnce(@NonNull String dedupeId, @NonNull Runnable show) {
        if (!tryNotify(dedupeId)) return false;
        show.run();
        return true;
    }

    /**
     * Check-and-record without running a show action. Returns true (and records)
     * when the cap + dedupe allow this notification id.
     */
    public boolean tryNotify(@NonNull String dedupeId) {
        long now = System.currentTimeMillis();
        List<Long> times = readTimes();
        Set<String> ids = readIds(now);
        if (!withinCap(times, now) || isDuplicate(ids, dedupeId.replace(",", "_"))) {
            Log.d(TAG, "Notification suppressed: " + dedupeId);
            return false;
        }
        recordShown(dedupeId, now);
        return true;
    }

    private void recordShown(String dedupeId, long now) {
        long cutoff = now - DAY_MS;
        List<Long> keptTimes = new ArrayList<>();
        for (long t : readTimes()) if (t > cutoff && t <= now) keptTimes.add(t);
        keptTimes.add(now);
        Set<String> keptEntries = new HashSet<>();
        for (String entry : readIdEntries()) {
            long ts = entryTime(entry);
            if (ts > cutoff && ts <= now && !dedupeId.equals(entryId(entry))) keptEntries.add(entry);
        }
        keptEntries.add(dedupeId.replace(",", "_") + "|" + now);
        prefs.edit().putString(KEY_TIMES, join(keptTimes)).putString(KEY_IDS, joinSet(keptEntries)).apply();
    }

    private List<Long> readTimes() {
        List<Long> out = new ArrayList<>();
        String raw = prefs.getString(KEY_TIMES, "");
        if (raw == null || raw.isEmpty()) return out;
        for (String s : raw.split(",")) {
            try { out.add(Long.parseLong(s)); } catch (NumberFormatException ignored) {}
        }
        return out;
    }

    private Set<String> readIdEntries() {
        Set<String> out = new HashSet<>();
        String raw = prefs.getString(KEY_IDS, "");
        if (raw == null || raw.isEmpty()) return out;
        for (String s : raw.split(",")) if (!s.isEmpty()) out.add(s);
        return out;
    }

    /** Ids shown within the last 24h of {@code now}; older entries are ignored. */
    private Set<String> readIds(long now) {
        long cutoff = now - DAY_MS;
        Set<String> out = new HashSet<>();
        for (String entry : readIdEntries()) {
            long ts = entryTime(entry);
            if (ts > cutoff && ts <= now) out.add(entryId(entry));
        }
        return out;
    }

    private static String entryId(String entry) {
        int sep = entry.lastIndexOf('|');
        return sep < 0 ? entry : entry.substring(0, sep);
    }

    private static long entryTime(String entry) {
        int sep = entry.lastIndexOf('|');
        if (sep < 0) return 0L;
        try { return Long.parseLong(entry.substring(sep + 1)); } catch (NumberFormatException e) { return 0L; }
    }

    private static String join(List<Long> list) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(list.get(i));
        }
        return sb.toString();
    }

    private static String joinSet(Set<String> set) {
        StringBuilder sb = new StringBuilder();
        boolean first = true;
        for (String s : set) {
            if (!first) sb.append(',');
            sb.append(s);
            first = false;
        }
        return sb.toString();
    }
}