package com.ccs.omnimath;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * An error reported by the native graph engine.
 *
 * <p>The message is English and meant for logs. {@link ErrorText} turns the code, the position
 * and the detail into text for the user. Created from {@code GraphEngine.cpp}, whose
 * {@code ErrorCode} enum has the same values.</p>
 */
public final class ExpressionException extends IllegalArgumentException {

    public static final int EMPTY_EXPRESSION = 1;
    public static final int NUMBER_OUT_OF_RANGE = 2;
    public static final int UNEXPECTED_CHARACTER = 3;
    public static final int UNEXPECTED_TOKEN = 4;
    public static final int NESTING_TOO_DEEP = 5;
    public static final int TOO_COMPLEX = 6;
    public static final int MISSING_PARENTHESIS = 7;
    public static final int MISSING_BAR = 8;
    public static final int EXPECTED_OPERAND = 9;
    public static final int UNKNOWN_NAME = 10;
    public static final int WRONG_ARGUMENTS = 11;
    public static final int NO_INVERSE_FUNCTION = 12;
    public static final int DOMAIN_SYNTAX = 13;
    public static final int DOMAIN_COMPARISONS = 14;
    public static final int MISSING_SIDE = 15;
    public static final int Y_NEEDS_EQUATION = 16;
    public static final int SECOND_EQUALS = 17;
    public static final int TOO_LONG = 18;
    public static final int CIRCULAR_DEFINITION = 19;
    public static final int DUPLICATE_DEFINITION = 20;
    public static final int BROKEN_DEFINITION = 21;
    public static final int NOT_DEFINED = 22;
    public static final int UNBOUND_VARIABLE = 23;
    public static final int PIECEWISE_SYNTAX = 24;
    public static final int SUM_SYNTAX = 25;
    public static final int TOO_MANY_TERMS = 26;
    public static final int CONTOUR_TOO_COMPLEX = 30;
    public static final int CANCELLED = 31;

    private final int code;
    private final int position;
    private final String detail;

    /** Called from native code. A negative position means the error has no place in the text. */
    public ExpressionException(
            int code, int position, @Nullable String detail, @Nullable String message) {
        super(message);
        this.code = code;
        this.position = position;
        this.detail = detail == null ? "" : detail;
    }

    public int getCode() {
        return code;
    }

    /** Zero-based character offset in the expression, or a negative number. */
    public int getPosition() {
        return position;
    }

    /** The name or character the error is about; may be empty. */
    @NonNull
    public String getDetail() {
        return detail;
    }
}
