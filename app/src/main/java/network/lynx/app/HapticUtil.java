package network.lynx.app;

import android.content.Context;
import android.os.Build;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.view.HapticFeedbackConstants;
import android.view.View;

/**
 * HapticUtil — High quality tactile micro-interactions for crypto actions.
 */
public class HapticUtil {

    /**
     * Light key click for buttons, tabs, and filter chips
     */
    public static void lightClick(View view) {
        vibrateKeyClick(view);
    }

    public static void mediumClick(View view) {
        if (view != null) {
            vibrateSuccess(view.getContext(), view);
        }
    }

    public static void vibrateKeyClick(View view) {
        if (view != null) {
            try {
                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            } catch (Exception ignored) {}
        }
    }

    /**
     * Stronger confirmation for claims, toggles, and start actions
     */
    public static void vibrateSuccess(Context context, View view) {
        if (view != null) {
            try {
                // CONFIRM exists from API 30; older devices ignore it, so use a key tap there.
                view.performHapticFeedback(android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R
                        ? HapticFeedbackConstants.CONFIRM : HapticFeedbackConstants.VIRTUAL_KEY);
            } catch (Exception ignored) {}
        }
        vibrateInternal(context, 35, 180);
    }

    /**
     * Celebratory vibration pattern for reward claims, streak milestones, and jackpots
     */
    public static void vibrateCelebration(Context context) {
        if (context == null) return;
        try {
            Vibrator vibrator = getVibrator(context);
            if (vibrator != null && vibrator.hasVibrator()) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    long[] timings = new long[]{0, 50, 70, 70, 50, 100};
                    int[] amplitudes = new int[]{0, 160, 0, 220, 0, 255};
                    vibrator.vibrate(VibrationEffect.createWaveform(timings, amplitudes, -1));
                } else {
                    vibrator.vibrate(new long[]{0, 60, 60, 100}, -1);
                }
            }
        } catch (Exception ignored) {}
    }

    private static void vibrateInternal(Context context, long durationMs, int amplitude) {
        if (context == null) return;
        try {
            Vibrator vibrator = getVibrator(context);
            if (vibrator != null && vibrator.hasVibrator()) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator.vibrate(VibrationEffect.createOneShot(durationMs, Math.min(amplitude, 255)));
                } else {
                    vibrator.vibrate(durationMs);
                }
            }
        } catch (Exception ignored) {}
    }

    private static Vibrator getVibrator(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            VibratorManager vm = (VibratorManager) context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
            return vm != null ? vm.getDefaultVibrator() : null;
        } else {
            return (Vibrator) context.getSystemService(Context.VIBRATOR_SERVICE);
        }
    }
}
