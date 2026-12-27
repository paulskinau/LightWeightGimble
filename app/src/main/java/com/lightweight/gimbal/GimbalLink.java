package com.lightweight.gimbal;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.os.Build;
import android.os.Handler;

import java.util.ArrayDeque;
import java.util.UUID;

/** One GATT connection. All state lives on the main thread. Permissions are checked by the activity. */
@SuppressLint("MissingPermission")
@SuppressWarnings("deprecation")   // old write calls are needed for Android 12
final class GimbalLink extends BluetoothGattCallback {
    interface Listener {
        void state(String s, boolean ready);
        void received(byte[] raw);
    }

    private static UUID uuid(int id) {
        return UUID.fromString(String.format("%08x-0000-1000-8000-00805f9b34fb", id));
    }
    static final UUID SERVICE = uuid(0xFFF0);
    private static final UUID NOTIFY = uuid(0xFFF4), WRITE = uuid(0xFFF5), CCCD = uuid(0x2902);

    private final Handler main;
    private final Listener listener;
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic tx;
    private final ArrayDeque<byte[]> queue = new ArrayDeque<>();
    private byte[] latestSpeed;   // only the newest joystick value is worth sending
    private boolean busy, ready;

    GimbalLink(Handler main, Listener listener) {
        this.main = main;
        this.listener = listener;
    }

    void connect(Context c, BluetoothDevice d) {
        close();
        listener.state("Connecting...", false);
        gatt = d.connectGatt(c, false, this, BluetoothDevice.TRANSPORT_LE,
                BluetoothDevice.PHY_LE_1M_MASK, main);
    }

    void close() {
        if (gatt != null) gatt.close();
        gatt = null;
        tx = null;
        busy = ready = false;
        queue.clear();
        latestSpeed = null;
    }

    boolean ready() { return ready; }

    void send(byte[] frame) {
        if (!ready) return;
        queue.add(frame);
        pump();
    }

    void sendSpeed(byte[] frame) {
        if (!ready) return;
        latestSpeed = frame;
        pump();
    }

    /** Stop overrides any speed value still waiting. */
    void sendStop(byte[] frame) {
        latestSpeed = null;
        send(frame);
    }

    private void pump() {
        if (busy || !ready) return;
        byte[] f = queue.poll();
        if (f == null) {
            f = latestSpeed;
            latestSpeed = null;
        }
        if (f == null) return;
        tx.setWriteType((tx.getProperties() & BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                ? BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                : BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
        tx.setValue(f);
        busy = gatt.writeCharacteristic(tx);
        if (!busy) listener.state("Write refused by Android", true);
    }

    @Override
    public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
        if (g != gatt) return;
        if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
            listener.state("Connected, negotiating...", false);
            g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH);
            // Commands are 21 bytes, one more than the default MTU carries.
            if (!g.requestMtu(247)) g.discoverServices();
        } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
            close();
            listener.state("Disconnected (status " + status + ")", false);
        }
    }

    @Override
    public void onMtuChanged(BluetoothGatt g, int mtu, int status) {
        if (g == gatt) g.discoverServices();
    }

    @Override
    public void onServicesDiscovered(BluetoothGatt g, int status) {
        if (g != gatt) return;
        BluetoothGattService s = g.getService(SERVICE);
        BluetoothGattCharacteristic rx = s == null ? null : s.getCharacteristic(NOTIFY);
        tx = s == null ? null : s.getCharacteristic(WRITE);
        BluetoothGattDescriptor d = rx == null ? null : rx.getDescriptor(CCCD);
        if (tx == null || d == null) {
            listener.state("FFF0/FFF4/FFF5 not found on this device", false);
            return;
        }
        g.setCharacteristicNotification(rx, true);
        d.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
        g.writeDescriptor(d);
    }

    @Override
    public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
        if (g != gatt) return;
        ready = status == BluetoothGatt.GATT_SUCCESS;
        listener.state(ready ? "Ready" : "Subscribe failed (" + status + ")", ready);
        pump();
    }

    @Override
    public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
        if (g != gatt) return;
        busy = false;
        if (status != BluetoothGatt.GATT_SUCCESS) listener.state("Write failed (" + status + ")", true);
        pump();
    }

    @Override
    public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
        // Android 13+ uses the overload below.
        if (g == gatt && Build.VERSION.SDK_INT < 33) listener.received(c.getValue().clone());
    }

    @Override
    public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] value) {
        if (g == gatt) listener.received(value);
    }
}
