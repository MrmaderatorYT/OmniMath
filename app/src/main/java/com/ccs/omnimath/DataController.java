package com.ccs.omnimath;

import android.annotation.SuppressLint;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;

/** Points entered by hand or read from a CSV file, and the curves fitted to them. */
final class DataController {

    interface Listener {
        /** {@code points} holds x and y in turn, {@code curves} the functions to add. */
        void onDataApplied(@NonNull double[] points, @NonNull List<String> curves);
    }

    private static final String STATE_DRAFT = "state_data_draft";
    @StringRes private static final int[] CURVE_NAMES = {
            R.string.data_linear, R.string.data_quadratic, R.string.data_exponential};

    private final AppCompatActivity activity;
    private final Workspace workspace;
    private final Executor worker;
    private final Listener listener;
    private final ActivityResultLauncher<String[]> filePicker;
    private double[] points = new double[0];
    /** The field of the dialog while it is open. */
    @Nullable private TextInputEditText openField;

    DataController(
            @NonNull AppCompatActivity activity, @NonNull Workspace workspace,
            @NonNull Executor worker, @NonNull Listener listener) {
        this.activity = activity;
        this.workspace = workspace;
        this.worker = worker;
        this.listener = listener;
        filePicker = activity.registerForActivityResult(
                new ActivityResultContracts.OpenDocument(), this::importFrom);
    }

    @NonNull
    double[] getPoints() {
        return points.clone();
    }

    void setPoints(@NonNull double[] points) {
        this.points = points.clone();
    }

    /** Keeps what has been typed when the screen rotates. */
    void saveDraft(@NonNull Bundle state) {
        if (openField != null) state.putString(STATE_DRAFT, Forms.text(openField));
    }

    void restoreDraft(@NonNull Bundle state) {
        String draft = state.getString(STATE_DRAFT);
        if (draft != null) show(draft);
    }

    void show() {
        show(DataTable.toText(points));
    }

    // ---------------------------------------------------------------------------------------
    // The dialog

    /** One kind of curve with its check box. */
    private static final class CurveRow {
        final MaterialCheckBox box;
        final FormulaView formula;
        final TextView quality;
        @Nullable Regression fit;

        CurveRow(MaterialCheckBox box, FormulaView formula, TextView quality) {
            this.box = box;
            this.formula = formula;
            this.quality = quality;
        }
    }

