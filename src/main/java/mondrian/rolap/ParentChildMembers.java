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

import mondrian.resource.MondrianResource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.SQLException;
import java.util.*;

/**
 * Makes the members of a parent-child level from rows.
 *
 * <p>A member needs its parent, but the row of the parent may come after the row
 * of the member, and a statement that reads only some members may not return the
 * parent at all. Thus first give all rows to {@link #addRows}, then read the
 * rows of {@link #missingParents} until none is missing, and only then ask for
 * the members. A member never gets a wrong place, because the cache keeps it
 * for later questions.
 */
class ParentChildMembers {
    private static final Logger LOGGER =
        LoggerFactory.getLogger(ParentChildMembers.class);

    private final RolapCubeLevel level;
    private final TupleReader.MemberBuilder memberBuilder;
    private final MemberCache cache;

    /**
     * Members found in the cache or made. The cache may drop a member at any
     * time, thus this keeps those that the rows need.
     */
    private final Map<Object, RolapMember> members =
        new HashMap<Object, RolapMember>();

    /** Rows whose member is not made yet. */
    private final Map<Object, MemberRow> rows =
        new HashMap<Object, MemberRow>();

    /** Keys of the parents that {@link #missingParents} did not examine. */
    private Set<List<Comparable>> parentKeys =
        new LinkedHashSet<List<Comparable>>();

    ParentChildMembers(
        RolapCubeLevel level,
        TupleReader.MemberBuilder memberBuilder)
    {
        this.level = level;
        this.memberBuilder = memberBuilder;
        this.cache = memberBuilder.getMemberCache();
    }

    /**
     * Adds the rows of members.
     *
     * @param statementRows Rows
     * @param layout Where to find the columns of the level in the rows
     */
    void addRows(
        List<StatementRow> statementRows,
        LevelColumnLayout<Integer> layout)
    {
        for (StatementRow statementRow : statementRows) {
            final MemberRow row = new MemberRow(statementRow, layout);
            final Object key = RolapMember.Key.quick(row.keyValues());
            if (findMember(key) != null || rows.containsKey(key)) {
                continue;
            }
            rows.put(key, row);
            final Comparable[] parentKey = row.parentKeyValues();
            if (parentKey != null) {
                parentKeys.add(Arrays.asList(parentKey));
            }
        }
    }

    /**
     * Returns the keys of the parents of the rows added since the last call that
     * have neither a member nor a row.
     *
     * @return keys, each with a value for each column
     */
    List<List<Comparable>> missingParents() {
        final List<List<Comparable>> missing =
            new ArrayList<List<Comparable>>();
        for (List<Comparable> parentKey : parentKeys) {
            final Object key = quickKey(parentKey);
            if (findMember(key) == null && !rows.containsKey(key)) {
                missing.add(parentKey);
            }
        }
        parentKeys = new LinkedHashSet<List<Comparable>>();
        return missing;
    }

    /**
     * Returns the member with a key, and makes it and its ancestors if needed.
     *
     * @param key Key, per {@link RolapMember.Key#quick}
     * @param topParent Parent of the members that have no parent in the level
     * @return member, or null if no row has the key
     */
    RolapMember getMember(Object key, RolapMember topParent)
        throws SQLException
    {
        final RolapMember found = findMember(key);
        if (found != null) {
            return found;
        }
        // If the data has a cycle, the row is gone when the cycle comes back to
        // it, thus the member that closes the cycle has no parent.
        final MemberRow row = rows.remove(key);
        if (row == null) {
            return null;
        }
        final Comparable[] parentKey = row.parentKeyValues();
        RolapMember parent = topParent;
        if (parentKey != null) {
            final Object quickParentKey = RolapMember.Key.quick(parentKey);
            parent = getMember(quickParentKey, topParent);
            if (parent == null) {
                LOGGER.warn(
                    MondrianResource.instance().LevelTableParentNotFound.str(
                        level.getUniqueName(),
                        quickParentKey.toString()));
            }
        }
        final RolapMember member =
            SqlTupleReader.makeMember(
                memberBuilder, parent, level, row.keyValues(), row.row,
                row.layout);
        members.put(key, member);
        return member;
    }

    private RolapMember findMember(Object key) {
        RolapMember member = members.get(key);
        if (member == null) {
            member = cache.getMember(level, key);
            if (member != null) {
                members.put(key, member);
            }
        }
        return member;
    }

    private static Object quickKey(List<Comparable> keyValues) {
        return RolapMember.Key.quick(
            keyValues.toArray(new Comparable[keyValues.size()]));
    }

    /** Row of a member. */
    private class MemberRow {
        final StatementRow row;
        final LevelColumnLayout<Integer> layout;

        MemberRow(StatementRow row, LevelColumnLayout<Integer> layout) {
            this.row = row;
            this.layout = layout;
        }

        /** Returns the key of the member. */
        Comparable[] keyValues() {
            return row.getValues(layout.getKeys());
        }

        /** Returns the key of its parent, or null if it has no parent. */
        Comparable[] parentKeyValues() {
            final Comparable[] parentKey =
                row.getValues(layout.getParentKeys());
            for (Comparable value : parentKey) {
                if (value == RolapUtil.sqlNullValue
                    || value.toString().equals(level.getNullParentValue()))
                {
                    return null;
                }
            }
            return parentKey;
        }
    }

    /** Row of a statement, which stays readable after the next row. */
    static class StatementRow implements DBStatement {
        private final Comparable[] values;

        /**
         * Copies the current row of a statement.
         *
         * @param statement Statement
         */
        StatementRow(DBStatement statement) throws SQLException {
            final Map<Object, SqlStatement.Accessor> accessors =
                statement.getAccessors();
            values = new Comparable[accessors.size()];
            for (int i = 0; i < values.length; i++) {
                values[i] = accessors.get(i).get();
            }
        }

        /**
         * Returns the values of some columns.
         *
         * @param ordinals Ordinals of the columns
         * @return values, with a placeholder for null
         */
        Comparable[] getValues(List<Integer> ordinals) {
            final Comparable[] keyValues = new Comparable[ordinals.size()];
            for (int i = 0; i < keyValues.length; i++) {
                keyValues[i] =
                    SqlMemberSource.toComparable(values[ordinals.get(i)]);
            }
            return keyValues;
        }

        public Map<Object, SqlStatement.Accessor> getAccessors() {
            final Map<Object, SqlStatement.Accessor> accessors =
                new HashMap<Object, SqlStatement.Accessor>();
            for (int i = 0; i < values.length; i++) {
                final Comparable value = values[i];
                accessors.put(i, () -> value);
            }
            return accessors;
        }
    }
}

// End ParentChildMembers.java
