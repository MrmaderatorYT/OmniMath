package com.ccs.omnimath;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.Handler;
import android.os.Looper;
import android.os.Bundle;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;

import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.color.MaterialColors;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Hardware-accelerated Cartesian graph surface backed by the native {@link MathEngine}.
 *
 * <p>The UI thread only draws cached {@link Path} instances and handles gestures. Expression
 * compilation, point generation, and path construction run on a single coalescing worker. During
 * a pan or pinch, the most recent paths are transformed immediately, then atomically replaced by
 * a freshly sampled overscan buffer. No JNI work is performed from {@link #onDraw(Canvas)}.</p>
 */
public final class GraphView extends View {

    private static final double DEFAULT_X_SPAN = 20.0;
    private static final double MIN_WORLD_SPAN = 1.0e-6;
    private static final double MAX_WORLD_SPAN = 2.0e9;
    private static final double WORLD_LIMIT = 1.0e9;
    private static final double OVERSCAN_FRACTION = 0.16;
    private static final float SAMPLES_PER_PIXEL = 1.5f;
    private static final int MIN_SAMPLES = 256;
    private static final int MAX_SAMPLES = 8_192;
    private static final int MAX_PLOTS = 12;
    private static final int MAX_PATH_FLOATS = 1_000_000;
    private static final long SAMPLE_THROTTLE_MS = 24L;
    private static final int MAX_GRID_LINES_PER_AXIS = 160;

    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint axisPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint graphPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint markerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix pathMatrix = new Matrix();
    private final Matrix directManipulationMatrix = new Matrix();
    private final float[] pathMatrixValues = new float[9];
    private final DecimalFormat normalNumberFormat = new DecimalFormat(
            "0.#########", DecimalFormatSymbols.getInstance(Locale.US));
    private final DecimalFormat scientificNumberFormat = new DecimalFormat(
            "0.########E0", DecimalFormatSymbols.getInstance(Locale.US));
    private final GestureDetector gestureDetector;
    private final ScaleGestureDetector scaleGestureDetector;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final int[] graphPalette;
    private final float density;
    private final float graphStrokeWidth;
    private final float gridTargetPixels;
    private final int surfaceColor;
    private final int dataColor;

    private final Runnable samplingDispatch = () -> {
        sampleDispatchPosted = false;
        enqueueSamplingNow();
    };

    private Viewport viewport = new Viewport(-10.0, 10.0, -10.0, 10.0);
    /** One unit is as long on the y axis as on the x axis. */
    private boolean equalAxes = true;
    /** The x axis is divided into parts of π, or of 360° when angles are in degrees. */
    private boolean angleTicks;
    /** Interleaved x and y of the points the user has entered. */
    private double[] dataPoints = new double[0];
    private List<PlotDef> plots = Collections.emptyList();
    private List<CompiledPlot> compiledPlots = Collections.emptyList();
    private RenderBatch renderBatch = RenderBatch.empty();
    private volatile long expressionRevision;
    private long compiledExpressionRevision = -1L;
    private volatile long viewportRevision;
    private volatile long samplingSerial;
    private volatile boolean attached;
    private boolean useDegrees = false;
    private boolean showGrid = true;
    private boolean showAxes = true;
    private boolean showLabels = true;
    private boolean showAnalysisPoints = true;
    private volatile boolean analysisEnabled = true;
    private boolean sampleDispatchPosted;
    @Nullable private WorkerQueue workerQueue;
    /** One entry per plot, null where the plot is fine. */
    private String[] compileErrors = new String[0];
    private String[] lastReportedErrors = new String[0];
    @Nullable private OnGraphErrorListener errorListener;
    @Nullable private OnAnalysisPointListener analysisPointListener;
    @Nullable private Runnable calculationListener;
    @Nullable private OnDirectManipulationListener directManipulationListener;
    private boolean directManipulationActive;
    private int directManipulationPlotIndex = -1;
    private float directManipulationStartX;
    private float directManipulationStartY;
    private double directManipulationXScale = 1.0;
    private double directManipulationYOffset;
    private boolean traceEnabled;
    private int tracePlotIndex = -1;
    private volatile long traceSerial;
    private double traceX = Double.NaN, traceY = Double.NaN, traceSlope = Double.NaN;
    @Nullable private OnTraceListener traceListener;
    private float[] integralPoints = new float[0];
    private final Path integralPath = new Path();
    private double tangentX = Double.NaN, tangentY, tangentSlope;

    public interface OnTraceListener {
        void onTrace(double x, double y, double derivative);
    }

    public void setOnTraceListener(@Nullable OnTraceListener listener) { traceListener = listener; }

    public void setTraceEnabled(boolean enabled) {
        traceEnabled = enabled;
        tracePlotIndex = -1;
        traceX = Double.NaN;
        ++traceSerial;
        invalidate();
    }

    public void setCalculusOverlay(double x, double y, double slope, @NonNull float[] area) {
        tangentX = x;
        tangentY = y;
        tangentSlope = slope;
        integralPoints = area.clone();
        invalidate();
    }

    public void clearCalculusOverlay() {
        tangentX = Double.NaN;
        integralPoints = new float[0];
        invalidate();
    }

    public GraphView(@NonNull Context context) {
        this(context, null);
    }

    public GraphView(@NonNull Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public GraphView(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        density = getResources().getDisplayMetrics().density;
        graphStrokeWidth = 2.25f * density;
        gridTargetPixels = 88.0f * density;

        @ColorInt int surface = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorSurface, Color.WHITE);
        @ColorInt int outlineVariant = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorOutlineVariant, 0x3344474E);
        @ColorInt int onSurfaceVariant = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFF44474E);
        @ColorInt int primary = MaterialColors.getColor(
                this, androidx.appcompat.R.attr.colorPrimary, 0xFF415F91);

        surfaceColor = surface;
        setBackgroundColor(surfaceColor);
        gridPaint.setStyle(Paint.Style.STROKE);
        gridPaint.setStrokeWidth(Math.max(1.0f, density * 0.75f));
        gridPaint.setColor(outlineVariant);

        axisPaint.setStyle(Paint.Style.STROKE);
        axisPaint.setStrokeWidth(1.35f * density);
        axisPaint.setColor(onSurfaceVariant);

        labelPaint.setStyle(Paint.Style.FILL);
        labelPaint.setColor(onSurfaceVariant);
        labelPaint.setTextSize(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP,
                11.0f,
                getResources().getDisplayMetrics()));

        graphPaint.setStyle(Paint.Style.STROKE);
        graphPaint.setStrokeCap(Paint.Cap.ROUND);
        graphPaint.setStrokeJoin(Paint.Join.ROUND);
        graphPaint.setStrokeWidth(graphStrokeWidth);

        fillPaint.setStyle(Paint.Style.FILL);
        markerPaint.setStyle(Paint.Style.FILL);
        markerPaint.setColor(onSurfaceVariant);

        // The other colors of a theme are often too close to the primary one, or nearly gray, to
        // tell a function from its derivative.
        float[] hues = {150.0f, 60.0f, 210.0f, 330.0f, 105.0f, 255.0f, 30.0f};
        graphPalette = new int[hues.length + 1];
        graphPalette[0] = primary;
        for (int i = 0; i < hues.length; ++i) {
            graphPalette[i + 1] = rotateHue(primary, hues[i]);
        }
        dataColor = rotateHue(primary, 285.0f);

        normalNumberFormat.setGroupingUsed(false);
        scientificNumberFormat.setGroupingUsed(false);
        gestureDetector = new GestureDetector(context, new PanGestureListener());
        gestureDetector.setIsLongpressEnabled(true);
        scaleGestureDetector = new ScaleGestureDetector(context, new ScaleListener());
        setFocusable(true);
        setClickable(false);
    }

    /**
     * Receives parser and sampler errors in the user's language: one entry for each plot of
     * the last {@link #setPlots} call, in the same order, and null for plots without an error.
     */
    public interface OnGraphErrorListener {
        void onGraphErrors(@NonNull String[] errors);
    }

    public interface OnAnalysisPointListener {
        /** {@code kinds} combines the flags of {@link GraphAnalysis}. */
        void onAnalysisPoint(int kinds, double x, double y);
    }

    public interface OnDirectManipulationListener {
        void onManipulationStarted(int plotIndex, @NonNull String source);

        void onManipulationChanged(
                int plotIndex, double xScale, double yOffset, boolean finished);
    }

    public void setOnAnalysisPointListener(@Nullable OnAnalysisPointListener listener) {
        analysisPointListener = listener;
    }

    /** {@code listener} runs whenever the graphs have been calculated anew. */
    void setOnCalculatedListener(@Nullable Runnable listener) {
        calculationListener = listener;
    }

    public void setOnDirectManipulationListener(
            @Nullable OnDirectManipulationListener listener) {
        directManipulationListener = listener;
    }

    public void clearDirectManipulationPreview() {
        directManipulationActive = false;
        directManipulationPlotIndex = -1;
        directManipulationXScale = 1.0;
        directManipulationYOffset = 0.0;
        invalidate();
    }

    /** Enables or disables both analysis computation and marker interaction. */
    public void setAnalysisEnabled(boolean enabled) {
        if (!isMainThread()) {
            post(() -> setAnalysisEnabled(enabled));
            return;
        }
        if (analysisEnabled == enabled) return;
        analysisEnabled = enabled;
        ++samplingSerial;
        WorkerQueue queue = workerQueue;
        if (queue != null) {
            queue.pendingSample.set(null);
            cancelActiveSampling(queue);
        }
        invalidate();
        scheduleSampling(true);
    }

    public boolean isAnalysisEnabled() {
        return analysisEnabled;
    }

    public void setRenderOptions(boolean grid, boolean axes, boolean labels) {
        showGrid = grid;
        showAxes = axes;
        showLabels = labels;
        invalidate();
    }

    /** Creates a square vector-rendered snapshot. A zoom of 1 is 100 percent. */
    @NonNull
    public Bitmap createExportBitmap(
            int size, float zoom, boolean grid, boolean axes, boolean labels,
            boolean analysisPoints) {
        if (size < 256 || size > 4096) {
            throw new IllegalArgumentException("Export size must be between 256 and 4096 pixels");
        }
        Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        canvas.drawColor(surfaceColor);
        if (getWidth() <= 0 || getHeight() <= 0) return bitmap;
        boolean oldGrid = showGrid;
        boolean oldAxes = showAxes;
        boolean oldLabels = showLabels;
        boolean oldAnalysisPoints = showAnalysisPoints;
        showGrid = grid;
        showAxes = axes;
        showLabels = labels;
        showAnalysisPoints = analysisPoints;
        float fitScale = size / (float) Math.min(getWidth(), getHeight());
        float appliedScale = fitScale * Math.max(0.5f, Math.min(3.0f, zoom));
        canvas.save();
        canvas.translate(size * 0.5f, size * 0.5f);
        canvas.scale(appliedScale, appliedScale);
        canvas.translate(-getWidth() * 0.5f, -getHeight() * 0.5f);
        canvas.clipRect(0, 0, getWidth(), getHeight());
        drawGridAndAxes(canvas);
        drawDataPoints(canvas);
        drawCachedGraphs(canvas);
        drawStudyOverlay(canvas);
        canvas.restore();
        showGrid = oldGrid;
        showAxes = oldAxes;
        showLabels = oldLabels;
        showAnalysisPoints = oldAnalysisPoints;
        return bitmap;
    }

    @NonNull
    public int[] getGraphPalette() {
        return graphPalette.clone();
    }

    public void setOnGraphErrorListener(@Nullable OnGraphErrorListener listener) {
        if (!isMainThread()) {
            post(() -> setOnGraphErrorListener(listener));
            return;
        }
        errorListener = listener;
        if (listener != null) {
            listener.onGraphErrors(lastReportedErrors.clone());
        }
    }

    /** Replaces all plotted expressions. */
    public void setPlots(@NonNull List<PlotDef> requestedPlots) {
        Objects.requireNonNull(requestedPlots, "requestedPlots");
        if (!isMainThread()) {
            List<PlotDef> copy = new ArrayList<>(requestedPlots);
            post(() -> setPlots(copy));
            return;
        }

        List<PlotDef> normalized = Collections.unmodifiableList(new ArrayList<>(requestedPlots));
        if (normalized.size() > MAX_PLOTS) {
            throw new IllegalArgumentException(
                    "A maximum of " + MAX_PLOTS + " simultaneous graphs is supported");
        }
        if (normalized.equals(plots)) {
            if (compiledExpressionRevision == expressionRevision) {
                scheduleSampling(true);
            }
            // The rows behind the plots may have changed even though the plots have not.
            if (compiledExpressionRevision == expressionRevision && errorListener != null) {
                errorListener.onGraphErrors(lastReportedErrors.clone());
            }
            return;
        }

        plots = normalized;
        ++traceSerial;
        traceX = Double.NaN;
        clearCalculusOverlay();
        ++expressionRevision;
        ++samplingSerial;
        compiledExpressionRevision = -1L;
        compileErrors = new String[normalized.size()];
        WorkerQueue queue = workerQueue;
        if (queue != null) {
            queue.pendingSample.set(null);
            cancelActiveSampling(queue);
        }

        if (normalized.isEmpty()) {
            directManipulationActive = false;
            directManipulationPlotIndex = -1;
            closePlots(compiledPlots);
            compiledPlots = Collections.emptyList();
            renderBatch = RenderBatch.empty();
            reportErrors(new String[0]);
            invalidate();
            return;
        }
        if (attached) {
            submitCompilation(expressionRevision, normalized);
        }
    }

    public void setUseDegrees(boolean useDegrees) {
        if (this.useDegrees != useDegrees) {
            this.useDegrees = useDegrees;
            invalidate();
            scheduleSampling(true);
        }
    }

    /** Points to mark on the graph: x and y in turn. */
    public void setDataPoints(@NonNull double[] points) {
        dataPoints = points.clone();
        invalidate();
    }

    /** Divides the x axis into parts of a full angle instead of decimal numbers. */
    public void setAngleTicks(boolean enabled) {
        angleTicks = enabled;
        invalidate();
    }

    /** Restores a centered viewport with equal graph-unit scale on both screen axes. */
    public void resetViewport() {
        if (!isMainThread()) {
            post(this::resetViewport);
            return;
        }
        double ySpan = getWidth() > 0
                ? DEFAULT_X_SPAN * Math.max(1, getHeight()) / (double) getWidth()
                : DEFAULT_X_SPAN;
        equalAxes = true;
        updateViewport(0.0, 0.0, DEFAULT_X_SPAN, ySpan, true);
    }

    /** Shows a range of values on each axis with some space around it. */
    public void fitTo(double xMin, double xMax, double yMin, double yMax) {
        equalAxes = false;
        updateViewport(xMin + (xMax - xMin) * 0.5, yMin + (yMax - yMin) * 0.5,
                paddedSpan(xMin, xMax), paddedSpan(yMin, yMax), true);
    }

    private static double paddedSpan(double from, double to) {
        double span = to - from;
        return span > 0.0 ? span * 1.2 : Math.max(2.0, Math.abs(from) * 0.2);
    }

    public boolean hasEqualAxes() {
        return equalAxes;
    }

    /** Returns {@code xmin, xmax, ymin, ymax} for state persistence or viewport tooling. */
    @NonNull
    public double[] getViewportBounds() {
        return new double[] {viewport.xMin, viewport.xMax, viewport.yMin, viewport.yMax};
    }

    /** Restores a finite viewport. With equal axes the y range follows from the x range. */
    public void setViewportBounds(
            double xMin, double xMax, double yMin, double yMax, boolean equalAxes) {
        if (!isMainThread()) {
            post(() -> setViewportBounds(xMin, xMax, yMin, yMax, equalAxes));
            return;
        }
        if (!Double.isFinite(xMin) || !Double.isFinite(xMax)
                || !Double.isFinite(yMin) || !Double.isFinite(yMax)
                || xMin >= xMax || yMin >= yMax) {
            throw new IllegalArgumentException("Viewport bounds must be finite and increasing");
        }
        this.equalAxes = equalAxes;
        double xSpan = xMax - xMin;
        double ySpan = equalAxes && getWidth() > 0
                ? xSpan * Math.max(1, getHeight()) / (double) getWidth()
                : yMax - yMin;
        updateViewport(
                xMin + (xMax - xMin) * 0.5,
                yMin + (yMax - yMin) * 0.5,
                xSpan,
                ySpan,
                true);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        attached = true;
        ensureWorkerQueue();
        if (!plots.isEmpty() && compiledExpressionRevision != expressionRevision) {
            submitCompilation(expressionRevision, plots);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        attached = false;
        removeCallbacks(samplingDispatch);
        sampleDispatchPosted = false;
        ++expressionRevision;
        ++viewportRevision;
        ++samplingSerial;
        compiledExpressionRevision = -1L;

        WorkerQueue queue = workerQueue;
        workerQueue = null;
        if (queue != null) {
            queue.pendingSample.set(null);
            cancelActiveSampling(queue);
            queue.executor.shutdownNow();
        }
        closePlots(compiledPlots);
        compiledPlots = Collections.emptyList();
        renderBatch = RenderBatch.empty();
        directManipulationActive = false;
        directManipulationPlotIndex = -1;
        super.onDetachedFromWindow();
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        if (width <= 0 || height <= 0) {
            return;
        }
        double centerX = viewport.centerX();
        double centerY = viewport.centerY();
        double ySpan = equalAxes ? viewport.xSpan() * height / (double) width : viewport.ySpan();
        updateViewport(centerX, centerY, viewport.xSpan(), ySpan, true);
        // A zero-size pre-layout compilation produces no Path. Sampling is still required when a
        // square first layout leaves the numerical viewport unchanged.
        scheduleSampling(true);
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);
        if (getWidth() <= 0 || getHeight() <= 0) {
            return;
        }
        canvas.save();
        canvas.clipRect(0, 0, getWidth(), getHeight());
        drawGridAndAxes(canvas);
        drawDataPoints(canvas);
        drawCachedGraphs(canvas);
        drawStudyOverlay(canvas);
        canvas.restore();
    }

    /** Below the graphs: many points would hide the curve that fits them. */
    private void drawDataPoints(Canvas canvas) {
        float radius = 4.5f * density;
        fillPaint.setColor(dataColor);
        for (int i = 0; i + 1 < dataPoints.length; i += 2) {
            float x = mapX(dataPoints[i]);
            float y = mapY(dataPoints[i + 1]);
            if (x > -radius && x < getWidth() + radius && y > -radius && y < getHeight() + radius) {
                canvas.drawCircle(x, y, radius, fillPaint);
            }
        }
    }

    private void drawStudyOverlay(Canvas canvas) {
        if (integralPoints.length >= 4) {
            Path area = integralPath;
            area.rewind();
            boolean open = false;
            float lastX = 0;
            for (int i = 0; i + 1 < integralPoints.length; i += 2) {
                float x = integralPoints[i], y = integralPoints[i + 1];
                if (!Float.isFinite(x) || !Float.isFinite(y)) {
                    if (open) { area.lineTo(lastX, mapY(0)); area.close(); open = false; }
                    continue;
                }
                if (!open) { area.moveTo(mapX(x), mapY(0)); open = true; }
                area.lineTo(mapX(x), mapY(y));
                lastX = mapX(x);
            }
            if (open) { area.lineTo(lastX, mapY(0)); area.close(); }
            fillPaint.setColor((graphPalette[0] & 0xFFFFFF) | 0x45000000);
            canvas.drawPath(area, fillPaint);
        }
        if (Double.isFinite(tangentX) && Double.isFinite(tangentSlope)) {
            graphPaint.setColor(graphPalette[1]);
            canvas.drawLine(mapX(viewport.xMin), mapY(tangentY + tangentSlope * (viewport.xMin-tangentX)),
                    mapX(viewport.xMax), mapY(tangentY + tangentSlope * (viewport.xMax-tangentX)), graphPaint);
            if(showAnalysisPoints) canvas.drawCircle(mapX(tangentX), mapY(tangentY), 5*density, markerPaint);
        }
        if (traceEnabled && showAnalysisPoints && Double.isFinite(traceX) && Double.isFinite(traceY)) {
            canvas.drawCircle(mapX(traceX), mapY(traceY), 6*density, markerPaint);
            String label = String.format(Locale.US, "x=%.5g  y=%.5g  f′=%.5g", traceX, traceY, traceSlope);
            labelPaint.setTextAlign(Paint.Align.LEFT);
            if(showLabels) canvas.drawText(label, 12*density, getHeight()-16*density, labelPaint);
        }
    }

    private void requestTrace(float touchX, float touchY, boolean select) {
        if (compiledExpressionRevision != expressionRevision) return;
        if (select) {
            RenderedPlot selected = findManipulatablePlot(touchX, touchY);
            tracePlotIndex = selected == null ? -1 : selected.plotIndex;
        }
        if (tracePlotIndex < 0 || tracePlotIndex >= plots.size()) return;
        PlotDef definition = plots.get(tracePlotIndex);
        WorkerQueue queue = workerQueue;
        if (queue == null) return;
        double x = viewport.xMin + touchX * viewport.xSpan() / Math.max(1, getWidth());
        long serial = ++traceSerial;
        boolean degrees = useDegrees;
        queue.executor.execute(() -> {
            if (serial != traceSerial) return;
            try (MathEngine.CompiledExpression expression = definition.expression.compile()) {
                double y = expression.evaluate(x, 0, 0, definition.parameters, degrees, 0);
                double slope = expression.derivative(x, definition.parameters, degrees);
                mainHandler.post(() -> {
                    if (serial != traceSerial || !traceEnabled) return;
                    traceX = x; traceY = y; traceSlope = slope;
                    if (traceListener != null) traceListener.onTrace(x, y, slope);
                    invalidate();
                });
            } catch (RuntimeException ignored) { /* A live edit may invalidate the trace. */ }
        });
    }

    private void drawGridAndAxes(Canvas canvas) {
        final int width = getWidth();
        final int height = getHeight();
        final double xDistance = viewport.xSpan() * gridTargetPixels / width;
        final AngleTicks angles = angleTicks ? AngleTicks.choose(xDistance, useDegrees) : null;
        final double xStep = angles == null ? niceGridStep(xDistance) : angles.step;
        final double yStep = niceGridStep(viewport.ySpan() * gridTargetPixels / height);
        final float labelPadding = 4.0f * density;
        final Paint.FontMetrics fontMetrics = labelPaint.getFontMetrics();

        float xLabelBaseline;
        if (viewport.yMin <= 0.0 && viewport.yMax >= 0.0) {
            xLabelBaseline = clamp(
                    mapY(0.0) - labelPadding,
                    -fontMetrics.ascent + labelPadding,
                    height - labelPadding);
        } else {
            xLabelBaseline = height - labelPadding;
        }

        double xValue = firstGridValue(viewport.xMin, xStep);
        for (int count = 0;
             count < MAX_GRID_LINES_PER_AXIS && xValue <= viewport.xMax + xStep * 1.0e-9;
             ++count) {
            float x = mapX(xValue);
            if (Math.abs(xValue) > xStep * 1.0e-8) {
                if (showGrid) canvas.drawLine(x, 0.0f, x, height, gridPaint);
                if (showLabels) {
                    String label = angles == null ? formatGridValue(xValue, xStep)
                            : angles.label(Math.round(xValue / xStep));
                    // Cut off by the edge, -10 would read as 0.
                    float half = labelPaint.measureText(label) / 2.0f;
                    if (x >= half && x <= width - half) {
                        labelPaint.setTextAlign(Paint.Align.CENTER);
                        canvas.drawText(label, x, xLabelBaseline, labelPaint);
                    }
                }
            }
            double next = xValue + xStep;
            if (next == xValue) break;
            xValue = next;
        }

        float yLabelX;
        if (viewport.xMin <= 0.0 && viewport.xMax >= 0.0) {
            yLabelX = clamp(mapX(0.0) + labelPadding, labelPadding, width - labelPadding);
        } else {
            yLabelX = labelPadding;
        }
        labelPaint.setTextAlign(Paint.Align.LEFT);
        double yValue = firstGridValue(viewport.yMin, yStep);
        for (int count = 0;
             count < MAX_GRID_LINES_PER_AXIS && yValue <= viewport.yMax + yStep * 1.0e-9;
             ++count) {
            float y = mapY(yValue);
            if (Math.abs(yValue) > yStep * 1.0e-8) {
                if (showGrid) canvas.drawLine(0.0f, y, width, y, gridPaint);
                float baseline = clamp(
                        y - fontMetrics.ascent * 0.35f,
                        -fontMetrics.ascent,
                        height - fontMetrics.descent);
                if (showLabels) {
                    canvas.drawText(formatGridValue(yValue, yStep), yLabelX, baseline, labelPaint);
                }
            }
            double next = yValue + yStep;
            if (next == yValue) break;
            yValue = next;
        }

        if (showAxes && viewport.xMin <= 0.0 && viewport.xMax >= 0.0) {
            float axisX = mapX(0.0);
            canvas.drawLine(axisX, 0.0f, axisX, height, axisPaint);
        }
        if (showAxes && viewport.yMin <= 0.0 && viewport.yMax >= 0.0) {
            float axisY = mapY(0.0);
            canvas.drawLine(0.0f, axisY, width, axisY, axisPaint);
        }
    }

    private void drawCachedGraphs(Canvas canvas) {
        if (renderBatch.plots.isEmpty() || renderBatch.sampleViewport == null
                || renderBatch.width <= 0 || renderBatch.height <= 0) {
            return;
        }

        Viewport source = renderBatch.sampleViewport;
        float scaleX = (float) (source.xSpan() / viewport.xSpan()
                * getWidth() / (double) renderBatch.width);
        float scaleY = (float) (source.ySpan() / viewport.ySpan()
                * getHeight() / (double) renderBatch.height);
        float translateX = (float) ((source.xMin - viewport.xMin)
                / viewport.xSpan() * getWidth());
        float translateY = (float) ((viewport.yMax - source.yMax)
                / viewport.ySpan() * getHeight());
        if (!Float.isFinite(scaleX) || !Float.isFinite(scaleY)
                || !Float.isFinite(translateX) || !Float.isFinite(translateY)
                || scaleX == 0.0f || scaleY == 0.0f) {
            return;
        }

        pathMatrixValues[Matrix.MSCALE_X] = scaleX;
        pathMatrixValues[Matrix.MSKEW_X] = 0.0f;
        pathMatrixValues[Matrix.MTRANS_X] = translateX;
        pathMatrixValues[Matrix.MSKEW_Y] = 0.0f;
        pathMatrixValues[Matrix.MSCALE_Y] = scaleY;
        pathMatrixValues[Matrix.MTRANS_Y] = translateY;
        pathMatrixValues[Matrix.MPERSP_0] = 0.0f;
        pathMatrixValues[Matrix.MPERSP_1] = 0.0f;
        pathMatrixValues[Matrix.MPERSP_2] = 1.0f;
        pathMatrix.setValues(pathMatrixValues);

        float strokeScale = (float) Math.sqrt(Math.abs(scaleX * scaleY));
        graphPaint.setStrokeWidth(graphStrokeWidth / Math.max(0.001f, strokeScale));
        canvas.save();
        canvas.concat(pathMatrix);
        for (RenderedPlot plot : renderBatch.plots) {
            boolean manipulated = plot.plotIndex == directManipulationPlotIndex;
            if (manipulated) {
                float pivotX = (float) ((0.0 - source.xMin)
                        / source.xSpan() * renderBatch.width);
                float translatedY = (float) (-directManipulationYOffset
                        / source.ySpan() * renderBatch.height);
                directManipulationMatrix.reset();
                directManipulationMatrix.setScale(
                        (float) (1.0 / directManipulationXScale), 1f, pivotX, 0f);
                directManipulationMatrix.postTranslate(0f, translatedY);
                canvas.save();
                canvas.concat(directManipulationMatrix);
            }
            if (plot.fillPath != null) {
                fillPaint.setColor((plot.color & 0x00FFFFFF) | 0x42000000);
                canvas.drawPath(plot.fillPath, fillPaint);
            }
            graphPaint.setColor(plot.color);
            if (manipulated) {
                graphPaint.setStrokeWidth(
                        graphStrokeWidth * 1.65f / Math.max(0.001f, strokeScale));
            }
            if (plot.kind != MathEngine.KIND_INEQUALITY_IMPLICIT) {
                canvas.drawPath(plot.path, graphPaint);
            }
            if (manipulated) {
                canvas.restore();
                graphPaint.setStrokeWidth(graphStrokeWidth / Math.max(0.001f, strokeScale));
            }
        }
        canvas.restore();
        graphPaint.setStrokeWidth(graphStrokeWidth);

        if (analysisEnabled && showAnalysisPoints && directManipulationPlotIndex < 0)
            for (GraphAnalysis.Point point : renderBatch.analysisPoints) {
            float x = mapX(point.x);
            float y = mapY(point.y);
            if (x >= 0 && x <= getWidth() && y >= 0 && y <= getHeight()) {
                canvas.drawCircle(x, y, 5.5f * density, markerPaint);
                markerPaint.setStyle(Paint.Style.STROKE);
                markerPaint.setStrokeWidth(2f * density);
                markerPaint.setColor(surfaceColor);
                canvas.drawCircle(x, y, 5.5f * density, markerPaint);
                markerPaint.setStyle(Paint.Style.FILL);
                markerPaint.setColor(axisPaint.getColor());
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(@NonNull MotionEvent event) {
        if (traceEnabled && event.getPointerCount() == 1 && !scaleGestureDetector.isInProgress()) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                requestTrace(event.getX(), event.getY(), action == MotionEvent.ACTION_DOWN);
                return true;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                performClick();
                return true;
            }
        }
        if (event.getActionMasked() == MotionEvent.ACTION_POINTER_DOWN
                && directManipulationActive) {
            finishDirectManipulation();
        }
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            if (getParent() != null) {
                getParent().requestDisallowInterceptTouchEvent(true);
            }
        }
        boolean scaleHandled = scaleGestureDetector.onTouchEvent(event);
        boolean gestureHandled = gestureDetector.onTouchEvent(event);
        if (event.getActionMasked() == MotionEvent.ACTION_UP
                || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
            if (directManipulationActive) {
                finishDirectManipulation();
            }
            if (getParent() != null) {
                getParent().requestDisallowInterceptTouchEvent(false);
            }
            scheduleSampling(true);
        }
        return scaleHandled || gestureHandled || super.onTouchEvent(event);
    }

    @Override
    public boolean performClick() {
        super.performClick();
        return true;
    }

    @Override
    public void onInitializeAccessibilityNodeInfo(@NonNull AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClassName(GraphView.class.getName());
        info.setScrollable(true);
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT);
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT);
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP);
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN);
    }

    @Override
    public boolean performAccessibilityAction(int action, @Nullable Bundle arguments) {
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) {
            zoomForAccessibility(1.0 / 1.5);
            return true;
        }
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
            zoomForAccessibility(1.5);
            return true;
        }
        if (action == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.getId()) {
            panForAccessibility(-0.2, 0.0);
            return true;
        }
        if (action == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.getId()) {
            panForAccessibility(0.2, 0.0);
            return true;
        }
        if (action == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.getId()) {
            panForAccessibility(0.0, 0.2);
            return true;
        }
        if (action == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.getId()) {
            panForAccessibility(0.0, -0.2);
            return true;
        }
        return super.performAccessibilityAction(action, arguments);
    }

    private void zoomForAccessibility(double spanMultiplier) {
        updateViewport(
                viewport.centerX(),
                viewport.centerY(),
                viewport.xSpan() * spanMultiplier,
                viewport.ySpan() * spanMultiplier,
                true);
    }

    private void panForAccessibility(double xFraction, double yFraction) {
        updateViewport(
                viewport.centerX() + viewport.xSpan() * xFraction,
                viewport.centerY() + viewport.ySpan() * yFraction,
                viewport.xSpan(),
                viewport.ySpan(),
                true);
    }

    private final class PanGestureListener extends GestureDetector.SimpleOnGestureListener {
        @Override
        public boolean onDown(@NonNull MotionEvent event) {
            return true;
        }

        @Override
        public boolean onSingleTapUp(@NonNull MotionEvent event) {
            if (!analysisEnabled) return true;
            GraphAnalysis.Point nearest = null;
            float nearestDistanceSquared = Float.MAX_VALUE;
            float hitRadius = 24f * density;
            for (GraphAnalysis.Point point : renderBatch.analysisPoints) {
                float dx = mapX(point.x) - event.getX();
                float dy = mapY(point.y) - event.getY();
                float distanceSquared = dx * dx + dy * dy;
                if (distanceSquared < nearestDistanceSquared
                        && distanceSquared <= hitRadius * hitRadius) {
                    nearest = point;
                    nearestDistanceSquared = distanceSquared;
                }
            }
            if (nearest != null && analysisPointListener != null) {
                analysisPointListener.onAnalysisPoint(nearest.kinds, nearest.x, nearest.y);
                performClick();
            }
            return true;
        }

        @Override
        public void onLongPress(@NonNull MotionEvent event) {
            if (scaleGestureDetector.isInProgress()) return;
            RenderedPlot selected = findManipulatablePlot(event.getX(), event.getY());
            if (selected == null) return;
            directManipulationActive = true;
            directManipulationPlotIndex = selected.plotIndex;
            directManipulationStartX = event.getX();
            directManipulationStartY = event.getY();
            directManipulationXScale = 1.0;
            directManipulationYOffset = 0.0;
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            if (getParent() != null) {
                getParent().requestDisallowInterceptTouchEvent(true);
            }
            if (directManipulationListener != null) {
                directManipulationListener.onManipulationStarted(
                        selected.plotIndex, selected.source);
            }
            invalidate();
        }

        @Override
        public boolean onScroll(
                @Nullable MotionEvent first,
                @NonNull MotionEvent current,
                float distanceX,
                float distanceY) {
            if (scaleGestureDetector.isInProgress() || getWidth() <= 0 || getHeight() <= 0) {
                return false;
            }
            if (directManipulationActive) {
                double horizontalFraction = (current.getX() - directManipulationStartX)
                        / Math.max(1.0, getWidth());
                double rawScale = clamp(
                        Math.pow(4.0, horizontalFraction), 0.1, 10.0);
                directManipulationXScale = snapToStep(rawScale, 0.5, 0.07);
                double rawOffset = (directManipulationStartY - current.getY())
                        * viewport.ySpan() / Math.max(1.0, getHeight());
                double offsetTolerance = Math.max(
                        0.06, viewport.ySpan() / Math.max(1.0, getHeight()) * 6.0);
                directManipulationYOffset = snapToStep(
                        rawOffset, 0.5, offsetTolerance);
                if (directManipulationListener != null) {
                    directManipulationListener.onManipulationChanged(
                            directManipulationPlotIndex,
                            directManipulationXScale,
                            directManipulationYOffset,
                            false);
                }
                invalidate();
                return true;
            }
            double centerX = viewport.centerX()
                    + distanceX * viewport.xSpan() / getWidth();
            double centerY = viewport.centerY()
                    - distanceY * viewport.ySpan() / getHeight();
            updateViewport(centerX, centerY, viewport.xSpan(), viewport.ySpan(), false);
            return true;
        }
    }

    private void finishDirectManipulation() {
        directManipulationActive = false;
        if (directManipulationListener != null) {
            directManipulationListener.onManipulationChanged(
                    directManipulationPlotIndex,
                    directManipulationXScale,
                    directManipulationYOffset,
                    true);
        } else {
            directManipulationPlotIndex = -1;
        }
        invalidate();
    }

    @Nullable
    private RenderedPlot findManipulatablePlot(float touchX, float touchY) {
        float maximumDistance = 22f * density;
        float bestDistanceSquared = maximumDistance * maximumDistance;
        RenderedPlot best = null;
        for (RenderedPlot plot : renderBatch.plots) {
            if (plot.kind != MathEngine.KIND_EXPLICIT) continue;
            float previousX = 0f;
            float previousY = 0f;
            boolean hasPrevious = false;
            for (int index = 0; index + 1 < plot.points.length; index += 2) {
                float worldX = plot.points[index];
                float worldY = plot.points[index + 1];
                if (!Float.isFinite(worldX) || !Float.isFinite(worldY)) {
                    hasPrevious = false;
                    continue;
                }
                float x = mapX(worldX);
                float y = mapY(worldY);
                if (!Float.isFinite(x) || !Float.isFinite(y)) {
                    hasPrevious = false;
                    continue;
                }
                if (hasPrevious) {
                    float distanceSquared = pointToSegmentDistanceSquared(
                            touchX, touchY, previousX, previousY, x, y);
                    if (distanceSquared < bestDistanceSquared) {
                        bestDistanceSquared = distanceSquared;
                        best = plot;
                    }
                }
                previousX = x;
                previousY = y;
                hasPrevious = true;
            }
        }
        return best;
    }

    private static float pointToSegmentDistanceSquared(
            float px, float py, float x0, float y0, float x1, float y1) {
        float dx = x1 - x0;
        float dy = y1 - y0;
        float lengthSquared = dx * dx + dy * dy;
        if (lengthSquared <= 1.0e-8f) {
            float pointDx = px - x0;
            float pointDy = py - y0;
            return pointDx * pointDx + pointDy * pointDy;
        }
        float fraction = ((px - x0) * dx + (py - y0) * dy) / lengthSquared;
        fraction = clamp(fraction, 0f, 1f);
        float nearestX = x0 + fraction * dx;
        float nearestY = y0 + fraction * dy;
        float pointDx = px - nearestX;
        float pointDy = py - nearestY;
        return pointDx * pointDx + pointDy * pointDy;
    }

    private static double snapToStep(double value, double step, double tolerance) {
        double snapped = Math.rint(value / step) * step;
        return Math.abs(value - snapped) <= tolerance ? snapped : value;
    }

    private final class ScaleListener extends ScaleGestureDetector.SimpleOnScaleGestureListener {
        @Override
        public boolean onScale(@NonNull ScaleGestureDetector detector) {
            if (getWidth() <= 0 || getHeight() <= 0) {
                return false;
            }
            double scaleFactor = detector.getScaleFactor();
            if (!Double.isFinite(scaleFactor) || scaleFactor <= 0.0) {
                return false;
            }

            double focusFractionX = clamp(detector.getFocusX() / getWidth(), 0.0, 1.0);
            double focusFractionY = clamp(detector.getFocusY() / getHeight(), 0.0, 1.0);
            double focusGraphX = viewport.xMin + focusFractionX * viewport.xSpan();
            double focusGraphY = viewport.yMax - focusFractionY * viewport.ySpan();
            double requestedXSpan = viewport.xSpan() / scaleFactor;
            double requestedYSpan = viewport.ySpan() / scaleFactor;

            double xSpan = constrainedSpan(requestedXSpan, focusGraphX);
            double ySpan = constrainedSpan(requestedYSpan, focusGraphY);
            // Keep the proportions of the axes when one of them reaches a limit.
            double xRatio = xSpan / viewport.xSpan();
            double yRatio = ySpan / viewport.ySpan();
            double appliedScale = scaleFactor >= 1.0
                    ? Math.max(xRatio, yRatio)
                    : Math.min(xRatio, yRatio);
            xSpan = viewport.xSpan() * appliedScale;
            ySpan = viewport.ySpan() * appliedScale;

            double xMin = focusGraphX - focusFractionX * xSpan;
            double yMax = focusGraphY + focusFractionY * ySpan;
            updateViewport(
                    xMin + xSpan * 0.5,
                    yMax - ySpan * 0.5,
                    xSpan,
                    ySpan,
                    false);
            return true;
        }
    }

    private void updateViewport(
            double requestedCenterX,
            double requestedCenterY,
            double requestedXSpan,
            double requestedYSpan,
            boolean sampleImmediately) {
        if (!Double.isFinite(requestedCenterX) || !Double.isFinite(requestedCenterY)
                || !Double.isFinite(requestedXSpan) || !Double.isFinite(requestedYSpan)) {
            return;
        }
        double xSpan = constrainedSpan(requestedXSpan, requestedCenterX);
        double ySpan = constrainedSpan(requestedYSpan, requestedCenterY);
        double centerX = constrainedCenter(requestedCenterX, xSpan);
        double centerY = constrainedCenter(requestedCenterY, ySpan);
        Viewport next = new Viewport(
                centerX - xSpan * 0.5,
                centerX + xSpan * 0.5,
                centerY - ySpan * 0.5,
                centerY + ySpan * 0.5);
        if (viewport.nearlyEquals(next)) {
            return;
        }
        viewport = next;
        ++viewportRevision;
        WorkerQueue queue = workerQueue;
        if (queue != null) {
            cancelActiveSampling(queue);
        }
        invalidate();
        scheduleSampling(sampleImmediately);
    }

    private static double constrainedSpan(double requested, double center) {
        double magnitude = Math.min(WORLD_LIMIT, Math.max(1.0, Math.abs(center)));
        double floatPrecisionFloor = Math.ulp((float) magnitude) * 16.0;
        double minimum = Math.max(MIN_WORLD_SPAN, floatPrecisionFloor);
        return clamp(requested, minimum, MAX_WORLD_SPAN);
    }

    private static double constrainedCenter(double requestedCenter, double span) {
        double halfSpan = Math.min(WORLD_LIMIT, span * 0.5);
        return clamp(requestedCenter, -WORLD_LIMIT + halfSpan, WORLD_LIMIT - halfSpan);
    }

    private void scheduleSampling(boolean immediate) {
        if (!attached || compiledExpressionRevision != expressionRevision
                || compiledPlots.isEmpty() || getWidth() <= 0 || getHeight() <= 0) {
            return;
        }
        if (immediate) {
            removeCallbacks(samplingDispatch);
            sampleDispatchPosted = false;
            enqueueSamplingNow();
        } else if (!sampleDispatchPosted) {
            sampleDispatchPosted = true;
            postDelayed(samplingDispatch, SAMPLE_THROTTLE_MS);
        }
    }

    private void enqueueSamplingNow() {
        WorkerQueue queue = workerQueue;
        if (!attached || queue == null || compiledExpressionRevision != expressionRevision
                || compiledPlots.isEmpty() || getWidth() <= 0 || getHeight() <= 0) {
            return;
        }
        Viewport sampleViewport = viewport.expanded(OVERSCAN_FRACTION);
        long serial = ++samplingSerial;
        cancelActiveSampling(queue);
        SampleRequest request = new SampleRequest(
                expressionRevision,
                viewportRevision,
                serial,
                new ArrayList<>(compiledPlots),
                sampleViewport,
                getWidth(),
                getHeight(),
                samplingResolution(getWidth()),
                useDegrees,
                analysisEnabled,
                plots.size());
        queue.pendingSample.set(request);
        scheduleSamplingDrain(queue);
    }

    private void scheduleSamplingDrain(WorkerQueue queue) {
        if (!queue.drainScheduled.compareAndSet(false, true)) {
            return;
        }
        try {
            queue.executor.execute(() -> drainOneSamplingRequest(queue));
        } catch (RejectedExecutionException ignored) {
            queue.drainScheduled.set(false);
        }
    }

    private void drainOneSamplingRequest(WorkerQueue queue) {
        try {
            SampleRequest request = queue.pendingSample.getAndSet(null);
            if (request != null) {
                SampleOutcome outcome = samplePlots(request, queue);
                // View.post() retains callbacks until a detached view is reattached. The main
                // handler always runs, allowing stale native resources/results to be released.
                mainHandler.post(() -> applySampleOutcome(request, outcome));
            }
        } finally {
            queue.drainScheduled.set(false);
            if (queue.pendingSample.get() != null && !queue.executor.isShutdown()) {
                scheduleSamplingDrain(queue);
            }
        }
    }

    private void applySampleOutcome(SampleRequest request, SampleOutcome outcome) {
        if (!attached || request.expressionRevision != expressionRevision
                || request.viewportRevision != viewportRevision
                || request.samplingSerial != samplingSerial
                || request.analysisEnabled != analysisEnabled) {
            return;
        }
        renderBatch = outcome.batch;
        reportErrors(outcome.errors);
        invalidate();
        if (calculationListener != null) calculationListener.run();
    }

    private void submitCompilation(long revision, List<PlotDef> sourcePlots) {
        WorkerQueue queue = ensureWorkerQueue();
        if (queue == null) {
            return;
        }
        List<PlotDef> plotSnapshot = new ArrayList<>(sourcePlots);
        Viewport displayViewport = viewport;
        Viewport sampleViewport = displayViewport.expanded(OVERSCAN_FRACTION);
        long sampledViewportRevision = viewportRevision;
        int width = getWidth();
        int height = getHeight();
        int resolution = samplingResolution(width);
        long compileSamplingSerial = samplingSerial;
        boolean compilationAnalysisEnabled = analysisEnabled;

        try {
            queue.executor.execute(() -> {
                if (!isCompilationCurrent(revision)) return;
                List<CompiledPlot> newlyCompiled = new ArrayList<>(plotSnapshot.size());
                String[] errors = new String[plotSnapshot.size()];
                for (int index = 0; index < plotSnapshot.size(); ++index) {
                    if (Thread.currentThread().isInterrupted()
                            || !isCompilationCurrent(revision)) {
                        closePlots(newlyCompiled);
                        return;
                    }
                    PlotDef plotDef = plotSnapshot.get(index);
                    try {
                        newlyCompiled.add(new CompiledPlot(
                                plotDef.expression.source,
                                plotDef.color,
                                plotDef.parameters,
                                plotDef.expression.compile(), index));
                    } catch (RuntimeException exception) {
                        errors[index] = ErrorText.describe(getContext(), exception);
                    }
                }

                SampleOutcome outcome;
                if (width > 0 && height > 0 && !newlyCompiled.isEmpty()) {
                    SampleRequest request = new SampleRequest(
                            revision,
                            sampledViewportRevision,
                            compileSamplingSerial,
                            newlyCompiled,
                            sampleViewport,
                            width,
                            height,
                            resolution,
                            useDegrees,
                            compilationAnalysisEnabled,
                            plotSnapshot.size());
                    outcome = samplePlots(request, queue);
                } else {
                    outcome = new SampleOutcome(RenderBatch.empty(), new String[0]);
                }
                if (!isCompilationCurrent(revision)) {
                    closePlots(newlyCompiled);
                    return;
                }
                CompileOutcome compileOutcome = new CompileOutcome(
                        newlyCompiled,
                        outcome.batch,
                        errors,
                        outcome.errors,
                        sampledViewportRevision,
                        compilationAnalysisEnabled);
                mainHandler.post(() -> applyCompileOutcome(revision, compileOutcome));
            });
        } catch (RejectedExecutionException ignored) {
            // The view detached between scheduling and submission.
        }
    }

    private void applyCompileOutcome(long revision, CompileOutcome outcome) {
        if (!attached || revision != expressionRevision) {
            closePlots(outcome.plots);
            return;
        }
        closePlots(compiledPlots);
        compiledPlots = Collections.unmodifiableList(new ArrayList<>(outcome.plots));
        compiledExpressionRevision = revision;
        compileErrors = outcome.compileErrors;
        renderBatch = outcome.batch;
        if (!directManipulationActive) {
            directManipulationPlotIndex = -1;
            directManipulationXScale = 1.0;
            directManipulationYOffset = 0.0;
        }
        reportErrors(outcome.sampleErrors);
        invalidate();

        if (outcome.sampledViewportRevision != viewportRevision
                || outcome.analysisEnabled != analysisEnabled
                || outcome.batch.width <= 0
                || outcome.batch.height <= 0) {
            scheduleSampling(true);
        }
    }

    @NonNull
    private SampleOutcome samplePlots(SampleRequest request, WorkerQueue queue) {
        List<RenderedPlot> rendered = new ArrayList<>(request.plots.size());
        List<GraphAnalysis.Curve> curves = new ArrayList<>(request.plots.size());
        String[] errors = new String[request.plotCount];
        queue.activeSample.set(request);
        try {
            if (!isSamplingRequestCurrent(request)) {
                return new SampleOutcome(RenderBatch.empty(), errors);
            }
            for (int plotIndex = 0; plotIndex < request.plots.size(); ++plotIndex) {
                if (!isSamplingRequestCurrent(request)) break;
                CompiledPlot plot = request.plots.get(plotIndex);
                try {
                    float[] points = plot.expression.generatePointsAtEpoch(
                            request.sampleViewport.xMin,
                            request.sampleViewport.xMax,
                            request.sampleViewport.yMin,
                            request.sampleViewport.yMax,
                            request.resolution,
                            request.height / (double) request.width,
                            request.cancellationEpochs[plotIndex],
                            plot.parameters,
                            request.useDegrees);
                    if (points.length > MAX_PATH_FLOATS) {
                        throw new UserException(R.string.engine_error_contour);
                    }
                    int kind = plot.expression.getKind();
                    PathPair paths = buildPaths(points, request, kind);
                    rendered.add(new RenderedPlot(
                            paths.stroke, paths.fill, plot.color, kind, points,
                            plot.sourceIndex, plot.source));
                    if (kind == MathEngine.KIND_EXPLICIT) {
                        curves.add(new GraphAnalysis.Curve(points, x -> plot.expression.evaluate(
                                x, 0.0, 0.0, plot.parameters, request.useDegrees, 0)));
                    }
                } catch (RuntimeException exception) {
                    if (isCancellation(exception)) {
                        break;
                    }
                    errors[plot.sourceIndex] = ErrorText.describe(getContext(), exception);
                }
            }
        } finally {
            queue.activeSample.compareAndSet(request, null);
        }
        List<GraphAnalysis.Point> analysisPoints = Collections.emptyList();
        if (request.analysisEnabled && isSamplingRequestCurrent(request)) {
            try {
                analysisPoints = GraphAnalysis.analyze(curves,
                        request.sampleViewport.xMin, request.sampleViewport.xMax,
                        request.sampleViewport.yMin, request.sampleViewport.yMax);
            } catch (IllegalStateException closed) {
                // Newer plots have replaced these and closed them; this result is not shown.
            }
        }
        RenderBatch batch = new RenderBatch(
                Collections.unmodifiableList(rendered),
                Collections.unmodifiableList(analysisPoints),
                request.sampleViewport,
                request.width,
                request.height);
        return new SampleOutcome(batch, errors);
    }

    private boolean isCompilationCurrent(long revision) {
        return attached && revision == expressionRevision;
    }

    private boolean isSamplingRequestCurrent(SampleRequest request) {
        return attached
                && request.expressionRevision == expressionRevision
                && request.viewportRevision == viewportRevision
                && request.samplingSerial == samplingSerial;
    }

    private static boolean isCancellation(RuntimeException exception) {
        return exception instanceof ExpressionException
                && ((ExpressionException) exception).getCode() == ExpressionException.CANCELLED;
    }

    private static void cancelActiveSampling(WorkerQueue queue) {
        SampleRequest active = queue.activeSample.get();
        if (active == null) return;
        for (CompiledPlot plot : active.plots) {
            plot.expression.cancelPendingGeneration();
        }
    }

    @NonNull
    private PathPair buildPaths(float[] points, SampleRequest request, int kind) {
        Path path = new Path();
        boolean explicitFill = kind == MathEngine.KIND_INEQUALITY_ABOVE
                || kind == MathEngine.KIND_INEQUALITY_BELOW;
        boolean implicitFill = kind == MathEngine.KIND_INEQUALITY_IMPLICIT;
        Path fill = explicitFill ? new Path() : (implicitFill ? path : null);
        boolean pathStarted = false;
        boolean fillStarted = false;
        float firstFillX = 0f;
        float lastFillX = 0f;
        float fillEdge = kind == MathEngine.KIND_INEQUALITY_ABOVE ? 0f : request.height;
        for (int index = 0; index + 1 < points.length; index += 2) {
            if ((index & 2_047) == 0
                    && (Thread.currentThread().isInterrupted()
                    || !isSamplingRequestCurrent(request))) {
                break;
            }
            float graphX = points[index];
            float graphY = points[index + 1];
            if (!Float.isFinite(graphX) || !Float.isFinite(graphY)) {
                if (explicitFill && fillStarted) {
                    fill.lineTo(lastFillX, fillEdge);
                    fill.lineTo(firstFillX, fillEdge);
                    fill.close();
                    fillStarted = false;
                }
                pathStarted = false;
                continue;
            }
            float pixelX = (float) ((graphX - request.sampleViewport.xMin)
                    / request.sampleViewport.xSpan() * request.width);
            float pixelY = (float) ((request.sampleViewport.yMax - graphY)
                    / request.sampleViewport.ySpan() * request.height);
            if (!Float.isFinite(pixelX) || !Float.isFinite(pixelY)) {
                if (explicitFill && fillStarted) {
                    fill.lineTo(lastFillX, fillEdge);
                    fill.lineTo(firstFillX, fillEdge);
                    fill.close();
                    fillStarted = false;
                }
                pathStarted = false;
                continue;
            }
            if (pathStarted) {
                path.lineTo(pixelX, pixelY);
            } else {
                path.moveTo(pixelX, pixelY);
                pathStarted = true;
            }
            if (explicitFill) {
                if (!fillStarted) {
                    fill.moveTo(pixelX, pixelY);
                    firstFillX = pixelX;
                    fillStarted = true;
                } else {
                    fill.lineTo(pixelX, pixelY);
                }
                lastFillX = pixelX;
            }
        }
        if (explicitFill && fillStarted) {
            fill.lineTo(lastFillX, fillEdge);
            fill.lineTo(firstFillX, fillEdge);
            fill.close();
        }
        return new PathPair(path, fill);
    }

    private static final class PathPair {
        final Path stroke;
        @Nullable final Path fill;

        PathPair(Path stroke, @Nullable Path fill) {
            this.stroke = stroke;
            this.fill = fill;
        }
    }

    @Nullable
    private WorkerQueue ensureWorkerQueue() {
        if (!attached) {
            return null;
        }
        if (workerQueue == null || workerQueue.executor.isShutdown()) {
            ThreadFactory threadFactory = runnable -> {
                Thread thread = new Thread(runnable, "OmniMath-GraphWorker");
                thread.setPriority(Thread.NORM_PRIORITY);
                return thread;
            };
            workerQueue = new WorkerQueue(Executors.newSingleThreadExecutor(threadFactory));
        }
        return workerQueue;
    }

    /** Combines errors found while sampling with those from compiling the current plots. */
    private void reportErrors(String[] sampleErrors) {
        String[] errors = compileErrors.clone();
        for (int i = 0; i < errors.length && i < sampleErrors.length; ++i) {
            if (errors[i] == null) errors[i] = sampleErrors[i];
        }
        if (Arrays.equals(lastReportedErrors, errors)) return;
        lastReportedErrors = errors;
        if (errorListener != null) errorListener.onGraphErrors(errors.clone());
    }

    private static void closePlots(List<CompiledPlot> plots) {
        for (CompiledPlot plot : plots) {
            plot.expression.close();
        }
    }

    private static int samplingResolution(int width) {
        if (width <= 0) return MIN_SAMPLES;
        return Math.max(MIN_SAMPLES, Math.min(MAX_SAMPLES,
                Math.round(width * SAMPLES_PER_PIXEL)));
    }

    private float mapX(double x) {
        return (float) ((x - viewport.xMin) / viewport.xSpan() * getWidth());
    }

    private float mapY(double y) {
        return (float) ((viewport.yMax - y) / viewport.ySpan() * getHeight());
    }

    private static double firstGridValue(double minimum, double step) {
        return Math.ceil(minimum / step - 1.0e-12) * step;
    }

    private static double niceGridStep(double rawStep) {
        if (!Double.isFinite(rawStep) || rawStep <= 0.0) return 1.0;
        double power = Math.pow(10.0, Math.floor(Math.log10(rawStep)));
        double fraction = rawStep / power;
        double multiplier;
        if (fraction <= 1.0) {
            multiplier = 1.0;
        } else if (fraction <= 2.0) {
            multiplier = 2.0;
        } else if (fraction <= 5.0) {
            multiplier = 5.0;
        } else {
            multiplier = 10.0;
        }
        return multiplier * power;
    }

    @NonNull
    private String formatGridValue(double value, double step) {
        if (Math.abs(value) < step * 1.0e-8) value = 0.0;
        double absolute = Math.abs(value);
        if (absolute >= 100_000.0 || (absolute > 0.0 && absolute < 0.0001)) {
            return scientificNumberFormat.format(value);
        }
        int decimals = step >= 1.0
                ? 0
                : Math.min(9, Math.max(0, (int) Math.ceil(-Math.log10(step))));
        normalNumberFormat.setMaximumFractionDigits(decimals);
        normalNumberFormat.setMinimumFractionDigits(0);
        return normalNumberFormat.format(value);
    }

    @ColorInt
    private static int rotateHue(@ColorInt int color, float degrees) {
        float[] hsv = new float[3];
        Color.colorToHSV(color, hsv);
        hsv[0] = (hsv[0] + degrees) % 360.0f;
        hsv[1] = Math.max(0.48f, hsv[1]);
        return Color.HSVToColor(Color.alpha(color), hsv);
    }

    private static boolean isMainThread() {
        return Looper.myLooper() == Looper.getMainLooper();
    }

    private static float clamp(float value, float minimum, float maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    private static double clamp(double value, double minimum, double maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    private static final class Viewport {
        final double xMin;
        final double xMax;
        final double yMin;
        final double yMax;

        Viewport(double xMin, double xMax, double yMin, double yMax) {
            this.xMin = xMin;
            this.xMax = xMax;
            this.yMin = yMin;
            this.yMax = yMax;
        }

        double xSpan() { return xMax - xMin; }
        double ySpan() { return yMax - yMin; }
        double centerX() { return xMin + xSpan() * 0.5; }
        double centerY() { return yMin + ySpan() * 0.5; }

        Viewport expanded(double fraction) {
            double xMargin = xSpan() * fraction;
            double yMargin = ySpan() * fraction;
            return new Viewport(
                    xMin - xMargin,
                    xMax + xMargin,
                    yMin - yMargin,
                    yMax + yMargin);
        }

        boolean nearlyEquals(Viewport other) {
            double toleranceX = Math.max(1.0e-12, xSpan() * 1.0e-12);
            double toleranceY = Math.max(1.0e-12, ySpan() * 1.0e-12);
            return Math.abs(xMin - other.xMin) <= toleranceX
                    && Math.abs(xMax - other.xMax) <= toleranceX
                    && Math.abs(yMin - other.yMin) <= toleranceY
                    && Math.abs(yMax - other.yMax) <= toleranceY;
        }
    }

    public static final class PlotDef {
        final Expression expression;
        @ColorInt final int color;
        final double[] parameters;

        PlotDef(@NonNull Expression expression, @ColorInt int color,
                @NonNull double[] parameters) {
            this.expression = expression;
            this.color = color;
            this.parameters = parameters.clone();
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (o == null || getClass() != o.getClass()) return false;
            PlotDef plotDef = (PlotDef) o;
            return color == plotDef.color && expression.equals(plotDef.expression)
                    && Arrays.equals(parameters, plotDef.parameters);
        }

        @Override
        public int hashCode() {
            return 31 * Objects.hash(expression, color) + Arrays.hashCode(parameters);
        }
    }

    private static final class CompiledPlot {
        final String source;
        final int color;
        final double[] parameters;
        final MathEngine.CompiledExpression expression;
        final int sourceIndex;

        CompiledPlot(
                String source, int color, double[] parameters,
                MathEngine.CompiledExpression expression, int sourceIndex) {
            this.source = source;
            this.color = color;
            this.parameters = parameters.clone();
            this.expression = expression;
            this.sourceIndex = sourceIndex;
        }
    }

    private static final class RenderedPlot {
        final Path path;
        @Nullable final Path fillPath;
        final int color;
        final int kind;
        final float[] points;
        final int plotIndex;
        final String source;

        RenderedPlot(
                Path path, @Nullable Path fillPath, int color, int kind, float[] points,
                int plotIndex, String source) {
            this.path = path;
            this.fillPath = fillPath;
            this.color = color;
            this.kind = kind;
            this.points = points;
            this.plotIndex = plotIndex;
            this.source = source;
        }
    }

    private static final class RenderBatch {
        final List<RenderedPlot> plots;
        final List<GraphAnalysis.Point> analysisPoints;
        @Nullable final Viewport sampleViewport;
        final int width;
        final int height;

        RenderBatch(
                List<RenderedPlot> plots,
                List<GraphAnalysis.Point> analysisPoints,
                @Nullable Viewport sampleViewport,
                int width,
                int height) {
            this.plots = plots;
            this.analysisPoints = analysisPoints;
            this.sampleViewport = sampleViewport;
            this.width = width;
            this.height = height;
        }

        static RenderBatch empty() {
            return new RenderBatch(
                    Collections.emptyList(), Collections.emptyList(), null, 0, 0);
        }
    }

    private static final class SampleRequest {
        final long expressionRevision;
        final long viewportRevision;
        final long samplingSerial;
        final List<CompiledPlot> plots;
        final long[] cancellationEpochs;
        final Viewport sampleViewport;
        final int width;
        final int height;
        final int resolution;
        final boolean useDegrees;
        final boolean analysisEnabled;
        /** Number of requested plots, including those that did not compile. */
        final int plotCount;

        SampleRequest(
                long expressionRevision,
                long viewportRevision,
                long samplingSerial,
                List<CompiledPlot> plots,
                Viewport sampleViewport,
                int width,
                int height,
                int resolution,
                boolean useDegrees,
                boolean analysisEnabled,
                int plotCount) {
            this.expressionRevision = expressionRevision;
            this.viewportRevision = viewportRevision;
            this.samplingSerial = samplingSerial;
            this.plots = plots;
            this.width = width;
            this.height = height;
            this.resolution = resolution;
            this.useDegrees = useDegrees;
            this.analysisEnabled = analysisEnabled;
            this.plotCount = plotCount;
            this.cancellationEpochs = new long[plots.size()];
            for (int index = 0; index < plots.size(); ++index) {
                this.cancellationEpochs[index] =
                        plots.get(index).expression.getCancellationEpoch();
            }
            this.sampleViewport = sampleViewport;
        }
    }

    private static final class SampleOutcome {
        final RenderBatch batch;
        final String[] errors;

        SampleOutcome(RenderBatch batch, String[] errors) {
            this.batch = batch;
            this.errors = errors;
        }
    }

    private static final class CompileOutcome {
        final List<CompiledPlot> plots;
        final RenderBatch batch;
        final String[] compileErrors;
        final String[] sampleErrors;
        final long sampledViewportRevision;
        final boolean analysisEnabled;

        CompileOutcome(
                List<CompiledPlot> plots,
                RenderBatch batch,
                String[] compileErrors,
                String[] sampleErrors,
                long sampledViewportRevision,
                boolean analysisEnabled) {
            this.plots = plots;
            this.batch = batch;
            this.compileErrors = compileErrors;
            this.sampleErrors = sampleErrors;
            this.sampledViewportRevision = sampledViewportRevision;
            this.analysisEnabled = analysisEnabled;
        }
    }

    private static final class WorkerQueue {
        final ExecutorService executor;
        final AtomicReference<SampleRequest> pendingSample = new AtomicReference<>();
        final AtomicReference<SampleRequest> activeSample = new AtomicReference<>();
        final AtomicBoolean drainScheduled = new AtomicBoolean();

        WorkerQueue(ExecutorService executor) {
            this.executor = executor;
        }
    }
}
