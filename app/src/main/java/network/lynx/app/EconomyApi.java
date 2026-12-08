package network.lynx.app;

import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.firebase.functions.FirebaseFunctions;
import com.google.firebase.functions.FirebaseFunctionsException;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * The app's only way to change LYX balances and reward state. Every call runs a Cloud
 * Function (cloud-functions/economy.js) that decides amounts, limits and cooldowns from
 * server data; database.rules.json blocks the app from writing those fields directly.
 * Callbacks are always delivered on the main thread.
 */
public final class EconomyApi {

    public interface Callback {
        void onSuccess(@NonNull Map<String, Object> result);

        void onError(@NonNull String message);
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private EconomyApi() {}

    public static void call(@NonNull String function, @Nullable Map<String, Object> data,
                            @NonNull Callback cb) {
        Map<String, Object> payload = data != null ? new HashMap<>(data) : new HashMap<>();
        AdRewardVerifier.attach(function, payload);
        FirebaseFunctions.getInstance().getHttpsCallable(function)
                .call(payload)
                .addOnSuccessListener(res -> {
                    Object raw = res.getData();
                    @SuppressWarnings("unchecked")
                    Map<String, Object> map = raw instanceof Map
                            ? (Map<String, Object>) raw : Collections.emptyMap();
                    if ("REJECTED".equals(map.get("status"))) AdRewardVerifier.restore(payload);
                    try {
                        UserRepository.getInstance().setLastActiveAt(System.currentTimeMillis());
                    } catch (Exception ignored) {}
                    MAIN.post(() -> cb.onSuccess(map));
                })
                .addOnFailureListener(e -> {
                    AdRewardVerifier.restore(payload);
                    String msg = "Couldn't reach the server - please try again.";
                    if (e instanceof FirebaseFunctionsException && e.getMessage() != null) {
                        FirebaseFunctionsException.Code code = ((FirebaseFunctionsException) e).getCode();
                        if (code != FirebaseFunctionsException.Code.INTERNAL
                                && code != FirebaseFunctionsException.Code.UNAVAILABLE) {
                            msg = e.getMessage();
                        }
                    }
                    final String m = msg;
                    MAIN.post(() -> cb.onError(m));
                });
    }

    public static void call(@NonNull String function, @NonNull Callback cb) {
        call(function, null, cb);
    }

    /** Fire-and-forget call (bookkeeping like active days); errors are ignored. */
    public static void fire(@NonNull String function) {
        call(function, null, new Callback() {
            @Override public void onSuccess(@NonNull Map<String, Object> result) {}
            @Override public void onError(@NonNull String message) {}
        });
    }

    public static double d(@Nullable Map<String, Object> m, @NonNull String key) {
        Object v = m != null ? m.get(key) : null;
        return v instanceof Number ? ((Number) v).doubleValue() : 0.0;
    }

    public static long l(@Nullable Map<String, Object> m, @NonNull String key) {
        Object v = m != null ? m.get(key) : null;
        return v instanceof Number ? ((Number) v).longValue() : 0L;
    }

    public static boolean b(@Nullable Map<String, Object> m, @NonNull String key) {
        Object v = m != null ? m.get(key) : null;
        return v instanceof Boolean && (Boolean) v;
    }

    @Nullable
    public static String s(@Nullable Map<String, Object> m, @NonNull String key) {
        Object v = m != null ? m.get(key) : null;
        return v != null ? String.valueOf(v) : null;
    }
}
