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
            "deg", "rad", "gamma"));
    private static final Set<String> FUNCTIONS = new HashSet<>(Arrays.asList(
            "atan2", "min", "max", "pow", "mod", "hypot", "clamp", "root"));
    private static final Set<String> WORD_SYMBOLS = new HashSet<>(Arrays.asList(
            "pi", "tau", "theta", "phi"));
    private static final Set<String> LATEX_COMMANDS = new HashSet<>(Arrays.asList(
            "sin", "cos", "tan", "sinh", "cosh", "tanh", "sec", "csc", "cot", "exp", "ln",
            "log", "min", "max", "deg"));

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
        final Node[] children;

        private Node(int type, int start, int end, String text, int style, boolean ghost,
                     boolean slot, Node[] children) {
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

    @NonNull
    static Node parse(@NonNull CharSequence source) {
        return new Parser(source.toString()).parseAll();
    }

    /** LaTeX for the formula as it is typeset. Empty slots become {@code \square}. */
    @NonNull
    static String toLatex(@NonNull CharSequence source) {
        StringBuilder out = new StringBuilder();
        appendLatex(parse(source), out);
        return out.toString().trim();
    }

    /**
     * Where a backspace at {@code caret} should start deleting. A function name with its
     * parenthesis ("sin(") or a spelled-out symbol ("pi") is drawn as one unit, so it is
     * removed as one unit instead of leaving "si" behind.
     */
    static int deletionStart(@NonNull CharSequence text, int caret) {
        if (caret <= 0) return 0;
        int end = text.charAt(caret - 1) == '(' ? caret - 1 : caret;
        int start = end;
        while (start > 0 && isWordChar(text.charAt(start - 1))) --start;
        while (start < end && !isAsciiLetter(text.charAt(start))) ++start;
        if (start < end) {
            String word = text.subSequence(start, end).toString().toLowerCase(Locale.ROOT);
            if (FUNCTIONS.contains(word) || (end == caret && WORD_SYMBOLS.contains(word))) {
                return start;
            }
        }
        return Character.offsetByCodePoints(text, caret, -1);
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
            if (Character.isWhitespace(c) || c == '\u00a0' || c == '\u2007' || c == '\u202f'
                    || c == '\u2061') {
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
                tokens.add(new Token(T_IDENTIFIER,
                        source.substring(i, j).toLowerCase(Locale.ROOT), i, j));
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
                case '(': case ')': case ',': case '=': case '<': case '>': case '{': case '}':
                    symbol = String.valueOf(c);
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
        private int position;
        private int groupDepth;

        Parser(String source) {
            this.source = source;
            this.tokens = tokenize(source);
        }

        Node parseAll() {
            return parseRow(0);
        }

        private Token peek() {
            return tokens.get(position);
        }

        private boolean at(String symbol) {
            Token token = peek();
            return token.type == T_SYMBOL && token.text.equals(symbol);
        }

        /** Parses up to the closing delimiter of the enclosing group, or to the end. */
        private Node parseRow(int start) {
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
                    if (text.equals(",")) {
                        out.add(leaf(token, ",", PUNCTUATION));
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
            if (at("{")) return parseGroup("{", "}");
            return null;
        }

        private Node parseGroup(String open, String close) {
            Token opening = peek();
            ++position;
            ++groupDepth;
            Node content = parseRow(opening.end);
            --groupDepth;
            Node openLeaf = leaf(opening, open, DELIMITER);
            if (at(close)) {
                Token closing = peek();
                ++position;
                return new Node(DELIMITED, opening.start, closing.end, null, 0, false, false,
                        new Node[]{openLeaf, content, leaf(closing, close, DELIMITER)});
            }
            Node hint = new Node(LEAF, content.end, content.end, close, DELIMITER, true, false,
                    NO_CHILDREN);
            return new Node(DELIMITED, opening.start, content.end, null, 0, false, false,
                    new Node[]{openLeaf, content, hint});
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
                default: break;
            }
            if (name.length() == 1 && name.charAt(0) != '_') {
                return leaf(token, source.substring(token.start, token.end), VARIABLE);
            }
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
                Node argument = parseUnary();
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
            default:
                out.append(text);
        }
    }
}
