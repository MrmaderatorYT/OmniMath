package com.ccs.omnimath;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Turns the graph engine's linear syntax, such as {@code y=(x+1)/sqrt(x^2)}, into a tree that
 * can be typeset as two-dimensional mathematics.
 *
 * <p>The typed text stays the single source of truth: nothing here rewrites it. Every node
 * remembers the source characters it stands for, so a caret offset in the text can be shown at
 * the matching place in the typeset formula. Precedence mirrors {@code GraphEngine.cpp}, but
 * this parser never fails: unfinished input such as {@code x^} or {@code 1/} produces empty
 * slots to type into, and anything it cannot place is kept as plain text.</p>
 */
final class MathFormula {

    static final int ROW = 0;
    static final int LEAF = 1;
    /** Children: numerator row, denominator row. */
    static final int FRACTION = 2;
    /** Children: base, exponent row. */
    static final int POWER = 3;
    /** Children: radicand row and, for cube and n-th roots, the index. */
    static final int ROOT = 4;
    /** Children: opening delimiter, content row, closing delimiter. */
    static final int DELIMITED = 5;
    /** Children: the cells, row by row. The cases of a piecewise function or a matrix. */
    static final int GRID = 6;
    /** Children: the sign of a sum or product, what stands below it, above it and after it. */
    static final int SERIES = 7;

    static final int NUMBER = 0;
    static final int VARIABLE = 1;
    static final int FUNCTION = 2;
    static final int OPERATOR = 3;
    static final int RELATION = 4;
    static final int SIGN = 5;
    static final int PUNCTUATION = 6;
    static final int DELIMITER = 7;
    static final int PLAIN = 8;

    private static final Node[] NO_CHILDREN = new Node[0];

    private static final Set<String> UNARY_FUNCTIONS = new HashSet<>(Arrays.asList(
            "sin", "cos", "tan", "asin", "acos", "atan", "sinh", "cosh", "tanh", "asinh",
            "acosh", "atanh", "sqrt", "cbrt", "abs", "exp", "exp2", "ln", "log", "log2",
            "log10", "floor", "ceil", "round", "trunc", "sign", "sgn", "sec", "csc", "cot",
            "deg", "rad", "gamma", "arcsin", "arccos", "arctan", "arctg", "tg", "ctg", "lg"));
    private static final Set<String> FUNCTIONS = new HashSet<>(Arrays.asList(
            "atan2", "min", "max", "pow", "mod", "hypot", "clamp", "root", "ncr", "npr",
            "sum", "prod"));
    private static final Set<String> WORD_SYMBOLS = new HashSet<>(Arrays.asList(
            "pi", "tau", "theta", "phi", "ans"));
    private static final Set<String> LATEX_COMMANDS = new HashSet<>(Arrays.asList(
            "sin", "cos", "tan", "sinh", "cosh", "tanh", "sec", "csc", "cot", "exp", "ln",
            "log", "min", "max", "deg", "arcsin", "arccos", "arctan", "lg"));
    private static final int LONGEST_NAME = 6;

    static {
        FUNCTIONS.addAll(UNARY_FUNCTIONS);
    }

    static final class Node {
        final int type;
        /** Source range {@code [start, end)}; empty for slots and synthetic glyphs. */
        final int start;
        final int end;
        /** Leaves only: the glyphs to draw, which may differ from the source ("pi" → "π"). */
        final String text;
        final int style;
        /** A hint glyph that is not in the source, e.g. the closing parenthesis still to type. */
        final boolean ghost;
        /** An empty row that is a place to type into and is drawn as a box. */
        final boolean slot;
        /** Grids only. */
        final int columns;
        final Node[] children;

        private Node(int type, int start, int end, String text, int style, boolean ghost,
                     boolean slot, Node[] children) {
            this(type, start, end, text, style, ghost, slot, 0, children);
        }

        private Node(int type, int start, int end, String text, int style, boolean ghost,
                     boolean slot, int columns, Node[] children) {
            this.columns = columns;
            this.type = type;
            this.start = start;
            this.end = end;
            this.text = text;
            this.style = style;
            this.ghost = ghost;
            this.slot = slot;
            this.children = children;
        }

        boolean isLeaf(int leafStyle) {
            return type == LEAF && style == leafStyle;
        }
    }

    private MathFormula() {}

    /**
     * Parses the text of a row. {@code functions} is a mask of the letters that are functions,
     * see {@link ProjectDefinitions#functionMask}: it tells 2/f(x) from the fraction 2/f times x.
     */
    @NonNull
    static Node parse(@NonNull CharSequence source, int functions) {
        return new Parser(source.toString(), functions).parseAll();
    }

    /** A matrix in parentheses. The cells are expressions, given row by row. */
    @NonNull
    static Node matrix(@NonNull List<String> cells, int columns) {
        Node[] nodes = new Node[cells.size()];
        for (int i = 0; i < nodes.length; ++i) nodes[i] = parse(cells.get(i), 0);
        Node grid = new Node(GRID, 0, 0, null, 0, false, false, columns, nodes);
        return new Node(DELIMITED, 0, 0, null, 0, false, false,
                new Node[]{glyph("(", DELIMITER), grid, glyph(")", DELIMITER)});
    }

    /** A sign such as ≈ to put between formulas. */
    @NonNull
    static Node relation(@NonNull String sign) {
        return glyph(sign, RELATION);
    }

    /** An upright name such as "det". */
    @NonNull
    static Node functionName(@NonNull String name) {
        return glyph(name, FUNCTION);
    }

