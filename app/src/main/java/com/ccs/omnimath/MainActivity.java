package com.ccs.omnimath;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.graphics.Bitmap;
import android.net.Uri;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.HorizontalScrollView;
import android.widget.TableLayout;
import android.widget.TableRow;
import android.widget.TextView;

import androidx.constraintlayout.widget.ConstraintLayout;

import androidx.activity.EdgeToEdge;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.color.DynamicColors;
import com.google.android.material.snackbar.Snackbar;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.slider.Slider;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Locale;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Hosts the graph workspace and wires Material controls to {@link GraphView}.
 *
 * <p>The activity deliberately contains no network or rendering work. Expression submission is
 * handed to GraphView, which owns its background/native evaluation pipeline. This keeps UI events
 * predictable even while the graph is being panned or resampled.</p>
 */
public final class MainActivity extends AppCompatActivity {

    private static final long LIVE_RENDER_DEBOUNCE_MS = 140L;
    private static final Pattern PARAMETER_PATTERN = Pattern.compile(
            "(?<![A-Za-z0-9_])([A-Za-z])(?![A-Za-z0-9_])");
    private static final Pattern LEFT_EXPLICIT_PATTERN = Pattern.compile(
            "(?i)^\\s*y\\s*=\\s*(.+)$");
    private static final Pattern RIGHT_EXPLICIT_PATTERN = Pattern.compile(
            "(?i)^\\s*(.+)\\s*=\\s*y\\s*$");
    private static final Pattern X_TOKEN_PATTERN = Pattern.compile(
            "(?i)(?<![A-Za-z0-9_])x(?![A-Za-z0-9_])");
    private static final Pattern PARENTHESIZED_X_PATTERN = Pattern.compile(
            "(?i)\\(\\s*x\\s*\\)");
    private static final String SCALED_X_PLACEHOLDER = "__OMNI_SCALED_X__";

