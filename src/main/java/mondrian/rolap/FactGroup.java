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

import mondrian.calc.TupleCollections;
import mondrian.calc.TupleList;
import mondrian.olap.*;
import mondrian.olap.fun.VisualTotalsFunDef.VisualTotalMember;
import mondrian.rolap.agg.FactCondition;

import java.util.*;

/**
 * Elements, which are members or tuples, whose facts make one value. A fact
 * counts once, even if several elements have it.
 *
 * <p>This is the only place that tells which facts an element has, and which
 * elements have facts in common. A total stands for its parts, so
 * {@link #expand} comes first:
 *
 * <ul>
 * <li>A visual total is the members that it is a total of.
 * <li>A member that a role sees in part is its visible children, if the rollup
 * policy is 'partial'. If it is 'hidden', the total is not told.
 * </ul>
 *
 * <p>What is left are the members of the hierarchy. One of them contains the
 * other if it is an ancestor. The parent of a data member is its member, so a
 * manager contains the manager alone.
 */
final class FactGroup {
    /**
     * Largest number of comparisons in the condition of an SQL statement. A
     * list of values of one column is a single one, but tuples that are not
     * all combinations of some members may need one for each member. See
     * {@link FactCondition#getComparisonCount}.
     */
    static final int MAX_COMPARISONS = 1000;

    private final TupleList elements;
    private final Map<RolapMeasureGroup, FactCondition> conditions =
        new HashMap<RolapMeasureGroup, FactCondition>();

    private FactGroup(TupleList elements) {
        this.elements = elements;
    }

    /** Returns the elements, which are not empty. */
    TupleList getElements() {
        return elements;
    }

    /** Returns which facts of a measure group the elements have. */
    FactCondition getCondition(RolapMeasureGroup measureGroup) {
        return conditions.computeIfAbsent(measureGroup, this::createCondition);
    }

    private FactCondition createCondition(RolapMeasureGroup measureGroup) {
        final Map<Member, FactCondition> memberConditions =
            new HashMap<Member, FactCondition>();
        for (int i = 0; i < elements.getArity(); i++) {
            for (Member member : elements.slice(i)) {
                memberConditions.computeIfAbsent(
                    member,
                    m -> createCondition((RolapMember) m, measureGroup));
            }
        }
        final List<List<FactCondition>> rows =
            new ArrayList<List<FactCondition>>(elements.size());
        for (List<Member> element : elements) {
            final List<FactCondition> row =
                new ArrayList<FactCondition>(element.size());
            for (Member member : element) {
                row.add(memberConditions.get(member));
            }
            rows.add(row);
        }
        final FactCondition condition = FactCondition.anyRow(rows);
        if (condition.getComparisonCount() > MAX_COMPARISONS) {
            throw Util.newError(
                "Can not aggregate " + elements.size() + " elements: they need "
                + condition.getComparisonCount()
                + " comparisons in SQL, and the limit is " + MAX_COMPARISONS
                + ". Tuples that are all combinations of some members have no"
                + " limit.");
        }
        return condition;
    }

    /**
     * Returns the columns of the key of a level, or null if the facts of a
     * measure group do not have the level.
     */
    private static List<RolapStar.Column> findKeyColumns(
        RolapCubeLevel level, RolapMeasureGroup measureGroup)
    {
        final List<RolapStar.Column> columns =
            new ArrayList<RolapStar.Column>();
        for (RolapSchema.PhysColumn column : level.attribute.getKeyList()) {
            final RolapStar.Column starColumn =
                measureGroup.getRolapStarColumn(level.cubeDimension, column);
            if (starColumn == null) {
                return null;
            }
            columns.add(starColumn);
        }
        return columns;
    }

