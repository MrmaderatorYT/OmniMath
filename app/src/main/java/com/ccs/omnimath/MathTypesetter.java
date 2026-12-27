package com.ccs.omnimath;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;

import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;

import com.ccs.omnimath.MathFormula.Node;

import java.util.Arrays;

/**
 * Lays out a {@link MathFormula} tree as two-dimensional mathematics and maps caret offsets of
 * the source text to places in that layout and back.
 *
 * <p>Coordinates are relative to the formula's origin: x grows to the right from its left edge
 * and y grows downwards from the baseline of the outermost row.</p>
 */
final class MathTypesetter {

    /** Where the caret for one source offset is drawn. */
    static final class Caret {
        float x;
        float top;
        float bottom;
    }

    private static final class Box {
        final Node node;
        final float size;
        float x;
        float y;
        float width;
        float ascent;
        float descent;
        Box[] children = NO_BOXES;
        /** Delimiters taller than their font: the vertical extent to stretch the glyph to. */
        boolean stretched;
        /** Roots: the y of the bar over the radicand and the x where the sign starts. */
        float barY;
        float signX;

        Box(Node node, float size) {
            this.node = node;
            this.size = size;
        }
    }

    private static final Box[] NO_BOXES = new Box[0];

    // Lower values win when several places compete for the same source offset.
    private static final int STOP_SLOT = 0;
    private static final int STOP_GLYPH_END = 1;
    private static final int STOP_GLYPH_START = 2;
    private static final int STOP_STRUCTURE_END = 3;
    private static final int STOP_STRUCTURE_START = 4;
    private static final int STOP_NONE = Integer.MAX_VALUE;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Typeface upright = Typeface.SERIF;
    private final Typeface italic = Typeface.create(Typeface.SERIF, Typeface.ITALIC);
    private final Rect bounds = new Rect();
    private final RectF rect = new RectF();
    private final Path path = new Path();
    private final float baseSize;
    private final float minimumSize;

    private Box root;
    private int length;
    private int[] stopPriority = new int[0];
    private int[] stopDepth = new int[0];
    private float[] stopX = new float[0];
    private float[] stopBaseline = new float[0];
    private float[] stopSize = new float[0];
    private int activeSlotOffset = -1;

    MathTypesetter(float baseSize) {
        this.baseSize = baseSize;
        this.minimumSize = baseSize * 0.5f;
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        setSource("", 0);
    }

    /** {@code functions} is a mask of the letters that are functions. */
    void setSource(@NonNull CharSequence source, int functions) {
        setFormula(MathFormula.parse(source, functions), source.length());
    }

    /** Shows a formula that was not typed. There is no place for a caret in it. */
    void setFormula(@NonNull Node formula) {
        setFormula(formula, 0);
    }

    private void setFormula(Node formula, int sourceLength) {
        length = sourceLength;
        root = layout(formula, baseSize);
        stopPriority = new int[length + 1];
        stopDepth = new int[length + 1];
        stopX = new float[length + 1];
        stopBaseline = new float[length + 1];
        stopSize = new float[length + 1];
        Arrays.fill(stopPriority, STOP_NONE);
        collectStops(root, 0f, 0f, 0);
        if (stopPriority[0] == STOP_NONE) offerStop(0, STOP_STRUCTURE_START, 0, 0f, 0f, baseSize);
    }

    float getWidth() {
        return root.width;
    }

    float getAscent() {
        return Math.max(root.ascent, ascent(baseSize));
    }

    float getDescent() {
        return Math.max(root.descent, descent(baseSize));
    }

    // ---------------------------------------------------------------------------------------
    // Font metrics

    private void usePaint(float size, Typeface typeface) {
        paint.setTextSize(size);
        paint.setTypeface(typeface);
    }

    /** The height every glyph row reserves above the baseline: the top of a parenthesis. */
    private float ascent(float size) {
        usePaint(size, upright);
        paint.getTextBounds("(", 0, 1, bounds);
        return -bounds.top;
    }

