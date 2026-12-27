package com.ccs.omnimath;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;

/** An exact fraction in lowest terms. */
final class Fraction {

    static final Fraction ZERO = new Fraction(BigInteger.ZERO, BigInteger.ONE);
    static final Fraction ONE = new Fraction(BigInteger.ONE, BigInteger.ONE);

    /** Carries the sign. */
    final BigInteger numerator;
    /** Always positive. */
    final BigInteger denominator;

    private Fraction(BigInteger numerator, BigInteger denominator) {
        this.numerator = numerator;
        this.denominator = denominator;
    }

    @NonNull
    static Fraction of(@NonNull BigInteger numerator, @NonNull BigInteger denominator) {
        if (denominator.signum() == 0) throw new ArithmeticException("Division by zero");
        BigInteger divisor = numerator.gcd(denominator);
        if (denominator.signum() < 0) divisor = divisor.negate();
        return new Fraction(numerator.divide(divisor), denominator.divide(divisor));
    }

    /** Exactly the number that a floating-point value stands for. */
    @NonNull
    static Fraction of(double value) {
        BigDecimal decimal = new BigDecimal(value);
        return of(decimal.unscaledValue(), BigInteger.TEN.pow(decimal.scale()));
    }

    /** Reads an integer or a fraction such as {@code -7/3}. Returns null for anything else. */
    @Nullable
    static Fraction parse(@Nullable String text) {
        if (text == null || !text.matches("-?[0-9]+(/[0-9]*[1-9][0-9]*)?")) return null;
        int slash = text.indexOf('/');
        return slash < 0 ? of(new BigInteger(text), BigInteger.ONE)
                : of(new BigInteger(text.substring(0, slash)),
                        new BigInteger(text.substring(slash + 1)));
    }

    @NonNull
    Fraction plus(@NonNull Fraction other) {
        return of(numerator.multiply(other.denominator)
                .add(other.numerator.multiply(denominator)),
                denominator.multiply(other.denominator));
    }

    @NonNull
    Fraction minus(@NonNull Fraction other) {
        return plus(other.negated());
    }

    @NonNull
    Fraction times(@NonNull Fraction other) {
        return of(numerator.multiply(other.numerator), denominator.multiply(other.denominator));
    }

    @NonNull
    Fraction dividedBy(@NonNull Fraction other) {
        return of(numerator.multiply(other.denominator), denominator.multiply(other.numerator));
    }

    @NonNull
    Fraction negated() {
        return new Fraction(numerator.negate(), denominator);
    }

    int signum() {
        return numerator.signum();
    }

    boolean isInteger() {
        return denominator.equals(BigInteger.ONE);
    }

    double doubleValue() {
        return new BigDecimal(numerator)
                .divide(new BigDecimal(denominator), new MathContext(25)).doubleValue();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Fraction && numerator.equals(((Fraction) other).numerator)
                && denominator.equals(((Fraction) other).denominator);
    }

    @Override
    public int hashCode() {
        return 31 * numerator.hashCode() + denominator.hashCode();
    }

    @NonNull
    @Override
    public String toString() {
        return isInteger() ? numerator.toString() : numerator + "/" + denominator;
    }
}
