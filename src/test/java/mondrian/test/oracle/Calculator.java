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
 *     of no facts has no value, nor has a division by zero, whatever is
 *     divided;
 * <li>a goal is for a month, a category and a city; it is unknown for a day, a
 *     product or a store;
 * <li>a computation has no value if an operand has none; else it is unknown if
 *     an operand is;
 * <li>a set function ignores elements without value, and is unknown if an
 *     element is;
 * <li>a condition that is unknown or has no value holds for no element;
 * <li>a key without value comes last in an order; as an unknown one might come
 *     first, it takes a place, unless there is one for every element;
 * <li>elements that a filter might have kept might come first too, any number
 *     of them, so no other is certain.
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
        /** An operand without value counts as zero. */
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

    /** What an expression is about. */
    static final class Context {
        static final Context ALL =
            new Context(
                Collections.<Dimension, Level>emptyMap(),
                Collections.<Dimension, Set<Integer>>emptyMap());

        /** Level of the members of each dimension, if there are any. */
        private final Map<Dimension, Level> levels;
        /** Keys of each dimension; if there are none, all of them. */
        private final Map<Dimension, Set<Integer>> leaves;

        private Context(
            Map<Dimension, Level> levels,
            Map<Dimension, Set<Integer>> leaves)
        {
            this.levels = levels;
            this.leaves = leaves;
        }

        /** Context of any of several members, which are of the same level. */
        Context with(List<Member> members) {
            if (members.isEmpty()) {
                return this;
            }
            final Set<Integer> union = new TreeSet<Integer>();
            for (Member member : members) {
                union.addAll(member.leaves);
            }
            final Level level = members.get(0).level;
            final Map<Dimension, Level> newLevels =
                new HashMap<Dimension, Level>(levels);
            newLevels.put(level.dimension, level);
            final Map<Dimension, Set<Integer>> newLeaves =
                new HashMap<Dimension, Set<Integer>>(leaves);
            newLeaves.put(level.dimension, union);
            return new Context(newLevels, newLeaves);
        }

        private boolean contains(Fact fact) {
            for (Map.Entry<Dimension, Set<Integer>> entry : leaves.entrySet()) {
                if (!entry.getValue().contains(fact.key(entry.getKey()))) {
                    return false;
                }
            }
            return true;
        }

        private boolean hasGoals() {
            for (Level level : levels.values()) {
                if (level.compareTo(level.dimension.goalLevel()) > 0) {
                    return false;
                }
            }
            return true;
        }

        private boolean contains(Goal goal) {
            for (Map.Entry<Dimension, Set<Integer>> entry : leaves.entrySet()) {
                final Dimension dimension = entry.getKey();
                boolean found = false;
                for (int leaf : entry.getValue()) {
                    found |= dimension.goalLevel().keyOf(leaf)
                        == goal.key(dimension);
                }
                if (!found) {
                    return false;
                }
            }
            return true;
        }
    }

    boolean hasFacts(Context context) {
        return !read(Measure.ROWS, context).isEmpty();
    }

    /** Reads a stored measure. */
    Value read(Measure measure, Context context) {
        return Measure.OF_GOALS.contains(measure)
            ? readGoal(measure, context)
            : readSale(measure, context);
    }

    private Value readGoal(Measure measure, Context context) {
        if (!context.hasGoals()) {
            return Value.UNKNOWN;
        }
        final List<Double> amounts = new ArrayList<Double>();
        for (Goal goal : cube.goals) {
            if (context.contains(goal)) {
                amounts.add(goal.amount);
            }
        }
        return measure == Measure.GOAL
            ? amounts.isEmpty() ? Value.NO_FACTS : Value.of(sum(amounts))
            : amounts.isEmpty()
            ? Value.NO_VALUE
            : Value.of(Collections.max(amounts));
    }

    private Value readSale(Measure measure, Context context) {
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
                ? Value.NO_VALUE
                : Value.of(sum(amounts) / amounts.size());
        case LOWEST:
            return amounts.isEmpty()
                ? Value.NO_VALUE
                : Value.of(Collections.min(amounts));
        case HIGHEST:
            return amounts.isEmpty()
                ? Value.NO_VALUE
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
