package com.ccs.omnimath;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

/** How results are shown and passed on. */
public class CalculationTest {

    private static String shown(String exact, double value) {
        return new Calculation("", exact, value).exactToShow();
    }

    @Test
    public void exactFormsAreShownWhereTheySayMore() {
        assertEquals("sqrt(2)/2", shown("sqrt(2)/2", Math.sqrt(0.5)));
        assertEquals("1/3", shown("1/3", 1.0 / 3.0));
        assertEquals("1/8", shown("1/8", 0.125));
        assertEquals("7381/2520", shown("7381/2520", 7381.0 / 2520.0));
        assertNull(shown("5", 5));
        // The result looks just like what has been typed.
        assertNull(new Calculation("1 / 3", "1/3", 1.0 / 3.0).exactToShow());
        assertNull(new Calculation("2*sqrt(3)", "2sqrt(3)", 2 * Math.sqrt(3)).exactToShow());
        assertEquals("1/3", new Calculation("2/6", "1/3", 1.0 / 3.0).exactToShow());
        assertNull(shown(null, Math.sin(1)));
        // 0.123457 says it better, a fraction of 7 does not end.
        assertNull(shown("123457/1000000", 0.123457));
        assertEquals("1/7000", shown("1/7000", 1.0 / 7000.0));
        assertNull(shown("1+sqrt(2)+sqrt(3)+sqrt(5)+sqrt(6)+sqrt(7)+sqrt(10)", 14.0));
    }

    @Test
    public void answersKeepTheirPrecision() {
        assertEquals("1/3", new Calculation("1/3", "1/3", 1.0 / 3.0).answer());
        double value = Math.sin(1);
        assertEquals(value, Double.parseDouble(new Calculation("sin(1)", null, value).answer()), 0);
        assertEquals("0.841470984808", new Calculation("sin(1)", null, value).decimal());
    }
}
