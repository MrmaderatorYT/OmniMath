// Copyright 2026 CyberCraft Studio.
// SPDX-License-Identifier: Apache-2.0
//
// Native expression compiler and viewport sampler for OmniMath. Expressions
// are compiled once into compact stack bytecode, then evaluated without heap
// allocation for every point. The JNI layer exposes opaque handles instead of
// native pointers so concurrent generation/destruction remains memory-safe.

#include <jni.h>

#include <algorithm>
#include <array>
#include <atomic>
#include <cctype>
#include <cmath>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <iomanip>
#include <limits>
#include <memory>
#include <mutex>
#include <optional>
#include <sstream>
#include <stdexcept>
#include <string>
#include <unordered_map>
#include <utility>
#include <vector>

#include "Exact.h"
#include "Jets.h"

namespace omnimath {
namespace {

constexpr std::size_t kMaxExpressionChars = 8'192;
constexpr std::size_t kMaxInstructions = 4'096;
constexpr int kMaxParseDepth = 128;
constexpr std::size_t kMaxSumDepth = 8;
// One derivative stays in reserve for the tangent to the graph of the highest one.
constexpr std::size_t kMaxDerivativeOrder = kMaxDerivative - 1;
// What a single evaluation may cost, in instructions: the expression with everything it calls,
// and the terms of its sums at a point of a graph and in the calculator. Together with the
// cancellation checks this keeps every computation bounded.
constexpr double kMaxCost = 100'000.0;
constexpr double kGraphWork = 200'000.0;
constexpr double kCalculatorWork = 20'000'000.0;
constexpr int kMinResolution = 2;
constexpr int kMaxExplicitResolution = 65'536;
constexpr int kMaxImplicitColumns = 512;
constexpr int kMaxImplicitRows = 768;
constexpr std::size_t kMaxOutputFloats = 1'000'000;  // 4 MiB before Path storage.
constexpr double kPi = 3.141592653589793238462643383279502884;
constexpr double kE = 2.718281828459045235360287471352662498;
constexpr double kTau = 2.0 * kPi;
constexpr double kPhi = 1.618033988749894848204586834365638118;
constexpr double kNaN = std::numeric_limits<double>::quiet_NaN();

// Mirrors the codes of ExpressionException.java, which the UI turns into localized messages.
enum class ErrorCode : int {
    Internal = 0,
    EmptyExpression = 1,
    NumberOutOfRange = 2,
    UnexpectedCharacter = 3,
    UnexpectedToken = 4,
    NestingTooDeep = 5,
    TooComplex = 6,
    MissingParenthesis = 7,
    MissingBar = 8,
    ExpectedOperand = 9,
    UnknownName = 10,
    WrongArguments = 11,
    NoInverseFunction = 12,
    DomainSyntax = 13,
    DomainComparisons = 14,
    MissingSide = 15,
    YNeedsEquation = 16,
    SecondEquals = 17,
    TooLong = 18,
    CircularDefinition = 19,
    DuplicateDefinition = 20,
    BrokenDefinition = 21,
    NotDefined = 22,
    UnboundVariable = 23,
    PiecewiseSyntax = 24,
    SumSyntax = 25,
    TooManyTerms = 26,
    ContourTooComplex = 30,
    Cancelled = 31,
    InvalidArgument = 32,
};

/** An error the caller can act on. {@code detail} is the name or character it is about. */
class EngineError : public std::runtime_error {
public:
    static constexpr std::size_t kNoPosition = static_cast<std::size_t>(-1);

    EngineError(ErrorCode code, std::string message, std::size_t position = kNoPosition,
                std::string detail = {})
            : std::runtime_error(std::move(message)), code_(code), position_(position),
              detail_(std::move(detail)) {}

    [[nodiscard]] ErrorCode code() const noexcept { return code_; }
    [[nodiscard]] std::size_t position() const noexcept { return position_; }
    [[nodiscard]] const std::string &detail() const noexcept { return detail_; }

private:
    ErrorCode code_;
    std::size_t position_;
    std::string detail_;
};

class ParseError final : public EngineError {
public:
    ParseError(std::size_t position, ErrorCode code, std::string message,
               std::string detail = {})
            : EngineError(code, std::move(message), position, std::move(detail)) {}
};

class ArgumentError final : public EngineError {
public:
    explicit ArgumentError(std::string message)
            : EngineError(ErrorCode::InvalidArgument, std::move(message)) {}
};

class StateError final : public EngineError {
public:
    explicit StateError(std::string message)
            : EngineError(ErrorCode::Internal, std::move(message)) {}
};

class ComplexityError final : public EngineError {
public:
    explicit ComplexityError(std::string message)
            : EngineError(ErrorCode::ContourTooComplex, std::move(message)) {}
};

class CancellationError final : public EngineError {
public:
    explicit CancellationError(std::string message)
            : EngineError(ErrorCode::Cancelled, std::move(message)) {}
};

enum class TokenType : std::uint8_t {
    End,
    Number,
    Identifier,
    Plus,
    Minus,
    Star,
    Slash,
    Percent,
    Caret,
    Bang,
    LeftParen,
    RightParen,
    Comma,
    Bar,
    LeftBrace,
    RightBrace,
    Colon,
    Less,
    LessEqual,
    Greater,
    GreaterEqual,
    Equal,
    Prime,
};

struct Token {
    TokenType type = TokenType::End;
    double number = 0.0;  // For Prime: how many there are, because '' may be typed as ".
    std::string text;
    std::size_t begin = 0;
    std::size_t end = 0;
};

// How many leading characters of an identifier run form its first factor. See the definition.
std::size_t firstFactorLength(const std::string &word, bool beforeParenthesis);

class Lexer final {
public:
    explicit Lexer(const std::string &source, std::size_t sourceOffset = 0)
            : source_(source), sourceOffset_(sourceOffset) {}

    Token next() {
        while (position_ < source_.size() &&
               std::isspace(static_cast<unsigned char>(source_[position_])) != 0) {
            ++position_;
        }

        Token token;
        token.begin = position_;
        token.end = position_;
        if (position_ == source_.size()) {
            return token;
        }

        const char current = source_[position_];
        switch (current) {
            case '+': return singleCharacter(TokenType::Plus);
            case '-': return singleCharacter(TokenType::Minus);
            case '*': return singleCharacter(TokenType::Star);
            case '/': return singleCharacter(TokenType::Slash);
            case '%': return singleCharacter(TokenType::Percent);
            case '^': return singleCharacter(TokenType::Caret);
            case '!': return singleCharacter(TokenType::Bang);
            case '(': return singleCharacter(TokenType::LeftParen);
            case ')': return singleCharacter(TokenType::RightParen);
            case ',': return singleCharacter(TokenType::Comma);
            case '|': return singleCharacter(TokenType::Bar);
            case '{': return singleCharacter(TokenType::LeftBrace);
            case '}': return singleCharacter(TokenType::RightBrace);
            case ':': return singleCharacter(TokenType::Colon);
            case '=': return singleCharacter(TokenType::Equal);
            case '<': return comparison(TokenType::Less, TokenType::LessEqual);
            case '>': return comparison(TokenType::Greater, TokenType::GreaterEqual);
            case '\'':
            case '"':
                token = singleCharacter(TokenType::Prime);
                token.number = current == '"' ? 2.0 : 1.0;
                return token;
            default: break;
        }

        if (std::isdigit(static_cast<unsigned char>(current)) != 0 || current == '.') {
            char *numberEnd = nullptr;
            const char *start = source_.c_str() + position_;
            const double value = std::strtod(start, &numberEnd);
            if (numberEnd == start) {
                throw ParseError(sourceOffset_ + position_, ErrorCode::UnexpectedCharacter,
                                 "Expected a number", std::string(1, current));
            }
            const std::size_t end = static_cast<std::size_t>(numberEnd - source_.c_str());
            if (!std::isfinite(value)) {
                throw ParseError(sourceOffset_ + position_, ErrorCode::NumberOutOfRange,
                                 "Numeric literal is outside the supported range");
            }
            token.type = TokenType::Number;
            token.number = value;
            token.end = end;
            position_ = end;
            return token;
        }

        if (std::isalpha(static_cast<unsigned char>(current)) != 0 || current == '_') {
            ++position_;
            while (position_ < source_.size()) {
                const unsigned char ch = static_cast<unsigned char>(source_[position_]);
                if (std::isalnum(ch) == 0 && ch != '_') {
                    break;
                }
                ++position_;
            }
            token.type = TokenType::Identifier;
            token.text.reserve(position_ - token.begin);
            for (std::size_t i = token.begin; i < position_; ++i) {
                token.text.push_back(static_cast<char>(
                        std::tolower(static_cast<unsigned char>(source_[i]))));
            }
            // "ax" and "xsin" are products; the rest of the run is lexed as the next token.
            std::size_t following = position_;
            while (following < source_.size() &&
                   std::isspace(static_cast<unsigned char>(source_[following])) != 0) {
                ++following;
            }
            const std::size_t length = firstFactorLength(
                    token.text, following < source_.size() && source_[following] == '(');
            token.text.resize(length);
            position_ = token.begin + length;
            token.end = position_;
            return token;
        }

        std::string message = "Unexpected character '";
        message.push_back(current);
        message.push_back('\'');
        throw ParseError(sourceOffset_ + position_, ErrorCode::UnexpectedCharacter,
                         std::move(message), std::string(1, current));
    }

private:
    Token singleCharacter(TokenType type) {
        Token token;
        token.type = type;
        token.begin = position_;
        token.end = ++position_;
        return token;
    }

    Token comparison(TokenType strict, TokenType orEqual) {
        Token token = singleCharacter(strict);
        if (position_ < source_.size() && source_[position_] == '=') {
            token.type = orEqual;
            token.end = ++position_;
        }
        return token;
    }

    const std::string &source_;
    std::size_t sourceOffset_;
    std::size_t position_ = 0;
};

enum class OpCode : std::uint8_t {
    Constant,
    X,
    Y,
    T,
    Parameter,
    Add,
    Subtract,
    Multiply,
    Divide,
    Modulo,
    Power,
    Negate,
    Factorial,
    Call,
    Local,       // The index of a sum or product.
    Invoke,      // A function or constant defined in another row.
    Derivative,  // f'(x) of such a function.
    Select,      // A piecewise function.
    Series,      // A sum or product.
};

enum class FunctionId : std::uint8_t {
    Sin,
    Cos,
    Tan,
    Asin,
    Acos,
    Atan,
    Atan2,
    Sinh,
    Cosh,
    Tanh,
    Asinh,
    Acosh,
    Atanh,
    Sqrt,
    Cbrt,
    Abs,
    Exp,
    Exp2,
    Ln,
    Log2,
    Log10,
    LogBase,
    Floor,
    Ceil,
    Round,
    Trunc,
    Sign,
    Min,
    Max,
    Pow,
    Fmod,
    Hypot,
    Clamp,
    Sec,
    Csc,
    Cot,
    Deg,
    Rad,
    Gamma,
    Root,
    Combinations,
    Permutations,
};

struct Program;

struct Instruction {
    OpCode opcode = OpCode::Constant;
    // Constant: its value. Power: the sign of (negative base)^exponent when the exponent is
    // written as a fraction with an odd denominator, otherwise 0. See oddRootSign().
    // Series: 0 for a sum, 1 for a product.
    double immediate = 0.0;
    FunctionId function = FunctionId::Sin;
    std::uint8_t arity = 0;           // Derivative: its order.
    std::uint8_t parameterIndex = 0;  // Local and Series: where the index is kept.
    // Invoke and Derivative: the function. Series: the term. Select: the cases, each guarded by
    // its condition.
    std::vector<std::shared_ptr<const Program>> bodies;
};

/** What the value of a guard has to be. */
enum class Condition : std::uint8_t { Positive, NotNegative, Zero };

struct Guard {
    std::shared_ptr<const Program> value;
    Condition condition = Condition::Positive;
};

struct Program {
    // The value is undefined unless every guard holds.
    std::vector<Guard> guards;
    std::vector<Instruction> instructions;
    std::size_t maxStack = 0;
    bool usesX = false;
    bool usesY = false;
    bool usesT = false;
    std::uint32_t variableMask = 0;
    // The rest is computed by finalize().
    double cost = 0.0;                // Instructions run by one evaluation; one term of a sum.
    std::size_t derivativeOrder = 0;  // The highest derivative needed of anything it calls.
    bool mayJump = false;             // Whether samples have to be searched for jumps.

    void finalize() {
        std::ptrdiff_t stackDepth = 0;
        std::ptrdiff_t maximum = 0;
        cost = 0.0;
        derivativeOrder = 0;
        mayJump = false;
        for (const Guard &guard : guards) include(*guard.value, 0);
        for (std::size_t index = 0; index < instructions.size(); ++index) {
            const Instruction &instruction = instructions[index];
            cost += 1.0;
            for (const auto &body : instruction.bodies) {
                include(*body, instruction.opcode == OpCode::Derivative ? instruction.arity : 0u);
            }
            switch (instruction.opcode) {
                case OpCode::Constant:
                case OpCode::X:
                case OpCode::Y:
                case OpCode::T:
                case OpCode::Parameter:
                case OpCode::Local:
                    ++stackDepth;
                    break;
                case OpCode::Select:
                    ++stackDepth;
                    mayJump = true;
                    break;
                case OpCode::Invoke:
                    stackDepth += 1 - static_cast<std::ptrdiff_t>(instruction.arity);
                    break;
                case OpCode::Derivative:
                    mayJump = true;  // |x| has none, but its derivative does.
                    break;
                case OpCode::Series:
                    --stackDepth;
                    break;
                case OpCode::Add:
                case OpCode::Subtract:
                case OpCode::Multiply:
                case OpCode::Power:
                    --stackDepth;
                    break;
                case OpCode::Divide:  // |x|/x jumps, x/2 does not.
                    mayJump = mayJump || instructions[index - 1].opcode != OpCode::Constant;
                    --stackDepth;
                    break;
                case OpCode::Modulo:
                    mayJump = true;
                    --stackDepth;
                    break;
                case OpCode::Negate:
                case OpCode::Factorial:
                    break;
                case OpCode::Call:
                    mayJump = mayJump || isStep(instruction.function);
                    stackDepth -= static_cast<std::ptrdiff_t>(instruction.arity) - 1;
                    break;
            }
            if (stackDepth < 1) {
                throw StateError("Internal expression stack is invalid");
            }
            maximum = std::max(maximum, stackDepth);
        }
        if (stackDepth != 1) {
            throw StateError("Internal expression stack did not resolve to one value");
        }
        if (cost > kMaxCost || derivativeOrder > kMaxDerivativeOrder) {
            throw EngineError(ErrorCode::TooComplex, "Expression is too complex");
        }
        maxStack = static_cast<std::size_t>(maximum);
    }

    /** Takes over which variables a part of this program uses. */
    void addVariablesOf(const Program &part) {
        usesX = usesX || part.usesX;
        usesY = usesY || part.usesY;
        usesT = usesT || part.usesT;
        variableMask |= part.variableMask;
    }

private:
    void include(const Program &part, std::size_t order) {
        // A series of n derivatives costs about n² times as much as a number.
        cost += part.cost * static_cast<double>((order + 1) * (order + 1));
        derivativeOrder = std::max(derivativeOrder, part.derivativeOrder + order);
        mayJump = mayJump || part.mayJump;
    }

    static bool isStep(FunctionId function) noexcept {
        switch (function) {
            case FunctionId::Floor:
            case FunctionId::Ceil:
            case FunctionId::Round:
            case FunctionId::Trunc:
            case FunctionId::Sign:
            case FunctionId::Fmod:
            case FunctionId::Atan2:
                return true;
            default:
                return false;
        }
    }
};

// left - right as one program. Neither may have guards.
Program difference(Program left, const Program &right) {
    if (left.instructions.size() + right.instructions.size() + 1 > kMaxInstructions) {
        throw EngineError(ErrorCode::TooComplex, "Expression is too complex");
    }
    left.instructions.insert(left.instructions.end(),
                             right.instructions.begin(), right.instructions.end());
    Instruction subtract;
    subtract.opcode = OpCode::Subtract;
    left.instructions.push_back(subtract);
    left.addVariablesOf(right);
    left.finalize();
    return left;
}

/** "-2 < x <= 3": one side more than there are operators. */
struct Comparisons {
    std::vector<Program> sides;
    std::vector<TokenType> operators;
};

bool isComparison(TokenType type) {
    return type == TokenType::Less || type == TokenType::LessEqual ||
           type == TokenType::Greater || type == TokenType::GreaterEqual ||
           type == TokenType::Equal;
}

std::vector<Guard> makeGuards(const Comparisons &comparisons) {
    std::vector<Guard> guards;
    for (std::size_t i = 0; i < comparisons.operators.size(); ++i) {
        const TokenType operation = comparisons.operators[i];
        const bool greater = operation == TokenType::Greater ||
                             operation == TokenType::GreaterEqual;
        const Program &left = comparisons.sides[i];
        const Program &right = comparisons.sides[i + 1];
        guards.push_back({std::make_shared<Program>(greater ? difference(left, right)
                                                            : difference(right, left)),
                          operation == TokenType::Equal ? Condition::Zero
                          : operation == TokenType::Less || operation == TokenType::Greater
                            ? Condition::Positive : Condition::NotNegative});
    }
    return guards;
}

struct FunctionSpec {
    const char *name;
    std::uint8_t arity;
    FunctionId id;
};

constexpr FunctionSpec kFunctions[] = {
        {"sin", 1, FunctionId::Sin},       {"cos", 1, FunctionId::Cos},
        {"tan", 1, FunctionId::Tan},       {"asin", 1, FunctionId::Asin},
        {"acos", 1, FunctionId::Acos},     {"atan", 1, FunctionId::Atan},
        {"atan2", 2, FunctionId::Atan2},   {"sinh", 1, FunctionId::Sinh},
        {"cosh", 1, FunctionId::Cosh},     {"tanh", 1, FunctionId::Tanh},
        {"asinh", 1, FunctionId::Asinh},   {"acosh", 1, FunctionId::Acosh},
        {"atanh", 1, FunctionId::Atanh},   {"sqrt", 1, FunctionId::Sqrt},
        {"cbrt", 1, FunctionId::Cbrt},     {"abs", 1, FunctionId::Abs},
        {"exp", 1, FunctionId::Exp},       {"exp2", 1, FunctionId::Exp2},
        {"ln", 1, FunctionId::Ln},         {"log", 1, FunctionId::Log10},
        {"log", 2, FunctionId::LogBase},   {"log2", 1, FunctionId::Log2},
        {"log10", 1, FunctionId::Log10},   {"floor", 1, FunctionId::Floor},
        {"ceil", 1, FunctionId::Ceil},     {"round", 1, FunctionId::Round},
        {"trunc", 1, FunctionId::Trunc},   {"sign", 1, FunctionId::Sign},
        {"sgn", 1, FunctionId::Sign},      {"min", 2, FunctionId::Min},
        {"max", 2, FunctionId::Max},       {"pow", 2, FunctionId::Pow},
        {"mod", 2, FunctionId::Fmod},      {"hypot", 2, FunctionId::Hypot},
        {"clamp", 3, FunctionId::Clamp},   {"sec", 1, FunctionId::Sec},
        {"csc", 1, FunctionId::Csc},       {"cot", 1, FunctionId::Cot},
        {"deg", 1, FunctionId::Deg},       {"rad", 1, FunctionId::Rad},
        {"gamma", 1, FunctionId::Gamma},   {"root", 2, FunctionId::Root},
        {"ncr", 2, FunctionId::Combinations}, {"npr", 2, FunctionId::Permutations},
        // Spellings used in textbooks, including the Ukrainian tg, ctg, lg and arctg.
        {"arcsin", 1, FunctionId::Asin},   {"arccos", 1, FunctionId::Acos},
        {"arctan", 1, FunctionId::Atan},   {"arctg", 1, FunctionId::Atan},
        {"tg", 1, FunctionId::Tan},        {"ctg", 1, FunctionId::Cot},
        {"lg", 1, FunctionId::Log10},
};

const FunctionSpec *findFunction(const std::string &name, std::size_t arity) {
    for (const FunctionSpec &function : kFunctions) {
        if (name == function.name && arity == function.arity) {
            return &function;
        }
    }
    return nullptr;
}

// sum(n,1,10,n^2) and prod(n,1,10,n^2) name a variable of their own, so they are parsed apart
// from the functions above.
bool isSeriesName(const std::string &name) {
    return name == "sum" || name == "prod";
}

bool isFunctionName(const std::string &name) {
    for (const FunctionSpec &function : kFunctions) {
        if (name == function.name) return true;
    }
    return isSeriesName(name);
}

bool isSymbolName(const std::string &name) {
    return name == "pi" || name == "tau" || name == "theta" || name == "phi" || name == "ans";
}

bool isLetter(char character) {
    return character >= 'a' && character <= 'z';
}

const FunctionSpec *inverseFunction(FunctionId function) {
    switch (function) {
        case FunctionId::Sin: return findFunction("asin", 1);
        case FunctionId::Cos: return findFunction("acos", 1);
        case FunctionId::Tan: return findFunction("atan", 1);
        case FunctionId::Sinh: return findFunction("asinh", 1);
        case FunctionId::Cosh: return findFunction("acosh", 1);
        case FunctionId::Tanh: return findFunction("atanh", 1);
        default: return nullptr;
    }
}

// Splits an identifier run that is not a name itself into a product, so "ax", "xy", "xsin" and
// "2pix" mean what they mean on paper. MathFormula.splitWord() applies the same rule.
//
// Misspelled functions must stay errors instead of turning into a product of sliders: a function
// name may only end the run, at most three single letters are accepted, and at most two when a
// parenthesis follows ("ab(x+1)" is a product, "sen(x)" is a typo).
std::size_t firstFactorLength(const std::string &word, bool beforeParenthesis) {
    constexpr std::size_t kLongestName = 6;
    if (word.size() <= 1 || isFunctionName(word) || isSymbolName(word)) return word.size();
    std::size_t first = 0;
    std::size_t letters = 0;
    bool endsWithLetter = false;
    for (std::size_t index = 0; index < word.size();) {
        std::size_t length = 0;
        bool function = false;
        for (std::size_t size = std::min(kLongestName, word.size() - index); size >= 2; --size) {
            const std::string part = word.substr(index, size);
            function = isFunctionName(part);
            if (function || isSymbolName(part)) {
                length = size;
                break;
            }
        }
        if (function && index + length != word.size()) return word.size();
        endsWithLetter = length == 0;
        if (length == 0) {
            if (!isLetter(word[index])) return word.size();
            length = 1;
            ++letters;
        }
        if (index == 0) first = length;
        index += length;
    }
    const std::size_t allowed = beforeParenthesis && endsWithLetter ? 2 : 3;
    return letters > allowed ? word.size() : first;
}

/** A function such as f(x)=x^2 or a constant such as a=5 that other expressions can use. */
struct Definition {
    enum class State : std::uint8_t { Unused, Compiling, Ready, Broken };

