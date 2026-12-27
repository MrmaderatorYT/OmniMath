package com.ccs.omnimath;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Java ownership boundary for the native expression compiler and graph sampler.
 *
 * <p>Expressions are compiled once and represented by an opaque native handle. A compiled
 * expression is safe to sample from a worker thread while another thread closes it: the native
 * registry keeps an in-flight evaluation alive until that call finishes.</p>
 */
public final class MathEngine {

    private static final int MIN_RESOLUTION = 2;
    private static final int MAX_RESOLUTION = 65_536;
    public static final int KIND_EXPLICIT = 0;
    public static final int KIND_IMPLICIT = 1;
    public static final int KIND_INEQUALITY_ABOVE = 2;
    public static final int KIND_INEQUALITY_BELOW = 3;
    public static final int KIND_POLAR = 4;
    public static final int KIND_PARAMETRIC = 5;
    public static final int KIND_SURFACE = 6;
    public static final int KIND_INEQUALITY_IMPLICIT = 7;
    /** A constant such as {@code a=5}: other rows can use it, but there is nothing to draw. */
    public static final int KIND_DEFINITION = 8;
    public static final int COORDINATE_X = 1;
    public static final int COORDINATE_Y = 1 << 1;
    public static final int COORDINATE_T = 1 << 2;

    static {
        System.loadLibrary("graph_engine");
    }

    private MathEngine() {
        // Utility class.
    }

    /**
     * Compiles an expression into reusable native bytecode.
     *
     * @param definitions rows such as {@code f(x)=x^2} and {@code a=5} whose names the
     *                    expression may use. Rows that define nothing do no harm.
     * @throws ExpressionException if the text is not a valid expression
     */
    @NonNull
    public static CompiledExpression compile(
            @NonNull String expression, @NonNull String... definitions) {
        if (expression == null) {
            throw new NullPointerException("expression");
        }
        long handle = nativeCreateExpression(expression, definitions);
        if (handle == 0L) {
            String error = nativeGetLastError(0L);
            throw new IllegalArgumentException(
                    error == null || error.isEmpty() ? "Unable to compile expression" : error);
        }
        return new CompiledExpression(expression, handle);
    }

    /**
     * Convenience API for one-shot callers. Interactive graphing should retain the returned
     * {@link CompiledExpression} instead so parsing never occurs in the render loop.
     */
    @NonNull
    public static float[] generatePoints(
            @NonNull String expression,
            double xMin,
            double xMax,
            double yMin,
            double yMax,
            int resolution,
            boolean useDegrees) {
        try (CompiledExpression compiledExpression = compile(expression)) {
            return compiledExpression.generatePoints(
                    xMin, xMax, yMin, yMax, resolution, useDegrees);
        }
    }

    /** A reusable, explicitly owned native expression. */
    public static final class CompiledExpression implements AutoCloseable {

        private final String source;
        private final int kind;
        private final int variableMask;
        private final int coordinateMask;
        private final Object handleLock = new Object();
        private long nativeHandle;
        private long deferredDestroyHandle;
        private long cancellationEpoch;
        private int activeCalls;

        private CompiledExpression(@NonNull String source, long nativeHandle) {
            this.source = source;
            this.nativeHandle = nativeHandle;
            this.kind = nativeGetExpressionKind(nativeHandle);
            this.variableMask = nativeGetVariableMask(nativeHandle);
            this.coordinateMask = nativeGetCoordinateMask(nativeHandle);
        }

        @NonNull
        public String getSource() {
            return source;
        }

        public int getKind() {
            return kind;
        }

        /** Bit {@code 0..25} corresponds to parameter {@code a..z}. */
        public int getVariableMask() {
            return variableMask;
        }

        /**
         * {@link #COORDINATE_X}, {@link #COORDINATE_Y} and {@link #COORDINATE_T} bits for the
         * coordinates this expression reads, domain restrictions included. Zero together with
         * a zero {@link #getVariableMask()} means the expression is a plain number.
         */
        public int getCoordinateMask() {
            return coordinateMask;
        }

