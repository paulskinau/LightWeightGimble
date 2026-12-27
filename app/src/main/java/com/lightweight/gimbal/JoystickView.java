package com.lightweight.gimbal;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;

/** Reports x (right positive) and y (up positive) in -1..1; 0,0 on release. */
final class JoystickView extends View {
    interface Listener { void moved(float x, float y, boolean held); }

    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint knob = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Listener listener;
    private float x, y;

    JoystickView(Context c, Listener l) {
        super(c);
        listener = l;
        ring.setColor(0xFF666666);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(6);
        knob.setColor(0xFF2196F3);
    }

    private float radius() { return Math.min(getWidth(), getHeight()) * 0.38f; }

    @Override
    protected void onDraw(Canvas c) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f, r = radius();
        c.drawCircle(cx, cy, r, ring);
        c.drawCircle(cx + x * r, cy - y * r, r * 0.28f, knob);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int a = e.getActionMasked();
        boolean held = a != MotionEvent.ACTION_UP && a != MotionEvent.ACTION_CANCEL;
        if (held) {
            float r = radius();
            x = (e.getX() - getWidth() / 2f) / r;
            y = (getHeight() / 2f - e.getY()) / r;
            float len = (float) Math.hypot(x, y);
            if (len > 1) {
                x /= len;
                y /= len;
            }
            getParent().requestDisallowInterceptTouchEvent(true);
        } else {
            x = y = 0;
        }
        invalidate();
        listener.moved(x, y, held);
        return true;
    }
}