    std::string name;
    std::string source;
    bool function = false;
    State state = State::Unused;
    ErrorCode error = ErrorCode::BrokenDefinition;
    std::shared_ptr<const Program> program;
};

/** What the rows of a project define. A definition is compiled when something first uses it. */
class Definitions final {
public:
    explicit Definitions(const std::vector<std::string> &sources);

    /**
     * The definition of a name, or null if there is none. Throws if there are several or if it
     * cannot be used. {@code depth} is how deeply the use is nested.
     */
    const Definition *find(const std::string &name, int depth);

private:
    void compile(Definition &definition, int depth);

    std::vector<Definition> definitions_;
};

/** What the names in an expression refer to. */
struct Scope {
    Definitions *definitions = nullptr;
    int depth = 0;
    // Inside a definition only its argument may vary; a constant has none.
    bool defining = false;
    char argument = '\0';
};

class Parser final {
public:
    Parser(const std::string &source, std::size_t sourceOffset, const Scope &scope)
            : lexer_(source, sourceOffset), sourceOffset_(sourceOffset), scope_(scope),
              depth_(scope.depth) {
        current_ = lexer_.next();
    }

    /** The comparisons of a restriction such as {-2<x<3}. */
    Comparisons parseRestriction() {
        Comparisons comparisons;
        if (current_.type != TokenType::End) comparisons = parseComparisons();
        if (current_.type != TokenType::End) {
            fail(current_.begin, ErrorCode::UnexpectedToken,
                 "Unexpected token after the restriction");
        }
        const std::vector<TokenType> &operators = comparisons.operators;
        if (operators.empty() || operators.size() > 2 ||
            std::find(operators.begin(), operators.end(), TokenType::Equal) != operators.end()) {
            fail(0, ErrorCode::DomainComparisons, "Domain must use one or two comparisons");
        }
        return comparisons;
    }

    Program parse() {
        if (current_.type == TokenType::End) {
            fail(current_.begin, ErrorCode::EmptyExpression, "Expression cannot be empty");
        }
        parseAdditive();
        if (current_.type != TokenType::End) {
            fail(current_.begin, ErrorCode::UnexpectedToken,
                 "Unexpected token after the expression");
        }
        program_.finalize();
        return std::move(program_);
    }

private:
    class DepthGuard final {
    public:
        explicit DepthGuard(Parser &parser) : parser_(parser) {
            if (++parser_.depth_ > kMaxParseDepth) {
                parser_.fail(parser_.current_.begin, ErrorCode::NestingTooDeep,
                             "Expression nesting is too deep");
            }
        }
        ~DepthGuard() { --parser_.depth_; }
    private:
        Parser &parser_;
    };

    [[noreturn]] void fail(std::size_t position, ErrorCode code, const std::string &message,
                           const std::string &detail = {}) const {
        throw ParseError(sourceOffset_ + position, code, message, detail);
    }

    void advance() {
        previousType_ = current_.type;
        previousEnd_ = current_.end;
        current_ = lexer_.next();
    }

    void emit(OpCode opcode) {
        if (program_.instructions.size() >= kMaxInstructions) {
            fail(current_.begin, ErrorCode::TooComplex, "Expression is too complex");
        }
        Instruction instruction;
        instruction.opcode = opcode;
        program_.instructions.push_back(instruction);
    }

    void emitConstant(double value) {
        emit(OpCode::Constant);
        program_.instructions.back().immediate = value;
    }

    void emitCall(const FunctionSpec &function) {
        emit(OpCode::Call);
        program_.instructions.back().function = function.id;
        program_.instructions.back().arity = function.arity;
    }

    void emitParameter(std::uint8_t index) {
        emit(OpCode::Parameter);
        program_.instructions.back().parameterIndex = index;
        program_.variableMask |= (1u << index);
    }

    void emitCopies(const std::vector<Instruction> &instructions) {
        for (const Instruction &instruction : instructions) {
            emit(instruction.opcode);
            program_.instructions.back() = instruction;
        }
    }

    // Runs a step of the parser that fills a program of its own.
    template <typename Step>
    Program parseSeparately(Step step) {
        Program outer = std::exchange(program_, Program{});
        step();
        Program inner = std::exchange(program_, std::move(outer));
        inner.finalize();
        return inner;
    }

    // An expression without surrounding bars, such as the inside of parentheses.
    void parseInside() {
        const int outerBars = std::exchange(openBars_, 0);
        parseAdditive();
        openBars_ = outerBars;
    }

    Comparisons parseComparisons() {
        Comparisons comparisons;
        comparisons.sides.push_back(parseSeparately([this] { parseInside(); }));
        while (isComparison(current_.type)) {
            comparisons.operators.push_back(current_.type);
            advance();
            comparisons.sides.push_back(parseSeparately([this] { parseInside(); }));
        }
        return comparisons;
    }

    void parseAdditive() {
        parseMultiplicative();
        while (current_.type == TokenType::Plus || current_.type == TokenType::Minus) {
            const TokenType operation = current_.type;
            advance();
            parseMultiplicative();
            emit(operation == TokenType::Plus ? OpCode::Add : OpCode::Subtract);
        }
    }

    bool beginsImplicitFactor() const {
        if (current_.type == TokenType::Identifier ||
            current_.type == TokenType::LeftParen ||
            current_.type == TokenType::LeftBrace) {
            return true;
        }
        // After an operand a bar closes |...| if one is open and otherwise starts a new factor.
        if (current_.type == TokenType::Bar) return openBars_ == 0;
        // Permit adjacency such as (x+1)2, but reject malformed adjacent
        // numeric literals such as 1..2 and the likely typo "2 3".
        return current_.type == TokenType::Number &&
               previousType_ == TokenType::RightParen &&
               current_.begin == previousEnd_;
    }

    void parseMultiplicative() {
        parseUnary();
        while (true) {
            if (current_.type == TokenType::Star || current_.type == TokenType::Slash ||
                current_.type == TokenType::Percent) {
                const TokenType operation = current_.type;
                advance();
                parseUnary();
                if (operation == TokenType::Star) {
                    emit(OpCode::Multiply);
                } else if (operation == TokenType::Slash) {
                    emit(OpCode::Divide);
                } else {
                    emit(OpCode::Modulo);
                }
            } else if (beginsImplicitFactor()) {
                parseUnary();
                emit(OpCode::Multiply);
            } else {
                return;
            }
        }
    }

    void parseUnary() {
        DepthGuard guard(*this);
        if (current_.type == TokenType::Plus) {
            advance();
            parseUnary();
            return;
        }
        if (current_.type == TokenType::Minus) {
            advance();
            parseUnary();
            emit(OpCode::Negate);
            return;
        }
        parsePower();
    }

    void parsePower() {
        parsePostfix();
        if (current_.type == TokenType::Caret) {
            advance();
            // Parsing the exponent as unary makes exponentiation right-associative
            // and supports both -x^2 == -(x^2) and 2^-3.
            const std::size_t exponentStart = program_.instructions.size();
            parseUnary();
            const double sign = oddRootSign(exponentStart);
            emit(OpCode::Power);
            program_.instructions.back().immediate = sign;
        }
    }

    // Value of the instructions from start on, or NaN when they are not plain arithmetic.
    double constantValue(std::size_t start) const {
        std::vector<double> stack;
        for (std::size_t i = start; i < program_.instructions.size(); ++i) {
            const Instruction &instruction = program_.instructions[i];
            if (instruction.opcode == OpCode::Constant) {
                stack.push_back(instruction.immediate);
                continue;
            }
            if (instruction.opcode == OpCode::Negate) {
                stack.back() = -stack.back();
                continue;
            }
            if (instruction.opcode != OpCode::Add && instruction.opcode != OpCode::Subtract &&
                instruction.opcode != OpCode::Multiply && instruction.opcode != OpCode::Divide) {
                return kNaN;
            }
            const double right = stack.back();
            stack.pop_back();
            double &left = stack.back();
            if (instruction.opcode == OpCode::Add) left += right;
            else if (instruction.opcode == OpCode::Subtract) left -= right;
            else if (instruction.opcode == OpCode::Multiply) left *= right;
            else left /= right;
        }
        return stack.size() == 1 ? stack.back() : kNaN;
    }

    // x^(1/3) and x^(2/3) are real for negative x, but pow() only sees a rounded exponent and
    // returns NaN. For an exponent written as a fraction with an odd denominator this gives the
    // sign of the real result for a negative base, otherwise 0.
    double oddRootSign(std::size_t exponentStart) const {
        bool fraction = false;
        for (std::size_t i = exponentStart; i < program_.instructions.size(); ++i) {
            fraction = fraction || program_.instructions[i].opcode == OpCode::Divide;
        }
        if (!fraction) return 0.0;
        const double exponent = constantValue(exponentStart);
        if (!std::isfinite(exponent) || std::abs(exponent) > 1.0e6 ||
            std::floor(exponent) == exponent) {
            return 0.0;
        }
        for (int denominator = 3; denominator <= 99; denominator += 2) {
            const double numerator = exponent * denominator;
            const double nearest = std::round(numerator);
            if (std::abs(numerator - nearest) <= 1.0e-12 * std::max(1.0, std::abs(nearest))) {
                return std::fmod(std::abs(nearest), 2.0) == 1.0 ? -1.0 : 1.0;
            }
        }
        return 0.0;
    }

    // The argument of a function written without parentheses: "sin 2x" is sin(2x) and
    // "2sin x cos x" is 2sin(x)cos(x). A radical covers one factor, as it is drawn.
    void parseBareArgument(FunctionId function) {
        parseUnary();
        if (function == FunctionId::Sqrt || function == FunctionId::Cbrt) return;
        while ((current_.type == TokenType::Identifier &&
                (current_.text.size() == 1 || isSymbolName(current_.text))) ||
               (current_.type == TokenType::LeftParen &&
                program_.instructions.back().opcode == OpCode::Constant &&
                previousType_ == TokenType::Number)) {
            parsePower();
            emit(OpCode::Multiply);
        }
    }

    // Parses "(a, b, ...)" after a function name and returns the number of arguments.
    std::size_t parseArguments() {
        advance();
        std::size_t arity = 0;
        if (current_.type != TokenType::RightParen) {
            while (true) {
                parseInside();
                ++arity;
                if (current_.type != TokenType::Comma) break;
                advance();
            }
        }
        if (current_.type != TokenType::RightParen) {
            fail(current_.begin, ErrorCode::MissingParenthesis,
                 "Expected ')' after function arguments");
        }
        advance();
        return arity;
    }

    // "sin^2(x)" is (sin x)^2 and "sin^-1(x)" is the inverse function.
    void parseFunctionPower(const FunctionSpec &function, std::size_t namePosition) {
        advance();
        const std::size_t start = program_.instructions.size();
        const bool negative = current_.type == TokenType::Minus;
        if (negative) advance();
        if (current_.type != TokenType::Number && current_.type != TokenType::LeftParen &&
            !(current_.type == TokenType::Identifier &&
              (current_.text.size() == 1 || isSymbolName(current_.text)))) {
            fail(current_.begin, ErrorCode::ExpectedOperand, "Expected an exponent");
        }
        parsePrimary();
        if (negative) emit(OpCode::Negate);
        const bool inverse = constantValue(start) == -1.0;
        const double sign = oddRootSign(start);
        // The exponent is written first but belongs after the value on the stack.
        const auto first = program_.instructions.begin() + static_cast<std::ptrdiff_t>(start);
        const std::vector<Instruction> exponent(first, program_.instructions.end());
        program_.instructions.resize(start);

        if (current_.type == TokenType::LeftParen) {
            if (parseArguments() != 1) {
                fail(namePosition, ErrorCode::WrongArguments,
                     "Wrong argument count for '" + std::string(function.name) + "'",
                     function.name);
            }
        } else {
            parseBareArgument(function.id);
        }
        if (inverse) {
            const FunctionSpec *inverted = inverseFunction(function.id);
            if (inverted == nullptr) {
                fail(namePosition, ErrorCode::NoInverseFunction,
                     "Write the inverse of '" + std::string(function.name) + "' explicitly",
                     function.name);
            }
            emitCall(*inverted);
            return;
        }
        emitCall(function);
        emitCopies(exponent);
        emit(OpCode::Power);
        program_.instructions.back().immediate = sign;
    }

    // sum(n,1,10,n^2): the index has its meaning only in the last argument.
    void parseSeries(const std::string &name, std::size_t namePosition) {
        const auto expect = [&](TokenType type) {
            if (current_.type != type) {
                fail(current_.begin, ErrorCode::SumSyntax,
                     "Write a sum or product as " + name + "(n,1,10,n^2)", name);
            }
        };
        expect(TokenType::LeftParen);
        advance();
        expect(TokenType::Identifier);
        const std::string index = current_.text;
        if (index.size() != 1 || std::strchr("xyte", index[0]) != nullptr) {
            fail(current_.begin, ErrorCode::SumSyntax,
                 "'" + index + "' cannot count the terms", name);
        }
        advance();
        for (int bound = 0; bound < 2; ++bound) {
            expect(TokenType::Comma);
            advance();
            parseInside();
        }
        expect(TokenType::Comma);
        advance();
        if (indices_.size() == kMaxSumDepth) {
            fail(namePosition, ErrorCode::NestingTooDeep, "Too many nested sums");
        }
        indices_.push_back(index[0]);
        auto term = std::make_shared<Program>(parseSeparately([this] { parseInside(); }));
        indices_.pop_back();
        if (current_.type != TokenType::RightParen) {
            fail(current_.begin, ErrorCode::MissingParenthesis,
                 "Expected ')' after function arguments");
        }
        advance();
        program_.addVariablesOf(*term);
        emit(OpCode::Series);
        Instruction &series = program_.instructions.back();
        series.immediate = name == "prod" ? 1.0 : 0.0;
        series.parameterIndex = static_cast<std::uint8_t>(indices_.size());
        series.bodies.push_back(std::move(term));
    }

    // {x<0: -x, x<1: x^2, 1}: the first case whose condition holds; the last needs none.
    void parsePiecewise() {
        const std::size_t begin = current_.begin;
        std::vector<std::shared_ptr<const Program>> cases;
        bool complete = false;
        do {
            advance();
            Comparisons condition = parseComparisons();
            Program value;
            if (condition.operators.empty()) {
                value = std::move(condition.sides.front());
                complete = true;
            } else {
                if (current_.type != TokenType::Colon) {
                    fail(begin, ErrorCode::DomainSyntax,
                         "A restriction such as {-2<x<3} belongs at the end");
                }
                advance();
                value = parseSeparately([this] { parseInside(); });
                value.guards = makeGuards(condition);
                for (const Guard &guard : value.guards) value.addVariablesOf(*guard.value);
                value.finalize();
            }
            program_.addVariablesOf(value);
            cases.push_back(std::make_shared<Program>(std::move(value)));
        } while (current_.type == TokenType::Comma && !complete);
        if (current_.type != TokenType::RightBrace || (complete && cases.size() == 1)) {
            fail(current_.begin, ErrorCode::PiecewiseSyntax,
                 "Write a piecewise function as {x<0: -x, x>=0: x^2}");
        }
        advance();
        emit(OpCode::Select);
        program_.instructions.back().bodies = std::move(cases);
    }

    const Definition *findDefinition(const std::string &name, std::size_t position) const {
        if (scope_.definitions == nullptr) return nullptr;
        try {
            return scope_.definitions->find(name, depth_);
        } catch (const EngineError &error) {
            fail(position, error.code(), error.what(), error.detail());
        }
    }

    // f(x), f'(x) or a, where another row says f(x)=... or a=...
    void parseDefined(const Definition &definition, std::size_t namePosition) {
        const std::shared_ptr<const Program> &body = definition.program;
        // The variables of the body are its own, but its sliders are those of the project.
        program_.variableMask |= body->variableMask;
        if (!definition.function) {
            if (body->guards.empty() && body->instructions.size() <= kLongestCopy) {
                emitCopies(body->instructions);
            } else {
                emit(OpCode::Invoke);
                program_.instructions.back().bodies.push_back(body);
            }
            return;
        }
        std::size_t order = 0;
        while (current_.type == TokenType::Prime) {
            order += static_cast<std::size_t>(current_.number);
            advance();
        }
        if (order > kMaxDerivativeOrder) {
            fail(namePosition, ErrorCode::TooComplex, "The order of the derivative is too high");
        }
        if (current_.type != TokenType::LeftParen || parseArguments() != 1) {
            fail(namePosition, ErrorCode::WrongArguments,
                 "Function '" + definition.name + "' needs one argument in parentheses",
                 definition.name);
        }
        emit(order == 0 ? OpCode::Invoke : OpCode::Derivative);
        Instruction &call = program_.instructions.back();
        call.arity = static_cast<std::uint8_t>(order == 0 ? 1 : order);
        call.bodies.push_back(body);
    }

