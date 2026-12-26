package com.goblinmini.kinozalclient;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

import java.util.Calendar;

/** Compact, non-interactive seasonal garland for poster cards. */
final class HolidayGarlandView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final boolean active;

    HolidayGarlandView(Context context) {
        super(context);
        Calendar now = Calendar.getInstance();
        int month = now.get(Calendar.MONTH), day = now.get(Calendar.DAY_OF_MONTH);
        active = (month == Calendar.DECEMBER && day >= 23)
                || (month == Calendar.JANUARY && day <= 8);
        setVisibility(active ? VISIBLE : GONE);
        setClickable(false);
        setFocusable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!active || getWidth() <= 0 || getHeight() <= 0) return;
        float density = getResources().getDisplayMetrics().density;
        float width = getWidth(), top = 2f * density, sag = 5f * density;
        Path wire = new Path();
        wire.moveTo(0, top);
        for (int i = 1; i <= 24; i++) {
            float x = width * i / 24f;
            wire.lineTo(x, top + (float) Math.sin(Math.PI * x / width) * sag);
        }
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.2f * density);
        paint.setColor(0xFF477453);
        canvas.drawPath(wire, paint);
        int[] colors = {0xFFFF655D, 0xFFFFD166, 0xFF62D18A, 0xFF72C8FF};
        paint.setStyle(Paint.Style.FILL);
        for (int i = 0; i < 13; i++) {
            float x = width * (i + 0.5f) / 13f;
            float y = top + (float) Math.sin(Math.PI * x / width) * sag
                    + 3.5f * density;
            float r = 1.8f * density;
            paint.setColor(colors[i % colors.length]);
            canvas.drawCircle(x, y, r, paint);
            paint.setColor(0x99FFFFFF);
            canvas.drawCircle(x - r * 0.3f, y - r * 0.3f, r * 0.25f, paint);
        }
    }
}
