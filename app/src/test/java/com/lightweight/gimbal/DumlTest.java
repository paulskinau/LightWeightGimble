package com.lightweight.gimbal;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;

public class DumlTest {
    /** om-research hardcodes 55 15 04 a9 as the header of a 21-byte move command. */
    @Test public void headerMatchesPublishedBytes() {
        byte[] f = Duml.encode(1, Duml.SET_GIMBAL, Duml.ID_ANGLE, Duml.recenter(0));
        assertEquals("55 15 04 a9 02 04 01 00 00 04 14 00 00 00 00 00 00 05 0a",
                Duml.hex(Arrays.copyOf(f, f.length - 2)));
    }

    @Test public void recenterAimsForTheLevelOnTheSameSide() {
        String zero = "00 00 00 00 00 00 05 0a";
        String plus = "00 00 00 00 fe 06 05 0a", minus = "00 00 00 00 02 f9 05 0a";
        assertEquals(zero, Duml.hex(Duml.recenter(360)));
        assertEquals(zero, Duml.hex(Duml.recenter(-500)));
        assertEquals(plus, Duml.hex(Duml.recenter(1601)));
        assertEquals(minus, Duml.hex(Duml.recenter(-1603)));
        assertEquals(minus, Duml.hex(Duml.recenter(-1311)));
    }

    @Test public void panLeavesTheTiltAlone() {
        assertEquals("50 fb 00 00 00 00 0d 0a", Duml.hex(Duml.pan(-1200, 10)));
    }

    @Test public void aimTiltsOnTheRightSideOfLevel() {
        assertEquals("00 00 00 00 82 05 05 0a", Duml.hex(Duml.aim(0, 390, 1780, 10)));   // +141.0
        assertEquals("00 00 00 00 b0 fa 05 0a", Duml.hex(Duml.aim(0, -440, -1780, 10))); // -136.0
        assertEquals("00 00 00 00 7a fe 05 0a", Duml.hex(Duml.aim(0, 390, 5, 10)));      // level reads 0
    }

    @Test public void movePayloadIsLittleEndianAndSigned() {
        assertEquals("9c ff 00 00 c8 00 80 03", Duml.hex(Duml.speed(-100, 200, 3)));
    }

    @Test public void parserHandlesSplitJoinedAndCorruptInput() {
        byte[] a = Duml.encode(1, 5, 6, new byte[] {80, 0});
        byte[] bad = a.clone();
        bad[11] ^= 1;
        List<Duml> out = new ArrayList<>();
        Duml.Parser p = new Duml.Parser();
        p.feed(Arrays.copyOf(a, 7), out::add);
        assertTrue(out.isEmpty());
        p.feed(Arrays.copyOfRange(a, 7, a.length), out::add);
        p.feed(bad, out::add);
        p.feed(a, out::add);
        assertEquals(2, out.size());
        assertArrayEquals(new byte[] {80, 0}, out.get(1).payload);
        assertEquals(bad.length, p.badBytes);
    }

    @Test
    public void nudgesMoveOnlyTheAxesAsked() {
        // yaw, roll, tilt (positive is down), mode, time
        org.junit.Assert.assertArrayEquals(new byte[] { 50, 0, 0, 0, -100, -1, 0x04, 1 }, Duml.nudge(50, 100, 1));
        org.junit.Assert.assertEquals(0x0C, Duml.nudge(50, 0, 1)[6]);
        org.junit.Assert.assertEquals(0x06, Duml.nudge(0, -5, 1)[6]);
    }
}
