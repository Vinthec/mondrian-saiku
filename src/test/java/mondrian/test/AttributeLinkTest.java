/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// Copyright (C) 2026 Spicule
// All Rights Reserved.
*/
package mondrian.test;

import mondrian.olap.*;
import mondrian.rolap.RolapUtil;

import java.sql.*;
import java.util.*;

/**
 * Tests facts that are linked to an attribute that several rows of a dimension
 * share: plans for a month, whereas the calendar has a row for each day.
 *
 * <p>The expected values come from the fact table alone. It has a copy of the
 * year and of the quarter, or of the product family, so no join is needed.
 */
public class AttributeLinkTest extends FoodMartTestCase {
    private static final String TIME_LINK =
        "          <ForeignKeyLink dimension='Time' attribute='Month'>\n"
        + "            <ForeignKey><Column name='the_year'/><Column name='month_of_year'/></ForeignKey>\n"
        + "          </ForeignKeyLink>\n";

    /** Sales by product and month. */
    private static final String PLAN = "agg_c_14_sales_fact_1997";

    /** Sales by product category and month. */
    private static final String CATEGORY_PLAN = "agg_g_ms_pcat_sales_fact_1997";

    private static final String CUBE =
        "<Cube name='Plans' defaultMeasure='Sales'>\n"
        + "  <Dimensions>\n"
        + "    <Dimension name='Time' table='time_by_day' type='TIME' key='Day'>\n"
        + "      <Attributes>\n"
        + "        <Attribute name='Year' keyColumn='the_year' levelType='TimeYears' hasHierarchy='false'/>\n"
        + "        <Attribute name='Quarter' levelType='TimeQuarters' hasHierarchy='false'>\n"
        + "          <Key><Column name='the_year'/><Column name='quarter'/></Key>\n"
        + "          <Name><Column name='quarter'/></Name>\n"
        + "        </Attribute>\n"
        + "        <Attribute name='Month' levelType='TimeMonths' hasHierarchy='false'>\n"
        + "          <Key><Column name='the_year'/><Column name='month_of_year'/></Key>\n"
        + "          <Name><Column name='month_of_year'/></Name>\n"
        + "          <Property attribute='Month Name'/>\n"
        + "        </Attribute>\n"
        + "        <Attribute name='Month Name' keyColumn='the_month' hasHierarchy='false'/>\n"
        + "        <Attribute name='Day' levelType='TimeDays' keyColumn='time_id' hasHierarchy='false'/>\n"
        + "      </Attributes>\n"
        + "      <Hierarchies>\n"
        + "        <Hierarchy name='Time' allMemberName='All Times'>\n"
        + "          <Level attribute='Year'/>\n"
        + "          <Level attribute='Quarter'/>\n"
        + "          <Level attribute='Month'/>\n"
        + "          <Level attribute='Day'/>\n"
        + "        </Hierarchy>\n"
        + "      </Hierarchies>\n"
        + "    </Dimension>\n"
        + "    <Dimension source='Product'/>\n"
        + "  </Dimensions>\n"
        + "  <MeasureGroups>\n"
        + "    <MeasureGroup name='Sales' table='sales_fact_1997'>\n"
        + "      <Measures>\n"
        + "        <Measure name='Sales' column='unit_sales' aggregator='sum' formatString='#'/>\n"
        + "      </Measures>\n"
        + "      <DimensionLinks>\n"
        + "        <ForeignKeyLink dimension='Time' foreignKeyColumn='time_id'/>\n"
        + "        <ForeignKeyLink dimension='Product' foreignKeyColumn='product_id'/>\n"
        + "      </DimensionLinks>\n"
        + "    </MeasureGroup>\n"
        + "    <MeasureGroup name='Plan' table='" + PLAN + "'>\n"
        + "      <Measures>\n"
        + "        <Measure name='Plan' column='unit_sales' aggregator='sum' formatString='#'/>\n"
        + "        <Measure name='Plan Rows' aggregator='count' formatString='#'/>\n"
        + "      </Measures>\n"
        + "      <DimensionLinks>\n"
        + TIME_LINK
        + "        <ForeignKeyLink dimension='Product' foreignKeyColumn='product_id'/>\n"
        + "      </DimensionLinks>\n"
        + "    </MeasureGroup>\n"
        + "    <MeasureGroup name='Category Plan' table='" + CATEGORY_PLAN + "'>\n"
        + "      <Measures>\n"
        + "        <Measure name='Category Plan' column='unit_sales' aggregator='sum' formatString='#'/>\n"
        + "      </Measures>\n"
        + "      <DimensionLinks>\n"
        + TIME_LINK
        + "        <ForeignKeyLink dimension='Product' attribute='Product Category'>\n"
        + "          <ForeignKey>\n"
        + "            <Column name='product_family'/>\n"
        + "            <Column name='product_department'/>\n"
        + "            <Column name='product_category'/>\n"
        + "          </ForeignKey>\n"
        + "        </ForeignKeyLink>\n"
        + "      </DimensionLinks>\n"
        + "    </MeasureGroup>\n"
        + "  </MeasureGroups>\n"
        + "</Cube>\n";

