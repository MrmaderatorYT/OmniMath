// Copyright 2026 CyberCraft Studio.
// SPDX-License-Identifier: Apache-2.0
//
// Exact numbers of the form q·√n·π^k·e^m and their sums, with rational q. That is what answers
// look like on paper: 7/12, √2/2, (√6-√2)/4, 2π/3. An operation returns its exact result or
// throws NotExact, for example when an integer does not fit or the root of 2+π is asked for.

#ifndef OMNIMATH_EXACT_H
#define OMNIMATH_EXACT_H

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <exception>
#include <map>
#include <numeric>
#include <string>
#include <tuple>
#include <utility>

namespace omnimath {

class NotExact final : public std::exception {
public:
    [[nodiscard]] const char *what() const noexcept override { return "No exact form"; }
};

struct Fraction {
    std::int64_t numerator = 0;
    std::int64_t denominator = 1;  // Positive; the fraction is always reduced.

    static constexpr std::int64_t kLargest = (std::int64_t{1} << 62) - 1;

    static std::int64_t add(std::int64_t a, std::int64_t b) {
        const std::int64_t sum = a + b;  // Both are at most kLargest, so this cannot overflow.
        if (sum > kLargest || sum < -kLargest) throw NotExact();
        return sum;
    }

    static std::int64_t multiply(std::int64_t a, std::int64_t b) {
        if (a != 0 && std::abs(b) > kLargest / std::abs(a)) throw NotExact();
        return a * b;
    }

    static Fraction of(std::int64_t numerator, std::int64_t denominator = 1) {
        if (denominator == 0) throw NotExact();
        const std::int64_t divisor = std::gcd(numerator, denominator);
        const std::int64_t sign = denominator < 0 ? -1 : 1;
        return {sign * numerator / divisor, sign * denominator / divisor};
    }

    /** The number a decimal literal was written as: 0.1 is 1/10, not the double nearest to it. */
    static Fraction ofDecimal(double value) {
        if (!(std::abs(value) <= 9.0e15)) throw NotExact();
        if (std::floor(value) == value) return {static_cast<std::int64_t>(value), 1};
        char text[40];
        std::snprintf(text, sizeof(text), "%.15g", value);
        if (std::strtod(text, nullptr) != value) throw NotExact();
        std::int64_t digits = 0;
        int decimals = 0;
        bool afterPoint = false;
        const char *current = text;
        if (*current == '-') ++current;
        for (; *current != '\0' && *current != 'e'; ++current) {
            if (*current == '.') {
                afterPoint = true;
                continue;
            }
            digits = digits * 10 + (*current - '0');
            if (afterPoint) ++decimals;
        }
        if (*current == 'e') decimals -= std::atoi(current + 1);
        std::int64_t scale = 1;
        for (int i = 0; i < decimals; ++i) scale = multiply(scale, 10);
        return of(value < 0.0 ? -digits : digits, scale);
    }

    [[nodiscard]] double value() const noexcept {
        return static_cast<double>(numerator) / static_cast<double>(denominator);
    }
    [[nodiscard]] bool isInteger() const noexcept { return denominator == 1; }

    [[nodiscard]] Fraction power(std::int64_t exponent) const {
        if (exponent < 0) return of(denominator, numerator).power(-exponent);
        if (numerator == 0) return {exponent == 0 ? 1 : 0, 1};
        if (denominator == 1 && std::abs(numerator) == 1) {
            return {exponent % 2 == 0 ? 1 : numerator, 1};
        }
        Fraction result{1, 1};
        for (std::int64_t i = 0; i < exponent; ++i) result = result * *this;
        return result;
    }

    /** The rational degree-th root of a positive fraction. */
    [[nodiscard]] Fraction root(std::int64_t degree) const {
        const auto integerRoot = [degree](std::int64_t number) {
            const std::int64_t candidate = std::llround(
                    std::pow(static_cast<double>(number), 1.0 / static_cast<double>(degree)));
            if (candidate < 1 || Fraction{candidate, 1}.power(degree).numerator != number) {
                throw NotExact();
            }
            return candidate;
        };
        if (numerator <= 0 || degree < 1) throw NotExact();
        return {integerRoot(numerator), integerRoot(denominator)};
    }

