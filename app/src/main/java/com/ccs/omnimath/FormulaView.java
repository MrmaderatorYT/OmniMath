package com.ccs.omnimath;

import android.content.Context;
import android.graphics.Canvas;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.View;

import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.color.MaterialColors;

/**
 * Shows a formula as typeset mathematics. It is as wide as the formula, so one that may not fit
 * belongs into a {@link android.widget.HorizontalScrollView}.
 */
public final class FormulaView extends View {

    private static final float DEFAULT_TEXT_SP = 18f;

    private MathTypesetter typesetter;
    private MathFormula.Node formula = MathFormula.parse("", 0);
    @ColorInt private int textColor;
    /** Letters such as f and g reach a little beyond the box that the formula is laid out in. */
    private float overhang;

    public FormulaView(@NonNull Context context) {
        this(context, null);
    }

    public FormulaView(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        textColor = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorOnSurface, 0xFF000000);
        setTextSize(DEFAULT_TEXT_SP);
    }

    void setTextSize(float sp) {
        float pixels = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, sp, getResources().getDisplayMetrics());
        typesetter = new MathTypesetter(pixels);
        typesetter.setFormula(formula);
        overhang = pixels * 0.12f;
        requestLayout();
        invalidate();
    }

    void setTextColor(@ColorInt int color) {
        textColor = color;
        invalidate();
    }

    /** Shows an expression. {@code functions} is a mask of the letters that are functions. */
    void setSource(@NonNull String source, int functions) {
        setFormula(MathFormula.parse(source, functions), source);
    }

    /** {@code description} is what a screen reader says. */
    void setFormula(@NonNull MathFormula.Node formula, @NonNull String description) {
        this.formula = formula;
        typesetter.setFormula(formula);
        setContentDescription(description);
        requestLayout();
        invalidate();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = (int) Math.ceil(typesetter.getWidth() + 2f * overhang)
                + getPaddingLeft() + getPaddingRight();
        int height = (int) Math.ceil(
                typesetter.getAscent() + typesetter.getDescent() + 2f * overhang)
                + getPaddingTop() + getPaddingBottom();
        setMeasuredDimension(
                resolveSize(Math.max(width, getSuggestedMinimumWidth()), widthMeasureSpec),
                resolveSize(Math.max(height, getSuggestedMinimumHeight()), heightMeasureSpec));
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        float top = getPaddingTop();
        float free = getHeight() - top - getPaddingBottom()
                - typesetter.getAscent() - typesetter.getDescent();
        typesetter.draw(canvas, getPaddingLeft() + overhang,
                top + free / 2f + typesetter.getAscent(),
                textColor, textColor, textColor);
    }
}
