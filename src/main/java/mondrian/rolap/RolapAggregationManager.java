/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// Copyright (C) 2001-2005 Julian Hyde
// Copyright (C) 2005-2014 Pentaho and others
// All Rights Reserved.
//
// jhyde, 30 August, 2001
*/
package mondrian.rolap;

import mondrian.olap.*;
import mondrian.resource.MondrianResource;
import mondrian.rolap.agg.*;

import java.util.*;

/**
 * <code>RolapAggregationManager</code> manages all
 * {@link mondrian.rolap.agg.Segment}s in the system.
 *
 * <p> The bits of the implementation which depend upon dimensional concepts
 * <code>RolapMember</code>, etc.) live in this class, and the other bits live
 * in the derived class, {@link mondrian.rolap.agg.AggregationManager}.
 *
 * @author jhyde
 * @since 30 August, 2001
 */
public abstract class RolapAggregationManager {

    /**
     * Creates the RolapAggregationManager.
     */
    protected RolapAggregationManager() {
    }

    /**
     * Creates a request to evaluate the cell identified by
     * <code>members</code>.
     *
     * <p>If any of the members is the null member, returns
     * null, since there is no cell. If the measure is calculated, returns
     * null.
     *
     * @param members Set of members which constrain the cell
     * @return Cell request, or null if the request is unsatisfiable
     */
    public static CellRequest makeRequest(final Member[] members)
    {
        return makeCellRequest(members, false, false, null, null, null);
    }

    /**
     * Creates a request for the fact-table rows underlying the cell identified
     * by <code>members</code>.
     *
     * <p>If any of the members is the null member, returns null, since there
     * is no cell. If the measure is calculated, returns null.
     *
     * @param members           Set of members which constrain the cell
     *
     * @param extendedContext   If true, add non-constraining columns to the
     *                          query for levels below each current member.
     *                          This additional context makes the drill-through
     *                          queries easier for humans to understand.
     *
     * @param cube              Cube
     * @return Cell request, or null if the request is unsatisfiable
     */
    public static DrillThroughCellRequest makeDrillThroughRequest(
        final List<RolapMember> members,
        final boolean extendedContext,
        RolapCube cube,
        List<Exp> fieldsList)
    {
        assert cube != null;
        return (DrillThroughCellRequest) makeCellRequest(
            members, true, extendedContext, cube, fieldsList, null);
    }

    /**
     * Creates a request to evaluate the cell identified by the context
     * specified in <code>evaluator</code>.
     *
     * <p>If any of the members from the context is the null member, returns
     * null, since there is no cell. If the measure is calculated, returns
     * null.
     *
     * @param evaluator the cell specified by the evaluator context
     * @return Cell request, or null if the request is unsatisfiable
     */
    public static CellRequest makeRequest(
        RolapEvaluator evaluator)
    {
        final RolapMember[] currentMembers = evaluator.getNonAllMembers();
        final RolapStoredMeasure measure =
            (RolapStoredMeasure) currentMembers[0];

        final List<FactCondition> conditions = new ArrayList<FactCondition>();
        for (FactGroup factGroup : evaluator.getFactGroups()) {
            conditions.add(factGroup.getCondition(measure.getMeasureGroup()));
        }
        final FactCondition condition = FactCondition.and(conditions);
        if (condition == FactCondition.NONE) {
            return null;
        }
        final CellRequest request =
            makeCellRequest(
                currentMembers,
                false,
                false,
                null,
                null,
                evaluator);
        if (request != null) {
            request.setCondition(condition);
        }
        return request;
    }

    private static CellRequest makeCellRequest(
        final Member[] members,
        boolean drillThrough,
        final boolean extendedContext,
        RolapCube cube,
        List<Exp> fieldsList,
        Evaluator evaluator)
    {
        final List<RolapMember> rolapMembers =
            new ArrayList<RolapMember>((List) Arrays.asList(members));
        return makeCellRequest(
            rolapMembers,
            drillThrough,
            extendedContext,
            cube,
            fieldsList,
            evaluator);
    }