    /** Role that sees the second quarter. */
    private static final String SPRING =
        "<Role name='Spring'>\n"
        + "  <SchemaGrant access='none'>\n"
        + "    <CubeGrant cube='Plans' access='all'>\n"
        + "      <HierarchyGrant hierarchy='[Time].[Time]' access='custom' rollupPolicy='partial'>\n"
        + "        <MemberGrant member='[Time].[Time].[1997].[Q2]' access='all'/>\n"
        + "      </HierarchyGrant>\n"
        + "    </CubeGrant>\n"
        + "  </SchemaGrant>\n"
        + "</Role>";

    private static final String JUNE = "[Time].[Time].[1997].[Q2].[6]";

    @Override
    public TestContext getTestContext() {
        return super.getTestContext().insertCube(CUBE).withCube("Plans");
    }

    /** Runs a query on the database; returns the rows, as key and number. */
    private Map<String, Long> sql(String sql) throws SQLException {
        final java.sql.Connection connection =
            getTestContext().getConnection().getDataSource().getConnection();
        try {
            final ResultSet resultSet =
                connection.createStatement().executeQuery(
                    sql.replace('`', '"'));
            final int count = resultSet.getMetaData().getColumnCount();
            final Map<String, Long> map = new TreeMap<String, Long>();
            while (resultSet.next()) {
                final StringBuilder key = new StringBuilder();
                for (int i = 1; i < count; i++) {
                    key.append('[').append(resultSet.getString(i)).append(']');
                }
                map.put(
                    key.toString(), Math.round(resultSet.getDouble(count)));
            }
            return map;
        } finally {
            connection.close();
        }
    }

    /**
     * Returns the value of a measure for each element of a set; members are
     * named as in {@link #sql}, without the names of their hierarchies.
     */
    private static Map<String, Long> mdx(
        TestContext context, String measure, String set)
    {
        final Result result = context.executeQuery(
            "select {" + measure + "} on 0, " + set + " on 1 from ["
            + context.getDefaultCubeName() + "]");
        final Map<String, Long> map = new TreeMap<String, Long>();
        int i = 0;
        for (Position position : result.getAxes()[1].getPositions()) {
            final StringBuilder key = new StringBuilder();
            for (Member member : position) {
                key.append(
                    member.getUniqueName().replaceFirst(
                        "^\\[[^]]*\\]\\.\\[[^]]*\\]\\.", ""));
            }
            final Cell cell = result.getCell(new int[] {0, i++});
            assertFalse(cell.getFormattedValue(), cell.isError());
            map.put(
                key.toString().replace("].[", "]["),
                cell.isNull() ? null : ((Number) cell.getValue()).longValue());
        }
        return map;
    }

