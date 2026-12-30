package com.lightweight.gimbal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;

public class SphereTest {
    /** A photo tagged as the app tags it, covering all the way round and this band of the height. */
    private static Sphere photo(int top, int height) throws IOException {
        Pano.Result r = new Pano.Result();
        r.fullWidth = r.width = 4000;
        r.fullHeight = 2000;
        r.top = top;
        r.height = height;
        byte[] jpeg = { (byte) 0xFF, (byte) 0xD8, 1, 2, 3 };
        return Sphere.read(new ByteArrayInputStream(Pano.tag(jpeg, r)));
    }

    @Test
    public void readsWhatTheAppWrites() throws IOException {
        Sphere s = photo(500, 1000);
        assertNotNull(s);
        assertEquals(0, s.left, 0);
        assertEquals(1, s.width, 0);
        assertEquals(0.25, s.top, 0);
        assertEquals(0.5, s.height, 0);
    }

    @Test
    public void anOrdinaryPhotoIsNotA360() throws IOException {
        assertNull(Sphere.read(new ByteArrayInputStream(new byte[] { (byte) 0xFF, (byte) 0xD8, 1, 2, 3 })));
        assertNull(Sphere.read(new ByteArrayInputStream(new byte[0])));
    }

    @Test
    public void thePictureGoesWithTheFinger() throws IOException {
        Sphere s = photo(0, 2000);
        s.shape(1000, 2000);
        double each = 2 * Math.tan(Math.toRadians(45)) / 2000; // radians a pixel, in the middle
        s.drag(100, 50);
        assertEquals(-100 * each, s.yaw, 1e-9); // dragged right: looking further left
        assertEquals(50 * each, s.pitch, 1e-9); // dragged down: looking further up
        // Right up to straight overhead and straight down, and no further.
        s.drag(0, 1e6f);
        assertEquals(Math.PI / 2, s.pitch, 1e-9);
        s.drag(0, -2e6f);
        assertEquals(-Math.PI / 2, s.pitch, 1e-9);
        // Round and round.
        for (int i = 0; i < 100; i++) s.drag(-500, 0);
        assertEquals(0, Math.IEEEremainder(s.yaw - (-100 + 100 * 500) * each, 2 * Math.PI), 1e-6);
    }

    @Test
    public void aStripIsNotLookedPastItsEdges() throws IOException {
        Sphere s = photo(750, 500); // 45 degrees of height
        s.shape(1000, 2000);
        assertEquals(Math.tan(Math.toRadians(22.5)), s.reach()[1], 1e-9);
        s.drag(0, 500);
        assertEquals(0, s.pitch, 1e-9);
        // Zoomed in there is somewhere to tip to.
        s.zoom(2);
        s.drag(0, 1e6f);
        assertEquals(Math.toRadians(22.5) - Math.atan(s.reach()[1]), s.pitch, 1e-9);
        // On its side the screen is less high, and so more of the strip's height is to spare.
        s.zoom(0.001);
        s.shape(2000, 1000);
        assertEquals(s.reach()[0] / 2, s.reach()[1], 1e-9);
        assertEquals(Math.toRadians(22.5), Math.atan(s.reach()[1]), 1e-9);
    }
}
