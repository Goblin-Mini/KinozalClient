package com.goblinmini.kinozalclient;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

import java.util.Calendar;
import java.util.Random;

/** Lightweight seasonal snowfall overlay, active from Dec 23 through Jan 8. */
final class SnowfallOverlay extends View {
    private static final int FLAKE_COUNT = 34;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float[] x = new float[FLAKE_COUNT];
    private final float[] y = new float[FLAKE_COUNT];
    private final float[] radius = new float[FLAKE_COUNT];
    private final float[] speed = new float[FLAKE_COUNT];
    private final float[] drift = new float[FLAKE_COUNT];
    private final float[] phase = new float[FLAKE_COUNT];
    private final Random random = new Random(20261223L);
    private long lastFrameAt;
    private boolean running;

    SnowfallOverlay(Context context) {
        super(context);
        setWillNotDraw(false);
        setClickable(false);
        setFocusable(false);
        setFocusableInTouchMode(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        Calendar now = Calendar.getInstance();
        int month = now.get(Calendar.MONTH);
        int day = now.get(Calendar.DAY_OF_MONTH);
        running = (month == Calendar.DECEMBER && day >= 23)
                || (month == Calendar.JANUARY && day <= 8);
        setVisibility(running ? VISIBLE : GONE);
        for (int i = 0; i < FLAKE_COUNT; i++) {
            x[i] = random.nextFloat();
            y[i] = random.nextFloat();
            radius[i] = 1.1f + random.nextFloat() * 2.2f;
            speed[i] = 18f + random.nextFloat() * 34f;
            drift[i] = 5f + random.nextFloat() * 17f;
            phase[i] = random.nextFloat() * 6.28318f;
        }
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        lastFrameAt = 0L;
        if (running) postInvalidateOnAnimation();
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(null);
        super.onDetachedFromWindow();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!running || getWidth() <= 0 || getHeight() <= 0) return;
        long now = System.nanoTime();
        float dt = lastFrameAt == 0L ? 0.016f
                : Math.min(0.05f, (now - lastFrameAt) / 1_000_000_000f);
        lastFrameAt = now;
        float w = getWidth(), h = getHeight();
        for (int i = 0; i < FLAKE_COUNT; i++) {
            y[i] += speed[i] * dt / h;
            x[i] += (float) Math.sin(now / 1_000_000_000.0 * 0.75 + phase[i])
                    * drift[i] * dt / w;
            if (y[i] > 1.03f) {
                y[i] = -0.03f - random.nextFloat() * 0.12f;
                x[i] = random.nextFloat();
            }
            if (x[i] < -0.03f) x[i] = 1.03f;
            if (x[i] > 1.03f) x[i] = -0.03f;
            int alpha = 105 + (i % 5) * 22;
            paint.setColor(0x00FFFFFF | (alpha << 24));
            paint.setStyle(Paint.Style.FILL);
            float px = x[i] * w, py = y[i] * h, r = radius[i];
            canvas.drawCircle(px, py, r, paint);
            // Tiny soft arms make the larger flakes read as snowflakes, not dust.
            if (r > 2.3f) {
                paint.setStrokeWidth(0.8f);
                paint.setStyle(Paint.Style.STROKE);
                canvas.drawLine(px - r, py, px + r, py, paint);
                canvas.drawLine(px, py - r, px, py + r, paint);
            }
        }
        postInvalidateOnAnimation();
    }
}
