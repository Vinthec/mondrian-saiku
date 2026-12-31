/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// Copyright (C) 2001-2005 Julian Hyde
// Copyright (C) 2005-2014 Pentaho and others
// All Rights Reserved.
*/
package mondrian.rolap;

import mondrian.olap.*;
import mondrian.spi.MemberFormatter;

import java.util.*;

/**
 * RolapCubeLevel wraps a RolapLevel for a specific Cube.
 *
 * @author Will Gorman, 19 October 2007
 */
public class RolapCubeLevel extends RolapLevel {

    private final RolapLevel rolapLevel;
    /**
     * For a parent-child hierarchy with a closure provided by the schema,
     * the equivalent level in the closed hierarchy; otherwise null.
     */
    private final RolapCubeLevel closedPeerCubeLevel;
    final RolapCubeHierarchy cubeHierarchy;
    final RolapCubeDimension cubeDimension;
    final RolapCube cube;
    private final RolapCubeLevel parentCubeLevel;
    private RolapCubeLevel childCubeLevel;

    /**
     * Creates a RolapCubeLevel.
     *
     * @param level Shared level
     * @param cubeHierarchy Cube hierarchy
     * @param resourceMap Resource map, if there are resources to override
     *                    captions or descriptions of members in this level;
     *                    otherwise null
     * @param closure Description of closure table, or null
     */
    public RolapCubeLevel(
        RolapLevel level,
        RolapCubeHierarchy cubeHierarchy,
        Map<String, List<Larders.Resource>> resourceMap,
        RolapClosure closure)
    {
        super(
            cubeHierarchy,
            level.getName(),
            level.isVisible(),
            level.getDepth(),
            level.attribute,
            level.parentAttribute,
            level.getOrderByList(),
            level.nullParentValue,
            closure,
            level.getHideMemberCondition(),
            level.getLarder(),
            resourceMap);

        this.rolapLevel = level;
        this.cubeHierarchy = cubeHierarchy;
        this.cubeDimension = cubeHierarchy.getDimension();
        cube = cubeDimension.getCube();
        parentCubeLevel = (RolapCubeLevel) super.getParentLevel();
        if (parentCubeLevel != null) {
            parentCubeLevel.childCubeLevel = this;
        }
        attribute = level.getAttribute();
        closedPeerCubeLevel =
            closure == null
                ? null
                : (RolapCubeLevel) closure.closedPeerLevel;

        assert closure == null
            || ((RolapCubeLevel) closure.closedPeerLevel).getRolapLevel()
            == level.closure.closedPeerLevel;
    }

    public boolean isMeasure() {
        return cubeHierarchy.getOrdinalInCube() == 0;
    }

    /**
     * Determines whether the specified level is too ragged for native
     * evaluation, which is able to handle one special case of a ragged
     * hierarchy: when the level specified in the query is the leaf level of
     * the hierarchy and HideMemberCondition for the level is IfBlankName.
     * This is true even if higher levels of the hierarchy can be hidden
     * because even in that case the only column that needs to be read is the
     * column that holds the leaf. IfParentsName can't be handled even at the
     * leaf level because in the general case we aren't reading the column
     * that holds the parent. Also, IfBlankName can't be handled for non-leaf
     * levels because we would have to read the column for the next level
     * down for members with blank names.
     *
     * @return true if the specified level is too ragged for native
     *         evaluation.
     */
    protected boolean isTooRagged() {
        // Is this the special case of raggedness that native evaluation
        // is able to handle?
        if (getDepth() == getHierarchy().getLevelList().size() - 1) {
            switch (getHideMemberCondition()) {
            case Never:
            case IfBlankName:
                return false;
            default:
                return true;
            }
        }
        // Handle the general case in the traditional way.
        return getHierarchy().isRagged();
    }

    /**
     * Indicates that level is not ragged and not a parent/child level.
     */
    public boolean isSimple() {
        // most ragged hierarchies are not simple -- see isTooRagged.
        if (isTooRagged()) {
            return false;
        }
        if (isParentChild()) {
            return false;
        }
        // does not work for measures
        return !isMeasure();
    }

