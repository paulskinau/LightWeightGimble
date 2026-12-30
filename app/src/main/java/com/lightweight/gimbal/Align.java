package com.lightweight.gimbal;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Lines up the pictures of a 360 photo by the details they share; the gimbal's angles are only
 * where it starts. First each picture is turned, and the lens measured, until the details agree.
 * The lens sits away from the point the gimbal turns about, so close things still land in
 * slightly different places, which a gentle bending of each picture takes up. Last, colour and
 * brightness are evened out.
 */
final class Align {
    private Align() { }

    /** A detail seen in two pictures, and where it is in the pixels of each. */
    static final class Match {
        int a, b;
        double ax, ay, bx, by;
        /** One over its distance from the pivot, in metres. */
        double near = 0.8;
        /** What the pictures can say about that: how far the match moves, in radians, per unit of it. */
        double told;
        /** The fit of this match's distance, for working it out after the rest. */
        double[] with;
        double pull, stiff;
    }

    static Pano.Depth solve(List<Pano.Frame> frames, Runnable check) {
        return solve(frames, new Calibration(), check);
    }

    /** @param known what has been measured about these cameras, for the search to start from */
    static Pano.Depth solve(List<Pano.Frame> frames, Calibration known, Runnable check) {
        Lined lined = lineUp(frames, known, check);
        Pano.Depth depth = lined.depth;
        bend(frames, depth, agreeing(frames, depth, lined.matches));
        check.run();
        tones(frames, depth);
        colour(frames, depth);
        even(frames, depth);
        return depth;
    }

    /** What measure() found: the calibration, or else why there is none. */
    static final class Measured {
        Calibration found;
        String fault;
    }

    // As many agreeing details as it takes to trust a measurement: a garden gives thousands among
    // the main camera's pictures, and hundreds between those and the selfie camera's.
    private static final int ENOUGH = 800, ENOUGH_ACROSS = 100;

    /**
     * Measures the cameras from the pictures of a whole 360, both cameras' among them, taking
     * nothing from earlier measurements. The pictures are not changed, only where they face.
     */
    static Measured measure(List<Pano.Frame> frames, Runnable check) {
        Lined lined = lineUp(frames, new Calibration(), check);
        int rear = 0, across = 0;
        for (Match m : agreeing(frames, lined.depth, lined.matches)) {
            int cameras = frames.get(m.a).camera + frames.get(m.b).camera;
            if (cameras == 0) rear++;
            if (cameras == 1) across++;
        }
        Measured out = new Measured();
        if (rear < ENOUGH || across < ENOUGH_ACROSS) {
            out.fault = "Too little to see. Try where there is detail all round";
            return out;
        }
        Calibration c = new Calibration();
        for (Pano.Frame f : frames) {
            c.size[f.camera] = f.focal / f.given;
            c.k1[f.camera] = f.k1;
            c.k2[f.camera] = f.k2;
            if (f.camera > 0) c.selfieView = Math.toDegrees(f.hfov());
        }
        System.arraycopy(lined.rig.fitted, 0, c.mount, 0, c.mount.length);
        System.arraycopy(lined.rig.at, 0, c.at, 0, c.at.length);
        c.measured = true;
        if (c.plausible()) out.found = c;
        else out.fault = "The measurements made no sense. Try again";
        return out;
    }

    private static final class Lined {
        Rig rig;
        List<Match> matches;
        Pano.Depth depth;
    }

    /** Turns the pictures and fits the lenses until the details they share agree. */
    private static Lined lineUp(List<Pano.Frame> frames, Calibration known, Runnable check) {
        for (Pano.Frame f : frames) {
            f.focal = f.given * known.size[f.camera];
            f.k1 = known.k1[f.camera];
            f.k2 = known.k2[f.camera];
        }
        int n = frames.size();
        Grey[][] grey = new Grey[n][];
        double[][][] corners = new double[n][][];
        IntStream.range(0, n).parallel().forEach(i -> {
            grey[i] = levels(frames.get(i));
        });
        // One at a time: the working space for this is large, and memory is short.
        for (int i = 0; i < n; i++) corners[i] = corners(grey[i][0]);
        Rig rig = new Rig(frames, known);
        check.run();
        // Twice: the second search starts from where the first one put the pictures. Once more if
        // the second camera's size was still settling, as its search then looked in the wrong places.
        Pano.Depth depth = null;
        List<Match> matches = null;
        double second = known.size[1];
        boolean settled = false;
        for (int pass = 0; !settled; pass++) {
            matches = match(frames, grey, corners, depth, Math.toRadians(pass == 0 ? 8 : 5), check);
            check.run();
            turn(frames, rig, matches);
            check.run();
            double before = second;
            second = secondSize(frames);
            settled = pass == 2 || pass == 1 && Math.abs(second / before - 1) < SETTLED;
            if (settled) centre(frames, matches);
            depth = depths(frames, matches);
        }
        Lined out = new Lined();
        out.rig = rig;
        out.matches = matches;
        out.depth = depth;
        return out;
    }

    /** The second camera's measured size as a multiple of the stated one, or 1 without one. */
    private static double secondSize(List<Pano.Frame> frames) {
        for (Pano.Frame f : frames) if (f.camera > 0) return f.focal / f.given;
        return 1;
    }

    /**
     * Makes the picture's viewpoint where the lens was on average, rather than the point the
     * gimbal turns about, so that the pictures need as little shifting as can be.
     */
    private static void centre(List<Pano.Frame> frames, List<Match> matches) {
        double[] middle = new double[3], d = new double[3];
        int count = 0;
        for (Pano.Frame f : frames) {
            if (f.camera != 0) continue;
            for (int k = 0; k < 3; k++) middle[k] += f.lens[k];
            count++;
        }
        for (int k = 0; k < 3; k++) middle[k] /= count;
        for (Match m : matches) {
            along(frames.get(m.a), m.ax, m.ay, m.near, d);
            double x = d[0] - m.near * middle[0], y = d[1] - m.near * middle[1], z = d[2] - m.near * middle[2];
            double length = Math.sqrt(x * x + y * y + z * z);
            m.near /= length;
            m.told *= length;
        }
        for (Pano.Frame f : frames) {
            for (int k = 0; k < 3; k++) f.lens[k] -= middle[k];
        }
    }

    /**
     * Where each lens was. It rides on the tilting part of the gimbal, at the same place there
     * in every picture from one camera, and that part rides on an arm that only pans.
     */
    private static final class Rig {
        /** The panning arm and the tilting head in each picture, as rotations. */
        final double[][] arm, head;
        /**
         * For each picture from the other camera, the first camera's picture taken from the same
         * gimbal position or the nearest to it, or -1.
         */
        final int[] twin;
        /** How far the other camera is from facing exactly backwards, about its own axes. */
        final double[] fitted;
        final Calibration known;
        /** The end of the arm, then the lens of each camera from there, in metres. */
        final double[] at = new double[9], guess = new double[9];

        Rig(List<Pano.Frame> frames, Calibration known) {
            this.known = known;
            fitted = known.mount.clone();
            int n = frames.size();
            arm = new double[n][];
            head = new double[n][];
            for (int i = 0; i < n; i++) {
                Pano.Frame f = frames.get(i);
                // The other camera faces the opposite way, and tips down as the first tips up.
                double pan = f.camera == 0 ? f.yaw : f.yaw - Math.PI, tilt = f.camera == 0 ? f.pitch : -f.pitch;
                arm[i] = new Pano.Frame(null, 1, 1, 1, pan, 0).turn;
                head[i] = new Pano.Frame(null, 1, 1, 1, pan, tilt).turn;
            }
            twin = new int[n];
            for (int i = 0; i < n; i++) twin[i] = frames.get(i).camera == 0 ? -1 : behind(frames, i);
            System.arraycopy(known.at, 0, guess, 0, guess.length);
            System.arraycopy(guess, 0, at, 0, at.length);
            place(frames);
        }

        /** Whether there are pictures from the other camera to hold to the first's. */
        boolean paired() { return Arrays.stream(twin).anyMatch(t -> t >= 0); }