    private static CellRequest makeCellRequest(
        final List<RolapMember> memberList,
        boolean drillThrough,
        final boolean extendedContext,
        RolapCube cube,
        List<Exp> fieldsList,
        Evaluator evaluator)
    {
        // Need cube for drill-through requests
        assert drillThrough == (cube != null);

        if (extendedContext) {
            assert drillThrough;
        }

        final RolapStoredMeasure measure;
        if (drillThrough) {
            cube = RolapCell.chooseDrillThroughCube(memberList, cube);
            if (cube == null) {
                return null;
            }
            if (memberList.size() > 0
                && memberList.get(0) instanceof RolapStoredMeasure)
            {
                measure = (RolapStoredMeasure) memberList.get(0);
            } else {
                measure = (RolapStoredMeasure) cube.getMeasures().get(0);
            }
        } else {
            if (memberList.size() > 0
                && memberList.get(0) instanceof RolapStoredMeasure)
            {
                measure = (RolapStoredMeasure) memberList.get(0);
            } else {
                return null;
            }
        }

        final RolapMeasureGroup measureGroup = measure.getMeasureGroup();
        final RolapStar.Measure starMeasure = measure.getStarMeasure();
        assert starMeasure != null;

        if (drillThrough) {
            // This is a drillthrough request.
            DrillThroughCellRequest request =
                new DrillThroughCellRequest(starMeasure, extendedContext);
            if (fieldsList != null
                && fieldsList.size() > 0)
            {
                // Since a field list was specified, there will be some columns
                // to include in the result set & others that we don't. This
                // happens when the MDX is a DRILLTHROUGH operation and
                // includes a RETURN clause which specified exactly which
                // fields to return.
                final SchemaReader reader = cube.getSchemaReader().withLocus();
                for (Exp exp : fieldsList) {
                    final OlapElement member =
                        reader.lookupCompound(
                            cube,
                            Util.parseIdentifier(exp.toString()),
                            false,
                            Category.Unknown);
                    if (member == null) {
                        throw MondrianResource.instance()
                            .DrillthroughUnknownMemberInReturnClause
                                .ex(exp.toString());
                    }
                    addDrillthroughColumn(member, measureGroup, request);
                }
            }

            // Sort the members.  Columns will be added to
            // DrillThroughCellRequest which will preserve the order
            // they are added.
            Collections.sort(
                memberList,
                new CubeOrderedMemberLevelComparator(cube.getDimensionList()));

            // Iterate over members.
            for (RolapMember member : memberList) {
                if (member.getHierarchy().getRolapHierarchy().closureFor
                    != null)
                {
                    // If this gets called for an internal "closure" level,
                    // we skip this level.
                    // REVIEW: Why should this ever happen??
                    continue;
                }
                // Start by constraining the request on the current member.
                // This will result in a SQL with a WHERE clause which will
                // limit the rows to those covered by the current cell.
                RolapCubeLevel level = member.getLevel();
                final boolean needToReturnNull =
                    level.getLevelReader().constrainRequest(
                        member, measureGroup, request);
                if (needToReturnNull) {
                    return null;
                }
                if (fieldsList == null
                    || fieldsList.size() == 0)
                {
                    // There was no RETURN clause in the query.
                    // We add the key columns of the non-all members
                    // which are part of the evaluator.
                    // This is the default behavior.
                    if (member.getDimension().isMeasures()) {
                        // Measures are a bit different.
                        if (!member.isCalculated()) {
                            request.addDrillThroughMeasure(
                                ((RolapStoredMeasure)member).getStarMeasure(),
                                member.getName());
                        }
                    } else {
                        // We can't add 'all' levels, since they don't
                        // map to a DB column.
                        if (!level.isAll()) {
                            addNonConstrainingColumns(
                                level, measureGroup, request);
                            if (extendedContext) {
                                while (level.getChildLevel() != null) {
                                    level = level.getChildLevel();
                                    addNonConstrainingColumns(
                                        level, measureGroup, request);
                                }
                            }
                        }
                    }
                }
            }
            return request;
        } else {
            // This is the code path for regular cell requests.
            // For each member in the evaluator, we constrain the request.
            CellRequest request =
                new CellRequest(starMeasure, extendedContext, drillThrough);
            for (RolapMember member : Util.subList(memberList, 1)) {
                if (
                    member instanceof
                        RestrictedMemberReader.MultiCardinalityDefaultMember)
                {
                    continue;
                }
                final RolapCubeLevel level = member.getLevel();
                final boolean needToReturnNull =
                    level.getLevelReader().constrainRequest(
                        member, measureGroup, request);
                if (needToReturnNull) {
                    // check to see if the current member is part of an ignored
                    // unrelated dimension
                    if (evaluator == null
                        || !evaluator.mightReturnNullForUnrelatedDimension()
                        || evaluator.needToReturnNullForUnrelatedDimension(
                            new Member[] {member})) {
                        return null;
                    }
                }
            }
            return request;
        }
    }

