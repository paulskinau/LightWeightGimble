package com.lightweight.gimbal;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

/** Thirds grid and the tracked face box, drawn over the preview. */
final class Overlay extends View {
    private final Paint line = new Paint();
    boolean grid;
    private float fx = -1, fy = -1;

    Overlay(Context c) {
        super(c);
        line.setStyle(Paint.Style.STROKE);
    }

    /** Face centre in view coordinates 0..1, negative to hide. */
    void face(float x, float y) {
        if (x == fx && y == fy) return;
        fx = x;
        fy = y;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        if (grid) {
            line.setColor(0x80FFFFFF);
            line.setStrokeWidth(2);
            for (int i = 1; i < 3; i++) {
                c.drawLine(w * i / 3, 0, w * i / 3, h, line);
                c.drawLine(0, h * i / 3, w, h * i / 3, line);
            }
        }
        if (fx >= 0) {
            line.setColor(0xFF4CAF50);
            line.setStrokeWidth(6);
            float s = w / 10;
            c.drawRect(fx * w - s, fy * h - s, fx * w + s, fy * h + s, line);
        }
    }
}
