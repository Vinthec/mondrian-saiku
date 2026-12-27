/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
*/
package mondrian.rolap;

import mondrian.mdx.*;
import mondrian.olap.*;
import mondrian.olap.fun.ComparisonFunDef;

/**
 * Decides whether an expression that {@link RolapNativeSql} can translate means
 * the same in SQL where measures are empty.
 *
 * <p>In MDX, if {@link MondrianProperties#DistinguishUndefinedCells} is set, an
 * empty measure counts as zero in a comparison and in a sort. In SQL, it is
 * NULL; and a member that has no facts is not even a row of the query.
 *
 * <p>Errs on the side of caution: an expression that is not recognized has to
 * be evaluated in memory.
 */
class EmptyInSql {
    /**
     * How the result of a condition in MDX compares with its result in SQL,
     * where measures are empty.
     *
     * <p>Consider the comparisons that a condition consists of, each of them
     * negated if it is inside of an odd number of NOTs. Suppose that each of
     * them that uses a measure is false in MDX where that measure is empty. In
     * SQL, it is NULL or false. AND and OR treat both alike, as far as knowing whether
     * the condition holds: "FALSE OR TRUE" and "NULL OR TRUE" hold, "FALSE AND
     * TRUE" and "NULL AND TRUE" do not. So MDX and SQL agree, although the
     * condition may hold where one of several measures is empty: "a &gt; 60 OR
     * b &gt; 60" does if b is 100.
     *
     * <p>Members that have no facts are the case where all measures are empty.
     * SQL does not return them, hence the condition must not hold there. This
     * would not be the case of "a &gt; 60 OR 1 = 1".
     */
    private enum Outcome {
        /** The condition uses no measure: it does not matter which are empty. */
        NO_MEASURE,
        /**
         * MDX and SQL agree wherever measures are empty, and the condition does
         * not hold where all of them are.
         */
        SAME,
        /** MDX and SQL might disagree. */
        MIGHT_DIFFER
    }

    private EmptyInSql() {
    }

    /**
     * Returns whether SQL keeps the same members as MDX when filtering.
     *
     * @param condition Filter condition
     * @return Whether condition can be evaluated in SQL
     */
    static boolean canFilter(Exp condition) {
        return outcome(condition, false) != Outcome.MIGHT_DIFFER;
    }

    /**
     * Returns whether SQL gives the same value as MDX to a sort key wherever
     * that value is not zero, and either no value or zero elsewhere.
     *
     * <p>This is the case of a stored measure that is a number. It is not that
     * of a formula: "a - b" is NULL in SQL, but not zero in MDX, if only one of
     * them is empty.
     *
     * @param exp Sort key
     * @return Whether SQL finds the members whose sort key is not zero
     */
    static boolean canSort(Exp exp) {
        final Exp key = expand(exp);
        return isMeasure(key)
            && ((RolapStoredMeasure) ((MemberExpr) key).getMember())
                .getStarMeasure().getDatatype().isNumeric();
    }

    /**
     * Returns the outcome of a condition, or of its negation.
     */
    private static Outcome outcome(Exp exp, boolean negated) {
        if (!(exp instanceof ResolvedFunCall)) {
            return Outcome.MIGHT_DIFFER;
        }
        final ResolvedFunCall call = (ResolvedFunCall) exp;
        final String name = call.getFunName().toUpperCase();
        if (name.equals("()") && call.getArgCount() == 1) {
            return outcome(call.getArg(0), negated);
        }
        if (name.equals("NOT")) {
            return outcome(call.getArg(0), !negated);
        }
        if (name.equals("AND") || name.equals("OR")) {
            final Outcome outcome0 = outcome(call.getArg(0), negated);
            final Outcome outcome1 = outcome(call.getArg(1), negated);
            if (outcome0 == outcome1) {
                return outcome0;
            }
            // "NOT (a OR b)" is a conjunction.
            final boolean conjunction = name.equals("AND") != negated;
            return conjunction
                && outcome0 != Outcome.MIGHT_DIFFER
                && outcome1 != Outcome.MIGHT_DIFFER
                ? Outcome.SAME
                : Outcome.MIGHT_DIFFER;
        }
        if (name.equals("MATCHES")) {
            // applies to the name of a member
            return Outcome.NO_MEASURE;
        }
        if (name.equals("ISEMPTY")) {
            return negated && isMeasure(expand(call.getArg(0)))
                ? Outcome.SAME
                : Outcome.MIGHT_DIFFER;
        }
        final ComparisonFunDef.Operator operator =
            ComparisonFunDef.Operator.lookup(name);
        return operator == null
            ? Outcome.MIGHT_DIFFER
            : outcome(
                operator, expand(call.getArg(0)), expand(call.getArg(1)),
                negated);
    }

    private static Outcome outcome(
        ComparisonFunDef.Operator operator,
        Exp exp0,
        Exp exp1,
        boolean negated)
    {
        final boolean number0 = isNumber(exp0);
        final boolean number1 = isNumber(exp1);
        if (number0 && number1) {
            return Outcome.NO_MEASURE;
        }
        if ((number0 || isMeasure(exp0)) && (number1 || isMeasure(exp1))
            && (number0 || number1))
        {
            final boolean holds =
                operator.holds(
                    number0 ? toDouble(exp0) : 0d,
                    number1 ? toDouble(exp1) : 0d,
                    true);
            return holds == negated ? Outcome.SAME : Outcome.MIGHT_DIFFER;
        }
        // For example, if one of two measures is empty then the outcome
        // depends on the value of the other.
        return Outcome.MIGHT_DIFFER;
    }

    /** Removes parentheses, and replaces calculated members by their formula. */
    private static Exp expand(Exp exp) {
        for (;;) {
            if (exp instanceof ResolvedFunCall
                && ((ResolvedFunCall) exp).getFunName().equals("()")
                && ((ResolvedFunCall) exp).getArgCount() == 1)
            {
                exp = ((ResolvedFunCall) exp).getArg(0);
            } else if (exp instanceof MemberExpr
                && ((MemberExpr) exp).getMember().isCalculated()
                && ((MemberExpr) exp).getMember().getExpression() != null)
            {
                exp = ((MemberExpr) exp).getMember().getExpression();
            } else {
                return exp;
            }
        }
    }

    private static boolean isMeasure(Exp exp) {
        return exp instanceof MemberExpr
            && ((MemberExpr) exp).getMember() instanceof RolapStoredMeasure;
    }

    private static boolean isNumber(Exp exp) {
        return exp instanceof Literal
            && ((Literal) exp).getValue() instanceof Number;
    }

    private static double toDouble(Exp exp) {
        return ((Number) ((Literal) exp).getValue()).doubleValue();
    }
}

// End EmptyInSql.java