    friend Fraction operator+(const Fraction &a, const Fraction &b) {
        const std::int64_t divisor = std::gcd(a.denominator, b.denominator);
        const std::int64_t scaleA = b.denominator / divisor;
        const std::int64_t scaleB = a.denominator / divisor;
        return of(add(multiply(a.numerator, scaleA), multiply(b.numerator, scaleB)),
                  multiply(a.denominator, scaleA));
    }
    friend Fraction operator*(const Fraction &a, const Fraction &b) {
        const std::int64_t first = std::gcd(a.numerator, b.denominator);
        const std::int64_t second = std::gcd(b.numerator, a.denominator);
        if (a.numerator == 0 || b.numerator == 0) return {};
        return {multiply(a.numerator / first, b.numerator / second),
                multiply(a.denominator / second, b.denominator / first)};
    }
    friend bool operator==(const Fraction &a, const Fraction &b) noexcept {
        return a.numerator == b.numerator && a.denominator == b.denominator;
    }
};

class Exact final {
public:
    Exact() = default;
    Exact(const Fraction &value) {  // NOLINT(google-explicit-constructor)
        add(Unit{}, value);
    }
    Exact(std::int64_t value) : Exact(Fraction{value, 1}) {}  // NOLINT(google-explicit-constructor)

    static Exact pi(int power = 1) { return Exact(Unit{power, 0, 1}, Fraction{1, 1}); }
    static Exact e(int power = 1) { return Exact(Unit{0, power, 1}, Fraction{1, 1}); }

    /** √number for a number that is not negative. */
    static Exact squareRoot(const Fraction &number) {
        if (number.numerator < 0) throw NotExact();
        if (number.numerator == 0) return {};
        // √(p/q) = √(pq)/q
        std::int64_t rest = Fraction::multiply(number.numerator, number.denominator);
        if (rest > 1'000'000'000'000) {
            // Too large to look for square factors, but it may be a perfect square.
            return number.root(2);
        }
        std::int64_t outside = 1;
        std::int64_t inside = 1;
        for (std::int64_t factor = 2; factor * factor * factor <= rest; ++factor) {
            bool odd = false;
            while (rest % factor == 0) {
                rest /= factor;
                if (odd) outside *= factor;
                odd = !odd;
            }
            if (odd) inside *= factor;
        }
        // What is left is 1, a prime, or a product of two primes.
        const std::int64_t whole = std::llround(std::sqrt(static_cast<double>(rest)));
        if (whole * whole == rest) outside *= whole;
        else inside *= rest;
        return Exact(Unit{0, 0, inside}, Fraction::of(outside, number.denominator));
    }

    [[nodiscard]] bool isZero() const noexcept { return terms_.empty(); }

    [[nodiscard]] bool isRational() const noexcept {
        return terms_.empty() || (terms_.size() == 1 && terms_.begin()->first == Unit{});
    }

    /** This number if it is rational. */
    [[nodiscard]] Fraction rational() const {
        if (!isRational()) throw NotExact();
        return terms_.empty() ? Fraction{} : terms_.begin()->second;
    }

    [[nodiscard]] std::int64_t integer() const {
        const Fraction fraction = rational();
        if (!fraction.isInteger()) throw NotExact();
        return fraction.numerator;
    }

    /** q if this number is q·π. */
    [[nodiscard]] Fraction multipleOfPi() const {
        if (terms_.empty()) return {};
        if (terms_.size() != 1 || !(terms_.begin()->first == Unit{1, 0, 1})) throw NotExact();
        return terms_.begin()->second;
    }

    /** m if this number is e^m. */
    [[nodiscard]] std::int64_t logarithm() const {
        if (terms_.size() != 1) throw NotExact();
        const auto &[unit, coefficient] = *terms_.begin();
        if (!(coefficient == Fraction{1, 1}) || !(unit == Unit{0, unit.ePower, 1})) {
            throw NotExact();
        }
        return unit.ePower;
    }

    [[nodiscard]] double value() const noexcept {
        double total = 0.0;
        for (const auto &[unit, coefficient] : terms_) total += valueOf(unit, coefficient);
        return total;
    }

    [[nodiscard]] int sign() const {
        double total = 0.0;
        double largest = 0.0;
        for (const auto &[unit, coefficient] : terms_) {
            const double term = valueOf(unit, coefficient);
            total += term;
            largest = std::max(largest, std::abs(term));
        }
        // No sum of different units is zero, but this one is too close to it to tell its sign.
        if (!terms_.empty() && !(std::abs(total) > 1.0e-9 * largest)) throw NotExact();
        return (total > 0.0) - (total < 0.0);
    }

