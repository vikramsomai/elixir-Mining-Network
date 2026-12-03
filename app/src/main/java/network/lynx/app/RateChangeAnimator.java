package network.lynx.app;

import android.animation.ValueAnimator;
import android.widget.TextView;

import java.util.Locale;

/**
 * Swiss-minimalist rate-increment feedback: counts a TextView's number up from the previous
 * value to the new one, with a brief scale/alpha/accent (#F2542D) pulse that returns cleanly
 * to normal. Reuses the same ValueAnimator-driven setText() pattern already established for
 * HomeFragment's balance count-up, applied here to a live LYX/hr rate readout.
 */
final class RateChangeAnimator {

    private static final int ACCENT = 0xFFF2542D;
    private static final int PULSE_STEP_MS = 100; // 200ms total: up then back

    private RateChangeAnimator() {}

    /** format must contain exactly one %.1f/%.2f-style float placeholder. */
    static void pulse(TextView view, double from, double to, String format) {
        if (view == null) return;

        int originalColor = view.getCurrentTextColor();

        ValueAnimator countUp = ValueAnimator.ofFloat((float) from, (float) to);
        countUp.setDuration(500);
        countUp.addUpdateListener(a -> view.setText(String.format(Locale.US, format, (float) a.getAnimatedValue())));
        countUp.start();

        view.animate().cancel();
        view.setScaleX(1f);
        view.setScaleY(1f);
        view.setAlpha(1f);
        view.setTextColor(ACCENT);
        view.animate()
                .scaleX(1.12f).scaleY(1.12f).alpha(0.75f)
                .setDuration(PULSE_STEP_MS)
                .withEndAction(() -> view.animate()
                        .scaleX(1f).scaleY(1f).alpha(1f)
                        .setDuration(PULSE_STEP_MS)
                        .withEndAction(() -> view.setTextColor(originalColor))
                        .start())
                .start();
    }
}