    /**
     * Adds the key columns as non-constraining columns. For
     * example, if they asked for [Gender].[M], [Store].[USA].[CA]
     * then the following levels are in play:<ul>
     *   <li>Gender = 'M'
     *   <li>Marital Status not constraining
     *   <li>Nation = 'USA'
     *   <li>State = 'CA'
     *   <li>City not constraining
     * </ul>
     *
     * <p>Note that [Marital Status] column is present by virtue of
     * the implicit [Marital Status].[All] member. Hence the SQL
     *
     *   <blockquote><pre>
     *   select [Marital Status], [City]
     *   from [Star]
     *   where [Gender] = 'M'
     *   and [Nation] = 'USA'
     *   and [State] = 'CA'
     *   </pre></blockquote>
     *
     * @param level Level to constrain
     * @param measureGroup Measure group
     * @param request Cell request
     */
    private static void addNonConstrainingColumns(
        RolapCubeLevel level,
        final RolapMeasureGroup measureGroup,
        final CellRequest request)
    {
        List<RolapCubeLevel> levels = new ArrayList<RolapCubeLevel>();
        if (request.extendedContext) {
            // As per the API, if extendedContext is set to
            // true, we must also add columns for the sub
            // levels of the members which are part of the
            // evaluator. This will ventilate the results
            // and make it more human friendly.
            do {
                levels.add(level);
                level = level.getChildLevel();
            } while (level != null);
        } else {
            levels.add(level);
        }
        for (RolapCubeLevel currentLevel : levels) {
            for (RolapSchema.PhysColumn column
                : currentLevel.attribute.getKeyList())
            {
                RolapStar.Column starColumn =
                    measureGroup.getRolapStarColumn(
                        currentLevel.cubeDimension,
                        column);
                if (starColumn != null) {
                    request.addConstrainedColumn(starColumn, null);
                }
                if (request instanceof DrillThroughCellRequest) {
                    ((DrillThroughCellRequest) request)
                        .addDrillThroughColumn(
                            starColumn,
                            currentLevel.getName());
                }
            }
        }
    }

    private static void addDrillthroughColumn(
        final OlapElement element,
        final RolapMeasureGroup measureGroup,
        final DrillThroughCellRequest request)
    {
        final RolapCubeLevel level;
        if (element.getDimension().isMeasures()) {
            // Measures are a bit different.
            request.addDrillThroughMeasure(
                ((RolapStoredMeasure)element).getStarMeasure(),
                element.getName());
            return;
        } else if (element instanceof RolapCubeLevel) {
            level = (RolapCubeLevel) element;
        } else if (element instanceof RolapCubeDimension) {
            RolapCubeHierarchy hierarchy =
                (RolapCubeHierarchy) element.getHierarchy();
            if (hierarchy.getLevelList().get(0).isAll()) {
                level = hierarchy.getLevelList().get(1);
            } else {
                level = hierarchy.getLevelList().get(0);
            }
        } else if (element instanceof RolapCubeHierarchy) {
            RolapCubeHierarchy hierarchy = (RolapCubeHierarchy)element;
            if (hierarchy.getLevelList().get(0).isAll()) {
                level = hierarchy.getLevelList().get(1);
            } else {
                level = hierarchy.getLevelList().get(0);
            }
        } else if (element instanceof RolapMember) {
            level = ((RolapMember)element).getLevel();
        } else {
            throw MondrianResource.instance()
                .DrillthroughInvalidMemberInReturnClause
                    .ex(element.getUniqueName(), element.getClass().getName());
        }
        if (level.getHierarchy().closureFor != null) {
            return;
        }

        for (RolapSchema.PhysColumn column : level.attribute.getKeyList()) {
            RolapStar.Column starColumn =
                measureGroup.getRolapStarColumn(
                    level.cubeDimension,
                    column);
            if (starColumn != null) {
                request.addConstrainedColumn(starColumn, null);
                request.addDrillThroughColumn(
                    starColumn,
                    level.getName());
            }
        }
    }

