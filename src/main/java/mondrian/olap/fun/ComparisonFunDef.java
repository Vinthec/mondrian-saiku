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
 * <code>&gt;</code> and <code>&gt;=</code>, on numbers and on strings.
 *
 * <p>If {@link MondrianProperties#DistinguishUndefinedCells} is set, an empty
 * operand counts as zero if operands are numbers, and as the empty string if
 * they are strings; two empty operands are equal. If the property is not set, a
 * comparison is false if an operand is empty.
 */
public class ComparisonFunDef extends FunDefBase {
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
     * Returns whether two values are equal in the sense of the "=" operator,
     * when empty values count.
     *
     * @param value0 First value; null if empty
     * @param value1 Second value; null if empty
     * @return Whether values are equal
     */
    static boolean areEqual(Object value0, Object value1) {
        if (isNumberOrEmpty(value0) && isNumberOrEmpty(value1)) {
            return Operator.EQ.holds(toDouble(value0), toDouble(value1), true);
        }
        if (isStringOrEmpty(value0) && isStringOrEmpty(value1)) {
            return Operator.EQ.holds(toString(value0), toString(value1), true);
        }
        return !Util.isNull(value0) && value0.equals(value1);
    }

    // Util.nullValue is a number, hence test for it first.

    private static boolean isNumberOrEmpty(Object value) {
        return Util.isNull(value) || value instanceof Number;
    }

    private static double toDouble(Object value) {
        return Util.isNull(value) ? DoubleNull : ((Number) value).doubleValue();
    }

    private static boolean isStringOrEmpty(Object value) {
        return Util.isNull(value) || value instanceof String;
    }

    private static String toString(Object value) {
        return Util.isNull(value) ? null : (String) value;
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
                v0 = v0 == DoubleNull ? 0 : v0;
                v1 = v1 == DoubleNull ? 0 : v1;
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
                s0 = s0 == null ? "" : s0;
                s1 = s1 == null ? "" : s1;
            }
            return accepts(s0.compareTo(s1));
        }
    }
}

// End ComparisonFunDef.java
