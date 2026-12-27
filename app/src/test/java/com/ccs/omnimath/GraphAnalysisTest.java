package com.ccs.omnimath;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.DoubleUnaryOperator;

public class GraphAnalysisTest {

    /** Samples a function the way the graph does: evenly and in single precision. */
    private static GraphAnalysis.Curve curve(
            DoubleUnaryOperator f, double from, double to, int samples) {
        float[] points = new float[samples * 2];
        for (int i = 0; i < samples; ++i) {
            double x = from + (to - from) * i / (samples - 1);
            points[2 * i] = (float) x;
            points[2 * i + 1] = (float) f.applyAsDouble(x);
        }
        return new GraphAnalysis.Curve(points, f);
    }

    private static List<GraphAnalysis.Point> analyze(
            double from, double to, double yMin, double yMax, DoubleUnaryOperator... functions) {
        List<GraphAnalysis.Curve> curves = new ArrayList<>();
        for (DoubleUnaryOperator f : functions) curves.add(curve(f, from, to, 1_620));
        return GraphAnalysis.analyze(curves, from, to, yMin, yMax);
    }

    private static List<GraphAnalysis.Point> of(List<GraphAnalysis.Point> points, int kind) {
        List<GraphAnalysis.Point> matching = new ArrayList<>();
        for (GraphAnalysis.Point point : points) {
            if ((point.kinds & kind) != 0) matching.add(point);
        }
        matching.sort((a, b) -> Double.compare(a.x, b.x));
        return matching;
    }

    private static void assertPoint(double x, double y, GraphAnalysis.Point point) {
        assertEquals(x, point.x, 1.0e-6);
        assertEquals(y, point.y, 1.0e-9);
    }

    @Test
    public void vertexBetweenTwoEqualSamplesIsFound() {
        // An even number of samples over a symmetric view: none of them is at x = 0.
        List<GraphAnalysis.Point> points = analyze(-11.6, 11.6, -20, 20, x -> x * x);
        assertEquals(1, points.size());
        assertEquals(0.0, points.get(0).x, 0.0);
        assertEquals(0.0, points.get(0).y, 0.0);
        assertEquals(GraphAnalysis.MINIMUM | GraphAnalysis.ZERO, points.get(0).kinds);

        assertEquals(1, of(analyze(-10, 10, -20, 20, Math::abs), GraphAnalysis.MINIMUM).size());
        // The view does not have to be symmetric, nor the sample count even.
        assertPoint(2, -1, of(analyze(-7.3, 11, -20, 20, x -> (x - 2) * (x - 2) - 1),
                GraphAnalysis.MINIMUM).get(0));
        assertPoint(0, 1, GraphAnalysis.analyze(Arrays.asList(
                curve(x -> x * x * x * x + 1, -10, 10, 1_001)), -10, 10, -20, 20).get(0));
    }

    @Test
    public void piecesOfAFunctionMeetOrJump() {
        // y={x<0: -x, x>=0: x^2}
        List<GraphAnalysis.Point> points =
                analyze(-10, 10, -10, 10, x -> x < 0 ? -x : x * x);
        assertEquals(1, points.size());
        assertPoint(0, 0, points.get(0));
        assertEquals(GraphAnalysis.MINIMUM | GraphAnalysis.ZERO, points.get(0).kinds);

        // y={x<1: x-3, x>=1: 4-x} jumps over the axis at 1. Its only zero is that of the end.
        points = analyze(-10, 10, -10, 10, x -> x < 1 ? x - 3 : 4 - x);
        assertEquals(1, points.size());
        assertPoint(4, 0, points.get(0));
        assertEquals(GraphAnalysis.ZERO, points.get(0).kinds);

        // The parts of y={x<-2: x+4, x>2: 4-x} are far from each other.
        points = analyze(-10, 10, -10, 10, x -> x < -2 ? x + 4 : x > 2 ? 4 - x : Double.NaN);
        assertEquals(2, points.size());
        assertPoint(-4, 0, of(points, GraphAnalysis.ZERO).get(0));
        assertPoint(4, 0, of(points, GraphAnalysis.ZERO).get(1));
    }

