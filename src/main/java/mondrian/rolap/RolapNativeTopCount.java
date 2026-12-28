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
 * Computes a TopCount in SQL.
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

    public static class TopCountConstraint extends SetConstraint {
        Exp orderByExpr;
        boolean ascending;
        Integer topCount;
        private final boolean positiveOnly;

        /** Exposed for the Calcite backend translator; the field is
         *  otherwise private to this compilation unit. File is scheduled
         *  for deletion in worktree #4. */
        public Exp getOrderByExpr() {
            return orderByExpr;
        }

        /** @see #getOrderByExpr() */
        public boolean isAscending() {
            return ascending;
        }

        /** @see #getOrderByExpr() */
        public int getTopCount() {
            return topCount;
        }

        /**
         * Returns whether to discard members whose sort key is not positive.
         *
         * @see TopPositiveEvaluator
         */
        public boolean isPositiveOnly() {
            return positiveOnly;
        }

        /**
         * Creates TopCountConstraint.
         *
         * @param count Count
         * @param args Cross-join args
         * @param evaluator Evaluator
         * @param measureGroupList List of measure groups to join to
         * @param orderByExpr Expression to order by
         * @param ascending Whether ascending
         * @param positiveOnly Whether to discard members whose sort key is not
         *   positive
         */
        public TopCountConstraint(
            int count,
            CrossJoinArg[] args,
            RolapEvaluator evaluator,
            List<RolapMeasureGroup> measureGroupList,
            Exp orderByExpr,
            boolean ascending,
            boolean positiveOnly)
        {
            super(
                args, evaluator, measureGroupList, getLevels(args), true);
            this.orderByExpr = orderByExpr;
            this.ascending = ascending;
            this.topCount = count;
            this.positiveOnly = positiveOnly;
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
            if (orderByExpr != null) {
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
                    ascending,
                    true,
                    nullable,
                    true);
                if (positiveOnly) {
                    sqlQuery.addHaving("(" + orderBySql + " > 0)");
                }
            }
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
            if (orderByExpr != null) {
                key.add(orderByExpr.toString());
            }
            key.add(ascending);
            key.add(topCount);
            key.add(positiveOnly);
            return key;
        }
    }

    /**
     * Evaluator of <code>TopCount</code> if members that have no facts count as
     * zero (see {@link MondrianProperties#DistinguishUndefinedCells}).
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

        // is this "TopCount(<set>, <count>, [<numeric expr>])"
        String funName = fun.getName();
        boolean ascending;
        if ("TopCount".equalsIgnoreCase(funName)) {
            ascending = false;
        } else if ("BottomCount".equalsIgnoreCase(funName)) {
            ascending = true;
        } else {
            return null;
        }
        if (args.length < 2 || args.length > 3) {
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
        Exp orderByExpr = null;
        if (args.length == 3) {
            orderByExpr = args[2];
            String orderBySql = sql.generateTopCountOrderBy(args[2]);
            if (orderBySql == null) {
                return null;
            }
        }

        final boolean emptyCounts = evaluator.root.distinguishUndefined;
        if (emptyCounts
            && (ascending
                || orderByExpr == null
                || !EmptyInSql.canSort(orderByExpr)
                || !isNaturalOrder(cjArgs)))
        {
            // Members that have no facts are certainly, or might be, part of
            // the result: the first ones if there is no sort key; those that
            // come before positive values if ascending.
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
                    orderByExpr, ascending, emptyCounts);
            SetEvaluator sev =
                emptyCounts
                    ? new TopPositiveEvaluator(
                        cjArgs, schemaReader, constraint, count)
                    : new SetEvaluator(cjArgs, schemaReader, constraint);
            sev.setMaxRows(count);
            return sev;
        } finally {
            evaluator.restore(savepoint);
        }
    }
}

// End RolapNativeTopCount.java