    private float descent(float size) {
        usePaint(size, upright);
        paint.getTextBounds("(", 0, 1, bounds);
        return bounds.bottom;
    }

    private float digitHeight(float size) {
        usePaint(size, upright);
        paint.getTextBounds("0", 0, 1, bounds);
        return -bounds.top;
    }

    /** Height above the baseline of the line fraction bars and minus signs sit on. */
    private float axis(float size) {
        usePaint(size, upright);
        paint.getTextBounds("+", 0, 1, bounds);
        return -(bounds.top + bounds.bottom) / 2f;
    }

    private float ruleThickness(float size) {
        return Math.max(1.5f, size * 0.055f);
    }

    private Typeface typefaceOf(Node leaf) {
        return leaf.style == MathFormula.VARIABLE ? italic : upright;
    }

    // ---------------------------------------------------------------------------------------
    // Layout

    private Box layout(Node node, float size) {
        switch (node.type) {
            case MathFormula.LEAF: return layoutLeaf(node, size);
            case MathFormula.FRACTION: return layoutFraction(node, size);
            case MathFormula.POWER: return layoutPower(node, size);
            case MathFormula.ROOT: return layoutRoot(node, size);
            case MathFormula.DELIMITED: return layoutDelimited(node, size);
            case MathFormula.GRID: return layoutGrid(node, size);
            case MathFormula.SERIES: return layoutSeries(node, size);
            default: return layoutRow(node, size);
        }
    }

    private Box layoutLeaf(Node node, float size) {
        Box box = new Box(node, size);
        Typeface typeface = typefaceOf(node);
        usePaint(size, typeface);
        box.width = paint.measureText(node.text);
        if (typeface == italic) {
            // The top of an f leans over whatever follows it, such as a prime.
            paint.getTextBounds(node.text, 0, node.text.length(), bounds);
            box.width = Math.max(box.width, bounds.right);
        }
        box.ascent = ascent(size);
        box.descent = descent(size);
        return box;
    }

    private Box layoutRow(Node node, float size) {
        Box box = new Box(node, size);
        if (node.children.length == 0) {
            box.width = node.slot ? size * 0.62f : size * 0.16f;
            box.ascent = node.slot ? digitHeight(size) * 1.08f : ascent(size);
            box.descent = node.slot ? digitHeight(size) * 0.08f : descent(size);
            return box;
        }
        box.children = new Box[node.children.length];
        float x = 0f;
        Node previous = null;
        for (int i = 0; i < node.children.length; ++i) {
            Node child = node.children[i];
            Box childBox = layout(child, size);
            x += gap(previous, child, size);
            childBox.x = x;
            x += childBox.width;
            box.ascent = Math.max(box.ascent, childBox.ascent);
            box.descent = Math.max(box.descent, childBox.descent);
            box.children[i] = childBox;
            previous = child;
        }
        box.width = x;
        return box;
    }

    private static float gap(Node previous, Node current, float size) {
        return Math.max(spaceAfter(previous, current, size), spaceBefore(previous, current, size));
    }

    /** The name in "sin²", so that it is spaced like a plain function name. */
    private static Node functionOf(Node node) {
        return node.type == MathFormula.POWER && node.children[0].isLeaf(MathFormula.FUNCTION)
                ? node.children[0] : node;
    }

    private static float spaceAfter(Node node, Node next, float size) {
        if (node == null) return 0f;
        node = functionOf(node);
        if (node.type == MathFormula.FRACTION) return size * 0.08f;
        if (node.type != MathFormula.LEAF) return 0f;
        switch (node.style) {
            case MathFormula.OPERATOR:
                return node.text.equals("\u00b7") ? size * 0.1f : size * 0.22f;
            case MathFormula.RELATION:
                return size * 0.3f;
            case MathFormula.PUNCTUATION:
                return node.text.equals(",") ? size * 0.25f
                        : node.text.equals(":") ? size * 0.4f : 0f;
            case MathFormula.FUNCTION:
                return next.type == MathFormula.DELIMITED ? 0f : size * 0.14f;
            default:
                return 0f;
        }
    }

