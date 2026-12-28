/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
*/
package mondrian.rolap;

import mondrian.calc.TupleList;
import mondrian.calc.impl.UnaryTupleList;
import mondrian.calcite.*;
import mondrian.mdx.*;
import mondrian.olap.*;
import mondrian.rolap.RankingExpression.NotInSqlException;
import mondrian.rolap.agg.*;
import mondrian.rolap.sql.*;
import mondrian.server.Locus;
import mondrian.spi.Dialect;
import mondrian.util.Pair;

import java.sql.SQLException;
import java.util.*;

/**
 * Translation into SQL of a call to <code>TopCount</code>,
 * <code>BottomCount</code> or <code>Filter</code>.
 *
 * @see RolapNativeRanking
 */
class Ranking {
    private final RolapEvaluator evaluator;
    private final Role role;
    private final Dialect dialect;

    /** Level of the members. */
    private RolapCubeLevel level;
    /** Ancestor of the members, or null if they are all those of the level. */
    private RolapMember ancestor;
    /** Sort key, or null. */
    private Exp key;
    private boolean ascending;
    /** Maximum number of members, or 0 if there is none. */
    private int count;
    /** Conditions on the names of members. */
    private final List<Exp> nameConditions = new ArrayList<Exp>();
    /** Conditions on measures. */
    private final List<Exp> conditions = new ArrayList<Exp>();

    /**
     * Members, of the level or above, that the role sees; empty if there is no
     * restriction.
     */
    private List<RolapMember> visibleMembers = Collections.emptyList();
    /** SQL of the name conditions; and that of the conditions on measures and
     * the sort key, with names of measures instead of columns. */
    private List<String> nameConditionsSql = Collections.emptyList();
    private List<String> translation;
    /** Context in which to read the measures, or null if there are none. */
    private RolapEvaluator context;
    /** Queries that read the measures, one for each measure group. */
    private final List<Facts> factsList = new ArrayList<Facts>();

    Ranking(RolapEvaluator evaluator) {
        this.evaluator = evaluator;
        this.role = evaluator.getSchemaReader().getRole();
        this.dialect = evaluator.getDialect();
    }

    // ~ Arguments ------------------------------------------------------------

    /**
     * Parses a call, and prepares its translation.
     *
     * @throws NotInSqlException if it cannot be computed in SQL
     */
    void parse(FunDef fun, Exp[] args) throws NotInSqlException {
        if (fun.getName().equalsIgnoreCase("Filter")) {
            addCondition(args[1]);
        } else {
            ascending = fun.getName().equalsIgnoreCase("BottomCount");
            if (!(args[1] instanceof Literal)
                || ((Literal) args[1]).getIntValue() <= 0)
            {
                throw new NotInSqlException(
                    "the number of elements is not a positive literal");
            }
            count = ((Literal) args[1]).getIntValue();
            key = args.length > 2 ? args[2] : null;
        }
        switch (dialect.getDatabaseProduct()) {
        case HSQLDB:
        case POSTGRESQL:
            break;
        default:
            // To add one: see LIMIT below, and RankingExpression.toDouble.
            throw new NotInSqlException(
                "it has not been tried with this database, "
                + dialect.getDatabaseProduct());
        }
        parseSet(args[0], false);
        if (!SqlContextConstraint.checkValidContext(
                evaluator, false, Collections.<RolapCubeLevel>emptyList(),
                false, new ArrayList<RolapMeasureGroup>()))
        {
            throw new NotInSqlException(
                "the query has no stored measure, or access to its facts is "
                + "restricted by a condition");
        }
        restrictMembers();
        createFacts();
    }

    /**
     * Finds the restrictions on the members, other than their measures.
     *
     * @throws NotInSqlException if they cannot be read by a simple query
     */
    private void restrictMembers() throws NotInSqlException {
        checkLevel();
        if (role.getAccess(level.getHierarchy()) == Access.CUSTOM) {
            visibleMembers =
                getVisibleMembers(
                    evaluator.getSchemaReader().getHierarchyRootMembers(
                        level.getHierarchy()),
                    level.getDepth());
        }
        nameConditionsSql =
            getNameConditionsSql(SqlQuery.newQuery(dialect, "names"));
    }

