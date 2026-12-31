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

import org.apache.calcite.plan.Context;
import org.apache.calcite.plan.Contexts;
import org.apache.calcite.plan.RelOptCluster;
import org.apache.calcite.plan.RelOptRule;
import org.apache.calcite.plan.RelOptSchema;
import org.apache.calcite.plan.RelRule;
import org.apache.calcite.sql.type.SqlTypeName;
import org.apache.calcite.tools.FrameworkConfig;
import org.apache.calcite.tools.RelBuilder;

import java.util.Collections;

/**
 * Builder of relational expressions that every database can read as SQL.
 *
 * <p>If a filter can not be met, Calcite replaces the filter and its input by a
 * {@code VALUES} without rows. Neither the word nor its columns, which have no
 * type, are accepted everywhere. This builder keeps the input, with a condition
 * that no row meets.
 */
final class SqlRelBuilder extends RelBuilder {
    /** Condition that no row meets, and that Calcite does not know to be so. */
    private static final SqlTextOperator NO_ROW =
        new SqlTextOperator(
            Collections.singletonList("1 = 0"), SqlTypeName.BOOLEAN);

    private SqlRelBuilder(
        Context context, RelOptCluster cluster, RelOptSchema schema)
    {
        super(context, cluster, schema);
    }

    /** Creates a SqlRelBuilder. */
    public static RelBuilder create(FrameworkConfig config) {
        final RelBuilder builder = RelBuilder.create(config);
        return create(builder.getCluster(), builder.getRelOptSchema());
    }

    private static RelBuilder create(
        RelOptCluster cluster, RelOptSchema schema)
    {
        return new SqlRelBuilder(Contexts.empty(), cluster, schema);
    }

    /** Returns rules that build what they create with a SqlRelBuilder. */
    static RelOptRule[] usedBy(RelRule<?>... rules) {
        final RelOptRule[] result = new RelOptRule[rules.length];
        for (int i = 0; i < rules.length; i++) {
            result[i] =
                rules[i].config.withRelBuilderFactory(SqlRelBuilder::create)
                    .toRule();
        }
        return result;
    }

    @Override
    public RelBuilder empty() {
        return filter(call(NO_ROW));
    }
}

// End SqlRelBuilder.java
