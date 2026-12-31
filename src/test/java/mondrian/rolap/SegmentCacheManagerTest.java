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

import mondrian.olap.*;
import mondrian.server.StringRepositoryContentFinder;
import mondrian.test.FoodMartTestCase;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Tests how queries wait for the SQL statements that read cells: there may be
 * more of them than {@code mondrian.rolap.maxSqlThreads}, and they may never
 * end because the query is canceled or the server is shut down.
 *
 * <p>Each test has a server of its own, because a server reads the limit when
 * it is created.
 */
public class SegmentCacheManagerTest extends FoodMartTestCase {
    private final ExecutorService clients =
        Executors.newCachedThreadPool(
            runnable -> {
                final Thread thread = new Thread(runnable);
                thread.setDaemon(true);
                return thread;
            });
    private MondrianServer server;

    protected void tearDown() throws Exception {
        RolapUtil.setHook(null);
        clients.shutdownNow();
        if (server != null) {
            server.shutdown();
        }
        super.tearDown();
    }

    /** All statements run, whatever the limit is. */
    public void testStatementsWait() throws Exception {
        final List<String> expected = values(connect(100), 5);
        assertEquals(expected, values(connect(1), 5));
        assertEquals(expected, values(connect(2), 5));
    }

    /** A query may have more statements than the default limit. */
    public void testManyStatements() throws Exception {
        final List<String> values = values(connect(100), 120);
        assertEquals(120, values.size());
        assertFalse(values.contains(""));
        assertEquals(values.subList(0, 5), values(connect(100), 5));
    }

    /** As many statements run at the same time as the limit allows. */
    public void testStatementsRunConcurrently() throws Exception {
        final Connection connection = connect(3);
        values(connection, 1);
        final CyclicBarrier barrier = new CyclicBarrier(3);
        onLoad(() -> barrier.await(30, TimeUnit.SECONDS));
        assertEquals(7, values(connection, 7).size());
    }

    /** Statements of a query that is canceled do not run. */
    public void testCancel() throws Exception {
        checkCancel();
        propSaver.set(propSaver.props.DisableCaching, true);
        checkCancel();
    }

    private void checkCancel() throws Exception {
        final Connection connection = connect(1);
        final List<String> expected = values(connection, 5);
        flush(connection);
        final Query query = connection.parseQuery(mdx(5));
        final Load first = new Load();
        final Future<List<String>> canceled = submit(query);
        first.awaitStart();
        query.getStatement().cancel();
        first.finish();
        assertFails(canceled, "canceled");
        assertEquals(expected, get(submit(connection.parseQuery(mdx(5)))));
        assertEquals(1 + 5, first.count.get());
    }

    /** Statements of a query that takes too long do not run. */
    public void testTimeout() throws Exception {
        checkTimeout();
        propSaver.set(propSaver.props.DisableCaching, true);
        checkTimeout();
    }

    private void checkTimeout() throws Exception {
        final Connection connection = connect(1);
        final List<String> expected = values(connection, 5);
        flush(connection);
        final Query query = connection.parseQuery(mdx(5));
        query.getStatement().setQueryTimeoutMillis(1000);
        final Load first = new Load();
        final Future<List<String>> late = submit(query);
        first.awaitStart();
        assertFails(late, "timeout");
        first.finish();
        assertEquals(expected, get(submit(connection.parseQuery(mdx(5)))));
        assertEquals(1 + 5, first.count.get());
    }

    /**
     * A query that waits for the statement of another one gets its cells if the
     * other one is canceled.
     */
    public void testCancelQueryThatSharesStatements() throws Exception {
        final Connection connection = connect(1);
        final List<String> expected = values(connection, 5);
        flush(connection);
        final Query query = connection.parseQuery(mdx(5));
        final Load first = new Load();
        final Future<List<String>> canceled = submit(query);
        first.awaitStart();
        final Future<List<String>> other =
            submit(connection.parseQuery(mdx(5)));
        // The other query has asked for its cells.
        Thread.sleep(1000);
        query.getStatement().cancel();
        first.finish();
        assertFails(canceled, "canceled");
        assertEquals(expected, get(other));
    }

    /** No query waits for ever if the server is shut down. */
    public void testShutdown() throws Exception {
        checkShutdown(1);
    }

