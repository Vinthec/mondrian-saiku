/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// Copyright (C) 2004-2005 TONBELLER AG
// Copyright (C) 2006-2013 Pentaho and others
// All Rights Reserved.
*/
package mondrian.rolap;

import mondrian.olap.*;
import mondrian.rolap.sql.*;

import java.util.*;

/**
 * Creates the right constraint for common tasks.
 *
 * @author av
 * @since Nov 21, 2005
 */
public final class SqlConstraintFactory {

    static boolean enabled;

    private static final SqlConstraintFactory instance =
        new SqlConstraintFactory();

    /**
     * singleton
     */
    private SqlConstraintFactory() {
    }

    public static SqlConstraintFactory instance() {
        setNativeNonEmptyValue();
        return instance;
    }

    public static void setNativeNonEmptyValue() {
        enabled = MondrianProperties.instance().EnableNativeNonEmpty.get();
    }

    /**
     * Returns a constraint that restricts the children of members of a
     * dimension to those that are non-empty in the given context, if SQL is
     * able to tell; if not, a constraint that keeps them all.
     *
     * @param context Context within which members must be non-empty, or null
     * @param dimension Dimension of the parents
     * @return Constraint
     */
    public MemberChildrenConstraint getMemberChildrenConstraint(
        RolapEvaluator context,
        RolapCubeDimension dimension)
    {
        final MemberChildrenConstraint constraint =
            getMemberChildrenConstraint(context);
        if (constraint instanceof SqlContextConstraint) {
            for (RolapMeasureGroup measureGroup
                : ((SqlContextConstraint) constraint).getMeasureGroupList())
            {
                if (!measureGroup.existsLink(dimension)) {
                    // No fact tells anything about a member.
                    return DefaultMemberChildrenConstraint.instance();
                }
            }
        }
        return constraint;
    }

    public MemberChildrenConstraint getMemberChildrenConstraint(
        RolapEvaluator context)
    {
        if (!enabled) {
            return DefaultMemberChildrenConstraint.instance();
        }
        // The query looks for children. Their parent, which is not known yet,
        // tells in which hierarchy.
        final List<RolapCubeLevel> noLevels = Collections.emptyList();
        final List<RolapMeasureGroup> measureGroupList =
            new ArrayList<RolapMeasureGroup>();
        if (!SqlContextConstraint.checkValidContext(
                context,
                true,
                noLevels,
                false,
                measureGroupList))
        {
            return DefaultMemberChildrenConstraint.instance();
        }
        if (measureGroupList.size() > 1) {
            // The SQL that reads children joins one fact table. It would lose
            // those that only have facts in another one.
            return DefaultMemberChildrenConstraint.instance();
        }
        final RolapMeasureGroup measureGroup = measureGroupList.get(0);
        final RolapMeasureGroup contextMeasureGroup = context.getMeasureGroup();
        if (contextMeasureGroup == null
            || contextMeasureGroup == measureGroup)
        {
            return new SqlContextConstraint(
                context, measureGroupList, noLevels, false);
        }
        // The current measure is the default one of the cube, which the query
        // does not use. Look for facts of a measure that it does use.
        final int savepoint = context.savepoint();
        try {
            context.setContext(measureGroup.measureList.get(0));
            return new SqlContextConstraint(
                context, measureGroupList, noLevels, false);
        } finally {
            context.restore(savepoint);
        }
    }

    public TupleConstraint getLevelMembersConstraint(RolapEvaluator context) {
        // NOTE: Always seems to be called with context == null, except tests.
        return getLevelMembersConstraint(
            context,
            Collections.<RolapCubeLevel>emptyList());
    }

    /**
     * Returns a constraint that restricts the members of a level to those that
     * are non-empty in the given context. If the constraint cannot be
     * implemented (say if native constraints are disabled) returns null.
     *
     * @param context Context within which members must be non-empty
     * @param levels  levels being referenced in the current context
     * @return Constraint
     */
    public TupleConstraint getLevelMembersConstraint(
        RolapEvaluator context,
        List<RolapCubeLevel> levels)
    {
        assert levels != null;
        if (context == null || !enabled) {
            return DefaultTupleConstraint.instance();
        }
        final List<RolapMeasureGroup> measureGroupList =
            new ArrayList<RolapMeasureGroup>();
        if (!SqlContextConstraint.checkValidContext(
                context,
                false,
                levels,
                false,
                measureGroupList))
        {
            return DefaultTupleConstraint.instance();
        }
        if (context.isNonEmpty()) {
            Set<CrossJoinArg> joinArgs =
                new CrossJoinArgFactory(false).buildConstraintFromAllAxes(
                    context);
            if (joinArgs.size() > 0) {
                final CrossJoinArg[] args =
                    joinArgs.toArray(new CrossJoinArg[joinArgs.size()]);
                final List<RolapCubeLevel> soughtLevels =
                    new ArrayList<RolapCubeLevel>(levels);
                soughtLevels.addAll(RolapNativeSet.getLevels(args));
                return new RolapNativeCrossJoin.NonEmptyCrossJoinConstraint(
                    args,
                    context,
                    measureGroupList,
                    soughtLevels);
            }
        }
        return new SqlContextConstraint(
            context, measureGroupList, levels, false);
    }

    public MemberChildrenConstraint getChildByNameConstraint(
        RolapMember parent,
        Id.NameSegment childName)
    {
        // Ragged hierarchies span multiple levels, so SQL WHERE does not work
        // there
        if (!enabled || parent.getHierarchy().isRagged()) {
            return DefaultMemberChildrenConstraint.instance();
        }
        return new ChildByNameConstraint(childName);
    }

    /**
     * Returns a constraint that allows to read all children of multiple parents
     * at once using a LevelMember query style. This does not work
     * for parent/child hierarchies.
     *
     * @param parentMembers List of parents (all must belong to same level)
     * @param mcc           The constraint that would return the children for
     *                      each single parent
     * @return constraint
     */
    public TupleConstraint getDescendantsConstraint(
        List<RolapMember> parentMembers,
        MemberChildrenConstraint mcc)
    {
        return new DescendantsConstraint(parentMembers, mcc);
    }
}

// End SqlConstraintFactory.java
