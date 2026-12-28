/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
*/
package mondrian.test;

import mondrian.olap.*;
import mondrian.rolap.RolapUtil;

import java.util.*;

/**
 * Test case for <code>TopCount</code>, <code>BottomCount</code> and
 * <code>Filter</code> evaluated in SQL where members without facts take part,
 * that is, with {@link MondrianProperties#DistinguishUndefinedCells}.
 *
 * <p>Each set is evaluated in memory, which gives the expected result, then in
 * SQL: the members have to be the same and in the same order, including those
 * whose sort keys are equal. The cube is that of {@link UndefinedCellTest};
 * [Target] is of another measure group, and known by day here.
 */
public class RankingInSqlTest extends FoodMartTestCase {
    private static final String SALES = "[Measures].[Unit Sales]";
    private static final String TARGET = "[Measures].[Target]";
    private static final String BALANCE = "[Measures].[Balance]";
    private static final String LARGE = "[Measures].[Large Units]";

    private static final String DAYS =
        "[Time].[Calendar].[1997].[Q2].[6].Children";
    private static final String MONTHS = "[Time].[Calendar].[Month].Members";
    private static final String YEARS = "[Time].[Calendar].[Year].Members";
    private static final String PRODUCTS =
        "[Product].[Products].[Product Name].Members";
    private static final String SUBCATEGORIES =
        "Descendants([Product].[Products].[Food],"
        + " [Product].[Products].[Product Subcategory])";
    private static final String DRINKS =
        "[Product].[Products].[Drink].[Beverages]";

    /** One for each kind of aggregate and operation. */
    private static final String[] KEYS = {
        SALES, BALANCE, LARGE, TARGET,
        "[Measures].[Least Units]", "[Measures].[Most Units]",
        "[Measures].[Average Units]", "[Measures].[Sale Count]",
        "[Measures].[Buyers]",
        "[Measures].[Gap]",
        "[Measures].[Progress]",
        "- " + BALANCE,
        BALANCE + " / " + LARGE,
        SALES + " - 2 * " + BALANCE,
        "3 * " + LARGE + " - " + BALANCE,
        "Iif(" + SALES + " > 1000, " + SALES + ", " + TARGET + ")",
        "Iif(" + LARGE + " = 0, NULL, " + SALES + " / " + LARGE + ")",
        "Iif(" + SALES + " / " + LARGE + " > 50, 1, 2)"};

    private static final String[] CONDITIONS = {
        "%s > 0", "%s = 0", "NOT %s < 60", "%s <= 0 OR %s > 1000",
        "NOT (%s <> 0 AND " + SALES + " > 100)"};

    /** SQL statements executed since the last call to {@link #execute}. */
    private final List<String> sqls =
        Collections.synchronizedList(new ArrayList<String>());

    protected void setUp() throws Exception {
        super.setUp();
        propSaver.set(propSaver.props.DistinguishUndefinedCells, true);
        // Slow, therefore once.
        RolapUtil.setHook(
            new RolapUtil.ExecuteQueryHook() {
                public void onExecuteQuery(String sql) {
                    sqls.add(sql);
                }
            });
    }

    protected void tearDown() throws Exception {
        RolapUtil.setHook(null);
        super.tearDown();
    }

    public TestContext getTestContext() {
        return getTestContext("");
    }

    private TestContext getTestContext(String aggregate) {
        return new UndefinedCellTest().getTestContext("", "", aggregate);
    }

    private void setNative(TestContext context, boolean enable) {
        propSaver.set(propSaver.props.EnableNativeFilter, enable);
        propSaver.set(propSaver.props.EnableNativeTopCount, enable);
        propSaver.set(propSaver.props.EnableNativeCrossJoin, enable);
        propSaver.set(propSaver.props.EnableNativeNonEmpty, enable);
        // A schema reads these properties when it is loaded.
        context.flushSchemaCache();
    }

    private Axis execute(
        TestContext context, String set, String where, boolean nonEmpty,
        boolean named)
    {
        sqls.clear();
        return context.executeQuery(
                (named ? "with set [Named] as " + set + "\n" : "")
                + "select " + (nonEmpty ? "non empty " : "")
                + (named ? "[Named]" : set) + " on 0\n"
                + "from [Sales and Targets]\n"
                + where).getAxes()[0];
    }

    /** Returns the last query that ranks or filters members, or null. */
    private String getRankingSql() {
        String ranking = null;
        for (String sql : sqls) {
            if (sql.contains(" from (") && sql.contains(" order by ")) {
                ranking = sql;
            }
        }
        return ranking;
    }

