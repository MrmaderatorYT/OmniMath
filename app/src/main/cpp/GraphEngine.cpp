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
#include <iomanip>
#include <limits>
#include <memory>
#include <mutex>
#include <sstream>
#include <stdexcept>
#include <string>
#include <unordered_map>
#include <utility>
#include <vector>

namespace omnimath {
namespace {

constexpr std::size_t kMaxExpressionChars = 8'192;
constexpr std::size_t kMaxInstructions = 4'096;
constexpr int kMaxParseDepth = 128;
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

class ParseError final : public std::runtime_error {
public:
    ParseError(std::size_t position, std::string message)
            : std::runtime_error(std::move(message)), position_(position) {}

    [[nodiscard]] std::size_t position() const noexcept { return position_; }

private:
    std::size_t position_;
};

class ArgumentError final : public std::runtime_error {
public:
    using std::runtime_error::runtime_error;
};

class StateError final : public std::runtime_error {
public:
    using std::runtime_error::runtime_error;
};

class ComplexityError final : public std::runtime_error {
public:
    using std::runtime_error::runtime_error;
};

class CancellationError final : public std::runtime_error {
public:
    using std::runtime_error::runtime_error;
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
};

struct Token {
    TokenType type = TokenType::End;
    double number = 0.0;
    std::string text;
    std::size_t begin = 0;
    std::size_t end = 0;
};

class Lexer final {
public:
    explicit Lexer(const std::string &source) : source_(source) {}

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
            default: break;
        }

        if (std::isdigit(static_cast<unsigned char>(current)) != 0 || current == '.') {
            char *numberEnd = nullptr;
            const char *start = source_.c_str() + position_;
            const double value = std::strtod(start, &numberEnd);
            if (numberEnd == start) {
                throw ParseError(position_, "Expected a number");
            }
            const std::size_t end = static_cast<std::size_t>(numberEnd - source_.c_str());
            if (!std::isfinite(value)) {
                throw ParseError(position_, "Numeric literal is outside the supported range");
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
            token.end = position_;
            return token;
        }

        std::string message = "Unexpected character '";
        message.push_back(current);
        message.push_back('\'');
        throw ParseError(position_, std::move(message));
    }

private:
    Token singleCharacter(TokenType type) {
        Token token;
        token.type = type;
        token.begin = position_;
        token.end = ++position_;
        return token;
    }

    const std::string &source_;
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
};

struct Instruction {
    OpCode opcode = OpCode::Constant;
    double immediate = 0.0;
    FunctionId function = FunctionId::Sin;
    std::uint8_t arity = 0;
    std::uint8_t parameterIndex = 0;
};

struct Program {
    // Each guard evaluates to a positive number inside the permitted domain.
    std::vector<std::shared_ptr<const Program>> guards;
    std::vector<bool> inclusiveGuards;
    std::vector<Instruction> instructions;
    std::size_t maxStack = 0;
    bool usesX = false;
    bool usesY = false;
    bool usesT = false;
    std::uint32_t variableMask = 0;

    void finalize() {
        std::ptrdiff_t stackDepth = 0;
        std::ptrdiff_t maximum = 0;
        for (const Instruction &instruction : instructions) {
            switch (instruction.opcode) {
                case OpCode::Constant:
                case OpCode::X:
                case OpCode::Y:
                case OpCode::T:
                case OpCode::Parameter:
                    ++stackDepth;
                    break;
                case OpCode::Add:
                case OpCode::Subtract:
                case OpCode::Multiply:
                case OpCode::Divide:
                case OpCode::Modulo:
                case OpCode::Power:
                    --stackDepth;
                    break;
                case OpCode::Negate:
                case OpCode::Factorial:
                    break;
                case OpCode::Call:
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
        maxStack = static_cast<std::size_t>(maximum);
    }
};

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
};

const FunctionSpec *findFunction(const std::string &name, std::size_t arity) {
    for (const FunctionSpec &function : kFunctions) {
        if (name == function.name && arity == function.arity) {
            return &function;
        }
    }
    return nullptr;
}

bool hasUnaryFunction(const std::string &name) {
    return findFunction(name, 1) != nullptr;
}

class Parser final {
public:
    Parser(const std::string &source, std::size_t sourceOffset = 0)
            : lexer_(source), sourceOffset_(sourceOffset) {
        current_ = lexer_.next();
    }

