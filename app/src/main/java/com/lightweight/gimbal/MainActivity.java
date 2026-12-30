package com.lightweight.gimbal;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.GradientDrawable;
import android.media.ToneGenerator;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.OrientationEventListener;
import android.view.ScaleGestureDetector;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * The camera screen. It stays in portrait and turns its labels as the phone turns,
 * so rotating the gimbal never restarts the camera or drops the connection.
 */
@SuppressLint({"SetTextI18n", "ClickableViewAccessibility"})
public final class MainActivity extends Activity implements Camera.Listener, TextureView.SurfaceTextureListener {
    private static final String[] PERMISSIONS = {
        Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO,
        Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT,
        Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION };
    private static final int PHOTO = 0, PORTRAIT = 1, VIDEO = 2, TIMELAPSE = 3, MOTION = 4, PANO = 5;
    private static final String[] MODES = { "PHOTO", "PORTRAIT", "VIDEO", "TIMELAPSE", "MOTION", "360" };
    private static final int[] MOTION_SECONDS = { 30, 60, 300, 600, 1800 };
    private static final String[] MOTION_LENGTHS = { "30 sec", "1 min", "5 min", "10 min", "30 min" };
    private static final int[] SPEEDS = { 15, 30, 60 };
    private static final String[] SPEED_NAMES = { "Slow", "Medium", "Fast" };
    private static final int COUNTDOWN = 5;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<View> turning = new ArrayList<>();
    private Camera camera;
    private Gimbal gimbal;
    private SharedPreferences prefs;
    private TextureView preview;
    private Overlay overlay;
    private OrientationEventListener orientation;
    private TextView status, clock, qualityButton, zoomButton, trackButton, speedButton,
            modeButton, shutter, lightButton, gridButton, recenterButton, startButton, endButton;
    private LinearLayout motionRow;
    private Motion motion;
    private Panorama panorama;
    private boolean wideBefore, frontBefore, panoAll;
    private PanoCard panoCard;
    private int countdown;                 // seconds still to go, 0 when not counting down
    private int panoTaken, panoShots;
    private long panoStarted, stitchStarted, panoPressed;
    private double panoProgress;
    private AtomicBoolean stitching;       // the stop flag of the stitching under way, or null
    private boolean calibrating;           // the 360 under way is for measuring the cameras
    private double[] motionStart, motionEnd;
    private int motionLength = 1;
    private TextView wideButton;
    private Meta meta;
    private View joystick;
    private int mode = VIDEO, speed, turns;
    private boolean tracking, joystickHeld, invertPan, invertTilt;
    private long started, lastFace, lastFaceLog;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getPreferences(MODE_PRIVATE);
        speed = prefs.getInt("speed", 1);
        invertPan = prefs.getBoolean("invertPan", false);
        invertTilt = prefs.getBoolean("invertTilt", false);
        meta = new Meta(this, prefs);
        motion = new Motion(main, motionHost);
        panorama = new Panorama(main, panoHost);
        camera = new Camera(this, main, this, meta);
        camera.stabilise = prefs.getBoolean("stabilise", true);
        gimbal = new Gimbal(this, main, this::showStatus);
        gimbal.trigger = () -> setTracking(!tracking);
        gimbal.doubleTrigger = this::recenter;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        build();
        WindowInsetsController bars = getWindow().getInsetsController();
        if (bars != null) {
            bars.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            bars.hide(WindowInsets.Type.systemBars());
        }
        orientation = new OrientationEventListener(this) {
            @Override
            public void onOrientationChanged(int degrees) {
                if (degrees == ORIENTATION_UNKNOWN) return;
                int r = ((degrees + 45) / 90 * 90) % 360;
                // Require a clear tilt before switching, so it does not flicker at 45 degrees.
                int off = Math.abs((degrees - r + 540) % 360 - 180);
                if (r != camera.rotation && off < 30) rotate(r);
            }
        };
        if (!missing().isEmpty()) requestPermissions(missing().toArray(new String[0]), 1);
    }

    /** Debug builds only: adb shell am start -n .../.MainActivity --es raw "02 04 00 04 14 ..." */
    @Override
    protected void onNewIntent(android.content.Intent i) {
        super.onNewIntent(i);
        String raw = i.getStringExtra("raw");
        boolean debug = (getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0;
        if (debug && raw != null) gimbal.raw(raw);
    }

    private List<String> missing() {
        List<String> out = new ArrayList<>();
        for (String p : PERMISSIONS) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) out.add(p);
        }
        return out;
    }

    private boolean has(String p) { return checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED; }

    // ---- layout ----

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private void build() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        // The preview keeps the camera's 16:9 shape.
        FrameLayout frame = new FrameLayout(this) {
            @Override
            protected void onMeasure(int w, int h) {
                int width = MeasureSpec.getSize(w), height = MeasureSpec.getSize(h);
                if (width * 16 > height * 9) width = height * 9 / 16;
                else height = width * 16 / 9;
                super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
            }
        };
        preview = new TextureView(this);
        preview.setSurfaceTextureListener(this);
        overlay = new Overlay(this);
        overlay.grid = prefs.getBoolean("grid", false);
        frame.addView(preview);
        frame.addView(overlay);
        ScaleGestureDetector pinch = new ScaleGestureDetector(this,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector d) {
                setZoom(camera.zoom * d.getScaleFactor());
                return true;
            }
        });
        overlay.setOnTouchListener((v, e) -> {
            pinch.onTouchEvent(e);
            if (e.getActionMasked() == MotionEvent.ACTION_UP && e.getEventTime() - e.getDownTime() < 200) {
                focus(e.getX() / v.getWidth(), e.getY() / v.getHeight());
            }
            return true;
        });
        root.addView(frame, new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL));

        LinearLayout top = new LinearLayout(this);
        top.setPadding(dp(8), dp(28), dp(8), 0);
        status = chip(top, "", null);
        clock = chip(top, "", null);
        qualityButton = chip(top, camera.quality.label, v -> nextQuality());
        lightButton = chip(top, "Light", v -> {
            camera.torch = !camera.torch;
            camera.apply();
            mark((TextView) v, camera.torch);
        });
        chip(top, "Gallery", v -> {
            cancelCapture("360 photo stopped");
            if (camera.recording) {
                message("Stop recording first");
                return;
            }
            drive(0, 0);
            startActivity(new Intent(this, GalleryActivity.class));
        });
        gridButton = chip(top, "Grid", v -> {
            overlay.grid = !overlay.grid;
            prefs.edit().putBoolean("grid", overlay.grid).apply();
            overlay.invalidate();
            mark((TextView) v, overlay.grid);
        });
        mark(gridButton, overlay.grid);
        // Tall enough for the longest label to stand on its end without being cut off.
        for (int i = 0; i < top.getChildCount(); i++) {
            TextView t = (TextView) top.getChildAt(i);
            t.setGravity(Gravity.CENTER);
            t.setMinHeight(dp(96));
        }
        root.addView(top, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setPadding(dp(8), 0, dp(8), dp(20));

        LinearLayout stickRow = new LinearLayout(this);
        stickRow.setGravity(Gravity.BOTTOM);
        LinearLayout left = column();
        trackButton = chip(left, "Track face", v -> setTracking(!tracking));
        speedButton = chip(left, SPEED_NAMES[speed], v -> {
            speed = (speed + 1) % SPEEDS.length;
            prefs.edit().putInt("speed", speed).apply();
            speedButton.setText(SPEED_NAMES[speed]);
        });
        wideButton = chip(left, "Wide", v -> toggleWide());
        zoomButton = chip(left, "1.0x", v -> {
            float next = camera.zoom < 1.9f ? 2 : camera.zoom < 3.9f ? 4 : 1;
            setZoom(next);
        });
        // These are stacked closely and turn with the phone, so each needs as much height as width.
        for (int i = 0; i < left.getChildCount(); i++) {
            TextView t = (TextView) left.getChildAt(i);
            t.setGravity(Gravity.CENTER);
            t.setMinWidth(dp(80));
            t.setMinHeight(dp(80));
        }
        stickRow.addView(left);
        stickRow.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        joystick = new JoystickView(this, (x, y, held) -> {
            joystickHeld = held;
            // Turn the stick with the phone, so "up" stays up when held sideways.
            int r = camera.rotation;
            float right = r == 90 ? y : r == 180 ? -x : r == 270 ? -y : x;
            float up = r == 90 ? -x : r == 180 ? -y : r == 270 ? x : y;
            drive(right * SPEEDS[speed], up * SPEEDS[speed]);
        });
        stickRow.addView(joystick, new LinearLayout.LayoutParams(dp(150), dp(150)));
        bottom.addView(stickRow);

        motionRow = new LinearLayout(this);
        startButton = action(motionRow, "Set start", v -> setPoint(true));
        endButton = action(motionRow, "Set end", v -> setPoint(false));
        action(motionRow, MOTION_LENGTHS[motionLength], v -> {
            if (motion.running()) return;
            motionLength = (motionLength + 1) % MOTION_SECONDS.length;
            ((TextView) v).setText(MOTION_LENGTHS[motionLength]);
        });
        motionRow.setVisibility(View.GONE);
        bottom.addView(motionRow);

        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        modeButton = action(row, MODES[mode], v -> {
            if (camera.recording || stitching != null) return; // stitching owns the red button
            setMode((mode + 1) % MODES.length);
        });
        recenterButton = action(row, "Recenter", v -> recenter());
        shutter = new TextView(this);
        shutter.setOnClickListener(v -> shutter());
        row.addView(shutter, new LinearLayout.LayoutParams(dp(72), dp(72)));
        action(row, "Flip", v -> flip());
        action(row, "Settings", v -> settings());
        bottom.addView(row);
        root.addView(bottom, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));

        panoCard = new PanoCard(this);
        panoCard.sounds = prefs.getBoolean("panoBeeps", false);
        panoCard.setOnClickListener(v -> {
            if (!panoBusy()) panoCard.hide();
        });
        // Everything but the row with the red button, which must stay in reach to stop.
        FrameLayout.LayoutParams whole = new FrameLayout.LayoutParams(-1, -1);
        whole.bottomMargin = dp(100);
        root.addView(panoCard, whole);
        turning.add(panoCard.words);

        setContentView(root);
        showControls();
        styleShutter();
        showStatus();
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private TextView label(String s, View.OnClickListener l) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(Color.WHITE);
        t.setTextSize(13);
        t.setGravity(Gravity.CENTER);
        t.setShadowLayer(4, 0, 0, Color.BLACK);
        if (l != null) t.setOnClickListener(l);
        return t;
    }

    private TextView chip(ViewGroup parent, String s, View.OnClickListener l) {
        TextView t = label(s, l);
        t.setMinWidth(dp(64));
        t.setPadding(dp(6), dp(10), dp(6), dp(10));
        parent.addView(t, new LinearLayout.LayoutParams(-2, -2));
        if (l != null) turning.add(t);
        return t;
    }

    private TextView action(LinearLayout row, String s, View.OnClickListener l) {
        TextView t = label(s, l);
        row.addView(t, new LinearLayout.LayoutParams(0, dp(64), 1));
        turning.add(t);
        return t;
    }

    private void mark(TextView t, boolean on) { t.setTextColor(on ? 0xFFFFC107 : Color.WHITE); }

    private void styleShutter() {
        GradientDrawable d = new GradientDrawable();
        d.setStroke(dp(4), Color.WHITE);
        d.setColor(mode == PHOTO || mode == PORTRAIT ? Color.WHITE : 0xFFE53935);
        // Square means "press to stop".
        d.setCornerRadius(camera.recording || panoBusy() ? dp(14) : dp(36));
        shutter.setBackground(d);
    }

    private void rotate(int r) {
        camera.rotation = r;
        float target = -r;
        for (View v : turning) {
            float from = v.getRotation();
            // Take the short way round.
            float delta = ((target - from) % 360 + 540) % 360 - 180;
            v.animate().rotation(from + delta).setDuration(150).start();
        }
    }

    private void showStatus() {
        if (status == null) return;
        // The gimbal's idea of straight ahead may differ after reconnecting.
        if (!gimbal.ready) {
            motion.cancel("Lost the gimbal");
            cancelCapture("Lost the gimbal");
            clearPoints();
        }
        status.setText(gimbal.ready
                ? "Gimbal" + (gimbal.battery >= 0 ? " " + gimbal.battery + "%" : " ok")
                : "No gimbal");
        status.setTextColor(gimbal.ready ? 0xFF4CAF50 : 0xFFAAAAAA);
    }

    // ---- actions ----

    private void setMode(int next) {
        motion.cancel("Motion timelapse stopped");
        cancelCapture("360 photo stopped");
        boolean leavingPano = mode == PANO && next != PANO;
        if (leavingPano && !panoBusy()) panoCard.hide();
        // Skip portrait on phones that do not offer it.
        if (next == PORTRAIT && camera.portraitId() == null) next = VIDEO;
        mode = next;
        motionRow.setVisibility(mode == MOTION ? View.VISIBLE : View.GONE);
        modeButton.setText(MODES[mode]);
        styleShutter();
        if (mode == PANO) enterPano();
        else if (leavingPano) lens(frontBefore, wideBefore);
        boolean portrait = mode == PORTRAIT;
        if (camera.portrait == portrait) return;
        camera.portrait = portrait;
        wideOff();
        if (portrait && camera.front) {
            camera.front = false;
            message("Portrait uses the rear camera");
        }
        camera.zoom = 1;
        zoomButton.setText("1.0x");
        overlay.face(-1, -1);
        drive(0, 0);
        openCamera();
    }

    private void recenter() {
        motion.cancel("Motion timelapse stopped");
        cancelCapture("360 photo stopped");
        setTracking(false); // it would steer straight off again
        gimbal.recenter();
    }

    // ---- 360 photo ----

    /** The rear camera, on its widest lens so that fewer pictures are needed. */
    private void enterPano() {
        setTracking(false);
        wideBefore = camera.wide;
        frontBefore = camera.front;
        if (camera.front) message("360 uses the rear camera");
        lens(false, camera.wideId() != null);
    }

    /** Switches to the given camera and lens, unzoomed. */
    private void lens(boolean front, boolean wide) {
        if (camera.front == front && camera.wide == wide && camera.zoom == 1) return;
        camera.front = front;
        camera.wide = wide;
        camera.zoom = 1;
        mark(wideButton, wide);
        showZoom();
        overlay.face(-1, -1);
        drive(0, 0);
        openCamera();
    }

    private String timing(String key) { return panoAll ? key + "All" : key; }

    private boolean panoBusy() { return countdown != 0 || panorama != null && panorama.running() || stitching != null; }

    /** The red button: starts a countdown, or stops whatever stage the 360 photo has reached. */
    private void panoShutter() {
        // One press of a handle button must not both start and stop.
        long now = SystemClock.elapsedRealtime();
        if (now - panoPressed < 600) return;
        panoPressed = now;
        if (countdown > 0 || panorama.running()) {
            cancelCapture("360 photo stopped");
        } else if (stitching != null) {
            if (stitching.get()) return;
            stitching.set(true);
            main.removeCallbacks(panoTick);
            panoCard.beep(ToneGenerator.TONE_PROP_NACK);
            panoCard.show(PanoCard.OFF, "STOPPING", "\u25a0",
                    calibrating ? "Nothing will change" : "Will not be saved", -1);
        } else if (gimbal.angles() == null) {
            message("Connect the gimbal first");
        } else {
            calibrating = false;
            countToPano();
        }
    }

    private void countToPano() {
        setTracking(false);
        panoAll = calibrating || prefs.getBoolean("panoAll", true); // measuring needs both cameras
        // Longer for the whole sphere: there is nowhere in sight of either camera to stay.
        countdown = panoAll ? COUNTDOWN * 2 : COUNTDOWN;
        styleShutter();
        countDown.run();
    }

    private Calibration calibration() { return Calibration.read(prefs.getString("calibration", null)); }

    /** What has been measured about the cameras, measuring them, and going back to the default. */
    private void cameras() {
        Calibration known = calibration();
        String now = known.measured
                ? "Calibrated " + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                        .format(new Date(prefs.getLong("calibratedAt", 0))) + ".\n" + known.summary()
                : "Default: 360 photos start from what the phone says about its cameras.";
        AlertDialog.Builder dialog = new AlertDialog.Builder(this)
                .setTitle("Camera calibration")
                .setMessage(now + "\n\nCalibrating takes the pictures of a 360, about two minutes, and saves no "
                        + "photo. Put the gimbal where there is plenty of detail all round and nothing moving, "
                        + "then keep clear.")
                .setPositiveButton("Calibrate", (d, i) -> calibrate())
                .setNegativeButton("Close", null);
        if (known.measured) {
            dialog.setNeutralButton("Reset to default", (d, i) -> {
                prefs.edit().remove("calibration").remove("calibratedAt").apply();
                message("Back to the default");
            });
        }
        dialog.show();
    }

    private void calibrate() {
        if (camera.recording || motion.running() || panoBusy()) {
            message("Finish what is under way first");
        } else if (gimbal.angles() == null) {
            message("Connect the gimbal first");
        } else {
            // From portrait by way of video, which lets go of the blur before the wide lens is chosen.
            if (mode == PORTRAIT) setMode(VIDEO);
            if (mode != PANO) setMode(PANO);
            lens(false, camera.wideId() != null); // the lens a 360 uses, whatever was last chosen
            calibrating = true;
            countToPano();
        }
    }

    private final Runnable countDown = new Runnable() {
        @Override
        public void run() {
            panoCard.beep(ToneGenerator.TONE_PROP_BEEP);
            panoCard.show(PanoCard.WAIT, "GET CLEAR", String.valueOf(countdown),
                    calibrating ? "To calibrate\nRed button stops"
                            : panoAll ? "Behind the phone too\nRed button stops" : "Red button stops", -1);
            // countdown stays above 0 through its last second, so that the button still stops it.
            if (countdown > 1) {
                countdown--;
                main.postDelayed(this, 1000);
            } else {
                main.postDelayed(startPano, 1000);
            }
        }
    };

    /** Keeps the time left on the card up to date. */
    private final Runnable panoTick = new Runnable() {
        @Override
        public void run() {
            long now = SystemClock.elapsedRealtime();
            long stitch = prefs.getLong(stitchKey(), PanoTime.STITCH_MS * (panoAll ? 2 : 1));
            long spent = now - panoStarted, left;
            String heading, step;
            int colour;
            if (panorama.running()) {
                left = PanoTime.capturing(prefs.getLong(timing("panoCaptureMs"), PanoTime.CAPTURE_MS * (panoAll ? 2 : 1)),
                        stitch, spent, panoTaken, panoShots);
                heading = calibrating ? "CALIBRATING" : "TAKING 360";
                step = "picture " + Math.min(panoTaken + 1, panoShots) + " of " + panoShots;
                colour = PanoCard.BUSY;
            } else if (stitching != null) {
                left = stitch - (now - stitchStarted);
                heading = calibrating ? "MEASURING" : "STITCHING";
                step = "keep the app open";
                colour = PanoCard.STITCH;
            } else {
                return;
            }
            // The bar never goes backwards, even when the estimate was short.
            panoProgress = Math.max(panoProgress, Math.min(0.99, (double) spent / (spent + Math.max(1000, left))));
            long s = PanoTime.seconds(left);
            panoCard.show(colour, heading, s == 0 ? "\u2026" : String.valueOf(s),
                    (s == 0 ? "Nearly done" : "seconds left") + "\n" + step, panoProgress);
            main.postDelayed(this, 250);
        }
    };

    private final Runnable startPano = () -> {
        countdown = 0;
        double view = camera.viewAcross();
        if (gimbal.angles() == null || view <= 0) {
            panoEnded("FAILED", view <= 0 ? "The camera is not ready" : "Lost the gimbal");
            return;
        }
        gimbal.move(0, 0);
        if (!gimbal.settled()) {
            panoEnded("FAILED", "Gimbal still moving. Try again");
            return;
        }
        camera.locked = true;
        camera.apply();
        panoStarted = SystemClock.elapsedRealtime();
        panoTaken = 0;
        panoProgress = 0;
        panoCard.beep(ToneGenerator.TONE_PROP_BEEP2);
        // Measuring starts from nothing, so that one bad measurement cannot feed the next.
        Calibration known = calibrating ? new Calibration() : calibration();
        panorama.start(known.rearView(view), panoAll, known.selfieView);
        panoTick.run();
        styleShutter();
    };

    /** Stops the countdown or the picture taking; stitching carries on. */
    private void cancelCapture(String why) {
        if (countdown != 0) {
            countdown = 0;
            main.removeCallbacks(countDown);
            main.removeCallbacks(startPano);
            boolean asked = why.endsWith("stopped");
            panoEnded(asked ? "STOPPED" : "FAILED", asked ? nothing() : why);
        } else if (panorama != null) {
            panorama.cancel(why);
        }
    }

    /** Shows how it turned out. Anything but a plain stop stays up until tapped. */
    private void panoEnded(String heading, String text) {
        main.removeCallbacks(panoTick);
        main.removeCallbacks(hideCard);
        boolean saved = heading.equals("SAVED") || heading.equals("CALIBRATED");
        boolean stopped = heading.equals("STOPPED");
        panoCard.beep(saved ? ToneGenerator.TONE_PROP_ACK : ToneGenerator.TONE_PROP_NACK);
        panoCard.show(saved ? PanoCard.DONE : stopped ? PanoCard.OFF : PanoCard.BUSY, heading,
                saved ? "\u2713" : stopped ? "\u25a0" : "\u2715", text, -1);
        if (stopped) main.postDelayed(hideCard, 3000);
        styleShutter();
    }

    private String nothing() { return calibrating ? "Nothing was changed" : "Nothing was saved"; }

    private String stitchKey() { return calibrating ? "measureMs" : timing("panoStitchMs"); }

    private void measure(List<Panorama.Shot> shots, AtomicBoolean stop) {
        camera.calibrate(shots, stop, got -> {
            stitching = null;
            if (isDestroyed()) return; // nobody to tell
            if (stop.get()) {
                panoEnded("STOPPED", nothing());
            } else if (got.found == null) {
                panoEnded("FAILED", got.fault);
            } else {
                prefs.edit().putString("calibration", got.found.write())
                        .putLong("calibratedAt", System.currentTimeMillis())
                        .putLong(stitchKey(), SystemClock.elapsedRealtime() - stitchStarted).apply();
                panoEnded("CALIBRATED", "Cameras measured\nSee Settings, Cameras");
            }
        });
    }

    private void save(List<Panorama.Shot> shots, AtomicBoolean stop) {
        camera.savePanorama(shots, panoAll, calibration(), stop, saved -> {
            stitching = null;
            if (isDestroyed()) return; // nobody to tell
            if (saved) {
                prefs.edit().putLong(stitchKey(), SystemClock.elapsedRealtime() - stitchStarted).apply();
                panoEnded("SAVED", "360 photo is in the Gallery");
            } else if (stop.get()) {
                panoEnded("STOPPED", nothing());
            } else {
                panoEnded("FAILED", "Could not stitch the pictures");
            }
        });
    }

    private final Runnable hideCard = () -> {
        if (!panoBusy()) panoCard.hide();
    };

    private final Panorama.Host panoHost = new Panorama.Host() {
        @Override public double[] angles() { return gimbal.angles(); }
        @Override public void move(float pan, float tilt) { gimbal.move(pan, tilt); }
        @Override public void pan(double degrees, int ms) { gimbal.pan(degrees, ms); }
        @Override public void aim(double degrees, double up, int ms) { gimbal.aim(degrees, up, ms); }
        @Override public void recenter() { gimbal.recenter(); }
        @Override public void lock(boolean on) { camera.locked = on; camera.apply(); }
        @Override public int turn() { return camera.turn(); }
        @Override public double focal() { return camera.focalPixels(); }

        @Override
        public boolean camera(boolean front) {
            camera.copying = front;
            if (camera.front != front) lens(front, !front && camera.wideId() != null);
            return camera.focalPixels() > 0;
        }

        @Override public void shoot(Consumer<byte[]> result) { camera.grab(result); }

        @Override
        public void progress(int shot, int of) {
            panoTaken = shot;
            panoShots = of;
            if (shot > 0) panoCard.beep(ToneGenerator.TONE_PROP_PROMPT);
        }

        @Override
        public void done(List<Panorama.Shot> shots, String text) {
            camera.copying = false;
            camera.locked = false;
            camera.apply();
            if (shots == null) {
                boolean stopped = text.endsWith("stopped");
                panoEnded(stopped ? "STOPPED" : "FAILED", stopped ? nothing() : text);
                return;
            }
            stitchStarted = SystemClock.elapsedRealtime();
            prefs.edit().putLong(timing("panoCaptureMs"), stitchStarted - panoStarted).apply();
            AtomicBoolean stop = new AtomicBoolean();
            stitching = stop;
            if (calibrating) measure(shots, stop);
            else save(shots, stop);
            panoTick.run();
            styleShutter();
        }
    };

    // ---- motion timelapse ----

    private void setPoint(boolean start) {
        if (motion.running()) return;
        double[] at = gimbal.angles();
        if (at == null) {
            message("Connect the gimbal first");
            return;
        }
        if (!gimbal.settled()) {
            message("Hold still a second, then tap again");
            return;
        }
        if (start) motionStart = at;
        else motionEnd = at;
        mark(start ? startButton : endButton, true);
        message(start ? "Start point saved" : "End point saved");
    }

    private void clearPoints() {
        motionStart = motionEnd = null;
        mark(startButton, false);
        mark(endButton, false);
    }

    private void motionShutter() {
        if (motion.running()) {
            motion.cancel("Motion timelapse stopped");
        } else if (motionStart == null || motionEnd == null) {
            message("Aim, then tap Set start and Set end");
        } else if (gimbal.angles() == null) {
            message("Connect the gimbal first");
        } else if (!camera.recording) {
            setTracking(false);
            gimbal.move(0, 0);
            clock.setText("To start");
            motion.start(motionStart, motionEnd, MOTION_SECONDS[motionLength]);
        }
    }

    private final Motion.Host motionHost = new Motion.Host() {
        @Override public double[] angles() { return gimbal.angles(); }
        @Override public void move(float pan, float tilt) { gimbal.move(pan, tilt); }
        @Override public boolean recording() { return camera.recording; }

        @Override
        public boolean record() {
            if (!camera.startRecording(3)) return false;
            started = SystemClock.elapsedRealtime();
            tick.run();
            styleShutter();
            return true;
        }

        @Override
        public void done(String text) {
            if (camera.recording) camera.stopRecording();
            clock.setText("");
            styleShutter();
            message(text);
        }
    };

    private void shutter() {
        if (mode == MOTION) {
            motionShutter();
            return;
        }
        if (mode == PANO) {
            panoShutter();
            return;
        }
        if (mode == PORTRAIT) {
            if (preview.isAvailable()) camera.savePreview(preview.getBitmap(1080, 1920));
            return; // a still, so do not fall through to recording
        } else if (mode == PHOTO) {
            camera.photo();
            return;
        }
        if (camera.recording) {
            camera.stopRecording();
        } else {
            if (mode == VIDEO && !has(Manifest.permission.RECORD_AUDIO)) {
                message("Allow the microphone to record video");
                return;
            }
            if (camera.startRecording(mode == TIMELAPSE ? 3 : 0)) {
                started = SystemClock.elapsedRealtime();
                tick.run();
            }
        }
        styleShutter();
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!camera.recording) {
                clock.setText("");
                styleShutter();
                return;
            }
            long s = (SystemClock.elapsedRealtime() - started) / 1000;
            clock.setText(String.format(Locale.ROOT, "REC %02d:%02d", s / 60, s % 60));
            clock.setTextColor(0xFFFF5252);
            main.postDelayed(this, 250);
        }
    };

    private void flip() {
        if (camera.recording || !preview.isAvailable()) return;
        if (mode == PORTRAIT) {
            message("Portrait uses the rear camera");
            return;
        }
        if (mode == PANO) {
            message("360 uses the rear camera");
            return;
        }
        camera.front = !camera.front;
        wideOff();
        camera.zoom = 1;
        camera.torch = false;
        zoomButton.setText("1.0x");
        overlay.face(-1, -1);
        drive(0, 0);
        camera.open(preview.getSurfaceTexture());
    }

    private void nextQuality() {
        if (camera.recording) return;
        List<Camera.Quality> list = camera.supported();
        camera.quality = list.get((list.indexOf(camera.quality) + 1) % list.size());
        camera.wanted = camera.quality;
        qualityButton.setText(camera.quality.label);
    }

    private void setZoom(float z) {
        if (mode == PANO) return; // the pictures are planned for the whole lens
        camera.zoom = Math.max(1, Math.min(z, camera.maxZoom()));
        showZoom();
        camera.apply();
    }

    private void showZoom() {
        zoomButton.setText(String.format(Locale.ROOT, "%.1fx", camera.shownZoom()));
    }

    /** Switches the ultra-wide lens on or off. Only this button does; zooming never changes lens. */
    private void toggleWide() {
        if (camera.recording || countdown != 0 || panorama.running() || !preview.isAvailable()) return;
        if (camera.front || camera.portrait) {
            message("Wide uses the rear camera, outside portrait mode");
            return;
        }
        camera.wide = !camera.wide;
        camera.zoom = 1;
        mark(wideButton, camera.wide);
        showZoom();
        overlay.face(-1, -1);
        drive(0, 0);
        camera.open(preview.getSurfaceTexture());
        qualityButton.setText(camera.quality.label);
    }

    /** Leaves wide, for the cameras that have no ultra-wide lens. */
    private void wideOff() {
        camera.wide = false;
        mark(wideButton, false);
    }

    // ---- settings ----

    // Each on-screen control that can be hidden: its preference key and its name in the list.
    private static final String[] HIDEABLE = {
        "joystick", "track", "speed", "zoom", "wide", "recenter", "light", "grid" };
    private static final String[] SETTINGS = {
        "On-screen joystick", "Track face button", "Speed button", "Zoom button", "Wide lens button",
        "Recenter button", "Light button", "Grid button", "Invert pan", "Invert tilt",
        "Save location in photos and videos", "Video stabilisation (rear camera)",
        "360: sky and ground (off: one strip)", "360: beeps" };

    private boolean shown(String key) { return prefs.getBoolean("show_" + key, !key.equals("joystick")); }

    private void showControls() {
        View[] views = { joystick, trackButton, speedButton, zoomButton, wideButton, recenterButton, lightButton, gridButton };
        for (int i = 0; i < views.length; i++) {
            // Recenter keeps its space so the shutter stays in the middle.
            int hidden = views[i] == recenterButton ? View.INVISIBLE : View.GONE;
            // No wide button on a phone without an ultra-wide lens.
            boolean there = views[i] != wideButton || camera.wideId() != null;
            views[i].setVisibility(there && shown(HIDEABLE[i]) ? View.VISIBLE : hidden);
        }
    }

    private void settings() {
        drive(0, 0);
        boolean[] on = new boolean[SETTINGS.length];
        for (int i = 0; i < HIDEABLE.length; i++) on[i] = shown(HIDEABLE[i]);
        on[HIDEABLE.length] = invertPan;
        on[HIDEABLE.length + 1] = invertTilt;
        on[HIDEABLE.length + 2] = meta.saveLocation();
        on[HIDEABLE.length + 3] = camera.stabilise;
        on[HIDEABLE.length + 4] = prefs.getBoolean("panoAll", true);
        on[HIDEABLE.length + 5] = panoCard.sounds;
        new AlertDialog.Builder(this)
                .setTitle("Settings")
                .setMultiChoiceItems(SETTINGS, on, (dialog, i, checked) -> {
                    if (i < HIDEABLE.length) {
                        prefs.edit().putBoolean("show_" + HIDEABLE[i], checked).apply();
                        showControls();
                    } else if (i == HIDEABLE.length) {
                        invertPan = checked;
                        prefs.edit().putBoolean("invertPan", checked).apply();
                    } else if (i == HIDEABLE.length + 2) {
                        prefs.edit().putBoolean(Meta.SAVE_LOCATION, checked).apply();
                        meta.start();
                    } else if (i == HIDEABLE.length + 3) {
                        camera.stabilise = checked;
                        prefs.edit().putBoolean("stabilise", checked).apply();
                        camera.apply();
                    } else if (i == HIDEABLE.length + 4) {
                        prefs.edit().putBoolean("panoAll", checked).apply();
                    } else if (i == HIDEABLE.length + 5) {
                        panoCard.sounds = checked;
                        prefs.edit().putBoolean("panoBeeps", checked).apply();
                    } else {
                        invertTilt = checked;
                        prefs.edit().putBoolean("invertTilt", checked).apply();
                    }
                })
                .setPositiveButton("Done", null)
                .setNeutralButton("Button guide", (dialog, i) -> Guide.show(this))
                .setNegativeButton("Cameras", (dialog, i) -> cameras())
                .show();
    }

    private void drive(float yaw, float pitch) {
        if (motion.running() || panorama.running()) return; // the timelapse or 360 photo is steering
        gimbal.move(invertPan ? -yaw : yaw, invertTilt ? -pitch : pitch);
    }

    private void setTracking(boolean on) {
        if (on && (countdown != 0 || panorama.running() || motion.running())) return;
        tracking = on;
        mark(trackButton, on);
        if (!on) {
            overlay.face(-1, -1);
            drive(0, 0);
        }
    }

    /** Preview point to sensor point; the screen is portrait and the front preview is mirrored. */
    private void focus(float x, float y) {
        // The front preview is mirrored and its sensor is turned the other way; the two cancel on this axis.
        if (camera.front) camera.focus(1 - y, 1 - x);
        else camera.focus(y, 1 - x);
    }

    @Override
    public void face(float x, float y) {
        if (!tracking) return;
        if (x < 0) {
            // Hold still briefly over missed detections, then stop.
            if (SystemClock.elapsedRealtime() - lastFace > 300) {
                overlay.face(-1, -1);
                if (!joystickHeld) drive(0, 0);
            }
            return;
        }
        lastFace = SystemClock.elapsedRealtime();
        if (lastFace - lastFaceLog > 1000) {
            lastFaceLog = lastFace;
            android.util.Log.i("Gimbal", "FACE " + x + " " + y + " front=" + camera.front + " rotation=" + camera.rotation);
        }
        // Back sensor is mounted at 90 degrees; the front at 270, shown mirrored.
        overlay.face(camera.front ? y : 1 - y, camera.front ? 1 - x : x);
        if (!joystickHeld) {
            float[] s = Tracker.speeds(x, y, camera.front, camera.rotation);
            drive(s[0], s[1]);
        }
    }

    @Override
    public void message(String text) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }

    // Linux key codes the handle sends that Android 13 has no name for.
    private static final int SCAN_SWITCH = 241, SCAN_ZOOM_IN = 418, SCAN_ZOOM_OUT = 419;

    /** The handle's buttons reach the phone as keyboard keys once it is paired. */
    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
            android.util.Log.i("Gimbal", "KEY " + KeyEvent.keyCodeToString(k) + " scan " + e.getScanCode()
                    + " from " + (e.getDevice() == null ? "?" : e.getDevice().getName()));
        }
        int scan = e.getScanCode();
        if (scan == SCAN_SWITCH || scan == SCAN_ZOOM_IN || scan == SCAN_ZOOM_OUT) {
            if (e.getAction() == KeyEvent.ACTION_DOWN) {
                if (scan != SCAN_SWITCH) setZoom(scan == SCAN_ZOOM_IN ? camera.zoom * 1.15f : camera.zoom / 1.15f);
                else if (e.getRepeatCount() == 0) flip();
            }
            return true;
        }
        if (k == KeyEvent.KEYCODE_VOLUME_UP || k == KeyEvent.KEYCODE_VOLUME_DOWN
                || k == KeyEvent.KEYCODE_CAMERA || k == KeyEvent.KEYCODE_ENTER) {
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
                shutter();
            }
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    // ---- lifecycle ----

    private void openCamera() {
        if (has(Manifest.permission.CAMERA) && preview.isAvailable()) {
            camera.open(preview.getSurfaceTexture());
            main.postDelayed(() -> qualityButton.setText(camera.quality.label), 300);
        }
    }

    private void connectGimbal() {
        if (has(Manifest.permission.BLUETOOTH_SCAN) && has(Manifest.permission.BLUETOOTH_CONNECT)) gimbal.start();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] p, int[] r) {
        openCamera();
        connectGimbal();
        meta.start(); // location may only just have been allowed
    }

    @Override
    protected void onResume() {
        super.onResume();
        meta.start();
        orientation.enable();
        openCamera();
        connectGimbal();
    }

    @Override
    protected void onPause() {
        orientation.disable();
        cancelCapture("360 photo stopped"); // while the gimbal can still be told to stop
        setTracking(false);
        gimbal.stop();
        camera.close();
        tick.run();
        super.onPause();
        motion.cancel("Motion timelapse stopped");
        meta.stop();
    }

    @Override
    protected void onDestroy() {
        // A screen made afresh could neither show nor stop it.
        if (stitching != null) stitching.set(true);
        gimbal.close();
        main.removeCallbacksAndMessages(null);
        panoCard.release();
        super.onDestroy();
    }

    @Override
    public void onSurfaceTextureAvailable(SurfaceTexture s, int w, int h) { openCamera(); }
    @Override
    public void onSurfaceTextureSizeChanged(SurfaceTexture s, int w, int h) {}
    @Override
    public boolean onSurfaceTextureDestroyed(SurfaceTexture s) {
        camera.close();
        return true;
    }
    @Override
    public void onSurfaceTextureUpdated(SurfaceTexture s) {}
}
