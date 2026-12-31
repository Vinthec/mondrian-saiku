/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// Copyright (C) 2004-2005 TONBELLER AG
// Copyright (C) 2005-2005 Julian Hyde
// Copyright (C) 2005-2014 Pentaho and others
// All Rights Reserved.
*/
package mondrian.rolap;

import mondrian.calc.ResultStyle;
import mondrian.calc.TupleList;
import mondrian.mdx.MemberExpr;
import mondrian.olap.*;
import mondrian.rolap.sql.*;
import mondrian.spi.Dialect;

import java.util.*;
import javax.sql.DataSource;

/**
 * Computes a TopCount in SQL, if the members that have no facts, which SQL does
 * not see, are not part of the result. See {@link TopPositiveEvaluator}.
 *
 * @author av
 * @since Nov 21, 2005
  */
public class RolapNativeTopCount extends RolapNativeSet {

    /**
     * Creates a RolapNativeTopCount.
     */
    public RolapNativeTopCount() {
        super.setEnabled(
            MondrianProperties.instance().EnableNativeTopCount.get());
    }

    /**
     * Constraint that keeps the members whose sort key is positive, the largest
     * first.
     */
    public static class TopCountConstraint extends SetConstraint {
        Exp orderByExpr;
        Integer topCount;

        /** Exposed for the Calcite backend translator; the field is
         *  otherwise private to this compilation unit. File is scheduled
         *  for deletion in worktree #4. */
        public Exp getOrderByExpr() {
            return orderByExpr;
        }

        /** @see #getOrderByExpr() */
        public int getTopCount() {
            return topCount;
        }

        /**
         * Creates TopCountConstraint.
         *
         * @param count Count
         * @param args Cross-join args
         * @param evaluator Evaluator
         * @param measureGroupList List of measure groups to join to
         * @param orderByExpr Sort key
         */
        public TopCountConstraint(
            int count,
            CrossJoinArg[] args,
            RolapEvaluator evaluator,
            List<RolapMeasureGroup> measureGroupList,
            Exp orderByExpr)
        {
            super(
                args, evaluator, measureGroupList, getLevels(args), true);
            this.orderByExpr = orderByExpr;
            this.topCount = count;
        }

        /**
         * {@inheritDoc}
         *
         * <p>TopCount always needs to join the fact table because we want to
         * evaluate the top count expression which involves a fact.
         */
        public boolean isJoinRequired() {
            return true;
        }

        public void addConstraint(
            SqlQueryBuilder queryBuilder,
            RolapStarSet starSet)
        {
            final SqlQuery sqlQuery = queryBuilder.sqlQuery;
            RolapNativeSql sql =
                new RolapNativeSql(
                    sqlQuery, starSet.getAggStar(),
                    getEvaluator(), null);
            final String orderBySql =
                sql.generateTopCountOrderBy(orderByExpr);
            boolean nullable =
                deduceNullability(orderByExpr);
            final String orderByAlias =
                sqlQuery.addSelect(orderBySql, null);
            sqlQuery.addOrderBy(
                orderBySql,
                orderByAlias,
                false,
                true,
                nullable,
                true);
            sqlQuery.addHaving("(" + orderBySql + " > 0)");
            super.addConstraint(queryBuilder, starSet);
        }

        private boolean deduceNullability(Exp expr) {
            if (!(expr instanceof MemberExpr)) {
                return true;
            }
            final MemberExpr memberExpr = (MemberExpr) expr;
            if (!(memberExpr.getMember() instanceof RolapStoredMeasure)) {
                return true;
            }
            final RolapStoredMeasure measure =
                (RolapStoredMeasure) memberExpr.getMember();
            return measure.getAggregator() != RolapAggregator.DistinctCount;
        }

        public Object getCacheKey() {
            List<Object> key = new ArrayList<Object>();
            key.add(super.getCacheKey());
            // Note: need to use string in order for caching to work
            key.add(orderByExpr.toString());
            key.add(topCount);
            return key;
        }
    }

    /**
     * Evaluator of <code>TopCount</code>, where members that have no facts count
     * as zero.
     *
     * <p>SQL does not see these members. But they do not matter if there are
     * enough members whose sort key is positive, since they come after. So, SQL
     * looks for these; if there are not enough of them, the function has to be
     * evaluated in memory.
     */
    private class TopPositiveEvaluator extends SetEvaluator {
        private final int count;

