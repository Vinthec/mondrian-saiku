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

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Decides whether an expression that {@link RolapNativeSql} can translate means
 * the same in SQL where measures are empty.
 *
 * <p>In MDX, if {@link MondrianProperties#DistinguishUndefinedCells} is set, an
 * empty measure counts as zero in a comparison. In SQL, it is NULL, hence the
 * comparison does not hold; and a member that has no facts is not even a row of
 * the query. So, a condition can be evaluated in SQL only if it is certainly
 * false where a measure that it uses is empty.
 *
 * <p>Errs on the side of caution: a condition that is not recognized has to be
 * evaluated in memory.
 */
class EmptyInSql {
    /** What is known of a condition where the measures it uses are empty. */
    private enum Outcome {
        /** The condition uses no measure. */
        NO_MEASURE,
        /** The condition does not hold if any measure it uses is empty. */
        FALSE,
        /** The condition holds, or might hold. */
        MAYBE_TRUE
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
        return outcome(condition, false) != Outcome.MAYBE_TRUE;
    }

    /**
     * Returns whether SQL gives the same value as MDX when sorting, as far as
     * conditions are concerned.
     *
     * @param exp Sort key
     * @return Whether the sort key can be evaluated in SQL
     */
    static boolean canSort(Exp exp) {
        final AtomicBoolean conditional = new AtomicBoolean();
        exp.accept(
            new MdxVisitorImpl() {
                public Object visit(ResolvedFunCall call) {
                    if (call.getFunName().equalsIgnoreCase("IIf")) {
                        conditional.set(true);
                    }
                    return null;
                }

                public Object visit(MemberExpr memberExpr) {
                    final Member member = memberExpr.getMember();
                    if (member.isCalculated()
                        && member.getExpression() != null)
                    {
                        member.getExpression().accept(this);
                    }
                    return null;
                }
            });
        return !conditional.get();
    }

    /**
     * Returns the outcome of a condition, or of its negation.
     */
    private static Outcome outcome(Exp exp, boolean negated) {
        if (!(exp instanceof ResolvedFunCall)) {
            return Outcome.MAYBE_TRUE;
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
                && outcome0 != Outcome.MAYBE_TRUE
                && outcome1 != Outcome.MAYBE_TRUE
                ? Outcome.FALSE
                : Outcome.MAYBE_TRUE;
        }
        if (name.equals("MATCHES")) {
            // applies to the name of a member
            return Outcome.NO_MEASURE;
        }
        if (name.equals("ISEMPTY")) {
            return negated && isMeasure(expand(call.getArg(0)))
                ? Outcome.FALSE
                : Outcome.MAYBE_TRUE;
        }
        final ComparisonFunDef.Operator operator =
            ComparisonFunDef.Operator.lookup(name);
        return operator == null
            ? Outcome.MAYBE_TRUE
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
            return holds == negated ? Outcome.FALSE : Outcome.MAYBE_TRUE;
        }
        // For example, if one of two measures is empty then the outcome
        // depends on the value of the other.
        return Outcome.MAYBE_TRUE;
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
