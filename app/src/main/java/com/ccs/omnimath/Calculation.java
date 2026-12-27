package com.ccs.omnimath;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/** An expression and the number it comes to. */
final class Calculation {

    /** A longer exact result says less than its decimal value. */
    private static final int MAX_EXACT_CHARS = 40;
    private static final int MAX_DECIMAL_DENOMINATOR = 1000;

    final String expression;
    /** The result with fractions and roots, or null if there is no such form. */
    @Nullable final String exact;
    final double value;

    Calculation(@NonNull String expression, @Nullable String exact, double value) {
        this.expression = expression;
        this.exact = exact;
        this.value = value;
    }

    /**
     * Calculates an expression.
     *
     * @param parameters the values of the letters, {@code a} first
     * @param known which letters have a value, {@code a} in bit 0
     * @throws UserException if the result is not a number
     * @throws ExpressionException if the expression is not valid
     */
    @NonNull
    static Calculation of(
            @NonNull Expression expression, @NonNull double[] parameters, int known,
            boolean degrees) {
        // Same compiler as the graphs, so every function that plots also calculates.
        try (MathEngine.CompiledExpression compiled = expression.compile()) {
            if (compiled.getKind() != MathEngine.KIND_EXPLICIT) {
                throw new UserException(R.string.calculator_expression_error);
            }
            String variable = ExpressionText.firstFreeVariable(
                    compiled.getCoordinateMask(), compiled.getVariableMask() & ~known);
            if (variable != null) {
                throw new UserException(R.string.calculator_variable_error, variable);
            }
            double value = compiled.calculate(parameters, degrees);
            if (!Double.isFinite(value)) {
                throw new UserException(R.string.calculator_undefined_error);
            }
            return new Calculation(expression.source,
                    compiled.calculateExactly(parameters, degrees), value);
        }
    }

    /** The result as a number. */
    @NonNull
    String decimal() {
        return ExpressionText.formatResult(value);
    }

    /** The value for further calculations, with all the precision there is. */
    @NonNull
    String answer() {
        return exact != null ? exact : Double.toString(value);
    }

    /** The typeset formula, whether or not its multiplication signs have been typed. */
    private static String looksOf(String source) {
        return MathFormula.toLatex(source).replace("\\cdot ", "");
    }

    /** The exact result if it is worth showing next to the decimal one, else null. */
    @Nullable
    String exactToShow() {
        if (exact == null || exact.length() > MAX_EXACT_CHARS || exact.equals(decimal())) {
            return null;
        }
        // 0.123457 is clearer than 123457/1000000.
        Fraction fraction = Fraction.parse(exact);
        if (fraction != null && fraction.denominator.bitLength() < Long.SIZE) {
            long denominator = fraction.denominator.longValue();
            if (denominator > MAX_DECIMAL_DENOMINATOR && isTerminating(denominator)) return null;
        }
        // 1/3 = 1/3 says nothing.
        return looksOf(exact).equals(looksOf(expression)) ? null : exact;
    }

    /** Whether a fraction with this denominator has finitely many decimals. */
    private static boolean isTerminating(long denominator) {
        while (denominator % 2 == 0) denominator /= 2;
        while (denominator % 5 == 0) denominator /= 5;
        return denominator == 1;
    }
}
