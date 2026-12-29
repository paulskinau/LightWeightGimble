package com.lightweight.gimbal;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Looking around inside a 360 photo: where its picture lies on the sphere, which way is being
 * looked and how much is seen. Angles are in radians; yaw counts to the right and pitch upwards.
 */
final class Sphere {
    /** The tags that say a photo is a 360 are within this much of its start. */
    private static final int HEAD = 128 * 1024;
    /** The angle seen along the longer side of the screen: at first, and the least and most. */
    private static final double AT_FIRST = Math.toRadians(90);
    private static final double NARROWEST = Math.toRadians(30), WIDEST = Math.toRadians(110);

    /** Where the picture lies, as shares of the whole sphere from its left and its top. */
    final double left, top, width, height;
    double yaw, pitch;
    private double seen = AT_FIRST;
    private int across = 1, down = 1;

    private Sphere(double left, double top, double width, double height) {
        this.left = left;
        this.top = top;
        this.width = width;
        this.height = height;
    }

    /** Reads the start of a photo; null if it is not a 360 one. */
    static Sphere read(InputStream in) throws IOException {
        byte[] head = new byte[HEAD];
        int length = 0;
        while (length < HEAD) {
            int n = in.read(head, length, HEAD - length);
            if (n < 0) break;
            length += n;
        }
        String text = new String(head, 0, length, StandardCharsets.ISO_8859_1);
        if (!"equirectangular".equals(tag(text, "ProjectionType"))) return null;
        double fullWidth = number(text, "FullPanoWidthPixels"), fullHeight = number(text, "FullPanoHeightPixels");
        double width = number(text, "CroppedAreaImageWidthPixels") / fullWidth;
        double height = number(text, "CroppedAreaImageHeightPixels") / fullHeight;
        double left = number(text, "CroppedAreaLeftPixels") / fullWidth;
        double top = number(text, "CroppedAreaTopPixels") / fullHeight;
        // Comparisons with "not a number" are false, which catches a tag that is missing.
        if (!(width > 0 && height > 0 && left >= 0 && top >= 0)) return null;
        return new Sphere(left, top, width, height);
    }

    private static String tag(String text, String name) {
        Matcher m = Pattern.compile("GPano:" + name + "=\"([^\"]*)\"").matcher(text);
        return m.find() ? m.group(1) : null;
    }

    private static double number(String text, String name) {
        String value = tag(text, name);
        return value != null && value.matches("\\d{1,9}") ? Integer.parseInt(value) : Double.NaN;
    }

    /** The size in pixels of what it is shown on. */
    void shape(int across, int down) {
        this.across = Math.max(1, across);
        this.down = Math.max(1, down);
        look(0, 0);
    }

    /** How far the view reaches from its middle, sideways and upwards: the tangents of the angles. */
    double[] reach() {
        double t = Math.tan(seen / 2), longer = Math.max(across, down);
        // A strip has nothing above or below it, so no more than its height is shown.
        if (height < 0.999) t = Math.min(t, Math.tan(height * Math.PI / 2) * longer / down);
        return new double[] { t * across / longer, t * down / longer };
    }

    /** A finger moved this many pixels right and down. The picture goes with it. */
    void drag(double right, double downwards) {
        double each = 2 * reach()[1] / down;
        look(-right * each, downwards * each);
    }

    /** Fingers spread by this factor, or closed if it is under one. */
    void zoom(double factor) {
        if (!(factor > 0)) return;
        double t = Math.tan(seen / 2) / factor;
        seen = Math.max(NARROWEST, Math.min(WIDEST, 2 * Math.atan(t)));
        look(0, 0);
    }

    private void look(double turn, double tip) {
        yaw = Math.IEEEremainder(yaw + turn, 2 * Math.PI);
        // Straight up and down where the picture goes that far, and otherwise to its edge.
        double half = Math.atan(reach()[1]);
        double most = top < 0.001 ? Math.PI / 2 : (0.5 - top) * Math.PI - half;
        double least = top + height > 0.999 ? -Math.PI / 2 : (0.5 - top - height) * Math.PI + half;
        if (least > most) least = most = (least + most) / 2;
        pitch = Math.max(least, Math.min(most, pitch + tip));
    }
}