    Program parse() {
        if (current_.type == TokenType::End) {
            fail(current_.begin, "Expression cannot be empty");
        }
        parseAdditive();
        if (current_.type != TokenType::End) {
            fail(current_.begin, "Unexpected token after the expression");
        }
        program_.finalize();
        return std::move(program_);
    }

private:
    class DepthGuard final {
    public:
        explicit DepthGuard(Parser &parser) : parser_(parser) {
            if (++parser_.depth_ > kMaxParseDepth) {
                parser_.fail(parser_.current_.begin, "Expression nesting is too deep");
            }
        }
        ~DepthGuard() { --parser_.depth_; }
    private:
        Parser &parser_;
    };

    [[noreturn]] void fail(std::size_t position, const std::string &message) const {
        throw ParseError(sourceOffset_ + position, message);
    }

    void advance() {
        previousType_ = current_.type;
        previousEnd_ = current_.end;
        current_ = lexer_.next();
    }

    void emit(OpCode opcode) {
        if (program_.instructions.size() >= kMaxInstructions) {
            fail(current_.begin, "Expression is too complex");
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
            current_.type == TokenType::LeftParen) {
            return true;
        }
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
            parseUnary();
            emit(OpCode::Power);
        }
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
            parseAdditive();
            if (current_.type != TokenType::RightParen) {
                fail(current_.begin, "Expected ')'");
            }
            advance();
            return;
        }

        if (current_.type != TokenType::Identifier) {
            fail(current_.begin, "Expected a number, variable, function, or '('");
        }

        const std::string name = current_.text;
        const std::size_t identifierPosition = current_.begin;
        advance();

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

        if (current_.type != TokenType::LeftParen) {
            const FunctionSpec *unary = findFunction(name, 1);
            if (unary != nullptr && hasUnaryFunction(name)) {
                // Calculator-style shorthand: "sin x" and Unicode "√x".
                parseUnary();
                emitCall(*unary);
                return;
            }
            fail(identifierPosition, "Unknown identifier '" + name + "'");
        }

        advance();
        std::size_t arity = 0;
        if (current_.type != TokenType::RightParen) {
            while (true) {
                parseAdditive();
                ++arity;
                if (current_.type != TokenType::Comma) {
                    break;
                }
                advance();
            }
        }
        if (current_.type != TokenType::RightParen) {
            fail(current_.begin, "Expected ')' after function arguments");
        }
        advance();

        const FunctionSpec *function = findFunction(name, arity);
        if (function == nullptr) {
            std::ostringstream message;
            message << "Unknown function or wrong argument count for '" << name << "'";
            fail(identifierPosition, message.str());
        }
        emitCall(*function);
    }

    Lexer lexer_;
    std::size_t sourceOffset_;
    Token current_;
    TokenType previousType_ = TokenType::End;
    std::size_t previousEnd_ = 0;
    int depth_ = 0;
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

double callFunction(FunctionId function, const double *arguments, bool useDegrees) noexcept {
    const double angleMult = useDegrees ? (kPi / 180.0) : 1.0;
    const double angleDiv = useDegrees ? (180.0 / kPi) : 1.0;
    switch (function) {
        case FunctionId::Sin: return std::sin(arguments[0] * angleMult);
        case FunctionId::Cos: return std::cos(arguments[0] * angleMult);
        case FunctionId::Tan: return std::tan(arguments[0] * angleMult);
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
        case FunctionId::Sec: return 1.0 / std::cos(arguments[0] * angleMult);
        case FunctionId::Csc: return 1.0 / std::sin(arguments[0] * angleMult);
        case FunctionId::Cot: return 1.0 / std::tan(arguments[0] * angleMult);
        case FunctionId::Deg: return arguments[0] * (180.0 / kPi);
        case FunctionId::Rad: return arguments[0] * (kPi / 180.0);
        case FunctionId::Gamma: return std::tgamma(arguments[0]);
        case FunctionId::Root: return nthRoot(arguments[0], arguments[1]);
    }
    return kNaN;
}

using ParameterValues = std::array<double, 26>;

class Evaluator final {
public:
    explicit Evaluator(const Program &program, bool useDegrees,
                       const ParameterValues &parameters)
            : program_(program), stack_(program.maxStack), useDegrees_(useDegrees),
              parameters_(parameters) {
        for (const auto &guard : program.guards) {
            guards_.push_back(std::make_unique<Evaluator>(*guard, useDegrees, parameters));
        }
    }