    @Test
    public void waveHasAllExtremaAndZeros() {
        List<GraphAnalysis.Point> points = analyze(-10, 10, -10, 10, Math::cos);
        List<GraphAnalysis.Point> maxima = of(points, GraphAnalysis.MAXIMUM);
        List<GraphAnalysis.Point> minima = of(points, GraphAnalysis.MINIMUM);
        List<GraphAnalysis.Point> zeros = of(points, GraphAnalysis.ZERO);
        assertEquals(3, maxima.size());
        assertEquals(4, minima.size());
        assertEquals(6, zeros.size());
        assertPoint(0, 1, maxima.get(1));
        assertPoint(2 * Math.PI, 1, maxima.get(2));
        assertPoint(-Math.PI, -1, minima.get(1));
        for (int i = 0; i < 6; ++i) assertPoint((i - 2.5) * Math.PI, 0, zeros.get(i));
    }

    @Test
    public void zerosAreExact() {
        List<GraphAnalysis.Point> zeros = of(
                analyze(-10, 10, -10, 10, x -> x * x - 4), GraphAnalysis.ZERO);
        assertEquals(2, zeros.size());
        assertEquals(-2.0, zeros.get(0).x, 0.0);
        assertEquals(2.0, zeros.get(1).x, 0.0);
        assertPoint(0, 0, of(analyze(-10, 10, -10, 10, Math::cbrt), GraphAnalysis.ZERO).get(0));
    }

    @Test
    public void polesAndJumpsAreNotPoints() {
        assertTrue(analyze(-10, 10, -10, 10, x -> 1 / x).isEmpty());
        List<GraphAnalysis.Point> tangent = analyze(-10, 10, -10, 10, Math::tan);
        assertEquals(7, tangent.size());
        assertEquals(7, of(tangent, GraphAnalysis.ZERO).size());
        assertTrue(analyze(-10.03, 10, -10, 10, x -> Math.floor(x) + 0.5).isEmpty());
        assertTrue(of(analyze(-10.03, 10, -10, 10, x -> x - Math.floor(x)),
                GraphAnalysis.MAXIMUM).isEmpty());
        // Flat stretches are not extrema and a constant has no single zero.
        assertTrue(analyze(-10, 10, -10, 10, x -> Math.rint(Math.sin(x)) + 2).isEmpty());
        assertTrue(analyze(-10, 10, -10, 10, x -> 0).isEmpty());
        assertTrue(analyze(-10, 10, -10, 10, x -> Math.max(0, x)).isEmpty());
        assertTrue(analyze(-10, 10, -10, 10, x -> x < 0 ? Double.NaN : Math.sqrt(x) + 1)
                .isEmpty());
    }

    @Test
    public void extremaSurviveDeepZoom() {
        List<GraphAnalysis.Point> points = analyze(-5e-4, 5e-4, 0.9995, 1.0005, Math::cos);
        assertEquals(1, points.size());
        assertEquals(0.0, points.get(0).x, 1.0e-7);
        assertEquals(GraphAnalysis.MAXIMUM, points.get(0).kinds);
    }

    @Test
    public void intersectionsIncludeTangency() {
        List<GraphAnalysis.Point> crossing = of(analyze(-10, 10, -10, 10,
                x -> x * x, x -> x + 2), GraphAnalysis.INTERSECTION);
        assertEquals(2, crossing.size());
        assertPoint(-1, 1, crossing.get(0));
        assertPoint(2, 4, crossing.get(1));
        List<GraphAnalysis.Point> touching = of(analyze(-10, 10, -10, 10,
                x -> x * x, x -> 2 * x - 1), GraphAnalysis.INTERSECTION);
        assertEquals(1, touching.size());
        assertPoint(1, 1, touching.get(0));
        // One marker can stand for several facts.
        assertEquals(GraphAnalysis.MINIMUM | GraphAnalysis.ZERO | GraphAnalysis.INTERSECTION,
                analyze(-10, 10, -10, 10, x -> x * x, x -> x).get(0).kinds);
    }

    @Test
    public void equalFunctionsDoNotIntersect() {
        assertTrue(of(analyze(-10, 10, -10, 10,
                x -> Math.sin(2 * x), x -> 2 * Math.sin(x) * Math.cos(x)),
                GraphAnalysis.INTERSECTION).isEmpty());
        assertTrue(of(analyze(-10, 10, -10, 10, x -> x, x -> Math.sqrt(x * x)),
                GraphAnalysis.INTERSECTION).isEmpty());
        assertTrue(of(analyze(-10, 10, -10, 10, x -> x, x -> x + 1),
                GraphAnalysis.INTERSECTION).isEmpty());
    }

    @Test
    public void crowdedCurvesStayClean() {
        assertTrue(analyze(-10, 10, -10, 10, x -> Math.sin(40 * x)).isEmpty());
    }
}
