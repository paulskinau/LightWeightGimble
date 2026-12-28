package com.lightweight.gimbal;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Stitches stills taken while panning into one equirectangular picture, the usual form of a
 * 360 photo. Angles are in radians; yaw counts to the right and pitch upwards.
 */
final class Pano {
    static final class Frame {
        final int[] pixels;
        final int width, height;
        /** Focal length in pixels of this image. */
        final double focal;
        double yaw, pitch;

        Frame(int[] pixels, int width, int height, double focal, double yaw, double pitch) {
            this.pixels = pixels;
            this.width = width;
            this.height = height;
            this.focal = focal;
            this.yaw = yaw;
            this.pitch = pitch;
        }

        double hfov() { return 2 * Math.atan(width / (2 * focal)); }
        double vfov() { return 2 * Math.atan(height / (2 * focal)); }
    }

    /** The stitched picture and where it sits on the whole sphere, all in pixels. */
    static final class Result {
        int[] pixels;
        int width, height, fullWidth, fullHeight, left, top;
    }

    private static final double TURN = 2 * Math.PI;
    private static final double BLEND = Math.toRadians(4);

    // ---- projection ----

    /**
     * Where the direction (yaw, latitude) lands in the frame, as pixel coordinates in out.
     * False if the frame does not see it.
     */
    static boolean project(Frame f, double yaw, double lat, double[] out) {
        double flat = Math.cos(lat), up = Math.sin(lat);
        double x = flat * Math.sin(yaw - f.yaw), z = flat * Math.cos(yaw - f.yaw);
        double depth = up * Math.sin(f.pitch) + z * Math.cos(f.pitch);
        if (depth <= 0) return false;
        double y = up * Math.cos(f.pitch) - z * Math.sin(f.pitch);
        out[0] = (f.width - 1) / 2.0 + f.focal * x / depth;
        out[1] = (f.height - 1) / 2.0 - f.focal * y / depth;
        return out[0] >= 0 && out[1] >= 0 && out[0] <= f.width - 1 && out[1] <= f.height - 1;
    }

    private static int sample(Frame f, double u, double v) {
        int x = Math.min((int) u, f.width - 2), y = Math.min((int) v, f.height - 2);
        double a = u - x, b = v - y;
        int at = y * f.width + x;
        int p = f.pixels[at], q = f.pixels[at + 1], r = f.pixels[at + f.width], s = f.pixels[at + f.width + 1];
        int out = 0xFF000000;
        for (int shift = 0; shift <= 16; shift += 8) {
            double high = (p >> shift & 255) * (1 - a) + (q >> shift & 255) * a;
            double low = (r >> shift & 255) * (1 - a) + (s >> shift & 255) * a;
            out |= (int) (high * (1 - b) + low * b + 0.5) << shift;
        }
        return out;
    }

    // ---- alignment ----

