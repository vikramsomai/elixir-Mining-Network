package network.lynx.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.LinearInterpolator;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import java.text.DecimalFormat;

/**
 * Mining centerpiece, in the app's flat Swiss style: a 24-hour session "clock" whose orange
 * arc fills as the session runs (hour ticks, a dot at "now"), around a solid core showing the
 * live earning rate. While mining, one restrained ripple expands from the core. No random
 * particles or fake nodes: everything drawn maps to real session state.
 *
 * Public API kept from the previous orb so MiningFragment needs no structural change.
 */
public class MiningBlobView extends View {

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint corePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint coreStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ripplePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bigText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint smallText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arcRect = new RectF();

    private final int orange;
    private final int textPrimary;
    private final int textTertiary;
    private final float density;

    private boolean isMining = false;
    private double currentEarningRate = 0;   // LYX per second; 0 = session cap reached
    private double sessionEarnings = 0;
    private float sessionProgress = 0f;      // 0..1 of the 24h session
    private int securityCircleCount = 0;
    private int activeMinersCount = 0;
    private String miningStatus = "TAP TO START";

    private float phase = 0f;                // 0..1, drives ripple + breathing
    private ValueAnimator animator;

    private final DecimalFormat rateFormat = new DecimalFormat("0.0000");

    public MiningBlobView(Context context) { this(context, null); }

    public MiningBlobView(Context context, @Nullable AttributeSet attrs) { this(context, attrs, 0); }

    public MiningBlobView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        density = context.getResources().getDisplayMetrics().density;
        orange = ContextCompat.getColor(context, R.color.colorPrimary);
        textPrimary = ContextCompat.getColor(context, R.color.textPrimary);
        textTertiary = ContextCompat.getColor(context, R.color.textTertiary);
        int border = ContextCompat.getColor(context, R.color.borderColor);

        trackPaint.setStyle(Paint.Style.STROKE);
        trackPaint.setColor(border);
        trackPaint.setStrokeWidth(2f * density);

        tickPaint.setStyle(Paint.Style.STROKE);
        tickPaint.setColor(textTertiary);
        tickPaint.setStrokeCap(Paint.Cap.ROUND);

        arcPaint.setStyle(Paint.Style.STROKE);
        arcPaint.setColor(orange);
        arcPaint.setStrokeWidth(4f * density);
        arcPaint.setStrokeCap(Paint.Cap.ROUND);

        dotPaint.setColor(orange);
        dotGlowPaint.setColor(Color.argb(56, Color.red(orange), Color.green(orange), Color.blue(orange)));

        corePaint.setColor(orange);
        coreStrokePaint.setStyle(Paint.Style.STROKE);
        coreStrokePaint.setColor(orange);
        coreStrokePaint.setStrokeWidth(2f * density);

        ripplePaint.setStyle(Paint.Style.STROKE);
        ripplePaint.setColor(orange);
        ripplePaint.setStrokeWidth(1.5f * density);