    /**
     * Returns which facts of a measure group a member has. The member is not
     * calculated.
     */
    static FactCondition createCondition(
        RolapMember member, RolapMeasureGroup measureGroup)
    {
        if (member.isNull()) {
            return FactCondition.NONE;
        }
        if (member.isAll()
            || member.getDimension().hanger
            || member
            instanceof RestrictedMemberReader.MultiCardinalityDefaultMember)
        {
            return FactCondition.ALL;
        }
        // A member of a parent-child hierarchy has the facts of all members
        // below it. A closure table lists them, if there is one. A data member
        // has its own.
        final RolapCubeLevel peer = member.getLevel().getClosedPeer();
        final RolapCubeLevel level =
            hasMembersBelow(member) && peer != null ? peer : member.getLevel();
        final List<RolapStar.Column> columns =
            findKeyColumns(level, measureGroup);
        if (columns == null) {
            // The facts do not have the dimension. They belong to all of it, or
            // to its default member if it has no 'all' member.
            final RolapCubeHierarchy hierarchy = member.getHierarchy();
            return !hierarchy.hasAll()
                && member.equals(hierarchy.getDefaultMember())
                ? FactCondition.ALL
                : FactCondition.NONE;
        }
        if (level == peer) {
            return FactCondition.ofListed(
                Util.only(columns), Util.only(member.getKeyAsList()));
        }
        final List<RolapMember> members = new ArrayList<RolapMember>();
        members.add(member);
        if (hasMembersBelow(member)) {
            final MemberReader reader = member.getHierarchy().getMemberReader();
            for (int i = 0; i < members.size(); i++) {
                reader.getMemberChildren(members.get(i), members);
            }
        }
        final List<FactCondition> conditions = new ArrayList<FactCondition>();
        for (RolapMember m : members) {
            conditions.add(FactCondition.ofKey(columns, m.getKeyAsList()));
        }
        return FactCondition.or(conditions);
    }

    private static boolean hasMembersBelow(RolapMember member) {
        return member.getLevel().isParentChild()
            && member.getDataMember() != null;
    }

    /**
     * Returns whether the condition of a member lists all members below it,
     * because no closure table does.
     */
    static boolean listsMembersBelow(RolapMember member) {
        return hasMembersBelow(member)
            && !member.getLevel().hasClosedPeer();
    }

    /**
     * Replaces totals by their parts. What is left are members of the
     * hierarchy, calculated members, and hidden totals.
     *
     * @param tuples Members or tuples
     * @param reader Schema reader of the role
     * @return Tuples without totals that have known parts, each part as often
     *     as it occurs
     */
    static TupleList expand(TupleList tuples, SchemaReader reader) {
        TupleList result = tuples;
        for (int i = 0; i < tuples.getArity(); i++) {
            result = expand(result, i, reader);
        }
        return result;
    }

    private static TupleList expand(
        TupleList tuples, int column, SchemaReader reader)
    {
        boolean hasTotals = false;
        for (Member member : tuples.slice(column)) {
            if (isTotal(member)) {
                hasTotals = true;
                break;
            }
        }
        if (!hasTotals) {
            return tuples;
        }
        final TupleList list = TupleCollections.createList(tuples.getArity());
        for (List<Member> tuple : tuples) {
            final List<Member> parts = new ArrayList<Member>();
            addParts(tuple.get(column), reader, parts);
            for (Member part : parts) {
                final List<Member> newTuple = new ArrayList<Member>(tuple);
                newTuple.set(column, part);
                list.add(newTuple);
            }
        }
        return list;
    }

    private static boolean isTotal(Member member) {
        return member instanceof VisualTotalMember
            || member instanceof RolapHierarchy.LimitedRollupMember
            && !isHiddenTotal(member);
    }

    private static boolean isHiddenTotal(Member member) {
        return member instanceof RolapHierarchy.LimitedRollupMember
            && ((RolapHierarchy.LimitedRollupMember) member).isTotalHidden();
    }

    private static void addParts(
        Member member, SchemaReader reader, List<Member> parts)
    {
        if (!isTotal(member)) {
            parts.add(member);
            return;
        }
        final List<Member> members =
            member instanceof VisualTotalMember
                ? ((VisualTotalMember) member).getParts()
                : reader.getMemberChildren(member);
        for (Member part : members) {
            addParts(part, reader, parts);
        }
    }

