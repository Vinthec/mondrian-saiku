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
import mondrian.rolap.agg.FactConditions;

import org.apache.calcite.rel.core.JoinRelType;
import org.apache.calcite.rex.RexNode;
import org.apache.calcite.sql.fun.SqlStdOperatorTable;
import org.apache.calcite.sql.type.SqlTypeName;
import org.apache.calcite.tools.RelBuilder;

import java.util.*;

/**
 * Writes the aggregation of a statement that has several conditions
 * ({@link FactConditions}).
 *
 * <p>It totals the facts of each key, joins the lists of keys, and adds up the
 * totals of the keys that each condition has. No list has a key twice, so a
 * fact counts once for a condition.
 */
final class ConditionsWriter {
    /** Types whose sum has the type BIGINT, and the sum of such sums not. */
    private static final Set<SqlTypeName> SMALL_INTEGERS =
        EnumSet.of(
            SqlTypeName.TINYINT, SqlTypeName.SMALLINT, SqlTypeName.INTEGER);

    /** Types whose sum is less precise than their average. */
    private static final Set<SqlTypeName> SMALL_FLOATS =
        EnumSet.of(SqlTypeName.REAL, SqlTypeName.FLOAT);

    private final RelBuilder b;
    private final PlannerRequest req;
    private final List<String> groupNames;
    private final List<FactConditions.KeyLists> keyLists;

    /**
     * Creates a ConditionsWriter.
     *
     * @param b Builder, whose current relation is the facts that meet any of
     *     the conditions
     * @param req Request
     * @param groupNames Name that each grouping column gets
     */
    ConditionsWriter(
        RelBuilder b, PlannerRequest req, List<String> groupNames)
    {
        this.b = b;
        this.req = req;
        this.groupNames = groupNames;
        this.keyLists = req.conditions.getKeyLists();
    }

    /**
     * Replaces the facts by one row for each condition and value of the
     * grouping columns. After these come the measures and
     * {@link PlannerRequest#CONDITION_ALIAS}.
     */
    void aggregate() {
        projectFacts();
        totalEachKey();
        for (int i = 0; i < keyLists.size(); i++) {
            joinKeyLists(i);
        }
        if (keyLists.size() > 1) {
            joinConditions();
        }
        addUp();
    }

    /** Name of the column that tells the ordinal of a list of keys. */
    private static String listName(int i) {
        return "l" + i;
    }

    /** Name of a column of the keys. */
    private static String keyName(int i, int j) {
        return "l" + i + "_" + j;
    }

    private static String sumName(PlannerRequest.Measure measure) {
        return measure.alias + "_sum";
    }

    private static String countName(PlannerRequest.Measure measure) {
        return measure.alias + "_count";
    }

    private void projectFacts() {
        final List<RexNode> nodes = new ArrayList<>();
        final List<String> names = new ArrayList<>(groupNames);
        for (PlannerRequest.Column column : req.groupBy) {
            nodes.add(CalciteSqlPlanner.fieldRef(b, column));
        }
        final ConditionWriter conditionWriter = new ConditionWriter(b);
        for (int i = 0; i < keyLists.size(); i++) {
            for (RolapStar.Column column : keyLists.get(i).getColumns()) {
                nodes.add(conditionWriter.field(column));
            }
            names.addAll(keyNames(i));
        }
        for (PlannerRequest.Measure measure : req.measures) {
            nodes.add(CalciteSqlPlanner.measureRef(b, measure));
            names.add(measure.alias);
        }
        b.project(nodes, names, true);
    }

    private List<String> keyNames(int i) {
        final List<String> names = new ArrayList<>();
        for (int j = 0; j < keyLists.get(i).getColumns().size(); j++) {
            names.add(keyName(i, j));
        }
        return names;
    }

