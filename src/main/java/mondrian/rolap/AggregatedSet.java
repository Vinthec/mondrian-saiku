/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// Copyright (C) 2026 Spicule
// All Rights Reserved.
*/
package mondrian.rolap;

import mondrian.calc.*;
import mondrian.calc.impl.GenericCalc;
import mondrian.calc.impl.ValueCalc;
import mondrian.olap.*;
import mondrian.olap.fun.AbstractAggregateFunDef;
import mondrian.olap.fun.FunUtil;
import mondrian.olap.type.ScalarType;

import java.util.*;

/**
 * Set of members or tuples that a cell is about as a whole: the argument of
 * {@code Aggregate}, or the positions of a compound slicer.
 *
 * <p>This is the only place that decides when such a set is aggregated: after
 * all formulas have been expanded, whatever their solve order is. The price of
 * drinks and food is their sales divided by their units, not the sum of two
 * prices. As long as there are formulas, the set stands in the context as a
 * member. Then the current measure is a stored one, whose aggregator says how
 * the elements make one value; see {@link #aggregate}.
 *
 * <p>A formula may choose another member, such as the units of all products:
 * <ul>
 *
 * <li>If the set belongs to a calculated member, such as [Product].[Group], it
 * is that member. A formula that chooses another product replaces it, and the
 * set is gone. A formula that chooses another month applies to the set, which
 * is computed for that month: the growth of a year to date compares it with
 * the one of the previous month.
 *
 * <li>A slicer, or a set given with the formula to compute for it, belongs to
 * no member. It is on each of its hierarchies, and the chosen member replaces
 * it on one of them. Of ([Drink], [F]) and ([Food], [F]), all products leave
 * [F], once.</ul>
 *
 * <p>A slicer is a condition: each fact counts once, even if several positions
 * have it, such as [USA] and [CA]. {@code Aggregate} and {@code VisualTotals}
 * add up a list, as it is. {@link FactGroup} tells which facts an element has.
 *
 * <p>If the tuples have different measures, each tuple has its own formula. The
 * aggregator is then that of the default measure.
 */
public final class AggregatedSet {
    /**
     * Solve order of a member that only aggregates others, so that all formulas
     * are expanded first.
     */
    public static final int SOLVE_ORDER = Integer.MIN_VALUE;

    /**
     * Solve order of the set of a calculated member. It comes before the
     * others, because its tuples may replace the members of other hierarchies.
     */
    private static final int CALCULATED_SOLVE_ORDER = SOLVE_ORDER + 1;

    /** The current measure, in the current context. */
    private static final Calc VALUE_CALC =
        new ValueCalc(new DummyExp(new ScalarType()));

    private final List<RolapCubeHierarchy> hierarchies;
    private final TupleList tuples;
    /** Whether each fact counts once. */
    private final boolean condition;

    private AggregatedSet(
        List<RolapCubeHierarchy> hierarchies,
        TupleList tuples,
        boolean condition)
    {
        this.hierarchies = hierarchies;
        this.tuples = tuples;
        this.condition = condition;
    }

    /** Returns whether a calculation aggregates, and is not a formula. */
    static boolean isAggregation(RolapCalculation calculation) {
        return calculation.getSolveOrder() <= CALCULATED_SOLVE_ORDER;
    }

    /**
     * Returns whether a member of the context only tells on which hierarchy
     * there is a set, such as that of a slicer. It has no formula that could
     * put members of other hierarchies in the context.
     */
    public static boolean isPositionOfSet(Member member) {
        return member instanceof PositionsMember;
    }

    /**
     * Puts a set in the context, to be aggregated when there are no formulas
     * left.
     *
     * @param evaluator Evaluator
     * @param listCalc Expression for the members or tuples
     * @param aggregateCalc Expression that aggregates the current measure for
     *     them
     * @param types Hierarchies of the set, according to its type
     */
    public static void setContext(
        RolapEvaluator evaluator,
        ListCalc listCalc,
        Calc aggregateCalc,
        List<Hierarchy> types)
    {
        final RolapMember expanding = (RolapMember) evaluator.getExpanding();
        if (expanding != null && !expanding.isMeasure()) {
            evaluator.setContext(
                new CalculatedSetMember(
                    expanding,
                    evaluator.getContext(expanding.getHierarchy()),
                    aggregateCalc));
        } else {
            evaluator.setContext(
                toMembers(
                    evaluator,
                    AbstractAggregateFunDef.evaluateList(listCalc, evaluator),
                    types,
                    false));
        }
    }