    void parsePostfix() {
        parsePrimary();
        while (current_.type == TokenType::Bang) {
            advance();
            emit(OpCode::Factorial);
        }
    }

    void parsePrimary() {
        if (current_.type == TokenType::Number) {
            const double value = current_.number;
            advance();
            emitConstant(value);
            return;
        }

        if (current_.type == TokenType::LeftParen) {
            advance();
            parseInside();
            if (current_.type != TokenType::RightParen) {
                fail(current_.begin, ErrorCode::MissingParenthesis, "Expected ')'");
            }
            advance();
            return;
        }

        if (current_.type == TokenType::LeftBrace) {
            parsePiecewise();
            return;
        }

        if (current_.type == TokenType::Bar) {
            advance();
            ++openBars_;
            parseAdditive();
            if (current_.type != TokenType::Bar) {
                fail(current_.begin, ErrorCode::MissingBar, "Expected a closing '|'");
            }
            advance();
            --openBars_;
            emitCall(*findFunction("abs", 1));
            return;
        }

        if (current_.type != TokenType::Identifier) {
            fail(current_.begin, ErrorCode::ExpectedOperand,
                 "Expected a number, variable, function, or '('");
        }

        const std::string name = current_.text;
        const std::size_t identifierPosition = current_.begin;
        advance();

        if (name.size() == 1) {
            const std::size_t index = indices_.rfind(name[0]);
            if (index != std::string::npos) {
                emit(OpCode::Local);
                program_.instructions.back().parameterIndex = static_cast<std::uint8_t>(index);
                return;
            }
        }
        if (scope_.defining) {
            const char variable = name == "theta" ? 't' : name.size() == 1 ? name[0] : '\0';
            if (variable != '\0' && variable == scope_.argument) {
                emit(OpCode::X);
                program_.usesX = true;
                return;
            }
            if (variable != '\0' && std::strchr("xyt", variable) != nullptr) {
                fail(identifierPosition, ErrorCode::UnboundVariable,
                     "'" + name + "' is not the argument of this definition", name);
            }
        }
        if (name.size() == 1 || name == "ans") {
            const Definition *definition = findDefinition(name, identifierPosition);
            if (definition != nullptr &&
                (definition->function || current_.type != TokenType::Prime)) {
                parseDefined(*definition, identifierPosition);
                return;
            }
        }
        if (current_.type == TokenType::Prime) {
            fail(identifierPosition, ErrorCode::NotDefined,
                 "No row defines the function '" + name + "'", name);
        }
        if (name == "x") {
            emit(OpCode::X);
            program_.usesX = true;
            return;
        }
        if (name == "y") {
            emit(OpCode::Y);
            program_.usesY = true;
            return;
        }
        if (name == "t" || name == "theta") {
            emit(OpCode::T);
            program_.usesT = true;
            return;
        }
        if (name == "pi") {
            emitConstant(kPi);
            return;
        }
        if (name == "tau") {
            emitConstant(kTau);
            return;
        }
        if (name == "e") {
            emitConstant(kE);
            return;
        }
        if (name == "phi") {
            emitConstant(kPhi);
            return;
        }

        // Single-letter symbols become zero-allocation parameter slots. x, y, t and e are
        // reserved above; the remaining letters are exposed to Java as sliders.
        if (name.size() == 1 && name[0] >= 'a' && name[0] <= 'z') {
            emitParameter(static_cast<std::uint8_t>(name[0] - 'a'));
            return;
        }

        if (isSeriesName(name)) {
            parseSeries(name, identifierPosition);
            return;
        }

        const FunctionSpec *unary = findFunction(name, 1);
        if (unary != nullptr && current_.type == TokenType::Caret) {
            parseFunctionPower(*unary, identifierPosition);
            return;
        }
        if (current_.type != TokenType::LeftParen) {
            if (unary != nullptr) {
                // Calculator-style shorthand: "sin x" and Unicode "√x".
                parseBareArgument(unary->id);
                emitCall(*unary);
                return;
            }
            if (isFunctionName(name)) {
                fail(identifierPosition, ErrorCode::WrongArguments,
                     "Function '" + name + "' needs its arguments in parentheses", name);
            }
            fail(identifierPosition, ErrorCode::UnknownName,
                 "Unknown identifier '" + name + "'", name);
        }
        if (!isFunctionName(name)) {
            fail(identifierPosition, ErrorCode::UnknownName,
                 "Unknown function '" + name + "'", name);
        }
        const FunctionSpec *function = findFunction(name, parseArguments());
        if (function == nullptr) {
            fail(identifierPosition, ErrorCode::WrongArguments,
                 "Wrong argument count for '" + name + "'", name);
        }
        emitCall(*function);
    }

    // Longer constants are called instead of copied, so using one often stays cheap.
    static constexpr std::size_t kLongestCopy = 16;

    Lexer lexer_;
    std::size_t sourceOffset_;
    Scope scope_;
    Token current_;
    TokenType previousType_ = TokenType::End;
    std::size_t previousEnd_ = 0;
    int depth_;
    int openBars_ = 0;
    std::string indices_;  // The indices of the sums around the current token, outermost first.
    Program program_;
};

double factorial(double value) noexcept {
    if (!std::isfinite(value) || value < 0.0 || value > 170.0 ||
        std::floor(value) != value) {
        return kNaN;
    }
    return std::tgamma(value + 1.0);
}

double nthRoot(double value, double degree) noexcept {
    if (!std::isfinite(value) || !std::isfinite(degree) || degree == 0.0) {
        return kNaN;
    }
    if (value < 0.0) {
        const double roundedDegree = std::round(degree);
        if (roundedDegree != degree ||
            std::fmod(std::abs(roundedDegree), 2.0) != 1.0) {
            return kNaN;
        }
        return -std::pow(-value, 1.0 / degree);
    }
    return std::pow(value, 1.0 / degree);
}

bool areWholeNumbers(double n, double k) noexcept {
    return std::isfinite(n) && std::isfinite(k) && std::floor(n) == n && std::floor(k) == k &&
           n >= 0.0;
}

// The number of ways to choose k of n things.
double combinations(double n, double k) noexcept {
    if (!areWholeNumbers(n, k)) return kNaN;
    if (k < 0.0 || k > n) return 0.0;
    k = std::min(k, n - k);
    double result = 1.0;
    for (double i = 1.0; i <= k && std::isfinite(result); i += 1.0) {
        result = std::round(result * (n - k + i) / i);
    }
    return result;
}

// The number of ways to choose k of n things in order.
double permutations(double n, double k) noexcept {
    if (!areWholeNumbers(n, k)) return kNaN;
    if (k < 0.0 || k > n) return 0.0;
    double result = 1.0;
    for (double i = 0.0; i < k && std::isfinite(result); i += 1.0) result *= n - i;
    return result;
}

// The multiple of a right angle an argument stands for, if it is one. sin(pi) and sin(180°)
// reach the library as the nearest double, whose sine is 1.2e-16 rather than 0, and tan(90°)
// comes out as 1.6e16 instead of undefined.
bool rightAngles(double angle, bool useDegrees, int &quarter) noexcept {
    double turns;
    if (useDegrees) {
        if (std::fmod(angle, 90.0) != 0.0) return false;
        turns = angle / 90.0;
    } else {
        turns = std::nearbyint(angle / (kPi / 2.0));
        const double tolerance = 4.0 * std::numeric_limits<double>::epsilon() * std::abs(turns);
        // Negated so that an undefined angle is not taken for one.
        if (turns == 0.0 || !(std::abs(turns) <= 1.0e6) ||
            std::abs(angle / (kPi / 2.0) - turns) > tolerance) {
            return false;
        }
    }
    const double remainder = std::fmod(turns, 4.0);
    quarter = static_cast<int>(remainder < 0.0 ? remainder + 4.0 : remainder);
    return true;
}

double sine(double angle, bool useDegrees) noexcept {
    int quarter = 0;
    if (rightAngles(angle, useDegrees, quarter)) {
        return quarter == 1 ? 1.0 : quarter == 3 ? -1.0 : 0.0;
    }
    return std::sin(useDegrees ? angle * (kPi / 180.0) : angle);
}

double cosine(double angle, bool useDegrees) noexcept {
    int quarter = 0;
    if (rightAngles(angle, useDegrees, quarter)) {
        return quarter == 0 ? 1.0 : quarter == 2 ? -1.0 : 0.0;
    }
    return std::cos(useDegrees ? angle * (kPi / 180.0) : angle);
}

double tangent(double angle, bool useDegrees) noexcept {
    int quarter = 0;
    if (rightAngles(angle, useDegrees, quarter)) return quarter % 2 == 0 ? 0.0 : kNaN;
    return std::tan(useDegrees ? angle * (kPi / 180.0) : angle);
}

double cotangent(double angle, bool useDegrees) noexcept {
    int quarter = 0;
    if (rightAngles(angle, useDegrees, quarter)) return quarter % 2 == 0 ? kNaN : 0.0;
    return 1.0 / std::tan(useDegrees ? angle * (kPi / 180.0) : angle);
}

double callFunction(FunctionId function, const double *arguments, bool useDegrees) noexcept {
    const double angleDiv = useDegrees ? (180.0 / kPi) : 1.0;
    switch (function) {
        case FunctionId::Sin: return sine(arguments[0], useDegrees);
        case FunctionId::Cos: return cosine(arguments[0], useDegrees);
        case FunctionId::Tan: return tangent(arguments[0], useDegrees);
        case FunctionId::Asin: return std::asin(arguments[0]) * angleDiv;
        case FunctionId::Acos: return std::acos(arguments[0]) * angleDiv;
        case FunctionId::Atan: return std::atan(arguments[0]) * angleDiv;
        case FunctionId::Atan2: return std::atan2(arguments[0], arguments[1]) * angleDiv;
        case FunctionId::Sinh: return std::sinh(arguments[0]);
        case FunctionId::Cosh: return std::cosh(arguments[0]);
        case FunctionId::Tanh: return std::tanh(arguments[0]);
        case FunctionId::Asinh: return std::asinh(arguments[0]);
        case FunctionId::Acosh: return std::acosh(arguments[0]);
        case FunctionId::Atanh: return std::atanh(arguments[0]);
        case FunctionId::Sqrt: return std::sqrt(arguments[0]);
        case FunctionId::Cbrt: return std::cbrt(arguments[0]);
        case FunctionId::Abs: return std::abs(arguments[0]);
        case FunctionId::Exp: return std::exp(arguments[0]);
        case FunctionId::Exp2: return std::exp2(arguments[0]);
        case FunctionId::Ln: return std::log(arguments[0]);
        case FunctionId::Log2: return std::log2(arguments[0]);
        case FunctionId::Log10: return std::log10(arguments[0]);
        case FunctionId::LogBase:
            if (arguments[0] <= 0.0 || arguments[1] <= 0.0 || arguments[1] == 1.0) {
                return kNaN;
            }
            return std::log(arguments[0]) / std::log(arguments[1]);
        case FunctionId::Floor: return std::floor(arguments[0]);
        case FunctionId::Ceil: return std::ceil(arguments[0]);
        case FunctionId::Round: return std::round(arguments[0]);
        case FunctionId::Trunc: return std::trunc(arguments[0]);
        case FunctionId::Sign:
            if (std::isnan(arguments[0])) return kNaN;
            return (arguments[0] > 0.0) - (arguments[0] < 0.0);
        case FunctionId::Min: return std::fmin(arguments[0], arguments[1]);
        case FunctionId::Max: return std::fmax(arguments[0], arguments[1]);
        case FunctionId::Pow: return std::pow(arguments[0], arguments[1]);
        case FunctionId::Fmod: return std::fmod(arguments[0], arguments[1]);
        case FunctionId::Hypot: return std::hypot(arguments[0], arguments[1]);
        case FunctionId::Clamp:
            if (arguments[1] > arguments[2]) return kNaN;
            return std::max(arguments[1], std::min(arguments[0], arguments[2]));
        case FunctionId::Sec: return 1.0 / cosine(arguments[0], useDegrees);
        case FunctionId::Csc: return 1.0 / sine(arguments[0], useDegrees);
        case FunctionId::Cot: return cotangent(arguments[0], useDegrees);
        case FunctionId::Deg: return arguments[0] * (180.0 / kPi);
        case FunctionId::Rad: return arguments[0] * (kPi / 180.0);
        case FunctionId::Gamma: return std::tgamma(arguments[0]);
        case FunctionId::Root: return nthRoot(arguments[0], arguments[1]);
        case FunctionId::Combinations: return combinations(arguments[0], arguments[1]);
        case FunctionId::Permutations: return permutations(arguments[0], arguments[1]);
    }
    return kNaN;
}

using ParameterValues = std::array<double, 26>;

// a + b for the calculator: what is left when nearly equal decimals cancel is rounding noise,
// so 0.1+0.2-0.3 is 0 rather than 5.6e-17. Whole numbers are exact and are never touched.
double addWithoutNoise(double a, double b) noexcept {
    const double sum = a + b;
    if (std::abs(sum) < 8.0 * std::numeric_limits<double>::epsilon() * (std::abs(a) + std::abs(b)) &&
        (std::floor(a) != a || std::floor(b) != b)) {
        return 0.0;
    }
    return sum;
}

// An error in the last digit must not decide about a whole step in the calculator: floor(tan(45°))
// is 1, although the tangent comes out as 0.9999999999999999. Halves matter to round().
double withoutNoise(double value) noexcept {
    const double halves = std::round(2.0 * value) / 2.0;
    const double noise = 8.0 * std::numeric_limits<double>::epsilon() * std::abs(value);
    return std::abs(value) < 1.0e9 && std::abs(value - halves) <= noise ? halves : value;
}

// a mod b for the calculator: 7 is a multiple of 0.1, although not of the double nearest to it.
double remainderWithoutNoise(double a, double b) noexcept {
    const double quotient = withoutNoise(a / b);
    const bool multiple = std::abs(quotient) < 1.0e9 && std::floor(quotient) == quotient;
    return multiple && (std::floor(a) != a || std::floor(b) != b) ? 0.0 : std::fmod(a, b);
}

// a mod b with its derivatives.
Jet remainder(const Jet &a, const Jet &b, std::size_t order) noexcept {
    const double value = std::fmod(a.c[0], b.c[0]);
    const double quotient = std::trunc(a.c[0] / b.c[0]);
    if (!std::isfinite(value) || !std::isfinite(quotient)) return jets::corner(kNaN);
    // The value drops back to 0 where a is a multiple of b.
    if (value == 0.0 && quotient != 0.0) return jets::corner(value);
    Jet result = jets::subtract(a, jets::scale(b, quotient, order), order);
    result.c[0] = value;
    return result;
}

// floor(u) and its like: constant except where the argument crosses a step.
Jet stepFunction(FunctionId function, const Jet &u, double value, std::size_t order) noexcept {
    Jet distance = u;
    distance.c[0] = 0.0;
    for (const int side : {-1, 1}) {
        const int direction = jets::signBeside(distance, order, side);
        if (direction == 0) continue;
        const double beside = std::nextafter(
                u.c[0], direction * std::numeric_limits<double>::infinity());
        if (callFunction(function, &beside, false) != value) return jets::corner(value);
    }
    return jets::constant(value);
}

// Divides by a power of two near the given length, which is exact and keeps squares from
// overflowing.
double shrink(Jet &x, Jet &y, double length, std::size_t order) noexcept {
    const double unit = length > 0.0 ? std::scalbn(1.0, std::ilogb(length)) : 1.0;
    x = jets::scale(x, 1.0 / unit, order);
    y = jets::scale(y, 1.0 / unit, order);
    return unit;
}

// atan2(y, x), whose derivative is (x·y' - y·x') / (x² + y²).
Jet angleOf(Jet y, Jet x, double value, double radians, std::size_t order) noexcept {
    // The angle jumps by a full turn across the negative x axis.
    if (y.c[0] == 0.0 && x.c[0] < 0.0 &&
        (jets::signBeside(y, order, -1) < 0 || jets::signBeside(y, order, 1) < 0)) {
        return jets::corner(value);
    }
    shrink(x, y, std::hypot(x.c[0], y.c[0]), order);
    Jet yChange;
    Jet xChange;
    for (std::size_t k = 0; k < order; ++k) {
        yChange.c[k] = static_cast<double>(k + 1) * y.c[k + 1];
        xChange.c[k] = static_cast<double>(k + 1) * x.c[k + 1];
    }
    const Jet slope = jets::divide(
            jets::subtract(jets::multiply(x, yChange, order), jets::multiply(y, xChange, order),
                           order),
            jets::add(jets::multiply(x, x, order), jets::multiply(y, y, order), order), order);
    Jet result = jets::constant(value);
    for (std::size_t k = 1; k <= order; ++k) {
        result.c[k] = slope.c[k - 1] / (static_cast<double>(k) * radians);
    }
    return result;
}

/** A function of the table applied to series instead of numbers. */
Jet callFunction(FunctionId function, const Jet *arguments, std::size_t arity, bool useDegrees,
                 std::size_t order) noexcept {
    std::array<double, 3> values{};
    bool constant = true;
    for (std::size_t i = 0; i < arity; ++i) {
        values[i] = arguments[i].c[0];
        constant = constant && jets::isConstant(arguments[i], order);
    }
    const double value = callFunction(function, values.data(), useDegrees);
    if (constant) return jets::constant(value);
    if (!std::isfinite(value)) return jets::corner(kNaN);

    const Jet &u = arguments[0];
    const Jet &v = arity > 1 ? arguments[1] : u;
    const Jet square = jets::multiply(u, u, order);
    const auto shifted = [](Jet jet, double sign, double offset, std::size_t n) {
        jet = jets::scale(jet, sign, n);
        jet.c[0] += offset;
        return jet;
    };
    const auto inverse = [&](const Jet &slope, double unit) {
        return jets::chain(value, u, jets::scale(slope, unit, order), order);
    };
    // Radians in one unit of an angle.
    const double radians = useDegrees ? kPi / 180.0 : 1.0;
    Jet result;
    switch (function) {
        case FunctionId::Sin:
        case FunctionId::Cos:
        case FunctionId::Tan:
        case FunctionId::Sec:
        case FunctionId::Csc:
        case FunctionId::Cot: {
            const Jet angle = jets::scale(u, radians, order);
            Jet sineSeries;
            Jet cosineSeries;
            jets::sineAndCosine(angle, sine(values[0], useDegrees), cosine(values[0], useDegrees),
                                -1.0, order, sineSeries, cosineSeries);
            result = function == FunctionId::Sin ? sineSeries
                     : function == FunctionId::Cos ? cosineSeries
                     : function == FunctionId::Tan ? jets::tangent(angle, value, 1.0, order)
                     : function == FunctionId::Sec ? jets::reciprocal(cosineSeries, order)
                     : function == FunctionId::Csc ? jets::reciprocal(sineSeries, order)
                     : jets::divide(cosineSeries, sineSeries, order);
            break;
        }
        case FunctionId::Asin:
        case FunctionId::Acos: {
            Jet rest = jets::scale(square, -1.0, order);
            rest.c[0] = (1.0 - values[0]) * (1.0 + values[0]);
            result = inverse(jets::reciprocal(jets::squareRoot(rest, order), order),
                             (function == FunctionId::Asin ? 1.0 : -1.0) / radians);
            break;
        }
        case FunctionId::Atan:
            result = inverse(jets::reciprocal(shifted(square, 1.0, 1.0, order), order),
                             1.0 / radians);
            break;
        case FunctionId::Atan2: return angleOf(u, v, value, radians, order);
        case FunctionId::Sinh:
        case FunctionId::Cosh: {
            Jet sineSeries;
            Jet cosineSeries;
            jets::sineAndCosine(u, std::sinh(values[0]), std::cosh(values[0]), 1.0, order,
                                sineSeries, cosineSeries);
            result = function == FunctionId::Sinh ? sineSeries : cosineSeries;
            break;
        }
        case FunctionId::Tanh: result = jets::tangent(u, value, -1.0, order); break;
        case FunctionId::Asinh:
        case FunctionId::Acosh: {
            if (std::abs(values[0]) > 1.0e8) {
                // ln(2|u|) as far as the digits go. The square of u could overflow.
                const double sign = values[0] < 0.0 ? -1.0 : 1.0;
                result = jets::scale(
                        jets::logarithm(jets::scale(u, sign, order), order), sign, order);
                break;
            }
            const double offset = function == FunctionId::Asinh ? 1.0 : -1.0;
            result = inverse(jets::reciprocal(jets::squareRoot(
                    shifted(square, 1.0, offset, order), order), order), 1.0);
            break;
        }
        case FunctionId::Atanh:
            result = inverse(jets::reciprocal(shifted(square, -1.0, 1.0, order), order), 1.0);
            break;
        case FunctionId::Sqrt: result = jets::squareRoot(u, order); break;
        case FunctionId::Cbrt:
            result = jets::power(u, jets::constant(1.0 / 3.0), -1.0, order);
            break;
        case FunctionId::Abs: result = jets::absolute(u, order); break;
        case FunctionId::Exp: result = jets::exponential(u, order); break;
        case FunctionId::Exp2:
            result = jets::exponential(jets::scale(u, std::log(2.0), order), order);
            break;
        case FunctionId::Ln: result = jets::logarithm(u, order); break;
        case FunctionId::Log2:
            result = jets::scale(jets::logarithm(u, order), 1.0 / std::log(2.0), order);
            break;
        case FunctionId::Log10:
            result = jets::scale(jets::logarithm(u, order), 1.0 / std::log(10.0), order);
            break;
        case FunctionId::LogBase:
            result = jets::divide(jets::logarithm(u, order), jets::logarithm(v, order), order);
            break;
        case FunctionId::Floor:
        case FunctionId::Ceil:
        case FunctionId::Round:
        case FunctionId::Trunc:
        case FunctionId::Sign: return stepFunction(function, u, value, order);
        case FunctionId::Min: return jets::extremum(u, v, -1.0, order);
        case FunctionId::Max: return jets::extremum(u, v, 1.0, order);
        case FunctionId::Pow: result = jets::power(u, v, 0.0, order); break;
        case FunctionId::Fmod: return remainder(u, v, order);
        case FunctionId::Hypot: {
            Jet a = u;
            Jet b = v;
            const double unit = shrink(a, b, value, order);
            result = jets::scale(
                    jets::squareRoot(jets::add(jets::multiply(a, a, order),
                                               jets::multiply(b, b, order), order), order),
                    unit, order);
            break;
        }
        case FunctionId::Clamp:
            return jets::extremum(v, jets::extremum(u, arguments[2], -1.0, order), 1.0, order);
        case FunctionId::Deg: result = jets::scale(u, 180.0 / kPi, order); break;
        case FunctionId::Rad: result = jets::scale(u, kPi / 180.0, order); break;
        case FunctionId::Gamma: result = jets::gammaFunction(u, order); break;
        case FunctionId::Root:
            result = jets::power(u, jets::reciprocal(v, order), values[0] < 0.0 ? -1.0 : 0.0,
                                 order);
            break;
        case FunctionId::Combinations:
        case FunctionId::Permutations: return jets::corner(value);
    }
    result.c[0] = value;
    return result;
}

/** The bounds of a sum may be off by the rounding in an expression such as 0.1*30. */
struct TermRange {
    double first = 0.0;
    double count = 0.0;  // NaN if there is no such range.

