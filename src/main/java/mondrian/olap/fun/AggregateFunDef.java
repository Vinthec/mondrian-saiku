/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// Copyright (C) 2005-2014 Pentaho
// All Rights Reserved.
*/
package mondrian.olap.fun;

import mondrian.calc.*;
import mondrian.calc.impl.*;
import mondrian.mdx.ResolvedFunCall;
import mondrian.olap.*;
import mondrian.olap.Role.RollupPolicy;
import mondrian.olap.type.ScalarType;
import mondrian.olap.type.TypeUtil;
import mondrian.rolap.AggregatedSet;
import mondrian.rolap.RolapAggregator;
import mondrian.rolap.RolapCube;
import mondrian.rolap.RolapCubeDimension;
import mondrian.rolap.RolapEvaluator;

import mondrian.rolap.RolapMeasureGroup;
import mondrian.rolap.RolapMember;

import org.eigenbase.util.property.IntegerProperty;

import java.util.*;

/**
 * Definition of the <code>AGGREGATE</code> MDX function.
 *
 * @author jhyde
 * @since 2005/8/14
 */
public class AggregateFunDef extends AbstractAggregateFunDef {

    private static final String TIMING_NAME =
        AggregateFunDef.class.getSimpleName();
    /** The current measure, in the current context. */
    private static final Calc VALUE_CALC =
        new ValueCalc(new DummyExp(new ScalarType()));
    static final ReflectiveMultiResolver resolver =
        new ReflectiveMultiResolver(
            "Aggregate", "Aggregate(<Set>[, <Numeric Expression>])",
            "Returns a calculated value using the appropriate aggregate function, based on the context of the query.",
            new String[]{"fnx", "fnxn"},
            AggregateFunDef.class);

    /**
     * Creates an AggregateFunDef.
     *
     * @param dummyFunDef Dummy function
     */
    public AggregateFunDef(FunDef dummyFunDef) {
        super(dummyFunDef);
    }

    public Calc compileCall(ResolvedFunCall call, ExpCompiler compiler) {
        final ListCalc listCalc = compiler.compileList(call.getArg(0));
        return call.getArgCount() > 1
            ? new AggregateCalc(
                call, listCalc, compiler.compileScalar(call.getArg(1), true))
            : new AggregateCalc(call, listCalc);
    }

    public static class AggregateCalc extends GenericCalc {
        private final ListCalc listCalc;
        private final Calc calc;

        /** Creates an AggregateCalc for the current measure. */
        public AggregateCalc(Exp exp, ListCalc listCalc) {
            this(exp, listCalc, new ValueCalc(new DummyExp(exp.getType())));
        }

        private AggregateCalc(Exp exp, ListCalc listCalc, Calc calc) {
            super(exp, new Calc[]{listCalc, calc});
            this.listCalc = listCalc;
            this.calc = calc;
        }

        public Object evaluate(Evaluator evaluator) {
            evaluator.getTiming().markStart(TIMING_NAME);
            final int savepoint = evaluator.savepoint();
            try {
                evaluator.setNonEmpty(false);
                final RolapEvaluator rolapEvaluator =
                    (RolapEvaluator) evaluator;
                if (calc instanceof ValueCalc && !rolapEvaluator.hasFormula()) {
                    return aggregate(
                        evaluator, evaluateCurrentList(listCalc, evaluator));
                }
                AggregatedSet.setContext(
                    rolapEvaluator,
                    listCalc,
                    calc instanceof ValueCalc
                        ? this
                        : new AggregateCalc(exp, listCalc),
                    TypeUtil.getHierarchies(listCalc.getType()));
                return calc.evaluate(evaluator);
            } finally {
                evaluator.restore(savepoint);
                evaluator.getTiming().markEnd(TIMING_NAME);
            }
        }