        public boolean isClosed() {
            synchronized (handleLock) {
                return nativeHandle == 0L;
            }
        }

        /**
         * Generates graph-space {@code x,y} pairs. Non-finite pairs separate independent paths,
         * including discontinuities and marching-squares segments.
         */
        @NonNull
        public float[] generatePoints(
                double xMin,
                double xMax,
                double yMin,
                double yMax,
                int resolution,
                boolean useDegrees) {
            long expectedCancellationEpoch;
            synchronized (handleLock) {
                expectedCancellationEpoch = cancellationEpoch;
            }
            return generatePointsAtEpoch(
                    xMin, xMax, yMin, yMax, resolution, 0.0, expectedCancellationEpoch,
                    null, useDegrees);
        }

        /** {@code aspect} is height by width on the screen; 0 stands for equal axes. */
        @NonNull
        float[] generatePointsAtEpoch(
                double xMin,
                double xMax,
                double yMin,
                double yMax,
                int resolution,
                double aspect,
                long expectedCancellationEpoch,
                @Nullable double[] parameters,
                boolean useDegrees) {
            if (resolution < MIN_RESOLUTION || resolution > MAX_RESOLUTION) {
                throw new IllegalArgumentException(
                        "resolution must be between " + MIN_RESOLUTION + " and "
                                + MAX_RESOLUTION);
            }
            long handle;
            synchronized (handleLock) {
                handle = requireOpenHandleLocked();
                ++activeCalls;
            }
            try {
                float[] points = nativeGeneratePoints(
                        handle,
                        expectedCancellationEpoch,
                        xMin,
                        xMax,
                        yMin,
                        yMax,
                        resolution,
                        aspect,
                        parameters,
                        useDegrees);
                if (points == null) {
                    String error = nativeGetLastError(handle);
                    throw new IllegalStateException(
                            error == null || error.isEmpty()
                                    ? "Native graph generation returned no data"
                                    : error);
                }
                return points;
            } finally {
                releaseNativeCall();
            }
        }

        @NonNull
        public float[] generateSurface(
                double xMin,
                double xMax,
                double yMin,
                double yMax,
                int resolution,
                @Nullable double[] parameters,
                boolean useDegrees) {
            if (resolution < MIN_RESOLUTION || resolution > 128) {
                throw new IllegalArgumentException("3D resolution must be between 2 and 128");
            }
            long handle;
            synchronized (handleLock) {
                handle = requireOpenHandleLocked();
                ++activeCalls;
            }
            try {
                float[] points = nativeGenerateSurface(
                        handle, xMin, xMax, yMin, yMax, resolution, parameters, useDegrees);
                if (points == null) throw new IllegalStateException("Native 3D sampler returned no data");
                return points;
            } finally {
                releaseNativeCall();
            }
        }

        public double evaluate(
                double x, double y, double t, @Nullable double[] parameters,
                boolean useDegrees, int component) {
            long handle;
            synchronized (handleLock) {
                handle = requireOpenHandleLocked();
                ++activeCalls;
            }
            try {
                return nativeEvaluate(handle, x, y, t, parameters, useDegrees, component);
            } finally {
                releaseNativeCall();
            }
        }

        /**
         * Evaluates an expression without coordinates the way a calculator does: the rounding
         * noise left when decimals cancel, as in 0.1+0.2-0.3, is reported as zero.
         */
        public double calculate(@Nullable double[] parameters, boolean useDegrees) {
            long handle;
            synchronized (handleLock) {
                handle = requireOpenHandleLocked();
                ++activeCalls;
            }
            try {
                return nativeCalculate(handle, parameters, useDegrees);
            } finally {
                releaseNativeCall();
            }
        }

        /**
         * The result of {@link #calculate} written with fractions, roots, π and e, such as
         * {@code sqrt(2)/2}, or null if it cannot be. The text is a valid expression.
         */
        @Nullable
        public String calculateExactly(@Nullable double[] parameters, boolean useDegrees) {
            long handle;
            synchronized (handleLock) {
                handle = requireOpenHandleLocked();
                ++activeCalls;
            }
            try {
                return nativeCalculateExactly(handle, parameters, useDegrees);
            } finally {
                releaseNativeCall();
            }
        }

