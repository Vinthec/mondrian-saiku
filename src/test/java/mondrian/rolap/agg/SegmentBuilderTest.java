/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// Copyright (C) 2002-2005 Julian Hyde
// Copyright (C) 2005-2014 Pentaho and others
// All Rights Reserved.
*/
package mondrian.rolap.agg;

import mondrian.rolap.CellKey;
import mondrian.spi.SegmentBody;
import mondrian.util.Pair;

import junit.framework.TestCase;

import java.util.*;

/**
 * <p>Test for <code>SegmentBuilder</code>.</p>
 *
 * @author mcampbell
 */
public class SegmentBuilderTest extends TestCase {

    public void testSegmentBodyIterator() {
        // checks that cell key coordinates are generated correctly
        // when a null member is present.
        List<Pair<SortedSet<Comparable>, Boolean>> axes =
            new ArrayList<Pair<SortedSet<Comparable>, Boolean>>();
        axes.add(new Pair<SortedSet<Comparable>, Boolean>(
            new TreeSet<Comparable>(
                Arrays.asList(
                    new String[] { "foo1", "bar1"})), true)); // nullAxisFlag=T
        axes.add(new Pair<SortedSet<Comparable>, Boolean>(
            new TreeSet<Comparable>(
                Arrays.asList(new String[] { "foo2", "bar2", "baz3"})), false));
        SegmentBody testBody = new DenseIntSegmentBody(
            new BitSet(), new int[]{1, 2, 3, 4, 5, 6, 7, 8, 9},
            axes);
        Map<CellKey, Object> valueMap = testBody.getValueMap();
        assertEquals(
            "{(0, 0)=1, "
            + "(0, 1)=2, "
            + "(0, 2)=3, "
            + "(1, 0)=4, "
            + "(1, 1)=5, "
            + "(1, 2)=6, "
            + "(2, 0)=7, "
            + "(2, 1)=8, "
            + "(2, 2)=9}",
            valueMap.toString());
    }
}

// End SegmentBuilderTest.java
