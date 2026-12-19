#include <cassert>
#include <iostream>

#include "GraphEngine.cpp"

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
    assert(std::abs(numericalDerivative(squareEvaluator, 3)-6) < 1e-7);
    assert(std::abs(numericalIntegral(squareEvaluator, 0, 3)-9) < 1e-7);
    assert(std::abs(numericalIntegral(squareEvaluator, 3, 0)+9) < 1e-7);
    const auto singular = compileExpression("1/x");
    Evaluator singularEvaluator(singular->program, false, parameters);
    assert(std::isnan(numericalIntegral(singularEvaluator, -1, 1)));
    const auto cusp = compileExpression("abs(x)");
    Evaluator cuspEvaluator(cusp->program, false, parameters);
    assert(std::isnan(numericalDerivative(cuspEvaluator, 0)));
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
    std::cout << "GraphEngine smoke tests passed\n";
    return 0;
}
