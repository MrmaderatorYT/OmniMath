package com.ccs.omnimath;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Determinants, inverse matrices and systems of linear equations.
 *
 * <p>All calculations are done with fractions, so they add no errors of their own. If a matrix
 * holds a number that is not a fraction, such as {@code sqrt(2)}, the nearest floating-point
 * number stands in for it. The matrix is then not {@code exact}, and what is as small as the
 * errors of its numbers counts as zero.</p>
 */
final class LinearAlgebra {

    /** Relative size of what counts as zero if the numbers are not exact. */
    private static final double TOLERANCE = 1.0e-12;
    /** Longer numbers are shown rounded. */
    private static final int MAX_EXACT_CHARS = 18;
    private static final int DIGITS = 10;

    private LinearAlgebra() {}

    /** The solutions of a system of linear equations. */
    static final class Solution {
        /**
         * For each unknown the coefficients of all unknowns and a constant, which add up to it.
         * Null for an unknown that can have any value; only those have coefficients other than
         * zero.
         */
        final Fraction[][] unknowns;

        private Solution(Fraction[][] unknowns) {
            this.unknowns = unknowns;
        }

        boolean isUnique() {
            for (Fraction[] unknown : unknowns) {
                if (unknown == null) return false;
            }
            return true;
        }
    }

    /** What elimination leaves of a matrix. */
    private static final class Reduced {
        final Fraction[][] rows;
        /** The largest coefficient each row had at first. */
        final double[] rowSizes;
        /** The largest number each column had, measured in the sizes of the rows. */
        final double[] columnSizes;
        /** The column where each row has its leading 1. */
        final int[] pivots;
        int rank;
        /** Of the part that was eliminated, if it is square. */
        Fraction determinant = Fraction.ONE;

        Reduced(Fraction[][] rows, int columns) {
            this.rows = rows;
            rowSizes = new double[rows.length];
            columnSizes = new double[columns];
            pivots = new int[Math.min(rows.length, columns)];
            for (int row = 0; row < rows.length; ++row) {
                for (int i = 0; i < columns; ++i) {
                    rowSizes[row] = Math.max(rowSizes[row], sizeOf(rows[row][i]));
                }
                if (rowSizes[row] == 0.0) rowSizes[row] = 1.0;
                for (int i = 0; i < columns; ++i) {
                    columnSizes[i] = Math.max(
                            columnSizes[i], sizeOf(rows[row][i]) / rowSizes[row]);
                }
            }
        }
    }

    @NonNull
    static Fraction determinant(@NonNull Fraction[][] matrix, boolean exact) {
        Reduced reduced = reduce(matrix, matrix.length, exact);
        return reduced.rank < matrix.length ? Fraction.ZERO : reduced.determinant;
    }

    /** The inverse of a square matrix, or null if it has none. */
    @Nullable
    static Fraction[][] inverse(@NonNull Fraction[][] matrix, boolean exact) {
        int size = matrix.length;
        Fraction[][] extended = new Fraction[size][2 * size];
        for (int row = 0; row < size; ++row) {
            for (int column = 0; column < size; ++column) {
                extended[row][column] = matrix[row][column];
                extended[row][size + column] = row == column ? Fraction.ONE : Fraction.ZERO;
            }
        }
        Reduced reduced = reduce(extended, size, exact);
        if (reduced.rank < size) return null;
        Fraction[][] inverse = new Fraction[size][size];
        for (int row = 0; row < size; ++row) {
            System.arraycopy(reduced.rows[row], size, inverse[row], 0, size);
        }
        return inverse;
    }

    /**
     * Solves a system of equations. Each row holds the coefficients of the unknowns and then the
     * right-hand side. Returns null if there is no solution.
     */
    @Nullable
    static Solution solve(@NonNull Fraction[][] equations, boolean exact) {
        int count = equations[0].length - 1;
        double largest = 0.0;
        for (Fraction[] equation : equations) {
            double size = 0.0;
            for (int i = 0; i < count; ++i) size = Math.max(size, sizeOf(equation[i]));
            largest = Math.max(largest, sizeOf(equation[count]) / (size == 0.0 ? 1.0 : size));
        }
        Reduced reduced = reduce(equations, count, exact);
        // What is left of the other equations is 0 = something.
        for (int row = reduced.rank; row < equations.length; ++row) {
            Fraction rest = reduced.rows[row][count];
            if (exact ? rest.signum() != 0
                    : sizeOf(rest) / reduced.rowSizes[row] > TOLERANCE * largest) return null;
        }
        Fraction[][] unknowns = new Fraction[count][];
        for (int row = 0; row < reduced.rank; ++row) {
            Fraction[] sum = new Fraction[count + 1];
            for (int column = 0; column < count; ++column) {
                sum[column] = column == reduced.pivots[row]
                        ? Fraction.ZERO : reduced.rows[row][column].negated();
            }
            sum[count] = reduced.rows[row][count];
            unknowns[reduced.pivots[row]] = sum;
        }
        return new Solution(unknowns);
    }

