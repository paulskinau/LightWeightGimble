package com.lightweight.gimbal;

import java.util.Locale;

/**
 * What has been measured about this phone's cameras, for a 360 photo to start from: how wide each
 * really sees, its lens's distortion, and how the two sit on the phone. A new one holds what is
 * taken without a measurement: the phone's own figures, left for each 360's pictures to correct.
 *
 * Exposure and colour are not here. On the Moto G82 the selfie camera's brightness against the
 * main one's differs from one run to the next, so each 360 works them out from its own pictures.
 */
final class Calibration {
    /** For the rear camera and the selfie camera: the real focal length over the stated one. */
    final double[] size = { 1, 1 };
    /** Their lenses' distortion, as in Pano.Frame. */
    final double[] k1 = new double[2], k2 = new double[2];
    /** How far the selfie camera is from facing exactly backwards, about its own axes, in radians. */
    final double[] mount = new double[3];
    /** From the pivot to the end of the panning arm, then from there to each lens, in metres. */
    final double[] at = { 0, 0, 0, 0, 0.06, 0, 0, 0.06, 0 }; // upright, a phone's lenses are well above
    /** Degrees across what the selfie camera sees in an upright picture, or 0 if not measured. */
    double selfieView;
    /** Whether these were measured, rather than being what is taken without. */
    boolean measured;

    private static final int NUMBERS = 19;

    /** All of it on one line, for keeping. */
    String write() {
        StringBuilder s = new StringBuilder("1"); // the form of the line, in case it changes
        for (double[] part : new double[][] { size, k1, k2, mount, at, { selfieView } }) {
            for (double v : part) s.append(' ').append(v);
        }
        return s.toString();
    }

    /** What write() gave; the defaults if there is nothing, or nothing that makes sense. */
    static Calibration read(String line) {
        Calibration c = new Calibration();
        String[] words = line == null ? new String[0] : line.trim().split(" ");
        if (words.length != NUMBERS + 1 || !words[0].equals("1")) return c;
        double[] view = new double[1];
        int next = 1;
        try {
            for (double[] part : new double[][] { c.size, c.k1, c.k2, c.mount, c.at, view }) {
                for (int i = 0; i < part.length; i++) part[i] = Double.parseDouble(words[next++]);
            }
        } catch (NumberFormatException e) {
            return new Calibration();
        }
        c.selfieView = view[0];
        c.measured = true;
        return c.plausible() ? c : new Calibration();
    }

    /** Whether every value is one that a phone and its cameras could have. */
    boolean plausible() {
        for (int i = 0; i < 2; i++) {
            if (!within(size[i], 0.7, 1.5) || !within(k1[i], -0.15, 0.15) || !within(k2[i], -0.1, 0.1)) return false;
        }
        for (double v : mount) if (!within(v, -0.09, 0.09)) return false; // 5 degrees
        for (double v : at) if (!within(v, -0.3, 0.3)) return false;
        return within(selfieView, 20, 120);
    }

    private static boolean within(double v, double low, double high) {
        return v >= low && v <= high; // false for what is not a number
    }

    /** Degrees across what the rear camera really sees, where the phone says this many. */
    double rearView(double stated) {
        return Math.toDegrees(2 * Math.atan(Math.tan(Math.toRadians(stated) / 2) / size[0]));
    }

    /** Degrees across that the phone says the selfie camera sees. */
    double statedSelfieView() {
        return Math.toDegrees(2 * Math.atan(Math.tan(Math.toRadians(selfieView) / 2) * size[1]));
    }

    /** What was found, in words. */
    String summary() {
        double out = 100 * (size[0] - 1), turned = Math.toDegrees(Math.sqrt(
                mount[0] * mount[0] + mount[1] * mount[1] + mount[2] * mount[2]));
        String rear = Math.abs(out) < 1.5 ? "as the phone says"
                : String.format(Locale.ROOT, "%.0f%% %s than the phone says", Math.abs(out),
                        out > 0 ? "narrower" : "wider");
        return String.format(Locale.ROOT,
                "Rear camera: %s.%nSelfie camera: %.0f\u00b0 across, where the phone says %.0f\u00b0.%n"
                + "It is turned %.1f\u00b0 from facing straight back.",
                rear, selfieView, statedSelfieView(), turned);
    }
}
