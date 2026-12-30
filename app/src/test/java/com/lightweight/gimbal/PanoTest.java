package com.lightweight.gimbal;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.BitSet;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;

public class PanoTest {
    /** A made-up surrounding with detail in every direction. */
    private static int scene(double yaw, double lat) {
        double v = 128 + 50 * Math.sin(7 * yaw) * Math.cos(9 * lat) + 40 * Math.sin(17 * yaw + 13 * lat)
                + 30 * Math.cos(29 * yaw - 23 * lat);
        int g = (int) Math.max(0, Math.min(255, v));
        return 0xFF000000 | g << 16 | g << 8 | g;
    }

    /** What a camera pointing that way would see of it. */
    private static int[] picture(int w, int h, double focal, double yaw, double pitch) {
        int[] out = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                double right = (x - (w - 1) / 2.0) / focal, up = ((h - 1) / 2.0 - y) / focal;
                double level = Math.cos(pitch) - up * Math.sin(pitch);
                double rise = Math.sin(pitch) + up * Math.cos(pitch);
                out[y * w + x] = scene(yaw + Math.atan2(right, level), Math.atan2(rise, Math.hypot(right, level)));
            }
        }
        return out;
    }

    /** A full turn, more than one position of this gimbal gives, to test the joins. */
    private static final double[] ROUND = { -150, -100, -50, 0, 50, 100, 150 };

    /** Frames really taken at the planned angles, but labelled with angles that are off by a bit. */
    private static List<Pano.Frame> frames(double pitch, double error) {
        List<Pano.Frame> out = new ArrayList<>();
        int i = 0;
        for (double pan : ROUND) {
            double focal = 150 / Math.tan(Math.toRadians(40));
            double off = Math.toRadians(i++ % 2 == 0 ? error : -error);
            out.add(new Pano.Frame(picture(300, 400, focal, Math.toRadians(pan), pitch), 300, 400, focal,
                    Math.toRadians(pan) + off, pitch));
        }
        return out;
    }

    private static double meanError(Pano.Result r) {
        double total = 0, perPixel = 2 * Math.PI / r.fullWidth;
        for (int y = 0; y < r.height; y++) {
            for (int x = 0; x < r.width; x++) {
                double yaw = -Math.PI + (r.left + x + 0.5) * perPixel;
                double lat = Math.PI / 2 - (r.top + y + 0.5) * perPixel;
                total += Math.abs((r.pixels[y * r.width + x] & 255) - (scene(yaw, lat) & 255));
            }
        }
        return total / (r.width * r.height);
    }

    @Test
    public void eachRowGoesAsFarAsTheGimbalPansAtThatTilt() {
        assertEquals(-137, Panorama.reach(-44)[0], 0.01);
        assertEquals(108, Panorama.reach(-44)[1], 0.01);
        assertEquals(124, Panorama.reach(-3)[1], 0.01);
        assertEquals(-102, Panorama.reach(39)[0], 0.01); // beyond the last measured tilt: held there
        assertEquals(143, Panorama.reach(39)[1], 0.01);
        assertEquals(-112.5, Panorama.reach(16.5)[0], 0.01); // and in between, in between
    }

    @Test
    public void picturesInARowRunFromEndToEndAndOverlap() {
        for (double view : new double[] { 45, 55, 80, 100 }) {
            for (double up : Panorama.ROWS) {
                double[] p = Panorama.plan(view, up);
                assertEquals(Panorama.plan(view, 0).length, p.length);
                assertEquals(Panorama.reach(up)[0], p[0], 1e-9);
                assertEquals(Panorama.reach(up)[1], p[p.length - 1], 1e-9);
                assertTrue("between shots " + view, p[1] - p[0] < view * 0.7);
            }
        }
    }

    @Test
    public void rowsUpAndDownMakeAWholeSphere() {
        List<Pano.Frame> frames = new ArrayList<>();
        for (double row : Panorama.ROWS) frames.addAll(frames(Math.toRadians(row), 0));
        Pano.Result r = Pano.compose(frames, 6144, true);
        assertEquals(r.fullWidth, r.width);
        assertEquals(r.fullHeight, r.height);
        assertEquals(0, r.top);
        assertTrue("error " + meanError(r), meanError(r) < 6);
    }

    @Test
    public void stitchesAFullTurn() {
        Pano.Result r = Pano.compose(frames(0, 0), 6144, false);
        assertEquals(r.fullWidth, r.width);
        assertEquals(0, r.left);
        assertTrue(r.height > r.width / 8);
        assertTrue("error " + meanError(r), meanError(r) < 4);
    }

    @Test
    public void matchingCorrectsTheGimbalsAngles() {
        double pitch = Math.toRadians(10);
        List<Pano.Frame> frames = frames(pitch, 1.5);
        double before = meanError(Pano.compose(frames, 6144, false));
        Pano.Depth depth = Align.solve(frames, () -> { });
        // The whole picture may end up turned by the pictures' average error, so allow for that.
        double turned = heading(frames.get(0)) - Math.toRadians(ROUND[0]);
        for (Pano.Frame f : frames) f.rotateAbout(-turned);
        double after = meanError(Pano.compose(frames, depth, 6144, false, () -> { }));
        assertTrue(before + " then " + after, after < 6 && after < before / 2);
    }

    private static double heading(Pano.Frame f) { return Math.atan2(f.turn[2], f.turn[8]); }

    @Test
    public void aPartTurnIsCroppedToWhatWasSeen() {
        Pano.Result r = Pano.compose(frames(0, 0).subList(0, 3), 6144, false);
        assertTrue(r.width < r.fullWidth * 3 / 4);
        assertTrue(meanError(r) < 4);
    }

    /**
     * The selfie camera only fills in, so the rim of a main picture used to give the fine detail
     * where the selfie picture, seen from its middle, gave the colour: a haze with ghosts in it.
     */
    @Test
    public void detailAndColourComeFromTheSamePictureAtTheRim() {
        int w = 640, h = 480;
        int[] striped = new int[w * h], plain = new int[w * h];
        for (int i = 0; i < striped.length; i++) {
            striped[i] = i % w / 4 % 2 == 0 ? 0xFFA8A8A8 : 0xFF585858;
            plain[i] = 0xFF808080;
        }
        Pano.Frame main = new Pano.Frame(striped, w, h, w / 2, 0, 0);
        Pano.Frame selfie = new Pano.Frame(plain, w, h, w / 2, Math.toRadians(45), 0);
        selfie.camera = 1;
        selfie.weight = 0.02;
        Pano.Result r = Pano.compose(Arrays.asList(main, selfie), 6144, false);
        // 42 to 44 degrees right: the main picture's rim, the selfie picture's middle.
        for (double yaw = 42; yaw <= 44; yaw += 0.1) {
            int x = (int) ((yaw + 180) / 360 * r.fullWidth) - r.left;
            int seen = r.pixels[r.height / 2 * r.width + x] & 255;
            assertEquals("at " + yaw, 128, seen, 6);
        }
    }

    @Test
    public void whatIsFilledInOverheadIsTheSameAllRoundAtTheTop() {
        int w = 360, h = 180;
        int[] pixels = new int[w * h];
        BitSet filled = new BitSet();
        for (int i = 0; i < pixels.length; i++) {
            pixels[i] = i % w < w / 2 ? 0xFF000000 : 0xFFFFFFFF;
            if (i < 10 * w) filled.set(i);
        }
        Pano.calm(pixels, filled, w, h);
        for (int x = 0; x < w; x++) assertEquals(128, pixels[x] & 255, 2);
        assertEquals("seen pixels are left alone", 0xFFFFFFFF, pixels[10 * w + 270]);
    }

    @Test
    public void liftsOnlyADarkPicture() {
        int[] dark = { 0xFF000000, 0xFF202020, 0xFF202020, 0xFF202020, 0xFFFFFFFF };
        Pano.brighten(dark);
        assertEquals(0xFF000000, dark[0]);
        assertEquals(0xFFFFFFFF, dark[4]);
        assertTrue((dark[1] & 255) > 48 && (dark[1] & 255) <= 96);
        int[] fine = { 0xFF808080, 0xFF808080, 0xFF101010 };
        Pano.brighten(fine);
        assertEquals(0xFF101010, fine[2]);
    }

    @Test
    public void marksTheJpegAsA360Photo() {
        Pano.Result r = new Pano.Result();
        r.fullWidth = 4000;
        byte[] jpeg = { (byte) 0xFF, (byte) 0xD8, 1, 2, 3 };
        byte[] out = Pano.tag(jpeg, r);
        int length = (out[4] & 255) << 8 | out[5] & 255;
        assertArrayEquals(new byte[] { (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE1 },
                java.util.Arrays.copyOf(out, 4));
        assertArrayEquals(new byte[] { 1, 2, 3 }, java.util.Arrays.copyOfRange(out, 4 + length, out.length));
        assertTrue(new String(out, StandardCharsets.UTF_8).contains("FullPanoWidthPixels=\"4000\""));
    }

    @Test
    public void colourCorrectionEasesOffTowardsWhite() {
        assertEquals(64, Pano.toned(40, 1.6, 1), 1e-9);
        // White stays white, so a bright sky is neither burnt out nor tinted.
        assertEquals(255, Pano.toned(255, 1.65, 1), 1e-9);
        assertEquals(255, Pano.toned(255, 0.9, 1), 1e-9);
        assertEquals(200, Pano.toned(200, 1, 1), 1e-9);
        // Darkening all three channels share is applied all the way up, leaving white neutral.
        assertEquals(100, Pano.toned(200, 0.5, 0.5), 1e-9);
        assertEquals(255 * 0.9, Pano.toned(255, 0.6, 0.9), 1e-9);
        assertEquals(255 * 0.9, Pano.toned(255, 0.9, 0.9), 1e-9);
        // Pictures with nearly the same correction come out nearly the same.
        assertEquals(Pano.toned(200, 0.6, 0.999), Pano.toned(200, 0.6, 1), 0.5);
        for (double gain : new double[] { 0.5, 1.65 }) {
            for (int v = 1; v < 256; v++) assertTrue(Pano.toned(v, gain, 1) > Pano.toned(v - 1, gain, 1));
        }
    }
}