    static TermRange between(double from, double to) noexcept {
        TermRange range;
        range.first = std::ceil(from - 1.0e-9);
        range.count = std::max(0.0, std::floor(to + 1.0e-9) - range.first + 1.0);
        if (!std::isfinite(from) || !std::isfinite(to)) range.count = kNaN;
        return range;
    }
};

class Evaluator final {
public:
    explicit Evaluator(const Program &program, bool useDegrees,
                       const ParameterValues &parameters, bool removeNoise = false,
                       double workLimit = kGraphWork)
            : ownContext_(new Context{useDegrees, removeNoise, parameters, workLimit}),
              context_(*ownContext_), program_(program), stack_(program.maxStack),
              locals_(frame_.data()) {
        createParts();
    }

    double evaluate(double x, double y, double t = 0.0) noexcept {
        context_.work = context_.workLimit;
        return run(x, y, t);
    }

    /** The derivative with respect to x, or NaN where the function has no tangent. */
    double slope(double x) {
        prepareJets();
        context_.work = context_.workLimit;
        return derivative(x, 1);
    }

    /** Sums that would take too long evaluate to NaN; this reports them as an error. */
    void throwIfTooLong() const {
        if (context_.exhausted) {
            throw EngineError(ErrorCode::TooManyTerms, "A sum or product has too many terms");
        }
    }

private:
    struct Context {
        bool useDegrees;
        bool removeNoise;
        const ParameterValues &parameters;
        double workLimit;
        double work = 0.0;  // What is left of the limit for the current evaluation.
        bool exhausted = false;
        // Definitions cannot call themselves, so one evaluator for each is never used twice at
        // the same time.
        std::unordered_map<const Program *, std::unique_ptr<Evaluator>> functions{};
    };

    // The body of a sum or a case shares the indices of the sums around it; a function has its own.
    Evaluator(const Program &program, Context &context, double *locals)
            : context_(context), program_(program), stack_(program.maxStack),
              locals_(locals == nullptr ? frame_.data() : locals) {
        createParts();
    }

    void createParts() {
        for (const Guard &guard : program_.guards) {
            guards_.emplace_back(new Evaluator(*guard.value, context_, locals_));
        }
        for (const Instruction &instruction : program_.instructions) {
            for (const auto &body : instruction.bodies) {
                if (instruction.opcode == OpCode::Invoke ||
                    instruction.opcode == OpCode::Derivative) {
                    std::unique_ptr<Evaluator> &function = context_.functions[body.get()];
                    if (function == nullptr) {
                        function.reset(new Evaluator(*body, context_, nullptr));
                    }
                    bodies_.push_back(function.get());
                } else {
                    parts_.emplace_back(new Evaluator(*body, context_, locals_));
                    bodies_.push_back(parts_.back().get());
                }
                if (instruction.opcode == OpCode::Derivative) bodies_.back()->prepareJets();
            }
        }
    }

    void prepareJets() {
        if (!jets_.empty()) return;
        jets_.resize(program_.maxStack);
        for (const auto &guard : guards_) guard->prepareJets();
        for (Evaluator *body : bodies_) body->prepareJets();
    }

    [[nodiscard]] double plus(double a, double b) const noexcept {
        return context_.removeNoise ? addWithoutNoise(a, b) : a + b;
    }

    [[nodiscard]] double remainderOf(double a, double b) const noexcept {
        return context_.removeNoise ? remainderWithoutNoise(a, b) : std::fmod(a, b);
    }

    [[nodiscard]] double factorialOf(double value) const noexcept {
        return factorial(context_.removeNoise ? withoutNoise(value) : value);
    }

    double call(FunctionId function, double *arguments, std::size_t arity) const noexcept {
        if (context_.removeNoise) {
            switch (function) {
                case FunctionId::Fmod: return remainderWithoutNoise(arguments[0], arguments[1]);
                // These jump, or end, at whole numbers.
                case FunctionId::Floor:
                case FunctionId::Ceil:
                case FunctionId::Round:
                case FunctionId::Trunc:
                case FunctionId::Asin:
                case FunctionId::Acos:
                case FunctionId::Acosh:
                case FunctionId::Combinations:
                case FunctionId::Permutations:
                    std::transform(arguments, arguments + arity, arguments, withoutNoise);
                    break;
                default: break;
            }
        }
        return callFunction(function, arguments, context_.useDegrees);
    }

    // Accounts for the terms of a sum; false once the evaluation takes too long.
    bool spend(double work) noexcept {
        context_.work -= work;
        if (context_.work >= 0.0) return true;
        context_.exhausted = true;
        return false;
    }

    static bool holds(Condition condition, double value) noexcept {
        if (!std::isfinite(value)) return false;
        switch (condition) {
            case Condition::Positive: return value > 0.0;
            case Condition::NotNegative: return value >= 0.0;
            case Condition::Zero: return std::abs(value) <= 1.0e-12;
        }
        return false;
    }

    double run(double x, double y, double t) noexcept {
        return isInside(x, y, t) ? compute(x, y, t) : kNaN;
    }

    bool isInside(double x, double y, double t) noexcept {
        for (std::size_t i = 0; i < guards_.size(); ++i) {
            if (!holds(program_.guards[i].condition, guards_[i]->run(x, y, t))) return false;
        }
        return true;
    }

    double compute(double x, double y, double t) noexcept {
        std::size_t stackPointer = 0;
        std::size_t body = 0;
        for (const Instruction &instruction : program_.instructions) {
            switch (instruction.opcode) {
                case OpCode::Constant:
                    stack_[stackPointer++] = instruction.immediate;
                    break;
                case OpCode::X:
                    stack_[stackPointer++] = x;
                    break;
                case OpCode::Y:
                    stack_[stackPointer++] = y;
                    break;
                case OpCode::T:
                    stack_[stackPointer++] = t;
                    break;
                case OpCode::Parameter:
                    stack_[stackPointer++] = context_.parameters[instruction.parameterIndex];
                    break;
                case OpCode::Local:
                    stack_[stackPointer++] = locals_[instruction.parameterIndex];
                    break;
                case OpCode::Add:
                    --stackPointer;
                    stack_[stackPointer - 1] = plus(stack_[stackPointer - 1], stack_[stackPointer]);
                    break;
                case OpCode::Subtract:
                    --stackPointer;
                    stack_[stackPointer - 1] = plus(stack_[stackPointer - 1], -stack_[stackPointer]);
                    break;
                case OpCode::Multiply:
                    stack_[stackPointer - 2] *= stack_[stackPointer - 1];
                    --stackPointer;
                    break;
                case OpCode::Divide:
                    stack_[stackPointer - 2] /= stack_[stackPointer - 1];
                    --stackPointer;
                    break;
                case OpCode::Modulo:
                    --stackPointer;
                    stack_[stackPointer - 1] =
                            remainderOf(stack_[stackPointer - 1], stack_[stackPointer]);
                    break;
                case OpCode::Power: {
                    double &base = stack_[stackPointer - 2];
                    const double exponent = stack_[stackPointer - 1];
                    base = base < 0.0 && instruction.immediate != 0.0
                           ? instruction.immediate * std::pow(-base, exponent)
                           : std::pow(base, exponent);
                    --stackPointer;
                    break;
                }
                case OpCode::Negate:
                    stack_[stackPointer - 1] = -stack_[stackPointer - 1];
                    break;
                case OpCode::Factorial:
                    stack_[stackPointer - 1] = factorialOf(stack_[stackPointer - 1]);
                    break;
                case OpCode::Call: {
                    const std::size_t first = stackPointer - instruction.arity;
                    stack_[first] = call(instruction.function, stack_.data() + first,
                                         instruction.arity);
                    stackPointer = first + 1;
                    break;
                }
                case OpCode::Invoke: {
                    const double argument = instruction.arity == 0 ? 0.0 : stack_[--stackPointer];
                    stack_[stackPointer++] = bodies_[body]->run(argument, 0.0, 0.0);
                    break;
                }
                case OpCode::Derivative:
                    stack_[stackPointer - 1] = bodies_[body]->derivative(
                            stack_[stackPointer - 1], instruction.arity);
                    break;
                case OpCode::Select: {
                    double value = kNaN;
                    for (std::size_t i = 0; i < instruction.bodies.size(); ++i) {
                        if (!bodies_[body + i]->isInside(x, y, t)) continue;
                        value = bodies_[body + i]->compute(x, y, t);
                        break;
                    }
                    stack_[stackPointer++] = value;
                    break;
                }
                case OpCode::Series: {
                    --stackPointer;
                    const TermRange range = TermRange::between(stack_[stackPointer - 1],
                                                               stack_[stackPointer]);
                    stack_[stackPointer - 1] = addTerms(instruction, *bodies_[body], range, x, y, t);
                    break;
                }
            }
            body += instruction.bodies.size();
        }
        return stack_[0];
    }

    double addTerms(const Instruction &series, Evaluator &term, const TermRange &range,
                    double x, double y, double t) noexcept {
        if (std::isnan(range.count) || !spend(range.count * (term.program_.cost + 1.0))) {
            return kNaN;
        }
        const bool product = series.immediate != 0.0;
        double &index = locals_[series.parameterIndex];
        const double outer = index;
        double total = product ? 1.0 : 0.0;
        for (double i = 0.0; i < range.count && std::isfinite(total); i += 1.0) {
            index = range.first + i;
            const double value = term.run(x, y, t);
            total = product ? total * value : plus(total, value);
        }
        index = outer;
        return total;
    }

    double derivative(double x, std::size_t order) noexcept {
        const Jet result = runJets(jets::variable(x), 0.0, 0.0, order);
        const double value = result.c[order] * jets::fallingFactorial(order, order);
        return std::isfinite(result.c[0]) && std::isfinite(value) ? value : kNaN;
    }

    // Whether the guards hold at the point (side 0), or right before (-1) or after (1) it.
    bool isInside(const Jet &x, double y, double t, std::size_t order, int side) noexcept {
        for (std::size_t i = 0; i < guards_.size(); ++i) {
            const Condition condition = program_.guards[i].condition;
            const Jet value = guards_[i]->runJets(x, y, t, order);
            if (side == 0 ? !holds(condition, value.c[0])
                          : !std::isfinite(value.c[0]) ||
                            !holds(condition, jets::signBeside(value, order, side))) {
                return false;
            }
        }
        return true;
    }

    /** The value and the derivatives around a point. x is the series of the argument there. */
    Jet runJets(const Jet &x, double y, double t, std::size_t order) noexcept {
        if (!isInside(x, y, t, order, 0)) return jets::corner(kNaN);
        const Jet result = computeJets(x, y, t, order);
        // The end of the domain has no derivative.
        return isInside(x, y, t, order, -1) && isInside(x, y, t, order, 1)
               ? result : jets::corner(result.c[0]);
    }

    Jet computeJets(const Jet &x, double y, double t, std::size_t order) noexcept {
        std::size_t top = 0;
        std::size_t body = 0;
        for (const Instruction &instruction : program_.instructions) {
            switch (instruction.opcode) {
                case OpCode::Constant:
                    jets_[top++] = jets::constant(instruction.immediate);
                    break;
                case OpCode::X:
                    jets_[top++] = x;
                    break;
                case OpCode::Y:
                    jets_[top++] = jets::constant(y);
                    break;
                case OpCode::T:
                    jets_[top++] = jets::constant(t);
                    break;
                case OpCode::Parameter:
                    jets_[top++] = jets::constant(context_.parameters[instruction.parameterIndex]);
                    break;
                case OpCode::Local:
                    jets_[top++] = jets::constant(locals_[instruction.parameterIndex]);
                    break;
                case OpCode::Add:
                    --top;
                    jets_[top - 1] = jets::add(jets_[top - 1], jets_[top], order);
                    break;
                case OpCode::Subtract:
                    --top;
                    jets_[top - 1] = jets::subtract(jets_[top - 1], jets_[top], order);
                    break;
                case OpCode::Multiply:
                    --top;
                    jets_[top - 1] = jets::multiply(jets_[top - 1], jets_[top], order);
                    break;
                case OpCode::Divide:
                    --top;
                    jets_[top - 1] = jets::divide(jets_[top - 1], jets_[top], order);
                    break;
                case OpCode::Modulo:
                    --top;
                    jets_[top - 1] = remainder(jets_[top - 1], jets_[top], order);
                    break;
                case OpCode::Power:
                    --top;
                    jets_[top - 1] = jets::power(jets_[top - 1], jets_[top],
                                                 instruction.immediate, order);
                    break;
                case OpCode::Negate:
                    jets_[top - 1] = jets::scale(jets_[top - 1], -1.0, order);
                    break;
                case OpCode::Factorial: {
                    const double value = factorial(jets_[top - 1].c[0]);
                    jets_[top - 1] = jets::isConstant(jets_[top - 1], order)
                                     ? jets::constant(value) : jets::corner(value);
                    break;
                }
                case OpCode::Call:
                    top -= instruction.arity;
                    jets_[top] = callFunction(instruction.function, jets_.data() + top,
                                              instruction.arity, context_.useDegrees, order);
                    ++top;
                    break;
                case OpCode::Invoke: {
                    const Jet argument = instruction.arity == 0 ? Jet{} : jets_[--top];
                    jets_[top++] = bodies_[body]->runJets(argument, 0.0, 0.0, order);
                    break;
                }
                case OpCode::Derivative:
                    jets_[top - 1] = derivativeJet(*bodies_[body], jets_[top - 1],
                                                   instruction.arity, order);
                    break;
                case OpCode::Select:
                    jets_[top++] = selectJet(body, instruction.bodies.size(), x, y, t, order);
                    break;
                case OpCode::Series:
                    --top;
                    jets_[top - 1] = addTermJets(instruction, *bodies_[body], jets_[top - 1],
                                                 jets_[top], x, y, t, order);
                    break;
            }
            body += instruction.bodies.size();
        }
        return jets_[0];
    }

    // The n-th derivative of a function as a series: the series of the function, differentiated
    // n times and applied to that of the argument.
    static Jet derivativeJet(Evaluator &function, const Jet &argument, std::size_t n,
                             std::size_t order) noexcept {
        const Jet series = function.runJets(jets::variable(argument.c[0]), 0.0, 0.0, order + n);
        // Nothing has a slope where it is undefined.
        if (!std::isfinite(series.c[0])) return jets::corner(kNaN);
        Jet derivative;
        for (std::size_t k = 0; k <= order; ++k) {
            derivative.c[k] = series.c[k + n] * jets::fallingFactorial(k + n, n);
        }
        return jets::compose(derivative, argument, order);
    }

    Jet selectJet(std::size_t first, std::size_t count, const Jet &x, double y, double t,
                  std::size_t order) noexcept {
        const auto caseAt = [&](int side) -> Evaluator * {
            for (std::size_t i = 0; i < count; ++i) {
                if (bodies_[first + i]->isInside(x, y, t, order, side)) return bodies_[first + i];
            }
            return nullptr;
        };
        Evaluator *const here = caseAt(0);
        if (here == nullptr) return jets::corner(kNaN);
        const Jet value = here->computeJets(x, y, t, order);
        Evaluator *const before = caseAt(-1);
        Evaluator *const after = caseAt(1);
        if (before == here && after == here) return value;
        if (before == nullptr || after == nullptr) return jets::corner(value.c[0]);
        // Between two cases there is a derivative if both sides agree on it.
        const Jet left = before->computeJets(x, y, t, order);
        const Jet right = after->computeJets(x, y, t, order);
        const auto agree = [](double a, double b) {
            return std::abs(a - b) <= 1.0e-9 * (1.0 + std::abs(a));
        };
        Jet result = jets::corner(value.c[0]);
        if (!agree(value.c[0], left.c[0]) || !agree(value.c[0], right.c[0])) return result;
        for (std::size_t k = 1; k <= order && agree(left.c[k], right.c[k]); ++k) {
            result.c[k] = left.c[k];
        }
        return result;
    }