    /**
     * Returns the number of members of a set, without loading them.
     *
     * @param set Set
     * @return Number of members, or an upper bound if it is within the limit;
     *   0 if unknown
     */
    long getSize(Exp set) {
        try {
            parseSet(set, false);
        } catch (NotInSqlException e) {
            return 0;
        }
        final int cardinality =
            evaluator.getSchemaReader().getLevelCardinality(level, true, true);
        if (cardinality
            <= MondrianProperties.instance().RankingMemoryLimit.get())
        {
            return cardinality;
        }
        if (!conditions.isEmpty()) {
            return 0;
        }
        try {
            restrictMembers();
        } catch (NotInSqlException e) {
            return ancestor == null && nameConditions.isEmpty()
                && role.getAccess(level.getHierarchy()) == Access.ALL
                ? cardinality : 0;
        }
        return countMembers();
    }

    private long countMembers() {
        final Reader reader = new Reader(createConstraint());
        reader.addLevelMembers(
            level, level.getHierarchy().getMemberReader().getMemberBuilder(),
            null);
        final RolapSchema schema = evaluator.getCube().getSchema();
        final SqlStatement stmt =
            RolapUtil.executeQuery(
                schema.getInternalConnection().getDataSource(),
                "select count(*) from ("
                + reader.generateSelectForLevels(dialect, null, 0, 1).left
                + ") " + quote("s"),
                new Locus(
                    RolapUtil.executionFor(schema), "Ranking.countMembers",
                    "while counting members of " + level));
        try {
            stmt.getResultSet().next();
            ++stmt.rowCount;
            return stmt.getResultSet().getLong(1);
        } catch (SQLException e) {
            throw stmt.handle(e);
        } finally {
            stmt.close();
        }
    }

    private void parseSet(Exp set, boolean named) throws NotInSqlException {
        if (set instanceof NamedSetExpr) {
            parseSet(((NamedSetExpr) set).getNamedSet().getExp(), true);
            return;
        }
        if (set instanceof ResolvedFunCall) {
            final ResolvedFunCall call = (ResolvedFunCall) set;
            final String name = call.getFunName().toUpperCase();
            final Exp[] args = call.getArgs();
            if (name.equals("{}") && args.length == 1) {
                parseSet(args[0], named);
                return;
            } else if (name.equals("FILTER") && !named) {
                // The condition of a named set has another context.
                addCondition(args[1]);
                parseSet(args[0], false);
                return;
            } else if (name.equals("MEMBERS")
                && args[0] instanceof LevelExpr)
            {
                level = (RolapCubeLevel) ((LevelExpr) args[0]).getLevel();
                return;
            } else if (name.equals("CHILDREN")
                && getMember(args[0], named) != null)
            {
                ancestor = getMember(args[0], named);
                level = ancestor.getLevel().getChildLevel();
            } else if (name.equals("DESCENDANTS")
                && args.length == 2
                && getMember(args[0], named) != null
                && args[1] instanceof LevelExpr)
            {
                ancestor = getMember(args[0], named);
                level = (RolapCubeLevel) ((LevelExpr) args[1]).getLevel();
            }
            if (level != null && !ancestor.isCalculated() && !ancestor.isNull()
                && ancestor.getDepth() <= level.getDepth())
            {
                return;
            }
        }
        throw new NotInSqlException(
            "'" + Util.unparse(set) + "' is neither the members of a level nor "
            + "the children or descendants of a member");
    }

