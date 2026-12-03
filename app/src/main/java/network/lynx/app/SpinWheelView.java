package network.lynx.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

import androidx.core.content.ContextCompat;

/**
 * Swiss-minimalist reward wheel. Draws N equal segments with labels and a top
 * pointer, and animates to a chosen segment. Purely visual; reward logic lives
 * in DailySpinManager (shown via DailySpinBottomSheet). No monetary/chance-for-cash
 * concepts — rewards are LYX.
 */
public class SpinWheelView extends View {

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arc = new RectF();

    private String[] labels = new String[0];
    private int colorA;
    private int colorB;
    private int borderColor;
    private int textColor;
    private float rotation = 0f;

    public SpinWheelView(Context context) { super(context); init(context); }
    public SpinWheelView(Context context, AttributeSet attrs) { super(context, attrs); init(context); }

    private void init(Context c) {
        colorA = ContextCompat.getColor(c, R.color.colorPrimary);
        colorB = ContextCompat.getColor(c, R.color.surfaceVariant);
        borderColor = ContextCompat.getColor(c, R.color.borderColor);
        textColor = ContextCompat.getColor(c, R.color.white);
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(dp(c, 1.5f));
        borderPaint.setColor(borderColor);
        textPaint.setColor(textColor);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setFakeBoldText(true);
        textPaint.setTextSize(dp(c, 12));
    }

    private float dp(Context c, float v) { return v * c.getResources().getDisplayMetrics().density; }

    public void setLabels(String[] labels) {
        this.labels = labels != null ? labels : new String[0];
        invalidate();
    }

    private int count() { return labels.length > 0 ? labels.length : 8; }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (getWidth() <= 0 || getHeight() <= 0) return;
        int n = count();
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        float radius = Math.min(getWidth(), getHeight()) / 2f - dp(getContext(), 4);
        if (radius <= 0f) return;
        arc.set(cx - radius, cy - radius, cx + radius, cy + radius);
        float sweep = 360f / n;

        for (int i = 0; i < n; i++) {
            float start = rotation + i * sweep;
            fillPaint.setColor(i % 2 == 0 ? colorA : colorB);
            canvas.drawArc(arc, start, sweep, true, fillPaint);
            canvas.drawArc(arc, start, sweep, true, borderPaint);

            float mid = (float) Math.toRadians(start + sweep / 2f);
            float lx = cx + (radius * 0.62f) * (float) Math.cos(mid);
            float ly = cy + (radius * 0.62f) * (float) Math.sin(mid);
            canvas.save();
            canvas.rotate(start + sweep / 2f + 90f, lx, ly);
            String label = i < labels.length ? labels[i] : "";
            // Contrast text on the coral (even) segments vs neutral (odd).
            textPaint.setColor(i % 2 == 0 ? textColor : ContextCompat.getColor(getContext(), R.color.textPrimary));
            canvas.drawText(label, lx, ly + dp(getContext(), 4), textPaint);
            canvas.restore();
        }

        // Center hub
        fillPaint.setColor(ContextCompat.getColor(getContext(), R.color.cardBackground));
        canvas.drawCircle(cx, cy, radius * 0.16f, fillPaint);
        canvas.drawCircle(cx, cy, radius * 0.16f, borderPaint);
    }

    /**
     * Animate so the center of segment {@code index} lands under the top pointer.
     */
    private ValueAnimator spinAnimator;

    public void spinTo(final int index, long durationMs, final Runnable onEnd) {
        if (spinAnimator != null) {
            spinAnimator.cancel();
        }
        int n = count();
        float sweep = 360f / n;
        float current = rotation;
        // Normalize current into [0,360)
        float base = current % 360f;
        // Desired final rotation so segment mid aligns to top (-90°).
        float desired = -90f - (index * sweep + sweep / 2f);
        // Add 5 full turns and ensure forward motion.
        float target = current + (360f * 5) + ((desired - (current % 360f)) + 360f) % 360f;
        ValueAnimator anim = ValueAnimator.ofFloat(current, target);
        spinAnimator = anim;
        anim.setDuration(durationMs);
        anim.setInterpolator(new DecelerateInterpolator(1.6f));
        anim.addUpdateListener(a -> { rotation = (float) a.getAnimatedValue(); invalidate(); });
        anim.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator animation) {
                rotation = desired % 360f;
                invalidate();
                if (onEnd != null) onEnd.run();
            }
        });
        anim.start();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        // Previously never stored/cancelled - if the user backed out of the host Activity
        // mid-spin, this animator kept running on the main thread's animation loop and still
        // fired its onEnd callback (SpinActivity.doSpin()'s completion lambda) against a
        // detached screen.
        if (spinAnimator != null) {
            spinAnimator.cancel();
            spinAnimator = null;
        }
    }
}