    /**
     * Returns the members that put the condition of a compound slicer in the
     * context.
     *
     * @param evaluator Evaluator
     * @param tuples Positions of the slicer
     * @param types Hierarchies of the slicer, according to its type
     * @return Members, of different hierarchies
     */
    static List<Member> toCondition(
        RolapEvaluator evaluator,
        TupleList tuples,
        List<Hierarchy> types)
    {
        return toMembers(evaluator, tuples, types, true);
    }

    /**
     * Returns the members that put a set, which belongs to no calculated
     * member, in the context.
     *
     * @param evaluator Evaluator
     * @param tuples Members or tuples
     * @param types Hierarchies of the set, according to its type, which may not
     *     know them
     * @param condition Whether each fact counts once
     * @return Members, of different hierarchies
     */
    private static List<Member> toMembers(
        RolapEvaluator evaluator,
        TupleList tuples,
        List<Hierarchy> types,
        boolean condition)
    {
        // Two sets are equal if their elements are, and a visual total equals
        // the member that it is a total of.
        tuples = FactGroup.expand(tuples, evaluator.getSchemaReader());
        final List<Member> members = new ArrayList<Member>();
        final List<RolapCubeHierarchy> hierarchies =
            new ArrayList<RolapCubeHierarchy>();
        if (tuples.isEmpty()) {
            for (Hierarchy hierarchy : types) {
                if (hierarchy instanceof RolapCubeHierarchy) {
                    hierarchies.add((RolapCubeHierarchy) hierarchy);
                }
            }
            if (hierarchies.isEmpty()) {
                hierarchies.add(evaluator.getMembers()[0].getHierarchy());
            }
        } else {
            for (Member member : tuples.get(0)) {
                hierarchies.add(((RolapMember) member).getHierarchy());
            }
            final int measureColumn = findSingleMeasure(tuples);
            if (measureColumn >= 0) {
                members.add(tuples.get(measureColumn, 0));
                hierarchies.remove(measureColumn);
                tuples = withoutColumn(tuples, measureColumn);
            }
        }
        members.addAll(
            new AggregatedSet(hierarchies, tuples, condition).toMembers());
        return members;
    }

    /** Returns the members that put this set in the context. */
    private List<Member> toMembers() {
        final List<Member> members = new ArrayList<Member>();
        for (int i = 0; i < hierarchies.size(); i++) {
            members.add(new PositionsMember(i));
        }
        return members;
    }

    /**
     * Returns the position of the measure in the tuples, if they have the same
     * one, and something else; otherwise -1.
     */
    private static int findSingleMeasure(TupleList tuples) {
        final int column = findMeasure(tuples);
        return column >= 0
            && tuples.getArity() > 1
            && new HashSet<Member>(tuples.slice(column)).size() == 1
                ? column
                : -1;
    }

    /** Returns the position of the measures in the tuples, or -1. */
    private static int findMeasure(TupleList tuples) {
        for (int i = 0; i < tuples.getArity() && !tuples.isEmpty(); i++) {
            if (tuples.get(i, 0).isMeasure()) {
                return i;
            }
        }
        return -1;
    }

    private static TupleList withoutColumn(TupleList tuples, int column) {
        final List<Integer> columns = new ArrayList<Integer>();
        for (int i = 0; i < tuples.getArity(); i++) {
            if (i != column) {
                columns.add(i);
            }
        }
        return project(tuples, columns);
    }

    private static TupleList project(TupleList tuples, List<Integer> columns) {
        final int[] array = new int[columns.size()];
        for (int i = 0; i < array.length; i++) {
            array[i] = columns.get(i);
        }
        return tuples.project(array);
    }

    /**
     * Aggregates the current measure for what formulas have left of the set.
     *
     * @param evaluator Evaluator, whose context has the set
     * @param column Hierarchy in which the set has been replaced already, in
     *     order to expand it
     * @return Value
     */
    private Object evaluate(RolapEvaluator evaluator, int column) {
        final List<Integer> columns = new ArrayList<Integer>();
        for (int i = 0; i < hierarchies.size(); i++) {
            final RolapCubeHierarchy hierarchy = hierarchies.get(i);
            if (i == column) {
                columns.add(i);
            } else if (isPositionOf(evaluator.getContext(hierarchy))) {
                columns.add(i);
                evaluator.setContext(
                    evaluator.root.defaultMembers[
                        hierarchy.getOrdinalInCube()]);
            }
        }
        TupleList remaining = tuples;
        if (columns.size() < hierarchies.size()) {
            final Set<List<Member>> distinctTuples =
                new LinkedHashSet<List<Member>>(project(tuples, columns));
            remaining =
                TupleCollections.createList(
                    columns.size(), distinctTuples.size());
            remaining.addAll(distinctTuples);
        }
        remaining =
            AbstractAggregateFunDef.processUnrelatedDimensions(
                remaining, evaluator);
        return aggregate(evaluator, remaining, condition);
    }