    Jet addTermJets(const Instruction &series, Evaluator &term, const Jet &from, const Jet &to,
                    const Jet &x, double y, double t, std::size_t order) noexcept {
        const TermRange range = TermRange::between(from.c[0], to.c[0]);
        const double cost = (term.program_.cost + 1.0) *
                            static_cast<double>((order + 1) * (order + 1));
        if (std::isnan(range.count) || !spend(range.count * cost)) return jets::corner(kNaN);
        const bool product = series.immediate != 0.0;
        double &index = locals_[series.parameterIndex];
        const double outer = index;
        Jet total = jets::constant(product ? 1.0 : 0.0);
        for (double i = 0.0; i < range.count && std::isfinite(total.c[0]); i += 1.0) {
            index = range.first + i;
            const Jet value = term.runJets(x, y, t, order);
            total = product ? jets::multiply(total, value, order) : jets::add(total, value, order);
        }
        index = outer;
        // The number of terms changes where a bound that depends on x passes a whole number.
        const auto isFixed = [order](const Jet &bound) {
            return jets::isConstant(bound, order) ||
                   std::abs(bound.c[0] - std::round(bound.c[0])) > 1.0e-9;
        };
        return isFixed(from) && isFixed(to) ? total : jets::corner(total.c[0]);
    }

    std::unique_ptr<Context> ownContext_;  // Only in the evaluator of the whole expression.
    Context &context_;
    const Program &program_;
    std::vector<double> stack_;
    std::vector<Jet> jets_;
    std::array<double, kMaxSumDepth> frame_{};
    double *locals_;
    std::vector<std::unique_ptr<Evaluator>> guards_;
    std::vector<std::unique_ptr<Evaluator>> parts_;
    std::vector<Evaluator *> bodies_;  // Those of all instructions, in their order.
};

/** Computes a number with exact arithmetic, or throws NotExact. */
class ExactEvaluator final {
public:
    ExactEvaluator(bool useDegrees, const ParameterValues &parameters)
            : useDegrees_(useDegrees), parameters_(parameters) {}

    Exact evaluate(const Program &program) {
        Frame frame{};
        return run(program, nullptr, frame);
    }

private:
    using Frame = std::array<std::int64_t, kMaxSumDepth>;

    static Exact constant(double value) {
        if (value == kPi) return Exact::pi();
        if (value == kTau) return Exact(2) * Exact::pi();
        if (value == kE) return Exact::e();
        if (value == kPhi) {
            return (Exact(1) + Exact::squareRoot(Fraction{5, 1})) * Exact(Fraction{1, 2});
        }
        return Fraction::ofDecimal(value);
    }

    [[nodiscard]] Fraction degreesOf(const Exact &angle) const {
        return useDegrees_ ? angle.rational() : angle.multipleOfPi() * Fraction{180, 1};
    }

    [[nodiscard]] Exact angleOf(const Fraction &degrees) const {
        return useDegrees_ ? Exact(degrees) : Exact(degrees * Fraction{1, 180}) * Exact::pi();
    }

    static Exact factorialOf(std::int64_t n) {
        if (n < 0) throw NotExact();
        Fraction result{1, 1};
        for (std::int64_t i = 2; i <= n; ++i) result = result * Fraction{i, 1};
        return result;
    }

    static Exact combinationsOf(std::int64_t n, std::int64_t k, bool ordered) {
        if (n < 0) throw NotExact();
        if (k < 0 || k > n) return Exact();
        if (!ordered) k = std::min(k, n - k);
        Fraction result{1, 1};
        for (std::int64_t i = 1; i <= k; ++i) {
            result = result * (ordered ? Fraction{n - i + 1, 1} : Fraction::of(n - k + i, i));
        }
        return result;
    }

    static Exact power(const Exact &base, const Exact &exponent, double oddRootSign) {
        const Fraction degree = exponent.rational();
        if (degree.isInteger() || base.sign() >= 0) return base.power(degree);
        if (oddRootSign == 0.0) throw NotExact();
        return (-base).power(degree) * Exact(oddRootSign > 0.0 ? 1 : -1);
    }

    static Exact root(const Exact &value, const Fraction &degree) {
        const Fraction exponent = Fraction::of(degree.denominator, degree.numerator);
        const bool odd = degree.isInteger() && degree.numerator % 2 != 0;
        return power(value, exponent, odd ? -1.0 : 0.0);
    }

    // floor, ceil, round or trunc. Anything too close to a step to tell its side is given up.
    static Exact wholeNumber(FunctionId function, const Exact &number) {
        if (number.isRational() && number.rational().isInteger()) return number;
        const double value = number.value();
        if (std::abs(value) > 1.0e9 || std::abs(value - std::round(value)) < 1.0e-6) {
            throw NotExact();
        }
        return Exact(static_cast<std::int64_t>(callFunction(function, &value, false)));
    }

    static Exact remainderOf(const Exact &a, const Exact &b) {
        return a - b * wholeNumber(FunctionId::Trunc, a / b);
    }

    [[nodiscard]] Exact call(FunctionId function, const Exact *arguments) const {
        const Exact &a = arguments[0];
        switch (function) {
            case FunctionId::Sin: return exact::sine(degreesOf(a));
            case FunctionId::Cos: return exact::cosine(degreesOf(a));
            case FunctionId::Tan: return exact::sine(degreesOf(a)) / exact::cosine(degreesOf(a));
            case FunctionId::Cot: return exact::cosine(degreesOf(a)) / exact::sine(degreesOf(a));
            case FunctionId::Sec: return Exact(1) / exact::cosine(degreesOf(a));
            case FunctionId::Csc: return Exact(1) / exact::sine(degreesOf(a));
            case FunctionId::Asin: return angleOf(exact::inverseSine(a));
            case FunctionId::Acos:
                return angleOf(Fraction{90, 1} + exact::inverseSine(a) * Fraction{-1, 1});
            case FunctionId::Atan: return angleOf(exact::inverseTangent(a));
            case FunctionId::Sqrt: return a.squareRoot();
            case FunctionId::Cbrt: return root(a, Fraction{3, 1});
            case FunctionId::Root: return root(a, arguments[1].rational());
            case FunctionId::Abs: return a.sign() < 0 ? -a : a;
            case FunctionId::Exp: return Exact::e().power(a.integer());
            case FunctionId::Exp2: return Exact(2).power(a.rational());
            case FunctionId::Ln: return Exact(a.logarithm());
            case FunctionId::Log2: return exact::logarithm(a.rational(), Fraction{2, 1});
            case FunctionId::Log10: return exact::logarithm(a.rational(), Fraction{10, 1});
            case FunctionId::LogBase:
                return exact::logarithm(a.rational(), arguments[1].rational());
            case FunctionId::Floor:
            case FunctionId::Ceil:
            case FunctionId::Round:
            case FunctionId::Trunc: return wholeNumber(function, a);
            case FunctionId::Sign: return Exact(a.sign());
            case FunctionId::Min: return (a - arguments[1]).sign() <= 0 ? a : arguments[1];
            case FunctionId::Max: return (a - arguments[1]).sign() >= 0 ? a : arguments[1];
            case FunctionId::Pow: return power(a, arguments[1], 0.0);
            case FunctionId::Fmod: return remainderOf(a, arguments[1]);
            case FunctionId::Hypot: return (a * a + arguments[1] * arguments[1]).squareRoot();
            case FunctionId::Clamp:
                if ((arguments[2] - arguments[1]).sign() < 0) throw NotExact();
                if ((a - arguments[1]).sign() < 0) return arguments[1];
                return (a - arguments[2]).sign() > 0 ? arguments[2] : a;
            case FunctionId::Deg: return a * Exact(180) / Exact::pi();
            case FunctionId::Rad: return a * Exact::pi() / Exact(180);
            case FunctionId::Gamma: return factorialOf(Fraction::add(a.integer(), -1));
            case FunctionId::Combinations:
            case FunctionId::Permutations:
                return combinationsOf(a.integer(), arguments[1].integer(),
                                      function == FunctionId::Permutations);
            case FunctionId::Sinh:
            case FunctionId::Tanh:
            case FunctionId::Asinh:
            case FunctionId::Atanh:
                if (a.isZero()) return Exact();
                break;
            case FunctionId::Cosh:
                if (a.isZero()) return Exact(1);
                break;
            case FunctionId::Acosh:
                if (a == Exact(1)) return Exact();
                break;
            case FunctionId::Atan2: break;
        }
        throw NotExact();
    }

    bool isInside(const Program &program, const Exact *x, Frame &frame) {
        for (const Guard &guard : program.guards) {
            const int sign = run(*guard.value, x, frame).sign();
            if (guard.condition == Condition::Positive ? sign <= 0
                : guard.condition == Condition::NotNegative ? sign < 0 : sign != 0) {
                return false;
            }
        }
        return true;
    }

    Exact run(const Program &program, const Exact *x, Frame &frame) {
        if (!isInside(program, x, frame)) throw NotExact();
        return compute(program, x, frame);
    }