    private static final String STATE_FUNCTIONS = "state_functions";
    private static final String STATE_VISIBILITY = "state_visibility";
    private static final String STATE_CALCULATOR_INPUT = "state_calculator_input";
    private static final String STATE_GRAPH_VIEWPORT = "state_graph_viewport";
    private static final String STATE_USE_DEGREES = "state_use_degrees";
    private static final String STATE_FUNCTION_LIST_EXPANDED = "state_function_list_expanded";
    private static final String STATE_PARAMETERS = "state_parameters";
    private static final String STATE_ACTIVE_MODE = "state_active_mode";
    private static final String STATE_TABLE_STEP = "state_table_step";
    private static final String STATE_ANALYSIS_ENABLED = "state_analysis_enabled";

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
    private SurfaceGraphView surfaceGraphView;
    private HorizontalScrollView tableScroll;
    private TableLayout valueTable;
    private MaterialButtonToggleGroup viewModeToggle;
    private MaterialButtonToggleGroup tableStepToggle;
    private MaterialSwitch analysisSwitch;
    private View parameterCard;
    private LinearLayout parameterContainer;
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
    private final double[] parameterValues = new double[26];
    private int displayedParameterMask;
    private final Handler liveRenderHandler = new Handler(Looper.getMainLooper());
    private final Runnable liveRenderRunnable = () -> plotFunctions(false);
    private final ExecutorService tableWorker = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "OmniMath-TableWorker");
        thread.setPriority(Thread.NORM_PRIORITY);
        return thread;
    });
    private long tableRevision;
    private int activeMode = R.id.mode_graph;
    private double tableStep = 0.5;
    private boolean analysisEnabled = true;
    private boolean suppressLiveRendering;
    @Nullable private FunctionRow directManipulationRow;
    @Nullable private String directManipulationSource;
    private Bitmap pendingExport;
    private final ActivityResultLauncher<String> exportLauncher = registerForActivityResult(
            new ActivityResultContracts.CreateDocument("image/png"), this::writeExportImage);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(
                androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM);
        super.onCreate(savedInstanceState);
        Arrays.fill(parameterValues, 1.0);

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
        configureWorkspaceModes();
        configureKeypad();

        if (savedInstanceState != null) {
            double[] savedParameters = savedInstanceState.getDoubleArray(STATE_PARAMETERS);
            if (savedParameters != null && savedParameters.length == parameterValues.length) {
                System.arraycopy(savedParameters, 0, parameterValues, 0, parameterValues.length);
            }
            activeMode = savedInstanceState.getInt(STATE_ACTIVE_MODE, R.id.mode_graph);
            tableStep = savedInstanceState.getDouble(STATE_TABLE_STEP, 0.5);
            analysisEnabled = savedInstanceState.getBoolean(STATE_ANALYSIS_ENABLED, true);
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
        analysisSwitch.setChecked(analysisEnabled);
        graphView.setAnalysisEnabled(analysisEnabled);
        tableStepToggle.check(tableStep == 1.0 ? R.id.table_step_one : R.id.table_step_half);
        viewModeToggle.check(activeMode);
        findViewById(R.id.main).requestFocus();
    }

    private void bindViews() {
        graphView = findViewById(R.id.graph_view);
        surfaceGraphView = findViewById(R.id.surface_graph_view);
        tableScroll = findViewById(R.id.table_scroll_horizontal);
        valueTable = findViewById(R.id.value_table);
        viewModeToggle = findViewById(R.id.view_mode_toggle);
        tableStepToggle = findViewById(R.id.table_step_toggle);
        analysisSwitch = findViewById(R.id.analysis_switch);
        parameterCard = findViewById(R.id.parameter_card);
        parameterContainer = findViewById(R.id.parameter_container);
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
            if (item.getItemId() == R.id.action_export) {
                showExportPreview();
                return true;
            }
            return false;
        });
    }

    private void configureWorkspaceModes() {
        graphView.setOnAnalysisPointListener((label, x, y) -> Snackbar.make(
                graphView,
                String.format(Locale.US, "%s  (%.6g, %.6g)", label, x, y),
                Snackbar.LENGTH_LONG).show());

        graphView.setOnDirectManipulationListener(
                new GraphView.OnDirectManipulationListener() {
                    @Override
                    public void onManipulationStarted(int plotIndex, @NonNull String source) {
                        liveRenderHandler.removeCallbacks(liveRenderRunnable);
                        directManipulationRow = visibleFunctionRowAt(plotIndex);
                        directManipulationSource = directManipulationRow == null
                                ? source
                                : textOf(directManipulationRow.input).trim();
                        Snackbar.make(
                                graphView,
                                R.string.direct_manipulation_hint,
                                Snackbar.LENGTH_SHORT).show();
                    }

                    @Override
                    public void onManipulationChanged(
                            int plotIndex,
                            double xScale,
                            double yOffset,
                            boolean finished) {
                        FunctionRow row = directManipulationRow;
                        String source = directManipulationSource;
                        if (row == null || source == null) {
                            if (finished) graphView.clearDirectManipulationPreview();
                            return;
                        }
                        String transformed = transformExplicitExpression(
                                source, xScale, yOffset);
                        suppressLiveRendering = true;
                        row.input.setText(transformed);
                        row.input.setSelection(transformed.length());
                        suppressLiveRendering = false;
                        if (finished) {
                            plotFunctions(false);
                            directManipulationRow = null;
                            directManipulationSource = null;
                        }
                    }
                });

        analysisSwitch.setOnCheckedChangeListener((button, checked) -> {
            analysisEnabled = checked;
            graphView.setAnalysisEnabled(checked);
        });

        viewModeToggle.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked) return;
            activeMode = checkedId;
            graphView.setVisibility(checkedId == R.id.mode_graph ? View.VISIBLE : View.GONE);
            analysisSwitch.setVisibility(
                    checkedId == R.id.mode_graph ? View.VISIBLE : View.GONE);
            tableScroll.setVisibility(checkedId == R.id.mode_table ? View.VISIBLE : View.GONE);
            tableStepToggle.setVisibility(checkedId == R.id.mode_table ? View.VISIBLE : View.GONE);
            surfaceGraphView.setVisibility(checkedId == R.id.mode_3d ? View.VISIBLE : View.GONE);
            if (checkedId == R.id.mode_table) {
                populateValueTable();
            } else if (checkedId == R.id.mode_3d) {
                update3dSurfaces();
            }
        });

        tableStepToggle.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked) return;
            tableStep = checkedId == R.id.table_step_one ? 1.0 : 0.5;
            if (activeMode == R.id.mode_table) populateValueTable();
        });

        findViewById(R.id.scanner_fab).setOnClickListener(view -> Snackbar.make(
                view, R.string.scanner_offline_hint, Snackbar.LENGTH_LONG).show());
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

        row.input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (!suppressLiveRendering) scheduleLivePlot();
            }
            @Override public void afterTextChanged(Editable s) {}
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
                if (activeMode == R.id.mode_table) populateValueTable();
                if (activeMode == R.id.mode_3d) update3dSurfaces();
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
                    plots.add(new GraphView.PlotDef(text, row.color, parameterValues));
                }
            }
        }

        if (!hasText && firstLayout != null) {
            firstLayout.setError(getString(R.string.function_required_error));
            graphView.clearPlots();
            updateParameterControls();
            return;
        }

        graphView.setPlots(plots);
        updateParameterControls();
        if (activeMode == R.id.mode_table) populateValueTable();
        if (activeMode == R.id.mode_3d) update3dSurfaces();
        if (hideKeyboard) {
            hideSoftKeyboard();
            if (activeInput != null && activeInput != calculatorInput) {
                activeInput.clearFocus();
            }
        }
    }

    private void scheduleLivePlot() {
        liveRenderHandler.removeCallbacks(liveRenderRunnable);
        liveRenderHandler.postDelayed(liveRenderRunnable, LIVE_RENDER_DEBOUNCE_MS);
    }

    @Nullable
    private FunctionRow visibleFunctionRowAt(int visibleIndex) {
        int index = 0;
        for (FunctionRow row : functionRows) {
            if (!row.isVisible || textOf(row.input).trim().isEmpty()) continue;
            if (index == visibleIndex) return row;
            ++index;
        }
        return null;
    }

    @NonNull
    static String transformExplicitExpression(
            @NonNull String source, double xScale, double yOffset) {
        String trimmed = source.trim();
        Matcher left = LEFT_EXPLICIT_PATTERN.matcher(trimmed);
        Matcher right = RIGHT_EXPLICIT_PATTERN.matcher(trimmed);
        String expression;
        boolean includeYEquals;
        if (left.matches()) {
            expression = left.group(1).trim();
            includeYEquals = true;
        } else if (right.matches()) {
            expression = right.group(1).trim();
            includeYEquals = true;
        } else {
            expression = trimmed;
            includeYEquals = false;
        }

        if (Math.abs(xScale - 1.0) > 5.0e-4) {
            String replacement = "(" + formatDirectValue(xScale) + "*x)";
            expression = PARENTHESIZED_X_PATTERN.matcher(expression)
                    .replaceAll(SCALED_X_PLACEHOLDER);
            expression = X_TOKEN_PATTERN.matcher(expression)
                    .replaceAll(Matcher.quoteReplacement(replacement));
            expression = expression.replace(SCALED_X_PLACEHOLDER, replacement);
        }
        if (Math.abs(yOffset) > 5.0e-4) {
            String offset = formatDirectValue(Math.abs(yOffset));
            expression += yOffset >= 0.0 ? "+" + offset : "-" + offset;
        }
        return includeYEquals ? "y=" + expression : expression;
    }

    @NonNull
    private static String formatDirectValue(double value) {
        if (Math.abs(value) < 5.0e-4) return "0";
        String formatted = String.format(Locale.US, "%.3f", value);
        int end = formatted.length();
        while (end > 0 && formatted.charAt(end - 1) == '0') --end;
        if (end > 0 && formatted.charAt(end - 1) == '.') --end;
        return formatted.substring(0, end);
    }

    private void updateParameterControls() {
        int mask = 0;
        for (FunctionRow row : functionRows) {
            if (!row.isVisible) continue;
            String source = textOf(row.input);
            int equals = source.indexOf('=');
            Matcher matcher = PARAMETER_PATTERN.matcher(source);
            while (matcher.find()) {
                char name = Character.toLowerCase(matcher.group(1).charAt(0));
                if (name == 'x' || name == 'y' || name == 't' || name == 'e') continue;
                if ((name == 'r' || name == 'z') && equals >= 0 && matcher.start() < equals) {
                    continue;
                }
                mask |= 1 << (name - 'a');
            }
        }
        if (mask == displayedParameterMask) return;
        displayedParameterMask = mask;
        parameterContainer.removeAllViews();
        parameterCard.setVisibility(mask == 0 ? View.GONE : View.VISIBLE);
        for (int index = 0; index < 26; ++index) {
            if ((mask & (1 << index)) == 0) continue;
            addParameterSlider(index);
        }
    }

    private void addParameterSlider(int parameterIndex) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setOrientation(LinearLayout.HORIZONTAL);

        TextView name = new TextView(this);
        name.setText(String.valueOf((char) ('a' + parameterIndex)));
        name.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleMedium);
        name.setGravity(android.view.Gravity.CENTER);
        row.addView(name, new LinearLayout.LayoutParams(dp(32), dp(48)));

        Slider slider = new Slider(this);
        slider.setValueFrom(-10f);
        slider.setValueTo(10f);
        slider.setStepSize(0.1f);
        slider.setValue((float) parameterValues[parameterIndex]);
        LinearLayout.LayoutParams sliderParams = new LinearLayout.LayoutParams(0, dp(48), 1f);
        row.addView(slider, sliderParams);

        TextView value = new TextView(this);
        value.setGravity(android.view.Gravity.CENTER_VERTICAL | android.view.Gravity.END);
        value.setText(String.format(Locale.US, "%.1f", parameterValues[parameterIndex]));
        row.addView(value, new LinearLayout.LayoutParams(dp(52), dp(48)));

        slider.addOnChangeListener((control, newValue, fromUser) -> {
            parameterValues[parameterIndex] = newValue;
            value.setText(String.format(Locale.US, "%.1f", newValue));
            if (fromUser) plotFunctions(false);
        });
        parameterContainer.addView(row);
    }

    private void update3dSurfaces() {
        List<SurfaceGraphView.SurfaceDef> surfaces = new ArrayList<>();
        for (FunctionRow row : functionRows) {
            String source = textOf(row.input).trim();
            if (row.isVisible && isSurfaceExpression(source)) {
                surfaces.add(new SurfaceGraphView.SurfaceDef(
                        source, row.color, parameterValues));
            }
        }
        surfaceGraphView.setSurfaces(surfaces, useDegrees);
    }

    static boolean isSurfaceExpression(@NonNull String source) {
        int equals = source.indexOf('=');
        return equals >= 0 && source.substring(0, equals).trim().equalsIgnoreCase("z");
    }

    private void populateValueTable() {
        final long revision = ++tableRevision;
        List<String> expressions = new ArrayList<>();
        for (FunctionRow row : functionRows) {
            String source = textOf(row.input).trim();
            if (row.isVisible && !source.isEmpty()) expressions.add(source);
        }
        double[] parameters = parameterValues.clone();
        boolean degrees = useDegrees;
        double step = tableStep;
        tableWorker.execute(() -> {
            TableData data = buildTableData(expressions, parameters, degrees, step);
            runOnUiThread(() -> {
                if (revision == tableRevision && !isFinishing()) showTableData(data);
            });
        });
    }

    @NonNull
    private static TableData buildTableData(
            List<String> expressions, double[] parameters, boolean useDegrees, double step) {
        List<MathEngine.CompiledExpression> compiled = new ArrayList<>();
        List<String> headers = new ArrayList<>();
        List<Integer> components = new ArrayList<>();
        try {
            for (String source : expressions) {
                try {
                    MathEngine.CompiledExpression expression = MathEngine.compile(source);
                    int kind = expression.getKind();
                    if (kind == MathEngine.KIND_SURFACE || kind == MathEngine.KIND_IMPLICIT
                            || kind == MathEngine.KIND_INEQUALITY_IMPLICIT) {
                        expression.close();
                        continue;
                    }
                    compiled.add(expression);
                    headers.add(source);
                    components.add(0);
                    if (kind == MathEngine.KIND_PARAMETRIC) {
                        compiled.add(expression);
                        headers.set(headers.size() - 1, source + " · x(t)");
                        headers.add(source + " · y(t)");
                        components.add(1);
                    }
                } catch (RuntimeException ignored) {
                    // Live typing can temporarily produce an incomplete expression.
                }
            }
            List<String[]> rows = new ArrayList<>();
            for (double x = -10.0; x <= 10.000001; x += step) {
                String[] row = new String[headers.size() + 1];
                row[0] = formatTableNumber(x);
                for (int column = 0; column < compiled.size(); ++column) {
                    MathEngine.CompiledExpression expression = compiled.get(column);
                    double value = expression.evaluate(
                            x, 0.0, x, parameters, useDegrees, components.get(column));
                    row[column + 1] = formatTableNumber(value);
                }
                rows.add(row);
            }
            return new TableData(headers, rows);
        } finally {
            // Parametric expressions appear twice in the list, so close each handle once.
            List<MathEngine.CompiledExpression> closed = new ArrayList<>();
            for (MathEngine.CompiledExpression expression : compiled) {
                if (!closed.contains(expression)) {
                    expression.close();
                    closed.add(expression);
                }
            }
        }
    }

    private void showTableData(@NonNull TableData data) {
        valueTable.removeAllViews();
        TableRow header = new TableRow(this);
        header.addView(tableCell(getString(R.string.table_x), true));
        for (String title : data.headers) header.addView(tableCell(title, true));
        valueTable.addView(header);
        if (data.headers.isEmpty()) {
            TableRow empty = new TableRow(this);
            empty.addView(tableCell(getString(R.string.table_empty), false));
            valueTable.addView(empty);
            return;
        }
        for (String[] values : data.rows) {
            TableRow row = new TableRow(this);
            for (String value : values) row.addView(tableCell(value, false));
            valueTable.addView(row);
        }
    }

    @NonNull
    private TextView tableCell(String value, boolean header) {
        TextView cell = new TextView(this);
        cell.setText(value);
        cell.setPadding(dp(14), dp(10), dp(14), dp(10));
        cell.setGravity(android.view.Gravity.CENTER);
        cell.setSingleLine(true);
        cell.setTextAppearance(header
                ? com.google.android.material.R.style.TextAppearance_Material3_TitleSmall
                : com.google.android.material.R.style.TextAppearance_Material3_BodyMedium);
        if (header) {
            cell.setBackgroundColor(com.google.android.material.color.MaterialColors.getColor(
                    cell, com.google.android.material.R.attr.colorSurfaceVariant));
        }
        return cell;
    }

    @NonNull
    private static String formatTableNumber(double value) {
        if (!Double.isFinite(value)) return "—";
        if (Math.abs(value) < 1e-12) value = 0.0;
        return String.format(Locale.US, "%.8g", value);
    }

    private void showExportPreview() {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(24), dp(8), dp(24), 0);

        ImageView preview = new ImageView(this);
        preview.setAdjustViewBounds(true);
        preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        content.addView(preview, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(280)));

        TextView zoomLabel = new TextView(this);
        zoomLabel.setPadding(0, dp(12), 0, 0);
        content.addView(zoomLabel);
        Slider zoomSlider = new Slider(this);
        zoomSlider.setValueFrom(50f);
        zoomSlider.setValueTo(300f);
        zoomSlider.setStepSize(10f);
        zoomSlider.setValue(100f);
        content.addView(zoomSlider);

        LinearLayout toggles = new LinearLayout(this);
        toggles.setOrientation(LinearLayout.VERTICAL);
        LinearLayout toggleRowOne = new LinearLayout(this);
        toggleRowOne.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout toggleRowTwo = new LinearLayout(this);
        toggleRowTwo.setOrientation(LinearLayout.HORIZONTAL);
        MaterialCheckBox grid = exportCheckBox(R.string.export_grid, true);
        MaterialCheckBox axes = exportCheckBox(R.string.export_axes, true);
        MaterialCheckBox labels = exportCheckBox(R.string.export_labels, true);
        MaterialCheckBox points = exportCheckBox(R.string.export_points, true);
        toggleRowOne.addView(grid, new LinearLayout.LayoutParams(0, dp(48), 1f));
        toggleRowOne.addView(axes, new LinearLayout.LayoutParams(0, dp(48), 1f));
        toggleRowTwo.addView(labels, new LinearLayout.LayoutParams(0, dp(48), 1f));
        toggleRowTwo.addView(points, new LinearLayout.LayoutParams(0, dp(48), 1f));
        toggles.addView(toggleRowOne);
        toggles.addView(toggleRowTwo);
        content.addView(toggles);

        Bitmap[] previewBitmap = new Bitmap[1];
        Runnable refresh = () -> {
            zoomLabel.setText(getString(R.string.export_zoom, Math.round(zoomSlider.getValue())));
            Bitmap next = renderExportBitmap(
                    640, zoomSlider.getValue() / 100f,
                    grid.isChecked(), axes.isChecked(), labels.isChecked(), points.isChecked());
            preview.setImageBitmap(next);
            if (previewBitmap[0] != null && previewBitmap[0] != next) previewBitmap[0].recycle();
            previewBitmap[0] = next;
        };
        zoomSlider.addOnChangeListener((slider, value, fromUser) -> refresh.run());
        grid.setOnCheckedChangeListener((button, checked) -> refresh.run());
        axes.setOnCheckedChangeListener((button, checked) -> refresh.run());
        labels.setOnCheckedChangeListener((button, checked) -> refresh.run());
        points.setOnCheckedChangeListener((button, checked) -> refresh.run());
        refresh.run();

        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.export_title)
                .setView(content)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.export_save, (dialog, which) -> {
                    if (pendingExport != null) pendingExport.recycle();
                    pendingExport = renderExportBitmap(
                            2048, zoomSlider.getValue() / 100f,
                            grid.isChecked(), axes.isChecked(), labels.isChecked(), points.isChecked());
                    exportLauncher.launch("OmniMath-graph.png");
                })
                .setOnDismissListener(dialog -> {
                    preview.setImageDrawable(null);
                    if (previewBitmap[0] != null) previewBitmap[0].recycle();
                })
                .show();
    }

    @NonNull
    private MaterialCheckBox exportCheckBox(int text, boolean checked) {
        MaterialCheckBox checkBox = new MaterialCheckBox(this);
        checkBox.setText(text);
        checkBox.setChecked(checked);
        return checkBox;
    }

    @NonNull
    private Bitmap renderExportBitmap(
            int size, float zoom, boolean grid, boolean axes, boolean labels,
            boolean points) {
        if (activeMode == R.id.mode_3d) {
            return surfaceGraphView.createExportBitmap(size, zoom);
        }
        return graphView.createExportBitmap(size, zoom, grid, axes, labels, points);
    }

    private void writeExportImage(@Nullable Uri uri) {
        Bitmap bitmap = pendingExport;
        pendingExport = null;
        if (uri == null || bitmap == null) {
            if (bitmap != null) bitmap.recycle();
            return;
        }
        try (java.io.OutputStream output = getContentResolver().openOutputStream(uri)) {
            if (output == null) throw new java.io.IOException("Unable to open output file");
            PngExporter.write300Dpi(bitmap, output);
            Snackbar.make(graphView, R.string.export_success, Snackbar.LENGTH_LONG).show();
        } catch (java.io.IOException exception) {
            Snackbar.make(graphView, R.string.export_failed, Snackbar.LENGTH_LONG).show();
        } finally {
            bitmap.recycle();
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private static final class TableData {
        final List<String> headers;
        final List<String[]> rows;

        TableData(List<String> headers, List<String[]> rows) {
            this.headers = headers;
            this.rows = rows;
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
        outState.putDoubleArray(STATE_PARAMETERS, parameterValues.clone());
        outState.putInt(STATE_ACTIVE_MODE, activeMode);
        outState.putDouble(STATE_TABLE_STEP, tableStep);
        outState.putBoolean(STATE_ANALYSIS_ENABLED, analysisEnabled);
        super.onSaveInstanceState(outState);
    }

    @Override
    protected void onDestroy() {
        liveRenderHandler.removeCallbacksAndMessages(null);
        ++tableRevision;
        tableWorker.shutdownNow();
        if (pendingExport != null) {
            pendingExport.recycle();
            pendingExport = null;
        }
        super.onDestroy();
    }
}
