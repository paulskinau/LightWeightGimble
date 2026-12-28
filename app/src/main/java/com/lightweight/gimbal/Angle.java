package com.lightweight.gimbal;

/** One gimbal axis, followed past the +-180 degree wrap so that a long pan keeps its direction. */
final class Angle {
    double degrees;
    private double last = Double.NaN;

    void update(double reported) {
        if (Double.isNaN(last)) degrees = reported;
        else degrees += wrap(reported - last);
        last = reported;
    }

    void reset() { last = Double.NaN; }

    /** Degrees above level for a gimbal tilt, which can read either 0 or 180 when level. */
    static double level(double tilt) {
        double d = wrap(tilt);
        return Math.abs(d) > 90 ? wrap(d - 180) : d;
    }

    static double wrap(double d) { return d - 360 * Math.floor((d + 180) / 360); }
}