        public double derivative(double x, @Nullable double[] parameters, boolean degrees) {
            return calculus(0, x, 0, parameters, degrees);
        }

        public double integral(double a, double b, @Nullable double[] parameters, boolean degrees) {
            return calculus(1, a, b, parameters, degrees);
        }

        private double calculus(int operation, double a, double b, double[] parameters, boolean degrees) {
            long handle;
            synchronized (handleLock) {
                handle = requireOpenHandleLocked();
                ++activeCalls;
            }
            try {
                return nativeCalculus(handle, operation, a, b, parameters, degrees);
            } finally {
                releaseNativeCall();
            }
        }

        long getCancellationEpoch() {
            synchronized (handleLock) {
                return cancellationEpoch;
            }
        }

        /** Returns the last native error associated with this handle, if any. */
        @Nullable
        public String getLastError() {
            long handle;
            synchronized (handleLock) {
                if (nativeHandle == 0L) return null;
                handle = nativeHandle;
                ++activeCalls;
            }
            try {
                return nativeGetLastError(handle);
            } finally {
                releaseNativeCall();
            }
        }

        /** Cancels current sampling without invalidating this compiled expression. */
        public void cancelPendingGeneration() {
            synchronized (handleLock) {
                if (nativeHandle == 0L) return;
                long epoch = nativeCancelExpression(nativeHandle);
                if (epoch >= 0L) {
                    cancellationEpoch = Math.max(cancellationEpoch, epoch);
                }
            }
        }

        private long requireOpenHandleLocked() {
            if (nativeHandle == 0L) {
                throw new IllegalStateException("Compiled expression has already been closed");
            }
            return nativeHandle;
        }

        private void releaseNativeCall() {
            long handleToDestroy = 0L;
            synchronized (handleLock) {
                --activeCalls;
                if (activeCalls == 0 && deferredDestroyHandle != 0L) {
                    handleToDestroy = deferredDestroyHandle;
                    deferredDestroyHandle = 0L;
                }
            }
            if (handleToDestroy != 0L) {
                nativeDestroyExpression(handleToDestroy);
            }
        }

        @Override
        public void close() {
            long handleToDestroy = 0L;
            synchronized (handleLock) {
                if (nativeHandle == 0L) return;
                long handle = nativeHandle;
                nativeHandle = 0L;
                if (activeCalls == 0) {
                    handleToDestroy = handle;
                } else {
                    deferredDestroyHandle = handle;
                }
            }
            if (handleToDestroy != 0L) {
                nativeDestroyExpression(handleToDestroy);
            }
        }
    }

    private static native long nativeCreateExpression(String expression, String[] definitions);

    private static native float[] nativeGeneratePoints(
            long handle,
            long expectedCancellationEpoch,
            double xMin,
            double xMax,
            double yMin,
            double yMax,
            int resolution,
            double aspect,
            double[] parameters,
            boolean useDegrees);

    private static native int nativeGetExpressionKind(long handle);

    private static native int nativeGetVariableMask(long handle);

    private static native int nativeGetCoordinateMask(long handle);

    private static native double nativeEvaluate(
            long handle, double x, double y, double t, double[] parameters,
            boolean useDegrees, int component);

    private static native double nativeCalculate(
            long handle, double[] parameters, boolean useDegrees);

    private static native String nativeCalculateExactly(
            long handle, double[] parameters, boolean useDegrees);

    private static native float[] nativeGenerateSurface(
            long handle, double xMin, double xMax, double yMin, double yMax,
            int resolution, double[] parameters, boolean useDegrees);

    private static native long nativeCancelExpression(long handle);

    private static native double nativeCalculus(
            long handle, int operation, double a, double b, double[] parameters, boolean degrees);

    private static native void nativeDestroyExpression(long handle);

    private static native String nativeGetLastError(long handle);
}
