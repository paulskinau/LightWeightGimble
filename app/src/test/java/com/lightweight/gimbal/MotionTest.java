package com.lightweight.gimbal;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class MotionTest {
    @Test public void tiltIsMeasuredFromWhicheverLevelIsNearer() {
        org.junit.Assert.assertEquals(10, Angle.level(10), 1e-9);
        org.junit.Assert.assertEquals(10.7, Angle.level(-169.3), 1e-9);
        org.junit.Assert.assertEquals(-20, Angle.level(160), 1e-9);
        org.junit.Assert.assertEquals(-20, Angle.level(520), 1e-9);
    }

    @Test
    public void angleKeepsGoingPastTheWrap() {
        Angle a = new Angle();
        a.update(170);
        a.update(-175);
        assertEquals(185, a.degrees, 1e-9);
        a.update(175);
        assertEquals(175, a.degrees, 1e-9);
    }

    @Test
    public void speedCorrectsTowardsTheTargetWithinLimits() {
        assertEquals(0.5f, Motion.speed(10, 10, 0.5, 30), 1e-6);
        assertEquals(2.5f, Motion.speed(12, 10, 0.5, 30), 1e-6);
        assertEquals(-20f, Motion.speed(0, 90, 0, 20), 1e-6);
    }
}