        /**
         * Aggregates the current measure, which is a stored one, for the
         * elements of a list, according to its aggregator.
         *
         * @param evaluator Evaluation context
         * @param tupleList List of members or tuples
         * @return Aggregated result
         */
        public static Object aggregate(
            Evaluator evaluator,
            TupleList tupleList)
        {
            final Aggregator aggregator =
                (Aggregator) evaluator.getProperty(
                    Property.AGGREGATION_TYPE, null);
            if (aggregator == null) {
                throw newEvalException(
                    null,
                    "Could not find an aggregator in the current evaluation"
                    + " context");
            }
            final Aggregator rollup = aggregator.getRollup();
            if (rollup == null) {
                throw newEvalException(
                    null,
                    "Don't know how to rollup aggregator '" + aggregator + "'");
            }
            if (aggregator != RolapAggregator.DistinctCount
                && aggregator != RolapAggregator.Avg)
            {
                final int savepoint = evaluator.savepoint();
                try {
                    evaluator.setNonEmpty(false);
                    return rollup.aggregate(evaluator, tupleList, VALUE_CALC);
                } finally {
                    evaluator.restore(savepoint);
                }
            }

            // The values of the elements do not tell a distinct count or an
            // average. The facts of all elements have to be looked at together.
            if (tupleList.size() == 0) {
                if (aggregator == RolapAggregator.Avg) {
                    evaluator.setUndefined();
                }
                return DoubleNull;
            }
            checkNotCalculated(evaluator, tupleList, aggregator);

            // Optimize the list
            // E.g.
            // List consists of:
            //  (Gender.[All Gender], [Product].[All Products]),
            //  (Gender.[F], [Product].[Drink]),
            //  (Gender.[M], [Product].[Food])
            // Can be optimized to:
            //  (Gender.[All Gender], [Product].[All Products])
            //
            // Similar optimization can also be done for list of members.

            if (evaluator instanceof RolapEvaluator
                && ((RolapEvaluator) evaluator).getDialect()
                .supportsUnlimitedValueList())
            {
                // If the DBMS does not have an upper limit on IN list
                // predicate size, then don't attempt any list
                // optimization, since the current algorithm is
                // very slow.  May want to revisit this if someone
                // improves the algorithm.
            } else {
                tupleList = optimizeTupleList(evaluator, tupleList, true);
            }

            Evaluator evaluator2 =
                evaluator.pushAggregation(tupleList);
            // cancel nonEmpty context
            evaluator2.setNonEmpty(false);
            return evaluator2.evaluateCurrent();
        }

        /**
         * Checks that all elements have facts, which a calculated member has
         * not. A visual total stands for its member.
         */
        private static void checkNotCalculated(
            Evaluator evaluator,
            TupleList tupleList,
            Aggregator aggregator)
        {
            for (List<Member> tuple : tupleList) {
                for (Member member : tuple) {
                    if (member.isCalculated()
                        && !member.isParentChildLeaf()
                        && !(member instanceof
                            VisualTotalsFunDef.VisualTotalMember))
                    {
                        throw newEvalException(
                            null,
                            "Can not aggregate measure '"
                            + evaluator.getMembers()[0].getUniqueName()
                            + "' over calculated member '"
                            + member.getUniqueName()
                            + "': its aggregator '" + aggregator
                            + "' needs the facts of each member");
                    }
                }
            }
        }

