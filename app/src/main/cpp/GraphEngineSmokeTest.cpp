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

    std::cout << "GraphEngine smoke tests passed\n";
    return 0;
}
