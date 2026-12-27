# OmniMath

An offline graphing calculator for Android 7.0 and later, in English and Ukrainian. It draws 2D and
3D graphs, builds value tables, finds zeros, extrema and intersections, and plots derivatives. It
calculates with fractions and roots, fits curves to data, solves systems of linear equations, and
reads printed equations from photos on the device. The app has no internet permission and keeps
projects in its private storage.

## What you can type

The app shows most of this with examples to tap: menu → *What you can type*.

| Graph | Examples |
| --- | --- |
| Function | `x^2`, `y=ax^2+bx+c`, `f(x)=\|x\|` |
| Function of y | `x=y^2` |
| Implicit curve | `x^2+y^2=9`, `xy=1` |
| Inequality | `y>x^2`, `x^2+y^2<9` |
| Parametric curve | `(t, t^2)` |
| Polar curve | `r=1+cos(theta)` |
| Surface (3D mode) | `z=sin(x)*cos(y)` |

- **Restrictions** go at the end in braces: `y=x^2 {-2<x<3}`. On `t` or `theta` they set the range of
  the curve: `(t,t^2) {-5<t<5}`. Without one, a closed curve is drawn once around; other curves are
  drawn over several turns.
- **Piecewise functions** are cases in braces: `y={x<0: -x, x>=0: x^2}`. The first case that applies
  counts, and the last one needs no condition: `{x<0: -x, x^2}`.
- **Rows can use each other.** `f(x)=x^2` defines a function for the other rows and the calculator:
  `y=f(x-1)+2`. `a=5` gives a letter a fixed value.
- **Derivatives** are written with a prime: `y=f'(x)`, up to `f'''''''(x)`. The menu can add the graph
  of the derivative of any function of `x`.
- **Angles** are in radians or degrees. For trigonometric graphs the x axis can be divided into parts
  of `π`, or of a full circle in degrees: menu → *x axis in multiples of π*.
- **Letters** other than `x`, `y`, `t`, `e` (and `r`, `z` on the left side) that no row defines are
  parameters and get a slider that can be animated.
- **Multiplication signs** are optional: `2pix`, `ax^2`, `xsin(x)`.
- **Functions**: `sin cos tan sec csc cot`, their inverses (`asin` or `arcsin`, …), `sinh cosh tanh`
  and inverses, `sqrt cbrt root(x,n)`, `exp ln log log2 log(x,base)`, `abs`, `floor ceil round
  trunc sign`, `min max mod hypot clamp`, `gamma` and `!`. `tg`, `ctg`, `arctg` and `lg` also work.
- **Sums and products**: `sum(n,1,10,n^2)` and `prod(n,1,5,2n)`: letter, first value, last value,
  term. **Combinatorics**: `nCr(5,2)` and `nPr(5,2)`.
- **Powers of functions**: `sin^2(x)` is `(sin(x))^2`, and `sin^-1(x)` is the inverse.
- **Without parentheses** a function takes the whole product after it: `sin 2x` is `sin(2x)`.
- **Odd roots** of negative numbers are real: `(-8)^(1/3)` is `-2`.

## Calculator

- Next to the decimal result it shows the **exact** one if there is a short form with fractions,
  square roots, `π` and `e`: `sin(pi/12)` is `(sqrt(6)-sqrt(2))/4`. Decimals count as exact, so
  `0.1+0.2` is `3/10`. Numbers with more than 15 digits do not.
- `ans` is the last result. The clock button opens the **history**.
- The functions and constants of the project and the current slider values can be used.

## Data, matrices and files

- **Data and curve fitting**: type points or import a CSV file (separated by commas, semicolons or
  tabs, with a decimal point or comma), see them on the graph and add the line, parabola or
  exponential curve that comes closest by least squares, with its R².
- **Matrices**: determinants, inverse matrices and systems of up to 6 linear equations. Results are
  fractions as long as all cells are; a cell can hold an expression such as `1/2` or `cos(30)`.
- **Files**: PNG images, value tables as CSV and projects can be saved to a file. Images and projects
  can also be shared with other apps, and OmniMath opens project files that other apps share with it.

## Building

Android Studio with the Android SDK, NDK and CMake 3.22.1 is enough. From the command line, with
JDK 17 or later:

```bash
./gradlew :app:assembleDebug
```

## Tests

```bash
./gradlew :app:testDebugUnitTest           # Java, on the computer
./gradlew :app:connectedDebugAndroidTest   # on a connected device or emulator
```

The device tests replace the workspace that the app saved on that device.

The native engine has its own test program:

```bash
cd app/src/main/cpp
clang++ -std=c++17 -O2 -ffp-contract=fast \
  -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/darwin" \
  GraphEngineSmokeTest.cpp -o /tmp/engine-tests && /tmp/engine-tests
```

Use `include/linux` instead of `include/darwin` on Linux. CI runs the native and unit tests, lint
and a debug build.

## Structure

| Part | Role |
| --- | --- |
| `cpp/GraphEngine.cpp` | Parses expressions, samples graphs, calculates |
| `cpp/Jets.h`, `cpp/Exact.h` | Exact derivatives (Taylor series), exact numbers |
| `MathEngine`, `Expression`, `ProjectDefinitions` | The Java side of the engine, and which rows an expression needs |
| `MathFormula`, `MathTypesetter`, `MathEditText`, `FormulaView` | Typeset formulas while they are typed |
| `GraphView`, `GraphAnalysis` | The 2D graph and its special points |
| `SurfaceGraphView`, `SurfaceRenderer` | The 3D view |
| `MainActivity` | The list of functions and the wiring of the controllers |
| `*Controller`, `ParameterPanel`, `SurfaceSettings` | Calculator, table, data, projects, export, study tools, scanner, help, sliders |
| `DataTable`, `Regression` | Points from text and CSV files, curve fitting |
| `MatrixActivity`, `LinearAlgebra`, `Fraction` | The matrix screen and its calculations |
| `ProjectState`, `ProjectStore`, `UndoHistory` | What a project contains, its files, undo |

`MathFormula` and `ProjectDefinitions` repeat the syntax rules of the engine, for typesetting and for
finding definitions. Change them together.