    friend Exact operator+(Exact a, const Exact &b) {
        for (const auto &[unit, coefficient] : b.terms_) a.add(unit, coefficient);
        return a;
    }
    friend Exact operator-(const Exact &a) { return a * Exact(-1); }
    friend Exact operator-(const Exact &a, const Exact &b) { return a + -b; }

    friend Exact operator*(const Exact &a, const Exact &b) {
        Exact result;
        for (const auto &[unitA, coefficientA] : a.terms_) {
            for (const auto &[unitB, coefficientB] : b.terms_) {
                // √(gm)·√(gn) = g√(mn)
                const std::int64_t common = std::gcd(unitA.radicand, unitB.radicand);
                Unit unit{unitA.piPower + unitB.piPower, unitA.ePower + unitB.ePower,
                          Fraction::multiply(unitA.radicand / common, unitB.radicand / common)};
                if (std::abs(unit.piPower) > kLargestPower || std::abs(unit.ePower) > kLargestPower) {
                    throw NotExact();
                }
                result.add(unit, coefficientA * coefficientB * Fraction{common, 1});
            }
        }
        return result;
    }

    friend Exact operator/(const Exact &a, const Exact &b) { return a * b.reciprocal(); }
    friend bool operator==(const Exact &a, const Exact &b) { return a.terms_ == b.terms_; }

    [[nodiscard]] Exact power(std::int64_t exponent) const {
        if (isRational() && !isZero()) return rational().power(exponent);
        if (std::abs(exponent) > kLargestPower) throw NotExact();
        const Exact base = exponent < 0 ? reciprocal() : *this;
        Exact result(1);
        for (std::int64_t i = 0; i < std::abs(exponent); ++i) result = result * base;
        return result;
    }

    [[nodiscard]] Exact power(const Fraction &exponent) const {
        if (exponent.isInteger()) return power(exponent.numerator);
        if (isZero()) {
            if (exponent.numerator < 0) throw NotExact();
            return {};
        }
        if (exponent.denominator == 2) return power(exponent.numerator).squareRoot();
        return rational().root(exponent.denominator).power(exponent.numerator);
    }

    [[nodiscard]] Exact squareRoot() const {
        if (isZero()) return {};
        if (terms_.size() == 1) {
            const auto &[unit, coefficient] = *terms_.begin();
            if (unit.radicand != 1 || unit.piPower % 2 != 0 || unit.ePower % 2 != 0) {
                throw NotExact();
            }
            return squareRoot(coefficient) * pi(unit.piPower / 2) * e(unit.ePower / 2);
        }
        // √(a+b√c) = √((a+s)/2) ± √((a-s)/2) with s = √(a²-b²c), if that is rational.
        if (terms_.size() != 2 || !(terms_.begin()->first == Unit{}) || sign() < 0) {
            throw NotExact();
        }
        const auto &[unit, coefficient] = *terms_.rbegin();
        if (unit.piPower != 0 || unit.ePower != 0) throw NotExact();
        const Fraction a = terms_.begin()->second;
        const Fraction s = squareRoot(a * a + coefficient * coefficient *
                                      Fraction{-unit.radicand, 1}).rational();
        const Fraction half{1, 2};
        const Exact first = squareRoot((a + s) * half);
        const Exact second = squareRoot((a + s * Fraction{-1, 1}) * half);
        return coefficient.numerator > 0 ? first + second : first - second;
    }

