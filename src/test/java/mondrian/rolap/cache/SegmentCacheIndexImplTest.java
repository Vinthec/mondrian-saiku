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
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;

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
        header =
            new SegmentHeader(
                "FoodMart",
                new ByteString(new byte[] {1}),
                "Sales",
                "Unit Sales",
                Collections.singletonList(
                    new SegmentColumn(GENDER, 2, null)),
                Collections.<String>emptyList(),
                "sales_fact_1997",
                BitKey.Factory.makeBitKey(1),
                Collections.<SegmentColumn>emptyList());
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
