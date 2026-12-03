package network.lynx.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

/**
 * MiningPulseChartView — Lightweight Swiss-minimalist EKG/network pulse line chart.
 * Pre-computes path geometry in onSizeChanged() so onDraw() performs zero allocations.
 */
public class MiningPulseChartView extends View {

    // Normalized Y offsets (-1.0 to +1.0 relative to vertical center) matching a crisp network activity wave
    private static final float[] DEFAULT_SAMPLES = new float[]{
            0.0f, 0.0f, 0.0f, 0.0f,
            0.48f, -0.35f, 0.30f, -0.10f,
            0.0f, 0.0f, 0.0f,
            0.78f, -0.82f, 0.65f, -0.45f,
            0.0f, 0.0f, 0.0f,
            0.40f, -0.38f, 0.0f
    };
    private static final int PEAK_INDEX = 11;

    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path wavePath = new Path();

    private float peakX = 0f;
    private float peakY = 0f;
    private float density = 1f;

    public MiningPulseChartView(Context context) {
        super(context);
        init(context);
    }

    public MiningPulseChartView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public MiningPulseChartView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private void init(Context context) {
        density = context.getResources().getDisplayMetrics().density;
        int flameOrange = ContextCompat.getColor(context, R.color.colorPrimary);

        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setColor(flameOrange);
        linePaint.setStrokeWidth(2.2f * density);
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        linePaint.setStrokeJoin(Paint.Join.ROUND);

        dotPaint.setStyle(Paint.Style.FILL);
        dotPaint.setColor(flameOrange);

        dotGlowPaint.setStyle(Paint.Style.FILL);
        dotGlowPaint.setColor(Color.argb(64, Color.red(flameOrange), Color.green(flameOrange), Color.blue(flameOrange)));
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        rebuildPath(w, h);
    }

    private void rebuildPath(int w, int h) {
        wavePath.reset();
        if (w <= 0 || h <= 0) return;

        float padH = 6f * density;
        float usableW = Math.max(1f, w - padH * 2f);
        float centerY = h * 0.5f;
        float amplitude = Math.max(1f, (h - padH * 2f) * 0.44f);
        int n = DEFAULT_SAMPLES.length;

        for (int i = 0; i < n; i++) {
            float x = padH + (usableW * i) / (n - 1);
            float y = centerY - (DEFAULT_SAMPLES[i] * amplitude);
            if (i == 0) {
                wavePath.moveTo(x, y);
            } else {
                wavePath.lineTo(x, y);
            }
            if (i == PEAK_INDEX) {
                peakX = x;
                peakY = y;
            }
        }
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);
        if (wavePath.isEmpty()) return;
        canvas.drawPath(wavePath, linePaint);
        canvas.drawCircle(peakX, peakY, 7f * density, dotGlowPaint);
        canvas.drawCircle(peakX, peakY, 3.6f * density, dotPaint);
    }
}
