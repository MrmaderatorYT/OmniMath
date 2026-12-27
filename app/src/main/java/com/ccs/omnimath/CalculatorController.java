package com.ccs.omnimath;

import android.content.Context;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.ViewCompat;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputLayout;

/** The bottom sheet with the calculator and the keypad, which types into any formula field. */
final class CalculatorController {

    private static final String STATE_INPUT = "state_calculator_input";
    private static final String STATE_SHOWS_RESULT = "state_calculator_shows_result";

    private final AppCompatActivity activity;
    private final Workspace workspace;
    private final Runnable submitFunctions;
    private final TextInputLayout inputLayout;
    private final MathEditText input;
    /** The last calculation, above the field that holds its result. */
    private final FormulaView lastCalculation;
    private final BottomSheetBehavior<View> sheetBehavior;
    private final CalculationHistory history;
    /** The field the keypad types into. */
    @NonNull private MathEditText activeInput;
    /** The field holds a result that has not been touched since. */
    private boolean showsResult;
    private int functions;

    /** {@code submitFunctions} runs when "=" is pressed while a function is being edited. */
    CalculatorController(
            @NonNull AppCompatActivity activity, @NonNull Workspace workspace,
            @NonNull Runnable submitFunctions) {
        this.activity = activity;
        this.workspace = workspace;
        this.submitFunctions = submitFunctions;
        inputLayout = activity.findViewById(R.id.calculator_input_layout);
        input = activity.findViewById(R.id.calculator_input);
        lastCalculation = activity.findViewById(R.id.calculator_last);
        history = new CalculationHistory(
                activity.getSharedPreferences("calculator", Context.MODE_PRIVATE));
        activeInput = input;
        sheetBehavior = BottomSheetBehavior.from(activity.findViewById(R.id.calculator_sheet));
        configureInput();
        configureSheet();
        configureKeypad();
        showLastCalculation();
    }

    /** Tells which letters are functions, see {@link ProjectDefinitions#functionMask}. */
    void setFunctions(int mask) {
        if (functions == mask) return;
        functions = mask;
        input.setFunctions(mask);
        showLastCalculation();
    }

    /** Points the keypad at a field; null points it at the calculator. */
    void setActiveInput(@Nullable MathEditText target) {
        activeInput = target == null ? input : target;
    }

    boolean isActive(@NonNull MathEditText target) {
        return activeInput == target;
    }

    /** Ends editing of a function. The calculator keeps its focus for the next calculation. */
    void clearFunctionFocus() {
        if (activeInput != input) activeInput.clearFocus();
    }

    void saveState(@NonNull Bundle state) {
        state.putString(STATE_INPUT, Forms.text(input));
        state.putBoolean(STATE_SHOWS_RESULT, showsResult);
    }

    void restoreState(@NonNull Bundle state) {
        input.setText(state.getString(STATE_INPUT, ""));
        input.setSelection(input.length());
        setShowsResult(state.getBoolean(STATE_SHOWS_RESULT));
    }

    void setPeekHeight(int pixels) {
        sheetBehavior.setPeekHeight(pixels);
    }

    private void configureInput() {
        input.setOnFocusChangeListener((view, hasFocus) -> {
            if (hasFocus) activeInput = input;
        });
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (showsResult) setShowsResult(false);
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        inputLayout.setStartIconOnClickListener(view -> showHistory());
        lastCalculation.setOnClickListener(view -> {
            Calculation entry = history.latest();
            if (entry != null) edit(entry.expression);
        });
        inputLayout.setEndIconOnClickListener(view -> evaluate());
        input.setOnEditorActionListener((view, actionId, event) -> {
            if (!MainActivity.isSubmitAction(actionId, event)) return false;
            evaluate();
            return true;
        });
    }

