package com.ccs.omnimath;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.GridLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.EdgeToEdge;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.color.DynamicColors;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.snackbar.Snackbar;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Determinants, inverse matrices and systems of linear equations. The results follow the typing,
 * and what has been typed is still there the next time.
 */
public final class MatrixActivity extends AppCompatActivity {

    /** Whether angles in the cells are in degrees. */
    static final String EXTRA_DEGREES = "degrees";

    private static final String PREFERENCES = "matrices";
    private static final String KEY_STATE = "state";
    private static final int MAX_SIZE = 6;
    /** Where a row keeps its right-hand side, however many unknowns there are. */
    private static final int RIGHT_SIDE = MAX_SIZE;
    private static final String UNKNOWNS = "xyzuvw";
    private static final long RESULT_DELAY_MS = 120L;
    private static final double[] NO_PARAMETERS = new double[26];

    /** What has been typed. Cells beyond the current size keep their text. */
    private static final class Sheet {
        final String key;
        int rows = 3;
        int columns = 3;
        final String[][] cells = new String[MAX_SIZE][MAX_SIZE + 1];

        Sheet(String key) {
            this.key = key;
            clear();
        }

        void clear() {
            for (String[] row : cells) java.util.Arrays.fill(row, "");
        }

        void saveTo(JSONObject state) throws JSONException {
            JSONArray text = new JSONArray();
            for (String[] row : cells) {
                for (String cell : row) text.put(cell);
            }
            state.put(key, new JSONObject()
                    .put("rows", rows).put("columns", columns).put("cells", text));
        }

        void restoreFrom(JSONObject state) throws JSONException {
            JSONObject saved = state.getJSONObject(key);
            rows = Math.max(1, Math.min(MAX_SIZE, saved.getInt("rows")));
            columns = Math.max(1, Math.min(MAX_SIZE, saved.getInt("columns")));
            JSONArray text = saved.getJSONArray("cells");
            for (int i = 0; i < MAX_SIZE * (MAX_SIZE + 1); ++i) {
                cells[i / (MAX_SIZE + 1)][i % (MAX_SIZE + 1)] = text.getString(i);
            }
        }
    }

    /** A cell on screen. */
    private static final class Cell {
        final MathEditText input;
        final int row;
        /** The column in {@link Sheet#cells}. */
        final int column;

        Cell(MathEditText input, int row, int column) {
            this.input = input;
            this.row = row;
            this.column = column;
        }
    }

