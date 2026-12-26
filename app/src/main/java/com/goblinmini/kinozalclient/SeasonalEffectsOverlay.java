package com.goblinmini.kinozalclient;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

import java.util.Calendar;
import java.util.Random;

/** Decorative, non-interactive holiday overlay for app pages and release cards. */
final class SeasonalEffectsOverlay extends View {
    private static final int FLAKES = 30;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float[] x = new float[FLAKES];
    private final float[] y = new float[FLAKES];
    private final float[] radius = new float[FLAKES];
    private final float[] speed = new float[FLAKES];
    private final float[] drift = new float[FLAKES];
    private final float[] phase = new float[FLAKES];
    private final Random random = new Random(20261221L);
    private final boolean active;
    private long lastFrameNanos;

    SeasonalEffectsOverlay(Context context) {
        super(context);
        Calendar now = Calendar.getInstance();
        int month = now.get(Calendar.MONTH);
        int day = now.get(Calendar.DAY_OF_MONTH);
        active = (month == Calendar.DECEMBER && day >= 21)
                || (month == Calendar.JANUARY && day <= 8);
        setVisibility(active ? VISIBLE : GONE);
        setClickable(false);
        setFocusable(false);
        setFocusableInTouchMode(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setWillNotDraw(!active);
        for (int i = 0; i < FLAKES; i++) {
            x[i] = random.nextFloat();
            y[i] = random.nextFloat();
            radius[i] = 1.0f + random.nextFloat() * 2.0f;
            speed[i] = 15.0f + random.nextFloat() * 25.0f;
            drift[i] = 4.0f + random.nextFloat() * 12.0f;
            phase[i] = random.nextFloat() * 6.28318f;
        }
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        lastFrameNanos = 0L;
        if (active) postInvalidateOnAnimation();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!active || getWidth() <= 0 || getHeight() <= 0) return;
        float density = getResources().getDisplayMetrics().density;
        float width = getWidth(), height = getHeight();
        long now = System.nanoTime();
        float dt = lastFrameNanos == 0L ? 0.016f
                : Math.min(0.05f, (now - lastFrameNanos) / 1_000_000_000f);
        lastFrameNanos = now;

        // Evergreen cable and restrained multicolour bulbs along the top edge.
        float top = 5f * density, sag = 15f * density;
        Path cable = new Path();
        cable.moveTo(0f, top);
        for (int step = 1; step <= 32; step++) {
            float px = width * step / 32f;
            cable.lineTo(px, top + (float) Math.sin(Math.PI * px / Math.max(1f, width)) * sag);
        }
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.8f * density);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setColor(0xFF315B43);
        canvas.drawPath(cable, paint);

        int[] colours = {0xFFE94B45, 0xFFFFD166, 0xFF55C878, 0xFF65B9F2};
        paint.setStyle(Paint.Style.FILL);
        for (int i = 0; i < 21; i++) {
            float px = width * (i + 0.5f) / 21f;
            float py = top + (float) Math.sin(Math.PI * px / Math.max(1f, width)) * sag
                    + 7f * density;
            float r = (i % 3 == 0 ? 2.8f : 2.2f) * density;
            paint.setColor(colours[i % colours.length]);
            canvas.drawCircle(px, py, r, paint);
            paint.setColor(0xAAFFFFFF);
            canvas.drawCircle(px - r * 0.28f, py - r * 0.28f, r * 0.25f, paint);
        }

        // Light snowfall; no touch interception and no work outside the season.
        for (int i = 0; i < FLAKES; i++) {
            y[i] += speed[i] * dt / height;
            x[i] += (float) Math.sin(now / 1_000_000_000.0 * 0.7 + phase[i])
                    * drift[i] * dt / width;
            if (y[i] > 1.02f) {
                y[i] = -0.02f - random.nextFloat() * 0.1f;
                x[i] = random.nextFloat();
            }
            if (x[i] < -0.02f) x[i] = 1.02f;
            if (x[i] > 1.02f) x[i] = -0.02f;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0x99FFFFFF);
            canvas.drawCircle(x[i] * width, y[i] * height, radius[i] * density, paint);
        }
        postInvalidateOnAnimation();
    }
}
