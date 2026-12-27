package com.ccs.omnimath;

import androidx.annotation.NonNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Function values over a list of x, ready to be shown or exported. */
final class ValueTable {

    static final int MAX_ROWS = 500;

    /** One title per function column; the x column comes before them. */
    final List<String> headers;
    /** Formatted cells, starting with x. */
    final List<String[]> rows;

    private ValueTable(List<String> headers, List<String[]> rows) {
        this.headers = headers;
        this.rows = rows;
    }

    /** The x values to tabulate: the custom ones if there are any, else an even range. */
    @NonNull
    static double[] xValues(double from, double to, double step, @NonNull String custom) {
        if (!custom.trim().isEmpty()) {
            String[] tokens = custom.trim().split("[,;\\s]+");
            if (tokens.length > MAX_ROWS) {
                throw new UserException(R.string.error_table_rows, MAX_ROWS);
            }
            double[] values = new double[tokens.length];
            for (int i = 0; i < values.length; ++i) {
                try {
                    values[i] = Double.parseDouble(tokens[i]);
                } catch (NumberFormatException error) {
                    throw new UserException(R.string.error_table_values);
                }
                if (!Double.isFinite(values[i])) {
                    throw new UserException(R.string.error_table_values);
                }
            }
            return values;
        }
        if (!Double.isFinite(from) || !Double.isFinite(to) || !Double.isFinite(step)
                || from > to || step <= 0) {
            throw new UserException(R.string.error_table_range);
        }
        double rows = Math.floor((to - from) / step + 1e-9) + 1;
        if (rows > MAX_ROWS) throw new UserException(R.string.error_table_rows, MAX_ROWS);
        double[] values = new double[(int) rows];
        for (int i = 0; i < values.length; ++i) values[i] = from + i * step;
        return values;
    }

    /** Evaluates every expression that is a function of one variable; skips all others. */
    @NonNull
    static ValueTable build(
            @NonNull List<Expression> expressions, @NonNull double[] parameters, boolean useDegrees,
            @NonNull double[] xs) {
        List<MathEngine.CompiledExpression> opened = new ArrayList<>();
        List<MathEngine.CompiledExpression> columns = new ArrayList<>();
        List<Integer> components = new ArrayList<>();
        List<String> headers = new ArrayList<>();
        try {
            for (Expression source : expressions) {
                MathEngine.CompiledExpression expression;
                try {
                    expression = source.compile();
                } catch (RuntimeException ignored) {
                    // Live typing can temporarily produce an incomplete expression.
                    continue;
                }
                opened.add(expression);
                switch (expression.getKind()) {
                    case MathEngine.KIND_SURFACE:
                    case MathEngine.KIND_IMPLICIT:
                    case MathEngine.KIND_INEQUALITY_IMPLICIT:
                    case MathEngine.KIND_DEFINITION:
                        break;
                    case MathEngine.KIND_PARAMETRIC:
                        columns.add(expression);
                        components.add(0);
                        headers.add(source + " · x(t)");
                        columns.add(expression);
                        components.add(1);
                        headers.add(source + " · y(t)");
                        break;
                    default:
                        columns.add(expression);
                        components.add(0);
                        headers.add(source.source);
                        break;
                }
            }
            List<String[]> rows = new ArrayList<>(xs.length);
            for (double x : xs) {
                String[] row = new String[columns.size() + 1];
                row[0] = format(x);
                for (int column = 0; column < columns.size(); ++column) {
                    row[column + 1] = format(columns.get(column).evaluate(
                            x, 0.0, x, parameters, useDegrees, components.get(column)));
                }
                rows.add(row);
            }
            return new ValueTable(headers, rows);
        } finally {
            for (MathEngine.CompiledExpression expression : opened) expression.close();
        }
    }

    @NonNull
    String toCsv() {
        StringBuilder csv = new StringBuilder("X");
        for (String header : headers) csv.append(',').append(csvField(header));
        csv.append('\n');
        for (String[] row : rows) {
            for (int i = 0; i < row.length; ++i) {
                if (i > 0) csv.append(',');
                csv.append(csvField(row[i]));
            }
            csv.append('\n');
        }
        return csv.toString();
    }

    @NonNull
    static String csvField(@NonNull String value) {
        // Prevent spreadsheet formula execution when importing expression headers.
        if (!value.isEmpty() && "=+@".indexOf(value.charAt(0)) >= 0) value = "'" + value;
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    private static String format(double value) {
        if (!Double.isFinite(value)) return "—";
        if (Math.abs(value) < 1e-12) value = 0.0;
        return String.format(Locale.US, "%.8g", value);
    }
}
