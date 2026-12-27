/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
*/
package mondrian.olap.fun;

import mondrian.olap.*;

import java.util.Comparator;

/**
 * Compares sort keys obtained by
 * {@link FunUtil#evaluateApart(mondrian.calc.Calc, Evaluator)}, for all
 * functions that sort by value: <code>Order</code>, <code>TopCount</code>,
 * <code>Rank</code> and so on.
 *
 * <p>Like {@link FunUtil#compareValues(Object, Object)}, with two exceptions.
 *
 * <p>Undefined values come last, whether the order is ascending or descending:
 * an undefined value has no rank, and must not precede one that has.
 *
 * <p>If {@link MondrianProperties#DistinguishUndefinedCells} is set, an empty
 * value counts as zero or as the empty string, as it does in a comparison. So
 * it comes after negative values and before positive ones, and ties with zero:
 * whatever breaks a tie applies, and both have the same rank.
 */
class SortKeyComparator implements Comparator<Object> {
    private final boolean desc;
    private final boolean emptyCounts = ComparisonFunDef.isEmptyCounted();

    /**
     * Creates a SortKeyComparator.
     *
     * @param desc Whether to sort descending
     */
    SortKeyComparator(boolean desc) {
        this.desc = desc;
    }

    public int compare(Object value0, Object value1) {
        final boolean undefined0 = value0 instanceof Undefined;
        final boolean undefined1 = value1 instanceof Undefined;
        if (undefined0 || undefined1) {
            return Boolean.compare(undefined0, undefined1);
        }
        final Object v0 =
            emptyCounts
                ? ComparisonFunDef.countEmpty(value0, value1)
                : value0;
        final Object v1 =
            emptyCounts
                ? ComparisonFunDef.countEmpty(value1, value0)
                : value1;
        return desc
            ? FunUtil.compareValues(v1, v0)
            : FunUtil.compareValues(v0, v1);
    }
}

// End SortKeyComparator.java
