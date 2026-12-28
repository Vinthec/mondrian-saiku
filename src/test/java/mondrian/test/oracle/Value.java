/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// All Rights Reserved.
*/
package mondrian.test.oracle;

/**
 * Value of an expression, as {@link Calculator} sees it: a number, no facts, or
 * no value at all.
 */
final class Value {
    /** Average of no facts, division by zero. */
    static final Value UNDEFINED = new Value(Double.NaN, false);
    /** No facts. It counts as zero. */
    static final Value NO_FACTS = new Value(0, true);

    final double number;
    private final boolean withoutFacts;

    private Value(double number, boolean withoutFacts) {
        this.number = number;
        this.withoutFacts = withoutFacts;
    }

    static Value of(double number) {
        return Double.isNaN(number) || Double.isInfinite(number)
            ? UNDEFINED
            : new Value(number, false);
    }

    boolean isDefined() {
        return this != UNDEFINED;
    }

    boolean isEmpty() {
        return this == UNDEFINED || withoutFacts;
    }

    /** Whether an engine that shows {@code that} is right. */
    boolean isShownAs(Value that) {
        if (!isDefined() || !that.isDefined()) {
            return this == that;
        }
        return Math.abs(number - that.number)
            <= 1e-9 * Math.max(1, Math.abs(number));
    }

    @Override
    public String toString() {
        return this == UNDEFINED
            ? "undefined"
            : withoutFacts ? "no facts" : String.valueOf(number);
    }
}

// End Value.java
