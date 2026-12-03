package network.lynx.app;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.ref.WeakReference;

/**
 * Thread-safe Toast utility class with different message types
 * Prevents crashes from showing toasts on wrong threads or with null contexts
 */
public class ToastUtils {
    private static final String TAG = "ToastUtils";
    private static final Handler mainHandler = new Handler(Looper.getMainLooper());
    private static WeakReference<Toast> lastToast;
    private static long lastToastTime = 0;
    private static final long MIN_TOAST_INTERVAL = 500; // Prevent toast spam

    /**
     * Show a custom toast with thread safety
     */
    public static void showCustomToast(Context context, String message) {
        if (context == null || message == null || message.isEmpty()) {
            Log.w(TAG, "Cannot show toast: invalid context or message");
            return;
        }

        // Prevent toast spam
        long now = System.currentTimeMillis();
        if (now - lastToastTime < MIN_TOAST_INTERVAL) {
            Log.d(TAG, "Toast suppressed to prevent spam");
            return;
        }
        lastToastTime = now;

        // Ensure we're on main thread
        if (Looper.myLooper() != Looper.getMainLooper()) {
            final Context appContext = context.getApplicationContext();
            mainHandler.post(() -> showToastInternal(appContext, message));
        } else {
            showToastInternal(context, message);
        }
    }

    private static void showToastInternal(Context context, String message) {
        try {
            // Cancel previous toast to prevent queue buildup
            if (lastToast != null && lastToast.get() != null) {
                lastToast.get().cancel();
            }

            // Inflate custom layout
            LayoutInflater inflater = LayoutInflater.from(context);
            View layout = inflater.inflate(R.layout.custom_toast, null);

            // Set message
            TextView text = layout.findViewById(R.id.toast_text);
            if (text != null) {
                text.setText(message);
            }

            // Create and configure toast
            Toast toast = new Toast(context.getApplicationContext());
            toast.setDuration(Toast.LENGTH_SHORT);
            toast.setView(layout);
            toast.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 0, 100);
            toast.show();

            lastToast = new WeakReference<>(toast);
        } catch (Exception e) {
            Log.e(TAG, "Failed to show custom toast, falling back to standard", e);
            try {
                Toast.makeText(context.getApplicationContext(), message, Toast.LENGTH_SHORT).show();
            } catch (Exception e2) {
                Log.e(TAG, "Standard toast also failed", e2);
            }
        }
    }

    // Overload for common toast types with thread safety
    public static void showSuccess(Context context, String message) {
        showCustomToast(context, "✓ " + message);
    }

    public static void showError(Context context, String message) {
        showCustomToast(context, "✗ " + message);
    }

    public static void showInfo(Context context, String message) {
        showCustomToast(context, message);
    }

    public static void showWarning(Context context, String message) {
        showCustomToast(context, "Warning: " + message);
    }

    /**
     * Show a toast on the main thread regardless of current thread
     */
    public static void showOnMainThread(Context context, String message) {
        if (context == null) return;

        final Context appContext = context.getApplicationContext();
        mainHandler.post(() -> showCustomToast(appContext, message));
    }

    /**
     * Cancel any pending toasts
     */
    public static void cancelAll() {
        try {
            if (lastToast != null && lastToast.get() != null) {
                lastToast.get().cancel();
                lastToast = null;
            }
        } catch (Exception e) {
            Log.w(TAG, "Error canceling toasts", e);
        }
    }
}