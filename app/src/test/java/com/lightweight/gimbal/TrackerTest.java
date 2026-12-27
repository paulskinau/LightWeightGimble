package com.lightweight.gimbal;

import static org.junit.Assert.*;

import org.junit.Test;

public class TrackerTest {
    @Test public void centredFaceDoesNotMoveTheGimbal() {
        assertArrayEquals(new float[] {0, 0}, Tracker.speeds(0.5f, 0.5f, false, 0), 0);
    }

    /** Back camera upright: a small sensor y is the right of the picture, a small sensor x the top. */
    @Test public void backCameraPortrait() {
        float[] right = Tracker.speeds(0.5f, 0.2f, false, 0);
        assertTrue(right[0] > 0);
        assertEquals(0, right[1], 0);
        assertTrue(Tracker.speeds(0.2f, 0.5f, false, 0)[1] > 0);
    }

    /** Turned 90 degrees clockwise, the phone's top points to the world's right. */
    @Test public void backCameraLandscape() {
        float[] s = Tracker.speeds(0.2f, 0.5f, false, 90);
        assertTrue(s[0] > 0);
        assertEquals(0, s[1], 0);
    }
}