    private boolean isPositionOf(RolapMember member) {
        return member instanceof PositionsMember
            && ((PositionsMember) member).getSet() == this;
    }

    /**
     * Aggregates the current measure, which is a stored one, for the elements
     * of a list, according to its aggregator.
     *
     * <p>The facts of the elements are looked at together, by one condition.
     * Only a sum or a count makes a difference between a fact that one element
     * has and a fact that two elements have. If it has to count for each of
     * them, there are several conditions, and their values are added.
     *
     * @param evaluator Evaluation context
     * @param tuples List of members or tuples
     * @param condition Whether each fact counts once, whatever the aggregator
     * @return Aggregated result
     */
    public static Object aggregate(
        RolapEvaluator evaluator, TupleList tuples, boolean condition)
    {
        final Aggregator aggregator =
            (Aggregator) evaluator.getProperty(Property.AGGREGATION_TYPE, null);
        if (aggregator == null) {
            throw FunUtil.newEvalException(
                null,
                "Could not find an aggregator in the current evaluation"
                + " context");
        }
        final Aggregator rollup = aggregator.getRollup();
        if (rollup == null) {
            throw FunUtil.newEvalException(
                null,
                "Don't know how to rollup aggregator '" + aggregator + "'");
        }
        final TupleList elements =
            FactGroup.expand(tuples, evaluator.getSchemaReader());
        if (FactGroup.hasHiddenTotal(elements)) {
            evaluator.setUndefined(Undefined.UNKNOWN);
            return null;
        }
        final boolean needsFacts =
            aggregator == RolapAggregator.DistinctCount
            || aggregator == RolapAggregator.Avg;
        final boolean adds = !needsFacts && rollup == RolapAggregator.Sum;
        final Parts parts =
            evaluator.root.aggregatedParts.computeIfAbsent(
                Arrays.asList(elements, condition, adds),
                key -> new Parts(elements, condition, adds));
        final int savepoint = evaluator.savepoint();
        try {
            evaluator.setNonEmpty(false);
            if (parts.group != null) {
                return evaluator.pushAggregation(parts.group)
                    .evaluateCurrent();
            }
            if (needsFacts && findMeasure(elements) < 0) {
                checkHaveFacts(evaluator, elements, aggregator);
            }
            return rollup.aggregate(evaluator, parts.values, VALUE_CALC);
        } finally {
            evaluator.restore(savepoint);
        }
    }

    /** Checks that all elements have facts, which a calculated member has not. */
    private static void checkHaveFacts(
        RolapEvaluator evaluator, TupleList elements, Aggregator aggregator)
    {
        for (List<Member> element : elements) {
            for (Member member : element) {
                if (!FactGroup.hasFacts(member)) {
                    throw FunUtil.newEvalException(
                        null,
                        "Can not aggregate measure '"
                        + evaluator.getMembers()[0].getUniqueName()
                        + "' over calculated member '" + member.getUniqueName()
                        + "': its aggregator '" + aggregator
                        + "' needs the facts of each member");
                }
            }
        }
    }

    /** What makes the value of a list of elements. */
    static final class Parts {
        /** Group whose value it is, or null. */
        final FactGroup group;
        /** Members or tuples whose values make it, if there is no group. */
        final TupleList values;

        /**
         * Creates Parts.
         *
         * @param elements Elements, without totals
         * @param condition Whether each fact counts once
         * @param adds Whether the current measure is a sum
         */
        Parts(TupleList elements, boolean condition, boolean adds) {
            final int measureColumn = findMeasure(elements);
            if (measureColumn >= 0) {
                group = null;
                values = splitByMeasure(elements, measureColumn, condition);
                return;
            }
            final TupleList facts =
                TupleCollections.createList(elements.getArity());
            final TupleList others =
                TupleCollections.createList(elements.getArity());
            for (List<Member> element : elements) {
                (FactGroup.hasFacts(element) ? facts : others).add(element);
            }
            final List<FactGroup> groups =
                condition ? FactGroup.union(facts)
                : adds ? FactGroup.split(facts)
                : FactGroup.all(facts);
            if (others.isEmpty() && groups.size() == 1) {
                group = groups.get(0);
                values = null;
                return;
            }
            group = null;
            values = TupleCollections.createList(elements.getArity());
            for (FactGroup g : groups) {
                values.add(toMembers(g.getElements(), true));
            }
            values.addAll(
                condition ? new LinkedHashSet<List<Member>>(others) : others);
        }