    /** A smaller copy, for quick comparing. */
    static Frame shrink(Frame f, int by) {
        int w = f.width / by, h = f.height / by;
        int[] out = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int r = 0, g = 0, b = 0;
                for (int j = 0; j < by; j++) {
                    for (int i = 0; i < by; i++) {
                        int p = f.pixels[(y * by + j) * f.width + x * by + i];
                        r += p >> 16 & 255;
                        g += p >> 8 & 255;
                        b += p & 255;
                    }
                }
                out[y * w + x] = 0xFF000000 | r / (by * by) << 16 | g / (by * by) << 8 | b / (by * by);
            }
        }
        return new Frame(out, w, h, f.focal / by, f.yaw, f.pitch);
    }

    private static final int COLUMNS = 40, ROWS = 60;

    /**
     * How far b should be moved, as {yaw, pitch}, to match a where they overlap. Zero when there
     * is too little overlap or detail to tell.
     */
    static double[] align(Frame a, Frame b) {
        double[] none = { 0, 0 };
        double from = b.yaw - b.hfov() / 2, to = a.yaw + a.hfov() / 2;
        if (to - from < Math.toRadians(6)) return none;
        double middle = (a.pitch + b.pitch) / 2, half = Math.min(a.vfov(), b.vfov()) * 0.4;

        double[] yaws = new double[COLUMNS * ROWS], lats = new double[COLUMNS * ROWS];
        float[] seen = new float[COLUMNS * ROWS];
        double[] at = new double[2];
        int n = 0;
        double sum = 0, squares = 0;
        for (int i = 0; i < COLUMNS; i++) {
            for (int j = 0; j < ROWS; j++) {
                double yaw = from + (to - from) * (i + 0.5) / COLUMNS;
                double lat = middle - half + 2 * half * (j + 0.5) / ROWS;
                if (!project(a, yaw, lat, at)) continue;
                yaws[n] = yaw;
                lats[n] = lat;
                seen[n] = grey(sample(a, at[0], at[1]));
                sum += seen[n];
                squares += (double) seen[n] * seen[n];
                n++;
            }
        }
        // A blank wall or sky matches anywhere, so leave it where the gimbal says.
        if (n < 100 || squares / n - (sum / n) * (sum / n) < 20) return none;

        double[] best = { 0, 0 };
        Frame moved = new Frame(b.pixels, b.width, b.height, b.focal, b.yaw, b.pitch);
        // Coarse then fine.
        double step = Math.toRadians(0.5), across = Math.toRadians(4), along = Math.toRadians(2.5);
        for (int pass = 0; pass < 2; pass++) {
            double[] centre = best.clone();
            double lowest = Double.MAX_VALUE;
            int nx = (int) Math.round(across / step), ny = (int) Math.round(along / step);
            for (int i = -nx; i <= nx; i++) {
                for (int j = -ny; j <= ny; j++) {
                    moved.yaw = b.yaw + centre[0] + i * step;
                    moved.pitch = b.pitch + centre[1] + j * step;
                    double cost = difference(moved, yaws, lats, seen, n);
                    if (cost < lowest) {
                        lowest = cost;
                        best[0] = centre[0] + i * step;
                        best[1] = centre[1] + j * step;
                    }
                }
            }
            across = along = step;
            step /= 5;
        }
        return best;
    }

    private static float grey(int p) { return ((p >> 16 & 255) * 2 + (p >> 8 & 255) * 5 + (p & 255)) / 8f; }

    /** Mean difference at the sample points, ignoring any overall difference in brightness. */
    private static double difference(Frame b, double[] yaws, double[] lats, float[] seen, int n) {
        float[] d = new float[n];
        double[] at = new double[2];
        int count = 0;
        double sum = 0;
        for (int i = 0; i < n; i++) {
            if (!project(b, yaws[i], lats[i], at)) continue;
            d[count] = seen[i] - grey(sample(b, at[0], at[1]));
            sum += d[count++];
        }
        if (count < n / 3 || count < 50) return Double.MAX_VALUE;
        double mean = sum / count, total = 0;
        for (int i = 0; i < count; i++) total += Math.abs(d[i] - mean);
        return total / count;
    }

    /** True if the last frame reaches round to the first. */
    static boolean closes(List<Frame> frames) {
        Frame first = frames.get(0), last = frames.get(frames.size() - 1);
        return frames.size() > 2 && first.yaw + TURN - last.yaw < (first.hfov() + last.hfov()) / 2;
    }

    /**
     * Corrects the gimbal's angles by matching neighbouring pictures, and shares what is left
     * over after a full turn between all of them. Frames must be in order of increasing yaw.
     */
    static void refine(List<Frame> frames) {
        int n = frames.size();
        int by = Math.max(1, frames.get(0).width / 300);
        Frame[] small = new Frame[n];
        for (int i = 0; i < n; i++) small[i] = shrink(frames.get(i), by);
        double reportedYaw = small[0].yaw, reportedPitch = small[0].pitch;
        for (int i = 1; i < n; i++) {
            double yaw = small[i].yaw, pitch = small[i].pitch;
            small[i].yaw = small[i - 1].yaw + yaw - reportedYaw;
            small[i].pitch = small[i - 1].pitch + pitch - reportedPitch;
            double[] move = align(small[i - 1], small[i]);
            small[i].yaw += move[0];
            small[i].pitch += move[1];
            reportedYaw = yaw;
            reportedPitch = pitch;
        }
        for (int i = 0; i < n; i++) {
            frames.get(i).yaw = small[i].yaw;
            frames.get(i).pitch = small[i].pitch;
        }
        if (!closes(frames)) return;
        Frame again = small[0];
        again.yaw += TURN;
        double[] move = align(small[n - 1], again);
        for (int i = 1; i < n; i++) {
            frames.get(i).yaw -= move[0] * i / n;
            frames.get(i).pitch -= move[1] * i / n;
        }
    }

    // ---- composing ----

    /**
     * Draws the frames, in order of increasing yaw, into a picture whose middle faces yaw 0.
     * It is cropped to the band of height that every direction has.
     */
    static Result compose(List<Frame> frames, int maxWidth) {
        int n = frames.size();
        Frame first = frames.get(0), last = frames.get(n - 1);
        boolean closed = closes(frames);
        int fullWidth = (int) Math.min(maxWidth, Math.round(TURN * first.focal)) & ~1;
        double perPixel = TURN / fullWidth;

        double start, end;
        if (closed) {
            start = -Math.PI;
            end = Math.PI;
        } else {
            start = Math.max(-Math.PI, first.yaw - first.hfov() / 2);
            end = Math.min(Math.PI, last.yaw + last.hfov() / 2);
        }
        int left = (int) Math.ceil((start + Math.PI) / perPixel - 1e-6);
        int width = (int) Math.floor((end + Math.PI) / perPixel + 1e-6) - left;

        // Each column comes from one frame, or two cross-faded at a seam.
        Frame[] one = new Frame[width], two = new Frame[width];
        double[] share = new double[width];
        double[] yaws = new double[width];
        double[] at = new double[2];
        // The seam between the last frame and the first, part way round the back.
        double back = closed ? (last.yaw + first.yaw + TURN) / 2 : 0;
        for (int x = 0; x < width; x++) {
            double yaw = -Math.PI + (left + x + 0.5) * perPixel;
            if (closed) yaw -= TURN * Math.floor((yaw - (back - TURN)) / TURN);
            yaws[x] = yaw;
            int i = 0;
            while (i < n - 1 && yaw > (frames.get(i).yaw + frames.get(i + 1).yaw) / 2) i++;
            one[x] = frames.get(i);
            for (int side = -1; side <= 1; side += 2) {
                int j = i + side;
                if (!closed && (j < 0 || j >= n)) continue;
                Frame other = frames.get((j + n) % n);
                double theirs = other.yaw + (j < 0 ? -TURN : j >= n ? TURN : 0);
                double past = side * (yaw - (one[x].yaw + theirs) / 2); // negative inside our part
                if (past > -BLEND / 2) {
                    two[x] = other;
                    share[x] = Math.min(0.5, 0.5 + past / BLEND);
                }
            }
        }

        // The band every column can fill, searched outwards from where the camera pointed.
        double middle = 0;
        for (Frame f : frames) middle += f.pitch / n;
        double up = Math.PI / 2, down = -Math.PI / 2;
        for (int x = 0; x < width; x += 4) {
            Frame f = one[x];
            double lat = middle;
            while (lat < up && project(f, yaws[x], lat + perPixel, at)) lat += perPixel;
            up = Math.min(up, lat);
            lat = middle;
            while (lat > down && project(f, yaws[x], lat - perPixel, at)) lat -= perPixel;
            down = Math.max(down, lat);
        }
        int top = (int) Math.ceil((Math.PI / 2 - up) / perPixel);
        int height = (int) Math.floor((Math.PI / 2 - down) / perPixel) - top;
        if (width <= 0 || height <= 0) throw new IllegalStateException("The pictures do not overlap");

        int[] out = new int[width * height];
        for (int y = 0; y < height; y++) {
            double lat = Math.PI / 2 - (top + y + 0.5) * perPixel;
            for (int x = 0; x < width; x++) {
                int p = project(one[x], yaws[x], lat, at) ? sample(one[x], at[0], at[1]) : 0;
                if (two[x] != null && project(two[x], yaws[x], lat, at)) {
                    int q = sample(two[x], at[0], at[1]);
                    p = p == 0 ? q : mix(p, q, share[x]);
                }
                out[y * width + x] = p | 0xFF000000;
            }
        }

        Result r = new Result();
        r.pixels = out;
        r.width = width;
        r.height = height;
        r.fullWidth = fullWidth;
        r.fullHeight = fullWidth / 2;
        r.left = left;
        r.top = top;
        return r;
    }

    private static int mix(int p, int q, double share) {
        int out = 0xFF000000;
        for (int shift = 0; shift <= 16; shift += 8) {
            out |= (int) ((p >> shift & 255) * (1 - share) + (q >> shift & 255) * share + 0.5) << shift;
        }
        return out;
    }

    // ---- marking it as a 360 photo ----

    /** The JPEG with the XMP block that tells viewers it is a panorama to look around in. */
    static byte[] tag(byte[] jpeg, Result r) {
        String xmp = "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\">"
                + "<rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">"
                + "<rdf:Description rdf:about=\"\" xmlns:GPano=\"http://ns.google.com/photos/1.0/panorama/\""
                + " GPano:ProjectionType=\"equirectangular\""
                + " GPano:UsePanoramaViewer=\"True\""
                + " GPano:FullPanoWidthPixels=\"" + r.fullWidth + "\""
                + " GPano:FullPanoHeightPixels=\"" + r.fullHeight + "\""
                + " GPano:CroppedAreaImageWidthPixels=\"" + r.width + "\""
                + " GPano:CroppedAreaImageHeightPixels=\"" + r.height + "\""
                + " GPano:CroppedAreaLeftPixels=\"" + r.left + "\""
                + " GPano:CroppedAreaTopPixels=\"" + r.top + "\""
                + "/></rdf:RDF></x:xmpmeta>";
        byte[] body = ("http://ns.adobe.com/xap/1.0/\0" + xmp).getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[jpeg.length + body.length + 4];
        int length = body.length + 2;
        // Straight after the two bytes that start every JPEG.
        System.arraycopy(jpeg, 0, out, 0, 2);
        out[2] = (byte) 0xFF;
        out[3] = (byte) 0xE1;
        out[4] = (byte) (length >> 8);
        out[5] = (byte) length;
        System.arraycopy(body, 0, out, 6, body.length);
        System.arraycopy(jpeg, 2, out, 6 + body.length, jpeg.length - 2);
        return out;
    }
}