    double evaluate(double x, double y, double t = 0.0) noexcept {
        for (std::size_t i = 0; i < guards_.size(); ++i) {
            const double value = guards_[i]->evaluate(x, y, t);
            if (!std::isfinite(value) || (program_.inclusiveGuards[i] ? value < 0 : value <= 0)) {
                return kNaN;
            }
        }
        std::size_t stackPointer = 0;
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
                    stack_[stackPointer++] = parameters_[instruction.parameterIndex];
                    break;
                case OpCode::Add:
                    stack_[stackPointer - 2] += stack_[stackPointer - 1];
                    --stackPointer;
                    break;
                case OpCode::Subtract:
                    stack_[stackPointer - 2] -= stack_[stackPointer - 1];
                    --stackPointer;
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
                    stack_[stackPointer - 2] =
                            std::fmod(stack_[stackPointer - 2], stack_[stackPointer - 1]);
                    --stackPointer;
                    break;
                case OpCode::Power:
                    stack_[stackPointer - 2] =
                            std::pow(stack_[stackPointer - 2], stack_[stackPointer - 1]);
                    --stackPointer;
                    break;
                case OpCode::Negate:
                    stack_[stackPointer - 1] = -stack_[stackPointer - 1];
                    break;
                case OpCode::Factorial:
                    stack_[stackPointer - 1] = factorial(stack_[stackPointer - 1]);
                    break;
                case OpCode::Call: {
                    const std::size_t first = stackPointer - instruction.arity;
                    stack_[first] = callFunction(instruction.function, stack_.data() + first, useDegrees_);
                    stackPointer = first + 1;
                    break;
                }
            }
        }
        return stack_[0];
    }

private:
    const Program &program_;
    std::vector<double> stack_;
    bool useDegrees_;
    const ParameterValues &parameters_;
    std::vector<std::unique_ptr<Evaluator>> guards_;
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
};

struct CompiledExpression {
    ExpressionKind kind;
    Program program;
    Program secondProgram;
    std::uint32_t variableMask = 0;
};

// Bit 0 = x, bit 1 = y, bit 2 = t/theta. Domain guards count as well, so a caller can tell
// whether an expression is a plain number that needs no coordinate to evaluate.
std::uint32_t coordinateMask(const Program &program) {
    std::uint32_t mask = (program.usesX ? 1u : 0u) | (program.usesY ? 2u : 0u) |
                         (program.usesT ? 4u : 0u);
    for (const auto &guard : program.guards) {
        if (guard != nullptr) mask |= coordinateMask(*guard);
    }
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
        if (source[index] == '(') ++depth;
        else if (source[index] == ')') --depth;
        else if (source[index] == ',' && depth == 1) return index;
    }
    return std::string::npos;
}

CompiledExpression makeCompiled(ExpressionKind kind, Program program,
                                Program second = Program{}) {
    const std::uint32_t mask = program.variableMask | second.variableMask;
    return CompiledExpression{kind, std::move(program), std::move(second), mask};
}

