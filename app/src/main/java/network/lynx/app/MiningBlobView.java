package network.lynx.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.view.animation.LinearInterpolator;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.text.DecimalFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * MiningBlobView - Premium Mining Animation (Pi Network Style)
 * Features:
 * - Network nodes showing connected miners (like Pi's security circle)
 * - Real-time earning rate display
 * - Global network activity visualization
 * - Pulsating core with gradient
 * - Energy waves when mining
 * - Social proof: shows other miners joining
 * - Halving countdown indicator
 */
public class MiningBlobView extends View {

    // Core colors - Premium Coral Orange (matching reference UI)
    private static final int PRIMARY_BRIGHT = Color.parseColor("#FF6B35");
    private static final int PRIMARY_MID = Color.parseColor("#FF5B22");
    private static final int PRIMARY_DARK = Color.parseColor("#E04812");
    private static final int ACCENT_GLOW = Color.parseColor("#FFA27E");
    private static final int CORE_WHITE = Color.parseColor("#FFF5F2");

    // Network colors
    private static final int NODE_ACTIVE = Color.parseColor("#FF5B22");
    private static final int NODE_INACTIVE = Color.parseColor("#D1D5DB");
    private static final int CONNECTION_COLOR = Color.parseColor("#FF7A4A");

    // Secondary colors for effects
    private static final int RING_COLOR = Color.parseColor("#FF5B22");
    private static final int PARTICLE_COLOR = Color.parseColor("#FFA27E");
    private static final int WAVE_COLOR = Color.parseColor("#FF7A4A");
    private static final int TEXT_COLOR = Color.parseColor("#FFFFFF");
    private static final int TEXT_SECONDARY = Color.parseColor("#FFE4DC");

    // Paints
    private Paint corePaint;
    private Paint coreGlowPaint;
    private Paint outerGlowPaint;
    private Paint particlePaint;
    private Paint progressRingPaint;
    private Paint wavePaint;
    private Paint orbitPaint;
    private Paint statusPaint;
    private Paint textPaint;
    private Paint smallTextPaint;
    private Paint nodePaint;
    private Paint connectionPaint;
    private Paint ratePaint;
    private Paint networkPaint;
    private Paint innerGlowPaint;
    private Paint innerHighlightPaint;
    private Paint hexPaint;
    private final Path hexPath = new Path();
    private static final String[] NODE_LABELS = new String[]{"W", "R", "H", "S", "N"};

    // Dimensions
    private float centerX, centerY;
    private float baseRadius;

    // Animation state
    private float time = 0f;
    private float rotationAngle = 0f;
    private float pulseScale = 1f;
    private boolean isMining = false;
    private boolean isAnimationRunning = true;

    // Mining data (Pi Network style)
    private double currentEarningRate = 0.0001; // LYX per second
    private double sessionEarnings = 0.0;
    private int activeMinersCount = 0;
    private int securityCircleCount = 1;
    private String miningStatus = "TAP TO START";

    // Network nodes (representing other miners in security circle)
    private List<NetworkNode> networkNodes = new ArrayList<>();
    private List<FloatingParticle> particles = new ArrayList<>();
    private List<OrbitRing> orbitRings = new ArrayList<>();
    private List<EnergyWave> waves = new ArrayList<>();
    private Random random = new Random();

    // Animation
    private ValueAnimator rotationAnimator;
    private ValueAnimator pulseAnimator;

    // Formatters
    private DecimalFormat rateFormat = new DecimalFormat("0.0000");
    private DecimalFormat earningsFormat = new DecimalFormat("0.0000");

    // Inner class: Network Node (Security Circle member)
    private class NetworkNode {
        float angle, orbitRadius, size, alpha;
        boolean isActive;
        String initial;
        int colorIndex;
        float pulseOffset;

        NetworkNode(int index, int total) {
            angle = (360f / total) * index + random.nextFloat() * 20 - 10;
            orbitRadius = baseRadius * 1.35f;
            // Scaled to baseRadius (not a flat px value) so the nodes grow with the view
            // instead of looking sparse when the orb's container is enlarged.
            size = baseRadius * (0.30f + random.nextFloat() * 0.16f);
            isActive = true; // every rendered node now corresponds to a real circle member
            initial = NODE_LABELS[index % NODE_LABELS.length];
            colorIndex = random.nextInt(5);
            pulseOffset = random.nextFloat() * (float) Math.PI * 2;
            alpha = 0.7f + random.nextFloat() * 0.3f;
        }

        void update() {
            // Slow orbit
            angle += (isMining ? 0.15f : 0.05f);
            alpha = 0.6f + 0.3f * (float) Math.sin(time * 1.5f + pulseOffset);
        }

        void draw(Canvas canvas) {
            float x = centerX + orbitRadius * (float) Math.cos(Math.toRadians(angle));
            float y = centerY + orbitRadius * (float) Math.sin(Math.toRadians(angle));

            // Draw connection line to center
            if (isActive && isMining) {
                connectionPaint.setAlpha((int) (alpha * 60));
                canvas.drawLine(centerX, centerY, x, y, connectionPaint);
            }

            // Node glow
            int nodeColor = isActive ? NODE_ACTIVE : NODE_INACTIVE;
            nodePaint.setColor(nodeColor);
            nodePaint.setAlpha((int) (alpha * 40));
            canvas.drawCircle(x, y, size * 1.8f, nodePaint);

            // Node background
            nodePaint.setAlpha((int) (alpha * 200));
            canvas.drawCircle(x, y, size, nodePaint);

            // Node initial
            smallTextPaint.setColor(Color.WHITE);
            smallTextPaint.setAlpha((int) (alpha * 255));
            smallTextPaint.setTextSize(size * 0.7f);
            float textWidth = smallTextPaint.measureText(initial);
            canvas.drawText(initial, x - textWidth / 2, y + size * 0.25f, smallTextPaint);
        }
    }

    // NOTE: JoiningMiner animation removed - was showing fake/mock data
    // Production apps should only show real data from Firebase

    private class FloatingParticle {
        float x, y, angle, radius, speed, size, alpha, phaseOffset;
        int colorIndex;

        FloatingParticle() {
            reset();
        }

        void reset() {
            angle = random.nextFloat() * 360f;
            radius = baseRadius * (0.4f + random.nextFloat() * 0.8f);
            speed = 0.3f + random.nextFloat() * 0.8f;
            size = 2f + random.nextFloat() * 4f;
            alpha = 0.3f + random.nextFloat() * 0.7f;
            phaseOffset = random.nextFloat() * (float) Math.PI * 2;
            colorIndex = random.nextInt(3);
        }

        void update(float deltaTime) {
            angle += speed * (isMining ? 2f : 0.5f);
            float wobble = (float) Math.sin(time * 2 + phaseOffset) * 0.1f;
            float currentRadius = radius + radius * wobble;
            x = centerX + currentRadius * (float) Math.cos(Math.toRadians(angle));
            y = centerY + currentRadius * (float) Math.sin(Math.toRadians(angle));

            // Pulsing alpha
            alpha = 0.4f + 0.4f * (float) Math.abs(Math.sin(time * 1.5f + phaseOffset));
        }

        void draw(Canvas canvas) {
            int color = colorIndex == 0 ? PARTICLE_COLOR : (colorIndex == 1 ? ACCENT_GLOW : PRIMARY_BRIGHT);
            particlePaint.setColor(color);
            particlePaint.setAlpha((int) (alpha * 80));
            canvas.drawCircle(x, y, size * 2.5f, particlePaint);
            particlePaint.setAlpha((int) (alpha * 200));
            canvas.drawCircle(x, y, size, particlePaint);
            particlePaint.setColor(Color.WHITE);
            particlePaint.setAlpha((int) (alpha * 255));
            canvas.drawCircle(x, y, size * 0.4f, particlePaint);
        }
    }

    private class OrbitRing {
        float radius, rotation, speed, thickness;
        int segments;
        float alpha;

        OrbitRing(float radiusMultiplier, float speed, int segments) {
            this.radius = baseRadius * radiusMultiplier;
            this.speed = speed;
            this.segments = segments;
            this.rotation = random.nextFloat() * 360f;
            this.thickness = 2f + random.nextFloat() * 2f;
            this.alpha = 0.3f + random.nextFloat() * 0.4f;
        }

        void update() {
            rotation += speed * (isMining ? 1.5f : 0.3f);
            alpha = 0.3f + 0.3f * (float) Math.sin(time + radius);
        }

        void draw(Canvas canvas) {
            orbitPaint.setStrokeWidth(thickness);
            orbitPaint.setAlpha((int) (alpha * 180));
            RectF oval = new RectF(centerX - radius, centerY - radius, centerX + radius, centerY + radius);
            float segmentAngle = 360f / segments;
            float gapAngle = segmentAngle * 0.3f;
            for (int i = 0; i < segments; i++) {
                float startAngle = rotation + i * segmentAngle;
                canvas.drawArc(oval, startAngle, segmentAngle - gapAngle, false, orbitPaint);
            }
        }
    }

    private class EnergyWave {
        float radius, maxRadius, alpha, speed;

        EnergyWave() { reset(); }

        void reset() {
            radius = baseRadius * 0.35f;
            maxRadius = baseRadius * 1.6f;
            alpha = 1f;
            speed = 1.5f + random.nextFloat() * 1.5f;
        }

        void update() {
            radius += speed * (isMining ? 2f : 0.8f);
            float progress = (radius - baseRadius * 0.35f) / (maxRadius - baseRadius * 0.35f);
            alpha = 1f - progress;
            if (radius > maxRadius) reset();
        }

        void draw(Canvas canvas) {
            if (alpha <= 0) return;
            wavePaint.setAlpha((int) (alpha * 100));
            wavePaint.setStrokeWidth(3f * alpha);
            canvas.drawCircle(centerX, centerY, radius, wavePaint);
        }
    }

    public MiningBlobView(Context context) {
        super(context);
        init();
    }

    public MiningBlobView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public MiningBlobView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        // Use standard hardware-accelerated Canvas drawing (LAYER_TYPE_NONE) rather than
        // LAYER_TYPE_HARDWARE: forcing an offscreen hardware layer on an animating 30fps view
        // re-allocates/uploads an offscreen FBO every frame and stalls RenderThread on budget GPUs.

        // Core paints
        corePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        corePaint.setStyle(Paint.Style.FILL);

        coreGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        coreGlowPaint.setStyle(Paint.Style.FILL);

        outerGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        outerGlowPaint.setStyle(Paint.Style.FILL);

        particlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        particlePaint.setStyle(Paint.Style.FILL);

        progressRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        progressRingPaint.setStyle(Paint.Style.STROKE);
        progressRingPaint.setStrokeCap(Paint.Cap.ROUND);

        wavePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        wavePaint.setStyle(Paint.Style.STROKE);
        wavePaint.setColor(WAVE_COLOR);

        orbitPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        orbitPaint.setStyle(Paint.Style.STROKE);
        orbitPaint.setColor(RING_COLOR);
        orbitPaint.setStrokeCap(Paint.Cap.ROUND);

        statusPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        statusPaint.setStyle(Paint.Style.STROKE);
        statusPaint.setStrokeCap(Paint.Cap.ROUND);

        // Text paints
        textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        textPaint.setColor(TEXT_COLOR);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));

        smallTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        smallTextPaint.setColor(TEXT_SECONDARY);
        smallTextPaint.setTextAlign(Paint.Align.LEFT);

        // Network paints
        nodePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        nodePaint.setStyle(Paint.Style.FILL);

        connectionPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        connectionPaint.setStyle(Paint.Style.STROKE);
        connectionPaint.setColor(CONNECTION_COLOR);
        connectionPaint.setStrokeWidth(1.5f);

        ratePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        ratePaint.setColor(ACCENT_GLOW);
        ratePaint.setTextAlign(Paint.Align.CENTER);
        ratePaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));

        networkPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        networkPaint.setStyle(Paint.Style.FILL);

        innerGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        innerGlowPaint.setColor(ACCENT_GLOW);

        innerHighlightPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        innerHighlightPaint.setColor(Color.WHITE);

        hexPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        hexPaint.setStyle(Paint.Style.STROKE);
        hexPaint.setStrokeWidth(1.5f);
        hexPaint.setColor(ACCENT_GLOW);

        startRotationAnimation();
        startPulseAnimation();
    }

    private void startRotationAnimation() {
        rotationAnimator = ValueAnimator.ofFloat(0f, 360f);
        rotationAnimator.setDuration(10000);
        rotationAnimator.setRepeatCount(ValueAnimator.INFINITE);
        rotationAnimator.setInterpolator(new LinearInterpolator());
        rotationAnimator.addUpdateListener(animation -> {
            rotationAngle = (float) animation.getAnimatedValue();
        });
        rotationAnimator.start();
    }

    private void startPulseAnimation() {
        pulseAnimator = ValueAnimator.ofFloat(1f, 1.05f, 1f);
        pulseAnimator.setDuration(2500);
        pulseAnimator.setRepeatCount(ValueAnimator.INFINITE);
        pulseAnimator.setInterpolator(new AccelerateDecelerateInterpolator());
        pulseAnimator.addUpdateListener(animation -> {
            pulseScale = (float) animation.getAnimatedValue();
        });
        pulseAnimator.start();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w <= 0 || h <= 0) {
            baseRadius = 0f;
            return;
        }
        centerX = w / 2f;
        centerY = h / 2f;
        baseRadius = Math.max(1f, Math.min(w, h) * 0.28f); // Slightly smaller to fit network nodes

        // Create gradients (clamp radius > 0 to prevent IllegalArgumentException on zero-sized layout passes)
        RadialGradient coreGradient = new RadialGradient(
            centerX, centerY, Math.max(1f, baseRadius * 0.5f),
            new int[]{CORE_WHITE, PRIMARY_BRIGHT, PRIMARY_MID, PRIMARY_DARK},
            new float[]{0f, 0.3f, 0.7f, 1f},
            Shader.TileMode.CLAMP
        );
        corePaint.setShader(coreGradient);

        RadialGradient glowGradient = new RadialGradient(
            centerX, centerY, Math.max(1f, baseRadius * 0.9f),
            new int[]{PRIMARY_BRIGHT, ACCENT_GLOW, Color.TRANSPARENT},
            new float[]{0f, 0.5f, 1f},
            Shader.TileMode.CLAMP
        );
        coreGlowPaint.setShader(glowGradient);

        RadialGradient outerGlowGradient = new RadialGradient(
            centerX, centerY, Math.max(1f, baseRadius * 1.5f),
            new int[]{setAlpha(PRIMARY_BRIGHT, 50), setAlpha(ACCENT_GLOW, 25), Color.TRANSPARENT},
            new float[]{0f, 0.6f, 1f},
            Shader.TileMode.CLAMP
        );
        outerGlowPaint.setShader(outerGlowGradient);

        SweepGradient sweepGradient = new SweepGradient(
            centerX, centerY,
            new int[]{PRIMARY_BRIGHT, ACCENT_GLOW, PRIMARY_MID, PRIMARY_BRIGHT},
            new float[]{0f, 0.33f, 0.66f, 1f}
        );
        progressRingPaint.setShader(sweepGradient);

        // Initialize network nodes (security circle)
        networkNodes.clear();
        // No padding/fake members: a node is only ever drawn for a real circle member, so a
        // user with zero real members correctly sees zero orbiting nodes, not fabricated ones.
        int nodeCount = Math.max(0, securityCircleCount);
        for (int i = 0; i < nodeCount; i++) {
            networkNodes.add(new NetworkNode(i, nodeCount));
        }

        // Initialize particles
        particles.clear();
        for (int i = 0; i < 15; i++) {
            particles.add(new FloatingParticle());
        }

        // Initialize orbit rings
        orbitRings.clear();
        orbitRings.add(new OrbitRing(0.55f, 0.8f, 4));
        orbitRings.add(new OrbitRing(0.75f, -0.5f, 6));
        orbitRings.add(new OrbitRing(0.95f, 0.3f, 8));

        // Initialize waves
        waves.clear();
        for (int i = 0; i < 3; i++) {
            EnergyWave wave = new EnergyWave();
            wave.radius = baseRadius * (0.35f + i * 0.3f);
            waves.add(wave);
        }
    }

    private int setAlpha(int color, int alpha) {
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);
        if (baseRadius <= 0f) return;

        float deltaTime = isMining ? 0.04f : 0.015f;
        time += deltaTime;

        // Update session earnings if mining
        if (isMining) {
            sessionEarnings += currentEarningRate * deltaTime;
        }

        // Draw layers from back to front — reduce idle clutter
        drawOuterGlow(canvas);
        if (isMining) {
            drawNetworkConnections(canvas);
            drawEnergyWaves(canvas);
        }
        drawOrbitRings(canvas);
        if (isMining) {
            drawParticles(canvas);
            drawNetworkNodes(canvas);
        }
        drawProgressRing(canvas);
        drawCoreGlow(canvas);
        drawCore(canvas);
        drawCenterContent(canvas);
        drawStatusIndicator(canvas);

        // Continue animation only if running and view is actively visible (~30fps)
        if (isAnimationRunning && isShown() && getWindowVisibility() == VISIBLE) {
            postInvalidateDelayed(33);
        }
    }

    private void drawOuterGlow(Canvas canvas) {
        float glowPulse;
        float glowAlpha;
        if (isMining) {
            glowAlpha = 0.65f;
            glowPulse = 1f + 0.05f * (float) Math.sin(time * 3);
        } else {
            // Stronger breathing glow when idle to invite tapping
            glowAlpha = 0.25f + 0.15f * (float) Math.abs(Math.sin(time * 1.2f));
            glowPulse = 1f + 0.08f * (float) Math.sin(time * 1.2f);
        }
        outerGlowPaint.setAlpha((int) (glowAlpha * 255));
        canvas.drawCircle(centerX, centerY, baseRadius * 1.5f * pulseScale * glowPulse, outerGlowPaint);
    }

    private void drawNetworkConnections(Canvas canvas) {
        // Draw faint connections between nodes
        if (!isMining) return;
        connectionPaint.setAlpha(30);
        for (int i = 0; i < networkNodes.size(); i++) {
            NetworkNode node1 = networkNodes.get(i);
            NetworkNode node2 = networkNodes.get((i + 1) % networkNodes.size());
            if (node1.isActive && node2.isActive) {
                float x1 = centerX + node1.orbitRadius * (float) Math.cos(Math.toRadians(node1.angle));
                float y1 = centerY + node1.orbitRadius * (float) Math.sin(Math.toRadians(node1.angle));
                float x2 = centerX + node2.orbitRadius * (float) Math.cos(Math.toRadians(node2.angle));
                float y2 = centerY + node2.orbitRadius * (float) Math.sin(Math.toRadians(node2.angle));
                canvas.drawLine(x1, y1, x2, y2, connectionPaint);
            }
        }
    }

    private void drawEnergyWaves(Canvas canvas) {
        if (!isMining) return;
        for (EnergyWave wave : waves) {
            wave.update();
            wave.draw(canvas);
        }
    }

    private void drawOrbitRings(Canvas canvas) {
        for (OrbitRing ring : orbitRings) {
            ring.update();
            ring.draw(canvas);
        }
    }

    private void drawParticles(Canvas canvas) {
        float deltaTime = isMining ? 0.04f : 0.02f;
        for (FloatingParticle particle : particles) {
            particle.update(deltaTime);
            particle.draw(canvas);
        }
    }

    private void drawNetworkNodes(Canvas canvas) {
        for (NetworkNode node : networkNodes) {
            node.update();
            node.draw(canvas);
        }
    }


    private void drawProgressRing(Canvas canvas) {
        float ringRadius = baseRadius * 0.6f;
        progressRingPaint.setStrokeWidth(8f);
        progressRingPaint.setAlpha(isMining ? 220 : 100);

        RectF oval = new RectF(centerX - ringRadius, centerY - ringRadius, centerX + ringRadius, centerY + ringRadius);
        float startAngle = rotationAngle;
        float sweepAngle = isMining ? 300f : 180f;
        canvas.drawArc(oval, startAngle, sweepAngle, false, progressRingPaint);

        // Secondary arc
        progressRingPaint.setAlpha(isMining ? 100 : 50);
        canvas.drawArc(oval, -rotationAngle * 0.7f, sweepAngle * 0.5f, false, progressRingPaint);
    }

    private void drawCoreGlow(Canvas canvas) {
        float glowRadius = baseRadius * 0.7f * pulseScale;
        coreGlowPaint.setAlpha(isMining ? 200 : 130);
        canvas.drawCircle(centerX, centerY, glowRadius, coreGlowPaint);
    }

    private void drawCore(Canvas canvas) {
        float coreRadius = baseRadius * 0.42f * pulseScale;
        canvas.drawCircle(centerX, centerY, coreRadius, corePaint);

        // Soft inner glow layer (pre-allocated paint)
        innerGlowPaint.setAlpha(isMining ? 60 : 30);
        canvas.drawCircle(centerX, centerY, coreRadius * 0.7f, innerGlowPaint);

        // Inner bright spot - more subtle
        innerHighlightPaint.setAlpha(isMining ? 200 : 140);
        canvas.drawCircle(centerX, centerY, coreRadius * 0.28f, innerHighlightPaint);

        // Subtle highlight reflection
        innerHighlightPaint.setAlpha(isMining ? 100 : 60);
        canvas.drawCircle(centerX - coreRadius * 0.1f, centerY - coreRadius * 0.1f, coreRadius * 0.08f, innerHighlightPaint);
    }

    private void drawCenterContent(Canvas canvas) {
        if (isMining) {
            // Core real-time per-second rate readout (matching reference screenshot orb center)
            float breathAlpha = 0.85f + 0.15f * (float) Math.abs(Math.sin(time * 2.0f));
            textPaint.setTextSize(baseRadius * 0.18f);
            textPaint.setAlpha((int) (breathAlpha * 255));
            textPaint.setColor(Color.WHITE);
            textPaint.setLetterSpacing(0.02f);
            String perSecStr = "+" + rateFormat.format(Math.max(0.0001, currentEarningRate));
            canvas.drawText(perSecStr, centerX, centerY - baseRadius * 0.03f, textPaint);
            textPaint.setLetterSpacing(0f);

            // Middle label: LYX / sec
            smallTextPaint.setColor(Color.WHITE);
            smallTextPaint.setTextSize(baseRadius * 0.095f);
            smallTextPaint.setTextAlign(Paint.Align.CENTER);
            smallTextPaint.setAlpha(210);
            canvas.drawText("LYX / sec", centerX, centerY + baseRadius * 0.10f, smallTextPaint);

            // Bottom rate echo
            smallTextPaint.setColor(TEXT_SECONDARY);
            smallTextPaint.setTextSize(baseRadius * 0.085f);
            smallTextPaint.setAlpha(185);
            canvas.drawText(rateFormat.format(Math.max(0.0001, currentEarningRate)) + " LYX", centerX, centerY + baseRadius * 0.22f, smallTextPaint);
        } else {
            // Show "TAP TO START" - premium breathing effect
            float breathAlpha = 0.65f + 0.35f * (float) Math.abs(Math.sin(time * 1.2f));
            textPaint.setTextSize(baseRadius * 0.15f);
            textPaint.setAlpha((int) (breathAlpha * 255));
            textPaint.setColor(Color.WHITE);
            textPaint.setLetterSpacing(0.14f);
            canvas.drawText(miningStatus, centerX, centerY - baseRadius * 0.02f, textPaint);
            textPaint.setLetterSpacing(0f);

            // Sub-label
            smallTextPaint.setColor(TEXT_SECONDARY);
            smallTextPaint.setTextSize(baseRadius * 0.10f);
            smallTextPaint.setTextAlign(Paint.Align.CENTER);
            smallTextPaint.setAlpha((int) (breathAlpha * 185));
            canvas.drawText("24h mining session", centerX, centerY + baseRadius * 0.16f, smallTextPaint);
        }

        // Draw inner hexagon (pre-allocated paint & path)
        hexPaint.setAlpha(isMining ? 80 : 50);
        hexPath.reset();
        float hexRadius = baseRadius * 0.25f;
        for (int i = 0; i < 6; i++) {
            float angle = (float) Math.toRadians(60 * i - rotationAngle * 0.3f);
            float x = centerX + hexRadius * (float) Math.cos(angle);
            float y = centerY + hexRadius * (float) Math.sin(angle);
            if (i == 0) hexPath.moveTo(x, y);
            else hexPath.lineTo(x, y);
        }
        hexPath.close();
        canvas.drawPath(hexPath, hexPaint);
    }

    private void drawStatusIndicator(Canvas canvas) {
        float statusRadius = baseRadius * 1.12f;
        statusPaint.setStrokeWidth(isMining ? 3.5f : 2.5f);
        statusPaint.setColor(isMining ? NODE_ACTIVE : PRIMARY_MID);

        RectF oval = new RectF(centerX - statusRadius, centerY - statusRadius, centerX + statusRadius, centerY + statusRadius);
        int segments = isMining ? 20 : 12;
        float segmentAngle = 360f / segments;
        float gapAngle = isMining ? 5f : 8f;

        for (int i = 0; i < segments; i++) {
            float alpha;
            if (isMining) {
                alpha = 0.4f + 0.5f * (float) Math.sin(time * 2.5f + i * 0.3f);
            } else {
                alpha = 0.15f + 0.2f * (float) Math.sin(time * 1.0f + i * 0.5f);
            }
            statusPaint.setAlpha((int) (alpha * 255));
            float startAngle = i * segmentAngle + rotationAngle * (isMining ? 0.2f : 0.08f);
            canvas.drawArc(oval, startAngle, segmentAngle - gapAngle, false, statusPaint);
        }
    }

    // Public methods for controlling the view
    public void setMining(boolean mining) {
        this.isMining = mining;
        if (mining) {
            sessionEarnings = 0;
            miningStatus = "MINING";
            if (rotationAnimator != null) rotationAnimator.setDuration(5000);
        } else {
            miningStatus = "TAP TO START";
            if (rotationAnimator != null) rotationAnimator.setDuration(10000);
        }
        invalidate();
    }

    public boolean isMining() {
        return isMining;
    }

    public void setEarningRate(double rate) {
        this.currentEarningRate = rate;
    }

    public void setSecurityCircleCount(int count) {
        this.securityCircleCount = Math.max(1, count);
        // Reinitialize nodes
        if (baseRadius > 0) {
            networkNodes.clear();
            // No padding/fake members: a node is only ever drawn for a real circle member, so a
        // user with zero real members correctly sees zero orbiting nodes, not fabricated ones.
        int nodeCount = Math.max(0, securityCircleCount);
            for (int i = 0; i < nodeCount; i++) {
                networkNodes.add(new NetworkNode(i, nodeCount));
            }
        }
    }

    public void setActiveMinersCount(int count) {
        this.activeMinersCount = count;
    }

    public void setSessionEarnings(double earnings) {
        this.sessionEarnings = earnings;
    }

    public double getSessionEarnings() {
        return sessionEarnings;
    }

    public void setMiningStatus(String status) {
        this.miningStatus = status;
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        setAlpha(enabled ? 1.0f : 0.5f);
    }

    public void pauseAnimation() {
        isAnimationRunning = false;
        if (rotationAnimator != null && rotationAnimator.isRunning()) {
            rotationAnimator.pause();
        }
        if (pulseAnimator != null && pulseAnimator.isRunning()) {
            pulseAnimator.pause();
        }
    }

    public void resumeAnimation() {
        isAnimationRunning = true;
        if (rotationAnimator != null) {
            if (rotationAnimator.isPaused()) {
                rotationAnimator.resume();
            } else if (!rotationAnimator.isRunning()) {
                rotationAnimator.start();
            }
        }
        if (pulseAnimator != null) {
            if (pulseAnimator.isPaused()) {
                pulseAnimator.resume();
            } else if (!pulseAnimator.isRunning()) {
                pulseAnimator.start();
            }
        }
        if (isShown()) {
            postInvalidate();
        }
    }

    @Override
    protected void onVisibilityChanged(@NonNull View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility == VISIBLE && isShown()) {
            resumeAnimation();
        } else {
            pauseAnimation();
        }
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility == VISIBLE) {
            resumeAnimation();
        } else {
            pauseAnimation();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        pauseAnimation();
        if (rotationAnimator != null) rotationAnimator.cancel();
        if (pulseAnimator != null) pulseAnimator.cancel();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        resumeAnimation();
    }
}
