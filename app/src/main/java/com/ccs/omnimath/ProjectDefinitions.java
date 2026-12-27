package com.ccs.omnimath;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * What the rows of a project define for each other: functions such as {@code f(x)=x^2} and
 * constants such as {@code a=5}.
 *
 * <p>The engine has the last word on what a row means. This class follows the same rules as
 * {@code definitionHeader} in GraphEngine.cpp to tell, for unfinished input as well, which rows
 * an expression needs and which of its letters are left for sliders.</p>
 */
final class ProjectDefinitions {

    static final ProjectDefinitions NONE = new ProjectDefinitions(Collections.emptyList());

    /** These letters have a meaning of their own. */
    private static final String RESERVED = "xyzrte";
    static final String LAST_ANSWER = "ans";

    /** A row that defines something. */
    static final class Definition {
        final String row;
        /** One small letter, or {@link #LAST_ANSWER}. */
        final String name;
        /** The x of {@code f(x)}; 0 for a constant. */
        final char argument;
        /** Where the text after the equals sign begins. */
        final int bodyStart;

        private Definition(String row, String name, char argument, int bodyStart) {
            this.row = row;
            this.name = name;
            this.argument = argument;
            this.bodyStart = bodyStart;
        }

        boolean isFunction() {
            return argument != 0;
        }
    }

    private final List<Definition> definitions = new ArrayList<>();

    ProjectDefinitions(@NonNull List<String> rows) {
        for (String row : rows) {
            Definition definition = read(row);
            if (definition != null) definitions.add(definition);
        }
    }

    /** These definitions together with those of further rows. */
    @NonNull
    ProjectDefinitions with(@NonNull List<String> rows) {
        ProjectDefinitions result = new ProjectDefinitions(rows);
        result.definitions.addAll(0, definitions);
        return result;
    }

    /** These definitions, and {@code ans} stands for the given value. */
    @NonNull
    ProjectDefinitions withAnswer(@NonNull String value) {
        ProjectDefinitions result = new ProjectDefinitions(
                Collections.singletonList(LAST_ANSWER + "=" + value));
        for (Definition definition : definitions) {
            if (!definition.name.equals(LAST_ANSWER)) result.definitions.add(definition);
        }
        return result;
    }

    /** What a row defines, or null: {@code a=x^2} is an equation. */
    @Nullable
    static Definition read(@NonNull String row) {
        String text = row.substring(0, ExpressionText.restrictionStart(row));
        int equals = ExpressionText.findRelation(text, 0);
        if (equals < 0 || text.charAt(equals) != '='
                || ExpressionText.findRelation(text, equals + 1) >= 0) {
            return null;
        }
        StringBuilder compact = new StringBuilder();
        for (int i = 0; i < equals; ++i) {
            char c = text.charAt(i);
            if (!MathFormula.isSpace(c)) compact.append(c >= 'A' && c <= 'Z' ? (char) (c + 32) : c);
        }
        String left = compact.toString();
        if (left.length() == 4 && isName(left.charAt(0)) && left.charAt(1) == '('
                && isLetter(left.charAt(2)) && left.charAt(2) != 'e' && left.charAt(3) == ')') {
            return new Definition(row, left.substring(0, 1), left.charAt(2), equals + 1);
        }
        boolean named = left.equals(LAST_ANSWER) || (left.length() == 1 && isName(left.charAt(0)));
        return named && !MathFormula.usesCoordinates(text.substring(equals + 1))
                ? new Definition(row, left, (char) 0, equals + 1) : null;
    }

    private static boolean isLetter(char c) {
        return c >= 'a' && c <= 'z';
    }

    private static boolean isName(char c) {
        return isLetter(c) && RESERVED.indexOf(c) < 0;
    }

    /** The letters that are functions, as a bit mask with {@code a} in bit 0. */
    int functionMask() {
        int mask = 0;
        for (Definition definition : definitions) {
            if (definition.isFunction()) mask |= 1 << (definition.name.charAt(0) - 'a');
        }
        return mask;
    }

    /** The expression with every row it needs, directly or through other rows. */
    @NonNull
    Expression expression(@NonNull String source) {
        List<Definition> needed = new ArrayList<>();
        follow(source, needed);
        String[] rows = new String[needed.size()];
        for (int i = 0; i < rows.length; ++i) rows[i] = needed.get(i).row;
        return new Expression(source, rows);
    }

    /**
     * The letters that need a slider before the expression has a value, in it and in the rows it
     * uses. Bit 0 is {@code a}.
     */
    int parameterMask(@NonNull String source) {
        return follow(source, new ArrayList<>());
    }

    /** Collects the definitions an expression needs and returns the letters nothing defines. */
    private int follow(String source, List<Definition> needed) {
        for (Definition definition : definitions) {
            // Not a letter, so it is not among the names below.
            if (definition.name.equals(LAST_ANSWER)) needed.add(definition);
        }
        MathFormula.Names names = namesIn(source);
        int undefined = 0;
        int primed = names.primed;
        int letters = names.letters | primed;
        int seen = 0;
        while ((letters & ~seen) != 0) {
            int bit = Integer.lowestOneBit(letters & ~seen);
            seen |= bit;
            boolean found = false;
            for (Definition definition : definitions) {
                if (definition.name.length() != 1
                        || 1 << (definition.name.charAt(0) - 'a') != bit) continue;
                found = true;
                needed.add(definition);
                MathFormula.Names inner = namesIn(definition.row);
                primed |= inner.primed;
                letters |= inner.letters | inner.primed;
            }
            if (!found) undefined |= bit;
        }
        // f'(x) waits for the row that defines f. A slider would not help.
        return undefined & ~primed;
    }

    /** The names a row uses: not the one it defines, nor its argument. */
    private static MathFormula.Names namesIn(String row) {
        Definition definition = read(row);
        if (definition != null) {
            return MathFormula.namesIn(
                    row.substring(definition.bodyStart), definition.argument);
        }
        int relation = ExpressionText.findRelation(row, 0);
        String left = relation < 0 ? "" : row.substring(0, relation).trim();
        boolean header = left.equalsIgnoreCase("r") || left.equalsIgnoreCase("z");
        return MathFormula.namesIn(header ? row.substring(relation) : row, (char) 0);
    }
}
