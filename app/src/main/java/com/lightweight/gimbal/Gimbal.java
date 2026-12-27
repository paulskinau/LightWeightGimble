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

    private final Context context;
    private Handler main;   // not final: the Runnable fields below refer to them
    private GimbalLink link;
    private final Runnable changed;
    private final Duml.Parser parser = new Duml.Parser();
    private final Map<Integer, String> lastPayload = new HashMap<>();
    private final Set<String> heard = new HashSet<>();
    private final Set<Integer> seenKinds = new HashSet<>();
    private long lastAttitude;
    private BluetoothLeScanner scanner;
    private boolean active, connecting, moving;
    private int seq, yaw, pitch, logged;

    boolean ready;
    int battery = -1;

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
        if (want && !moving) {
            moving = true;
            drive.run();
        } else if (!want && moving) {
            moving = false;
            main.removeCallbacks(drive);
            link.sendStop(frame(Duml.ID_SPEED, Duml.speed(0, 0, 1)));
        }
    }

    void recenter() {
        move(0, 0);
        link.send(frame(Duml.ID_ANGLE, Duml.recenter()));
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
            link.sendSpeed(frame(Duml.ID_SPEED, Duml.speed(yaw, pitch, HOLD)));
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
        } else if (s.startsWith("Disconnected")) {
            connecting = moving = false;
            battery = -1;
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
            if (f.set == Duml.SET_GIMBAL && f.id == Duml.ID_ATTITUDE && p.length >= 6
                    && SystemClock.elapsedRealtime() - lastAttitude >= 500) {
                lastAttitude = SystemClock.elapsedRealtime();
                Log.i(TAG, "ATT " + (short) Duml.u16(p, 0) + " " + (short) Duml.u16(p, 2) + " " + (short) Duml.u16(p, 4));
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
            if ((before == null || (p.length <= 4 && !hex.equals(before))) && logged++ < 2000) {
                Log.i(TAG, String.format(Locale.ROOT, "RX set %02x id %02x: %s", f.set, f.id, hex));
            }
        });
    }
}
