package com.ccs.omnimath;

import android.view.View;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.textfield.TextInputEditText;

/** The dialog with the ranges and the camera presets of the 3D view. */
final class SurfaceSettings {

    private static final String[] AXES = {"X", "Y", "Z"};
    private static final int[] PRESETS = {
            R.string.camera_perspective, R.string.camera_top, R.string.camera_front,
            R.string.camera_side};

    private SurfaceSettings() {}

    /** {@code onApplied} runs after new ranges are in effect. */
    static void show(
            @NonNull AppCompatActivity activity, @NonNull SurfaceGraphView view,
            @NonNull Runnable onApplied) {
        double[] scene = view.getSceneState();
        LinearLayout form = Forms.create(activity);
        TextInputEditText[] bounds = new TextInputEditText[6];
        for (int i = 0; i < bounds.length; ++i) {
            bounds[i] = Forms.numberField(form, activity.getString(
                    i % 2 == 0 ? R.string.axis_min : R.string.axis_max, AXES[i / 2]), scene[i]);
        }

        // Four buttons next to each other are too narrow for their names on a phone.
        MaterialButtonToggleGroup[] rows = new MaterialButtonToggleGroup[2];
        for (int i = 0; i < rows.length; ++i) {
            rows[i] = new MaterialButtonToggleGroup(activity);
            rows[i].setSingleSelection(true);
            form.addView(rows[i]);
        }
        for (int i = 0; i < PRESETS.length; ++i) {
            int preset = i;
            MaterialButton button = new MaterialButton(activity, null,
                    com.google.android.material.R.attr.materialButtonOutlinedStyle);
            button.setId(View.generateViewId());
            button.setText(PRESETS[i]);
            button.setOnClickListener(clicked -> {
                rows[1 - preset / 2].clearChecked();
                view.setCameraPreset(preset);
            });
            rows[preset / 2].addView(
                    button, new LinearLayout.LayoutParams(0, Forms.dp(activity, 56), 1));
        }

        Forms.show(activity, R.string.surface_settings, form, R.string.apply, bounds[0],
                dialog -> {
                    // The camera may have moved while the dialog was open.
                    double[] next = view.getSceneState();
                    for (int i = 0; i < bounds.length; ++i) next[i] = Forms.number(bounds[i]);
                    view.setSceneState(next);
                    onApplied.run();
                    return true;
                });
    }
}