std::shared_ptr<const CompiledExpression> compileExpression(const std::string &source) {
    const std::string cleanSource = trim(source);
    const std::size_t brace = cleanSource.find('{');
    if (brace != std::string::npos) {
        if (cleanSource.back() != '}' || cleanSource.find('{', brace + 1) != std::string::npos) {
            throw ParseError(brace, "Use one domain restriction, e.g. y=x^2 {-2<x<3}");
        }
        auto result = std::make_shared<CompiledExpression>(
                *compileExpression(trim(cleanSource.substr(0, brace))));
        const std::string domain = cleanSource.substr(brace + 1, cleanSource.size() - brace - 2);
        std::vector<std::string> terms;
        std::vector<char> operators;
        std::vector<bool> inclusive;
        std::size_t begin = 0;
        for (std::size_t i = 0; i < domain.size(); ++i) {
            if (domain[i] != '<' && domain[i] != '>') continue;
            terms.push_back(domain.substr(begin, i - begin));
            operators.push_back(domain[i]);
            const bool equal = i + 1 < domain.size() && domain[i + 1] == '=';
            inclusive.push_back(equal);
            if (equal) ++i;
            begin = i + 1;
        }
        terms.push_back(domain.substr(begin));
        if (operators.empty() || operators.size() > 2) {
            throw ParseError(brace, "Domain must use one or two comparisons");
        }
        for (std::size_t i = 0; i < operators.size(); ++i) {
            Program left = Parser(terms[i]).parse();
            Program right = Parser(terms[i + 1]).parse();
            Program guard = operators[i] == '>' ? std::move(left) : std::move(right);
            Program negative = operators[i] == '>' ? std::move(right) : std::move(left);
            guard.instructions.insert(guard.instructions.end(),
                    negative.instructions.begin(), negative.instructions.end());
            Instruction subtract;
            subtract.opcode = OpCode::Subtract;
            guard.instructions.push_back(subtract);
            guard.variableMask |= negative.variableMask;
            guard.finalize();
            auto sharedGuard = std::make_shared<Program>(std::move(guard));
            result->program.guards.push_back(sharedGuard);
            result->program.inclusiveGuards.push_back(inclusive[i]);
            result->secondProgram.guards.push_back(sharedGuard);
            result->secondProgram.inclusiveGuards.push_back(inclusive[i]);
            result->variableMask |= sharedGuard->variableMask;
        }
        return result;
    }
    if (cleanSource.size() >= 5 && cleanSource.front() == '(' && cleanSource.back() == ')') {
        const std::size_t comma = topLevelComma(cleanSource);
        if (comma != std::string::npos) {
            Program xProgram = Parser(cleanSource.substr(1, comma - 1), 1).parse();
            Program yProgram = Parser(cleanSource.substr(
                    comma + 1, cleanSource.size() - comma - 2), comma + 1).parse();
            return std::make_shared<CompiledExpression>(makeCompiled(
                    ExpressionKind::Parametric, std::move(xProgram), std::move(yProgram)));
        }
    }

    // Inequalities are compiled to the same bytecode as equations. Common y>f(x) forms keep
    // one-dimensional sampling; general relations use a filled marching grid.
    std::size_t relation = std::string::npos;
    bool greater = false;
    std::size_t relationLength = 1;
    for (std::size_t index = 0; index < cleanSource.size(); ++index) {
        if (cleanSource[index] == '<' || cleanSource[index] == '>') {
            relation = index;
            greater = cleanSource[index] == '>';
            if (index + 1 < cleanSource.size() && cleanSource[index + 1] == '=') {
                relationLength = 2;
            }
            break;
        }
    }
    if (relation != std::string::npos) {
        if (relation == 0 || relation + relationLength >= cleanSource.size()) {
            throw ParseError(relation, "Both sides of an inequality must contain an expression");
        }
        Program left = Parser(cleanSource.substr(0, relation)).parse();
        Program right = Parser(cleanSource.substr(relation + relationLength),
                               relation + relationLength).parse();
        const auto isOnlyY = [](const Program &program) {
            return program.instructions.size() == 1 &&
                   program.instructions.front().opcode == OpCode::Y;
        };
        if (isOnlyY(left) && !right.usesY) {
            return std::make_shared<CompiledExpression>(makeCompiled(
                    greater ? ExpressionKind::InequalityAbove
                            : ExpressionKind::InequalityBelow,
                    std::move(right)));
        }
        if (isOnlyY(right) && !left.usesY) {
            return std::make_shared<CompiledExpression>(makeCompiled(
                    greater ? ExpressionKind::InequalityBelow
                            : ExpressionKind::InequalityAbove,
                    std::move(left)));
        }
        // Normalize the relation so values >= 0 are always inside the shaded region.
        Program positive = greater ? std::move(left) : std::move(right);
        Program negative = greater ? std::move(right) : std::move(left);
        positive.instructions.insert(positive.instructions.end(),
                                     negative.instructions.begin(), negative.instructions.end());
        Instruction subtract;
        subtract.opcode = OpCode::Subtract;
        positive.instructions.push_back(subtract);
        positive.usesX = positive.usesX || negative.usesX;
        positive.usesY = positive.usesY || negative.usesY;
        positive.usesT = positive.usesT || negative.usesT;
        positive.variableMask |= negative.variableMask;
        positive.finalize();
        return std::make_shared<CompiledExpression>(makeCompiled(
                ExpressionKind::InequalityImplicit, std::move(positive)));
    }

    const std::size_t equals = cleanSource.find('=');
    if (equals != std::string::npos && cleanSource.find('=', equals + 1) != std::string::npos) {
        throw ParseError(cleanSource.find('=', equals + 1),
                         "Only one equality is supported per expression");
    }

    if (equals == std::string::npos) {
        Program program = Parser(cleanSource).parse();
        if (program.usesY) {
            throw ParseError(0, "Variable y requires an equation such as y=f(x)");
        }
        return std::make_shared<CompiledExpression>(makeCompiled(
                ExpressionKind::Explicit, std::move(program)));
    }

    if (equals == 0 || equals + 1 == cleanSource.size()) {
        throw ParseError(equals, "Both sides of an equality must contain an expression");
    }

    const std::string leftText = trim(cleanSource.substr(0, equals));
    const std::string rightText = trim(cleanSource.substr(equals + 1));
    if (leftText == "r" || leftText == "R") {
        Program radial = Parser(rightText, equals + 1).parse();
        return std::make_shared<CompiledExpression>(makeCompiled(
                ExpressionKind::Polar, std::move(radial)));
    }
    if (leftText == "z" || leftText == "Z") {
        Program surface = Parser(rightText, equals + 1).parse();
        return std::make_shared<CompiledExpression>(makeCompiled(
                ExpressionKind::Surface, std::move(surface)));
    }

    Program left = Parser(leftText).parse();
    Program right = Parser(rightText, equals + 1).parse();

    const auto isOnlyY = [](const Program &program) {
        return program.instructions.size() == 1 &&
               program.instructions.front().opcode == OpCode::Y;
    };
    // Keep the overwhelmingly common y=f(x) form on the one-dimensional fast
    // path. All other equalities are true two-dimensional implicit contours.
    if (isOnlyY(left) && !right.usesY) {
        return std::make_shared<CompiledExpression>(makeCompiled(
                ExpressionKind::Explicit, std::move(right)));
    }
    if (isOnlyY(right) && !left.usesY) {
        return std::make_shared<CompiledExpression>(makeCompiled(
                ExpressionKind::Explicit, std::move(left)));
    }

    if (left.instructions.size() + right.instructions.size() + 1 > kMaxInstructions) {
        throw ParseError(equals, "Equation is too complex");
    }
    left.instructions.insert(left.instructions.end(),
                             right.instructions.begin(), right.instructions.end());
    Instruction subtract;
    subtract.opcode = OpCode::Subtract;
    left.instructions.push_back(subtract);
    left.usesX = left.usesX || right.usesX;
    left.usesY = left.usesY || right.usesY;
    left.usesT = left.usesT || right.usesT;
    left.variableMask |= right.variableMask;
    left.finalize();
    return std::make_shared<CompiledExpression>(makeCompiled(
            ExpressionKind::Implicit, std::move(left)));
}

