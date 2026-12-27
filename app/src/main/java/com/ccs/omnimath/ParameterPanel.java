package com.ccs.omnimath;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.slider.Slider;
import com.google.android.material.textfield.TextInputEditText;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.Arrays;

/** Sliders for the letters {@code a…z} used in expressions, and their animation. */
final class ParameterPanel {

    static final int COUNT = 26;
    private static final long FRAME_MS = 80L;

    interface Listener {
        void onParametersChanged();
    }

    /** Range, resolution and speed of one slider. */
    static final class Animation {
        private static final MathContext PRECISION = new MathContext(12);

        final double min;
        final double max;
        final double step;
        /** Units per second. */
        final double speed;
        final boolean loop;

        Animation() {
            this(-10, 10, 0.1, 1, true);
        }

        /** @throws UserException if a slider cannot work with these settings */
        Animation(double min, double max, double step, double speed, boolean loop) {
            // Sliders work in single precision, in which the ends must still differ.
            boolean valid = Math.abs(min) <= 1e6 && Math.abs(max) <= 1e6
                    && (float) min < (float) max && step > 0 && step <= max - min
                    && speed > 0 && speed <= 1e6;
            if (!valid) throw new UserException(R.string.error_animation);
            this.min = min;
            this.max = max;
            this.step = step;
            this.speed = speed;
            this.loop = loop;
        }

        /** The nearest value the slider can stop at: 1.3 rather than 1.3000000000000007. */
        double snap(double value) {
            double stop = min + Math.round((value - min) / step) * step;
            return clamp(new BigDecimal(stop).round(PRECISION).doubleValue());
        }

        double clamp(double value) {
            return Math.max(min, Math.min(max, value));
        }

        /** Where a value that has moved past the end continues. */
        double wrap(double value) {
            return min + (value - min) % (max - min);
        }
    }

    private final AppCompatActivity activity;
    private final Listener listener;
    private final View card;
    private final LinearLayout container;
    private final double[] values = new double[COUNT];
    private final Animation[] animations = new Animation[COUNT];
    private final boolean[] running = new boolean[COUNT];
    /** Unrounded values of running animations. */
    private final double[] positions = new double[COUNT];
    private final Slider[] sliders = new Slider[COUNT];
    private final MaterialButton[] playButtons = new MaterialButton[COUNT];
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable frame = this::advanceAnimations;
    private int shownMask;
    private long lastFrameTime;

    ParameterPanel(@NonNull AppCompatActivity activity, @NonNull Listener listener) {
        this.activity = activity;
        this.listener = listener;
        card = activity.findViewById(R.id.parameter_card);
        container = activity.findViewById(R.id.parameter_container);
        Arrays.fill(values, 1.0);
        for (int i = 0; i < COUNT; ++i) animations[i] = new Animation();
    }

    @NonNull
    double[] values() {
        return values.clone();
    }

    void saveTo(@NonNull ProjectState project) {
        project.parameters = values.clone();
        project.animations = animations.clone();
    }

    /** Takes over the values and stops all animations. */
    void restoreFrom(@NonNull ProjectState project) {
        Arrays.fill(running, false);
        handler.removeCallbacks(frame);
        System.arraycopy(project.parameters, 0, values, 0, COUNT);
        System.arraycopy(project.animations, 0, animations, 0, COUNT);
        int mask = shownMask;
        shownMask = 0;
        show(mask);
    }

    /** Shows sliders for the letters in the mask; bit 0 is {@code a}. */
    void show(int mask) {
        if (mask == shownMask) return;
        shownMask = mask;
        Arrays.fill(sliders, null);
        Arrays.fill(playButtons, null);
        container.removeAllViews();
        card.setVisibility(mask == 0 ? View.GONE : View.VISIBLE);
        for (int i = 0; i < COUNT; ++i) {
            if (isShown(i)) addRow(i);
        }
        resume();
    }

    int shownMask() {
        return shownMask;
    }

    private boolean isShown(int index) {
        return (shownMask & (1 << index)) != 0;
    }

    private static String nameOf(int index) {
        return String.valueOf((char) ('a' + index));
    }