    /** Several formulas side by side. */
    @NonNull
    static Node join(@NonNull Node... parts) {
        return row(0, 0, Arrays.asList(parts), false);
    }

    /** LaTeX for the formula as it is typeset. Empty slots become {@code \square}. */
    @NonNull
    static String toLatex(@NonNull CharSequence source) {
        return toLatex(parse(source, 0));
    }

    @NonNull
    static String toLatex(@NonNull Node formula) {
        StringBuilder out = new StringBuilder();
        appendLatex(formula, out);
        return out.toString().trim();
    }

    /**
     * Where a backspace at {@code caret} should start deleting. A function name with its
     * parenthesis ("sin(") or a spelled-out symbol ("pi") is drawn as one unit, so it is
     * removed as one unit instead of leaving "si" behind.
     */
    static int deletionStart(@NonNull CharSequence text, int caret) {
        if (caret <= 0) return 0;
        boolean parenthesis = text.charAt(caret - 1) == '(';
        int end = parenthesis ? caret - 1 : caret;
        int start = end;
        while (start > 0 && isWordChar(text.charAt(start - 1))) --start;
        while (start < end && !isAsciiLetter(text.charAt(start))) ++start;
        if (start < end) {
            String word = text.subSequence(start, end).toString().toLowerCase(Locale.ROOT);
            // In "xsin(" only the function belongs to the parenthesis.
            for (int length = firstFactorLength(word, parenthesis); length < word.length();
                    length = firstFactorLength(word, parenthesis)) {
                start += length;
                word = word.substring(length);
            }
            if (FUNCTIONS.contains(word) || (end == caret && WORD_SYMBOLS.contains(word))) {
                return start;
            }
        }
        return Character.offsetByCodePoints(text, caret, -1);
    }

    /** Letters without a meaning of their own, as masks with {@code a} in bit 0. */
    static final class Names {
        /** Each of these is a slider unless a row defines it. */
        int letters;
        /** Letters with a prime, which must be functions, as in {@code f'(x)}. */
        int primed;
    }

    /**
     * The letters an expression uses. Coordinates, {@code e}, the index of a sum inside it and
     * {@code argument}, if there is one, are not among them. Works for unfinished input as well.
     */
    @NonNull
    static Names namesIn(@NonNull CharSequence source, char argument) {
        Names names = new Names();
        List<Token> tokens = tokenize(source.toString());
        collectNames(tokens, 0, tokens.size(), argument == 0 ? 0 : bitOf(argument), names);
        return names;
    }

    private static int bitOf(char letter) {
        return 1 << (letter - 'a');
    }

    private static void collectNames(
            List<Token> tokens, int from, int to, int bound, Names names) {
        for (int i = from; i < to; ++i) {
            Token token = tokens.get(i);
            if (token.type != T_IDENTIFIER) continue;
            if (isSeries(token.text)) {
                Series series = new Series(tokens, i, to);
                if (series.index != 0) {
                    // The bounds are outside of the sum: there the letter means what it means
                    // everywhere else.
                    collectNames(tokens, i + 3, series.body, bound, names);
                    collectNames(tokens, series.body, series.end, bound | bitOf(series.index),
                            names);
                    i = series.end - 1;
                }
                continue;
            }
            if (token.text.length() != 1) continue;
            char name = token.text.charAt(0);
            if (name < 'a' || name > 'z' || "xyte".indexOf(name) >= 0) continue;
            if ((bound & bitOf(name)) != 0) continue;
            if (i + 1 < to && isPrime(tokens.get(i + 1))) names.primed |= bitOf(name);
            else names.letters |= bitOf(name);
        }
    }

    private static boolean isSeries(String name) {
        return name.equals("sum") || name.equals("prod");
    }

    private static boolean isPrime(Token token) {
        return token.type == T_SYMBOL && (token.text.equals("'") || token.text.equals("\""));
    }

    /** Where the parts of {@code sum(n,1,10,n^2)} are, as far as they have been typed. */
    private static final class Series {
        /** The letter that counts, or 0 if there is none yet. */
        final char index;
        /** The token after the third comma, or {@link #end} if there is no such comma. */
        final int body;
        /** The closing parenthesis, or where the tokens end. */
        final int end;
        /** All three commas have been typed. */
        final boolean complete;

        /** {@code name} is the position of the token "sum" or "prod". */
        Series(List<Token> tokens, int name, int to) {
            int position = name + 1;
            if (position >= to || !tokens.get(position).text.equals("(")) {
                index = 0;
                body = end = position;
                complete = false;
                return;
            }
            int commas = 0;
            int firstComma = -1;
            int bodyStart = -1;
            int depth = 0;
            for (++position; position < to; ++position) {
                Token token = tokens.get(position);
                if (token.type != T_SYMBOL) continue;
                if (token.text.equals("(") || token.text.equals("{")) {
                    ++depth;
                } else if (token.text.equals(")") || token.text.equals("}")) {
                    if (depth-- == 0) break;
                } else if (token.text.equals(",") && depth == 0) {
                    if (commas == 0) firstComma = position;
                    if (++commas == 3) bodyStart = position + 1;
                }
            }
            end = position;
            complete = bodyStart >= 0;
            body = complete ? bodyStart : end;
            Token first = name + 2 < to ? tokens.get(name + 2) : null;
            boolean named = first != null && first.type == T_IDENTIFIER
                    && first.text.length() == 1 && (firstComma < 0 ? end : firstComma) == name + 3;
            char letter = named ? first.text.charAt(0) : 0;
            index = letter >= 'a' && letter <= 'z' ? letter : 0;
        }
    }

