/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// Copyright (C) 2026 Spicule
// All Rights Reserved.
*/
package mondrian.rolap;

import mondrian.calc.TupleCollections;
import mondrian.calc.TupleList;
import mondrian.olap.Member;
import mondrian.olap.Position;
import mondrian.test.TestContext;

import com.sun.management.ThreadMXBean;

import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests how elements that have facts in common are told apart.
 */
public class FactGroupTest {
    private static final int ELEMENT_COUNT = 20000;
    private static final int MAX_BYTES_PER_ELEMENT = 5000;

    private static List<Member> members(String set) {
        final List<Member> members = new ArrayList<Member>();
        for (Position position
            : TestContext.instance().executeQuery(
                "select {} on 0, " + set + " on 1 from [Sales]")
                .getAxes()[1].getPositions())
        {
            members.add(position.get(0));
        }
        return members;
    }

    /**
     * A long list of tuples that are far apart, and their total. Each has 5 * 7
     * * 4 combinations of ancestors, too many to keep.
     */
    @Test
    public void splitOfLongListNeedsLittleMemory() {
        final List<Member> customers = members("[Customers].[Name].Members");
        final List<Member> products =
            members("[Product].[Product Name].Members");
        final List<Member> months = members("[Time].[Month].Members");
        final Random random = new Random(1);
        final TupleList elements = TupleCollections.createList(3);
        for (int i = 0; i < ELEMENT_COUNT; i++) {
            elements.add(
                Arrays.asList(
                    customers.get(i % customers.size()),
                    products.get(i / customers.size()),
                    months.get(random.nextInt(months.size()))));
        }
        final List<Member> total =
            Arrays.asList(
                members("[Customers].[All Customers]").get(0),
                members("[Product].[All Products]").get(0),
                months.get(0).getParentMember().getParentMember());
        elements.add(total);

        final ThreadMXBean threads =
            (ThreadMXBean) ManagementFactory.getThreadMXBean();
        final long before = threads.getCurrentThreadAllocatedBytes();
        final List<FactGroup> groups = FactGroup.split(elements);
        final long bytesPerElement =
            (threads.getCurrentThreadAllocatedBytes() - before)
            / elements.size();

        assertEquals(2, groups.size());
        assertEquals(ELEMENT_COUNT, groups.get(0).getElements().size());
        assertEquals(total, groups.get(1).getElements().get(0));
        assertTrue(
            bytesPerElement < MAX_BYTES_PER_ELEMENT,
            "allocates " + bytesPerElement + " bytes for each element");
    }
}

// End FactGroupTest.java
