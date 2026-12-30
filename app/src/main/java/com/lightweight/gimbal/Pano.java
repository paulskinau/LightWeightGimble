package com.lightweight.gimbal;

import java.nio.charset.StandardCharsets;
import java.util.BitSet;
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
        /** Focal length in pixels of this image: as the camera gave it, and as measured since. */
        final double given;
        double focal;
        /** Which way the gimbal said it faced. */
        final double yaw, pitch;
        /** The rotation from the camera (x right, y up, z ahead) to the world, row by row. */
        final double[] turn;
        private final double[] started;
        /** Lens distortion: a point r from the middle appears at r(1 + k1 r\u00b2 + k2 r\u2074). */
        double k1, k2;
        /** Small corrections on a grid, x and y in pixels, for what turning cannot line up. */
        float[] bend;
        int across, down;
        /** Colour correction: red, green, blue. */
        final float[] gain = { 1, 1, 1 };
        /** Which camera took it; pictures from one share a lens. */
        int camera;
        /** Where the lens was, in metres from the point the gimbal turns about, in world axes. */
        final double[] lens = new double[3];
        /** How much to use it where others saw the same thing. */
        double weight = 1;

        Frame(int[] pixels, int width, int height, double focal, double yaw, double pitch) {
            this.pixels = pixels;
            this.width = width;
            this.height = height;
            this.focal = given = focal;
            this.yaw = yaw;
            this.pitch = pitch;
            double sy = Math.sin(yaw), cy = Math.cos(yaw), sp = Math.sin(pitch), cp = Math.cos(pitch);
            turn = new double[] { cy, -sp * sy, cp * sy, 0, cp, sp, -sy, -sp * cy, cp * cy };
            started = turn.clone();
        }

        double hfov() { return 2 * Math.atan(width / (2 * focal)); }
        double vfov() { return 2 * Math.atan(height / (2 * focal)); }
        double halfDiagonal() { return Math.atan(Math.hypot(width, height) / (2 * focal)); }

        /**
         * Where the world direction (x, y, z) falls, as pixel coordinates in out, which may be
         * outside the picture. False if it is behind or far off to the side.
         */
        boolean see(double x, double y, double z, double[] out) {
            double ahead = turn[2] * x + turn[5] * y + turn[8] * z;
            if (ahead <= 0) return false;
            double right = (turn[0] * x + turn[3] * y + turn[6] * z) / ahead;
            double up = (turn[1] * x + turn[4] * y + turn[7] * z) / ahead;
            double r = right * right + up * up;
            // Far outside the lens the distortion formula means nothing, and can fold back.
            if (r * focal * focal > 0.4 * ((double) width * width + (double) height * height)) return false;
            double stretch = focal * (1 + k1 * r + k2 * r * r);
            out[0] = (width - 1) / 2.0 + stretch * right;
            out[1] = (height - 1) / 2.0 - stretch * up;
            return true;
        }

        /** The world direction that the pixel (u, v) looks in, as a unit vector in out. */
        void look(double u, double v, double[] out) {
            double right = (u - (width - 1) / 2.0) / focal, up = ((height - 1) / 2.0 - v) / focal;
            double x = right, y = up;
            for (int i = 0; i < 5; i++) {
                double r = x * x + y * y, stretch = 1 + k1 * r + k2 * r * r;
                x = right / stretch;
                y = up / stretch;
            }
            double length = Math.sqrt(x * x + y * y + 1);
            for (int i = 0; i < 3; i++) {
                out[i] = (turn[3 * i] * x + turn[3 * i + 1] * y + turn[3 * i + 2]) / length;
            }
        }

        /** Turns the picture about one of its own axes: 0 right, 1 up, 2 ahead. */
        void rotate(int axis, double angle) {
            int a = (axis + 1) % 3, b = (axis + 2) % 3;
            double s = Math.sin(angle), c = Math.cos(angle);
            for (int row = 0; row < 9; row += 3) {
                double p = turn[row + a], q = turn[row + b];
                turn[row + a] = p * c + q * s;
                turn[row + b] = q * c - p * s;
            }
        }

        /** Turns the picture to the right about the vertical. */
        void rotateAbout(double angle) {
            double s = Math.sin(angle), c = Math.cos(angle);
            for (int column = 0; column < 3; column++) {
                double x = turn[column], z = turn[6 + column];
                turn[column] = x * c + z * s;
                turn[6 + column] = z * c - x * s;
            }
        }

        /** How far it has been turned from where the gimbal said, about each of its own axes. */
        double[] turned() {
            double[] m = new double[9];
            for (int i = 0; i < 3; i++) {
                for (int j = 0; j < 3; j++) {
                    for (int k = 0; k < 3; k++) m[3 * i + j] += started[3 * k + i] * turn[3 * k + j];
                }
            }
            return new double[] { (m[7] - m[5]) / 2, (m[2] - m[6]) / 2, (m[3] - m[1]) / 2 };
        }

        /** Moves a place in out by the bending there. False if that takes it off the picture. */
        boolean place(double[] out) {
            if (bend != null) {
                double u = Math.max(0, Math.min(1, out[0] / (width - 1))) * (across - 1);
                double v = Math.max(0, Math.min(1, out[1] / (height - 1))) * (down - 1);
                int i = Math.min((int) u, across - 2), j = Math.min((int) v, down - 2);
                double a = u - i, b = v - j;
                int p = 2 * (j * across + i), q = p + 2 * across;
                for (int k = 0; k < 2; k++) {
                    out[k] += (bend[p + k] * (1 - a) + bend[p + 2 + k] * a) * (1 - b)
                            + (bend[q + k] * (1 - a) + bend[q + 2 + k] * a) * b;
                }
            }
            return out[0] >= 0 && out[1] >= 0 && out[0] <= width - 1 && out[1] <= height - 1;
        }
    }

    // Up to here a colour correction is applied in full.
    private static final double KNEE = 80;

    /**
     * A channel value under a colour correction. The correction eases off towards white, which
     * stays white: the cameras differ far more in the shadows than in a bright sky, and simply
     * multiplying would burn the sky out and tint it. Darkening that all three channels share
     * burns nothing out, so is applied in full; white then stays neutral.
     *
     * @param shared the darkening common to the three channels: their largest gain, at most 1
     */
    static double toned(double v, double gain, double shared) {
        double rest = gain / shared;
        if (v <= KNEE) return v * gain;
        return shared * (KNEE * rest + (v - KNEE) * (255 - KNEE * rest) / (255 - KNEE));
    }

    /**
     * How near things are in each direction, as one over metres from the pivot (0 is far off),
     * on a grid from straight up to straight down and all the way round.
     */
    static final class Depth {
        static final int ACROSS = 60, DOWN = 31;
        final float[] near = new float[ACROSS * DOWN];

        /** The four grid points around (yaw, latitude), and how much each counts there. */
        static void around(double yaw, double lat, int[] points, double[] shares) {
            double u = (yaw / TURN + 0.5) * ACROSS;
            u -= Math.floor(u / ACROSS) * ACROSS;
            double v = Math.max(0, Math.min(DOWN - 1.000001, (0.5 - lat / Math.PI) * (DOWN - 1)));
            int i = (int) u % ACROSS, j = (int) v, next = (i + 1) % ACROSS;
            double a = u - Math.floor(u), b = v - j;
            points[0] = j * ACROSS + i;
            points[1] = j * ACROSS + next;
            points[2] = points[0] + ACROSS;
            points[3] = points[1] + ACROSS;
            shares[0] = (1 - a) * (1 - b);
            shares[1] = a * (1 - b);
            shares[2] = (1 - a) * b;
            shares[3] = a * b;
        }

        double at(double yaw, double lat) {
            int[] p = new int[4];
            double[] w = new double[4];
            around(yaw, lat, p, w);
            return w[0] * near[p[0]] + w[1] * near[p[1]] + w[2] * near[p[2]] + w[3] * near[p[3]];
        }
    }

    /** The stitched picture and where it sits on the whole sphere, all in pixels. */
    static final class Result {
        int[] pixels;
        int width, height, fullWidth, fullHeight, left, top;
    }

    private static final double TURN = 2 * Math.PI;
    private static final double BLEND = Math.toRadians(4);

    // ---- sampling ----

    /** A smaller copy, each pixel the average of a square of the original. */
    private static Frame shrink(Frame f, int by) {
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

    private static void colours(Frame f, double u, double v, float[] out) {
        int x = Math.max(0, Math.min((int) u, f.width - 2)), y = Math.max(0, Math.min((int) v, f.height - 2));
        float a = (float) (u - x), b = (float) (v - y);
        int at = y * f.width + x;
        int p = f.pixels[at], q = f.pixels[at + 1], r = f.pixels[at + f.width], t = f.pixels[at + f.width + 1];
        for (int c = 0; c < 3; c++) {
            int shift = 16 - 8 * c;
            float high = (p >> shift & 255) * (1 - a) + (q >> shift & 255) * a;
            float low = (r >> shift & 255) * (1 - a) + (t >> shift & 255) * a;
            out[c] = high * (1 - b) + low * b;
        }
    }

    // ---- composing ----

    /**
     * Draws the frames into an equirectangular picture whose middle faces yaw 0. Every part
     * that any frame saw is kept. Broad colour and light are blended widely where pictures
     * overlap, but fine detail comes from one picture only, so that nothing is seen double.
     *
     * @param sphere the whole 360 by 180 degrees, unseen parts filled; otherwise cropped to the
     *               band the frames cover
     */
    static Result compose(List<Frame> frames, int maxWidth, boolean sphere) {
        return compose(frames, null, maxWidth, sphere, () -> { });
    }

    /** @param check run now and then, and may throw to give up */
    static Result compose(List<Frame> frames, Depth depth, int maxWidth, boolean sphere, Runnable check) {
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
        // Each picture much reduced is its broad colour; what it has beyond that is the detail.
        Frame[] broad = new Frame[n];
        double[] reach = new double[n];
        for (int i = 0; i < n; i++) {
            Frame f = frames.get(i);
            broad[i] = shrink(f, Math.max(1, Math.max(f.width, f.height) / 48));
            reach[i] = Math.cos(Math.min(Math.PI, f.halfDiagonal() * 1.3));
        }

        int[] all = new int[fullWidth * fullHeight];   // 0 where nothing was seen
        IntStream.range(0, fullHeight).parallel().forEach(y -> {
            check.run();
            double lat = Math.PI / 2 - (y + 0.5) * perPixel;
            double flat = Math.cos(lat), up = Math.sin(lat);
            int[] who = new int[n];
            double[] us = new double[n], vs = new double[n], middle = new double[n];
            double[] at = new double[2];
            float[] soft = new float[3], fine = new float[3], here = new float[3], smooth = new float[3];
            for (int x = 0; x < fullWidth; x++) {
                double dx = flat * sinX[x], dz = flat * cosX[x];
                double near = depth == null ? 0 : depth.at(-Math.PI + (x + 0.5) * perPixel, lat);
                int count = 0;
                double best = 0;
                for (int i = 0; i < n; i++) {
                    Frame f = frames.get(i);
                    if (dx * f.turn[2] + up * f.turn[5] + dz * f.turn[8] < reach[i]) continue;
                    if (!f.see(dx - near * f.lens[0], up - near * f.lens[1], dz - near * f.lens[2], at)
                            || !f.place(at)) continue;
                    who[count] = i;
                    us[count] = at[0];
                    vs[count] = at[1];
                    // Nearest the middle of a picture is where it is at its best.
                    middle[count] = (1 - Math.abs(2 * at[0] / (f.width - 1) - 1))
                            * (1 - Math.abs(2 * at[1] / (f.height - 1) - 1)) + 1e-6;
                    // Broad colour goes by weight x middle^2, so detail goes by its square root: where
                    // the two chose different pictures, one from each made a haze with ghosts in it.
                    best = Math.max(best, middle[count] * Math.sqrt(f.weight));
                    count++;
                }
                if (count == 0) continue;
                double wide = 0, narrow = 0;
                for (int c = 0; c < 3; c++) soft[c] = fine[c] = 0;
                for (int k = 0; k < count; k++) {
                    Frame f = frames.get(who[k]);
                    Frame small = broad[who[k]];
                    double w = middle[k] * middle[k] * f.weight;
                    // Detail from the best, shared only where another is nearly as good.
                    double d = Math.max(0, middle[k] * Math.sqrt(f.weight) / best - 0.85);
                    int by = f.width / small.width;
                    colours(small, Math.max(0, Math.min(small.width - 1, (us[k] + 0.5) / by - 0.5)),
                            Math.max(0, Math.min(small.height - 1, (vs[k] + 0.5) / by - 0.5)), smooth);
                    wide += w;
                    double all3 = Math.min(1, Math.max(f.gain[0], Math.max(f.gain[1], f.gain[2])));
                    for (int c = 0; c < 3; c++) soft[c] += (float) (w * toned(smooth[c], f.gain[c], all3));
                    if (d == 0) continue;
                    colours(f, us[k], vs[k], here);
                    narrow += d;
                    for (int c = 0; c < 3; c++) fine[c] += (float) (d * (toned(here[c], f.gain[c], all3) - toned(smooth[c], f.gain[c], all3)));
                }
                int out = 0xFF000000;
                for (int c = 0; c < 3; c++) {
                    double v = soft[c] / wide + fine[c] / narrow;
                    out |= (int) Math.max(0, Math.min(255, v + 0.5)) << 16 - 8 * c;
                }
                all[y * fullWidth + x] = out;
            }
        });

        int left = 0, top = 0, width = fullWidth, height = fullHeight;
        if (sphere) {
            // Soft colour from all around, so that there is no black hole to look into.
            BitSet unseen = new BitSet(all.length);
            for (int i = 0; i < all.length; i++) if (all[i] == 0) unseen.set(i);
            fill(all, fullWidth, fullHeight);
            calm(all, unseen, fullWidth, fullHeight);
        } else {
            // The columns seen at the height the camera pointed, then the rows nearly all of them have.
            double middle = 0;
            for (Frame f : frames) middle += Math.asin(Math.max(-1, Math.min(1, f.turn[5]))) / n;
            int row = (int) Math.max(0, Math.min(fullHeight - 1, (Math.PI / 2 - middle) / perPixel));
            double heading = 0;
            for (Frame f : frames) heading += Math.atan2(f.turn[2], f.turn[8]) / n;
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
        if (out != all) {
            for (int y = 0; y < height; y++) System.arraycopy(all, (top + y) * fullWidth + left, out, y * width, width);
        }
        // Rows are kept that are nearly all seen: colour in the few notches left in them.
        fill(out, width, height);
        for (int i = 0; i < out.length; i++) out[i] |= 0xFF000000;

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

    /**
     * Towards the top and bottom a row of the sphere goes round a smaller and smaller circle, so
     * what was filled in there showed as rays meeting at a point. This averages it round the circle.
     */
    static void calm(int[] pixels, BitSet filled, int width, int height) {
        long[] sum = new long[3 * (width + 1)];
        for (int y = 0; y < height; y++) {
            double round = Math.sin(Math.PI * (y + 0.5) / height); // the circle, against the middle row's
            if (round > 0.35) continue;                            // further than 20 degrees from a pole
            // The same four degrees of the sphere each way, so ever more of the row, up to all of it.
            int reach = (int) Math.min((width - 1) / 2, width * 4 / 360 / round);
            for (int x = 0; x < width; x++) {
                int p = pixels[y * width + x];
                for (int c = 0; c < 3; c++) sum[3 * x + 3 + c] = sum[3 * x + c] + (p >> 16 - 8 * c & 255);
            }
            for (int x = 0; x < width; x++) {
                if (!filled.get(y * width + x)) continue;
                int from = x - reach, to = x + reach + 1, out = 0xFF000000;
                for (int c = 0; c < 3; c++) {
                    long total = sum[3 * Math.min(width, to) + c] - sum[3 * Math.max(0, from) + c];
                    if (from < 0) total += sum[3 * width + c] - sum[3 * (width + from) + c];
                    if (to > width) total += sum[3 * (to - width) + c];
                    out |= (int) ((total + reach) / (2 * reach + 1)) << 16 - 8 * c;
                }
                pixels[y * width + x] = out;
            }
        }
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
     * Lifts the shadows of a mostly dark picture, such as a room beside the bright screen that
     * set the exposure. Black stays black and white stays white, so nothing washes out.
     */
    static void brighten(int[] pixels) {
        int[] count = new int[256];
        for (int p : pixels) count[light(p)]++;
        int middle = 0;
        for (int below = count[0]; below <= pixels.length / 2; below += count[middle]) middle++;
        double m = Math.max(1, middle) / 255.0, wanted = 0.25;
        if (m >= wanted) return;
        // The curve x(1 + a(1 - x)^4) lifts dark tones and hardly touches the rest.
        double a = Math.min(2, (wanted / m - 1) / Math.pow(1 - m, 4));
        double[] gain = new double[256];
        for (int i = 0; i < 256; i++) gain[i] = 1 + a * Math.pow(1 - i / 255.0, 4);
        for (int i = 0; i < pixels.length; i++) {
            int p = pixels[i];
            // No further than takes its strongest channel to full, or bright colours would change hue.
            int most = Math.max(p >> 16 & 255, Math.max(p >> 8 & 255, p & 255));
            double g = Math.min(gain[light(p)], 255.0 / Math.max(1, most));
            pixels[i] = p & 0xFF000000 | Math.min(255, (int) ((p >> 16 & 255) * g + 0.5)) << 16
                    | Math.min(255, (int) ((p >> 8 & 255) * g + 0.5)) << 8 | Math.min(255, (int) ((p & 255) * g + 0.5));
        }
    }

    private static int light(int p) { return ((p >> 16 & 255) * 2 + (p >> 8 & 255) * 5 + (p & 255)) >> 3; }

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
