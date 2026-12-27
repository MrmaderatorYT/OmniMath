package com.ccs.omnimath;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.Collections;
import java.util.Random;

public class MathFormulaTest {

    private static void assertLatex(String expected, String source) {
        assertEquals(source, expected, MathFormula.toLatex(source));
    }

    @Test
    public void lettersNextToEachOtherAreProducts() {
        assertLatex("y=ax^{2}+bx+c", "y=ax^2+bx+c");
        assertLatex("xy=1", "xy=1");
        assertLatex("x\\sin \\left(x\\right)", "xsin(x)");
        assertLatex("2\\pi x", "2pix");
        assertLatex("ab\\left(x+1\\right)", "ab(x+1)");
        assertLatex("a\\log_{2}\\left(8\\right)", "alog2(8)");
        assertLatex("AB", "AB");
        // Typos are not taken apart, exactly as in the engine.
        assertLatex("sen\\left(x\\right)", "sen(x)");
        assertLatex("nosuch\\left(2\\right)", "nosuch(2)");
        assertLatex("sinx", "sinx");
        assertLatex("foo2", "foo2");
    }

    @Test
    public void barsAreAbsoluteValues() {
        assertLatex("\\left|x\\right|", "|x|");
        assertLatex("2\\left|x-1\\right|+1", "2|x-1|+1");
        assertLatex("\\left|\\left|x\\right|-5\\right|", "||x|-5|");
        assertLatex("\\left|x\\right|\\left|x-1\\right|", "|x||x-1|");
        assertLatex("\\left|\\left(\\left|x\\right|+1\\right)x\\right|", "|(|x|+1)x|");
        assertLatex("\\left|x\\right|^{2}", "|x|^2");
        assertLatex("\\frac{\\left|x\\right|}{x}", "|x|/x");
        assertLatex("\\left|x+1\\right.", "|x+1");
        assertLatex("\\left|\\right.", "|");
    }

    @Test
    public void functionPowersAndNames() {
        assertLatex("\\sin ^{2}\\left(x\\right)", "sin^2(x)");
        assertLatex("\\sin ^{2}x", "sin^2 x");
        assertLatex("\\sin ^{2}\\left(x\\right)", "sin\u00b2(x)");
        assertLatex("\\sin ^{-1}\\left(x\\right)", "sin^-1(x)");
        assertLatex("\\tan ^{-1}\\left(x\\right)", "tan^(-1)(x)");
        assertLatex("\\sin ^{\\square }", "sin^");
        assertLatex("\\sin ^{-}", "sin^-");
        assertLatex("\\sin ^{2}", "sin^2");
        assertLatex("\\arcsin \\left(x\\right)", "arcsin(x)");
        assertLatex("\\operatorname{tg}\\left(x\\right)", "tg(x)");
    }

    @Test
    public void bareArgumentsTakeTheWholeProduct() {
        assertLatex("\\sin 2x+1", "sin 2x+1");
        assertLatex("2\\sin x\\cos x", "2sin x cos x");
        assertLatex("\\frac{\\sin 2x}{3}", "sin 2x/3");
        assertLatex("\\sqrt{4}x", "sqrt 4x");
    }

    @Test
    public void slidersAreFoundInsideProducts() {
        assertEquals(0b111, ProjectDefinitions.NONE.parameterMask("y=ax^2+bx+c"));
        assertEquals(0b1, ProjectDefinitions.NONE.parameterMask("y=A*sin(x)"));
        assertEquals(0, ProjectDefinitions.NONE.parameterMask("xsin(x)+e^x"));
        assertEquals(0, ProjectDefinitions.NONE.parameterMask("r=theta"));
        assertEquals(0, ProjectDefinitions.NONE.parameterMask("z=x*y"));
        assertEquals(1 << ('r' - 'a'), ProjectDefinitions.NONE.parameterMask("y=2pi r"));
        assertEquals(0, ProjectDefinitions.NONE.parameterMask("f(x)=x^2"));
        assertEquals(1 << ('f' - 'a'), ProjectDefinitions.NONE.parameterMask("y=f*x"));
        assertEquals(1, ProjectDefinitions.NONE.parameterMask("a*(x+"));
        assertEquals(1, ProjectDefinitions.NONE.parameterMask("a"));
        assertEquals(0, ProjectDefinitions.NONE.parameterMask(""));
    }

    @Test
    public void replacingXLeavesNamesAlone() {
        assertEquals("2(3*x)+exp((3*x))".replace("((3*x))", "(3*x)"),
                MathFormula.replaceVariable("2x+exp(x)", 'x', "3*x"));
        assertEquals("a(3*x)^2+max((3*x),1)", MathFormula.replaceVariable("ax^2+max(x,1)", 'x', "3*x"));
        assertEquals("sin (3*x)", MathFormula.replaceVariable("sin x", 'x', "3*x"));
    }

    @Test
    public void backspaceRemovesOnlyTheFunctionOfARun() {
        assertEquals(1, MathFormula.deletionStart("xsin(", 5));
        assertEquals(1, MathFormula.deletionStart("xpi", 3));
        assertEquals(1, MathFormula.deletionStart("ax", 2));
        assertEquals(0, MathFormula.deletionStart("arcsin(", 7));
    }

    /** Unfinished and senseless input is typeset as well, and every part stays inside it. */
    @Test
    public void anythingCanBeTyped() {
        String[] pieces = {"x", "2", "a", "f", "f(", "'", "(", ")", "{", "}", ":", ",", "^", "/",
                "*", "-", "=", "<", ">=", "|", "!", " ", ".", "sum(", "prod(", "n,1,", "sqrt(",
                "root(", "sin", "pi", "nCr(", "ans", "1E5", "\u2260", "log("};
        Random random = new Random(3);
        for (int round = 0; round < 40_000; ++round) {
            StringBuilder source = new StringBuilder();
            for (int i = random.nextInt(12); i >= 0; --i) {
                source.append(pieces[random.nextInt(pieces.length)]);
            }
            String text = source.toString();
            try {
                check(MathFormula.parse(text, 1 << ('f' - 'a')), text.length());
                MathFormula.toLatex(text);
                ProjectDefinitions rows = new ProjectDefinitions(Collections.singletonList(text));
                rows.parameterMask(text);
                rows.expression(text);
                ExpressionText.transform(text, 2, 1);
                ExpressionText.derivativeRows(text, Collections.singletonList(text));
            } catch (RuntimeException error) {
                throw new AssertionError(text, error);
            }
        }
    }

    private static void check(MathFormula.Node node, int length) {
        if (node.start < 0 || node.end < node.start || node.end > length) {
            throw new IllegalStateException("A part is outside the text");
        }
        for (MathFormula.Node child : node.children) check(child, length);
    }
}
