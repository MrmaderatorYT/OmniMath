package com.ccs.omnimath;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * Example local unit test, which will execute on the development machine (host).
 *
 * @see <a href="http://d.android.com/tools/testing">Testing documentation</a>
 */
public class ExampleUnitTest {
    @Test public void tableRangeAndCustomX() {
        assertArrayEquals(new double[]{-1,-0.5,0,0.5,1},MainActivity.tableXs(-1,1,0.5,""),1e-12);
        assertArrayEquals(new double[]{-2,0,3.5},MainActivity.tableXs(0,1,1,"-2, 0; 3.5"),1e-12);
    }
    @Test(expected=IllegalArgumentException.class) public void tableRejectsTooManyRows() {
        MainActivity.tableXs(-10,10,0.0001,"");
    }
    @Test public void transformationPreservesDomain() {
        assertEquals("y=x^2+2 {-2<x<3}",MainActivity.transformExplicitExpression("y=x^2 {-2<x<3}",1,2));
    }
    @Test public void scannerNormalizesCommonMathGlyphs() {
        assertEquals("y=x^2-2*pi",ScannerController.normalize("y=x²−2×π"));
    }
    @Test
    public void addition_isCorrect() {
        assertEquals(4, 2 + 2);
    }

    @Test
    public void directManipulation_scalesXAndMovesY() {
        assertEquals(
                "sin(2*x)+2",
                MainActivity.transformExplicitExpression("sin(x)", 2.0, 2.0));
        assertEquals(
                "y=cos(0.5*x)-1.5",
                MainActivity.transformExplicitExpression("y=cos(x)", 0.5, -1.5));
    }

    @Test
    public void directManipulation_normalizesRightHandYEquation() {
        assertEquals(
                "y=x^2+1",
                MainActivity.transformExplicitExpression("x^2 = y", 1.0, 1.0));
    }

    @Test
    public void surfaceDetection_acceptsSpacingAndCase() {
        assertTrue(MainActivity.isSurfaceExpression("z=sin(x)*cos(y)"));
        assertTrue(MainActivity.isSurfaceExpression(" Z = x^2-y^2"));
        assertFalse(MainActivity.isSurfaceExpression("y=x^2"));
        assertFalse(MainActivity.isSurfaceExpression("sin(x)"));
    }
}