    private void configureSheet() {
        View sheet = activity.findViewById(R.id.calculator_sheet);
        View sheetHeader = activity.findViewById(R.id.sheet_header);
        ImageView sheetStateIcon = activity.findViewById(R.id.sheet_state_icon);
        sheetBehavior.setHideable(false);
        sheetBehavior.setSkipCollapsed(false);
        ViewCompat.setAccessibilityPaneTitle(
                sheet, activity.getString(R.string.calculator_sheet_title));
        ViewCompat.setStateDescription(
                sheetHeader, activity.getString(R.string.calculator_sheet_collapsed));

        sheetHeader.setOnClickListener(view -> {
            int state = sheetBehavior.getState();
            sheetBehavior.setState(
                    state == BottomSheetBehavior.STATE_EXPANDED
                            ? BottomSheetBehavior.STATE_COLLAPSED
                            : BottomSheetBehavior.STATE_EXPANDED);
        });

        sheetBehavior.addBottomSheetCallback(
                new BottomSheetBehavior.BottomSheetCallback() {
                    @Override
                    public void onStateChanged(@NonNull View bottomSheet, int newState) {
                        if (newState == BottomSheetBehavior.STATE_EXPANDED) {
                            sheetStateIcon.animate().rotation(180f).setDuration(180L).start();
                            ViewCompat.setStateDescription(
                                    sheetHeader,
                                    activity.getString(R.string.calculator_sheet_expanded));
                        } else if (newState == BottomSheetBehavior.STATE_COLLAPSED) {
                            sheetStateIcon.animate().rotation(0f).setDuration(180L).start();
                            ViewCompat.setStateDescription(
                                    sheetHeader,
                                    activity.getString(R.string.calculator_sheet_collapsed));
                        }
                    }

                    @Override
                    public void onSlide(@NonNull View bottomSheet, float slideOffset) {
                        if (slideOffset >= 0f && slideOffset <= 1f) {
                            sheetStateIcon.setRotation(slideOffset * 180f);
                        }
                    }
                });

        // BottomSheetBehavior restores its state after Activity.onCreate without replaying the
        // callback. Synchronize the visual/accessibility state on the next main-loop turn.
        sheet.post(() -> {
            boolean expanded = sheetBehavior.getState()
                    == BottomSheetBehavior.STATE_EXPANDED;
            sheetStateIcon.setRotation(expanded ? 180f : 0f);
            ViewCompat.setStateDescription(
                    sheetHeader,
                    activity.getString(expanded
                            ? R.string.calculator_sheet_expanded
                            : R.string.calculator_sheet_collapsed));
        });
    }

    private void configureKeypad() {
        int[] tokenKeyIds = {
                R.id.key_sin,
                R.id.key_cos,
                R.id.key_tan,
                R.id.key_open_parenthesis,
                R.id.key_close_parenthesis,
                R.id.key_ln,
                R.id.key_log,
                R.id.key_pi,
                R.id.key_e,
                R.id.key_abs,
                R.id.key_0,
                R.id.key_1,
                R.id.key_2,
                R.id.key_3,
                R.id.key_4,
                R.id.key_5,
                R.id.key_6,
                R.id.key_7,
                R.id.key_8,
                R.id.key_9,
                R.id.key_decimal,
                R.id.key_x,
                R.id.key_divide,
                R.id.key_multiply,
                R.id.key_subtract,
                R.id.key_add,
                R.id.key_power,
                R.id.key_sqrt,
                R.id.key_comma,
                R.id.key_factorial,
                R.id.key_combinations,
                R.id.key_sum
        };

        View.OnClickListener tokenClickListener = view -> {
            Object tag = view.getTag();
            if (tag != null) {
                insertToken(tag.toString());
            }
        };
        for (int keyId : tokenKeyIds) {
            activity.findViewById(keyId).setOnClickListener(tokenClickListener);
        }

        activity.findViewById(R.id.key_answer).setOnClickListener(view -> insertAnswer());

        MaterialButton backspace = activity.findViewById(R.id.key_backspace);
        backspace.setOnClickListener(view -> activeInput.deleteBackward());
        backspace.setOnLongClickListener(view -> {
            clearActiveInput();
            return true;
        });
        activity.findViewById(R.id.key_clear).setOnClickListener(view -> clearActiveInput());
        activity.findViewById(R.id.key_equals).setOnClickListener(view -> {
            if (activeInput == input) {
                evaluate();
            } else {
                submitFunctions.run();
            }
        });
    }

    /** Only the calculator knows what "ans" means; a function gets the number itself. */
    private void insertAnswer() {
        Calculation entry = history.latest();
        if (activeInput == input) {
            insertToken(ProjectDefinitions.LAST_ANSWER);
        } else if (entry != null) {
            insertValue(entry);
        }
    }

    private void insertValue(Calculation entry) {
        String value = entry.answer();
        boolean atom = value.matches("[0-9.]+");
        boolean alone = activeInput.length() == 0 || (activeInput == input && showsResult);
        insertToken(atom || alone ? value : "(" + value + ")");
    }

    private void insertToken(@NonNull String token) {
        if (activeInput == input) {
            if (showsResult && input.getSelectionStart() == input.length()) {
                // An operator goes on with the result, anything else begins a new calculation.
                input.setText("+-*/^%!".contains(token) ? ProjectDefinitions.LAST_ANSWER : "");
                input.setSelection(input.length());
            }
            inputLayout.setError(null);
        }
        activeInput.insert(token);
    }

    private void clearActiveInput() {
        activeInput.setText("");
        if (activeInput == input) inputLayout.setError(null);
    }

