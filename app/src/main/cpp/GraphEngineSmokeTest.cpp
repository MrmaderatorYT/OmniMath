#include <cassert>
#include <iostream>

#include "GraphEngine.cpp"

namespace {

using namespace omnimath;

double valueOf(const std::string &source, double x = 0.0, bool degrees = false,
               bool removeNoise = false, double t = 0.0) {
    ParameterValues parameters{};
    for (std::size_t i = 0; i < parameters.size(); ++i) {
        parameters[i] = 2.0 + static_cast<double>(i);  // a=2, b=3, c=4, ...
    }
    const auto compiled = compileExpression(source);
    return Evaluator(compiled->program, degrees, parameters, removeNoise).evaluate(x, 0.0, t);
}

bool near(double actual, double expected, double tolerance = 1.0e-9) {
    return std::abs(actual - expected) <= tolerance;
}

using Rows = std::vector<std::string>;

ErrorCode errorOf(const std::string &source, const Rows &rows = {}) {
    try {
        compileExpression(source, rows);
    } catch (const EngineError &error) {
        return error.code();
    }
    return ErrorCode::Internal;
}

// The value of the last row of a project at x. Sliders are 1.
double lastOf(const Rows &rows, double x = 0.0, bool degrees = false) {
    ParameterValues parameters{};
    parameters.fill(1.0);
    const auto compiled = compileExpression(rows.back(), rows);
    return Evaluator(compiled->program, degrees, parameters).evaluate(x, 0.0);
}

// The exact value of an expression, or "" if it has none. The parameters are a=2, b=1/2.
std::string exactOf(const std::string &source, bool degrees = false, const Rows &rows = {}) {
    ParameterValues parameters{};
    parameters[0] = 2.0;
    parameters[1] = 0.5;
    return calculateExactly(compileExpression(source, rows)->program, parameters, degrees);
}

std::vector<float> pointsOf(const std::string &source, const Rows &rows = {}) {
    ParameterValues parameters{};
    parameters.fill(1.0);
    std::atomic<std::uint64_t> cancellation{0};
    return generatePoints(*compileExpression(source, rows),
                          Viewport{-10.0, 10.0, -10.0, 10.0, 20.0, 20.0}, 1'000,
                          cancellation, 0, false, parameters);
}

double integralOf(const std::string &source, double a, double b) {
    ParameterValues parameters{};
    const auto compiled = compileExpression(source);
    Evaluator evaluator(compiled->program, false, parameters);
    return numericalIntegral(evaluator, a, b);
}

struct Extent {
    float xMin = 1.0e30f, xMax = -1.0e30f, yMin = 1.0e30f, yMax = -1.0e30f;
};

Extent extentOf(const std::string &source, bool degrees = false) {
    ParameterValues parameters{};
    parameters.fill(1.0);
    std::atomic<std::uint64_t> cancellation{0};
    const auto points = generatePoints(*compileExpression(source),
                                       Viewport{-10.0, 10.0, -10.0, 10.0, 20.0, 20.0}, 1'000,
                                       cancellation, 0, degrees, parameters);
    Extent extent;
    for (std::size_t i = 0; i + 1 < points.size(); i += 2) {
        if (!std::isfinite(points[i])) continue;
        extent.xMin = std::min(extent.xMin, points[i]);
        extent.xMax = std::max(extent.xMax, points[i]);
        extent.yMin = std::min(extent.yMin, points[i + 1]);
        extent.yMax = std::max(extent.yMax, points[i + 1]);
    }
    return extent;
}

void testNotation() {
    // Products of single letters, constants and a trailing function.
    assert(near(valueOf("y=ax^2+bx+c", 5.0), 2 * 25 + 3 * 5 + 4));
    assert(near(valueOf("xsin(x)", 2.0), 2 * std::sin(2.0)));
    assert(near(valueOf("2pix", 3.0), 6 * kPi));
    assert(near(valueOf("abcos(0)"), 6.0));
    assert(near(valueOf("ab(x+1)", 1.0), 12.0));
    assert(near(valueOf("xasin(x)", 1.0), kPi / 2));
    assert(compileExpression("xy=1")->kind == ExpressionKind::Implicit);
    assert(compileExpression("y=ax^2+bx+c")->variableMask == 0x7u);
    assert(valueOf("asin(1)") == std::asin(1.0));
    // Misspelled functions stay errors.
    for (const char *source : {"sen(x)", "nosuch(2)", "sinx", "sine(x)", "foo2", "lnx"}) {
        assert(errorOf(source) == ErrorCode::UnknownName);
    }

    // Absolute value bars.
    assert(near(valueOf("|x|", -3.0), 3.0));
    assert(near(valueOf("2|x-1|+1", -3.0), 9.0));
    assert(near(valueOf("||x|-5|", -3.0), 2.0));
    assert(near(valueOf("|x||x-1|", -3.0), 12.0));
    assert(near(valueOf("|(|x|+1)*x|", -3.0), 12.0));
    assert(near(valueOf("|x|^2/|x|", -3.0), 3.0));
    assert(near(valueOf("max(|x|,1)", -3.0), 3.0));
    assert(errorOf("|x+1") == ErrorCode::MissingBar);

    // Powers of functions, inverses and textbook names.
    const double squared = std::sin(0.7) * std::sin(0.7);
    assert(near(valueOf("sin^2(x)", 0.7), squared));
    assert(near(valueOf("sin^2 x", 0.7), squared));
    assert(near(valueOf("sin^2(x)+cos^2(x)", 0.7), 1.0));
    assert(near(valueOf("3sin^a(x)", 0.7), 3 * squared));
    assert(near(valueOf("sin^-1(x)", 0.5), std::asin(0.5)));
    assert(near(valueOf("tan^(-1)(x)", 0.5), std::atan(0.5)));
    assert(near(valueOf("sin^-2(x)", 0.7), 1.0 / squared));
    assert(errorOf("ln^-1(x)") == ErrorCode::NoInverseFunction);
    assert(near(valueOf("arcsin(0.5)+arccos(0.5)"), kPi / 2));
    assert(near(valueOf("arctan(1)+arctg(1)"), kPi / 2));
    assert(near(valueOf("tg(x)ctg(x)", 0.7), 1.0));
    assert(near(valueOf("lg(1000)"), 3.0));
    assert(near(valueOf("f(x)=x^2+1", 3.0), 10.0));

    // An argument without parentheses takes the whole product, as it is read aloud.
    assert(near(valueOf("sin 2x", 0.7), std::sin(1.4)));
    assert(near(valueOf("2sin x cos x", 0.7), std::sin(1.4)));
    assert(near(valueOf("sin ax", 0.7), std::sin(1.4)));
    assert(near(valueOf("sin 2(x+1)", 0.7), std::sin(3.4)));
    assert(near(valueOf("cos x(1+x)", 0.7), std::cos(0.7) * 1.7));
    assert(near(valueOf("sqrt 4x", 3.0), 6.0));

    // Odd roots of negative numbers are real when the exponent is written as a fraction.
    assert(near(valueOf("x^(1/3)", -8.0), -2.0));
    assert(near(valueOf("x^(2/3)", -8.0), 4.0));
    assert(near(valueOf("x^(-1/3)", -8.0), -0.5));
    assert(near(valueOf("x^(1/3)", 8.0), 2.0));
    assert(std::isnan(valueOf("x^(1/2)", -4.0)));
    assert(std::isnan(valueOf("x^0.2", -4.0)));
}

void testPrecision() {
    assert(valueOf("sin(180)", 0, true) == 0.0);
    assert(valueOf("cos(90)", 0, true) == 0.0);
    assert(valueOf("cos(-540)", 0, true) == -1.0);
    assert(valueOf("cot(90)", 0, true) == 0.0);
    assert(!std::isfinite(valueOf("tan(90)", 0, true)));
    assert(!std::isfinite(valueOf("sec(270)", 0, true)));
    assert(valueOf("sin(pi)") == 0.0);
    assert(valueOf("cos(3pi/2)") == 0.0);
    assert(valueOf("sin(-pi/2)") == -1.0);
    assert(!std::isfinite(valueOf("tan(pi/2)")));
    assert(near(valueOf("sin(30)", 0, true), 0.5));
    assert(near(valueOf("sin(1e9)"), std::sin(1.0e9), 0.0));
    for (const char *source : {"sin(ln(x))", "cos(ln(x))", "tan(ln(x))", "cot(ln(x))"}) {
        assert(std::isnan(valueOf(source, -1.0)) && std::isnan(valueOf(source, -1.0, true)));
    }

    // The calculator hides cancellation noise but never touches exact integers.
    assert(valueOf("0.1+0.2-0.3", 0, false, true) == 0.0);
    assert(valueOf("sqrt(2)^2-2", 0, false, true) == 0.0);
    assert(valueOf("1000000000000001-1000000000000000", 0, false, true) == 1.0);
    assert(valueOf("1e-20+1e-21", 0, false, true) > 0.0);
    assert(valueOf("0.1+0.2-0.3") != 0.0);

    // An error in the last digit does not decide about a whole step there, in degrees.
    const struct {
        const char *source;
        double value;
    } steps[] = {
            {"floor(tan(45))", 1.0}, {"trunc(sec(60))", 2.0}, {"round(sin(30))", 1.0},
            {"ceil(acos(-1/2))", 120.0}, {"floor(asin(1/2))", 30.0}, {"asin(cot(225))", 90.0},
            {"acosh(tan(45))", 0.0}, {"(3tan(45))!", 6.0}, {"nCr(5,2tan(45))", 10.0},
            {"mod(7,0.1)", 0.0}, {"-7%0.1", 0.0}, {"mod(9e,e)", 0.0},
            // These are what they look like.
            {"mod(7.25,0.5)", 0.25}, {"mod(1e16,3)", 1.0}, {"mod(1e15+1,1e15)", 1.0},
            {"floor(2.9999999999)", 2.0}, {"floor(1e15+0.5)", 1.0e15}, {"round(-2.5)", -3.0},
    };
    for (const auto &step : steps) {
        if (!near(valueOf(step.source, 0, true, true), step.value, 1.0e-12)) {
            std::cerr << step.source << " is " << valueOf(step.source, 0, true, true) << "\n";
            assert(false);
        }
    }
    assert(std::isnan(valueOf("mod(5.5,0)", 0, true, true)));
    assert(std::isnan(valueOf("asin(1.000001)", 0, true, true)));
}

void testIntegrals() {
    assert(near(integralOf("sin(pi*x)^2", 0, 8), 4.0, 1.0e-8));
    assert(near(integralOf("sin(pi*x)^2", 0, 4), 2.0, 1.0e-8));
    assert(near(integralOf("sin(64pi*x)^2", 0, 8), 4.0, 1.0e-7));
    assert(near(integralOf("exp(-100*(x-3)^2)", -10, 10), std::sqrt(kPi) / 10.0, 1.0e-8));
    assert(near(integralOf("abs(x)", -1, 2), 2.5, 1.0e-8));
    assert(near(integralOf("floor(x)", 0, 4), 6.0, 1.0e-7));
    assert(near(integralOf("1/sqrt(x)", 0, 1), 2.0, 1.0e-6));
    assert(near(integralOf("ln(x)", 0, 1), -1.0, 1.0e-7));
    assert(near(integralOf("1/x", 1, kE), 1.0, 1.0e-8));
    for (const double upper : {1.0, 2.0, 3.0}) {
        assert(std::isnan(integralOf("1/x", -1, upper)));
    }
    assert(std::isnan(integralOf("1/(3x-1)", 0, 1)));
    assert(std::isnan(integralOf("1/x^2", 0, 1)));
    assert(std::isnan(integralOf("tan(x)", 0, 3)));
    assert(std::isnan(integralOf("sqrt(x)", -1, 1)));
}

void testCurveRanges() {
    // Closed curves need one turn, sin(theta/3) needs three, a spiral keeps going.
    assert(near(extentOf("r=theta").xMax, 12 * kPi, 1.0e-3));
    assert(extentOf("r=2").xMax == 2.0f);
    assert(near(extentOf("r=1+cos(theta/2)").xMax, 2.0, 1.0e-3));
    // (t,t^2) shows both branches of the parabola.
    const Extent parabola = extentOf("(t,t^2)");
    assert(parabola.xMin < -30.0f && parabola.xMax > 30.0f && parabola.yMin < 0.01f);
    const Extent circle = extentOf("(cos(t),sin(t))", true);
    assert(near(circle.xMin, -1.0, 1.0e-4) && near(circle.yMax, 1.0, 1.0e-4));
    // A restriction on t sets the range.
    const Extent restricted = extentOf("(t,t^2) {-5<t<2pi}");
    assert(near(restricted.xMin, -5.0, 1.0e-3) && near(restricted.xMax, 2 * kPi, 1.0e-3));
    assert(near(extentOf("r=theta {0<=theta<=pi}").xMin, -kPi, 1.0e-3));
    assert(near(extentOf("(t,1) {t>3}").xMin, 3.0, 1.0e-3));
    assert(extentOf("(t,1) {5<t<3}").xMax < 0.0f);
}

void testDefinitions() {
    // Functions use each other whatever the order of their rows.
    assert(lastOf({"f(x)=x^2", "g(x)=f(x-1)+2", "g(x)"}, 4.0) == 11.0);
    assert(lastOf({"g(x)=f(x-1)+2", "f(x)=x^2", "y=g(f(x))"}, 2.0) == 11.0);
    assert(lastOf({"F(X) = x^2", "y = 2f(3) + xf(x)"}, 2.0) == 26.0);
    assert(lastOf({"s(t)=5t^2", "s(x)"}, 2.0) == 20.0);
    assert(lastOf({"f(u)=u^2"}, 3.0) == 9.0);
    // The argument hides a constant of the same name, and only in its own function.
    assert(lastOf({"a=5", "f(a)=2a", "f(x)+a"}, 1.0) == 7.0);
    // Constants, also through each other. A letter nobody defines stays a slider.
    assert(lastOf({"a=5", "b=2a+1", "y=bx"}, 2.0) == 22.0);
    assert(compileExpression("y=ax+k", {"a=5"})->variableMask == 1u << ('k' - 'a'));
    assert(compileExpression("f(x)", {"f(x)=mx"})->variableMask == 1u << ('m' - 'a'));
    assert(near(lastOf({"a=1/3", "x^a"}, -8.0), -2.0));
    // A long constant is called rather than copied.
    assert(lastOf({"a=1+2+3+4+5+6+7+8+9+10+11+12", "a*x"}, 2.0) == 156.0);
    // "f(x)" without a definition is still the slider f times x.
    assert(lastOf({"y=f(x)"}, 3.0) == 3.0);
    // The restriction belongs to the function.
    assert(std::isnan(lastOf({"f(x)=x^2 {x>0}", "f(x)"}, -1.0)));
    assert(lastOf({"f(x)=x^2 {x>0} {x<5}", "f(x)"}, 2.0) == 4.0);
    assert(std::isnan(lastOf({"f(x)=x^2 {x>0} {x<5}", "f(x)"}, 6.0)));

    assert(compileExpression("a=5")->kind == ExpressionKind::Definition);
    assert(compileExpression("a=2b+1")->kind == ExpressionKind::Definition);
    assert(compileExpression("a=x^2")->kind == ExpressionKind::Implicit);
    assert(compileExpression("s(t)=5t^2")->kind == ExpressionKind::Explicit);
    assert(compileExpression("r=f(theta)", {"f(x)=1+x"})->kind == ExpressionKind::Polar);
    assert(compileExpression("z=f(x)*f(y)", {"f(x)=x^2"})->kind == ExpressionKind::Surface);
    assert(pointsOf("a=5").empty());

    assert(errorOf("f(x)=f(x-1)+1", {"f(x)=f(x-1)+1"}) == ErrorCode::CircularDefinition);
    assert(errorOf("a=b", {"a=b", "b=a"}) == ErrorCode::CircularDefinition);
    assert(errorOf("y=a", {"a=b", "b=a"}) == ErrorCode::CircularDefinition);
    assert(errorOf("y=c", {"a=b", "b=a", "c=a"}) == ErrorCode::BrokenDefinition);
    assert(errorOf("y=f(x)", {"f(x)=1+"}) == ErrorCode::BrokenDefinition);
    // Two rows may both be called f(x) until something needs to know which one is meant.
    assert(errorOf("f(x)=x^2", {"f(x)=x^2", "f(x)=x^3"}) == ErrorCode::Internal);
    assert(errorOf("y=f(x)", {"f(x)=x^2", "f(x)=x^3"}) == ErrorCode::DuplicateDefinition);
    assert(errorOf("f(x)=x+t") == ErrorCode::UnboundVariable);
    assert(errorOf("f(x)=x+y") == ErrorCode::UnboundVariable);
    assert(errorOf("a=5 {x>0}") == ErrorCode::UnboundVariable);
    assert(errorOf("y=f", {"f(x)=x^2"}) == ErrorCode::WrongArguments);
    assert(errorOf("y=f(1,2)", {"f(x)=x^2"}) == ErrorCode::WrongArguments);
    assert(errorOf("f(x)=") == ErrorCode::MissingSide);
    // The last answer is known only to the calculator.
    assert(errorOf("2ans") == ErrorCode::UnknownName);
    assert(lastOf({"ans=7", "2ans+1"}) == 15.0);

    // In this chain every function calls the previous one twice, which doubles the work each time.
    const std::string names = "abcdfghijklmnopq";
    Rows chain{"a(x)=x+1"};
    for (std::size_t i = 1; i < names.size(); ++i) {
        const std::string call = std::string(1, names[i - 1]) + "(x)";
        chain.push_back(std::string(1, names[i]) + "(x)=" + call + "+" + call);
    }
    assert(lastOf({chain.begin(), chain.begin() + 11}, 1.0) == 2048.0);
    assert(errorOf(chain[14], chain) == ErrorCode::TooComplex);
    assert(errorOf(chain[15], chain) == ErrorCode::BrokenDefinition);
}

void testDerivatives() {
    // Functions and what differentiating them on paper gives.
    const struct {
        const char *function;
        const char *derivative;
    } pairs[] = {
            {"x^3-2x", "3x^2-2"}, {"1/x", "-1/x^2"}, {"(x+1)/(x^2+1)", "(1-2x-x^2)/(x^2+1)^2"},
            {"sin(2x)", "2cos(2x)"}, {"cos(x)^2", "-sin(2x)"}, {"tan(x)", "sec(x)^2"},
            {"cot(x)", "-csc(x)^2"}, {"sec(x)", "sec(x)tan(x)"}, {"csc(x)", "-csc(x)cot(x)"},
            {"asin(x/3)", "1/sqrt(9-x^2)"}, {"acos(x/3)", "-1/sqrt(9-x^2)"},
            {"atan(x)", "1/(1+x^2)"}, {"atan2(x,2)", "2/(4+x^2)"}, {"atan2(2,x)", "-2/(4+x^2)"},
            {"sinh(x)", "cosh(x)"}, {"cosh(x)", "sinh(x)"}, {"tanh(x)", "1/cosh(x)^2"},
            {"asinh(x)", "1/sqrt(x^2+1)"}, {"acosh(x+4)", "1/sqrt((x+4)^2-1)"},
            {"atanh(x/3)", "3/(9-x^2)"}, {"sqrt(x+3)", "1/(2sqrt(x+3))"},
            {"cbrt(x)", "1/(3cbrt(x)^2)"}, {"x^(1/3)", "1/(3cbrt(x)^2)"},
            {"x^(2/3)", "2/(3cbrt(x))"}, {"root(x,5)", "1/(5root(x,5)^4)"},
            {"abs(x)", "sign(x)"}, {"|x^2-1|", "2x*sign(x^2-1)"}, {"e^x", "e^x"},
            {"exp2(x)", "ln(2)exp2(x)"}, {"2^x", "ln(2)2^x"}, {"ln(x+3)", "1/(x+3)"},
            {"log2(x+3)", "1/((x+3)ln(2))"}, {"log(x+3)", "1/((x+3)ln(10))"},
            {"log(x+3,5)", "1/((x+3)ln(5))"}, {"(x+3)^x", "(x+3)^x*(ln(x+3)+x/(x+3))"},
            {"floor(x)+ceil(x)+round(x)+trunc(x)+sign(x)", "0"}, {"x%2", "1"},
            {"mod(x^2,3)", "2x"}, {"min(x,x^2)", "{0<x<1: 2x, x<0: 1, 1}"},
            {"max(x,x^2)", "{0<x<1: 1, 2x}"}, {"clamp(x,-1,1)", "{|x|<1: 1, 0}"},
            {"hypot(x,2)", "x/sqrt(x^2+4)"}, {"deg(x)", "180/pi"}, {"rad(x)", "pi/180"},
            {"5!+x", "1"}, {"x*nCr(5,2)", "10"},
            {"{x<0: -x, x^2}", "{x<0: -1, 2x}"}, {"sum(n,1,4,x^n)", "1+2x+3x^2+4x^3"},
            {"prod(n,1,3,x+n)", "3x^2+12x+11"}, {"f(f(x))", "4x^3"},
    };
    for (const auto &pair : pairs) {
        for (const double x : {-2.3, -0.7, 0.4, 0.9, 2.6}) {
            const double expected = lastOf({"f(x)=x^2", pair.derivative}, x);
            const double actual = lastOf(
                    {"f(x)=x^2", "g(x)=" + std::string(pair.function), "g'(x)"}, x);
            if (!near(actual, expected, 1.0e-11 * (1.0 + std::abs(expected)))) {
                std::cerr << pair.function << " at " << x << ": " << actual << " instead of "
                          << expected << "\n";
                assert(false);
            }
        }
    }
    // In degrees one unit of the angle is π/180.
    assert(near(lastOf({"f(x)=sin(x)", "f'(x)"}, 60.0, true), 0.5 * kPi / 180.0, 1.0e-15));
    assert(near(lastOf({"f(x)=asin(x)", "f'(x)"}, 0.0, true), 180.0 / kPi, 1.0e-12));

    // Higher orders, derivatives inside derivatives, and " for the two primes of keyboards.
    assert(near(lastOf({"f(x)=sin(2x)", "f''(x)"}, 0.3), -4.0 * std::sin(0.6)));
    assert(near(lastOf({"f(x)=sin(2x)", "f\"(x)"}, 0.3), -4.0 * std::sin(0.6)));
    assert(near(lastOf({"f(x)=sin(x)", "f'''''''(x)"}, 0.3), -std::cos(0.3)));
    assert(near(lastOf({"f(x)=x^4", "g(x)=f'(x)^2", "g'(x)"}, 2.0), 96.0 * 32.0));
    assert(near(lastOf({"f(x)=x^3", "g(x)=f'(2x)", "g''(x)"}, 5.0), 24.0));
    assert(lastOf({"f(x)=x^3", "f'(2)"}) == 12.0);
    assert(near(lastOf({"f(x)=gamma(x)", "f'(x)"}, 1.0), -0.57721566490153286, 1.0e-10));
    assert(near(lastOf({"f(x)=gamma(x)", "f'(x)"}, -1.5),
                (std::tgamma(-1.5 + 1.0e-5) - std::tgamma(-1.5 - 1.0e-5)) / 2.0e-5, 1.0e-8));
    assert(errorOf("f''''''''(x)", {"f(x)=x"}) == ErrorCode::TooComplex);
    assert(errorOf("g'''''(x)", {"f(x)=x", "g(x)=f'''(x)"}) == ErrorCode::TooComplex);

    // No derivative at corners, jumps and the ends of a domain, but one where cases join smoothly.
    const auto slopeAt = [](const std::string &function, double x) {
        return lastOf({"f(x)=" + function, "f'(x)"}, x);
    };
    for (const char *function : {"abs(x)", "x^(1/3)", "sqrt(x)", "sign(x)", "floor(x)",
                                 "max(x,0)", "x^2 {x>=0}", "{x<0: 0, 1}", "{x<0: -x, x>=0: x^2}",
                                 "{x=0: 1, x^2}"}) {
        assert(std::isnan(slopeAt(function, 0.0)));
    }
    assert(std::isnan(slopeAt("x%2", 4.0)) && slopeAt("x%2", 0.0) == 1.0);
    assert(slopeAt("x|x|", 1.0) == 2.0);
    assert(slopeAt("max(x^2,x^3)", 0.0) == 0.0);
    assert(slopeAt("floor(x^2)", 2.5) == 0.0);
    assert(slopeAt("{x<0: -x^2, x>=0: x^2}", 0.0) == 0.0);
    assert(slopeAt("{x<1: x^2, 2x-1}", 1.0) == 2.0);
    assert(std::isnan(slopeAt("sum(n,1,x,n)", 3.0)));
    assert(slopeAt("sum(n,1,x,n)", 3.5) == 0.0);
    assert(slopeAt("floor(x)^(2/3)+floor(x)^x", 0.5) == 0.0);

    // The squares of these numbers are too large for a double.
    assert(near(slopeAt("asinh(-x*10^200)", 2.0), -0.5));
    assert(near(slopeAt("acosh(x*10^200)", 2.0), 0.5));
    assert(near(slopeAt("hypot(x*10^200,10^200)/10^200", 1.0), std::sqrt(0.5)));
    assert(near(slopeAt("atan2(x*10^200,10^200)", 1.0), 0.5));
    assert(lastOf({"f(x)=asin(4)", "g(x)={f'(x)<1: 5x, 7x}", "g'(x)"}, 1.0) == 7.0);

    assert(errorOf("sin'(x)") == ErrorCode::NotDefined);
    assert(errorOf("f'(x)") == ErrorCode::NotDefined);
    assert(errorOf("a'(x)", {"a=5"}) == ErrorCode::NotDefined);
    assert(errorOf("y=f'", {"f(x)=x"}) == ErrorCode::WrongArguments);
}

void testPiecewise() {
    const std::string source = "y={x<0: -x, x>=0: x^2}";
    assert(compileExpression(source)->kind == ExpressionKind::Explicit);
    assert(valueOf(source, -3.0) == 3.0);
    assert(valueOf(source, 0.0) == 0.0);
    assert(valueOf(source, 3.0) == 9.0);
    // The first case that holds counts, the last may do without a condition.
    assert(valueOf("{x<0: 1, x<5: 2, 3}", -1.0) == 1.0);
    assert(valueOf("{x<0: 1, x<5: 2, 3}", 1.0) == 2.0);
    assert(valueOf("{x<0: 1, x<5: 2, 3}", 7.0) == 3.0);
    assert(std::isnan(valueOf("{x<0: 1, 2<x<=3: 2}", 2.0)));
    assert(valueOf("{x<0: 1, 2<x<=3: 2}", 3.0) == 2.0);
    // One point, as for a function with a removable gap.
    assert(valueOf("{x=0: 1, sin(x)/x}", 0.0) == 1.0);
    // Cases are values: they take part in arithmetic, nest and allow a restriction.
    assert(valueOf("1+2{x<0: 1, 2}^2", 1.0) == 9.0);
    assert(valueOf("|{x<0: {x<-1: -5, -6}, 2}|", -0.5) == 6.0);
    assert(std::isnan(valueOf("{x<0: -x, x} {x<5}", 6.0)));
    assert(valueOf("{x<a: max(x,b), 0}", 1.0) == 3.0);
    assert(compileExpression("y>{x<0: 1, 2}")->kind == ExpressionKind::InequalityAbove);
    assert(compileExpression("({t<0: t, t^2}, t)")->kind == ExpressionKind::Parametric);
    assert(coordinateMask(compileExpression("{y<0: 1, 2}=x")->program) == 3u);
    assert(compileExpression("{a<0: 1, b}")->variableMask == 3u);

    assert(errorOf("{x<0 -x}") == ErrorCode::EmptyExpression);
    assert(errorOf("2{x>0}+1") == ErrorCode::DomainSyntax);
    assert(errorOf("y=x^2 {x>0") == ErrorCode::DomainSyntax);
    assert(errorOf("{x<0: -x, x>=0: x^2") == ErrorCode::PiecewiseSyntax);
    assert(errorOf("{x: 1, 2}") == ErrorCode::PiecewiseSyntax);
    assert(errorOf("{1, x<0: 2}") == ErrorCode::PiecewiseSyntax);
    assert(errorOf("y=x {x}") == ErrorCode::DomainComparisons);
    assert(errorOf("y=x {}") == ErrorCode::DomainComparisons);
    assert(errorOf("y=x {x=1}") == ErrorCode::DomainComparisons);

    // Jumps interrupt the curve exactly where they are; steep slopes do not.
    const auto gapsOf = [](const std::string &expression, const Rows &rows = {}) {
        const std::vector<float> points = pointsOf(expression, rows);
        std::vector<float> places;
        for (std::size_t i = 2; i + 3 < points.size(); i += 2) {
            if (std::isfinite(points[i])) continue;
            assert(points[i + 2] - points[i - 2] < 1.0e-5f);
            places.push_back(points[i + 2]);
        }
        return places;
    };
    assert(gapsOf("{x<1.2345: 0, 3}") == std::vector<float>{1.2345f});
    assert(gapsOf("floor(x)").size() == 20);
    assert(gapsOf("|x|/x").size() == 1);
    assert(gapsOf("{x<0: -x, x^2}").empty());
    assert(gapsOf("x^9/9").empty());
    assert(gapsOf("f'(x)", {"f(x)=|x-1|"}).size() == 1);
}

void testSeries() {
    assert(valueOf("sum(n,1,10,n^2)") == 385.0);
    assert(valueOf("prod(n,1,5,n)") == 120.0);
    assert(valueOf("2sum(k,0,3,2^k)+1") == 31.0);
    assert(near(valueOf("sum(n,0,20,x^n/n!)", 2.0), std::exp(2.0)));
    // An index hides the slider and the definition of its letter; outside the sum they are back.
    assert(valueOf("sum(a,1,3,a)+a") == 8.0);
    assert(compileExpression("sum(n,1,3,n*k)")->variableMask == 1u << ('k' - 'a'));
    assert(compileExpression("sum(n,1,n,n)")->variableMask == 1u << ('n' - 'a'));
    assert(lastOf({"n=7", "sum(n,1,3,n)*n"}) == 42.0);
    // Sums inside each other, in definitions and in a constant that is copied into a sum.
    assert(valueOf("sum(n,1,3,sum(m,1,n,n*m))") == 1.0 + 6.0 + 18.0);
    assert(lastOf({"a=sum(n,1,3,n)", "sum(m,1,4,a*m)"}) == 60.0);
    assert(lastOf({"f(x)=sum(n,1,3,x^n)", "sum(n,1,2,f(n)+n)"}) == 3.0 + 14.0 + 3.0);
    assert(valueOf("sum(n,1,5,{n>2: n, 0})") == 12.0);
    // Empty ranges, bounds that are not whole and bounds that suffer from rounding.
    assert(valueOf("sum(n,3,2,n)") == 0.0);
    assert(valueOf("prod(n,3,2,n)") == 1.0);
    assert(valueOf("sum(n,1,x,n)", 3.7) == 6.0);
    assert(valueOf("sum(n,1,(0.1+0.7)*10,1)") == 8.0);
    assert(valueOf("sum(n,1e16,1e16+2,1)") == 3.0);

    assert(valueOf("nCr(5,2)") == 10.0);
    assert(valueOf("nPr(5,2)") == 20.0);
    assert(valueOf("nCr(56,28)") == 7648690600760440.0);
    assert(valueOf("nCr(5,7)") == 0.0);
    assert(valueOf("nCr(1000000,1)") == 1.0e6);
    assert(std::isnan(valueOf("nCr(5.5,2)")));
    assert(std::isnan(valueOf("nPr(-1,1)")));

    for (const char *source : {"sum(1,10,n)", "sum(n,1,10)", "sum(x,1,3,x)", "sum(n=1,3,n)",
                               "sum 3", "prod(ab,1,3,1)"}) {
        assert(errorOf(source) == ErrorCode::SumSyntax);
    }
    // More terms than an evaluation may take are an error, not an endless wait.
    const auto tooLong = [](const auto &action) {
        try {
            action();
        } catch (const EngineError &error) {
            return error.code() == ErrorCode::TooManyTerms;
        }
        return false;
    };
    const ParameterValues parameters{};
    const auto calculated = [&](const std::string &source) {
        return calculate(compileExpression(source)->program, parameters, false);
    };
    assert(near(calculated("sum(n,1,1000000,1/n^2)"), kPi * kPi / 6.0, 1.1e-6));
    assert(tooLong([&] { calculated("sum(n,1,1e12,n)"); }));
    assert(tooLong([&] { calculated("sum(n,1,1e5,sum(m,1,1e5,1))"); }));
    assert(tooLong([] { pointsOf("y=x+sum(n,1,1e6,n)"); }));
}

void testExactValues() {
    const struct {
        const char *source;
        const char *exact;
    } values[] = {
            {"1/3+1/6", "1/2"}, {"0.1+0.2", "3/10"}, {"2^10", "1024"}, {"2^-3", "1/8"},
            {"1/sqrt(2)", "sqrt(2)/2"}, {"sqrt(8)", "2sqrt(2)"}, {"sqrt(12)/3", "2sqrt(3)/3"},
            {"sqrt(0.5)", "sqrt(2)/2"}, {"sqrt(2)*sqrt(3)", "sqrt(6)"}, {"sqrt(2)^2", "2"},
            {"sin(pi/4)", "sqrt(2)/2"}, {"cos(pi)", "-1"}, {"sin(pi/12)", "(sqrt(6)-sqrt(2))/4"},
            {"cos(pi/5)", "(1+sqrt(5))/4"}, {"tan(pi/12)", "2-sqrt(3)"}, {"sin(-7pi/6)", "1/2"},
            {"tan(pi/3)", "sqrt(3)"}, {"asin(1/2)", "pi/6"}, {"acos(-sqrt(3)/2)", "5pi/6"},
            {"atan(1)+atan(sqrt(3))", "7pi/12"}, {"2pi/3+1", "1+2pi/3"}, {"1/pi", "1/pi"},
            {"2/(3pi)", "2/(3pi)"}, {"pi*pi/6", "pi^2/6"}, {"phi^2", "(3+sqrt(5))/2"},
            {"1/(sqrt(2)+1)", "sqrt(2)-1"}, {"1/(sqrt(2)+sqrt(3)+1)", "(2+sqrt(2)-sqrt(6))/4"},
            {"(sqrt(2)+1)*(sqrt(2)-1)", "1"}, {"sqrt(4+2sqrt(3))", "1+sqrt(3)"},
            {"sqrt(7-4sqrt(3))", "2-sqrt(3)"}, {"cbrt(-27/8)", "-3/2"}, {"8^(2/3)", "4"},
            {"(-8)^(1/3)", "-2"}, {"root(32,5)", "2"}, {"ln(e^3)", "3"}, {"log2(1/8)", "-3"},
            {"log(8,4)", "3/2"}, {"e^2*3", "3*e^2"}, {"1+2e", "1+2*e"}, {"e/2", "e/2"},
            {"1/(2e)", "1/(2*e)"}, {"2pi*e", "2pi*e"}, {"20!", "2432902008176640000"},
            {"nCr(5,2)/3", "10/3"}, {"sum(n,1,10,1/n)", "7381/2520"}, {"prod(n,1,4,n/2)", "3/2"},
            {"|1-sqrt(2)|", "sqrt(2)-1"}, {"floor(sqrt(10))", "3"}, {"7%3", "1"},
            {"-7.5%2", "-3/2"}, {"max(sqrt(2),3/2)", "3/2"}, {"{sqrt(2)>1.4: 1/3, 0}", "1/3"},
            {"a*sqrt(b)", "sqrt(2)"}, {"0^0", "1"}, {"sin(0)", "0"}, {"rad(60)", "pi/3"},
            {"deg(pi/3)", "60"}, {"hypot(1,1)", "sqrt(2)"}, {"gamma(5)/7", "24/7"},
            {"1e-3", "1/1000"}, {"tau/4", "pi/2"},
            // Nothing exact to say about these, or only with numbers that do not fit.
            {"ln(2)", ""}, {"sin(1)", ""}, {"2^pi", ""}, {"sqrt(1+pi)", ""}, {"cbrt(2)", ""},
            {"1/(1+pi)", ""}, {"25!", ""}, {"sum(n,1,100,1/n)", ""}, {"1/0", ""}, {"tan(pi/2)", ""},
            {"sqrt(-1)", ""}, {"0.1234567890123456", ""}, {"sin(pi/7)", ""}, {"sqrt(sqrt(2))", ""},
            {"x", ""},
    };
    for (const auto &value : values) {
        const std::string actual = exactOf(value.source);
        // What is shown can be typed in again and means the same number, up to the 15 digits of
        // a literal.
        const bool typed = !actual.empty() && actual.find_first_not_of("-0123456789") != std::string::npos;
        if (actual != value.exact || (typed && exactOf(actual) != actual)) {
            std::cerr << value.source << " is " << actual << " instead of " << value.exact << "\n";
            assert(false);
        }
    }
    assert(exactOf("sin(60)", true) == "sqrt(3)/2");
    assert(exactOf("tan(45)+cos(60)", true) == "3/2");
    assert(exactOf("asin(1/2)", true) == "30");
    assert(exactOf("floor(tan(45))+mod(7,0.1)", true) == "1");
    assert(exactOf("tan(90)", true).empty());
    assert(exactOf("f(1/3)", false, {"f(x)=x^2+c", "c=1/9"}) == "2/9");
    assert(exactOf("f(sqrt(2))", false, {"f(x)={x>1: 1/x, 0}"}) == "sqrt(2)/2");
    assert(exactOf("ans*sqrt(2)", false, {"ans=sqrt(2)/2"}) == "1");
}

}  // namespace

