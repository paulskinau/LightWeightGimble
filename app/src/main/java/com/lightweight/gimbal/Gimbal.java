package com.lightweight.gimbal;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Finds the gimbal, stays connected to it and turns movement requests into commands. */
@SuppressLint("MissingPermission")
final class Gimbal implements GimbalLink.Listener {
    private static final String TAG = "Gimbal";
    private static final int DJI_COMPANY = 0x08AA;
    private static final int SEND_MS = 100, HOLD = 3;   // 10 Hz, each command lasts 0.3 s
    // Speed commands stop at 95 degrees of pan, and beyond it the gimbal ignores them altogether,
    // tilt included. Angle commands reach further (measured 2026-12-28).
    private static final double SPEEDS_REACH = 93, PAN_REACH = 123, UP_REACH = 40, DOWN_REACH = 45;
    /** Where angle commands are steering to, as {pan, up}, or null while speed commands will do. */
    private double[] aim;

    private final Context context;
    private Handler main;   // not final: the Runnable fields below refer to them
    private GimbalLink link;
    private final Runnable changed;
    private final Duml.Parser parser = new Duml.Parser();
    private final Map<Integer, String> lastPayload = new HashMap<>();
    private final Set<String> heard = new HashSet<>();
    private final Set<Integer> seenKinds = new HashSet<>();
    private long lastAttitude, attitudeAt, recenterAsked, stillAt;   // recenterAsked is 0 unless waiting
    // Signs match move(): turning right and tilting up count upwards.
    private final Angle pan = new Angle(), tilt = new Angle();
    private BluetoothLeScanner scanner;
    private boolean active, connecting, moving;
    private int seq, yaw, pitch, logged, rawTilt;

    boolean ready;
    int battery = -1;
    /** Run when the handle's trigger is pressed once. */
    Runnable trigger;
    /** Run when the trigger is pressed twice. */
    Runnable doubleTrigger;
    private BluetoothDevice device;
    private int buttons;
    private boolean askedToPair, tryPaired;

    Gimbal(Context c, Handler main, Runnable changed) {
        context = c;
        this.main = main;
        this.changed = changed;
        link = new GimbalLink(main, this);
    }

    void start() {
        active = true;
        if (!ready && !connecting) search.run();
    }

    void stop() {
        move(0, 0);
        active = false;
        main.removeCallbacks(search);
        stopScan();
    }

    void close() {
        stop();
        link.close();
        ready = connecting = false;
    }

    /** Degrees per second; yaw right and pitch up are assumed positive. 0,0 stops. */
    void move(float yawDeg, float pitchDeg) {
        yaw = Math.round(yawDeg * 10);
        pitch = Math.round(pitchDeg * 10);
        boolean want = yaw != 0 || pitch != 0;
        if (want) recenterAsked = 0; // steering takes over
        if (!want) aim = null;
        if (want && !moving) {
            moving = true;
            drive.run();
        } else if (!want && moving) {
            moving = false;
            stillAt = SystemClock.elapsedRealtime();
            main.removeCallbacks(drive);
            link.sendStop(frame(Duml.ID_SPEED, Duml.speed(0, 0, 1)));
        }
    }

    /**
     * The next target when steering by angle: {pan, up} moved on at these degrees per second,
     * within the gimbal's reach.
     *
     * @param now the tilt field of the latest attitude report. Where level reads 180 degrees an
     *            angle command cannot cross it, so the target stays on the reading's side.
     */
    static double[] step(double[] from, double panRate, double upRate, double seconds, int now) {
        double pan = Math.max(-PAN_REACH, Math.min(PAN_REACH, from[0] + panRate * seconds));
        double up = Math.max(-DOWN_REACH, Math.min(UP_REACH, from[1] + upRate * seconds));
        if (Math.abs(now) > 900) up = now > 0 ? Math.max(0.5, up) : Math.min(-0.5, up);
        return new double[] { pan, up };
    }

    /** Sends one command's worth of the movement asked for. */
    private void steer() {
        // By angle once out where speed commands stop, until back well inside.
        if (aim == null && Math.abs(pan.degrees) >= SPEEDS_REACH) {
            aim = new double[] { pan.degrees, Angle.level(tilt.degrees) };
        } else if (aim != null && Math.abs(aim[0]) < SPEEDS_REACH - 3) {
            aim = null;
        }
        if (aim == null) {
            link.sendSpeed(frame(Duml.ID_SPEED, Duml.speed(yaw, pitch, HOLD)));
            return;
        }
        aim = step(aim, yaw / 10.0, pitch / 10.0, SEND_MS / 1000.0, rawTilt);
        int to = (int) Math.round(aim[0] * 10);
        // Panning alone leaves the tilt out of it, and so clear of the 180 degree trouble.
        link.sendSpeed(frame(Duml.ID_ANGLE, pitch == 0 ? Duml.pan(to, HOLD - 1)
                : Duml.aim(to, (int) Math.round(aim[1] * 10), rawTilt, HOLD - 1)));
    }