    private void totalEachKey() {
        final List<String> names = new ArrayList<>(groupNames);
        for (int i = 0; i < keyLists.size(); i++) {
            names.addAll(keyNames(i));
        }
        final List<RelBuilder.AggCall> totals = new ArrayList<>();
        for (PlannerRequest.Measure measure : req.measures) {
            final RexNode operand = b.field(measure.alias);
            switch (measure.fn) {
            case SUM:
                totals.add(b.sum(operand).as(sumName(measure)));
                break;
            case COUNT:
                totals.add(b.count(operand).as(countName(measure)));
                break;
            case AVG:
                totals.add(
                    b.sum(
                        SMALL_FLOATS.contains(
                            operand.getType().getSqlTypeName())
                            ? b.cast(operand, SqlTypeName.DOUBLE)
                            : operand)
                        .as(sumName(measure)));
                totals.add(b.count(operand).as(countName(measure)));
                break;
            case MIN:
            case MAX:
                totals.add(
                    CalciteSqlPlanner.aggOf(
                        b, measure.fn, false, measure.alias, operand));
                break;
            default:
                throw new UnsupportedTranslation(
                    "totals of " + measure.fn + " can not be added up");
            }
        }
        b.aggregate(b.groupKey(b.fields(names)), totals);
    }

    /** Joins the lists of keys of some columns to the totals of each key. */
    private void joinKeyLists(int i) {
        final List<Integer> ordinals = new ArrayList<>();
        final List<List<Comparable>> keys = new ArrayList<>();
        for (Collection<List<Comparable>> list : keyLists.get(i).getLists()) {
            final int ordinal =
                ordinals.isEmpty() ? 0 : ordinals.get(ordinals.size() - 1) + 1;
            ordinals.addAll(Collections.nCopies(list.size(), ordinal));
            keys.addAll(list);
        }
        final List<RolapStar.Column> columns = keyLists.get(i).getColumns();
        final ValueTable table = new ValueTable();
        table.addColumn(listName(i), ordinals);
        final List<KeyColumn> keyColumns = new ArrayList<>();
        for (int j = 0; j < columns.size(); j++) {
            final List<Comparable> values = new ArrayList<>(keys.size());
            for (List<Comparable> key : keys) {
                values.add(key.get(j));
            }
            final KeyColumn keyColumn =
                new KeyColumn(
                    keyName(i, j), values,
                    columns.get(j).getExpression().getDatabaseType());
            keyColumn.addTo(table);
            keyColumns.add(keyColumn);
        }
        b.push(table.toRel(b));
        final List<RexNode> equal = new ArrayList<>();
        for (KeyColumn keyColumn : keyColumns) {
            keyColumn.addEqual(equal);
        }
        b.join(JoinRelType.INNER, equal);
    }

    /**
     * Joins the table that tells which list of each kind a condition has.
     * Without it, a condition has the ordinal of its only list.
     */
    private void joinConditions() {
        final List<List<Integer>> ordinals = req.conditions.getOrdinals();
        final ValueTable table = new ValueTable();
        final List<Integer> conditions = new ArrayList<>();
        for (int c = 0; c < ordinals.size(); c++) {
            conditions.add(c);
        }
        table.addColumn(PlannerRequest.CONDITION_ALIAS, conditions);
        for (int i = 0; i < keyLists.size(); i++) {
            final List<Integer> lists = new ArrayList<>();
            for (List<Integer> row : ordinals) {
                lists.add(row.get(i));
            }
            table.addColumn("g_" + listName(i), lists);
        }
        b.push(table.toRel(b));
        final List<RexNode> equal = new ArrayList<>();
        for (int i = 0; i < keyLists.size(); i++) {
            equal.add(
                b.equals(
                    b.field(2, 0, listName(i)),
                    b.field(2, 1, "g_" + listName(i))));
        }
        b.join(JoinRelType.INNER, equal);
    }

    /** Adds up the totals of the keys of each condition. */
    private void addUp() {
        final String conditionName =
            keyLists.size() == 1
                ? listName(0) : PlannerRequest.CONDITION_ALIAS;
        final List<RexNode> keys = new ArrayList<>(b.fields(groupNames));
        keys.add(b.field(conditionName));
        final List<RelBuilder.AggCall> totals = new ArrayList<>();
        for (PlannerRequest.Measure measure : req.measures) {
            switch (measure.fn) {
            case SUM:
                totals.add(addUp(sumName(measure)));
                break;
            case COUNT:
                totals.add(addUp(countName(measure)));
                break;
            case AVG:
                totals.add(addUp(sumName(measure)));
                totals.add(addUp(countName(measure)));
                break;
            default:
                totals.add(
                    CalciteSqlPlanner.aggOf(
                        b, measure.fn, false, measure.alias,
                        b.field(measure.alias)));
            }
        }
        b.aggregate(b.groupKey(keys), totals);

        final List<RexNode> nodes = new ArrayList<>(b.fields(groupNames));
        final List<String> names = new ArrayList<>(groupNames);
        for (PlannerRequest.Measure measure : req.measures) {
            nodes.add(toMeasure(measure));
            names.add(measure.alias);
        }
        nodes.add(b.field(conditionName));
        names.add(PlannerRequest.CONDITION_ALIAS);
        b.project(nodes, names, true);
    }

