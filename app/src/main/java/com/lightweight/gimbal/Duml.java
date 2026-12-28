package com.lightweight.gimbal;

import java.util.Arrays;

/**
 * DJI's DUML framing, as reverse engineered by om-research and osmo-control.
 * Not yet confirmed against an Osmo Mobile SE.
 *
 * 55 | len(10 bit) ver(6 bit) | crc8 | sender | receiver | seq | type | set | id | payload | crc16
 */
final class Duml {
    static final int SET_GIMBAL = 0x04, ID_ATTITUDE = 0x05, ID_SPEED = 0x0C, ID_ANGLE = 0x14;
    static final int SET_BATTERY = 0x05, ID_BATTERY = 0x06;
    private static final int APP = 0x02, GIMBAL = 0x04;
    private static final int OVERHEAD = 13;

    final int sender, receiver, seq, type, set, id;
    final byte[] payload;

    private Duml(byte[] f) {
        sender = f[4] & 0xFF;
        receiver = f[5] & 0xFF;
        seq = u16(f, 6);
        type = f[8] & 0xFF;
        set = f[9] & 0xFF;
        id = f[10] & 0xFF;
        payload = Arrays.copyOfRange(f, 11, f.length - 2);
    }

    static byte[] encode(int seq, int set, int id, byte[] payload) {
        return encode(APP, GIMBAL, seq, 0, set, id, payload);
    }

    /** @param type 0x00 plain, 0x40 asks for a reply, 0x80 is a reply */
    static byte[] encode(int sender, int receiver, int seq, int type, int set, int id, byte[] payload) {
        int n = OVERHEAD + payload.length;
        byte[] f = new byte[n];
        f[0] = 0x55;
        f[1] = (byte) n;
        f[2] = (byte) (0x04 | (n >> 8));   // version 1
        f[3] = (byte) crc8(f, 3);
        f[4] = (byte) sender;
        f[5] = (byte) receiver;
        f[6] = (byte) seq;
        f[7] = (byte) (seq >> 8);
        f[8] = (byte) type;
        f[9] = (byte) set;
        f[10] = (byte) id;
        System.arraycopy(payload, 0, f, 11, payload.length);
        int crc = crc16(f, n - 2);
        f[n - 2] = (byte) crc;
        f[n - 1] = (byte) (crc >> 8);
        return f;
    }

    /** yaw/roll/pitch in 0.1 deg (or 0.1 deg/s), time in 0.1 s. */
    static byte[] move(int yaw, int roll, int pitch, int mode, int time) {
        return new byte[] {
            (byte) yaw, (byte) (yaw >> 8), (byte) roll, (byte) (roll >> 8),
            (byte) pitch, (byte) (pitch >> 8), (byte) mode, (byte) time };
    }

    /**
     * Turns and tilts this much further than it is now, in 0.1 deg, right and up. Unlike an
     * angle to go to, it has no trouble where level reads 180 degrees, and unlike a speed it
     * still works panned far round.
     *
     * @param time in 0.1 s
     */
    static byte[] nudge(int right, int up, int time) {
        return move(right, 0, -up, 0x04 | (right == 0 ? 0x02 : 0) | (up == 0 ? 0x08 : 0), time);
    }

    static byte[] speed(int yaw, int pitch, int time) { return move(yaw, 0, pitch, 0x80, time); }

    /**
     * Level tilt can read as 0 or as 180 degrees. The gimbal does not treat +180 and -180 as the
     * same place: it turns the long way round and jams at the end of its travel. So the target
     * takes the sign of the reading, and stops 1 degree short so the sign cannot flip at rest.
     *
     * @param now the tilt field of the latest attitude report, in 0.1 deg
     */
    static byte[] recenter(int now) {
        int level = Math.abs(now) <= 900 ? 0 : now < 0 ? -1790 : 1790;
        return move(0, 0, level, 0x05, 10);
    }

    /**
     * Turns to an angle from straight ahead, leaving the tilt alone (and so free of the 180 degree
     * trouble above). Reaches further than speed commands, which stop at about 95 degrees.
     *
     * @param yaw in 0.1 deg
     * @param time in 0.1 s
     */
    static byte[] pan(int yaw, int time) { return move(yaw, 0, 0, 0x0D, time); }

    /**
     * Turns to an angle from straight ahead and tilts to one above level. Where level reads 180
     * degrees the tilt target must be on the same side of it as the reading, or the gimbal goes
     * the long way round and jams: cross level with speed commands first.
     *
     * @param yaw in 0.1 deg
     * @param up above level, in 0.1 deg
     * @param now the tilt field of the latest attitude report
     * @param time in 0.1 s
     */
    static byte[] aim(int yaw, int up, int now, int time) {
        int tilt = Math.abs(now) <= 900 ? -up : up > 0 ? Math.min(1790, 1800 - up) : Math.max(-1790, -1800 - up);
        return move(yaw, 0, tilt, 0x05, time);
    }

    /** Reassembles frames from notifications, which may split or join them. */
    static final class Parser {
        interface Sink { void frame(Duml f); }

        private final byte[] buf = new byte[2048];
        private int len;
        int badBytes;

        void feed(byte[] data, Sink sink) {
            for (byte b : data) {
                if (len == buf.length) drop(1);
                buf[len++] = b;
                drain(sink);
            }
        }

        private void drain(Sink sink) {
            while (len > 0) {
                if (buf[0] != 0x55) { drop(1); continue; }
                if (len < 4) return;
                int n = u16(buf, 1) & 0x3FF;
                if (n < OVERHEAD || (buf[3] & 0xFF) != crc8(buf, 3)) { drop(1); continue; }
                if (len < n) return;
                if (crc16(buf, n - 2) != u16(buf, n - 2)) { drop(1); continue; }
                sink.frame(new Duml(Arrays.copyOf(buf, n)));
                len -= n;
                System.arraycopy(buf, n, buf, 0, len);
            }
        }

        private void drop(int count) {
            badBytes += count;
            len -= count;
            System.arraycopy(buf, count, buf, 0, len);
        }
    }

    static int u16(byte[] b, int o) { return (b[o] & 0xFF) | (b[o + 1] & 0xFF) << 8; }

    static int crc8(byte[] d, int n) {
        int c = 0x77;
        for (int i = 0; i < n; i++) {
            c ^= d[i] & 0xFF;
            for (int k = 0; k < 8; k++) c = (c & 1) != 0 ? (c >>> 1) ^ 0x8C : c >>> 1;
        }
        return c;
    }

    static int crc16(byte[] d, int n) {
        int c = 0x3692;
        for (int i = 0; i < n; i++) {
            c ^= d[i] & 0xFF;
            for (int k = 0; k < 8; k++) c = (c & 1) != 0 ? (c >>> 1) ^ 0x8408 : c >>> 1;
        }
        return c;
    }

    static String hex(byte[] b) {
        StringBuilder s = new StringBuilder(b.length * 3);
        for (byte x : b) {
            s.append(Character.forDigit((x >> 4) & 15, 16)).append(Character.forDigit(x & 15, 16)).append(' ');
        }
        return s.toString().trim();
    }
}
