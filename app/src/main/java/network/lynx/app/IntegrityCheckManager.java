package network.lynx.app;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.gms.tasks.Task;
import com.google.android.play.core.integrity.IntegrityManagerFactory;
import com.google.android.play.core.integrity.IntegrityTokenRequest;
import com.google.android.play.core.integrity.IntegrityTokenResponse;

/**
 * Scoped Play Integrity (Phase 4). Invoked ONLY before high-stakes mutations —
 * never on routine screen opens or leaderboard reads. The token is bound to a
 * server-issued nonce so the backend can verify it.
 *
 * Failures (e.g. transient Play Services network hiccups) are recorded to
 * Crashlytics and NEVER block a legitimate user; the caller decides whether to
 * proceed. {@link #shouldCheck(Stage)} is pure and unit-tested.
 */
public final class IntegrityCheckManager {

    private static final String TAG = "IntegrityCheckManager";

    public enum Stage {
        ACCOUNT_REGISTRATION,
        REFERRAL_REDEMPTION,
        HIGH_VALUE_REWARD,
        ROUTINE_SCREEN,
        LEADERBOARD_READ
    }

    public interface Callback {
        /** token is null when the check was skipped or failed (non-blocking). */
        void onToken(@Nullable String token, boolean verified);
    }

    private static volatile IntegrityCheckManager instance;
    private final Context context;

    private IntegrityCheckManager(Context context) {
        this.context = context.getApplicationContext();
    }

    public static IntegrityCheckManager getInstance(Context context) {
        if (instance == null) {
            synchronized (IntegrityCheckManager.class) {
                if (instance == null) instance = new IntegrityCheckManager(context);
            }
        }
        return instance;
    }

    /** Pure: only high-stakes stages require an integrity check. */
    public static boolean shouldCheck(Stage stage) {
        return stage == Stage.ACCOUNT_REGISTRATION
                || stage == Stage.REFERRAL_REDEMPTION
                || stage == Stage.HIGH_VALUE_REWARD;
    }

    /**
     * Request an integrity token bound to {@code serverNonce}. Non-blocking:
     * on any failure the callback receives {@code (null,false)} and the caller
     * should proceed (fail-open) so legitimate users are never blocked.
     */
    public void check(@NonNull final Stage stage, @NonNull final String serverNonce,
                      @NonNull final Callback callback) {
        if (!shouldCheck(stage) || serverNonce == null || serverNonce.isEmpty()) {
            callback.onToken(null, false);
            return;
        }
        if (!RemoteConfigManager.getInstance(context).isIntegrityEnabled()) {
            callback.onToken(null, false);
            return;
        }
        try {
            Task<IntegrityTokenResponse> task = IntegrityManagerFactory.create(context)
                    .requestIntegrityToken(IntegrityTokenRequest.builder()
                            .setNonce(serverNonce)
                            .build());
            task.addOnSuccessListener(resp -> callback.onToken(resp.token(), true))
                    .addOnFailureListener(e -> {
                        Log.w(TAG, "Integrity check failed (non-blocking): " + e.getMessage());
                        com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance()
                                .setCustomKey("operation", "integrity_check");
                        com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance()
                                .setCustomKey("integrity_stage", stage.name());
                        com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance().recordException(e);
                        callback.onToken(null, false);
                    });
        } catch (Exception e) {
            com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance().recordException(e);
            callback.onToken(null, false);
        }
    }
}