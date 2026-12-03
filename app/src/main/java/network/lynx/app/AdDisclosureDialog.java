package network.lynx.app;

import android.app.Activity;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

/**
 * Swiss-minimalist rewarded-ad disclosure shown before any ad request.
 * The ad only proceeds when the user explicitly taps "Watch Ad".
 */
public final class AdDisclosureDialog {

    public interface Callback {
        void onWatch();
    }

    private AdDisclosureDialog() {}

    public static void show(Activity activity, String rewardLabel, Callback callback) {
        if (activity == null || activity.isFinishing()) return;
        View view = LayoutInflater.from(activity).inflate(R.layout.dialog_ad_disclosure, null);
        TextView message = view.findViewById(R.id.dialogAdMessage);
        if (message != null) {
            message.setText("You are about to watch a short ad to " + rewardLabel
                    + ". Your reward is granted only after the ad finishes.");
        }

        final AlertDialog dialog = new AlertDialog.Builder(activity)
                .setView(view)
                .setCancelable(true)
                .create();

        View cancel = view.findViewById(R.id.dialogAdCancel);
        View watch = view.findViewById(R.id.dialogAdWatch);
        if (cancel != null) cancel.setOnClickListener(v -> dialog.dismiss());
        if (watch != null) watch.setOnClickListener(v -> {
            dialog.dismiss();
            if (callback != null) callback.onWatch();
        });

        try {
            dialog.show();
        } catch (Exception ignored) {}
    }
}