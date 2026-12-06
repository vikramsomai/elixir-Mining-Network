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

/**
 * Shared state for announcements: the "last seen" timestamp (drives the banner dot and the
 * unread badge), the combined unread count, and a safe external-link opener for CTAs.
 */
public final class AnnouncementStore {
    private AnnouncementStore() {}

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

        FirebaseDatabase.getInstance().getReference("users").child(user.getUid())
                .child("notifications").limitToLast(50)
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

        FirebaseDatabase.getInstance().getReference("announcements").child("feed")
                .orderByChild("publishedAt").limitToLast(20)
                .addListenerForSingleValueEvent(new ValueEventListener() {
                    @Override public void onDataChange(DataSnapshot snap) {
                        int n = 0;
                        for (DataSnapshot c : snap.getChildren()) {
                            if (toLong(c.child("publishedAt").getValue()) > lastSeen) n++;
                        }
                        parts[1] = n;
                        done.run();
                    }
                    @Override public void onCancelled(DatabaseError e) { done.run(); }
                });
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