    /**
     * Returns the member that an expression stands for, a member or
     * <code>[Hierarchy].CurrentMember</code>, whose short form is
     * <code>[Hierarchy]</code>; or null if it is neither.
     */
    private RolapMember getMember(Exp exp, boolean named) {
        if (exp instanceof MemberExpr) {
            return (RolapMember) ((MemberExpr) exp).getMember();
        }
        if (exp instanceof ResolvedFunCall
            && ((ResolvedFunCall) exp).getFunName().equals("CurrentMember"))
        {
            exp = ((ResolvedFunCall) exp).getArg(0);
        }
        // The current member of a named set is that of another context.
        return exp instanceof HierarchyExpr && !named
            ? unwrap(
                evaluator.getContext(((HierarchyExpr) exp).getHierarchy()))
            : null;
    }

    private static RolapMember unwrap(Member member) {
        return member instanceof RolapHierarchy.LimitedRollupMember
            ? ((RolapHierarchy.LimitedRollupMember) member).member
            : (RolapMember) member;
    }

    private void addCondition(Exp exp) {
        exp = RankingExpression.unwrap(exp);
        if (exp instanceof ResolvedFunCall
            && ((ResolvedFunCall) exp).getFunName().equalsIgnoreCase("AND"))
        {
            addCondition(((ResolvedFunCall) exp).getArg(0));
            addCondition(((ResolvedFunCall) exp).getArg(1));
        } else if (isNameCondition(exp)) {
            nameConditions.add(exp);
        } else {
            conditions.add(exp);
        }
    }

    /** Returns whether a condition consists of MATCHES operators only. */
    private static boolean isNameCondition(Exp exp) {
        exp = RankingExpression.unwrap(exp);
        if (!(exp instanceof ResolvedFunCall)) {
            return false;
        }
        final String name = ((ResolvedFunCall) exp).getFunName().toUpperCase();
        if (!Arrays.asList("NOT", "AND", "OR").contains(name)) {
            return name.equals("MATCHES");
        }
        for (Exp arg : ((ResolvedFunCall) exp).getArgs()) {
            if (!isNameCondition(arg)) {
                return false;
            }
        }
        return true;
    }

    private void checkLevel() throws NotInSqlException {
        boolean plain = level.isSimple() && !level.isAll()
            && !SqlTupleReader.isBridgedLevel(level);
        for (RolapCubeLevel l = level; l != null; l = l.getParentLevel()) {
            plain &= l.getHideMemberCondition()
                == RolapLevel.HideMemberCondition.Never;
        }
        if (!plain) {
            throw new NotInSqlException(
                "level " + level.getUniqueName() + " is that of all members, "
                + "of a parent-child or ragged hierarchy, or many-to-many");
        }
        final Access access = role.getAccess(level.getHierarchy());
        if (access != Access.ALL && access != Access.CUSTOM
            || !role.canAccess(level))
        {
            throw new NotInSqlException(
                "the role has no access to level " + level.getUniqueName());
        }
    }

    private List<String> getNameConditionsSql(SqlQuery query)
        throws NotInSqlException
    {
        final RolapNativeSql sql =
            new RolapNativeSql(query, null, evaluator, level);
        final List<String> list = new ArrayList<String>();
        for (Exp exp : nameConditions) {
            final String condition = sql.generateFilterCondition(exp);
            if (condition == null) {
                throw RankingExpression.notInSql(exp);
            }
            list.add(condition);
        }
        return list;
    }

    // ~ Context --------------------------------------------------------------

    /**
     * Returns the members that the role sees entirely, among given members and
     * their descendants down to a given depth. At that depth, returns also
     * members that the role sees in part.
     */
    private List<RolapMember> getVisibleMembers(
        List<? extends Member> members, int maxDepth)
        throws NotInSqlException
    {
        final Hierarchy hierarchy = members.get(0).getHierarchy();
        final Role.HierarchyAccess access = role.getAccessDetails(hierarchy);
        final int depth = Math.min(maxDepth, access.getBottomLevelDepth());
        final List<RolapMember> list = new ArrayList<RolapMember>();
        for (Member member : members) {
            list.add(unwrap(member));
        }
        boolean partial = false;
        for (RolapMember member : list) {
            partial |= access.getAccess(member) != Access.ALL
                || access.hasInaccessibleDescendants(member);
        }
        if (partial && list.get(0).getDepth() < depth) {
            return getVisibleMembers(
                evaluator.getSchemaReader().getMemberChildren(
                    Util.<Member>cast(list)),
                maxDepth);
        }
        if (list.size() > MondrianProperties.instance().MaxConstraints.get()) {
            throw new NotInSqlException(
                "the role sees too many separate members of "
                + hierarchy.getUniqueName());
        }
        return list;
    }

