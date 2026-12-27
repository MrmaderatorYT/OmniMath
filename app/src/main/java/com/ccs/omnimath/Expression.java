package com.ccs.omnimath;

import androidx.annotation.NonNull;

import java.util.Arrays;

/** The text of an expression together with the rows that define the names it uses. */
final class Expression {

    final String source;
    private final String[] definitions;

    /** {@code definitions} is empty for an expression that stands on its own. */
    Expression(@NonNull String source, @NonNull String... definitions) {
        this.source = source;
        this.definitions = definitions.clone();
    }

    /** @throws ExpressionException if the expression or something it uses is not valid */
    @NonNull
    MathEngine.CompiledExpression compile() {
        return MathEngine.compile(source, definitions);
    }

    /** Equal expressions have equal graphs. */
    @Override
    public boolean equals(Object other) {
        return other instanceof Expression && source.equals(((Expression) other).source)
                && Arrays.equals(definitions, ((Expression) other).definitions);
    }

    @Override
    public int hashCode() {
        return 31 * source.hashCode() + Arrays.hashCode(definitions);
    }

    @NonNull
    @Override
    public String toString() {
        return source;
    }
}
