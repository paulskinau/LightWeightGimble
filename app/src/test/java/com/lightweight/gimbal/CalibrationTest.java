package com.lightweight.gimbal;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class CalibrationTest {
    private static Calibration measured() {
        Calibration c = new Calibration();
        c.size[0] = 1.004;
        c.size[1] = 1.22;
        c.k1[0] = -0.005;
        c.mount[1] = 0.012;
        c.at[4] = 0.12;
        c.selfieView = 46.5;
        c.measured = true;
        return c;
    }

    @Test
    public void whatIsKeptIsReadBack() {
        Calibration c = Calibration.read(measured().write());
        assertTrue(c.measured);
        assertArrayEquals(measured().size, c.size, 0);
        assertArrayEquals(measured().k1, c.k1, 0);
        assertArrayEquals(measured().mount, c.mount, 0);
        assertArrayEquals(measured().at, c.at, 0);
        assertEquals(46.5, c.selfieView, 0);
    }

    @Test
    public void anythingElseGivesTheDefaults() {
        Calibration wild = measured();
        wild.size[1] = 3;
        for (String line : new String[] { null, "", "nonsense", "2 1 1", measured().write() + " 1",
                measured().write().replace("1.22", "what"), measured().write().replace("1.22", "NaN"), wild.write() }) {
            Calibration c = Calibration.read(line);
            assertFalse(String.valueOf(line), c.measured);
            assertArrayEquals(new Calibration().size, c.size, 0);
        }
    }

    @Test
    public void theViewsAreWhatTheMeasuredSizeMakesOfThem() {
        assertEquals(79, new Calibration().rearView(79), 1e-9);
        Calibration c = measured();
        assertTrue(c.rearView(79) < 79); // a longer lens than stated sees less
        assertEquals(55.3, c.statedSelfieView(), 0.5);
        assertTrue(c.summary(), c.summary().contains("46\u00b0") || c.summary().contains("47\u00b0"));
        assertTrue(c.summary(), c.summary().contains("as the phone says"));
    }
}