        /** The first camera's picture looking nearest to straight the other way from picture i. */
        private static int behind(List<Pano.Frame> frames, int i) {
            double[] t = frames.get(i).turn;
            // With some lenses the two cameras stop at different pans, up to half a step apart.
            double best = Math.cos(Math.toRadians(35));
            int found = -1;
            for (int j = 0; j < frames.size(); j++) {
                double[] u = frames.get(j).turn;
                double against = -(t[2] * u[2] + t[5] * u[5] + t[8] * u[8]);
                if (frames.get(j).camera == 0 && against > best) {
                    best = against;
                    found = j;
                }
            }
            return found;
        }

        void place(List<Pano.Frame> frames) {
            for (int i = 0; i < arm.length; i++) {
                Pano.Frame f = frames.get(i);
                for (int r = 0; r < 3; r++) f.lens[r] = 0;
                for (int k = 0; k < 9; k++) move(f, i, k, at[k]);
            }
        }

        /** Moves picture i's lens as changing number k of the rig by that much would. */
        void move(Pano.Frame f, int i, int k, double by) {
            if (k >= 3 && (k - 3) / 3 != f.camera) return;
            double[] turn = k < 3 ? arm[i] : head[i];
            for (int r = 0; r < 3; r++) f.lens[r] += turn[3 * r + k % 3] * by;
        }
    }

    // ---- finding details ----

    private static final class Grey {
        final float[] v;
        final int w, h;
        /** Pixels of the picture to one of these. */
        final int by;

        Grey(int w, int h, int by) {
            this.v = new float[w * h];
            this.w = w;
            this.h = h;
            this.by = by;
        }

        /** Between the pixels, or NaN outside. */
        float at(double x, double y) {
            if (x < 0 || y < 0 || x >= w - 1 || y >= h - 1) return Float.NaN;
            int i = (int) x, j = (int) y, p = j * w + i;
            float a = (float) (x - i), b = (float) (y - j);
            float high = v[p] + (v[p + 1] - v[p]) * a, low = v[p + w] + (v[p + w + 1] - v[p + w]) * a;
            return high + (low - high) * b;
        }
    }

    /** The picture in grey, at about 1000 pixels long and then halved while still worth it. */
    private static Grey[] levels(Pano.Frame f) {
        int by = Math.max(1, (int) Math.round(Math.max(f.width, f.height) / 1000.0));
        Grey first = new Grey(f.width / by, f.height / by, by);
        for (int y = 0; y < first.h; y++) {
            for (int x = 0; x < first.w; x++) {
                int sum = 0;
                for (int j = 0; j < by; j++) {
                    for (int i = 0; i < by; i++) {
                        int p = f.pixels[(y * by + j) * f.width + x * by + i];
                        sum += (p >> 16 & 255) * 2 + (p >> 8 & 255) * 5 + (p & 255);
                    }
                }
                first.v[y * first.w + x] = sum / (8f * by * by);
            }
        }
        List<Grey> all = new ArrayList<>();
        all.add(first);
        for (Grey g = first; all.size() < 3 && Math.max(g.w, g.h) >= 400; ) {
            Grey half = new Grey(g.w / 2, g.h / 2, g.by * 2);
            for (int y = 0; y < half.h; y++) {
                for (int x = 0; x < half.w; x++) {
                    int p = 2 * y * g.w + 2 * x;
                    half.v[y * half.w + x] = (g.v[p] + g.v[p + 1] + g.v[p + g.w] + g.v[p + g.w + 1]) / 4;
                }
            }
            all.add(g = half);
        }
        return all.toArray(new Grey[0]);
    }

    /** The most corner-like point of each small square that has one, as {x, y}. */
    private static double[][] corners(Grey g) {
        int w = g.w, h = g.h;
        double[] xx = new double[(w + 1) * (h + 1)], yy = new double[xx.length], xy = new double[xx.length];
        for (int y = 0; y < h; y++) {
            double a = 0, b = 0, c = 0;
            for (int x = 0; x < w; x++) {
                if (x > 0 && y > 0 && x < w - 1 && y < h - 1) {
                    double dx = (g.v[y * w + x + 1] - g.v[y * w + x - 1]) / 2;
                    double dy = (g.v[(y + 1) * w + x] - g.v[(y - 1) * w + x]) / 2;
                    a += dx * dx;
                    b += dy * dy;
                    c += dx * dy;
                }
                int at = (y + 1) * (w + 1) + x + 1;
                xx[at] = xx[at - w - 1] + a;
                yy[at] = yy[at - w - 1] + b;
                xy[at] = xy[at - w - 1] + c;
            }
        }
        int cell = Math.max(12, Math.max(w, h) / 22), margin = 8, r = 3;
        List<double[]> found = new ArrayList<>();
        for (int top = margin; top < h - margin; top += cell) {
            for (int left = margin; left < w - margin; left += cell) {
                double best = 3;
                double[] at = null;
                for (int y = top; y < Math.min(top + cell, h - margin); y++) {
                    for (int x = left; x < Math.min(left + cell, w - margin); x++) {
                        double a = box(xx, w, x, y, r), b = box(yy, w, x, y, r), c = box(xy, w, x, y, r);
                        // The weaker of the two directions: an edge alone could slide along itself.
                        double weaker = ((a + b) / 2 - Math.hypot((a - b) / 2, c)) / ((2 * r + 1) * (2 * r + 1));
                        if (weaker > best) {
                            best = weaker;
                            at = new double[] { x, y };
                        }
                    }
                }
                if (at != null) found.add(at);
            }
        }
        return found.toArray(new double[0][]);
    }

    private static double box(double[] sums, int w, int x, int y, int r) {
        int above = (y - r) * (w + 1), below = (y + r + 1) * (w + 1);
        return sums[below + x + r + 1] - sums[below + x - r] - sums[above + x + r + 1] + sums[above + x - r];
    }

    private static List<Match> match(List<Pano.Frame> frames, Grey[][] grey, double[][][] corners,
            Pano.Depth depth, double reach, Runnable check) {
        return IntStream.range(0, frames.size()).parallel().mapToObj(i -> {
            List<Match> out = new ArrayList<>();
            Pano.Frame a = frames.get(i);
            for (int j = 0; j < frames.size(); j++) {
                Pano.Frame b = frames.get(j);
                if (j == i || apart(a, b) > (a.halfDiagonal() + b.halfDiagonal()) * 0.85) continue;
                check.run();
                for (double[] c : corners[i]) {
                    Match m = find(a, grey[i], c, b, grey[j], depth, reach);
                    if (m == null) continue;
                    m.a = i;
                    m.b = j;
                    out.add(m);
                }
            }
            return out;
        }).flatMap(List::stream).collect(Collectors.toList());
    }

    private static double apart(Pano.Frame a, Pano.Frame b) {
        double dot = a.turn[2] * b.turn[2] + a.turn[5] * b.turn[5] + a.turn[8] * b.turn[8];
        return Math.acos(Math.max(-1, Math.min(1, dot)));
    }

    /** Where the thing at a's pixel, at that nearness, is seen in b. */
    private static boolean across(Pano.Frame a, double x, double y, Pano.Frame b, double near, double[] out) {
        double[] d = new double[3];
        along(a, x, y, near, d);
        return b.see(d[0] - near * b.lens[0], d[1] - near * b.lens[1], d[2] - near * b.lens[2], out);
    }

    /**
     * The direction from the pivot, as a unit vector, of the thing at a's pixel: along the ray
     * from the lens, until 1 / near from the pivot.
     */
    private static void along(Pano.Frame a, double x, double y, double near, double[] d) {
        a.look(x, y, d);
        double ex = near * a.lens[0], ey = near * a.lens[1], ez = near * a.lens[2];
        double ed = ex * d[0] + ey * d[1] + ez * d[2];
        double far = Math.sqrt(Math.max(0, ed * ed - (ex * ex + ey * ey + ez * ez) + 1)) - ed;
        d[0] = ex + far * d[0];
        d[1] = ey + far * d[1];
        d[2] = ez + far * d[2];
    }

