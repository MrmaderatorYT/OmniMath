package com.ccs.omnimath;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButtonToggleGroup;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** The screen for matrices, from the keys to the results. */
@RunWith(AndroidJUnit4.class)
public class MatrixActivityTest {

    private ActivityScenario<MatrixActivity> scenario;

    @Before
    public void openEmptyMatrix() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        context.getSharedPreferences("matrices", Context.MODE_PRIVATE).edit().clear().commit();
        scenario = ActivityScenario.launch(new Intent(context, MatrixActivity.class)
                .putExtra(MatrixActivity.EXTRA_DEGREES, true));
    }

    @After
    public void close() {
        scenario.close();
    }

    @Test
    public void keysFillTheMatrix() {
        scenario.onActivity(activity -> {
            activity.findViewById(R.id.matrix_rows_less).performClick();
            // 1/2, 3 and 4, 5
            type(activity, "1", "/", "2");
            next(activity);
            type(activity, "3");
            next(activity);
            type(activity, "4");
            next(activity);
            type(activity, "5");
        });
        waitForResults("det A = -19/2 \u2248 -9.5", "A^(-1) = [-10/19, 6/19, 8/19, -1/19]");
        // What has been typed survives a rotation.
        scenario.recreate();
        waitForResults("det A = -19/2 \u2248 -9.5", "A^(-1) = [-10/19, 6/19, 8/19, -1/19]");
    }

    @Test
    public void anglesAndSingularMatrices() {
        scenario.onActivity(activity -> {
            activity.findViewById(R.id.matrix_rows_less).performClick();
            fill(activity, "cos(60)", "-sin(30", "sin(30)", "cos(60)");
        });
        waitForResults("det A = 1/2 \u2248 0.5", "A^(-1) = [1, 1, -1, 1]");
        scenario.onActivity(activity -> fill(activity, "sqrt(2)", "2", "1", "sqrt(2)"));
        waitForResults("det A = 0", text(R.string.matrix_no_inverse));
        // A cell that is not a number is named.
        scenario.onActivity(activity -> fill(activity, "1", "2", "x", "4"));
        waitForResults(text(R.string.matrix_cell_error, 2, 1,
                text(R.string.calculator_variable_error, "x")));
        scenario.onActivity(activity -> {
            assertTrue(cells(activity).get(2).isActivated());
            MaterialToolbar toolbar = activity.findViewById(R.id.matrix_toolbar);
            toolbar.getMenu().performIdentifierAction(R.id.action_clear_matrix, 0);
        });
        waitForResults(text(R.string.matrix_square_hint));
    }

    @Test
    public void systemsHaveOneManyOrNoSolutions() {
        scenario.onActivity(activity -> {
            ((MaterialButtonToggleGroup) activity.findViewById(R.id.matrix_mode_toggle))
                    .check(R.id.matrix_mode_system);
            activity.findViewById(R.id.matrix_rows_less).performClick();
            activity.findViewById(R.id.matrix_columns_less).performClick();
            fill(activity, "2", "3", "5", "1", "-1", "1");
        });
        waitForResults("x = 8/5 \u2248 1.6", "y = 3/5 \u2248 0.6");
        scenario.onActivity(activity -> fill(activity, "1", "2", "3", "2", "4", "6"));
        waitForResults(text(R.string.matrix_many_solutions), "x = 3-2y",
                text(R.string.matrix_free_unknown, "y"));
        scenario.onActivity(activity -> fill(activity, "1", "2", "3", "2", "4", "7"));
        waitForResults(text(R.string.matrix_no_solution));
        // The right-hand side stays when an unknown is added.
        scenario.onActivity(activity -> {
            activity.findViewById(R.id.matrix_columns_more).performClick();
            assertEquals(8, cells(activity).size());
            assertEquals("7", cells(activity).get(7).getText().toString());
        });
    }

    // ---------------------------------------------------------------------------------------

    private static String text(int id, Object... arguments) {
        return InstrumentationRegistry.getInstrumentation().getTargetContext()
                .getString(id, arguments);
    }

    private static List<MathEditText> cells(MatrixActivity activity) {
        List<MathEditText> cells = new ArrayList<>();
        ViewGroup grid = activity.findViewById(R.id.matrix_grid);
        for (int i = 0; i < grid.getChildCount(); ++i) {
            if (grid.getChildAt(i) instanceof MathEditText) cells.add((MathEditText) grid.getChildAt(i));
        }
        return cells;
    }

    private static void fill(MatrixActivity activity, String... texts) {
        List<MathEditText> cells = cells(activity);
        assertEquals(texts.length, cells.size());
        for (int i = 0; i < texts.length; ++i) cells.get(i).setText(texts[i]);
    }

    private static void type(MatrixActivity activity, String... tokens) {
        View keypad = activity.findViewById(R.id.matrix_keypad);
        for (String token : tokens) keypad.findViewWithTag(token).performClick();
    }

    private static void next(MatrixActivity activity) {
        activity.findViewById(R.id.matrix_key_next).performClick();
    }

    /** Waits for the results, which follow the typing with a short delay. */
    private void waitForResults(String... expected) {
        List<String> shown = new ArrayList<>();
        for (int i = 0; i < 100; ++i) {
            scenario.onActivity(activity -> {
                shown.clear();
                collect(activity.findViewById(R.id.matrix_results), shown);
            });
            if (shown.equals(Arrays.asList(expected))) return;
            android.os.SystemClock.sleep(50);
        }
        assertEquals(Arrays.asList(expected), shown);
    }

    private static void collect(View view, List<String> texts) {
        if (view instanceof TextView) texts.add(((TextView) view).getText().toString());
        else if (view instanceof FormulaView) texts.add(view.getContentDescription().toString());
        else if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); ++i) collect(group.getChildAt(i), texts);
        }
    }
}