    /** A plan counts once, at each level that a month determines. */
    public void testEachFactCountsOnce() throws SQLException {
        final Map<String, Long> months = sql(
            "select `the_year`, `quarter`, `month_of_year`, sum(`unit_sales`) "
            + "from `" + PLAN + "` "
            + "group by `the_year`, `quarter`, `month_of_year`");
        assertEquals(12, months.size());
        assertEquals(Long.valueOf(21350), months.get("[1997][Q2][6]"));
        assertEquals(
            months,
            mdx(
                getTestContext(), "[Measures].[Plan]",
                "NON EMPTY [Time].[Time].[Month].Members"));
        assertEquals(
            sql(
                "select `the_year`, `quarter`, sum(`unit_sales`) from `" + PLAN
                + "` group by `the_year`, `quarter`"),
            mdx(
                getTestContext(), "[Measures].[Plan]",
                "NON EMPTY [Time].[Time].[Quarter].Members"));
        assertEquals(
            Collections.singletonMap("[1997]", 266773L),
            mdx(
                getTestContext(), "[Measures].[Plan]",
                "NON EMPTY [Time].[Time].[Year].Members"));
        assertEquals(
            Collections.singletonMap("", 266773L),
            sql("select sum(`unit_sales`) from `" + PLAN + "`"));
        assertEquals(
            sql(
                "select `the_year`, `quarter`, count(*) from `" + PLAN
                + "` group by `the_year`, `quarter`"),
            mdx(
                getTestContext(), "[Measures].[Plan Rows]",
                "NON EMPTY [Time].[Time].[Quarter].Members"));
    }

    /** No plan belongs to a day. */
    public void testFinerLevel() {
        for (Long plan : mdx(
            getTestContext(), "[Measures].[Plan]", JUNE + ".Children")
            .values())
        {
            assertNull(plan);
        }
        for (String set : new String[] {
            JUNE + ".Children",
            "[Time].[Time].[Day].Members",
            "Crossjoin(" + JUNE + ".Children, [Product].[Product Family].Members)",
            "Descendants([Time].[Time].[1997], [Time].[Time].[Day])"})
        {
            assertEquals(
                set,
                Collections.<String, Long>emptyMap(),
                mdx(
                    getTestContext(), "[Measures].[Plan]", "NON EMPTY " + set));
        }
        // Days that have sales stay.
        final Result result = getTestContext().executeQuery(
            "select {[Measures].[Sales], [Measures].[Plan]} on 0,\n"
            + "  NON EMPTY " + JUNE + ".Children on 1\n"
            + "from [Plans]");
        assertFalse(result.getAxes()[1].getPositions().isEmpty());
        for (int i = 0; i < result.getAxes()[1].getPositions().size(); i++) {
            assertFalse(result.getCell(new int[] {0, i}).isNull());
            assertTrue(result.getCell(new int[] {1, i}).isNull());
        }
    }

    /** A month determines its properties. */
    public void testProperty() {
        final Result result = getTestContext().executeQuery(
            "with member [Measures].[Name] as\n"
            + "  [Time].[Time].CurrentMember.Properties('Month Name')\n"
            + "select {[Measures].[Plan], [Measures].[Name]} on 0,\n"
            + "  NonEmptyCrossJoin([Time].[Time].[Month].Members,\n"
            + "    {[Product].[Products].[Drink]}) on 1\n"
            + "from [Plans]");
        assertEquals(12, result.getAxes()[1].getPositions().size());
        assertEquals(
            "June", result.getCell(new int[] {1, 5}).getFormattedValue());
    }

    /** The key of the link and the attributes above it are in one table of a
     * dimension that has two. */
    public void testDimensionOnTwoTables() throws SQLException {
        assertEquals(
            sql(
                "select `product_family`, `quarter`, sum(`unit_sales`) from `"
                + CATEGORY_PLAN + "` group by `product_family`, `quarter`"),
            withoutYear(
                mdx(
                    getTestContext(), "[Measures].[Category Plan]",
                    "NON EMPTY Crossjoin([Product].[Product Family].Members,\n"
                    + "  [Time].[Time].[Quarter].Members)")));
        assertEquals(
            sql(
                "select `product_family`, `product_department`,"
                + " `product_category`, sum(`unit_sales`) from `"
                + CATEGORY_PLAN + "` group by `product_family`,"
                + " `product_department`, `product_category`"),
            mdx(
                getTestContext(), "[Measures].[Category Plan]",
                "NON EMPTY [Product].[Product Category].Members"));
        assertEquals(
            Collections.<String, Long>emptyMap(),
            mdx(
                getTestContext(), "[Measures].[Category Plan]",
                "NON EMPTY [Product].[Product Name].Members"));
    }