    /**
     * Returns the members whose facts make up the total of a member, if the
     * role sees only a part of it.
     */
    private List<RolapMember> getTotalMembers(List<? extends Member> members)
        throws NotInSqlException
    {
        final Hierarchy hierarchy = members.get(0).getHierarchy();
        switch (role.getAccessDetails(hierarchy).getRollupPolicy()) {
        case FULL:
            return Collections.emptyList();
        case PARTIAL:
            return getVisibleMembers(
                members, hierarchy.getLevelList().size() - 1);
        default:
            throw new NotInSqlException(
                "the role hides totals of " + hierarchy.getUniqueName());
        }
    }

    /**
     * Returns the context in which to read the measures: that of the call,
     * except the hierarchy of the members. A compound slicer, and a member of
     * which the role sees only a part, are replaced by the members that they
     * consist of.
     */
    private RolapEvaluator createContext() throws NotInSqlException {
        final SchemaReader schemaReader = evaluator.getSchemaReader();
        final RolapCubeHierarchy hierarchy = level.getHierarchy();
        RolapEvaluator context = evaluator.push();
        context.setContext(hierarchy.getAllMember());
        for (RolapMember member : evaluator.getMembers()) {
            if (member.getHierarchy().equals(hierarchy)) {
                continue;
            }
            if (member instanceof RolapResult.CompoundSlicerRolapMember) {
                final TupleList list =
                    ((RolapResult.CompoundSlicerRolapMember) member)
                        .getTupleList();
                checkDisjoint(list);
                context = (RolapEvaluator) context.pushAggregation(list);
            } else if (member instanceof RolapHierarchy.LimitedRollupMember) {
                context = pushTotal(
                    context, Collections.singletonList(member));
            } else if (member.isCalculated() && !member.isMeasure()) {
                throw new NotInSqlException(
                    member.getUniqueName() + " is calculated");
            }
        }
        if (role.getAccess(hierarchy) == Access.CUSTOM) {
            context = pushTotal(
                context, schemaReader.getHierarchyRootMembers(hierarchy));
        }
        return context;
    }

    private RolapEvaluator pushTotal(
        RolapEvaluator context, List<? extends Member> members)
        throws NotInSqlException
    {
        final List<RolapMember> list = getTotalMembers(members);
        return list.isEmpty()
            ? context
            : (RolapEvaluator) context.pushAggregation(
                new UnaryTupleList(Util.<Member>cast(list)));
    }

    /**
     * Checks that tuples have no fact in common, hence that their total is the
     * same whether they are added up or read together.
     */
    private void checkDisjoint(List<List<Member>> list)
        throws NotInSqlException
    {
        boolean disjoint =
            new HashSet<List<Member>>(list).size() == list.size();
        for (List<Member> tuple : list) {
            for (int i = 0; i < tuple.size(); i++) {
                final Member member = tuple.get(i);
                disjoint &= !member.isCalculated()
                    && !member.isMeasure()
                    && !member.getHierarchy().equals(level.getHierarchy())
                    && member.getLevel().equals(list.get(0).get(i).getLevel());
            }
        }
        if (!disjoint) {
            throw new NotInSqlException(
                "members of the slicer are calculated, repeated, or of several "
                + "levels");
        }
    }

    // ~ Measures -------------------------------------------------------------

