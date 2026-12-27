package com.ccs.omnimath;

import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import androidx.activity.EdgeToEdge;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.constraintlayout.widget.ConstraintLayout;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.lifecycle.ViewModelProvider;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.color.DynamicColors;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.snackbar.Snackbar;
import com.google.android.material.textfield.TextInputLayout;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * Hosts the graph workspace: the list of functions, the keypad and the switching between the
 * graph, the table and the 3D view.
 *
 * <p>Separate controllers own the table, the sliders, projects, exports and the study tools.
 * The activity does no rendering work itself: expressions are handed to {@link GraphView},
 * which owns its background evaluation. This keeps the UI predictable even while the graph is
 * being panned or resampled.</p>
 */
public final class MainActivity extends AppCompatActivity implements ProjectController.Host {

    private static final long LIVE_RENDER_DEBOUNCE_MS = 140L;
    /** Longer than a pause between keys, so "sin" does not flash sliders for s and i. */
    private static final long SLIDER_DEBOUNCE_MS = 600L;

    /** Opens the project file in the data of the intent. */
    static final String ACTION_OPEN_PROJECT = "com.ccs.omnimath.action.OPEN_PROJECT";

    private static final String STATE_PROJECT = "project_snapshot";
    private static final String STATE_FUNCTION_LIST_EXPANDED = "state_function_list_expanded";

    private static final class FunctionRow {
        final View view;
        final TextInputLayout inputLayout;
        final MathEditText input;
        final ImageButton visibilityButton;
        final ImageButton removeButton;
        final int color;
        boolean isVisible;

        FunctionRow(View view, int color, boolean isVisible) {
            this.view = view;
            this.inputLayout = view.findViewById(R.id.function_input_layout);
            this.input = view.findViewById(R.id.function_input);
            this.visibilityButton = view.findViewById(R.id.visibility_function_button);
            this.removeButton = view.findViewById(R.id.remove_function_button);
            this.color = color;
            this.isVisible = isVisible;
        }

        String text() {
            return Forms.text(input).trim();
        }

        boolean isPlotted() {
            return isVisible && !text().isEmpty();
        }
    }

    private GraphView graphView;
    private SurfaceGraphView surfaceGraphView;
    private MaterialToolbar toolbar;
    private MaterialButtonToggleGroup viewModeToggle;
    private MaterialButtonToggleGroup angleToggle;
    private MaterialSwitch analysisSwitch;
    private ScrollView functionScrollView;
    private ImageView functionCardToggleIcon;
    private LinearLayout functionListContainer;

    private final ExecutorService executor = Executors.newSingleThreadExecutor(
            task -> new Thread(task, "OmniMath-Worker"));
    /** Ignores work that arrives after the activity is gone. */
    private final Executor worker = task -> {
        try {
            executor.execute(task);
        } catch (RejectedExecutionException destroyed) {
            android.util.Log.d("OmniMath", "Skipped work of a destroyed activity");
        }
    };
    private CalculatorController calculator;
    private TableController tableController;
    private ParameterPanel parameterPanel;
    private ExportController exportController;
    private ProjectController projectController;
    private StudyController studyController;
    private DataController dataController;
    private ScannerController scannerController;
    private UndoHistory history;

    private final List<FunctionRow> functionRows = new ArrayList<>();
    /** The rows behind the plots last given to the graph, in the same order. */
    private List<FunctionRow> plottedRows = new ArrayList<>();
    private ProjectDefinitions definitions = ProjectDefinitions.NONE;
    /** The list of functions as of the last undo step. */
    private String recordedFunctions = "[]";
    @Nullable private Snackbar undoSnackbar;
    private int nextColor;
    private boolean isFunctionListExpanded = true;
    private boolean useDegrees;
    private boolean traceEnabled;
    private boolean angleTicks;
    private boolean suppressLiveRendering;
    private int activeMode = R.id.mode_graph;
    @Nullable private FunctionRow directManipulationRow;
    @Nullable private String directManipulationSource;

