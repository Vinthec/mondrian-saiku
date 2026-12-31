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

import org.apache.calcite.rel.RelNode;
import org.apache.calcite.rel.logical.LogicalAggregate;
import org.apache.calcite.rel.type.RelDataType;
import org.apache.calcite.rel.type.RelDataTypeFactory;
import org.apache.calcite.rex.RexLiteral;
import org.apache.calcite.rex.RexNode;
import org.apache.calcite.sql.type.SqlTypeUtil;
import org.apache.calcite.tools.RelBuilder;
import org.apache.calcite.util.ImmutableBitSet;

import java.util.*;

/**
 * Table whose rows a statement gives, {@code VALUES (1, 'a'), (2, 'b')}. All
 * rows are different, and all values are known.
 *
 * <p>The rows are grouped, although all are distinct. PostgreSQL takes each
 * column of {@code VALUES} for unique. It then expects far fewer rows than
 * there are, and looks up the facts of each key in an index.
 *
 * <p>A text that is compared to a column has the type of the column, but in
 * {@code VALUES} it has the type 'text'. That is not equal to a 'char' that
 * ends with spaces, and can not be compared to a 'uuid'. So texts are converted
 * to the type of their column.
 */
final class ValueTable {
    private final List<String> names = new ArrayList<>();
    private final List<List<?>> columns = new ArrayList<>();
    private final List<String> databaseTypes = new ArrayList<>();

    /**
     * Adds a column.
     *
     * @param name Name
     * @param values Value of each row
     * @param databaseType Type of the column that texts are compared to
     */
    void addColumn(String name, List<?> values, String databaseType) {
        names.add(name);
        columns.add(values);
        databaseTypes.add(databaseType);
    }

    /** Adds a column of numbers. */
    void addColumn(String name, List<Integer> values) {
        addColumn(name, values, null);
    }

    /** Creates the relation. */
    RelNode toRel(RelBuilder b) {
        final List<List<RexLiteral>> rows = new ArrayList<>();
        final RelDataTypeFactory.Builder rowType =
            b.getTypeFactory().builder();
        for (int i = 0; i < columns.size(); i++) {
            final Set<RelDataType> types = new LinkedHashSet<>();
            int ordinal = 0;
            for (Object value : columns.get(i)) {
                final RexLiteral literal =
                    (RexLiteral) CalciteSqlPlanner.keyLiteral(b, value);
                types.add(literal.getType());
                if (i == 0) {
                    rows.add(new ArrayList<>(columns.size()));
                }
                rows.get(ordinal++).add(literal);
            }
            rowType.add(
                names.get(i),
                b.getTypeFactory().leastRestrictive(new ArrayList<>(types)));
        }
        b.values(rows, rowType.build());
        final List<RexNode> fields = new ArrayList<>();
        for (int i = 0; i < columns.size(); i++) {
            fields.add(ofColumnType(b, b.field(i), databaseTypes.get(i)));
        }
        b.project(fields, names);
        // Not RelBuilder.distinct, which knows that the rows are distinct.
        return LogicalAggregate.create(
            b.build(),
            Collections.emptyList(),
            ImmutableBitSet.range(columns.size()),
            null,
            Collections.emptyList());
    }

    /**
     * Converts a value to the type of the column that it is compared to, if it
     * is a text.
     */
    static RexNode ofColumnType(
        RelBuilder b, RexNode value, String databaseType)
    {
        return SqlTypeUtil.inCharFamily(value.getType())
            ? CalciteSqlPlanner.castRex(b, value, databaseType)
            : value;
    }
}

// End ValueTable.java