        /**
         * Analyzes a list of tuples and determines if the list can
         * be safely optimized. If a member of the tuple list is on
         * a hierarchy for which a rollup policy of PARTIAL is set,
         * it is not safe to optimize that list. Nor is it if a measure is
         * undefined at a member of the list.
         */
        private static boolean canOptimize(
            Evaluator evaluator,
            TupleList tupleList)
        {
            // If members of this hierarchy are controlled by a role which
            // enforces a rollup policy of partial, we cannot safely
            // optimize the tuples list as it might end up rolling up to
            // the parent while not all children are actually accessible.
            //
            // If a measure is undefined at a member, it is undefined for the
            // list as a whole, even though it may be defined at the parent.
            final RolapCube cube =
                MondrianProperties.instance().DistinguishUndefinedCells.get()
                    ? (RolapCube) evaluator.getCube()
                    : null;
            for (List<Member> tupleMembers : tupleList) {
                for (Member member : tupleMembers) {
                    if (cube != null
                        && !cube.areMeasuresDefinedAt((RolapMember) member))
                    {
                        return false;
                    }
                    final RollupPolicy policy =
                        evaluator.getSchemaReader().getRole()
                            .getAccessDetails(member.getHierarchy())
                            .getRollupPolicy();
                    if (policy == RollupPolicy.PARTIAL) {
                        return false;
                    }
                }
            }
            return true;
        }

        /**
         * Returns a shorter list that has the same facts, if there is one.
         *
         * @param evaluator Evaluator
         * @param tupleList List of members or tuples
         * @param checkSize Whether the list is part of an SQL statement, and
         *     its size is limited
         * @return Shorter list, or the same one
         */
        public static TupleList optimizeTupleList(
            Evaluator evaluator, TupleList tupleList, boolean checkSize)
        {
            if (!canOptimize(evaluator, tupleList)) {
                return tupleList;
            }

            // FIXME: We remove overlapping tuple entries only to pass
            // AggregationOnDistinctCountMeasuresTest
            // .testOptimizeListWithTuplesOfLength3 on Access. Without
            // the optimization, we generate a statement 7000
            // characters long and Access gives "Query is too complex".
            // The optimization is expensive, so we only want to do it
            // if the DBMS can't execute the query otherwise.
            if (false) {
                tupleList = removeOverlappingTupleEntries(tupleList);
            }
            tupleList =
                optimizeChildren(
                    tupleList,
                    evaluator.getSchemaReader(),
                    evaluator.getMeasureGroup());
            if (checkSize) {
                checkIfAggregationSizeIsTooLarge(tupleList);
            }
            return tupleList;
        }

        /**
         * In case of distinct count aggregation if a tuple which is a super
         * set of other tuples in the set exists then the child tuples can be
         * ignored.
         *
         * <p>For example. A list consisting of:
         *  (Gender.[All Gender], [Product].[All Products]),
         *  (Gender.[F], [Product].[Drink]),
         *  (Gender.[M], [Product].[Food])
         * Can be optimized to:
         *  (Gender.[All Gender], [Product].[All Products])
         *
         * @param list List of tuples
         */
        public static TupleList removeOverlappingTupleEntries(
            TupleList list)
        {
            TupleList trimmedList = list.cloneList(list.size());
            Member[] tuple1 = new Member[list.getArity()];
            Member[] tuple2 = new Member[list.getArity()];
            final TupleCursor cursor1 = list.tupleCursor();
            while (cursor1.forward()) {
                cursor1.currentToArray(tuple1, 0);
                if (trimmedList.isEmpty()) {
                    trimmedList.addTuple(tuple1);
                } else {
                    boolean ignore = false;
                    final TupleIterator iterator = trimmedList.tupleIterator();
                    while (iterator.forward()) {
                        iterator.currentToArray(tuple2, 0);
                        if (isSuperSet(tuple1, tuple2)) {
                            iterator.remove();
                        } else if (isSuperSet(tuple2, tuple1)
                            || isEqual(tuple1, tuple2))
                        {
                            ignore = true;
                            break;
                        }
                    }
                    if (!ignore) {
                        trimmedList.addTuple(tuple1);
                    }
                }
            }
            return trimmedList;
        }

