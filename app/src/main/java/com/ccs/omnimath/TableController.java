package com.ccs.omnimath;

import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TableLayout;
import android.widget.TableRow;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.textfield.TextInputEditText;

import java.util.List;
import java.util.concurrent.Executor;

/** The table mode: its range settings, its view and its CSV export. */
final class TableController {

    private final AppCompatActivity activity;
    private final Workspace workspace;
    private final Executor worker;
    private final View container;
    private final TableLayout table;
    private final MaterialButtonToggleGroup stepToggle;
    private double from = -10;
    private double to = 10;
    private double step = 0.5;
    private String customX = "";
    /** Only the newest request may fill the table. */
    private long revision;
    private boolean updatingToggle;

    TableController(
            @NonNull AppCompatActivity activity, @NonNull Workspace workspace,
            @NonNull Executor worker) {
        this.activity = activity;
        this.workspace = workspace;
        this.worker = worker;
        container = activity.findViewById(R.id.table_scroll_horizontal);
        table = activity.findViewById(R.id.value_table);
        stepToggle = activity.findViewById(R.id.table_step_toggle);
        stepToggle.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked || updatingToggle) return;
            step = checkedId == R.id.table_step_one ? 1.0 : 0.5;
            refresh();
        });
    }

    void setVisible(boolean visible) {
        container.setVisibility(visible ? View.VISIBLE : View.GONE);
        stepToggle.setVisibility(visible ? View.VISIBLE : View.GONE);
        refresh();
    }

    void saveTo(@NonNull ProjectState project) {
        project.tableFrom = from;
        project.tableTo = to;
        project.tableStep = step;
        project.customX = customX;
    }

    void restoreFrom(@NonNull ProjectState project) {
        apply(project.tableFrom, project.tableTo, project.tableStep, project.customX);
    }

    private void apply(double from, double to, double step, String customX) {
        this.from = from;
        this.to = to;
        this.step = step;
        this.customX = customX;
        updatingToggle = true;
        if (step == 0.5 || step == 1.0) {
            stepToggle.check(step == 1.0 ? R.id.table_step_one : R.id.table_step_half);
        } else {
            // Neither button describes this step.
            stepToggle.setSelectionRequired(false);
            stepToggle.clearChecked();
            stepToggle.setSelectionRequired(true);
        }
        updatingToggle = false;
    }

    /** Recomputes the table if it is on screen. */
    void refresh() {
        long request = ++revision;
        if (container.getVisibility() != View.VISIBLE) return;
        List<Expression> expressions = workspace.visibleExpressions();
        double[] parameters = workspace.parameterValues();
        boolean degrees = workspace.usesDegrees();
        double[] xs = ValueTable.xValues(from, to, step, customX);
        worker.execute(() -> {
            ValueTable values = ValueTable.build(expressions, parameters, degrees, xs);
            activity.runOnUiThread(() -> {
                if (request == revision && !activity.isDestroyed()) show(values);
            });
        });
    }

    private void show(ValueTable values) {
        table.removeAllViews();
        TableRow header = new TableRow(activity);
        header.addView(cell(activity.getString(R.string.table_x), true));
        for (String title : values.headers) header.addView(cell(title, true));
        table.addView(header);
        if (values.headers.isEmpty()) {
            TableRow empty = new TableRow(activity);
            empty.addView(cell(activity.getString(R.string.table_empty), false));
            table.addView(empty);
            return;
        }
        for (String[] cells : values.rows) {
            TableRow row = new TableRow(activity);
            for (String value : cells) row.addView(cell(value, false));
            table.addView(row);
        }
    }

    private TextView cell(String value, boolean header) {
        TextView cell = new TextView(activity);
        int horizontal = Forms.dp(activity, 14);
        int vertical = Forms.dp(activity, 10);
        cell.setText(value);
        cell.setPadding(horizontal, vertical, horizontal, vertical);
        cell.setGravity(Gravity.CENTER);
        cell.setSingleLine(true);
        cell.setTextAppearance(header
                ? com.google.android.material.R.style.TextAppearance_Material3_TitleSmall
                : com.google.android.material.R.style.TextAppearance_Material3_BodyMedium);
        if (header) {
            cell.setBackgroundColor(MaterialColors.getColor(
                    cell, com.google.android.material.R.attr.colorSurfaceVariant));
        }
        return cell;
    }

    /** {@code onApplied} runs after new settings are in effect. */
    void showSettings(@NonNull Runnable onApplied) {
        LinearLayout form = Forms.create(activity);
        TextInputEditText fromField = Forms.numberField(
                form, activity.getString(R.string.from_value), from);
        TextInputEditText toField = Forms.numberField(
                form, activity.getString(R.string.to_value), to);
        TextInputEditText stepField = Forms.numberField(
                form, activity.getString(R.string.step_value), step);
        TextInputEditText customField = Forms.field(
                form, activity.getString(R.string.custom_x), customX, false);
        Forms.show(activity, R.string.table_settings, form, R.string.apply, customField,
                dialog -> {
                    double newFrom = Forms.number(fromField);
                    double newTo = Forms.number(toField);
                    double newStep = Forms.number(stepField);
                    String newCustomX = Forms.text(customField);
                    ValueTable.xValues(newFrom, newTo, newStep, newCustomX);
                    apply(newFrom, newTo, newStep, newCustomX);
                    refresh();
                    onApplied.run();
                    return true;
                });
    }

    void exportCsv(@NonNull ExportController exporter) {
        List<Expression> expressions = workspace.visibleExpressions();
        double[] parameters = workspace.parameterValues();
        boolean degrees = workspace.usesDegrees();
        double[] xs = ValueTable.xValues(from, to, step, customX);
        worker.execute(() -> exporter.exportText(ExportController.TABLE,
                ValueTable.build(expressions, parameters, degrees, xs).toCsv()));
    }

    void close() {
        ++revision;
    }
}