        bigText.setTextAlign(Paint.Align.CENTER);
        bigText.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        bigText.setFontFeatureSettings("tnum");
        smallText.setTextAlign(Paint.Align.CENTER);
        smallText.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));

        setClickable(true);
        setContentDescription("Mining session");
        setupAnimator();
    }

    private void setupAnimator() {
        animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(2600);
        animator.setRepeatCount(ValueAnimator.INFINITE);
        animator.setInterpolator(new LinearInterpolator());
        animator.addUpdateListener(a -> {
            phase = (float) a.getAnimatedValue();
            if (isMining) invalidate(); // idle orb is static: don't redraw every frame
        });
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (!animator.isStarted()) animator.start();
    }

    @Override
    protected void onDetachedFromWindow() {
        animator.cancel();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        float ringR = Math.min(getWidth(), getHeight()) / 2f - 14f * density;
        if (ringR <= 0) return;
        float coreR = ringR * 0.62f;

        // 1. Ripple: one ring expanding from the core to the track while mining.
        if (isMining) {
            float r = coreR + (ringR - coreR) * phase;
            ripplePaint.setAlpha((int) (90 * (1f - phase)));
            canvas.drawCircle(cx, cy, r, ripplePaint);
        }

        // 2. 24h track with hour ticks (longer every 6h).
        canvas.drawCircle(cx, cy, ringR, trackPaint);
        float tickOuter = ringR - 8f * density;
        for (int h = 0; h < 24; h++) {
            boolean major = h % 6 == 0;
            float len = (major ? 7f : 3.5f) * density;
            tickPaint.setStrokeWidth((major ? 1.6f : 1f) * density);
            tickPaint.setAlpha(major ? 150 : 80);
            double a = Math.toRadians(h * 15 - 90);
            float cos = (float) Math.cos(a), sin = (float) Math.sin(a);
            canvas.drawLine(cx + cos * tickOuter, cy + sin * tickOuter,
                    cx + cos * (tickOuter - len), cy + sin * (tickOuter - len), tickPaint);
        }

        // 3. Session progress arc from 12 o'clock + "now" dot.
        if (isMining && sessionProgress > 0f) {
            arcRect.set(cx - ringR, cy - ringR, cx + ringR, cy + ringR);
            float sweep = 360f * Math.min(1f, sessionProgress);
            canvas.drawArc(arcRect, -90f, sweep, false, arcPaint);
            double a = Math.toRadians(-90 + sweep);
            float dx = cx + (float) Math.cos(a) * ringR;
            float dy = cy + (float) Math.sin(a) * ringR;
            float glow = (7f + 3f * (float) Math.sin(phase * Math.PI * 2)) * density;
            canvas.drawCircle(dx, dy, glow, dotGlowPaint);
            canvas.drawCircle(dx, dy, 4.5f * density, dotPaint);
        }

        // 4. Core: solid orange while mining (gentle breathing), outlined when idle.
        if (isMining) {
            float breath = 1f + 0.012f * (float) Math.sin(phase * Math.PI * 2);
            canvas.drawCircle(cx, cy, coreR * breath, corePaint);
        } else {
            canvas.drawCircle(cx, cy, coreR, coreStrokePaint);
        }

        drawCenterText(canvas, cx, cy, coreR);
    }

    private void drawCenterText(Canvas canvas, float cx, float cy, float coreR) {
        float maxW = coreR * 1.55f;
        if (isMining && currentEarningRate <= 0) {
            // Session can't earn more (base and bonus both at their caps).
            drawFit(canvas, bigText, "+" + Math.round(sessionEarnings), cx, cy + coreR * 0.06f,
                    coreR * 0.42f, maxW, Color.WHITE, 255);
            drawFit(canvas, smallText, "LYX this session", cx, cy + coreR * 0.30f,
                    coreR * 0.15f, maxW, Color.WHITE, 220);
            drawFit(canvas, smallText, "Session max reached", cx, cy - coreR * 0.36f,
                    coreR * 0.13f, maxW, Color.WHITE, 200);
        } else if (isMining) {
            drawFit(canvas, bigText, "+" + rateFormat.format(currentEarningRate), cx, cy + coreR * 0.08f,
                    coreR * 0.30f, maxW, Color.WHITE, 255);
            drawFit(canvas, smallText, "LYX / sec", cx, cy + coreR * 0.32f,
                    coreR * 0.15f, maxW, Color.WHITE, 220);
            drawFit(canvas, smallText, "Mining", cx, cy - coreR * 0.32f,
                    coreR * 0.14f, maxW, Color.WHITE, 200);
        } else {
            drawFit(canvas, bigText, miningStatus, cx, cy + coreR * 0.05f,
                    coreR * 0.20f, maxW, orange, isEnabled() ? 255 : 120);
            drawFit(canvas, smallText, "24h mining session", cx, cy + coreR * 0.28f,
                    coreR * 0.14f, maxW, textTertiary, 255);
        }
    }

    /** Draws centred text at the given size, shrinking it if needed to fit maxWidth. */
    private static void drawFit(Canvas c, Paint p, String s, float x, float y, float size,
                                float maxWidth, int color, int alpha) {
        p.setTextSize(size);
        float w = p.measureText(s);
        if (w > maxWidth) p.setTextSize(size * maxWidth / w);
        p.setColor(color);
        p.setAlpha(alpha);
        c.drawText(s, x, y, p);
    }

    // ---------------------------------------------------------------- public API

    public void setMining(boolean mining) {
        if (isMining == mining) return;
        isMining = mining;
        setContentDescription(mining ? "Mining session running" : "Start mining session");
        invalidate();
    }

    public boolean isMining() { return isMining; }

    /** LYX per second this session is earning; pass 0 once the session cap is reached. */
    public void setEarningRate(double rate) {
        currentEarningRate = Math.max(0, rate);
        invalidate();
    }

    /** 0..1 of the running 24h session (drives the progress arc). */
    public void setSessionProgress(float progress) {
        float p = Math.max(0f, Math.min(1f, progress));
        if (Math.abs(p - sessionProgress) < 0.0001f) return;
        sessionProgress = p;
        invalidate();
    }

    public void setSecurityCircleCount(int count) { securityCircleCount = Math.max(0, count); }

    public void setActiveMinersCount(int count) { activeMinersCount = count; }

    public void setSessionEarnings(double earnings) {
        sessionEarnings = Math.max(0, earnings);
        invalidate();
    }

    public double getSessionEarnings() { return sessionEarnings; }

    public void setMiningStatus(String status) {
        if (status != null) miningStatus = status;
        invalidate();
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        invalidate();
    }

    public void pauseAnimation() {
        if (animator.isRunning()) animator.pause();
    }

    public void resumeAnimation() {
        if (animator.isPaused()) animator.resume();
        else if (!animator.isStarted() && isAttachedToWindow()) animator.start();
    }
}
