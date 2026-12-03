package network.lynx.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.util.Log;

import androidx.appcompat.app.AppCompatDelegate;

/**
 * ThemeManager — Central manager for App Theme & Dark Mode.
 *
 * Supports 3 user selectable modes:
 * - MODE_SYSTEM (Follow Android OS Theme - Default)
 * - MODE_LIGHT  (Always Light Mode)
 * - MODE_DARK   (Always Dark Mode)
 *
 * Persists user preference across app sessions and applies dynamically.
 * Features OEM/Xiaomi MIUI/HyperOS compatibility by explicitly resolving
 * system night mode flags.
 */
public final class ThemeManager {
    private static final String TAG = "ThemeManager";
    private static final String PREF_NAME = "lynx_theme_prefs";
    private static final String KEY_THEME_MODE = "app_theme_mode";

    public static final int MODE_SYSTEM = AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM;
    public static final int MODE_LIGHT = AppCompatDelegate.MODE_NIGHT_NO;
    public static final int MODE_DARK = AppCompatDelegate.MODE_NIGHT_YES;

    private ThemeManager() {}

    /**
     * Initializes and applies the saved theme. Call in Application.onCreate()
     * before any activity inflates.
     */
    public static void initTheme(Context context) {
        if (context == null) return;
        int mode = getThemeMode(context);
        int targetMode;
        if (mode == MODE_DARK) {
            targetMode = AppCompatDelegate.MODE_NIGHT_YES;
        } else if (mode == MODE_LIGHT) {
            targetMode = AppCompatDelegate.MODE_NIGHT_NO;
        } else {
            // MODE_SYSTEM: explicitly inspect system UI mode for Xiaomi/MIUI compatibility
            int nightModeFlags = context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
            targetMode = (nightModeFlags == Configuration.UI_MODE_NIGHT_YES)
                    ? AppCompatDelegate.MODE_NIGHT_YES
                    : AppCompatDelegate.MODE_NIGHT_NO;
        }
        AppCompatDelegate.setDefaultNightMode(targetMode);
        Log.d(TAG, "Initialized app theme mode: " + mode + " -> targetMode: " + targetMode);
    }

    /**
     * Returns the currently saved theme mode.
     */
    public static int getThemeMode(Context context) {
        if (context == null) return MODE_SYSTEM;
        SharedPreferences prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        return prefs.getInt(KEY_THEME_MODE, MODE_SYSTEM);
    }

    /**
     * Updates and immediately applies the theme mode.
     */
    public static void setThemeMode(Context context, int mode) {
        if (context == null) return;
        SharedPreferences prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        prefs.edit().putInt(KEY_THEME_MODE, mode).apply();
        initTheme(context);
        Log.d(TAG, "App theme changed to: " + mode);
    }

    /**
     * Returns a user-friendly label for the current theme setting.
     */
    public static String getThemeLabel(Context context) {
        int mode = getThemeMode(context);
        switch (mode) {
            case MODE_LIGHT:
                return "Light mode";
            case MODE_DARK:
                return "Dark mode";
            case MODE_SYSTEM:
            default:
                return "System default";
        }
    }

    /**
     * Checks if dark mode is currently active (either forced or system dark).
     */
    public static boolean isDarkMode(Context context) {
        if (context == null) return false;
        int mode = getThemeMode(context);
        if (mode == MODE_DARK) return true;
        if (mode == MODE_LIGHT) return false;
        int nightModeFlags = context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return nightModeFlags == Configuration.UI_MODE_NIGHT_YES;
    }
}
