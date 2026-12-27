package com.ccs.omnimath;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.text.Editable;
import android.util.AttributeSet;
import android.view.ActionMode;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.inputmethod.InputMethodManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.color.MaterialColors;
import com.google.android.material.textfield.TextInputEditText;

/**
 * A text field that shows what is typed as typeset mathematics, the way Desmos does: typing
 * {@code y=x^2} raises the 2, {@code (x+1)/(x-1)} becomes a stacked fraction and
 * {@code sqrt(x)} a radical.
 *
 * <p>The field's text stays the plain expression the graph engine understands, so keyboards,
 * the in-app keypad, saved projects and every caller of {@code getText()} keep working. Only
 * the drawing, the caret and touch handling are replaced.</p>
 */
public final class MathEditText extends TextInputEditText {

    private static final long BLINK_INTERVAL_MS = 530L;

    private final MathTypesetter.Caret caret = new MathTypesetter.Caret();
    private final Paint overlayPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Runnable blink = new Runnable() {
        @Override public void run() {
            caretOn = !caretOn;
            invalidate();
            postDelayed(this, BLINK_INTERVAL_MS);
        }
    };
    private final Runnable longPress = this::showEditMenu;

    /** Null while the superclass constructor runs and already calls the hooks below. */
    @Nullable private MathTypesetter typesetter;
    private int functions;
    private String placeholder = "";
    private float scrollOffset;
    private boolean revealCaret = true;
    private boolean caretOn = true;
    private int accentColor;
    private int slotColor;
    private float density;
    private int touchSlop;
    private float downX;
    private float downY;
    private float downScroll;
    private boolean dragging;
    private boolean longPressed;

    public MathEditText(@NonNull Context context) {
        super(context);
        initialize();
    }

    public MathEditText(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        initialize();
    }

    public MathEditText(@NonNull Context context, @Nullable AttributeSet attrs,
                        int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        initialize();
    }

    private void initialize() {
        density = getResources().getDisplayMetrics().density;
        touchSlop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
        accentColor = MaterialColors.getColor(this,
                androidx.appcompat.R.attr.colorPrimary, 0xFF3F51B5);
        slotColor = MaterialColors.getColor(this,
                com.google.android.material.R.attr.colorOutline, 0xFF777777);
        // The platform caret and its handle follow the hidden plain-text layout, which no
        // longer matches what is on screen; this view draws its own caret instead.
        setCursorVisible(false);
        setLongClickable(false);
        typesetter = new MathTypesetter(getTextSize() * 1.15f);
        typesetter.setSource(getText() == null ? "" : getText(), functions);
    }

    /** Tells which letters are functions, see {@link ProjectDefinitions#functionMask}. */
    void setFunctions(int mask) {
        if (mask == functions) return;
        functions = mask;
        typesetter.setSource(getText() == null ? "" : getText(), functions);
        requestLayout();
        invalidate();
    }

    /** What to show in an empty field without the focus. */
    void setPlaceholder(@NonNull String text) {
        placeholder = text;
        invalidate();
    }

    /** Types a key of a keypad in the place of the selection. */
    void insert(@NonNull String token) {
        Editable text = getText();
        if (text == null) return;
        // Without a selection there is no caret yet, and typing goes to the end.
        int start = getSelectionStart() < 0 ? text.length()
                : Math.min(getSelectionStart(), getSelectionEnd());
        int end = Math.max(start, Math.max(getSelectionStart(), getSelectionEnd()));
        text.replace(start, end, token);
        setSelection(Math.min(start + token.length(), length()));
    }

    /** Deletes the selection or what is drawn as one unit before the caret, such as "sin(". */
    void deleteBackward() {
        Editable text = getText();
        if (text == null) return;
        int start = getSelectionStart() < 0 ? text.length()
                : Math.min(getSelectionStart(), getSelectionEnd());
        int end = Math.max(start, Math.max(getSelectionStart(), getSelectionEnd()));
        text.delete(start == end ? MathFormula.deletionStart(text, start) : start, end);
    }

    // ---------------------------------------------------------------------------------------
    // Keeping the formula in step with the text

    @Override
    protected void onTextChanged(CharSequence text, int start, int lengthBefore,
                                 int lengthAfter) {
        super.onTextChanged(text, start, lengthBefore, lengthAfter);
        if (typesetter == null) return;
        typesetter.setSource(text, functions);
        requestLayout();
        restartBlink();
    }

