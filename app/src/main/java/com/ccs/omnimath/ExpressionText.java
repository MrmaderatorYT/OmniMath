package com.ccs.omnimath;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Text operations on expressions and numbers that need neither views nor the native engine. */
final class ExpressionText {

    /** Such as y=f''(x), whose derivative needs only one more prime. */
    private static final Pattern DERIVATIVE = Pattern.compile(
            "(?:[yY]\\s*=\\s*)?([a-zA-Z])\\s*('+)\\s*\\(\\s*[xX]\\s*\\)");
    /** Names for functions, the usual ones first. */
    private static final String FUNCTION_LETTERS = "fghpquvwsjklmnabcdio";

    private ExpressionText() {}

    /** Appends the closing brackets a keypad user has not typed yet, e.g. {@code sin(30}. */
    @NonNull
    static String closeOpenParentheses(@NonNull String expression) {
        StringBuilder missing = new StringBuilder();
        for (int i = 0; i < expression.length(); i++) {
            char c = expression.charAt(i);
            if (c == '(') missing.append(')');
            else if (c == '{') missing.append('}');
            else if (missing.length() > 0 && c == missing.charAt(missing.length() - 1)) {
                missing.setLength(missing.length() - 1);
            }
        }
        return expression + missing.reverse();
    }

    /**
     * The position of the first = &lt; &gt; &le; or &ge; from a position on, or -1. The
     * comparisons inside {...} belong to a restriction or a piecewise function, not to the row.
     */
    static int findRelation(@NonNull String expression, int from) {
        int depth = 0;
        for (int i = 0; i < expression.length(); ++i) {
            char c = expression.charAt(i);
            if (c == '{') ++depth;
            else if (c == '}') --depth;
            else if (i >= from && depth == 0 && "=<>\u2264\u2265".indexOf(c) >= 0) return i;
        }
        return -1;
    }

    /**
     * Where restrictions such as {@code {-2<x<3}} at the end of an expression begin, or its
     * length. {@code {x<0: -x, x^2}} is a value, not a restriction.
     */
    static int restrictionStart(@NonNull String expression) {
        int end = expression.length();
        while (true) {
            int last = end - 1;
            while (last >= 0 && MathFormula.isSpace(expression.charAt(last))) --last;
            if (last < 0 || expression.charAt(last) != '}') return end;
            int depth = 0;
            int start = -1;
            for (int i = last; i >= 0 && start < 0; --i) {
                char c = expression.charAt(i);
                if (c == '}') ++depth;
                else if (c == ':' && depth == 1) return end;
                else if (c == '{' && --depth == 0) start = i;
            }
            if (start < 0) return end;
            end = start;
        }
    }

    /**
     * Names the first variable that keeps an expression from being a plain number, or returns
     * {@code null}. Masks are those of {@link MathEngine.CompiledExpression}.
     */
    @Nullable
    static String firstFreeVariable(int coordinateMask, int parameterMask) {
        if ((coordinateMask & MathEngine.COORDINATE_X) != 0) return "x";
        if ((coordinateMask & MathEngine.COORDINATE_Y) != 0) return "y";
        if ((coordinateMask & MathEngine.COORDINATE_T) != 0) return "t";
        if (parameterMask == 0) return null;
        return String.valueOf((char) ('a' + Integer.numberOfTrailingZeros(parameterMask)));
    }

    /**
     * Formats a finite result with at most 12 significant digits. The text stays valid input
     * for the expression compiler, so a result can be used in the next calculation.
     */
    @NonNull
    static String formatResult(double value) {
        return formatNumber(value, 12);
    }

    /** Formats a finite number without trailing zeros. */
    @NonNull
    static String formatNumber(double value, int significantDigits) {
        if (value == 0.0) return "0";
        BigDecimal rounded = new BigDecimal(value)
                .round(new MathContext(significantDigits, RoundingMode.HALF_EVEN))
                .stripTrailingZeros();
        double magnitude = Math.abs(value);
        return magnitude >= 1.0e-6 && magnitude < 1.0e15
                ? rounded.toPlainString() : rounded.toString();
    }

    /** Whether the expression describes a surface: {@code z=…}. */
    static boolean isSurface(@NonNull String source) {
        int equals = source.indexOf('=');
        return equals >= 0 && source.substring(0, equals).trim().equalsIgnoreCase("z");
    }

    /** Rewrites an explicit function so that its graph is scaled along x and moved along y. */
    @NonNull
    static String transform(@NonNull String source, double xScale, double yOffset) {
        String expression = source.trim();
        int restriction = restrictionStart(expression);
        String suffix = expression.substring(restriction).trim();
        if (!suffix.isEmpty()) suffix = " " + suffix;
        expression = expression.substring(0, restriction).trim();
        String prefix = "";
        char variable = 'x';
        int relation = findRelation(expression, 0);
        ProjectDefinitions.Definition definition = ProjectDefinitions.read(expression);
        if (definition != null || relation >= 0) {
            String left = expression.substring(0, relation).trim();
            String right = expression.substring(relation + 1).trim();
            boolean reversed = definition == null && right.equalsIgnoreCase("y");
            prefix = (reversed ? "y" : left) + "=";
            expression = reversed ? left : right;
            if (definition != null && definition.isFunction()) variable = definition.argument;
        }

        if (Math.abs(xScale - 1.0) > 5.0e-4) {
            expression = MathFormula.replaceVariable(
                    expression, variable, formatDragged(xScale) + "*" + variable);
        }
        if (Math.abs(yOffset) > 5.0e-4) {
            expression += (yOffset >= 0.0 ? "+" : "-") + formatDragged(Math.abs(yOffset));
        }
        return prefix + expression + suffix;
    }

    /**
     * How to show the derivative of an explicit function. Returns the text its row needs, since
     * only a function with a name can have a prime, and the row to add. Returns null if every
     * letter is taken.
     */
    @Nullable
    static String[] derivativeRows(@NonNull String source, @NonNull List<String> rows) {
        String text = source.trim();
        ProjectDefinitions.Definition definition = ProjectDefinitions.read(text);
        if (definition != null && definition.isFunction()) {
            return new String[]{source, "y=" + definition.name + "'(x)"};
        }
        Matcher derivative = DERIVATIVE.matcher(text);
        if (derivative.matches()) {
            return new String[]{source,
                    "y=" + derivative.group(1) + derivative.group(2) + "'(x)"};
        }

        int restriction = restrictionStart(text);
        String body = text.substring(0, restriction).trim();
        int relation = findRelation(body, 0);
        if (relation >= 0) {
            String left = body.substring(0, relation).trim();
            String right = body.substring(relation + 1).trim();
            body = right.equalsIgnoreCase("y") ? left : right;
        }
        String end = text.substring(restriction).trim();
        for (char letter : FUNCTION_LETTERS.toCharArray()) {
            boolean used = false;
            for (String row : rows) used |= MathFormula.usesLetter(row, letter);
            if (used) continue;
            return new String[]{letter + "(x)=" + body + (end.isEmpty() ? "" : " " + end),
                    "y=" + letter + "'(x)"};
        }
        return null;
    }

    /** Three decimals are as precise as a finger. */
    private static String formatDragged(double value) {
        BigDecimal rounded = new BigDecimal(value).setScale(3, RoundingMode.HALF_UP);
        return rounded.signum() == 0 ? "0" : rounded.stripTrailingZeros().toPlainString();
    }
}