    /** How near the thing at a's pixel is, going by the grid. */
    private static double nearness(Pano.Frame a, double x, double y, Pano.Depth depth) {
        double near = 0.8;
        if (depth == null) return near;
        double[] d = new double[3];
        for (int i = 0; i < 2; i++) {
            along(a, x, y, near, d);
            near = depth.at(Math.atan2(d[0], d[2]), Math.atan2(d[1], Math.hypot(d[0], d[2])));
        }
        return near;
    }

    private static Match find(Pano.Frame a, Grey[] ga, double[] corner, Pano.Frame b, Grey[] gb,
            Pano.Depth depth, double reach) {
        int by = ga[0].by;
        double ax = (corner[0] + 0.5) * by - 0.5, ay = (corner[1] + 0.5) * by - 0.5;
        double[] q = new double[2], qx = new double[2], qy = new double[2];
        double near = nearness(a, ax, ay, depth);
        if (!across(a, ax, ay, b, near, q)) return null;
        if (q[0] < 0 || q[1] < 0 || q[0] > b.width - 1 || q[1] > b.height - 1) return null;
        // How the picture is stretched and rolled between the two, near here.
        if (!across(a, ax + 8, ay, b, near, qx) || !across(a, ax, ay + 8, b, near, qy)) return null;
        double xx = (qx[0] - q[0]) / 8, yx = (qx[1] - q[1]) / 8, xy = (qy[0] - q[0]) / 8, yy = (qy[1] - q[1]) / 8;

        int top = Math.min(ga.length, gb.length) - 1;
        double moveX = 0, moveY = 0, score = 0;
        for (int level = top; level >= 0; level--) {
            int step = ga[level].by;
            int r = level == top ? 5 : 6, size = (2 * r + 1) * (2 * r + 1);
            int far = level == top ? (int) Math.ceil(reach * b.focal / gb[level].by) : 2;
            float[] patch = new float[size];
            double[] px = new double[size], py = new double[size];
            double sum = 0, squares = 0;
            for (int j = -r, k = 0; j <= r; j++) {
                for (int i = -r; i <= r; i++, k++) {
                    float v = ga[level].at((ax + 0.5) / step - 0.5 + i, (ay + 0.5) / step - 0.5 + j);
                    if (Float.isNaN(v)) return null;
                    patch[k] = v;
                    sum += v;
                    squares += v * v;
                    px[k] = (q[0] + xx * i * step + xy * j * step + 0.5) / gb[level].by - 0.5;
                    py[k] = (q[1] + yx * i * step + yy * j * step + 0.5) / gb[level].by - 0.5;
                }
            }
            double spread = Math.sqrt(Math.max(0, squares - sum * sum / size));
            if (spread < 4 * Math.sqrt(size)) return null; // too plain to tell
            for (int k = 0; k < size; k++) patch[k] = (float) ((patch[k] - sum / size) / spread);

            int wide = 2 * far + 1;
            float[] scores = new float[wide * wide];
            Arrays.fill(scores, -2);
            double cx = level == top ? 0 : moveX * 2, cy = level == top ? 0 : moveY * 2;
            int bestX = 0, bestY = 0;
            float best = -2;
            for (int j = -far; j <= far; j++) {
                for (int i = -far; i <= far; i++) {
                    float s = correlate(gb[level], patch, px, py, cx + i, cy + j);
                    scores[(j + far) * wide + i + far] = s;
                    if (s > best) {
                        best = s;
                        bestX = i;
                        bestY = j;
                    }
                }
            }
            if (best < (level == 0 ? 0.8f : 0.65f)) return null;
            if (level == top) {
                if (Math.abs(bestX) == far || Math.abs(bestY) == far) return null;
                float second = -2;
                for (int j = -far; j <= far; j++) {
                    for (int i = -far; i <= far; i++) {
                        if (Math.abs(i - bestX) <= 2 && Math.abs(j - bestY) <= 2) continue;
                        second = Math.max(second, scores[(j + far) * wide + i + far]);
                    }
                }
                // Lines of text and other repeats look right in several places.
                if (1 - best > 0.8f * (1 - second)) return null;
            }
            moveX = cx + bestX;
            moveY = cy + bestY;
            score = best;
            if (level == 0) {
                moveX += peak(scores, wide, bestX + far, bestY + far, 1);
                moveY += peak(scores, wide, bestX + far, bestY + far, wide);
            }
        }
        Match m = new Match();
        m.near = near;
        m.ax = ax;
        m.ay = ay;
        m.bx = q[0] + moveX * gb[0].by;
        m.by = q[1] + moveY * gb[0].by;
        return score > 0 ? m : null;
    }

    private static float correlate(Grey g, float[] patch, double[] px, double[] py, double dx, double dy) {
        float sum = 0, squares = 0, both = 0;
        for (int k = 0; k < patch.length; k++) {
            float v = g.at(px[k] + dx, py[k] + dy);
            if (Float.isNaN(v)) return -2;
            sum += v;
            squares += v * v;
            both += v * patch[k];
        }
        float spread = squares - sum * sum / patch.length;
        return spread < 1 ? -2 : (float) (both / Math.sqrt(spread));
    }

    /** How far between the pixels the best score really is, from it and its two neighbours. */
    private static double peak(float[] scores, int wide, int x, int y, int step) {
        if (x < 1 || y < 1 || x > wide - 2 || y > wide - 2) return 0;
        int at = y * wide + x;
        double low = scores[at - step], mid = scores[at], high = scores[at + step];
        double bow = low - 2 * mid + high;
        return low < -1 || high < -1 || bow >= 0 ? 0 : Math.max(-0.5, Math.min(0.5, (low - high) / (2 * bow)));
    }

    // ---- turning ----

    /** How far off, in radians, a match is with its thing at that nearness. */
    private static boolean error(Pano.Frame a, Pano.Frame b, Match m, double near, double[] out) {
        if (!across(a, m.ax, m.ay, b, near, out)) return false;
        out[0] = (out[0] - m.bx) / b.focal;
        out[1] = (out[1] - m.by) / b.focal;
        return true;
    }

    private static final double DATA = Math.toRadians(0.3), USUAL = 0.8, VARIES = 1.0, NEAREST = 4;
    // How well the two cameras are fitted to the phone: backwards from each other to about this,
    // with their lenses about this far apart. Each is held as firmly as this many matches would.
    private static final double FITTED = Math.toRadians(0.7), APART = 0.02;
    private static final int AS_MANY_AS = 200;
    // A phone's figure for how wide its selfie camera sees can be well out: this one's is about a
    // fifth too wide. So the second camera's size is whatever the pictures show, within these
    // multiples of the stated one.
    private static final double UNSURE = 0.25, SMALLEST = 0.8, LARGEST = 1.4, SETTLED = 0.03;
    // Where it has been measured it is held to that, but loosely enough for good pictures to
    // overrule: they differ from one 360 to another by a few percent.
    private static final double SURE = 0.007;
    // What the first camera's right, up and ahead are to the other, which faces the other way.
    private static final double[] MIRROR = { -1, 1, -1 };

