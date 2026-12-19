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
    @Test public void calculatorResultIsReadableAndReusable() {
        assertEquals("0", MainActivity.formatCalculatorResult(-0.0));
        assertEquals("4", MainActivity.formatCalculatorResult(4.0));
        assertEquals("0.3", MainActivity.formatCalculatorResult(0.1 + 0.2));
        assertEquals("-2.5", MainActivity.formatCalculatorResult(-2.5));
        assertEquals("0.333333333333", MainActivity.formatCalculatorResult(1.0 / 3.0));
        assertEquals("10000000000", MainActivity.formatCalculatorResult(1.0e10));
        assertEquals("1E+20", MainActivity.formatCalculatorResult(1.0e20));
        assertEquals("5E-7", MainActivity.formatCalculatorResult(5.0e-7));
        for (double value : new double[]{0.1 + 0.2, 1.0e20, 5.0e-7, -123456.789, Math.PI}) {
            assertEquals(value, Double.parseDouble(MainActivity.formatCalculatorResult(value)),
                    Math.abs(value) * 1.0e-11);
        }
    }
    @Test public void calculatorClosesOnlyMissingParentheses() {
        assertEquals("sin(30)", MainActivity.closeOpenParentheses("sin(30"));
        assertEquals("2*(3+(4))", MainActivity.closeOpenParentheses("2*(3+(4"));
        assertEquals("(1+2)", MainActivity.closeOpenParentheses("(1+2)"));
        assertEquals("1+2)", MainActivity.closeOpenParentheses("1+2)"));
    }
    @Test public void calculatorNamesTheVariableThatBlocksANumber() {
        assertNull(MainActivity.firstFreeVariable(0, 0));
        assertEquals("x", MainActivity.firstFreeVariable(MathEngine.COORDINATE_X, 1 << 10));
        assertEquals("t", MainActivity.firstFreeVariable(MathEngine.COORDINATE_T, 0));
        assertEquals("k", MainActivity.firstFreeVariable(0, 1 << 10));
    }
    private static void assertLatex(String expected, String source) {
        assertEquals(source, expected, MathFormula.toLatex(source));
    }
    @Test public void formulaTypesetsPowersFractionsAndRoots() {
        assertLatex("y=x^{2}", "y=x^2");
        assertLatex("y=x^{2+1}-3", "y=x^(2+1)-3");
        assertLatex("x^{2^{3}}", "x^2^3");
        assertLatex("-x^{-2}", "-x^-2");
        assertLatex("\\frac{x+1}{x-1}", "(x+1)/(x-1)");
        assertLatex("\\frac{\\frac{1}{2}}{3}", "1/2/3");
        assertLatex("\\sqrt{x^{2}+1}", "sqrt(x^2+1)");
        assertLatex("\\sqrt{2}", "\u221a2");
        assertLatex("\\sqrt[3]{x}", "cbrt(x)");
        assertLatex("\\sqrt[n]{x}", "root(x,n)");
        assertLatex("\\left|x-1\\right|", "abs(x-1)");
        assertLatex("x^{2}", "x\u00b2");
    }
    @Test public void formulaFollowsEnginePrecedence() {
        // The engine reads 1/2x as (1/2)*x and 2x/3 as (2*x)/3.
        assertLatex("\\frac{1}{2}x", "1/2x");
        assertLatex("\\frac{2x}{3}", "2x/3");
        assertLatex("2\\cdot \\frac{x}{3}", "2*x/3");
        assertLatex("\\frac{a\\bmod b}{c}", "a%b/c");
        assertLatex("\\sin \\left(x\\right)^{2}", "sin(x)^2");
        assertLatex("\\sin x^{2}", "sin x^2");
        assertLatex("\\left(x+1\\right)\\left(x-1\\right)", "(x+1)(x-1)");
        assertLatex("3!^{2}", "3!^2");
        assertLatex("2\\pi r", "2pi r");
        assertLatex("r=\\sin \\left(3\\theta \\right)", "r=sin(3theta)");
        assertLatex("y=x^{2}\\left\\{-2<x\\le 3\\right\\}", "y=x^2 {-2<x<=3}");
        assertLatex("\\left(\\cos \\left(t\\right),\\sin \\left(t\\right)\\right)", "(cos(t),sin(t))");
    }
    @Test public void formulaShowsSlotsForUnfinishedInput() {
        assertLatex("x^{\\square }", "x^");
        assertLatex("\\frac{1}{\\square }", "1/");
        assertLatex("\\frac{\\square }{2}", "/2");
        assertLatex("\\square ^{2}", "^2");
        assertLatex("\\sqrt{\\square }", "sqrt");
        assertLatex("\\sqrt{\\square }", "sqrt(");
        assertLatex("x^{\\square }", "x^(");
        assertLatex("\\sin \\left(x+\\right.", "sin(x+");
        assertLatex("x+", "x+");
        assertLatex("2\\cdot", "2*");
        assertLatex("sq", "sq");
        assertLatex("x)", "x)");
        assertLatex("", "");
    }
    @Test public void keypadBackspaceRemovesTypesetUnits() {
        assertEquals(2, MathFormula.deletionStart("2+sin(", 6));
        assertEquals(1, MathFormula.deletionStart("2log2(", 6));
        assertEquals(1, MathFormula.deletionStart("2pi", 3));
        assertEquals(0, MathFormula.deletionStart("sqrt", 4));
        assertEquals(1, MathFormula.deletionStart("2(", 2));
        assertEquals(2, MathFormula.deletionStart("x^2", 3));
        assertEquals(2, MathFormula.deletionStart("2e3", 3));
        assertEquals(0, MathFormula.deletionStart("", 0));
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
