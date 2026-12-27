package com.ccs.omnimath;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Random;

/** Points from text and files, and the curves fitted to them. */
public class DataTest {

    private static void assertPoints(String text, double... expected) {
        assertArrayEquals(text, expected, DataTable.typedPoints(text), 0.0);
    }

    @Test
    public void pointsAreReadInEveryUsualNotation() {
        assertPoints("1 2\n3 4", 1, 2, 3, 4);
        assertPoints("1,2\n3,4", 1, 2, 3, 4);
        assertPoints("1, 2\r\n\r\n3, -4.5\r\n", 1, 2, 3, -4.5);
        assertPoints("1,5 2,5\n-3 4", 1.5, 2.5, -3, 4);
        assertPoints("1,5 2,5", 1.5, 2.5);
        assertPoints("1,5 2,5\n3,5  4,25", 1.5, 2.5, 3.5, 4.25);
        assertPoints("1,5; 2,5\n3;4", 1.5, 2.5, 3, 4);
        assertPoints("1,5\t2\n1e3\t.5", 1.5, 2, 1000, 0.5);
        assertPoints("  1   2  ", 1, 2);
        assertPoints("\u22121 2", -1, 2);
        assertPoints("x y\n1 2", 1, 2);
        assertPoints("");
        assertPoints("\n \n");
    }

    @Test
    public void wrongLinesAreNamed() {
        for (String text : new String[]{"1 2\n3", "1 2\n3 4 5", "1 2\n3 four", "1 2\n3 NaN"}) {
            UserException error = assertThrows(text, UserException.class,
                    () -> DataTable.typedPoints(text));
            assertEquals(R.string.error_data_line, error.getMessageId());
            assertEquals(2, error.getArguments()[0]);
        }
        assertThrows(UserException.class, () -> DataTable.typedPoints("x y"));
        StringBuilder many = new StringBuilder();
        for (int i = 0; i <= DataTable.MAX_POINTS; ++i) many.append(i).append(" 1\n");
        assertEquals(R.string.error_data_points, assertThrows(UserException.class,
                () -> DataTable.typedPoints(many.toString())).getMessageId());
    }

    @Test
    public void textAndPointsAgree() {
        double[] points = {1, -2.5, 1.0e-9, 1.0e20, 0.1, 1.0 / 3.0};
        assertArrayEquals(points, DataTable.typedPoints(DataTable.toText(points)), 0.0);
        assertEquals("1  2\n3  4.5", DataTable.toText(new double[]{1, 2, 3, 4.5}));
        assertEquals("", DataTable.toText(new double[0]));
    }

    @Test
    public void filesMayHaveTitlesQuotesAndGaps() {
        // What the app exports itself.
        DataTable own = DataTable.read("X,\"y=sin(x)\",\"1/x, \"\"odd\"\"\"\n\"-1.0\",\"0.5\",\"2\"\n"
                + "\"0\",\"0\",\"\u2014\"\n");
        assertArrayEquals(new String[]{"X", "y=sin(x)", "1/x, \"odd\""}, own.titles);
        assertEquals(3, own.columns);
        assertArrayEquals(new double[]{-1, 0.5, 0, 0}, own.points(0, 1), 0.0);
        assertArrayEquals(new double[]{-1, 2}, own.points(0, 2), 0.0);

        DataTable spreadsheet = DataTable.read("\ufeffРік;Місто;Значення\r\n2020;Київ;1,5\r\n2021;Львів;2\r\n");
        assertArrayEquals(new String[]{"Рік", "Місто", "Значення"}, spreadsheet.titles);
        assertTrue(spreadsheet.hasNumbers(0));
        assertEquals(false, spreadsheet.hasNumbers(1));
        assertArrayEquals(new double[]{2020, 1.5, 2021, 2}, spreadsheet.points(0, 2), 0.0);

        DataTable plain = DataTable.read("1,2\n3,4\n5\n");
        assertNull(plain.titles);
        assertArrayEquals(new double[]{1, 2, 3, 4}, plain.points(0, 1), 0.0);
        assertEquals(0, DataTable.read("").columns);

        StringBuilder text = new StringBuilder("x;y\n");
        for (int i = 0; i < 5000; ++i) text.append(i).append(",5;").append(i).append(",25\n");
        DataTable large = DataTable.read(text.toString());
        assertEquals(5000, large.rows.size());
        assertArrayEquals(new double[]{4999.5, 4999.25}, large.rows.get(4999), 0.0);
    }

    private static double[] sample(java.util.function.DoubleUnaryOperator function, double... xs) {
        double[] points = new double[2 * xs.length];
        for (int i = 0; i < xs.length; ++i) {
            points[2 * i] = xs[i];
            points[2 * i + 1] = function.applyAsDouble(xs[i]);
        }
        return points;
    }

    private static void assertFit(String expected, int kind, double[] points) {
        Regression fit = Regression.fit(kind, points);
        assertNotNull(expected, fit);
        assertEquals(expected, fit.expression);
        if (!Double.isNaN(fit.determination)) assertEquals(1.0, fit.determination, 1.0e-9);
    }

