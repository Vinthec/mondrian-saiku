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
import mondrian.olap.*;
import mondrian.olap.fun.AbstractAggregateFunDef;
import mondrian.olap.fun.AggregateFunDef;
import mondrian.olap.fun.VisualTotalsFunDef.VisualTotalMember;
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
 * the elements make one value; see
 * {@link AggregateFunDef.AggregateCalc#aggregate}.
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
 * have it, such as [USA] and [CA]. See {@link Union}. {@code Aggregate} and
 * {@code VisualTotals} add up a list, as it is.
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

    private final List<RolapCubeHierarchy> hierarchies;
    private final TupleList tuples;
    /** Whether each fact counts once. */
    private final boolean condition;
    /** What has been computed for {@link #evaluate}, by list of elements. */
    private final Map<TupleList, Union> unions =
        new HashMap<TupleList, Union>();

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
        return toMembers(
            evaluator,
            AggregateFunDef.AggregateCalc.optimizeTupleList(
                evaluator, expandVisualTotals(tuples), false),
            types,
            true);
    }

    /**
     * Replaces visual totals by the members that they are totals of, which have
     * the facts.
     */
    private static TupleList expandVisualTotals(TupleList tuples) {
        for (int i = 0; i < tuples.getArity(); i++) {
            for (Member member : tuples.slice(i)) {
                if (member instanceof VisualTotalMember) {
                    return expandVisualTotals(expandVisualTotals(tuples, i));
                }
            }
        }
        return tuples;
    }

    private static TupleList expandVisualTotals(TupleList tuples, int column) {
        final TupleList list = TupleCollections.createList(tuples.getArity());
        for (List<Member> tuple : tuples) {
            final List<Member> members = new ArrayList<Member>();
            RolapResult.processMemberExpr(tuple.get(column), members);
            for (Member member : members) {
                final List<Member> newTuple = new ArrayList<Member>(tuple);
                newTuple.set(column, member);
                list.add(newTuple);
            }
        }
        return list;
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
        final AggregatedSet set =
            new AggregatedSet(hierarchies, tuples, condition);
        for (int i = 0; i < hierarchies.size(); i++) {
            members.add(set.new PositionsMember(i));
        }
        return members;
    }

    /**
     * Returns the position of the measure in the tuples, if they have the same
     * one, and something else; otherwise -1.
     */
    private static int findSingleMeasure(TupleList tuples) {
        for (int i = 0; i < tuples.getArity(); i++) {
            if (tuples.get(i, 0).isMeasure()) {
                return tuples.getArity() > 1
                    && new HashSet<Member>(tuples.slice(i)).size() == 1
                        ? i
                        : -1;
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
        if (!condition) {
            return AggregateFunDef.AggregateCalc.aggregate(
                evaluator, remaining);
        }
        Union union = unions.get(remaining);
        if (union == null) {
            union = new Union(remaining, evaluator);
            unions.put(remaining, union);
        }
        return union.aggregate(evaluator);
    }

    private boolean isPositionOf(RolapMember member) {
        return member instanceof PositionsMember
            && ((PositionsMember) member).getSet() == this;
    }

    /**
     * The facts of any of several elements, each of them once.
     *
     * <p>Two elements may have facts in common: if they are the same; if one of
     * them contains the other, as [USA] does with [CA]; or if each of them has
     * others too, as ([USA], [F]) and ([CA], [All Gender]) have the women of
     * California in common. What two elements have in common is an element,
     * whose members are the lower ones of both. The data member of [Sheri
     * Nowmer] is in [Sheri Nowmer], and has nothing in common with her
     * employees.
     *
     * <p>So a sum is that of the elements, minus that of what they have in
     * common, which is made of the members of the elements too. The other
     * aggregators look at all facts together, or make no difference between once
     * and twice.
     *
     * <p>A calculated member has no facts, only a value, and has them in common
     * with itself only.
     */
    private static final class Union {
        /** Elements that no other one contains. */
        private final TupleList elements;
        /**
         * What a sum adds: the elements, and what has been subtracted too
         * often.
         */
        private final TupleList added;
        /** What a sum subtracts. */
        private final TupleList subtracted;

        Union(TupleList tuples, RolapEvaluator evaluator) {
            final Set<List<Member>> distinctTuples =
                new LinkedHashSet<List<Member>>();
            for (List<Member> tuple : tuples) {
                if (!hasHiddenTotal(tuple, evaluator)) {
                    distinctTuples.add(tuple);
                }
            }
            final List<Integer> columns = findColumnsWithAncestors(tuples);
            if (!columns.isEmpty()) {
                removeContained(distinctTuples, columns);
            }
            elements =
                distinctTuples.size() == tuples.size()
                    ? tuples
                    : toList(tuples.getArity(), distinctTuples);
            if (columns.size() < 2) {
                // If two elements had facts in common, one would contain the
                // other.
                added = elements;
                subtracted = TupleCollections.emptyList(tuples.getArity());
                return;
            }

            // The facts of any of some elements and a new one are those of the
            // former, plus those of the new one, minus those in common. The
            // facts of the former are such a sum already.
            final Map<List<Member>, Integer> counts =
                new LinkedHashMap<List<Member>, Integer>();
            for (List<Member> element : elements) {
                final Map<List<Member>, Integer> newCounts =
                    new LinkedHashMap<List<Member>, Integer>();
                for (Map.Entry<List<Member>, Integer> entry
                    : counts.entrySet())
                {
                    final List<Member> common =
                        intersect(entry.getKey(), element);
                    if (common != null) {
                        add(newCounts, common, -entry.getValue());
                    }
                }
                add(newCounts, element, 1);
                for (Map.Entry<List<Member>, Integer> entry
                    : newCounts.entrySet())
                {
                    add(counts, entry.getKey(), entry.getValue());
                }
            }
            added = TupleCollections.createList(tuples.getArity());
            subtracted = TupleCollections.createList(tuples.getArity());
            for (Map.Entry<List<Member>, Integer> entry : counts.entrySet()) {
                final int count = entry.getValue();
                for (int i = 0; i < Math.abs(count); i++) {
                    (count > 0 ? added : subtracted).add(entry.getKey());
                }
            }
        }

        private static void add(
            Map<List<Member>, Integer> counts,
            List<Member> element,
            int count)
        {
            final Integer oldCount = counts.get(element);
            counts.put(element, oldCount == null ? count : oldCount + count);
        }

        private static TupleList toList(
            int arity, Collection<List<Member>> tuples)
        {
            final TupleList list =
                TupleCollections.createList(arity, tuples.size());
            list.addAll(tuples);
            return list;
        }

        /** Aggregates the current measure for the facts. */
        Object aggregate(RolapEvaluator evaluator) {
            final Aggregator aggregator =
                (Aggregator) evaluator.getProperty(
                    Property.AGGREGATION_TYPE, null);
            if (subtracted.isEmpty()
                || aggregator == RolapAggregator.DistinctCount
                || aggregator == null
                || aggregator.getRollup() != RolapAggregator.Sum)
            {
                return AggregateFunDef.AggregateCalc.aggregate(
                    evaluator, elements);
            }
            final Object sum =
                AggregateFunDef.AggregateCalc.aggregate(evaluator, added);
            final Object common =
                AggregateFunDef.AggregateCalc.aggregate(evaluator, subtracted);
            return Util.isNull(sum) || Util.isNull(common)
                ? sum
                : (Object) (((Number) sum).doubleValue()
                    - ((Number) common).doubleValue());
        }

        /**
         * Returns whether the total of an element is hidden, because the role
         * does not see all of it. It is empty, and so are its parts here.
         */
        private static boolean hasHiddenTotal(
            List<Member> tuple, RolapEvaluator evaluator)
        {
            for (Member member : tuple) {
                if (member instanceof RolapHierarchy.LimitedRollupMember
                    && evaluator.getSchemaReader().getRole()
                        .getAccessDetails(member.getHierarchy())
                        .getRollupPolicy() == Role.RollupPolicy.HIDDEN)
                {
                    return true;
                }
            }
            return false;
        }

        /**
         * Returns the columns that have a member and an ancestor of it. In the
         * others, elements have facts in common only if the members are equal.
         */
        private static List<Integer> findColumnsWithAncestors(TupleList tuples)
        {
            final List<Integer> columns = new ArrayList<Integer>();
            for (int i = 0; i < tuples.getArity(); i++) {
                final Set<Member> members = new HashSet<Member>();
                for (Member member : tuples.slice(i)) {
                    members.add(withoutRole(member));
                }
                for (Member member : members) {
                    if (!Collections.disjoint(getAncestors(member), members)) {
                        columns.add(i);
                        break;
                    }
                }
            }
            return columns;
        }

        /** Removes the elements that another one contains. */
        private static void removeContained(
            Set<List<Member>> tuples, List<Integer> columns)
        {
            final Set<List<Member>> all = new HashSet<List<Member>>();
            for (List<Member> tuple : tuples) {
                all.add(withoutRole(tuple));
            }
            for (Iterator<List<Member>> iterator = tuples.iterator();
                iterator.hasNext();)
            {
                final List<Member> tuple = withoutRole(iterator.next());
                if (isContained(tuple, tuple, columns, all)) {
                    iterator.remove();
                }
            }
        }

        /**
         * Returns whether an element that contains a given one occurs.
         *
         * @param tuple Given element
         * @param other Element that contains it, whose members of the columns
         *     may be replaced by ancestors
         * @param columns Columns
         * @param all Elements that occur
         */
        private static boolean isContained(
            List<Member> tuple,
            List<Member> other,
            List<Integer> columns,
            Set<List<Member>> all)
        {
            if (columns.isEmpty()) {
                return !other.equals(tuple) && all.contains(other);
            }
            final int column = columns.get(0);
            final List<Integer> nextColumns = columns.subList(1, columns.size());
            if (isContained(tuple, other, nextColumns, all)) {
                return true;
            }
            for (Member ancestor : getAncestors(tuple.get(column))) {
                final List<Member> larger = new ArrayList<Member>(other);
                larger.set(column, ancestor);
                if (isContained(tuple, larger, nextColumns, all)) {
                    return true;
                }
            }
            return false;
        }

        /** Returns what two elements have in common, or null. */
        private static List<Member> intersect(
            List<Member> tuple1, List<Member> tuple2)
        {
            final List<Member> members = new ArrayList<Member>();
            for (int i = 0; i < tuple1.size(); i++) {
                final Member member1 = tuple1.get(i);
                final Member member2 = tuple2.get(i);
                if (contains(member2, member1)) {
                    members.add(member1);
                } else if (contains(member1, member2)) {
                    members.add(member2);
                } else {
                    return null;
                }
            }
            return members;
        }

        private static boolean contains(Member member, Member descendant) {
            final Member container = withoutRole(member);
            final Member contained = withoutRole(descendant);
            return container.equals(contained)
                || getAncestors(contained).contains(container);
        }

        /** Returns the members whose facts include those of a given one. */
        private static List<Member> getAncestors(Member member) {
            final List<Member> ancestors = new ArrayList<Member>();
            if (!member.isCalculated() || member.isParentChildLeaf()) {
                for (Member ancestor = member.getParentMember();
                    ancestor != null;
                    ancestor = ancestor.getParentMember())
                {
                    ancestors.add(ancestor);
                }
            }
            return ancestors;
        }

        /** Returns the member that is the parent of its children. */
        private static Member withoutRole(Member member) {
            return member instanceof RolapHierarchy.LimitedRollupMember
                ? ((RolapHierarchy.LimitedRollupMember) member).member
                : member;
        }

        private static List<Member> withoutRole(List<Member> tuple) {
            final List<Member> members = new ArrayList<Member>();
            for (Member member : tuple) {
                members.add(withoutRole(member));
            }
            return members;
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
