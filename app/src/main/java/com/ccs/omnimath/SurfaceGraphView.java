package com.ccs.omnimath;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.Handler;
import android.os.Looper;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.color.MaterialColors;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Canvas-projected 3D surface renderer. The expensive z=f(x,y) grids are generated in C++ and the
 * Java side only projects the cached meshes while the user rotates or zooms the scene.
 */
public final class SurfaceGraphView extends View {

    /** Immutable input for one colored z=f(x,y) surface. */
    public static final class SurfaceDef {
        @NonNull final String expression;
        @ColorInt final int color;
        @NonNull final double[] parameters;

        public SurfaceDef(
                @NonNull String expression,
                @ColorInt int color,
                @Nullable double[] parameters) {
            this.expression = expression.trim();
            this.color = color;
            this.parameters = parameters == null ? defaultParameters() : parameters.clone();
        }
    }

    private final Paint backgroundPaint = new Paint();
    private final Paint surfacePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint wirePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint referenceGridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint xAxisPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint yAxisPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint zAxisPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path cellPath = new Path();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "OmniMath-3DWorker");
        thread.setPriority(Thread.NORM_PRIORITY);
        return thread;
    });
    private final ScaleGestureDetector scaleDetector;
    private final int primaryColor;
    private final int surfaceColor;

    @NonNull private List<Mesh> meshes = Collections.emptyList();
    @NonNull private List<MathEngine.CompiledExpression> compiledExpressions =
            Collections.emptyList();
    private volatile long revision;
    private float yaw = -0.65f;
    private float pitch = 0.58f;
    private float zoom = 1f;
    private float lastX;
    private float lastY;

    public SurfaceGraphView(@NonNull Context context) {
        this(context, null);
    }

    public SurfaceGraphView(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        surfaceColor = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorSurface, Color.WHITE);
        primaryColor = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorPrimary, 0xFF415F91);
        backgroundPaint.setColor(surfaceColor);
        surfacePaint.setStyle(Paint.Style.FILL);
        wirePaint.setStyle(Paint.Style.STROKE);
        wirePaint.setStrokeWidth(getResources().getDisplayMetrics().density * 0.7f);
        wirePaint.setColor((primaryColor & 0x00FFFFFF) | 0x72000000);
        float density = getResources().getDisplayMetrics().density;
        int outline = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorOutlineVariant, 0xFF74777F);
        int secondary = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorSecondary, 0xFF565F71);
        int tertiary = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorTertiary, 0xFF705575);
        referenceGridPaint.setStyle(Paint.Style.STROKE);
        referenceGridPaint.setStrokeWidth(Math.max(1f, density * 0.65f));
        referenceGridPaint.setColor((outline & 0x00FFFFFF) | 0x70000000);
        configureAxisPaint(xAxisPaint, primaryColor, density);
        configureAxisPaint(yAxisPaint, secondary, density);
        configureAxisPaint(zAxisPaint, tertiary, density);
        labelPaint.setColor(MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorOnSurfaceVariant, Color.DKGRAY));
        labelPaint.setTextSize(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, 14f, getResources().getDisplayMetrics()));
        labelPaint.setTextAlign(Paint.Align.CENTER);
        scaleDetector = new ScaleGestureDetector(context,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override
                    public boolean onScale(@NonNull ScaleGestureDetector detector) {
                        zoom = clamp(zoom * detector.getScaleFactor(), 0.45f, 4f);
                        invalidate();
                        return true;
                    }
                });
        setContentDescription("Interactive 3D graph. Drag to rotate and pinch to zoom.");
    }

    /** Replaces the complete scene. Compilation and native sampling never block the UI thread. */
    public void setSurfaces(@NonNull List<SurfaceDef> surfaces, boolean useDegrees) {
        final List<SurfaceDef> snapshot = new ArrayList<>(surfaces.size());
        for (SurfaceDef surface : surfaces) {
            if (surface != null && !surface.expression.isEmpty()) {
                snapshot.add(new SurfaceDef(
                        surface.expression, surface.color, surface.parameters));
            }
        }
        final long requestRevision = ++revision;
        worker.execute(() -> {
            List<MathEngine.CompiledExpression> nextExpressions = new ArrayList<>();
            List<Mesh> nextMeshes = new ArrayList<>();
            String firstError = null;
            int resolution = surfaceResolution(snapshot.size());
            for (SurfaceDef surface : snapshot) {
                if (requestRevision != revision) {
                    closeExpressions(nextExpressions);
                    return;
                }
                MathEngine.CompiledExpression next = null;
                try {
                    next = MathEngine.compile(surface.expression);
                    if (next.getKind() != MathEngine.KIND_SURFACE) {
                        throw new IllegalArgumentException("Enter a surface such as z=sin(x)*cos(y)");
                    }
                    float[] vertices = next.generateSurface(
                            -6.0, 6.0, -6.0, 6.0, resolution,
                            surface.parameters, useDegrees);
                    nextMeshes.add(new Mesh(vertices, resolution, surface.color));
                    nextExpressions.add(next);
                    next = null; // Ownership moved to nextExpressions.
                } catch (RuntimeException exception) {
                    if (next != null) next.close();
                    if (firstError == null) firstError = exception.getMessage();
                }
            }
            if (requestRevision != revision) {
                closeExpressions(nextExpressions);
                return;
            }
            String completedError = firstError;
            mainHandler.post(() -> applySurfaces(
                    requestRevision, nextExpressions, nextMeshes, completedError));
        });
    }

    /** Backwards-compatible convenience for callers that only need one surface. */
    public void setSurface(
            @Nullable String expression, @Nullable double[] parameters, boolean useDegrees) {
        String source = expression == null ? "" : expression.trim();
        if (source.isEmpty()) {
            setSurfaces(Collections.emptyList(), useDegrees);
        } else {
            setSurfaces(Collections.singletonList(
                    new SurfaceDef(source, primaryColor, parameters)), useDegrees);
        }
    }

    private void applySurfaces(
            long requestRevision,
            @NonNull List<MathEngine.CompiledExpression> nextExpressions,
            @NonNull List<Mesh> nextMeshes,
            @Nullable String error) {
        if (requestRevision != revision) {
            closeExpressions(nextExpressions);
            return;
        }
        closeExpressions(compiledExpressions);
        compiledExpressions = Collections.unmodifiableList(nextExpressions);
        meshes = Collections.unmodifiableList(nextMeshes);
        setTag(error);
        invalidate();
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);
        canvas.drawRect(0, 0, getWidth(), getHeight(), backgroundPaint);
        List<Mesh> current = meshes;
        if (current.isEmpty()) {
            drawReferenceFrame(canvas, true, true);
            Object error = getTag();
            String message = error instanceof String && !((String) error).isEmpty()
                    ? (String) error
                    : "Enter z=f(x,y) to render 3D surfaces";
            canvas.drawText(message, getWidth() * 0.5f, getHeight() - 28f, labelPaint);
            return;
        }
        drawScene(canvas, current);
    }

    private void drawScene(@NonNull Canvas canvas, @NonNull List<Mesh> sceneMeshes) {
        drawReferenceFrame(canvas, true, false);
        List<ProjectedMesh> projectedMeshes = new ArrayList<>(sceneMeshes.size());
        for (Mesh mesh : sceneMeshes) {
            projectedMeshes.add(projectMesh(mesh));
        }
        // A cheap surface-level depth sort makes separate translucent meshes overlap naturally.
        projectedMeshes.sort(Comparator.comparingDouble(mesh -> mesh.averageDepth));
        for (ProjectedMesh projected : projectedMeshes) {
            drawMeshCells(canvas, projected);
        }
        // Axes are rendered last so X/Y/Z remain readable where surfaces cross zero.
        drawReferenceFrame(canvas, false, true);
    }

    @NonNull
    private ProjectedMesh projectMesh(@NonNull Mesh current) {
        int count = current.vertices.length / 3;
        // Reuse this buffer while rotating to avoid allocating several large arrays per frame.
        float[] projected = current.projectedVertices;
        double cosYaw = Math.cos(yaw);
        double sinYaw = Math.sin(yaw);
        double cosPitch = Math.cos(pitch);
        double sinPitch = Math.sin(pitch);
        float scale = Math.min(getWidth(), getHeight()) / 17f * zoom;
        double depthSum = 0.0;
        int finiteCount = 0;
        for (int index = 0; index < count; ++index) {
            float x = current.vertices[index * 3];
            float y = current.vertices[index * 3 + 1];
            float z = current.vertices[index * 3 + 2];
            if (!Float.isFinite(z)) {
                projected[index * 3] = Float.NaN;
                continue;
            }
            double horizontal = cosYaw * x - sinYaw * y;
            double depth = sinYaw * x + cosYaw * y;
            double vertical = cosPitch * z - sinPitch * depth;
            double cameraDepth = sinPitch * z + cosPitch * depth;
            projected[index * 3] = getWidth() * 0.5f + (float) horizontal * scale;
            projected[index * 3 + 1] = getHeight() * 0.52f - (float) vertical * scale;
            projected[index * 3 + 2] = (float) cameraDepth;
            depthSum += cameraDepth;
            ++finiteCount;
        }
        return new ProjectedMesh(
                current,
                projected,
                finiteCount == 0 ? 0f : (float) (depthSum / finiteCount));
    }

    private void drawMeshCells(@NonNull Canvas canvas, @NonNull ProjectedMesh projectedMesh) {
        Mesh current = projectedMesh.mesh;
        float[] projected = projectedMesh.vertices;
        int n = current.resolution;
        // Alternating row order reduces incorrect overlap without sorting thousands of objects.
        int start = Math.sin(yaw) >= 0 ? n - 2 : 0;
        int end = Math.sin(yaw) >= 0 ? -1 : n - 1;
        int step = Math.sin(yaw) >= 0 ? -1 : 1;
        for (int row = start; row != end; row += step) {
            for (int column = 0; column < n - 1; ++column) {
                int a = row * n + column;
                int b = a + 1;
                int d = (row + 1) * n + column;
                int c = d + 1;
                if (!finiteProjected(projected, a) || !finiteProjected(projected, b)
                        || !finiteProjected(projected, c) || !finiteProjected(projected, d)) {
                    continue;
                }
                cellPath.rewind();
                cellPath.moveTo(projected[a * 3], projected[a * 3 + 1]);
                cellPath.lineTo(projected[b * 3], projected[b * 3 + 1]);
                cellPath.lineTo(projected[c * 3], projected[c * 3 + 1]);
                cellPath.lineTo(projected[d * 3], projected[d * 3 + 1]);
                cellPath.close();
                float z = (current.vertices[a * 3 + 2] + current.vertices[b * 3 + 2]
                        + current.vertices[c * 3 + 2] + current.vertices[d * 3 + 2]) * 0.25f;
                float light = clamp(0.58f + z * 0.035f, 0.25f, 0.86f);
                surfacePaint.setColor(withAlpha(shade(current.color, light), 178));
                wirePaint.setColor(withAlpha(current.color, 150));
                canvas.drawPath(cellPath, surfacePaint);
                canvas.drawPath(cellPath, wirePaint);
            }
        }
    }

    private void drawReferenceFrame(Canvas canvas, boolean drawGrid, boolean drawAxes) {
        double cosYaw = Math.cos(yaw);
        double sinYaw = Math.sin(yaw);
        double cosPitch = Math.cos(pitch);
        double sinPitch = Math.sin(pitch);
        float scale = Math.min(getWidth(), getHeight()) / 17f * zoom;
        if (drawGrid) {
            for (int value = -6; value <= 6; value += 2) {
                if (value == 0) continue;
                drawWorldLine(canvas, -6, value, 0, 6, value, 0,
                        cosYaw, sinYaw, cosPitch, sinPitch, scale, referenceGridPaint);
                drawWorldLine(canvas, value, -6, 0, value, 6, 0,
                        cosYaw, sinYaw, cosPitch, sinPitch, scale, referenceGridPaint);
            }
        }
        if (!drawAxes) return;

        drawWorldLine(canvas, -6, 0, 0, 6.5, 0, 0,
                cosYaw, sinYaw, cosPitch, sinPitch, scale, xAxisPaint);
        drawWorldLine(canvas, 0, -6, 0, 0, 6.5, 0,
                cosYaw, sinYaw, cosPitch, sinPitch, scale, yAxisPaint);
        drawWorldLine(canvas, 0, 0, -6, 0, 0, 6.5,
                cosYaw, sinYaw, cosPitch, sinPitch, scale, zAxisPaint);

        drawAxisLabel(canvas, "X", 6.85, 0, 0,
                cosYaw, sinYaw, cosPitch, sinPitch, scale, xAxisPaint.getColor());
        drawAxisLabel(canvas, "Y", 0, 6.85, 0,
                cosYaw, sinYaw, cosPitch, sinPitch, scale, yAxisPaint.getColor());
        drawAxisLabel(canvas, "Z", 0, 0, 6.85,
                cosYaw, sinYaw, cosPitch, sinPitch, scale, zAxisPaint.getColor());
    }

    private void drawWorldLine(
            Canvas canvas,
            double x0, double y0, double z0,
            double x1, double y1, double z1,
            double cosYaw, double sinYaw, double cosPitch, double sinPitch,
            float scale, Paint paint) {
        float[] first = project(
                x0, y0, z0, cosYaw, sinYaw, cosPitch, sinPitch, scale);
        float[] second = project(
                x1, y1, z1, cosYaw, sinYaw, cosPitch, sinPitch, scale);
        canvas.drawLine(first[0], first[1], second[0], second[1], paint);
    }

    private void drawAxisLabel(
            Canvas canvas, String text, double x, double y, double z,
            double cosYaw, double sinYaw, double cosPitch, double sinPitch,
            float scale, int color) {
        float[] point = project(x, y, z, cosYaw, sinYaw, cosPitch, sinPitch, scale);
        int oldColor = labelPaint.getColor();
        Paint.Align oldAlign = labelPaint.getTextAlign();
        labelPaint.setColor(color);
        labelPaint.setTextAlign(Paint.Align.CENTER);
        canvas.drawText(text, point[0], point[1] - 5f, labelPaint);
        labelPaint.setColor(oldColor);
        labelPaint.setTextAlign(oldAlign);
    }

    private float[] project(
            double x, double y, double z,
            double cosYaw, double sinYaw, double cosPitch, double sinPitch,
            float scale) {
        double horizontal = cosYaw * x - sinYaw * y;
        double depth = sinYaw * x + cosYaw * y;
        double vertical = cosPitch * z - sinPitch * depth;
        return new float[] {
                getWidth() * 0.5f + (float) horizontal * scale,
                getHeight() * 0.52f - (float) vertical * scale
        };
    }

    @NonNull
    public Bitmap createExportBitmap(int size, float exportZoom) {
        Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        float oldZoom = zoom;
        zoom = clamp(oldZoom * exportZoom, 0.45f, 5f);
        int save = canvas.save();
        float sx = size / (float) Math.max(1, getWidth());
        float sy = size / (float) Math.max(1, getHeight());
        canvas.scale(sx, sy);
        canvas.drawRect(0, 0, getWidth(), getHeight(), backgroundPaint);
        if (meshes.isEmpty()) {
            drawReferenceFrame(canvas, true, true);
        } else {
            drawScene(canvas, meshes);
        }
        canvas.restoreToCount(save);
        zoom = oldZoom;
        return bitmap;
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(@NonNull MotionEvent event) {
        scaleDetector.onTouchEvent(event);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                lastX = event.getX();
                lastY = event.getY();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!scaleDetector.isInProgress()) {
                    yaw += (event.getX() - lastX) * 0.009f;
                    pitch = clamp(pitch + (event.getY() - lastY) * 0.009f, -1.45f, 1.45f);
                    lastX = event.getX();
                    lastY = event.getY();
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
                performClick();
                return true;
            default:
                return true;
        }
    }

    @Override
    public boolean performClick() {
        super.performClick();
        return true;
    }

    @Override
    protected void onDetachedFromWindow() {
        ++revision;
        closeExpressions(compiledExpressions);
        compiledExpressions = Collections.emptyList();
        meshes = Collections.emptyList();
        worker.shutdownNow();
        super.onDetachedFromWindow();
    }

    private static boolean finiteProjected(float[] projected, int vertex) {
        return Float.isFinite(projected[vertex * 3]) && Float.isFinite(projected[vertex * 3 + 1]);
    }

    private static void configureAxisPaint(Paint paint, int color, float density) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(Math.max(2f, density * 2.1f));
        paint.setColor(color);
    }

    private static int shade(int color, float light) {
        return Color.rgb(
                Math.min(255, Math.round(Color.red(color) * light + 255 * (1f - light) * 0.18f)),
                Math.min(255, Math.round(Color.green(color) * light + 255 * (1f - light) * 0.18f)),
                Math.min(255, Math.round(Color.blue(color) * light + 255 * (1f - light) * 0.18f)));
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | (alpha << 24);
    }

    private static int surfaceResolution(int surfaceCount) {
        if (surfaceCount <= 1) return 56;
        // Keep total cell count nearly constant as the scene grows while preserving useful detail.
        return Math.max(28, Math.min(52,
                1 + (int) Math.sqrt(8_000.0 / Math.max(1, surfaceCount))));
    }

    private static void closeExpressions(
            @NonNull List<MathEngine.CompiledExpression> expressions) {
        for (MathEngine.CompiledExpression expression : expressions) expression.close();
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private static double[] defaultParameters() {
        double[] values = new double[26];
        Arrays.fill(values, 1.0);
        return values;
    }

    private static final class Mesh {
        final float[] vertices;
        final float[] projectedVertices;
        final int resolution;
        final int color;

        Mesh(float[] vertices, int resolution, int color) {
            this.vertices = vertices;
            this.projectedVertices = new float[vertices.length];
            this.resolution = resolution;
            this.color = color;
        }
    }

    private static final class ProjectedMesh {
        final Mesh mesh;
        final float[] vertices;
        final float averageDepth;

        ProjectedMesh(Mesh mesh, float[] vertices, float averageDepth) {
            this.mesh = mesh;
            this.vertices = vertices;
            this.averageDepth = averageDepth;
        }
    }
}