    /**
     * Retrieves the value of a cell from the cache.
     *
     * @param request Cell request
     * @pre request != null && !request.isUnsatisfiable()
     * @return Cell value, or null if cell is not in any aggregation in cache,
     *   or {@link Util#nullValue} if cell's value is null
     */
    public abstract Object getCellFromCache(CellRequest request);

    public abstract Object getCellFromCache(
        CellRequest request,
        PinSet pinSet);

    /**
     * Generates a SQL statement which will return the rows which contribute to
     * this request.
     *
     * @param request Cell request
     * @param countOnly If true, return a statment which returns only the count
     * @param starPredicateSlicer A StarPredicate representing slicer positions
     * that could not be represented by the CellRequest, or
     * <code>null</code> if no additional predicate is necessary.
     * @return SQL statement
     */
    public abstract String getDrillThroughSql(
        DrillThroughCellRequest request,
        StarPredicate starPredicateSlicer,
        List<Exp> fields,
        boolean countOnly);

    /**
     * #106 (SECURITY): generates drill-through SQL that enforces predicate
     * row-security. The role's {@link mondrian.olap.PredicateGrant}s for the
     * touched measure group(s) are injected as fail-closed {@code WHERE}
     * predicates on the real fact column (see {@link PredicateGrantSqlFilter}).
     * The {@code role}/{@code paramContext} pair is threaded explicitly from the
     * connection because drill-through SQL is generated outside the Calcite
     * segment-load chokepoint (and outside any {@code Locus}), so it cannot rely
     * on ambient resolution.
     *
     * @param role the connection's active role (null → no predicate filtering)
     * @param paramContext the connection's resolved query-parameter context
     * @throws mondrian.olap.MondrianException if a predicate grant applies but
     *     its bound parameter cannot be resolved (fail-closed; no unfiltered SQL
     *     is ever returned)
     */
    public abstract String getDrillThroughSql(
        DrillThroughCellRequest request,
        StarPredicate starPredicateSlicer,
        List<Exp> fields,
        boolean countOnly,
        mondrian.olap.Role role,
        mondrian.calcite.QueryParameterContext paramContext);

    public static RolapCacheRegion makeCacheRegion(
        final RolapMeasureGroup measureGroup,
        final CacheControl.CellRegion region)
    {
        Util.deprecated("not used -- remove", true);
        final List<Member> measureList = CacheControlImpl.findMeasures(region);
        final List<RolapStar.Measure> starMeasureList =
            new ArrayList<RolapStar.Measure>();
        final RolapStar star = measureGroup.getStar();
        for (Member measure : measureList) {
            if (!(measure instanceof RolapStoredMeasure)) {
                continue;
            }
            final RolapStoredMeasure storedMeasure =
                (RolapStoredMeasure) measure;
            final RolapStar.Measure starMeasure =
                storedMeasure.getStarMeasure();
            assert starMeasure != null;
            if (star != starMeasure.getStar()) {
                continue;
            }
            // TODO: each time this code executes, baseCube is set.
            // Should there be a 'break' here? Are all of the
            // storedMeasure cubes the same cube? Is the measureList always
            // non-empty so that baseCube is always set?
            assert measureGroup == storedMeasure.getMeasureGroup();
            starMeasureList.add(starMeasure);
        }
        final RolapCacheRegion cacheRegion =
            new RolapCacheRegion(star, starMeasureList);
        if (region instanceof CacheControlImpl.CrossjoinCellRegion) {
            final CacheControlImpl.CrossjoinCellRegion crossjoin =
                (CacheControlImpl.CrossjoinCellRegion) region;
            for (CacheControl.CellRegion component
                : crossjoin.getComponents())
            {
                constrainCacheRegion(cacheRegion, measureGroup, component);
            }
        } else {
            constrainCacheRegion(cacheRegion, measureGroup, region);
        }
        return cacheRegion;
    }