    /** Statements that wait do not run if the server is shut down. */
    public void testShutdownWhileStatementsWait() throws Exception {
        checkShutdown(5);
        propSaver.set(propSaver.props.DisableCaching, true);
        checkShutdown(5);
    }

    private void checkShutdown(int count) throws Exception {
        final Connection connection = connect(1);
        values(connection, 1);
        flush(connection);
        final Load first = new Load();
        final Future<List<String>> query =
            submit(connection.parseQuery(mdx(count)));
        first.awaitStart();
        final Future<List<String>> other =
            submit(connection.parseQuery(mdx(count)));
        Thread.sleep(1000);
        server.shutdown();
        server = null;
        first.finish();
        assertFails(query, "Server already shutdown.");
        assertFails(other, "Server already shutdown.");
        assertEquals(1, first.count.get());
    }

    /** Connects to a new server that has a limit. */
    private Connection connect(int limit) {
        if (server != null) {
            server.shutdown();
        }
        propSaver.set(
            propSaver.props.SegmentCacheManagerNumberSqlThreads, limit);
        server =
            MondrianServer.createWithRepository(
                new StringRepositoryContentFinder(""), null);
        final Util.PropertyList properties =
            getTestContext().getConnectionProperties().clone();
        properties.put(
            RolapConnectionProperties.Instance.name(),
            server.getLockBox().register(server).getMoniker());
        return DriverManager.getConnection(properties, null);
    }

    /** Returns a query that needs a statement for each of some groups. */
    private static String mdx(int count) {
        final StringBuilder with = new StringBuilder("WITH");
        final List<String> groups = new ArrayList<String>();
        for (int i = 0; i < count; i++) {
            final String group = "[Product].[Products].[Group " + i + "]";
            groups.add(group);
            with.append(" MEMBER ").append(group)
                .append(" AS Aggregate({Subset(")
                .append("[Product].[Products].[Product Name].Members, ")
                .append(3 * i).append(", 2)})\n");
        }
        return with + "SELECT {[Measures].[Unit Sales]} ON 0,\n"
            + "{" + String.join(", ", groups) + "} ON 1\nFROM [Sales]";
    }

    private static List<String> values(Connection connection, int count) {
        return execute(connection.parseQuery(mdx(count)));
    }

    private static List<String> execute(Query query) {
        final Result result = query.getConnection().execute(query);
        final List<String> values = new ArrayList<String>();
        for (int i = 0; i < result.getAxes()[1].getPositions().size(); i++) {
            values.add(result.getCell(new int[] {0, i}).getFormattedValue());
        }
        return values;
    }

    private Future<List<String>> submit(Query query) {
        return clients.submit(() -> execute(query));
    }

    private static List<String> get(Future<List<String>> future)
        throws Exception
    {
        return future.get(30, TimeUnit.SECONDS);
    }

    private static void assertFails(
        Future<List<String>> future, String message)
        throws Exception
    {
        try {
            fail("should fail: " + get(future));
        } catch (ExecutionException e) {
            final String trace =
                Arrays.toString(Util.convertStackToString(e.getCause()));
            assertTrue(trace, trace.contains(message));
        }
    }

    private static void flush(Connection connection) {
        final CacheControl cacheControl = connection.getCacheControl(null);
        cacheControl.flush(
            cacheControl.createMeasuresRegion(
                connection.getSchema().lookupCube("Sales", true)));
    }

    /** Calls something before each statement that reads cells. */
    private static void onLoad(Callable<?> callable) {
        RolapUtil.setHook(
            new RolapUtil.ExecuteQueryHook() {
                public void onExecuteQuery(String sql) {
                    if (sql.toLowerCase().contains("sum(")) {
                        try {
                            callable.call();
                        } catch (Exception e) {
                            throw new RuntimeException(e);
                        }
                    }
                }
            });
    }

    /** Counts the statements that read cells, and holds the first one. */
    private static class Load {
        final AtomicInteger count = new AtomicInteger();
        private final CountDownLatch started = new CountDownLatch(1);
        private final CountDownLatch finished = new CountDownLatch(1);

        Load() {
            onLoad(
                () -> {
                    if (count.incrementAndGet() == 1) {
                        started.countDown();
                        finished.await();
                    }
                    return null;
                });
        }

        void awaitStart() throws InterruptedException {
            assertTrue(started.await(30, TimeUnit.SECONDS));
        }

        void finish() {
            finished.countDown();
        }
    }
}

// End SegmentCacheManagerTest.java