    private void addRow(int index) {
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int height = Forms.dp(activity, 48);

        TextView name = new TextView(activity);
        name.setText(nameOf(index));
        name.setTextAppearance(
                com.google.android.material.R.style.TextAppearance_Material3_TitleMedium);
        name.setGravity(Gravity.CENTER);
        name.setOnClickListener(view -> showSettings(index));
        row.addView(name, new LinearLayout.LayoutParams(Forms.dp(activity, 32), height));

        Slider slider = new Slider(activity);
        slider.setValueFrom((float) animations[index].min);
        slider.setValueTo((float) animations[index].max);
        slider.setValue((float) animations[index].clamp(values[index]));
        slider.setContentDescription(nameOf(index));
        sliders[index] = slider;
        row.addView(slider, new LinearLayout.LayoutParams(0, height, 1f));

        TextView value = new TextView(activity);
        value.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        value.setText(ExpressionText.formatNumber(values[index], 4));
        row.addView(value, new LinearLayout.LayoutParams(Forms.dp(activity, 52), height));

        slider.addOnChangeListener((control, newValue, fromUser) -> {
            if (fromUser) {
                values[index] = animations[index].snap(newValue);
                setRunning(index, false);
            }
            value.setText(ExpressionText.formatNumber(values[index], 4));
            if (fromUser) listener.onParametersChanged();
        });

        MaterialButton play = new MaterialButton(
                activity, null, androidx.appcompat.R.attr.borderlessButtonStyle);
        playButtons[index] = play;
        setRunning(index, running[index]);
        play.setOnClickListener(view -> {
            positions[index] = values[index];
            setRunning(index, !running[index]);
            resume();
        });
        play.setOnLongClickListener(view -> {
            showSettings(index);
            return true;
        });
        row.addView(play, new LinearLayout.LayoutParams(height, height));
        container.addView(row);
    }

    private void setRunning(int index, boolean run) {
        running[index] = run;
        MaterialButton button = playButtons[index];
        if (button == null) return;
        button.setText(run ? "Ⅱ" : "▶");
        button.setContentDescription(activity.getString(
                run ? R.string.animation_pause : R.string.animation_play, nameOf(index)));
    }

    void pause() {
        handler.removeCallbacks(frame);
    }

    void resume() {
        lastFrameTime = SystemClock.uptimeMillis();
        handler.removeCallbacks(frame);
        handler.post(frame);
    }

    private void advanceAnimations() {
        long now = SystemClock.uptimeMillis();
        double elapsed = Math.min(0.25, (now - lastFrameTime) / 1000.0);
        lastFrameTime = now;
        boolean changed = false;
        for (int i = 0; i < COUNT; ++i) {
            if (!running[i] || !isShown(i)) continue;
            changed = true;
            Animation animation = animations[i];
            double next = positions[i] + animation.speed * elapsed;
            if (next > animation.max) {
                if (animation.loop) {
                    next = animation.wrap(next);
                } else {
                    next = animation.max;
                    setRunning(i, false);
                }
            }
            positions[i] = next;
            values[i] = animation.snap(next);
            sliders[i].setValue((float) values[i]);
        }
        if (!changed) return;
        listener.onParametersChanged();
        handler.postDelayed(frame, FRAME_MS);
    }

    private void showSettings(int index) {
        Animation current = animations[index];
        LinearLayout form = Forms.create(activity);
        TextInputEditText min = Forms.numberField(
                form, activity.getString(R.string.animation_min), current.min);
        TextInputEditText max = Forms.numberField(
                form, activity.getString(R.string.animation_max), current.max);
        TextInputEditText step = Forms.numberField(
                form, activity.getString(R.string.step_value), current.step);
        TextInputEditText speed = Forms.numberField(
                form, activity.getString(R.string.animation_speed), current.speed);
        MaterialCheckBox loop = new MaterialCheckBox(activity);
        loop.setText(R.string.animation_loop);
        loop.setChecked(current.loop);
        form.addView(loop);
        Forms.show(activity, R.string.animate_settings, form, R.string.apply, speed, dialog -> {
            Animation next = new Animation(Forms.number(min), Forms.number(max),
                    Forms.number(step), Forms.number(speed), loop.isChecked());
            animations[index] = next;
            values[index] = next.clamp(values[index]);
            positions[index] = values[index];
            int mask = shownMask;
            shownMask = 0;
            show(mask);
            listener.onParametersChanged();
            return true;
        });
    }
}