        TopPositiveEvaluator(
            CrossJoinArg[] args,
            SchemaReader schemaReader,
            TupleConstraint constraint,
            int count)
        {
            super(args, schemaReader, constraint);
            this.count = count;
        }

        /**
         * {@inheritDoc}
         *
         * @return Members, or null if there are not enough of them
         */
        public Object execute(ResultStyle desiredResultStyle) {
            final TupleList list =
                (TupleList) super.execute(desiredResultStyle);
            return list.size() == count ? list : null;
        }
    }

    /**
     * Returns whether SQL breaks ties between members like an evaluation in
     * memory does, that is, whether members are in the order of their
     * hierarchies. An enumerated set may be in any order.
     */
    private static boolean isNaturalOrder(CrossJoinArg[] args) {
        for (CrossJoinArg arg : args) {
            if (!(arg instanceof DescendantsCrossJoinArg)) {
                return false;
            }
        }
        return true;
    }

    boolean dependsOnValues() {
        return true;
    }

    protected boolean restrictMemberTypes() {
        return true;
    }

    NativeEvaluator createEvaluator(
        RolapEvaluator evaluator,
        FunDef fun,
        Exp[] args)
    {
        if (!isEnabled()) {
            return null;
        }
        final List<RolapMeasureGroup> measureGroupList =
            new ArrayList<RolapMeasureGroup>();
        if (!SqlContextConstraint.checkValidContext(
                evaluator,
                true,
                Collections.<RolapCubeLevel>emptyList(),
                restrictMemberTypes(),
                measureGroupList))
        {
            return null;
        }

        // Is this "TopCount(<set>, <count>, <numeric expr>)"? Without a sort
        // key, or in ascending order, members that have no facts might come
        // first.
        if (!"TopCount".equalsIgnoreCase(fun.getName()) || args.length != 3) {
            return null;
        }

        // extract the set expression
        List<CrossJoinArg[]> allArgs =
            crossJoinArgFactory().checkCrossJoinArg(evaluator, args[0]);

        // checkCrossJoinArg returns a list of CrossJoinArg arrays.  The first
        // array is the CrossJoin dimensions.  The second array, if any,
        // contains additional constraints on the dimensions. If either the list
        // or the first array is null, then native cross join is not feasible.
        if (allArgs == null || allArgs.isEmpty() || allArgs.get(0) == null) {
            return null;
        }

        CrossJoinArg[] cjArgs = allArgs.get(0);
        if (isPreferInterpreter(cjArgs, false)) {
            return null;
        }

        // extract count
        if (!(args[1] instanceof Literal)) {
            return null;
        }
        int count = ((Literal) args[1]).getIntValue();

        // extract "order by" expression
        SchemaReader schemaReader = evaluator.getSchemaReader();
        DataSource ds = schemaReader.getDataSource();

        // generate the ORDER BY Clause
        // Need to generate top count order by to determine whether
        // or not it can be created. The top count
        // could change to use an aggregate table later in evaulation
        SqlQuery sqlQuery =
            SqlQuery.newQuery(evaluator.getDialect(), "NativeTopCount");
        RolapNativeSql sql =
            new RolapNativeSql(
                sqlQuery, null, evaluator, null);
        final Exp orderByExpr = args[2];
        if (sql.generateTopCountOrderBy(orderByExpr) == null
            || !EmptyInSql.canSort(orderByExpr)
            || !isNaturalOrder(cjArgs))
        {
            return null;
        }
        LOGGER.debug("using native topcount");
        final int savepoint = evaluator.savepoint();
        try {
            overrideContext(evaluator, cjArgs, sql.getStoredMeasure());

            CrossJoinArg[] predicateArgs = null;
            if (allArgs.size() == 2) {
                predicateArgs = allArgs.get(1);
            }

            CrossJoinArg[] combinedArgs;
            if (predicateArgs != null) {
                // Combined the CJ and the additional predicate args to form the
                // TupleConstraint.
                combinedArgs =
                    Util.appendArrays(cjArgs, predicateArgs);
            } else {
                combinedArgs = cjArgs;
            }
            TupleConstraint constraint =
                new TopCountConstraint(
                    count, combinedArgs, evaluator,
                    sql.getMeasureGroupList(measureGroupList),
                    orderByExpr);
            SetEvaluator sev =
                new TopPositiveEvaluator(
                    cjArgs, schemaReader, constraint, count);
            sev.setMaxRows(count);
            return sev;
        } finally {
            evaluator.restore(savepoint);
        }
    }
}

// End RolapNativeTopCount.java
