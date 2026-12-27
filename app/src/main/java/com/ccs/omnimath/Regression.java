package com.ccs.omnimath;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Arrays;

/** Curves that come closest to given points, by the method of least squares. */
final class Regression {

    static final int LINEAR = 0;
    static final int QUADRATIC = 1;
    static final int EXPONENTIAL = 2;

    /** Rounded coefficients may move the curve by this fraction of the height of the data. */
    private static final double ROUNDING = 2.0e-4;
    private static final double GOLDEN = (Math.sqrt(5.0) - 1.0) / 2.0;

    /** The curve in the notation of the app, for example {@code y=2x+1}. */
    final String expression;
    /** How much of the variation of y the curve explains, or NaN if y does not vary. */
    final double determination;

    private Regression(String expression, double determination) {
        this.expression = expression;
        this.determination = determination;
    }

    private interface Curve {
        double at(double x);
    }

    /**
     * Fits a curve to interleaved x and y. Returns null if the points do not determine one: there
     * have to be enough different x, and all y must have one sign for an exponential function.
     */
    @Nullable
    static Regression fit(int kind, @NonNull double[] points) {
        Data data = new Data(points);
        if (data.distinct < (kind == QUADRATIC ? 3 : 2)) return null;
        return kind == EXPONENTIAL ? exponential(data) : polynomial(data, kind == LINEAR ? 1 : 2);
    }

    /** The points, with x measured from a round number near the middle. */
    private static final class Data {
        final double[] x;
        final double[] y;
        final int count;
        /** The number of different x. */
        final int distinct;
        /** Half the width of the data, the unit of the calculations. */
        final double unit;
        /** The middle of the data. */
        final double middle;
        /** Where the formula is best measured from: 0 unless the data are far away from it. */
        final double origin;
        final double height;

        Data(double[] points) {
            count = points.length / 2;
            x = new double[count];
            y = new double[count];
            for (int i = 0; i < count; ++i) {
                x[i] = points[2 * i];
                y[i] = points[2 * i + 1];
            }
            double[] sorted = x.clone();
            Arrays.sort(sorted);
            int different = count == 0 ? 0 : 1;
            for (int i = 1; i < count; ++i) {
                if (sorted[i] != sorted[i - 1]) ++different;
            }
            distinct = different;
            double low = count == 0 ? 0.0 : sorted[0];
            double high = count == 0 ? 0.0 : sorted[count - 1];
            unit = high > low ? (high - low) / 2.0 : 1.0;
            middle = low + (high - low) / 2.0;
            double step = Math.pow(10.0, Math.floor(Math.log10(2.0 * unit)));
            origin = Math.abs(middle) > 10.0 * unit ? Math.rint(middle / step) * step : 0.0;
            double top = Double.NEGATIVE_INFINITY;
            double bottom = Double.POSITIVE_INFINITY;
            for (double value : y) {
                top = Math.max(top, value);
                bottom = Math.min(bottom, value);
            }
            height = top > bottom ? top - bottom : Math.max(1.0e-300, Math.abs(top));
        }

        double determination(Curve curve) {
            double mean = 0.0;
            for (double value : y) mean += value / count;
            double total = 0.0;
            double rest = 0.0;
            for (int i = 0; i < count; ++i) {
                total += (y[i] - mean) * (y[i] - mean);
                double error = y[i] - curve.at(x[i]);
                rest += error * error;
            }
            return total > 0.0 ? 1.0 - rest / total : Double.NaN;
        }

        /** Whether two curves can be told apart where the data are. */
        boolean looksEqual(Curve first, Curve second) {
            for (int i = 0; i <= 64; ++i) {
                double position = middle + unit * (i / 32.0 - 1.0);
                double difference = first.at(position) - second.at(position);
                if (!(Math.abs(difference) <= height * ROUNDING)) return false;
            }
            return true;
        }
    }