    private static float spaceBefore(Node previous, Node node, float size) {
        if (previous == null) return 0f;
        node = functionOf(node);
        if (node.type == MathFormula.FRACTION) return size * 0.08f;
        if (node.type == MathFormula.SERIES) return size * 0.14f;
        if (node.type == MathFormula.DELIMITED) {
            // A domain restriction such as y=x^2 {-2<x<3} reads as a separate clause.
            return node.children[0].text.equals("{") ? size * 0.4f : 0f;
        }
        if (node.type != MathFormula.LEAF) return 0f;
        switch (node.style) {
            case MathFormula.OPERATOR:
                return node.text.equals("\u00b7") ? size * 0.1f : size * 0.22f;
            case MathFormula.RELATION:
                return size * 0.3f;
            case MathFormula.FUNCTION:
                if (previous.type != MathFormula.LEAF) return size * 0.14f;
                return previous.style == MathFormula.NUMBER
                        || previous.style == MathFormula.VARIABLE
                        || previous.style == MathFormula.PLAIN ? size * 0.14f : 0f;
            default:
                return 0f;
        }
    }

    private Box layoutFraction(Node node, float size) {
        Box box = new Box(node, size);
        float inner = Math.max(minimumSize, size * 0.86f);
        Box numerator = layout(node.children[0], inner);
        Box denominator = layout(node.children[1], inner);
        float padding = size * 0.12f;
        float thickness = ruleThickness(size);
        float clearance = size * 0.1f;
        float axis = axis(size);
        box.width = Math.max(numerator.width, denominator.width) + 2f * padding;
        numerator.x = (box.width - numerator.width) / 2f;
        numerator.y = -(axis + thickness / 2f + clearance + numerator.descent);
        denominator.x = (box.width - denominator.width) / 2f;
        denominator.y = -axis + thickness / 2f + clearance + denominator.ascent;
        box.ascent = numerator.ascent - numerator.y;
        box.descent = denominator.descent + denominator.y;
        box.children = new Box[]{numerator, denominator};
        return box;
    }

    private Box layoutPower(Node node, float size) {
        Box box = new Box(node, size);
        Box base = layout(node.children[0], size);
        Box exponent = layout(node.children[1], Math.max(minimumSize, size * 0.7f));
        float digit = digitHeight(size);
        float raise = Math.max(base.ascent - digit * 0.55f, digit * 0.45f);
        raise = Math.max(raise, exponent.descent + digit * 0.25f);
        exponent.x = base.width + size * 0.03f;
        exponent.y = -raise;
        box.width = exponent.x + exponent.width + size * 0.02f;
        box.ascent = Math.max(base.ascent, exponent.ascent + raise);
        box.descent = base.descent;
        box.children = new Box[]{base, exponent};
        return box;
    }

    private Box layoutRoot(Node node, float size) {
        Box box = new Box(node, size);
        Box radicand = layout(node.children[0], size);
        float thickness = ruleThickness(size);
        float signWidth = size * 0.5f;
        box.ascent = radicand.ascent + size * 0.05f + thickness;
        box.descent = radicand.descent;
        box.barY = -(box.ascent - thickness / 2f);
        if (node.children.length > 1) {
            Box index = layout(node.children[1], Math.max(minimumSize, size * 0.55f));
            box.signX = Math.max(0f, index.width - size * 0.26f);
            index.x = 0f;
            index.y = box.barY * 0.5f - index.descent;
            box.ascent = Math.max(box.ascent, index.ascent - index.y);
            box.children = new Box[]{radicand, index};
        } else {
            box.children = new Box[]{radicand};
        }
        radicand.x = box.signX + signWidth + size * 0.05f;
        box.width = radicand.x + radicand.width + size * 0.1f;
        return box;
    }

