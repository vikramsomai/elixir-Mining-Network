package network.lynx.app;

import android.os.Handler;
import android.os.Looper;
import android.view.View;

import androidx.annotation.NonNull;

import com.facebook.shimmer.ShimmerFrameLayout;

import java.util.WeakHashMap;
import java.util.Map;

/**
 * Centralizes the shimmer skeleton show/hide pair used by every top-level fragment so each one
 * doesn't reimplement the same start/stop/visibility boilerplate. The skeleton is always a
 * {@code view_shimmer_skeleton_generic} ShimmerFrameLayout included at the top of a fragment's
 * root FrameLayout, visible by default in XML, and dismissed once the first real data callback
 * lands.
 *
 * UserRepository's data callbacks fire synchronously from a SharedPreferences-backed cache, so
 * "first real data" often arrives within the same frame the skeleton was shown on. Hiding
 * immediately would make the shimmer flash for a single frame — a glitch, not a loading
 * animation — so hide() enforces a minimum visible duration instead.
 */
final class SkeletonLoader {

    private static final long MIN_VISIBLE_MS = 400L;
    private static final Map<View, Long> shownAt = new WeakHashMap<>();
    private static final Handler handler = new Handler(Looper.getMainLooper());

    private SkeletonLoader() {}

    /** Starts the shimmer sweep. Call once the overlay view is found, before any data arrives. */
    static void show(@NonNull View overlay) {
        overlay.setVisibility(View.VISIBLE);
        shownAt.put(overlay, System.currentTimeMillis());
        if (overlay instanceof ShimmerFrameLayout) {
            ((ShimmerFrameLayout) overlay).startShimmer();
        }
    }

    /**
     * Stops the shimmer sweep and hides the overlay, revealing the real content underneath.
     * Idempotent and null/already-hidden safe so every "first data arrived" callback site can
     * call it unconditionally without tracking whether it already fired. Always keeps the
     * overlay on screen for at least {@link #MIN_VISIBLE_MS} from when show() was called, even
     * if real data arrived sooner.
     */
    static void hide(@NonNull View overlay) {
        if (overlay.getVisibility() == View.GONE) return;
        Long shownAtMs = shownAt.get(overlay);
        long elapsed = shownAtMs != null ? System.currentTimeMillis() - shownAtMs : MIN_VISIBLE_MS;
        long remaining = MIN_VISIBLE_MS - elapsed;
        if (remaining <= 0) {
            hideNow(overlay);
        } else {
            handler.postDelayed(() -> hideNow(overlay), remaining);
        }
    }

    private static void hideNow(@NonNull View overlay) {
        if (overlay.getVisibility() == View.GONE) return;
        if (overlay instanceof ShimmerFrameLayout) {
            ((ShimmerFrameLayout) overlay).stopShimmer();
        }
        overlay.setVisibility(View.GONE);
    }
}