    Exact compute(const Program &program, const Exact *x, Frame &frame) {
        work_ -= static_cast<double>(program.instructions.size());
        if (work_ < 0.0) throw NotExact();
        std::vector<Exact> stack;
        stack.reserve(program.maxStack);
        const auto pop = [&stack] {
            Exact value = std::move(stack.back());
            stack.pop_back();
            return value;
        };
        for (const Instruction &instruction : program.instructions) {
            switch (instruction.opcode) {
                case OpCode::Constant:
                    stack.push_back(constant(instruction.immediate));
                    break;
                case OpCode::X:
                    if (x == nullptr) throw NotExact();
                    stack.push_back(*x);
                    break;
                case OpCode::Parameter:
                    stack.push_back(Fraction::ofDecimal(parameters_[instruction.parameterIndex]));
                    break;
                case OpCode::Local:
                    stack.push_back(Exact(frame[instruction.parameterIndex]));
                    break;
                case OpCode::Add: {
                    const Exact right = pop();
                    stack.back() = stack.back() + right;
                    break;
                }
                case OpCode::Subtract: {
                    const Exact right = pop();
                    stack.back() = stack.back() - right;
                    break;
                }
                case OpCode::Multiply: {
                    const Exact right = pop();
                    stack.back() = stack.back() * right;
                    break;
                }
                case OpCode::Divide: {
                    const Exact right = pop();
                    stack.back() = stack.back() / right;
                    break;
                }
                case OpCode::Modulo: {
                    const Exact right = pop();
                    stack.back() = remainderOf(stack.back(), right);
                    break;
                }
                case OpCode::Power: {
                    const Exact exponent = pop();
                    stack.back() = power(stack.back(), exponent, instruction.immediate);
                    break;
                }
                case OpCode::Negate:
                    stack.back() = -stack.back();
                    break;
                case OpCode::Factorial:
                    stack.back() = factorialOf(stack.back().integer());
                    break;
                case OpCode::Call: {
                    const std::size_t first = stack.size() - instruction.arity;
                    Exact value = call(instruction.function, stack.data() + first);
                    stack.resize(first);
                    stack.push_back(std::move(value));
                    break;
                }
                case OpCode::Invoke: {
                    Frame inner{};
                    if (instruction.arity == 0) {
                        stack.push_back(run(*instruction.bodies.front(), nullptr, inner));
                    } else {
                        const Exact argument = pop();
                        stack.push_back(run(*instruction.bodies.front(), &argument, inner));
                    }
                    break;
                }
                case OpCode::Select: {
                    const Program *chosen = nullptr;
                    for (const auto &body : instruction.bodies) {
                        if (isInside(*body, x, frame)) {
                            chosen = body.get();
                            break;
                        }
                    }
                    if (chosen == nullptr) throw NotExact();
                    stack.push_back(compute(*chosen, x, frame));
                    break;
                }
                case OpCode::Series: {
                    const TermRange range = [&] {
                        const double to = pop().value();
                        return TermRange::between(pop().value(), to);
                    }();
                    if (!(range.count <= 10'000.0) || std::abs(range.first) > 1.0e9) throw NotExact();
                    const bool product = instruction.immediate != 0.0;
                    std::int64_t &index = frame[instruction.parameterIndex];
                    const std::int64_t outer = index;
                    Exact total(product ? 1 : 0);
                    const auto first = static_cast<std::int64_t>(range.first);
                    const auto count = static_cast<std::int64_t>(range.count);
                    for (std::int64_t i = 0; i < count; ++i) {
                        index = first + i;
                        const Exact value = run(*instruction.bodies.front(), x, frame);
                        total = product ? total * value : total + value;
                    }
                    index = outer;
                    stack.push_back(std::move(total));
                    break;
                }
                case OpCode::Y:
                case OpCode::T:
                case OpCode::Derivative:
                    throw NotExact();
            }
        }
        return stack.front();
    }

    bool useDegrees_;
    const ParameterValues &parameters_;
    double work_ = kGraphWork;
};

enum class ExpressionKind : std::uint8_t {
    Explicit = 0,
    Implicit = 1,
    InequalityAbove = 2,
    InequalityBelow = 3,
    Polar = 4,
    Parametric = 5,
    Surface = 6,
    InequalityImplicit = 7,
    Definition = 8,  // A constant such as a=5. There is nothing to draw.
};

struct CompiledExpression {
    ExpressionKind kind = ExpressionKind::Explicit;
    Program program;
    Program secondProgram;
    std::uint32_t variableMask = 0;
    // Bounds on t or theta from a restriction such as {-5<t<5}. They set how far polar and
    // parametric curves are traced.
    std::vector<Program> lowerBounds;
    std::vector<Program> upperBounds;
};

// Bit 0 = x, bit 1 = y, bit 2 = t/theta. Domain guards count as well, so a caller can tell
// whether an expression is a plain number that needs no coordinate to evaluate.
std::uint32_t coordinateMask(const Program &program) {
    std::uint32_t mask = (program.usesX ? 1u : 0u) | (program.usesY ? 2u : 0u) |
                         (program.usesT ? 4u : 0u);
    for (const Guard &guard : program.guards) mask |= coordinateMask(*guard.value);
    return mask;
}

std::string trim(const std::string &value) {
    const std::size_t first = value.find_first_not_of(" \t\r\n");
    if (first == std::string::npos) return {};
    const std::size_t last = value.find_last_not_of(" \t\r\n");
    return value.substr(first, last - first + 1);
}

std::size_t topLevelComma(const std::string &source) {
    int depth = 0;
    for (std::size_t index = 0; index < source.size(); ++index) {
        if (source[index] == '(' || source[index] == '{') ++depth;
        else if (source[index] == ')' || source[index] == '}') --depth;
        else if (source[index] == ',' && depth == 1) return index;
    }
    return std::string::npos;
}

CompiledExpression makeCompiled(ExpressionKind kind, Program program,
                                Program second = Program{}) {
    const std::uint32_t mask = program.variableMask | second.variableMask;
    CompiledExpression compiled;
    compiled.kind = kind;
    compiled.program = std::move(program);
    compiled.secondProgram = std::move(second);
    compiled.variableMask = mask;
    return compiled;
}

bool isOnly(const Program &program, OpCode coordinate) {
    return program.instructions.size() == 1 &&
           program.instructions.front().opcode == coordinate;
}

// The position of the first of the characters from a position on. What {...} encloses is skipped:
// the comparisons of a piecewise function are not those of the row.
std::size_t findOutsideBraces(const std::string &source, const char *characters,
                              std::size_t from = 0) {
    int depth = 0;
    for (std::size_t index = 0; index < source.size(); ++index) {
        if (source[index] == '{') ++depth;
        else if (source[index] == '}') --depth;
        else if (index >= from && depth == 0 &&
                 std::strchr(characters, source[index]) != nullptr) return index;
    }
    return std::string::npos;
}

// Where a restriction such as {-2<x<3} begins if the source ends with one. {x<0: -x, x^2} is a
// value, not a restriction.
std::size_t trailingRestriction(const std::string &source) {
    if (source.empty() || source.back() != '}') return std::string::npos;
    int depth = 0;
    for (std::size_t index = source.size(); index-- > 0;) {
        if (source[index] == '}') ++depth;
        else if (source[index] == ':' && depth == 1) return std::string::npos;
        else if (source[index] == '{' && --depth == 0) return index;
    }
    return std::string::npos;
}

bool usesCoordinates(const std::string &source) {
    try {
        Lexer lexer(source);
        for (Token token = lexer.next(); token.type != TokenType::End; token = lexer.next()) {
            if (token.type == TokenType::Identifier &&
                (token.text == "x" || token.text == "y" || token.text == "t" ||
                 token.text == "theta")) {
                return true;
            }
        }
    } catch (const ParseError &) {
        // Whatever it is, compiling it reports the error.
    }
    return false;
}

struct Header {
    std::string name;
    char argument = '\0';  // None for a constant.
    std::size_t bodyBegin = 0;
};

/**
 * What a row without its restrictions defines: "f(x)=x^2" the function f, "a=5" the constant a.
 * "a=x^2" is an equation. ProjectDefinitions.java applies the same rules.
 */
std::optional<Header> definitionHeader(const std::string &source) {
    const std::size_t equals = findOutsideBraces(source, "=<>");
    if (equals == std::string::npos || source[equals] != '=' ||
        findOutsideBraces(source, "=<>", equals + 1) != std::string::npos) {
        return std::nullopt;
    }
    std::string left;
    for (std::size_t index = 0; index < equals; ++index) {
        const auto character = static_cast<unsigned char>(source[index]);
        if (std::isspace(character) == 0) left.push_back(static_cast<char>(std::tolower(character)));
    }
    // These letters have a meaning of their own.
    const auto isName = [](char character) {
        return isLetter(character) && std::strchr("xyzrte", character) == nullptr;
    };
    Header header;
    header.bodyBegin = equals + 1;
    if (left.size() == 4 && isName(left[0]) && left[1] == '(' && isLetter(left[2]) &&
        left[2] != 'e' && left[3] == ')') {
        header.name = left.substr(0, 1);
        header.argument = left[2];
        return header;
    }
    if ((left == "ans" || (left.size() == 1 && isName(left[0]))) &&
        !usesCoordinates(source.substr(equals + 1))) {
        header.name = left;
        return header;
    }
    return std::nullopt;
}

CompiledExpression compileRelation(const std::string &source, const Scope &scope) {
    const auto parse = [&](std::size_t begin, std::size_t end) {
        return Parser(source.substr(begin, end - begin), begin, scope).parse();
    };
    if (source.size() >= 5 && source.front() == '(' && source.back() == ')') {
        const std::size_t comma = topLevelComma(source);
        if (comma != std::string::npos) {
            Program xProgram = parse(1, comma);
            return makeCompiled(ExpressionKind::Parametric, std::move(xProgram),
                                parse(comma + 1, source.size() - 1));
        }
    }

    // Inequalities are compiled to the same bytecode as equations. Common y>f(x) forms keep
    // one-dimensional sampling; general relations use a filled marching grid.
    const std::size_t relation = findOutsideBraces(source, "<>");
    if (relation != std::string::npos) {
        const bool greater = source[relation] == '>';
        const bool orEqual = relation + 1 < source.size() && source[relation + 1] == '=';
        const std::size_t rightBegin = relation + (orEqual ? 2 : 1);
        if (relation == 0 || rightBegin >= source.size()) {
            throw ParseError(relation, ErrorCode::MissingSide,
                             "Both sides of an inequality must contain an expression");
        }
        Program left = parse(0, relation);
        Program right = parse(rightBegin, source.size());
        if (isOnly(left, OpCode::Y) && !right.usesY) {
            return makeCompiled(greater ? ExpressionKind::InequalityAbove
                                        : ExpressionKind::InequalityBelow, std::move(right));
        }
        if (isOnly(right, OpCode::Y) && !left.usesY) {
            return makeCompiled(greater ? ExpressionKind::InequalityBelow
                                        : ExpressionKind::InequalityAbove, std::move(left));
        }
        // Normalize the relation so values >= 0 are always inside the shaded region.
        return makeCompiled(ExpressionKind::InequalityImplicit,
                            greater ? difference(std::move(left), right)
                                    : difference(std::move(right), left));
    }

    const std::size_t equals = findOutsideBraces(source, "=");
    if (equals == std::string::npos) {
        Program program = parse(0, source.size());
        if (program.usesY) {
            throw ParseError(0, ErrorCode::YNeedsEquation,
                             "Variable y requires an equation such as y=f(x)");
        }
        return makeCompiled(ExpressionKind::Explicit, std::move(program));
    }
    const std::size_t secondEquals = findOutsideBraces(source, "=", equals + 1);
    if (secondEquals != std::string::npos) {
        throw ParseError(secondEquals, ErrorCode::SecondEquals,
                         "Only one equality is supported per expression");
    }
    const std::string leftText = trim(source.substr(0, equals));
    if (leftText.empty() || trim(source.substr(equals + 1)).empty()) {
        throw ParseError(equals, ErrorCode::MissingSide,
                         "Both sides of an equality must contain an expression");
    }
    if (leftText == "r" || leftText == "R") {
        return makeCompiled(ExpressionKind::Polar, parse(equals + 1, source.size()));
    }
    if (leftText == "z" || leftText == "Z") {
        return makeCompiled(ExpressionKind::Surface, parse(equals + 1, source.size()));
    }

    Program left = parse(0, equals);
    Program right = parse(equals + 1, source.size());

    // Keep the overwhelmingly common y=f(x) form on the one-dimensional fast
    // path. All other equalities are true two-dimensional implicit contours.
    if (isOnly(left, OpCode::Y) && !right.usesY) {
        return makeCompiled(ExpressionKind::Explicit, std::move(right));
    }
    if (isOnly(right, OpCode::Y) && !left.usesY) {
        return makeCompiled(ExpressionKind::Explicit, std::move(left));
    }
    return makeCompiled(ExpressionKind::Implicit, difference(std::move(left), right));
}

void restrict(CompiledExpression &expression, const Comparisons &comparisons) {
    for (std::size_t i = 0; i < comparisons.operators.size(); ++i) {
        const TokenType operation = comparisons.operators[i];
        const bool ascending = operation == TokenType::Less || operation == TokenType::LessEqual;
        const Program &left = comparisons.sides[i];
        const Program &right = comparisons.sides[i + 1];
        if (isOnly(left, OpCode::T) && coordinateMask(right) == 0u) {
            (ascending ? expression.upperBounds : expression.lowerBounds).push_back(right);
        } else if (isOnly(right, OpCode::T) && coordinateMask(left) == 0u) {
            (ascending ? expression.lowerBounds : expression.upperBounds).push_back(left);
        }
    }
    for (const Guard &guard : makeGuards(comparisons)) {
        for (Program *program : {&expression.program, &expression.secondProgram}) {
            if (program->instructions.empty()) continue;
            program->guards.push_back(guard);
            program->variableMask |= guard.value->variableMask;
            program->finalize();
        }
        expression.variableMask |= guard.value->variableMask;
    }
}

std::shared_ptr<const CompiledExpression> compileRow(const std::string &source,
                                                     Definitions &definitions, int depth) {
    std::string text = trim(source);
    std::vector<std::pair<std::size_t, std::string>> restrictions;
    for (std::size_t brace = trailingRestriction(text); brace != std::string::npos;
         brace = trailingRestriction(text)) {
        restrictions.emplace_back(brace + 1, text.substr(brace + 1, text.size() - brace - 2));
        text = trim(text.substr(0, brace));
    }

    Scope scope{&definitions, depth};
    auto result = std::make_shared<CompiledExpression>();
    const std::optional<Header> header = definitionHeader(text);
    if (header.has_value() && !trim(text.substr(header->bodyBegin)).empty()) {
        scope.defining = true;
        scope.argument = header->argument;
        *result = makeCompiled(
                header->argument == '\0' ? ExpressionKind::Definition : ExpressionKind::Explicit,
                Parser(text.substr(header->bodyBegin), header->bodyBegin, scope).parse());
    } else {
        *result = compileRelation(text, scope);
    }
    for (const auto &[offset, restriction] : restrictions) {
        restrict(*result, Parser(restriction, offset, scope).parseRestriction());
    }
    return result;
}

Definitions::Definitions(const std::vector<std::string> &sources) {
    for (const std::string &source : sources) {
        std::string text = trim(source);
        for (std::size_t brace = trailingRestriction(text); brace != std::string::npos;
             brace = trailingRestriction(text)) {
            text = trim(text.substr(0, brace));
        }
        if (const std::optional<Header> header = definitionHeader(text)) {
            Definition definition;
            definition.name = header->name;
            definition.source = source;
            definition.function = header->argument != '\0';
            definitions_.push_back(std::move(definition));
        }
    }
}

const Definition *Definitions::find(const std::string &name, int depth) {
    Definition *found = nullptr;
    for (Definition &definition : definitions_) {
        if (definition.name != name) continue;
        if (found != nullptr) {
            throw EngineError(ErrorCode::DuplicateDefinition,
                              "'" + name + "' is defined in several rows",
                              EngineError::kNoPosition, name);
        }
        found = &definition;
    }
    if (found == nullptr) return nullptr;
    if (found->state == Definition::State::Unused) compile(*found, depth);
    if (found->state == Definition::State::Compiling) found->error = ErrorCode::CircularDefinition;
    if (found->state != Definition::State::Ready) {
        throw EngineError(found->error, found->error == ErrorCode::CircularDefinition
                                        ? "'" + name + "' is defined through itself"
                                        : "The row that defines '" + name + "' has an error",
                          EngineError::kNoPosition, name);
    }
    return found;
}

void Definitions::compile(Definition &definition, int depth) {
    definition.state = Definition::State::Compiling;
    try {
        const auto compiled = compileRow(definition.source, *this, depth);
        definition.program = std::shared_ptr<const Program>(compiled, &compiled->program);
        definition.state = Definition::State::Ready;
    } catch (const EngineError &) {
        definition.state = Definition::State::Broken;
    }
}

/** Compiles a row. The definitions are the texts of all rows, whether they define something or not. */
std::shared_ptr<const CompiledExpression> compileExpression(
        const std::string &source, const std::vector<std::string> &rows = {}) {
    Definitions definitions(rows);
    return compileRow(source, definitions, 0);
}

struct Viewport {
    double xMin;
    double xMax;
    double yMin;
    double yMax;
    double xSpan;
    double ySpan;
    // Height by width of the area on the screen, or 0 if one unit is as long on both axes.
    double aspect = 0.0;

    /** How many rows make square cells with this many columns. */
    [[nodiscard]] double rowsFor(int columns) const noexcept {
        return columns * (aspect > 0.0 ? aspect : ySpan / xSpan);
    }
};

Viewport validateViewport(double xMin, double xMax, double yMin, double yMax,
                          int resolution) {
    if (!std::isfinite(xMin) || !std::isfinite(xMax) ||
        !std::isfinite(yMin) || !std::isfinite(yMax)) {
        throw ArgumentError("Viewport bounds must be finite");
    }
    if (!(xMin < xMax) || !(yMin < yMax)) {
        throw ArgumentError("Viewport minimums must be smaller than maximums");
    }
    const double xSpan = xMax - xMin;
    const double ySpan = yMax - yMin;
    if (!std::isfinite(xSpan) || !std::isfinite(ySpan)) {
        throw ArgumentError("Viewport span is too large");
    }
    constexpr double maxFloat = static_cast<double>(std::numeric_limits<float>::max());
    if (std::abs(xMin) > maxFloat || std::abs(xMax) > maxFloat ||
        std::abs(yMin) > maxFloat || std::abs(yMax) > maxFloat) {
        throw ArgumentError("Viewport bounds cannot be represented as float coordinates");
    }
    if (resolution < kMinResolution || resolution > kMaxExplicitResolution) {
        std::ostringstream message;
        message << "Resolution must be between " << kMinResolution << " and "
                << kMaxExplicitResolution;
        throw ArgumentError(message.str());
    }
    return {xMin, xMax, yMin, yMax, xSpan, ySpan, 0.0};
}

void ensureOutputCapacity(const std::vector<float> &output, std::size_t additional) {
    if (additional > kMaxOutputFloats || output.size() > kMaxOutputFloats - additional) {
        throw ComplexityError(
                "The implicit contour is too complex at this resolution; zoom in or reduce resolution");
    }
}

void appendPoint(std::vector<float> &output, double x, double y) {
    ensureOutputCapacity(output, 2);
    output.push_back(static_cast<float>(x));
    output.push_back(static_cast<float>(y));
}

void appendSeparator(std::vector<float> &output) {
    ensureOutputCapacity(output, 2);
    const float nan = std::numeric_limits<float>::quiet_NaN();
    output.push_back(nan);
    output.push_back(nan);
}

bool generationCancelled(const std::atomic<std::uint64_t> &cancellationEpoch,
                         std::uint64_t expectedEpoch) noexcept {
    return cancellationEpoch.load(std::memory_order_acquire) != expectedEpoch;
}

void throwIfCancelled(const std::atomic<std::uint64_t> &cancellationEpoch,
                      std::uint64_t expectedEpoch) {
    if (generationCancelled(cancellationEpoch, expectedEpoch)) {
        throw CancellationError("Graph generation was cancelled");
    }
}

struct Point {
    double x;
    double y;
};

/**
 * Narrows two neighbouring samples down to the place between them where the function jumps.
 * Returns false if it has no jump there, however steep it is: halving the interval over and over
 * brings the values together unless something separates them.
 */
bool findJump(Evaluator &evaluator, Point &left, Point &right, double smallest) {
    for (int step = 0; step < 40; ++step) {
        double middle = left.x + (right.x - left.x) * 0.5;
        if (!(left.x < middle && middle < right.x)) break;
        double value = evaluator.evaluate(middle, 0.0);
        if (!std::isfinite(value)) {
            // |x|/x is undefined exactly where it jumps: look next to that point.
            middle = left.x + (right.x - left.x) * 0.375;
            value = evaluator.evaluate(middle, 0.0);
            if (!std::isfinite(value) || !(left.x < middle && middle < right.x)) break;
        }
        (std::abs(value - left.y) > std::abs(right.y - value) ? right : left) = {middle, value};
        if (std::abs(right.y - left.y) < smallest) return false;
    }
    return true;
}

std::vector<float> sampleExplicit(
        const Program &program, const Viewport &viewport, int resolution,
        const std::atomic<std::uint64_t> &cancellationEpoch,
        std::uint64_t expectedEpoch, bool useDegrees,
        const ParameterValues &parameters) {
    Evaluator evaluator(program, useDegrees, parameters);
    std::vector<float> output;
    output.reserve(static_cast<std::size_t>(resolution) * 2 + 16);

    const double xStep = viewport.xSpan / static_cast<double>(resolution - 1);
    const double yCenter = viewport.yMin + viewport.ySpan * 0.5;
    // Far-offscreen coordinates can overflow Canvas' transform math. A guard
    // band still retains enough data for correct clipping at the viewport edge.
    const double yGuard = viewport.ySpan * 64.0;
    const double guardMin = yCenter - yGuard;
    const double guardMax = yCenter + yGuard;
    // About two pixels: a smaller step looks like a slope anyway.
    const double smallestJump = viewport.ySpan / 1'000.0;

    bool hasPrevious = false;
    bool separatorPending = false;
    double previousX = 0.0;
    double previousY = 0.0;

    for (int index = 0; index < resolution; ++index) {
        if ((index & 63) == 0) {
            throwIfCancelled(cancellationEpoch, expectedEpoch);
            evaluator.throwIfTooLong();
        }
        const double x = index + 1 == resolution
                         ? viewport.xMax
                         : viewport.xMin + static_cast<double>(index) * xStep;
        const double y = evaluator.evaluate(x, 0.0);
        constexpr double maxFloat =
                static_cast<double>(std::numeric_limits<float>::max());
        const bool valid = std::isfinite(y) && std::abs(y) <= maxFloat &&
                           y >= guardMin && y <= guardMax;
        if (!valid) {
            separatorPending = separatorPending || hasPrevious;
            hasPrevious = false;
            continue;
        }

        bool discontinuity = false;
        if (hasPrevious) {
            const double delta = std::abs(y - previousY);
            const bool oppositeOutside =
                    (previousY < viewport.yMin && y > viewport.yMax) ||
                    (previousY > viewport.yMax && y < viewport.yMin);
            if (oppositeOutside || delta > viewport.ySpan * 4.0) {
                const double middleX = previousX + (x - previousX) * 0.5;
                const double middleY = evaluator.evaluate(middleX, 0.0);
                const double linearMiddle = previousY * 0.5 + y * 0.5;
                discontinuity = !std::isfinite(middleY) ||
                                middleY < guardMin || middleY > guardMax ||
                                std::abs(middleY - linearMiddle) > viewport.ySpan;
            }
            const bool visible = std::min(y, previousY) <= viewport.yMax &&
                                 std::max(y, previousY) >= viewport.yMin;
            if (!discontinuity && program.mayJump && visible && delta > smallestJump) {
                Point left{previousX, previousY};
                Point right{x, y};
                if (findJump(evaluator, left, right, smallestJump)) {
                    // Both pieces reach up to the jump, and no line connects them.
                    appendPoint(output, left.x, left.y);
                    appendSeparator(output);
                    appendPoint(output, right.x, right.y);
                }
            }
        }

        if (discontinuity) {
            separatorPending = true;
            hasPrevious = false;
        }
        if (separatorPending && !output.empty()) {
            appendSeparator(output);
            separatorPending = false;
        }
        appendPoint(output, x, y);
        previousX = x;
        previousY = y;
        hasPrevious = true;
    }
    evaluator.throwIfTooLong();
    return output;
}

struct EdgeHit {
    Point point{};
    bool valid = false;
};

bool sameSign(double first, double second) noexcept {
    return std::signbit(first) == std::signbit(second);
}

EdgeHit findEdgeRoot(Evaluator &evaluator, Point firstPoint, Point secondPoint,
                     double firstValue, double secondValue) {
    if (firstValue == 0.0) return {firstPoint, true};
    if (secondValue == 0.0) return {secondPoint, true};
    if (sameSign(firstValue, secondValue)) return {};

    Point lowPoint = firstPoint;
    Point highPoint = secondPoint;
    double lowValue = firstValue;
    double highValue = secondValue;
    Point bestPoint = std::abs(lowValue) < std::abs(highValue) ? lowPoint : highPoint;
    double bestValue = std::abs(lowValue) < std::abs(highValue) ? lowValue : highValue;

    for (int iteration = 0; iteration < 10; ++iteration) {
        double ratio;
        if (iteration == 0) {
            ratio = lowValue / (lowValue - highValue);
            ratio = std::max(0.0, std::min(1.0, ratio));
        } else {
            ratio = 0.5;
        }
        const Point candidate{
                lowPoint.x + (highPoint.x - lowPoint.x) * ratio,
                lowPoint.y + (highPoint.y - lowPoint.y) * ratio};
        const double candidateValue = evaluator.evaluate(candidate.x, candidate.y);
        // A non-finite value at the apparent crossing is normally a pole, not
        // a zero (for example 1/x=0). Do not draw a false implicit contour.
        if (!std::isfinite(candidateValue)) {
            return {};
        }
        if (std::abs(candidateValue) < std::abs(bestValue)) {
            bestPoint = candidate;
            bestValue = candidateValue;
        }
        if (candidateValue == 0.0) {
            return {candidate, true};
        }
        if (sameSign(candidateValue, lowValue)) {
            lowPoint = candidate;
            lowValue = candidateValue;
        } else {
            highPoint = candidate;
            highValue = candidateValue;
        }
    }

    const double endpointScale = std::max(std::abs(firstValue), std::abs(secondValue));
    const double tolerance = std::max(1.0e-10, endpointScale * 0.02);
    return {bestPoint, std::abs(bestValue) <= tolerance};
}

void appendSegment(std::vector<float> &output, const EdgeHit &first,
                   const EdgeHit &second) {
    if (!first.valid || !second.valid) return;
    if (!output.empty()) appendSeparator(output);
    appendPoint(output, first.point.x, first.point.y);
    appendPoint(output, second.point.x, second.point.y);
}

std::vector<float> sampleImplicit(const Program &program, const Viewport &viewport,
                                  int requestedResolution,
                                  const std::atomic<std::uint64_t> &cancellationEpoch,
                                  std::uint64_t expectedEpoch, bool useDegrees,
                                  const ParameterValues &parameters) {
    // Java requests roughly 1.5 samples per screen pixel. That density is ideal
    // for y=f(x), but would be quadratic here. Downscale marching squares while
    // keeping the cells approximately square on the screen.
    const int columns = std::min(requestedResolution, kMaxImplicitColumns);
    const double idealRows = viewport.rowsFor(columns);
    int rows;
    if (!std::isfinite(idealRows) || idealRows >= kMaxImplicitRows) {
        rows = kMaxImplicitRows;
    } else if (idealRows <= kMinResolution) {
        rows = kMinResolution;
    } else {
        rows = static_cast<int>(std::llround(idealRows));
    }
    const double xStep = viewport.xSpan / static_cast<double>(columns);
    const double yStep = viewport.ySpan / static_cast<double>(rows);

    Evaluator evaluator(program, useDegrees, parameters);
    std::vector<double> bottom(static_cast<std::size_t>(columns) + 1);
    std::vector<double> top(static_cast<std::size_t>(columns) + 1);
    for (int column = 0; column <= columns; ++column) {
        const double x = column == columns
                         ? viewport.xMax
                         : viewport.xMin + static_cast<double>(column) * xStep;
        bottom[static_cast<std::size_t>(column)] = evaluator.evaluate(x, viewport.yMin);
    }

    std::vector<float> output;
    output.reserve(static_cast<std::size_t>(columns + rows) * 12);

    for (int row = 0; row < rows; ++row) {
        throwIfCancelled(cancellationEpoch, expectedEpoch);
        evaluator.throwIfTooLong();
        const double y0 = viewport.yMin + static_cast<double>(row) * yStep;
        const double y1 = row + 1 == rows ? viewport.yMax : y0 + yStep;
        for (int column = 0; column <= columns; ++column) {
            const double x = column == columns
                             ? viewport.xMax
                             : viewport.xMin + static_cast<double>(column) * xStep;
            top[static_cast<std::size_t>(column)] = evaluator.evaluate(x, y1);
        }

        for (int column = 0; column < columns; ++column) {
            if ((column & 15) == 0) {
                throwIfCancelled(cancellationEpoch, expectedEpoch);
            }
            const double x0 = viewport.xMin + static_cast<double>(column) * xStep;
            const double x1 = column + 1 == columns ? viewport.xMax : x0 + xStep;
            // Clockwise corners: bottom-left, bottom-right, top-right, top-left.
            const Point corners[4] = {{x0, y0}, {x1, y0}, {x1, y1}, {x0, y1}};
            const double values[4] = {
                    bottom[static_cast<std::size_t>(column)],
                    bottom[static_cast<std::size_t>(column + 1)],
                    top[static_cast<std::size_t>(column + 1)],
                    top[static_cast<std::size_t>(column)]};
            if (!std::isfinite(values[0]) || !std::isfinite(values[1]) ||
                !std::isfinite(values[2]) || !std::isfinite(values[3])) {
                continue;
            }

            int cellCase = 0;
            for (int corner = 0; corner < 4; ++corner) {
                if (values[corner] >= 0.0) cellCase |= 1 << corner;
            }
            if (cellCase == 0 || cellCase == 15) continue;

            // Edges: bottom 0-1, right 1-2, top 2-3, left 3-0.
            EdgeHit edgeHits[4];
            bool edgeComputed[4] = {false, false, false, false};
            const auto edge = [&](int index) -> const EdgeHit & {
                if (!edgeComputed[index]) {
                    static constexpr int firstCorner[4] = {0, 1, 2, 3};
                    static constexpr int secondCorner[4] = {1, 2, 3, 0};
                    const int first = firstCorner[index];
                    const int second = secondCorner[index];
                    edgeHits[index] = findEdgeRoot(evaluator,
                                                   corners[first], corners[second],
                                                   values[first], values[second]);
                    edgeComputed[index] = true;
                }
                return edgeHits[index];
            };
            const auto segment = [&](int first, int second) {
                appendSegment(output, edge(first), edge(second));
            };

            switch (cellCase) {
                case 1: segment(3, 0); break;
                case 2: segment(0, 1); break;
                case 3: segment(3, 1); break;
                case 4: segment(1, 2); break;
                case 5: {
                    const double center = evaluator.evaluate(x0 + xStep * 0.5,
                                                             y0 + yStep * 0.5);
                    if (std::isfinite(center) && center >= 0.0) {
                        segment(0, 1);
                        segment(2, 3);
                    } else {
                        segment(3, 0);
                        segment(1, 2);
                    }
                    break;
                }
                case 6: segment(0, 2); break;
                case 7: segment(3, 2); break;
                case 8: segment(2, 3); break;
                case 9: segment(0, 2); break;
                case 10: {
                    const double center = evaluator.evaluate(x0 + xStep * 0.5,
                                                             y0 + yStep * 0.5);
                    if (std::isfinite(center) && center >= 0.0) {
                        segment(3, 0);
                        segment(1, 2);
                    } else {
                        segment(0, 1);
                        segment(2, 3);
                    }
                    break;
                }
                case 11: segment(1, 2); break;
                case 12: segment(1, 3); break;
                case 13: segment(0, 1); break;
                case 14: segment(3, 0); break;
                default: break;
            }
        }
        bottom.swap(top);
    }
    evaluator.throwIfTooLong();
    return output;
}

struct CurveRange {
    double begin;
    double end;
    int samples;
};

// Most turns traced for a curve that does not close, such as r=theta.
constexpr int kMaxTurns = 6;
constexpr int kMaxCurveSamples = 16'384;

/**
 * Chooses the values of t a curve is traced over: the restriction the user wrote, else as many
 * turns as the curve needs to close, else a fixed number of turns. Curves such as (t,t^2) are
 * traced on both sides of zero, polar spirals from zero outwards.
 */
CurveRange curveRange(const CompiledExpression &expression, int resolution, bool useDegrees,
                      const ParameterValues &parameters) {
    const double turn = useDegrees ? 360.0 : kTau;
    const bool polar = expression.kind == ExpressionKind::Polar;
    double lower = -std::numeric_limits<double>::infinity();
    double upper = std::numeric_limits<double>::infinity();
    for (const Program &bound : expression.lowerBounds) {
        lower = std::max(lower, Evaluator(bound, useDegrees, parameters).evaluate(0.0, 0.0));
    }
    for (const Program &bound : expression.upperBounds) {
        upper = std::min(upper, Evaluator(bound, useDegrees, parameters).evaluate(0.0, 0.0));
    }

    int turns = kMaxTurns;
    if (expression.lowerBounds.empty() && expression.upperBounds.empty()) {
        Evaluator first(expression.program, useDegrees, parameters);
        Evaluator second(polar ? expression.program : expression.secondProgram, useDegrees,
                         parameters);
        const auto repeats = [&](double period) {
            for (int probe = 0; probe < 12; ++probe) {
                const double t = turn * (0.0371 + probe * 0.0809);
                for (Evaluator *evaluator : {&first, &second}) {
                    const double a = evaluator->evaluate(0.0, 0.0, t);
                    const double b = evaluator->evaluate(0.0, 0.0, t + period);
                    if (std::isfinite(a) != std::isfinite(b)) return false;
                    if (std::isfinite(a) && std::abs(a - b) > 1.0e-9 * (1.0 + std::abs(a))) {
                        return false;
                    }
                }
            }
            return true;
        };
        turns = 1;
        while (turns <= kMaxTurns && !repeats(turn * turns)) ++turns;
        lower = 0.0;
        if (turns > kMaxTurns) {
            turns = kMaxTurns;
            if (!polar) lower = -turn * turns;
        }
        upper = turn * turns;
    } else {
        if (!std::isfinite(lower)) lower = upper - turn * turns;
        if (!std::isfinite(upper)) upper = lower + turn * turns;
        // A strict bound excludes its endpoint; stop just short of it instead of losing a step.
        const double inset = (upper - lower) * 1.0e-9;
        lower += inset;
        upper -= inset;
    }
    const double traced = std::min((upper - lower) / turn, static_cast<double>(kMaxCurveSamples));
    const double samples = std::max(1.0, std::ceil(traced)) * resolution;
    return {lower, upper, static_cast<int>(std::max<double>(
            kMinResolution, std::min<double>(samples, kMaxCurveSamples)))};
}

/** Traces a curve; {@code pointAt(t)} returns its graph-space point. */
template <typename PointAt>
std::vector<float> sampleCurve(const CurveRange &range,
                               const std::atomic<std::uint64_t> &cancellationEpoch,
                               std::uint64_t expectedEpoch, PointAt pointAt) {
    std::vector<float> output;
    if (!std::isfinite(range.begin) || !std::isfinite(range.end) || !(range.begin < range.end)) {
        return output;
    }
    output.reserve(static_cast<std::size_t>(range.samples) * 2 + 8);
    constexpr double maxFloat = static_cast<double>(std::numeric_limits<float>::max());
    bool separated = true;
    for (int index = 0; index < range.samples; ++index) {
        if ((index & 63) == 0) throwIfCancelled(cancellationEpoch, expectedEpoch);
        const double fraction = static_cast<double>(index) /
                                static_cast<double>(range.samples - 1);
        const Point point = pointAt(range.begin + (range.end - range.begin) * fraction);
        if (!(std::abs(point.x) <= maxFloat) || !(std::abs(point.y) <= maxFloat)) {
            separated = true;
            continue;
        }
        if (separated && !output.empty()) appendSeparator(output);
        appendPoint(output, point.x, point.y);
        separated = false;
    }
    return output;
}

std::vector<float> sampleParametric(
        const CompiledExpression &expression, int resolution,
        const std::atomic<std::uint64_t> &cancellationEpoch,
        std::uint64_t expectedEpoch, bool useDegrees,
        const ParameterValues &parameters) {
    Evaluator x(expression.program, useDegrees, parameters);
    Evaluator y(expression.secondProgram, useDegrees, parameters);
    return sampleCurve(curveRange(expression, resolution, useDegrees, parameters),
                       cancellationEpoch, expectedEpoch, [&](double t) {
                const Point point{x.evaluate(0.0, 0.0, t), y.evaluate(0.0, 0.0, t)};
                x.throwIfTooLong();
                y.throwIfTooLong();
                return point;
            });
}

std::vector<float> samplePolar(
        const CompiledExpression &expression, int resolution,
        const std::atomic<std::uint64_t> &cancellationEpoch,
        std::uint64_t expectedEpoch, bool useDegrees,
        const ParameterValues &parameters) {
    Evaluator radius(expression.program, useDegrees, parameters);
    const double toRadians = useDegrees ? kPi / 180.0 : 1.0;
    return sampleCurve(curveRange(expression, resolution, useDegrees, parameters),
                       cancellationEpoch, expectedEpoch, [&](double theta) {
                const double r = radius.evaluate(0.0, 0.0, theta);
                radius.throwIfTooLong();
                return Point{r * std::cos(theta * toRadians), r * std::sin(theta * toRadians)};
            });
}

std::vector<float> sampleInequalityImplicit(
        const Program &program, const Viewport &viewport, int requestedResolution,
        const std::atomic<std::uint64_t> &cancellationEpoch,
        std::uint64_t expectedEpoch, bool useDegrees,
        const ParameterValues &parameters) {
    const int columns = std::max(24, std::min(requestedResolution / 3, 192));
    const int rows = static_cast<int>(std::lround(
            std::max(24.0, std::min(viewport.rowsFor(columns), 256.0))));
    const double xStep = viewport.xSpan / columns;
    const double yStep = viewport.ySpan / rows;
    Evaluator evaluator(program, useDegrees, parameters);
    std::vector<float> output;
    output.reserve(static_cast<std::size_t>(columns) *
                   static_cast<std::size_t>(rows) * 6u);
    for (int row = 0; row < rows; ++row) {
        throwIfCancelled(cancellationEpoch, expectedEpoch);
        evaluator.throwIfTooLong();
        const double y0 = viewport.yMin + row * yStep;
        const double y1 = row + 1 == rows ? viewport.yMax : y0 + yStep;
        for (int column = 0; column < columns; ++column) {
            const double x0 = viewport.xMin + column * xStep;
            const double x1 = column + 1 == columns ? viewport.xMax : x0 + xStep;
            const double value = evaluator.evaluate((x0 + x1) * 0.5, (y0 + y1) * 0.5);
            if (!std::isfinite(value) || value < 0.0) continue;
            if (!output.empty()) appendSeparator(output);
            appendPoint(output, x0, y0);
            appendPoint(output, x1, y0);
            appendPoint(output, x1, y1);
            appendPoint(output, x0, y1);
            appendPoint(output, x0, y0);
        }
    }
    evaluator.throwIfTooLong();
    return output;
}

std::vector<float> generatePoints(const CompiledExpression &expression,
                                  const Viewport &viewport, int resolution,
                                  const std::atomic<std::uint64_t> &cancellationEpoch,
                                  std::uint64_t expectedEpoch, bool useDegrees,
                                  const ParameterValues &parameters) {
    throwIfCancelled(cancellationEpoch, expectedEpoch);
    if (expression.kind == ExpressionKind::Explicit ||
        expression.kind == ExpressionKind::InequalityAbove ||
        expression.kind == ExpressionKind::InequalityBelow) {
        return sampleExplicit(expression.program, viewport, resolution,
                              cancellationEpoch, expectedEpoch, useDegrees, parameters);
    }
    if (expression.kind == ExpressionKind::Polar) {
        return samplePolar(expression, resolution, cancellationEpoch,
                           expectedEpoch, useDegrees, parameters);
    }
    if (expression.kind == ExpressionKind::Parametric) {
        return sampleParametric(expression, resolution,
                                cancellationEpoch, expectedEpoch, useDegrees, parameters);
    }
    if (expression.kind == ExpressionKind::InequalityImplicit) {
        return sampleInequalityImplicit(expression.program, viewport, resolution,
                                        cancellationEpoch, expectedEpoch, useDegrees, parameters);
    }
    if (expression.kind == ExpressionKind::Surface ||
        expression.kind == ExpressionKind::Definition) {
        return {};
    }
    return sampleImplicit(expression.program, viewport, resolution,
                          cancellationEpoch, expectedEpoch, useDegrees, parameters);
}

std::vector<float> generateSurface(const CompiledExpression &expression,
                                   const Viewport &viewport, int requestedResolution,
                                   bool useDegrees, const ParameterValues &parameters) {
    if (expression.kind != ExpressionKind::Surface) {
        throw ArgumentError("Only z=f(x,y) expressions can be rendered in 3D");
    }
    const int resolution = std::max(12, std::min(requestedResolution, 128));
    Evaluator evaluator(expression.program, useDegrees, parameters);
    std::vector<float> output;
    output.reserve(static_cast<std::size_t>(resolution) *
                   static_cast<std::size_t>(resolution) * 3u);
    for (int row = 0; row < resolution; ++row) {
        evaluator.throwIfTooLong();
        const double y = viewport.yMin + viewport.ySpan * row / (resolution - 1.0);
        for (int column = 0; column < resolution; ++column) {
            const double x = viewport.xMin + viewport.xSpan * column / (resolution - 1.0);
            double z = evaluator.evaluate(x, y);
            if (!std::isfinite(z)) z = kNaN;
            output.push_back(static_cast<float>(x));
            output.push_back(static_cast<float>(y));
            output.push_back(static_cast<float>(z));
        }
    }
    evaluator.throwIfTooLong();
    return output;
}

struct IntegralPanel {
    double begin;
    double end;
    double value;
    double error;

    bool operator<(const IntegralPanel &other) const noexcept { return error < other.error; }
};

// 15-point Gauss-Kronrod rule; the embedded 7-point Gauss rule supplies the error estimate.
IntegralPanel integratePanel(Evaluator &evaluator, double begin, double end) {
    static constexpr double kNodes[7] = {
            0.991455371120812639206854697526329, 0.949107912342758524526189684047851,
            0.864864423359769072789712788640926, 0.741531185599394439863864773280788,
            0.586087235467691130294169183825767, 0.405845151377397166906606412076961,
            0.207784955007898467600689403773245};
    static constexpr double kKronrod[8] = {
            0.022935322010529224963732008058970, 0.063092092629978553290700663189204,
            0.104790010322250183839876322541518, 0.140653259715525918745189590510238,
            0.169004726639267902826583426598550, 0.190350578064785409913256402421014,
            0.204432940075298892414161999234649, 0.209482141084727828012999174891714};
    static constexpr double kGauss[4] = {
            0.129484966168869693270611432679082, 0.279705391489276667901467771423780,
            0.381830050505118944950369775488975, 0.417959183673469387755102040816327};
    const double center = begin + (end - begin) * 0.5;
    const double half = (end - begin) * 0.5;
    const double middle = evaluator.evaluate(center, 0.0);
    double kronrod = middle * kKronrod[7];
    double gauss = middle * kGauss[3];
    for (std::size_t i = 0; i < 7; ++i) {
        const double sum = evaluator.evaluate(center - half * kNodes[i], 0.0) +
                           evaluator.evaluate(center + half * kNodes[i], 0.0);
        kronrod += sum * kKronrod[i];
        if (i % 2 == 1) gauss += sum * kGauss[i / 2];
    }
    return {begin, end, kronrod * half, std::abs(kronrod - gauss) * half};
}

/**
 * Adaptive integral over [a, b], or NaN if the function is undefined there or the integral does
 * not converge. The interval starts out divided into many panels sampled at irregular points:
 * looking at a few evenly spaced ones misses narrow peaks and takes a wave whose zeros they hit,
 * such as sin(pi*x)^2 over [0, 8], for zero.
 */
double numericalIntegral(Evaluator &evaluator, double a, double b) {
    if (!std::isfinite(a) || !std::isfinite(b)) throw ArgumentError("Finite bounds required");
    if (a == b) return 0.0;
    if (a > b) return -numericalIntegral(evaluator, b, a);
    constexpr std::size_t kMaxPanels = 20'000;
    const int initial = static_cast<int>(std::max(64.0, std::min(2'048.0, std::ceil(b - a) * 8.0)));
    std::vector<IntegralPanel> panels;  // A heap with the least accurate panel in front.
    double total = 0.0;
    double error = 0.0;
    const auto add = [&](double begin, double end) {
        const IntegralPanel panel = integratePanel(evaluator, begin, end);
        total += panel.value;
        error += panel.error;
        panels.push_back(panel);
        std::push_heap(panels.begin(), panels.end());
        return std::isfinite(panel.value) && std::isfinite(panel.error);
    };
    const double width = (b - a) / initial;
    for (int i = 0; i < initial; ++i) {
        if (!add(a + width * i, i + 1 == initial ? b : a + width * (i + 1))) return kNaN;
    }
    const auto tolerance = [&](double relative) {
        return relative * std::max(1.0, std::abs(total));
    };
    while (error > tolerance(1.0e-10) && panels.size() < kMaxPanels) {
        const IntegralPanel worst = panels.front();
        const double middle = worst.begin + (worst.end - worst.begin) * 0.5;
        if (!(worst.begin < middle && middle < worst.end)) break;
        std::pop_heap(panels.begin(), panels.end());
        panels.pop_back();
        total -= worst.value;
        error -= worst.error;
        if (!add(worst.begin, middle) || !add(middle, worst.end)) return kNaN;
    }
    total = 0.0;
    error = 0.0;
    for (const IntegralPanel &panel : panels) {
        total += panel.value;
        error += panel.error;
    }
    // Do not present an unconverged or singular integral as a number.
    return error <= tolerance(1.0e-7) ? total : kNaN;
}

double calculate(const Program &program, const ParameterValues &parameters, bool useDegrees) {
    Evaluator evaluator(program, useDegrees, parameters, true, kCalculatorWork);
    const double value = evaluator.evaluate(0.0, 0.0);
    evaluator.throwIfTooLong();
    return value;
}

/** The exact value of a number in the notation of the app, or nothing. */
std::string calculateExactly(const Program &program, const ParameterValues &parameters,
                             bool useDegrees) {
    try {
        const Exact exact = ExactEvaluator(useDegrees, parameters).evaluate(program);
        // Two independent computations have to agree before anyone sees the result.
        const double decimal = calculate(program, parameters, useDegrees);
        if (std::abs(exact.value() - decimal) <= 1.0e-9 * std::max(1.0, std::abs(decimal))) {
            return exact.toString();
        }
    } catch (const NotExact &) {
        // Most numbers have no such form.
    }
    return {};
}

struct HandleState {
    explicit HandleState(std::shared_ptr<const CompiledExpression> expression)
            : compiled(std::move(expression)) {}

    std::shared_ptr<const CompiledExpression> compiled;
    std::atomic<std::uint64_t> cancellationEpoch{0};
    std::mutex errorMutex;
    std::string lastError;
};

std::mutex gRegistryMutex;
std::unordered_map<jlong, std::shared_ptr<HandleState>> gHandles;
std::unordered_map<std::string, std::weak_ptr<const CompiledExpression>> gCompileCache;
std::atomic<std::uint64_t> gNextHandle{1};
thread_local std::string gThreadLastError;

void setLastError(const std::shared_ptr<HandleState> &state, const std::string &message) {
    gThreadLastError = message;
    if (state != nullptr) {
        std::lock_guard<std::mutex> lock(state->errorMutex);
        state->lastError = message;
    }
}

std::shared_ptr<HandleState> findHandle(jlong handle) {
    std::lock_guard<std::mutex> lock(gRegistryMutex);
    const auto found = gHandles.find(handle);
    return found == gHandles.end() ? nullptr : found->second;
}

// The character itself for an error message, or its code point if it cannot stand alone.
std::string describeCharacter(jchar character) {
    std::string output;
    if (character < 0x20 || (character >= 0xd800 && character <= 0xdfff)) {
        std::ostringstream code;
        code << "U+" << std::uppercase << std::hex << std::setfill('0')
             << std::setw(4) << static_cast<unsigned int>(character);
        output = code.str();
    } else if (character < 0x80) {
        output.push_back(static_cast<char>(character));
    } else if (character < 0x800) {
        output.push_back(static_cast<char>(0xc0 | (character >> 6)));
        output.push_back(static_cast<char>(0x80 | (character & 0x3f)));
    } else {
        output.push_back(static_cast<char>(0xe0 | (character >> 12)));
        output.push_back(static_cast<char>(0x80 | ((character >> 6) & 0x3f)));
        output.push_back(static_cast<char>(0x80 | (character & 0x3f)));
    }
    return output;
}

// Brings an expression typed with ×, π, ² or ≤ to the plain notation of the lexer. Returns false
// if the VM has raised an exception of its own.
bool normalizeJavaExpression(JNIEnv *environment, jstring expression,
                             std::string &normalized) {
    if (expression == nullptr) throw ArgumentError("Expression must not be null");
    const jsize length = environment->GetStringLength(expression);
    if (length > static_cast<jsize>(kMaxExpressionChars)) {
        throw EngineError(ErrorCode::TooLong, "Expression exceeds the 8192 character limit");
    }
    const jchar *characters = environment->GetStringChars(expression, nullptr);
    if (characters == nullptr) {
        // The VM has already raised OutOfMemoryError.
        return false;
    }

    try {
        normalized.clear();
        normalized.reserve(static_cast<std::size_t>(length) + 8);
        for (jsize index = 0; index < length; ++index) {
            const jchar character = characters[index];
            if (character <= 0x7f &&
                (character >= 0x20 || character == '\t' ||
                 character == '\n' || character == '\r')) {
                normalized.push_back(static_cast<char>(character));
                continue;
            }
            switch (character) {
                case 0x00a0:  // Non-breaking space.
                case 0x2007:
                case 0x202f:
                case 0x2061:  // Function application marker.
                    normalized.push_back(' ');
                    break;
                case 0x00b7:  // Middle dot.
                case 0x00d7:  // Multiplication sign.
                case 0x22c5:  // Dot operator.
                    normalized.push_back('*');
                    break;
                case 0x00f7:
                    normalized.push_back('/');
                    break;
                case 0x2012:
                case 0x2013:
                case 0x2014:
                case 0x2212:
                    normalized.push_back('-');
                    break;
                case 0x03c0:
                case 0x03a0:
                    normalized.append("pi");
                    break;
                case 0x03c4:
                case 0x03a4:
                    normalized.append("tau");
                    break;
                case 0x03b8:
                case 0x0398:
                    normalized.append("theta");
                    break;
                case 0x03c6:
                case 0x03a6:
                case 0x03d5:
                    normalized.append("phi");
                    break;
                case 0x221a:
                    normalized.append("sqrt ");
                    break;
                case 0x2211:
                case 0x03a3:
                    normalized.append("sum");
                    break;
                case 0x220f:
                    normalized.append("prod");
                    break;
                case 0x2019:  // The apostrophes keyboards and typographers use for f'(x).
                case 0x02bc:
                case 0x2032:
                    normalized.push_back('\'');
                    break;
                case 0x201d:
                case 0x2033:
                    normalized.push_back('"');
                    break;
                case 0x2264:
                    normalized.append("<=");
                    break;
                case 0x2265:
                    normalized.append(">=");
                    break;
                case 0x00b2:
                    normalized.append("^2");
                    break;
                case 0x00b3:
                    normalized.append("^3");
                    break;
                default:
                    throw ParseError(static_cast<std::size_t>(index),
                                     ErrorCode::UnexpectedCharacter,
                                     "Unsupported expression character",
                                     describeCharacter(character));
            }
        }
    } catch (...) {
        environment->ReleaseStringChars(expression, characters);
        throw;
    }
    environment->ReleaseStringChars(expression, characters);

    if (normalized.size() > kMaxExpressionChars) {
        throw EngineError(ErrorCode::TooLong,
                          "Normalized expression exceeds the 8192 character limit");
    }
    return true;
}

// The rows a compiled expression may refer to. One with an error must not fail the others, so
// what cannot be read becomes a character no expression may contain.
std::vector<std::string> readRows(JNIEnv *environment, jobjectArray javaRows) {
    std::vector<std::string> rows;
    const jsize count = javaRows == nullptr ? 0 : environment->GetArrayLength(javaRows);
    for (jsize index = 0; index < count; ++index) {
        auto row = static_cast<jstring>(environment->GetObjectArrayElement(javaRows, index));
        if (row == nullptr) continue;
        std::string normalized;
        try {
            if (!normalizeJavaExpression(environment, row, normalized)) return rows;
        } catch (const EngineError &) {
            normalized.push_back('#');
        }
        environment->DeleteLocalRef(row);
        rows.push_back(std::move(normalized));
    }
    return rows;
}

std::shared_ptr<const CompiledExpression> findOrCompile(const std::string &expression,
                                                        const std::vector<std::string> &rows) {
    // No normalized text contains the separator.
    std::string source = expression;
    for (const std::string &row : rows) source += '\x01' + row;
    {
        std::lock_guard<std::mutex> lock(gRegistryMutex);
        const auto found = gCompileCache.find(source);
        if (found != gCompileCache.end()) {
            if (std::shared_ptr<const CompiledExpression> cached = found->second.lock()) {
                return cached;
            }
        }
    }

    std::shared_ptr<const CompiledExpression> compiled = compileExpression(expression, rows);
    std::lock_guard<std::mutex> lock(gRegistryMutex);
    const auto found = gCompileCache.find(source);
    if (found != gCompileCache.end()) {
        if (std::shared_ptr<const CompiledExpression> cached = found->second.lock()) {
            return cached;  // Another thread won the compile race.
        }
    }
    gCompileCache[source] = compiled;
    if (gCompileCache.size() > 512) {
        for (auto iterator = gCompileCache.begin(); iterator != gCompileCache.end();) {
            if (iterator->second.expired()) {
                iterator = gCompileCache.erase(iterator);
            } else {
                ++iterator;
            }
        }
    }
    return compiled;
}

jlong registerExpression(std::shared_ptr<const CompiledExpression> expression) {
    auto state = std::make_shared<HandleState>(std::move(expression));
    for (;;) {
        const std::uint64_t candidate = gNextHandle.fetch_add(1, std::memory_order_relaxed);
        if (candidate == 0 ||
            candidate > static_cast<std::uint64_t>(std::numeric_limits<jlong>::max())) {
            throw StateError("Native expression handle space is exhausted");
        }
        const jlong handle = static_cast<jlong>(candidate);
        std::lock_guard<std::mutex> lock(gRegistryMutex);
        if (gHandles.emplace(handle, state).second) {
            return handle;
        }
    }
}

void throwJava(JNIEnv *environment, const char *className, const std::string &message) {
    if (environment->ExceptionCheck()) return;
    jclass exceptionClass = environment->FindClass(className);
    if (exceptionClass == nullptr) return;
    environment->ThrowNew(exceptionClass, message.c_str());
    environment->DeleteLocalRef(exceptionClass);
}

jstring makeJavaString(JNIEnv *environment, const std::string &value) {
    return environment->NewStringUTF(value.c_str());
}

// Raises com.ccs.omnimath.ExpressionException, whose code the UI translates for the user.
void throwExpressionException(JNIEnv *environment, const EngineError &error,
                              const std::string &message) {
    if (environment->ExceptionCheck()) return;
    jclass exceptionClass = environment->FindClass("com/ccs/omnimath/ExpressionException");
    if (exceptionClass == nullptr) return;
    const jmethodID constructor = environment->GetMethodID(
            exceptionClass, "<init>", "(IILjava/lang/String;Ljava/lang/String;)V");
    if (constructor == nullptr) return;
    const jint position = error.position() == EngineError::kNoPosition
                          ? -1 : static_cast<jint>(error.position());
    jstring detail = makeJavaString(environment, error.detail());
    jstring text = detail == nullptr ? nullptr : makeJavaString(environment, message);
    if (text == nullptr) return;
    jobject exception = environment->NewObject(exceptionClass, constructor,
                                               static_cast<jint>(error.code()), position,
                                               detail, text);
    if (exception != nullptr) environment->Throw(static_cast<jthrowable>(exception));
}

/** Call from a catch block: hands the exception being handled over to Java. */
void rethrowToJava(JNIEnv *environment, const std::shared_ptr<HandleState> &state) {
    try {
        throw;
    } catch (const EngineError &error) {
        std::ostringstream message;
        if (error.position() != EngineError::kNoPosition) {
            message << "Parse error at character " << (error.position() + 1) << ": ";
        }
        message << error.what();
        setLastError(state, message.str());
        throwExpressionException(environment, error, message.str());
    } catch (const std::bad_alloc &) {
        const std::string message = "Not enough memory for the native graph engine";
        setLastError(state, message);
        throwJava(environment, "java/lang/OutOfMemoryError", message);
    } catch (const std::exception &error) {
        setLastError(state, error.what());
        throwJava(environment, "java/lang/IllegalStateException", error.what());
    } catch (...) {
        const std::string message = "Unknown native error";
        setLastError(state, message);
        throwJava(environment, "java/lang/RuntimeException", message);
    }
}

ParameterValues readParameters(JNIEnv *environment, jdoubleArray javaValues) {
    ParameterValues values{};
    values.fill(1.0);
    if (javaValues == nullptr) return values;
    const jsize count = std::min<jsize>(26, environment->GetArrayLength(javaValues));
    if (count > 0) {
        environment->GetDoubleArrayRegion(javaValues, 0, count, values.data());
        if (environment->ExceptionCheck()) {
            throw StateError("Unable to read graph parameter values");
        }
    }
    return values;
}

jfloatArray makeFloatArray(JNIEnv *environment, const std::vector<float> &values) {
    if (values.size() > static_cast<std::size_t>(std::numeric_limits<jsize>::max())) {
        throw ComplexityError("Generated coordinate array is too large for Java");
    }
    jfloatArray result = environment->NewFloatArray(static_cast<jsize>(values.size()));
    if (result == nullptr) return nullptr;
    if (!values.empty()) {
        environment->SetFloatArrayRegion(result, 0, static_cast<jsize>(values.size()),
                                         values.data());
        if (environment->ExceptionCheck()) return nullptr;
    }
    return result;
}

}  // namespace
}  // namespace omnimath

using namespace omnimath;  // NOLINT(google-build-using-namespace)

extern "C" JNIEXPORT jlong JNICALL
Java_com_ccs_omnimath_MathEngine_nativeCreateExpression(
        JNIEnv *environment, jclass /* clazz */, jstring expression, jobjectArray javaRows) {
    try {
        std::string normalized;
        if (!normalizeJavaExpression(environment, expression, normalized)) return 0;
        const std::vector<std::string> rows = readRows(environment, javaRows);
        if (environment->ExceptionCheck()) return 0;
        std::shared_ptr<const CompiledExpression> compiled = findOrCompile(normalized, rows);
        const jlong handle = registerExpression(std::move(compiled));
        setLastError(nullptr, "");
        return handle;
    } catch (...) {
        rethrowToJava(environment, nullptr);
    }
    return 0;
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_ccs_omnimath_MathEngine_nativeGeneratePoints(
        JNIEnv *environment, jclass /* clazz */, jlong handle,
        jlong expectedCancellationEpoch,
        jdouble xMin, jdouble xMax, jdouble yMin, jdouble yMax, jint resolution,
        jdouble aspect, jdoubleArray javaParameters, jboolean useDegrees) {
    const std::shared_ptr<HandleState> state = findHandle(handle);
    if (state == nullptr) {
        const std::string message = "Expression handle is invalid or has been destroyed";
        setLastError(nullptr, message);
        throwJava(environment, "java/lang/IllegalStateException", message);
        return nullptr;
    }

    try {
        Viewport viewport = validateViewport(xMin, xMax, yMin, yMax, resolution);
        viewport.aspect = aspect;
        const ParameterValues parameters = readParameters(environment, javaParameters);
        const auto expectedEpoch = static_cast<std::uint64_t>(expectedCancellationEpoch);
        std::vector<float> points = generatePoints(
                *state->compiled,
                viewport,
                resolution,
                state->cancellationEpoch,
                expectedEpoch,
                useDegrees != JNI_FALSE,
                parameters);
        jfloatArray result = makeFloatArray(environment, points);
        if (result == nullptr) return nullptr;
        setLastError(state, "");
        return result;
    } catch (...) {
        rethrowToJava(environment, state);
    }
    return nullptr;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_ccs_omnimath_MathEngine_nativeGetExpressionKind(
        JNIEnv *environment, jclass /* clazz */, jlong handle) {
    const std::shared_ptr<HandleState> state = findHandle(handle);
    if (state == nullptr) {
        throwJava(environment, "java/lang/IllegalStateException", "Expression handle is invalid");
        return -1;
    }
    return static_cast<jint>(state->compiled->kind);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_ccs_omnimath_MathEngine_nativeGetVariableMask(
        JNIEnv *environment, jclass /* clazz */, jlong handle) {
    const std::shared_ptr<HandleState> state = findHandle(handle);
    if (state == nullptr) {
        throwJava(environment, "java/lang/IllegalStateException", "Expression handle is invalid");
        return 0;
    }
    return static_cast<jint>(state->compiled->variableMask);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_ccs_omnimath_MathEngine_nativeGetCoordinateMask(
        JNIEnv *environment, jclass /* clazz */, jlong handle) {
    const std::shared_ptr<HandleState> state = findHandle(handle);
    if (state == nullptr) {
        throwJava(environment, "java/lang/IllegalStateException", "Expression handle is invalid");
        return 0;
    }
    return static_cast<jint>(coordinateMask(state->compiled->program) |
                             coordinateMask(state->compiled->secondProgram));
}

extern "C" JNIEXPORT jdouble JNICALL
Java_com_ccs_omnimath_MathEngine_nativeEvaluate(
        JNIEnv *environment, jclass /* clazz */, jlong handle,
        jdouble x, jdouble y, jdouble t, jdoubleArray javaParameters,
        jboolean useDegrees, jint component) {
    const std::shared_ptr<HandleState> state = findHandle(handle);
    if (state == nullptr) {
        throwJava(environment, "java/lang/IllegalStateException", "Expression handle is invalid");
        return kNaN;
    }
    try {
        const ParameterValues parameters = readParameters(environment, javaParameters);
        const Program &program = component == 1 &&
                                 state->compiled->kind == ExpressionKind::Parametric
                                 ? state->compiled->secondProgram
                                 : state->compiled->program;
        Evaluator evaluator(program, useDegrees != JNI_FALSE, parameters);
        const double value = evaluator.evaluate(x, y, t);
        evaluator.throwIfTooLong();
        return value;
    } catch (...) {
        rethrowToJava(environment, state);
        return kNaN;
    }
}

extern "C" JNIEXPORT jdouble JNICALL
Java_com_ccs_omnimath_MathEngine_nativeCalculate(
        JNIEnv *environment, jclass /* clazz */, jlong handle, jdoubleArray javaParameters,
        jboolean useDegrees) {
    const std::shared_ptr<HandleState> state = findHandle(handle);
    if (state == nullptr) {
        throwJava(environment, "java/lang/IllegalStateException", "Expression handle is invalid");
        return kNaN;
    }
    try {
        return calculate(state->compiled->program, readParameters(environment, javaParameters),
                         useDegrees != JNI_FALSE);
    } catch (...) {
        rethrowToJava(environment, state);
        return kNaN;
    }
}

// The exact value of a number, such as "sqrt(2)/2", or null if it has no form the engine knows.
extern "C" JNIEXPORT jstring JNICALL
Java_com_ccs_omnimath_MathEngine_nativeCalculateExactly(
        JNIEnv *environment, jclass /* clazz */, jlong handle, jdoubleArray javaParameters,
        jboolean useDegrees) {
    const std::shared_ptr<HandleState> state = findHandle(handle);
    if (state == nullptr) {
        throwJava(environment, "java/lang/IllegalStateException", "Expression handle is invalid");
        return nullptr;
    }
    try {
        const std::string exact = calculateExactly(
                state->compiled->program, readParameters(environment, javaParameters),
                useDegrees != JNI_FALSE);
        return exact.empty() ? nullptr : makeJavaString(environment, exact);
    } catch (...) {
        rethrowToJava(environment, state);
        return nullptr;
    }
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_ccs_omnimath_MathEngine_nativeGenerateSurface(
        JNIEnv *environment, jclass /* clazz */, jlong handle,
        jdouble xMin, jdouble xMax, jdouble yMin, jdouble yMax, jint resolution,
        jdoubleArray javaParameters, jboolean useDegrees) {
    const std::shared_ptr<HandleState> state = findHandle(handle);
    if (state == nullptr) {
        throwJava(environment, "java/lang/IllegalStateException", "Expression handle is invalid");
        return nullptr;
    }
    try {
        const Viewport viewport = validateViewport(xMin, xMax, yMin, yMax, resolution);
        const ParameterValues parameters = readParameters(environment, javaParameters);
        return makeFloatArray(environment, generateSurface(
                *state->compiled, viewport, resolution, useDegrees != JNI_FALSE, parameters));
    } catch (...) {
        rethrowToJava(environment, state);
        return nullptr;
    }
}

extern "C" JNIEXPORT jdouble JNICALL
Java_com_ccs_omnimath_MathEngine_nativeCalculus(
        JNIEnv *environment, jclass, jlong handle, jint operation, jdouble a, jdouble b,
        jdoubleArray javaParameters, jboolean useDegrees) {
    const auto state = findHandle(handle);
    if (!state) {
        throwJava(environment, "java/lang/IllegalStateException", "Expression handle is invalid");
        return kNaN;
    }
    try {
        if (state->compiled->kind != ExpressionKind::Explicit) {
            throw ArgumentError("Calculus requires an explicit y=f(x) function");
        }
        const auto parameters = readParameters(environment, javaParameters);
        Evaluator evaluator(state->compiled->program, useDegrees != JNI_FALSE, parameters);
        const double value = operation == 0 ? evaluator.slope(a)
                                            : numericalIntegral(evaluator, a, b);
        evaluator.throwIfTooLong();
        return value;
    } catch (...) {
        rethrowToJava(environment, state);
        return kNaN;
    }
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_ccs_omnimath_MathEngine_nativeCancelExpression(
        JNIEnv * /* environment */, jclass /* clazz */, jlong handle) {
    const std::shared_ptr<HandleState> state = findHandle(handle);
    if (state == nullptr) return -1;
    const std::uint64_t next = state->cancellationEpoch.fetch_add(
            1, std::memory_order_acq_rel) + 1;
    if (next > static_cast<std::uint64_t>(std::numeric_limits<jlong>::max())) {
        // This requires billions of cancellations per second for centuries; fail closed if the
        // signed Java token space is nevertheless exhausted.
        state->cancellationEpoch.store(
                static_cast<std::uint64_t>(std::numeric_limits<jlong>::max()),
                std::memory_order_release);
        return std::numeric_limits<jlong>::max();
    }
    return static_cast<jlong>(next);
}

extern "C" JNIEXPORT void JNICALL
Java_com_ccs_omnimath_MathEngine_nativeDestroyExpression(
        JNIEnv * /* environment */, jclass /* clazz */, jlong handle) {
    if (handle == 0) return;
    // Erasing the registry reference is idempotent. Any generation already in
    // flight holds a shared_ptr and safely finishes before the state is freed.
    std::lock_guard<std::mutex> lock(gRegistryMutex);
    gHandles.erase(handle);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_ccs_omnimath_MathEngine_nativeGetLastError(
        JNIEnv *environment, jclass /* clazz */, jlong handle) {
    try {
        if (handle == 0) {
            return makeJavaString(environment, gThreadLastError);
        }
        const std::shared_ptr<HandleState> state = findHandle(handle);
        if (state == nullptr) {
            return makeJavaString(environment,
                                  "Expression handle is invalid or has been destroyed");
        }
        std::lock_guard<std::mutex> lock(state->errorMutex);
        return makeJavaString(environment, state->lastError);
    } catch (const std::bad_alloc &) {
        throwJava(environment, "java/lang/OutOfMemoryError",
                  "Not enough memory to return the native error message");
    } catch (...) {
        throwJava(environment, "java/lang/RuntimeException",
                  "Unknown native error while retrieving the error message");
    }
    return nullptr;
}