        /**
         * Returns whether tuple1 is a superset of tuple2.
         *
         * @param tuple1 First tuple
         * @param tuple2 Second tuple
         * @return boolean Whether tuple1 is a superset of tuple2
         */
        public static boolean isSuperSet(Member[] tuple1, Member[] tuple2) {
            int parentLevelCount = 0;
            for (int i = 0; i < tuple1.length; i++) {
                Member member1 = tuple1[i];
                Member member2 = tuple2[i];

                if (!member2.isChildOrEqualTo(member1)) {
                    return false;
                }
                if (member1.getLevel().getDepth()
                    < member2.getLevel().getDepth())
                {
                    parentLevelCount++;
                }
            }
            return parentLevelCount > 0;
        }

        private static void checkIfAggregationSizeIsTooLarge(List list) {
            final IntegerProperty property =
                MondrianProperties.instance().MaxConstraints;
            final int maxConstraints = property.get();
            if (list.size() > maxConstraints) {
                throw newEvalException(
                    null,
                    "Aggregation is not supported over a list"
                    + " with more than " + maxConstraints + " predicates"
                    + " (see property " + property.getPath() + ")");
            }
        }

        public boolean dependsOn(Hierarchy hierarchy) {
            if (hierarchy.getDimension().isMeasures()) {
                return true;
            }
            return anyDependsButFirst(getCalcs(), hierarchy);
        }

        /**
         * In distinct Count aggregation, if tuple list is a result
         * m.children * n.children then it can be optimized to m * n
         *
         * <p>
         * E.g.
         * List consist of:
         *  (Gender.[F], [Store].[USA]),
         *  (Gender.[F], [Store].[USA].[OR]),
         *  (Gender.[F], [Store].[USA].[CA]),
         *  (Gender.[F], [Store].[USA].[WA]),
         *  (Gender.[F], [Store].[CANADA])
         *  (Gender.[M], [Store].[USA]),
         *  (Gender.[M], [Store].[USA].[OR]),
         *  (Gender.[M], [Store].[USA].[CA]),
         *  (Gender.[M], [Store].[USA].[WA]),
         *  (Gender.[M], [Store].[CANADA])
         * Can be optimized to:
         *  (Gender.[All Gender], [Store].[USA])
         *  (Gender.[All Gender], [Store].[CANADA])
         *
         * <p>The list has to contain each combination of its members, once.
         * {([F], [USA]), ([M], [CANADA])} is not {[All Gender]} * {[USA],
         * [CANADA]}, although it has all genders.
         *
         * @param tuples Tuples
         * @param reader Schema reader
         * @param measureGroup Cube
         * @return List with fewer tuples, or the same one
         */
        public static TupleList optimizeChildren(
            TupleList tuples,
            SchemaReader reader,
            RolapMeasureGroup measureGroup)
        {
            final List<Set<Member>> sets = new ArrayList<Set<Member>>();
            long combinationCount = 1;
            for (int i = 0; i < tuples.getArity(); i++) {
                final Set<Member> members =
                    new LinkedHashSet<Member>(tuples.slice(i));
                sets.add(members);
                combinationCount *= members.size();
            }
            if (combinationCount != tuples.size()
                || new HashSet<List<Member>>(tuples).size() != tuples.size())
            {
                return tuples;
            }
            boolean optimized = false;
            for (int i = 0; i < sets.size(); i++) {
                final Set<Member> members = sets.get(i);
                final Set<Member> optimizedMembers =
                    optimizeMemberSet(
                        new LinkedHashSet<Member>(members),
                        reader,
                        measureGroup);
                if (optimizedMembers.size() != members.size()) {
                    optimized = true;
                }
                sets.set(i, optimizedMembers);
            }
            return optimized ? crossProd(sets) : tuples;
        }