    private static void constrainCacheRegion(
        final RolapCacheRegion cacheRegion,
        final RolapMeasureGroup measureGroup,
        final CacheControl.CellRegion region)
    {
        if (region instanceof CacheControlImpl.MemberCellRegion) {
            final CacheControlImpl.MemberCellRegion memberCellRegion =
                (CacheControlImpl.MemberCellRegion) region;
            final List<Member> memberList = memberCellRegion.getMemberList();
            for (Member member : memberList) {
                if (member.isMeasure()) {
                    continue;
                }
                final RolapMember rolapMember = (RolapMember) member;
                rolapMember.getLevel().getLevelReader().constrainRegion(
                    Predicates.memberPredicate(
                        new RolapSchema.CubeRouter(
                            measureGroup,
                            rolapMember.getDimension()),
                        rolapMember),
                    measureGroup,
                    cacheRegion);
            }
        } else if (region instanceof CacheControlImpl.MemberRangeCellRegion) {
            final CacheControlImpl.MemberRangeCellRegion rangeRegion =
                (CacheControlImpl.MemberRangeCellRegion) region;
            final RolapCubeLevel level = (RolapCubeLevel)rangeRegion.getLevel();

            level.getLevelReader().constrainRegion(
                Predicates.rangePredicate(
                    new RolapSchema.CubeRouter(
                        measureGroup,
                        level.cubeDimension),
                    rangeRegion.getLowerInclusive(),
                    rangeRegion.getLowerBound(),
                    rangeRegion.getUpperInclusive(),
                    rangeRegion.getUpperBound()),
                measureGroup,
                cacheRegion);
        } else {
            throw new UnsupportedOperationException();
        }
    }

    /**
     * Returns a {@link mondrian.rolap.CellReader} which reads cells from cache.
     */
    public CellReader getCacheCellReader() {
        return new CellReader() {
            // implement CellReader
            public Object get(RolapEvaluator evaluator) {
                CellRequest request = makeRequest(evaluator);
                if (request == null || request.isUnsatisfiable()) {
                    // request out of bounds
                    return Util.nullValue;
                }
                return getCellFromCache(request);
            }

            public int getMissCount() {
                return 0; // RolapAggregationManager never lies
            }

            public boolean isDirty() {
                return false;
            }
        };
    }

    /**
     * Creates a {@link PinSet}.
     *
     * @return a new PinSet
     */
    public abstract PinSet createPinSet();

    /**
     * A set of segments which are pinned (prevented from garbage collection)
     * for a short duration as a result of a cache inquiry.
     */
    public interface PinSet {
    }

    /**
     * Compares members based on the position of their respective
     * levels wrt the list of RolapCubeDimension objects.
     */
    private static class CubeOrderedMemberLevelComparator
        implements Comparator<Member>
    {
        private final List<RolapCubeLevel> orderedLevels =
            new ArrayList<RolapCubeLevel>();

        public CubeOrderedMemberLevelComparator(
            List<? extends RolapCubeDimension> dimList)
        {
            for (RolapCubeDimension dim : dimList) {
                for (RolapCubeHierarchy hier : dim.getHierarchyList()) {
                    orderedLevels.addAll(hier.getLevelList());
                }
            }
        }

        public int compare(Member o1, Member o2) {
            return orderedLevels.indexOf(o1.getLevel())
                - orderedLevels.indexOf(o2.getLevel());
        }
    }
}

// End RolapAggregationManager.java
