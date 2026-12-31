/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// Copyright (C) 2026 Spicule
// All Rights Reserved.
*/
package mondrian.rolap.sql;

import mondrian.olap.Evaluator;
import mondrian.rolap.*;
import mondrian.spi.Dialect;
import mondrian.util.Pair;

import java.util.*;

/**
 * Restricts the SQL result set to the members that have one of several keys.
 *
 * <p>The values of the keys come from the database, thus they have the types of
 * the columns. {@link MemberKeyConstraint} finds one member, whose key may come
 * from the text of a query.
 */
public class MemberKeysConstraint
    implements TupleConstraint
{
    private final RolapCubeLevel level;
    private final List<List<Comparable>> keyList;

    /**
     * Creates a MemberKeysConstraint.
     *
     * @param level Level of the members
     * @param keyList Keys, at least one, each with a value for each column
     */
    public MemberKeysConstraint(
        RolapCubeLevel level,
        List<List<Comparable>> keyList)
    {
        assert !keyList.isEmpty();
        this.level = level;
        this.keyList = keyList;
    }

    /**
     * Returns the columns of the key.
     *
     * @return columns of the key
     */
    public List<RolapSchema.PhysColumn> getColumnList() {
        return level.getAttribute().getKeyList();
    }

    /**
     * Returns the keys, each with a value for each column.
     *
     * @return keys
     */
    public List<List<Comparable>> getKeyList() {
        return keyList;
    }

    public boolean isJoinRequired() {
        return false;
    }

    public List<RolapMeasureGroup> getMeasureGroupList() {
        return Collections.emptyList();
    }

    public void addConstraint(
        SqlQueryBuilder queryBuilder, RolapStarSet starSet)
    {
        final Dialect dialect = queryBuilder.getDialect();
        final List<RolapSchema.PhysColumn> columnList = getColumnList();
        for (RolapSchema.PhysColumn column : columnList) {
            queryBuilder.addColumn(
                queryBuilder.column(column, level.getDimension()),
                Clause.FROM);
        }
        final StringBuilder buf = new StringBuilder("(");
        for (List<Comparable> key : keyList) {
            buf.append(buf.length() == 1 ? "(" : " or (");
            for (int i = 0; i < columnList.size(); i++) {
                final RolapSchema.PhysColumn column = columnList.get(i);
                buf.append(i == 0 ? "" : " and ").append(column.toSql())
                    .append(" = ");
                dialect.quote(buf, key.get(i), column.getDatatype());
            }
            buf.append(")");
        }
        queryBuilder.sqlQuery.addWhere(buf.append(")").toString());
    }

    public void addLevelConstraint(
        SqlQuery sqlQuery,
        RolapStarSet starSet,
        RolapCubeLevel level)
    {
    }

    public MemberChildrenConstraint getMemberChildrenConstraint(
        RolapMember parent)
    {
        return null;
    }

    public String toString() {
        return "MemberKeysConstraint";
    }

    public Object getCacheKey() {
        return Pair.of(level, keyList);
    }

    public Evaluator getEvaluator() {
        return null;
    }
}

// End MemberKeysConstraint.java
