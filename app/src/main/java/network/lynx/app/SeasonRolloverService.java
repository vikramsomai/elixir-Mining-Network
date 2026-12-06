package network.lynx.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.annotation.NonNull;

import com.google.firebase.auth.FirebaseAuth;

import java.util.Map;

/**
 * Season rollover, once per launch. The server (cloud-functions/economy.js rolloverSeason)
 * computes the season from its own clock, archives the old season's coins into
 * season_history and resets seasonCoins - totalcoins is never touched.
 */
public class SeasonRolloverService {
    private static final String TAG = "SeasonRolloverService";

    private static final String PREFS_NAME = "SeasonRolloverService";
    private static final String KEY_LAUNCH_EXECUTED = "launch_executed";

    private final SharedPreferences prefs;
    // Process-lifetime "ran this launch" flag.
    private static volatile boolean sRanThisProcess = false;

    public interface SeasonRolloverListener {
        void onRolloverComplete(int activeSeason, double seasonCoins, boolean rolledOver);
    }

    public SeasonRolloverService(Context context) {
        this.prefs = context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static synchronized SeasonRolloverService getInstance(Context context) {
        return new SeasonRolloverService(context);
    }

    public void checkAndRollover(@NonNull final SeasonRolloverListener cb) {
        if (sRanThisProcess || FirebaseAuth.getInstance().getCurrentUser() == null) {
            cb.onRolloverComplete(-1, 0, false);
            return;
        }
        sRanThisProcess = true;
        prefs.edit().putBoolean(KEY_LAUNCH_EXECUTED, true).apply();
        EconomyApi.call("rolloverSeason", new EconomyApi.Callback() {
            @Override
            public void onSuccess(@NonNull Map<String, Object> r) {
                cb.onRolloverComplete((int) EconomyApi.l(r, "activeSeason"),
                        EconomyApi.d(r, "seasonCoins"), EconomyApi.b(r, "rolledOver"));
            }

            @Override
            public void onError(@NonNull String message) {
                Log.w(TAG, "rolloverSeason failed: " + message);
                sRanThisProcess = false; // retry on a later call
                cb.onRolloverComplete(-1, 0, false);
            }
        });
    }

    public void resetLaunchFlag() {
        sRanThisProcess = false;
        prefs.edit().putBoolean(KEY_LAUNCH_EXECUTED, false).apply();
    }
}
