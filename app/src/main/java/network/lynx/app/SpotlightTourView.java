package network.lynx.app;

import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.activity.ComponentActivity;
import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import java.util.List;

/**
 * Game-style first-run tour: dims the screen, cuts a rounded spotlight around each target,
 * pulses a ring on it and loops an animated "tapping" hand. Next / tap-in-spotlight advances,
 * Skip or Back ends it. Added on top of the activity's decor view; removes itself when done.
 */
@SuppressLint("ViewConstructor")
public class SpotlightTourView extends FrameLayout {

    public interface TargetProvider { @Nullable View get(); }

    public static final class Step {
        final TargetProvider target;
        final String title, body;
        /** Optional: runs before measuring (e.g. scroll the target into view). */
        final Runnable prepare;

        public Step(TargetProvider target, String title, String body, @Nullable Runnable prepare) {
            this.target = target;
            this.title = title;
            this.body = body;
            this.prepare = prepare;
        }
    }

    public interface Listener { void onTourEnded(boolean skipped); }

    private static final long PREPARE_DELAY_MS = 450L;

    private final List<Step> steps;
    private final Listener listener;
    private final Paint dimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint clearPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF hole = new RectF();
    private final float density;
    private final View tooltip;
    private final ImageView hand;
    private final OnBackPressedCallback backCallback;

    private int index = -1;
    private boolean hasHole = false;
    private boolean ended = false;
    private float ringProgress = 0f;
    private ValueAnimator ringAnim;
    private AnimatorSet handAnim;

