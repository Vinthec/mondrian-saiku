/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// Copyright (C) 2009-2013 Pentaho
// All Rights Reserved.
*/
package mondrian.rolap;

import mondrian.olap.*;
import mondrian.util.Pair;

import org.apache.commons.collections.iterators.FilterIterator;

import org.olap4j.impl.NamedListImpl;
import org.olap4j.metadata.NamedList;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A group of measures that are in the same cube and share the same fact
 * table.
 *
 * <p>What used to be called a virtual cube -- a cube with several
 * underlying fact tables -- is now a cube with several measure groups.
 *
 * <p>For each of the dimensions of a cube, there may or may not be a link
 * between the measure group and the dimension. If a link exists, there
 * generally corresponds a join between the fact table containing the
 * measure group and the dimension table containing the dimension. (This is
 * the usual linking strategy; other strategies exist.)
 *
 * @author jhyde
 */
public class RolapMeasureGroup {
    private final RolapCube cube;
    private final String name;
    public final boolean ignoreUnrelatedDimensions;
    private final RolapStar star;
    final boolean aggregate;
    final NamedList<RolapStoredMeasure> measureList =
        new NamedListImpl<RolapStoredMeasure>();
    final List<RolapMeasureRef> measureRefList;
    private final Map<RolapDimension, RolapSchema.PhysPath> dimensionMap =
        new HashMap<RolapDimension, RolapSchema.PhysPath>();

    /**
     * As dimensionMap, but keys are dimensions, not cube-dimensions.
     *
     * @see Util#deprecated(Object, boolean) todo cleanup
     */
    public final Map<RolapDimension, RolapSchema.PhysPath> dimensionMap2 =
        new HashMap<RolapDimension, RolapSchema.PhysPath>();

    public final Map<RolapCubeDimension, RolapSchema.PhysPath> dimensionMap3 =
        new HashMap<RolapCubeDimension, RolapSchema.PhysPath>();

    /**
     * For dimensions that are linked at a coarser attribute than their key, the
     * finest attribute at which the facts are known.
     */
    private final Map<RolapCubeDimension, RolapAttribute> granularityMap =
        new HashMap<RolapCubeDimension, RolapAttribute>();

    /**
     * Attributes that can be deduced from those in {@link #granularityMap}.
     * Populated on demand, because hierarchies are not complete when links are
     * created.
     */
    private final Map<RolapCubeDimension, Set<RolapAttribute>>
        knownAttributesMap =
        new ConcurrentHashMap<RolapCubeDimension, Set<RolapAttribute>>();

    /**
     * Links to dimensions whose rows share the attribute that the facts are
     * linked to.
     */
    private final Map<RolapCubeDimension, AttributeLink> attributeLinks =
        new HashMap<RolapCubeDimension, AttributeLink>();

    /** Cached result of {@link #hasUndefinedLevel()}, or null. */
    private volatile Boolean hasUndefinedLevel;

    /**
     * Allocation semantics for dimensions reached through a bridge table
     * ({@code <BridgeLink>}, #107). Empty unless a cube uses bridge links;
     * read by the Calcite backend to emit the fan-out-safe aggregate (#103).
     */
    private final Map<RolapCubeDimension, BridgeInfo> bridgeInfoMap =
        new HashMap<RolapCubeDimension, BridgeInfo>();

    /** How measures aggregate across a bridge: full-count (deduped per fact
     *  grain) or weighted (split by a weight column). */
    public static final class BridgeInfo {
        public final boolean weighted;
        /** Bridge weight column; non-null iff {@link #weighted}. */
        public final RolapSchema.PhysColumn weightColumn;
        public BridgeInfo(
            boolean weighted, RolapSchema.PhysColumn weightColumn)
        {
            this.weighted = weighted;
            this.weightColumn = weightColumn;
        }
    }

    /** Records the bridge allocation for a dimension. */
    public void addBridgeInfo(
        RolapCubeDimension dimension, BridgeInfo info)
    {
        bridgeInfoMap.put(dimension, info);
    }