    /**
     * Checks that sets are the same in memory and in SQL, as an axis and as a
     * named set, with and without NON EMPTY.
     */
    private void assertSameInSql(
        TestContext context, String where, Collection<String> sets)
    {
        final Map<String, String> expected = new HashMap<String, String>();
        final List<String> failures = new ArrayList<String>();
        for (boolean enable : new boolean[] {false, true}) {
            setNative(context, enable);
            for (String set : sets) {
                for (int i = 0; i < 4; i++) {
                    final boolean nonEmpty = i % 2 == 1;
                    final boolean named = i >= 2;
                    final Axis axis =
                        execute(context, set, where, nonEmpty, named);
                    final String names = toString(axis);
                    final String key = set + nonEmpty;
                    if (!enable && !named) {
                        expected.put(key, names);
                    }
                    if (!names.equals(expected.get(key))) {
                        failures.add(
                            set + (nonEmpty ? ", non empty" : "")
                            + (named ? ", named" : "")
                            + (enable ? ", SQL" : ", memory") + ":\n"
                            + names + "\nexpected:\n" + expected.get(key));
                    }
                    if (i == 0 && enable != (getRankingSql() != null)) {
                        failures.add(set + ": SQL " + sqls);
                    }
                }
            }
        }
        if (!failures.isEmpty()) {
            fail(
                failures.size() + " differences\n"
                + String.join(
                    "\n", failures.subList(0, Math.min(failures.size(), 9))));
        }
    }

    private static String toString(Axis axis) {
        final List<String> names = new ArrayList<String>();
        for (Position position : axis.getPositions()) {
            names.add(position.get(0).getUniqueName());
        }
        return names + (axis.isUncertain() ? " uncertain" : "");
    }

    private static List<String> rankings(
        String set, String[] keys, int... counts)
    {
        final List<String> list = new ArrayList<String>();
        for (String key : keys) {
            for (int count : counts) {
                for (String function : new String[] {"Top", "Bottom"}) {
                    list.add(
                        function + "Count(" + set + ", " + count + ", " + key
                        + ")");
                }
            }
        }
        return list;
    }

    private static List<String> filters(String set, String[] keys) {
        final List<String> list = new ArrayList<String>();
        for (String key : keys) {
            for (String condition : CONDITIONS) {
                list.add(
                    "Filter(" + set + ", "
                    + condition.replace("%s", "(" + key + ")") + ")");
            }
        }
        return list;
    }

    public void testRanking() {
        assertSameInSql(
            getTestContext(), "", rankings("{" + DAYS + "}", KEYS, 1, 7, 23));
    }

    public void testFilter() {
        assertSameInSql(
            getTestContext(), "", filters("{" + DAYS + "}", KEYS));
    }

    private static List<String> variousSets() {
        final List<String> list = new ArrayList<String>();
        final String[] keys = {
            BALANCE, "[Measures].[Gap]", "[Measures].[Average Units]"};
        for (String set : new String[] {
            MONTHS, SUBCATEGORIES, DRINKS + ".Children",
            "[Time].[Calendar].Children", "[Time].[Weekly].[Week].Members"})
        {
            list.addAll(rankings("{" + set + "}", keys, 5, 60));
            list.addAll(filters(set, keys));
        }
        return list;
    }

    /**
     * The database returns only the members of the set, whatever the function,
     * sort key or condition: they are not read into memory to be ranked there.
     */
    public void testRowsRead() {
        final TestContext context = getTestContext();
        // Load the cells of no other member.
        propSaver.set(propSaver.props.MaxConstraints, 10000);
        propSaver.set(propSaver.props.OptimizePredicates, false);
        setNative(context, true);
        final List<String> sets = rankings(PRODUCTS, KEYS, 25);
        sets.addAll(filters(PRODUCTS, KEYS));
        sets.add("TopCount(" + PRODUCTS + ", 25)");
        sets.add("BottomCount(" + PRODUCTS + ", 25)");
        final List<String> failures = new ArrayList<String>();
        for (String set : sets) {
            context.flushSchemaCache();
            final long before = getRowCount(context);
            final int size = execute(context, set, "", false, false)
                .getPositions().size();
            final long rows = getRowCount(context) - before;
            // The members, then the cells of the default measure.
            if (getRankingSql() == null || rows > 2 * size) {
                failures.add(set + ": " + size + ", rows " + rows + sqls);
            }
        }
        assertEquals(Collections.emptyList(), failures);
    }

