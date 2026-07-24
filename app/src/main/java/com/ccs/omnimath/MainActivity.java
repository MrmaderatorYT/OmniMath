package com.ccs.omnimath;

import android.os.Bundle;
import android.text.Editable;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;

import androidx.constraintlayout.widget.ConstraintLayout;
import androidx.coordinatorlayout.widget.CoordinatorLayout;

import androidx.activity.EdgeToEdge;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.DynamicColors;
import com.google.android.material.floatingactionbutton.FloatingActionButton;
import com.google.android.material.snackbar.Snackbar;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.util.ArrayList;
import java.util.List;

/**
 * Hosts the graph workspace and wires Material controls to {@link GraphView}.
 *
 * <p>The activity deliberately contains no network or rendering work. Expression submission is
 * handed to GraphView, which owns its background/native evaluation pipeline. This keeps UI events
 * predictable even while the graph is being panned or resampled.</p>
 */
public final class MainActivity extends AppCompatActivity {

    private static final String STATE_FUNCTIONS = "state_functions";
    private static final String STATE_VISIBILITY = "state_visibility";
    private static final String STATE_CALCULATOR_INPUT = "state_calculator_input";
    private static final String STATE_GRAPH_VIEWPORT = "state_graph_viewport";
    private static final String STATE_USE_DEGREES = "state_use_degrees";
    private static final String STATE_FUNCTION_LIST_EXPANDED = "state_function_list_expanded";

    private static class FunctionRow {
        final View view;
        final TextInputLayout inputLayout;
        final TextInputEditText input;
        final ImageButton visibilityBtn;
        final ImageButton removeBtn;
        int color;
        boolean isVisible;

        FunctionRow(View view, int color, boolean isVisible) {
            this.view = view;
            this.inputLayout = view.findViewById(R.id.function_input_layout);
            this.input = view.findViewById(R.id.function_input);
            this.visibilityBtn = view.findViewById(R.id.visibility_function_button);
            this.removeBtn = view.findViewById(R.id.remove_function_button);
            this.color = color;
            this.isVisible = isVisible;
        }
    }

    private GraphView graphView;
    private LinearLayout functionCardHeader;
    private android.widget.ScrollView functionScrollView;
    private ImageView functionCardToggleIcon;
    private LinearLayout functionListContainer;
    private MaterialButton addFunctionButton;
    private TextInputLayout calculatorInputLayout;
    private TextInputEditText calculatorInput;
    private TextInputEditText activeInput;
    private BottomSheetBehavior<View> calculatorSheetBehavior;
    private boolean useDegrees = false;
    private boolean isFunctionListExpanded = true;
    private final List<FunctionRow> functionRows = new ArrayList<>();
    private int colorIndex = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(
                androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM);
        super.onCreate(savedInstanceState);