    /** Whether the expression reads x, y, t or theta. */
    static boolean usesCoordinates(@NonNull String source) {
        for (Token token : tokenize(source)) {
            // The engine stops reading here as well.
            if (token.type == T_UNKNOWN) return false;
            if (token.type == T_IDENTIFIER && (token.text.equals("x") || token.text.equals("y")
                    || token.text.equals("t") || token.text.equals("theta"))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Replaces every {@code variable} that stands for a coordinate or an argument, including
     * the x in {@code 2x} or {@code axsin(x)}, but not letters of names such as {@code exp}.
     * One that already has its own parentheses does not get a second pair.
     */
    @NonNull
    static String replaceVariable(
            @NonNull String source, char variable, @NonNull String replacement) {
        List<Token> tokens = tokenize(source);
        String name = String.valueOf(variable);
        StringBuilder out = new StringBuilder();
        int copied = 0;
        for (int i = 0; i < tokens.size(); ++i) {
            Token token = tokens.get(i);
            if (token.type != T_IDENTIFIER || !token.text.equals(name)) continue;
            boolean enclosed = i > 0 && tokens.get(i - 1).text.equals("(")
                    && tokens.get(i + 1).text.equals(")");
            out.append(source, copied, token.start);
            out.append(enclosed ? replacement : "(" + replacement + ")");
            copied = token.end;
        }
        return out.append(source, copied, source.length()).toString();
    }

    /** Whether a letter is used on its own, whatever it means there. */
    static boolean usesLetter(@NonNull String source, char letter) {
        for (Token token : tokenize(source)) {
            if (token.type == T_IDENTIFIER && token.text.length() == 1
                    && token.text.charAt(0) == letter) return true;
        }
        return false;
    }

    /**
     * How many leading characters of an identifier run form its first factor: {@code ax} is
     * {@code a·x} and {@code xsin} is {@code x·sin}. The same rule as in GraphEngine.cpp,
     * where the reasons for its limits are explained.
     */
    private static int firstFactorLength(String word, boolean beforeParenthesis) {
        if (word.length() <= 1 || FUNCTIONS.contains(word) || WORD_SYMBOLS.contains(word)) {
            return word.length();
        }
        int first = 0;
        int letters = 0;
        boolean endsWithLetter = false;
        for (int index = 0; index < word.length(); ) {
            int length = 0;
            boolean function = false;
            for (int size = Math.min(LONGEST_NAME, word.length() - index); size >= 2; --size) {
                String part = word.substring(index, index + size);
                function = FUNCTIONS.contains(part);
                if (function || WORD_SYMBOLS.contains(part)) {
                    length = size;
                    break;
                }
            }
            if (function && index + length != word.length()) return word.length();
            endsWithLetter = length == 0;
            if (length == 0) {
                if (!isAsciiLetter(word.charAt(index))) return word.length();
                length = 1;
                ++letters;
            }
            if (index == 0) first = length;
            index += length;
        }
        return letters > (beforeParenthesis && endsWithLetter ? 2 : 3) ? word.length() : first;
    }

    static boolean isSpace(char c) {
        return Character.isWhitespace(c) || c == '\u00a0' || c == '\u2007' || c == '\u202f'
                || c == '\u2061';
    }

    private static boolean isAsciiLetter(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isWordChar(char c) {
        return isAsciiLetter(c) || isDigit(c) || c == '_';
    }

    // ---------------------------------------------------------------------------------------
    // Tokens

    private static final int T_NUMBER = 0;
    private static final int T_IDENTIFIER = 1;
    private static final int T_SYMBOL = 2;
    private static final int T_UNKNOWN = 3;
    private static final int T_END = 4;

    private static final class Token {
        final int type;
        /** Canonical text: lower-case identifiers and ASCII operators. */
        final String text;
        final int start;
        final int end;

        Token(int type, String text, int start, int end) {
            this.type = type;
            this.text = text;
            this.start = start;
            this.end = end;
        }
    }

    private static List<Token> tokenize(String source) {
        List<Token> tokens = new ArrayList<>();
        int length = source.length();
        int i = 0;
        while (i < length) {
            char c = source.charAt(i);
            if (isSpace(c)) {
                ++i;
                continue;
            }
            if (isDigit(c) || c == '.') {
                int j = i;
                while (j < length && isDigit(source.charAt(j))) ++j;
                if (j < length && source.charAt(j) == '.') {
                    ++j;
                    while (j < length && isDigit(source.charAt(j))) ++j;
                }
                if (j < length && (source.charAt(j) == 'e' || source.charAt(j) == 'E')) {
                    int k = j + 1;
                    if (k < length && (source.charAt(k) == '+' || source.charAt(k) == '-')) ++k;
                    if (k < length && isDigit(source.charAt(k))) {
                        while (k < length && isDigit(source.charAt(k))) ++k;
                        j = k;
                    }
                }
                tokens.add(new Token(T_NUMBER, source.substring(i, j), i, j));
                i = j;
                continue;
            }
            if (isAsciiLetter(c) || c == '_') {
                int j = i + 1;
                while (j < length && isWordChar(source.charAt(j))) ++j;
                int next = j;
                while (next < length && isSpace(source.charAt(next))) ++next;
                String word = source.substring(i, j).toLowerCase(Locale.ROOT);
                // The rest of the run becomes the next token.
                j = i + firstFactorLength(word, next < length && source.charAt(next) == '(');
                tokens.add(new Token(T_IDENTIFIER, word.substring(0, j - i), i, j));
                i = j;
                continue;
            }
            if ((c == '<' || c == '>') && i + 1 < length && source.charAt(i + 1) == '=') {
                tokens.add(new Token(T_SYMBOL, c + "=", i, i + 2));
                i += 2;
                continue;
            }
            String symbol = null;
            String identifier = null;
            switch (c) {
                case '+': case '-': case '*': case '/': case '%': case '^': case '!':
                case '|': case '(': case ')': case ',': case '=': case '<': case '>': case '{': case '}':
                case ':': case '\'': case '"':
                    symbol = String.valueOf(c);
                    break;
                case '\u2019': case '\u02bc': case '\u2032':
                    symbol = "'";
                    break;
                case '\u201d': case '\u2033':
                    symbol = "\"";
                    break;
                case '\u00d7': case '\u00b7': case '\u22c5':
                    symbol = "*";
                    break;
                case '\u00f7':
                    symbol = "/";
                    break;
                case '\u2012': case '\u2013': case '\u2014': case '\u2212':
                    symbol = "-";
                    break;
                case '\u2264':
                    symbol = "<=";
                    break;
                case '\u2265':
                    symbol = ">=";
                    break;
                case '\u03c0': case '\u03a0':
                    identifier = "pi";
                    break;
                case '\u03c4': case '\u03a4':
                    identifier = "tau";
                    break;
                case '\u03b8': case '\u0398':
                    identifier = "theta";
                    break;
                case '\u03c6': case '\u03a6': case '\u03d5':
                    identifier = "phi";
                    break;
                case '\u221a':
                    identifier = "sqrt";
                    break;
                case '\u2211': case '\u03a3':
                    identifier = "sum";
                    break;
                case '\u220f':
                    identifier = "prod";
                    break;
                default:
                    break;
            }
            if (symbol != null) {
                tokens.add(new Token(T_SYMBOL, symbol, i, i + 1));
                ++i;
            } else if (identifier != null) {
                tokens.add(new Token(T_IDENTIFIER, identifier, i, i + 1));
                ++i;
            } else if (c == '\u00b2' || c == '\u00b3') {
                tokens.add(new Token(T_SYMBOL, "^", i, i));
                tokens.add(new Token(T_NUMBER, c == '\u00b2' ? "2" : "3", i, i + 1));
                ++i;
            } else {
                int j = i + Character.charCount(source.codePointAt(i));
                tokens.add(new Token(T_UNKNOWN, source.substring(i, j), i, j));
                i = j;
            }
        }
        tokens.add(new Token(T_END, "", length, length));
        return tokens;
    }

    // ---------------------------------------------------------------------------------------
    // Parser

    private static final int JOIN_FIRST = 0;
    private static final int JOIN_TIMES = 1;
    private static final int JOIN_IMPLICIT = 2;
    private static final int JOIN_MODULO = 3;

    private static final class Factor {
        final int join;
        @Nullable final Node operator;
        @Nullable final Node node;

        Factor(int join, @Nullable Node operator, @Nullable Node node) {
            this.join = join;
            this.operator = operator;
            this.node = node;
        }
    }

    private static final class Parser {
        private final String source;
        private final List<Token> tokens;
        private final int functions;
        private int position;
        private int groupDepth;
        /** Absolute value bars opened in the current group and not closed yet. */
        private int openBars;

        Parser(String source, int functions) {
            this.source = source;
            this.functions = functions;
            this.tokens = tokenize(source);
        }

        Node parseAll() {
            return parseRow(0, false);
        }

        private Token peek() {
            return tokens.get(position);
        }

        private boolean at(String symbol) {
            Token token = peek();
            return token.type == T_SYMBOL && token.text.equals(symbol);
        }

        /**
         * Parses up to the closing delimiter of the enclosing group, or to the end. A part is
         * one of several between commas and ends at the next one.
         */
        private Node parseRow(int start, boolean part) {
            List<Node> out = new ArrayList<>();
            while (true) {
                Token token = peek();
                if (token.type == T_END) break;
                if (token.type == T_SYMBOL) {
                    String text = token.text;
                    if (text.equals(")") || text.equals("}")) {
                        if (groupDepth > 0) break;
                        out.add(leaf(token, text, PLAIN));
                        ++position;
                        continue;
                    }
                    if (text.equals("=") || text.equals("<") || text.equals(">")) {
                        out.add(leaf(token, text, RELATION));
                        ++position;
                        continue;
                    }
                    if (text.equals("<=") || text.equals(">=")) {
                        out.add(leaf(token, text.equals("<=") ? "\u2264" : "\u2265", RELATION));
                        ++position;
                        continue;
                    }
                    if (text.equals(",") && part) break;
                    if (text.equals(",") || text.equals(":")) {
                        out.add(leaf(token, text, PUNCTUATION));
                        ++position;
                        continue;
                    }
                }
                int before = position;
                parseAdditive(out);
                if (position == before) {
                    // Nothing in the grammar starts here; keep the characters visible.
                    out.add(leaf(token, source.substring(token.start, token.end), PLAIN));
                    ++position;
                }
            }
            return row(start, Math.max(start, peek().start), out, false);
        }

        private void parseAdditive(List<Node> out) {
            parseMultiplicative(out);
            while (at("+") || at("-")) {
                Token token = peek();
                out.add(leaf(token, token.text.equals("+") ? "+" : "\u2212", OPERATOR));
                ++position;
                parseMultiplicative(out);
            }
        }

        private void parseMultiplicative(List<Node> out) {
            List<Factor> factors = new ArrayList<>();
            boolean sawModulo = false;
            Node first = parseUnary();
            if (first != null) {
                factors.add(new Factor(JOIN_FIRST, null, first));
            } else if (!at("*") && !at("/") && !at("%")) {
                return;
            }
            while (true) {
                Token token = peek();
                if (at("*") || at("%")) {
                    boolean modulo = token.text.equals("%");
                    ++position;
                    Node operator = leaf(token, modulo ? "mod" : "\u00b7", OPERATOR);
                    factors.add(new Factor(modulo ? JOIN_MODULO : JOIN_TIMES, operator,
                            parseUnary()));
                    sawModulo |= modulo;
                } else if (at("/")) {
                    ++position;
                    Node divisor = parseUnary();
                    Node denominator = divisor == null ? emptySlot(token.end) : slot(divisor);
                    // Like Desmos, the fraction bar takes the run of implicitly multiplied
                    // factors before it: 2x/3 is (2x)/3 while 2*x/3 is 2·(x/3). Both mean the
                    // same. A modulo earlier in the chain does not commute, so then the bar
                    // takes everything, exactly as the engine groups it.
                    int from = factors.size() - 1;
                    if (sawModulo) {
                        from = 0;
                    } else {
                        while (from > 0 && factors.get(from).join == JOIN_IMPLICIT) --from;
                    }
                    int join = JOIN_FIRST;
                    Node joinOperator = null;
                    List<Node> run = new ArrayList<>();
                    if (from >= 0) {
                        join = factors.get(from).join;
                        joinOperator = factors.get(from).operator;
                        for (int i = from; i < factors.size(); ++i) {
                            Factor factor = factors.get(i);
                            if (i > from && factor.operator != null) run.add(factor.operator);
                            if (factor.node != null) run.add(factor.node);
                        }
                        while (factors.size() > from) factors.remove(factors.size() - 1);
                    }
                    Node numerator = run.isEmpty() ? emptySlot(token.start)
                            : run.size() == 1 ? slot(run.get(0))
                            : row(run.get(0).start, run.get(run.size() - 1).end, run, false);
                    factors.add(new Factor(join, joinOperator, new Node(FRACTION,
                            Math.min(numerator.start, token.start), denominator.end, null, 0,
                            false, false, new Node[]{numerator, denominator})));
                    sawModulo = false;
                } else if (beginsImplicitFactor()) {
                    factors.add(new Factor(JOIN_IMPLICIT, null, parseUnary()));
                } else {
                    break;
                }
            }
            for (Factor factor : factors) {
                if (factor.operator != null) out.add(factor.operator);
                if (factor.node != null) out.add(factor.node);
            }
        }

        private boolean beginsImplicitFactor() {
            Token token = peek();
            if (token.type == T_IDENTIFIER || at("(")) return true;
            // After an operand a bar closes |…| if one is open, otherwise it starts a factor.
            if (at("|")) return openBars == 0;
            if (token.type != T_NUMBER || position == 0) return false;
            // The engine accepts (x+1)2 but not the likely typo "2 3".
            Token previous = tokens.get(position - 1);
            return previous.type == T_SYMBOL && previous.text.equals(")")
                    && previous.end == token.start;
        }

        @Nullable
        private Node parseUnary() {
            if (at("+") || at("-")) {
                Token token = peek();
                ++position;
                Node sign = leaf(token, token.text.equals("+") ? "+" : "\u2212", SIGN);
                Node operand = parseUnary();
                if (operand == null) return sign;
                return row(sign.start, operand.end, Arrays.asList(sign, operand), false);
            }
            return parsePower();
        }

        @Nullable
        private Node parsePower() {
            Node base = parsePostfix();
            if (!at("^")) return base;
            Token caret = peek();
            ++position;
            if (base == null) base = emptySlot(caret.start);
            // The exponent is a unary expression, which makes x^2^3 right-associative.
            Node exponent = parseUnary();
            Node raised = exponent == null ? emptySlot(caret.end) : slot(exponent);
            return new Node(POWER, base.start, raised.end, null, 0, false, false,
                    new Node[]{base, raised});
        }

        @Nullable
        private Node parsePostfix() {
            Node primary = parsePrimary();
            if (primary == null || !at("!")) return primary;
            List<Node> parts = new ArrayList<>();
            parts.add(primary);
            int end = primary.end;
            while (at("!")) {
                Token token = peek();
                parts.add(leaf(token, "!", PUNCTUATION));
                end = token.end;
                ++position;
            }
            return row(primary.start, end, parts, false);
        }

        @Nullable
        private Node parsePrimary() {
            Token token = peek();
            if (token.type == T_NUMBER) {
                ++position;
                return leaf(token, token.text, NUMBER);
            }
            if (token.type == T_IDENTIFIER) return parseIdentifier();
            if (at("(")) return parseGroup("(", ")");
            if (at("{")) return isPiecewise() ? parseCases() : parseGroup("{", "}");
            if (at("|")) return parseBars();
            return null;
        }

        private Node parseBars() {
            Token opening = peek();
            ++position;
            ++openBars;
            List<Node> inner = new ArrayList<>();
            parseAdditive(inner);
            --openBars;
            Node openLeaf = leaf(opening, "|", DELIMITER);
            if (at("|")) {
                Token closing = peek();
                ++position;
                return new Node(DELIMITED, opening.start, closing.end, null, 0, false, false,
                        new Node[]{openLeaf, row(opening.end, closing.start, inner, false),
                                leaf(closing, "|", DELIMITER)});
            }
            int end = Math.max(opening.end, peek().start);
            Node hint = new Node(LEAF, end, end, "|", DELIMITER, true, false, NO_CHILDREN);
            return new Node(DELIMITED, opening.start, end, null, 0, false, false,
                    new Node[]{openLeaf, row(opening.end, end, inner, false), hint});
        }

        private Node parseGroup(String open, String close) {
            Token opening = peek();
            ++position;
            ++groupDepth;
            int outerBars = openBars;
            openBars = 0;
            Node content = parseRow(opening.end, false);
            openBars = outerBars;
            --groupDepth;
            return delimited(leaf(opening, open, DELIMITER), content, close);
        }

        /** Encloses content that has been parsed up to its closing delimiter, if there is one. */
        private Node delimited(Node openLeaf, Node content, String close) {
            int start = openLeaf.end > openLeaf.start ? openLeaf.start : content.start;
            if (at(close)) {
                Token closing = peek();
                ++position;
                // The brace of a piecewise function stands on the left only.
                String glyph = content.type == GRID ? " " : close;
                return new Node(DELIMITED, start, closing.end, null, 0, false, false,
                        new Node[]{openLeaf, content, leaf(closing, glyph, DELIMITER)});
            }
            Node hint = new Node(LEAF, content.end, content.end, close, DELIMITER, true, false,
                    NO_CHILDREN);
            return new Node(DELIMITED, start, content.end, null, 0, false, false,
                    new Node[]{openLeaf, content, hint});
        }

        /** {x<0: -x, x^2} is a piecewise function, {x>0} a restriction. */
        private boolean isPiecewise() {
            int depth = 0;
            for (int i = position + 1; i < tokens.size(); ++i) {
                Token token = tokens.get(i);
                if (token.type != T_SYMBOL) continue;
                if (token.text.equals("(") || token.text.equals("{")) ++depth;
                else if (token.text.equals(")") || token.text.equals("}")) --depth;
                else if (token.text.equals(":") && depth == 0) return true;
                if (depth < 0) return false;
            }
            return false;
        }

        /** The cases stand below each other, so the commas between them are not drawn. */
        private Node parseCases() {
            Token opening = peek();
            ++groupDepth;
            int outerBars = openBars;
            openBars = 0;
            List<Node> cases = new ArrayList<>();
            do {
                int start = peek().end;
                ++position;
                cases.add(filled(parseRow(start, true)));
            } while (at(","));
            openBars = outerBars;
            --groupDepth;
            Node grid = new Node(GRID, opening.end, cases.get(cases.size() - 1).end, null, 0,
                    false, false, 1, cases.toArray(new Node[0]));
            return delimited(leaf(opening, "{", DELIMITER), grid, "}");
        }

        /** {@code sum(n,1,10,n^2)} with all four parts begun. */
        private Node parseSeries(Token name) {
            ++groupDepth;
            int outerBars = openBars;
            openBars = 0;
            Node[] parts = new Node[4];
            for (int i = 0; i < parts.length; ++i) {
                int start = peek().end;
                if (peek().type != T_END) ++position;
                parts[i] = filled(parseRow(start, i < 3));
            }
            openBars = outerBars;
            --groupDepth;
            // Nested, not merged: the end of the index and the start of the bound are places
            // for the caret on either side of the equals sign.
            Node below = new Node(ROW, parts[0].start, parts[1].end, null, 0, false, false,
                    new Node[]{parts[0], glyph("=", PLAIN), parts[1]});
            Node group = delimited(glyph("(", DELIMITER), parts[3], ")");
            Node sign = glyph(name.text.equals("sum") ? "\u2211" : "\u220f", OPERATOR);
            return new Node(SERIES, name.start, group.end, null, 0, false, false,
                    new Node[]{sign, below, parts[2], group});
        }

        /** What follows the name of a function belongs to it: {@code f(x)}, {@code f'(x)}. */
        private Node parseApplication(Token name) {
            List<Node> parts = new ArrayList<>();
            parts.add(leaf(name, source.substring(name.start, name.end), VARIABLE));
            while (isPrime(peek())) {
                Token prime = peek();
                parts.add(leaf(prime, prime.text.equals("'") ? "\u2032" : "\u2033", PUNCTUATION));
                ++position;
            }
            char letter = name.text.charAt(0);
            boolean function = parts.size() > 1 || (functions & bitOf(letter)) != 0;
            if (function && at("(")) parts.add(parseGroup("(", ")"));
            Node last = parts.get(parts.size() - 1);
            return parts.size() == 1 ? last : row(name.start, last.end, parts, false);
        }

        private Node parseIdentifier() {
            Token token = peek();
            ++position;
            String name = token.text;
            switch (name) {
                case "pi": return leaf(token, "\u03c0", VARIABLE);
                case "tau": return leaf(token, "\u03c4", VARIABLE);
                case "theta": return leaf(token, "\u03b8", VARIABLE);
                case "phi": return leaf(token, "\u03c6", VARIABLE);
                case "ans": return leaf(token, "Ans", PLAIN);
                default: break;
            }
            if (name.length() == 1 && name.charAt(0) != '_') return parseApplication(token);
            if (isSeries(name) && new Series(tokens, position - 1, tokens.size()).complete) {
                return parseSeries(token);
            }
            if (at("^") && UNARY_FUNCTIONS.contains(name)) return parseFunctionPower(token);
            if (at("(") && FUNCTIONS.contains(name)) {
                Node group = parseGroup("(", ")");
                Node content = group.children[1];
                switch (name) {
                    case "sqrt":
                        return root(token.start, group.end, slot(group), null);
                    case "cbrt":
                        return root(token.start, group.end, slot(group), rootIndex(token, "3"));
                    case "root": {
                        Node[] arguments = splitAtSingleComma(content);
                        if (arguments != null) {
                            return root(token.start, group.end, arguments[0], arguments[1]);
                        }
                        break;
                    }
                    case "abs":
                        return bracket(token, group, "|", "|");
                    case "floor":
                        return bracket(token, group, "\u230a", "\u230b");
                    case "ceil":
                        return bracket(token, group, "\u2308", "\u2309");
                    default:
                        break;
                }
                return row(token.start, group.end,
                        Arrays.asList(leaf(token, functionLabel(name), FUNCTION), group), false);
            }
            if (!at("(") && UNARY_FUNCTIONS.contains(name)) {
                // Calculator shorthand the engine also accepts: "sin x", "√x".
                boolean radical = name.equals("sqrt") || name.equals("cbrt");
                Node argument = radical ? parseUnary() : parseBareArgument();
                int end = argument == null ? token.end : argument.end;
                Node radicand = argument == null ? emptySlot(token.end) : slot(argument);
                if (name.equals("sqrt")) return root(token.start, end, radicand, null);
                if (name.equals("cbrt")) {
                    return root(token.start, end, radicand, rootIndex(token, "3"));
                }
                Node label = leaf(token, functionLabel(name), FUNCTION);
                if (argument == null) return label;
                return row(token.start, end, Arrays.asList(label, argument), false);
            }
            return leaf(token, source.substring(token.start, token.end), PLAIN);
        }

        /** The operand of "sin 2x": like the engine, it takes the whole simple product. */
        @Nullable
        private Node parseBareArgument() {
            Node first = parseUnary();
            if (first == null) return null;
            List<Node> factors = new ArrayList<>();
            factors.add(first);
            while (true) {
                Token token = peek();
                boolean variable = token.type == T_IDENTIFIER && (token.text.length() == 1
                        ? token.text.charAt(0) != '_' : WORD_SYMBOLS.contains(token.text));
                boolean group = at("(") && factors.size() == 1
                        && tokens.get(position - 1).type == T_NUMBER;
                if (!variable && !group) break;
                factors.add(parsePower());
            }
            return factors.size() == 1 ? first
                    : row(first.start, factors.get(factors.size() - 1).end, factors, false);
        }

        /** {@code sin^2(x)}: the exponent sits on the name, before the argument. */
        private Node parseFunctionPower(Token name) {
            Token caret = peek();
            ++position;
            Node sign = null;
            if (at("-")) {
                sign = leaf(peek(), "\u2212", SIGN);
                ++position;
            }
            Token token = peek();
            boolean starts = token.type == T_NUMBER || at("(") || (token.type == T_IDENTIFIER
                    && (token.text.length() == 1 || WORD_SYMBOLS.contains(token.text)));
            Node value = starts ? parsePrimary() : null;
            Node exponent;
            if (value == null) {
                exponent = sign == null ? emptySlot(caret.end) : slot(sign);
            } else {
                exponent = sign == null ? slot(value)
                        : row(sign.start, value.end, Arrays.asList(sign, value), false);
            }
            Node power = new Node(POWER, name.start, exponent.end, null, 0, false, false,
                    new Node[]{leaf(name, functionLabel(name.text), FUNCTION), exponent});
            if (value == null) return power;
            Node argument = at("(") ? parseGroup("(", ")") : parseBareArgument();
            return argument == null ? power
                    : row(name.start, argument.end, Arrays.asList(power, argument), false);
        }

        /** {@code abs(…)} and friends: the name and its parenthesis become one delimiter. */
        private Node bracket(Token name, Node group, String open, String close) {
            Node opening = new Node(LEAF, name.start, group.children[0].end, open, DELIMITER,
                    false, false, NO_CHILDREN);
            Node original = group.children[2];
            Node closing = new Node(LEAF, original.start, original.end, close, DELIMITER,
                    original.ghost, false, NO_CHILDREN);
            return new Node(DELIMITED, name.start, group.end, null, 0, false, false,
                    new Node[]{opening, group.children[1], closing});
        }

        @Nullable
        private Node[] splitAtSingleComma(Node content) {
            int comma = -1;
            for (int i = 0; i < content.children.length; ++i) {
                Node child = content.children[i];
                if (child.isLeaf(PUNCTUATION) && child.text.equals(",")) {
                    if (comma >= 0) return null;
                    comma = i;
                }
            }
            if (comma < 0) return null;
            Node separator = content.children[comma];
            List<Node> value = Arrays.asList(content.children).subList(0, comma);
            List<Node> degree = Arrays.asList(content.children)
                    .subList(comma + 1, content.children.length);
            return new Node[]{
                    value.isEmpty() ? emptySlot(content.start)
                            : row(content.start, separator.start, value, false),
                    degree.isEmpty() ? emptySlot(separator.end)
                            : row(separator.end, content.end, degree, false)};
        }
    }

    // ---------------------------------------------------------------------------------------
    // Node helpers

    private static Node leaf(Token token, String text, int style) {
        return new Node(LEAF, token.start, token.end, text, style, false, false, NO_CHILDREN);
    }

    /** A drawn glyph with no characters of its own, such as the 3 of a cube root. */
    private static Node rootIndex(Token name, String text) {
        return new Node(LEAF, name.start, name.start, text, NUMBER, false, false, NO_CHILDREN);
    }

    /** A drawn glyph without a place in the source. */
    private static Node glyph(String text, int style) {
        return new Node(LEAF, 0, 0, text, style, false, false, NO_CHILDREN);
    }

    private static Node filled(Node row) {
        return row.children.length == 0 ? emptySlot(row.start) : row;
    }

    private static Node emptySlot(int offset) {
        return new Node(ROW, offset, offset, null, 0, false, true, NO_CHILDREN);
    }

    private static Node row(int start, int end, List<Node> parts, boolean slot) {
        List<Node> flat = new ArrayList<>(parts.size());
        for (Node part : parts) {
            if (part.type == ROW && part.children.length > 0) {
                flat.addAll(Arrays.asList(part.children));
            } else {
                flat.add(part);
            }
        }
        return new Node(ROW, start, end, null, 0, false, slot && flat.isEmpty(),
                flat.toArray(new Node[0]));
    }

    /**
     * Makes an operand fill a place whose extent is already obvious from the layout, such as
     * an exponent or a denominator: its outer parentheses are not drawn there, although they
     * stay in the source and in the row's range.
     */
    private static Node slot(Node node) {
        if (node.type == DELIMITED && node.children[0].text.equals("(")
                && node.children[0].end - node.children[0].start == 1) {
            Node content = node.children[1];
            List<Node> inner = new ArrayList<>();
            if (content.children.length == 0) {
                inner.add(emptySlot(content.start));
            } else {
                inner.addAll(Arrays.asList(content.children));
            }
            return row(node.start, node.end, inner, false);
        }
        if (node.type == ROW) return node;
        List<Node> single = new ArrayList<>();
        single.add(node);
        return row(node.start, node.end, single, false);
    }

    private static Node root(int start, int end, Node radicand, @Nullable Node index) {
        return new Node(ROOT, start, end, null, 0, false, false,
                index == null ? new Node[]{radicand} : new Node[]{radicand, index});
    }

    private static String functionLabel(String name) {
        switch (name) {
            case "log2": return "log\u2082";
            case "log10": return "log\u2081\u2080";
            case "ncr": return "nCr";
            case "npr": return "nPr";
            default: return name;
        }
    }

    // ---------------------------------------------------------------------------------------
    // LaTeX

    private static void appendLatex(Node node, StringBuilder out) {
        switch (node.type) {
            case ROW:
                if (node.children.length == 0) {
                    if (node.slot) out.append("\\square ");
                } else {
                    for (Node child : node.children) appendLatex(child, out);
                }
                break;
            case LEAF:
                appendLeafLatex(node, out);
                break;
            case FRACTION:
                out.append("\\frac{");
                appendLatex(node.children[0], out);
                out.append("}{");
                appendLatex(node.children[1], out);
                out.append('}');
                break;
            case POWER:
                appendLatex(node.children[0], out);
                out.append("^{");
                appendLatex(node.children[1], out);
                out.append('}');
                break;
            case ROOT:
                out.append("\\sqrt");
                if (node.children.length > 1) {
                    out.append('[');
                    appendLatex(node.children[1], out);
                    out.append(']');
                }
                out.append('{');
                appendLatex(node.children[0], out);
                out.append('}');
                break;
            case GRID:
                out.append("\\begin{matrix}");
                for (int i = 0; i < node.children.length; ++i) {
                    if (i > 0) out.append(i % node.columns == 0 ? "\\\\" : "&");
                    appendLatex(node.children[i], out);
                }
                out.append("\\end{matrix}");
                break;
            case SERIES:
                out.append(node.children[0].text.equals("\u2211") ? "\\sum_{" : "\\prod_{");
                appendLatex(node.children[1], out);
                out.append("}^{");
                appendLatex(node.children[2], out);
                out.append('}');
                appendLatex(node.children[3], out);
                break;
            case DELIMITED:
                out.append("\\left").append(delimiterLatex(node.children[0].text));
                appendLatex(node.children[1], out);
                out.append("\\right").append(node.children[2].ghost
                        ? "." : delimiterLatex(node.children[2].text));
                break;
            default:
                break;
        }
    }

    private static String delimiterLatex(String text) {
        switch (text) {
            case "{": return "\\{";
            case "}": return "\\}";
            case "\u230a": return "\\lfloor ";
            case "\u230b": return "\\rfloor ";
            case "\u2308": return "\\lceil ";
            case "\u2309": return "\\rceil ";
            case " ": return ".";
            default: return text;
        }
    }

    private static void appendLeafLatex(Node leaf, StringBuilder out) {
        String text = leaf.text;
        switch (leaf.style) {
            case VARIABLE:
                switch (text) {
                    case "\u03c0": out.append("\\pi "); return;
                    case "\u03c4": out.append("\\tau "); return;
                    case "\u03b8": out.append("\\theta "); return;
                    case "\u03c6": out.append("\\phi "); return;
                    default: out.append(text); return;
                }
            case FUNCTION:
                if (text.equals("log\u2082")) out.append("\\log_{2}");
                else if (text.equals("log\u2081\u2080")) out.append("\\log_{10}");
                else if (LATEX_COMMANDS.contains(text)) out.append('\\').append(text).append(' ');
                else out.append("\\operatorname{").append(text).append('}');
                return;
            case OPERATOR:
            case SIGN:
                if (text.equals("\u00b7")) out.append("\\cdot ");
                else if (text.equals("mod")) out.append("\\bmod ");
                else out.append(text.equals("\u2212") ? "-" : text);
                return;
            case RELATION:
                if (text.equals("\u2264")) out.append("\\le ");
                else if (text.equals("\u2265")) out.append("\\ge ");
                else out.append(text);
                return;
            case PUNCTUATION:
                if (text.equals("\u2032")) out.append('\'');
                else if (text.equals("\u2033")) out.append("''");
                else out.append(text);
                return;
            default:
                out.append(text);
        }
    }
}