    @Override
    protected void onSelectionChanged(int selStart, int selEnd) {
        super.onSelectionChanged(selStart, selEnd);
        if (typesetter != null) restartBlink();
    }

    @Override
    protected void onFocusChanged(boolean focused, int direction, Rect previouslyFocusedRect) {
        super.onFocusChanged(focused, direction, previouslyFocusedRect);
        if (typesetter != null) restartBlink();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (typesetter != null) restartBlink();
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(blink);
        removeCallbacks(longPress);
        super.onDetachedFromWindow();
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        revealCaret = true;
    }

    private void restartBlink() {
        removeCallbacks(blink);
        caretOn = true;
        revealCaret = true;
        if (isFocused() && isAttachedToWindow()) postDelayed(blink, BLINK_INTERVAL_MS);
        invalidate();
    }

    /** The hidden plain-text layout must not scroll the view under the typeset formula. */
    @Override
    public void scrollTo(int x, int y) {
        super.scrollTo(0, 0);
    }

    // ---------------------------------------------------------------------------------------
    // Measuring and drawing

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        if (typesetter == null) return;
        // Fractions and nested powers are taller than a line of text.
        int needed = (int) Math.ceil(typesetter.getAscent() + typesetter.getDescent()
                + 6f * density) + getCompoundPaddingTop() + getCompoundPaddingBottom();
        if (needed <= getMeasuredHeight()) return;
        int mode = MeasureSpec.getMode(heightMeasureSpec);
        if (mode == MeasureSpec.EXACTLY) return;
        if (mode == MeasureSpec.AT_MOST) {
            needed = Math.min(needed, MeasureSpec.getSize(heightMeasureSpec));
        }
        setMeasuredDimension(getMeasuredWidth(), Math.max(needed, getMeasuredHeight()));
    }

    private float contentLeft() {
        return getCompoundPaddingLeft();
    }

    private float contentWidth() {
        return Math.max(0, getWidth() - getCompoundPaddingLeft() - getCompoundPaddingRight());
    }

    /** Where the formula begins. One that fits may be centered. */
    private float formulaLeft() {
        float margin = 2f * density;
        boolean centered = (getGravity() & Gravity.HORIZONTAL_GRAVITY_MASK)
                == Gravity.CENTER_HORIZONTAL;
        float free = contentWidth() - typesetter.getWidth();
        return contentLeft() - scrollOffset + (centered ? Math.max(margin, free / 2f) : margin);
    }

    private float formulaBaseline() {
        float top = getCompoundPaddingTop();
        float bottom = getHeight() - getCompoundPaddingBottom();
        float ascent = typesetter.getAscent();
        return top + (bottom - top - ascent - typesetter.getDescent()) / 2f + ascent;
    }

    private float maximumScroll() {
        return Math.max(0f, typesetter.getWidth() + 8f * density - contentWidth());
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        // Deliberately no super.onDraw(): the plain text must not show through.
        if (typesetter == null) return;
        int selectionStart = Math.min(getSelectionStart(), getSelectionEnd());
        int selectionEnd = Math.max(getSelectionStart(), getSelectionEnd());
        boolean editing = isFocused() && isEnabled() && selectionStart >= 0;
        float available = contentWidth();
        float margin = 6f * density;

        if (revealCaret && editing) {
            typesetter.caret(getSelectionEnd(), caret);
            if (caret.x - scrollOffset > available - margin) {
                scrollOffset = caret.x - available + margin;
            }
            if (caret.x - scrollOffset < margin) scrollOffset = caret.x - margin;
        }
        revealCaret = false;
        scrollOffset = Math.max(0f, Math.min(maximumScroll(), scrollOffset));

        float originX = formulaLeft();
        float baseline = formulaBaseline();
        int save = canvas.save();
        canvas.clipRect(contentLeft(), 0f, contentLeft() + available, getHeight());

        if (editing && selectionStart != selectionEnd) {
            typesetter.caret(selectionStart, caret);
            float from = caret.x;
            typesetter.caret(selectionEnd, caret);
            overlayPaint.setStyle(Paint.Style.FILL);
            overlayPaint.setColor((accentColor & 0x00FFFFFF) | 0x40000000);
            canvas.drawRect(originX + Math.min(from, caret.x),
                    baseline - typesetter.getAscent(),
                    originX + Math.max(from, caret.x),
                    baseline + typesetter.getDescent(), overlayPaint);
        }

        if (length() == 0 && !isFocused()) {
            overlayPaint.setStyle(Paint.Style.FILL);
            overlayPaint.setColor(slotColor);
            overlayPaint.setTextSize(getTextSize());
            canvas.drawText(placeholder, originX + typesetter.getWidth() / 2f
                    - overlayPaint.measureText(placeholder) / 2f, baseline, overlayPaint);
        }
        typesetter.setActiveSlot(editing && selectionStart == selectionEnd ? selectionStart : -1);
        typesetter.draw(canvas, originX, baseline, getCurrentTextColor(), slotColor, accentColor);

        if (editing && selectionStart == selectionEnd && caretOn) {
            typesetter.caret(selectionStart, caret);
            overlayPaint.setStyle(Paint.Style.STROKE);
            overlayPaint.setStrokeWidth(Math.max(2f, 1.5f * density));
            overlayPaint.setColor(accentColor);
            canvas.drawLine(originX + caret.x, baseline + caret.top,
                    originX + caret.x, baseline + caret.bottom, overlayPaint);
        }
        canvas.restoreToCount(save);
    }

    // ---------------------------------------------------------------------------------------
    // Touch: place the caret by what is drawn, not by the hidden text layout

    @Override
    public boolean onTouchEvent(@NonNull MotionEvent event) {
        if (!isEnabled() || typesetter == null) return false;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = event.getX();
                downY = event.getY();
                downScroll = scrollOffset;
                dragging = false;
                longPressed = false;
                postDelayed(longPress, ViewConfiguration.getLongPressTimeout());
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dx = event.getX() - downX;
                float dy = event.getY() - downY;
                if (!dragging && Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy)) {
                    // A formula wider than the field pans sideways under the finger.
                    dragging = true;
                    removeCallbacks(longPress);
                    if (getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                } else if (!dragging && Math.abs(dy) > touchSlop) {
                    removeCallbacks(longPress);
                }
                if (dragging) {
                    scrollOffset = Math.max(0f, Math.min(maximumScroll(), downScroll - dx));
                    invalidate();
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
                removeCallbacks(longPress);
                if (!dragging && !longPressed) {
                    placeCaret(event.getX(), event.getY());
                    performClick();
                }
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                return true;
            case MotionEvent.ACTION_CANCEL:
                removeCallbacks(longPress);
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                return true;
            default:
                return true;
        }
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    /** The source offset drawn nearest to a point of this view. */
    int offsetAt(float x, float y) {
        if (typesetter == null) return 0;
        return typesetter.offsetAt(x - formulaLeft(), y - formulaBaseline());
    }

    private void placeCaret(float x, float y) {
        requestFocus();
        setSelection(Math.max(0, Math.min(length(), offsetAt(x, y))));
        if (getShowSoftInputOnFocus()) {
            InputMethodManager keyboard =
                    getContext().getSystemService(InputMethodManager.class);
            if (keyboard != null) keyboard.showSoftInput(this, 0);
        }
    }

    /** Long press: select the whole formula and offer cut, copy and paste. */
    private void showEditMenu() {
        longPressed = true;
        requestFocus();
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        if (length() > 0) selectAll();
        startActionMode(new ActionMode.Callback2() {
            @Override public boolean onCreateActionMode(ActionMode mode, Menu menu) {
                if (length() > 0) {
                    menu.add(Menu.NONE, android.R.id.cut, 0, android.R.string.cut);
                    menu.add(Menu.NONE, android.R.id.copy, 1, android.R.string.copy);
                }
                menu.add(Menu.NONE, android.R.id.pasteAsPlainText, 2, android.R.string.paste);
                return true;
            }

            @Override public boolean onPrepareActionMode(ActionMode mode, Menu menu) {
                return false;
            }

            @Override public boolean onActionItemClicked(ActionMode mode, MenuItem item) {
                boolean handled = onTextContextMenuItem(item.getItemId());
                mode.finish();
                return handled;
            }

            @Override public void onDestroyActionMode(ActionMode mode) {
                int end = getSelectionEnd();
                if (end >= 0 && getSelectionStart() != end) setSelection(end);
            }

            @Override public void onGetContentRect(ActionMode mode, View view, Rect outRect) {
                outRect.set(0, 0, view.getWidth(), view.getHeight());
            }
        }, ActionMode.TYPE_FLOATING);
    }
}
