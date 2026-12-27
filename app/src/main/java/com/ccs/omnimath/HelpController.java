package com.ccs.omnimath;

import android.annotation.SuppressLint;
import android.util.TypedValue;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.AttrRes;
import androidx.annotation.NonNull;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.Arrays;
import java.util.List;

/** What can be typed, with examples to try. */
final class HelpController {

    interface Listener {
        /** Adds rows to the list of functions. */
        void onPlot(@NonNull List<String> rows);

        void onCalculate(@NonNull String expression);
    }

    /** Several expressions that belong together, or text only. */
    static final class Example {
        @StringRes final int description;
        final String[] expressions;

        private Example(@StringRes int description, String... expressions) {
            this.description = description;
            this.expressions = expressions;
        }
    }

    static final class Section {
        @StringRes final int title;
        /** Whether a tap plots the examples. Otherwise the calculator takes them. */
        final boolean plots;
        final Example[] examples;

        private Section(@StringRes int title, boolean plots, Example... examples) {
            this.title = title;
            this.plots = plots;
            this.examples = examples;
        }
    }

    static final Section[] SECTIONS = {
            new Section(R.string.help_graphs, true,
                    new Example(R.string.help_function, "y=x^2"),
                    new Example(R.string.help_function_of_y, "x=y^2"),
                    new Example(R.string.help_curve, "x^2+y^2=9"),
                    new Example(R.string.help_inequality, "y>x^2"),
                    new Example(R.string.help_parametric, "(cos(3t),sin(2t))"),
                    new Example(R.string.help_polar, "r=1+cos(theta)"),
                    new Example(R.string.help_surface, "z=sin(x)*cos(y)"),
                    new Example(R.string.help_sliders, "y=a*sin(x+b)")),
            new Section(R.string.help_names, true,
                    new Example(R.string.help_named_function, "f(x)=x^2", "y=f(x-1)+2"),
                    new Example(R.string.help_derivative, "f(x)=x^3-3x", "y=f'(x)"),
                    new Example(R.string.help_constant, "a=5", "y=x^2-a")),
            new Section(R.string.help_parts, true,
                    new Example(R.string.help_restriction, "y=x^2 {-2<x<3}"),
                    new Example(R.string.help_piecewise, "y={x<0: -x, x>=0: x^2}"),
                    new Example(R.string.help_otherwise, "y={x^2<1: sqrt(1-x^2), 0}")),
            new Section(R.string.help_calculator, false,
                    new Example(R.string.help_exact, "sin(pi/3)/2"),
                    new Example(R.string.help_answer, "ans^2"),
                    new Example(R.string.help_sum, "sum(n,1,10,n^2)"),
                    new Example(R.string.help_product, "prod(n,1,5,2n)"),
                    new Example(R.string.help_combinations, "nCr(5,2)"),
                    new Example(R.string.help_permutations, "nPr(5,2)"),
                    new Example(R.string.help_roots, "root(27,3)"),
                    new Example(R.string.help_logarithms, "log(8,2)"),
                    new Example(R.string.help_functions)),
            new Section(R.string.help_more, false,
                    new Example(R.string.help_data),
                    new Example(R.string.help_matrices),
                    new Example(R.string.help_gestures)),
    };

    private HelpController() {}

    static void show(@NonNull AppCompatActivity activity, @NonNull Listener listener) {
        LinearLayout content = Forms.create(activity);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(content);
        AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.help)
                .setView(scroll)
                .setNegativeButton(R.string.close, null)
                .create();
        for (Section section : SECTIONS) {
            TextView title = addText(content, activity.getString(section.title),
                    com.google.android.material.R.attr.textAppearanceTitleMedium,
                    androidx.appcompat.R.attr.colorPrimary);
            title.setPadding(0, Forms.dp(activity, 16), 0, Forms.dp(activity, 4));
            androidx.core.view.ViewCompat.setAccessibilityHeading(title, true);
            for (Example example : section.examples) {
                View view = addExample(content, example);
                if (example.expressions.length == 0) continue;
                TypedValue ripple = new TypedValue();
                activity.getTheme().resolveAttribute(
                        android.R.attr.selectableItemBackground, ripple, true);
                view.setBackgroundResource(ripple.resourceId);
                view.setOnClickListener(clicked -> {
                    dialog.dismiss();
                    if (section.plots) listener.onPlot(Arrays.asList(example.expressions));
                    else listener.onCalculate(example.expressions[0]);
                });
            }
        }
        dialog.show();
    }

    private static View addExample(LinearLayout content, Example example) {
        LinearLayout view = new LinearLayout(content.getContext());
        view.setOrientation(LinearLayout.VERTICAL);
        int padding = Forms.dp(content.getContext(), 6);
        view.setPadding(0, padding, 0, padding);
        int functions = new ProjectDefinitions(Arrays.asList(example.expressions)).functionMask();
        for (String expression : example.expressions) {
            FormulaView formula = new FormulaView(content.getContext());
            formula.setSource(expression, functions);
            // Lets the tap through to the example. The dialog is wide enough for all of them,
            // except with very large text.
            HorizontalScrollView scroll = new HorizontalScrollView(content.getContext()) {
                @SuppressLint("ClickableViewAccessibility")  // It is the example that is clicked.
                @Override public boolean onTouchEvent(android.view.MotionEvent event) {
                    return canScrollHorizontally(1) || canScrollHorizontally(-1)
                            ? super.onTouchEvent(event) : false;
                }
            };
            scroll.setHorizontalScrollBarEnabled(false);
            scroll.addView(formula);
            view.addView(scroll);
        }
        addText(view, content.getContext().getString(example.description),
                com.google.android.material.R.attr.textAppearanceBodyMedium,
                com.google.android.material.R.attr.colorOnSurfaceVariant);
        content.addView(view);
        return view;
    }

    private static TextView addText(
            LinearLayout parent, String text, @AttrRes int appearance, @AttrRes int color) {
        TextView view = new TextView(parent.getContext());
        TypedValue style = new TypedValue();
        parent.getContext().getTheme().resolveAttribute(appearance, style, true);
        view.setTextAppearance(style.resourceId);
        view.setTextColor(MaterialColors.getColor(parent, color));
        view.setText(text);
        parent.addView(view);
        return view;
    }
}
