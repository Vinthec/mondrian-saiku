/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// Copyright (C) 2001-2005 Julian Hyde
// Copyright (C) 2005-2013 Pentaho and others
// All Rights Reserved.
*/
package mondrian.rolap;

import mondrian.olap.Util;
import mondrian.resource.MondrianResource;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * <code>SiblingIterator</code> helps traverse a hierarchy of members, by
 * remembering the position at each level. Each SiblingIterator has a parent, to
 * which it defers when the last child of the current member is reached.
 *
 * <p>The neighbours of a member are those beside it among the children of its
 * parent, and then those of its cousins. A member that its parent does not list
 * among its children, such as a calculated member, has no neighbours.
 */
class SiblingIterator {
    private final MemberReader reader;
    private final SiblingIterator parentIterator;
    private List<RolapMember> siblings;
    private int position;

    private SiblingIterator(MemberReader reader, RolapMember member) {
        this.reader = reader;
        final RolapMember parent = member.getParentMember();
        if (parent == null) {
            this.siblings = reader.getRootMembers();
        } else {
            this.siblings = getChildren(parent);
        }
        int position = siblings.size() - 1;
        while (position >= 0 && !siblings.get(position).equals(member)) {
            --position;
        }
        this.position = position;
        if (position == -1) {
            this.siblings = Collections.emptyList();
        }
        this.parentIterator =
            parent == null || position == -1
                ? null
                : new SiblingIterator(reader, parent);
    }

    /**
     * Returns the member a number of places after a member, or before it if the
     * number is negative.
     *
     * @param reader Member reader
     * @param member Member
     * @param n Number of places
     * @return Member, or the null member if there is none
     */
    static RolapMember getLeadMember(
        MemberReader reader, RolapMember member, int n)
    {
        if (n == 0 || member.isNull()) {
            return member;
        }
        final SiblingIterator iterator = new SiblingIterator(reader, member);
        RolapMember sibling = null;
        for (; n > 0; n--) {
            if (!iterator.hasNext()) {
                return member.getHierarchy().getNullMember();
            }
            sibling = iterator.nextMember();
        }
        for (; n < 0; n++) {
            if (!iterator.hasPrevious()) {
                return member.getHierarchy().getNullMember();
            }
            sibling = iterator.previousMember();
        }
        return sibling;
    }

    /**
     * Adds the members from a member to another one of the same level to a list.
     * Adds none if the latter comes first.
     *
     * @param reader Member reader
     * @param startMember First member
     * @param endMember Last member
     * @param list List to add to
     */
    static void getMemberRange(
        MemberReader reader,
        RolapMember startMember,
        RolapMember endMember,
        List<RolapMember> list)
    {
        assert startMember != null;
        assert endMember != null;
        assert startMember.getLevel() == endMember.getLevel();

        if (startMember.equals(endMember)) {
            list.add(startMember);
            return;
        }
        final SiblingIterator iterator =
            new SiblingIterator(reader, startMember);
        iterator.checkHasNeighbours(startMember);
        new SiblingIterator(reader, endMember).checkHasNeighbours(endMember);
        if (reader.compare(startMember, endMember, false) > 0) {
            return;
        }
        list.add(startMember);
        while (iterator.hasNext()) {
            final RolapMember member = iterator.nextMember();
            list.add(member);
            if (member.equals(endMember)) {
                return;
            }
        }
        throw Util.newInternal(
            "sibling iterator did not hit end point, start="
            + startMember + ", end=" + endMember);
    }

    private void checkHasNeighbours(RolapMember member) {
        if (position == -1) {
            throw MondrianResource.instance().RangeMemberHasNoNeighbours.ex(
                member.getUniqueName());
        }
    }

    private List<RolapMember> getChildren(RolapMember parent) {
        final List<RolapMember> children = new ArrayList<RolapMember>();
        reader.getMemberChildren(parent, children);
        return children;
    }

    private boolean hasNext() {
        return position < siblings.size() - 1
            || parentIterator != null
            && parentIterator.hasNext();
    }

    private RolapMember nextMember() {
        if (++position >= siblings.size()) {
            siblings = getChildren(parentIterator.nextMember());
            position = 0;
        }
        return siblings.get(position);
    }

    private boolean hasPrevious() {
        return position > 0
            || parentIterator != null
            && parentIterator.hasPrevious();
    }

    private RolapMember previousMember() {
        if (--position < 0) {
            siblings = getChildren(parentIterator.previousMember());
            position = siblings.size() - 1;
        }
        return siblings.get(position);
    }
}

// End SiblingIterator.java