    private static long getRowCount(TestContext context) {
        return MondrianServer.forConnection(context.getConnection())
            .getMonitor().getServer()
            .sqlStatementRowFetchCount;
    }

    /** Members of any level, whose keys may consist of several columns. */
    public void testSets() {
        assertSameInSql(getTestContext(), "", variousSets());
    }

    /** The current member is not the same in all contexts. */
    public void testCurrentMember() {
        final String[] keys = {BALANCE, "[Measures].[Gap]"};
        for (String set : rankings(
            "[Time].[Calendar].CurrentMember.Children", keys, 2))
        {
            assertSameInSql(
                getTestContext(), "",
                Collections.singletonList(
                    "Generate([Time].[Calendar].[Quarter].Members, " + set
                    + ")"));
        }
    }

    /** Conditions on the facts do not remove members. */
    public void testSlicer() {
        for (String where : new String[] {
            "where [Product].[Products].[Drink]",
            "where {[Product].[Products].[Drink],"
                + " [Product].[Products].[Food]}",
            // no facts
            "where [Time].[Weekly].[1998]",
            "where {[Time].[Weekly].[1998].[10], [Time].[Weekly].[1998].[11]}",
            // another hierarchy of the dimension
            "where [Time].[Weekly].[1997].[24]"})
        {
            final List<String> sets = rankings(DAYS, KEYS, 7);
            sets.addAll(filters(DAYS, new String[] {LARGE, "[Measures].[Gap]"}));
            sets.addAll(rankings(MONTHS, new String[] {BALANCE}, 7));
            assertSameInSql(getTestContext(), where, sets);
        }
        // [Target] does not depend on customers, so would be unknown.
        final String[] keys = {
            BALANCE, "[Measures].[Average Units]", "[Measures].[Buyers]",
            BALANCE + " / " + LARGE};
        for (String where : new String[] {
            "where [Customer].[Gender].[F]",
            "where {([Customer].[Gender].[F], [Product].[Products].[Drink]),"
                + " ([Customer].[Gender].[M], [Product].[Products].[Food])}"})
        {
            final List<String> sets = rankings(DAYS, keys, 7);
            sets.addAll(filters(DAYS, new String[] {BALANCE}));
            if (!where.contains("[Product]")) {
                sets.addAll(rankings(PRODUCTS, keys, 25));
            }
            assertSameInSql(getTestContext(), where, sets);
        }
    }

    /** Conditions on names, and TopCount of a Filter. */
    public void testNestedFilter() {
        final String name =
            "[Product].[Products].CurrentMember.Name MATCHES \".*Bagels.*\"";
        final List<String> sets = new ArrayList<String>();
        for (String condition : new String[] {
            BALANCE + " < 5", BALANCE + " / " + LARGE + " > 3"})
        {
            sets.add("Filter(" + PRODUCTS + ", " + condition + ")");
            sets.addAll(
                rankings(
                    "Filter(" + PRODUCTS + ", " + condition + ")",
                    new String[] {SALES, TARGET}, 25));
        }
        sets.add("TopCount(" + PRODUCTS + ", 25)");
        sets.add("BottomCount(" + PRODUCTS + ", 25)");
        assertSameInSql(getTestContext(), "", sets);

        // The dialect of the test database knows no regular expressions.
        assertInMemory(
            "TopCount(Filter(" + PRODUCTS + ", " + name + "), 2, " + SALES + ")",
            "has no translation");
    }