struct Viewport {
    double xMin;
    double xMax;
    double yMin;
    double yMax;
    double xSpan;
    double ySpan;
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
    return {xMin, xMax, yMin, yMax, xSpan, ySpan};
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

    bool hasPrevious = false;
    bool separatorPending = false;
    double previousX = 0.0;
    double previousY = 0.0;

    for (int index = 0; index < resolution; ++index) {
        if ((index & 63) == 0) {
            throwIfCancelled(cancellationEpoch, expectedEpoch);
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
    return output;
}

struct Point {
    double x;
    double y;
};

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
    // preserving approximately square graph-space cells. GraphView maintains
    // viewport spans in the screen's aspect ratio, so this also tracks pixels.
    const int columns = std::min(requestedResolution, kMaxImplicitColumns);
    const double idealRows = static_cast<double>(columns) *
                             (viewport.ySpan / viewport.xSpan);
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
    return output;
}

std::vector<float> sampleParametric(
        const Program &xProgram, const Program &yProgram, int resolution,
        const std::atomic<std::uint64_t> &cancellationEpoch,
        std::uint64_t expectedEpoch, bool useDegrees,
        const ParameterValues &parameters) {
    Evaluator xEvaluator(xProgram, useDegrees, parameters);
    Evaluator yEvaluator(yProgram, useDegrees, parameters);
    const int samples = std::max(kMinResolution, std::min(resolution, 16'384));
    const double end = useDegrees ? 360.0 : kTau;
    std::vector<float> output;
    output.reserve(static_cast<std::size_t>(samples) * 2 + 8);
    bool separated = true;
    for (int index = 0; index < samples; ++index) {
        if ((index & 63) == 0) throwIfCancelled(cancellationEpoch, expectedEpoch);
        const double t = end * static_cast<double>(index) /
                         static_cast<double>(samples - 1);
        const double x = xEvaluator.evaluate(0.0, 0.0, t);
        const double y = yEvaluator.evaluate(0.0, 0.0, t);
        if (!std::isfinite(x) || !std::isfinite(y)) {
            separated = true;
            continue;
        }
        if (separated && !output.empty()) appendSeparator(output);
        appendPoint(output, x, y);
        separated = false;
    }
    return output;
}

std::vector<float> samplePolar(
        const Program &program, int resolution,
        const std::atomic<std::uint64_t> &cancellationEpoch,
        std::uint64_t expectedEpoch, bool useDegrees,
        const ParameterValues &parameters) {
    Evaluator evaluator(program, useDegrees, parameters);
    const int samples = std::max(kMinResolution, std::min(resolution, 16'384));
    const double end = useDegrees ? 360.0 : kTau;
    const double toRadians = useDegrees ? kPi / 180.0 : 1.0;
    std::vector<float> output;
    output.reserve(static_cast<std::size_t>(samples) * 2 + 8);
    bool separated = true;
    for (int index = 0; index < samples; ++index) {
        if ((index & 63) == 0) throwIfCancelled(cancellationEpoch, expectedEpoch);
        const double theta = end * static_cast<double>(index) /
                             static_cast<double>(samples - 1);
        const double radius = evaluator.evaluate(0.0, 0.0, theta);
        const double angle = theta * toRadians;
        const double x = radius * std::cos(angle);
        const double y = radius * std::sin(angle);
        if (!std::isfinite(x) || !std::isfinite(y)) {
            separated = true;
            continue;
        }
        if (separated && !output.empty()) appendSeparator(output);
        appendPoint(output, x, y);
        separated = false;
    }
    return output;
}

std::vector<float> sampleInequalityImplicit(
        const Program &program, const Viewport &viewport, int requestedResolution,
        const std::atomic<std::uint64_t> &cancellationEpoch,
        std::uint64_t expectedEpoch, bool useDegrees,
        const ParameterValues &parameters) {
    const int columns = std::max(24, std::min(requestedResolution / 3, 192));
    const int rows = std::max(24, std::min(
            static_cast<int>(std::llround(columns * viewport.ySpan / viewport.xSpan)), 256));
    const double xStep = viewport.xSpan / columns;
    const double yStep = viewport.ySpan / rows;
    Evaluator evaluator(program, useDegrees, parameters);
    std::vector<float> output;
    output.reserve(static_cast<std::size_t>(columns) *
                   static_cast<std::size_t>(rows) * 6u);
    for (int row = 0; row < rows; ++row) {
        throwIfCancelled(cancellationEpoch, expectedEpoch);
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
        return samplePolar(expression.program, resolution, cancellationEpoch,
                           expectedEpoch, useDegrees, parameters);
    }
    if (expression.kind == ExpressionKind::Parametric) {
        return sampleParametric(expression.program, expression.secondProgram, resolution,
                                cancellationEpoch, expectedEpoch, useDegrees, parameters);
    }
    if (expression.kind == ExpressionKind::InequalityImplicit) {
        return sampleInequalityImplicit(expression.program, viewport, resolution,
                                        cancellationEpoch, expectedEpoch, useDegrees, parameters);
    }
    if (expression.kind == ExpressionKind::Surface) {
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
    return output;
}

double numericalDerivative(Evaluator &evaluator, double x) {
    const double h = std::cbrt(std::numeric_limits<double>::epsilon()) * std::max(1.0, std::abs(x));
    const double left = evaluator.evaluate(x - h, 0);
    const double right = evaluator.evaluate(x + h, 0);
    const double center = evaluator.evaluate(x, 0);
    if (!std::isfinite(left) || !std::isfinite(right) || !std::isfinite(center)) return kNaN;
    // A cusp has no unique tangent. Compare left/right slopes before reporting a derivative.
    const double a = (center - left) / h;
    const double b = (right - center) / h;
    if (std::abs(a - b) > 0.005 * (1.0 + std::abs(a) + std::abs(b))) return kNaN;
    return (right - left) / (2 * h);
}

double integrateAdaptive(Evaluator &e, double a, double b, double fa, double fm, double fb,
                         double whole, double tolerance, int depth) {
    const double m = (a + b) * 0.5;
    const double fl = e.evaluate((a + m) * 0.5, 0);
    const double fr = e.evaluate((m + b) * 0.5, 0);
    if (!std::isfinite(fl) || !std::isfinite(fr)) return kNaN;
    const double left = (m - a) * (fa + 4 * fl + fm) / 6;
    const double right = (b - m) * (fm + 4 * fr + fb) / 6;
    const double delta = left + right - whole;
    if (std::abs(delta) <= 15 * tolerance) return left + right + delta / 15;
    if (depth == 0) return kNaN; // Do not label an unconverged/singular integral as exact.
    return integrateAdaptive(e, a, m, fa, fl, fm, left, tolerance / 2, depth - 1)
         + integrateAdaptive(e, m, b, fm, fr, fb, right, tolerance / 2, depth - 1);
}

double numericalIntegral(Evaluator &e, double a, double b) {
    if (!std::isfinite(a) || !std::isfinite(b)) throw ArgumentError("Finite bounds required");
    if (a == b) return 0;
    if (a > b) return -numericalIntegral(e, b, a);
    const double fa = e.evaluate(a, 0), fm = e.evaluate((a + b) / 2, 0), fb = e.evaluate(b, 0);
    if (!std::isfinite(fa) || !std::isfinite(fm) || !std::isfinite(fb)) return kNaN;
    const double whole = (b - a) * (fa + 4 * fm + fb) / 6;
    return integrateAdaptive(e, a, b, fa, fm, fb, whole,
                             1e-8 * std::max(1.0, std::abs(whole)), 16);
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

std::string formatCodePoint(jchar character) {
    std::ostringstream output;
    output << "U+" << std::uppercase << std::hex << std::setfill('0')
           << std::setw(4) << static_cast<unsigned int>(character);
    return output.str();
}

bool normalizeJavaExpression(JNIEnv *environment, jstring expression,
                             std::string &normalized, std::string &error) {
    if (expression == nullptr) {
        error = "Expression must not be null";
        return false;
    }
    const jsize length = environment->GetStringLength(expression);
    if (length > static_cast<jsize>(kMaxExpressionChars)) {
        error = "Expression exceeds the 8192 character limit";
        return false;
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
                    error = "Unsupported expression character " + formatCodePoint(character);
                    environment->ReleaseStringChars(expression, characters);
                    return false;
            }
        }
    } catch (...) {
        environment->ReleaseStringChars(expression, characters);
        throw;
    }
    environment->ReleaseStringChars(expression, characters);

    if (normalized.size() > kMaxExpressionChars) {
        error = "Normalized expression exceeds the 8192 character limit";
        return false;
    }
    return true;
}

std::shared_ptr<const CompiledExpression> findOrCompile(const std::string &source) {
    {
        std::lock_guard<std::mutex> lock(gRegistryMutex);
        const auto found = gCompileCache.find(source);
        if (found != gCompileCache.end()) {
            if (std::shared_ptr<const CompiledExpression> cached = found->second.lock()) {
                return cached;
            }
        }
    }

    std::shared_ptr<const CompiledExpression> compiled = compileExpression(source);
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

std::string parseErrorMessage(const ParseError &error) {
    std::ostringstream message;
    message << "Parse error at character " << (error.position() + 1) << ": " << error.what();
    return message.str();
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
        JNIEnv *environment, jclass /* clazz */, jstring expression) {
    try {
        std::string normalized;
        std::string normalizationError;
        if (!normalizeJavaExpression(environment, expression, normalized, normalizationError)) {
            if (!normalizationError.empty()) {
                setLastError(nullptr, normalizationError);
                throwJava(environment, "java/lang/IllegalArgumentException", normalizationError);
            }
            return 0;
        }
        std::shared_ptr<const CompiledExpression> compiled = findOrCompile(normalized);
        const jlong handle = registerExpression(std::move(compiled));
        setLastError(nullptr, "");
        return handle;
    } catch (const ParseError &error) {
        const std::string message = parseErrorMessage(error);
        setLastError(nullptr, message);
        throwJava(environment, "java/lang/IllegalArgumentException", message);
    } catch (const ArgumentError &error) {
        setLastError(nullptr, error.what());
        throwJava(environment, "java/lang/IllegalArgumentException", error.what());
    } catch (const std::bad_alloc &) {
        const std::string message = "Not enough memory to compile the expression";
        setLastError(nullptr, message);
        throwJava(environment, "java/lang/OutOfMemoryError", message);
    } catch (const std::exception &error) {
        setLastError(nullptr, error.what());
        throwJava(environment, "java/lang/IllegalStateException", error.what());
    } catch (...) {
        const std::string message = "Unknown native error while compiling the expression";
        setLastError(nullptr, message);
        throwJava(environment, "java/lang/RuntimeException", message);
    }
    return 0;
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_ccs_omnimath_MathEngine_nativeGeneratePoints(
        JNIEnv *environment, jclass /* clazz */, jlong handle,
        jlong expectedCancellationEpoch,
        jdouble xMin, jdouble xMax, jdouble yMin, jdouble yMax, jint resolution,
        jdoubleArray javaParameters, jboolean useDegrees) {
    const std::shared_ptr<HandleState> state = findHandle(handle);
    if (state == nullptr) {
        const std::string message = "Expression handle is invalid or has been destroyed";
        setLastError(nullptr, message);
        throwJava(environment, "java/lang/IllegalStateException", message);
        return nullptr;
    }

    try {
        const Viewport viewport = validateViewport(xMin, xMax, yMin, yMax, resolution);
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
    } catch (const CancellationError &error) {
        setLastError(state, error.what());
        throwJava(environment, "java/lang/IllegalStateException", error.what());
    } catch (const ArgumentError &error) {
        setLastError(state, error.what());
        throwJava(environment, "java/lang/IllegalArgumentException", error.what());
    } catch (const ComplexityError &error) {
        setLastError(state, error.what());
        throwJava(environment, "java/lang/IllegalStateException", error.what());
    } catch (const std::bad_alloc &) {
        const std::string message = "Not enough memory to generate graph coordinates";
        setLastError(state, message);
        throwJava(environment, "java/lang/OutOfMemoryError", message);
    } catch (const std::exception &error) {
        setLastError(state, error.what());
        throwJava(environment, "java/lang/IllegalStateException", error.what());
    } catch (...) {
        const std::string message = "Unknown native error while generating graph coordinates";
        setLastError(state, message);
        throwJava(environment, "java/lang/RuntimeException", message);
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
        return evaluator.evaluate(x, y, t);
    } catch (const std::exception &error) {
        throwJava(environment, "java/lang/IllegalStateException", error.what());
        return kNaN;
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
    } catch (const std::exception &error) {
        setLastError(state, error.what());
        throwJava(environment, "java/lang/IllegalStateException", error.what());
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
        return operation == 0 ? numericalDerivative(evaluator, a)
                              : numericalIntegral(evaluator, a, b);
    } catch (const std::exception &error) {
        throwJava(environment, "java/lang/IllegalArgumentException", error.what());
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