    private void createFacts() throws NotInSqlException {
        final Set<RolapStoredMeasure> measures =
            new LinkedHashSet<RolapStoredMeasure>();
        translation = translate(
            measure -> {
                measures.add(measure);
                return measure.getUniqueName();
            });
        if (measures.isEmpty()) {
            return;
        }
        final Map<RolapMeasureGroup, List<RolapStoredMeasure>> map =
            new LinkedHashMap<RolapMeasureGroup, List<RolapStoredMeasure>>();
        for (RolapStoredMeasure measure : measures) {
            Util.putMulti(map, measure.getMeasureGroup(), measure);
        }
        context = createContext();
        for (List<RolapStoredMeasure> list : map.values()) {
            factsList.add(
                new Facts("f" + factsList.size(), context, level, list));
        }
    }

    /**
     * Translates the conditions on measures, then the sort key if there is one.
     */
    private List<String> translate(RankingExpression.Columns columns)
        throws NotInSqlException
    {
        final RankingExpression translator =
            new RankingExpression(dialect, columns);
        final List<String> list = new ArrayList<String>();
        for (Exp condition : conditions) {
            list.add(translator.condition(condition, false));
        }
        if (key != null) {
            list.add(translator.number(key));
        }
        return list;
    }

    /** Query that reads measures of a measure group, by member. */
    private static class Facts {
        final String alias;
        final List<RolapStoredMeasure> measures;
        /** Null if there are no facts in this context. */
        private final GroupingSetsList groupingSets;
        private final List<StarPredicate> compoundPredicates;
        private final List<RolapStar.Column> keyColumns =
            new ArrayList<RolapStar.Column>();

        Facts(
            String alias,
            RolapEvaluator context,
            RolapCubeLevel level,
            List<RolapStoredMeasure> measures)
            throws NotInSqlException
        {
            this.alias = alias;
            this.measures = measures;
            final RolapMeasureGroup measureGroup =
                measures.get(0).getMeasureGroup();
            int distinctCount = 0;
            for (RolapStoredMeasure measure : measures) {
                context.setContext(measure);
                if (!measureGroup.isDefinedAt(level)
                    || context.isStoredMeasureUnknown())
                {
                    throw new NotInSqlException(
                        measure.getUniqueName() + " is not known by member of "
                        + level.getUniqueName() + " in this context");
                }
                if (!measure.getStarMeasure().getDatatype().isNumeric()) {
                    throw new NotInSqlException(
                        measure.getUniqueName() + " is not a number");
                }
                distinctCount += measure.getAggregator().isDistinct() ? 1 : 0;
            }
            final Dialect dialect = context.getDialect();
            if (distinctCount > 0 && !dialect.allowsCountDistinct()
                || distinctCount > 1
                && !(dialect.allowsMultipleCountDistinct()
                    && dialect.allowsMultipleDistinctSqlMeasures()))
            {
                throw new NotInSqlException(
                    "the database cannot count that many distinct values");
            }
            for (RolapSchema.PhysColumn column
                : level.getAttribute().getKeyList())
            {
                final RolapStar.Column starColumn =
                    measureGroup.getRolapStarColumn(
                        level.cubeDimension, column, false);
                if (starColumn == null) {
                    throw new NotInSqlException(
                        measures.get(0).getUniqueName() + " has no "
                        + level.getUniqueName());
                }
                keyColumns.add(starColumn);
            }
            final CellRequest request =
                RolapAggregationManager.makeRequest(context);
            if (request == null || request.isUnsatisfiable()) {
                groupingSets = null;
                compoundPredicates = null;
                return;
            }
            for (RolapStar.Column column : keyColumns) {
                request.addConstrainedColumn(column, null);
            }
            final AggregationKey aggregationKey =
                AggregationKey.create(request);
            compoundPredicates = aggregationKey.getCompoundPredicateList();
            groupingSets = createGroupingSets(request, aggregationKey);
            final List<Segment> segments = groupingSets.getDefaultSegments();
            final RolapStar star = groupingSets.getStar();
            if (CalcitePlannerAdapters.isPredicateSecuredLoad(segments, star)
                || CalcitePlannerAdapters.isBridgeMemberSecuredLoad(
                    segments, star)
                || CalcitePlannerAdapters.touchesCurrencyConversion(
                    segments, star))
            {
                throw new NotInSqlException(
                    "access to the facts is restricted, or currencies are "
                    + "converted");
            }
        }

