package com.lightweight.gimbal;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.MediaController;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;

/** Shows one photo or video, with delete and (for videos) trim. 360 photos can be looked around in. */
public final class ViewActivity extends Activity {
    static final String VIDEO = "video";

    private Uri uri;
    private VideoView player;
    private LinearLayout trimPanel;
    private TextView range;
    private SeekBar start, end;
    private Button save;
    private SphereView round; // for a 360 photo

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        uri = getIntent().getData();
        boolean video = getIntent().getBooleanExtra(VIDEO, false);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);
        root.setFitsSystemWindows(true);
        FrameLayout stage = new FrameLayout(this);
        root.addView(stage, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout buttons = new LinearLayout(this);
        buttons.setGravity(Gravity.CENTER);

        if (video) {
            showVideo(stage);
            trimPanel = trimPanel();
            root.addView(trimPanel);
            button(buttons, "Trim", v -> trimPanel.setVisibility(
                    trimPanel.getVisibility() == View.GONE ? View.VISIBLE : View.GONE));
        } else {
            showPhoto(stage);
            showRound(stage, buttons);
        }
        button(buttons, "Delete", v -> confirmDelete());
        root.addView(buttons);
        setContentView(root);
    }

    private void showPhoto(FrameLayout stage) {
        ImageView image = new ImageView(this);
        stage.addView(image, new FrameLayout.LayoutParams(-1, -1));
        ImageDecoder.Source file = ImageDecoder.createSource(getContentResolver(), uri);
        new Thread(() -> {
            try {
                Bitmap photo = ImageDecoder.decodeBitmap(file, (decoder, info, source) -> {
                    // About screen size is enough; photos are far bigger.
                    int big = Math.max(info.getSize().getWidth(), info.getSize().getHeight());
                    decoder.setTargetSampleSize(Math.max(1, big / 2000));
                });
                runOnUiThread(() -> image.setImageBitmap(photo));
            } catch (IOException | RuntimeException e) {
                runOnUiThread(() -> toast("Could not open the photo"));
            }
        }).start();
    }

    /** A 360 photo opens to be looked around in, over the flat picture of the whole of it. */
    private void showRound(FrameLayout stage, LinearLayout buttons) {
        Sphere sphere;
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            sphere = Sphere.read(in);
        } catch (IOException | RuntimeException e) {
            Log.w("Gimbal", "Could not read " + uri, e);
            return;
        }
        if (sphere == null) return;
        Button flat = button(buttons, "Flat view", null);
        round = new SphereView(this, uri, sphere, () -> {
            toast("Could not show this photo in 360");
            round.setVisibility(View.GONE);
            flat.setVisibility(View.GONE);
        });
        stage.addView(round, new FrameLayout.LayoutParams(-1, -1));
        flat.setOnClickListener(v -> {
            boolean back = round.getVisibility() == View.GONE;
            round.setVisibility(back ? View.VISIBLE : View.GONE);
            flat.setText(back ? "Flat view" : "360 view");
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (round != null) round.onResume();
    }

    @Override
    protected void onPause() {
        if (round != null) round.onPause();
        super.onPause();
    }

    private void showVideo(FrameLayout stage) {
        player = new VideoView(this);
        stage.addView(player, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        MediaController controls = new MediaController(this);
        controls.setAnchorView(stage);
        player.setMediaController(controls);
        player.setVideoURI(uri);
        player.setOnPreparedListener(mp -> {
            int duration = mp.getDuration();
            boolean first = !save.isEnabled() && end.getProgress() == 0;
            start.setMax(duration);
            end.setMax(duration);
            if (first) end.setProgress(duration); // not on coming back, which would lose the choice
            label();
            player.seekTo(1); // show the first frame instead of black
        });
    }

    // ---- trim ----

    private LinearLayout trimPanel() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setVisibility(View.GONE);
        range = new TextView(this);
        range.setGravity(Gravity.CENTER);
        panel.addView(range);
        start = slider(panel, "Start");
        end = slider(panel, "End");
        save = new Button(this);
        save.setText("Save trimmed copy");
        save.setEnabled(false);
        save.setOnClickListener(v -> trim());
        panel.addView(save, new LinearLayout.LayoutParams(-1, -2));
        return panel;
    }

    private SeekBar slider(LinearLayout panel, String name) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView label = new TextView(this);
        label.setText(name);
        label.setGravity(Gravity.CENTER);
        row.addView(label, new LinearLayout.LayoutParams(dp(48), -2));
        SeekBar bar = new SeekBar(this);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar b, int ms, boolean fromUser) {
                if (!fromUser) return;
                player.pause();
                player.seekTo(ms);
                label();
            }
            @Override public void onStartTrackingTouch(SeekBar b) {}
            @Override public void onStopTrackingTouch(SeekBar b) {}
        });
        row.addView(bar, new LinearLayout.LayoutParams(0, dp(40), 1));
        panel.addView(row);
        return bar;
    }

    private void label() {
        int length = end.getProgress() - start.getProgress();
        range.setText(time(start.getProgress()) + " to " + time(end.getProgress()));
        save.setEnabled(length >= 500);
    }

    private static String time(int ms) {
        return String.format(Locale.US, "%d:%04.1f", ms / 60000, ms % 60000 / 1000f);
    }

    private void trim() {
        player.pause();
        save.setEnabled(false);
        save.setText("Saving...");
        long from = start.getProgress() * 1000L, to = end.getProgress() * 1000L;
        new Thread(() -> {
            boolean ok = Trimmer.trim(getApplicationContext(), uri, from, to);
            runOnUiThread(() -> {
                save.setText("Save trimmed copy");
                label();
                toast(ok ? "Saved as a new video" : "Could not trim this video");
                if (ok) finish();
            });
        }).start();
    }

    // ---- delete ----

    private void confirmDelete() {
        new AlertDialog.Builder(this)
                .setMessage("Delete this " + (player == null ? "photo" : "video") + "? This cannot be undone.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete", (dialog, i) -> delete())
                .show();
    }

    private void delete() {
        if (player != null) player.stopPlayback();
        try {
            getContentResolver().delete(uri, null, null);
            finish();
        } catch (SecurityException e) {
            toast("Android would not let the app delete this file");
        }
    }

    private Button button(LinearLayout row, String text, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(text);
        b.setOnClickListener(click);
        row.addView(b, new LinearLayout.LayoutParams(0, -2, 1));
        return b;
    }

    private void toast(String text) { Toast.makeText(this, text, Toast.LENGTH_SHORT).show(); }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
}