    /** Bridge allocation for a dimension, or null if it is not bridged. */
    public BridgeInfo getBridgeInfo(RolapCubeDimension dimension) {
        return bridgeInfoMap.get(dimension);
    }

    /** #107: the cube dimensions reached through a {@code <BridgeLink>} on
     *  this measure group (empty if none). Read by the Calcite backend to
     *  enforce member row-security on the bridge fan-out (Vector 2b). */
    public java.util.Set<RolapCubeDimension> getBridgeDimensions() {
        return bridgeInfoMap.keySet();
    }

    /** All bridge allocations recorded for this measure group (empty if it
     *  has no {@code <BridgeLink>}). Read by the Calcite backend to resolve
     *  the weighted-bridge allocation at segment-load time, where only the
     *  star (shared across cubes) and cube name are in hand. */
    public java.util.Collection<BridgeInfo> getBridgeInfos() {
        return bridgeInfoMap.values();
    }

    /**
     * Whether this measure group has at least one <b>full-count</b>
     * {@code <BridgeLink>} (a bridge with no weight column). A full-count
     * bridge fans the fact rows out over the bridge join, so its measures
     * must be de-duplicated on the fact grain before summing across the
     * bridge dimension (#103/#107). An aggregate table must therefore not
     * answer for such a measure group. <b>Weighted</b> bridges roll up
     * additively, so this returns {@code false} for them.
     */
    public boolean hasFullCountBridge() {
        for (BridgeInfo info : bridgeInfoMap.values()) {
            if (!info.weighted) {
                return true;
            }
        }
        return false;
    }

    /** #112 phase 3: a currency/unit conversion registered on this measure
     *  group — produces SUM(measure × rate) via a rate-table band join
     *  (effective-date interval). Read by the Calcite backend to emit the
     *  rate join + multiply; Calcite-only (the legacy generator refuses). */
    public static final class CurrencyConversionInfo {
        public final String convertedName;
        public final RolapStar.Measure baseMeasure;
        public final RolapSchema.PhysRelation rateTable;
        public final RolapSchema.PhysColumn rateColumn;
        public final RolapSchema.PhysColumn rateCurrencyColumn;
        public final RolapSchema.PhysColumn rateTypeColumn;
        public final RolapSchema.PhysColumn validFromColumn;
        public final RolapSchema.PhysColumn validToColumn;
        public final RolapSchema.PhysColumn factCurrencyColumn;
        public final RolapSchema.PhysColumn factDateColumn;
        public final String rateType;
        public CurrencyConversionInfo(
            String convertedName, RolapStar.Measure baseMeasure,
            RolapSchema.PhysRelation rateTable, RolapSchema.PhysColumn rateColumn,
            RolapSchema.PhysColumn rateCurrencyColumn,
            RolapSchema.PhysColumn rateTypeColumn,
            RolapSchema.PhysColumn validFromColumn,
            RolapSchema.PhysColumn validToColumn,
            RolapSchema.PhysColumn factCurrencyColumn,
            RolapSchema.PhysColumn factDateColumn, String rateType)
        {
            this.convertedName = convertedName;
            this.baseMeasure = baseMeasure;
            this.rateTable = rateTable;
            this.rateColumn = rateColumn;
            this.rateCurrencyColumn = rateCurrencyColumn;
            this.rateTypeColumn = rateTypeColumn;
            this.validFromColumn = validFromColumn;
            this.validToColumn = validToColumn;
            this.factCurrencyColumn = factCurrencyColumn;
            this.factDateColumn = factDateColumn;
            this.rateType = rateType;
        }
    }

    private final java.util.List<CurrencyConversionInfo> currencyConversions =
        new java.util.ArrayList<CurrencyConversionInfo>();

    public void addCurrencyConversion(CurrencyConversionInfo info) {
        currencyConversions.add(info);
    }

    public java.util.List<CurrencyConversionInfo> getCurrencyConversions() {
        return currencyConversions;
    }

    /** Whether this measure group has any currency conversion (Calcite-only). */
    public boolean hasCurrencyConversion() {
        return !currencyConversions.isEmpty();
    }

