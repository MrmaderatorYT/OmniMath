package com.ccs.omnimath;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/** Ticks of an axis at parts of a turn: multiples of π/2 rather than of 1 or 2. */
final class AngleTicks {

    /** Steps up to one turn as fractions of π; longer ones are 1, 2, 5, 10, 20, 50 … times π. */
    private static final int[] DENOMINATORS = {24, 12, 6, 4, 2};
    private static final int[] DEGREES = {1, 2, 5, 10, 15, 30, 45, 90, 180};

    /** The distance between two ticks. */
    final double step;
    private final boolean degrees;
    /** The step is numerator/denominator times π, or numerator degrees. */
    private final long numerator;
    private final int denominator;

    private AngleTicks(boolean degrees, long numerator, int denominator) {
        this.degrees = degrees;
        this.numerator = numerator;
        this.denominator = denominator;
        step = degrees ? numerator : numerator * Math.PI / denominator;
    }

    /**
     * The closest ticks that are at least {@code distance} apart, or null if the axis shows so
     * small a part of a turn that decimal numbers say more.
     */
    @Nullable
    static AngleTicks choose(double distance, boolean degrees) {
        if (!(distance > 0.0) || distance > 1.0e12) return null;
        double unit = degrees ? 1.0 : Math.PI;
        if (distance < (degrees ? 0.5 : Math.PI / 60.0)) return null;
        if (degrees) {
            for (int step : DEGREES) {
                if (step >= distance) return new AngleTicks(true, step, 1);
            }
        } else {
            for (int denominator : DENOMINATORS) {
                if (unit / denominator >= distance) return new AngleTicks(false, 1, denominator);
            }
        }
        long base = degrees ? 360L : 1L;
        for (long power = 1L; ; power *= 10L) {
            for (int factor : new int[]{1, 2, 5}) {
                long step = base * power * factor;
                if (step * unit >= distance) return new AngleTicks(degrees, step, 1);
            }
        }
    }

    /** What to write at the tick number {@code index}, counted from zero, for example 3π/2. */
    @NonNull
    String label(long index) {
        if (degrees) return index * numerator + "\u00b0";
        long count = index * numerator;
        if (count == 0L) return "0";
        long divisor = greatestCommonDivisor(Math.abs(count), denominator);
        long top = Math.abs(count) / divisor;
        long bottom = denominator / divisor;
        return (count < 0 ? "-" : "") + (top == 1L ? "" : top) + "\u03c0"
                + (bottom == 1L ? "" : "/" + bottom);
    }

    private static long greatestCommonDivisor(long a, long b) {
        return b == 0L ? a : greatestCommonDivisor(b, a % b);
    }
}
