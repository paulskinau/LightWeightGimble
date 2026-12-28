package com.lightweight.gimbal;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Small conversions for location and direction metadata. */
final class Geo {
    private static final Pattern ISO6709 = Pattern.compile("^([+-][0-9]+(?:[.][0-9]+)?)([+-][0-9]+(?:[.][0-9]+)?)");

    /** A latitude or longitude as EXIF degrees, minutes and seconds. The sign goes in the Ref tag. */
    static String dms(double value) {
        long total = Math.round(Math.abs(value) * 3600 * 10000);
        return total / 36_000_000 + "/1," + total / 600_000 % 60 + "/1," + total % 600_000 + "/10000";
    }

    /** Latitude and longitude from the location string of a video, or null. */
    static double[] parse(String iso6709) {
        if (iso6709 == null) return null;
        Matcher m = ISO6709.matcher(iso6709);
        return m.find() ? new double[] { Double.parseDouble(m.group(1)), Double.parseDouble(m.group(2)) } : null;
    }

    /**
     * Compass direction, 0..360, that the back of the phone points, from a rotation matrix that
     * maps device axes to east, north and up.
     */
    static float heading(float[] r) {
        double degrees = Math.toDegrees(Math.atan2(-r[2], -r[5]));
        return (float) ((degrees + 360) % 360);
    }
}