int main() {
    using namespace omnimath;
    ParameterValues parameters{};
    parameters.fill(1.0);
    std::atomic<std::uint64_t> cancellation{0};
    const Viewport viewport{-10.0, 10.0, -10.0, 10.0, 20.0, 20.0};

    const auto explicitGraph = compileExpression("y=sin(x)");
    assert(explicitGraph->kind == ExpressionKind::Explicit);
    assert(generatePoints(*explicitGraph, viewport, 512, cancellation, 0, false,
                          parameters).size() > 900);

    const auto inequality = compileExpression("y>x^2");
    assert(inequality->kind == ExpressionKind::InequalityAbove);
    assert(!generatePoints(*inequality, viewport, 512, cancellation, 0, false,
                           parameters).empty());

    const auto implicitInequality = compileExpression("x^2+y^2<9");
    assert(implicitInequality->kind == ExpressionKind::InequalityImplicit);
    assert(!generatePoints(*implicitInequality, viewport, 256, cancellation, 0, false,
                           parameters).empty());

    const auto polar = compileExpression("r=sin(3theta)");
    assert(polar->kind == ExpressionKind::Polar);
    assert(generatePoints(*polar, viewport, 720, cancellation, 0, false,
                          parameters).size() > 1'000);

    const auto parametric = compileExpression("(cos(t),sin(t))");
    assert(parametric->kind == ExpressionKind::Parametric);
    assert(generatePoints(*parametric, viewport, 720, cancellation, 0, false,
                          parameters).size() > 1'000);

    const auto animated = compileExpression("y=a*sin(b*x)");
    assert((animated->variableMask & 0x3u) == 0x3u);
    parameters[0] = 2.0;
    parameters[1] = 3.0;
    assert(std::abs(Evaluator(animated->program, false, parameters).evaluate(0.5, 0.0)
                    - 2.0 * std::sin(1.5)) < 1.0e-12);

    const auto surface = compileExpression("z=sin(x)*cos(y)");
    assert(surface->kind == ExpressionKind::Surface);
    assert(generateSurface(*surface, viewport, 32, false, parameters).size()
           == 32u * 32u * 3u);

    const auto restricted = compileExpression("y=x^2 {-2<x<=3}");
    Evaluator restrictedEvaluator(restricted->program, false, parameters);
    assert(std::isnan(restrictedEvaluator.evaluate(-2, 0)));
    assert(restrictedEvaluator.evaluate(3, 0) == 9);
    assert(std::isnan(restrictedEvaluator.evaluate(3.01, 0)));
    const auto square = compileExpression("x^2");
    Evaluator squareEvaluator(square->program, false, parameters);
    assert(squareEvaluator.slope(3) == 6);
    assert(std::abs(numericalIntegral(squareEvaluator, 0, 3)-9) < 1e-7);
    assert(std::abs(numericalIntegral(squareEvaluator, 3, 0)+9) < 1e-7);
    const auto singular = compileExpression("1/x");
    Evaluator singularEvaluator(singular->program, false, parameters);
    assert(std::isnan(numericalIntegral(singularEvaluator, -1, 1)));
    const auto cusp = compileExpression("abs(x)");
    Evaluator cuspEvaluator(cusp->program, false, parameters);
    assert(std::isnan(cuspEvaluator.slope(0)));
    assert(compileExpression("Z = x*y")->kind == ExpressionKind::Surface);

    // The calculator evaluates plain numbers through the same compiler as the graphs.
    const auto number = compileExpression("2(3+4)!/asin(1)");
    assert(number->kind == ExpressionKind::Explicit);
    assert(coordinateMask(number->program) == 0u && number->variableMask == 0u);
    assert(std::abs(Evaluator(number->program, false, parameters).evaluate(0, 0)
                    - 2.0 * 5040.0 / std::asin(1.0)) < 1.0e-9);
    assert(std::abs(Evaluator(compileExpression("sin(90)+log2(8)")->program, true, parameters)
                            .evaluate(0, 0) - 4.0) < 1.0e-12);
    assert(coordinateMask(compileExpression("2x+1")->program) == 1u);
    assert(coordinateMask(compileExpression("r=theta")->program) == 4u);
    assert(coordinateMask(compileExpression("3 {x>0}")->program) == 1u);
    assert(compileExpression("2k")->variableMask == (1u << 10));

    testNotation();
    testPrecision();
    testIntegrals();
    testCurveRanges();
    testDefinitions();
    testDerivatives();
    testPiecewise();
    testSeries();
    testExactValues();
    std::cout << "GraphEngine smoke tests passed\n";
    return 0;
}
