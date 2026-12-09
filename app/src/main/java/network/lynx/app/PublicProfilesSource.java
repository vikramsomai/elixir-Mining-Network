package network.lynx.app;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/**
 * Leaderboard reads of /publicProfiles: Supabase public_profiles first, the same Firebase query
 * on any failure. Both sources return {@link Row}s keyed by the RTDB field names (totalcoins,
 * seasonCoins, lastActive...) in the order RTDB's orderByChild().limitToLast() gives (ascending),
 * so the screens' parsing and ranking code behaves the same whichever source answered.
 */
public final class PublicProfilesSource {
    private static final String TAG = "PublicProfilesSource";

    private PublicProfilesSource() {}

    /** One /publicProfiles entry. */
    public static final class Row {
        public final String uid;
        private final Map<String, Object> values;

        Row(@NonNull String uid, @NonNull Map<String, Object> values) {
            this.uid = uid;
            this.values = values;
        }

        @Nullable public Object get(@NonNull String key) { return values.get(key); }

        @Nullable public String str(@NonNull String key) {
            Object v = values.get(key);
            return v != null ? v.toString() : null;
        }

        public double num(@NonNull String key) {
            Object v = values.get(key);
            if (v instanceof Number) return ((Number) v).doubleValue();
            if (v != null) {
                try { return Double.parseDouble(v.toString()); } catch (Exception ignored) {}
            }
            return 0.0;
        }

        public long lng(@NonNull String key) {
            Object v = values.get(key);
            if (v instanceof Number) return ((Number) v).longValue();
            if (v != null) {
                try { return Long.parseLong(v.toString()); } catch (Exception ignored) {}
            }
            return 0L;
        }

        public boolean bool(@NonNull String key) {
            return Boolean.TRUE.equals(values.get(key));
        }
    }

    public interface Callback {
        /** Rows in ascending order of the requested field (RTDB limitToLast order). */
        void onRows(@NonNull List<Row> rows, @NonNull String source);
        void onError(@NonNull String message);
    }

    /** RTDB field -> Supabase column for the fields screens order by. */
    private static String columnFor(@NonNull String rtdbField) {
        switch (rtdbField) {
            case "totalcoins": return "total_coins";
            case "seasonCoins": return "season_coins";
            case "seasonLyx": return "season_lyx";
            case "verifiedReferrals": return "verified_referrals";
            default: return null;
        }
    }

    /** Top {@code limit} profiles by {@code rtdbField}, like orderByChild(field).limitToLast(limit). */
    public static void top(@NonNull String rtdbField, int limit, @NonNull Callback callback) {
        String column = columnFor(rtdbField);
        if (column == null) {
            fromFirebase(rtdbField, limit, callback, "unsupported field");
            return;
        }
        SupabaseClient.queryTable(
                "public_profiles?select=*&order=" + column + ".desc&limit=" + limit,
                new SupabaseClient.JsonArrayCallback() {
                    @Override
                    public void onSuccess(@NonNull JSONArray rows) {
                        List<Row> out = new ArrayList<>(rows.length());
                        for (int i = 0; i < rows.length(); i++) {
                            JSONObject r = rows.optJSONObject(i);
                            Row row = r != null ? fromSupabaseRow(r) : null;
                            if (row != null) out.add(row);
                        }
                        // Signed-in users always see rows; none means the token wasn't accepted.
                        if (out.isEmpty()) {
                            fromFirebase(rtdbField, limit, callback, "no rows");
                            return;
                        }
                        Collections.reverse(out); // desc -> ascending, as RTDB returns it
                        Log.i(TAG, "publicProfiles by " + rtdbField + " served by Supabase (" + out.size() + ")");
                        callback.onRows(out, "supabase");
                    }

                    @Override
                    public void onFallback(@Nullable String reason) {
                        fromFirebase(rtdbField, limit, callback, reason);
                    }
                });
    }

