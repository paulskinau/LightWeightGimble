package com.lightweight.gimbal;

/** How much longer a 360 photo will take, going by how long the last one did. */
final class PanoTime {
    /** Used until a 360 photo has been timed on this phone. */
    static final long CAPTURE_MS = 40_000, STITCH_MS = 20_000;
    private static final long SHOT_MS = 2_500;   // the least one more picture can take

    /** Milliseconds left while taking the pictures, stitching included. */
    static long capturing(long captureMs, long stitchMs, long elapsed, int taken, int of) {
        return Math.max(captureMs - elapsed, (of - taken) * SHOT_MS) + stitchMs;
    }

    /** Seconds left, rounded up to five so that it does not twitch; 0 when nearly done. */
    static long seconds(long ms) {
        return ms < 3_000 ? 0 : (ms + 4_999) / 5_000 * 5;
    }
}
