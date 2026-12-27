package com.ccs.omnimath;

import androidx.annotation.NonNull;

import java.util.ArrayList;
import java.util.List;
import java.util.function.DoublePredicate;
import java.util.function.DoubleUnaryOperator;

/**
 * Finds the notable points of explicit curves: extrema, zeros and intersections.
 *
 * <p>The samples the graph is drawn from show where a point must lie; the functions themselves
 * are then used to locate it exactly and to reject jumps and poles that only look like one.</p>
 */
final class GraphAnalysis {

    static final int MAXIMUM = 1;
    static final int MINIMUM = 1 << 1;
    static final int ZERO = 1 << 2;
    static final int INTERSECTION = 1 << 3;

    /** More points of one kind than this on one curve would only cover it. */
    private static final int MAX_POINTS_PER_KIND = 48;
    private static final int MAX_POINTS = 160;
    /** Equal neighbouring samples up to this fraction of the view are one flat top, not a step. */
    private static final double MAX_PLATEAU = 0.02;
    /** Points closer than this fraction of the view share a marker. */
    private static final double MARKER_DISTANCE = 0.012;
    private static final double GOLDEN = (Math.sqrt(5.0) - 1.0) / 2.0;

    private GraphAnalysis() {}

    static final class Curve {
        /** Interleaved x and y; a non-finite pair separates branches. */
        final float[] points;
        final DoubleUnaryOperator function;

        Curve(@NonNull float[] points, @NonNull DoubleUnaryOperator function) {
            this.points = points;
            this.function = function;
        }
    }

    static final class Point {
        final double x;
        final double y;
        /** One or more of the kinds above, for example a minimum that is also a zero. */
        final int kinds;

        Point(double x, double y, int kinds) {
            this.x = x;
            this.y = y;
            this.kinds = kinds;
        }
    }

    private static final class Samples {
        final double[] x;
        final double[] y;
        /** Values this close to each other, relative to their size, count as equal. */
        final double resolution;

        Samples(double[] x, double[] y, double resolution) {
            this.x = x;
            this.y = y;
            this.resolution = resolution;
        }
    }

    @NonNull
    static List<Point> analyze(
            @NonNull List<Curve> curves, double xMin, double xMax, double yMin, double yMax) {
        Collector points = new Collector(xMin, xMax, yMin, yMax);
        List<Samples> sampled = new ArrayList<>(curves.size());
        for (Curve curve : curves) {
            Samples samples = samplesOf(curve);
            sampled.add(samples);
            points.addAll(extrema(samples, curve.function, xMax - xMin), curve.function);
            points.addAll(crossings(samples, curve.function, xMax - xMin, ZERO), curve.function);
        }
        for (int first = 0; first < curves.size(); ++first) {
            for (int second = first + 1; second < curves.size(); ++second) {
                DoubleUnaryOperator f = curves.get(first).function;
                DoubleUnaryOperator g = curves.get(second).function;
                points.addAll(intersections(sampled.get(first), sampled.get(second), f, g,
                        xMax - xMin), f);
            }
        }
        return points.result;
    }