    private final Handler liveHandler = new Handler(Looper.getMainLooper());
    @Nullable private FunctionRow typedRow;
    private final Runnable livePlot = () -> {
        recordTyping();
        submitPlots();
    };
    private final Runnable liveSliders = this::updateSliders;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM);
        super.onCreate(savedInstanceState);

        // Material You colors are generated entirely on-device. The static color resources remain
        // the accessible fallback on Android 11 and lower.
        DynamicColors.applyToActivityIfAvailable(this);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_main);

        history = new ViewModelProvider(this).get(WorkspaceModel.class).history;
        bindViews();
        // These register for activity results, which have to be registered in a fixed order.
        scannerController = new ScannerController(this, this, this::addScannedFunctions);
        exportController = new ExportController(this, this, worker);
        projectController = new ProjectController(this, this, worker, exportController);
        dataController = new DataController(this, this, worker, this::applyData);
        tableController = new TableController(this, this, worker);
        parameterPanel = new ParameterPanel(this, this::plotFunctions);
        studyController = new StudyController(this, this, worker, (x, y, slope, area) -> {
            viewModeToggle.check(R.id.mode_graph);
            graphView.setCalculusOverlay(x, y, slope, area);
        });

        calculator = new CalculatorController(this, this, this::submitFromKeyboard);
        configureInsets();
        configureTopAppBar();
        configureExpressionInputs();
        configureWorkspaceModes();

        ProjectState project = null;
        if (savedInstanceState != null) {
            isFunctionListExpanded =
                    savedInstanceState.getBoolean(STATE_FUNCTION_LIST_EXPANDED, true);
            calculator.restoreState(savedInstanceState);
            project = parseProject(savedInstanceState.getString(STATE_PROJECT));
        }
        if (project == null) project = projectController.loadAutosave();
        updateFunctionListExpandedState();
        if (project != null) {
            restoreProject(project);
        } else {
            // The graph has a useful first frame before the user interacts with any controls.
            addFunctionRow(getString(R.string.default_expression), true, null);
            recordedFunctions = functionsAsText();
            plotFunctions();
        }
        updateUndoMenu();
        findViewById(R.id.main).requestFocus();
        if (savedInstanceState != null) dataController.restoreDraft(savedInstanceState);
        else openProjectFrom(getIntent());
    }

    @Override
    protected void onNewIntent(@NonNull Intent intent) {
        super.onNewIntent(intent);
        openProjectFrom(intent);
    }

    private void openProjectFrom(Intent intent) {
        // The list of recent apps repeats the intent that once started the activity.
        boolean isRepeated = (intent.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0;
        if (!ACTION_OPEN_PROJECT.equals(intent.getAction()) || isRepeated) return;
        Uri uri = intent.getData();
        // Another app must not make this one read a file of its own.
        if (uri != null && "content".equals(uri.getScheme())) projectController.importFrom(uri);
    }

    private void bindViews() {
        graphView = findViewById(R.id.graph_view);
        surfaceGraphView = findViewById(R.id.surface_graph_view);
        toolbar = findViewById(R.id.top_app_bar);
        viewModeToggle = findViewById(R.id.view_mode_toggle);
        angleToggle = findViewById(R.id.angle_mode_toggle);
        analysisSwitch = findViewById(R.id.analysis_switch);
        functionScrollView = findViewById(R.id.function_scroll_view);
        functionCardToggleIcon = findViewById(R.id.function_card_toggle_icon);
        functionListContainer = findViewById(R.id.function_list_container);

        findViewById(R.id.function_card_header).setOnClickListener(v -> {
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

            calculator.setPeekHeight(peekHeight);
            return windowInsets;
        });
        ViewCompat.requestApplyInsets(root);
    }

    private void configureTopAppBar() {
        toolbar.setOnMenuItemClickListener(item -> {
            try {
                return onMenuItem(item);
            } catch (UserException error) {
                showError(error);
                return true;
            }
        });
    }

    private boolean onMenuItem(MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.action_undo) {
            undo();
        } else if (id == R.id.action_redo) {
            redo();
        } else if (id == R.id.action_projects) {
            projectController.showList();
        } else if (id == R.id.action_project_import) {
            projectController.chooseImport();
        } else if (id == R.id.action_project_export) {
            projectController.export();
        } else if (id == R.id.action_project_share) {
            projectController.share();
        } else if (id == R.id.action_matrices) {
            startActivity(new Intent(this, MatrixActivity.class)
                    .putExtra(MatrixActivity.EXTRA_DEGREES, useDegrees));
        } else if (id == R.id.action_help) {
            HelpController.show(this, new HelpController.Listener() {
                @Override
                public void onPlot(@NonNull List<String> rows) {
                    plotExample(rows);
                }

                @Override
                public void onCalculate(@NonNull String expression) {
                    calculator.show(expression);
                }
            });
        } else if (id == R.id.action_trace) {
            setTraceEnabled(!traceEnabled);
            viewModeToggle.check(R.id.mode_graph);
        } else if (id == R.id.action_angle_ticks) {
            setAngleTicks(!angleTicks);
            viewModeToggle.check(R.id.mode_graph);
        } else if (id == R.id.action_data) {
            dataController.show();
        } else if (id == R.id.action_derivative) {
            studyController.chooseFunction(R.string.derivative_graph, this::plotDerivative);
        } else if (id == R.id.action_study) {
            studyController.show();
        } else if (id == R.id.action_clear_study) {
            graphView.clearCalculusOverlay();
        } else if (id == R.id.action_table_settings) {
            tableController.showSettings(() -> viewModeToggle.check(R.id.mode_table));
        } else if (id == R.id.action_csv) {
            tableController.exportCsv(exportController);
        } else if (id == R.id.action_3d_settings) {
            SurfaceSettings.show(this, surfaceGraphView, () -> {
                viewModeToggle.check(R.id.mode_3d);
                updateSurfaces();
            });
        } else if (id == R.id.action_reset_viewport) {
            graphView.resetViewport();
            surfaceGraphView.resetCamera();
        } else if (id == R.id.action_export) {
            exportImage();
        } else {
            return false;
        }
        return true;
    }

    private void exportImage() {
        if (activeMode != R.id.mode_3d && isFunctionListExpanded
                && graphView.getHeight() < Forms.dp(this, 120)) {
            // On a phone in landscape the list leaves no room for the graph.
            isFunctionListExpanded = false;
            updateFunctionListExpandedState();
        }
        // The graph gets its new size first.
        graphView.post(() -> {
            if (!isFinishing()) exportController.showImagePreview(this::renderImage);
        });
    }

    @NonNull
    private Bitmap renderImage(
            int size, float zoom, boolean grid, boolean axes, boolean labels, boolean points) {
        return activeMode == R.id.mode_3d
                ? surfaceGraphView.createExportBitmap(size, zoom, grid, axes, labels)
                : graphView.createExportBitmap(size, zoom, grid, axes, labels, points);
    }

    private void setTraceEnabled(boolean enabled) {
        traceEnabled = enabled;
        graphView.setTraceEnabled(enabled);
        toolbar.getMenu().findItem(R.id.action_trace).setChecked(enabled);
    }

    private void setAngleTicks(boolean enabled) {
        angleTicks = enabled;
        graphView.setAngleTicks(enabled);
        toolbar.getMenu().findItem(R.id.action_angle_ticks).setChecked(enabled);
    }

    private void configureWorkspaceModes() {
        graphView.setOnCalculatedListener(() -> {
            if (activeMode != R.id.mode_3d) exportController.refreshImagePreview();
        });
        graphView.setOnAnalysisPointListener((kinds, x, y) -> showText(
                String.format("%s  (%s, %s)", describePoint(kinds),
                        ExpressionText.formatNumber(x, 6), ExpressionText.formatNumber(y, 6))));

        graphView.setOnDirectManipulationListener(
                new GraphView.OnDirectManipulationListener() {
                    @Override
                    public void onManipulationStarted(int plotIndex, @NonNull String source) {
                        recordTyping();
                        liveHandler.removeCallbacks(livePlot);
                        directManipulationRow = plotIndex < plottedRows.size()
                                ? plottedRows.get(plotIndex) : null;
                        directManipulationSource = directManipulationRow == null
                                ? source : directManipulationRow.text();
                        snackbar(getString(R.string.direct_manipulation_hint),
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
                        String transformed = ExpressionText.transform(source, xScale, yOffset);
                        suppressLiveRendering = true;
                        row.input.setText(transformed);
                        row.input.setSelection(transformed.length());
                        suppressLiveRendering = false;
                        if (finished) {
                            recordEdit(null);
                            plotFunctions();
                            directManipulationRow = null;
                            directManipulationSource = null;
                        }
                    }
                });

        analysisSwitch.setOnCheckedChangeListener(
                (button, checked) -> graphView.setAnalysisEnabled(checked));

        viewModeToggle.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (isChecked) showMode(checkedId);
        });

        angleToggle.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked) return;
            useDegrees = checkedId == R.id.btn_deg;
            graphView.setUseDegrees(useDegrees);
            tableController.refresh();
            updateSurfaces();
        });

        findViewById(R.id.scanner_fab).setOnClickListener(view -> scannerController.open());
    }

    private void showMode(int mode) {
        activeMode = mode;
        boolean showsGraph = mode == R.id.mode_graph;
        // It keeps its size, because the table can be exported as an image of the graph.
        graphView.setVisibility(showsGraph ? View.VISIBLE : View.INVISIBLE);
        analysisSwitch.setVisibility(showsGraph ? View.VISIBLE : View.GONE);
        surfaceGraphView.setVisibility(mode == R.id.mode_3d ? View.VISIBLE : View.GONE);
        tableController.setVisible(mode == R.id.mode_table);
        updateSurfaces();
    }

    /** One point can be several things at once, such as a minimum that is also a zero. */
    @NonNull
    private String describePoint(int kinds) {
        StringBuilder text = new StringBuilder();
        appendKind(text, kinds, GraphAnalysis.MAXIMUM, R.string.analysis_maximum);
        appendKind(text, kinds, GraphAnalysis.MINIMUM, R.string.analysis_minimum);
        appendKind(text, kinds, GraphAnalysis.ZERO, R.string.analysis_zero);
        appendKind(text, kinds, GraphAnalysis.INTERSECTION, R.string.analysis_intersection);
        return text.toString();
    }

    private void appendKind(StringBuilder text, int kinds, int kind, @StringRes int name) {
        if ((kinds & kind) == 0) return;
        if (text.length() > 0) text.append(" · ");
        text.append(getString(name));
    }

    private void configureExpressionInputs() {
        graphView.setOnGraphErrorListener(errors -> {
            for (FunctionRow row : functionRows) {
                int plot = plottedRows.indexOf(row);
                row.inputLayout.setError(
                        plot >= 0 && plot < errors.length ? errors[plot] : null);
            }
        });

        findViewById(R.id.add_function_button).setOnClickListener(v -> {
            if (functionRows.size() >= ProjectState.MAX_FUNCTIONS) {
                showMessage(R.string.error_max_functions, ProjectState.MAX_FUNCTIONS);
                return;
            }
            recordTyping();
            FunctionRow row = addFunctionRow("", true, null);
            recordEdit(null);
            row.input.post(row.input::requestFocus);
            functionScrollView.postDelayed(
                    () -> functionScrollView.fullScroll(View.FOCUS_DOWN), 100);
        });
    }

    private void addScannedFunctions(List<String> sources) {
        recordTyping();
        for (String source : sources) {
            if (!hasRoomFor(1)) break;
            addFunction(source);
        }
        recordEdit(null);
        plotFunctions();
    }

    /** Adds rows that belong together, or none of them if there is not enough room. */
    private void plotExample(List<String> rows) {
        recordTyping();
        if (!hasRoomFor(rows.size())) return;
        for (String row : rows) addFunction(row);
        recordEdit(null);
        viewModeToggle.check(ExpressionText.isSurface(rows.get(0)) ? R.id.mode_3d : R.id.mode_graph);
        plotFunctions();
        offerUndo(getString(R.string.function_added));
    }

    /** Shows new points and adds the curves fitted to them, all in one undo step. */
    private void applyData(double[] points, List<String> curves) {
        recordTyping();
        // The dialog stays open with the points and explains the problem.
        if (freeRows() < curves.size()) {
            throw new UserException(R.string.error_max_functions, ProjectState.MAX_FUNCTIONS);
        }
        String before = captureProject().toJson().toString();
        boolean changed = !Arrays.equals(points, dataController.getPoints());
        dataController.setPoints(points);
        graphView.setDataPoints(points);
        for (String curve : curves) addFunction(curve);
        if (points.length > 0 && (changed || !curves.isEmpty())) {
            viewModeToggle.check(R.id.mode_graph);
        }
        if (changed && points.length > 0) {
            double[] low = {points[0], points[1]};
            double[] high = low.clone();
            for (int i = 0; i < points.length; ++i) {
                low[i % 2] = Math.min(low[i % 2], points[i]);
                high[i % 2] = Math.max(high[i % 2], points[i]);
            }
            graphView.fitTo(low[0], high[0], low[1], high[1]);
        }
        recordedFunctions = functionsAsText();
        String after = captureProject().toJson().toString();
        if (!before.equals(after)) history.recordProject(before, after);
        updateUndoMenu();
        plotFunctions();
    }

    /** Adds the derivative of a function to the graph, which may need to name the function. */
    private void plotDerivative(Expression function) {
        recordTyping();
        List<String> texts = new ArrayList<>();
        FunctionRow source = null;
        for (FunctionRow row : functionRows) {
            texts.add(row.text());
            if (source == null && row.isPlotted() && row.text().equals(function.source)) {
                source = row;
            }
        }
        if (source == null || !hasRoomFor(1)) return;
        String[] rows = ExpressionText.derivativeRows(function.source, texts);
        if (rows == null) {
            showMessage(R.string.error_operation_failed);
            return;
        }
        if (!rows[0].equals(function.source)) source.input.setText(rows[0]);
        addFunctionRow(rows[1], true, null);
        recordEdit(null);
        viewModeToggle.check(R.id.mode_graph);
        plotFunctions();
        offerUndo(getString(R.string.derivative_added, rows[1]));
    }

    /** How many functions {@link #addFunction} can add. */
    private int freeRows() {
        boolean onlyEmpty = functionRows.size() == 1 && functionRows.get(0).text().isEmpty();
        return ProjectState.MAX_FUNCTIONS - (onlyEmpty ? 0 : functionRows.size());
    }

    private boolean hasRoomFor(int count) {
        if (count <= freeRows()) return true;
        showMessage(R.string.error_max_functions, ProjectState.MAX_FUNCTIONS);
        return false;
    }

    /** Adds a function, in the place of an empty first row if there is nothing else. */
    private void addFunction(String text) {
        if (functionRows.size() == 1 && functionRows.get(0).text().isEmpty()) {
            functionRows.get(0).input.setText(text);
        } else {
            addFunctionRow(text, true, null);
        }
    }

    // ---------------------------------------------------------------------------------------
    // The list of functions

    /** Adds a row without plotting it. A null color takes the next one of the palette. */
    @NonNull
    private FunctionRow addFunctionRow(String text, boolean isVisible, @Nullable Integer color) {
        View view = getLayoutInflater().inflate(
                R.layout.item_function_input, functionListContainer, false);
        int[] palette = graphView.getGraphPalette();
        int paletteColor = palette[nextColor++ % palette.length];
        FunctionRow row = new FunctionRow(view, color == null ? paletteColor : color, isVisible);
        row.input.setText(text);
        functionRows.add(row);
        functionListContainer.addView(view);
        row.inputLayout.setStartIconTintList(ColorStateList.valueOf(row.color));
        updateVisibilityIcon(row);

        row.input.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) calculator.setActiveInput(row.input);
        });
        row.input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (!suppressLiveRendering) onTyped(row);
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        row.inputLayout.setEndIconOnClickListener(v -> submitFromKeyboard());
        row.input.setOnEditorActionListener((v, actionId, event) -> {
            if (!isSubmitAction(actionId, event)) return false;
            submitFromKeyboard();
            return true;
        });
        row.visibilityButton.setOnClickListener(v -> {
            recordTyping();
            row.isVisible = !row.isVisible;
            updateVisibilityIcon(row);
            recordEdit(null);
            plotFunctions();
        });
        row.removeButton.setOnClickListener(v -> removeFunctionRow(row));
        updateRemoveButtonsVisibility();
        return row;
    }

    private void removeFunctionRow(FunctionRow row) {
        if (functionRows.size() <= 1 || !functionRows.contains(row)) return;
        recordTyping();
        functionRows.remove(row);
        functionListContainer.removeView(row.view);
        if (calculator.isActive(row.input)) calculator.setActiveInput(null);
        updateRemoveButtonsVisibility();
        recordEdit(null);
        plotFunctions();
        offerUndo(getString(R.string.function_removed));
    }

    private void setFunctions(List<ProjectState.Function> functions) {
        liveHandler.removeCallbacksAndMessages(null);
        typedRow = null;
        functionRows.clear();
        functionListContainer.removeAllViews();
        nextColor = 0;
        calculator.setActiveInput(null);
        for (ProjectState.Function function : functions) {
            addFunctionRow(function.expression, function.visible, function.color);
        }
        if (functionRows.isEmpty()) addFunctionRow("", true, null);
        recordedFunctions = functionsAsText();
    }

    @NonNull
    private List<ProjectState.Function> functions() {
        List<ProjectState.Function> functions = new ArrayList<>(functionRows.size());
        for (FunctionRow row : functionRows) {
            functions.add(new ProjectState.Function(Forms.text(row.input), row.isVisible, row.color));
        }
        return functions;
    }

    @NonNull
    private String functionsAsText() {
        return ProjectState.functionsToJson(functions()).toString();
    }

    private void updateVisibilityIcon(FunctionRow row) {
        row.visibilityButton.setImageResource(row.isVisible
                ? R.drawable.ic_visibility_24 : R.drawable.ic_visibility_off_24);
        int tint = row.isVisible
                ? MaterialColors.getColor(this,
                        com.google.android.material.R.attr.colorOnSurfaceVariant, Color.GRAY)
                : MaterialColors.getColor(this,
                        com.google.android.material.R.attr.colorOutline, Color.LTGRAY);
        row.visibilityButton.setImageTintList(ColorStateList.valueOf(tint));
        row.input.setAlpha(row.isVisible ? 1.0f : 0.5f);
        row.inputLayout.setAlpha(row.isVisible ? 1.0f : 0.5f);
    }

    private void updateRemoveButtonsVisibility() {
        int visibility = functionRows.size() > 1 ? View.VISIBLE : View.GONE;
        for (FunctionRow row : functionRows) row.removeButton.setVisibility(visibility);
    }

    // ---------------------------------------------------------------------------------------
    // Undo

    private void onTyped(FunctionRow row) {
        if (typedRow != row) recordTyping();
        typedRow = row;
        liveHandler.removeCallbacksAndMessages(null);
        liveHandler.postDelayed(livePlot, LIVE_RENDER_DEBOUNCE_MS);
        liveHandler.postDelayed(liveSliders, SLIDER_DEBOUNCE_MS);
    }

    /** Turns what has been typed since the last step into a step of its own. */
    private void recordTyping() {
        if (typedRow != null) recordEdit("typing " + functionRows.indexOf(typedRow));
        typedRow = null;
    }

    /** Records how the functions differ from the last step. See {@link UndoHistory}. */
    private void recordEdit(@Nullable String mergeKey) {
        String functions = functionsAsText();
        if (functions.equals(recordedFunctions)) return;
        history.recordFunctions(
                recordedFunctions, functions, mergeKey, SystemClock.uptimeMillis());
        recordedFunctions = functions;
        if (undoSnackbar != null) undoSnackbar.dismiss();
        updateUndoMenu();
    }

    private void undo() {
        recordTyping();
        UndoHistory.Step step = history.undo();
        if (step != null) restoreStep(step.before, step.wholeProject);
    }

    private void redo() {
        recordTyping();
        UndoHistory.Step step = history.redo();
        if (step != null) restoreStep(step.after, step.wholeProject);
    }

    private void restoreStep(String state, boolean wholeProject) {
        if (undoSnackbar != null) undoSnackbar.dismiss();
        if (wholeProject) {
            ProjectState project = parseProject(state);
            if (project != null) restoreProject(project);
        } else {
            try {
                setFunctions(ProjectState.functionsFromJson(new JSONArray(state)));
            } catch (JSONException impossible) {
                throw new IllegalStateException(impossible);
            }
            plotFunctions();
        }
        updateUndoMenu();
    }

    private void updateUndoMenu() {
        Menu menu = toolbar.getMenu();
        menu.findItem(R.id.action_undo).setEnabled(history.canUndo());
        menu.findItem(R.id.action_redo).setEnabled(history.canRedo());
    }

    /** Offers to take back the step that has just been recorded. */
    private void offerUndo(String message) {
        undoSnackbar = snackbar(message, Snackbar.LENGTH_LONG)
                .setAction(R.string.action_undo, view -> undo());
        undoSnackbar.show();
    }

    // ---------------------------------------------------------------------------------------
    // Projects

    @NonNull
    @Override
    public ProjectState captureProject() {
        ProjectState project = new ProjectState();
        project.functions = functions();
        parameterPanel.saveTo(project);
        tableController.saveTo(project);
        project.viewport = graphView.getViewportBounds();
        project.equalAxes = graphView.hasEqualAxes();
        project.angleTicks = angleTicks;
        project.data = dataController.getPoints();
        project.surface = surfaceGraphView.getSceneState();
        project.degrees = useDegrees;
        project.analysis = analysisSwitch.isChecked();
        project.trace = traceEnabled;
        project.mode = activeMode == R.id.mode_3d ? ProjectState.MODE_3D
                : activeMode == R.id.mode_table ? ProjectState.MODE_TABLE
                : ProjectState.MODE_GRAPH;
        return project;
    }

    @Override
    public void openProject(@NonNull ProjectState project, @Nullable String name) {
        recordTyping();
        String before = captureProject().toJson().toString();
        restoreProject(project);
        history.recordProject(before, captureProject().toJson().toString());
        updateUndoMenu();
        offerUndo(name == null ? getString(R.string.project_imported)
                : getString(R.string.project_opened, name));
    }

    private void restoreProject(@NonNull ProjectState project) {
        parameterPanel.restoreFrom(project);
        tableController.restoreFrom(project);
        setFunctions(project.functions);
        angleToggle.check(project.degrees ? R.id.btn_deg : R.id.btn_rad);
        analysisSwitch.setChecked(project.analysis);
        setTraceEnabled(project.trace);
        setAngleTicks(project.angleTicks);
        dataController.setPoints(project.data);
        graphView.setDataPoints(project.data);
        graphView.clearCalculusOverlay();
        graphView.setViewportBounds(project.viewport[0], project.viewport[1],
                project.viewport[2], project.viewport[3], project.equalAxes);
        if (project.surface != null) surfaceGraphView.setSceneState(project.surface);
        viewModeToggle.check(ProjectState.MODE_3D.equals(project.mode) ? R.id.mode_3d
                : ProjectState.MODE_TABLE.equals(project.mode) ? R.id.mode_table
                : R.id.mode_graph);
        plotFunctions();
    }

    @Nullable
    private static ProjectState parseProject(@Nullable String json) {
        if (json == null) return null;
        try {
            return ProjectState.fromJson(new JSONObject(json));
        } catch (JSONException | UserException error) {
            android.util.Log.e("OmniMath", "Saved workspace is unreadable", error);
            return null;
        }
    }

    static boolean isSubmitAction(int actionId, KeyEvent event) {
        return actionId == EditorInfo.IME_ACTION_DONE
                || (event != null
                && event.getAction() == KeyEvent.ACTION_UP
                && event.getKeyCode() == KeyEvent.KEYCODE_ENTER);
    }

    // ---------------------------------------------------------------------------------------
    // Plotting

    private void submitFromKeyboard() {
        recordTyping();
        plotFunctions();
        hideSoftKeyboard();
        calculator.clearFunctionFocus();
    }

    private void plotFunctions() {
        liveHandler.removeCallbacksAndMessages(null);
        recordTyping();
        submitPlots();
        updateSliders();
    }

    /** Every row may use the names the others define, so a change of one concerns them all. */
    private void updateDefinitions() {
        List<String> texts = new ArrayList<>(functionRows.size());
        for (FunctionRow row : functionRows) texts.add(row.text());
        definitions = new ProjectDefinitions(texts);
        int functions = definitions.functionMask();
        for (FunctionRow row : functionRows) row.input.setFunctions(functions);
        calculator.setFunctions(functions);
    }

    private void submitPlots() {
        updateDefinitions();
        List<GraphView.PlotDef> plots = new ArrayList<>();
        List<FunctionRow> rows = new ArrayList<>();
        double[] parameters = parameterPanel.values();
        boolean isEmpty = true;
        for (FunctionRow row : functionRows) {
            isEmpty &= row.text().isEmpty();
            if (!row.isPlotted()) continue;
            rows.add(row);
            plots.add(new GraphView.PlotDef(
                    definitions.expression(row.text()), row.color, parameters));
        }
        plottedRows = rows;
        graphView.setPlots(plots);
        if (isEmpty) {
            functionRows.get(0).inputLayout.setError(getString(R.string.function_required_error));
        }
        tableController.refresh();
        updateSurfaces();
    }

    private void updateSliders() {
        updateDefinitions();
        int mask = 0;
        for (FunctionRow row : functionRows) {
            if (row.isVisible) mask |= definitions.parameterMask(row.text());
        }
        parameterPanel.show(mask);
    }

    private void updateSurfaces() {
        if (activeMode != R.id.mode_3d) return;
        List<SurfaceGraphView.SurfaceDef> surfaces = new ArrayList<>();
        double[] parameters = parameterPanel.values();
        for (FunctionRow row : functionRows) {
            if (row.isPlotted() && ExpressionText.isSurface(row.text())) {
                surfaces.add(new SurfaceGraphView.SurfaceDef(
                        definitions.expression(row.text()), row.color, parameters));
            }
        }
        surfaceGraphView.setSurfaces(surfaces, useDegrees);
    }

    // ---------------------------------------------------------------------------------------
    // Workspace

    @NonNull
    @Override
    public List<Expression> visibleExpressions() {
        List<Expression> expressions = new ArrayList<>();
        for (FunctionRow row : functionRows) {
            if (row.isPlotted()) expressions.add(definitions.expression(row.text()));
        }
        return expressions;
    }

    @NonNull
    @Override
    public ProjectDefinitions definitions() {
        return definitions;
    }

    @NonNull
    @Override
    public double[] parameterValues() {
        return parameterPanel.values();
    }

    @Override
    public int shownParameters() {
        return parameterPanel.shownMask();
    }

    @Override
    public boolean usesDegrees() {
        return useDegrees;
    }

    @Override
    public void showMessage(@StringRes int message, @NonNull Object... arguments) {
        showText(getString(message, arguments));
    }

    @Override
    public void showError(@NonNull Throwable error) {
        showText(ErrorText.describe(this, error));
    }

    private void showText(String text) {
        if (!isFinishing() && !isDestroyed()) snackbar(text, Snackbar.LENGTH_LONG).show();
    }

    /** A message above the calculator and the scan button. The calculator would cover it. */
    private Snackbar snackbar(String text, int duration) {
        Snackbar snackbar = Snackbar.make(graphView, text, duration);
        View sheet = findViewById(R.id.calculator_sheet);
        View button = findViewById(R.id.scanner_fab);
        View anchor = topInWindow(button) < topInWindow(sheet) ? button : sheet;
        int room = topInWindow(anchor) - topInWindow(toolbar) - toolbar.getHeight();
        if (room > Forms.dp(this, 56)) {
            snackbar.setAnchorView(anchor);
        } else {
            // In landscape the open calculator reaches up to the toolbar.
            snackbar.getView().setElevation(sheet.getElevation() + 1f);
        }
        return snackbar;
    }

    private static int topInWindow(View view) {
        int[] location = new int[2];
        view.getLocationInWindow(location);
        return location[1];
    }

    private void hideSoftKeyboard() {
        View focusedView = getCurrentFocus();
        InputMethodManager manager = getSystemService(InputMethodManager.class);
        if (focusedView != null && manager != null) {
            manager.hideSoftInputFromWindow(focusedView.getWindowToken(), 0);
        }
    }

    // ---------------------------------------------------------------------------------------
    // Lifecycle

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        recordTyping();
        outState.putString(STATE_PROJECT, captureProject().toJson().toString());
        calculator.saveState(outState);
        outState.putBoolean(STATE_FUNCTION_LIST_EXPANDED, isFunctionListExpanded);
        dataController.saveDraft(outState);
        super.onSaveInstanceState(outState);
    }

    @Override
    protected void onPause() {
        super.onPause();
        parameterPanel.pause();
        projectController.autosave();
        surfaceGraphView.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        surfaceGraphView.onResume();
        parameterPanel.resume();
    }

    @Override
    protected void onDestroy() {
        parameterPanel.pause();
        scannerController.close();
        liveHandler.removeCallbacksAndMessages(null);
        tableController.close();
        // Lets an export that is being written finish.
        executor.shutdown();
        super.onDestroy();
    }
}