    /** The number in the notation of the app, such as "(sqrt(6)-sqrt(2))/4". */
    [[nodiscard]] std::string toString() const {
        if (terms_.empty()) return "0";
        // Roots share one fraction line: (2+√3)/4 rather than 1/2+√3/4.
        std::int64_t shared = 1;
        bool onlyRoots = terms_.size() > 1;
        for (const auto &[unit, coefficient] : terms_) {
            onlyRoots = onlyRoots && unit.piPower == 0 && unit.ePower == 0;
            shared = Fraction::multiply(shared, coefficient.denominator /
                                                std::gcd(shared, coefficient.denominator));
        }
        if (onlyRoots && shared > 1) {
            return "(" + (*this * Exact(shared)).toString() + ")/" + std::to_string(shared);
        }
        // Start with a positive term if there is one: √2-1 rather than -1+√2.
        auto first = terms_.begin();
        while (first != terms_.end() && first->second.numerator < 0) ++first;
        if (first == terms_.end()) first = terms_.begin();
        const std::string denominator = denominatorOf(*first);
        bool common = terms_.size() > 1 && !denominator.empty();
        for (const auto &term : terms_) common = common && denominatorOf(term) == denominator;

        std::string text;
        const auto append = [&](const auto &term) {
            if (term.second.numerator < 0) text.push_back('-');
            else if (!text.empty()) text.push_back('+');
            text += numeratorOf(term);
            const std::string divisor = denominatorOf(term);
            if (!common && !divisor.empty()) text += "/" + divisor;
        };
        append(*first);
        for (auto term = terms_.begin(); term != terms_.end(); ++term) {
            if (term != first) append(*term);
        }
        return common ? "(" + text + ")/" + denominator : text;
    }

private:
    static constexpr int kLargestPower = 64;
    static constexpr std::size_t kMaxTerms = 16;

    /** √radicand·π^piPower·e^ePower; the radicand has no square factors. */
    struct Unit {
        int piPower = 0;
        int ePower = 0;
        std::int64_t radicand = 1;

        friend bool operator<(const Unit &a, const Unit &b) noexcept {
            return std::tie(a.piPower, a.ePower, a.radicand) <
                   std::tie(b.piPower, b.ePower, b.radicand);
        }
        friend bool operator==(const Unit &a, const Unit &b) noexcept {
            return a.piPower == b.piPower && a.ePower == b.ePower && a.radicand == b.radicand;
        }
    };

    Exact(const Unit &unit, const Fraction &coefficient) { add(unit, coefficient); }

    void add(const Unit &unit, const Fraction &coefficient) {
        const auto term = terms_.emplace(unit, Fraction{}).first;
        term->second = term->second + coefficient;
        if (term->second.numerator == 0) terms_.erase(term);
        if (terms_.size() > kMaxTerms) throw NotExact();
    }

    static double valueOf(const Unit &unit, const Fraction &coefficient) noexcept {
        return coefficient.value() * std::sqrt(static_cast<double>(unit.radicand)) *
               std::pow(3.14159265358979323846, unit.piPower) *
               std::pow(2.71828182845904523536, unit.ePower);
    }

    [[nodiscard]] Exact reciprocal() const {
        if (terms_.empty()) throw NotExact();
        const Unit shared = terms_.begin()->first;
        if (terms_.size() == 1) {
            const Fraction coefficient = terms_.begin()->second;
            // 1/(q√n) = √n/(qn)
            return Exact(Unit{-shared.piPower, -shared.ePower, shared.radicand},
                         Fraction::of(coefficient.denominator, Fraction::multiply(
                                 coefficient.numerator, shared.radicand)));
        }
        // Multiplying by a+b√p for every a-b√p in the denominator leaves a rational number there.
        Exact numerator = pi(-shared.piPower) * e(-shared.ePower);
        Exact denominator = *this * numerator;
        while (!denominator.isRational()) {
            std::int64_t prime = 0;
            for (const auto &[unit, coefficient] : denominator.terms_) {
                if (unit.piPower != 0 || unit.ePower != 0) throw NotExact();
                if (prime == 0 && unit.radicand > 1) prime = smallestFactor(unit.radicand);
            }
            Exact conjugate;
            for (const auto &[unit, coefficient] : denominator.terms_) {
                conjugate.add(unit, unit.radicand % prime == 0
                                    ? coefficient * Fraction{-1, 1} : coefficient);
            }
            numerator = numerator * conjugate;
            denominator = denominator * conjugate;
        }
        const Fraction rest = denominator.rational();
        return numerator * Exact(Fraction::of(rest.denominator, rest.numerator));
    }

    static std::int64_t smallestFactor(std::int64_t number) {
        for (std::int64_t factor = 2; factor * factor <= number; ++factor) {
            if (number % factor == 0) return factor;
        }
        return number;
    }

    static std::string powerOf(const char *name, int power) {
        return power == 1 ? name : name + ("^" + std::to_string(power));
    }

