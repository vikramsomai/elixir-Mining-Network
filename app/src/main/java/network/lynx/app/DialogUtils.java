package network.lynx.app;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.util.Log;
import android.view.WindowManager;

import androidx.appcompat.app.AlertDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/**
 * Robust Dialog safety utility to eliminate WindowManager$BadTokenException
 * and lifecycle crash issues when showing/dismissing dialogs across activities and fragments.
 */
public class DialogUtils {
    private static final String TAG = "DialogUtils";

    /**
     * Checks if an Activity is valid, not finishing, and not destroyed.
     */
    public static boolean isActivityAlive(Activity activity) {
        if (activity == null) return false;
        return !activity.isFinishing() && !activity.isDestroyed();
    }

    /**
     * Extracts an Activity from a Context if possible (unwrapping ContextWrappers).
     */
    public static Activity getActivityFromContext(Context context) {
        while (context instanceof ContextWrapper) {
            if (context instanceof Activity) {
                return (Activity) context;
            }
            context = ((ContextWrapper) context).getBaseContext();
        }
        return null;
    }

    /**
     * Safely shows a standard Dialog, guarding against invalid tokens or destroyed activities.
     */
    public static boolean showSafe(Dialog dialog) {
        if (dialog == null) return false;

        Context context = dialog.getContext();
        Activity activity = getActivityFromContext(context);
        if (activity != null && !isActivityAlive(activity)) {
            Log.w(TAG, "Skipping dialog.show() because host activity is finishing or destroyed.");
            return false;
        }

        try {
            dialog.show();
            return true;
        } catch (WindowManager.BadTokenException bte) {
            Log.e(TAG, "Prevented BadTokenException while displaying dialog", bte);
            return false;
        } catch (IllegalStateException ise) {
            Log.e(TAG, "Prevented IllegalStateException while displaying dialog", ise);
            return false;
        } catch (Exception e) {
            Log.e(TAG, "Unexpected error showing dialog", e);
            return false;
        }
    }

    /**
     * Safely shows an AndroidX AlertDialog.Builder.
     */
    public static AlertDialog showSafe(AlertDialog.Builder builder, Activity activity) {
        if (builder == null) return null;
        if (activity != null && !isActivityAlive(activity)) {
            Log.w(TAG, "Skipping AlertDialog.Builder.show() because host activity is dead.");
            return null;
        }

        try {
            AlertDialog dialog = builder.create();
            if (showSafe(dialog)) {
                return dialog;
            }
        } catch (Exception e) {
            Log.e(TAG, "Error creating or showing AlertDialog", e);
        }
        return null;
    }

    /**
     * Safely shows an Android Platform android.app.AlertDialog.Builder.
     */
    public static android.app.AlertDialog showSafe(android.app.AlertDialog.Builder builder, Activity activity) {
        if (builder == null) return null;
        if (activity != null && !isActivityAlive(activity)) {
            Log.w(TAG, "Skipping Platform AlertDialog.Builder.show() because host activity is dead.");
            return null;
        }

        try {
            android.app.AlertDialog dialog = builder.create();
            if (showSafe(dialog)) {
                return dialog;
            }
        } catch (Exception e) {
            Log.e(TAG, "Error creating or showing platform AlertDialog", e);
        }
        return null;
    }

    /**
     * Safely shows a MaterialAlertDialogBuilder.
     */
    public static androidx.appcompat.app.AlertDialog showSafe(MaterialAlertDialogBuilder builder, Activity activity) {
        if (builder == null) return null;
        if (activity != null && !isActivityAlive(activity)) {
            Log.w(TAG, "Skipping MaterialAlertDialogBuilder.show() because host activity is dead.");
            return null;
        }

        try {
            androidx.appcompat.app.AlertDialog dialog = builder.create();
            if (showSafe(dialog)) {
                return dialog;
            }
        } catch (Exception e) {
            Log.e(TAG, "Error creating or showing MaterialAlertDialog", e);
        }
        return null;
    }

    /**
     * Safely dismisses a dialog without crashing if the parent window has already detached.
     */
    public static void dismissSafe(Dialog dialog) {
        if (dialog == null) return;
        try {
            if (dialog.isShowing()) {
                Context context = dialog.getContext();
                Activity activity = getActivityFromContext(context);
                if (activity != null && activity.isDestroyed()) {
                    // Activity already destroyed, dismissing would throw IllegalArgumentException.
                    // (A merely *finishing* activity must still dismiss, or the window leaks.)
                    return;
                }
                dialog.dismiss();
            }
        } catch (IllegalArgumentException iae) {
            Log.w(TAG, "Safe dismiss caught IllegalArgumentException: View not attached to window manager", iae);
        } catch (Exception e) {
            Log.w(TAG, "Safe dismiss caught unexpected exception", e);
        }
    }
}
