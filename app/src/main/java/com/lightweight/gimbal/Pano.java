package com.lightweight.gimbal;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.IntStream;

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

        /** How much to use it where others saw the same thing. */
        double weight = 1;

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
     * Draws the frames into an equirectangular picture whose middle faces yaw 0, blending where
     * they overlap. Every part that any frame saw is kept.
     *
     * @param sphere the whole 360 by 180 degrees, dark where nothing was seen; otherwise cropped
     *               to the band the frames cover
     */
    static Result compose(List<Frame> frames, int maxWidth, boolean sphere) {
        int n = frames.size();
        double focal = frames.get(0).focal;
        int fullWidth = (int) Math.min(maxWidth, Math.round(TURN * focal)) & ~1;
        int fullHeight = fullWidth / 2;
        double perPixel = TURN / fullWidth;

        double[] sinX = new double[fullWidth], cosX = new double[fullWidth];
        for (int x = 0; x < fullWidth; x++) {
            double yaw = -Math.PI + (x + 0.5) * perPixel;
            sinX[x] = Math.sin(yaw);
            cosX[x] = Math.cos(yaw);
        }
        double[] sinY = new double[n], cosY = new double[n], sinP = new double[n], cosP = new double[n];
        for (int i = 0; i < n; i++) {
            Frame f = frames.get(i);
            sinY[i] = Math.sin(f.yaw);
            cosY[i] = Math.cos(f.yaw);
            sinP[i] = Math.sin(f.pitch);
            cosP[i] = Math.cos(f.pitch);
        }

        int[] all = new int[fullWidth * fullHeight];   // 0 where nothing was seen
        IntStream.range(0, fullHeight).parallel().forEach(y -> {
            double lat = Math.PI / 2 - (y + 0.5) * perPixel;
            double flat = Math.cos(lat), up = Math.sin(lat);
            for (int x = 0; x < fullWidth; x++) {
                double r = 0, g = 0, b = 0, total = 0;
                for (int i = 0; i < n; i++) {
                    Frame f = frames.get(i);
                    double z = flat * (cosX[x] * cosY[i] + sinX[x] * sinY[i]);
                    double depth = up * sinP[i] + z * cosP[i];
                    if (depth <= 0) continue;
                    double across = flat * (sinX[x] * cosY[i] - cosX[x] * sinY[i]);
                    double u = (f.width - 1) / 2.0 + f.focal * across / depth;
                    double v = (f.height - 1) / 2.0 - f.focal * (up * cosP[i] - z * sinP[i]) / depth;
                    if (u < 0 || v < 0 || u > f.width - 1 || v > f.height - 1) continue;
                    // Most from whichever saw it nearest its middle, so that joins stay narrow.
                    double w = (1 - Math.abs(2 * u / (f.width - 1) - 1)) * (1 - Math.abs(2 * v / (f.height - 1) - 1));
                    w = w * w;
                    w = w * w;
                    w = (w * w + 1e-12) * f.weight;
                    int p = sample(f, u, v);
                    r += w * (p >> 16 & 255);
                    g += w * (p >> 8 & 255);
                    b += w * (p & 255);
                    total += w;
                }
                if (total > 0) {
                    all[y * fullWidth + x] = 0xFF000000 | (int) (r / total + 0.5) << 16
                            | (int) (g / total + 0.5) << 8 | (int) (b / total + 0.5);
                }
            }
        });

        int left = 0, top = 0, width = fullWidth, height = fullHeight;
        if (sphere) {
            // Soft colour from all around, so that there is no black hole to look into.
            fill(all, fullWidth, fullHeight);
        } else {
            // The columns seen at the height the camera pointed, then the rows nearly all of them have.
            double middle = 0;
            for (Frame f : frames) middle += f.pitch / n;
            int row = (int) Math.max(0, Math.min(fullHeight - 1, (Math.PI / 2 - middle) / perPixel));
            double heading = 0;
            for (Frame f : frames) heading += f.yaw / n;
            int centre = (int) Math.max(0, Math.min(fullWidth - 1, (heading + Math.PI) / perPixel));
            int first = centre, end = centre + 1;
            while (first > 0 && all[row * fullWidth + first - 1] != 0) first--;
            while (end < fullWidth && all[row * fullWidth + end] != 0) end++;
            left = first;
            width = end - first;
            int from = row, to = row;
            while (from > 0 && covered(all, fullWidth, from - 1, left, width)) from--;
            while (to < fullHeight - 1 && covered(all, fullWidth, to + 1, left, width)) to++;
            top = from;
            height = to - from + 1;
        }
        if (width <= 0 || height <= 0) throw new IllegalStateException("The pictures do not overlap");

        int[] out = width == fullWidth && height == fullHeight ? all : new int[width * height];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) out[y * width + x] = all[(top + y) * fullWidth + left + x] | 0xFF000000;
        }

        Result r = new Result();
        r.pixels = out;
        r.width = width;
        r.height = height;
        r.fullWidth = fullWidth;
        r.fullHeight = fullHeight;
        r.left = left;
        r.top = top;
        return r;
    }

    /** Gives each unseen pixel (0) a colour from ever larger areas around it. */
    static void fill(int[] pixels, int width, int height) {
        boolean holes = false;
        for (int p : pixels) {
            if (p == 0) {
                holes = true;
                break;
            }
        }
        if (!holes || width == 1 && height == 1) return;
        int w = (width + 1) / 2, h = (height + 1) / 2;
        int[] half = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int r = 0, g = 0, b = 0, n = 0;
                for (int j = 2 * y; j < Math.min(height, 2 * y + 2); j++) {
                    for (int i = 2 * x; i < Math.min(width, 2 * x + 2); i++) {
                        int p = pixels[j * width + i];
                        if (p == 0) continue;
                        r += p >> 16 & 255;
                        g += p >> 8 & 255;
                        b += p & 255;
                        n++;
                    }
                }
                if (n > 0) half[y * w + x] = 0xFF000000 | r / n << 16 | g / n << 8 | b / n;
            }
        }
        fill(half, w, h);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                if (pixels[y * width + x] != 0) continue;
                // Smoothly between the four nearest of the smaller picture; it wraps round sideways.
                double u = x / 2.0 - 0.25, v = Math.max(0, Math.min(h - 1, y / 2.0 - 0.25));
                int i = (int) Math.floor(u), j = (int) v;
                double a = u - i, c = v - j;
                int left = (i + w) % w, right = (i + 1 + w) % w, below = Math.min(h - 1, j + 1);
                pixels[y * width + x] = mix(mix(half[j * w + left], half[j * w + right], a),
                        mix(half[below * w + left], half[below * w + right], a), c);
            }
        }
    }

    private static int mix(int p, int q, double share) {
        int out = 0xFF000000;
        for (int shift = 0; shift <= 16; shift += 8) {
            out |= (int) ((p >> shift & 255) * (1 - share) + (q >> shift & 255) * share + 0.5) << shift;
        }
        return out;
    }

    private static boolean covered(int[] all, int stride, int y, int left, int width) {
        int seen = 0;
        for (int x = left; x < left + width; x++) if (all[y * stride + x] != 0) seen++;
        return seen >= width * 0.97;
    }

    /**
     * Brightens or darkens each channel of a picture to agree with the others where they overlap,
     * for pictures from another camera.
     */
    static void match(Frame f, List<Frame> others) {
        double[] mine = new double[3], theirs = new double[3];
        double[] at = new double[2];
        for (int y = 2; y < f.height; y += Math.max(1, f.height / 80)) {
            for (int x = 2; x < f.width; x += Math.max(1, f.width / 80)) {
                // The direction this pixel looks in: the inverse of project().
                double right = (x - (f.width - 1) / 2.0) / f.focal, above = ((f.height - 1) / 2.0 - y) / f.focal;
                double up = Math.sin(f.pitch) + above * Math.cos(f.pitch);
                double ahead = Math.cos(f.pitch) - above * Math.sin(f.pitch);
                double yaw = f.yaw + Math.atan2(right, ahead);
                double lat = Math.atan2(up, Math.hypot(right, ahead));
                for (Frame other : others) {
                    if (!project(other, yaw, lat, at)) continue;
                    int p = f.pixels[y * f.width + x], q = sample(other, at[0], at[1]);
                    for (int c = 0; c < 3; c++) {
                        mine[c] += p >> 8 * c & 255;
                        theirs[c] += q >> 8 * c & 255;
                    }
                    break;
                }
            }
        }
        double[] gain = new double[3];
        for (int c = 0; c < 3; c++) {
            if (mine[c] < 1000) return; // too little in common, or too dark to tell
            gain[c] = Math.max(0.6, Math.min(1.6, theirs[c] / mine[c]));
        }
        for (int i = 0; i < f.pixels.length; i++) {
            int out = 0xFF000000;
            for (int c = 0; c < 3; c++) {
                out |= (int) Math.min(255, (f.pixels[i] >> 8 * c & 255) * gain[c] + 0.5) << 8 * c;
            }
            f.pixels[i] = out;
        }
    }

    /**
     * Lines up neighbours within each row, keeping the row as a whole where the gimbal says it
     * was, so that the rows still agree with each other.
     */
    static void refineRow(List<Frame> row) {
        if (row.size() < 2) return;
        double yaw = 0, pitch = 0;
        for (Frame f : row) {
            yaw -= f.yaw / row.size();
            pitch -= f.pitch / row.size();
        }
        refine(row);
        for (Frame f : row) {
            yaw += f.yaw / row.size();
            pitch += f.pitch / row.size();
        }
        for (Frame f : row) {
            f.yaw -= yaw;
            f.pitch -= pitch;
        }
    }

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