    private static Map<String, Long> withoutYear(Map<String, Long> map) {
        final Map<String, Long> result = new TreeMap<String, Long>();
        for (Map.Entry<String, Long> entry : map.entrySet()) {
            result.put(entry.getKey().replace("[1997]", ""), entry.getValue());
        }
        return result;
    }

    /**
     * The key of the link is in both tables of the dimension, and the facts are
     * those of a query.
     */
    public void testKeyOnTwoTables() throws SQLException {
        final String brandSales =
            "select c.`product_family`, c.`product_department`,"
            + " c.`product_category`, c.`product_subcategory`,"
            + " p.`brand_name`, f.`unit_sales`"
            + " from `sales_fact_1997` f, `product` p, `product_class` c"
            + " where f.`product_id` = p.`product_id`"
            + " and p.`product_class_id` = c.`product_class_id`";
        final String columns =
            "<Column name='product_family'/>\n"
            + "<Column name='product_department'/>\n"
            + "<Column name='product_category'/>\n";
        final TestContext context = super.getTestContext()
            .insertPhysTable(
                "<Query alias='brand_sales'><ExpressionView><SQL dialect='generic'>"
                + brandSales.replace('`', '"')
                + "</SQL></ExpressionView></Query>\n")
            .insertCube(
                CUBE.replace("table='" + CATEGORY_PLAN, "table='brand_sales")
                    .replace("'Product Category'", "'Brand Name'")
                    .replaceAll(
                        "(?s)(name='Category Plan' column.*?)<ForeignKeyLink dimension='Time'.*?</ForeignKeyLink>",
                        "$1<NoLink dimension='Time'/>")
                    .replace(
                        "            <Column name='product_category'/>\n",
                        "            <Column name='product_category'/>\n"
                        + "            <Column name='product_subcategory'/>\n"
                        + "            <Column name='brand_name'/>\n"))
            .withCube("Plans");
        assertEquals(
            sql(
                "select `product_family`, sum(`unit_sales`) from (" + brandSales
                + ") as s group by `product_family`"),
            mdx(
                context, "[Measures].[Category Plan]",
                "NON EMPTY [Product].[Product Family].Members"));
        assertEquals(
            sql(
                "select `product_family`, `product_department`,"
                + " `product_category`, `product_subcategory`, `brand_name`,"
                + " sum(`unit_sales`) from (" + brandSales + ") as s"
                + " group by `product_family`, `product_department`,"
                + " `product_category`, `product_subcategory`, `brand_name`"),
            mdx(
                context, "[Measures].[Category Plan]",
                "NON EMPTY [Product].[Brand Name].Members"));
    }

    /** Sets have the same elements whether SQL or memory computes them. */
    public void testSets() {
        final String months = "[Time].[Time].[Month].Members";
        final String families = "[Product].[Product Family].Members";
        for (String set : new String[] {
            "NON EMPTY Crossjoin(" + months + ", " + families + ")",
            "NonEmptyCrossJoin(" + months + ", " + families + ")",
            "NonEmptyCrossJoin({" + JUNE + "}, " + families + ")",
            "NonEmptyCrossJoin([Time].[Time].[1997].[Q2].Children, "
            + families + ")",
            "NON EMPTY Crossjoin([Time].[Time].[Quarter].Members,\n"
            + "  [Product].[Drink].Children)",
            "TopCount(" + months + ", 3, [Measures].[Plan])",
            "BottomCount(" + months + ", 3, [Measures].[Plan])",
            "TopCount(Crossjoin(" + months + ", " + families
            + "), 5, [Measures].[Category Plan])",
            "Filter(" + months + ", [Measures].[Plan] > 23000)",
            "Filter(Crossjoin(" + months + ", " + families
            + "), [Measures].[Plan] > 16000)",
            "NON EMPTY Descendants([Time].[Time].[1997], [Time].[Time].[Month])"})
        {
            Map<String, Long> expected = null;
            for (boolean isNative : new boolean[] {false, true}) {
                propSaver.set(
                    propSaver.props.EnableNativeCrossJoin, isNative);
                propSaver.set(propSaver.props.EnableNativeFilter, isNative);
                propSaver.set(propSaver.props.EnableNativeNonEmpty, isNative);
                propSaver.set(propSaver.props.EnableNativeTopCount, isNative);
                final Map<String, Long> actual =
                    mdx(getTestContext(), "[Measures].[Plan]", set);
                assertFalse(set, actual.isEmpty());
                if (expected != null) {
                    assertEquals(set, expected, actual);
                }
                expected = actual;
            }
        }
    }

