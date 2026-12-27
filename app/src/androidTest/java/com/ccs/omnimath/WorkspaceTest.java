package com.ccs.omnimath;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.action.ViewActions.replaceText;
import static androidx.test.espresso.action.ViewActions.scrollTo;
import static androidx.test.espresso.matcher.RootMatchers.isDialog;
import static androidx.test.espresso.matcher.ViewMatchers.withHint;
import static androidx.test.espresso.matcher.ViewMatchers.withText;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.net.Uri;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;

import androidx.core.content.FileProvider;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.textfield.TextInputLayout;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** What the activity does with functions, projects and undo. */
@RunWith(AndroidJUnit4.class)
public class WorkspaceTest {

    private ActivityScenario<MainActivity> scenario;

    @Before
    public void openEmptyWorkspace() {
        scenario = ActivityScenario.launch(MainActivity.class);
        scenario.onActivity(activity -> {
            ProjectState project = new ProjectState();
            Arrays.setAll(project.animations, i -> new ParameterPanel.Animation());
            project.functions.add(new ProjectState.Function("x", true, null));
            activity.openProject(project, null);
        });
    }

    @After
    public void close() {
        scenario.close();
    }

    @Test
    public void recreationKeepsEveryFunction() {
        List<String> functions = Arrays.asList("sin(x)", "x^2", "nosuch(x)", "");
        open(functions);
        scenario.recreate();
        scenario.onActivity(activity -> {
            assertEquals(functions, functionsOf(activity));
            // The text fields too, not only what would be saved.
            for (int i = 0; i < functions.size(); ++i) {
                EditText input = row(activity, i).findViewById(R.id.function_input);
                assertEquals(functions.get(i), input.getText().toString());
            }
        });
        scenario.recreate();
        scenario.onActivity(activity -> assertEquals(functions, functionsOf(activity)));
    }

    @Test
    public void errorsAppearUnderTheirOwnFunction() {
        open(Arrays.asList("sin(x)", "nosuch(x)", "x^2", "1+"));
        waitFor(activity -> errorOf(activity, 1) != null && errorOf(activity, 3) != null);
        scenario.onActivity(activity -> {
            assertNull(errorOf(activity, 0));
            assertNull(errorOf(activity, 2));
            assertTrue(errorOf(activity, 1), errorOf(activity, 1).contains("nosuch"));
            input(activity, 1).setText("cos(x)");
        });
        waitFor(activity -> errorOf(activity, 1) == null);
        scenario.onActivity(activity -> assertNotNull(errorOf(activity, 3)));
    }

    @Test
    public void editsAreTakenBackAndRepeated() {
        open(Arrays.asList("x", "x^2"));
        scenario.onActivity(activity -> {
            input(activity, 0).setText("2x");
            row(activity, 1).findViewById(R.id.remove_function_button).performClick();
            assertEquals(Arrays.asList("2x"), functionsOf(activity));
            menu(activity, R.id.action_undo);
            assertEquals(Arrays.asList("2x", "x^2"), functionsOf(activity));
            menu(activity, R.id.action_undo);
            assertEquals(Arrays.asList("x", "x^2"), functionsOf(activity));
            menu(activity, R.id.action_redo);
            menu(activity, R.id.action_redo);
            assertEquals(Arrays.asList("2x"), functionsOf(activity));
        });
        // The history outlives a rotation.
        scenario.recreate();
        scenario.onActivity(activity -> {
            menu(activity, R.id.action_undo);
            assertEquals(Arrays.asList("2x", "x^2"), functionsOf(activity));
        });
    }

    @Test
    public void openingAProjectCanBeTakenBack() {
        open(Arrays.asList("x", "x^3"));
        open(Arrays.asList("cos(x)"));
        scenario.onActivity(activity -> {
            assertEquals(Arrays.asList("cos(x)"), functionsOf(activity));
            menu(activity, R.id.action_undo);
            assertEquals(Arrays.asList("x", "x^3"), functionsOf(activity));
        });
    }