        /** Describes the query as if to load the cells of all members. */
        private GroupingSetsList createGroupingSets(
            CellRequest request, AggregationKey aggregationKey)
        {
            final RolapStar.Column[] columns = request.getConstrainedColumns();
            final StarColumnPredicate[] predicates =
                new StarColumnPredicate[columns.length];
            for (int i = 0; i < columns.length; i++) {
                predicates[i] = request.getValueAt(i) != null
                    ? request.getValueAt(i)
                    : Predicates.wildcard(
                        new PredicateColumn(
                            RolapSchema.BadRouter.INSTANCE,
                            columns[i].getExpression()),
                        true);
            }
            final List<RolapStar.Measure> starMeasures =
                new ArrayList<RolapStar.Measure>();
            for (RolapStoredMeasure measure : measures) {
                starMeasures.add(measure.getStarMeasure());
            }
            final GroupingSetsCollector collector =
                new GroupingSetsCollector(true);
            new Aggregation(aggregationKey).load(
                null, 0, columns, starMeasures, predicates, null, collector,
                null);
            return new GroupingSetsList(collector.getGroupingSets());
        }

        /**
         * Generates the query, as {@link SegmentLoader} does.
         * Columns are c0, c1 etc. then m0, m1 etc.
         */
        String generateSql() {
            final List<String> names = new ArrayList<String>();
            for (int i = 0; i < groupingSets.getDefaultColumns().length; i++) {
                names.add("c" + i);
            }
            for (int i = 0; i < measures.size(); i++) {
                names.add("m" + i);
            }
            final String sql =
                SegmentLoader.generateCalciteSql(
                    groupingSets.getGroupingSets(), compoundPredicates, names);
            return sql != null
                ? sql
                : AggregationManager.generateSql(
                    groupingSets, compoundPredicates).left;
        }

        /** Returns the name of the column that holds a measure. */
        String getColumn(RolapStoredMeasure measure) {
            final List<Segment> segments = groupingSets.getDefaultSegments();
            for (int i = 0; i < segments.size(); i++) {
                if (segments.get(i).measure == measure.getStarMeasure()) {
                    return "m" + i;
                }
            }
            throw new AssertionError(measure);
        }

        /** Returns the names of the columns that identify the member. */
        List<String> getKeyColumns() {
            final List<String> list = new ArrayList<String>();
            for (RolapStar.Column column : keyColumns) {
                list.add(
                    "c" + Arrays.asList(groupingSets.getDefaultColumns())
                        .indexOf(column));
            }
            return list;
        }
    }

    // ~ Query ----------------------------------------------------------------

    /** Returns the set of members, regardless of conditions on measures. */
    CrossJoinArg getArg() {
        return new DescendantsCrossJoinArg(level, ancestor);
    }

    /** Returns the maximum number of members, or 0 if there is none. */
    int getCount() {
        return count;
    }

    /** Restricts the members, regardless of facts. */
    TupleConstraint createConstraint() {
        return new MembersConstraint();
    }

    private class MembersConstraint implements TupleConstraint {
        public void addConstraint(
            SqlQueryBuilder queryBuilder, RolapStarSet starSet)
        {
            getArg().addConstraint(queryBuilder, starSet);
            if (!visibleMembers.isEmpty()
                && !visibleMembers.get(0).isAll())
            {
                SqlConstraintUtils.addMemberConstraint(
                    queryBuilder, starSet, visibleMembers, true, false, false);
            }
            for (String condition : nameConditionsSql) {
                queryBuilder.sqlQuery.addHaving(condition);
            }
            // This is a subquery.
            queryBuilder.sqlQuery.clearOrderBy();
        }

