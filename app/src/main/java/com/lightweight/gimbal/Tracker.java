package com.lightweight.gimbal;

/** Turns where a face sits in the camera sensor's frame into gimbal speeds. */
final class Tracker {
    private static final float DEAD_ZONE = 0.06f, GAIN = 90, MAX = 40;

    /**
     * @param sx,sy  face centre in the sensor's frame, 0..1
     * @param rotation how far the phone is turned clockwise from portrait: 0, 90, 180 or 270
     * @return {yaw, pitch} in degrees per second, right and up positive
     */
    static float[] speeds(float sx, float sy, boolean front, int rotation) {
        // Upright portrait image as the camera sees it (not mirrored), relative to the centre.
        float x = front ? sy - 0.5f : 0.5f - sy;
        float y = front ? 0.5f - sx : sx - 0.5f;
        // The front camera looks the other way, so it sees the phone turn in reverse.
        int r = front ? (360 - rotation) % 360 : rotation;
        float wx = x, wy = y;
        if (r == 90) { wx = -y; wy = x; }
        else if (r == 180) { wx = -x; wy = -y; }
        else if (r == 270) { wx = y; wy = -x; }
        return new float[] { speed(wx), speed(front ? wy : -wy) };
    }

    private static float speed(float error) {
        if (Math.abs(error) < DEAD_ZONE) return 0;
        float v = (Math.abs(error) - DEAD_ZONE) * GAIN;
        return Math.copySign(Math.min(v, MAX), error);
    }
}