    /**
     * Turns each picture, moves the lenses and adjusts each camera's focal length and distortion
     * until the matches agree: least squares, with matches that stay far out counting for little.
     * Each match also has its own distance, which is solved for on the side.
     */
    private static void turn(List<Pano.Frame> frames, Rig rig, List<Match> matches) {
        int n = frames.size();
        int cameras = 2, lenses = 3 * n + 3 * cameras, fitted = lenses + 9, size = fitted + 3;
        double[] sigma = { Math.toRadians(2), Math.toRadians(2), Math.toRadians(1) };
        double[] loose = { 0.04, 0.001, 0.04, 0.05, 0.05, 0.05, 0.05, 0.05, 0.05 };
        double[] scale = { 3, 3, 3, 3, 1.5, 1.5, 1.5, 0.8, 0.8, 0.8, 0.4, 0.4, 0.4, 0.3, 0.3, 0.3, 0.3, 0.3 };

        double[] at = new double[2], moved = new double[2];
        for (double step : scale) {
            double[][] normal = new double[size][size];
            double[] right = new double[size];
            double c = Math.toRadians(step);
            for (Match m : matches) {
                m.with = null;
                Pano.Frame a = frames.get(m.a), b = frames.get(m.b);
                // First the best distance for this match as things stand.
                double[] by = new double[2];
                boolean seen = true;
                for (int i = 0; i < 2 && seen; i++) {
                    seen = error(a, b, m, m.near, at) && error(a, b, m, m.near + 0.01, moved);
                    if (!seen) break;
                    by[0] = (moved[0] - at[0]) / 0.01;
                    by[1] = (moved[1] - at[1]) / 0.01;
                    double better = m.near - (by[0] * at[0] + by[1] * at[1] + (m.near - USUAL) * sq(DATA / VARIES))
                            / (by[0] * by[0] + by[1] * by[1] + sq(DATA / VARIES));
                    m.near = Math.max(0, Math.min(NEAREST, better));
                }
                if (!seen || !error(a, b, m, m.near, at)) continue;

                int[] index = new int[24];
                double[][] slope = new double[24][2];
                int count = 0;
                for (int k = 0; k < 6; k++) {
                    // Turning (0 to 2) is each picture's own; the lens (3 to 5) is its camera's.
                    int pa = k < 3 ? 3 * m.a + k : 3 * n + 3 * a.camera + k - 3;
                    int pb = k < 3 ? 3 * m.b + k : 3 * n + 3 * b.camera + k - 3;
                    double nudge = 1e-5;
                    for (Pano.Frame one : new Pano.Frame[] { a, b }) {
                        // Two pictures from one camera share its lens, so change both together.
                        boolean both = pa == pb;
                        if (both && one == b) continue;
                        // The first camera's pictures are the reference: what the other shares
                        // with them places the other's, and never moves them.
                        if (k < 3 && a.camera != b.camera && one.camera == 0) continue;
                        change(one, k, nudge);
                        if (both) change(b, k, nudge);
                        boolean got = error(a, b, m, m.near, moved);
                        change(one, k, -nudge);
                        if (both) change(b, k, -nudge);
                        if (!got) continue;
                        index[count] = one == a ? pa : pb;
                        slope[count][0] = (moved[0] - at[0]) / nudge;
                        slope[count][1] = (moved[1] - at[1]) / nudge;
                        count++;
                    }
                }
                for (int k = 0; k < 9; k++) {
                    double nudge = 1e-4;
                    rig.move(a, m.a, k, nudge);
                    rig.move(b, m.b, k, nudge);
                    boolean got = error(a, b, m, m.near, moved);
                    rig.move(a, m.a, k, -nudge);
                    rig.move(b, m.b, k, -nudge);
                    double x = (moved[0] - at[0]) / nudge, y = (moved[1] - at[1]) / nudge;
                    if (!got || x == 0 && y == 0) continue;
                    index[count] = lenses + k;
                    slope[count][0] = x;
                    slope[count][1] = y;
                    count++;
                }

                double w = 1 / ((1 + (at[0] * at[0] + at[1] * at[1]) / (c * c)) * DATA * DATA);
                // The distance is taken out of the equations: it can account for anything along its own direction.
                double stiff = w * (by[0] * by[0] + by[1] * by[1]) + 1 / sq(VARIES);
                double pull = w * (by[0] * at[0] + by[1] * at[1]) + (m.near - USUAL) / sq(VARIES);
                double[] with = new double[count];
                for (int i = 0; i < count; i++) with[i] = w * (by[0] * slope[i][0] + by[1] * slope[i][1]);
                for (int i = 0; i < count; i++) {
                    right[index[i]] -= w * (slope[i][0] * at[0] + slope[i][1] * at[1]) - with[i] * pull / stiff;
                    for (int j = 0; j < count; j++) {
                        normal[index[i]][index[j]] += w * (slope[i][0] * slope[j][0] + slope[i][1] * slope[j][1])
                                - with[i] * with[j] / stiff;
                    }
                }
                m.told = Math.hypot(by[0], by[1]);
                m.with = new double[size];
                for (int i = 0; i < count; i++) m.with[index[i]] += with[i];
                m.pull = pull;
                m.stiff = stiff;
            }
            // Stay near what the gimbal and the camera said unless the pictures say otherwise.
            // The other camera is fixed to the same phone, so it is out by just what its twin is,
            // seen from behind, and by how it is fitted. By itself it has too little to go on:
            // much of what it sees is dark or plain, and the angle it is out by can be mistaken
            // for things being close.
            for (int i = 0; i < n; i++) {
                double[] from = frames.get(i).turned();
                int twin = rig.twin[i];
                if (twin < 0) {
                    for (int k = 0; k < 3; k++) {
                        normal[3 * i + k][3 * i + k] += 1 / sq(sigma[k]);
                        right[3 * i + k] -= from[k] / sq(sigma[k]);
                    }
                    continue;
                }
                double[] theirs = frames.get(twin).turned();
                for (int k = 0; k < 3; k++) {
                    double off = from[k] - MIRROR[k] * theirs[k] - rig.fitted[k];
                    double w = AS_MANY_AS / sq(DATA);
                    int own = 3 * i + k, shared = fitted + k;
                    normal[own][own] += w;
                    normal[shared][shared] += w;
                    normal[own][shared] -= w;
                    normal[shared][own] -= w;
                    right[own] -= w * off;
                    right[shared] += w * off;
                }
            }
            for (int k = 0; k < 3; k++) {
                double w = AS_MANY_AS / sq(FITTED);
                normal[fitted + k][fitted + k] += w;
                right[fitted + k] -= w * (rig.fitted[k] - rig.known.mount[k]);
                if (!rig.paired()) continue;
                double apart = rig.at[6 + k] - rig.at[3 + k];
                w = AS_MANY_AS / sq(APART);
                int one = lenses + 3 + k, other = lenses + 6 + k;
                normal[one][one] += w;
                normal[other][other] += w;
                normal[one][other] -= w;
                normal[other][one] -= w;
                right[other] -= w * apart;
                right[one] += w * apart;
            }
            double[] spread = { 0.02, 0.06, 0.03 };
            for (int camera = 0; camera < cameras; camera++) {
                for (Pano.Frame f : frames) {
                    if (f.camera != camera) continue;
                    Calibration known = rig.known;
                    double[] now = { Math.log(f.focal / (f.given * known.size[camera])), f.k1 - known.k1[camera],
                            f.k2 - known.k2[camera] };
                    for (int k = 0; k < 3; k++) {
                        int i = 3 * n + 3 * camera + k;
                        // Held as firmly as this many matches would, however many there are;
                        // all but the second camera's size, for which the phone's own figure means little.
                        double w = camera > 0 && k == 0 ? 1 / sq(known.measured ? SURE : UNSURE) : 200 / sq(spread[k]);
                        normal[i][i] += w;
                        right[i] -= w * now[k];
                    }
                    break;
                }
            }
            for (int k = 0; k < 9; k++) {
                normal[lenses + k][lenses + k] += 1 / sq(loose[k]);
                right[lenses + k] -= (rig.at[k] - rig.guess[k]) / sq(loose[k]);
            }
            for (int i = 0; i < size; i++) normal[i][i] = normal[i][i] * 1.001 + 1e-6;
            double[] by = solve(normal, right);
            for (Match m : matches) {
                if (m.with == null) continue;
                double moves = m.pull;
                for (int i = 0; i < size; i++) moves += m.with[i] * by[i];
                m.near = Math.max(0, Math.min(NEAREST, m.near - moves / m.stiff));
            }
            for (int i = 0; i < n; i++) {
                Pano.Frame f = frames.get(i);
                for (int k = 0; k < 3; k++) f.rotate(k, by[3 * i + k]);
                for (int k = 0; k < 3; k++) change(f, 3 + k, by[3 * n + 3 * f.camera + k]);
                if (f.camera > 0) {
                    double usual = f.given * rig.known.size[1];
                    f.focal = Math.max(SMALLEST * usual, Math.min(LARGEST * usual, f.focal));
                }
            }
            for (int k = 0; k < 9; k++) rig.at[k] += by[lenses + k];
            for (int k = 0; k < 3; k++) rig.fitted[k] += by[fitted + k];
            rig.place(frames);
        }
    }

