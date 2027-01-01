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
 * <p>It also answers as the original engine does, or as if only some of the
 * rules had changed since: see {@link Change}.
 *
 * <p>These are the rules:<ul>
 * <li>a sum or a count of no facts is zero; an average, a minimum or a maximum
 *     of no facts has no value, nor has a division by zero, whatever is
 *     divided;
 * <li>a goal is unknown at a level that is finer than that of the goals, see
 *     {@link SmallCube.Kind};
 * <li>a stored measure of a group of elements is computed from the facts of all
 *     of them: a sum or a count takes a fact that is in two elements into
 *     account twice. An average, a minimum or a maximum does not, so an element
 *     that is in another one makes no difference to it, even if it is unknown;
 * <li>the slicer is a condition: a fact that is in two of its elements counts
 *     once, and an element that is in another one makes no difference;
 * <li>a formula for a group is computed from the measures of the group. A
 *     member that it names replaces those of a slicer in its dimension. A
 *     calculated member for a group is a member of one dimension: a member of
 *     this dimension replaces it as a whole, one of another dimension does not
 *     matter to a group that has members of that dimension;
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
    /**
     * Rules that differ from those of the original engine. Every difference
     * between the two engines has to come from one of them.
     */
    enum Change {
        /**
         * An empty value counts as zero in a comparison, an order, a division
         * or a statistic. In the original engine, a comparison with it is
         * false, it comes before any number, nothing divided by a number is
         * nothing, and a statistic leaves it out.
         */
        EMPTY_IS_ZERO,
        /**
         * An expression is undefined if it reads a measure where it is not
         * known, if it averages nothing or if it divides by zero. In the
         * original engine, it is empty, infinite or not a number.
         */
        UNDEFINED,
        /**
         * Members that have no facts take part in a ranking. In the original
         * engine, a NON EMPTY axis leaves out some of them, or all, before it
         * ranks the others.
         */
        MEMBERS_WITHOUT_FACTS
    }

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
        SLICER_IGNORED,
        /** A group of tuples has all combinations of their members. */
        TUPLES_COMBINED,
        /** A formula is computed for each element of a group, then added up. */
        FORMULA_ADDED_UP,
        /** A fact counts for each element of the slicer that has it. */
        SLICER_ADDED_UP,
        /** The same, but an element that is in another one is left out. */
        OVERLAPS_ADDED_UP
    }

    private final SmallCube cube;
    private final Set<Change> changes;
    private final Mistake mistake;

    /** Creates a calculator that knows the rules. */
    Calculator(SmallCube cube) {
        this(cube, EnumSet.allOf(Change.class));
    }

    /** Creates a calculator that makes a mistake. */
    Calculator(SmallCube cube, Mistake mistake) {
        this(cube, EnumSet.allOf(Change.class), mistake);
    }

    /**
     * Creates a calculator for which only some rules have changed since the
     * original engine.
     */
    Calculator(SmallCube cube, Set<Change> changes) {
        this(cube, changes, Mistake.NONE);
    }

    private Calculator(SmallCube cube, Set<Change> changes, Mistake mistake) {
        this.cube = cube;
        this.changes = changes;
        this.mistake = mistake;
    }

    boolean applies(Change change) {
        return changes.contains(change);
    }

    boolean makes(Mistake mistake) {
        return this.mistake == mistake;
    }

    List<Member> members(Level level) {
        return cube.members(level);
    }

    /** Elements that are looked at together: members, or tuples of members. */
    static final class Group {
        /** Dimension of the member that has the group; null for a slicer. */
        final Dimension owner;
        final List<Dimension> dimensions;
        final List<List<Member>> tuples;

        Group(
            Dimension owner,
            List<Dimension> dimensions,
            List<List<Member>> tuples)
        {
            this.owner = owner;
            this.dimensions = dimensions;
            this.tuples = tuples;
        }

        /** Group of members of one dimension. */
        static Group of(Dimension dimension, List<Member> members) {
            final List<List<Member>> tuples = new ArrayList<List<Member>>();
            for (Member member : members) {
                tuples.add(Collections.singletonList(member));
            }
            return new Group(
                dimension, Collections.singletonList(dimension), tuples);
        }

        /** Whether a group of members of one dimension has all its facts. */
        boolean isWholeDimension(SmallCube cube) {
            final Set<Integer> leaves = new HashSet<Integer>();
            for (List<Member> tuple : tuples) {
                leaves.addAll(tuple.get(0).leaves);
            }
            for (Member member
                : cube.members(dimensions.get(0).levels().get(0)))
            {
                if (!leaves.containsAll(member.leaves)) {
                    return false;
                }
            }
            return true;
        }

        /** What is left if a member of a given dimension is chosen instead. */
        private Group without(Dimension dimension) {
            if (owner == dimension) {
                return null;
            }
            final int i = dimensions.indexOf(dimension);
            if (owner != null || i < 0) {
                return this;
            }
            final List<Dimension> otherDimensions =
                new ArrayList<Dimension>(dimensions);
            otherDimensions.remove(i);
            if (otherDimensions.isEmpty()) {
                return null;
            }
            final Set<List<Member>> remaining =
                new LinkedHashSet<List<Member>>();
            for (List<Member> tuple : tuples) {
                final List<Member> members = new ArrayList<Member>(tuple);
                members.remove(i);
                remaining.add(members);
            }
            return new Group(
                null, otherDimensions, new ArrayList<List<Member>>(remaining));
        }

        /** All combinations of the members of the tuples. */
        Group combined() {
            List<List<Member>> result = new ArrayList<List<Member>>();
            result.add(Collections.<Member>emptyList());
            for (int i = 0; i < dimensions.size(); i++) {
                final Set<Member> members = new LinkedHashSet<Member>();
                for (List<Member> tuple : tuples) {
                    members.add(tuple.get(i));
                }
                final List<List<Member>> longer = new ArrayList<List<Member>>();
                for (List<Member> tuple : result) {
                    for (Member member : members) {
                        final List<Member> list = new ArrayList<Member>(tuple);
                        list.add(member);
                        longer.add(list);
                    }
                }
                result = longer;
            }
            return new Group(owner, dimensions, result);
        }
    }

    /** What an expression is about. */
    static final class Context {
        static final Context ALL =
            new Context(
                Collections.<Dimension, Member>emptyMap(),
                Collections.<Group>emptyList());

        /** Member of each dimension; if there is none, all of them. */
        private final Map<Dimension, Member> members;
        /** Groups, which have no dimension in common. */
        private final List<Group> groups;

        private Context(Map<Dimension, Member> members, List<Group> groups) {
            this.members = members;
            this.groups = groups;
        }

        /** Context in which all members of a dimension are chosen. */
        Context withAll(Dimension dimension) {
            final Map<Dimension, Member> newMembers =
                new EnumMap<Dimension, Member>(Dimension.class);
            newMembers.putAll(members);
            newMembers.remove(dimension);
            final List<Group> newGroups = new ArrayList<Group>();
            for (Group group : groups) {
                final Group remaining = group.without(dimension);
                if (remaining != null) {
                    newGroups.add(remaining);
                }
            }
            return new Context(newMembers, newGroups);
        }

        Context with(Member member) {
            final Context context = withAll(member.level.dimension);
            context.members.put(member.level.dimension, member);
            return context;
        }

        Context with(Group group) {
            // What is chosen in these dimensions matters again if a formula
            // replaces the group.
            final List<Group> newGroups = new ArrayList<Group>(groups);
            newGroups.add(group);
            return new Context(members, newGroups);
        }

        /**
         * The contexts, without groups, whose facts are looked at. Each fact
         * counts for each list that it is in, once.
         *
         * @param mistake Mistake to make
         */
        private List<List<Context>> elements(Mistake mistake) {
            List<List<Context>> elements = new ArrayList<List<Context>>();
            elements.add(
                Collections.singletonList(
                    new Context(members, Collections.<Group>emptyList())));
            for (Group group : groups) {
                final List<List<Context>> list =
                    new ArrayList<List<Context>>();
                for (List<Context> element : elements) {
                    final List<Context> all = new ArrayList<Context>();
                    for (List<Member> tuple : group.tuples) {
                        final List<Context> contexts =
                            new ArrayList<Context>();
                        for (Context context : element) {
                            for (Member member : tuple) {
                                context = context.with(member);
                            }
                            contexts.add(context);
                        }
                        if (group.owner == null
                            && mistake != Mistake.SLICER_ADDED_UP)
                        {
                            all.addAll(contexts);
                        } else {
                            list.add(contexts);
                        }
                    }
                    if (all.isEmpty()) {
                        continue;
                    }
                    final List<Context> remaining = withoutContained(all);
                    if (mistake == Mistake.OVERLAPS_ADDED_UP) {
                        for (Context context : remaining) {
                            list.add(Collections.singletonList(context));
                        }
                    } else {
                        list.add(remaining);
                    }
                }
                elements = list;
            }
            return elements;
        }

        private static List<Context> withoutContained(List<Context> contexts) {
            final List<Context> list = new ArrayList<Context>();
            for (Context context : contexts) {
                boolean contained = false;
                for (Iterator<Context> others = list.iterator();
                    others.hasNext();)
                {
                    final Context other = others.next();
                    if (other.contains(context)) {
                        contained = true;
                    } else if (context.contains(other)) {
                        others.remove();
                    }
                }
                if (!contained) {
                    list.add(context);
                }
            }
            return list;
        }

        private boolean contains(Context context) {
            for (Member member : members.values()) {
                final Member other =
                    context.members.get(member.level.dimension);
                if (other == null
                    || member.level.compareTo(other.level) > 0
                    || !member.leaves.containsAll(other.leaves))
                {
                    return false;
                }
            }
            return true;
        }

        private boolean contains(Fact fact) {
            for (Member member : members.values()) {
                if (!member.leaves.contains(fact.key(member.level.dimension))) {
                    return false;
                }
            }
            return true;
        }

        /** Whether goals are known here. */
        private boolean hasGoals(SmallCube cube) {
            for (Member member : members.values()) {
                if (!cube.hasGoals(member.level)) {
                    return false;
                }
            }
            return true;
        }

        private boolean contains(SmallCube cube, Goal goal) {
            for (Member member : members.values()) {
                final Dimension dimension = member.level.dimension;
                boolean found = false;
                for (int leaf : member.leaves) {
                    found |= cube.goalLevel(dimension).keyOf(leaf)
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
        return hasFacts(Measure.ROWS, context);
    }

    /** Whether a measure has facts, even if its value is not known. */
    boolean hasFacts(Measure measure, Context context) {
        for (List<Context> element : elements(context)) {
            for (Context alternative : element) {
                if (Measure.OF_GOALS.contains(measure)) {
                    for (Goal goal : cube.goals) {
                        if (alternative.hasGoals(cube)
                            && alternative.contains(cube, goal))
                        {
                            return true;
                        }
                    }
                } else {
                    for (Fact fact : cube.facts) {
                        if ((measure == Measure.ROWS || fact.amount != null)
                            && alternative.contains(fact))
                        {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    /** Reads a stored measure. */
    Value read(Measure measure, Context context) {
        final Value value = Measure.OF_GOALS.contains(measure)
            ? readGoal(measure, context)
            : readSale(measure, context);
        return value.isDefined() || applies(Change.UNDEFINED)
            ? value
            : Value.NO_FACTS;
    }

    private Value readGoal(Measure measure, Context context) {
        final List<Double> amounts = new ArrayList<Double>();
        List<List<Context>> elements = elements(context);
        if (measure == Measure.HIGHEST_GOAL) {
            final List<Context> all = new ArrayList<Context>();
            elements.forEach(all::addAll);
            elements = Collections.singletonList(Context.withoutContained(all));
        }
        for (List<Context> element : elements) {
            for (Context alternative : element) {
                if (!alternative.hasGoals(cube)) {
                    return Value.UNKNOWN;
                }
            }
            for (Goal goal : cube.goals) {
                for (Context alternative : element) {
                    if (alternative.contains(cube, goal)) {
                        amounts.add(goal.amount);
                        break;
                    }
                }
            }
        }
        return measure == Measure.GOAL
            ? amounts.isEmpty() ? Value.NO_FACTS : Value.of(sum(amounts))
            : amounts.isEmpty()
            ? Value.NO_VALUE
            : Value.of(Collections.max(amounts));
    }

    private Value readSale(Measure measure, Context context) {
        final List<List<Context>> elements = elements(context);
        int rows = 0;
        final List<Double> amounts = new ArrayList<Double>();
        for (Fact fact : cube.facts) {
            for (List<Context> element : elements) {
                if (contains(element, fact)) {
                    rows++;
                    if (fact.amount != null) {
                        amounts.add(fact.amount);
                    }
                    if (measure == Measure.AVERAGE) {
                        break;
                    }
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

    private List<List<Context>> elements(Context context) {
        return context.elements(mistake);
    }

    private static boolean contains(List<Context> contexts, Fact fact) {
        for (Context context : contexts) {
            if (context.contains(fact)) {
                return true;
            }
        }
        return false;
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