    /**
     * Where the gimbal points, as {pan, tilt, time of that report in ms}, or null if it has not
     * said lately. The Osmo Mobile SE reports only once a second.
     */
    double[] angles() {
        if (!ready || attitudeAt == 0 || SystemClock.elapsedRealtime() - attitudeAt > 3000) return null;
        return new double[] { pan.degrees, tilt.degrees, attitudeAt };
    }

    /** True if the latest angle report was made with the gimbal at rest. */
    boolean settled() {
        return !moving && recenterAsked == 0 && attitudeAt - stillAt >= 300;
    }

    /** Turns to this many degrees right of straight ahead, keeping the tilt. */
    void pan(double degrees, int ms) {
        move(0, 0);
        recenterAsked = 0;
        if (!ready) return;
        stillAt = SystemClock.elapsedRealtime() + ms;
        link.send(frame(Duml.ID_ANGLE, Duml.pan((int) Math.round(degrees * 10), ms / 100)));
    }

    /** Turns and tilts, to degrees right of straight ahead and above level. */
    void aim(double degrees, double up, int ms) {
        move(0, 0);
        recenterAsked = 0;
        if (!ready) return;
        stillAt = SystemClock.elapsedRealtime() + ms;
        link.send(frame(Duml.ID_ANGLE,
                Duml.aim((int) Math.round(degrees * 10), (int) Math.round(up * 10), rawTilt, ms / 100)));
    }

    /** Takes effect on the next attitude report: the right command depends on a fresh angle. */
    void recenter() {
        if (!ready) return;
        move(0, 0);
        recenterAsked = SystemClock.elapsedRealtime();
    }

    /** Diagnostics: "sender receiver type set id payload..." in hex. */
    void raw(String text) {
        String[] p = text.trim().split("\\s+");
        int[] v = new int[p.length];
        for (int i = 0; i < p.length; i++) v[i] = Integer.parseInt(p[i], 16);
        byte[] payload = new byte[v.length - 5];
        for (int i = 0; i < payload.length; i++) payload[i] = (byte) v[i + 5];
        byte[] f = Duml.encode(v[0], v[1], ++seq & 0xFFFF, v[2], v[3], v[4], payload);
        Log.i(TAG, "TX " + Duml.hex(f));
        link.send(f);
    }

    private byte[] frame(int id, byte[] payload) {
        return Duml.encode(++seq & 0xFFFF, Duml.SET_GIMBAL, id, payload);
    }

    private final Runnable drive = new Runnable() {
        @Override
        public void run() {
            if (!moving) return;
            steer();
            main.postDelayed(this, SEND_MS);
        }
    };

    // ---- finding it ----

    private static boolean isGimbal(String name) {
        if (name == null) return false;
        String n = name.toUpperCase(Locale.ROOT);
        return n.startsWith("OM") || n.startsWith("DJI OM");
    }