    public void testSlicer() {
        final String query =
            "select {[Measures].[Sales], [Measures].[Plan]} on 0\n"
            + "from [Plans] where ";
        // May: 21,081; June: 21,350
        for (String slicer : new String[] {
            "{[Time].[Time].[1997].[Q2].[5], " + JUNE + "}",
            "{[Time].[Time].[1997].[Q2].[5], " + JUNE + "} * {[Product].[All Products]}"})
        {
            final Result result = getTestContext().executeQuery(query + slicer);
            for (int i = 0; i < 2; i++) {
                assertEquals(
                    slicer, "42431",
                    result.getCell(new int[] {i}).getFormattedValue());
            }
        }
        final Result result = getTestContext().executeQuery(
            query + "Filter(" + JUNE + ".Children, [Measures].[Sales] > 0)");
        assertEquals(
            "21350", result.getCell(new int[] {0}).getFormattedValue());
        assertTrue(result.getCell(new int[] {1}).isNull());
    }

    /** The facts of a cell are those that it counts. */
    public void testDrillThrough() throws SQLException {
        final Result result = getTestContext().executeQuery(
            "select {[Measures].[Plan Rows]} on 0, {[Time].[Time].[1997].[Q2]} on 1\n"
            + "from [Plans]");
        final Cell cell = result.getCell(new int[] {0, 0});
        assertTrue(cell.canDrillThrough());
        assertEquals(
            ((Number) cell.getValue()).intValue(), cell.getDrillThroughCount());
    }

    /**
     * Measure groups of the same fact table may be linked to different
     * attributes.
     */
    public void testLinksToTwoAttributes() throws SQLException {
        final TestContext context = super.getTestContext().insertCube(
            CUBE.replace(
                "name='Category Plan' table='" + CATEGORY_PLAN + "'",
                "name='Category Plan' table='" + PLAN + "'")
                .replaceAll(
                    "(?s)<ForeignKeyLink dimension='Product' attribute.*?</ForeignKeyLink>",
                    "<NoLink dimension='Product'/>")
                .replaceAll(
                    "(?s)(name='Category Plan' column.*?)'Month'(.*?)'month_of_year'",
                    "$1'Quarter'$2'quarter'"))
            .withCube("Plans");
        final Map<String, Long> expected = sql(
            "select `the_year`, `quarter`, sum(`unit_sales`) from `" + PLAN
            + "` group by `the_year`, `quarter`");
        for (String measure : new String[] {"Plan", "Category Plan"}) {
            assertEquals(
                measure,
                expected,
                mdx(
                    context, "[Measures].[" + measure + "]",
                    "NON EMPTY [Time].[Time].[Quarter].Members"));
        }
        assertEquals(
            Collections.<String, Long>emptyMap(),
            mdx(
                context, "[Measures].[Category Plan]",
                "NON EMPTY [Time].[Time].[Month].Members"));
    }

    /** A foreign key that references the key of the dimension meets one row,
     * even if the facts are known by month. */
    public void testForeignKeyToOneRow() throws SQLException {
        final Map<String, Long> expected = sql(
            "select t.`the_year`, t.`quarter`, sum(f.`unit_sales`) "
            + "from `sales_fact_1997` f, `time_by_day` t "
            + "where f.`time_id` = t.`time_id` "
            + "group by t.`the_year`, t.`quarter`");
        final List<String> sqls = new ArrayList<String>();
        final TestContext context = super.getTestContext().insertCube(
            CUBE.replace(
                "dimension='Time' foreignKeyColumn='time_id'",
                "dimension='Time' foreignKeyColumn='time_id' granularityAttribute='Month'"))
            .withCube("Plans");
        context.getConnection();
        RolapUtil.setHook(
            new RolapUtil.ExecuteQueryHook() {
                public void onExecuteQuery(String sql) {
                    sqls.add(sql);
                }
            });
        try {
            assertEquals(
                expected,
                mdx(
                    context, "[Measures].[Sales]",
                    "NON EMPTY [Time].[Time].[Quarter].Members"));
        } finally {
            RolapUtil.setHook(null);
        }
        for (String sql : sqls) {
            assertFalse(sql, sql.contains("not null"));
        }
    }

