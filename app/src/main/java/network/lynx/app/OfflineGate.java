package network.lynx.app;

import android.app.Activity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

/**
 * Attaches a full-screen Swiss "You're offline" gate to an Activity.
 * Auto-dismisses when connectivity returns (observed via NetworkUtils LiveData,
 * which is lifecycle-aware and needs no manual cleanup). Core app stays
 * inaccessible while offline, matching standard app behavior.
 */
public final class OfflineGate {

    private OfflineGate() {}

    public static void attach(Activity activity) {
        if (activity == null) return;
        ViewGroup content = activity.findViewById(android.R.id.content);
        if (content == null) return;

        View overlay = LayoutInflater.from(activity)
                .inflate(R.layout.view_offline, content, false);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT);
        content.addView(overlay, lp);

        NetworkUtils net = NetworkUtils.getInstance(activity);
        overlay.setVisibility(net.isConnected() ? View.GONE : View.VISIBLE);

        View retry = overlay.findViewById(R.id.btnOfflineRetry);
        if (retry != null) {
            retry.setOnClickListener(v -> {
                if (net.isConnected()) {
                    overlay.setVisibility(View.GONE);
                } else {
                    ToastUtils.showInfo(activity, "Still offline. Please check your connection.");
                }
            });
        }

        if (activity instanceof androidx.lifecycle.LifecycleOwner) {
            androidx.lifecycle.LifecycleOwner owner = (androidx.lifecycle.LifecycleOwner) activity;
            net.getNetworkState().observe(owner, connected ->
                    overlay.setVisibility(Boolean.TRUE.equals(connected) ? View.GONE : View.VISIBLE));
        }
    }
}