    /** The conversion whose converted measure has this name, or null. */
    public CurrencyConversionInfo currencyConversionByName(String name) {
        for (CurrencyConversionInfo i : currencyConversions) {
            if (i.convertedName.equals(name)) {
                return i;
            }
        }
        return null;
    }

    /**
     * #107: whether {@code measure}'s owning measure group is secured by a
     * full-count {@code <BridgeLink>}. Resolves the owning cube from the
     * measure's cube name (a star can be shared by several cubes — one
     * full-count, one weighted), so the marker is keyed to the cube that
     * actually issued the load, not just the shared star. Used by the
     * agg-table substitution guard ({@code AggregationManager}).
     */
    public static boolean isFullCountBridgeMeasure(
        RolapStar.Measure measure, RolapStar star)
    {
        final String cubeName = measure.getCubeName();
        if (cubeName == null) {
            return false;
        }
        final mondrian.olap.Cube c = star.getSchema().lookupCube(cubeName, false);
        if (!(c instanceof RolapCube)) {
            return false;
        }
        for (RolapMeasureGroup mg : ((RolapCube) c).getMeasureGroups()) {
            if (mg.hasFullCountBridge()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Measure which computes the number of rows in the fact table. Used for
     * value allocation during writeback.
     */
    RolapBaseCubeMeasure factCountMeasure;

    final Map<Pair<RolapCubeDimension, RolapSchema.PhysColumn>,
              RolapStar.Column>
        starColumnMap =
        new HashMap<Pair<RolapCubeDimension, RolapSchema.PhysColumn>,
                    RolapStar.Column>();

    /**
     * Columns in this measure group that hold columns from other dimensions.
     */
    final List<Pair<RolapStar.Column, RolapSchema.PhysColumn>> copyColumnList =
        new ArrayList<Pair<RolapStar.Column, RolapSchema.PhysColumn>>();

    /**
     * Creates a RolapMeasureGroup.
     *
     * @param cube Cube
     * @param name Name
     * @param ignoreUnrelatedDimensions If true, dimensions that are not related
     *     to measures in this measure group will be pushed to top level member
     * @param star Star
     * @param aggregate Whether this measure group represents an aggregate table
     *                  (or a hybrid fact/aggregate), as opposed to a fact table
     */
    public RolapMeasureGroup(
        RolapCube cube,
        String name,
        boolean ignoreUnrelatedDimensions,
        RolapStar star,
        boolean aggregate)
    {
        this.name = name;
        this.cube = cube;
        this.ignoreUnrelatedDimensions = ignoreUnrelatedDimensions;
        this.star = star;
        this.aggregate = aggregate;
        if (aggregate) {
            measureRefList = new ArrayList<RolapMeasureRef>();
        } else {
            // read-only empty list, to protect against accidents
            measureRefList = Collections.emptyList();
        }
        assert cube != null;
        assert name != null;
        assert star != null;
    }

    /**
     * Finds out non-joining dimensions for this measure group.
     *
     * <p>Useful for finding out non-joining dimensions for a stored measure
     * from a base cube.
     *
     * @param tuple List of members
     * @return Set of dimensions that do not exist (non joining) in this cube
     */
    public Iterable<RolapCubeDimension> nonJoiningDimensions(List<Member> tuple)
    {
        Set<RolapCubeDimension> otherDims = new HashSet<RolapCubeDimension>();
        for (Member member : tuple) {
            if (!member.isCalculated()) {
                otherDims.add((RolapCubeDimension) member.getDimension());
            }
        }
        return nonJoiningDimensions(otherDims);
    }

    /**
     * Finds out non-joining dimensions for this measure group.
     *
     * <p>The result preserves the order in {@code otherDims}.</p>
     *
     * @param otherDims Collection of dimensions to be tested for existence in
     *                  this measure group
     * @return Set of dimensions that do not exist (non joining) in this cube
     */
    public Iterable<RolapCubeDimension> nonJoiningDimensions(
        final Iterable<? extends RolapCubeDimension> otherDims)
    {
        return new Iterable<RolapCubeDimension>() {
            public Iterator<RolapCubeDimension> iterator() {
                //noinspection unchecked
                return (Iterator<RolapCubeDimension>) new FilterIterator(
                    otherDims.iterator(),
                    new Util.Predicate1<RolapCubeDimension>() {
                        public boolean test(RolapCubeDimension dimension) {
                            return !dimensionMap3.containsKey(dimension)
                                && !dimension.isMeasures();
                        }
                    });
            }
        };
    }

    /**
     * Returns whether a link exists from this measure group to the given
     * dimension.
     *
     * @param dimension Dimension
     * @return Whether there is a link
     */
    // REVIEW: maybe create a Link class, and return a link or null
    boolean existsLink(RolapCubeDimension dimension) {
        return dimensionMap3.containsKey(dimension);
    }

    /**
     * Returns whether the facts of this measure group can be joined to the
     * members of a given level.
     *
     * <p>They cannot if there is no link to its dimension, or if they are
     * linked to an attribute that does not determine the level: facts linked to
     * a month are not joined to days.
     *
     * @param level Level
     * @return Whether there is a link
     */
    public boolean existsLink(RolapCubeLevel level) {
        return existsLink(level.cubeDimension)
            && existsLink(level.cubeDimension, level.attribute);
    }

    /**
     * Returns whether the facts of this measure group are linked to the
     * dimension of a level, but not to the level itself. If so, no fact has a
     * member of the level.
     *
     * @param level Level
     * @return Whether the facts are known only at coarser levels
     */
    public boolean isCoarserThan(RolapCubeLevel level) {
        return existsLink(level.cubeDimension) && !existsLink(level);
    }

    /**
     * Returns whether the facts of this measure group can be joined to an
     * attribute of a dimension that they are linked to.
     */
    boolean existsLink(RolapCubeDimension dimension, RolapAttribute attribute) {
        final AttributeLink link = attributeLinks.get(dimension);
        return link == null || link.determines(attribute);
    }

    /**
     * Returns whether the facts of this measure group are linked to an
     * attribute that several rows of a dimension share. If so, they are joined
     * to relations that stand for those of the dimension, by paths that only
     * {@link #getPath(RolapCubeDimension, RolapSchema.PhysRelation)} knows.
     */
    public boolean isLinkedToSharedAttribute(RolapCubeDimension dimension) {
        return attributeLinks.containsKey(dimension);
    }

    /**
     * Records that the facts of this measure group are known only down to a
     * given attribute of a dimension.
     *
     * @param dimension Dimension
     * @param attribute Finest attribute, not the key of the dimension
     */
    void setGranularity(RolapCubeDimension dimension, RolapAttribute attribute)
    {
        granularityMap.put(dimension, attribute);
    }

    /**
     * Returns whether this measure group has at least one level where its
     * measures might be undefined. See {@link #isDefinedAt(RolapCubeLevel)}.
     */
    boolean hasUndefinedLevel() {
        if (hasUndefinedLevel == null) {
            hasUndefinedLevel = computeHasUndefinedLevel();
        }
        return hasUndefinedLevel;
    }

    private boolean computeHasUndefinedLevel() {
        for (RolapCubeDimension dimension : cube.getDimensionList()) {
            for (RolapCubeHierarchy hierarchy : dimension.getHierarchyList()) {
                for (RolapCubeLevel level : hierarchy.getLevelList()) {
                    if (!belongsToAll(level) && !isKnownAt(level)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * Returns whether the measures of this measure group have a meaning at the
     * members of a given level.
     *
     * <p>They do not if the dimension is not linked to this measure group
     * (unless this measure group ignores it), or if the level cannot be deduced
     * from the attribute at which the facts are known.
     *
     * @param level Level
     * @return Whether measures are defined at the level
     */
    boolean isDefinedAt(RolapCubeLevel level) {
        return belongsToAll(level)
            || isKnownAt(level)
            || ignores(level.cubeDimension);
    }

    /** Returns whether all facts belong to each member of a level. */
    private static boolean belongsToAll(RolapCubeLevel level) {
        return level.isAll()
            || level.cubeDimension.isMeasures()
            || level.cubeDimension.hanger;
    }

    /**
     * Returns whether the measures have the same value at all members of a
     * dimension, because the dimension is not linked to this measure group, and
     * the schema and the settings tell to ignore it.
     */
    private boolean ignores(RolapCubeDimension dimension) {
        return ignoreUnrelatedDimensions
            && !existsLink(dimension)
            && MondrianProperties.instance()
                .IgnoreMeasureForNonJoiningDimension.get();
    }

    /** Returns whether it is known which facts a member of a level has. */
    private boolean isKnownAt(RolapCubeLevel level) {
        final RolapCubeDimension dimension = level.cubeDimension;
        if (!existsLink(dimension)) {
            return false;
        }
        final RolapAttribute granularity = granularityMap.get(dimension);
        if (granularity == null) {
            return true;
        }
        Set<RolapAttribute> attributes = knownAttributesMap.get(dimension);
        if (attributes == null) {
            attributes = deduceAttributes(dimension, granularity);
            knownAttributesMap.put(dimension, attributes);
        }
        return attributes.contains(level.attribute);
    }

    /**
     * Returns whether the measures of this measure group have a meaning at a
     * given member.
     *
     * @param member Member of any hierarchy of the cube
     * @return Whether measures are defined at the member
     */
    public boolean isDefinedAt(RolapMember member) {
        if (member.isAll()
            || member.isNull()
            || member
            instanceof RestrictedMemberReader.MultiCardinalityDefaultMember)
        {
            return true;
        }
        return isDefinedAt(member.getLevel()) || hasAllFacts(member);
    }

    /**
     * Returns whether all facts of this measure group belong to a given member
     * of a dimension that is not linked to it. They belong to the 'all' member,
     * or if the hierarchy has none, to the default member, which stands for it.
     * They belong to each member if this measure group ignores the dimension.
     *
     * @param member Member
     * @return Whether the member has all facts, and the dimension is not linked
     */
    boolean hasAllFacts(RolapMember member) {
        final RolapCubeDimension dimension = member.getLevel().cubeDimension;
        final RolapCubeHierarchy hierarchy = member.getHierarchy();
        return !existsLink(dimension)
            && (ignores(dimension)
                || member.isAll()
                || !hierarchy.hasAll()
                && member.equals(hierarchy.getDefaultMember()));
    }

    /**
     * Returns the attributes whose value is determined by the value of a given
     * attribute, according to the schema: the attribute itself; those above it
     * in a hierarchy; its parent; its properties; and those whose key is part
     * of its key.
     */
    static Set<RolapAttribute> deduceAttributes(
        RolapCubeDimension dimension,
        RolapAttribute granularity)
    {
        final Set<RolapAttribute> known = new HashSet<RolapAttribute>();
        final Deque<RolapAttribute> pending = new ArrayDeque<RolapAttribute>();
        pending.add(granularity);
        while (!pending.isEmpty()) {
            final RolapAttribute attribute = pending.remove();
            if (!known.add(attribute)) {
                continue;
            }
            for (RolapCubeHierarchy hierarchy : dimension.getHierarchyList()) {
                final List<RolapAttribute> above =
                    new ArrayList<RolapAttribute>();
                for (RolapCubeLevel level : hierarchy.getLevelList()) {
                    if (level.isAll()) {
                        continue;
                    }
                    if (level.attribute == attribute) {
                        pending.addAll(above);
                        if (level.getParentAttribute() != null) {
                            pending.add(level.getParentAttribute());
                        }
                        break;
                    }
                    above.add(level.attribute);
                }
            }
            for (RolapProperty property : attribute.getExplicitProperties()) {
                if (property.attribute != null) {
                    pending.add(property.attribute);
                }
            }
            for (RolapAttribute other
                : dimension.rolapDimension.attributeMap.values())
            {
                if (!other.getKeyList().isEmpty()
                    && attribute.getKeyList().containsAll(other.getKeyList()))
                {
                    pending.add(other);
                }
            }
        }
        return known;
    }

    /**
     * Defines a link from the measure group's fact table to a dimension.
     *
     * @param dimension Dimension
     * @param path Path, consisting of a sequence of attributes
     */
    void addLink(RolapDimension dimension, RolapSchema.PhysPath path) {
        dimensionMap.put(dimension, path);
        if (dimension instanceof RolapCubeDimension) {
            final RolapCubeDimension cubeDimension =
                (RolapCubeDimension) dimension;
            dimensionMap3.put(cubeDimension, path);
            dimension = cubeDimension.rolapDimension;
        }
        dimensionMap2.put(dimension, path);
    }

    /**
     * Defines a link from the measure group's fact table to an attribute that
     * several rows of a dimension share.
     *
     * @param dimension Dimension
     * @param link Link
     */
    void addLink(RolapCubeDimension dimension, AttributeLink link) {
        attributeLinks.put(dimension, link);
        granularityMap.put(dimension, link.getAttribute());
        addLink(
            dimension,
            link.getPath(link.getAttribute().getKeyList().get(0).relation));
    }

    /**
     * Returns the name of this measure group.
     */
    public String getName() {
        return name;
    }

    /**
     * Returns the star in which all measures in this group are stored.
     *
     * @return Star, never null
     */
    public RolapStar getStar() {
        return star;
    }

    /**
     * Returns the cube that this measure group belongs to.
     *
     * @return Cube, never null
     */
    public RolapCube getCube() {
        return cube;
    }

    /**
     * Returns the system measure that counts the number of fact table rows in
     * a given cell.
     *
     * <p>Never null, because if there is no count measure explicitly defined,
     * the system creates one.
     */
    public RolapMeasure getFactCountMeasure() {
        return factCountMeasure;
    }

    /**
     * Returns the system measure that counts the number of atomic cells in
     * a given cell.
     *
     * <p>A cell is atomic if all dimensions are at their lowest level.
     * If the fact table has a primary key, this measure is equivalent to the
     * {@link #getFactCountMeasure() fact count measure}.
     *
     * @return Measure that counts the number of atomic cells in a given cell
     */
    RolapMeasure getAtomicCellCountMeasure() {
        // TODO: separate measure
        return factCountMeasure;
    }

    public RolapSchema.PhysRelation getFactRelation() {
        return star.getFactTable().getRelation();
    }

    /**
     * Returns whether this measure group represents an aggregate
     * ({@code <MeasureGroup type='aggregate'>}) rather than a base fact
     * table. Exposed for callers outside this package (e.g. the Calcite
     * MV registry) that need to enumerate declared aggregates.
     */
    public boolean isAggregate() {
        return aggregate;
    }

    /**
     * Returns the measure-ref list (base-measure to agg-column mappings).
     * Empty for base fact measure groups.
     */
    public List<RolapMeasureRef> getMeasureRefList() {
        return measureRefList;
    }

    /**
     * Returns the copy-column list (base-column to agg-column mappings
     * induced by {@code <CopyLink>} declarations).
     */
    public List<Pair<RolapStar.Column, RolapSchema.PhysColumn>>
        getCopyColumnList()
    {
        return copyColumnList;
    }

    /**
     * Returns the path by which a given dimension is joined to this measure
     * group.
     *
     * <p>If the dimension is not connected, returns null. If the dimension
     * lies in the same fact table as the measure group (is degenerate) returns
     * a path of length 0.
     *
     * @param dimension Dimension
     * @return Path from this measure group's fact table to the dimension's key
     */
    public RolapSchema.PhysPath getPath(RolapDimension dimension) {
        return dimensionMap.get(dimension);
    }

    /**
     * Returns the {@link mondrian.rolap.RolapStar.Column} that connects a
     * given column to a fact table.
     *
     * <p>The RolapStar column contains a
     * {@link mondrian.rolap.RolapSchema.PhysPath} and is uniquely identified
     * within the {@link RolapStar}
     * by the combination of path and physical column.
     * It also has a unique ordinal within the RolapStar.
     *
     * <p>Note that a given physColumn may occur more than once in the map.
     * The occurrences will have different paths, and therefore will have come
     * from uses of the physColumn in different dimensions.
     *
     * @param cubeDimension Dimension
     * @param column Physical column
     * @return RolapStar column
     */
    public RolapStar.Column getRolapStarColumn(
        RolapCubeDimension cubeDimension,
        RolapSchema.PhysColumn column)
    {
        return starColumnMap.get(
            Pair.of(
                cubeDimension, column));
    }

    public RolapStar.Column getRolapStarColumn(
        RolapCubeDimension cubeDimension,
        RolapSchema.PhysColumn column,
        boolean fail)
    {
        final RolapStar.Column starColumn = getRolapStarColumn(
            cubeDimension, column);
        assert !(fail && starColumn == null);
        return starColumn;
    }

    /**
     * Finds the path from the fact table of this measure group to a given
     * column, by way of a joining dimension.
     *
     * <p>The dimension disambiguates if the same column is used twice, for
     * example, if the 'year' column is used via two time dimensions.</p>
     *
     * @param cubeDimension Joining dimension
     * @param column Physical column
     * @return Path from fact table to physical column
     */
    public RolapSchema.PhysPath getPath(
        RolapCubeDimension cubeDimension,
        RolapSchema.PhysColumn column)
    {
        final RolapSchema.PhysPath path =
            getPath(cubeDimension, column.relation);
        if (path == null) {
            throw Util.newInternal(
                "no path from measure group '" + name + "' to " + column);
        }
        return path;
    }

    /**
     * Finds the path from the fact table of this measure group to a given
     * relation of a dimension that it is linked to.
     *
     * @param dimension Dimension
     * @param relation Relation of the dimension
     * @return Path from fact table to relation, or null if there is none
     */
    public RolapSchema.PhysPath getPath(
        RolapCubeDimension dimension,
        RolapSchema.PhysRelation relation)
    {
        final AttributeLink link = attributeLinks.get(dimension);
        if (link != null) {
            return link.getPath(relation);
        }
        final RolapSchema.PhysSchemaGraph graph =
            relation.getSchema().getGraph();
        final RolapSchema.PhysPath path = getPath(dimension);
        try {
            final RolapSchema.PhysPathBuilder pathBuilder =
                new RolapSchema.PhysPathBuilder(path);
            graph.findPath(pathBuilder, relation);
            return pathBuilder.done();
        } catch (RolapSchema.PhysSchemaException e) {
            // No path following links from foreign key to primary key. A
            // self-join has none -- the alias is reached from the table, not
            // the other way round -- so try walking the links backwards
            // before giving up. See PhysSchemaGraph.findPath.
            try {
                final RolapSchema.PhysPathBuilder pathBuilder =
                    new RolapSchema.PhysPathBuilder(path);
                graph.findPath(pathBuilder, relation, false);
                return pathBuilder.done();
            } catch (RolapSchema.PhysSchemaException e2) {
                return null;
            }
        }
    }

    /**
     * Returns the table of the star that a relation used by a given level is,
     * for the facts of this measure group.
     *
     * @param level Level
     * @param relation Relation of the dimension of the level
     * @return Table, or null if the facts are not joined to the level
     */
    public RolapStar.Table getStarTable(
        RolapCubeLevel level,
        RolapSchema.PhysRelation relation)
    {
        if (!existsLink(level)) {
            return null;
        }
        final RolapSchema.PhysPath path =
            getPath(level.cubeDimension, relation);
        return path == null ? null : star.lookupTable(path);
    }

    /**
     * Reference to a measure defined in another measure group.
     */
    public static class RolapMeasureRef {
        public final RolapBaseCubeMeasure measure;
        public final RolapSchema.PhysColumn aggColumn;

        public RolapMeasureRef(
            RolapBaseCubeMeasure measure,
            RolapSchema.PhysColumn aggColumn)
        {
            this.measure = measure;
            this.aggColumn = aggColumn;
        }
    }
}

// End RolapMeasureGroup.java
