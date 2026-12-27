/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
*/
package mondrian.olap.fun;

import mondrian.calc.*;
import mondrian.calc.impl.AbstractBooleanCalc;
import mondrian.mdx.ResolvedFunCall;
import mondrian.olap.*;

/**
 * Definition of the comparison operators <code>=</code>,
 * <code>&lt;&gt;</code>, <code>&lt;</code>, <code>&lt;=</code>,
 * <code>&gt;</code> and <code>&gt;=</code>, on numbers and on strings. Also
 * defines what an empty value counts as, wherever values are compared: in a
 * comparison, in <code>CASE</code>, and in a sort (see
 * {@link SortKeyComparator}).
 *
 * <p>If {@link MondrianProperties#DistinguishUndefinedCells} is set, an empty
 * operand counts as zero if operands are numbers, and as the empty string if
 * they are strings; two empty operands are equal. If the property is not set, a
 * comparison is false if an operand is empty.
 */
public class ComparisonFunDef extends FunDefBase {
    /** What an empty value counts as among numbers. */
    private static final double EMPTY_NUMBER = 0;
    /** What an empty value counts as among strings. */
    private static final String EMPTY_STRING = "";

    private final Operator operator;

    /**
     * Creates a ComparisonFunDef.
     *
     * @param operator Operator
     * @param flags Encoding of the syntactic, return, and parameter types
     */
    private ComparisonFunDef(Operator operator, String flags) {
        super(operator.mdx, operator.description, flags);
        this.operator = operator;
    }

    /** Creates the definition of an operator that compares numbers. */
    static ComparisonFunDef ofNumbers(Operator operator) {
        return new ComparisonFunDef(operator, "ibnn");
    }

    /** Creates the definition of an operator that compares strings. */
    static ComparisonFunDef ofStrings(Operator operator) {
        return new ComparisonFunDef(operator, "ibSS");
    }

    public Calc compileCall(ResolvedFunCall call, ExpCompiler compiler) {
        final Exp exp0 = call.getArg(0);
        final Exp exp1 = call.getArg(1);
        return getParameterCategories()[0] == Category.String
            ? new StringComparisonCalc(
                call, operator,
                compiler.compileString(exp0), compiler.compileString(exp1))
            : new NumberComparisonCalc(
                call, operator,
                compiler.compileDouble(exp0), compiler.compileDouble(exp1));
    }

    /** Compares two numbers. */
    private static class NumberComparisonCalc extends AbstractBooleanCalc {
        private final Operator operator;
        private final DoubleCalc calc0;
        private final DoubleCalc calc1;
        private final boolean emptyCounts = isEmptyCounted();

        NumberComparisonCalc(
            Exp exp, Operator operator, DoubleCalc calc0, DoubleCalc calc1)
        {
            super(exp, new Calc[] {calc0, calc1});
            this.operator = operator;
            this.calc0 = calc0;
            this.calc1 = calc1;
        }

        protected String getName() {
            return operator.mdx;
        }

        public boolean evaluateBoolean(Evaluator evaluator) {
            return operator.holds(
                calc0.evaluateDouble(evaluator),
                calc1.evaluateDouble(evaluator),
                emptyCounts);
        }
    }

    /** Compares two strings. */
    private static class StringComparisonCalc extends AbstractBooleanCalc {
        private final Operator operator;
        private final StringCalc calc0;
        private final StringCalc calc1;
        private final boolean emptyCounts = isEmptyCounted();

        StringComparisonCalc(
            Exp exp, Operator operator, StringCalc calc0, StringCalc calc1)
        {
            super(exp, new Calc[] {calc0, calc1});
            this.operator = operator;
            this.calc0 = calc0;
            this.calc1 = calc1;
        }

        protected String getName() {
            return operator.mdx;
        }

        public boolean evaluateBoolean(Evaluator evaluator) {
            return operator.holds(
                calc0.evaluateString(evaluator),
                calc1.evaluateString(evaluator),
                emptyCounts);
        }
    }

    /**
     * Returns whether an empty operand counts as zero or as the empty string,
     * as opposed to making any comparison false.
     */
    static boolean isEmptyCounted() {
        return MondrianProperties.instance().DistinguishUndefinedCells.get();
    }