    @Test
    public void slidersAppearForParametersOnly() {
        open(Arrays.asList("ax^2+sin(x)+k"));
        scenario.onActivity(activity -> {
            assertEquals(View.VISIBLE, activity.findViewById(R.id.parameter_card).getVisibility());
            ViewGroup sliders = activity.findViewById(R.id.parameter_container);
            assertEquals(2, sliders.getChildCount());
            row(activity, 0).findViewById(R.id.visibility_function_button).performClick();
            assertEquals(View.GONE, activity.findViewById(R.id.parameter_card).getVisibility());
        });
    }

    @Test
    public void calculatorHidesRoundOff() {
        scenario.onActivity(activity -> {
            ((MaterialButtonToggleGroup) activity.findViewById(R.id.angle_mode_toggle))
                    .check(R.id.btn_deg);
            assertEquals("0", calculate(activity, "sin(180)"));
            assertEquals("0.5", calculate(activity, "cos(60)"));
            assertEquals("tan(90)", calculate(activity, "tan(90)"));
            TextInputLayout layout = activity.findViewById(R.id.calculator_input_layout);
            assertEquals(activity.getString(R.string.calculator_undefined_error),
                    String.valueOf(layout.getError()));
            assertEquals("-2", calculate(activity, "(-8)^(1/3)"));
            assertEquals("3", calculate(activity, "|-3|"));
        });
    }

    @Test
    public void surfacesDoNotJumpAfterZooming() {
        scenario.onActivity(activity -> {
            SurfaceGraphView view = activity.findViewById(R.id.surface_graph_view);
            double[] before = view.getSceneState();
            touch(view, MotionEvent.ACTION_DOWN, 0, 100, 100);
            touch(view, MotionEvent.ACTION_POINTER_DOWN | 1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT,
                    0, 100, 100, 600, 700);
            // The finger that came first leaves first.
            touch(view, MotionEvent.ACTION_POINTER_UP, 0, 100, 100, 600, 700);
            touch(view, MotionEvent.ACTION_MOVE, 1, 601, 700);
            touch(view, MotionEvent.ACTION_UP, 1, 601, 700);
            assertArrayEquals(before, view.getSceneState(), 0.02);
        });
    }

    /** Sends an event with the given positions of the fingers, x and y in turn. */
    private static void touch(View view, int action, int firstFinger, float... positions) {
        int count = positions.length / 2;
        MotionEvent.PointerProperties[] fingers = new MotionEvent.PointerProperties[count];
        MotionEvent.PointerCoords[] coordinates = new MotionEvent.PointerCoords[count];
        for (int i = 0; i < count; ++i) {
            fingers[i] = new MotionEvent.PointerProperties();
            fingers[i].id = firstFinger + i;
            coordinates[i] = new MotionEvent.PointerCoords();
            coordinates[i].x = positions[2 * i];
            coordinates[i].y = positions[2 * i + 1];
        }
        long now = SystemClock.uptimeMillis();
        MotionEvent event = MotionEvent.obtain(now, now, action, count, fingers, coordinates,
                0, 0, 1, 1, 0, 0, 0, 0);
        view.onTouchEvent(event);
        event.recycle();
    }

    @Test
    public void messagesAreNotHiddenByTheCalculator() {
        scenario.onActivity(activity -> activity.showMessage(R.string.project_saved));
        waitFor(activity -> {
            View text = activity.findViewById(com.google.android.material.R.id.snackbar_text);
            if (text == null || text.getHeight() == 0) return false;
            Rect message = new Rect();
            Rect calculator = new Rect();
            text.getGlobalVisibleRect(message);
            activity.findViewById(R.id.calculator_sheet).getGlobalVisibleRect(calculator);
            return message.bottom <= calculator.top;
        });
    }

    @Test
    public void rowsUseEachOther() {
        // Without a definition g(x) would be a product, but only a function can have a prime.
        open(Arrays.asList("f(x)=x^2", "y=f(x-1)+k", "y=f'(x)", "y=g'(x)", "k=3"));
        waitFor(activity -> errorOf(activity, 3) != null);
        scenario.onActivity(activity -> {
            for (int i : new int[]{0, 1, 2, 4}) assertNull(errorOf(activity, i));
            // k has a value already.
            assertEquals(View.GONE, activity.findViewById(R.id.parameter_card).getVisibility());
            assertEquals("7", calculate(activity, "f(2)+k"));
            assertEquals("6", calculate(activity, "f'(3)"));
            input(activity, 0).setText("f(x)=f(x)+1");
        });
        waitFor(activity -> errorOf(activity, 0) != null);
        scenario.onActivity(activity -> {
            assertNotNull(errorOf(activity, 1));
            input(activity, 0).setText("f(x)=x^3");
        });
        waitFor(activity -> errorOf(activity, 1) == null);
        scenario.onActivity(activity -> assertEquals("30", calculate(activity, "f(3)+k")));
    }

