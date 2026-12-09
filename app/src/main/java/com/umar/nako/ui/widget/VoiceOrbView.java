package com.umar.nako.ui.widget;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.LinearInterpolator;

import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

import com.google.android.material.color.MaterialColors;

/**
 * The NAKO voice orb: a lavender core that pulses, with a soft glow and sound-wave ripples.
 * The core is drawn at 1/7 of the view size (80dp when the view is 280dp), which matches the
 * system splash icon. The color comes from the theme's colorTertiary (the accent).
 */
public class VoiceOrbView extends View {

    private static final long CYCLE_MS = 2400L;       // One full ripple cycle (two core pulses).
    private static final long INTRO_MS = 500L;        // Glow and ripples fade in over this time.
    private static final int RIPPLE_COUNT = 3;
    private static final float CORE_RATIO = 40f / 280f;
    private static final float PULSE_AMPLITUDE = 0.10f;
    private static final float GLOW_SCALE = 2.2f;
    private static final float RIPPLE_MAX_ALPHA = 0.55f;

    private final Paint corePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ripplePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);

    private int orbColor;
    private float coreRadius;
    private float glowRadius;
    private float maxRippleRadius;

    private float phase;          // 0..1 position inside the current cycle
    private float intro = 1f;     // 0..1 fade-in factor for glow and ripples
    private long startTime;
    private boolean animating;

    public VoiceOrbView(Context context) {
        this(context, null);
    }

    public VoiceOrbView(Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public VoiceOrbView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        orbColor = MaterialColors.getColor(context,
                com.google.android.material.R.attr.colorTertiary, Color.rgb(0x7A, 0x5C, 0xCB));

        corePaint.setStyle(Paint.Style.FILL);
        corePaint.setColor(orbColor);

        glowPaint.setStyle(Paint.Style.FILL);

        ripplePaint.setStyle(Paint.Style.STROKE);
        ripplePaint.setColor(orbColor);
        ripplePaint.setStrokeWidth(2f * getResources().getDisplayMetrics().density);

        animator.setDuration(CYCLE_MS);
        animator.setRepeatCount(ValueAnimator.INFINITE);
        animator.setInterpolator(new LinearInterpolator());
        animator.addUpdateListener(a -> {
            phase = (float) a.getAnimatedValue();
            intro = Math.min(1f, (SystemClock.uptimeMillis() - startTime) / (float) INTRO_MS);
            invalidate();
        });
    }

    /** Starts the pulse and ripple animation. If system animations are off, shows a still orb. */
    public void start() {
        if (animator.isRunning()) {
            return;
        }
        phase = 0f;
        if (!ValueAnimator.areAnimatorsEnabled()) {
            animating = false;
            intro = 1f;
            invalidate();
            return;
        }
        animating = true;
        intro = 0f;
        startTime = SystemClock.uptimeMillis();
        animator.start();
    }

    /** Stops the animation and resets to the resting state. */
    public void stop() {
        animator.cancel();
        animating = false;
        phase = 0f;
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        float size = Math.min(w, h);
        coreRadius = size * CORE_RATIO;
        glowRadius = coreRadius * GLOW_SCALE;
        maxRippleRadius = size / 2f - ripplePaint.getStrokeWidth();

        glowPaint.setShader(new RadialGradient(w / 2f, h / 2f, glowRadius,
                ColorUtils.setAlphaComponent(orbColor, 150),
                ColorUtils.setAlphaComponent(orbColor, 0),
                Shader.TileMode.CLAMP));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;

        // Two soft pulses per cycle; equals 1.0 at phase 0 so the core matches the splash icon.
        float pulse = 1f + PULSE_AMPLITUDE
                * (0.5f - 0.5f * (float) Math.cos(4.0 * Math.PI * phase));

        glowPaint.setAlpha(Math.round(255f * intro));
        canvas.drawCircle(cx, cy, glowRadius * pulse, glowPaint);

        if (animating) {
            float startRadius = coreRadius * 1.15f;
            for (int i = 0; i < RIPPLE_COUNT; i++) {
                float t = (phase + i / (float) RIPPLE_COUNT) % 1f;
                float eased = 1f - (1f - t) * (1f - t);   // Fast start, slow end.
                float radius = startRadius + eased * (maxRippleRadius - startRadius);
                float alpha = (1f - t) * (1f - t) * RIPPLE_MAX_ALPHA * intro;
                ripplePaint.setAlpha(Math.round(255f * alpha));
                canvas.drawCircle(cx, cy, radius, ripplePaint);
            }
        }

        canvas.drawCircle(cx, cy, coreRadius * pulse, corePaint);
    }

    @Override
    protected void onDetachedFromWindow() {
        animator.cancel();
        super.onDetachedFromWindow();
    }
}
