/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// All Rights Reserved.
*/
package mondrian.test.oracle;

import mondrian.test.oracle.SmallCube.*;

import java.util.*;

/**
 * Answers a question by reading all facts for every value. It knows nothing of
 * the engine: neither its code, nor SQL, nor the way it loads cells.
 *
 * <p>These are the rules:<ul>
 * <li>a sum or a count of no facts is zero; an average, a minimum or a maximum
 *     of no facts is undefined, and so is a division by zero;
 * <li>a computation with an undefined operand is undefined;
 * <li>a set function ignores undefined elements;
 * <li>an undefined condition holds for no element, and comes last in an order.
 * </ul>
 */
final class Calculator {
    /** Mistake to make on purpose, to check that a test would notice it. */
    enum Mistake {
        NONE,
        /** An average of a set leaves out the elements that have no facts. */
        NO_FACTS_SKIPPED,
        /** A list contains only members that have facts. */
        MEMBERS_WITHOUT_FACTS_LEFT_OUT,
        /** An undefined operand counts as zero. */
        UNDEFINED_IS_ZERO,
        /** The members of the slicer are not taken into account. */
        SLICER_IGNORED
    }

    private final SmallCube cube;
    private final Mistake mistake;

    Calculator(SmallCube cube, Mistake mistake) {
        this.cube = cube;
        this.mistake = mistake;
    }

    boolean makes(Mistake mistake) {
        return this.mistake == mistake;
    }

    List<Member> members(Level level) {
        return cube.members(level);
    }

    /** Days and products that an expression is about; null means all. */
    static final class Context {
        static final Context ALL = new Context(null, null);

        private final Set<Integer> days;
        private final Set<Integer> products;

        private Context(Set<Integer> days, Set<Integer> products) {
            this.days = days;
            this.products = products;
        }

        /** Context of any of several members, which are of the same level. */
        Context with(List<Member> members) {
            final Set<Integer> leaves = new TreeSet<Integer>();
            for (Member member : members) {
                leaves.addAll(member.leaves);
            }
            return members.isEmpty()
                ? this
                : members.get(0).level.isTime()
                ? new Context(leaves, products)
                : new Context(days, leaves);
        }

        private boolean contains(Fact fact) {
            return (days == null || days.contains(fact.day))
                && (products == null || products.contains(fact.product));
        }
    }

    boolean hasFacts(Context context) {
        return !read(Measure.ROWS, context).isEmpty();
    }

    /** Reads a stored measure. */
    Value read(Measure measure, Context context) {
        int rows = 0;
        final List<Double> amounts = new ArrayList<Double>();
        for (Fact fact : cube.facts) {
            if (context.contains(fact)) {
                rows++;
                if (fact.amount != null) {
                    amounts.add(fact.amount);
                }
            }
        }
        switch (measure) {
        case ROWS:
            return rows == 0 ? Value.NO_FACTS : Value.of(rows);
        case SALES:
            return amounts.isEmpty()
                ? Value.NO_FACTS
                : Value.of(sum(amounts));
        case AVERAGE:
            return amounts.isEmpty()
                ? Value.UNDEFINED
                : Value.of(sum(amounts) / amounts.size());
        case LOWEST:
            return amounts.isEmpty()
                ? Value.UNDEFINED
                : Value.of(Collections.min(amounts));
        case HIGHEST:
            return amounts.isEmpty()
                ? Value.UNDEFINED
                : Value.of(Collections.max(amounts));
        default:
            throw new AssertionError(measure);
        }
    }

    static double sum(List<Double> numbers) {
        double sum = 0;
        for (double number : numbers) {
            sum += number;
        }
        return sum;
    }
}

// End Calculator.java
