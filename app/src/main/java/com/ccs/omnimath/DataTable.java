package com.ccs.omnimath;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Numbers in rows and columns, read from a CSV file or from text that was typed or pasted.
 *
 * <p>Cells are separated by semicolons, tabs, commas or spaces, whichever fits the text, and
 * numbers may have a decimal point or a decimal comma.</p>
 */
final class DataTable {

    static final int MAX_POINTS = 1000;
    private static final int MAX_COLUMNS = 100;
    /** A space stands for any run of spaces. */
    private static final char[] SEPARATORS = {';', '\t', ',', ' '};
    /** How many lines of a long file are looked at to find its separator. */
    private static final int SAMPLED_LINES = 200;
    // Java itself would also read "1d", "0x1p3" and "NaN".
    private static final Pattern NUMBER =
            Pattern.compile("[-+]?([0-9]+\\.?[0-9]*|\\.[0-9]+)([eE][-+]?[0-9]+)?");

    /** Null if the first line is data as well. */
    @Nullable final String[] titles;
    /** Cells that are not numbers are NaN. All rows are as long as the longest one. */
    final List<double[]> rows;
    final int columns;

    private DataTable(@Nullable String[] titles, List<double[]> rows, int columns) {
        this.titles = titles;
        this.rows = rows;
        this.columns = columns;
    }

    @NonNull
    static DataTable read(@NonNull String text) {
        List<String[]> lines = split(text);
        String[] titles = null;
        if (!lines.isEmpty() && countNumbers(lines.get(0)) == 0) titles = lines.remove(0);
        int columns = 0;
        for (String[] line : lines) columns = Math.max(columns, line.length);
        columns = Math.min(columns, MAX_COLUMNS);
        List<double[]> rows = new ArrayList<>(lines.size());
        for (String[] line : lines) {
            double[] row = new double[columns];
            for (int i = 0; i < columns; ++i) {
                row[i] = i < line.length ? number(line[i]) : Double.NaN;
            }
            rows.add(row);
        }
        return new DataTable(titles, rows, columns);
    }

    /** The points of two columns as x and y in turn. Rows without both numbers are left out. */
    @NonNull
    double[] points(int xColumn, int yColumn) {
        double[] points = new double[2 * rows.size()];
        int count = 0;
        for (double[] row : rows) {
            if (Double.isNaN(row[xColumn]) || Double.isNaN(row[yColumn])) continue;
            points[count++] = row[xColumn];
            points[count++] = row[yColumn];
        }
        if (count > 2 * MAX_POINTS) throw new UserException(R.string.error_data_points, MAX_POINTS);
        return java.util.Arrays.copyOf(points, count);
    }

    /** Whether at least one cell of a column is a number. */
    boolean hasNumbers(int column) {
        for (double[] row : rows) {
            if (!Double.isNaN(row[column])) return true;
        }
        return false;
    }

    /**
     * Reads points that were typed: x and y on each line.
     *
     * @throws UserException if a line is anything else, naming the line
     */
    @NonNull
    static double[] typedPoints(@NonNull String text) {
        String[] lines = text.split("\r\n|\r|\n", -1);
        char separator = separatorOf(lines);
        double[] points = new double[2 * lines.length];
        int count = 0;
        boolean first = true;
        for (int i = 0; i < lines.length; ++i) {
            String[] cells = cells(lines[i].trim(), separator);
            if (cells.length == 0) continue;
            boolean title = first && countNumbers(cells) == 0;
            first = false;
            if (title && lines.length > 1) continue;
            if (cells.length != 2 || countNumbers(cells) != 2) {
                throw new UserException(R.string.error_data_line, i + 1);
            }
            points[count++] = number(cells[0]);
            points[count++] = number(cells[1]);
        }
        if (count > 2 * MAX_POINTS) throw new UserException(R.string.error_data_points, MAX_POINTS);
        return java.util.Arrays.copyOf(points, count);
    }

    /** Text that {@link #typedPoints} reads back as the same points. */
    @NonNull
    static String toText(@NonNull double[] points) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i + 1 < points.length; i += 2) {
            if (i > 0) text.append('\n');
            text.append(shortest(points[i])).append("  ").append(shortest(points[i + 1]));
        }
        return text.toString();
    }

    private static String shortest(double value) {
        String text = Double.toString(value);
        return text.endsWith(".0") ? text.substring(0, text.length() - 2) : text;
    }

    private static List<String[]> split(String text) {
        if (text.startsWith("\ufeff")) text = text.substring(1);
        String[] lines = text.split("\r\n|\r|\n", -1);
        char separator = separatorOf(lines);
        List<String[]> result = new ArrayList<>();
        for (String line : lines) {
            String[] cells = cells(line, separator);
            if (cells.length > 0) result.add(cells);
        }
        return result;
    }

    /**
     * The separator that finds two numbers or more on the most lines. A semicolon or a tab between
     * numbers cannot mean anything else, but a comma may belong to the numbers: "1,5 2,5" has two
     * for a comma and for a space, and only the space leaves nothing over.
     */
    private static char separatorOf(String[] lines) {
        char best = SEPARATORS[0];
        int bestCount = -1;
        int bestRest = 0;
        int step = Math.max(1, lines.length / SAMPLED_LINES);
        for (char separator : SEPARATORS) {
            if (separator == ',' && bestCount > 0) break;
            int count = 0;
            int rest = 0;
            for (int i = 0; i < lines.length; i += step) {
                int numbers = 0;
                int others = 0;
                for (String cell : cells(lines[i], separator)) {
                    if (!Double.isNaN(number(cell))) ++numbers;
                    else if (!cell.isEmpty()) others += cell.length() + 1;
                }
                if (numbers < 2) continue;
                ++count;
                rest += others;
            }
            if (count > bestCount || (count == bestCount && rest < bestRest)) {
                best = separator;
                bestCount = count;
                bestRest = rest;
            }
        }
        return best;
    }

    /** The cells of a line without their quotes; none if the line is blank. */
    private static String[] cells(String line, char separator) {
        if (line.trim().isEmpty()) return new String[0];
        // A tab at the beginning means that the first cell is empty.
        if (separator == ' ') line = line.trim();
        List<String> cells = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); ++i) {
            char c = line.charAt(i);
            if (c == '"') {
                if (quoted && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    cell.append(c);
                    ++i;
                } else {
                    quoted = !quoted;
                }
            } else if (!quoted && (separator == ' ' ? MathFormula.isSpace(c) : c == separator)) {
                boolean repeatedSpace = separator == ' ' && cell.length() == 0;
                if (!repeatedSpace) cells.add(cell.toString().trim());
                cell.setLength(0);
            } else {
                cell.append(c);
            }
        }
        cells.add(cell.toString().trim());
        return cells.toArray(new String[0]);
    }

    private static int countNumbers(String[] cells) {
        int count = 0;
        for (String cell : cells) {
            if (!Double.isNaN(number(cell))) ++count;
        }
        return count;
    }

    /** The number in a cell, or NaN. */
    private static double number(String cell) {
        String text = cell.replace('\u2212', '-').replace(',', '.');
        if (!NUMBER.matcher(text).matches()) return Double.NaN;
        double value = Double.parseDouble(text);
        return Double.isInfinite(value) ? Double.NaN : value;
    }
}
