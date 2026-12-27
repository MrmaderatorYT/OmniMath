package com.ccs.omnimath;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class AngleTicksTest {

    private static String labels(double distance, boolean degrees) {
        AngleTicks ticks = AngleTicks.choose(distance, degrees);
        assertNotNull(ticks);
        StringBuilder text = new StringBuilder();
        for (int i = -1; i <= 4; ++i) text.append(ticks.label(i)).append(' ');
        return text.toString().trim();
    }

    @Test
    public void stepsAreTheUsualAngles() {
        assertEquals("-\u03c0/2 0 \u03c0/2 \u03c0 3\u03c0/2 2\u03c0", labels(1.5, false));
        assertEquals("-\u03c0/6 0 \u03c0/6 \u03c0/3 \u03c0/2 2\u03c0/3", labels(0.5, false));
        assertEquals("-2\u03c0 0 2\u03c0 4\u03c0 6\u03c0 8\u03c0", labels(4, false));
        assertEquals("-90\u00b0 0\u00b0 90\u00b0 180\u00b0 270\u00b0 360\u00b0", labels(50, true));
        assertEquals("-720\u00b0 0\u00b0 720\u00b0 1440\u00b0 2160\u00b0 2880\u00b0",
                labels(400, true));
    }

    @Test
    public void smallPartsOfATurnStayDecimal() {
        assertNull(AngleTicks.choose(0.01, false));
        assertNull(AngleTicks.choose(0.1, true));
        assertNull(AngleTicks.choose(0, false));
        assertNull(AngleTicks.choose(Double.NaN, false));
        assertNull(AngleTicks.choose(1.0e300, true));
    }

    @Test
    public void ticksAreNeverTooClose() {
        for (boolean degrees : new boolean[]{false, true}) {
            for (double distance = 0.06; distance < 1.0e11; distance *= 1.07) {
                AngleTicks ticks = AngleTicks.choose(distance, degrees);
                if (ticks == null) continue;
                assertTrue(ticks.step >= distance && ticks.step < 13 * distance);
            }
        }
    }
}
