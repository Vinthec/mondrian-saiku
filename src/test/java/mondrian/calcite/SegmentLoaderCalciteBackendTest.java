/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// Copyright (C) 2026 Spicule
// All Rights Reserved.
*/
package mondrian.calcite;

import mondrian.rolap.agg.FactCondition;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.Assert.*;/**
 * Tests that a request for cells that can not be written in SQL is an error,
 * and that it is counted.
 */
public class SegmentLoaderCalciteBackendTest {

    @BeforeEach public void resetCounter() {
        CalcitePlannerAdapters.resetUnsupportedCount();
    }

    @AfterEach public void clearCounter() {
        CalcitePlannerAdapters.resetUnsupportedCount();
    }

    @Test public void unsupportedRequestIsAnErrorAndCounts() {
        try {
            CalcitePlannerAdapters.fromSegmentLoad(null, FactCondition.ALL);
            fail("expected UnsupportedTranslation");
        } catch (UnsupportedTranslation ex) {
            assertNotNull(ex.getMessage());
        }
        assertEquals(1, CalcitePlannerAdapters.unsupportedCount());
        assertEquals(1, CalcitePlannerAdapters.segmentLoadUnsupportedCount());
    }
}

// End SegmentLoaderCalciteBackendTest.java
