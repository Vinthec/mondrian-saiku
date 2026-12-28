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
import mondrian.spi.Dialect;

import java.util.*;

/**
 * Translates sort keys and conditions into SQL, where measures are columns of a
 * query that has one row for each member.
 *
 * <p>The SQL has the same result as an evaluation in memory if
 * {@link MondrianProperties#DistinguishUndefinedCells} is set:
 *
 * <ul>
 * <li>a measure that is empty counts as zero;</li>
 * <li>NULL means that there is no value: the average of no facts, or a division
 * by zero. AND, OR and comparisons treat NULL in SQL as MDX does;</li>
 * <li>numbers are floating point numbers.</li>
 * </ul>
 */
class RankingExpression {
    private final Dialect dialect;
    private final Columns columns;

    /** Knows the column that holds a measure. */
    interface Columns {
        /**
         * Returns the column that holds a measure.
         *
         * @param measure Measure
         * @return SQL expression, or null if the measure is always empty
         */
        String get(RolapStoredMeasure measure);
    }

    /** Tells why something cannot be computed in SQL. */
    static class NotInSqlException extends Exception {
        NotInSqlException(String reason) {
            super(reason, null, false, false);
        }
    }

    RankingExpression(Dialect dialect, Columns columns) {
        this.dialect = dialect;
        this.columns = columns;
    }

    /**
     * Returns the expression inside of parentheses.
     */
    static Exp unwrap(Exp exp) {
        while (exp instanceof ResolvedFunCall
            && ((ResolvedFunCall) exp).getFunName().equals("()")
            && ((ResolvedFunCall) exp).getArgCount() == 1)
        {
            exp = ((ResolvedFunCall) exp).getArg(0);
        }
        return exp;
    }

    /**
     * Returns the formula if an expression is a calculated measure.
     */
    private static Exp expand(Exp exp) {
        exp = unwrap(exp);
        while (exp instanceof MemberExpr
            && ((MemberExpr) exp).getMember().isMeasure()
            && ((MemberExpr) exp).getMember().isCalculated()
            && ((MemberExpr) exp).getMember().getExpression() != null)
        {
            exp = unwrap(((MemberExpr) exp).getMember().getExpression());
        }
        return exp;
    }

    private static RolapStoredMeasure toMeasure(Exp exp) {
        return exp instanceof MemberExpr
            && ((MemberExpr) exp).getMember() instanceof RolapStoredMeasure
            ? (RolapStoredMeasure) ((MemberExpr) exp).getMember()
            : null;
    }

    static NotInSqlException notInSql(Exp exp) {
        return new NotInSqlException(
            "'" + Util.unparse(exp) + "' has no translation");
    }

    /**
     * Translates a numeric expression.
     *
     * @param exp0 Expression
     * @return SQL
     * @throws NotInSqlException if there is no equivalent
     */
    String number(Exp exp0) throws NotInSqlException {
        final Exp exp = expand(exp0);
        if (exp instanceof Literal) {
            final Object value = ((Literal) exp).getValue();
            if (value instanceof Number) {
                return toDouble(value.toString());
            } else if (Util.isNull(value)) {
                return toDouble("0");
            }
        }
        final RolapStoredMeasure measure = toMeasure(exp);
        if (measure != null) {
            final String column = columns.get(measure);
            if (measure.getAggregator().isUndefinedIfNoValue()) {
                return column == null
                    ? "NULLIF(" + toDouble("0") + ", 0)"
                    : toDouble(column);
            }
            return toDouble(
                column == null ? "0" : "COALESCE(" + column + ", 0)");
        }
        if (exp instanceof ResolvedFunCall) {
            final Exp[] args = ((ResolvedFunCall) exp).getArgs();
            final String name =
                ((ResolvedFunCall) exp).getFunName().toUpperCase();
            if (args.length == 1 && name.equals("-")) {
                return "(- " + number(args[0]) + ")";
            } else if (args.length == 2 && name.equals("/")) {
                return "(" + number(args[0])
                    + " / NULLIF(" + number(args[1]) + ", 0))";
            } else if (args.length == 2
                && (name.equals("+") || name.equals("-") || name.equals("*")))
            {
                return "(" + number(args[0]) + " " + name + " "
                    + number(args[1]) + ")";
            } else if (args.length == 3 && name.equals("IIF")) {
                return "CASE WHEN " + condition(args[0], false)
                    + " THEN " + number(args[1])
                    + " WHEN " + condition(args[0], true)
                    + " THEN " + number(args[2]) + " END";
            }
        }
        throw notInSql(exp);
    }

    /**
     * Translates a condition, or its negation.
     *
     * <p>In the result, only comparisons are negated, not AND and OR, because
     * some databases, such as HSQLDB 1.8, have it that NOT (NULL AND FALSE) is
     * NULL and NOT (NULL OR FALSE) is TRUE.
     *
     * @param exp0 Expression
     * @param negated Whether to translate the negation
     * @return SQL, in parentheses
     * @throws NotInSqlException if there is no equivalent
     */
    String condition(Exp exp0, boolean negated) throws NotInSqlException {
        final Exp exp = unwrap(exp0);
        if (exp instanceof ResolvedFunCall) {
            final Exp[] args = ((ResolvedFunCall) exp).getArgs();
            final String name =
                ((ResolvedFunCall) exp).getFunName().toUpperCase();
            if (name.equals("NOT")) {
                return condition(args[0], !negated);
            } else if (name.equals("AND") || name.equals("OR")) {
                return "(" + condition(args[0], negated)
                    + (name.equals("AND") == negated ? " OR " : " AND ")
                    + condition(args[1], negated) + ")";
            } else if (name.equals("ISEMPTY")
                && toMeasure(expand(args[0])) != null)
            {
                final String column = columns.get(toMeasure(expand(args[0])));
                return column == null
                    ? (negated ? "(1 = 0)" : "(1 = 1)")
                    : "(" + column + (negated ? " IS NOT NULL)" : " IS NULL)");
            } else if (ComparisonFunDef.Operator.lookup(name) != null) {
                return (negated ? "(NOT " : "(")
                    + number(args[0]) + " " + name + " " + number(args[1])
                    + ")";
            }
        }
        throw notInSql(exp);
    }

    private String toDouble(String sql) {
        return "CAST(" + sql + " AS "
            + (dialect.getDatabaseProduct() == Dialect.DatabaseProduct.HSQLDB
                ? "DOUBLE" : "DOUBLE PRECISION")
            + ")";
    }
}

// End RankingExpression.java