    private static Samples samplesOf(Curve curve) {
        int count = curve.points.length / 2;
        double[] x = new double[count];
        double[] y = new double[count];
        double low = Double.POSITIVE_INFINITY;
        double high = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < count; ++i) {
            x[i] = curve.points[2 * i];
            y[i] = curve.points[2 * i + 1];
            if (!Double.isFinite(x[i]) || !Double.isFinite(y[i])) {
                x[i] = y[i] = Double.NaN;
                continue;
            }
            low = Math.min(low, y[i]);
            high = Math.max(high, y[i]);
        }
        // Zoomed in on cos(x) near 0, single precision turns the curve into a few flat steps.
        if (high > low && high - low < 1.0e-4 * Math.max(Math.abs(low), Math.abs(high))) {
            for (int i = 0; i < count; ++i) {
                if (!Double.isNaN(x[i])) y[i] = curve.function.applyAsDouble(x[i]);
            }
            return new Samples(x, y, 4.0 * Math.ulp(1.0));
        }
        return new Samples(x, y, 4.0 * Math.ulp(1.0f));
    }

    /** Places where the samples turn around, possibly after a few equal ones. */
    private static List<Point> extrema(Samples samples, DoubleUnaryOperator f, double span) {
        List<Point> found = new ArrayList<>();
        double[] x = samples.x;
        double[] y = samples.y;
        int direction = 0;
        int turn = -1;  // The first of the equal samples the curve currently rests on.
        for (int i = 0; i < x.length; ++i) {
            if (Double.isNaN(y[i])) {
                direction = 0;
                turn = -1;
                continue;
            }
            if (turn < 0) {
                turn = i;
                continue;
            }
            int step = Double.compare(y[i], y[i - 1]);
            // compare() tells 0.0 and -0.0 apart, which are the same height.
            if (step == 0 || y[i] == y[i - 1]) continue;
            step = Integer.signum(step);
            if (direction != 0 && step != direction && x[i - 1] - x[turn] <= span * MAX_PLATEAU) {
                if (found.size() == MAX_POINTS_PER_KIND) return new ArrayList<>();
                double extremum = refineExtremum(f, x[turn - 1], x[i], direction);
                if (!Double.isNaN(extremum)) {
                    found.add(new Point(extremum, f.applyAsDouble(extremum),
                            direction > 0 ? MAXIMUM : MINIMUM));
                }
            }
            direction = step;
            turn = i;
        }
        return found;
    }

    /** Golden-section search; {@code direction} is 1 for a maximum and -1 for a minimum. */
    private static double refineExtremum(
            DoubleUnaryOperator f, double from, double to, int direction) {
        double low = from;
        double high = to;
        double a = high - (high - low) * GOLDEN;
        double b = low + (high - low) * GOLDEN;
        double fa = direction * f.applyAsDouble(a);
        double fb = direction * f.applyAsDouble(b);
        for (int i = 0; i < 60 && a < b; ++i) {
            if (Double.isNaN(fa) || Double.isNaN(fb)) return Double.NaN;
            if (fa >= fb) {
                high = b;
                b = a;
                fb = fa;
                a = high - (high - low) * GOLDEN;
                fa = direction * f.applyAsDouble(a);
            } else {
                low = a;
                a = b;
                fa = fb;
                b = low + (high - low) * GOLDEN;
                fb = direction * f.applyAsDouble(b);
            }
        }
        double middle = low + (high - low) * 0.5;
        double best = direction * f.applyAsDouble(middle);
        double x = simplify(middle, to - from,
                candidate -> direction * f.applyAsDouble(candidate) >= best);

        // At a real extremum the curve arrives at its value; at a jump it does not.
        double value = f.applyAsDouble(x);
        double height = Math.max(Math.abs(value - f.applyAsDouble(from)),
                Math.abs(value - f.applyAsDouble(to)));
        double near = (to - from) * 1.0e-6;
        boolean continuous = Math.abs(f.applyAsDouble(x - near) - value) <= height * 0.02
                && Math.abs(f.applyAsDouble(x + near) - value) <= height * 0.02;
        return continuous ? x : Double.NaN;
    }

    /** Places where the samples change sign, possibly over a few that are exactly zero. */
    private static List<Point> crossings(
            Samples samples, DoubleUnaryOperator f, double span, int kind) {
        List<Point> found = new ArrayList<>();
        double[] x = samples.x;
        double[] y = samples.y;
        int last = -1;  // The last sample of this branch that is not zero.
        for (int i = 0; i < x.length; ++i) {
            if (Double.isNaN(y[i])) {
                last = -1;
                continue;
            }
            if (y[i] == 0.0) continue;
            if (last >= 0 && y[last] > 0.0 != y[i] > 0.0
                    && x[i] - x[last] <= span * MAX_PLATEAU + 2.0 * (x[i] - x[i - 1])) {
                if (found.size() == MAX_POINTS_PER_KIND) return new ArrayList<>();
                double root = refineRoot(f, x[last], x[i]);
                if (!Double.isNaN(root)) found.add(new Point(root, f.applyAsDouble(root), kind));
            }
            last = i;
        }
        return found;
    }

    private static double refineRoot(DoubleUnaryOperator f, double from, double to) {
        double low = from;
        double high = to;
        double fLow = f.applyAsDouble(low);
        double fHigh = f.applyAsDouble(high);
        double size = Math.max(Math.abs(fLow), Math.abs(fHigh));
        // The samples are rounded, so the exact values may both lie on one side.
        if (Double.isNaN(size) || (fLow > 0.0 == fHigh > 0.0 && fLow != 0.0 && fHigh != 0.0)) {
            return Double.NaN;
        }
        for (int i = 0; i < 100; ++i) {
            double middle = low + (high - low) * 0.5;
            if (middle <= low || middle >= high || fLow == 0.0 || fHigh == 0.0) break;
            double value = f.applyAsDouble(middle);
            if (Double.isNaN(value)) return Double.NaN;
            if (value > 0.0 == fLow > 0.0 && value != 0.0) {
                low = middle;
                fLow = value;
            } else {
                high = middle;
                fHigh = value;
            }
        }
        boolean lower = Math.abs(fLow) <= Math.abs(fHigh);
        double root = lower ? low : high;
        double error = Math.abs(lower ? fLow : fHigh);
        // A pole or a jump changes sign without passing through zero.
        if (error > size * 1.0e-3) return Double.NaN;
        return simplify(root, to - from,
                candidate -> Math.abs(f.applyAsDouble(candidate)) <= error);
    }

    private static List<Point> intersections(
            Samples first, Samples second, DoubleUnaryOperator f, DoubleUnaryOperator g,
            double span) {
        double resolution = Math.max(first.resolution, second.resolution);
        int capacity = Math.min(first.x.length, second.x.length);
        double[] x = new double[capacity];
        double[] y = new double[capacity];
        int count = 0;
        int equal = 0;
        for (int a = 0, b = 0; a < first.x.length && b < second.x.length; ) {
            double ax = first.x[a];
            double bx = second.x[b];
            boolean branchEnds = Double.isNaN(ax) || Double.isNaN(bx);
            if (branchEnds) {
                if (Double.isNaN(ax)) ++a;
                if (Double.isNaN(bx)) ++b;
                if (count > 0 && count < capacity && !Double.isNaN(x[count - 1])) {
                    x[count] = y[count] = Double.NaN;
                    ++count;
                }
                continue;
            }
            double tolerance = Math.max(1.0e-9, Math.max(Math.abs(ax), Math.abs(bx)) * 5.0e-7);
            if (ax < bx - tolerance) {
                ++a;
                continue;
            }
            if (bx < ax - tolerance) {
                ++b;
                continue;
            }
            if (count == capacity) break;
            double difference = first.y[a] - second.y[b];
            double size = Math.max(Math.abs(first.y[a]), Math.abs(second.y[b]));
            if (Math.abs(difference) <= size * resolution) {
                difference = 0.0;
                ++equal;
            }
            x[count] = ax;
            y[count] = difference;
            ++count;
            ++a;
            ++b;
        }
        // Two spellings of the same function meet everywhere, which is nothing to mark.
        if (equal * 2 > count) return new ArrayList<>();
        Samples difference = new Samples(java.util.Arrays.copyOf(x, count),
                java.util.Arrays.copyOf(y, count), resolution);
        DoubleUnaryOperator distance = value -> f.applyAsDouble(value) - g.applyAsDouble(value);
        List<Point> found = crossings(difference, distance, span, INTERSECTION);
        for (Point touch : extrema(difference, distance, span)) {
            double size = Math.abs(f.applyAsDouble(touch.x));
            if (Math.abs(touch.y) <= 1.0e-12 * Math.max(1.0, size)) {
                found.add(new Point(touch.x, touch.y, INTERSECTION));
            }
        }
        return found;
    }

    /**
     * Prefers the shortest decimal number that is as good a solution, so that the minimum of
     * x^2 is at 0 rather than at 3.1e-9.
     */
    private static double simplify(double x, double tolerance, DoublePredicate asGood) {
        double step = Math.pow(10.0, Math.ceil(Math.log10(tolerance)) + 1.0);
        for (int i = 0; i < 14; ++i, step /= 10.0) {
            double candidate = Math.rint(x / step) * step;
            if (Math.abs(candidate - x) <= tolerance * 0.5 && asGood.test(candidate)) {
                return candidate == 0.0 ? 0.0 : candidate;
            }
        }
        return x;
    }

    private static final class Collector {
        final List<Point> result = new ArrayList<>();
        private final double xMin;
        private final double xMax;
        private final double yMin;
        private final double yMax;

        Collector(double xMin, double xMax, double yMin, double yMax) {
            this.xMin = xMin;
            this.xMax = xMax;
            this.yMin = yMin;
            this.yMax = yMax;
        }

        /** Points of a difference carry its value; the height to show is that of the curve. */
        void addAll(List<Point> candidates, DoubleUnaryOperator curve) {
            for (Point candidate : candidates) {
                double y = curve.applyAsDouble(candidate.x);
                int kinds = candidate.kinds;
                if (Math.abs(y) < (yMax - yMin) * 1.0e-12 || (kinds & ZERO) != 0) {
                    y = 0.0;
                    if ((kinds & INTERSECTION) == 0) kinds |= ZERO;
                }
                add(new Point(candidate.x, y, kinds));
            }
        }

        private void add(Point candidate) {
            if (!Double.isFinite(candidate.x) || !Double.isFinite(candidate.y)
                    || candidate.x < xMin || candidate.x > xMax
                    || candidate.y < yMin || candidate.y > yMax) return;
            for (int i = 0; i < result.size(); ++i) {
                Point existing = result.get(i);
                double dx = Math.abs(existing.x - candidate.x) / (xMax - xMin);
                double dy = Math.abs(existing.y - candidate.y) / (yMax - yMin);
                if (dx >= MARKER_DISTANCE || dy >= MARKER_DISTANCE) continue;
                if (dx < 1.0e-6 && dy < 1.0e-6) {
                    result.set(i, new Point(
                            existing.x, existing.y, existing.kinds | candidate.kinds));
                }
                return;
            }
            if (result.size() < MAX_POINTS) result.add(candidate);
        }
    }
}