    private final Sheet square = new Sheet("square");
    private final Sheet system = new Sheet("system");
    /** The one on screen. */
    private Sheet sheet = square;
    private final List<Cell> cells = new ArrayList<>();
    private MaterialButtonToggleGroup modeToggle;
    private GridLayout grid;
    private LinearLayout results;
    private boolean degrees;
    private final Runnable showResults = this::showResults;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        DynamicColors.applyToActivityIfAvailable(this);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_matrix);
        degrees = getIntent().getBooleanExtra(EXTRA_DEGREES, false);
        modeToggle = findViewById(R.id.matrix_mode_toggle);
        grid = findViewById(R.id.matrix_grid);
        results = findViewById(R.id.matrix_results);

        restore();
        configureLayout();
        configureToolbar();
        configureKeypad();
        configureStepper(true, R.id.matrix_rows_less, R.id.matrix_rows_more);
        configureStepper(false, R.id.matrix_columns_less, R.id.matrix_columns_more);
        modeToggle.check(sheet == system ? R.id.matrix_mode_system : R.id.matrix_mode_square);
        modeToggle.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked) return;
            sheet = checkedId == R.id.matrix_mode_system ? system : square;
            showSheet();
        });
        showSheet();
    }

    @Override
    protected void onPause() {
        super.onPause();
        try {
            JSONObject state = new JSONObject().put("showsSystem", sheet == system);
            square.saveTo(state);
            system.saveTo(state);
            preferences().edit().putString(KEY_STATE, state.toString()).apply();
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    @Override
    protected void onDestroy() {
        results.removeCallbacks(showResults);
        super.onDestroy();
    }

    private SharedPreferences preferences() {
        return getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
    }

    private void restore() {
        String saved = preferences().getString(KEY_STATE, null);
        if (saved == null) return;
        try {
            JSONObject state = new JSONObject(saved);
            square.restoreFrom(state);
            system.restoreFrom(state);
            if (state.getBoolean("showsSystem")) sheet = system;
        } catch (JSONException error) {
            android.util.Log.e("OmniMath", "Saved matrices are unreadable", error);
        }
    }

    // ---------------------------------------------------------------------------------------
    // Controls

    private void configureLayout() {
        View root = findViewById(R.id.matrix_root);
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, windowInsets) -> {
            Insets safe = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            return windowInsets;
        });
        Configuration screen = getResources().getConfiguration();
        if (screen.screenWidthDp <= screen.screenHeightDp || screen.screenHeightDp >= 600) return;
        // On a phone in landscape the keypad would leave no room above it.
        ((LinearLayout) findViewById(R.id.matrix_body)).setOrientation(LinearLayout.HORIZONTAL);
        for (int id : new int[]{R.id.matrix_scroll, R.id.matrix_keypad}) {
            LinearLayout.LayoutParams params =
                    (LinearLayout.LayoutParams) findViewById(id).getLayoutParams();
            params.width = 0;
            params.weight = 1f;
            if (id == R.id.matrix_scroll) params.height = ViewGroup.LayoutParams.MATCH_PARENT;
        }
    }

    private void configureToolbar() {
        MaterialToolbar toolbar = findViewById(R.id.matrix_toolbar);
        toolbar.setNavigationOnClickListener(view -> finish());
        toolbar.setOnMenuItemClickListener(item -> {
            if (item.getItemId() != R.id.action_clear_matrix) return false;
            Sheet cleared = sheet;
            String[][] before = new String[MAX_SIZE][];
            for (int row = 0; row < MAX_SIZE; ++row) before[row] = cleared.cells[row].clone();
            cleared.clear();
            showSheet();
            Snackbar message = Snackbar
                    .make(results, R.string.matrix_cleared, Snackbar.LENGTH_LONG)
                    .setAction(R.string.action_undo, view -> {
                        for (int row = 0; row < MAX_SIZE; ++row) {
                            cleared.cells[row] = before[row];
                        }
                        showSheet();
                    });
            // Next to the cells, the keypad begins right under the toolbar.
            LinearLayout body = findViewById(R.id.matrix_body);
            if (body.getOrientation() == LinearLayout.VERTICAL) {
                message.setAnchorView(R.id.matrix_keypad);
            }
            message.show();
            return true;
        });
    }

    private void configureStepper(boolean forRows, int less, int more) {
        for (int step : new int[]{-1, 1}) {
            findViewById(step < 0 ? less : more).setOnClickListener(view -> {
                // A matrix with an inverse has as many rows as columns.
                if (forRows || sheet == square) sheet.rows += step;
                if (!forRows || sheet == square) sheet.columns += step;
                showSheet();
            });
        }
    }

    private void showStepper(int label, int count, int less, int more,
                             @StringRes int name, int value) {
        String text = getString(name);
        ((TextView) findViewById(label)).setText(text);
        ((TextView) findViewById(count)).setText(sheet == square
                ? value + " \u00d7 " + value : String.valueOf(value));
        findViewById(less).setEnabled(value > 1);
        findViewById(less).setContentDescription(getString(R.string.matrix_less, text));
        findViewById(more).setEnabled(value < MAX_SIZE);
        findViewById(more).setContentDescription(getString(R.string.matrix_more, text));
    }

    private void configureKeypad() {
        ViewGroup keypad = findViewById(R.id.matrix_keypad);
        for (int i = 0; i < keypad.getChildCount(); ++i) {
            View key = keypad.getChildAt(i);
            Object token = key.getTag();
            if (token != null) key.setOnClickListener(view -> cell().insert(token.toString()));
        }
        View backspace = findViewById(R.id.matrix_key_backspace);
        backspace.setOnClickListener(view -> cell().deleteBackward());
        backspace.setOnLongClickListener(view -> {
            cell().setText("");
            return true;
        });
        findViewById(R.id.matrix_key_next).setOnClickListener(view -> focusNextCell());
    }

    // ---------------------------------------------------------------------------------------
    // Cells

    /** The cell the keypad types into. */
    @NonNull
    private MathEditText cell() {
        for (Cell cell : cells) {
            if (cell.input.isFocused()) return cell.input;
        }
        cells.get(0).input.requestFocus();
        return cells.get(0).input;
    }

    private void focusNextCell() {
        int index = 0;
        while (index < cells.size() && !cells.get(index).input.isFocused()) ++index;
        MathEditText next = cells.get((index + 1) % cells.size()).input;
        next.requestFocus();
        next.setSelection(next.length());
    }

    /** Builds the cells of the current sheet. */
    private void showSheet() {
        boolean isSystem = sheet == system;
        showStepper(R.id.matrix_rows_label, R.id.matrix_rows_count, R.id.matrix_rows_less,
                R.id.matrix_rows_more, isSystem ? R.string.matrix_equations : R.string.matrix_size,
                sheet.rows);
        showStepper(R.id.matrix_columns_label, R.id.matrix_columns_count,
                R.id.matrix_columns_less, R.id.matrix_columns_more, R.string.matrix_unknowns,
                sheet.columns);
        findViewById(R.id.matrix_columns_stepper).setVisibility(isSystem ? View.VISIBLE : View.GONE);

        cells.clear();
        grid.removeAllViews();
        grid.setColumnCount(isSystem ? 2 * sheet.columns + 1 : sheet.columns);
        for (int row = 0; row < sheet.rows; ++row) {
            for (int column = 0; column < sheet.columns; ++column) {
                addCell(row, column);
                if (!isSystem) continue;
                boolean last = column == sheet.columns - 1;
                addLabel(MathFormula.join(MathFormula.parse(UNKNOWNS.substring(column, column + 1), 0),
                        MathFormula.relation(last ? "=" : "+")));
            }
            if (isSystem) addCell(row, RIGHT_SIDE);
        }
        MathEditText first = cells.get(0).input;
        for (Cell cell : cells) {
            if (cell.input.length() > 0) continue;
            first = cell.input;
            break;
        }
        first.requestFocus();
        showResults();
    }

    private void addCell(int row, int column) {
        MathEditText input = new MathEditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setShowSoftInputOnFocus(false);
        input.setSaveEnabled(false);
        input.setGravity(Gravity.CENTER);
        input.setBackgroundResource(R.drawable.bg_matrix_cell);
        int padding = Forms.dp(this, 4);
        input.setPadding(padding, padding, padding, padding);
        input.setPlaceholder("0");
        // Not drawn, but read aloud.
        input.setHint(getString(R.string.matrix_cell, row + 1,
                column == RIGHT_SIDE ? sheet.columns + 1 : column + 1));
        input.setText(sheet.cells[row][column]);
        Sheet owner = sheet;
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                owner.cells[row][column] = s.toString();
                results.removeCallbacks(showResults);
                results.postDelayed(showResults, RESULT_DELAY_MS);
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        input.setOnEditorActionListener((view, action, event) -> {
            if (MainActivity.isSubmitAction(action, event)) focusNextCell();
            return true;
        });
        GridLayout.LayoutParams params = new GridLayout.LayoutParams();
        boolean wide = getResources().getConfiguration().smallestScreenWidthDp >= 600;
        params.width = Forms.dp(this, wide ? 80 : 56);
        params.setGravity(Gravity.FILL_VERTICAL);
        int margin = Forms.dp(this, 3);
        params.setMargins(margin, margin, margin, margin);
        input.setOnFocusChangeListener((view, focused) -> {
            // Only the cursor would scroll into view, and the cell could stay half hidden.
            if (focused) view.post(() -> view.requestRectangleOnScreen(new Rect(
                    -margin, -margin, view.getWidth() + margin, view.getHeight() + margin)));
        });
        input.setMinimumHeight(Forms.dp(this, 48));
        grid.addView(input, params);
        cells.add(new Cell(input, row, column));
    }

    private void addLabel(MathFormula.Node formula) {
        FormulaView label = new FormulaView(this);
        label.setFormula(formula, "");
        // The cells say where they belong.
        label.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        GridLayout.LayoutParams params = new GridLayout.LayoutParams();
        params.setGravity(Gravity.CENTER_VERTICAL);
        grid.addView(label, params);
    }

    // ---------------------------------------------------------------------------------------
    // Results

    private void showResults() {
        results.removeCallbacks(showResults);
        results.removeAllViews();
        boolean isSystem = sheet == system;
        Fraction[][] matrix = new Fraction[sheet.rows][isSystem ? sheet.columns + 1 : sheet.columns];
        boolean exact = true;
        boolean empty = true;
        String problem = null;
        for (Cell cell : cells) {
            int column = cell.column == RIGHT_SIDE ? sheet.columns : cell.column;
            String text = ExpressionText.closeOpenParentheses(Forms.text(cell.input).trim());
            boolean valid = true;
            matrix[cell.row][column] = Fraction.ZERO;
            if (!text.isEmpty()) {
                empty = false;
                try {
                    Calculation value = Calculation.of(
                            new Expression(text), NO_PARAMETERS, 0, degrees);
                    Fraction fraction = Fraction.parse(value.exact);
                    exact &= fraction != null;
                    matrix[cell.row][column] =
                            fraction != null ? fraction : Fraction.of(value.value);
                } catch (RuntimeException error) {
                    valid = false;
                    if (problem == null) {
                        problem = getString(R.string.matrix_cell_error, cell.row + 1, column + 1,
                                ErrorText.describe(this, error));
                    }
                }
            }
            cell.input.setActivated(!valid);
        }
        if (empty) {
            addText(getString(isSystem ? R.string.matrix_system_hint : R.string.matrix_square_hint),
                    false);
        } else if (problem != null) {
            addText(problem, true);
        } else if (isSystem) {
            showSolution(LinearAlgebra.solve(matrix, exact), exact);
        } else {
            showDeterminantAndInverse(matrix, exact);
        }
    }

    private void showDeterminantAndInverse(Fraction[][] matrix, boolean exact) {
        Fraction determinant = LinearAlgebra.determinant(matrix, exact);
        addNumber(MathFormula.join(MathFormula.functionName("det"), MathFormula.parse("A", 0)),
                "det A", determinant, exact);
        Fraction[][] inverse = LinearAlgebra.inverse(matrix, exact);
        if (inverse == null) {
            addText(getString(R.string.matrix_no_inverse), false);
            return;
        }
        List<String> texts = new ArrayList<>();
        for (Fraction[] row : inverse) {
            for (Fraction value : row) texts.add(LinearAlgebra.text(value, exact));
        }
        addFormula(MathFormula.join(MathFormula.parse("A^(-1)", 0), MathFormula.relation("="),
                MathFormula.matrix(texts, matrix.length)), "A^(-1) = " + texts);
    }

    private void showSolution(@Nullable LinearAlgebra.Solution solution, boolean exact) {
        if (solution == null) {
            addText(getString(R.string.matrix_no_solution), false);
            return;
        }
        boolean unique = solution.isUnique();
        if (!unique) addText(getString(R.string.matrix_many_solutions), false);
        for (int i = 0; i < solution.unknowns.length; ++i) {
            Fraction[] unknown = solution.unknowns[i];
            String name = UNKNOWNS.substring(i, i + 1);
            if (unknown == null) {
                addText(getString(R.string.matrix_free_unknown, name), false);
            } else if (unique) {
                addNumber(MathFormula.parse(name, 0), name, unknown[unknown.length - 1], exact);
            } else {
                String sum = LinearAlgebra.sum(unknown, UNKNOWNS, exact);
                addFormula(MathFormula.join(MathFormula.parse(name, 0), MathFormula.relation("="),
                        MathFormula.parse(sum, 0)), name + " = " + sum);
            }
        }
    }

    /** Shows "name = 8/5 ≈ 1.6". */
    private void addNumber(MathFormula.Node name, String spoken, Fraction value, boolean exact) {
        String text = LinearAlgebra.text(value, exact);
        MathFormula.Node formula = MathFormula.join(
                name, MathFormula.relation("="), MathFormula.parse(text, 0));
        String description = spoken + " = " + text;
        if (text.indexOf('/') >= 0) {
            String decimal = LinearAlgebra.decimal(value);
            formula = MathFormula.join(
                    formula, MathFormula.relation("\u2248"), MathFormula.parse(decimal, 0));
            description += " \u2248 " + decimal;
        }
        addFormula(formula, description);
    }

    private void addFormula(MathFormula.Node formula, String description) {
        FormulaView view = new FormulaView(this);
        view.setTextSize(20f);
        view.setFormula(formula, description);
        int padding = Forms.dp(this, 6);
        view.setPadding(0, padding, 0, padding);
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.addView(view);
        results.addView(scroll);
    }

    private void addText(String text, boolean isError) {
        TextView view = new TextView(this);
        view.setTextAppearance(
                com.google.android.material.R.style.TextAppearance_Material3_BodyLarge);
        view.setTextColor(MaterialColors.getColor(results, isError
                ? androidx.appcompat.R.attr.colorError
                : com.google.android.material.R.attr.colorOnSurfaceVariant));
        view.setText(text);
        int padding = Forms.dp(this, 4);
        view.setPadding(0, padding, 0, padding);
        results.addView(view);
    }
}
