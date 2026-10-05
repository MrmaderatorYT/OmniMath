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

    private final Runnable samplingDispatch = () -> {
        sampleDispatchPosted = false;
        enqueueSamplingNow();
    };

    private Viewport viewport = new Viewport(-10.0, 10.0, -10.0, 10.0);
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
    @Nullable private String compileError;
    @Nullable private String lastReportedError;
    @Nullable private OnGraphErrorListener errorListener;
    @Nullable private OnAnalysisPointListener analysisPointListener;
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
                this, com.google.android.material.R.attr.colorPrimary, 0xFF415F91);
        @ColorInt int secondary = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorSecondary, 0xFF565F71);
        @ColorInt int tertiary = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorTertiary, 0xFF705575);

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

        graphPalette = new int[] {
                primary,
                tertiary,
                secondary,
                rotateHue(primary, 52.0f),
                rotateHue(tertiary, 74.0f),
                rotateHue(primary, 152.0f),
                rotateHue(secondary, 218.0f),
                rotateHue(tertiary, 286.0f)
        };

        normalNumberFormat.setGroupingUsed(false);
        scientificNumberFormat.setGroupingUsed(false);
        gestureDetector = new GestureDetector(context, new PanGestureListener());
        gestureDetector.setIsLongpressEnabled(true);
        scaleGestureDetector = new ScaleGestureDetector(context, new ScaleListener());
        setFocusable(true);
        setClickable(false);
    }

    /** Receives parser or sampler errors. A {@code null} value clears the current error. */
    public interface OnGraphErrorListener {
        void onGraphError(@Nullable String message);
    }

    public interface OnAnalysisPointListener {
        void onAnalysisPoint(@NonNull String label, double x, double y);
    }

    public interface OnDirectManipulationListener {
        void onManipulationStarted(int plotIndex, @NonNull String source);

        void onManipulationChanged(
                int plotIndex, double xScale, double yOffset, boolean finished);
    }

    public void setOnAnalysisPointListener(@Nullable OnAnalysisPointListener listener) {
        analysisPointListener = listener;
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
            listener.onGraphError(lastReportedError);
        }
    }

    /** Replaces all plotted expressions. Null expressions or definitions are ignored. */
    public void setPlots(@NonNull List<PlotDef> requestedPlots) {
        Objects.requireNonNull(requestedPlots, "requestedPlots");
        if (!isMainThread()) {
            List<PlotDef> copy = new ArrayList<>(requestedPlots);
            post(() -> setPlots(copy));
            return;
        }

        List<PlotDef> normalized = normalizePlots(requestedPlots);
        if (normalized.size() > MAX_PLOTS) {
            reportError("A maximum of " + MAX_PLOTS + " simultaneous graphs is supported");
            return;
        }
        if (normalized.equals(plots)) {
            if (compiledExpressionRevision == expressionRevision) {
                scheduleSampling(true);
            }
            if (Objects.equals(lastReportedError, compileError)) {
                if (errorListener != null) errorListener.onGraphError(compileError);
            } else {
                reportError(compileError);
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
        compileError = null;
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
            reportError(null);
            invalidate();
            return;
        }
        if (attached) {
            submitCompilation(expressionRevision, normalized);
        }
    }

    public void clearPlots() {
        setPlots(Collections.emptyList());
    }

    @NonNull
    public List<PlotDef> getPlots() {
        return new ArrayList<>(plots);
    }

    public void setUseDegrees(boolean useDegrees) {
        if (this.useDegrees != useDegrees) {
            this.useDegrees = useDegrees;
            scheduleSampling(true);
        }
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
        updateViewport(0.0, 0.0, DEFAULT_X_SPAN, ySpan, true);
    }

    /** Returns {@code xmin, xmax, ymin, ymax} for state persistence or viewport tooling. */
    @NonNull
    public double[] getViewportBounds() {
        return new double[] {viewport.xMin, viewport.xMax, viewport.yMin, viewport.yMax};
    }

    /** Restores a finite viewport; limits and equal-axis behavior remain enforced. */
    public void setViewportBounds(double xMin, double xMax, double yMin, double yMax) {
        if (!isMainThread()) {
            post(() -> setViewportBounds(xMin, xMax, yMin, yMax));
            return;
        }
        if (!Double.isFinite(xMin) || !Double.isFinite(xMax)
                || !Double.isFinite(yMin) || !Double.isFinite(yMax)
                || xMin >= xMax || yMin >= yMax) {
            throw new IllegalArgumentException("Viewport bounds must be finite and increasing");
        }
        double xSpan = xMax - xMin;
        double ySpan = getWidth() > 0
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
        double ySpan = viewport.xSpan() * height / (double) width;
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
        drawCachedGraphs(canvas);
        drawStudyOverlay(canvas);
        canvas.restore();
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
            try (MathEngine.CompiledExpression expression = MathEngine.compile(definition.expression)) {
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
        final double xStep = niceGridStep(viewport.xSpan() * gridTargetPixels / width);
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
                    String label = formatGridValue(xValue, xStep);
                    labelPaint.setTextAlign(Paint.Align.CENTER);
                    canvas.drawText(label, x, xLabelBaseline, labelPaint);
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
            for (AnalysisPoint point : renderBatch.analysisPoints) {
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
            AnalysisPoint nearest = null;
            float nearestDistanceSquared = Float.MAX_VALUE;
            float hitRadius = 24f * density;
            for (AnalysisPoint point : renderBatch.analysisPoints) {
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
                analysisPointListener.onAnalysisPoint(nearest.label, nearest.x, nearest.y);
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
            // Maintain one graph-unit scale in both directions when one axis reaches a limit.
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
                analysisEnabled);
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
        reportError(compileError != null ? compileError : outcome.error);
        invalidate();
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
                String firstError = null;
                for (int index = 0; index < plotSnapshot.size(); ++index) {
                    if (Thread.currentThread().isInterrupted()
                            || !isCompilationCurrent(revision)) {
                        closePlots(newlyCompiled);
                        return;
                    }
                    PlotDef plotDef = plotSnapshot.get(index);
                    try {
                        newlyCompiled.add(new CompiledPlot(
                                plotDef.expression,
                                plotDef.color,
                                plotDef.parameters,
                                MathEngine.compile(plotDef.expression), index));
                    } catch (RuntimeException exception) {
                        if (firstError == null) {
                            firstError = describeError(plotDef.expression, exception);
                        }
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
                            compilationAnalysisEnabled);
                    outcome = samplePlots(request, queue);
                } else {
                    outcome = new SampleOutcome(RenderBatch.empty(), null);
                }
                if (!isCompilationCurrent(revision)) {
                    closePlots(newlyCompiled);
                    return;
                }
                CompileOutcome compileOutcome = new CompileOutcome(
                        newlyCompiled,
                        outcome.batch,
                        firstError,
                        outcome.error,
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
        compileError = outcome.compileError;
        renderBatch = outcome.batch;
        if (!directManipulationActive) {
            directManipulationPlotIndex = -1;
            directManipulationXScale = 1.0;
            directManipulationYOffset = 0.0;
        }
        reportError(compileError != null ? compileError : outcome.sampleError);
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
        String firstError = null;
        queue.activeSample.set(request);
        try {
            if (!isSamplingRequestCurrent(request)) {
                return new SampleOutcome(RenderBatch.empty(), null);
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
                            request.cancellationEpochs[plotIndex],
                            plot.parameters,
                            request.useDegrees);
                    if (points.length > MAX_PATH_FLOATS) {
                        throw new IllegalStateException(
                                "Generated graph exceeds the safe path complexity budget");
                    }
                    int kind = plot.expression.getKind();
                    PathPair paths = buildPaths(points, request, kind);
                    rendered.add(new RenderedPlot(
                            paths.stroke, paths.fill, plot.color, kind, points,
                            plot.sourceIndex, plot.source));
                } catch (RuntimeException exception) {
                    if (isCancellation(exception)) {
                        break;
                    }
                    if (firstError == null) {
                        firstError = describeError(plot.source, exception);
                    }
                }
            }
        } finally {
            queue.activeSample.compareAndSet(request, null);
        }
        List<AnalysisPoint> analysisPoints = request.analysisEnabled
                ? analyzePlots(rendered, request.sampleViewport)
                : Collections.emptyList();
        RenderBatch batch = new RenderBatch(
                Collections.unmodifiableList(rendered),
                Collections.unmodifiableList(analysisPoints),
                request.sampleViewport,
                request.width,
                request.height);
        return new SampleOutcome(batch, firstError);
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
        String message = exception.getMessage();
        return message != null && message.toLowerCase(Locale.US).contains("cancelled");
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

    @NonNull
    private static List<AnalysisPoint> analyzePlots(
            @NonNull List<RenderedPlot> rendered, @NonNull Viewport viewport) {
        List<AnalysisPoint> result = new ArrayList<>();
        for (RenderedPlot plot : rendered) {
            if (plot.kind != MathEngine.KIND_EXPLICIT) continue;
            float[] points = plot.points;
            for (int index = 2; index + 3 < points.length && result.size() < 48; index += 2) {
                float x0 = points[index - 2];
                float y0 = points[index - 1];
                float x1 = points[index];
                float y1 = points[index + 1];
                float x2 = points[index + 2];
                float y2 = points[index + 3];
                if (!Float.isFinite(x0) || !Float.isFinite(y0)
                        || !Float.isFinite(x1) || !Float.isFinite(y1)
                        || !Float.isFinite(x2) || !Float.isFinite(y2)) continue;
                boolean maximum = y1 > y0 && y1 > y2;
                boolean minimum = y1 < y0 && y1 < y2;
                if (!maximum && !minimum) continue;
                double denominator = y0 - 2.0 * y1 + y2;
                double offset = denominator == 0.0 ? 0.0
                        : 0.5 * (y0 - y2) / denominator;
                offset = Math.max(-1.0, Math.min(1.0, offset));
                double x = x1 + offset * (x2 - x0) * 0.5;
                double y = y1 - 0.25 * (y0 - y2) * offset;
                addAnalysisPoint(result, new AnalysisPoint(
                        x, y, maximum ? "Local maximum" : "Local minimum"), viewport);
            }
        }

        for (int first = 0; first < rendered.size() && result.size() < 64; ++first) {
            RenderedPlot a = rendered.get(first);
            if (a.kind != MathEngine.KIND_EXPLICIT) continue;
            for (int second = first + 1; second < rendered.size() && result.size() < 64; ++second) {
                RenderedPlot b = rendered.get(second);
                if (b.kind != MathEngine.KIND_EXPLICIT) continue;
                findIntersections(a.points, b.points, result, viewport);
            }
        }
        return result;
    }

    private static void findIntersections(
            float[] first, float[] second, List<AnalysisPoint> output, Viewport viewport) {
        int a = 0;
        int b = 0;
        double previousX = Double.NaN;
        double previousFirstY = Double.NaN;
        double previousSecondY = Double.NaN;
        while (a + 1 < first.length && b + 1 < second.length && output.size() < 64) {
            if (!Float.isFinite(first[a]) || !Float.isFinite(first[a + 1])) {
                a += 2;
                previousX = Double.NaN;
                continue;
            }
            if (!Float.isFinite(second[b]) || !Float.isFinite(second[b + 1])) {
                b += 2;
                previousX = Double.NaN;
                continue;
            }
            float ax = first[a];
            float bx = second[b];
            float tolerance = Math.max(1.0e-6f, Math.ulp(Math.max(Math.abs(ax), Math.abs(bx))) * 4f);
            if (ax < bx - tolerance) {
                a += 2;
                continue;
            }
            if (bx < ax - tolerance) {
                b += 2;
                continue;
            }
            double x = (ax + bx) * 0.5;
            double firstY = first[a + 1];
            double secondY = second[b + 1];
            double difference = firstY - secondY;
            if (Double.isFinite(previousX)) {
                double previousDifference = previousFirstY - previousSecondY;
                if (difference == 0.0 || Math.signum(difference) != Math.signum(previousDifference)) {
                    double ratio = previousDifference == difference ? 0.5
                            : previousDifference / (previousDifference - difference);
                    ratio = Math.max(0.0, Math.min(1.0, ratio));
                    double hitX = previousX + (x - previousX) * ratio;
                    double hitY = previousFirstY + (firstY - previousFirstY) * ratio;
                    addAnalysisPoint(output,
                            new AnalysisPoint(hitX, hitY, "Intersection"), viewport);
                }
            }
            previousX = x;
            previousFirstY = firstY;
            previousSecondY = secondY;
            a += 2;
            b += 2;
        }
    }

    private static void addAnalysisPoint(
            List<AnalysisPoint> points, AnalysisPoint candidate, Viewport viewport) {
        if (!Double.isFinite(candidate.x) || !Double.isFinite(candidate.y)
                || candidate.x < viewport.xMin || candidate.x > viewport.xMax
                || candidate.y < viewport.yMin || candidate.y > viewport.yMax) return;
        double minX = viewport.xSpan() * 0.012;
        double minY = viewport.ySpan() * 0.012;
        for (AnalysisPoint existing : points) {
            if (Math.abs(existing.x - candidate.x) < minX
                    && Math.abs(existing.y - candidate.y) < minY) return;
        }
        points.add(candidate);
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

    private void reportError(@Nullable String message) {
        if (Objects.equals(lastReportedError, message)) {
            return;
        }
        lastReportedError = message;
        if (errorListener != null) {
            errorListener.onGraphError(message);
        }
    }

    private static void closePlots(List<CompiledPlot> plots) {
        for (CompiledPlot plot : plots) {
            plot.expression.close();
        }
    }

    @NonNull
    private static List<PlotDef> normalizePlots(List<PlotDef> source) {
        List<PlotDef> normalized = new ArrayList<>(source.size());
        for (PlotDef candidate : source) {
            if (candidate == null || candidate.expression == null) continue;
            String expression = candidate.expression.trim();
            if (!expression.isEmpty()) {
                normalized.add(new PlotDef(expression, candidate.color, candidate.parameters));
            }
        }
        return Collections.unmodifiableList(normalized);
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

    @NonNull
    private static String describeError(String expression, RuntimeException exception) {
        String compactExpression = expression.length() <= 36
                ? expression
                : expression.substring(0, 33) + "...";
        String detail = exception.getMessage();
        if (detail == null || detail.trim().isEmpty()) {
            detail = exception.getClass().getSimpleName();
        }
        if (detail.length() > 180) {
            detail = detail.substring(0, 177) + "...";
        }
        return compactExpression + ": " + detail;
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
        public final String expression;
        @ColorInt public final int color;
        @NonNull public final double[] parameters;

        public PlotDef(@NonNull String expression, @ColorInt int color) {
            this(expression, color, null);
        }

        public PlotDef(
                @NonNull String expression, @ColorInt int color,
                @Nullable double[] parameters) {
            this.expression = expression;
            this.color = color;
            this.parameters = parameters == null ? defaultParameters() : parameters.clone();
        }

        private static double[] defaultParameters() {
            double[] values = new double[26];
            Arrays.fill(values, 1.0);
            return values;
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

    private static final class AnalysisPoint {
        final double x;
        final double y;
        final String label;

        AnalysisPoint(double x, double y, String label) {
            this.x = x;
            this.y = y;
            this.label = label;
        }
    }

    private static final class RenderBatch {
        final List<RenderedPlot> plots;
        final List<AnalysisPoint> analysisPoints;
        @Nullable final Viewport sampleViewport;
        final int width;
        final int height;

        RenderBatch(
                List<RenderedPlot> plots,
                List<AnalysisPoint> analysisPoints,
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
                boolean analysisEnabled) {
            this.expressionRevision = expressionRevision;
            this.viewportRevision = viewportRevision;
            this.samplingSerial = samplingSerial;
            this.plots = plots;
            this.width = width;
            this.height = height;
            this.resolution = resolution;
            this.useDegrees = useDegrees;
            this.analysisEnabled = analysisEnabled;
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
        @Nullable final String error;

        SampleOutcome(RenderBatch batch, @Nullable String error) {
            this.batch = batch;
            this.error = error;
        }
    }

    private static final class CompileOutcome {
        final List<CompiledPlot> plots;
        final RenderBatch batch;
        @Nullable final String compileError;
        @Nullable final String sampleError;
        final long sampledViewportRevision;
        final boolean analysisEnabled;

        CompileOutcome(
                List<CompiledPlot> plots,
                RenderBatch batch,
                @Nullable String compileError,
                @Nullable String sampleError,
                long sampledViewportRevision,
                boolean analysisEnabled) {
            this.plots = plots;
            this.batch = batch;
            this.compileError = compileError;
            this.sampleError = sampleError;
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
