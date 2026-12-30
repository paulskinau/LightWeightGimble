package com.lightweight.gimbal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.os.Handler;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import org.junit.Test;

public class PanoramaTest {
    /** A gimbal that only notes what it is first asked to do. */
    private static final class Asked implements Panorama.Host {
        final List<String> moves = new ArrayList<>();
        private final double pan;

        Asked(double pan) { this.pan = pan; }

        @Override public double[] angles() { return new double[] { pan, 0, 0 }; }
        @Override public void move(float p, float t) { }
        @Override public void pan(double degrees, int ms) { moves.add("pan " + Math.round(degrees)); }
        @Override public void aim(double degrees, double up, int ms) {
            moves.add("aim " + Math.round(degrees) + " " + Math.round(up));
        }
        @Override public void recenter() { }
        @Override public boolean camera(boolean front) { return true; }
        @Override public void lock(boolean on) { }
        @Override public int turn() { return 90; }
        @Override public double focal() { return 1482; }
        @Override public void shoot(Consumer<byte[]> result) { }
        @Override public void progress(int shot, int of) { }
        @Override public void done(List<Panorama.Shot> shots, String message) { }
    }

    private static List<String> first(double pan, boolean everything) {
        Asked gimbal = new Asked(pan);
        new Panorama(new Handler(), gimbal).start(79, everything, 0);
        return gimbal.moves;
    }

    @Test
    public void aPlaceRoundTheBackIsReachedByWayOfStraightAhead() {
        // The first picture is at -137: from 90 degrees right the short way there is into the stop.
        assertEquals("[pan 0]", first(90, true).toString());
        assertEquals("[aim -137 -44]", first(0, true).toString());
        assertEquals("[pan 0]", first(90, false).toString());
    }

    @Test
    public void theSelfiePicturesAreSpacedForWhatTheCameraWasMeasuredToSee() {
        assertEquals(Panorama.SELFIE[1], Panorama.selfiePans(0)[1], 0);        // not measured
        assertEquals(Panorama.SELFIE[1], Panorama.selfiePans(46)[1], 0.1);     // this phone's
        double narrow = Panorama.selfiePans(36)[1];
        assertTrue("the two still overlap", 2 * narrow < 36);
    }

    @Test
    public void oneStripIsCentredAndNeverMeetsItselfBehind() {
        for (double view : new double[] { 65, 79, 95 }) {
            for (double up = -45; up <= 40; up += 5) {
                double[] p = Panorama.strip(view, up);
                double far = p[p.length - 1];
                assertEquals(-far, p[0], 1e-9);
                assertTrue(p[0] >= Panorama.reach(up)[0] - 1e-9 && far <= Panorama.reach(up)[1] + 1e-9);
                // The outer edge of the end picture, as a heading, at the height the camera points.
                double half = Math.toDegrees(Math.atan(Math.tan(Math.toRadians(view / 2)) / Math.cos(Math.toRadians(up))));
                assertTrue(view + " tilted " + up + " reaches " + (far + half), far + half < 180);
            }
        }
    }
}