    /** Facts give the same totals if they are read from an aggregate table. */
    public void testAggregateTable() throws SQLException {
        final TestContext context = super.getTestContext().insertCube(
            CUBE.replace(
                "    <MeasureGroup name='Plan'",
                "    <MeasureGroup table='" + PLAN + "' type='aggregate'>\n"
                + "      <Measures>\n"
                + "        <MeasureRef name='Sales' aggColumn='unit_sales'/>\n"
                + "      </Measures>\n"
                + "      <DimensionLinks>\n"
                + TIME_LINK
                + "        <ForeignKeyLink dimension='Product' foreignKeyColumn='product_id'/>\n"
                + "      </DimensionLinks>\n"
                + "    </MeasureGroup>\n"
                + "    <MeasureGroup name='Plan'"))
            .withCube("Plans");
        final Map<String, Long> expected = sql(
            "select `the_year`, `quarter`, sum(`unit_sales`) from `" + PLAN
            + "` group by `the_year`, `quarter`");
        for (boolean aggregates : new boolean[] {false, true}) {
            propSaver.set(propSaver.props.UseAggregates, aggregates);
            propSaver.set(propSaver.props.ReadAggregates, aggregates);
            context.flushSchemaCache();
            final List<String> sqls =
                Collections.synchronizedList(new ArrayList<String>());
            RolapUtil.setHook(
                new RolapUtil.ExecuteQueryHook() {
                    public void onExecuteQuery(String sql) {
                        if (sql.contains(PLAN) && sql.contains("sum(")) {
                            sqls.add(sql);
                        }
                    }
                });
            try {
                assertEquals(
                    expected,
                    mdx(
                        context, "[Measures].[Sales]",
                        "NON EMPTY [Time].[Time].[Quarter].Members"));
            } finally {
                RolapUtil.setHook(null);
            }
            assertEquals(aggregates, !sqls.isEmpty());
        }
    }

    /** A role that sees one quarter sees the plans of its months. */
    public void testPartialAccess() throws SQLException {
        final TestContext context = getTestContext().insertRole(SPRING).withRole("Spring");
        final long spring = sql(
            "select `quarter`, sum(`unit_sales`) from `" + PLAN
            + "` group by `quarter`").get("[Q2]");
        for (String set : new String[] {
            "{[Time].[Time].[All Times]}", "[Time].[Time].[Year].Members",
            "[Time].[Time].[Quarter].Members"})
        {
            assertEquals(
                set,
                Collections.singletonList(spring),
                new ArrayList<Long>(
                    mdx(context, "[Measures].[Plan]", "NON EMPTY " + set)
                        .values()));
        }
        assertEquals(
            3,
            mdx(
                context, "[Measures].[Plan]",
                "NON EMPTY [Time].[Time].[Month].Members").size());
    }

    // ~ Dimensions whose data or columns are special --------------------------

    /**
     * Returns a cube that has plans, linked to an attribute of the month's key.
     *
     * @param attributes Attributes of the time dimension
     * @param levels Levels of its hierarchy
     */
    private TestContext withCalendar(String attributes, String... levels) {
        final StringBuilder hierarchy = new StringBuilder();
        for (String level : levels) {
            hierarchy.append("<Level attribute='").append(level).append("'/>");
        }
        return super.getTestContext().insertCube(
            "<Cube name='Plans'>\n"
            + "  <Dimensions>\n"
            + "    <Dimension name='Calendar' table='time_by_day' key='Day'>\n"
            + "      <Attributes>\n"
            + attributes
            + "        <Attribute name='Day' keyColumn='time_id' hasHierarchy='false'/>\n"
            + "      </Attributes>\n"
            + "      <Hierarchies>\n"
            + "        <Hierarchy name='Months'>" + hierarchy + "</Hierarchy>\n"
            + "      </Hierarchies>\n"
            + "    </Dimension>\n"
            + "  </Dimensions>\n"
            + "  <MeasureGroups>\n"
            + "    <MeasureGroup name='Plan' table='" + PLAN + "'>\n"
            + "      <Measures>\n"
            + "        <Measure name='Plan' column='unit_sales' aggregator='sum' formatString='#'/>\n"
            + "      </Measures>\n"
            + "      <DimensionLinks>\n"
            + "        <ForeignKeyLink dimension='Calendar' attribute='Month' foreignKeyColumn='month_of_year'/>\n"
            + "      </DimensionLinks>\n"
            + "    </MeasureGroup>\n"
            + "  </MeasureGroups>\n"
            + "</Cube>\n").withCube("Plans");
    }