    @Test
    public void derivativeGetsItsOwnRow() {
        open(Arrays.asList("x^2"));
        scenario.onActivity(activity -> {
            menu(activity, R.id.action_derivative);
            assertEquals(Arrays.asList("f(x)=x^2", "y=f'(x)"), functionsOf(activity));
            menu(activity, R.id.action_undo);
            assertEquals(Arrays.asList("x^2"), functionsOf(activity));
        });
    }

    @Test
    public void resultsAreExactAndGoOn() {
        scenario.onActivity(activity -> {
            assertEquals("0.707106781187", calculate(activity, "sin(pi/4)"));
            FormulaView last = activity.findViewById(R.id.calculator_last);
            assertEquals("sin(pi/4) = sqrt(2)/2", last.getContentDescription());
            // An operator goes on with the result and not with its rounded digits.
            press(activity, R.id.key_power, R.id.key_2, R.id.key_equals);
            assertEquals("0.5", textOf(activity, R.id.calculator_input));
            assertEquals("ans^2 = 1/2", last.getContentDescription());
            // Pressing = again changes nothing, and a digit begins anew.
            press(activity, R.id.key_equals);
            assertEquals("ans^2 = 1/2", last.getContentDescription());
            press(activity, R.id.key_7);
            assertEquals("7", textOf(activity, R.id.calculator_input));
            press(activity, R.id.key_1, R.id.key_backspace, R.id.key_add, R.id.key_answer,
                    R.id.key_equals);
            assertEquals("7.5", textOf(activity, R.id.calculator_input));
            press(activity, R.id.key_clear);
            press(activity, R.id.key_5, R.id.key_factorial, R.id.key_equals);
            assertEquals("120", textOf(activity, R.id.calculator_input));
            assertEquals("385", calculate(activity, "sum(n,1,10,n^2)"));
            assertEquals("10", calculate(activity, "nCr(5,2"));
        });
        // A result is still one after a rotation, and the history is still there.
        scenario.recreate();
        scenario.onActivity(activity -> {
            assertEquals("10", textOf(activity, R.id.calculator_input));
            FormulaView last = activity.findViewById(R.id.calculator_last);
            assertEquals("nCr(5,2) = 10", last.getContentDescription());
            press(activity, R.id.key_multiply, R.id.key_2, R.id.key_equals);
            assertEquals("20", textOf(activity, R.id.calculator_input));
        });
    }

    /** The result moves next to its expression when the field is needed for the next one. */
    @Test
    public void theLastResultStaysVisible() {
        scenario.onActivity(activity -> {
            calculate(activity, "2+3");
            FormulaView last = activity.findViewById(R.id.calculator_last);
            int withoutResult = widthOf(last);
            press(activity, R.id.key_7);
            assertEquals("7", textOf(activity, R.id.calculator_input));
            assertTrue(widthOf(last) > withoutResult);
        });
    }

    /** 2/f(3) is not 2/f times 3, also when the functions are known only after the history. */
    @Test
    public void theLastCalculationKnowsTheFunctions() {
        ProjectState project = new ProjectState();
        Arrays.setAll(project.animations, i -> new ParameterPanel.Animation());
        project.functions.add(new ProjectState.Function("f(x)=x+1", true, null));
        int[] width = new int[1];
        scenario.onActivity(activity -> {
            activity.openProject(project, null);
            assertEquals("0.5", calculate(activity, "2/f(3)"));
            width[0] = widthOf(activity.findViewById(R.id.calculator_last));
        });
        scenario.recreate();
        scenario.onActivity(activity ->
                assertEquals(width[0], widthOf(activity.findViewById(R.id.calculator_last))));
    }

    private static int widthOf(View view) {
        view.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        return view.getMeasuredWidth();
    }

