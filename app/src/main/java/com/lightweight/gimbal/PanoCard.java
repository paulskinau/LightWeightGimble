package com.lightweight.gimbal;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

/**
 * The notice that says what a 360 photo is doing, made to be read from across a room: it covers
 * the preview, has a colour for each stage and very large text. It can beep as well, because while
 * the gimbal turns the screen often faces away from whoever is waiting.
 */
final class PanoCard extends FrameLayout {
    static final int WAIT = 0xF2B45309, BUSY = 0xF2B71C1C, STITCH = 0xF20D47A1,
            DONE = 0xF21B5E20, OFF = 0xF2303030;

    /** The square holding the words. Turn this, not the card, as the phone turns. */
    final LinearLayout words;
    private final TextView title, big, detail;
    private final ProgressBar bar;
    private ToneGenerator tones;
    /** Whether to beep: only if asked for in Settings. */
    boolean sounds;

    PanoCard(Context c) {
        super(c);
        float dp = c.getResources().getDisplayMetrics().density;
        int side = c.getResources().getDisplayMetrics().widthPixels - Math.round(8 * dp);
        words = new LinearLayout(c);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setGravity(Gravity.CENTER);
        int pad = Math.round(12 * dp);
        words.setPadding(pad, pad, pad, pad);
        title = line(1.3f, 72);
        big = line(3.5f, 300);
        detail = line(1.5f, 44);
        bar = new ProgressBar(c, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        bar.setProgressTintList(ColorStateList.valueOf(Color.WHITE));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(Color.BLACK));
        bar.setScaleY(3); // the platform's bar is a thin line
        LinearLayout.LayoutParams wide = new LinearLayout.LayoutParams(-1, Math.round(32 * dp));
        wide.topMargin = pad;
        words.addView(bar, wide);
        addView(words, new LayoutParams(side, side, Gravity.CENTER));
        setVisibility(GONE);
    }

    /** A line that takes its share of the square and is as large as will fit in it. */
    private TextView line(float share, int largest) {
        TextView t = new TextView(getContext());
        t.setTextColor(Color.WHITE);
        t.setGravity(Gravity.CENTER);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setIncludeFontPadding(false);
        t.setMaxLines(2);
        t.setAutoSizeTextTypeUniformWithConfiguration(14, largest, 2, TypedValue.COMPLEX_UNIT_DIP);
        words.addView(t, new LinearLayout.LayoutParams(-1, 0, share));
        return t;
    }

    /**
     * @param colour of the background, which tells the stage from a distance
     * @param huge the countdown, the time left or a tick
     * @param progress 0 to 1, or negative for no bar
     */
    void show(int colour, String heading, String huge, String text, double progress) {
        setBackgroundColor(colour);
        title.setText(heading);
        big.setText(huge);
        detail.setText(text);
        bar.setVisibility(progress < 0 ? View.INVISIBLE : View.VISIBLE);
        bar.setProgress((int) Math.round(progress * 1000));
        setVisibility(VISIBLE);
    }

    void hide() { setVisibility(GONE); }

    void beep(int tone) {
        if (!sounds) return;
        try {
            if (tones == null) tones = new ToneGenerator(AudioManager.STREAM_MUSIC, 100);
            tones.startTone(tone);
        } catch (RuntimeException e) {
            tones = null; // no sound to be had; the card still says it all
        }
    }

    void release() {
        if (tones != null) tones.release();
        tones = null;
    }
}