    private static double sq(double v) { return v * v; }

    /** Parameters 0 to 2 turn a picture about its own axes; 3 to 5 are its focal length and distortion. */
    private static void change(Pano.Frame f, int what, double by) {
        if (what < 3) f.rotate(what, by);
        else if (what == 3) f.focal *= Math.exp(by);
        else if (what == 4) f.k1 += by;
        else f.k2 += by;
    }

    /** A smooth grid of nearness fitted to what the matches say, mistakes counting for little. */
    private static Pano.Depth depths(List<Pano.Frame> frames, List<Match> matches) {
        int nodes = Pano.Depth.ACROSS * Pano.Depth.DOWN;
        List<int[]> points = new ArrayList<>();
        List<double[]> shares = new ArrayList<>();
        List<double[]> said = new ArrayList<>(); // nearness, how sure, weight
        double[] d = new double[3], at = new double[2];
        for (Match m : matches) {
            if (m.told == 0 || !error(frames.get(m.a), frames.get(m.b), m, m.near, at)) continue;
            if (Math.hypot(at[0], at[1]) > Math.toRadians(0.6)) continue;
            along(frames.get(m.a), m.ax, m.ay, m.near, d);
            int[] p = new int[4];
            double[] w = new double[4];
            Pano.Depth.around(Math.atan2(d[0], d[2]), Math.atan2(d[1], Math.hypot(d[0], d[2])), p, w);
            points.add(p);
            shares.add(w);
            said.add(new double[] { m.near, sq(m.told / DATA), 1 });
        }
        double[] v = new double[nodes];
        Arrays.fill(v, USUAL);
        double stiff = 200, still = 0.5;
        for (int round = 0; round < 4; round++) {
            double[] diagonal = new double[nodes], want = new double[nodes];
            for (int i = 0; i < nodes; i++) want[i] = still * USUAL;
            for (int i = 0; i < points.size(); i++) {
                for (int k = 0; k < 4; k++) want[points.get(i)[k]] += said.get(i)[2] * said.get(i)[1]
                        * shares.get(i)[k] * said.get(i)[0];
            }
            conjugate(x -> {
                double[] out = new double[nodes];
                for (int i = 0; i < points.size(); i++) {
                    int[] p = points.get(i);
                    double[] w = shares.get(i);
                    double e = (w[0] * x[p[0]] + w[1] * x[p[1]] + w[2] * x[p[2]] + w[3] * x[p[3]])
                            * said.get(i)[2] * said.get(i)[1];
                    for (int k = 0; k < 4; k++) out[p[k]] += w[k] * e;
                }
                for (int j = 0; j < Pano.Depth.DOWN; j++) {
                    for (int i = 0; i < Pano.Depth.ACROSS; i++) {
                        int p = j * Pano.Depth.ACROSS + i;
                        out[p] += still * x[p];
                        join(x, out, p, j * Pano.Depth.ACROSS + (i + 1) % Pano.Depth.ACROSS, stiff);
                        if (j + 1 < Pano.Depth.DOWN) join(x, out, p, p + Pano.Depth.ACROSS, stiff);
                    }
                }
                return out;
            }, want, v, 200);
            for (int i = 0; i < points.size(); i++) {
                int[] p = points.get(i);
                double[] w = shares.get(i);
                double off = w[0] * v[p[0]] + w[1] * v[p[1]] + w[2] * v[p[2]] + w[3] * v[p[3]] - said.get(i)[0];
                said.get(i)[2] = 1 / (1 + off * off * said.get(i)[1] + off * off / 0.09);
            }
        }
        Pano.Depth depth = new Pano.Depth();
        for (int i = 0; i < nodes; i++) depth.near[i] = (float) Math.max(0, Math.min(NEAREST, v[i]));
        return depth;
    }

    /** Solves times(x) = want by conjugate gradients, starting from x. */
    private static void conjugate(UnaryOperator<double[]> times, double[] want, double[] x, int most) {
        double[] rest = times.apply(x);
        for (int i = 0; i < x.length; i++) rest[i] = want[i] - rest[i];
        double[] way = rest.clone();
        double left = dot(rest, rest);
        for (int i = 0; i < most && left > 1e-8; i++) {
            double[] out = times.apply(way);
            double far = left / dot(way, out);
            for (int k = 0; k < x.length; k++) {
                x[k] += far * way[k];
                rest[k] -= far * out[k];
            }
            double now = dot(rest, rest);
            for (int k = 0; k < x.length; k++) way[k] = rest[k] + now / left * way[k];
            left = now;
        }
    }

    /** Solves a symmetric positive set of equations (Cholesky), overwriting both. */
    private static double[] solve(double[][] m, double[] x) {
        int n = x.length;
        for (int j = 0; j < n; j++) {
            double d = m[j][j];
            for (int k = 0; k < j; k++) d -= m[j][k] * m[j][k];
            d = Math.sqrt(Math.max(d, 1e-12));
            m[j][j] = d;
            for (int i = j + 1; i < n; i++) {
                double s = m[i][j];
                for (int k = 0; k < j; k++) s -= m[i][k] * m[j][k];
                m[i][j] = s / d;
            }
        }
        for (int i = 0; i < n; i++) {
            for (int k = 0; k < i; k++) x[i] -= m[i][k] * x[k];
            x[i] /= m[i][i];
        }
        for (int i = n - 1; i >= 0; i--) {
            for (int k = i + 1; k < n; k++) x[i] -= m[k][i] * x[k];
            x[i] /= m[i][i];
        }
        return x;
    }

    // ---- bending ----

    /**
     * The matches that agree with those around them. Things at different depths shift by
     * different amounts, but smoothly; a mistaken match stands alone.
     */
    private static List<Match> agreeing(List<Pano.Frame> frames, Pano.Depth depth, List<Match> matches) {
        int n = frames.size();
        List<List<Match>> pairs = new ArrayList<>();
        List<List<double[]>> errors = new ArrayList<>();
        for (int i = 0; i < n * n; i++) {
            pairs.add(new ArrayList<>());
            errors.add(new ArrayList<>());
        }
        for (Match m : matches) {
            double[] e = new double[2];
            Pano.Frame first = frames.get(m.a);
            m.near = nearness(first, m.ax, m.ay, depth);
            if (!error(first, frames.get(m.b), m, m.near, e)) continue;
            pairs.get(m.a * n + m.b).add(m);
            errors.get(m.a * n + m.b).add(e);
        }
        List<Match> out = new ArrayList<>();
        for (int p = 0; p < n * n; p++) {
            List<Match> pair = pairs.get(p);
            for (int i = 0; i < pair.size(); i++) {
                Match m = pair.get(i);
                Pano.Frame a = frames.get(m.a);
                double near = 0.13 * Math.max(a.width, a.height);
                List<double[]> around = new ArrayList<>();
                for (int j = 0; j < pair.size(); j++) {
                    if (j != i && Math.hypot(pair.get(j).ax - m.ax, pair.get(j).ay - m.ay) < near) {
                        around.add(errors.get(p).get(j));
                    }
                }
                if (around.size() < 2) continue;
                double[] e = errors.get(p).get(i);
                double x = median(around, 0), y = median(around, 1);
                double allow = Math.max(0.006, 0.25 * Math.hypot(x, y));
                if (Math.hypot(e[0] - x, e[1] - y) < allow) out.add(m);
            }
        }
        return out;
    }

    private static double median(List<double[]> all, int k) {
        double[] v = new double[all.size()];
        for (int i = 0; i < v.length; i++) v[i] = all.get(i)[k];
        Arrays.sort(v);
        return (v[v.length / 2] + v[(v.length - 1) / 2]) / 2;
    }

    /** One match as equations in the grid points around it. */
    private static final class Tie {
        final int[] a = new int[4], b = new int[4];
        final double[] wa = new double[4], wb = new double[4];
        /** The error with nothing bent, and how it changes as the first picture's pixel moves. */
        double ex, ey, xx, xy, yx, yy;
        double weight = 1;

