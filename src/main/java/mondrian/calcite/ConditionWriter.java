/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// Copyright (C) 2026 Spicule
// All Rights Reserved.
*/
package mondrian.calcite;

import mondrian.rolap.RolapStar;
import mondrian.rolap.agg.FactCondition;

import com.google.common.collect.ImmutableList;

import org.apache.calcite.rel.RelNode;
import org.apache.calcite.rex.RexNode;
import org.apache.calcite.rex.RexSubQuery;
import org.apache.calcite.tools.RelBuilder;

import java.util.*;

/**
 * Writes which facts count as a condition on the rows of the fact table, which
 * is joined to the tables that the condition needs.
 */
final class ConditionWriter implements FactCondition.Visitor<RexNode> {
    private final RelBuilder b;

    /**
     * Creates a ConditionWriter.
     *
     * @param b Builder, whose current relation is the joined tables
     */
    ConditionWriter(RelBuilder b) {
        this.b = b;
    }

    public RexNode visitConstant(boolean value) {
        return b.literal(value);
    }

    public RexNode visitKeys(
        List<RolapStar.Column> columns, Collection<List<Comparable>> keys)
    {
        // Keys that differ only in the last column make one list.
        final int last = columns.size() - 1;
        final Map<List<Comparable>, List<Comparable>> values =
            new LinkedHashMap<>();
        for (List<Comparable> key : keys) {
            values.computeIfAbsent(
                key.subList(0, last), prefix -> new ArrayList<>())
                .add(key.get(last));
        }
        final List<RexNode> any = new ArrayList<>();
        values.forEach(
            (prefix, list) -> {
                final List<RexNode> all = new ArrayList<>();
                for (int i = 0; i < last; i++) {
                    all.add(
                        isAnyOf(
                            columns.get(i),
                            Collections.singletonList(prefix.get(i))));
                }
                all.add(isAnyOf(columns.get(last), list));
                any.add(b.and(all));
            });
        return b.or(any);
    }

    public RexNode visitListed(
        RolapStar.Column column, Collection<Comparable> values)
    {
        final RolapStar.Table table = column.getTable();
        final RolapStar.Table parent = table.getParentTable();
        final CalcitePlannerAdapters.JoinKey key =
            CalcitePlannerAdapters.joinKey(parent, table);
        b.scan(CalcitePlannerAdapters.scanName(table.getRelation()))
            .as(table.getAlias());
        b.filter(isAnyOf(column, b.literal(true), values));
        b.project(fields(key.childColumns));
        final RelNode listed = b.build();
        return RexSubQuery.in(
            listed, ImmutableList.copyOf(fields(key.parentColumns)));
    }

    public RexNode visitAnd(Collection<FactCondition> conditions) {
        return b.and(acceptAll(conditions));
    }

    public RexNode visitOr(Collection<FactCondition> conditions) {
        return b.or(acceptAll(conditions));
    }

    private List<RexNode> acceptAll(Collection<FactCondition> conditions) {
        final List<RexNode> list = new ArrayList<>();
        for (FactCondition condition : conditions) {
            list.add(condition.accept(this));
        }
        return list;
    }

    /**
     * Returns whether the fact has a row of a table. If it is only part of an
     * alternative, a fact may have none, and all of its columns are null.
     */
    private RexNode hasRow(RolapStar.Table table) {
        return table.getParentTable() == null
            ? b.literal(true)
            : b.isNotNull(
                CalciteSqlPlanner.fieldRef(
                    b,
                    CalcitePlannerAdapters.joinKey(
                        table.getParentTable(), table).childColumns.get(0)));
    }

    private List<RexNode> fields(List<PlannerRequest.Column> columns) {
        final List<RexNode> list = new ArrayList<>();
        for (PlannerRequest.Column column : columns) {
            list.add(CalciteSqlPlanner.fieldRef(b, column));
        }
        return list;
    }

    private RexNode field(RolapStar.Column column) {
        return CalciteSqlPlanner.fieldRef(
            b,
            CalcitePlannerAdapters.toColumn(
                column.getExpression(), column.getTable().getAlias()));
    }

    private RexNode isAnyOf(
        RolapStar.Column column, Collection<Comparable> values)
    {
        return isAnyOf(column, hasRow(column.getTable()), values);
    }

    private RexNode isAnyOf(
        RolapStar.Column column,
        RexNode hasRow,
        Collection<Comparable> values)
    {
        final RexNode field = field(column);
        final List<RexNode> literals = new ArrayList<>();
        final List<RexNode> any = new ArrayList<>();
        for (Comparable value : values) {
            final Object key = CalcitePlannerAdapters.unwrapSqlNull(value);
            if (key == null) {
                any.add(b.and(hasRow, b.isNull(field)));
            } else {
                literals.add(CalciteSqlPlanner.keyLiteral(b, key));
            }
        }
        if (!literals.isEmpty()) {
            any.add(b.in(field, literals));
        }
        return b.or(any);
    }
}

// End ConditionWriter.java
