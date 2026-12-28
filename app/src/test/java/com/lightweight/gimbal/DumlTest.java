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

    @Test public void recenterAimsForTheNearerLevel() {
        String zero = "00 00 00 00 00 00 05 0a", half = "00 00 00 00 08 07 05 0a";
        assertEquals(zero, Duml.hex(Duml.recenter(36)));
        assertEquals(zero, Duml.hex(Duml.recenter(-50)));
        assertEquals(half, Duml.hex(Duml.recenter(178)));
        assertEquals(half, Duml.hex(Duml.recenter(-131)));
        assertEquals(half, Duml.hex(Duml.recenter(216))); // followed past the wrap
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
}