    @Nullable
    private static Regression polynomial(Data data, int degree) {
        int size = degree + 1;
        // The normal equations are well-conditioned because u stays between -1 and 1.
        double[][] matrix = new double[size][size + 1];
        for (int i = 0; i < data.count; ++i) {
            double u = (data.x[i] - data.middle) / data.unit;
            double[] powers = {1.0, u, u * u};
            for (int row = 0; row < size; ++row) {
                for (int column = 0; column < size; ++column) {
                    matrix[row][column] += powers[row] * powers[column];
                }
                matrix[row][size] += powers[row] * data.y[i];
            }
        }
        double[] scaled = solve(matrix);
        if (scaled == null) return null;
        Curve curve = x -> {
            double u = (x - data.middle) / data.unit;
            return scaled[0] + u * (scaled[1] + (degree == 2 ? u * scaled[2] : 0.0));
        };
        // Expand in powers of x - origin.
        double shift = (data.origin - data.middle) / data.unit;
        double square = degree == 2 ? scaled[2] : 0.0;
        double[] exact = {
                scaled[0] + shift * (scaled[1] + shift * square),
                (scaled[1] + 2.0 * shift * square) / data.unit,
                square / (data.unit * data.unit)};
        double[] sizes = {1.0, data.unit, data.unit * data.unit};
        for (int i = 0; i < 3; ++i) {
            // What rounding errors leave of a term that is not there.
            if (Math.abs(exact[i]) * sizes[i] < data.height * 1.0e-12) exact[i] = 0.0;
        }
        for (int digits = 4; ; ++digits) {
            double[] rounded = rounded(exact, digits);
            Curve candidate = x -> {
                double u = x - data.origin;
                return rounded[0] + u * (rounded[1] + u * rounded[2]);
            };
            if (digits < 17 && !data.looksEqual(curve, candidate)) continue;
            String variable = variable(data.origin);
            StringBuilder text = new StringBuilder();
            appendTerm(text, rounded[2], variable + "^2", digits);
            appendTerm(text, rounded[1], variable, digits);
            appendTerm(text, rounded[0], "", digits);
            return new Regression("y=" + (text.length() == 0 ? "0" : text),
                    data.determination(curve));
        }
    }

    @Nullable
    private static Regression exponential(Data data) {
        double sign = 0.0;
        int used = 0;
        for (double value : data.y) {
            if (value == 0.0) continue;
            if (sign != 0.0 && Math.signum(value) != sign) return null;
            sign = Math.signum(value);
            ++used;
        }
        if (used < 2) return null;
        // A line through the logarithms. The weights make up for how they distort the errors.
        double weights = 0.0;
        double meanU = 0.0;
        double meanLog = 0.0;
        for (int i = 0; i < data.count; ++i) {
            if (data.y[i] == 0.0) continue;
            double weight = square(data.y[i] / data.height);
            weights += weight;
            meanU += weight * u(data, i);
            meanLog += weight * Math.log(Math.abs(data.y[i]));
        }
        meanU /= weights;
        meanLog /= weights;
        double covariance = 0.0;
        double variance = 0.0;
        for (int i = 0; i < data.count; ++i) {
            if (data.y[i] == 0.0) continue;
            double weight = square(data.y[i] / data.height);
            covariance += weight * (u(data, i) - meanU) * (Math.log(Math.abs(data.y[i])) - meanLog);
            variance += weight * square(u(data, i) - meanU);
        }
        if (!(variance > 0.0) || !Double.isFinite(covariance / variance)) return null;
        // For points that hardly look exponential, growth and decay may both be the best among
        // similar curves. A look at all of them tells where to search.
        double start = covariance / variance;
        double smallest = errorAt(data, start);
        for (int i = -24; i <= 24; ++i) {
            double candidate = 0.04 * i * Math.abs(i);
            double error = errorAt(data, candidate);
            if (error < smallest) {
                smallest = error;
                start = candidate;
            }
        }
        double rate = minimize(data, start);
        double factor = bestFactor(data, rate);
        if (!Double.isFinite(factor) || factor == 0.0) return null;

        Curve curve = x -> factor * Math.exp(rate * (x - data.middle) / data.unit);
        double[] exact = {factor * Math.exp(rate * (data.origin - data.middle) / data.unit),
                rate / data.unit};
        if (!Double.isFinite(exact[0]) || exact[0] == 0.0) return null;
        for (int digits = 4; ; ++digits) {
            double[] rounded = rounded(exact, digits);
            Curve candidate = x -> rounded[0] * Math.exp(rounded[1] * (x - data.origin));
            if (digits < 17 && !data.looksEqual(curve, candidate)) continue;
            StringBuilder exponent = new StringBuilder();
            appendTerm(exponent, rounded[1], variable(data.origin), digits);
            String text = exponent.length() == 0 ? "y=" + number(rounded[0], digits)
                    : "y=" + number(rounded[0], digits) + "*e^(" + exponent + ")";
            return new Regression(text, data.determination(curve));
        }
    }