        /** The error with the grid moved by d (x and y of each point in turn). */
        void error(double[] d, double[] out) {
            double ax = 0, ay = 0, bx = 0, by = 0;
            for (int k = 0; k < 4; k++) {
                ax += wa[k] * d[2 * a[k]];
                ay += wa[k] * d[2 * a[k] + 1];
                bx += wb[k] * d[2 * b[k]];
                by += wb[k] * d[2 * b[k] + 1];
            }
            out[0] = bx - xx * ax - xy * ay;
            out[1] = by - yx * ax - yy * ay;
        }

        /** Adds this error's share, e, back onto the grid points. */
        void spread(double[] e, double[] out) {
            double x = e[0] * weight, y = e[1] * weight;
            for (int k = 0; k < 4; k++) {
                out[2 * a[k]] -= wa[k] * (xx * x + yx * y);
                out[2 * a[k] + 1] -= wa[k] * (xy * x + yy * y);
                out[2 * b[k]] += wb[k] * x;
                out[2 * b[k] + 1] += wb[k] * y;
            }
        }
    }

    private static final double STIFF = 1, STILL = 0.02;

    private static void corners(Pano.Frame f, int first, double x, double y, int[] points, double[] shares) {
        double u = Math.max(0, Math.min(1, x / (f.width - 1))) * (f.across - 1);
        double v = Math.max(0, Math.min(1, y / (f.height - 1))) * (f.down - 1);
        int i = Math.min((int) u, f.across - 2), j = Math.min((int) v, f.down - 2);
        double a = u - i, b = v - j;
        int p = first + j * f.across + i;
        points[0] = p;
        points[1] = p + 1;
        points[2] = p + f.across;
        points[3] = p + f.across + 1;
        shares[0] = (1 - a) * (1 - b);
        shares[1] = a * (1 - b);
        shares[2] = (1 - a) * b;
        shares[3] = a * b;
    }

    /** Fits a smooth grid of small corrections to every picture, by conjugate gradients. */
    private static void bend(List<Pano.Frame> frames, Pano.Depth depth, List<Match> matches) {
        int n = frames.size(), points = 0;
        int[] first = new int[n];
        for (int i = 0; i < n; i++) {
            Pano.Frame f = frames.get(i);
            double cell = Math.max(f.width, f.height) / 12.0;
            f.across = (int) Math.round(f.width / cell) + 1;
            f.down = (int) Math.round(f.height / cell) + 1;
            first[i] = points;
            points += f.across * f.down;
        }
        List<Tie> ties = new ArrayList<>();
        double[] at = new double[2], x1 = new double[2], y1 = new double[2];
        for (Match m : matches) {
            Pano.Frame a = frames.get(m.a), b = frames.get(m.b);
            if (!across(a, m.ax, m.ay, b, m.near, at) || !across(a, m.ax + 4, m.ay, b, m.near, x1)
                    || !across(a, m.ax, m.ay + 4, b, m.near, y1)) continue;
            Tie t = new Tie();
            t.ex = at[0] - m.bx;
            t.ey = at[1] - m.by;
            t.xx = (x1[0] - at[0]) / 4;
            t.yx = (x1[1] - at[1]) / 4;
            t.xy = (y1[0] - at[0]) / 4;
            t.yy = (y1[1] - at[1]) / 4;
            corners(a, first[m.a], m.ax, m.ay, t.a, t.wa);
            corners(b, first[m.b], m.bx, m.by, t.b, t.wb);
            ties.add(t);
        }

        double[] d = new double[2 * points];
        double[] e = new double[2];
        // Again, with less weight on whatever would not fit.
        for (int round = 0; round < 4; round++) {
            double[] want = new double[d.length];
            for (Tie t : ties) {
                e[0] = -t.ex;
                e[1] = -t.ey;
                t.spread(e, want);
            }
            conjugate(x -> {
                double[] out = stiffness(frames, first, x);
                double[] one = new double[2];
                for (Tie t : ties) {
                    t.error(x, one);
                    t.spread(one, out);
                }
                return out;
            }, want, d, 150);
            for (Tie t : ties) {
                t.error(d, e);
                double fine = 0.004 * frames.get(0).focal;
                double off = ((e[0] + t.ex) * (e[0] + t.ex) + (e[1] + t.ey) * (e[1] + t.ey)) / (fine * fine);
                t.weight = 1 / (1 + off);
            }
        }
        for (int i = 0; i < n; i++) {
            Pano.Frame f = frames.get(i);
            f.bend = new float[2 * f.across * f.down];
            for (int k = 0; k < f.bend.length; k++) f.bend[k] = (float) d[2 * first[i] + k];
        }
    }

    /** What holds the grids back: neighbouring points like to move together, and not far. */
    private static double[] stiffness(List<Pano.Frame> frames, int[] first, double[] d) {
        double[] out = new double[d.length];
        for (int n = 0; n < frames.size(); n++) {
            Pano.Frame f = frames.get(n);
            for (int j = 0; j < f.down; j++) {
                for (int i = 0; i < f.across; i++) {
                    int p = 2 * (first[n] + j * f.across + i);
                    for (int k = 0; k < 2; k++) {
                        out[p + k] += STILL * d[p + k];
                        if (i + 1 < f.across) join(d, out, p + k, p + 2 + k, STIFF);
                        if (j + 1 < f.down) join(d, out, p + k, p + 2 * f.across + k, STIFF);
                    }
                }
            }
        }
        return out;
    }

    private static void join(double[] d, double[] out, int a, int b, double stiffness) {
        double pull = stiffness * (d[a] - d[b]);
        out[a] += pull;
        out[b] -= pull;
    }

    private static double dot(double[] a, double[] b) {
        double sum = 0;
        for (int i = 0; i < a.length; i++) sum += a[i] * b[i];
        return sum;
    }

    // ---- colour ----

    // The other camera's colours are redrawn through a table with this many points a side. How
    // alike neighbouring points are held, and how near to adding nothing, for each thousand places.
    private static final int TINTS = 5;
    private static final double ALIKE = 0.3, HELD = 0.003;
    // How far apart the places are at which a picture's change of colour is worked out, in pixels.
    private static final int CELL = 12;

    /**
     * The other camera sees colour its own way: it mixes the colours differently, and by different
     * amounts in the dark and the light. So its pictures are redrawn through a table of what to add
     * to each colour, fitted to what both cameras saw of the same places.
     */
    private static void tones(List<Pano.Frame> frames, Pano.Depth depth) {
        List<double[]> places = places(frames, depth);
        if (places.size() < 200) return; // too little in common to go by
        double[][] table = tint(places);
        frames.parallelStream().filter(a -> a.camera != 0)
                .forEach(a -> redraw(a.pixels, a.width, a.height, table));
    }

    /** The colour of patches of the scene as the other camera saw them, then as the first did. */
    private static List<double[]> places(List<Pano.Frame> frames, Pano.Depth depth) {
        List<double[]> places = new ArrayList<>();
        double[] at = new double[2];
        for (Pano.Frame a : frames) {
            if (a.camera == 0) continue;
            for (Pano.Frame b : frames) {
                if (b.camera != 0 || apart(a, b) > a.halfDiagonal() + b.halfDiagonal()) continue;
                // The same patch of the scene from both.
                int reach = (int) Math.max(1, Math.round(6 * b.focal / a.focal));
                for (int y = 8; y < a.height - 8; y += 20) {
                    for (int x = 8; x < a.width - 8; x += 20) {
                        if (!across(a, x, y, b, nearness(a, x, y, depth), at)) continue;
                        int u = (int) at[0], v = (int) at[1];
                        if (at[0] < reach || at[1] < reach || u >= b.width - reach || v >= b.height - reach) continue;
                        double[] place = new double[6];
                        mean(a, x, y, 6, place, 0);
                        mean(b, u, v, reach, place, 3);
                        places.add(place);
                    }
                }
            }
        }
        return places;
    }

