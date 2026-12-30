package com.lightweight.gimbal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

public class AlignTest {
    private static final int W = 300, H = 400;
    // Degrees wide: the main camera's ultra-wide lens, and the selfie camera's narrower one, which
    // the phone says is wider than it is.
    private static final double MAIN = 79, SELFIE = 46, SAID = 56;
    /** Everything is this many metres from the point the gimbal turns about. */
    private static final double FAR = 3;

    // Where each lens is from that point: right, up and ahead of the back of the phone, in metres.
    private static final double[] MAIN_LENS = { -0.02, 0.07, 0.01 }, SELFIE_LENS = { 0, 0.075, 0 };

    /** How far the phone really is from where the gimbal says: about its right, up and ahead. */
    private static final double[] OFF = { 0.5, 2.5, 0.5 };
    /** How far the selfie camera is from pointing exactly backwards: cameras are fitted this well. */
    private static final double[] MOUNT = { 0.6, -0.5, 0.3 };

    private static int scene(double[] d) {
        double yaw = Math.atan2(d[0], d[2]), lat = Math.atan2(d[1], Math.hypot(d[0], d[2]));
        double v = 128 + 50 * Math.sin(7 * yaw) * Math.cos(9 * lat) + 40 * Math.sin(17 * yaw + 13 * lat)
                + 30 * Math.cos(29 * yaw - 23 * lat);
        int g = (int) Math.max(0, Math.min(255, v));
        return 0xFF000000 | g << 16 | g << 8 | g;
    }

    /** What is seen from p looking along d. */
    private static int seen(double[] p, double[] d) {
        double along = p[0] * d[0] + p[1] * d[1] + p[2] * d[2];
        double far = Math.sqrt(along * along - (p[0] * p[0] + p[1] * p[1] + p[2] * p[2]) + FAR * FAR) - along;
        return scene(new double[] { p[0] + far * d[0], p[1] + far * d[1], p[2] + far * d[2] });
    }

    private static int lifted(int v, double power) {
        return (int) Math.round(255 * Math.pow(v / 255.0, power));
    }

    private static final class Made {
        final List<Pano.Frame> frames = new ArrayList<>(), truth = new ArrayList<>();
        /** Degrees across what the main camera sees. */
        final double view;
        /** Where the main camera's lens was on average. */
        final double[] middle = new double[3];
        private int mains;

        Made(double view) { this.view = view; }

        /**
         * A picture at a pan and tilt of the gimbal, labelled with those but taken slightly off.
         *
         * @param plain nothing in it to match on
         */
        void add(double pan, double tilt, boolean front, boolean plain) {
            double focal = W / 2 / Math.tan(Math.toRadians(front ? SELFIE : view) / 2);
            double said = front ? W / 2 / Math.tan(Math.toRadians(SAID) / 2) : focal;
            double yaw = Math.toRadians(front ? pan + 180 : pan), pitch = Math.toRadians(front ? -tilt : tilt);
            Pano.Frame real = new Pano.Frame(null, W, H, focal, yaw, pitch);
            // Seen from the selfie camera, the phone's right and ahead are the other way round.
            double[] mirror = front ? new double[] { -1, 1, -1 } : new double[] { 1, 1, 1 };
            for (int k = 0; k < 3; k++) {
                real.rotate(k, Math.toRadians(mirror[k] * OFF[k] + (front ? MOUNT[k] : 0)));
            }
            double[] lens = front ? SELFIE_LENS : MAIN_LENS, at = new double[3], d = new double[3];
            for (int r = 0; r < 3; r++) {
                for (int k = 0; k < 3; k++) at[r] += real.turn[3 * r + k] * mirror[k] * lens[k];
            }
            if (!front) {
                for (int r = 0; r < 3; r++) middle[r] += (at[r] - middle[r]) / (mains + 1);
                mains++;
            }
            int[] pixels = new int[W * H];
            for (int y = 0; y < H; y++) {
                for (int x = 0; x < W; x++) {
                    real.look(x, y, d);
                    int p = plain ? 0xFF606060 : seen(at, d);
                    // The selfie camera renders shades its own way, lifting blue the most.
                    pixels[y * W + x] = front ? 0xFF000000 | lifted(p >> 16 & 255, 0.8) << 16
                            | (p & 0xFF00) | lifted(p & 255, 0.6) : p;
                }
            }
            Pano.Frame f = new Pano.Frame(pixels, W, H, said, yaw, pitch);
            if (front) {
                f.camera = 1;
                f.weight = 0.02;
            }
            frames.add(f);
            truth.add(real);
        }

