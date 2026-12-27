package com.ccs.omnimath;

import android.content.Context;
import android.text.Editable;
import android.text.InputType;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AlertDialog;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

/** Dialogs with a few input fields, which stay open and explain what is wrong with the input. */
final class Forms {

    /** Applies the input. Returns whether the dialog is finished. */
    interface Action {
        boolean apply(@NonNull AlertDialog dialog) throws Exception;
    }

    private static final class FieldException extends IllegalArgumentException {
        final TextInputEditText field;

        FieldException(TextInputEditText field) {
            super("Not a number");
            this.field = field;
        }
    }

    private Forms() {}

    static int dp(@NonNull Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    @NonNull
    static LinearLayout create(@NonNull Context context) {
        LinearLayout form = new LinearLayout(context);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(context, 20), dp(context, 8), dp(context, 20), dp(context, 8));
        return form;
    }

    @NonNull
    static TextInputEditText field(
            @NonNull LinearLayout form, @NonNull String hint, @NonNull String value,
            boolean numeric) {
        TextInputLayout layout = new TextInputLayout(form.getContext());
        layout.setHint(hint);
        TextInputEditText input = new TextInputEditText(layout.getContext());
        input.setInputType(numeric ? InputType.TYPE_CLASS_NUMBER
                | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED
                : InputType.TYPE_CLASS_TEXT);
        input.setText(value);
        input.setTag(layout);
        layout.addView(input);
        form.addView(layout, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return input;
    }

    @NonNull
    static TextInputEditText numberField(
            @NonNull LinearLayout form, @NonNull String hint, double value) {
        String text = value == Math.rint(value) && Math.abs(value) < 1.0e15
                ? String.valueOf((long) value) : String.valueOf(value);
        return field(form, hint, text, true);
    }

    @NonNull
    static String text(@NonNull TextInputEditText input) {
        Editable text = input.getText();
        return text == null ? "" : text.toString();
    }

    /** The number in a field; what is not a finite number is reported at that field. */
    static double number(@NonNull TextInputEditText input) {
        try {
            double value = Double.parseDouble(text(input).trim().replace(',', '.'));
            if (Double.isFinite(value)) return value;
        } catch (NumberFormatException ignored) {
            // Reported below.
        }
        throw new FieldException(input);
    }

    static void setError(@NonNull TextInputEditText input, @Nullable String message) {
        ((TextInputLayout) input.getTag()).setError(message);
    }

    /**
     * Shows a form. Errors of the action that do not belong to a particular number are shown
     * at {@code errorField}.
     */
    @NonNull
    static AlertDialog show(
            @NonNull Context context, @StringRes int title, @NonNull View content,
            @StringRes int positive, @NonNull TextInputEditText errorField,
            @NonNull Action action) {
        // In landscape there is little room next to the keyboard.
        ScrollView scroll = new ScrollView(context);
        scroll.addView(content);
        AlertDialog dialog = new MaterialAlertDialogBuilder(context)
                .setTitle(title)
                .setView(scroll)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(positive, null)
                .create();
        // A listener passed to the builder would close the dialog even when the input is wrong.
        TextInputEditText[] marked = new TextInputEditText[1];
        dialog.setOnShowListener(shown -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(button -> {
                    if (marked[0] != null) setError(marked[0], null);
                    setError(errorField, null);
                    try {
                        if (action.apply(dialog)) dialog.dismiss();
                    } catch (FieldException error) {
                        marked[0] = error.field;
                        setError(error.field, context.getString(R.string.error_number_required));
                    } catch (Exception error) {
                        setError(errorField, ErrorText.describe(context, error));
                    }
                }));
        dialog.show();
        return dialog;
    }
}