        // Material You colors are generated entirely on-device. The static color resources remain
        // the accessible fallback on Android 11 and lower.
        DynamicColors.applyToActivityIfAvailable(this);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_main);

        bindViews();
        configureCalculatorSheet();
        configureInsets();
        configureTopAppBar();
        configureExpressionInputs();
        configureKeypad();

        if (savedInstanceState != null) {
            useDegrees = savedInstanceState.getBoolean(STATE_USE_DEGREES, false);
            isFunctionListExpanded = savedInstanceState.getBoolean(STATE_FUNCTION_LIST_EXPANDED, true);
            graphView.setUseDegrees(useDegrees);

            String savedFunctions = savedInstanceState.getString(STATE_FUNCTIONS, getString(R.string.default_expression));
            String savedVisibility = savedInstanceState.getString(STATE_VISIBILITY, "");
            List<String> expressions = splitExpressions(savedFunctions);
            String[] visibilityTokens = savedVisibility.isEmpty() ? new String[0] : savedVisibility.split(";");

            if (expressions.isEmpty()) {
                addFunctionInput(getString(R.string.default_expression), true, false);
            } else {
                for (int i = 0; i < expressions.size(); i++) {
                    boolean isVis = true;
                    if (i < visibilityTokens.length) {
                        isVis = Boolean.parseBoolean(visibilityTokens[i]);
                    }
                    addFunctionInput(expressions.get(i), isVis, false);
                }
            }
            calculatorInput.setText(savedInstanceState.getString(
                    STATE_CALCULATOR_INPUT, ""));
            double[] viewport = savedInstanceState.getDoubleArray(STATE_GRAPH_VIEWPORT);
            if (viewport != null && viewport.length == 4) {
                graphView.setViewportBounds(
                        viewport[0], viewport[1], viewport[2], viewport[3]);
            }
        } else {
            addFunctionInput(getString(R.string.default_expression), true, false);
        }

        // The graph has a useful first frame before the user interacts with any controls.
        plotFunctions(false);
        findViewById(R.id.main).requestFocus();
    }

    private void bindViews() {
        graphView = findViewById(R.id.graph_view);
        functionCardHeader = findViewById(R.id.function_card_header);
        functionScrollView = findViewById(R.id.function_scroll_view);
        functionCardToggleIcon = findViewById(R.id.function_card_toggle_icon);
        functionListContainer = findViewById(R.id.function_list_container);
        addFunctionButton = findViewById(R.id.add_function_button);
        calculatorInputLayout = findViewById(R.id.calculator_input_layout);
        calculatorInput = findViewById(R.id.calculator_input);
        activeInput = calculatorInput;
        
        updateFunctionListExpandedState();
        functionCardHeader.setOnClickListener(v -> {
            isFunctionListExpanded = !isFunctionListExpanded;
            updateFunctionListExpandedState();
        });
    }

    private void updateFunctionListExpandedState() {
        if (isFunctionListExpanded) {
            functionScrollView.setVisibility(View.VISIBLE);
            functionCardToggleIcon.setImageResource(R.drawable.ic_expand_less_24);
        } else {
            functionScrollView.setVisibility(View.GONE);
            functionCardToggleIcon.setImageResource(R.drawable.ic_expand_more_24);
        }
    }

    private void configureInsets() {
        View root = findViewById(R.id.main);
        MaterialToolbar topAppBar = findViewById(R.id.top_app_bar);
        LinearLayout sheetContent = findViewById(R.id.calculator_sheet_content);
        View graphContainer = findViewById(R.id.graph_container);

        final int toolbarStart = topAppBar.getPaddingStart();
        final int toolbarTop = topAppBar.getPaddingTop();
        final int toolbarEnd = topAppBar.getPaddingEnd();
        final int toolbarBottom = topAppBar.getPaddingBottom();
        final int sheetStart = sheetContent.getPaddingStart();
        final int sheetTop = sheetContent.getPaddingTop();
        final int sheetEnd = sheetContent.getPaddingEnd();
        final int sheetBottom = sheetContent.getPaddingBottom();
        final int basePeekHeight = getResources().getDimensionPixelSize(
                R.dimen.calculator_sheet_peek_height);

        ViewCompat.setOnApplyWindowInsetsListener(root, (view, windowInsets) -> {
            Insets safeSides = windowInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars()
                            | WindowInsetsCompat.Type.displayCutout());
            Insets statusBars = windowInsets.getInsets(
                    WindowInsetsCompat.Type.statusBars()
                            | WindowInsetsCompat.Type.displayCutout());
            Insets navigationBars = windowInsets.getInsets(
                    WindowInsetsCompat.Type.navigationBars());

            int peekHeight = basePeekHeight + navigationBars.bottom;

            view.setPadding(safeSides.left, 0, safeSides.right, 0);
            topAppBar.setPaddingRelative(
                    toolbarStart,
                    toolbarTop + statusBars.top,
                    toolbarEnd,
                    toolbarBottom);
            sheetContent.setPaddingRelative(
                    sheetStart,
                    sheetTop,
                    sheetEnd,
                    sheetBottom + navigationBars.bottom);

            ConstraintLayout.LayoutParams graphParams =
                    (ConstraintLayout.LayoutParams) graphContainer.getLayoutParams();
            graphParams.bottomMargin = peekHeight;
            graphContainer.setLayoutParams(graphParams);

            if (calculatorSheetBehavior != null) {
                calculatorSheetBehavior.setPeekHeight(peekHeight);
            }
            return windowInsets;
        });
        ViewCompat.requestApplyInsets(root);
    }

    private void configureTopAppBar() {
        MaterialToolbar topAppBar = findViewById(R.id.top_app_bar);
        topAppBar.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == R.id.action_reset_viewport) {
                graphView.resetViewport();
                return true;
            }
            return false;
        });
    }

    private void configureExpressionInputs() {
        graphView.setOnGraphErrorListener(message -> {
            if (!functionRows.isEmpty()) {
                functionRows.get(0).inputLayout.setError(TextUtils.isEmpty(message) ? null : message);
            }
        });

        calculatorInput.setOnFocusChangeListener((view, hasFocus) -> {
            if (hasFocus) {
                activeInput = calculatorInput;
            }
        });

        calculatorInputLayout.setEndIconOnClickListener(view -> evaluateCalculatorExpression());

        calculatorInput.setOnEditorActionListener((view, actionId, event) -> {
            if (isSubmitAction(actionId, event)) {
                evaluateCalculatorExpression();
                return true;
            }
            return false;
        });

        addFunctionButton.setOnClickListener(v -> {
            addFunctionInput("", true, true);
            functionScrollView.postDelayed(() -> functionScrollView.fullScroll(View.FOCUS_DOWN), 100);
        });
    }

    private void addFunctionInput(String initialText, boolean isVisible, boolean requestFocus) {
        View view = getLayoutInflater().inflate(R.layout.item_function_input, functionListContainer, false);
        int[] palette = graphView.getGraphPalette();
        int color = palette[colorIndex % palette.length];
        colorIndex++;

        FunctionRow row = new FunctionRow(view, color, isVisible);
        row.input.setText(initialText);
        functionRows.add(row);
        functionListContainer.addView(view);

        row.inputLayout.setStartIconTintList(android.content.res.ColorStateList.valueOf(color));
        updateVisibilityIcon(row);

        row.input.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) activeInput = row.input;
        });

        row.inputLayout.setEndIconOnClickListener(v -> plotFunctions(true));

        row.input.setOnEditorActionListener((v, actionId, event) -> {
            if (isSubmitAction(actionId, event)) {
                plotFunctions(true);
                return true;
            }
            return false;
        });

        if (requestFocus) {
            row.input.post(() -> row.input.requestFocus());
        }

        row.visibilityBtn.setOnClickListener(v -> {
            row.isVisible = !row.isVisible;
            updateVisibilityIcon(row);
            plotFunctions(false);
        });

        row.removeBtn.setOnClickListener(v -> {
            if (functionRows.size() > 1) {
                functionRows.remove(row);
                functionListContainer.removeView(view);
                if (activeInput == row.input) activeInput = null;
                updateRemoveButtonsVisibility();
                plotFunctions(false);
            }
        });

        updateRemoveButtonsVisibility();
    }

    private void updateVisibilityIcon(FunctionRow row) {
        int iconRes = row.isVisible ? R.drawable.ic_visibility_24 : R.drawable.ic_visibility_off_24;
        row.visibilityBtn.setImageResource(iconRes);
        int tint = row.isVisible 
            ? com.google.android.material.color.MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant, android.graphics.Color.GRAY)
            : com.google.android.material.color.MaterialColors.getColor(this, com.google.android.material.R.attr.colorOutline, android.graphics.Color.LTGRAY);
        row.visibilityBtn.setImageTintList(android.content.res.ColorStateList.valueOf(tint));
        row.input.setAlpha(row.isVisible ? 1.0f : 0.5f);
        row.inputLayout.setAlpha(row.isVisible ? 1.0f : 0.5f);
    }

    private void updateRemoveButtonsVisibility() {
        boolean canRemove = functionRows.size() > 1;
        for (FunctionRow row : functionRows) {
            row.removeBtn.setVisibility(canRemove ? View.VISIBLE : View.GONE);
        }
    }

    private static boolean isSubmitAction(int actionId, KeyEvent event) {
        return actionId == EditorInfo.IME_ACTION_DONE
                || (event != null
                && event.getAction() == KeyEvent.ACTION_UP
                && event.getKeyCode() == KeyEvent.KEYCODE_ENTER);
    }

    private void configureCalculatorSheet() {
        View sheet = findViewById(R.id.calculator_sheet);
        View sheetHeader = findViewById(R.id.sheet_header);
        ImageView sheetStateIcon = findViewById(R.id.sheet_state_icon);
        calculatorSheetBehavior = BottomSheetBehavior.from(sheet);
        calculatorSheetBehavior.setHideable(false);
        calculatorSheetBehavior.setSkipCollapsed(false);
        ViewCompat.setAccessibilityPaneTitle(
                sheet, getString(R.string.calculator_sheet_title));
        ViewCompat.setStateDescription(
                sheetHeader, getString(R.string.calculator_sheet_collapsed));

        sheetHeader.setOnClickListener(view -> {
            int state = calculatorSheetBehavior.getState();
            calculatorSheetBehavior.setState(
                    state == BottomSheetBehavior.STATE_EXPANDED
                            ? BottomSheetBehavior.STATE_COLLAPSED
                            : BottomSheetBehavior.STATE_EXPANDED);
        });

        calculatorSheetBehavior.addBottomSheetCallback(
                new BottomSheetBehavior.BottomSheetCallback() {
                    @Override
                    public void onStateChanged(@NonNull View bottomSheet, int newState) {
                        if (newState == BottomSheetBehavior.STATE_EXPANDED) {
                            sheetStateIcon.animate().rotation(180f).setDuration(180L).start();
                            ViewCompat.setStateDescription(
                                    sheetHeader,
                                    getString(R.string.calculator_sheet_expanded));
                        } else if (newState == BottomSheetBehavior.STATE_COLLAPSED) {
                            sheetStateIcon.animate().rotation(0f).setDuration(180L).start();
                            ViewCompat.setStateDescription(
                                    sheetHeader,
                                    getString(R.string.calculator_sheet_collapsed));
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
            boolean expanded = calculatorSheetBehavior.getState()
                    == BottomSheetBehavior.STATE_EXPANDED;
            sheetStateIcon.setRotation(expanded ? 180f : 0f);
            ViewCompat.setStateDescription(
                    sheetHeader,
                    getString(expanded
                            ? R.string.calculator_sheet_expanded
                            : R.string.calculator_sheet_collapsed));
        });

        com.google.android.material.button.MaterialButtonToggleGroup angleToggle = findViewById(R.id.angle_mode_toggle);
        angleToggle.check(useDegrees ? R.id.btn_deg : R.id.btn_rad);
        angleToggle.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (isChecked) {
                useDegrees = checkedId == R.id.btn_deg;
                graphView.setUseDegrees(useDegrees);
            }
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
                R.id.key_sqrt
        };

        View.OnClickListener tokenClickListener = view -> {
            Object tag = view.getTag();
            if (tag != null) {
                insertToken(tag.toString());
            }
        };
        for (int keyId : tokenKeyIds) {
            findViewById(keyId).setOnClickListener(tokenClickListener);
        }

        MaterialButton backspace = findViewById(R.id.key_backspace);
        backspace.setOnClickListener(view -> deletePreviousCharacter());
        backspace.setOnLongClickListener(view -> {
            clearActiveInput();
            return true;
        });
        findViewById(R.id.key_clear).setOnClickListener(view -> clearActiveInput());
        findViewById(R.id.key_equals).setOnClickListener(view -> {
            if (activeInput == calculatorInput) {
                evaluateCalculatorExpression();
            } else {
                plotFunctions(true);
            }
        });
    }

    private void insertToken(@NonNull String token) {
        TextInputEditText target = activeInput != null ? activeInput : calculatorInput;
        Editable editable = target.getText();
        if (editable == null) {
            return;
        }

        int rawStart = target.getSelectionStart();
        int rawEnd = target.getSelectionEnd();
        int start = rawStart >= 0 ? Math.min(rawStart, editable.length()) : editable.length();
        int end = rawEnd >= 0 ? Math.min(rawEnd, editable.length()) : start;
        int selectionStart = Math.min(start, end);
        int selectionEnd = Math.max(start, end);
        editable.replace(selectionStart, selectionEnd, token);
        target.setSelection(selectionStart + token.length());
        clearInputError(target);
    }

    private void deletePreviousCharacter() {
        TextInputEditText target = activeInput != null ? activeInput : calculatorInput;
        Editable editable = target.getText();
        if (editable == null || editable.length() == 0) {
            return;
        }

        int rawStart = target.getSelectionStart();
        int rawEnd = target.getSelectionEnd();
        int start = rawStart >= 0 ? Math.min(rawStart, editable.length()) : editable.length();
        int end = rawEnd >= 0 ? Math.min(rawEnd, editable.length()) : start;
        int selectionStart = Math.min(start, end);
        int selectionEnd = Math.max(start, end);

        if (selectionStart != selectionEnd) {
            editable.delete(selectionStart, selectionEnd);
        } else if (selectionStart > 0) {
            int previousCodePoint = Character.offsetByCodePoints(editable, selectionStart, -1);
            editable.delete(previousCodePoint, selectionStart);
        }
    }

    private void clearActiveInput() {
        TextInputEditText target = activeInput != null ? activeInput : calculatorInput;
        target.setText("");
        clearInputError(target);
    }

    private void clearInputError(TextInputEditText target) {
        if (target == calculatorInput) {
            calculatorInputLayout.setError(null);
        } else if (target != null) {
            for (FunctionRow row : functionRows) {
                if (row.input == target) {
                    row.inputLayout.setError(null);
                    break;
                }
            }
        }
    }

    private void evaluateCalculatorExpression() {
        String expression = textOf(calculatorInput).trim();
        if (TextUtils.isEmpty(expression)) {
            calculatorInputLayout.setError(getString(R.string.function_required_error));
            return;
        }

        try {
            // Replace visual operators if user typed them manually
            expression = expression.replace("×", "*").replace("÷", "/").replace("−", "-");

            // Auto-close missing parentheses
            int openParens = 0;
            int closeParens = 0;
            for (int i = 0; i < expression.length(); i++) {
                char c = expression.charAt(i);
                if (c == '(') openParens++;
                else if (c == ')') closeParens++;
            }
            StringBuilder exprBuilder = new StringBuilder(expression);
            while (openParens > closeParens) {
                exprBuilder.append(")");
                closeParens++;
            }
            expression = exprBuilder.toString();

            double result = ExpressionEvaluator.evaluate(expression, useDegrees);
            String resStr = String.valueOf(result);
            if (resStr.endsWith(".0")) {
                resStr = resStr.substring(0, resStr.length() - 2);
            }
            calculatorInput.setText(resStr);
            calculatorInput.setSelection(resStr.length());
            calculatorInputLayout.setError(null);
        } catch (Exception e) {
            calculatorInputLayout.setError(getString(R.string.function_required_error));
        }
    }

    private void plotFunctions(boolean hideKeyboard) {
        List<GraphView.PlotDef> plots = new ArrayList<>();
        TextInputLayout firstLayout = null;
        boolean hasText = false;

        for (FunctionRow row : functionRows) {
            row.inputLayout.setError(null);
            if (firstLayout == null) firstLayout = row.inputLayout;

            String text = textOf(row.input).trim();
            if (!text.isEmpty()) {
                hasText = true;
                if (row.isVisible) {
                    plots.add(new GraphView.PlotDef(text, row.color));
                }
            }
        }

        if (!hasText && firstLayout != null) {
            firstLayout.setError(getString(R.string.function_required_error));
            return;
        }

        graphView.setPlots(plots);
        if (hideKeyboard) {
            hideSoftKeyboard();
            if (activeInput != null && activeInput != calculatorInput) {
                activeInput.clearFocus();
            }
        }
    }

    @NonNull
    private static String textOf(TextInputEditText input) {
        Editable text = input.getText();
        return text == null ? "" : text.toString();
    }

    @NonNull
    private static List<String> splitExpressions(@NonNull String source) {
        String[] candidates = source.split("[;\\n]+");
        List<String> expressions = new ArrayList<>(candidates.length);
        for (String candidate : candidates) {
            String expression = candidate.trim();
            if (!expression.isEmpty()) {
                expressions.add(expression);
            }
        }
        return expressions;
    }

    private void hideSoftKeyboard() {
        View focusedView = getCurrentFocus();
        if (focusedView == null) {
            return;
        }
        InputMethodManager inputMethodManager = getSystemService(InputMethodManager.class);
        if (inputMethodManager != null) {
            inputMethodManager.hideSoftInputFromWindow(focusedView.getWindowToken(), 0);
        }
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        List<String> exprs = new ArrayList<>();
        List<String> visibilities = new ArrayList<>();
        for (FunctionRow row : functionRows) {
            exprs.add(textOf(row.input));
            visibilities.add(String.valueOf(row.isVisible));
        }
        outState.putString(STATE_FUNCTIONS, TextUtils.join(";", exprs));
        outState.putString(STATE_VISIBILITY, TextUtils.join(";", visibilities));
        outState.putString(STATE_CALCULATOR_INPUT, textOf(calculatorInput));
        outState.putDoubleArray(STATE_GRAPH_VIEWPORT, graphView.getViewportBounds());
        outState.putBoolean(STATE_USE_DEGREES, useDegrees);
        outState.putBoolean(STATE_FUNCTION_LIST_EXPANDED, isFunctionListExpanded);
        super.onSaveInstanceState(outState);
    }
}
