package com.ccs.omnimath;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

/** What rows define for each other, before the engine sees them. */
public class ProjectDefinitionsTest {

    private static ProjectDefinitions of(String... rows) {
        return new ProjectDefinitions(Arrays.asList(rows));
    }

    private static int mask(String letters) {
        int mask = 0;
        for (char letter : letters.toCharArray()) mask |= 1 << (letter - 'a');
        return mask;
    }

    @Test
    public void headersNameFunctionsAndConstants() {
        ProjectDefinitions.Definition function = ProjectDefinitions.read("F ( x ) = x^2 {x>0}");
        assertNotNull(function);
        assertEquals("f", function.name);
        assertEquals('x', function.argument);
        assertTrue(function.isFunction());
        ProjectDefinitions.Definition other = ProjectDefinitions.read("s(t)=t^2");
        assertNotNull(other);
        assertEquals('t', other.argument);
        ProjectDefinitions.Definition constant = ProjectDefinitions.read("a=2b+1");
        assertNotNull(constant);
        assertEquals("a", constant.name);
        assertFalse(constant.isFunction());

        for (String row : new String[]{
                "", "x^2", "y=x", "x=5", "r=2", "z=x", "t=1", "e=3", "a=x^2", "a=b=c", "a>2",
                "f(x)", "f(2)=3", "f(e)=e", "ab=1", "y=f(x)", "2=a", "{x=1: a, b}"}) {
            assertNull(row, ProjectDefinitions.read(row));
        }
    }

    @Test
    public void expressionsBringTheRowsTheyNeed() {
        ProjectDefinitions rows = of("f(x)=ax^2", "g(x)=f(x-1)+b", "a=5", "h(x)=1", "y=g'(x)");
        assertEquals(new Expression("y=g(x)", "g(x)=f(x-1)+b", "f(x)=ax^2", "a=5"),
                rows.expression("y=g(x)"));
        assertEquals(new Expression("y=g'(x)", "g(x)=f(x-1)+b", "f(x)=ax^2", "a=5"),
                rows.expression("y=g'(x)"));
        assertEquals(new Expression("x^2"), rows.expression("x^2"));
        assertNotEquals(new Expression("x^2"), rows.expression("a+x^2"));
        assertEquals(mask("fgh"), rows.functionMask());
        // b is all that is left without a value.
        assertEquals(mask("b"), rows.parameterMask("y=g(x)"));
        assertEquals(0, rows.parameterMask("y=f(x)"));
    }

    @Test
    public void circlesEnd() {
        ProjectDefinitions rows = of("f(x)=g(x)", "g(x)=f(x)+c", "a=a+1");
        assertEquals(new Expression("f(x)", "f(x)=g(x)", "g(x)=f(x)+c"), rows.expression("f(x)"));
        assertEquals(mask("c"), rows.parameterMask("f(x)"));
        assertEquals(new Expression("a", "a=a+1"), rows.expression("a"));
    }

    @Test
    public void slidersAreForLettersOnly() {
        ProjectDefinitions none = ProjectDefinitions.NONE;
        assertEquals(mask("a"), none.parameterMask("sum(n,1,10,a*n)"));
        assertEquals(mask("n"), none.parameterMask("sum(k,1,n,k)"));
        assertEquals(mask("ab"), none.parameterMask("{x<a: 1, b}"));
        // There is no function to differentiate. A slider would not help.
        assertEquals(0, none.parameterMask("y=f'(x)"));
        // The argument of a function is not free inside it.
        assertEquals(mask("v"), none.parameterMask("s(u)=v*u"));
    }

    @Test
    public void furtherRowsAndTheLastAnswer() {
        ProjectDefinitions rows = of("a=2");
        assertEquals(new Expression("a+b", "a=2", "b=3"),
                rows.with(Collections.singletonList("b=3")).expression("a+b"));
        ProjectDefinitions calculator = rows.withAnswer("1/3").withAnswer("sqrt(2)");
        assertEquals(new Expression("ans+a", "ans=sqrt(2)", "a=2"), calculator.expression("ans+a"));
        // The answer is not one of the letters.
        assertEquals(0, calculator.parameterMask("ans"));
        assertEquals(0, calculator.functionMask());
    }
}
