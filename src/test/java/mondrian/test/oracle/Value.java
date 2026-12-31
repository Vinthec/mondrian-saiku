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
 * Value of an expression, as {@link Calculator} sees it: a number, no facts, no
 * value at all, or a value that is not known.
 *
 * <p>In the original engine, the last two do not exist, whereas a number may be
 * infinite or {@link Double#NaN}.
 */
final class Value {
    /** Average of no facts, division by zero. */
    static final Value NO_VALUE = new Value(Double.NaN, false);
    /** Goal of a day: only that of its month is known. */
    static final Value UNKNOWN = new Value(Double.NaN, false);
    /** No facts. It counts as zero. */
    static final Value NO_FACTS = new Value(0, true);

    final double number;
    private final boolean withoutFacts;

    private Value(double number, boolean withoutFacts) {
        this.number = number;
        this.withoutFacts = withoutFacts;
    }

    static Value of(double number) {
        return new Value(number, false);
    }

    /**
     * Returns why a computation has no result; null if it has one. An operand
     * that has no value decides, whatever the unknown ones are.
     */
    static Value undefinedOf(Value... operands) {
        Value undefined = null;
        for (Value operand : operands) {
            if (operand == NO_VALUE) {
                return NO_VALUE;
            }
            if (operand == UNKNOWN) {
                undefined = UNKNOWN;
            }
        }
        return undefined;
    }

    boolean isDefined() {
        return this != NO_VALUE && this != UNKNOWN;
    }

    boolean isEmpty() {
        return !isDefined() || withoutFacts;
    }

    /** Whether an engine that shows {@code that} is right. */
    boolean isShownAs(Value that) {
        if (!isDefined() || !that.isDefined()) {
            return this == that;
        }
        if (withoutFacts != that.withoutFacts) {
            return false;
        }
        if (Double.isNaN(number) || Double.isInfinite(number)) {
            return Double.compare(number, that.number) == 0;
        }
        return Math.abs(number - that.number)
            <= 1e-9 * Math.max(1, Math.abs(number));
    }

    @Override
    public String toString() {
        return this == NO_VALUE
            ? "no value"
            : this == UNKNOWN
            ? "unknown"
            : withoutFacts ? "no facts" : String.valueOf(number);
    }
}

// End Value.java