    /** Adds to out the average colour of the pixels up to this far each way from one of them. */
    private static void mean(Pano.Frame f, int x, int y, int reach, double[] out, int from) {
        for (int v = y - reach; v <= y + reach; v++) {
            for (int u = x - reach; u <= x + reach; u++) {
                int p = f.pixels[v * f.width + u];
                for (int c = 0; c < 3; c++) out[from + c] += p >> 16 - 8 * c & 255;
            }
        }
        for (int c = 0; c < 3; c++) out[from + c] /= (2 * reach + 1) * (2 * reach + 1);
    }

    /** The table's eight points round a colour, and the share each has in it. */
    private static void around(int red, int green, int blue, int[] at, double[] share) {
        double step = (TINTS - 1) / 255.0, r = red * step, g = green * step, b = blue * step;
        int x = Math.min(TINTS - 2, (int) r), y = Math.min(TINTS - 2, (int) g), z = Math.min(TINTS - 2, (int) b);
        for (int k = 0; k < 8; k++) {
            int i = k >> 2, j = k >> 1 & 1, l = k & 1;
            at[k] = ((x + i) * TINTS + y + j) * TINTS + z + l;
            share[k] = (i == 1 ? r - x : 1 - r + x) * (j == 1 ? g - y : 1 - g + y) * (l == 1 ? b - z : 1 - b + z);
        }
    }

    /**
     * What to add to each colour of the other camera's to make it the first's, at points spread
     * evenly through all colours. Neighbouring points are held alike and all of them near to adding
     * nothing, black and white firmly, so that it stays gentle where there is nothing to go by.
     *
     * @param places each place's colour as the other camera saw it, then as the first did
     */
    static double[][] tint(List<double[]> places) {
        int size = TINTS * TINTS * TINTS;
        double per = places.size() / 1000.0;
        double[][] table = new double[3][size];
        int[] at = new int[8];
        double[] share = new double[8];
        for (int c = 0; c < 3; c++) {
            // Over again, so that places found to be far out count for less.
            for (int round = 0; round < 3; round++) {
                double[][] normal = new double[size][size];
                double[] right = new double[size];
                for (double[] p : places) {
                    around((int) Math.round(p[0]), (int) Math.round(p[1]), (int) Math.round(p[2]), at, share);
                    double want = p[3 + c] - p[c], off = -want;
                    for (int k = 0; k < 8; k++) off += share[k] * table[c][at[k]];
                    double w = 1 / Math.max(1, Math.abs(off) / 10);
                    for (int i = 0; i < 8; i++) {
                        right[at[i]] += w * share[i] * want;
                        for (int j = 0; j < 8; j++) normal[at[i]][at[j]] += w * share[i] * share[j];
                    }
                }
                for (int i = 0; i < size; i++) {
                    normal[i][i] += (i == 0 || i == size - 1 ? 1000 : 1) * HELD * per;
                    for (int step = 1; step < size; step *= TINTS) {
                        if (i / step % TINTS == TINTS - 1) continue;
                        double w = ALIKE * per;
                        normal[i][i] += w;
                        normal[i + step][i + step] += w;
                        normal[i + step][i] -= w;
                        normal[i][i + step] -= w;
                    }
                }
                table[c] = solve(normal, right);
            }
        }
        return table;
    }