    /**
     * Returns the RolapStar.Column if non-virtual;
     * if virtual, find the base cube level and return its
     * column.
     *
     * @param measureGroup Measure group
     * @return the RolapStar.Column related to this RolapCubeLevel
     */
    public RolapStar.Column getBaseStarKeyColumn(
        RolapMeasureGroup measureGroup)
    {
        assert measureGroup != null;
        throw new UnsupportedOperationException();
/*
        // the base cube for the specificed virtual level
        Util.deprecated("remove this method?", false);
        // TODO: was a parameter, should not be needed, if we use the physColumn
        RolapCube baseCube = Util.deprecated(null, false);
        if (getCube().isVirtual() && baseCube != null) {
            RolapCubeLevel level = baseCube.findBaseCubeLevel(this);
            if (level != null) {
                final RolapSchema.PhysExpr expr = level.getStarKeyExpr();
                return star.getColumn(expr, true);
            } else {
                return null;
            }
        } else {
            final RolapSchema.PhysExpr expr = getKeyExp(); // getStarKeyExpr();
            // REVIEW: pass fail as parameter? Make other calls to getColumn
            //    use it?
            final boolean fail = false;
            return star.getColumn(expr, fail);
        }
*/
    }

    /**
     * Returns the (non virtual) cube this level belongs to.
     *
     * @return cube
     */
    public final RolapCube getCube() {
        return cube;
    }

    // override with stricter return type
    @Override
    public final RolapCubeDimension getDimension() {
        return cubeDimension;
    }

    // override with stricter return type
    @Override
    public final RolapCubeHierarchy getHierarchy() {
        return cubeHierarchy;
    }

    // override with stricter return type
    @Override
    public final RolapCubeLevel getChildLevel() {
        return childCubeLevel;
    }

    // override with stricter return type
    @Override
    public final RolapCubeLevel getParentLevel() {
        return parentCubeLevel;
    }

    @Override
    public String getCaption() {
        return rolapLevel.getCaption();
    }

    /**
     * Returns the underlying level.
     *
     * @return Underlying level
     */
    public RolapLevel getRolapLevel() {
        return rolapLevel;
    }

    public boolean equals(RolapCubeLevel level) {
        if (this == level) {
            return true;
        }
        // verify the levels are part of the same hierarchy
        return super.equals(level)
                && getCube().equals(level.getCube());
    }

    /**
     * Returns true when the level is part of a parent/child hierarchy and has
     * an equivalent closed level.
     */
    boolean hasClosedPeer() {
        return closedPeerCubeLevel != null;
    }

    public RolapCubeLevel getClosedPeer() {
        return closedPeerCubeLevel;
    }

    @Override
    public MemberFormatter getMemberFormatter() {
        return rolapLevel.getMemberFormatter();
    }

    @Override
    public OlapElement lookupChild(
        SchemaReader schemaReader, Id.Segment name, MatchType matchType)
    {
        if (name instanceof Id.KeySegment) {
            Id.KeySegment keySegment = (Id.KeySegment) name;
            List<Comparable> keyValues = new ArrayList<Comparable>();
            for (Id.NameSegment nameSegment : keySegment.getKeyParts()) {
                final String keyValue = nameSegment.name;
                if (RolapUtil.mdxNullLiteral().equalsIgnoreCase(keyValue)) {
                    keyValues.add(RolapUtil.sqlNullValue);
                } else {
                    keyValues.add(keyValue);
                }
            }
            Collections.reverse(keyValues);
            final List<RolapSchema.PhysColumn> keyExps = attribute.getKeyList();
            if (keyExps.size() != keyValues.size()) {
                throw Util.newError(
                    "Wrong number of values in member key; "
                    + keySegment + " has " + keyValues.size()
                    + " values, whereas level's key has " + keyExps.size()
                    + " columns "
                    + new AbstractList<String>() {
                        public String get(int index) {
                            return keyExps.get(keyExps.size() - 1 - index)
                                .toSql();
                        }

                        public int size() {
                            return keyExps.size();
                        }
                    }
                    + ".");
            }
            return cubeHierarchy.getMemberReader().getMemberByKey(
                this, keyValues);
        }
        final List<RolapMember> levelMembers =
            Util.cast(schemaReader.getLevelMembers(this, true));
        if (levelMembers.size() > 0) {
            final RolapMember parent = levelMembers.get(0).getParentMember();
            return
                RolapUtil.findBestMemberMatch(
                    levelMembers,
                    parent,
                    this,
                    name,
                    matchType);
        }
        return null;
    }

}

// End RolapCubeLevel.java