    // The digits and symbols above the line of a fraction, without its sign.
    static std::string numeratorOf(const std::pair<const Unit, Fraction> &term) {
        const Unit &unit = term.first;
        const std::int64_t digits = std::abs(term.second.numerator);
        std::string text;
        if (unit.radicand > 1) text += "sqrt(" + std::to_string(unit.radicand) + ")";
        if (unit.piPower > 0) text += powerOf("pi", unit.piPower);
        if (unit.ePower > 0) text += (text.empty() ? "" : "*") + powerOf("e", unit.ePower);
        if (text.empty() || digits != 1) {
            // "2e^3" would be read as a number in scientific notation.
            const bool separate = !text.empty() && text[0] == 'e';
            text.insert(0, std::to_string(digits) + (separate ? "*" : ""));
        }
        return text;
    }

    // What is below it, or nothing for 1.
    static std::string denominatorOf(const std::pair<const Unit, Fraction> &term) {
        const Unit &unit = term.first;
        std::string text;
        if (unit.piPower < 0) text += powerOf("pi", -unit.piPower);
        if (unit.ePower < 0) text += (text.empty() ? "" : "*") + powerOf("e", -unit.ePower);
        const std::int64_t digits = term.second.denominator;
        if (digits == 1) return text.find('*') == std::string::npos ? text : "(" + text + ")";
        if (text.empty()) return std::to_string(digits);
        return "(" + std::to_string(digits) + (text[0] == 'e' ? "*" : "") + text + ")";
    }

    std::map<Unit, Fraction> terms_;
};

namespace exact {

/** The sine of an angle in degrees if square roots can express it. */
inline Exact sine(const Fraction &degrees) {
    if (!degrees.isInteger()) throw NotExact();
    std::int64_t angle = degrees.numerator % 360;
    if (angle < 0) angle += 360;
    if (angle >= 180) return -sine(Fraction{angle - 180, 1});
    if (angle > 90) angle = 180 - angle;
    const auto root = [](std::int64_t number) { return Exact::squareRoot(Fraction{number, 1}); };
    const Exact quarter(Fraction{1, 4});
    switch (angle) {
        case 0: return Exact();
        case 15: return (root(6) - root(2)) * quarter;
        case 18: return (root(5) - Exact(1)) * quarter;
        case 30: return Exact(Fraction{1, 2});
        case 45: return root(2) * Exact(Fraction{1, 2});
        case 54: return (root(5) + Exact(1)) * quarter;
        case 60: return root(3) * Exact(Fraction{1, 2});
        case 75: return (root(6) + root(2)) * quarter;
        case 90: return Exact(1);
        default: throw NotExact();
    }
}

inline Exact cosine(const Fraction &degrees) {
    return sine(Fraction{90, 1} + degrees * Fraction{-1, 1});
}

/** The angle in degrees between -90° and 90° whose sine is known to be the value. */
inline Fraction inverseSine(const Exact &value) {
    for (const std::int64_t angle : {0, 15, 18, 30, 45, 54, 60, 75, 90}) {
        const Exact candidate = sine(Fraction{angle, 1});
        if (candidate == value) return {angle, 1};
        if (-candidate == value) return {-angle, 1};
    }
    throw NotExact();
}

inline Fraction inverseTangent(const Exact &value) {
    for (const std::int64_t angle : {0, 15, 30, 45, 60, 75}) {
        const Fraction degrees{angle, 1};
        const Exact candidate = sine(degrees) / cosine(degrees);
        if (candidate == value) return degrees;
        if (-candidate == value) return {-angle, 1};
    }
    throw NotExact();
}

/** The rational p with base^p = value. */
inline Fraction logarithm(const Fraction &value, const Fraction &base) {
    if (value.numerator <= 0 || base.numerator <= 0 || base == Fraction{1, 1}) throw NotExact();
    const double exponent = std::log(value.value()) / std::log(base.value());
    for (std::int64_t denominator = 1; denominator <= 6; ++denominator) {
        const double scaled = exponent * static_cast<double>(denominator);
        const double numerator = std::round(scaled);
        if (std::abs(scaled - numerator) > 1.0e-9 || std::abs(numerator) > 1000.0) continue;
        const auto power = static_cast<std::int64_t>(numerator);
        if (base.power(power) == value.power(denominator)) return Fraction::of(power, denominator);
    }
    throw NotExact();
}

}  // namespace exact
}  // namespace omnimath

#endif  // OMNIMATH_EXACT_H