        public void addLevelConstraint(
            SqlQuery query, RolapStarSet starSet, RolapCubeLevel level)
        {
        }

        public MemberChildrenConstraint getMemberChildrenConstraint(
            RolapMember parent)
        {
            // These are not all children.
            return null;
        }

        public Evaluator getEvaluator() {
            return evaluator;
        }

        public List<RolapMeasureGroup> getMeasureGroupList() {
            return Collections.emptyList();
        }

        public boolean isJoinRequired() {
            return false;
        }

        /** Identifies everything that the query depends on. */
        public Object getCacheKey() {
            final List<Object> list = new ArrayList<Object>();
            list.add(Ranking.class);
            list.add(evaluator.getCube().getSchema().getFlushCount());
            list.add(role.getAccess(level.getHierarchy()) == Access.CUSTOM
                ? role : null);
            list.add(nameConditionsSql);
            list.add(Arrays.asList(count, ascending, translation));
            if (context != null) {
                list.addAll(
                    Util.subList(Arrays.asList(context.getMembers()), 1));
                list.add(context.getAggregationLists());
            }
            return list;
        }
    }

    /** Reads the members, in order. */
    private class Reader extends SqlTupleReader {
        Reader(TupleConstraint constraint) {
            super(constraint);
        }

        @Override
        protected boolean isTranslatable() {
            return false;
        }

        @Override
        protected List<Member> bumpNullMember(List<Member> members) {
            return members;
        }

        @Override
        Pair<String, List<SqlStatement.Type>> makeLevelMembersSql(
            Dialect dialect)
        {
            final Pair<String, List<SqlStatement.Type>> members =
                generateSelectForLevels(dialect, null, 0, 1);
            return Pair.of(
                generateSql(
                    members.left, members.right.size(),
                    targets.get(0).columnLayout.levelLayoutMap),
                members.right);
        }
    }

    SqlTupleReader createReader(TupleConstraint constraint) {
        return new Reader(constraint);
    }

    /**
     * Generates the query.
     *
     * @param membersSql Query that reads the members
     * @param columnCount Number of its columns: c0, c1 etc.
     * @param layouts Columns of each level
     */
    private String generateSql(
        String membersSql,
        int columnCount,
        Map<RolapCubeLevel, LevelColumnLayout<Integer>> layouts)
    {
        final List<String> names = new ArrayList<String>();
        final List<String> columns = new ArrayList<String>();
        for (int i = 0; i < columnCount; i++) {
            names.add("c" + i);
            columns.add(column("s", "c" + i) + " as " + quote("c" + i));
        }
        final List<String> keys = new ArrayList<String>();
        for (int ordinal : layouts.get(level).getKeys()) {
            keys.add("c" + ordinal);
        }
        final StringBuilder buf = new StringBuilder("select ")
            .append(String.join(", ", columns)).append(" from ");
        if (factsList.isEmpty()) {
            buf.append("(").append(membersSql).append(") ").append(quote("s"));
        } else {
            appendSubquery(buf, membersSql, names, keys, "s");
        }
        for (Facts facts : factsList) {
            if (facts.groupingSets == null) {
                continue;
            }
            final List<String> measureNames = new ArrayList<String>();
            for (RolapStoredMeasure measure : facts.measures) {
                measureNames.add(facts.getColumn(measure));
            }
            buf.append(" left join ");
            appendSubquery(
                buf, facts.generateSql(), measureNames, facts.getKeyColumns(),
                facts.alias);
            String separator = " on ";
            for (int i = 0; i < keys.size(); i++) {
                for (String name : new String[] {"k" + i, "n" + i}) {
                    buf.append(separator).append(column(facts.alias, name))
                        .append(" = ").append(column("s", name));
                    separator = " and ";
                }
            }
        }
        final List<String> list;
        try {
            list = translate(this::getMeasureColumn);
        } catch (NotInSqlException e) {
            throw new AssertionError(e);
        }
        final List<String> orders = new ArrayList<String>();
        if (key != null) {
            orders.add(
                dialect.generateOrderItem(
                    list.remove(list.size() - 1), true, ascending, true));
        }
        if (!list.isEmpty()) {
            buf.append(" where ").append(String.join(" and ", list));
        }
        addNaturalOrder(orders, layouts);
        buf.append(" order by ").append(String.join(", ", orders));
        if (count > 0) {
            buf.append(" limit ").append(count);
        }
        return buf.toString();
    }