    @Test
    public void theCalculatorKnowsTheSliders() {
        ProjectState project = new ProjectState();
        Arrays.setAll(project.animations, i -> new ParameterPanel.Animation());
        project.functions.add(new ProjectState.Function("y=ax", true, null));
        project.parameters[0] = 2.5;
        scenario.onActivity(activity -> {
            activity.openProject(project, null);
            assertEquals("5", calculate(activity, "2a"));
            assertEquals("2b", calculate(activity, "2b"));
            TextInputLayout layout = activity.findViewById(R.id.calculator_input_layout);
            assertEquals(activity.getString(R.string.calculator_variable_error, "b"),
                    String.valueOf(layout.getError()));
        });
    }

    /** Everything that is new in project files survives saving and undo. */
    @Test
    public void dataAndAxesBelongToTheProject() {
        ProjectState project = new ProjectState();
        Arrays.setAll(project.animations, i -> new ParameterPanel.Animation());
        project.functions.add(new ProjectState.Function("y=2x+1", true, null));
        project.data = new double[]{1, 3, 2, 5};
        project.viewport = new double[]{0, 10, 0, 1000};
        project.equalAxes = false;
        project.angleTicks = true;
        scenario.onActivity(activity -> activity.openProject(project, null));
        scenario.recreate();
        scenario.onActivity(activity -> {
            ProjectState captured = activity.captureProject();
            assertArrayEquals(project.data, captured.data, 0);
            assertTrue(captured.angleTicks);
            assertFalse(captured.equalAxes);
            assertEquals(1000, captured.viewport[3] - captured.viewport[2], 1);
            menu(activity, R.id.action_reset_viewport);
            assertTrue(activity.captureProject().equalAxes);
            menu(activity, R.id.action_angle_ticks);
            assertFalse(activity.captureProject().angleTicks);
            menu(activity, R.id.action_undo);
            assertEquals(0, activity.captureProject().data.length);
        });
    }

    /** The image in table mode shows the graph, even if that has not been on screen yet. */
    @Test
    public void tablesAreExportedAsGraphs() {
        scenario.onActivity(activity -> {
            ProjectState project = activity.captureProject();
            project.mode = ProjectState.MODE_TABLE;
            activity.openProject(project, null);
        });
        scenario.recreate();
        waitFor(activity -> {
            GraphView graph = activity.findViewById(R.id.graph_view);
            Bitmap image = graph.createExportBitmap(256, 1, false, false, false, false);
            // The line y = x crosses the middle of the image.
            int background = image.getPixel(20, 128);
            boolean crossed = false;
            for (int x = 118; x < 138; ++x) crossed |= image.getPixel(x, 128) != background;
            return crossed;
        });
    }

    @Test
    public void pointsAndTheirCurveAreAddedTogether() {
        scenario.onActivity(activity -> menu(activity, R.id.action_data));
        onView(withHint(R.string.data_points)).inRoot(isDialog())
                .perform(replaceText("0 1\n1 3\n2 5"));
        SystemClock.sleep(400);
        onView(withText(R.string.data_linear)).inRoot(isDialog()).perform(scrollTo(), click());
        onView(withText(R.string.apply)).inRoot(isDialog()).perform(click());
        scenario.onActivity(activity -> {
            assertEquals(Arrays.asList("x", "y=2x+1"), functionsOf(activity));
            assertArrayEquals(new double[]{0, 1, 1, 3, 2, 5}, activity.captureProject().data, 0);
            menu(activity, R.id.action_undo);
            assertEquals(Arrays.asList("x"), functionsOf(activity));
            assertEquals(0, activity.captureProject().data.length);
        });
    }

    @Test
    public void helpExamplesArePlottedOrCalculated() {
        scenario.onActivity(activity -> menu(activity, R.id.action_help));
        onView(withText(R.string.help_derivative)).inRoot(isDialog())
                .perform(scrollTo(), click());
        waitFor(activity -> functionsOf(activity).size() == 3);
        scenario.onActivity(activity -> {
            assertEquals(Arrays.asList("x", "f(x)=x^3-3x", "y=f'(x)"), functionsOf(activity));
            menu(activity, R.id.action_help);
        });
        onView(withText(R.string.help_sum)).inRoot(isDialog()).perform(scrollTo(), click());
        waitFor(activity -> "385".equals(textOf(activity, R.id.calculator_input)));
    }