        /** Returns, for each measure, a tuple of it and the set it is for. */
        private static TupleList splitByMeasure(
            TupleList elements, int column, boolean condition)
        {
            final Map<Member, TupleList> elementsByMeasure =
                new LinkedHashMap<Member, TupleList>();
            for (List<Member> element : elements) {
                elementsByMeasure.computeIfAbsent(
                    element.get(column),
                    m -> TupleCollections.createList(elements.getArity()))
                    .add(element);
            }
            final TupleList values =
                TupleCollections.createList(elements.getArity());
            for (Map.Entry<Member, TupleList> entry
                : elementsByMeasure.entrySet())
            {
                if (elements.getArity() == 1) {
                    values.addAll(
                        condition
                            ? entry.getValue().subList(0, 1)
                            : entry.getValue());
                    continue;
                }
                final List<Member> members =
                    toMembers(
                        withoutColumn(entry.getValue(), column), condition);
                members.add(column, entry.getKey());
                values.add(members);
            }
            return values;
        }

        private static List<Member> toMembers(
            TupleList elements, boolean condition)
        {
            final List<RolapCubeHierarchy> hierarchies =
                new ArrayList<RolapCubeHierarchy>();
            for (Member member : elements.get(0)) {
                hierarchies.add(((RolapMember) member).getHierarchy());
            }
            return new AggregatedSet(hierarchies, elements, condition)
                .toMembers();
        }
    }

    /** Member that stands for a set. No condition in SQL stands for it. */
    private abstract static class SetMember
        extends DelegatingRolapMember
        implements RolapMeasure
    {
        SetMember(RolapMember member) {
            super(member);
        }

        @Override
        public boolean isCalculated() {
            return true;
        }

        @Override
        public boolean isEvaluated() {
            return true;
        }

        @Override
        public boolean isCalculatedInQuery() {
            return false;
        }

        @Override
        public boolean containsAggregateFunction() {
            return true;
        }

        @Override
        public Exp getExpression() {
            return new DummyExp(new ScalarType());
        }
    }

    /**
     * The set of a calculated member, which waits for the formulas. To
     * functions that look at the current member, it is that member.
     */
    private static final class CalculatedSetMember extends SetMember {
        private final RolapMember context;
        private final Calc calc;

        /**
         * Creates a CalculatedSetMember.
         *
         * @param member Calculated member
         * @param context Member that it is evaluated for
         * @param calc Expression that aggregates the current measure
         */
        CalculatedSetMember(
            RolapMember member,
            RolapMember context,
            Calc calc)
        {
            super(member);
            this.context = context;
            this.calc = calc;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof CalculatedSetMember
                && calc == ((CalculatedSetMember) o).calc
                && member.equals(((CalculatedSetMember) o).member)
                && context.equals(((CalculatedSetMember) o).context);
        }

        @Override
        public int hashCode() {
            return 31 * member.hashCode() + context.hashCode();
        }

        @Override
        public int getSolveOrder() {
            return CALCULATED_SOLVE_ORDER;
        }

        @Override
        public void setContextIn(RolapEvaluator evaluator) {
            evaluator.setContext(context);
            evaluator.setExpanding(this);
        }

        @Override
        public Calc getCompiledExpression(RolapEvaluatorRoot root) {
            return calc;
        }

        public RolapResult.ValueFormatter getFormatter() {
            return null;
        }
    }

    /**
     * A set that belongs to no calculated member, on one of its hierarchies. To
     * functions that look at the current member, it is the 'all' member.
     */
    private final class PositionsMember extends SetMember {
        private final int column;
        private final int hashCode;

        PositionsMember(int column) {
            super(hierarchies.get(column).getAllMember());
            this.column = column;
            this.hashCode = 31 * tuples.hashCode() + column;
        }

        private AggregatedSet getSet() {
            return AggregatedSet.this;
        }

        @Override
        public boolean equals(Object o) {
            return o == this
                || o instanceof PositionsMember
                && column == ((PositionsMember) o).column
                && condition == ((PositionsMember) o).getSet().condition
                && hashCode == ((PositionsMember) o).hashCode
                && tuples.equals(((PositionsMember) o).getSet().tuples);
        }

        @Override
        public int hashCode() {
            return hashCode;
        }

        @Override
        public int getSolveOrder() {
            return SOLVE_ORDER;
        }

        @Override
        public Calc getCompiledExpression(RolapEvaluatorRoot root) {
            return new GenericCalc(getExpression()) {
                public Object evaluate(Evaluator evaluator) {
                    return AggregatedSet.this.evaluate(
                        (RolapEvaluator) evaluator, column);
                }
            };
        }

        public RolapResult.ValueFormatter getFormatter() {
            return isMeasure() && !tuples.isEmpty()
                ? ((RolapMeasure) tuples.get(column, 0)).getFormatter()
                : null;
        }
    }
}

// End AggregatedSet.java