    private static final String MONTH =
        "<Attribute name='Month' keyColumn='month_of_year' hasHierarchy='false'/>\n";

    public void testKeyOfOneColumn() throws SQLException {
        assertEquals(
            sql(
                "select `quarter`, `month_of_year`, sum(`unit_sales`) from `"
                + PLAN + "` group by `quarter`, `month_of_year`"),
            mdx(
                withCalendar(
                    MONTH
                    + "<Attribute name='Quarter' keyColumn='quarter' hasHierarchy='false'/>\n",
                    "Quarter", "Month", "Day"),
                "[Measures].[Plan]",
                "NON EMPTY [Calendar].[Months].[Month].Members"));
    }

    /** The key of the link is computed, and so is an attribute above it, from a
     * column that has several values in a month. */
    public void testComputedColumns() throws SQLException {
        final String month =
            "<CalculatedColumnDef name='month_id' type='Integer' internalType='int'><ExpressionView><SQL dialect='generic'>\n"
            + "  <Column name='the_year'/> * 100 + <Column name='month_of_year'/>\n"
            + "</SQL></ExpressionView></CalculatedColumnDef>\n";
        final TestContext context = withCalendar(
            "<Attribute name='Month' keyColumn='month_id' hasHierarchy='false'/>\n"
            + "<Attribute name='Year' keyColumn='year_id' hasHierarchy='false'/>\n",
            "Year", "Month", "Day")
            .replace(
                "foreignKeyColumn='month_of_year'",
                "foreignKeyColumn='month_id'")
            .replace(
                "<Table name='" + PLAN + "'/>",
                "<Table name='" + PLAN + "'><ColumnDefs>" + month
                + "</ColumnDefs></Table>")
            .insertCalculatedColumnDef(
                "time_by_day",
                month
                + "<CalculatedColumnDef name='year_id' type='Integer' internalType='int'><ExpressionView><SQL dialect='generic'>\n"
                + "  case when <Column name='time_id'/> &lt; 732 then 1997 else 1998 end\n"
                + "</SQL></ExpressionView></CalculatedColumnDef>\n");
        assertEquals(
            Long.valueOf(732),
            sql("select min(`time_id`) from `time_by_day` where `the_year` = 1998")
                .get(""));
        assertEquals(
            Collections.singletonMap("[1997]", 266773L),
            mdx(
                context, "[Measures].[Plan]",
                "NON EMPTY [Calendar].[Months].[Year].Members"));
        assertEquals(
            sql(
                "select `the_year`, `the_year` * 100 + `month_of_year`,"
                + " sum(`unit_sales`) from `" + PLAN
                + "` group by `the_year`, `month_of_year`"),
            mdx(
                context, "[Measures].[Plan]",
                "NON EMPTY [Calendar].[Months].[Month].Members"));
    }

    /** January is in 1997 and in 1998, so the month does not tell the year. */
    public void testMonthInTwoYears() {
        withCalendar(
            MONTH
            + "<Attribute name='Year' keyColumn='the_year' hasHierarchy='false'/>\n",
            "Year", "Month", "Day")
            .assertSchemaError(
                "Measure group 'Plan' cannot be linked to attribute 'Month' of "
                + "dimension 'Calendar', because the member of 'Month' with "
                + "key \\[[0-9]+\\] belongs to several members of 'Year' "
                + "\\(in ForeignKeyLink\\) \\(at ${pos}\\)",
                "<ForeignKeyLink dimension='Calendar' attribute='Month' foreignKeyColumn='month_of_year'/>");
    }
}

// End AttributeLinkTest.java