    /** No example in the help may be wrong. */
    @Test
    public void helpExamplesAreValid() {
        for (HelpController.Section section : HelpController.SECTIONS) {
            for (HelpController.Example example : section.examples) {
                ProjectDefinitions definitions = new ProjectDefinitions(
                        Arrays.asList(example.expressions)).withAnswer("2");
                for (String expression : example.expressions) {
                    if (section.plots) definitions.expression(expression).compile().close();
                    else Calculation.of(definitions.expression(expression), new double[26], 0, false);
                }
            }
        }
    }

    @Test
    public void projectFilesFromOtherAppsAreOpened() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        File directory = new File(context.getCacheDir(), "share/test");
        assertTrue(directory.isDirectory() || directory.mkdirs());
        File file = new File(directory, "project.json");
        ProjectState project = new ProjectState();
        Arrays.setAll(project.animations, i -> new ParameterPanel.Animation());
        project.functions.add(new ProjectState.Function("y=cos(x)", true, null));
        try (FileOutputStream output = new FileOutputStream(file)) {
            output.write(project.toJson().toString().getBytes(StandardCharsets.UTF_8));
        }
        Uri uri = FileProvider.getUriForFile(context, context.getPackageName() + ".files", file);
        try {
            context.startActivity(new Intent(Intent.ACTION_VIEW)
                    .setClass(context, OpenProjectActivity.class)
                    .setDataAndType(uri, "application/json")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_GRANT_READ_URI_PERMISSION));
            // The same activity gets it, since a second one would save itself over the first.
            waitFor(activity -> functionsOf(activity).equals(Arrays.asList("y=cos(x)")));
            scenario.onActivity(activity -> {
                menu(activity, R.id.action_undo);
                assertEquals(Arrays.asList("x"), functionsOf(activity));
            });
        } finally {
            assertTrue(file.delete() && directory.delete());
        }
    }

    // ---------------------------------------------------------------------------------------

    private interface Condition {
        boolean isMet(MainActivity activity);
    }

    private void waitFor(Condition condition) {
        boolean[] met = new boolean[1];
        long deadline = SystemClock.uptimeMillis() + 30_000;
        while (!met[0] && SystemClock.uptimeMillis() < deadline) {
            scenario.onActivity(activity -> met[0] = condition.isMet(activity));
            if (!met[0]) SystemClock.sleep(50);
        }
        assertTrue("Timed out", met[0]);
    }

    private void open(List<String> functions) {
        scenario.onActivity(activity -> {
            ProjectState project = activity.captureProject();
            project.functions.clear();
            for (String function : functions) {
                project.functions.add(new ProjectState.Function(function, true, null));
            }
            activity.openProject(project, "test");
        });
    }

    private static List<String> functionsOf(MainActivity activity) {
        List<String> functions = new ArrayList<>();
        for (ProjectState.Function function : activity.captureProject().functions) {
            functions.add(function.expression);
        }
        return functions;
    }

    private static View row(MainActivity activity, int index) {
        return ((ViewGroup) activity.findViewById(R.id.function_list_container))
                .getChildAt(index);
    }

    private static EditText input(MainActivity activity, int index) {
        return row(activity, index).findViewById(R.id.function_input);
    }

    private static String errorOf(MainActivity activity, int index) {
        TextInputLayout layout = row(activity, index).findViewById(R.id.function_input_layout);
        return layout.getError() == null ? null : layout.getError().toString();
    }

    private static void menu(MainActivity activity, int item) {
        com.google.android.material.appbar.MaterialToolbar toolbar =
                activity.findViewById(R.id.top_app_bar);
        assertTrue(toolbar.getMenu().findItem(item).isEnabled());
        assertTrue(toolbar.getMenu().performIdentifierAction(item, 0));
    }

    private static void press(MainActivity activity, int... keys) {
        for (int key : keys) activity.findViewById(key).performClick();
    }

    private static String textOf(MainActivity activity, int field) {
        return ((EditText) activity.findViewById(field)).getText().toString();
    }

    private static String calculate(MainActivity activity, String expression) {
        EditText input = activity.findViewById(R.id.calculator_input);
        input.setText(expression);
        input.onEditorAction(EditorInfo.IME_ACTION_DONE);
        return input.getText().toString();
    }
}
