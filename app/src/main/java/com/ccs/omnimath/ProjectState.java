package com.ccs.omnimath;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Everything a project file contains. Reading validates all of it first, so a damaged file
 * never leaves the workspace half replaced.
 */
final class ProjectState {

    static final int MAX_FUNCTIONS = 12;
    static final String MODE_GRAPH = "graph";
    static final String MODE_TABLE = "table";
    static final String MODE_3D = "3d";

    private static final int SCHEMA = 1;
    private static final int MAX_EXPRESSION_CHARS = 4096;

    static final class Function {
        final String expression;
        final boolean visible;
        /** Null if the file does not say; the workspace then picks one. */
        @Nullable final Integer color;

        Function(@NonNull String expression, boolean visible, @Nullable Integer color) {
            this.expression = expression;
            this.visible = visible;
            this.color = color;
        }
    }

    List<Function> functions = new ArrayList<>();
    double[] parameters = new double[ParameterPanel.COUNT];
    ParameterPanel.Animation[] animations = new ParameterPanel.Animation[ParameterPanel.COUNT];
    double[] viewport = {-10, 10, -10, 10};
    /** One unit is as long on both axes. Otherwise the viewport says how they are scaled. */
    boolean equalAxes = true;
    /** The x axis is divided into parts of π. */
    boolean angleTicks;
    /** Points entered as a table: x and y in turn. */
    double[] data = new double[0];
    /** Null if the file predates 3D scenes. */
    @Nullable double[] surface;
    boolean degrees;
    boolean analysis = true;
    boolean trace;
    String mode = MODE_GRAPH;
    double tableFrom = -10;
    double tableTo = 10;
    double tableStep = 0.5;
    String customX = "";

    @NonNull
    static JSONArray functionsToJson(@NonNull List<Function> functions) {
        try {
            JSONArray array = new JSONArray();
            for (Function function : functions) {
                array.put(new JSONObject()
                        .put("expression", function.expression)
                        .put("visible", function.visible)
                        .put("color", function.color));
            }
            return array;
        } catch (JSONException error) {
            throw new IllegalStateException(error);
        }
    }

    @NonNull
    static List<Function> functionsFromJson(@NonNull JSONArray array) throws JSONException {
        if (array.length() > MAX_FUNCTIONS) {
            throw new UserException(R.string.error_max_functions, MAX_FUNCTIONS);
        }
        List<Function> functions = new ArrayList<>(array.length());
        for (int i = 0; i < array.length(); ++i) {
            JSONObject function = array.getJSONObject(i);
            String expression = function.getString("expression");
            if (expression.length() > MAX_EXPRESSION_CHARS) {
                throw new UserException(R.string.engine_error_long);
            }
            functions.add(new Function(expression, function.optBoolean("visible", true),
                    function.has("color") ? function.getInt("color") : null));
        }
        return functions;
    }

    @NonNull
    JSONObject toJson() {
        try {
            JSONArray animationArray = new JSONArray();
            for (ParameterPanel.Animation animation : animations) {
                animationArray.put(new JSONObject()
                        .put("min", animation.min)
                        .put("max", animation.max)
                        .put("step", animation.step)
                        .put("speed", animation.speed)
                        .put("loop", animation.loop));
            }
            JSONObject project = new JSONObject()
                    .put("schema", SCHEMA)
                    .put("functions", functionsToJson(functions))
                    .put("parameters", new JSONArray(parameters))
                    .put("animations", animationArray)
                    .put("viewport", new JSONArray(viewport))
                    .put("degrees", degrees)
                    .put("analysis", analysis)
                    .put("trace", trace)
                    .put("mode", mode)
                    .put("tableFrom", tableFrom)
                    .put("tableTo", tableTo)
                    .put("tableStep", tableStep)
                    .put("customX", customX);
            if (surface != null) project.put("surface", new JSONArray(surface));
            if (!equalAxes) project.put("equalAxes", false);
            if (angleTicks) project.put("angleTicks", true);
            if (data.length > 0) project.put("data", new JSONArray(data));
            return project;
        } catch (JSONException error) {
            throw new IllegalStateException(error);
        }
    }

    /** @throws UserException if the project is damaged or was not made by this app */
    @NonNull
    static ProjectState fromJson(@NonNull JSONObject project) {
        try {
            if (project.getInt("schema") != SCHEMA) {
                throw new UserException(R.string.error_project_format);
            }
            ProjectState state = new ProjectState();
            state.functions = functionsFromJson(project.getJSONArray("functions"));
            state.parameters = finiteArray(
                    project.getJSONArray("parameters"), ParameterPanel.COUNT);
            state.viewport = finiteArray(project.getJSONArray("viewport"), 4);
            require(state.viewport[0] < state.viewport[1]
                    && state.viewport[2] < state.viewport[3]);
            JSONArray animations = project.optJSONArray("animations");
            for (int i = 0; i < ParameterPanel.COUNT; ++i) {
                ParameterPanel.Animation animation = new ParameterPanel.Animation();
                if (animations != null) {
                    JSONObject saved = animations.getJSONObject(i);
                    animation = new ParameterPanel.Animation(
                            saved.getDouble("min"), saved.getDouble("max"),
                            saved.getDouble("step"), saved.getDouble("speed"),
                            saved.optBoolean("loop", true));
                }
                require(state.parameters[i] >= animation.min
                        && state.parameters[i] <= animation.max);
                state.animations[i] = animation;
            }
            if (project.has("surface")) {
                state.surface = finiteArray(project.getJSONArray("surface"), 9);
                SurfaceGraphView.validateSceneState(state.surface);
            }
            state.equalAxes = project.optBoolean("equalAxes", true);
            state.angleTicks = project.optBoolean("angleTicks", false);
            if (project.has("data")) {
                JSONArray data = project.getJSONArray("data");
                require(data.length() % 2 == 0 && data.length() <= 2 * DataTable.MAX_POINTS);
                state.data = finiteArray(data, data.length());
            }
            state.degrees = project.optBoolean("degrees", false);
            state.analysis = project.optBoolean("analysis", true);
            state.trace = project.optBoolean("trace", false);
            state.mode = project.optString("mode", MODE_GRAPH);
            state.tableFrom = project.optDouble("tableFrom", -10);
            state.tableTo = project.optDouble("tableTo", 10);
            state.tableStep = project.optDouble("tableStep", 0.5);
            state.customX = project.optString("customX", "");
            ValueTable.xValues(state.tableFrom, state.tableTo, state.tableStep, state.customX);
            return state;
        } catch (JSONException error) {
            throw new UserException(R.string.error_project_format);
        }
    }

    private static double[] finiteArray(JSONArray array, int count) throws JSONException {
        require(array.length() == count);
        double[] values = new double[count];
        for (int i = 0; i < count; ++i) values[i] = array.getDouble(i);
        require(Arrays.stream(values).allMatch(Double::isFinite));
        return values;
    }

    private static void require(boolean valid) {
        if (!valid) throw new UserException(R.string.error_project_format);
    }
}
