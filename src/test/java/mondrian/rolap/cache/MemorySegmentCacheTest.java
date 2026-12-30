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

import mondrian.rolap.BitKey;
import mondrian.spi.SegmentBody;
import mondrian.spi.SegmentColumn;
import mondrian.spi.SegmentHeader;
import mondrian.util.ByteString;

import org.junit.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/** Tests {@link MemorySegmentCache}. */
public class MemorySegmentCacheTest {
    private static final int THREAD_COUNT = 8;
    private static final int SEGMENT_COUNT = 5000;

    private final MemorySegmentCache cache = new MemorySegmentCache();
    /** Referred to here, so that the garbage collector does not take it. */
    private final SegmentBody body = newBody();

    /**
     * The threads that load segments share the cache. It used to lose segments,
     * or to fail with a ClassCastException in HashMap.
     */
    @Test
    public void threadsShareTheCache() throws Exception {
        final CyclicBarrier start = new CyclicBarrier(THREAD_COUNT);
        final ExecutorService executor =
            Executors.newFixedThreadPool(THREAD_COUNT);
        try {
            final List<Future<Void>> futures = new ArrayList<Future<Void>>();
            for (int i = 0; i < THREAD_COUNT; i++) {
                final int thread = i;
                futures.add(
                    executor.submit(
                        new Callable<Void>() {
                            public Void call() throws Exception {
                                start.await();
                                useCache(thread);
                                return null;
                            }
                        }));
            }
            for (Future<Void> future : futures) {
                future.get();
            }
        } finally {
            executor.shutdownNow();
        }
        assertEquals(
            THREAD_COUNT * SEGMENT_COUNT / 2,
            cache.getSegmentHeaders().size());
    }

    /** Puts segments that no other thread has, and removes every second. */
    private void useCache(int thread) {
        for (int i = 0; i < SEGMENT_COUNT; i++) {
            final SegmentHeader header = newHeader(thread + "/" + i);
            cache.put(header, body);
            assertTrue(cache.contains(header));
            if (i % 2 == 0) {
                assertTrue(cache.remove(header));
                assertFalse(cache.contains(header));
            } else {
                assertSame(body, cache.get(header));
            }
            if (i % 1000 == 0) {
                cache.getSegmentHeaders();
            }
        }
    }

    private static SegmentHeader newHeader(String measureName) {
        return new SegmentHeader(
            "FoodMart",
            new ByteString(new byte[] {1}),
            "Sales",
            measureName,
            Collections.<SegmentColumn>emptyList(),
            Collections.<String>emptyList(),
            "sales_fact_1997",
            BitKey.Factory.makeBitKey(1),
            Collections.<SegmentColumn>emptyList());
    }

    private static SegmentBody newBody() {
        return (SegmentBody) Proxy.newProxyInstance(
            MemorySegmentCacheTest.class.getClassLoader(),
            new Class<?>[] {SegmentBody.class},
            new InvocationHandler() {
                public Object invoke(Object proxy, Method method, Object[] args)
                {
                    throw new UnsupportedOperationException(method.getName());
                }
            });
    }
}

// End MemorySegmentCacheTest.java