    /** The cases of a piecewise function stand flush left, the cells of a matrix centered. */
    private Box layoutGrid(Node node, float size) {
        Box box = new Box(node, size);
        int columns = node.columns;
        int rows = node.children.length / columns;
        box.children = new Box[node.children.length];
        float[] widths = new float[columns];
        for (int i = 0; i < box.children.length; ++i) {
            box.children[i] = layout(node.children[i], size);
            widths[i % columns] = Math.max(widths[i % columns], box.children[i].width);
        }
        float columnGap = size * 0.7f;
        // Fractions in neighboring rows of a matrix must not look like one.
        float rowGap = size * (columns > 1 ? 0.35f : 0.14f);
        float height = 0f;
        for (int row = 0; row < rows; ++row) {
            float ascent = 0f;
            float descent = 0f;
            for (int column = 0; column < columns; ++column) {
                Box cell = box.children[row * columns + column];
                ascent = Math.max(ascent, cell.ascent);
                descent = Math.max(descent, cell.descent);
            }
            float baseline = height + (row > 0 ? rowGap : 0f) + ascent;
            float left = 0f;
            for (int column = 0; column < columns; ++column) {
                Box cell = box.children[row * columns + column];
                cell.x = left + (columns > 1 ? (widths[column] - cell.width) / 2f : 0f);
                cell.y = baseline;
                left += widths[column] + columnGap;
            }
            box.width = left - columnGap;
            height = baseline + descent;
        }
        // Like a fraction, the grid is centered on the axis.
        float top = -axis(size) - height / 2f;
        for (Box cell : box.children) cell.y += top;
        box.ascent = -top;
        box.descent = height + top;
        return box;
    }

    /** A sum or product sign with its bounds, then the terms. */
    private Box layoutSeries(Node node, float size) {
        Box box = new Box(node, size);
        Box sign = layoutLeaf(node.children[0], size * 1.5f);
        paint.getTextBounds(node.children[0].text, 0, 1, bounds);
        float signTop = bounds.top;
        float signBottom = bounds.bottom;
        float limits = Math.max(minimumSize, size * 0.62f);
        Box below = layout(node.children[1], limits);
        Box above = layout(node.children[2], limits);
        Box terms = layout(node.children[3], size);
        float clearance = size * 0.06f;
        float width = Math.max(sign.width, Math.max(below.width, above.width));
        sign.x = (width - sign.width) / 2f;
        sign.y = -axis(size) - (signTop + signBottom) / 2f;
        above.x = (width - above.width) / 2f;
        above.y = sign.y + signTop - clearance - above.descent;
        below.x = (width - below.width) / 2f;
        below.y = sign.y + signBottom + clearance + below.ascent;
        terms.x = width + size * 0.12f;
        box.width = terms.x + terms.width;
        box.ascent = Math.max(terms.ascent, above.ascent - above.y);
        box.descent = Math.max(terms.descent, below.descent + below.y);
        box.children = new Box[]{sign, below, above, terms};
        return box;
    }

    private Box layoutDelimited(Node node, float size) {
        Box box = new Box(node, size);
        Box open = layoutLeaf(node.children[0], size);
        Box content = layout(node.children[1], size);
        Box close = layoutLeaf(node.children[2], size);
        if (content.ascent > open.ascent * 1.08f || content.descent > open.descent * 1.5f) {
            // Grow the delimiters around tall content, as \left( … \right) does.
            float margin = size * 0.04f;
            open.stretched = close.stretched = true;
            open.ascent = close.ascent = content.ascent + margin;
            open.descent = close.descent = content.descent + margin;
        }
        content.x = open.width;
        close.x = content.x + content.width;
        box.width = close.x + close.width;
        box.ascent = Math.max(open.ascent, content.ascent);
        box.descent = Math.max(open.descent, content.descent);
        box.children = new Box[]{open, content, close};
        return box;
    }

