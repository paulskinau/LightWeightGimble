package com.lightweight.gimbal;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Cheat sheet for the handle: a drawing with numbered controls and what each one does. */
final class Guide extends View {
    private static final String TEXT =
            "1  Joystick\n"
            + "Pans and tilts the phone.\n\n"
            + "2  Zoom slider, left of the joystick\n"
            + "Push + or - to zoom.\n\n"
            + "3  M / power, top of the right column\n"
            + "Once: next follow mode (follow, tilt lock, FPV, SpinShot)\n"
            + "Three times: standby (any button wakes it)\n"
            + "Hold: power on or off\n\n"
            + "4  Shutter (solid dot), middle of the right column\n"
            + "Takes a photo, or starts and stops recording.\n\n"
            + "5  Switch (circling arrows), bottom of the right column\n"
            + "Once: front or rear camera\n"
            + "Twice: rotate between landscape and portrait\n\n"
            + "6  Trigger, back of the handle under your index finger\n"
            + "Once: face tracking on or off\n"
            + "Twice: recenter\n"
            + "Hold: lock, so the gimbal ignores handle movement\n"
            + "Press, then hold: follow faster\n\n"
            + "Reset Bluetooth: hold Switch, Shutter and Trigger together for over a second.";

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private Guide(Context c) { super(c); }

    static void show(Context c) {
        LinearLayout page = new LinearLayout(c);
        page.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(16 * c.getResources().getDisplayMetrics().density);
        page.setPadding(pad, pad, pad, pad);
        page.addView(new Guide(c), new LinearLayout.LayoutParams(-1, -2));
        TextView text = new TextView(c);
        text.setText(TEXT);
        text.setTextSize(14);
        page.addView(text);
        ScrollView scroll = new ScrollView(c);
        scroll.addView(page);
        new AlertDialog.Builder(c)
                .setTitle("Gimbal buttons")
                .setView(scroll)
                .setPositiveButton("Done", null)
                .show();
    }

    // The drawing is laid out on a 300 x 270 grid and scaled to the width.
    @Override
    protected void onMeasure(int w, int h) {
        int width = MeasureSpec.getSize(w);
        setMeasuredDimension(width, width * 270 / 300);
    }

    @Override
    protected void onDraw(Canvas c) {
        float s = getWidth() / 300f;
        c.scale(s, s);

        // Face of the handle, seen with the joystick towards you.
        label(c, "FACING YOU", 100, 12);
        box(c, 50, 34, 150, 262, 28);
        box(c, 72, 44, 128, 58, 6);      // status lights
        circle(c, 92, 100, 18);          // joystick
        circle(c, 92, 100, 9);
        box(c, 58, 82, 70, 120, 5);      // zoom slider
        label(c, "+", 64, 95);
        label(c, "-", 64, 114);
        circle(c, 130, 76, 11);          // M
        label(c, "M", 130, 80);
        circle(c, 130, 104, 11);         // shutter
        dot(c, 130, 104, 5);
        circle(c, 130, 132, 11);         // switch
        label(c, "⟳", 130, 136);

        marker(c, 1, 92, 165, 92, 118, "Joystick");
        marker(c, 2, 20, 150, 62, 120, "Zoom");
        marker(c, 3, 166, 50, 138, 68, "M");
        marker(c, 4, 172, 104, 141, 104, "Shutter");
        marker(c, 5, 166, 160, 138, 140, "Switch");

        // Side view, showing the trigger on the far side from the buttons.
        label(c, "FROM THE SIDE", 245, 12);
        box(c, 224, 34, 262, 262, 16);
        box(c, 215, 66, 224, 126, 3);    // buttons face
        box(c, 262, 74, 278, 116, 6);    // trigger
        label(c, "buttons", 196, 92);
        marker(c, 6, 276, 150, 272, 116, "Trigger");
    }

    private void box(Canvas c, float l, float t, float r, float b, float round) {
        stroke();
        c.drawRoundRect(l, t, r, b, round, round, paint);
    }

    private void circle(Canvas c, float x, float y, float r) {
        stroke();
        c.drawCircle(x, y, r, paint);
    }

    private void dot(Canvas c, float x, float y, float r) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xFFDDDDDD);
        c.drawCircle(x, y, r, paint);
    }

    private void stroke() {
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.5f);
        paint.setColor(0xFFBBBBBB);
    }

    private void label(Canvas c, String s, float x, float y) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xFFDDDDDD);
        paint.setTextSize(11);
        paint.setTextAlign(Paint.Align.CENTER);
        c.drawText(s, x, y, paint);
    }

    /** A numbered, named tag at x,y with a leader line to the control at tx,ty. */
    private void marker(Canvas c, int n, float x, float y, float tx, float ty, String name) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1);
        paint.setColor(0xFFFFC107);
        c.drawLine(x, y, tx, ty, paint);
        paint.setStyle(Paint.Style.FILL);
        c.drawCircle(x, y, 9, paint);
        paint.setColor(0xFF000000);
        paint.setTextSize(12);
        paint.setTextAlign(Paint.Align.CENTER);
        c.drawText(String.valueOf(n), x, y + 4, paint);
        label(c, name, x, y + 21);
    }
}
