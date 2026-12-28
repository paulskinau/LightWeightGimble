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
    public void steeringByAngleStaysWithinReachAndOnOneSideOfLevel() {
        double[] at = Gimbal.step(new double[] { 122.5, 39.5 }, 30, 30, 0.1, 0);
        assertEquals(123, at[0], 1e-9);
        assertEquals(40, at[1], 1e-9);
        // Level reads 180: a tilt that is up stays up.
        assertEquals(0.5, Gimbal.step(new double[] { 100, 1 }, 0, -30, 0.1, 1750)[1], 1e-9);
        assertEquals(-0.5, Gimbal.step(new double[] { 100, -1 }, 0, 30, 0.1, -1750)[1], 1e-9);
        assertEquals(-2, Gimbal.step(new double[] { 100, 1 }, 0, -30, 0.1, 0)[1], 1e-9);
    }

    @Test
    public void speedCorrectsTowardsTheTargetWithinLimits() {
        assertEquals(0.5f, Motion.speed(10, 10, 0.5, 30), 1e-6);
        assertEquals(2.5f, Motion.speed(12, 10, 0.5, 30), 1e-6);
        assertEquals(-20f, Motion.speed(0, 90, 0, 20), 1e-6);
    }
}