        /** Degrees by which picture b is wrongly placed relative to picture a. */
        double wrong(int a, int b) {
            double[] got = between(frames.get(a).turn, frames.get(b).turn);
            double[] real = between(truth.get(a).turn, truth.get(b).turn);
            double[] d = between(got, real);
            return Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, (d[0] + d[4] + d[8] - 1) / 2))));
        }

        private static double[] between(double[] a, double[] b) {
            double[] out = new double[9];
            for (int i = 0; i < 3; i++) {
                for (int j = 0; j < 3; j++) {
                    for (int k = 0; k < 3; k++) out[3 * i + j] += a[3 * k + i] * b[3 * k + j];
                }
            }
            return out;
        }

        /**
         * How far the finished picture is from what was there, in grey levels, around straight
         * behind where only the selfie camera sees.
         *
         * @param level the picture whose placing the whole result is judged from
         */
        double behind(Pano.Result r, int level) {
            // The whole result may be turned a little; that does not matter.
            double[] a = truth.get(level).turn, b = frames.get(level).turn;
            double total = 0, perPixel = 2 * Math.PI / r.fullWidth;
            int count = 0;
            double[] d = new double[3], w = new double[3];
            for (int y = 0; y < r.height; y++) {
                double lat = Math.PI / 2 - (r.top + y + 0.5) * perPixel;
                if (Math.abs(lat) > Math.toRadians(30)) continue;
                for (int x = 0; x < r.width; x++) {
                    double yaw = -Math.PI + (r.left + x + 0.5) * perPixel;
                    if (Math.abs(yaw) < Math.toRadians(150)) continue;
                    d[0] = Math.cos(lat) * Math.sin(yaw);
                    d[1] = Math.sin(lat);
                    d[2] = Math.cos(lat) * Math.cos(yaw);
                    for (int i = 0; i < 3; i++) {
                        w[i] = 0;
                        for (int j = 0; j < 3; j++) {
                            for (int k = 0; k < 3; k++) w[i] += a[3 * i + k] * b[3 * j + k] * d[j];
                        }
                    }
                    total += Math.abs((r.pixels[y * r.width + x] & 255) - (seen(middle, w) & 255));
                    count++;
                }
            }
            return total / count;
        }
    }

    /** The main picture taken level and nearly straight ahead, to judge the others against. */
    private static int level(double view) {
        int pans = Panorama.plan(view, 0).length;
        return pans + pans / 2;
    }

    private static Made sphere(double view, boolean somePlain) {
        Made made = new Made(view);
        for (double tilt : Panorama.ROWS) {
            for (double pan : Panorama.plan(view, tilt)) made.add(pan, tilt, false, false);
        }
        for (double tilt : Panorama.ROWS) {
            for (double pan : Panorama.SELFIE) made.add(pan, tilt, true, somePlain && pan > 0 && tilt > -10);
        }
        return made;
    }

    private static double worstSelfie(Made made, double view) {
        double worst = 0;
        for (int i = Panorama.ROWS.length * Panorama.plan(view, 0).length; i < made.frames.size(); i++) {
            worst = Math.max(worst, made.wrong(level(view), i));
        }
        return worst;
    }

    @Test
    public void theSelfieCameraFollowsTheMainOneWhereItHasNothingToGoOn() {
        // Lenses of several widths: only some stop the two cameras at the same pans.
        for (double view : new double[] { 65, MAIN, 95 }) {
            // The selfie pictures at one side are plain, like a patio in shadow.
            Made made = sphere(view, true);
            Align.solve(made.frames, () -> { });
            double worst = worstSelfie(made, view);
            System.out.printf("plain %.0f: worst %.2f degrees%n", view, worst);
            // The 65 degree lens comes to 0.82 and the phone's 79 to 0.51.
            assertTrue("view " + view + ": selfie picture out by " + worst + " degrees", worst < 0.85);
        }
    }

    @Test
    public void howWideTheSelfieCameraSeesIsMeasuredFromThePictures() {
        Made made = sphere(MAIN, false);
        Align.solve(made.frames, () -> { });
        double real = W / 2 / Math.tan(Math.toRadians(SELFIE) / 2);
        Pano.Frame selfie = made.frames.get(made.frames.size() - 1);
        assertEquals(real, selfie.focal, real * 0.03);
    }

    /** As sphere(), but with nothing to match in any of the selfie camera's pictures. */
    private static Made blindSelfie() {
        Made made = new Made(MAIN);
        for (double tilt : Panorama.ROWS) {
            for (double pan : Panorama.plan(MAIN, tilt)) made.add(pan, tilt, false, false);
        }
        for (double tilt : Panorama.ROWS) {
            for (double pan : Panorama.SELFIE) made.add(pan, tilt, true, true);
        }
        return made;
    }

    @Test
    public void calibrationFindsHowWideTheSelfieCameraSeesAndHowItSits() {
        Align.Measured got = Align.measure(sphere(MAIN, false).frames, () -> { });
        assertNull(got.fault);
        double times = Math.tan(Math.toRadians(SAID) / 2) / Math.tan(Math.toRadians(SELFIE) / 2);
        assertEquals(times, got.found.size[1], 0.03 * times);
        assertEquals(SELFIE, got.found.selfieView, 1.5);
        // The finer figures come out only roughly in a scene this small, all of it 3 metres off:
        // the main lens to a few percent, and how the selfie camera sits to about half a degree.
        assertEquals(1, got.found.size[0], 0.035);
        for (int k = 0; k < 3; k++) {
            double found = Math.toDegrees(got.found.mount[k]);
            assertEquals("axis " + k, MOUNT[k], found, 0.6);
            assertTrue("axis " + k + " is out the right way", found * MOUNT[k] > 0);
        }
    }

    @Test
    public void aCalibrationCarriesOverToPicturesThatCannotShowIt() {
        double real = W / 2 / Math.tan(Math.toRadians(SELFIE) / 2);
        Made without = blindSelfie();
        Align.solve(without.frames, () -> { });
        double unaided = without.frames.get(without.frames.size() - 1).focal;
        assertTrue("unaided it cannot tell: " + unaided / real, Math.abs(unaided / real - 1) > 0.1);

        Calibration known = Align.measure(sphere(MAIN, false).frames, () -> { }).found;
        Made with = blindSelfie();
        Align.solve(with.frames, known, () -> { });
        assertEquals(real, with.frames.get(with.frames.size() - 1).focal, real * 0.03);
    }

    @Test
    public void nothingIsMeasuredWhereThereIsNothingToSee() {
        Align.Measured got = Align.measure(blindSelfie().frames, () -> { });
        assertNull(got.found);
        assertNotNull(got.fault);
    }

    /** A stand-in for the other camera: blue lifted in the middle shades, a little red in the green. */
    private static int[] otherwise(int r, int g, int b) {
        return new int[] { r, (int) Math.round(0.85 * g + 0.15 * r), lifted(b, 0.7) };
    }

    /** A square of one colour, or of two shades of it side by side, a tenth each way. */
    private static int[] square(int[] colour, boolean speckled) {
        int[] pixels = new int[48 * 48];
        for (int i = 0; i < pixels.length; i++) {
            double by = !speckled ? 1 : (i % 48 + i / 48) % 2 == 0 ? 0.9 : 1.1;
            int p = 0;
            for (int c = 0; c < 3; c++) p = p << 8 | (int) Math.min(255, Math.round(colour[c] * by));
            pixels[i] = 0xFF000000 | p;
        }
        return pixels;
    }

    @Test
    public void theColourTableUndoesHowTheOtherCameraDiffers() {
        Random random = new Random(1);
        List<double[]> places = new ArrayList<>();
        for (int i = 0; i < 4000; i++) {
            int r = 20 + random.nextInt(200), g = 20 + random.nextInt(200), b = 20 + random.nextInt(200);
            int[] seen = otherwise(r, g, b);
            places.add(new double[] { seen[0], seen[1], seen[2], r, g, b });
        }
        double[][] table = Align.tint(places);
        for (int[] colour : new int[][] { { 128, 128, 128 }, { 60, 45, 40 }, { 90, 150, 60 }, { 120, 170, 220 } }) {
            int[] pixels = square(otherwise(colour[0], colour[1], colour[2]), false);
            Align.redraw(pixels, 48, 48, table);
            for (int c = 0; c < 3; c++) assertEquals(colour[c], pixels[1000] >> 16 - 8 * c & 255, 7);
        }
        // Black and white, which nothing here saw, stay as they are.
        for (int end : new int[] { 0, 255 }) {
            int[] pixels = square(new int[] { end, end, end }, false);
            Align.redraw(pixels, 48, 48, table);
            for (int c = 0; c < 3; c++) assertEquals(end, pixels[1000] >> 16 - 8 * c & 255, 8);
        }
    }

    @Test
    public void aTintIsTakenOutWhereOnlyTheOtherCameraSawToo() {
        // One plain grey scene: the first camera looks ahead, the other 40 degrees to the right of
        // that and sees it too red, so only the left part of its picture is also seen by the first.
        Pano.Frame main = plain(Math.toRadians(80), 0, 0x808080);
        Pano.Frame other = plain(Math.toRadians(46), Math.toRadians(40), 0x9A8080);
        other.camera = 1;
        Align.even(java.util.Arrays.asList(main, other), new Pano.Depth());
        for (int x : new int[] { 40, 320, 600 }) {
            int p = other.pixels[240 * 640 + x];
            assertEquals(0x80, p >> 16 & 255, 3);
            assertEquals(0x80, p >> 8 & 255, 2);
            assertEquals(0x80, p & 255, 2);
        }
        assertEquals(0xFF808080, main.pixels[0]);
    }

    private static Pano.Frame plain(double across, double yaw, int colour) {
        int[] pixels = new int[640 * 480];
        java.util.Arrays.fill(pixels, 0xFF000000 | colour);
        return new Pano.Frame(pixels, 640, 480, 320 / Math.tan(across / 2), yaw, 0);
    }

    @Test
    public void changingColourKeepsTheDetail() {
        double[][] table = Align.tint(new ArrayList<>(java.util.Collections.nCopies(1000,
                new double[] { 100, 160, 120, 100, 150, 60 })));
        int[] pixels = square(new int[] { 100, 160, 120 }, true);
        Align.redraw(pixels, 48, 48, table);
        // Neighbours keep the share of each other that they had, in the colour that halved too.
        int dark = pixels[24 * 48 + 24], light = pixels[24 * 48 + 25];
        assertTrue("blue was not changed", (light & 255) < 90);
        for (int c = 0; c < 3; c++) {
            assertEquals(1.1 / 0.9, (light >> 16 - 8 * c & 255) / (double) (dark >> 16 - 8 * c & 255), 0.05);
        }
    }

    @Test
    public void thePictureBehindMatchesWhatWasThere() {
        Made made = sphere(MAIN, false);
        Pano.Depth depth = Align.solve(made.frames, () -> { });
        double behind = made.behind(Pano.compose(made.frames, depth, 6144, true, () -> { }), level(MAIN));
        System.out.printf("textured: worst %.2f degrees, behind differs by %.1f%n", worstSelfie(made, MAIN), behind);
        assertTrue("behind differs by " + behind, behind < 2.5);
    }
}
