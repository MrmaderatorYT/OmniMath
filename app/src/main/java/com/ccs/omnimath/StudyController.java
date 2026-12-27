package com.ccs.omnimath;

import android.widget.LinearLayout;

import androidx.annotation.NonNull;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/** Derivative, tangent and definite integral of one of the plotted functions. */
final class StudyController {

    private static final int AREA_STEPS = 512;

    interface Listener {
        /** {@code area} holds x,y pairs of the curve between the integration bounds. */
        void onStudyResult(double x, double y, double slope, @NonNull float[] area);
    }

    private final AppCompatActivity activity;
    private final Workspace workspace;
    private final Executor worker;
    private final Listener listener;

    StudyController(
            @NonNull AppCompatActivity activity, @NonNull Workspace workspace,
            @NonNull Executor worker, @NonNull Listener listener) {
        this.activity = activity;
        this.workspace = workspace;
        this.worker = worker;
        this.listener = listener;
    }

    void show() {
        chooseFunction(R.string.study_tools, this::showForm);
    }

    /** Asks which of the plotted functions of x to work with if there are several. */
    void chooseFunction(@StringRes int title, @NonNull Consumer<Expression> onChosen) {
        List<Expression> functions = new ArrayList<>();
        List<String> titles = new ArrayList<>();
        for (Expression source : workspace.visibleExpressions()) {
            try (MathEngine.CompiledExpression expression = source.compile()) {
                if (expression.getKind() != MathEngine.KIND_EXPLICIT) continue;
                functions.add(source);
                titles.add(source.source);
            } catch (RuntimeException ignored) {
                // Its row already shows the error.
            }
        }
        if (functions.isEmpty()) {
            workspace.showMessage(R.string.study_no_function);
        } else if (functions.size() == 1) {
            onChosen.accept(functions.get(0));
        } else {
            new MaterialAlertDialogBuilder(activity)
                    .setTitle(title)
                    .setItems(titles.toArray(new String[0]),
                            (dialog, index) -> onChosen.accept(functions.get(index)))
                    .show();
        }
    }

    private void showForm(Expression source) {
        LinearLayout form = Forms.create(activity);
        TextInputEditText x = Forms.numberField(form, activity.getString(R.string.study_x), 0);
        TextInputEditText a = Forms.numberField(
                form, activity.getString(R.string.integral_a), -1);
        TextInputEditText b = Forms.numberField(
                form, activity.getString(R.string.integral_b), 1);
        Forms.show(activity, R.string.study_tools, form, R.string.calculate, x, dialog -> {
            compute(source, Forms.number(x), Forms.number(a), Forms.number(b), dialog, x);
            return false;
        });
    }

    private void compute(
            Expression source, double x, double from, double to, AlertDialog dialog,
            TextInputEditText errorField) {
        double[] parameters = workspace.parameterValues();
        boolean degrees = workspace.usesDegrees();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
        worker.execute(() -> {
            try (MathEngine.CompiledExpression expression = source.compile()) {
                double y = expression.evaluate(x, 0, 0, parameters, degrees, 0);
                double slope = expression.derivative(x, parameters, degrees);
                double integral = expression.integral(from, to, parameters, degrees);
                float[] area = new float[2 * (AREA_STEPS + 1)];
                double low = Math.min(from, to);
                double width = Math.abs(to - from);
                for (int i = 0; i <= AREA_STEPS; ++i) {
                    double position = low + width * i / AREA_STEPS;
                    area[2 * i] = (float) position;
                    area[2 * i + 1] = (float) expression.evaluate(
                            position, 0, 0, parameters, degrees, 0);
                }
                activity.runOnUiThread(() -> {
                    if (activity.isDestroyed()) return;
                    dialog.dismiss();
                    listener.onStudyResult(x, y, slope, area);
                    showResult(x, y, slope, from, to, integral);
                });
            } catch (RuntimeException error) {
                activity.runOnUiThread(() -> {
                    if (activity.isDestroyed() || !dialog.isShowing()) return;
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                    Forms.setError(errorField, ErrorText.describe(activity, error));
                });
            }
        });
    }

    private void showResult(
            double x, double y, double slope, double from, double to, double integral) {
        String position = ExpressionText.formatNumber(x, 6);
        String text = "f(" + position + ") = " + describe(y)
                + "\nf′(" + position + ") = " + describe(slope)
                + "\n∫ f(x) dx [" + ExpressionText.formatNumber(from, 6) + "; "
                + ExpressionText.formatNumber(to, 6) + "] = " + describe(integral)
                + "\n\n" + activity.getString(R.string.study_note);
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.study_tools)
                .setMessage(text)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private String describe(double value) {
        return Double.isFinite(value) ? ExpressionText.formatNumber(value, 9)
                : activity.getString(R.string.study_undefined);
    }
}
