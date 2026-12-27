package com.ccs.omnimath;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.math.BigInteger;
import java.util.Random;

public class LinearAlgebraTest {

    /** A matrix from text such as {@code "1 2/3; 4 5"}. */
    private static Fraction[][] matrix(String text) {
        String[] rows = text.split(";");
        Fraction[][] matrix = new Fraction[rows.length][];
        for (int i = 0; i < rows.length; ++i) {
            String[] cells = rows[i].trim().split(" +");
            matrix[i] = new Fraction[cells.length];
            for (int j = 0; j < cells.length; ++j) matrix[i][j] = Fraction.parse(cells[j]);
        }
        return matrix;
    }

    private static Fraction[][] matrix(double[][] values) {
        Fraction[][] matrix = new Fraction[values.length][values[0].length];
        for (int i = 0; i < values.length; ++i) {
            for (int j = 0; j < values[i].length; ++j) matrix[i][j] = Fraction.of(values[i][j]);
        }
        return matrix;
    }

    /** All unknowns as text, or null if there is no solution. */
    private static String[] solve(Fraction[][] equations, boolean exact) {
        LinearAlgebra.Solution solution = LinearAlgebra.solve(equations, exact);
        if (solution == null) return null;
        String[] text = new String[solution.unknowns.length];
        for (int i = 0; i < text.length; ++i) {
            text[i] = solution.unknowns[i] == null ? "any"
                    : LinearAlgebra.sum(solution.unknowns[i], "xyzuvw", exact);
        }
        return text;
    }

    @Test
    public void fractionsStayInLowestTerms() {
        assertEquals("1/2", Fraction.parse("3/6").toString());
        assertEquals("-7", Fraction.parse("-14/2").toString());
        assertEquals("5/6", Fraction.parse("1/2").plus(Fraction.parse("1/3")).toString());
        assertEquals("-3/2", Fraction.parse("1/2").dividedBy(Fraction.parse("-1/3")).toString());
        assertEquals("0", Fraction.parse("0/5").toString());
        assertEquals("1/4", Fraction.of(0.25).toString());
        assertEquals("-3", Fraction.of(-3.0).toString());
        assertEquals("0", Fraction.of(-0.0).toString());
        for (String text : new String[]{null, "", "1.5", "1/0", "1/00", "sqrt(2)", "1/-2", "--1"}) {
            assertNull(text, Fraction.parse(text));
        }
        for (double value : new double[]{0.1, 1.0e-300, Double.MIN_VALUE, Double.MAX_VALUE, Math.PI}) {
            assertEquals(value, Fraction.of(value).doubleValue(), 0.0);
        }
    }

    @Test
    public void textbookExamples() {
        assertEquals("-2", LinearAlgebra.determinant(matrix("1 2; 3 4"), true).toString());
        assertEquals("0", LinearAlgebra.determinant(matrix("1 2 3; 4 5 6; 7 8 9"), true).toString());
        assertEquals("1/2160",
                LinearAlgebra.determinant(matrix("1 1/2 1/3; 1/2 1/3 1/4; 1/3 1/4 1/5"), true).toString());
        Fraction[][] inverse = LinearAlgebra.inverse(matrix("1 2; 3 4"), true);
        assertArrayEquals(matrix("-2 1; 3/2 -1/2"), inverse);
        assertNull(LinearAlgebra.inverse(matrix("1 2; 2 4"), true));

        assertArrayEquals(new String[]{"8/5", "3/5"}, solve(matrix("2 3 5; 1 -1 1"), true));
        // No solution, a line of solutions, a plane of them.
        assertNull(solve(matrix("1 1 1; 1 1 2"), true));
        assertNull(solve(matrix("0 0 1; 1 1 2"), true));
        assertArrayEquals(new String[]{"1-2z", "3+z/2", "any"}, solve(matrix("1 0 2 1; 0 2 -1 6"), true));
        assertArrayEquals(new String[]{"1-y-3z/2", "any", "any"}, solve(matrix("2 2 3 2; 4 4 6 4"), true));
        assertArrayEquals(new String[]{"any", "any"}, solve(matrix("0 0 0"), true));
        assertArrayEquals(new String[]{"-y", "any"}, solve(matrix("1 1 0"), true));
        // More equations than unknowns.
        assertArrayEquals(new String[]{"2", "1"}, solve(matrix("1 1 3; 1 -1 1; 2 1 5"), true));
        assertNull(solve(matrix("1 1 3; 1 -1 1; 2 1 6"), true));
    }