    /** Members of which a role sees a part. */
    public void testRoles() {
        final String products =
            "<HierarchyGrant hierarchy='[Product].[Products]' access='custom'"
            + " rollupPolicy='%s'%s>\n"
            + "  <MemberGrant member='[Product].[Products].[Drink]' access='all'/>\n"
            + "  <MemberGrant member='[Product].[Products].[Drink].[Dairy]' access='none'/>\n"
            + "  <MemberGrant member='[Product].[Products].[Food].[Deli]' access='all'/>\n"
            + "</HierarchyGrant>\n";
        final String genders =
            "<HierarchyGrant hierarchy='[Customer].[Gender]' access='custom'"
            + " rollupPolicy='%s'>\n"
            + "  <MemberGrant member='[Customer].[Gender].[F]' access='all'/>\n"
            + "</HierarchyGrant>\n";
        final String[] keys = {
            BALANCE, "[Measures].[Average Units]", "[Measures].[Buyers]",
            SALES + " - 2 * " + BALANCE};
        for (String grants : new String[] {
            products.replace("%s'%s", "partial'"),
            products.replace("%s'%s", "full'"),
            products.replace(
                "%s'%s",
                "partial' topLevel='[Product].[Products].[Product Department]'"
                + " bottomLevel='[Product].[Products].[Product Category]'"),
            genders.replace("%s", "partial"),
            genders.replace("%s", "full"),
            products.replace("%s'%s", "partial'")
                + genders.replace("%s", "partial")})
        {
            final TestContext context = getTestContext().insertRole(
                "<Role name='Some'>\n"
                + "<SchemaGrant access='none'>\n"
                + "<CubeGrant cube='Sales and Targets' access='all'>\n"
                + grants
                + "</CubeGrant>\n"
                + "</SchemaGrant>\n"
                + "</Role>\n")
                .withRole("Some");
            final List<String> sets = new ArrayList<String>();
            for (String set : new String[] {
                DAYS, "[Product].[Products].[Product Department].Members",
                "[Product].[Products].[Product Category].Members"})
            {
                sets.addAll(rankings(set, keys, 7));
                sets.addAll(filters(set, new String[] {BALANCE}));
            }
            if (!grants.contains("bottomLevel")) {
                sets.addAll(rankings(PRODUCTS, keys, 25));
            }
            assertSameInSql(context, "", sets);
        }
    }

    /**
     * The measures come from an aggregate table if cells would. By means of
     * Calcite, that is the case of the shapes in MvRegistry only, and years are
     * one of them.
     */
    public void testAggregateTable() {
        final TestContext context =
            getTestContext(UndefinedCellTest.AGGREGATE);
        final List<String> sets =
            rankings(YEARS, new String[] {SALES, "[Measures].[Progress]"}, 1, 2);
        sets.addAll(filters(YEARS, new String[] {SALES}));
        for (boolean aggregates : new boolean[] {false, true}) {
            propSaver.set(propSaver.props.UseAggregates, aggregates);
            propSaver.set(propSaver.props.ReadAggregates, aggregates);
            assertSameInSql(context, "", sets);
            context.flushSchemaCache();
            execute(context, sets.get(0), "", false, false);
            final String sql = getRankingSql();
            assertEquals(
                sql, aggregates,
                sql.contains("agg_c_14_sales_fact_1997"));
        }
    }

    /**
     * Checks that a set cannot be evaluated in SQL, and what the error message
     * says if it is too large to be evaluated in memory.
     */
    private void assertInMemory(String set, String... messages) {
        final TestContext context = getTestContext();
        setNative(context, true);
        final int limit = propSaver.props.RankingMemoryLimit.get();
        final int size =
            execute(context, set, "", false, false).getPositions().size();
        assertTrue(set, size > 0);
        assertNull(set, getRankingSql());
        propSaver.set(propSaver.props.RankingMemoryLimit, 3);
        try {
            execute(context, set, "", false, false);
            fail(set);
        } catch (MondrianException e) {
            Throwable cause = e;
            while (cause.getCause() != null) {
                cause = cause.getCause();
            }
            final String message = cause.getMessage();
            for (String expected : messages) {
                assertTrue(message, message.contains(expected));
            }
        } finally {
            propSaver.set(propSaver.props.RankingMemoryLimit, limit);
        }
    }

    /** A set that is too large is an error, which tells what to do. */
    public void testMemoryLimit() {
        assertInMemory(
            "TopCount(" + PRODUCTS + ", 2, Abs(" + SALES + "))",
            "TopCount", PRODUCTS, "1,560 elements", "the limit is 3 ",
            "mondrian.rolap.RankingMemoryLimit", "has no translation");
        assertInMemory(
            "Filter(" + PRODUCTS + ", Abs(" + SALES + ") > 10)",
            "Filter", "1,560 elements", "has no translation");
        assertInMemory(
            "BottomCount(Crossjoin(" + DAYS + ", [Customer].[Gender].Members),"
            + " 2, " + SALES + ")",
            "BottomCount", "90 elements");
        assertInMemory(
            "TopCount(Tail(" + PRODUCTS + ", 9), 2, " + SALES + ")",
            "9 elements");
        assertInMemory(
            "TopCount(" + DAYS + ", 2, (" + SALES + ", [Customer].[Gender].[F]))",
            "30 elements", "has no translation");
    }
}

// End RankingInSqlTest.java