    private RelBuilder.AggCall addUp(String name) {
        return b.sum(b.field(name)).as(name);
    }

    /**
     * Returns the value of a measure, of the same type as in a statement with
     * one condition.
     */
    private RexNode toMeasure(PlannerRequest.Measure measure) {
        switch (measure.fn) {
        case SUM:
            final RexNode sum = b.field(sumName(measure));
            return SMALL_INTEGERS.contains(sum.getType().getSqlTypeName())
                ? toBigint(sum)
                : sum;
        case COUNT:
            return toBigint(b.field(countName(measure)));
        case AVG:
            // There may only be facts without a value.
            return b.call(
                SqlStdOperatorTable.DIVIDE,
                b.field(sumName(measure)),
                b.call(
                    SqlStdOperatorTable.NULLIF,
                    b.cast(
                        b.field(countName(measure)), SqlTypeName.DECIMAL, 19),
                    b.literal(0)));
        default:
            return b.field(measure.alias);
        }
    }

    /**
     * Converts a sum to BIGINT. Calcite leaves out a conversion that it thinks
     * not needed, but the database gives the sum of BIGINT another type.
     */
    private RexNode toBigint(RexNode sum) {
        return b.call(
            new SqlTextOperator(
                Arrays.asList("CAST(", " AS BIGINT)"), SqlTypeName.BIGINT),
            sum);
    }

    /**
     * Column of the keys. Nothing equals a value that is not known, and a
     * database can not look up a comparison that says so. So if the keys have
     * such values, another column tells which, and they are replaced by one of
     * the known values.
     */
    private final class KeyColumn {
        private final String name;
        private final List<Comparable> values;
        private final String databaseType;
        private final boolean anyUnknown;
        private final Comparable substitute;

        KeyColumn(String name, List<Comparable> values, String databaseType) {
            this.name = name;
            this.values = values;
            this.databaseType = databaseType;
            this.anyUnknown =
                values.stream().anyMatch(ConditionWriter::isUnknown);
            this.substitute =
                values.stream().filter(v -> !ConditionWriter.isUnknown(v))
                    .findFirst().orElse(null);
        }

        private String unknownName() {
            return name + "_unknown";
        }

        void addTo(ValueTable table) {
            if (anyUnknown) {
                final List<Integer> unknown = new ArrayList<>();
                for (Comparable value : values) {
                    unknown.add(ConditionWriter.isUnknown(value) ? 1 : 0);
                }
                table.addColumn(unknownName(), unknown);
            }
            if (substitute != null) {
                final List<Comparable> known = new ArrayList<>(values);
                known.replaceAll(
                    v -> ConditionWriter.isUnknown(v) ? substitute : v);
                table.addColumn(name, known, databaseType);
            }
        }

        /** Adds the conditions of the join of the totals and the table. */
        void addEqual(List<RexNode> equal) {
            final RexNode total = b.field(2, 0, name);
            if (anyUnknown) {
                equal.add(
                    b.equals(
                        b.call(
                            SqlStdOperatorTable.CASE,
                            b.isNull(total), b.literal(1), b.literal(0)),
                        b.field(2, 1, unknownName())));
            }
            if (substitute != null) {
                equal.add(
                    b.equals(
                        anyUnknown
                            ? b.call(
                                SqlStdOperatorTable.CASE,
                                b.isNull(total),
                                ValueTable.ofColumnType(
                                    b,
                                    CalciteSqlPlanner.keyLiteral(
                                        b, substitute),
                                    databaseType),
                                total)
                            : total,
                        b.field(2, 1, name)));
            }
        }
    }
}

// End ConditionsWriter.java