    /**
     * Redraws pixels through the table. Each is scaled as the average colour round it would be, so
     * that the detail in it stays as it was: the table is fitted to averages, and put to single
     * pixels it smears them.
     */
    static void redraw(int[] pixels, int width, int height, double[][] table) {
        int across = width / CELL + 2, down = height / CELL + 2;
        double[][] scale = new double[across * down][3];
        int[] at = new int[8];
        double[] share = new double[8];
        for (int j = 0; j < down; j++) {
            for (int i = 0; i < across; i++) {
                int x = Math.min(width - 1, i * CELL), y = Math.min(height - 1, j * CELL), count = 0;
                double[] average = new double[3];
                for (int v = Math.max(0, y - CELL / 2); v <= Math.min(height - 1, y + CELL / 2); v++) {
                    for (int u = Math.max(0, x - CELL / 2); u <= Math.min(width - 1, x + CELL / 2); u++, count++) {
                        int p = pixels[v * width + u];
                        for (int c = 0; c < 3; c++) average[c] += p >> 16 - 8 * c & 255;
                    }
                }
                for (int c = 0; c < 3; c++) average[c] /= count;
                around((int) Math.round(average[0]), (int) Math.round(average[1]), (int) Math.round(average[2]),
                        at, share);
                for (int c = 0; c < 3; c++) {
                    double add = 0;
                    for (int k = 0; k < 8; k++) add += share[k] * table[c][at[k]];
                    // The 4 keeps a very dark patch from being scaled without limit.
                    scale[j * across + i][c] = Math.max(0, average[c] + add + 4) / (average[c] + 4);
                }
            }
        }
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int i = x / CELL, j = y / CELL, here = j * across + i;
                double a = (x - i * CELL) / (double) CELL, b = (y - j * CELL) / (double) CELL;
                int p = pixels[y * width + x], out = 0xFF000000;
                for (int c = 0; c < 3; c++) {
                    double by = (scale[here][c] * (1 - a) + scale[here + 1][c] * a) * (1 - b)
                            + (scale[here + across][c] * (1 - a) + scale[here + across + 1][c] * a) * b;
                    out |= (int) Math.min(255, Math.round((p >> 16 - 8 * c & 255) * by)) << 16 - 8 * c;
                }
                pixels[y * width + x] = out;
            }
        }
    }

    /**
     * Brightens or darkens each channel of each picture until they agree where they overlap.
     * The first camera's pictures were all exposed alike, so are held much closer to as they
     * came than any other camera's.
     */
    private static void colour(List<Pano.Frame> frames, Pano.Depth depth) {
        int n = frames.size();
        double[][][] normal = new double[3][n][n];
        double[][] right = new double[3][n];
        double[] at = new double[2];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                Pano.Frame a = frames.get(i), b = frames.get(j);
                if (i == j || apart(a, b) > a.halfDiagonal() + b.halfDiagonal()) continue;
                double[] mine = new double[3], theirs = new double[3];
                int count = 0;
                for (int y = 0; y < 40; y++) {
                    for (int x = 0; x < 30; x++) {
                        double u = (x + 0.5) * a.width / 30, v = (y + 0.5) * a.height / 40;
                        if (!across(a, u, v, b, nearness(a, u, v, depth), at)) continue;
                        if (at[0] < 0 || at[1] < 0 || at[0] > b.width - 1 || at[1] > b.height - 1) continue;
                        int p = a.pixels[(int) v * a.width + (int) u];
                        int q = b.pixels[(int) at[1] * b.width + (int) at[0]];
                        if (blown(p) || blown(q)) continue;
                        for (int c = 0; c < 3; c++) {
                            mine[c] += p >> 16 - 8 * c & 255;
                            theirs[c] += q >> 16 - 8 * c & 255;
                        }
                        count++;
                    }
                }
                if (count < 30) continue;
                for (int c = 0; c < 3; c++) {
                    double differ = Math.log((mine[c] + count) / (theirs[c] + count));
                    double w = count;
                    normal[c][i][i] += w;
                    normal[c][j][j] += w;
                    normal[c][i][j] -= w;
                    normal[c][j][i] -= w;
                    right[c][i] -= w * differ;
                    right[c][j] += w * differ;
                }
            }
        }
        for (int c = 0; c < 3; c++) {
            for (int i = 0; i < n; i++) normal[c][i][i] += frames.get(i).camera == 0 ? 400 : 5;
            double[] log = solve(normal[c], right[c]);
            for (int i = 0; i < n; i++) frames.get(i).gain[c] = (float) Math.exp(Math.max(-0.7, Math.min(0.5, log[i])));
        }
    }

    // What still differs between the cameras is smoothed over a grid on the sphere with this many
    // points round it and from the top to the bottom.
    private static final int ROUND = 72, RINGS = 37;
    // It is taken out in full up to this light a tone, then less and less, so that white stays white.
    private static final double LIGHT = 180;

    /**
     * No one table makes up for what differs from one part of the other camera's picture to
     * another, and the area only it saw then stands out as a patch. So what still differs is noted
     * in each direction where both cameras saw, carried smoothly across where only the other did,
     * and taken out of its pictures.
     */
    static void even(List<Pano.Frame> frames, Pano.Depth depth) {
        List<double[]> seen = stillDiffering(frames, depth);
        if (seen.size() < 200) return;
        double[][] field = smooth(seen);
        frames.parallelStream().filter(a -> a.camera != 0).forEach(a -> evenOut(a, field));
    }

    /**
     * For patches both cameras saw: the direction, as a place on the grid, then by how much the
     * first camera's red, green and blue exceed the other's, as logarithms.
     */
    private static List<double[]> stillDiffering(List<Pano.Frame> frames, Pano.Depth depth) {
        List<double[]> seen = new ArrayList<>();
        double[] at = new double[2], d = new double[3], mine = new double[3], theirs = new double[3];
        for (Pano.Frame a : frames) {
            if (a.camera == 0) continue;
            for (Pano.Frame b : frames) {
                if (b.camera != 0 || apart(a, b) > a.halfDiagonal() + b.halfDiagonal()) continue;
                int reach = (int) Math.max(1, Math.round(6 * b.focal / a.focal));
                for (int y = 8; y < a.height - 8; y += 16) {
                    for (int x = 8; x < a.width - 8; x += 16) {
                        if (!across(a, x, y, b, nearness(a, x, y, depth), at)) continue;
                        int u = (int) at[0], v = (int) at[1];
                        if (at[0] < reach || at[1] < reach || u >= b.width - reach || v >= b.height - reach) continue;
                        Arrays.fill(mine, 0);
                        Arrays.fill(theirs, 0);
                        mean(a, x, y, 6, mine, 0);
                        mean(b, u, v, reach, theirs, 0);
                        if (tooFar(mine) || tooFar(theirs)) continue;
                        a.look(x, y, d);
                        double[] one = new double[5];
                        onGrid(d, one);
                        double mineShared = shared(a.gain), theirsShared = shared(b.gain);
                        for (int c = 0; c < 3; c++) {
                            double was = Pano.toned(mine[c], a.gain[c], mineShared);
                            double is = Pano.toned(theirs[c], b.gain[c], theirsShared);
                            one[2 + c] = Math.max(-0.7, Math.min(0.7, Math.log((is + 4) / (was + 4))));
                        }
                        seen.add(one);
                    }
                }
            }
        }
        return seen;
    }

    private static boolean tooFar(double[] colour) {
        return colour[0] > 245 || colour[1] > 245 || colour[2] > 245 || colour[0] + colour[1] + colour[2] < 15;
    }

    private static double shared(float[] gain) {
        return Math.min(1, Math.max(gain[0], Math.max(gain[1], gain[2])));
    }

    /** Where a direction lies on the grid: round from straight behind, and down from the top. */
    private static void onGrid(double[] d, double[] out) {
        out[0] = (Math.atan2(d[0], d[2]) / (2 * Math.PI) + 0.5) * ROUND;
        out[1] = (0.5 - Math.asin(Math.max(-1, Math.min(1, d[1]))) / Math.PI) * (RINGS - 1);
    }

    /** The four grid points around a place, and the share each has in it. */
    private static void between(double round, double ring, int[] at, double[] share) {
        int x = (int) Math.floor(round), y = Math.min(RINGS - 2, (int) ring);
        double fx = round - x, fy = ring - y;
        for (int k = 0; k < 4; k++) {
            int i = k & 1, j = k >> 1;
            at[k] = (y + j) * ROUND + Math.floorMod(x + i, ROUND);
            share[k] = (i == 1 ? fx : 1 - fx) * (j == 1 ? fy : 1 - fy);
        }
    }

    /**
     * The smoothest values on the grid that keep close to what was seen. Where nothing was, they
     * run evenly between what was seen around.
     */
    private static double[][] smooth(List<double[]> seen) {
        int size = ROUND * RINGS;
        double[][] field = new double[3][size];
        int[] at = new int[4];
        double[] share = new double[4];
        // Twice, so that patches found to be far out count for less the second time.
        for (int pass = 0; pass < 2; pass++) {
            double[] weight = new double[size];
            double[][] sum = new double[3][size];
            for (double[] one : seen) {
                between(one[0], one[1], at, share);
                double off = 0;
                if (pass > 0) {
                    for (int c = 0; c < 3; c++) {
                        double here = 0;
                        for (int k = 0; k < 4; k++) here += share[k] * field[c][at[k]];
                        off = Math.max(off, Math.abs(one[2 + c] - here));
                    }
                }
                double w = 1 / Math.max(1, off / 0.15);
                for (int k = 0; k < 4; k++) {
                    weight[at[k]] += w * share[k];
                    for (int c = 0; c < 3; c++) sum[c][at[k]] += w * share[k] * one[2 + c];
                }
            }
            for (int c = 0; c < 3; c++) {
                double[] f = field[c];
                for (int again = 0; again < 600; again++) {
                    for (int n = 0; n < size; n++) {
                        int x = n % ROUND, y = n / ROUND;
                        double held = Math.min(1, weight[n] / 20);
                        double total = weight[n] > 0 ? held * sum[c][n] / weight[n] : 0;
                        double of = held + 1e-5; // next to nothing, so that it can be solved
                        total += f[y * ROUND + (x + 1) % ROUND] + f[y * ROUND + (x + ROUND - 1) % ROUND];
                        of += 2;
                        if (y > 0) { total += f[n - ROUND]; of++; }
                        if (y < RINGS - 1) { total += f[n + ROUND]; of++; }
                        f[n] += 1.8 * (total / of - f[n]); // past the mark, to get there sooner
                    }
                }
            }
        }
        return field;
    }

    /** Takes the difference out of one picture, worked out every few pixels and run between. */
    private static void evenOut(Pano.Frame a, double[][] field) {
        int across = a.width / CELL + 2, down = a.height / CELL + 2;
        double[][] scale = new double[across * down][3];
        double[] d = new double[3], place = new double[2], share = new double[4];
        int[] at = new int[4];
        for (int j = 0; j < down; j++) {
            for (int i = 0; i < across; i++) {
                a.look(Math.min(a.width - 1, i * CELL), Math.min(a.height - 1, j * CELL), d);
                onGrid(d, place);
                between(place[0], place[1], at, share);
                for (int c = 0; c < 3; c++) {
                    double value = 0;
                    for (int k = 0; k < 4; k++) value += share[k] * field[c][at[k]];
                    // No further than keeps the lightest tones in their order.
                    scale[j * across + i][c] = Math.exp(Math.max(-0.35, Math.min(0.3, value)));
                }
            }
        }
        double[] by = new double[3];
        for (int y = 0; y < a.height; y++) {
            for (int x = 0; x < a.width; x++) {
                int i = x / CELL, j = y / CELL, here = j * across + i;
                double fx = (x - i * CELL) / (double) CELL, fy = (y - j * CELL) / (double) CELL;
                for (int c = 0; c < 3; c++) {
                    by[c] = (scale[here][c] * (1 - fx) + scale[here + 1][c] * fx) * (1 - fy)
                            + (scale[here + across][c] * (1 - fx) + scale[here + across + 1][c] * fx) * fy;
                }
                int p = a.pixels[y * a.width + x], out = 0xFF000000;
                for (int c = 0; c < 3; c++) {
                    double v = p >> 16 - 8 * c & 255;
                    double to = v <= LIGHT ? v * by[c]
                            : LIGHT * by[c] + (v - LIGHT) * (255 - LIGHT * by[c]) / (255 - LIGHT);
                    out |= (int) Math.min(255, to + 0.5) << 16 - 8 * c;
                }
                a.pixels[y * a.width + x] = out;
            }
        }
    }

    /** Too light or too dark to say anything about the exposure. */
    private static boolean blown(int p) {
        int r = p >> 16 & 255, g = p >> 8 & 255, b = p & 255;
        return r > 245 || g > 245 || b > 245 || r + g + b < 15;
    }
}