    // ---------------------------------------------------------------------------------------
    // Caret mapping

    private void offerStop(int offset, int priority, int depth, float x, float baseline,
                           float size) {
        if (offset < 0 || offset > length) return;
        if (priority > stopPriority[offset]) return;
        if (priority == stopPriority[offset] && depth >= stopDepth[offset]) return;
        stopPriority[offset] = priority;
        stopDepth[offset] = depth;
        stopX[offset] = x;
        stopBaseline[offset] = baseline;
        stopSize[offset] = size;
    }

    private void collectStops(Box box, float originX, float originY, int depth) {
        float left = originX + box.x;
        float baseline = originY + box.y;
        Node node = box.node;
        if (node.type == MathFormula.LEAF) {
            int span = node.end - node.start;
            if (!node.ghost && span > 0) {
                boolean perGlyph = node.text.length() == span;
                if (perGlyph) usePaint(box.size, typefaceOf(node));
                for (int i = 0; i <= span; ++i) {
                    float advance = perGlyph ? paint.measureText(node.text, 0, i)
                            : box.width * i / span;
                    offerStop(node.start + i,
                            i == 0 ? STOP_GLYPH_START : STOP_GLYPH_END, depth,
                            left + advance, baseline, box.size);
                }
            }
            return;
        }
        if (node.type == MathFormula.ROW && node.children.length == 0) {
            offerStop(node.start, STOP_SLOT, depth,
                    left + (node.slot ? box.width * 0.2f : box.width / 2f), baseline, box.size);
            return;
        }
        if (node.end > node.start) {
            offerStop(node.end, STOP_STRUCTURE_END, depth, left + box.width, baseline, box.size);
            offerStop(node.start, STOP_STRUCTURE_START, depth, left, baseline, box.size);
        }
        for (Box child : box.children) collectStops(child, left, baseline, depth + 1);
    }

    /** True if the offset has a place of its own rather than sitting inside a hidden token. */
    private boolean hasStop(int offset) {
        return offset >= 0 && offset <= length && stopPriority[offset] != STOP_NONE;
    }

    /** Fills {@code out} with the caret for a source offset. */
    void caret(int offset, @NonNull Caret out) {
        int index = Math.max(0, Math.min(length, offset));
        // Offsets inside a token that is drawn as one symbol ("sq|rt") share the place before it.
        while (index > 0 && !hasStop(index)) --index;
        float size = stopSize[index];
        out.x = stopX[index];
        out.top = stopBaseline[index] - ascent(size);
        out.bottom = stopBaseline[index] + descent(size);
    }

    /** The source offset whose caret is nearest to a point. */
    int offsetAt(float x, float y) {
        Caret candidate = new Caret();
        int best = 0;
        float bestDistance = Float.MAX_VALUE;
        float bestHeight = Float.MAX_VALUE;
        int bestPriority = STOP_NONE;
        for (int offset = 0; offset <= length; ++offset) {
            if (!hasStop(offset)) continue;
            caret(offset, candidate);
            float outside = y < candidate.top ? candidate.top - y
                    : y > candidate.bottom ? y - candidate.bottom : 0f;
            float distance = Math.abs(x - candidate.x) + outside * 3f;
            float height = candidate.bottom - candidate.top;
            // Carets can share an x where a token is not drawn. Next to the hidden
            // parenthesis of a denominator, the caret beside the glyph is the one inside it,
            // which is where a touch on the denominator means to type. Before a root and at
            // the start of its small index, the shorter caret is the more specific place.
            int priority = stopPriority[offset];
            boolean closer = distance < bestDistance - 0.5f
                    || (distance < bestDistance + 0.5f && (priority < bestPriority
                    || (priority == bestPriority && height < bestHeight - 0.5f)));
            if (closer) {
                bestDistance = distance;
                bestHeight = height;
                bestPriority = priority;
                best = offset;
            }
        }
        return best;
    }