    @Test
    public void numbersThatAreNotFractions() {
        double root = Math.sqrt(2.0);
        // Singular, although the rounded numbers are not quite.
        assertEquals(0, LinearAlgebra.determinant(
                matrix(new double[][]{{root, 2}, {1, root}}), false).signum());
        assertNull(LinearAlgebra.inverse(matrix(new double[][]{{root, 2}, {1, root}}), false));
        assertArrayEquals(new String[]{"1-1.414213562y", "any"},
                solve(matrix(new double[][]{{1, root, 1}, {root, 2, root}}), false));
        assertNull(solve(matrix(new double[][]{{1, root, 1}, {root, 2, 1}}), false));
        // Small numbers are not zero just because others are large.
        assertArrayEquals(new String[]{"100000000000000", "2"},
                solve(matrix(new double[][]{{1e-14, root, 1 + 2 * root}, {1e-14, 5, 11}}), false));
        // A turn by 30 degrees. The inverse is the turn back.
        double sine = 0.5;
        double cosine = Math.sqrt(3.0) / 2.0;
        Fraction[][] inverse = LinearAlgebra.inverse(
                matrix(new double[][]{{cosine, -sine}, {sine, cosine}}), false);
        assertEquals("0.8660254038", LinearAlgebra.text(inverse[0][0], false));
        assertEquals("0.5", LinearAlgebra.text(inverse[0][1], false));
        assertEquals("-0.5", LinearAlgebra.text(inverse[1][0], false));
        // Tiny leftovers of a zero disappear.
        inverse = LinearAlgebra.inverse(matrix(new double[][]{
                {root / 2, -root / 2, 0.1}, {root / 2, root / 2, 0.3}, {0, 0, 1}}), false);
        assertEquals("0", LinearAlgebra.text(inverse[2][0], false));
        assertEquals("1", LinearAlgebra.text(inverse[2][2], false));
    }

    @Test
    public void longNumbersAreRounded() {
        Fraction big = Fraction.of(new BigInteger("123456789012345678901"), BigInteger.ONE);
        assertEquals("1.23456789E+20", LinearAlgebra.text(big, true));
        assertEquals("-1/3", LinearAlgebra.text(Fraction.parse("-1/3"), true));
        assertEquals("-0.3333333333", LinearAlgebra.text(Fraction.parse("-1/3"), false));
        assertEquals("1+2E+30*x", LinearAlgebra.sum(new Fraction[]{
                Fraction.of(BigInteger.TEN.pow(30).shiftLeft(1), BigInteger.ONE), Fraction.ONE}, "x", true));
    }

    private static Fraction[][] multiply(Fraction[][] left, Fraction[][] right) {
        Fraction[][] product = new Fraction[left.length][right[0].length];
        for (int i = 0; i < left.length; ++i) {
            for (int j = 0; j < right[0].length; ++j) {
                product[i][j] = Fraction.ZERO;
                for (int k = 0; k < right.length; ++k) {
                    product[i][j] = product[i][j].plus(left[i][k].times(right[k][j]));
                }
            }
        }
        return product;
    }

    private static Fraction expand(Fraction[][] matrix) {
        if (matrix.length == 1) return matrix[0][0];
        Fraction sum = Fraction.ZERO;
        for (int column = 0; column < matrix.length; ++column) {
            Fraction[][] minor = new Fraction[matrix.length - 1][matrix.length - 1];
            for (int i = 1; i < matrix.length; ++i) {
                for (int j = 0, to = 0; j < matrix.length; ++j) {
                    if (j != column) minor[i - 1][to++] = matrix[i][j];
                }
            }
            Fraction term = matrix[0][column].times(expand(minor));
            sum = column % 2 == 0 ? sum.plus(term) : sum.minus(term);
        }
        return sum;
    }