    private SpotlightTourView(Activity activity, List<Step> steps, Listener listener) {
        super(activity);
        this.steps = steps;
        this.listener = listener;
        this.density = getResources().getDisplayMetrics().density;
        setWillNotDraw(false);
        setLayerType(LAYER_TYPE_HARDWARE, null); // needed for CLEAR to punch the hole
        setClickable(true);

        dimPaint.setColor(Color.argb(204, 0, 0, 0));
        clearPaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStrokeWidth(2.5f * density);
        ringPaint.setColor(ContextCompat.getColor(activity, R.color.colorPrimary));

        tooltip = LayoutInflater.from(activity).inflate(R.layout.view_spotlight_tooltip, this, false);
        addView(tooltip);
        tooltip.findViewById(R.id.spotlightSkip).setOnClickListener(v -> end(true));
        tooltip.findViewById(R.id.spotlightNext).setOnClickListener(v -> next());

        hand = new ImageView(activity);
        hand.setImageResource(R.drawable.ic_hand_pointer);
        hand.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        int hs = (int) (52 * density);
        addView(hand, new LayoutParams(hs, hs));

        backCallback = new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() { end(true); }
        };
    }

    /** Shows the tour over {@code activity}. Returns the view so the caller can dismiss it. */
    public static SpotlightTourView show(@NonNull Activity activity, @NonNull List<Step> steps,
                                         @NonNull Listener listener) {
        SpotlightTourView v = new SpotlightTourView(activity, steps, listener);
        ViewGroup decor = (ViewGroup) activity.getWindow().getDecorView();
        decor.addView(v, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        if (activity instanceof ComponentActivity) {
            ((ComponentActivity) activity).getOnBackPressedDispatcher().addCallback(v.backCallback);
        }
        v.startAnimations();
        v.next();
        return v;
    }

    /** Removes the tour without reporting (e.g. host view destroyed). */
    public void dismissSilently() {
        ended = true;
        cleanup();
    }

    private void next() {
        if (ended) return;
        index++;
        if (index >= steps.size()) { end(false); return; }
        Step step = steps.get(index);
        hasHole = false;
        tooltip.setVisibility(INVISIBLE);
        hand.setVisibility(INVISIBLE);
        invalidate();
        if (step.prepare != null) {
            try { step.prepare.run(); } catch (Exception ignored) {}
        }
        postDelayed(() -> measureAndShow(step), step.prepare != null ? PREPARE_DELAY_MS : 16L);
    }

    private void measureAndShow(Step step) {
        if (ended || !isAttachedToWindow()) return;
        View t = null;
        try { t = step.target.get(); } catch (Exception ignored) {}
        if (t == null || !t.isShown() || t.getWidth() == 0 || t.getHeight() == 0) {
            next(); // target missing -> skip this step
            return;
        }
        int[] me = new int[2];
        int[] tl = new int[2];
        getLocationInWindow(me);
        t.getLocationInWindow(tl);
        float pad = 8 * density;
        float left = tl[0] - me[0] - pad, top = tl[1] - me[1] - pad;
        hole.set(left, top, left + t.getWidth() + 2 * pad, top + t.getHeight() + 2 * pad);
        // Clamp to the visible overlay (tall cards may extend past the screen).
        hole.top = Math.max(hole.top, 0);
        hole.bottom = Math.min(hole.bottom, getHeight());
        hasHole = true;

        ((TextView) tooltip.findViewById(R.id.spotlightStep)).setText((index + 1) + " / " + steps.size());
        ((TextView) tooltip.findViewById(R.id.spotlightTitle)).setText(step.title);
        ((TextView) tooltip.findViewById(R.id.spotlightBody)).setText(step.body);
        ((TextView) tooltip.findViewById(R.id.spotlightNext)).setText(index == steps.size() - 1 ? "Got it" : "Next");
        positionTooltipAndHand();
        invalidate();
    }

    private void positionTooltipAndHand() {
        int margin = (int) (16 * density);
        int width = getWidth() - 2 * margin;
        tooltip.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(getHeight(), MeasureSpec.AT_MOST));
        int th = tooltip.getMeasuredHeight();
        float gap = 64 * density; // room for the hand between hole and tooltip
        boolean below = hole.centerY() < getHeight() / 2f;
        float y = below ? hole.bottom + gap : hole.top - gap - th;
        y = Math.max(margin, Math.min(y, getHeight() - th - margin));

        LayoutParams lp = (LayoutParams) tooltip.getLayoutParams();
        lp.width = width;
        lp.leftMargin = margin;
        lp.topMargin = (int) y;
        tooltip.setLayoutParams(lp);
        tooltip.setVisibility(VISIBLE);

        // Hand: fingertip on the target's centre, pointing up from below (or down from above).
        int hs = hand.getLayoutParams().width;
        float hx = hole.centerX() - hs * 0.35f;
        float hy = below ? hole.centerY() : hole.centerY() - hs * 0.9f;
        hand.setRotation(below ? 0f : 180f);
        LayoutParams hlp = (LayoutParams) hand.getLayoutParams();
        hlp.leftMargin = (int) Math.max(0, Math.min(hx, getWidth() - hs));
        hlp.topMargin = (int) Math.max(0, Math.min(hy, getHeight() - hs));
        hand.setLayoutParams(hlp);
        hand.setVisibility(VISIBLE);
    }

    private void startAnimations() {
        ringAnim = ValueAnimator.ofFloat(0f, 1f);
        ringAnim.setDuration(1200);
        ringAnim.setRepeatCount(ValueAnimator.INFINITE);
        ringAnim.addUpdateListener(a -> { ringProgress = (float) a.getAnimatedValue(); if (hasHole) invalidate(); });
        ringAnim.start();

        // Tap loop: hand presses in (shrinks + moves toward the target) and releases.
        ObjectAnimator sx = ObjectAnimator.ofFloat(hand, View.SCALE_X, 1f, 0.85f);
        ObjectAnimator sy = ObjectAnimator.ofFloat(hand, View.SCALE_Y, 1f, 0.85f);
        ObjectAnimator ty = ObjectAnimator.ofFloat(hand, View.TRANSLATION_Y, 10 * density, 0f);
        for (ObjectAnimator a : new ObjectAnimator[]{sx, sy, ty}) {
            a.setRepeatCount(ValueAnimator.INFINITE);
            a.setRepeatMode(ValueAnimator.REVERSE);
        }
        handAnim = new AnimatorSet();
        handAnim.playTogether(sx, sy, ty);
        handAnim.setDuration(550);
        handAnim.start();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.drawRect(0, 0, getWidth(), getHeight(), dimPaint);
        if (!hasHole) return;
        float r = 12 * density;
        canvas.drawRoundRect(hole, r, r, clearPaint);
        float grow = 10 * density * ringProgress;
        ringPaint.setAlpha((int) (255 * (1f - ringProgress)));
        canvas.drawRoundRect(hole.left - grow, hole.top - grow, hole.right + grow, hole.bottom + grow,
                r + grow, r + grow, ringPaint);
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent e) {
        // Blocks touches to the app underneath; a tap inside the spotlight advances like "Next".
        if (e.getAction() == MotionEvent.ACTION_UP && hasHole && hole.contains(e.getX(), e.getY())) {
            next();
        }
        return true;
    }

    private void end(boolean skipped) {
        if (ended) return;
        ended = true;
        cleanup();
        listener.onTourEnded(skipped);
    }

    private void cleanup() {
        backCallback.remove();
        removeCallbacks(null);
        if (ringAnim != null) ringAnim.cancel();
        if (handAnim != null) handAnim.cancel();
        if (getParent() instanceof ViewGroup) ((ViewGroup) getParent()).removeView(this);
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (ringAnim != null) ringAnim.cancel();
        if (handAnim != null) handAnim.cancel();
        backCallback.remove();
    }
}