    /**
     * Returns what a value counts as when it is compared with another: if it is
     * empty, the empty string if the other is a string, and zero if the other
     * is a number or is also empty. An empty value stays empty if it is compared
     * with anything else, such as a date.
     *
     * @param value Value; null or {@link Util#nullValue} if empty
     * @param other Value it is compared with; idem
     * @return Value to compare
     */
    static Object countEmpty(Object value, Object other) {
        if (!Util.isNull(value)) {
            return value;
        }
        if (other instanceof String) {
            return EMPTY_STRING;
        }
        if (other == null || other instanceof Number) {
            return EMPTY_NUMBER;
        }
        return value;
    }

    /**
     * Returns whether two values are equal in the sense of the "=" operator,
     * when empty values count.
     *
     * @param value0 First value; null if empty
     * @param value1 Second value; null if empty
     * @return Whether values are equal
     */
    static boolean areEqual(Object value0, Object value1) {
        final Object v0 = countEmpty(value0, value1);
        final Object v1 = countEmpty(value1, value0);
        if (v0 instanceof Number && v1 instanceof Number) {
            return Operator.EQ.holds(
                ((Number) v0).doubleValue(), ((Number) v1).doubleValue(), true);
        }
        return !Util.isNull(v0) && v0.equals(v1);
    }

    /**
     * Comparison operator.
     */
    public enum Operator {
        EQ("=", "Returns whether two expressions are equal.") {
            boolean accepts(int c) {
                return c == 0;
            }
        },
        NE("<>", "Returns whether two expressions are not equal.") {
            boolean accepts(int c) {
                return c != 0;
            }
        },
        LT("<", "Returns whether an expression is less than another.") {
            boolean accepts(int c) {
                return c < 0;
            }
        },
        LE(
            "<=",
            "Returns whether an expression is less than or equal to another.")
        {
            boolean accepts(int c) {
                return c <= 0;
            }
        },
        GT(">", "Returns whether an expression is greater than another.") {
            boolean accepts(int c) {
                return c > 0;
            }
        },
        GE(
            ">=",
            "Returns whether an expression is greater than or equal to "
            + "another.")
        {
            boolean accepts(int c) {
                return c >= 0;
            }
        };

        final String mdx;
        final String description;

        Operator(String mdx, String description) {
            this.mdx = mdx;
            this.description = description;
        }

        /**
         * Returns the operator with a given MDX name, or null if there is none.
         */
        public static Operator lookup(String mdx) {
            for (Operator operator : values()) {
                if (operator.mdx.equals(mdx)) {
                    return operator;
                }
            }
            return null;
        }

        /**
         * Returns whether the operator holds for operands that compare as given.
         *
         * @param c Negative, zero or positive, depending on whether the first
         *   operand is less than, equal to or greater than the second
         * @return Whether the operator holds
         */
        abstract boolean accepts(int c);

        /**
         * Compares two numbers.
         *
         * @param v0 First operand; {@link FunUtil#DoubleNull} if empty
         * @param v1 Second operand; {@link FunUtil#DoubleNull} if empty
         * @param emptyCounts Whether an empty operand counts as zero
         * @return Whether the operator holds
         */
        public boolean holds(double v0, double v1, boolean emptyCounts) {
            if (Double.isNaN(v0) || Double.isNaN(v1)) {
                return BooleanNull;
            }
            if (v0 == DoubleNull || v1 == DoubleNull) {
                if (!emptyCounts) {
                    return BooleanNull;
                }
                v0 = v0 == DoubleNull ? EMPTY_NUMBER : v0;
                v1 = v1 == DoubleNull ? EMPTY_NUMBER : v1;
            }
            // Not Double.compare, which tells -0 from 0.
            return accepts(v0 < v1 ? -1 : v0 > v1 ? 1 : 0);
        }

        /**
         * Compares two strings.
         *
         * @param s0 First operand; null if empty
         * @param s1 Second operand; null if empty
         * @param emptyCounts Whether an empty operand counts as the empty string
         * @return Whether the operator holds
         */
        boolean holds(String s0, String s1, boolean emptyCounts) {
            if (s0 == null || s1 == null) {
                if (!emptyCounts) {
                    return BooleanNull;
                }
                s0 = s0 == null ? EMPTY_STRING : s0;
                s1 = s1 == null ? EMPTY_STRING : s1;
            }
            return accepts(s0.compareTo(s1));
        }
    }
}

// End ComparisonFunDef.java