    /** Checks random matrices against the definitions, with exact and with rounded numbers. */
    @Test
    public void resultsSatisfyTheirDefinitions() {
        Random random = new Random(11);
        int singular = 0;
        int inconsistent = 0;
        int several = 0;
        for (int round = 0; round < 3000; ++round) {
            boolean exact = round % 2 == 0;
            int height = 1 + random.nextInt(5);
            int width = 1 + random.nextInt(5);
            Fraction[][] matrix = random(random, height, width, exact);
            if (height == width) {
                Fraction expected = expand(matrix);
                Fraction determinant = LinearAlgebra.determinant(matrix, exact);
                Fraction[][] inverse = LinearAlgebra.inverse(matrix, exact);
                assertEquals(determinant.signum() == 0, inverse == null);
                if (exact) assertEquals(expected, determinant);
                else assertEquals(expected.doubleValue(), determinant.doubleValue(), 1.0e-9);
                if (inverse == null) ++singular;
                else assertIdentity(multiply(matrix, inverse), exact);
            }

            Fraction[][] right = random(random, height, 1, exact);
            if (random.nextBoolean()) right = multiply(matrix, random(random, width, 1, exact));
            Fraction[][] equations = new Fraction[height][width + 1];
            for (int i = 0; i < height; ++i) {
                System.arraycopy(matrix[i], 0, equations[i], 0, width);
                equations[i][width] = right[i][0];
            }
            LinearAlgebra.Solution solution = LinearAlgebra.solve(equations, exact);
            if (solution == null) {
                ++inconsistent;
                continue;
            }
            if (!solution.isUnique()) ++several;
            // Any choice of the free unknowns has to satisfy every equation.
            Fraction[][] x = random(random, width, 1, true);
            for (int i = 0; i < width; ++i) {
                if (solution.unknowns[i] == null) continue;
                Fraction sum = solution.unknowns[i][width];
                for (int j = 0; j < width; ++j) {
                    if (solution.unknowns[j] != null) {
                        assertEquals(0, solution.unknowns[i][j].signum());
                    } else {
                        sum = sum.plus(solution.unknowns[i][j].times(x[j][0]));
                    }
                }
                x[i][0] = sum;
            }
            Fraction[][] product = multiply(matrix, x);
            for (int i = 0; i < height; ++i) {
                if (exact) assertEquals(right[i][0], product[i][0]);
                else assertEquals(right[i][0].doubleValue(), product[i][0].doubleValue(), 1.0e-7);
            }
        }
        assertTrue(singular > 50 && inconsistent > 50 && several > 50);
    }

    private static void assertIdentity(Fraction[][] matrix, boolean exact) {
        for (int i = 0; i < matrix.length; ++i) {
            for (int j = 0; j < matrix.length; ++j) {
                Fraction expected = i == j ? Fraction.ONE : Fraction.ZERO;
                if (exact) assertEquals(expected, matrix[i][j]);
                else assertEquals(expected.doubleValue(), matrix[i][j].doubleValue(), 1.0e-7);
            }
        }
    }

    /** Small numbers, so that singular matrices are not rare. */
    private static Fraction[][] random(Random random, int height, int width, boolean exact) {
        Fraction[][] matrix = new Fraction[height][width];
        double unit = exact ? 1.0 : Math.sqrt(2.0);
        for (int i = 0; i < height; ++i) {
            for (int j = 0; j < width; ++j) {
                matrix[i][j] = Fraction.of(unit * (random.nextInt(5) - 2));
            }
            if (i > 0 && random.nextInt(4) == 0) {
                for (int j = 0; j < width; ++j) matrix[i][j] = matrix[i - 1][j].plus(matrix[0][j]);
            }
        }
        return matrix;
    }

    @Test
    public void solutionsKnowWhetherTheyAreUnique() {
        LinearAlgebra.Solution one = LinearAlgebra.solve(matrix("2 4"), true);
        assertNotNull(one);
        assertTrue(one.isUnique());
        LinearAlgebra.Solution many = LinearAlgebra.solve(matrix("1 1 4"), true);
        assertNotNull(many);
        assertFalse(many.isUnique());
    }
}