    /** Highlights the empty slot the caret is in, if any; pass -1 when there is no caret. */
    void setActiveSlot(int offset) {
        activeSlotOffset = offset;
    }

    // ---------------------------------------------------------------------------------------
    // Drawing

    void draw(@NonNull Canvas canvas, float originX, float baselineY, @ColorInt int textColor,
              @ColorInt int slotColor, @ColorInt int activeSlotColor) {
        drawBox(canvas, root, originX, baselineY, textColor, slotColor, activeSlotColor);
    }

    private static int withAlpha(@ColorInt int color, float fraction) {
        int alpha = Math.round((color >>> 24) * fraction);
        return (color & 0x00FFFFFF) | (alpha << 24);
    }

    private void drawBox(Canvas canvas, Box box, float originX, float originY, int textColor,
                         int slotColor, int activeSlotColor) {
        float left = originX + box.x;
        float baseline = originY + box.y;
        Node node = box.node;
        switch (node.type) {
            case MathFormula.LEAF:
                drawLeaf(canvas, box, left, baseline, textColor);
                return;
            case MathFormula.ROW:
                if (node.children.length == 0) {
                    if (node.slot) {
                        boolean active = node.start == activeSlotOffset;
                        float inset = box.size * 0.06f;
                        rect.set(left + inset, baseline - box.ascent, left + box.width - inset,
                                baseline + box.descent);
                        paint.setStyle(Paint.Style.FILL);
                        paint.setColor(withAlpha(active ? activeSlotColor : slotColor,
                                active ? 0.28f : 0.22f));
                        float radius = box.size * 0.1f;
                        canvas.drawRoundRect(rect, radius, radius, paint);
                    }
                    return;
                }
                break;
            case MathFormula.FRACTION: {
                float thickness = ruleThickness(box.size);
                float y = baseline - axis(box.size);
                float margin = box.size * 0.03f;
                stroke.setColor(textColor);
                stroke.setStrokeWidth(thickness);
                canvas.drawLine(left + margin, y, left + box.width - margin, y, stroke);
                break;
            }
            case MathFormula.ROOT: {
                float size = box.size;
                float barY = baseline + box.barY;
                float bottom = baseline + box.descent - ruleThickness(size);
                float signLeft = left + box.signX;
                path.rewind();
                path.moveTo(signLeft + size * 0.04f, baseline + box.barY * 0.42f);
                path.lineTo(signLeft + size * 0.15f, baseline + box.barY * 0.42f - size * 0.05f);
                path.lineTo(signLeft + size * 0.3f, bottom);
                path.lineTo(signLeft + size * 0.5f, barY);
                path.lineTo(left + box.width - size * 0.04f, barY);
                stroke.setColor(textColor);
                stroke.setStrokeWidth(ruleThickness(size));
                canvas.drawPath(path, stroke);
                break;
            }
            default:
                break;
        }
        for (Box child : box.children) {
            drawBox(canvas, child, left, baseline, textColor, slotColor, activeSlotColor);
        }
    }

    private void drawLeaf(Canvas canvas, Box box, float left, float baseline, int textColor) {
        Node node = box.node;
        usePaint(box.size, typefaceOf(node));
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(node.ghost ? withAlpha(textColor, 0.3f) : textColor);
        if (!box.stretched) {
            canvas.drawText(node.text, left, baseline, paint);
            return;
        }
        // Scale the glyph vertically so that it spans the content it encloses.
        paint.getTextBounds(node.text, 0, node.text.length(), bounds);
        float glyphHeight = Math.max(1, bounds.height());
        float scale = (box.ascent + box.descent) / glyphHeight;
        canvas.save();
        canvas.translate(left, baseline - box.ascent);
        canvas.scale(1f, scale);
        canvas.drawText(node.text, 0f, -bounds.top, paint);
        canvas.restore();
    }
}