    private static void fromFirebase(String rtdbField, int limit, Callback callback, @Nullable String reason) {
        Log.i(TAG, "publicProfiles by " + rtdbField + " served by Firebase (Supabase: " + reason + ")");
        FirebaseDatabase.getInstance().getReference("publicProfiles")
                .orderByChild(rtdbField).limitToLast(limit)
                .addListenerForSingleValueEvent(new ValueEventListener() {
                    @Override
                    public void onDataChange(@NonNull DataSnapshot snap) {
                        callback.onRows(fromSnapshot(snap), "firebase");
                    }

                    @Override
                    public void onCancelled(@NonNull DatabaseError error) {
                        callback.onError(error.getMessage());
                    }
                });
    }

    /** Children of a /publicProfiles query as Rows, in snapshot order. */
    @NonNull
    public static List<Row> fromSnapshot(@NonNull DataSnapshot snap) {
        List<Row> out = new ArrayList<>();
        for (DataSnapshot c : snap.getChildren()) {
            String uid = c.getKey();
            Object v = c.getValue();
            if (uid == null || !(v instanceof Map)) continue;
            Map<String, Object> values = new HashMap<>();
            for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) {
                values.put(String.valueOf(e.getKey()), e.getValue());
            }
            out.add(new Row(uid, values));
        }
        return out;
    }

    /** Maps a public_profiles row back to the RTDB field names (same shape as publicProfileOf). */
    @Nullable
    static Row fromSupabaseRow(@NonNull JSONObject r) {
        String uid = r.optString("firebase_uid", null);
        if (uid == null || uid.isEmpty()) return null;
        Map<String, Object> m = new HashMap<>();
        putStr(m, "username", r, "username");
        putStr(m, "displayName", r, "display_name");
        putStr(m, "profilePicUrl", r, "profile_pic_url");
        m.put("totalcoins", r.optDouble("total_coins", 0));
        m.put("seasonCoins", r.optDouble("season_coins", 0));
        m.put("seasonLyx", r.optDouble("season_lyx", 0));
        m.put("legacyCoinsSnapshot", r.optDouble("legacy_coins_snapshot", 0));
        m.put("isOgFounder", r.optBoolean("is_og_founder", false));
        m.put("isOgLegend", r.optBoolean("is_og_legend", false));
        m.put("v2Migrated", r.optBoolean("v2_migrated", false));
        m.put("emailVerified", r.optBoolean("email_verified", false));
        // RTDB omits these when zero/unknown; keep that, since screens test for their presence.
        int refs = r.optInt("verified_referrals", 0);
        if (refs > 0) m.put("verifiedReferrals", (long) refs);
        long lastActive = isoToMillis(r.isNull("last_active_at") ? null : r.optString("last_active_at", null));
        if (lastActive > 0) m.put("lastActive", lastActive);
        return new Row(uid, m);
    }

    private static void putStr(Map<String, Object> m, String key, JSONObject r, String col) {
        if (!r.isNull(col)) {
            String v = r.optString(col, null);
            if (v != null) m.put(key, v);
        }
    }

    /** "2026-12-09T15:52:40.884+00:00" (Postgres timestamptz, always UTC here) -> epoch ms. Works on API 24. */
    static long isoToMillis(@Nullable String iso) {
        if (iso == null || iso.length() < 19) return 0L;
        try {
            SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US);
            f.setTimeZone(TimeZone.getTimeZone("UTC"));
            long ms = f.parse(iso.substring(0, 19).replace(' ', 'T')).getTime();
            if (iso.length() > 20 && iso.charAt(19) == '.') {
                int end = 20;
                while (end < iso.length() && Character.isDigit(iso.charAt(end))) end++;
                String frac = (iso.substring(20, end) + "000").substring(0, 3);
                ms += Long.parseLong(frac);
            }
            return ms;
        } catch (Exception e) {
            return 0L;
        }
    }
}