    @SuppressLint("ClickableViewAccessibility")  // The field handles every touch itself.
    private void show(String text) {
        LinearLayout form = Forms.create(activity);
        TextInputEditText field = Forms.field(
                form, activity.getString(R.string.data_points), text, false);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setGravity(Gravity.TOP | Gravity.START);
        field.setMinLines(4);
        field.setMaxLines(8);
        field.setVerticalScrollBarEnabled(true);
        field.setOnTouchListener((view, event) -> {
            // A long list scrolls inside its field, not the whole dialog.
            if (view.canScrollVertically(1) || view.canScrollVertically(-1)) {
                view.getParent().requestDisallowInterceptTouchEvent(true);
            }
            return false;
        });

        MaterialButton importButton = new MaterialButton(
                activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        importButton.setText(R.string.data_import);
        importButton.setOnClickListener(view -> filePicker.launch(new String[]{
                "text/csv", "text/comma-separated-values", "text/tab-separated-values",
                "text/plain", "application/csv", "application/vnd.ms-excel"}));
        form.addView(importButton);

        TextView title = new TextView(activity);
        title.setText(R.string.data_curves);
        title.setTextAppearance(
                com.google.android.material.R.style.TextAppearance_Material3_TitleSmall);
        title.setPadding(0, Forms.dp(activity, 12), 0, 0);
        form.addView(title);
        CurveRow[] rows = new CurveRow[CURVE_NAMES.length];
        for (int i = 0; i < rows.length; ++i) rows[i] = addCurveRow(form, CURVE_NAMES[i]);

        Runnable refresh = () -> refresh(field, rows);
        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                field.removeCallbacks(refresh);
                field.postDelayed(refresh, 200L);
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        refresh.run();

        openField = field;
        AlertDialog dialog = Forms.show(
                activity, R.string.data_title, form, R.string.apply, field, shown -> {
                    double[] next = DataTable.typedPoints(Forms.text(field));
                    refresh(field, rows);
                    List<String> curves = new ArrayList<>();
                    for (CurveRow row : rows) {
                        if (row.box.isChecked() && row.fit != null) curves.add(row.fit.expression);
                    }
                    listener.onDataApplied(next, curves);
                    return true;
                });
        dialog.setOnDismissListener(dismissed -> {
            if (openField == field) openField = null;
        });
    }

    private CurveRow addCurveRow(LinearLayout form, @StringRes int name) {
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        MaterialCheckBox box = new MaterialCheckBox(activity);
        box.setText(name);
        row.addView(box, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView quality = new TextView(activity);
        row.addView(quality);
        form.addView(row);

        FormulaView formula = new FormulaView(activity);
        formula.setPadding(Forms.dp(activity, 32), 0, 0, Forms.dp(activity, 4));
        HorizontalScrollView scroll = new HorizontalScrollView(activity);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.addView(formula);
        form.addView(scroll);
        return new CurveRow(box, formula, quality);
    }

    /** Shows what the text says so far: the number of points and the curves through them. */
    private void refresh(TextInputEditText field, CurveRow[] rows) {
        TextInputLayout layout = (TextInputLayout) field.getTag();
        double[] typed;
        try {
            typed = DataTable.typedPoints(Forms.text(field));
            layout.setError(null);
        } catch (UserException error) {
            layout.setError(ErrorText.describe(activity, error));
            typed = new double[0];
        }
        int count = typed.length / 2;
        layout.setHelperText(count == 0 ? activity.getString(R.string.data_hint)
                : activity.getResources().getQuantityString(R.plurals.data_count, count, count));
        for (int kind = 0; kind < rows.length; ++kind) {
            CurveRow row = rows[kind];
            row.fit = Regression.fit(kind, typed);
            row.box.setEnabled(row.fit != null);
            row.formula.setVisibility(row.fit == null ? View.GONE : View.VISIBLE);
            row.quality.setText(row.fit == null || Double.isNaN(row.fit.determination) ? ""
                    : "R\u00b2 = " + ExpressionText.formatNumber(row.fit.determination, 4));
            if (row.fit != null) row.formula.setSource(row.fit.expression, 0);
        }
    }

    // ---------------------------------------------------------------------------------------
    // Files

    private void importFrom(@Nullable Uri uri) {
        if (uri == null) return;
        worker.execute(() -> {
            try (InputStream input = activity.getContentResolver().openInputStream(uri)) {
                if (input == null) throw new IOException("Cannot read the chosen file");
                DataTable table = DataTable.read(
                        new String(ProjectStore.readBytes(input), StandardCharsets.UTF_8));
                activity.runOnUiThread(() -> {
                    if (!activity.isDestroyed()) chooseColumn(table);
                });
            } catch (IOException | RuntimeException error) {
                activity.runOnUiThread(() -> workspace.showError(error));
            }
        });
    }

    /** The first column with numbers is x. If several others have some, the user picks y. */
    private void chooseColumn(DataTable table) {
        List<Integer> columns = new ArrayList<>();
        List<String> titles = new ArrayList<>();
        for (int i = 0; i < table.columns; ++i) {
            if (!table.hasNumbers(i)) continue;
            columns.add(i);
            boolean titled = table.titles != null && i < table.titles.length
                    && !table.titles[i].isEmpty();
            titles.add(titled ? table.titles[i] : activity.getString(R.string.data_column, i + 1));
        }
        if (columns.size() < 2) {
            workspace.showMessage(R.string.error_data_file);
        } else if (columns.size() == 2) {
            showImported(table, columns.get(0), columns.get(1));
        } else {
            new MaterialAlertDialogBuilder(activity)
                    .setTitle(activity.getString(R.string.data_choose_column, titles.get(0)))
                    .setItems(titles.subList(1, titles.size()).toArray(new String[0]),
                            (dialog, index) -> showImported(
                                    table, columns.get(0), columns.get(index + 1)))
                    .show();
        }
    }

    private void showImported(DataTable table, int xColumn, int yColumn) {
        try {
            String text = DataTable.toText(table.points(xColumn, yColumn));
            // The dialog is gone if the screen was rotated while the file was being chosen.
            if (openField != null) openField.setText(text);
            else show(text);
        } catch (UserException error) {
            workspace.showError(error);
        }
    }
}
