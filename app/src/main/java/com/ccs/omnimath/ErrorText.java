package com.ccs.omnimath;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.StringRes;

/** Describes errors in the user's language. */
final class ErrorText {

    private ErrorText() {}

    @NonNull
    static String describe(@NonNull Context context, @NonNull Throwable error) {
        if (error instanceof UserException) {
            UserException problem = (UserException) error;
            return context.getString(problem.getMessageId(), problem.getArguments());
        }
        if (error instanceof ExpressionException) {
            ExpressionException problem = (ExpressionException) error;
            String text = context.getString(messageFor(problem.getCode()), problem.getDetail());
            return problem.getPosition() < 0 ? text : context.getString(
                    R.string.engine_error_position, text, problem.getPosition() + 1);
        }
        if (error instanceof NumberFormatException) {
            return context.getString(R.string.error_number_required);
        }
        return context.getString(R.string.error_operation_failed);
    }

    @StringRes
    private static int messageFor(int code) {
        switch (code) {
            case ExpressionException.EMPTY_EXPRESSION: return R.string.engine_error_empty;
            case ExpressionException.NUMBER_OUT_OF_RANGE: return R.string.engine_error_number;
            case ExpressionException.UNEXPECTED_CHARACTER:
                return R.string.engine_error_character;
            case ExpressionException.UNEXPECTED_TOKEN: return R.string.engine_error_token;
            case ExpressionException.NESTING_TOO_DEEP: return R.string.engine_error_nesting;
            case ExpressionException.TOO_COMPLEX: return R.string.engine_error_complex;
            case ExpressionException.MISSING_PARENTHESIS:
                return R.string.engine_error_parenthesis;
            case ExpressionException.MISSING_BAR: return R.string.engine_error_bar;
            case ExpressionException.EXPECTED_OPERAND: return R.string.engine_error_operand;
            case ExpressionException.UNKNOWN_NAME: return R.string.engine_error_name;
            case ExpressionException.WRONG_ARGUMENTS: return R.string.engine_error_arguments;
            case ExpressionException.NO_INVERSE_FUNCTION: return R.string.engine_error_inverse;
            case ExpressionException.DOMAIN_SYNTAX: return R.string.engine_error_domain;
            case ExpressionException.DOMAIN_COMPARISONS:
                return R.string.engine_error_comparisons;
            case ExpressionException.MISSING_SIDE: return R.string.engine_error_side;
            case ExpressionException.Y_NEEDS_EQUATION: return R.string.engine_error_y;
            case ExpressionException.SECOND_EQUALS: return R.string.engine_error_equals;
            case ExpressionException.TOO_LONG: return R.string.engine_error_long;
            case ExpressionException.CIRCULAR_DEFINITION:
                return R.string.engine_error_circular;
            case ExpressionException.DUPLICATE_DEFINITION:
                return R.string.engine_error_duplicate;
            case ExpressionException.BROKEN_DEFINITION: return R.string.engine_error_broken;
            case ExpressionException.NOT_DEFINED: return R.string.engine_error_not_defined;
            case ExpressionException.UNBOUND_VARIABLE: return R.string.engine_error_unbound;
            case ExpressionException.PIECEWISE_SYNTAX: return R.string.engine_error_piecewise;
            case ExpressionException.SUM_SYNTAX: return R.string.engine_error_sum;
            case ExpressionException.TOO_MANY_TERMS: return R.string.engine_error_terms;
            case ExpressionException.CONTOUR_TOO_COMPLEX:
                return R.string.engine_error_contour;
            default: return R.string.error_operation_failed;
        }
    }
}
