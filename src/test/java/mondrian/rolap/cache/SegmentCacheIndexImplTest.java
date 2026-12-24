/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// Copyright (C) 2026 Spicule
// All Rights Reserved.
*/
package mondrian.rolap.cache;

import mondrian.olap.Util;
import mondrian.rolap.BitKey;
import mondrian.server.Execution;
import mondrian.spi.SegmentBody;
import mondrian.spi.SegmentColumn;
import mondrian.spi.SegmentHeader;
import mondrian.util.ArraySortedSet;
import mondrian.util.ByteString;

import org.junit.Before;
import org.junit.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Tests what happens to {@link SegmentCacheIndexImpl} when a partial flush
 * ({@link SegmentCacheIndexImpl#update}) reaches a segment whose load is still
 * in flight.
 *
 * <p>The loader reports back under the header it was started with, so the
 * index must still know that header; otherwise nobody ever completes the
 * future that other queries are waiting on. The tests drive the index directly,
 * in a fixed order, so they need neither threads nor timing.</p>
 */
public class SegmentCacheIndexImplTest {

    private static final String GENDER = "`customer`.`gender`";

    private SegmentCacheIndexImpl index;
    private SegmentHeader header;
    private SegmentHeader flushedHeader;

    @Before
    public void setUp() {
        index = new SegmentCacheIndexImpl(Thread.currentThread());
        header = newHeader();
        final SegmentColumn[] region = {
            new SegmentColumn(
                GENDER,
                2,
                new ArraySortedSet<Comparable>(new Comparable[] {"F"}))
        };
        assertTrue(header.canConstrain(region));
        flushedHeader = header.constrain(region);
        assertFalse(header.equals(flushedHeader));
    }

    private static SegmentHeader newHeader() {
        final BitKey bitKey = BitKey.Factory.makeBitKey(1);
        bitKey.set(0);
        return new SegmentHeader(
            "FoodMart",
            new ByteString(new byte[] {1}),
            "Sales",
            "Unit Sales",
            Collections.singletonList(
                new SegmentColumn(GENDER, 2, null)),
            Collections.<String>emptyList(),
            "sales_fact_1997",
            bitKey,
            Collections.<SegmentColumn>emptyList());
    }

    @Test
    public void partialFlushWhileLoadingStillCompletesTheLoad()
        throws Exception
    {
        index.add(header, null, true);
        final Future<SegmentBody> future =
            index.getFuture(Execution.NONE, header);

        index.update(header, flushedHeader);
        final SegmentBody body = body();
        index.loadSucceeded(header, body);

        assertTrue("queries would wait forever", future.isDone());
        assertSame(body, future.get());
        // What was loaded predates the flush: it must not be reused.
        assertFalse(index.contains(header));
        assertFalse(index.contains(flushedHeader));
    }

    @Test
    public void partialFlushWhileLoadingStillReportsTheFailure()
        throws Exception
    {
        index.add(header, null, true);
        final Future<SegmentBody> future =
            index.getFuture(Execution.NONE, header);

        index.update(header, flushedHeader);
        final RuntimeException failure = new RuntimeException("load failed");
        index.loadFailed(header, failure);

        assertTrue("queries would wait forever", future.isDone());
        try {
            Util.discard(future.get());
            fail("expected the load failure");
        } catch (ExecutionException e) {
            assertSame(failure, e.getCause());
        }
        assertFalse(index.contains(header));
        assertFalse(index.contains(flushedHeader));
    }

    /** A segment that has finished loading keeps its unflushed part. */
    @Test
    public void partialFlushAfterLoadingKeepsTheRestOfTheSegment() {
        index.add(header, null, true);
        index.loadSucceeded(header, body());

        index.update(header, flushedHeader);

        assertFalse(index.contains(header));
        assertTrue(index.contains(flushedHeader));
    }

    @Test
    public void fullFlushWhileLoadingHidesTheLoadFromLaterRequests()
        throws Exception
    {
        checkFlushWhileLoading(false);
    }

    @Test
    public void partialFlushWhileLoadingHidesTheLoadFromLaterRequests()
        throws Exception
    {
        checkFlushWhileLoading(true);
    }

    /**
     * Flushes a segment while it is loading, starts a second load of the same
     * segment, and checks that each load only answers its own requests, even
     * though the first one reports back last.
     */
    private void checkFlushWhileLoading(boolean partial) throws Exception {
        index.add(header, null, true);
        final Future<SegmentBody> before =
            index.getFuture(Execution.NONE, header);

        if (partial) {
            assertFalse(index.update(header, flushedHeader));
        } else {
            index.remove(header);
        }
        assertTrue(
            "a later request joins the earlier load", locate().isEmpty());

        final SegmentHeader header2 = newHeader();
        index.add(header2, null, true);
        final Future<SegmentBody> after =
            index.getFuture(Execution.NONE, header2);
        final SegmentBody newBody = body();
        assertTrue(index.loadSucceeded(header2, newBody));
        assertFalse(before.isDone());
        assertSame(newBody, after.get());

        // The first body is not indexed, so it must not stay in the cache.
        final SegmentBody oldBody = body();
        assertFalse(index.loadSucceeded(header, oldBody));
        assertSame(oldBody, before.get());
        assertSame(newBody, after.get());
        assertEquals(Collections.singletonList(header2), locate());
    }

    /** The late failure of a flushed load does not affect the next load. */
    @Test
    public void failureOfFlushedLoadDoesNotReachTheNextLoad() {
        index.add(header, null, true);
        index.remove(header);
        final SegmentHeader header2 = newHeader();
        index.add(header2, null, true);

        index.loadFailed(header, new RuntimeException("load failed"));

        assertFalse(index.getFuture(Execution.NONE, header2).isDone());
        assertTrue(index.loadSucceeded(header2, body()));
    }

    /**
     * While a load is in flight, the cache may hold a body that is not the
     * right one, so the segment cannot be rolled up.
     */
    @Test
    public void segmentIsNotRolledUpWhileALoadIsInFlight() {
        index.add(header, null, true);
        assertTrue(rollupCandidates().isEmpty());
        index.remove(header);
        final SegmentHeader header2 = newHeader();
        index.add(header2, null, true);
        index.loadSucceeded(header2, body());
        assertTrue(rollupCandidates().isEmpty());

        index.loadSucceeded(header, body());
        assertEquals(
            Collections.singletonList(Collections.singletonList(header2)),
            rollupCandidates());
    }

    private List<SegmentHeader> locate() {
        return index.locate(
            header.schemaName,
            header.schemaChecksum,
            header.cubeName,
            header.measureName,
            header.rolapStarFactTableName,
            header.getConstrainedColumnsBitKey(),
            Collections.<String, Comparable>singletonMap(GENDER, "M"),
            header.compoundPredicates);
    }

    private List<List<SegmentHeader>> rollupCandidates() {
        return index.findRollupCandidates(
            header.schemaName,
            header.schemaChecksum,
            header.cubeName,
            header.measureName,
            header.rolapStarFactTableName,
            BitKey.Factory.makeBitKey(1),
            Collections.<String, Comparable>emptyMap(),
            header.compoundPredicates);
    }

    /** Returns a segment body that only has an identity. */
    private static SegmentBody body() {
        return (SegmentBody) Proxy.newProxyInstance(
            SegmentBody.class.getClassLoader(),
            new Class<?>[] {SegmentBody.class},
            new InvocationHandler() {
                public Object invoke(
                    Object proxy, Method method, Object[] args)
                {
                    throw new UnsupportedOperationException(method.getName());
                }
            });
    }
}

// End SegmentCacheIndexImplTest.java
