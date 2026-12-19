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
import android.widget.ScrollView;
import android.text.InputType;
import android.os.SystemClock;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;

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
    private ProjectStore projectStore;
    private ScannerController scannerController;
    private boolean traceEnabled;
    private double tableFrom = -10, tableTo = 10;
    private String customTableX = "";
    private final double[] animationPosition = new double[26];
    private final double[] animationMin = new double[26], animationMax = new double[26],
            animationStep = new double[26], animationSpeed = new double[26];
    private final boolean[] animationLoop = new boolean[26], animationRunning = new boolean[26];
    private final Slider[] parameterSliders = new Slider[26];
    private final MaterialButton[] animationButtons = new MaterialButton[26];
    private long lastAnimationTime;
    private final Handler animationHandler = new Handler(Looper.getMainLooper());
    private final Runnable animationTick = new Runnable() {
        @Override public void run() {
            long now = SystemClock.uptimeMillis();
            double elapsed = Math.min(0.25, (now-lastAnimationTime)/1000.0);
            lastAnimationTime = now;
            boolean active = false;
            for (int i=0;i<26;i++) {
                if (!animationRunning[i] || (displayedParameterMask & (1<<i)) == 0) continue;
                active = true;
                double next = animationPosition[i] + animationSpeed[i]*elapsed;
                if (next > animationMax[i]) {
                    if (animationLoop[i]) next = animationMin[i] + (next-animationMin[i]) % (animationMax[i]-animationMin[i]);
                    else { next = animationMax[i]; animationRunning[i] = false;
                        if (animationButtons[i] != null) animationButtons[i].setText("▶"); }
                }
                animationPosition[i] = next;
                double quantized=Math.max(animationMin[i],Math.min(animationMax[i],animationMin[i]
                        + Math.round((next-animationMin[i])/animationStep[i])*animationStep[i]));
                parameterValues[i] = quantized;
                if (parameterSliders[i] != null) parameterSliders[i].setValue((float) quantized);
            }
            if (active) { plotFunctions(false); animationHandler.postDelayed(this, 80); }
        }
    };
    private String pendingTextExport;
    private final ActivityResultLauncher<String> projectExportLauncher = registerForActivityResult(
            new ActivityResultContracts.CreateDocument("application/json"), this::writeTextExport);
    private final ActivityResultLauncher<String> csvExportLauncher = registerForActivityResult(
            new ActivityResultContracts.CreateDocument("text/csv"), this::writeTextExport);
    private final ActivityResultLauncher<String[]> projectImportLauncher = registerForActivityResult(
            new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri == null) return;
                tableWorker.execute(() -> {
                    try (InputStream input = getContentResolver().openInputStream(uri)) {
                        if (input == null) throw new java.io.IOException("Cannot read project");
                        JSONObject project = ProjectStore.read(input);
                        runOnUiThread(() -> restoreProject(project));
                    } catch (Exception error) { runOnUiThread(() -> showMessage(error.getMessage())); }
                });
            });
    private final ActivityResultLauncher<String> exportLauncher = registerForActivityResult(
            new ActivityResultContracts.CreateDocument("image/png"), this::writeExportImage);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(
                androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM);
        super.onCreate(savedInstanceState);
        Arrays.fill(parameterValues, 1.0);
        Arrays.fill(animationMin, -10); Arrays.fill(animationMax, 10);
        Arrays.fill(animationStep, 0.1); Arrays.fill(animationSpeed, 1);
        Arrays.fill(animationLoop, true);
        projectStore = new ProjectStore(this);
        scannerController = new ScannerController(this, sources -> {
            for (String source : sources) {
                if (functionRows.size() >= 12) break;
                if (functionRows.size() == 1 && textOf(functionRows.get(0).input).trim().isEmpty())
                    functionRows.get(0).input.setText(source);
                else addFunctionInput(source, true, false);
            }
            plotFunctions(false);
        });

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
            pendingTextExport=savedInstanceState.getString("pending_text_export");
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
        if (savedInstanceState != null && savedInstanceState.containsKey("project_snapshot")) {
            try { restoreProject(new JSONObject(savedInstanceState.getString("project_snapshot"))); }
            catch (Exception error) { showMessage(error.getMessage()); }
        }
        if (savedInstanceState == null) {
            try { restoreProject(projectStore.load("_autosave")); }
            catch (Exception ignored) { /* First launch has no autosave. */ }
        }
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
            int id = item.getItemId();
            if (id == R.id.action_projects) { showProjects(); return true; }
            if (id == R.id.action_project_import) { projectImportLauncher.launch(new String[]{"application/json", "text/plain"}); return true; }
            if (id == R.id.action_project_export) {
                pendingTextExport = snapshotProject().toString();
                projectExportLauncher.launch("OmniMath-project.json"); return true;
            }
            if (id == R.id.action_trace) {
                traceEnabled = !traceEnabled; item.setChecked(traceEnabled);
                graphView.setTraceEnabled(traceEnabled);
                viewModeToggle.check(R.id.mode_graph); return true;
            }
            if (id == R.id.action_study) { showStudyTools(); return true; }
            if (id == R.id.action_clear_study) { graphView.clearCalculusOverlay(); return true; }
            if (id == R.id.action_table_settings) { showTableSettings(); return true; }
            if (id == R.id.action_csv) { exportCsv(); return true; }
            if (id == R.id.action_3d_settings) { showSurfaceSettings(); return true; }
            if (item.getItemId() == R.id.action_reset_viewport) {
                graphView.resetViewport();
                surfaceGraphView.resetCamera();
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

        findViewById(R.id.scanner_fab).setOnClickListener(view -> scannerController.open());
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
            if (functionRows.size() >= 12) { showMessage("Maximum 12 functions"); return; }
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
            // "sin(" and "pi" are typeset as one unit, so the keypad removes them as one.
            editable.delete(MathFormula.deletionStart(editable, selectionStart), selectionStart);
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
        if (expression.isEmpty()) {
            calculatorInputLayout.setError(getString(R.string.calculator_empty_error));
            return;
        }

        // Same compiler as the graphs, so every function that plots also calculates.
        try (MathEngine.CompiledExpression compiled =
                     MathEngine.compile(closeOpenParentheses(expression))) {
            if (compiled.getKind() != MathEngine.KIND_EXPLICIT) {
                calculatorInputLayout.setError(getString(R.string.calculator_expression_error));
                return;
            }
            String variable = firstFreeVariable(
                    compiled.getCoordinateMask(), compiled.getVariableMask());
            if (variable != null) {
                calculatorInputLayout.setError(
                        getString(R.string.calculator_variable_error, variable));
                return;
            }
            double result = compiled.evaluate(0.0, 0.0, 0.0, null, useDegrees, 0);
            if (!Double.isFinite(result)) {
                calculatorInputLayout.setError(getString(R.string.calculator_undefined_error));
                return;
            }
            String text = formatCalculatorResult(result);
            calculatorInput.setText(text);
            calculatorInput.setSelection(text.length());
            calculatorInputLayout.setError(null);
        } catch (RuntimeException error) {
            String detail = error.getMessage();
            calculatorInputLayout.setError(TextUtils.isEmpty(detail)
                    ? getString(R.string.calculator_expression_error) : detail);
        }
    }

    /** Appends the closing parentheses a keypad user has not typed yet, e.g. {@code sin(30}. */
    @NonNull
    static String closeOpenParentheses(@NonNull String expression) {
        int open = 0;
        for (int i = 0; i < expression.length(); i++) {
            char c = expression.charAt(i);
            if (c == '(') open++;
            else if (c == ')') open--;
        }
        if (open <= 0) return expression;
        StringBuilder builder = new StringBuilder(expression);
        while (open-- > 0) builder.append(')');
        return builder.toString();
    }

    /**
     * Names the first variable that keeps an expression from being a plain number, or returns
     * {@code null}. Masks are those of {@link MathEngine.CompiledExpression}.
     */
    @Nullable
    static String firstFreeVariable(int coordinateMask, int parameterMask) {
        if ((coordinateMask & MathEngine.COORDINATE_X) != 0) return "x";
        if ((coordinateMask & MathEngine.COORDINATE_Y) != 0) return "y";
        if ((coordinateMask & MathEngine.COORDINATE_T) != 0) return "t";
        if (parameterMask == 0) return null;
        return String.valueOf((char) ('a' + Integer.numberOfTrailingZeros(parameterMask)));
    }

    /**
     * Formats a finite result with at most 12 significant digits. The text stays valid input
     * for the expression compiler, so a result can be used in the next calculation.
     */
    @NonNull
    static String formatCalculatorResult(double value) {
        if (value == 0.0) return "0";
        BigDecimal rounded = new BigDecimal(value)
                .round(new MathContext(12, RoundingMode.HALF_EVEN)).stripTrailingZeros();
        double magnitude = Math.abs(value);
        return magnitude >= 1.0e-6 && magnitude < 1.0e15
                ? rounded.toPlainString() : rounded.toString();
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
            update3dSurfaces();
            if (activeMode == R.id.mode_table) populateValueTable();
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
        String restriction = "";
        int domainStart = trimmed.indexOf('{');
        if (domainStart >= 0) {
            restriction = " " + trimmed.substring(domainStart).trim();
            trimmed = trimmed.substring(0, domainStart).trim();
        }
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
        return (includeYEquals ? "y=" + expression : expression) + restriction;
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
        Arrays.fill(parameterSliders, null);
        Arrays.fill(animationButtons, null);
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
        slider.setValueFrom((float) animationMin[parameterIndex]);
        slider.setValueTo((float) animationMax[parameterIndex]);
        slider.setStepSize(0f);
        parameterSliders[parameterIndex] = slider;
        slider.setValue((float) parameterValues[parameterIndex]);
        LinearLayout.LayoutParams sliderParams = new LinearLayout.LayoutParams(0, dp(48), 1f);
        row.addView(slider, sliderParams);

        TextView value = new TextView(this);
        value.setGravity(android.view.Gravity.CENTER_VERTICAL | android.view.Gravity.END);
        value.setText(String.format(Locale.US, "%.1f", parameterValues[parameterIndex]));
        row.addView(value, new LinearLayout.LayoutParams(dp(52), dp(48)));

        slider.addOnChangeListener((control, newValue, fromUser) -> {
            double actual = fromUser ? Math.max(animationMin[parameterIndex], Math.min(animationMax[parameterIndex],
                    animationMin[parameterIndex] + Math.round((newValue-animationMin[parameterIndex])/animationStep[parameterIndex])*animationStep[parameterIndex])) : newValue;
            parameterValues[parameterIndex] = actual;
            value.setText(String.format(Locale.US, "%.4g", actual));
            if (fromUser) {
                animationRunning[parameterIndex]=false;
                if(animationButtons[parameterIndex]!=null)animationButtons[parameterIndex].setText("▶");
                plotFunctions(false);
            }
        });
        MaterialButton play = new MaterialButton(this, null, com.google.android.material.R.attr.borderlessButtonStyle);
        animationButtons[parameterIndex]=play;
        play.setText(animationRunning[parameterIndex]?"Ⅱ":"▶"); play.setContentDescription(getString(R.string.animate_settings));
        row.addView(play, new LinearLayout.LayoutParams(dp(48), dp(48)));
        play.setOnClickListener(v -> {
            animationRunning[parameterIndex] = !animationRunning[parameterIndex];
            play.setText(animationRunning[parameterIndex] ? "Ⅱ" : "▶");
            if (animationRunning[parameterIndex]) {
                animationPosition[parameterIndex]=parameterValues[parameterIndex];
                animationHandler.removeCallbacks(animationTick);
                lastAnimationTime=SystemClock.uptimeMillis(); animationHandler.post(animationTick);
            }
        });
        name.setOnClickListener(v -> showAnimationSettings(parameterIndex));
        play.setOnLongClickListener(v -> { showAnimationSettings(parameterIndex); return true; });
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
        final double[] xs;
        try { xs = tableXs(tableFrom, tableTo, tableStep, customTableX); }
        catch (IllegalArgumentException error) { showMessage(error.getMessage()); return; }
        tableWorker.execute(() -> {
            TableData data = buildTableData(expressions, parameters, degrees, xs);
            runOnUiThread(() -> {
                if (revision == tableRevision && !isFinishing()) showTableData(data);
            });
        });
    }

    @NonNull
    private static TableData buildTableData(
            List<String> expressions, double[] parameters, boolean useDegrees, double[] xs) {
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
            for (double x : xs) {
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
            return surfaceGraphView.createExportBitmap(size, zoom, grid, axes, labels);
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
        outState.putString("project_snapshot", snapshotProject().toString());
        outState.putString("pending_text_export", pendingTextExport);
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
        animationHandler.removeCallbacksAndMessages(null);
        scannerController.close();
        liveRenderHandler.removeCallbacksAndMessages(null);
        ++tableRevision;
        tableWorker.shutdownNow();
        if (pendingExport != null) {
            pendingExport.recycle();
            pendingExport = null;
        }
        super.onDestroy();
    }


    private LinearLayout dialogForm() {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(8), dp(20), dp(8));
        return form;
    }

    private TextInputEditText formField(LinearLayout form, String hint, String value, boolean numeric) {
        TextInputLayout layout = new TextInputLayout(this);
        layout.setHint(hint);
        TextInputEditText input = new TextInputEditText(this);
        input.setInputType(numeric ? InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL
                | InputType.TYPE_NUMBER_FLAG_SIGNED : InputType.TYPE_CLASS_TEXT);
        layout.addView(input);
        form.addView(layout, new LinearLayout.LayoutParams(-1, -2));
        input.setText(value);
        return input;
    }

    private void showMessage(String message) {
        if (!isFinishing() && !isDestroyed())
            Snackbar.make(graphView, message == null ? "Operation failed" : message, Snackbar.LENGTH_LONG).show();
    }

    private void showProjects() {
        List<String> names = projectStore.names();
        List<String> choices = new ArrayList<>();
        choices.add(getString(R.string.project_save));
        choices.addAll(names);
        new MaterialAlertDialogBuilder(this).setTitle(R.string.projects)
                .setItems(choices.toArray(new String[0]), (dialog, which) -> {
                    if (which == 0) {
                        LinearLayout form = dialogForm();
                        TextInputEditText name = formField(form, getString(R.string.project_name), "", false);
                        androidx.appcompat.app.AlertDialog saveDialog = new MaterialAlertDialogBuilder(this)
                                .setTitle(R.string.project_save).setView(form)
                                .setNegativeButton(android.R.string.cancel, null)
                                .setPositiveButton(R.string.project_save, null).create();
                        saveDialog.setOnShowListener(v -> saveDialog.getButton(-1).setOnClickListener(button -> {
                            try {
                                String projectName = textOf(name).trim();
                                if (projectName.startsWith("_")) throw new IllegalArgumentException("Names beginning with _ are reserved");
                                projectStore.save(projectName, snapshotProject());
                                saveDialog.dismiss(); showMessage(getString(R.string.project_saved));
                            } catch (Exception error) { name.setError(error.getMessage()); }
                        }));
                        saveDialog.show();
                    } else {
                        String selected = names.get(which-1);
                        new MaterialAlertDialogBuilder(this).setTitle(selected)
                                .setPositiveButton(R.string.apply, (d,w) -> {
                                    try { restoreProject(projectStore.load(selected)); }
                                    catch (Exception error) { showMessage(error.getMessage()); }
                                }).setNeutralButton(R.string.delete_project, (d,w) -> {
                                    try { projectStore.delete(selected); }
                                    catch (Exception error) { showMessage(error.getMessage()); }
                                }).setNegativeButton(android.R.string.cancel,null).show();
                    }
                }).show();
    }

    private JSONObject snapshotProject() {
        JSONObject project = new JSONObject();
        try {
            project.put("schema", 1);
            JSONArray functions = new JSONArray();
            for (FunctionRow row : functionRows) functions.put(new JSONObject()
                    .put("expression", textOf(row.input)).put("visible", row.isVisible).put("color", row.color));
            project.put("functions", functions).put("parameters", new JSONArray(parameterValues));
            project.put("viewport", new JSONArray(graphView.getViewportBounds()));
            project.put("surface", new JSONArray(surfaceGraphView.getSceneState()));
            project.put("degrees", useDegrees).put("analysis", analysisEnabled);
            project.put("trace",traceEnabled);
            project.put("mode", activeMode == R.id.mode_3d ? "3d" : activeMode == R.id.mode_table ? "table" : "graph");
            project.put("tableFrom", tableFrom).put("tableTo", tableTo).put("tableStep", tableStep).put("customX", customTableX);
            JSONArray animations = new JSONArray();
            for (int i=0;i<26;i++) animations.put(new JSONObject().put("min",animationMin[i])
                    .put("max",animationMax[i]).put("step",animationStep[i]).put("speed",animationSpeed[i]).put("loop",animationLoop[i]));
            project.put("animations", animations);
        } catch (org.json.JSONException error) { throw new IllegalStateException(error); }
        return project;
    }

    private void restoreProject(JSONObject project) {
        try {
            if (project.getInt("schema") != 1) throw new IllegalArgumentException("Unsupported project");
            JSONArray functions = project.getJSONArray("functions");
            if (functions.length()>12) throw new IllegalArgumentException("Maximum 12 functions");
            double[] parameters=readFiniteArray(project.getJSONArray("parameters"),26);
            double[] bounds=readFiniteArray(project.getJSONArray("viewport"),4);
            if (bounds[0]>=bounds[1] || bounds[2]>=bounds[3]) throw new IllegalArgumentException("Invalid viewport");
            double from=project.optDouble("tableFrom",-10), to=project.optDouble("tableTo",10), step=project.optDouble("tableStep",0.5);
            String custom=project.optString("customX","");
            tableXs(from,to,step,custom);
            double[] scene=project.has("surface") ? readFiniteArray(project.getJSONArray("surface"),9) : null;
            if (scene != null) SurfaceGraphView.validateSceneState(scene);
            JSONArray animations=project.optJSONArray("animations");
            double[][] settings=new double[26][4];
            boolean[] loops=new boolean[26];
            for (int i=0;i<26;i++) {
                JSONObject a=animations == null ? null : animations.getJSONObject(i);
                settings[i]=a == null ? new double[]{-10,10,0.1,1} : new double[]{
                        a.getDouble("min"),a.getDouble("max"),a.getDouble("step"),a.getDouble("speed")};
                validateAnimation(settings[i]);
                if (parameters[i]<settings[i][0] || parameters[i]>settings[i][1])
                    throw new IllegalArgumentException("Parameter is outside slider range");
                loops[i]=a == null || a.optBoolean("loop",true);
            }
            List<String> sources=new ArrayList<>(); List<Boolean> visibility=new ArrayList<>(); List<Integer> colors=new ArrayList<>();
            for (int i=0;i<functions.length();i++) {
                JSONObject function=functions.getJSONObject(i);
                String source=function.getString("expression");
                if (source.length()>4096) throw new IllegalArgumentException("Expression too long");
                sources.add(source); visibility.add(function.optBoolean("visible",true)); colors.add(function.optInt("color",graphView.getGraphPalette()[i%8]));
            }
            Arrays.fill(animationRunning,false); animationHandler.removeCallbacks(animationTick);
            System.arraycopy(parameters,0,parameterValues,0,26);
            for(int i=0;i<26;i++) { animationMin[i]=settings[i][0]; animationMax[i]=settings[i][1];
                animationStep[i]=settings[i][2]; animationSpeed[i]=settings[i][3]; animationLoop[i]=loops[i]; }
            functionRows.clear(); functionListContainer.removeAllViews(); colorIndex=0; activeInput=calculatorInput;
            suppressLiveRendering=true;
            for(int i=0;i<sources.size();i++) {
                addFunctionInput(sources.get(i),visibility.get(i),false);
                FunctionRow row=functionRows.get(i); row.color=colors.get(i);
                row.inputLayout.setStartIconTintList(android.content.res.ColorStateList.valueOf(row.color));
            }
            if (functionRows.isEmpty()) addFunctionInput("",true,false);
            suppressLiveRendering=false;
            tableFrom=from;tableTo=to;tableStep=step;customTableX=custom;
            useDegrees=project.optBoolean("degrees",false); graphView.setUseDegrees(useDegrees);
            ((MaterialButtonToggleGroup)findViewById(R.id.angle_mode_toggle)).check(useDegrees?R.id.btn_deg:R.id.btn_rad);
            analysisEnabled=project.optBoolean("analysis",true);analysisSwitch.setChecked(analysisEnabled);
            traceEnabled=project.optBoolean("trace",false);graphView.setTraceEnabled(traceEnabled);
            ((MaterialToolbar)findViewById(R.id.top_app_bar)).getMenu().findItem(R.id.action_trace).setChecked(traceEnabled);
            graphView.setAnalysisEnabled(analysisEnabled);graphView.clearCalculusOverlay();
            graphView.setViewportBounds(bounds[0],bounds[1],bounds[2],bounds[3]);
            if(scene!=null) surfaceGraphView.setSceneState(scene);
            displayedParameterMask=-1;
            String mode=project.optString("mode","graph");
            viewModeToggle.check(mode.equals("3d")?R.id.mode_3d:mode.equals("table")?R.id.mode_table:R.id.mode_graph);
            liveRenderHandler.removeCallbacks(liveRenderRunnable); plotFunctions(false);
        } catch (Exception error) { suppressLiveRendering=false; showMessage(error.getMessage()); }
    }

    private static double[] readFiniteArray(JSONArray array,int count) throws org.json.JSONException {
        if(array.length()!=count) throw new IllegalArgumentException("Invalid project array");
        double[] values=new double[count];
        for(int i=0;i<count;i++) { values[i]=array.getDouble(i); if(!Double.isFinite(values[i])) throw new IllegalArgumentException("Non-finite project value"); }
        return values;
    }

    private void writeTextExport(Uri uri) {
        String content=pendingTextExport; pendingTextExport=null;
        if(uri==null||content==null) return;
        tableWorker.execute(() -> {
            try(OutputStream output=getContentResolver().openOutputStream(uri)) {
                if(output==null) throw new java.io.IOException("Cannot open file");
                output.write(content.getBytes(StandardCharsets.UTF_8));
                runOnUiThread(() -> showMessage("File exported"));
            } catch(Exception error) { runOnUiThread(() -> showMessage(error.getMessage())); }
        });
    }

    static double[] tableXs(double from,double to,double step,String custom) {
        if(!custom.trim().isEmpty()) {
            String[] tokens=custom.trim().split("[,;\\s]+");
            if(tokens.length>500) throw new IllegalArgumentException("Maximum 500 table rows");
            double[] values=new double[tokens.length];
            for(int i=0;i<values.length;i++) { values[i]=Double.parseDouble(tokens[i]);
                if(!Double.isFinite(values[i])) throw new IllegalArgumentException("X values must be finite"); }
            return values;
        }
        if(!Double.isFinite(from)||!Double.isFinite(to)||!Double.isFinite(step)||from>to||step<=0)
            throw new IllegalArgumentException("Use finite bounds with From ≤ To and Step > 0");
        double rows=Math.floor((to-from)/step+1e-9)+1;
        if(rows>500) throw new IllegalArgumentException("Maximum 500 table rows; increase the step");
        double[] values=new double[(int)rows];
        for(int i=0;i<values.length;i++) values[i]=from+i*step;
        return values;
    }

    private void showTableSettings() {
        LinearLayout form=dialogForm();
        TextInputEditText from=formField(form,getString(R.string.from_value),String.valueOf(tableFrom),true);
        TextInputEditText to=formField(form,getString(R.string.to_value),String.valueOf(tableTo),true);
        TextInputEditText step=formField(form,getString(R.string.step_value),String.valueOf(tableStep),true);
        TextInputEditText custom=formField(form,getString(R.string.custom_x),customTableX,false);
        androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(this).setTitle(R.string.table_settings)
                .setView(form).setNegativeButton(android.R.string.cancel,null).setPositiveButton(R.string.apply,null).create();
        dialog.setOnShowListener(v -> dialog.getButton(-1).setOnClickListener(button -> {
            try {
                double a=Double.parseDouble(textOf(from)),b=Double.parseDouble(textOf(to)),s=Double.parseDouble(textOf(step));
                tableXs(a,b,s,textOf(custom));
                tableFrom=a;tableTo=b;tableStep=s;customTableX=textOf(custom);dialog.dismiss();
                viewModeToggle.check(R.id.mode_table);populateValueTable();
            } catch(Exception error) { custom.setError(error.getMessage()); }
        }));dialog.show();
    }

    private void exportCsv() {
        List<String> sources=new ArrayList<>();
        for(FunctionRow row:functionRows) if(row.isVisible&&!textOf(row.input).trim().isEmpty()) sources.add(textOf(row.input).trim());
        double[] parameters=parameterValues.clone(); boolean degrees=useDegrees;
        final double[] xs;
        try { xs=tableXs(tableFrom,tableTo,tableStep,customTableX); }
        catch(Exception error) { showMessage(error.getMessage());return; }
        tableWorker.execute(() -> {
            TableData data=buildTableData(sources,parameters,degrees,xs);
            StringBuilder csv=new StringBuilder("X");
            for(String header:data.headers) csv.append(',').append(csvField(header));
            csv.append('\n');
            for(String[] row:data.rows) {
                for(int i=0;i<row.length;i++) { if(i>0) csv.append(',');csv.append(csvField(row[i])); }
                csv.append('\n');
            }
            runOnUiThread(() -> { pendingTextExport=csv.toString();csvExportLauncher.launch("OmniMath-values.csv"); });
        });
    }

    static String csvField(String value) {
        // Prevent spreadsheet formula execution when importing expression headers.
        if(!value.isEmpty() && "=+@".indexOf(value.charAt(0))>=0) value="'"+value;
        return "\"" + value.replace("\"","\"\"") + "\"";
    }

    private static void validateAnimation(double[] values) {
        for(double value:values) if(!Double.isFinite(value)) throw new IllegalArgumentException("Finite animation settings required");
        if((float)values[0]>=(float)values[1]||values[2]<=0||values[2]>values[1]-values[0]
                ||values[3]<=0||values[3]>1e6||Math.abs(values[0])>1e6||Math.abs(values[1])>1e6)
            throw new IllegalArgumentException("Min < Max; step and speed must be positive");
    }

    private void showAnimationSettings(int index) {
        LinearLayout form=dialogForm();
        TextInputEditText min=formField(form,"Min",String.valueOf(animationMin[index]),true);
        TextInputEditText max=formField(form,"Max",String.valueOf(animationMax[index]),true);
        TextInputEditText step=formField(form,getString(R.string.step_value),String.valueOf(animationStep[index]),true);
        TextInputEditText speed=formField(form,getString(R.string.animation_speed),String.valueOf(animationSpeed[index]),true);
        MaterialCheckBox loop=new MaterialCheckBox(this);loop.setText(R.string.animation_loop);loop.setChecked(animationLoop[index]);form.addView(loop);
        androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(this).setTitle(R.string.animate_settings)
                .setView(form).setNegativeButton(android.R.string.cancel,null).setPositiveButton(R.string.apply,null).create();
        dialog.setOnShowListener(v -> dialog.getButton(-1).setOnClickListener(button -> {
            try {
                double[] settings={Double.parseDouble(textOf(min)),Double.parseDouble(textOf(max)),
                        Double.parseDouble(textOf(step)),Double.parseDouble(textOf(speed))};validateAnimation(settings);
                animationMin[index]=settings[0];animationMax[index]=settings[1];animationStep[index]=settings[2];animationSpeed[index]=settings[3];
                animationLoop[index]=loop.isChecked();parameterValues[index]=Math.max(settings[0],Math.min(settings[1],parameterValues[index]));
                displayedParameterMask=-1;updateParameterControls();plotFunctions(false);dialog.dismiss();
            } catch(Exception error) { speed.setError(error.getMessage()); }
        }));dialog.show();
    }

    private void showStudyTools() {
        List<FunctionRow> eligible=new ArrayList<>();List<String> labels=new ArrayList<>();
        for(FunctionRow row:functionRows) {
            if(!row.isVisible) continue;
            try(MathEngine.CompiledExpression expression=MathEngine.compile(textOf(row.input))) {
                if(expression.getKind()==MathEngine.KIND_EXPLICIT) { eligible.add(row);labels.add(textOf(row.input)); }
            } catch(RuntimeException ignored) {}
        }
        if(eligible.isEmpty()) { showMessage("Add an explicit function y=f(x)");return; }
        new MaterialAlertDialogBuilder(this).setTitle(R.string.study_tools)
                .setItems(labels.toArray(new String[0]),(d,index)->showCalculusForm(eligible.get(index))).show();
    }

    private void showCalculusForm(FunctionRow row) {
        LinearLayout form=dialogForm();
        TextInputEditText x=formField(form,getString(R.string.study_x),"0",true);
        TextInputEditText a=formField(form,getString(R.string.integral_a),"-1",true);
        TextInputEditText b=formField(form,getString(R.string.integral_b),"1",true);
        androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(this).setTitle(R.string.study_tools)
                .setView(form).setNegativeButton(android.R.string.cancel,null).setPositiveButton(R.string.calculate,null).create();
        dialog.setOnShowListener(v->dialog.getButton(-1).setOnClickListener(button-> {
            final double px,lo,hi;
            try { px=Double.parseDouble(textOf(x));lo=Double.parseDouble(textOf(a));hi=Double.parseDouble(textOf(b));
                if(!Double.isFinite(px)||!Double.isFinite(lo)||!Double.isFinite(hi)) throw new IllegalArgumentException("Finite values required");
            } catch(Exception error) { x.setError(error.getMessage());return; }
            String source=textOf(row.input);double[] parameters=parameterValues.clone();boolean degrees=useDegrees;
            dialog.getButton(-1).setEnabled(false);
            tableWorker.execute(()-> {
                try(MathEngine.CompiledExpression expression=MathEngine.compile(source)) {
                    double y=expression.evaluate(px,0,0,parameters,degrees,0);
                    double slope=expression.derivative(px,parameters,degrees);
                    double integral=expression.integral(lo,hi,parameters,degrees);
                    float[] area=new float[1026];
                    for(int i=0;i<=512;i++) { double xx=Math.min(lo,hi)+Math.abs(hi-lo)*i/512;
                        area[i*2]=(float)xx;area[i*2+1]=(float)expression.evaluate(xx,0,0,parameters,degrees,0); }
                    runOnUiThread(()-> {
                        if(isFinishing()) return;
                        dialog.dismiss();viewModeToggle.check(R.id.mode_graph);
                        graphView.setCalculusOverlay(px,y,slope,area);
                        new MaterialAlertDialogBuilder(this).setTitle(R.string.study_tools)
                                .setMessage(String.format(Locale.US,"f(%.6g) ≈ %.9g\nf′(%.6g) ≈ %.9g\n∫[%.6g, %.6g] f(x) dx ≈ %.9g\n\nNumerical estimates. NaN means undefined or not converged.",px,y,px,slope,lo,hi,integral))
                                .setPositiveButton(android.R.string.ok,null).show();
                    });
                } catch(Exception error) { runOnUiThread(()-> { dialog.getButton(-1).setEnabled(true);x.setError(error.getMessage()); }); }
            });
        }));dialog.show();
    }

    private void showSurfaceSettings() {
        double[] state=surfaceGraphView.getSceneState();
        LinearLayout form=dialogForm();
        TextInputEditText[] bounds=new TextInputEditText[6];
        String[] names={"X min","X max","Y min","Y max","Z min","Z max"};
        for(int i=0;i<6;i++) bounds[i]=formField(form,names[i],String.valueOf(state[i]),true);
        MaterialButtonToggleGroup camera=new MaterialButtonToggleGroup(this);
        camera.setSingleSelection(true);
        String[] presets={getString(R.string.camera_perspective),getString(R.string.camera_top),getString(R.string.camera_front),getString(R.string.camera_side)};
        for(int i=0;i<4;i++) {
            final int preset=i;MaterialButton button=new MaterialButton(this,null,com.google.android.material.R.attr.materialButtonOutlinedStyle);
            button.setId(View.generateViewId());button.setText(presets[i]);camera.addView(button,new LinearLayout.LayoutParams(0,dp(56),1));
            button.setOnClickListener(v->surfaceGraphView.setCameraPreset(preset));
        }
        form.addView(camera);
        ScrollView scroll=new ScrollView(this);scroll.addView(form);
        androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(this).setTitle(R.string.surface_settings)
                .setView(scroll).setNegativeButton(android.R.string.cancel,null).setPositiveButton(R.string.apply,null).create();
        dialog.setOnShowListener(v->dialog.getButton(-1).setOnClickListener(button-> {
            try {
                double[] next=surfaceGraphView.getSceneState();
                for(int i=0;i<6;i++) next[i]=Double.parseDouble(textOf(bounds[i]));
                surfaceGraphView.setSceneState(next);update3dSurfaces();viewModeToggle.check(R.id.mode_3d);dialog.dismiss();
            } catch(Exception error) { bounds[0].setError(error.getMessage()); }
        }));dialog.show();
    }

    @Override protected void onPause() {
        super.onPause();
        animationHandler.removeCallbacks(animationTick);
        try { projectStore.save("_autosave", snapshotProject()); }
        catch (Exception error) { android.util.Log.e("OmniMath", "Autosave failed", error); }
        surfaceGraphView.onPause();
    }

    @Override protected void onResume() {
        super.onResume();
        surfaceGraphView.onResume();
        lastAnimationTime = SystemClock.uptimeMillis();
        animationHandler.post(animationTick);
    }
}