    /**
     * Appends a subquery, with columns k0, n0, k1, n1 etc. that identify a
     * member: n is 1 if the key is null, 0 otherwise. A condition that is not
     * an equality between columns would prevent a hash join; and HSQLDB does
     * not allow it in an outer join.
     */
    private void appendSubquery(
        StringBuilder buf,
        String sql,
        List<String> names,
        List<String> keys,
        String alias)
    {
        buf.append("(select ");
        for (String name : names) {
            buf.append(quote(name)).append(", ");
        }
        for (int i = 0; i < keys.size(); i++) {
            final String key = quote(keys.get(i));
            buf.append(i > 0 ? ", " : "").append("COALESCE(")
                .append(key).append(", ")
                .append(
                    getAnyValue(level.getAttribute().getKeyList().get(i)))
                .append(") as ").append(quote("k" + i))
                .append(", CASE WHEN ").append(key)
                .append(" IS NULL THEN 1 ELSE 0 END as ")
                .append(quote("n" + i));
        }
        buf.append(" from (").append(sql).append(") ").append(quote("q"))
            .append(") ").append(quote(alias));
    }

    /** Returns a literal of the type of a column. */
    private String getAnyValue(RolapSchema.PhysColumn column) {
        final Object value;
        switch (column.getDatatype()) {
        case Date:
            value = new java.sql.Date(0);
            break;
        case Time:
            value = new java.sql.Time(0);
            break;
        case Timestamp:
            value = new java.sql.Timestamp(0);
            break;
        case Boolean:
            value = false;
            break;
        case String:
            value = "0";
            break;
        default:
            value = 0;
        }
        final StringBuilder buf = new StringBuilder();
        column.getDatatype().quoteValue(buf, dialect, value);
        return buf.toString();
    }

    private String getMeasureColumn(RolapStoredMeasure measure) {
        for (Facts facts : factsList) {
            if (facts.measures.contains(measure)) {
                return facts.groupingSets == null
                    ? null
                    : column(facts.alias, facts.getColumn(measure));
            }
        }
        throw new AssertionError(measure);
    }

    /** Adds the order that members have in their hierarchy. */
    private void addNaturalOrder(
        List<String> orders,
        Map<RolapCubeLevel, LevelColumnLayout<Integer>> layouts)
    {
        final Set<Integer> ordinals = new LinkedHashSet<Integer>();
        boolean nullFirst = ancestor == null;
        for (RolapCubeLevel l
            : level.getHierarchy().getLevelList().subList(
                0, level.getDepth() + 1))
        {
            final LevelColumnLayout<Integer> layout = layouts.get(l);
            if (l.isAll()) {
                continue;
            }
            switch (layout.getOrderBySource()) {
            case NAME:
                ordinals.add(layout.getNameKey());
                break;
            case MAPPED:
                ordinals.addAll(layout.getOrderByKeys());
                break;
            }
            // SqlTupleReader puts a null member first if it comes last.
            nullFirst &= ordinals.isEmpty() && l == level;
            ordinals.addAll(layout.getKeys());
        }
        nullFirst &= ordinals.size() == 1;
        for (int ordinal : ordinals) {
            orders.add(
                dialect.generateOrderItem(
                    column("s", "c" + ordinal), true, true, !nullFirst));
        }
    }

    private String quote(String name) {
        return dialect.quoteIdentifier(name);
    }

    private String column(String table, String column) {
        return dialect.quoteIdentifier(table, column);
    }
}

// End Ranking.java
