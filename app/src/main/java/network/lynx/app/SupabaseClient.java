package network.lynx.app;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.auth.GetTokenResult;

import org.json.JSONArray;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Lightweight Supabase PostgREST client for the Firebase Auth + Supabase hybrid architecture.
 *
 * - Authenticates with the current FirebaseUser ID token (so existing users keep their exact
 *   Firebase UID and never have to re-register or lose data).
 * - Uses only the public publishable key (never a secret/service_role key).
 * - Designed for safe read cutover with automatic fallback to Firebase RTDB on any error.
 */
public final class SupabaseClient {
    private static final String TAG = "SupabaseClient";
    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private SupabaseClient() {}

    public interface JsonArrayCallback {
        void onSuccess(@NonNull JSONArray rows);
        void onFallback(@Nullable String reason);
    }

    public static void queryTable(@NonNull String restPathAndQuery, @NonNull JsonArrayCallback callback) {
        if (!AppConfig.ENABLE_SUPABASE_READS) {
            callback.onFallback("Supabase reads disabled");
            return;
        }
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) {
            executeGet(restPathAndQuery, null, callback);
            return;
        }
        user.getIdToken(false)
                .addOnSuccessListener(result -> {
                    if (result != null && hasSupabaseRole(result)) {
                        executeGet(restPathAndQuery, result.getToken(), callback);
                        return;
                    }
                    // Accounts get role=authenticated server-side; a token minted before that
                    // lacks it and Supabase rejects it. One forced refresh picks the claim up.
                    user.getIdToken(true)
                            .addOnSuccessListener(fresh -> executeGet(restPathAndQuery,
                                    fresh != null && hasSupabaseRole(fresh) ? fresh.getToken() : null, callback))
                            .addOnFailureListener(e -> callback.onFallback("Token refresh failed"));
                })
                .addOnFailureListener(e -> callback.onFallback("Token unavailable"));
    }

    /**
     * Reads a table that holds the signed-in user's own rows (users, user_referrals). Row-level
     * security returns an empty list, not an error, when the token isn't accepted, so an empty
     * result here means "not served" and falls back to Firebase instead of showing no data.
     */
    public static void queryOwnRows(@NonNull String restPathAndQuery, @NonNull JsonArrayCallback callback) {
        queryTable(restPathAndQuery, new JsonArrayCallback() {
            @Override public void onSuccess(@NonNull JSONArray rows) {
                if (rows.length() == 0) callback.onFallback("No rows for this user");
                else callback.onSuccess(rows);
            }
            @Override public void onFallback(@Nullable String reason) {
                callback.onFallback(reason);
            }
        });
    }

    private static boolean hasSupabaseRole(@NonNull GetTokenResult result) {
        Object role = result.getClaims().get("role");
        return "authenticated".equals(role);
    }

    private static void executeGet(@NonNull String restPathAndQuery,
                                   @Nullable String bearerToken,
                                   @NonNull JsonArrayCallback callback) {
        EXECUTOR.execute(() -> {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(AppConfig.SUPABASE_URL + "/rest/v1/" + restPathAndQuery);
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(4000); // slow Supabase: fall back to Firebase quickly
                conn.setReadTimeout(4000);
                conn.setRequestProperty("apikey", AppConfig.SUPABASE_PUBLISHABLE_KEY);
                conn.setRequestProperty("Accept", "application/json");
                if (bearerToken != null && !bearerToken.isEmpty()) {
                    conn.setRequestProperty("Authorization", "Bearer " + bearerToken);
                }

                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) {
                    postFallback(callback, "HTTP " + code);
                    return;
                }

                InputStream is = conn.getInputStream();
                StringBuilder sb = new StringBuilder();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        sb.append(line);
                    }
                }
                JSONArray arr = new JSONArray(sb.toString());
                MAIN.post(() -> callback.onSuccess(arr));
            } catch (Exception e) {
                Log.w(TAG, "Supabase GET fallback (" + restPathAndQuery + "): " + e.getMessage());
                postFallback(callback, e.getMessage());
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }

    private static void postFallback(@NonNull JsonArrayCallback callback, @Nullable String reason) {
        MAIN.post(() -> callback.onFallback(reason));
    }
}
