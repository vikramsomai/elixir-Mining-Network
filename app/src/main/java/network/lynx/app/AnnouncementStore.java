package network.lynx.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.text.TextUtils;

import androidx.annotation.Nullable;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Shared state for announcements: the "last seen" timestamp (drives the banner dot and the
 * unread badge), the combined unread count, and a safe external-link opener for CTAs.
 */
public final class AnnouncementStore {
    private AnnouncementStore() {}

    private static final Set<String> EXCLUDED_REWARD_UIDS = new HashSet<>(Arrays.asList(
            "wMVhHZsnrpbYBDeZxqploAe7lM52", // vikramsomai
            "SuxtiDUhYOhKXgNh4a7a2z08xE22", // Vikram Somai
            "qC73luDvxBOeRMrdBk0W3KamLZD3", // Vikram Somai
            "Mj3LhzIFd0coszO9Zf8E8NQhGXu1", // Vikram Somai
            "QRg3InURHJYhOFqcwmchtauidXS2", // Vikram Somai
            "zqFC6LUQaFNfnn62zH1ky59zQcG2", // Vikram Somai
            "dhu9DxCTTYOm9drkgS0uKRXCkI93", // VishalSomai
            "kG1MjTlP59eue0KW74RuIUHiJzw1", // mamta
            "FkrSST6X01MYf6h7jwPULR1a7ex2", // suzena_gurung
            "KYFKOnewVXPCLy5AIdbW20tVV4Q2", // Gurung Somai
            "o30ThzaDDyXNq7Pm1qylU84YFbh1"  // Gurung Somai
    ));

    private static final Set<String> EXCLUDED_REWARD_HANDLES = new HashSet<>(Arrays.asList(
            "vikramsomai",
            "vishalsomai",
            "mamta",
            "gurungsomai",
            "suzenagurung"
    ));

    private static final String PREFS = "announcements_prefs";
    private static final String KEY_LAST_SEEN = "announcements_last_seen";
    private static final String KEY_SQUAD_LAST_SEEN = "squad_leaderboard_last_seen";
    private static final long UNREAD_CACHE_TTL_MS = 2 * 60 * 1000L;
    private static long cachedUnreadAt = 0L;
    private static int cachedUnreadCount = 0;

    public static final String X_URL = AppConfig.TWITTER_URL;
    public static final String TELEGRAM_URL = AppConfig.TELEGRAM_URL;

    public interface CountCallback { void onCount(int unread); }

