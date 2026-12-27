// Copyright 2026 CyberCraft Studio.
// SPDX-License-Identifier: Apache-2.0
//
// Truncated Taylor series ("jets"): a value together with its derivatives. Running an expression
// on jets instead of numbers gives its derivatives exactly, without the step size a difference
// quotient needs and without the noise it adds.

#ifndef OMNIMATH_JETS_H
#define OMNIMATH_JETS_H

#include <algorithm>
#include <array>
#include <cmath>
#include <cstddef>
#include <limits>

namespace omnimath {

constexpr std::size_t kMaxDerivative = 8;

/** f(a + h) = c[0] + c[1]h + c[2]h² + …, so the k-th derivative at a is k!·c[k]. */
struct Jet {
    std::array<double, kMaxDerivative + 1> c{};
};

namespace jets {

constexpr double kUndefined = std::numeric_limits<double>::quiet_NaN();

inline Jet constant(double value) noexcept {
    Jet result;
    result.c[0] = value;
    return result;
}

inline Jet variable(double value) noexcept {
    Jet result;
    result.c[0] = value;
    result.c[1] = 1.0;
    return result;
}

/** A value without derivatives, as at a corner, a jump or the edge of a domain. */
inline Jet corner(double value) noexcept {
    Jet result;
    result.c.fill(kUndefined);
    result.c[0] = value;
    return result;
}

inline bool isConstant(const Jet &a, std::size_t order) noexcept {
    for (std::size_t k = 1; k <= order; ++k) {
        if (a.c[k] != 0.0) return false;
    }
    return true;
}

/** The sign of the values just left (side -1) or right (side 1) of the point. */
inline int signBeside(const Jet &a, std::size_t order, int side) noexcept {
    for (std::size_t k = 0; k <= order; ++k) {
        if (a.c[k] == 0.0) continue;
        const int sign = a.c[k] > 0.0 ? 1 : -1;
        return side < 0 && k % 2 == 1 ? -sign : sign;
    }
    return 0;
}

inline Jet scale(Jet a, double factor, std::size_t order) noexcept {
    for (std::size_t k = 0; k <= order; ++k) a.c[k] *= factor;
    return a;
}

inline Jet add(Jet a, const Jet &b, std::size_t order) noexcept {
    for (std::size_t k = 0; k <= order; ++k) a.c[k] += b.c[k];
    return a;
}

inline Jet subtract(Jet a, const Jet &b, std::size_t order) noexcept {
    for (std::size_t k = 0; k <= order; ++k) a.c[k] -= b.c[k];
    return a;
}

inline Jet multiply(const Jet &a, const Jet &b, std::size_t order) noexcept {
    Jet result;
    for (std::size_t k = 0; k <= order; ++k) {
        double sum = 0.0;
        for (std::size_t i = 0; i <= k; ++i) sum += a.c[i] * b.c[k - i];
        result.c[k] = sum;
    }
    return result;
}

inline Jet divide(const Jet &a, const Jet &b, std::size_t order) noexcept {
    Jet result;
    for (std::size_t k = 0; k <= order; ++k) {
        double rest = a.c[k];
        for (std::size_t i = 1; i <= k; ++i) rest -= b.c[i] * result.c[k - i];
        result.c[k] = rest / b.c[0];
    }
    return result;
}

inline Jet reciprocal(const Jet &a, std::size_t order) noexcept {
    return divide(constant(1.0), a, order);
}

/** The k-th coefficient of a function whose derivative is slope(u)·u'. */
inline double chainTerm(const Jet &u, const Jet &slope, std::size_t k) noexcept {
    double sum = 0.0;
    for (std::size_t i = 1; i <= k; ++i) sum += static_cast<double>(i) * u.c[i] * slope.c[k - i];
    return sum / static_cast<double>(k);
}

/** A function of u from its value and its derivative with respect to u. */
inline Jet chain(double value, const Jet &u, const Jet &slope, std::size_t order) noexcept {
    Jet result;
    result.c[0] = value;
    for (std::size_t k = 1; k <= order; ++k) result.c[k] = chainTerm(u, slope, k);
    return result;
}

inline Jet exponential(const Jet &u, std::size_t order) noexcept {
    Jet result;
    result.c[0] = std::exp(u.c[0]);
    for (std::size_t k = 1; k <= order; ++k) result.c[k] = chainTerm(u, result, k);
    return result;
}

inline Jet logarithm(const Jet &u, std::size_t order) noexcept {
    return chain(std::log(u.c[0]), u, reciprocal(u, order), order);
}

inline Jet squareRoot(const Jet &u, std::size_t order) noexcept {
    Jet result;
    result.c[0] = std::sqrt(u.c[0]);
    for (std::size_t k = 1; k <= order; ++k) {
        double rest = u.c[k];
        for (std::size_t i = 1; i < k; ++i) rest -= result.c[i] * result.c[k - i];
        result.c[k] = rest / (2.0 * result.c[0]);
    }
    return result;
}

/** Sine and cosine (sign -1) or their hyperbolic counterparts (sign 1) from their values. */
inline void sineAndCosine(const Jet &u, double sineValue, double cosineValue, double sign,
                          std::size_t order, Jet &sine, Jet &cosine) noexcept {
    sine = constant(sineValue);
    cosine = constant(cosineValue);
    for (std::size_t k = 1; k <= order; ++k) {
        sine.c[k] = chainTerm(u, cosine, k);
        cosine.c[k] = sign * chainTerm(u, sine, k);
    }
}

/** tan (sign 1) or tanh (sign -1), whose derivative is 1 + sign·y². */
inline Jet tangent(const Jet &u, double value, double sign, std::size_t order) noexcept {
    Jet result = constant(value);
    Jet slope = constant(1.0 + sign * value * value);
    for (std::size_t k = 1; k <= order; ++k) {
        result.c[k] = chainTerm(u, slope, k);
        double square = 0.0;
        for (std::size_t i = 0; i <= k; ++i) square += result.c[i] * result.c[k - i];
        slope.c[k] = sign * square;
    }
    return result;
}

inline Jet integerPower(Jet base, double exponent, std::size_t order) noexcept {
    double remaining = std::abs(exponent);
    Jet result = constant(1.0);
    while (remaining >= 1.0) {
        if (std::fmod(remaining, 2.0) == 1.0) result = multiply(result, base, order);
        remaining = std::floor(remaining / 2.0);
        if (remaining >= 1.0) base = multiply(base, base, order);
    }
    return exponent < 0.0 ? reciprocal(result, order) : result;
}

/** base^exponent for a positive base and any constant exponent. */
inline Jet realPower(const Jet &base, double exponent, std::size_t order) noexcept {
    Jet result;
    result.c[0] = std::pow(base.c[0], exponent);
    for (std::size_t k = 1; k <= order; ++k) {
        double sum = 0.0;
        for (std::size_t i = 1; i <= k; ++i) {
            sum += (exponent * static_cast<double>(i) - static_cast<double>(k - i)) *
                   base.c[i] * result.c[k - i];
        }
        result.c[k] = sum / (static_cast<double>(k) * base.c[0]);
    }
    return result;
}

/**
 * base^exponent. A negative base is allowed for whole exponents, and for odd roots, where
 * oddRootSign is the sign of the result (see Parser::oddRootSign) rather than 0.
 */
inline Jet power(const Jet &base, const Jet &exponent, double oddRootSign,
                 std::size_t order) noexcept {
    const double b = base.c[0];
    const double p = exponent.c[0];
    // 0^p stays 0 as long as p is positive.
    if (b == 0.0 && p > 0.0 && isConstant(base, order)) return constant(0.0);
    if (isConstant(exponent, order)) {
        if (std::floor(p) == p && std::abs(p) < 1.0e15) {
            Jet result = integerPower(base, p, order);
            result.c[0] = std::pow(b, p);
            return result;
        }
        if (b > 0.0) return realPower(base, p, order);
        if (b < 0.0 && oddRootSign != 0.0) {
            return scale(realPower(scale(base, -1.0, order), p, order), oddRootSign, order);
        }
        if (b == 0.0 && p > 0.0) {
            // x^2.5 has two derivatives at 0, x^(1/3) has none.
            Jet result = corner(0.0);
            for (std::size_t k = 1; k <= order && static_cast<double>(k) < p; ++k) {
                result.c[k] = 0.0;
            }
            return result;
        }
        return corner(std::pow(b, p));
    }
    if (b > 0.0) {
        Jet result = exponential(multiply(exponent, logarithm(base, order), order), order);
        result.c[0] = std::pow(b, p);
        return result;
    }
    return corner(std::pow(b, p));
}

inline Jet absolute(const Jet &u, std::size_t order) noexcept {
    if (u.c[0] > 0.0) return u;
    if (u.c[0] < 0.0) return scale(u, -1.0, order);
    // On the axis the first term that is not zero tells whether the curve crosses it.
    for (std::size_t k = 1; k <= order; ++k) {
        if (u.c[k] == 0.0) continue;
        if (k % 2 == 0) return u.c[k] > 0.0 ? u : scale(u, -1.0, order);
        Jet result = corner(0.0);
        for (std::size_t i = 1; i < k; ++i) result.c[i] = 0.0;
        return result;
    }
    return u;
}

/** min (sign -1) or max (sign 1) as fmin and fmax define them. */
inline Jet extremum(const Jet &a, const Jet &b, double sign, std::size_t order) noexcept {
    if (std::isnan(a.c[0])) return b;
    if (std::isnan(b.c[0])) return a;
    if (a.c[0] != b.c[0]) return sign * a.c[0] > sign * b.c[0] ? a : b;
    Jet result = corner(a.c[0]);
    for (std::size_t k = 1; k <= order && a.c[k] == b.c[k]; ++k) result.c[k] = a.c[k];
    return result;
}

/** Gamma through Stirling's series, which is accurate once the argument is large enough. */
inline Jet gammaFunction(const Jet &u, std::size_t order) noexcept {
    const double value = std::tgamma(u.c[0]);
    if (!std::isfinite(value)) return corner(value);
    if (u.c[0] < -160.0) return constant(value);  // Far below the smallest number.
    Jet product = constant(1.0);
    Jet v = u;
    while (v.c[0] < 12.0) {
        product = multiply(product, v, order);
        v.c[0] += 1.0;
    }
    static constexpr double kSeries[] = {1.0 / 12.0, -1.0 / 360.0, 1.0 / 1260.0, -1.0 / 1680.0};
    const Jet inverse = reciprocal(v, order);
    const Jet inverseSquare = multiply(inverse, inverse, order);
    Jet half = v;
    half.c[0] -= 0.5;
    Jet logGamma = subtract(multiply(half, logarithm(v, order), order), v, order);
    logGamma.c[0] += 0.91893853320467274178032973640562;  // ln(2π)/2
    Jet term = inverse;
    for (const double factor : kSeries) {
        logGamma = add(logGamma, scale(term, factor, order), order);
        term = multiply(term, inverseSquare, order);
    }
    Jet result = divide(exponential(logGamma, order), product, order);
    result.c[0] = value;
    return result;
}

/** outer(u) for a series "outer" in the distance from u.c[0]. */
inline Jet compose(const Jet &outer, Jet u, std::size_t order) noexcept {
    u.c[0] = 0.0;
    Jet result = constant(outer.c[order]);
    for (std::size_t k = order; k-- > 0;) {
        result = multiply(result, u, order);
        result.c[0] += outer.c[k];
    }
    return result;
}

/** n!/(n-k)! */
inline double fallingFactorial(std::size_t n, std::size_t k) noexcept {
    double result = 1.0;
    for (std::size_t i = 0; i < k; ++i) result *= static_cast<double>(n - i);
    return result;
}

}  // namespace jets
}  // namespace omnimath

#endif  // OMNIMATH_JETS_H
