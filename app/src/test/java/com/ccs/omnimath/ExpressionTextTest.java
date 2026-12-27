package com.ccs.omnimath;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class ExpressionTextTest {

    @Test
    public void draggingRewritesEveryFormOfAFunction() {
        assertEquals("y=a(2*x)^2+b(2*x)+1", ExpressionText.transform("y=ax^2+bx", 2, 1));
        assertEquals("f(x)=(2*x)^2-1", ExpressionText.transform("f(x)=x^2", 2, -1));
        assertEquals("exp(2*x)", ExpressionText.transform("exp(x)", 2, 0));
        assertEquals("x^2", ExpressionText.transform("x^2", 1.0001, 0.0001));
        assertEquals("|(0.333*x)|+10", ExpressionText.transform("|x|", 1.0 / 3.0, 10));
    }

    @Test
    public void draggingKeepsRestrictionsAndNames() {
        assertEquals("y=(2*x)^2+1 {0<x<3}", ExpressionText.transform("y=x^2 {0<x<3}", 2, 1));
        assertEquals("g(t)=(2*t)^2+x", ExpressionText.transform("g(t)=t^2+x", 2, 0));
        assertEquals("y=x^2+1", ExpressionText.transform("x^2=y", 1, 1));
        assertEquals("y={x<0: -x, x^2}+1", ExpressionText.transform("y={x<0: -x, x^2}", 1, 1));
    }

    @Test
    public void openBracketsAreClosed() {
        assertEquals("sin(30)", ExpressionText.closeOpenParentheses("sin(30"));
        assertEquals("{x<0: (1+x)}", ExpressionText.closeOpenParentheses("{x<0: (1+x"));
        assertEquals("2+3", ExpressionText.closeOpenParentheses("2+3"));
        assertEquals("(1))", ExpressionText.closeOpenParentheses("(1))"));
    }

    @Test
    public void restrictionsAreNotValues() {
        assertEquals(4, ExpressionText.restrictionStart("x^2 {x>0}"));
        assertEquals(2, ExpressionText.restrictionStart("x {x>0} {x<5} "));
        assertEquals(12, ExpressionText.restrictionStart("{x<0: -x, 1}"));
        assertEquals(13, ExpressionText.restrictionStart("{x<0: -x, 1} {x<5}"));
        assertEquals(-1, ExpressionText.findRelation("{x<0: -x, 1}", 0));
        assertEquals(1, ExpressionText.findRelation("y={x<0: -x, 1}", 0));
    }

    private static void assertDerivative(
            String source, String first, String second, String... others) {
        List<String> rows = new ArrayList<>(Arrays.asList(others));
        rows.add(source);
        assertArrayEquals(new String[]{first, second},
                ExpressionText.derivativeRows(source, rows));
    }

    @Test
    public void derivativesNeedANamedFunction() {
        assertDerivative("x^2", "f(x)=x^2", "y=f'(x)");
        assertDerivative("y=x^2 {0<x<3}", "f(x)=x^2 {0<x<3}", "y=f'(x)");
        assertDerivative("x^2=y", "f(x)=x^2", "y=f'(x)");
        assertDerivative("y=x^2", "h(x)=x^2", "y=h'(x)", "f(x)=1", "y=g*x");
        assertDerivative("g(x)=x^2", "g(x)=x^2", "y=g'(x)");
        assertDerivative("s(t)=t^2", "s(t)=t^2", "y=s'(x)");
        assertDerivative("y=f'(x)", "y=f'(x)", "y=f''(x)", "f(x)=x^3");
        assertDerivative("f''(x)", "f''(x)", "y=f'''(x)", "f(x)=x^3");
        // More than a prime is a function of its own.
        assertDerivative("y=f'(x)+1", "g(x)=f'(x)+1", "y=g'(x)", "f(x)=x^3");
        assertNull(ExpressionText.derivativeRows("x",
                Arrays.asList("a+b+c+d+f+g+h+i+j+k+l+m+n", "o+p+q+s+u+v+w")));
    }

    @Test
    public void numbersAreShort() {
        assertEquals("0", ExpressionText.formatNumber(0.0, 6));
        assertEquals("3.14159", ExpressionText.formatNumber(Math.PI, 6));
        assertEquals("-2", ExpressionText.formatNumber(-2.0000000001, 6));
        assertEquals("1.5E-9", ExpressionText.formatNumber(1.5e-9, 6));
    }

    @Test
    public void tableReportsWhatIsWrong() {
        assertEquals(R.string.error_table_values, assertThrows(UserException.class,
                () -> ValueTable.xValues(0, 1, 1, "1, two")).getMessageId());
        assertEquals(R.string.error_table_range, assertThrows(UserException.class,
                () -> ValueTable.xValues(1, 0, 1, "")).getMessageId());
        assertEquals(R.string.error_table_range, assertThrows(UserException.class,
                () -> ValueTable.xValues(0, 1, 0, "")).getMessageId());
        assertEquals(R.string.error_table_rows, assertThrows(UserException.class,
                () -> ValueTable.xValues(0, 1000, 1, "")).getMessageId());
    }

    @Test
    public void csvCellsAreQuotedAndNeverFormulas() {
        assertEquals("\"'=1+1\"", ValueTable.csvField("=1+1"));
        assertEquals("\"a \"\"b\"\"\"", ValueTable.csvField("a \"b\""));
        assertEquals("\"-2\"", ValueTable.csvField("-2"));
    }

    @Test
    public void sliderSettingsAreValidated() {
        ParameterPanel.Animation animation = new ParameterPanel.Animation(-1, 1, 0.5, 1, true);
        assertEquals(0.5, animation.snap(0.6), 0.0);
        // Whole steps do not leave 1.3000000000000007 behind.
        assertEquals(1.3, new ParameterPanel.Animation(-10, 10, 0.1, 1, true).snap(1.3), 0.0);
        assertEquals(1.0, animation.snap(7), 0.0);
        assertEquals(-0.75, animation.wrap(1.25), 1.0e-12);
        double[][] invalid = {{1, 1, 1, 1}, {0, 1, 0, 1}, {0, 1, 2, 1}, {0, 1, 1, 0},
                {0, 1e7, 1, 1}, {0, Double.NaN, 1, 1}, {0, 1, Double.NaN, 1}};
        for (double[] values : invalid) {
            assertThrows(UserException.class, () -> new ParameterPanel.Animation(
                    values[0], values[1], values[2], values[3], true));
        }
    }
}