    /**
     * Gauss–Jordan elimination: every row begins with a 1 that is alone in its column. This is
     * done for the first {@code columns} columns, the others go along.
     */
    private static Reduced reduce(Fraction[][] matrix, int columns, boolean exact) {
        Fraction[][] rows = new Fraction[matrix.length][];
        for (int row = 0; row < rows.length; ++row) rows[row] = matrix[row].clone();
        Reduced result = new Reduced(rows, columns);
        for (int column = 0; column < columns && result.rank < rows.length; ++column) {
            int pivot = -1;
            double pivotSize = exact ? 0.0 : TOLERANCE * result.columnSizes[column];
            for (int row = result.rank; row < rows.length; ++row) {
                if (rows[row][column].signum() == 0) continue;
                double size = sizeOf(rows[row][column]) / result.rowSizes[row];
                if (size > pivotSize || (exact && pivot < 0)) {
                    pivot = row;
                    pivotSize = size;
                }
            }
            if (pivot < 0) {
                for (int row = result.rank; row < rows.length; ++row) {
                    rows[row][column] = Fraction.ZERO;
                }
                continue;
            }
            eliminate(result, pivot, column);
        }
        if (!exact) removeNoise(result);
        return result;
    }

    private static void eliminate(Reduced result, int pivotRow, int column) {
        Fraction[][] rows = result.rows;
        int target = result.rank;
        if (pivotRow != target) {
            Fraction[] row = rows[pivotRow];
            rows[pivotRow] = rows[target];
            rows[target] = row;
            double size = result.rowSizes[pivotRow];
            result.rowSizes[pivotRow] = result.rowSizes[target];
            result.rowSizes[target] = size;
            result.determinant = result.determinant.negated();
        }
        Fraction pivot = rows[target][column];
        result.determinant = result.determinant.times(pivot);
        for (int i = 0; i < rows[target].length; ++i) {
            rows[target][i] = rows[target][i].dividedBy(pivot);
        }
        for (int row = 0; row < rows.length; ++row) {
            Fraction factor = rows[row][column];
            if (row == target || factor.signum() == 0) continue;
            for (int i = 0; i < rows[row].length; ++i) {
                rows[row][i] = rows[row][i].minus(factor.times(rows[target][i]));
            }
        }
        result.pivots[target] = column;
        ++result.rank;
    }

    private static double sizeOf(Fraction value) {
        return Math.abs(value.doubleValue());
    }

    /**
     * Turns what rounding errors have left of a zero into one. Such a number is tiny next to the
     * others of its column. Each of them belongs to an unknown, whose size makes them comparable.
     */
    private static void removeNoise(Reduced reduced) {
        for (int column = 0; column < reduced.rows[0].length; ++column) {
            double largest = column < reduced.columnSizes.length
                    ? reduced.columnSizes[column] : 0.0;
            for (int row = 0; row < reduced.rank; ++row) {
                largest = Math.max(largest, sizeOf(reduced.rows[row][column])
                        * reduced.columnSizes[reduced.pivots[row]]);
            }
            for (int row = 0; row < reduced.rank; ++row) {
                if (sizeOf(reduced.rows[row][column]) * reduced.columnSizes[reduced.pivots[row]]
                        <= TOLERANCE * largest) reduced.rows[row][column] = Fraction.ZERO;
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Results as text

    /** A number in the notation of the app: a fraction, or decimals if that says more. */
    @NonNull
    static String text(@NonNull Fraction value, boolean exact) {
        String text = value.toString();
        return exact && text.length() <= MAX_EXACT_CHARS ? text : decimal(value);
    }

    @NonNull
    static String decimal(@NonNull Fraction value) {
        return ExpressionText.formatNumber(value.doubleValue(), DIGITS);
    }

    /** One unknown of a {@link Solution}, for example {@code 2-3z/2}. */
    @NonNull
    static String sum(@NonNull Fraction[] terms, @NonNull String names, boolean exact) {
        int count = terms.length - 1;
        StringBuilder text = new StringBuilder();
        if (terms[count].signum() != 0) text.append(text(terms[count], exact));
        for (int i = 0; i < count; ++i) {
            if (terms[i].signum() == 0) continue;
            if (terms[i].signum() < 0) text.append('-');
            else if (text.length() > 0) text.append('+');
            String size = text(terms[i].signum() < 0 ? terms[i].negated() : terms[i], exact);
            int slash = size.indexOf('/');
            String factor = slash < 0 ? size : size.substring(0, slash);
            if (!factor.equals("1")) text.append(factor);
            // 2E9z would read as a single number.
            if (factor.indexOf('E') >= 0) text.append('*');
            text.append(names.charAt(i));
            if (slash >= 0) text.append(size, slash, size.length());
        }
        return text.length() == 0 ? "0" : text.toString();
    }
}
