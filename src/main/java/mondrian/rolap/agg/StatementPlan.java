/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// Copyright (C) 2026 Spicule
// All Rights Reserved.
*/
package mondrian.rolap.agg;

import mondrian.rolap.*;

import java.util.*;

/**
 * Divides the segments that a query needs among statements, for a database that
 * looks up values in a table ({@link mondrian.spi.Dialect#looksUpValues()}).
 *
 * <p>If each row of a query has other facts, such as those of the year until
 * the day of the row, each row has its own segments. One statement loads all
 * those that only differ in the keys of the facts that count
 * ({@link FactConditions}).
 *
 * <p>This needs measures whose totals of several keys give the total of all of
 * them: sums, counts, smallest and largest values, and averages. A distinct
 * count does not. The database would have to list each value once for each row
 * and key, which takes up to ten times as long as a statement for each row if
 * most facts have a value of their own, and nothing tells in advance how many
 * do. Nor does a measure that counts each value of a key once, or any measure
 * if a bridge table may list a fact several times.
 */
final class StatementPlan {
    /**
     * Largest number of keys that a statement tells apart. The keys of the
     * year until each day are 200,000 in three years, which take 5 MB of SQL.
     */
    private static final int MAX_KEYS = 250000;

    private StatementPlan() {
    }

    /**
     * Returns which segments each statement loads.
     *
     * @param groupingSets Segments of a query, those of each condition apart
     */
    static List<GroupingSetsList> create(List<GroupingSet> groupingSets) {
        final Map<List<?>, List<GroupingSet>> alike =
            new LinkedHashMap<List<?>, List<GroupingSet>>();
        for (GroupingSet groupingSet : groupingSets) {
            alike.computeIfAbsent(
                getKey(groupingSet), key -> new ArrayList<GroupingSet>())
                .add(groupingSet);
        }
        final List<GroupingSetsList> result = new ArrayList<GroupingSetsList>();
        for (List<GroupingSet> list : alike.values()) {
            for (List<GroupingSet> part : divide(list)) {
                if (part.size() == 1) {
                    result.add(new GroupingSetsList(part));
                    continue;
                }
                final List<GroupingSet> added = new ArrayList<GroupingSet>();
                for (GroupingSet groupingSet : part) {
                    added.add(groupingSet.select(StatementPlan::canAddUp));
                }
                result.add(GroupingSetsList.ofConditions(added));
                for (GroupingSet groupingSet : part) {
                    final GroupingSet others =
                        groupingSet.select(segment -> !canAddUp(segment));
                    if (others != null) {
                        result.add(
                            new GroupingSetsList(
                                Collections.singletonList(others)));
                    }
                }
            }
        }
        return result;
    }

    /**
     * Returns what segments must have in common, so that one statement can load
     * them although other facts count: the columns, the measures, and the shape
     * of the condition. If no other segments can be loaded with these, it is
     * something that no others have.
     */
    private static List<?> getKey(GroupingSet groupingSet) {
        final FactCondition condition = groupingSet.getFullCondition();
        final GroupingSet added = groupingSet.select(StatementPlan::canAddUp);
        if (condition == null || added == null || isRepeated(groupingSet)) {
            return Collections.singletonList(groupingSet);
        }
        final List<RolapStar.Measure> measures =
            new ArrayList<RolapStar.Measure>();
        for (Segment segment : added.getSegments()) {
            measures.add(segment.aggMeasure);
        }
        return Arrays.asList(
            Arrays.asList(groupingSet.getColumns()),
            measures,
            FactConditions.Shape.of(condition));
    }

    /**
     * Returns whether the totals of several keys give the total of all of them.
     */
    private static boolean canAddUp(Segment segment) {
        final RolapStar.Measure measure = segment.aggMeasure;
        return !measure.getAggregator().isDistinct()
            && measure.getAggregator().isRollupable()
            && measure.getDistinctKeyColumn() == null;
    }

    /**
     * Returns whether a table that the statement joins may have several rows
     * for a fact.
     */
    private static boolean isRepeated(GroupingSet groupingSet) {
        final Set<RolapStar.Column> columns =
            new HashSet<RolapStar.Column>(
                Arrays.asList(groupingSet.getColumns()));
        groupingSet.getCondition().collectColumns(columns);
        for (RolapStar.Column column : columns) {
            for (RolapSchema.PhysHop hop
                : column.getTable().getPath().hopList)
            {
                if (hop.link != null && hop.link.oneToMany) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Divides segments whose conditions have the same shape, so that no
     * statement has a condition twice, or too many keys.
     */
    private static List<List<GroupingSet>> divide(List<GroupingSet> list) {
        final List<List<GroupingSet>> parts =
            new ArrayList<List<GroupingSet>>();
        final Set<FactCondition> conditions = new HashSet<FactCondition>();
        final Set<FactCondition> factors = new HashSet<FactCondition>();
        List<GroupingSet> part = null;
        int keyCount = 0;
        for (GroupingSet groupingSet : list) {
            final FactCondition condition = groupingSet.getFullCondition();
            if (list.size() == 1 || !conditions.add(condition)) {
                parts.add(Collections.singletonList(groupingSet));
                continue;
            }
            int newKeyCount = getKeyCount(condition, factors);
            if (part == null || keyCount + newKeyCount > MAX_KEYS) {
                part = new ArrayList<GroupingSet>();
                parts.add(part);
                factors.clear();
                keyCount = 0;
                newKeyCount = getKeyCount(condition, factors);
            }
            part.add(groupingSet);
            factors.addAll(condition.getFactors());
            keyCount += newKeyCount;
        }
        return parts;
    }

    /** Returns the number of keys of a condition that others do not have. */
    private static int getKeyCount(
        FactCondition condition, Set<FactCondition> otherFactors)
    {
        int count = 0;
        for (FactCondition factor : condition.getFactors()) {
            if (!otherFactors.contains(factor)) {
                count += factor.getKeyCount();
            }
        }
        return count;
    }
}

// End StatementPlan.java