    public static long getLastSeen(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_LAST_SEEN, 0L);
    }

    public static void markAllSeen(Context ctx) {
        cachedUnreadAt = 0L;
        cachedUnreadCount = 0;
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putLong(KEY_LAST_SEEN, System.currentTimeMillis()).apply();
    }

    public static long getSquadLastSeen(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_SQUAD_LAST_SEEN, 0L);
    }

    public static void markSquadSeen(Context ctx) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putLong(KEY_SQUAD_LAST_SEEN, System.currentTimeMillis()).apply();
    }

    public static long toLong(Object v) {
        if (v instanceof Number) return ((Number) v).longValue();
        if (v != null) {
            try { return Long.parseLong(v.toString()); } catch (Exception ignored) {}
        }
        return 0L;
    }

    /**
     * Returns true when a user/entry is a family, admin, test, or flagged account that must
     * never appear in live public reward winner slots.
     */
    public static boolean isExcludedFromRewardWinners(@Nullable String uid,
                                                      @Nullable String username,
                                                      @Nullable DataSnapshot snap) {
        if (uid != null && EXCLUDED_REWARD_UIDS.contains(uid.trim())) {
            return true;
        }
        if (username != null) {
            String normalized = username.trim().toLowerCase(Locale.US).replaceAll("[\\s_]+", "");
            if (EXCLUDED_REWARD_HANDLES.contains(normalized)) {
                return true;
            }
        }
        if (snap != null) {
            if (Boolean.TRUE.equals(snap.child("excludeFromRewards").getValue(Boolean.class))
                    || Boolean.TRUE.equals(snap.child("isTestAccount").getValue(Boolean.class))
                    || Boolean.TRUE.equals(snap.child("flaggedExcluded").getValue(Boolean.class))
                    || Boolean.TRUE.equals(snap.child("multiAccountFlag").getValue(Boolean.class))
                    || Boolean.TRUE.equals(snap.child("isBanned").getValue(Boolean.class))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Separates live published RTDB items from disabled, draft, or debug-only test payloads.
     */
    public static boolean isLivePublishedSnapshot(@Nullable DataSnapshot snap, boolean isDebugBuild) {
        if (snap == null || !snap.exists()) return false;
        if (Boolean.FALSE.equals(snap.child("enabled").getValue(Boolean.class))) {
            return false;
        }
        boolean debugOnly = Boolean.TRUE.equals(snap.child("debugOnly").getValue(Boolean.class));
        if (debugOnly && !isDebugBuild) {
            return false;
        }
        Object statusObj = snap.child("status").getValue();
        if (statusObj != null) {
            String status = statusObj.toString().trim().toLowerCase(Locale.US);
            if (("draft".equals(status) || "test".equals(status)) && !isDebugBuild) {
                return false;
            }
            if ("disabled".equals(status) || "archived".equals(status)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Unread notifications (own /users/{uid}/notifications, read != true) plus announcements
     * published after the last visit to the Announcements page. Two bounded single reads.
     * The callback fires on the main thread; failures count as 0 for that half.
     */
    public static void countUnread(Context ctx, CountCallback cb) {
        long now = System.currentTimeMillis();
        if (cachedUnreadAt > 0L && (now - cachedUnreadAt) < UNREAD_CACHE_TTL_MS) {
            cb.onCount(cachedUnreadCount);
            return;
        }
        final Context app = ctx.getApplicationContext();
        final long lastSeen = getLastSeen(app);
        final int[] parts = {0, 0};
        final int[] pending = {2};
        Runnable done = () -> {
            if (--pending[0] == 0) {
                int total = parts[0] + parts[1];
                cachedUnreadCount = total;
                cachedUnreadAt = System.currentTimeMillis();
                cb.onCount(total);
            }
        };

        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) { cb.onCount(0); return; }

        NotificationStore.ref(user.getUid()).limitToLast(50)
                .addListenerForSingleValueEvent(new ValueEventListener() {
                    @Override public void onDataChange(DataSnapshot snap) {
                        int n = 0;
                        for (DataSnapshot c : snap.getChildren()) {
                            if (!Boolean.TRUE.equals(c.child("read").getValue(Boolean.class))) n++;
                        }
                        parts[0] = n;
                        done.run();
                    }
                    @Override public void onCancelled(DatabaseError e) { done.run(); }
                });

        // Only announcements newer than the last one seen: usually none, so this downloads
        // almost nothing (it used to fetch the newest 20 on every badge refresh).
        FirebaseDatabase.getInstance().getReference("announcements").child("feed")
                .orderByChild("publishedAt").startAt((double) (lastSeen + 1)).limitToLast(20)
                .get()
                .addOnSuccessListener(snap -> {
                    int n = 0;
                    for (DataSnapshot c : snap.getChildren()) {
                        if (isLivePublishedSnapshot(c, BuildConfig.DEBUG)
                                && toLong(c.child("publishedAt").getValue()) > lastSeen) {
                            n++;
                        }
                    }
                    parts[1] = n;
                    done.run();
                })
                .addOnFailureListener(e -> done.run());
    }

    /** Opens an http(s) link with ACTION_VIEW (X / Telegram apps handle their own links). */
    public static boolean openExternal(@Nullable Context ctx, @Nullable String url) {
        if (ctx == null || TextUtils.isEmpty(url)) return false;
        if (ctx instanceof Activity && (((Activity) ctx).isFinishing() || ((Activity) ctx).isDestroyed())) return false;
        Uri uri;
        try { uri = Uri.parse(url.trim()); } catch (Exception e) { return false; }
        String scheme = uri.getScheme();
        if (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme)) return false;
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, uri);
            if (!(ctx instanceof Activity)) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            return true;
        } catch (Exception e) {
            return ExternalLinkHelper.openUrlSafely(ctx, url);
        }
    }
}
