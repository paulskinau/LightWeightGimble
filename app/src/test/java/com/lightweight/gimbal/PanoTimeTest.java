package com.lightweight.gimbal;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class PanoTimeTest {
    @Test public void countsDownFromTheLastRunAndAllowsForTheRemainingPictures() {
        assertEquals(60_000, PanoTime.capturing(40_000, 20_000, 0, 0, 7));
        assertEquals(40_000, PanoTime.capturing(40_000, 20_000, 20_000, 4, 7));
        // Running late: there are still three pictures to take.
        assertEquals(27_500, PanoTime.capturing(40_000, 20_000, 45_000, 4, 7));
    }

    @Test public void secondsAreRounded() {
        assertEquals(0, PanoTime.seconds(-4_000));
        assertEquals(5, PanoTime.seconds(3_000));
        assertEquals(30, PanoTime.seconds(26_000));
    }
}
