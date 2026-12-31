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
import org.apache.calcite.rel.logical.LogicalAggregate;
import org.apache.calcite.rel.type.RelDataType;
import org.apache.calcite.rel.type.RelDataTypeFactory;
import org.apache.calcite.rex.RexLiteral;
import org.apache.calcite.rex.RexNode;
import org.apache.calcite.rex.RexSubQuery;
import org.apache.calcite.sql.type.SqlTypeUtil;
import org.apache.calcite.tools.RelBuilder;
import org.apache.calcite.util.ImmutableBitSet;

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

    public RexNode visitKeyTable(
        List<RolapStar.Column> columns, Collection<List<Comparable>> keys)
    {
        // Nothing equals a value that is not known, so the keys that have such
        // values in the same columns make one list.
        final Map<BitSet, List<List<Comparable>>> lists = new LinkedHashMap<>();
        for (List<Comparable> key : keys) {
            final BitSet unknown = new BitSet();
            for (int i = 0; i < key.size(); i++) {
                unknown.set(i, isUnknown(key.get(i)));
            }
            lists.computeIfAbsent(unknown, u -> new ArrayList<>()).add(key);
        }
        final List<RexNode> any = new ArrayList<>();
        lists.forEach((unknown, list) -> any.add(isAnyKey(columns, list)));
        return b.or(any);
    }

    /**
     * Returns whether columns have the values of any of several keys, which are
     * not known in the same columns.
     *
     * <p>A column that has one value in all keys is compared to it. If several
     * columns are left, the keys are the rows of a table of values.
     */
    private RexNode isAnyKey(
        List<RolapStar.Column> columns, List<List<Comparable>> keys)
    {
        final List<RexNode> all = new ArrayList<>();
        final List<Integer> others = new ArrayList<>();
        for (int i = 0; i < columns.size(); i++) {
            final int ordinal = i;
            final Comparable value = keys.get(0).get(i);
            if (keys.stream().allMatch(key -> key.get(ordinal).equals(value))) {
                all.add(
                    isAnyOf(columns.get(i), Collections.singletonList(value)));
            } else {
                others.add(i);
            }
        }
        if (others.size() == 1) {
            final int ordinal = others.get(0);
            final List<Comparable> values = new ArrayList<>();
            for (List<Comparable> key : keys) {
                values.add(key.get(ordinal));
            }
            all.add(isAnyOf(columns.get(ordinal), values));
        } else if (!others.isEmpty()) {
            final List<RexNode> fields = new ArrayList<>();
            for (int ordinal : others) {
                fields.add(field(columns.get(ordinal)));
            }
            all.add(
                RexSubQuery.in(
                    tableOf(columns, others, keys),
                    ImmutableList.copyOf(fields)));
        }
        return b.and(all);
    }

    /**
     * Creates a table whose rows are some of the values of keys.
     *
     * <p>The rows are grouped, although all are distinct. PostgreSQL takes each
     * column of {@code VALUES} for unique. It then expects far fewer rows than
     * there are, and looks up the facts of each key in an index.
     *
     * <p>A text that is compared to a column has the type of the column, but
     * in {@code VALUES} it has the type 'text'. That is not equal to a 'char'
     * that ends with spaces, and can not be compared to a 'uuid'. So texts are
     * converted to the type of their column.
     */
    private RelNode tableOf(
        List<RolapStar.Column> columns,
        List<Integer> ordinals,
        List<List<Comparable>> keys)
    {
        final List<List<RexLiteral>> rows = new ArrayList<>(keys.size());
        for (List<Comparable> key : keys) {
            final List<RexLiteral> row = new ArrayList<>(ordinals.size());
            for (int ordinal : ordinals) {
                row.add(
                    (RexLiteral) CalciteSqlPlanner.keyLiteral(
                        b, key.get(ordinal)));
            }
            rows.add(row);
        }
        final RelDataTypeFactory.Builder type = b.getTypeFactory().builder();
        for (int i = 0; i < ordinals.size(); i++) {
            final List<RelDataType> types = new ArrayList<>(rows.size());
            for (List<RexLiteral> row : rows) {
                types.add(row.get(i).getType());
            }
            type.add("k" + i, b.getTypeFactory().leastRestrictive(types));
        }
        b.values(rows, type.build());
        final List<RexNode> fields = new ArrayList<>();
        final List<String> names = new ArrayList<>();
        for (int i = 0; i < ordinals.size(); i++) {
            final RexNode field = b.field(i);
            fields.add(
                SqlTypeUtil.inCharFamily(field.getType())
                    ? CalciteSqlPlanner.castRex(
                        b, field,
                        columns.get(ordinals.get(i)).getExpression()
                            .getDatabaseType())
                    : field);
            names.add("k" + i);
        }
        b.project(fields, names);
        // Not RelBuilder.distinct, which knows that the keys are distinct.
        return LogicalAggregate.create(
            b.build(),
            Collections.emptyList(),
            ImmutableBitSet.range(ordinals.size()),
            null,
            Collections.emptyList());
    }

    private static boolean isUnknown(Comparable value) {
        return CalcitePlannerAdapters.unwrapSqlNull(value) == null;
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