    @Test
    public void emptyCellsKeepTheOthersInTheirColumns() {
        for (String separator : new String[]{"\t", ";", ","}) {
            DataTable table = DataTable.read("a|b|c\n1|2|3\n|5|6\n7||9\n".replace("|", separator));
            assertEquals(3, table.columns);
            assertArrayEquals(new double[]{2, 3, 5, 6}, table.points(1, 2), 0.0);
            assertArrayEquals(new double[]{1, 2}, table.points(0, 1), 0.0);
            assertArrayEquals(new double[]{1, 3, 7, 9}, table.points(0, 2), 0.0);
        }
        // Commas belong to the numbers here, even if there is little to tell it by.
        assertArrayEquals(new double[]{-9.18, 99},
                DataTable.read("a;b;c;d;e\n-9,18;99;0,29;-6,98;-8,52").points(0, 1), 0.0);
        assertArrayEquals(new double[]{1.5, 2.5},
                DataTable.read("1,5 Kyiv 2,5").points(0, 2), 0.0);
        // Copied from a spreadsheet together with empty columns.
        assertArrayEquals(new double[]{1, 2, 3, 4},
                DataTable.typedPoints("\t1\t2\t\n\t3\t4\t\n"), 0.0);
    }

    @Test
    public void exactDataGiveBackTheirFunction() {
        assertFit("y=2x+1", Regression.LINEAR, sample(x -> 2 * x + 1, 0, 1, 2, 5));
        assertFit("y=-x", Regression.LINEAR, sample(x -> -x, -3, 1, 2));
        assertFit("y=5", Regression.LINEAR, sample(x -> 5, 1, 2, 3));
        assertFit("y=0", Regression.LINEAR, sample(x -> 0, 1, 2, 3));
        assertFit("y=x^2-3x+0.5", Regression.QUADRATIC, sample(x -> x * x - 3 * x + 0.5, -2, 0, 1, 4));
        assertFit("y=2x+1", Regression.QUADRATIC, sample(x -> 2 * x + 1, 0, 1, 2, 5));
        assertFit("y=3*e^(0.5x)", Regression.EXPONENTIAL, sample(x -> 3 * Math.exp(x / 2), 0, 1, 2, 4));
        assertFit("y=-2*e^(-x)", Regression.EXPONENTIAL, sample(x -> -2 * Math.exp(-x), -1, 0, 1, 2));
        // Far from zero the formula counts from a round number near the data.
        assertFit("y=0.25(x-2010)^2+3(x-2010)+7", Regression.QUADRATIC,
                sample(x -> 0.25 * (x - 2010) * (x - 2010) + 3 * (x - 2010) + 7,
                        2000, 2004, 2010, 2020));
        assertFit("y=100*e^(0.05(x-2010))", Regression.EXPONENTIAL,
                sample(x -> 100 * Math.exp(0.05 * (x - 2010)), 2000, 2005, 2010, 2020));
        assertFit("y=2.5E-9*x", Regression.LINEAR, sample(x -> 2.5e-9 * x, 1, 2, 3));
    }

    @Test
    public void someDataDetermineNoCurve() {
        assertNull(Regression.fit(Regression.LINEAR, new double[0]));
        assertNull(Regression.fit(Regression.LINEAR, new double[]{1, 2, 1, 3}));
        assertNull(Regression.fit(Regression.QUADRATIC, new double[]{1, 2, 2, 3, 2, 4}));
        assertNull(Regression.fit(Regression.EXPONENTIAL, new double[]{0, 1, 1, -1, 2, 3}));
        assertNull(Regression.fit(Regression.EXPONENTIAL, new double[]{0, 0, 1, 0, 2, 3}));
    }

    /** No small change of the coefficients comes closer to noisy data. */
    @Test
    public void fitsAreTheBestOnes() {
        Random random = new Random(5);
        for (int round = 0; round < 40; ++round) {
            double[] xs = new double[12];
            for (int i = 0; i < xs.length; ++i) xs[i] = i * 0.5 + random.nextDouble() * 0.3;
            double slope = random.nextDouble() * 2 - 1;
            double[] points = sample(x -> 4 * Math.exp(slope * x / 3)
                    * (1 + 0.2 * (random.nextDouble() - 0.5)), xs);
            Regression fit = Regression.fit(Regression.EXPONENTIAL, points);
            assertNotNull(fit);
            String[] parts = fit.expression.substring(2).split("\\*e\\^\\(|x\\)");
            double factor = Double.parseDouble(parts[0]);
            double rate = Double.parseDouble(parts[1]);
            double best = error(points, factor, rate);
            for (double change : new double[]{-0.02, 0.02}) {
                assertTrue(fit.expression, error(points, factor * (1 + change), rate) > best);
                assertTrue(fit.expression, error(points, factor, rate + change) > best);
            }
            assertTrue(fit.determination <= 1.0);
        }
        // Slow decay is the best among similar curves here, but fast decay comes much closer.
        Regression decay = Regression.fit(Regression.EXPONENTIAL,
                new double[]{0, 228, 50, 75, 400, 93});
        assertTrue(decay.expression, decay.determination > 0.35);
        // The textbook example: y = 0.6x + 2.2 for these five points, with R² = 0.6.
        Regression line = Regression.fit(Regression.LINEAR,
                new double[]{1, 2, 2, 4, 3, 5, 4, 4, 5, 5});
        assertEquals("y=0.6x+2.2", line.expression);
        assertEquals(0.6, line.determination, 1.0e-12);
    }

    private static double error(double[] points, double factor, double rate) {
        double sum = 0;
        for (int i = 0; i < points.length; i += 2) {
            double difference = points[i + 1] - factor * Math.exp(rate * points[i]);
            sum += difference * difference;
        }
        return sum;
    }
}