    void evaluate() {
        if (showsResult) return;
        String expression = ExpressionText.closeOpenParentheses(Forms.text(input).trim());
        if (expression.isEmpty()) {
            inputLayout.setError(activity.getString(R.string.calculator_empty_error));
            return;
        }

        Calculation last = history.latest();
        ProjectDefinitions definitions = workspace.definitions()
                .withAnswer(last == null ? "0" : last.answer());
        try {
            // A letter with a slider has a value that can be seen, any other one does not.
            Calculation calculation = Calculation.of(
                    definitions.expression(expression), workspace.parameterValues(),
                    workspace.shownParameters(), workspace.usesDegrees());
            history.add(calculation);
            input.setText(calculation.decimal());
            input.setSelection(input.length());
            inputLayout.setError(null);
            setShowsResult(true);
        } catch (RuntimeException error) {
            inputLayout.setError(ErrorText.describe(activity, error));
        }
    }

    // ---------------------------------------------------------------------------------------
    // History

    private void setShowsResult(boolean shows) {
        showsResult = shows;
        showLastCalculation();
    }

    private void showLastCalculation() {
        Calculation entry = history.latest();
        ((View) lastCalculation.getParent()).setVisibility(entry == null ? View.GONE : View.VISIBLE);
        if (entry == null) return;
        MathFormula.Node expression = MathFormula.parse(entry.expression, functions);
        MathFormula.Node equals = MathFormula.relation("=");
        String exact = entry.exactToShow();
        String result = exact == null ? entry.decimal() : exact;
        // The field below may already show the decimal result.
        lastCalculation.setFormula(exact == null && showsResult
                        ? MathFormula.join(expression, equals)
                        : MathFormula.join(expression, equals, MathFormula.parse(result, 0)),
                entry.expression + " = " + result);
    }

    /** Opens the calculator with an expression and its result. */
    void show(@NonNull String expression) {
        sheetBehavior.setState(BottomSheetBehavior.STATE_EXPANDED);
        edit(expression);
        evaluate();
    }

    /** Puts an expression into the calculator to change or repeat it. */
    private void edit(String expression) {
        setActiveInput(null);
        input.requestFocus();
        input.setText(expression);
        input.setSelection(input.length());
        inputLayout.setError(null);
    }

    private void showHistory() {
        LinearLayout list = Forms.create(activity);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(list);
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.calculator_history)
                .setNegativeButton(R.string.close, null);
        if (history.entries().isEmpty()) {
            builder.setMessage(R.string.calculator_history_empty).show();
            return;
        }
        // A message and a long view in one dialog leave no room for the buttons.
        TextView hint = new TextView(activity);
        hint.setText(R.string.calculator_history_hint);
        hint.setPadding(0, 0, 0, Forms.dp(activity, 8));
        list.addView(hint);
        AlertDialog dialog = builder
                .setView(scroll)
                .setNeutralButton(R.string.calculator_history_clear, (shown, which) -> {
                    history.clear();
                    showLastCalculation();
                })
                .create();
        for (Calculation entry : history.entries()) {
            String exact = entry.exactToShow();
            list.addView(historyLine(MathFormula.parse(entry.expression, functions),
                    entry.expression, 15f, Gravity.START, () -> {
                        dialog.dismiss();
                        edit(entry.expression);
                    }));
            MathFormula.Node equals = MathFormula.relation("=");
            MathFormula.Node decimal = MathFormula.parse(entry.decimal(), 0);
            MathFormula.Node result = exact == null ? MathFormula.join(equals, decimal)
                    : MathFormula.join(equals, MathFormula.parse(exact, 0),
                            MathFormula.relation("\u2248"), decimal);
            String description = exact == null ? entry.decimal()
                    : exact + " \u2248 " + entry.decimal();
            list.addView(historyLine(result, description, 19f, Gravity.END, () -> {
                dialog.dismiss();
                insertValue(entry);
            }));
        }
        dialog.show();
    }

    private View historyLine(
            MathFormula.Node formula, String description, float textSize, int gravity,
            Runnable onClick) {
        FormulaView view = new FormulaView(activity);
        view.setTextSize(textSize);
        view.setFormula(formula, description);
        if (gravity == Gravity.START) {
            view.setTextColor(MaterialColors.getColor(view,
                    com.google.android.material.R.attr.colorOnSurfaceVariant));
        }
        int padding = Forms.dp(activity, 8);
        view.setPadding(padding, padding, padding, padding);
        view.setMinimumHeight(Forms.dp(activity, 40));
        view.setOnClickListener(clicked -> onClick.run());
        HorizontalScrollView scroll = new HorizontalScrollView(activity);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.addView(view);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.gravity = gravity;
        scroll.setLayoutParams(params);
        return scroll;
    }
}