    private final Runnable search = new Runnable() {
        @Override
        public void run() {
            if (!active || ready || connecting) return;
            BluetoothManager bm = context.getSystemService(BluetoothManager.class);
            BluetoothAdapter adapter = bm.getAdapter();
            if (adapter != null && adapter.isEnabled()) {
                // A gimbal already linked to the phone (for its shutter button) does not advertise.
                for (BluetoothDevice d : bm.getConnectedDevices(BluetoothProfile.GATT)) {
                    if (isGimbal(d.getName())) {
                        connect(d);
                        return;
                    }
                }
                // Once paired it also stays linked without appearing in that list, so try it directly.
                // Alternate with scanning, in case the paired one is switched off.
                tryPaired = !tryPaired;
                if (tryPaired) {
                    for (BluetoothDevice d : adapter.getBondedDevices()) {
                        if (isGimbal(d.getName())) {
                            connect(d);
                            return;
                        }
                    }
                }
                scanner = adapter.getBluetoothLeScanner();
                if (scanner != null) {
                    scanner.startScan(null,
                            new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_BALANCED).build(), onScan);
                }
            }
            main.postDelayed(retry, 10_000);
        }
    };

    private final Runnable retry = () -> {
        stopScan();
        // Android throttles apps that restart scans too often, so pause between them.
        main.postDelayed(search, 2_000);
    };

    private final ScanCallback onScan = new ScanCallback() {
        @Override
        public void onScanResult(int type, ScanResult r) {
            ScanRecord record = r.getScanRecord();
            String name = record == null ? null : record.getDeviceName();
            if (name == null) name = r.getDevice().getName();
            boolean dji = record != null && record.getManufacturerSpecificData(DJI_COMPANY) != null;
            // Log each nearby named device once, to show what the scan can see.
            if ((name != null || dji) && heard.add(r.getDevice().getAddress())) {
                Log.i(TAG, "Saw " + name + (dji ? " (DJI)" : "") + " " + r.getRssi() + " dBm");
            }
            if (!connecting && !ready && isGimbal(name)) connect(r.getDevice());
        }
    };

    private void connect(BluetoothDevice d) {
        Log.i(TAG, "Connecting to " + d.getName());
        stopScan();
        connecting = true;
        device = d;
        link.connect(context, d);
        main.postDelayed(timeout, 15_000);
    }

    private final Runnable timeout = () -> {
        if (ready) return;
        link.close();
        connecting = false;
        search.run();
    };

    private void stopScan() {
        main.removeCallbacks(retry);
        main.removeCallbacks(search);
        if (scanner != null) scanner.stopScan(onScan);
        scanner = null;
    }

    // ---- incoming ----

    @Override
    public void state(String s, boolean isReady) {
        Log.i(TAG, s);
        ready = isReady;
        if (isReady) {
            connecting = false;
            main.removeCallbacks(timeout);
            // The shutter and other handle keys only reach Android once the gimbal is paired.
            if (!askedToPair && device != null && device.getBondState() == BluetoothDevice.BOND_NONE) {
                askedToPair = true;
                Log.i(TAG, "Asking to pair: " + device.createBond());
            }
        } else if (s.startsWith("Disconnected")) {
            connecting = moving = false;
            battery = -1;
            attitudeAt = 0;
            pan.reset();
            tilt.reset();
            recenterAsked = 0;
            main.removeCallbacks(drive);
            main.removeCallbacks(timeout);
            main.postDelayed(search, 1_000);
        }
        changed.run();
    }

    @Override
    public void received(byte[] data) {
        parser.feed(data, f -> {
            byte[] p = f.payload;
            if (f.set == Duml.SET_BATTERY && f.id == Duml.ID_BATTERY && p.length > 0) {
                int level = p[0] & 0xFF;
                if (level != battery) {
                    battery = level;
                    changed.run();
                }
            }
            if (f.set == Duml.SET_GIMBAL && f.id == Duml.ID_ATTITUDE && p.length >= 6) {
                pan.update((short) Duml.u16(p, 4) / 10.0);
                tilt.update(-(short) Duml.u16(p, 0) / 10.0); // the gimbal counts downwards as positive
                attitudeAt = SystemClock.elapsedRealtime();
                rawTilt = (short) Duml.u16(p, 0);
                // Not a report from just as the movement was stopping.
                if (recenterAsked != 0 && attitudeAt - recenterAsked >= 300) {
                    boolean late = attitudeAt - recenterAsked > 3000; // never move out of the blue
                    recenterAsked = 0;
                    if (late) return;
                    stillAt = attitudeAt + 1000;                      // the move takes a second
                    link.send(frame(Duml.ID_ANGLE, Duml.recenter((short) Duml.u16(p, 0))));
                }
            }
            if (f.set == Duml.SET_GIMBAL && f.id == Duml.ID_ATTITUDE && p.length >= 6
                    && SystemClock.elapsedRealtime() - lastAttitude >= 500) {
                lastAttitude = SystemClock.elapsedRealtime();
                Log.i(TAG, "ATT " + (short) Duml.u16(p, 0) + " " + (short) Duml.u16(p, 2) + " " + (short) Duml.u16(p, 4));
            }
            // Id 57 byte 4: bit 0x10 flicks on for one trigger press (0x20 seems to be a double press).
            if (f.set == Duml.SET_GIMBAL && f.id == 0x57 && p.length >= 5) {
                int now = p[4] & 0xFF;
                if ((now & 0x10) != 0 && (buttons & 0x10) == 0 && trigger != null) {
                    Log.i(TAG, "Trigger");
                    trigger.run();
                }
                if ((now & 0x20) != 0 && (buttons & 0x20) == 0 && doubleTrigger != null) {
                    Log.i(TAG, "Double trigger");
                    doubleTrigger.run();
                }
                buttons = now;
            }
            // Possible button message; changes to the streamed id 57 are logged further down.
            if (f.set == Duml.SET_GIMBAL && f.id == 0x50) {
                Log.i(TAG, String.format(Locale.ROOT, "BTN id %02x from %02x: %s", f.id, f.sender, Duml.hex(p)));
            }
            boolean reply = (f.type & 0x80) != 0;
            int key = f.sender << 24 | f.set << 8 | f.id;
            if (reply || seenKinds.add(key)) {
                Log.i(TAG, String.format(Locale.ROOT, "HDR from %02x to %02x type %02x seq %04x set %02x id %02x: %s",
                        f.sender, f.receiver, f.type, f.seq, f.set, f.id, Duml.hex(p)));
            }
            // Short messages that change are likely buttons or modes; log them for decoding.
            String hex = Duml.hex(p);
            String before = lastPayload.put(f.set << 8 | f.id, hex);
            if ((before == null || (p.length <= 8 && !hex.equals(before))) && logged++ < 2000) {
                Log.i(TAG, String.format(Locale.ROOT, "RX set %02x id %02x: %s", f.set, f.id, hex));
            }
        });
    }
}