    /** Returns whether a list has a total that the role may not see. */
    static boolean hasHiddenTotal(TupleList tuples) {
        for (List<Member> tuple : tuples) {
            for (Member member : tuple) {
                if (isHiddenTotal(member)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Returns whether an element has facts. A calculated member has none, only
     * a value.
     */
    static boolean hasFacts(List<Member> element) {
        for (Member member : element) {
            if (!hasFacts(member)) {
                return false;
            }
        }
        return true;
    }

    static boolean hasFacts(Member member) {
        return !member.isCalculated() || member.isParentChildLeaf();
    }

    /**
     * Creates the group of some elements that have facts. It leaves out those
     * that another one contains: if the facts of a year are known, and those of
     * one of its days are not, they still are for both.
     *
     * @param elements Elements
     * @return Group, or an empty list if there are no elements
     */
    static List<FactGroup> union(TupleList elements) {
        if (elements.isEmpty()) {
            return Collections.emptyList();
        }
        final Set<List<Member>> all =
            new LinkedHashSet<List<Member>>(elements);
        final List<Integer> columns = findColumnsWithAncestors(elements);
        final TupleList largest =
            TupleCollections.createList(elements.getArity());
        for (List<Member> element : all) {
            if (columns.isEmpty()
                || !isContained(element, element, columns, all))
            {
                largest.add(element);
            }
        }
        return Collections.singletonList(new FactGroup(largest));
    }

    /**
     * Creates the group of all of some elements that have facts.
     *
     * @param elements Elements
     * @return Group, or an empty list if there are no elements
     */
    static List<FactGroup> all(TupleList elements) {
        return elements.isEmpty()
            ? Collections.<FactGroup>emptyList()
            : Collections.singletonList(new FactGroup(elements));
    }

    /**
     * Creates groups of some elements that have facts, such that no two
     * elements of a group have facts in common. So a fact is in as many groups
     * as there are elements that have it.
     *
     * @param elements Elements
     * @return Groups, as few as it takes
     */
    static List<FactGroup> split(TupleList elements) {
        final List<Integer> columns = findColumnsWithAncestors(elements);
        final List<TupleList> layers = new ArrayList<TupleList>();
        final List<OverlapIndex> indexes = new ArrayList<OverlapIndex>();
        for (List<Member> element : elements) {
            final List<Integer> depths = getDepths(element, columns);
            int layer = 0;
            while (layer < layers.size()
                && indexes.get(layer).overlaps(element, depths))
            {
                ++layer;
            }
            if (layer == layers.size()) {
                layers.add(TupleCollections.createList(elements.getArity()));
                indexes.add(new OverlapIndex());
            }
            layers.get(layer).add(element);
            indexes.get(layer).add(element, depths);
        }
        final List<FactGroup> groups = new ArrayList<FactGroup>();
        for (TupleList layer : layers) {
            groups.add(new FactGroup(layer));
        }
        return groups;
    }

    /**
     * Returns how many ancestors the members of an element have. In a column
     * where only equal members have facts in common, it is 0.
     *
     * @param element Element
     * @param columns Columns that have a member and an ancestor of it
     */
    private static List<Integer> getDepths(
        List<Member> element, List<Integer> columns)
    {
        final Integer[] depths = new Integer[element.size()];
        Arrays.fill(depths, 0);
        for (int column : columns) {
            for (Member ancestor = element.get(column).getParentMember();
                ancestor != null;
                ancestor = ancestor.getParentMember())
            {
                ++depths[column];
            }
        }
        return Arrays.asList(depths);
    }

    /**
     * Elements, to tell whether any of them has facts in common with another
     * element: in each column, the members are the same, or one is an ancestor
     * of the other. That is, both are the same element once their members are
     * replaced by the ancestors at the smaller of their depths.
     *
     * <p>The elements of a list have few different depths. They are only kept
     * at those that are compared: all combinations of the ancestors of an
     * element would be too many for a long list.
     */
    private static final class OverlapIndex {
        /**
         * By the depths of elements, these elements at each of the depths where
         * they are compared, their own included.
         */
        private final Map<List<Integer>, Map<List<Integer>, Set<List<Member>>>>
            elementsByDepths =
            new HashMap<List<Integer>,
                Map<List<Integer>, Set<List<Member>>>>();

        void add(List<Member> element, List<Integer> depths) {
            final Map<List<Integer>, Set<List<Member>>> elements =
                elementsByDepths.computeIfAbsent(
                    depths,
                    d -> new HashMap<List<Integer>, Set<List<Member>>>());
            elements.computeIfAbsent(depths, d -> new HashSet<List<Member>>());
            for (Map.Entry<List<Integer>, Set<List<Member>>> entry
                : elements.entrySet())
            {
                entry.getValue().add(raise(element, depths, entry.getKey()));
            }
        }

        boolean overlaps(List<Member> element, List<Integer> depths) {
            for (Map.Entry<List<Integer>, Map<List<Integer>, Set<List<Member>>>>
                entry : elementsByDepths.entrySet())
            {
                final List<Integer> otherDepths = entry.getKey();
                final Integer[] smaller = new Integer[depths.size()];
                for (int i = 0; i < smaller.length; i++) {
                    smaller[i] = Math.min(depths.get(i), otherDepths.get(i));
                }
                final List<Integer> commonDepths = Arrays.asList(smaller);
                final Map<List<Integer>, Set<List<Member>>> others =
                    entry.getValue();
                Set<List<Member>> raisedOthers = others.get(commonDepths);
                if (raisedOthers == null) {
                    raisedOthers = new HashSet<List<Member>>();
                    for (List<Member> other : others.get(otherDepths)) {
                        raisedOthers.add(
                            raise(other, otherDepths, commonDepths));
                    }
                    others.put(commonDepths, raisedOthers);
                }
                if (raisedOthers.contains(
                        raise(element, depths, commonDepths)))
                {
                    return true;
                }
            }
            return false;
        }

        /** Replaces the members of an element by ancestors at some depths. */
        private static List<Member> raise(
            List<Member> element, List<Integer> depths, List<Integer> newDepths)
        {
            final Member[] members = element.toArray(new Member[element.size()]);
            for (int i = 0; i < members.length; i++) {
                for (int d = depths.get(i); d > newDepths.get(i); d--) {
                    members[i] = members[i].getParentMember();
                }
            }
            return Arrays.asList(members);
        }
    }

    /**
     * Returns the columns that have a member and an ancestor of it. In the
     * others, elements have facts in common only if the members are equal.
     */
    private static List<Integer> findColumnsWithAncestors(TupleList elements) {
        final List<Integer> columns = new ArrayList<Integer>();
        for (int i = 0; i < elements.getArity(); i++) {
            final Set<Member> members = new HashSet<Member>(elements.slice(i));
            for (Member member : members) {
                if (hasAncestor(member, members)) {
                    columns.add(i);
                    break;
                }
            }
        }
        return columns;
    }

    private static boolean hasAncestor(Member member, Set<Member> members) {
        for (Member ancestor = member.getParentMember();
            ancestor != null;
            ancestor = ancestor.getParentMember())
        {
            if (members.contains(ancestor)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns whether an element that contains a given one occurs.
     *
     * @param element Given element
     * @param other Element that contains it, whose members of the columns may
     *     be replaced by ancestors
     * @param columns Columns
     * @param all Elements that occur
     */
    private static boolean isContained(
        List<Member> element,
        List<Member> other,
        List<Integer> columns,
        Set<List<Member>> all)
    {
        if (columns.isEmpty()) {
            return !other.equals(element) && all.contains(other);
        }
        final int column = columns.get(0);
        final List<Integer> nextColumns = columns.subList(1, columns.size());
        for (Member ancestor = element.get(column);
            ancestor != null;
            ancestor = ancestor.getParentMember())
        {
            final List<Member> larger = new ArrayList<Member>(other);
            larger.set(column, ancestor);
            if (isContained(element, larger, nextColumns, all)) {
                return true;
            }
        }
        return false;
    }
}

// End FactGroup.java