        private static Set<Member> optimizeMemberSet(
            Set<Member> members,
            SchemaReader reader,
            RolapMeasureGroup measureGroup)
        {
            boolean didOptimize;
            Set<Member> membersToBeOptimized = new LinkedHashSet<Member>();
            Set<Member> optimizedMembers = new LinkedHashSet<Member>();
            while (members.size() > 0) {
                Iterator<Member> iterator = members.iterator();
                Member first = iterator.next();
                if (first.isAll()) {
                    optimizedMembers.clear();
                    optimizedMembers.add(first);
                    return optimizedMembers;
                }
                membersToBeOptimized.add(first);
                iterator.remove();

                Member firstParentMember = first.getParentMember();
                while (iterator.hasNext()) {
                    Member current =  iterator.next();
                    if (current.isAll()) {
                        optimizedMembers.clear();
                        optimizedMembers.add(current);
                        return optimizedMembers;
                    }

                    Member currentParentMember = current.getParentMember();
                    if (firstParentMember == null
                        && currentParentMember == null
                        || (firstParentMember != null
                        && firstParentMember.equals(currentParentMember)))
                    {
                        membersToBeOptimized.add(current);
                        iterator.remove();
                    }
                }

                didOptimize =
                    firstParentMember != null
                    && membersToBeOptimized.size()
                        >= getChildCount(firstParentMember, reader)
                    && canOptimize(firstParentMember, measureGroup)
                    && removeChildren(
                        membersToBeOptimized, firstParentMember, reader);
                if (didOptimize) {
                    optimizedMembers.add(firstParentMember);
                }
                optimizedMembers.addAll(membersToBeOptimized);
                membersToBeOptimized.clear();

                if (members.size() == 0 && didOptimize) {
                    Set temp = members;
                    members = optimizedMembers;
                    optimizedMembers = temp;
                }
            }
            return optimizedMembers;
        }

        /**
         * Removes the children of a member from a set, if it has all of them.
         * The set may have other members whose parent it is, which are not
         * among its children, such as a calculated member.
         *
         * @param members Set of members
         * @param parentMember Parent member
         * @param reader Schema reader
         * @return Whether the children have been removed
         */
        private static boolean removeChildren(
            Set<Member> members,
            Member parentMember,
            SchemaReader reader)
        {
            final List<Member> children =
                reader.getMemberChildren(parentMember);
            if (children.isEmpty() || !members.containsAll(children)) {
                return false;
            }
            for (Member child : children) {
                members.remove(child);
            }
            return true;
        }

        /**
         * Returns whether tuples are equal. They must have the same length.
         *
         * @param tuple1 First tuple
         * @param tuple2 Second tuple
         * @return whether tuples are equal
         */
        private static boolean isEqual(Member[] tuple1, Member[] tuple2) {
            for (int i = 0; i < tuple1.length; i++) {
                if (!tuple1[i].getUniqueName().equals(
                        tuple2[i].getUniqueName()))
                {
                    return false;
                }
            }
            return true;
        }

        private static boolean canOptimize(
            Member parentMember,
            RolapMeasureGroup measureGroup)
        {
            return dimensionJoinsToBaseCube(
                parentMember.getDimension(), measureGroup)
                || !parentMember.isAll();
        }

        private static TupleList crossProd(List<Set<Member>> sets) {
            final List<TupleList> tupleLists = new ArrayList<TupleList>();
            for (Set<Member> set : sets) {
                tupleLists.add(
                    new UnaryTupleList(
                        new ArrayList<Member>(set)));
            }
            if (tupleLists.size() == 1) {
                return tupleLists.get(0);
            }
            return CrossJoinFunDef.mutableCrossJoin(tupleLists);
        }

        private static boolean dimensionJoinsToBaseCube(
            Dimension dimension,
            RolapMeasureGroup measureGroup)
        {
            return !measureGroup
                .nonJoiningDimensions(
                    Collections.singletonList((RolapCubeDimension) dimension))
                .iterator()
                .hasNext();
        }

        private static int getChildCount(
            Member parentMember,
            SchemaReader reader)
        {
            int childrenCountFromCache =
                reader.getChildrenCountFromCache(parentMember);
            if (childrenCountFromCache != -1) {
                return childrenCountFromCache;
            }
            return reader.getMemberChildren(parentMember).size();
        }
    }
}

// End AggregateFunDef.java