    private static double square(double value) {
        return value * value;
    }

    private static double u(Data data, int index) {
        return (data.x[index] - data.middle) / data.unit;
    }

    /** The factor a for which a·exp(rate·u) comes closest to the points. */
    private static double bestFactor(Data data, double rate) {
        double products = 0.0;
        double squares = 0.0;
        for (int i = 0; i < data.count; ++i) {
            // Measured from the largest value, so that nothing overflows.
            double value = Math.exp(rate * u(data, i) - Math.abs(rate));
            products += data.y[i] * value;
            squares += value * value;
        }
        return products / squares * Math.exp(-Math.abs(rate));
    }

    private static double errorAt(Data data, double rate) {
        double factor = bestFactor(data, rate);
        double error = 0.0;
        for (int i = 0; i < data.count; ++i) {
            error += square((data.y[i] - factor * Math.exp(rate * u(data, i))) / data.height);
        }
        return Double.isNaN(error) ? Double.POSITIVE_INFINITY : error;
    }

    /** Follows the error downhill from a first guess and then narrows the minimum down. */
    private static double minimize(Data data, double start) {
        double step = 0.05 * Math.max(1.0, Math.abs(start));
        double middle = start;
        double low = start - step;
        double high = start + step;
        for (int i = 0; i < 60; ++i) {
            double best = errorAt(data, middle);
            if (errorAt(data, low) < best) {
                high = middle;
                middle = low;
                step *= 1.6;
                low -= step;
            } else if (errorAt(data, high) < best) {
                low = middle;
                middle = high;
                step *= 1.6;
                high += step;
            } else {
                break;
            }
        }
        for (int i = 0; i < 90; ++i) {
            double a = high - (high - low) * GOLDEN;
            double b = low + (high - low) * GOLDEN;
            if (errorAt(data, a) <= errorAt(data, b)) high = b;
            else low = a;
        }
        return low + (high - low) / 2.0;
    }

    /** Solves a small system by elimination; the last column is the right-hand side. */
    @Nullable
    private static double[] solve(double[][] matrix) {
        int size = matrix.length;
        for (int column = 0; column < size; ++column) {
            int pivot = column;
            for (int row = column + 1; row < size; ++row) {
                if (Math.abs(matrix[row][column]) > Math.abs(matrix[pivot][column])) pivot = row;
            }
            double[] swapped = matrix[column];
            matrix[column] = matrix[pivot];
            matrix[pivot] = swapped;
            if (Math.abs(matrix[column][column]) < 1.0e-12) return null;
            for (int row = 0; row < size; ++row) {
                if (row == column) continue;
                double factor = matrix[row][column] / matrix[column][column];
                for (int i = column; i <= size; ++i) matrix[row][i] -= factor * matrix[column][i];
            }
        }
        double[] solution = new double[size];
        for (int i = 0; i < size; ++i) {
            solution[i] = matrix[i][size] / matrix[i][i];
            if (!Double.isFinite(solution[i])) return null;
        }
        return solution;
    }

    // ---------------------------------------------------------------------------------------
    // Writing the formula

    private static double[] rounded(double[] values, int digits) {
        double[] result = new double[3];
        for (int i = 0; i < values.length; ++i) {
            result[i] = Double.parseDouble(ExpressionText.formatNumber(values[i], digits));
        }
        return result;
    }

    private static String number(double value, int digits) {
        return ExpressionText.formatNumber(value, digits);
    }

    private static String variable(double origin) {
        if (origin == 0.0) return "x";
        return "(x" + (origin > 0.0 ? "-" : "+") + number(Math.abs(origin), 15) + ")";
    }

    /** Appends a coefficient and what it is multiplied by, unless it is zero. */
    private static void appendTerm(StringBuilder text, double value, String factor, int digits) {
        if (value == 0.0) return;
        if (value < 0.0) text.append('-');
        else if (text.length() > 0) text.append('+');
        String size = number(Math.abs(value), digits);
        if (factor.isEmpty()) text.append(size);
        else if (size.equals("1")) text.append(factor);
        else text.append(size).append(size.indexOf('E') >= 0 ? "*" : "").append(factor);
    }
}
