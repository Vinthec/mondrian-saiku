/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// All Rights Reserved.
*/
package mondrian.test;

import mondrian.olap.*;
import mondrian.olap.type.*;
import mondrian.rolap.RolapUtil;
import mondrian.spi.Dialect;
import mondrian.spi.UserDefinedFunction;
import mondrian.spi.impl.JdbcDialectImpl;
import mondrian.tui.XmlUtil;
import mondrian.xmla.Enumeration;
import mondrian.xmla.*;
import mondrian.xmla.impl.DefaultXmlaRequest;
import mondrian.xmla.impl.DefaultXmlaResponse;

import org.olap4j.CellSet;
import org.olap4j.CellSetAxis;
import org.olap4j.OlapConnection;
import org.olap4j.OlapWrapper;

import java.io.ByteArrayOutputStream;
import java.sql.SQLException;
import java.util.*;

/**
 * Test case for undefined cells, that is, cells that use a stored measure where
 * it has no meaning, or an operation that has no mathematical result. See
 * {@link mondrian.olap.MondrianProperties#DistinguishUndefinedCells}.
 *
 * <p>In the cube of this test, [Unit Sales] is known by day and by customer,
 * whereas [Target] is known by month, and not by customer. [Balance] and [Large
 * Units] are like [Unit Sales], but the former may be negative, and the latter
 * is empty on most days.
 */
public class UndefinedCellTest extends FoodMartTestCase {

    private static final String SALES = "[Measures].[Unit Sales]";
    private static final String TARGET = "[Measures].[Target]";
    private static final String BALANCE = "[Measures].[Balance]";
    private static final String LARGE = "[Measures].[Large Units]";

    /** The month that contains {@link #DAY}. */
    private static final String MONTH = "[Time].[Calendar].[1997].[Q2].[6]";
    private static final String DAY = MONTH + ".[4]";
    /** Day with 379 units sold, including 26 of baking goods. */
    private static final String BAKING_DAY = MONTH + ".[1]";
    /** Day with 50 units sold, but no baking goods. */
    private static final String OTHER_DAY = MONTH + ".[24]";
    /** Day without sales. */
    private static final String CLOSED_DAY = MONTH + ".[8]";
    private static final String JUNE = "{" + MONTH + ".Children}";
    /**
     * Days of June, those with a positive [Balance] first, in the order of a
     * SQL query on the fact table: "order by sum(unit_sales - 3) desc,
     * day_of_month".
     */
    private static final List<String> POSITIVE_BALANCE = Arrays.asList(
        "11", "15", "18", "16", "22", "7", "23", "14", "4", "5", "1", "3", "19",
        "20", "17", "2", "27", "12", "28");
    private static final List<String> EMPTY_BALANCE =
        Arrays.asList("8", "9", "13", "25", "26");
    private static final List<String> NEGATIVE_BALANCE =
        Arrays.asList("21", "10", "6", "29", "30", "24");
    /**
     * The same days, lowest [Balance] first: "order by sum(unit_sales - 3),
     * day_of_month", if NULL counts as zero.
     */
    private static final List<String> ASCENDING_BALANCE = Arrays.asList(
        "24", "30", "6", "29", "10", "21", "8", "9", "13", "25", "26", "28",
        "12", "27", "2", "17", "20", "19", "1", "3", "5", "4", "14", "23", "7",
        "22", "16", "18", "15", "11");
    private static final String THREE_DAYS =
        "{" + BAKING_DAY + ", " + CLOSED_DAY + ", " + OTHER_DAY + "}";
    private static final String RATE = "[Measures].[Baking Rate]";

    private static final String WEEK = "[Time].[Weekly].[1997].[24]";
    private static final String WOMEN = "[Customer].[Gender].[F]";

    /** Month without facts. */
    private static final String EMPTY_MONTH =
        "[Time].[Calendar].[1998].[Q4].[12]";

    private static String cube(
        String targetGroup, String targetTimeLink, String aggregate)
    {
        return "<Cube name='Sales and Targets' defaultMeasure='Unit Sales'>\n"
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
            + "          <Property attribute='Season'/>\n"
            + "        </Attribute>\n"
            + "        <Attribute name='Week' levelType='TimeWeeks' hasHierarchy='false'>\n"
            + "          <Key><Column name='the_year'/><Column name='week_of_year'/></Key>\n"
            + "          <Name><Column name='week_of_year'/></Name>\n"
            + "        </Attribute>\n"
            + "        <Attribute name='Day' levelType='TimeDays' hasHierarchy='false'>\n"
            + "          <Key><Column name='time_id'/></Key>\n"
            + "          <Name><Column name='day_of_month'/></Name>\n"
            + "          <OrderBy><Column name='time_id'/></OrderBy>\n"
            + "        </Attribute>\n"
            // same key as Month
            + "        <Attribute name='Month Name'>\n"
            + "          <Key><Column name='the_year'/><Column name='month_of_year'/></Key>\n"
            + "          <Name><Column name='the_month'/></Name>\n"
            + "        </Attribute>\n"
            // property of Month
            + "        <Attribute name='Season' keyColumn='quarter'/>\n"
            // not related to Month
            + "        <Attribute name='Day Name' keyColumn='the_day'/>\n"
            + "      </Attributes>\n"
            + "      <Hierarchies>\n"
            + "        <Hierarchy name='Calendar' allMemberName='All Times'>\n"
            + "          <Level attribute='Year'/>\n"
            + "          <Level attribute='Quarter'/>\n"
            + "          <Level attribute='Month'/>\n"
            + "          <Level attribute='Day'/>\n"
            + "        </Hierarchy>\n"
            + "        <Hierarchy name='Weekly' allMemberName='All Weeklys'>\n"
            + "          <Level attribute='Year'/>\n"
            + "          <Level attribute='Week'/>\n"
            + "          <Level attribute='Day'/>\n"
            + "        </Hierarchy>\n"
            + "      </Hierarchies>\n"
            + "    </Dimension>\n"
            + "    <Dimension source='Product'/>\n"
            + "    <Dimension name='Customer' table='customer' key='Id'>\n"
            + "      <Attributes>\n"
            + "        <Attribute name='Id' keyColumn='customer_id' hasHierarchy='false'/>\n"
            + "        <Attribute name='Gender' keyColumn='gender'/>\n"
            + "      </Attributes>\n"
            + "    </Dimension>\n"
            + "  </Dimensions>\n"
            + "  <MeasureGroups>\n"
            + "    <MeasureGroup name='Sales' table='sales_fact_1997'>\n"
            + "      <Measures>\n"
            + "        <Measure name='Unit Sales' column='unit_sales' aggregator='sum' formatString='#'/>\n"
            + "        <Measure name='Average Units' column='unit_sales' aggregator='avg'/>\n"
            + "        <Measure name='Least Units' column='unit_sales' aggregator='min'/>\n"
            + "        <Measure name='Most Units' column='unit_sales' aggregator='max'/>\n"
            + "        <Measure name='Sale Count' column='unit_sales' aggregator='count'/>\n"
            + "        <Measure name='Buyers' column='customer_id' aggregator='distinct-count'/>\n"
            + "        <Measure name='Balance' column='balance' aggregator='sum'/>\n"
            + "        <Measure name='Large Units' column='large_units' aggregator='sum'/>\n"
            + "      </Measures>\n"
            + "      <DimensionLinks>\n"
            + "        <ForeignKeyLink dimension='Time' foreignKeyColumn='time_id'/>\n"
            + "        <ForeignKeyLink dimension='Product' foreignKeyColumn='product_id'/>\n"
            + "        <ForeignKeyLink dimension='Customer' foreignKeyColumn='customer_id'/>\n"
            + "      </DimensionLinks>\n"
            + "    </MeasureGroup>\n"
            + aggregate
            + "    <MeasureGroup name='Targets' table='inventory_fact_1997' " + targetGroup + ">\n"
            + "      <Measures>\n"
            + "        <Measure name='Target' column='units_ordered' aggregator='sum' formatString='#;-#;0;\\n\\o\\n\\e'/>\n"
            + "        <Measure name='Target Products' column='product_id' aggregator='distinct-count' formatString='#'/>\n"
            + "      </Measures>\n"
            + "      <DimensionLinks>\n"
            + "        <ForeignKeyLink dimension='Time' foreignKeyColumn='time_id' " + targetTimeLink + "/>\n"
            + "        <ForeignKeyLink dimension='Product' foreignKeyColumn='product_id'/>\n"
            + "        <NoLink dimension='Customer'/>\n"
            + "      </DimensionLinks>\n"
            + "    </MeasureGroup>\n"
            + "  </MeasureGroups>\n"
            + "  <CalculatedMembers>\n"
            + "    <CalculatedMember name='Gap' dimension='Measures' formula='[Measures].[Unit Sales] - [Measures].[Target]'/>\n"
            + "    <CalculatedMember name='Baking' dimension='Measures' formula='([Measures].[Unit Sales], [Product].[Products].[Food].[Baking Goods])'/>\n"
            + "    <CalculatedMember name='Baking Rate' dimension='Measures' formula='[Measures].[Baking] / [Measures].[Unit Sales]'/>\n"
            + "    <CalculatedMember name='Monthly Share' dimension='Measures' formula='[Measures].[Unit Sales] / ([Measures].[Unit Sales], [Time].[Calendar].[1997].[Q2].[6])'/>\n"
            + "    <CalculatedMember name='Progress' dimension='Measures' formula='[Measures].[Unit Sales] / 1000'/>\n"
            + "  </CalculatedMembers>\n"
            + "</Cube>\n";
    }

    /** Sales by month. */
    private static final String AGGREGATE =
        "    <MeasureGroup table='agg_c_14_sales_fact_1997' type='aggregate'>\n"
        + "      <Measures>\n"
        + "        <MeasureRef name='Fact Count' aggColumn='fact_count'/>\n"
        + "        <MeasureRef name='Unit Sales' aggColumn='unit_sales'/>\n"
        + "      </Measures>\n"
        + "      <DimensionLinks>\n"
        + "        <ForeignKeyLink dimension='Product' foreignKeyColumn='product_id'/>\n"
        + "        <ForeignKeyLink dimension='Customer' foreignKeyColumn='customer_id'/>\n"
        + "        <CopyLink dimension='Time' attribute='Month'>\n"
        + "          <Column aggColumn='the_year' table='time_by_day' name='the_year'/>\n"
        + "          <Column aggColumn='quarter' table='time_by_day' name='quarter'/>\n"
        + "          <Column aggColumn='month_of_year' table='time_by_day' name='month_of_year'/>\n"
        + "        </CopyLink>\n"
        + "      </DimensionLinks>\n"
        + "    </MeasureGroup>\n";

    private static final String COLUMNS =
        "<CalculatedColumnDef name='balance' type='Integer'>\n"
        + "  <ExpressionView><SQL dialect='generic'>\n"
        + "    <Column table='sales_fact_1997' name='unit_sales'/> - 3\n"
        + "  </SQL></ExpressionView>\n"
        + "</CalculatedColumnDef>\n"
        + "<CalculatedColumnDef name='large_units' type='Integer'>\n"
        + "  <ExpressionView><SQL dialect='generic'>\n"
        + "    case when <Column table='sales_fact_1997' name='unit_sales'/> &gt;= 6\n"
        + "    then <Column table='sales_fact_1997' name='unit_sales'/> end\n"
        + "  </SQL></ExpressionView>\n"
        + "</CalculatedColumnDef>\n";

    private static final String MONTHLY = "granularityAttribute='Month'";

    /** Dialect to use instead of that of the database, or null. */
    private Class<? extends Dialect> dialect;

    protected void setUp() throws Exception {
        super.setUp();
        propSaver.set(propSaver.props.DistinguishUndefinedCells, true);
    }

    public TestContext getTestContext() {
        final TestContext testContext = getTestContext("", MONTHLY);
        if (dialect == null) {
            return testContext;
        }
        final Util.PropertyList properties =
            testContext.getConnectionProperties().clone();
        properties.put("Dialect", dialect.getName());
        return testContext.withProperties(properties);
    }

    private TestContext getTestContext(String targetGroup, String timeLink) {
        return getTestContext(targetGroup, timeLink, "");
    }

    private TestContext getTestContext(
        String targetGroup, String timeLink, String aggregate)
    {
        return super.getTestContext()
            .insertCalculatedColumnDef("sales_fact_1997", COLUMNS)
            .insertCube(cube(targetGroup, timeLink, aggregate))
            .withCube("Sales and Targets");
    }

    /** As {@link #getTestContext()}, with the function {@link FailUdf}. */
    private TestContext getFailTestContext() {
        return getTestContext().replace(
            "</Schema>",
            "<UserDefinedFunction name='Fail' className='"
            + FailUdf.class.getName() + "'/></Schema>");
    }

    private static String at(String measure, String... members) {
        final StringBuilder buf = new StringBuilder("(").append(measure);
        for (String member : members) {
            buf.append(", ").append(member);
        }
        return buf.append(")").toString();
    }

    /** Asserts that an expression has a value, but that it is not known. */
    private void assertUnknown(String expression) {
        assertUndefined(expression, Undefined.UNKNOWN);
    }

    /** Asserts that an expression has no value. */
    private void assertNoValue(String expression) {
        assertUndefined(expression, Undefined.NO_VALUE);
    }

    private void assertUndefined(String expression, Undefined reason) {
        final Cell cell = getTestContext().executeExprRaw(expression);
        assertEquals(expression, reason, cell.getUndefined());
        assertTrue(expression, cell.isUndefined());
        // looks empty to those who do not know the difference
        assertTrue(expression, cell.isNull());
        assertNull(expression, cell.getValue());
        assertEquals(expression, "", cell.getFormattedValue());
        assertFalse(expression, cell.isError());
    }

    private void assertEmpty(String expression) {
        final Cell cell = getTestContext().executeExprRaw(expression);
        assertTrue(expression + ": " + cell.getValue(), cell.isNull());
        assertFalse(expression, cell.isUndefined());
    }

    private void assertValue(String expression, String expected) {
        final Cell cell = getTestContext().executeExprRaw(expression);
        assertFalse(expression, cell.isUndefined());
        assertFalse(expression, cell.isNull());
        final Object value = cell.getValue();
        assertEquals(
            expression,
            expected,
            value instanceof Number
                ? String.valueOf(((Number) value).intValue())
                : String.valueOf(value));
    }

    private void assertSame(String expression, String expected) {
        assertValue(
            "Iif(" + expression + " = " + expected + ", \"same\", \"differs\")",
            "same");
    }

    /** Asserts that a set contains given members, identified by name. */
    private void assertSet(String set, String... names) {
        assertEquals(set, Arrays.asList(names), names(set));
    }

    private static String day(int day) {
        return MONTH + ".[" + day + "]";
    }

    @SafeVarargs
    private static List<String> join(List<String>... lists) {
        final List<String> joined = new ArrayList<String>();
        for (List<String> list : lists) {
            joined.addAll(list);
        }
        return joined;
    }

    private void setNative(boolean enable) {
        propSaver.set(propSaver.props.EnableNativeFilter, enable);
        propSaver.set(propSaver.props.EnableNativeTopCount, enable);
        propSaver.set(propSaver.props.EnableNativeCrossJoin, enable);
        propSaver.set(propSaver.props.EnableNativeNonEmpty, enable);
        // A schema reads these properties when it is loaded.
        getTestContext().flushSchemaCache();
    }

    /**
     * Checks a set evaluated in memory, then in SQL if possible.
     *
     * @param set Set expression
     * @param inSql Whether SQL is expected to filter
     * @param expected Names of the members
     */
    private void assertNative(
        String set, boolean inSql, List<String> expected)
    {
        setNative(false);
        assertEquals(set, expected, names(set));
        setNative(true);
        // Schemas are loaded now: the queries that check their links have a
        // HAVING clause too.
        final TestContext context =
            getTestContext().withConnection(getTestContext().getConnection());
        final List<String> having =
            Collections.synchronizedList(new ArrayList<String>());
        RolapUtil.setHook(
            new RolapUtil.ExecuteQueryHook() {
                public void onExecuteQuery(String sql) {
                    if (sql.toLowerCase().contains("having")) {
                        having.add(sql);
                    }
                }
            });
        try {
            assertEquals(set, expected, names(context.executeAxis(set)));
        } finally {
            RolapUtil.setHook(null);
        }
        assertEquals(set + having, inSql, !having.isEmpty());
    }

    private List<String> names(String set) {
        return names(getTestContext().executeAxis(set));
    }

    private static List<String> names(Axis axis) {
        final List<String> names = new ArrayList<String>();
        for (Position position : axis.getPositions()) {
            final StringBuilder buf = new StringBuilder();
            for (Member member : position) {
                buf.append(buf.length() == 0 ? "" : ",");
                buf.append(member.getName());
            }
            names.add(buf.toString());
        }
        return names;
    }

    // ~ Where a stored measure is undefined ----------------------------------

    public void testStoredMeasure() {
        assertSame(at(TARGET, MONTH), at(TARGET, MONTH));
        for (String defined : new String[] {
            "[Time].[Calendar].[1997].[Q2]",
            "[Time].[Calendar].[1997]",
            "[Time].[Calendar].[All Times]",
            "[Time].[Weekly].[All Weeklys]",
            // above Month in another hierarchy
            "[Time].[Weekly].[1997]",
            // same key as Month
            "[Time].[Month Name].[June]",
            // property of Month
            "[Time].[Season].[Q2]",
            "[Customer].[Gender].[All Gender]"})
        {
            final Cell cell =
                getTestContext().executeExprRaw(at(TARGET, defined));
            assertFalse(defined, cell.isUndefined());
            assertFalse(defined, cell.isNull());
        }
        assertUnknown(at(TARGET, DAY));
        assertUnknown(at(TARGET, WEEK));
        assertUnknown(at(TARGET, WEEK + ".FirstChild"));
        assertUnknown(at(TARGET, "[Time].[Day Name].[Monday]"));
        assertUnknown(at(TARGET, WOMEN));
        assertUnknown(at(TARGET, MONTH, WOMEN));
        assertSame(at(SALES, DAY), at(SALES, DAY, "[Time].[Weekly]"));
    }

    public void testEmptyIsNotUndefined() {
        assertEmpty(at(TARGET, EMPTY_MONTH));
        assertEmpty(at(SALES, EMPTY_MONTH));
        assertEmpty(at(SALES, EMPTY_MONTH + ".[1]"));
        // An empty cell counts as zero, as always
        assertSame(
            at(TARGET, MONTH) + " + " + at(SALES, EMPTY_MONTH),
            at(TARGET, MONTH));
        // and is not displayed like an undefined one.
        final Result result = getTestContext().executeQuery(
            "select {" + EMPTY_MONTH + ", " + DAY + "} on 0,\n"
            + " {" + TARGET + "} on 1 from [Sales and Targets]");
        assertEquals(
            "none", result.getCell(new int[] {0, 0}).getFormattedValue());
        assertEquals("", result.getCell(new int[] {1, 0}).getFormattedValue());
    }

    /** If the property is not set, nothing changes. */
    public void testPropertyNotSet() {
        propSaver.set(propSaver.props.DistinguishUndefinedCells, false);
        final Cell cell = getTestContext().executeExprRaw(at(TARGET, DAY));
        assertFalse(cell.isUndefined());
        assertFalse(cell.isNull());
        assertEmpty(at(TARGET, WOMEN));
        assertSame(
            at(SALES, DAY, WOMEN) + " - " + at(TARGET, DAY, WOMEN),
            at(SALES, DAY, WOMEN));
        assertSet(
            "BottomCount({[Customer].[Gender].Members}, 1, " + TARGET + ")",
            "F");

        final String empty = at(SALES, CLOSED_DAY);
        assertEmpty(empty + " / 1000");
        assertEmpty(empty + " / 0");
        assertEmpty("Avg({" + CLOSED_DAY + "}, " + SALES + ")");
        assertEmpty(at("[Measures].[Average Units]", CLOSED_DAY));
        final Object infinity =
            getTestContext().executeExprRaw("1 / " + empty).getValue();
        assertEquals(Double.POSITIVE_INFINITY, infinity);

        // A comparison with an empty cell is false, whatever the operator.
        for (String operator
            : new String[] {"=", "<>", "<", "<=", ">", ">="})
        {
            for (String other : new String[] {"0", "5", empty}) {
                assertValue(
                    "Iif(" + empty + " " + operator + " " + other + ", 1, 2)",
                    "2");
            }
        }

        // An empty cell comes below all values.
        final String days =
            "{" + day(24) + ", " + day(8) + ", " + day(1) + "}";
        assertSet("Order(" + days + ", " + BALANCE + ", BASC)", "8", "24", "1");
        assertSet("Order(" + days + ", " + BALANCE + ", BDESC)", "1", "24", "8");
        assertSet("BottomCount(" + days + ", 1, " + BALANCE + ")", "8");
        assertValue("Rank(" + day(8) + ", " + days + ", " + BALANCE + ")", "3");
        assertEquals(
            join(POSITIVE_BALANCE, NEGATIVE_BALANCE),
            names("TopCount(" + JUNE + ", 30, " + BALANCE + ")"));
        assertEmpty("Mod(4, " + empty + ")");
        assertEmpty("Log(" + empty + ")");
    }

    // ~ Operations that have no result ---------------------------------------

    public void testDivision() {
        final String zero = "(" + at(SALES, DAY) + " - " + at(SALES, DAY) + ")";
        final String empty = at(SALES, CLOSED_DAY);
        for (boolean nullDenominatorProducesNull
            : new boolean[] {false, true})
        {
            propSaver.set(
                propSaver.props.NullDenominatorProducesNull,
                nullDenominatorProducesNull);
            for (String numerator : new String[] {"5", "-5", zero, empty}) {
                for (String denominator : new String[] {"0", zero, empty}) {
                    assertNoValue(numerator + " / " + denominator);
                }
            }
            assertNoValue("1 + 5 / " + zero);
            assertNoValue("Iif(5 / " + zero + " > 0, 1, 2)");
            assertNoValue("Iif(NOT 5 / " + zero + " > 0, 1, 2)");
            assertValue("CoalesceEmpty(5 / " + zero + ", 7)", "7");
            assertValue("Iif(" + zero + " = 0, 7, 5 / " + zero + ")", "7");

            // An empty numerator counts as zero.
            assertValue(empty + " / 1000", "0");
            assertValue(empty + " / " + at(SALES, DAY), "0");
            assertValue("Iif(IsEmpty(" + empty + " / 1000), 1, 2)", "2");
            assertValue(zero + " / 1000", "0");
            assertUnknown(at(TARGET, DAY) + " / 1000");
            // There is no result, whatever the target is;
            assertNoValue(at(TARGET, DAY) + " / 0");
            assertNoValue(at(TARGET, DAY) + " + 5 / 0");
            assertNoValue("5 / 0 + " + at(TARGET, DAY));
            // but it might be zero.
            assertUnknown("5 / " + at(TARGET, DAY));
        }
    }

    public void testRateAndAverage() {
        assertSame(at(RATE, BAKING_DAY), "26 / 379");
        assertValue(at(RATE, OTHER_DAY), "0");
        assertNoValue(at(RATE, CLOSED_DAY));
        // The day without baking goods weighs in the average.
        assertSame(
            "Avg({" + BAKING_DAY + ", " + OTHER_DAY + "}, " + RATE + ")",
            "26 / 379 / 2");
        // The one without sales has no rate, so it is not there to weigh.
        assertSame("Avg(" + THREE_DAYS + ", " + RATE + ")", "26 / 379 / 2");
        assertSame(
            "Avg(Filter(" + THREE_DAYS + ", NOT IsEmpty(" + RATE + ")), "
            + RATE + ")",
            "26 / 379 / 2");
    }

    /**
     * The rate of several members is the ratio of their totals. It is defined,
     * even though the rate of one of them is not.
     */
    public void testRateOfSeveralMembers() {
        assertSame(
            at(RATE, MONTH),
            at("[Measures].[Baking]", MONTH) + " / " + at(SALES, MONTH));
        final String select = "select {" + RATE + "} on 0";
        final String member = "with member [Time].[Calendar].[T] as ";
        final String memberRow = select + ", {[Time].[Calendar].[T]} on 1";
        final String visualTotals =
            select + ", VisualTotals({" + MONTH + ", " + BAKING_DAY + ", "
            + CLOSED_DAY + ", " + OTHER_DAY + "}) on 1";
        for (SolveOrderMode mode : SolveOrderMode.values()) {
            propSaver.set(propSaver.props.SolveOrderMode, mode.name());
            assertRate(select, THREE_DAYS);
            assertRate(
                select + ", {[Customer].[Gender].[All Gender]} on 1",
                THREE_DAYS);
            assertRate(
                member + "Aggregate(" + THREE_DAYS + ") " + memberRow, null);
            assertRate(
                "with set [S] as " + THREE_DAYS
                + " member [Time].[Calendar].[T] as Aggregate([S]) "
                + memberRow,
                null);
            assertRate(
                member + "Aggregate(" + THREE_DAYS + ") " + select,
                "[Time].[Calendar].[T]");
            assertRate(visualTotals, null);
            assertRate(
                member + "Aggregate(" + THREE_DAYS + "), solve_order = 10 "
                + memberRow,
                null);
        }
        // The targets are not known by day.
        final String progress = SALES + " / " + TARGET;
        assertUnknown("Aggregate(" + THREE_DAYS + ", " + progress + ")");
        assertUnknown(
            "Aggregate({" + MONTH + ", " + DAY + "}, " + progress + ")");
    }

    /** Asserts that the first cell is the rate of {@link #THREE_DAYS}. */
    private void assertRate(String select, String slicer) {
        final Result result = getTestContext().executeQuery(
            select + " from [Sales and Targets]"
            + (slicer == null ? "" : " where " + slicer));
        final Cell cell = result.getCell(new int[result.getAxes().length]);
        assertFalse(select, cell.isUndefined());
        assertEquals(
            select,
            26d / 429d, ((Number) cell.getValue()).doubleValue(), 1e-12);
    }

    public void testAggregateOfNothing() {
        final String none = "Filter({" + DAY + "}, 1 = 0)";
        for (String function : new String[] {
            "Avg", "Min", "Max", "Median", "Stdev", "StdevP", "Var", "VarP",
            "LinRegSlope", "LinRegR2"})
        {
            assertNoValue(function + "(" + none + ", " + SALES + ")");
        }
        assertNoValue("Percentile(" + none + ", " + SALES + ", 25)");
        assertNoValue(
            "Correlation(" + none + ", " + SALES + ", " + SALES + ")");
        assertNoValue("Covariance(" + none + ", " + SALES + ", " + SALES + ")");
        final String closed = "{" + CLOSED_DAY + "}";
        for (String set : new String[] {none, closed}) {
            for (String measure : new String[] {"Average", "Least", "Most"}) {
                assertNoValue(
                    "Aggregate(" + set + ", [Measures].[" + measure
                    + " Units])");
            }
            assertEmpty("Sum(" + set + ", " + SALES + ")");
            assertEmpty("Aggregate(" + set + ", " + SALES + ")");
        }
        assertValue("Count(" + none + ")", "0");
        // too few values
        for (String one : new String[] {"{" + DAY + "}", closed}) {
            assertNoValue("Stdev(" + one + ", " + SALES + ")");
            assertNoValue("Var(" + one + ", " + SALES + ")");
            assertNoValue("LinRegVariance(" + one + ", " + SALES + ")");
            assertNoValue("LinRegSlope(" + one + ", " + SALES + ")");
            assertNoValue("LinRegR2(" + one + ", " + SALES + ")");
            assertNoValue(
                "Correlation(" + one + ", " + SALES + ", " + SALES + ")");
            assertValue("StdevP(" + one + ", " + SALES + ")", "0");
        }
    }

    /** In a statistic of the elements of a set, an empty value is zero. */
    public void testAggregateOfEmpty() {
        final String closed = "({" + CLOSED_DAY + "}, " + SALES + ")";
        for (String function : new String[] {
            "Avg", "Min", "Max", "Median", "FirstQ", "ThirdQ", "StdevP",
            "VarP"})
        {
            assertValue(function + closed, "0");
        }
        assertValue("Percentile({" + CLOSED_DAY + "}, " + SALES + ", 25)", "0");
        assertValue(
            "Covariance({" + CLOSED_DAY + "}, " + SALES + ", " + SALES + ")",
            "0");
        // units sold: 379, none, 50
        final String args = "(" + THREE_DAYS + ", " + SALES + ")";
        assertValue("Min" + args, "0");
        assertValue("Max" + args, "379");
        assertValue("Sum" + args, "429");
        assertValue("Avg" + args, "143");
        assertValue("Median" + args, "50");
        // Multiplying or dividing changes the unit, not the statistic.
        for (String function : new String[] {"Avg", "Min", "Median", "VarP"}) {
            final String prefix = function + "(" + THREE_DAYS + ", " + SALES;
            assertSame(
                "Round(" + prefix + " / 1000), 9)",
                "Round(" + prefix + " * 0.001), 9)");
        }
        // Whereas a day that has no value is not there.
        for (String function : new String[] {"Avg", "Min", "Max", "Median"}) {
            assertSame(
                function + "(" + THREE_DAYS + ", [Measures].[Average Units])",
                function + "({" + BAKING_DAY + ", " + OTHER_DAY
                + "}, [Measures].[Average Units])");
        }
        // If it is one of a pair, both are ignored.
        final String two = "{" + BAKING_DAY + ", " + OTHER_DAY + "}, ";
        assertSame(
            "Covariance(" + THREE_DAYS + ", " + SALES
            + ", [Measures].[Average Units])",
            "Covariance(" + two + SALES + ", [Measures].[Average Units])");
    }

    /** A member that has no value is not there, whatever aggregates it. */
    public void testAggregateIgnoresNoValue() {
        // units sold per sale, of day 1 only
        final int[] expected = {2, 5};
        final String[] measures =
            {"[Measures].[Least Units]", "[Measures].[Most Units]"};
        final String days = "{" + BAKING_DAY + ", " + CLOSED_DAY + "}";
        for (int i = 0; i < measures.length; i++) {
            final String value = String.valueOf(expected[i]);
            assertValue(at(measures[i], BAKING_DAY), value);
            assertValue("Aggregate(" + days + ", " + measures[i] + ")", value);
            for (String query : new String[] {
                "select {" + measures[i] + "} on 0 from [Sales and Targets]"
                + " where " + days,
                "with member [Time].[Calendar].[T] as Aggregate(" + days
                + ") select {([Time].[Calendar].[T], " + measures[i]
                + ")} on 0 from [Sales and Targets]",
                "with member [Time].[Calendar].[T] as Aggregate(" + days
                + ") member [Time].[Calendar].[U] as Aggregate("
                + "{[Time].[Calendar].[T], " + day(9) + "})"
                + " select {([Time].[Calendar].[U], " + measures[i]
                + ")} on 0 from [Sales and Targets]",
                "select Tail(Crossjoin(VisualTotals({" + MONTH + ", "
                + BAKING_DAY + ", " + CLOSED_DAY + "}), {" + measures[i]
                + "}), 3) on 0 from [Sales and Targets]"})
            {
                final Cell cell =
                    getTestContext().executeQuery(query).getCell(new int[1]);
                assertFalse(query, cell.isUndefined());
                assertEquals(
                    query, expected[i], ((Number) cell.getValue()).intValue());
            }
        }
    }

    public void testRole() {
        final StringBuilder role = new StringBuilder(
            "<Role name='Three days'>\n"
            + "  <SchemaGrant access='none'>\n"
            + "    <CubeGrant cube='Sales and Targets' access='all'>\n"
            + "      <HierarchyGrant hierarchy='[Time].[Calendar]'"
            + " access='custom' rollupPolicy='partial'>\n");
        for (String day : new String[] {BAKING_DAY, CLOSED_DAY, OTHER_DAY}) {
            role.append("        <MemberGrant member='").append(day)
                .append("' access='all'/>\n");
        }
        role.append(
            "      </HierarchyGrant>\n"
            + "    </CubeGrant>\n"
            + "  </SchemaGrant>\n"
            + "</Role>\n");
        final TestContext context =
            getTestContext().insertRole(role.toString())
                .withRole("Three days");
        final Result result = context.executeQuery(
            "select {" + SALES + ", [Measures].[Least Units], " + TARGET + ", "
            + RATE + "} on 0,\n"
            + "  {" + MONTH + ", " + CLOSED_DAY + "} on 1\n"
            + "from [Sales and Targets]");
        // The month is made of the three days.
        assertEquals(
            429,
            ((Number) result.getCell(new int[] {0, 0}).getValue()).intValue());
        assertFalse(result.getCell(new int[] {1, 0}).isUndefined());
        // The target of three days is not known.
        assertEquals(
            Undefined.UNKNOWN,
            result.getCell(new int[] {2, 0}).getUndefined());
        assertEquals(
            26d / 429d,
            ((Number) result.getCell(new int[] {3, 0}).getValue())
                .doubleValue(),
            1e-12);
        assertNull(result.getCell(new int[] {0, 1}).getUndefined());
        assertEquals(
            Undefined.NO_VALUE,
            result.getCell(new int[] {1, 1}).getUndefined());
    }

    /** What is undefined does not depend on the table that is read. */
    public void testAggregateTable() {
        final String mdx =
            "with member [Measures].[Average] as Avg({" + MONTH + ", "
            + EMPTY_MONTH + "}, " + SALES + ")\n"
            + "select {" + SALES + ", " + TARGET + ", [Measures].[Gap],\n"
            + "  [Measures].[Progress], " + RATE + ", [Measures].[Average]} on"
            + " 0,\n"
            + "  Crossjoin({" + MONTH + ", " + EMPTY_MONTH + "},\n"
            + "    {[Customer].[Gender].[All Gender], " + WOMEN + "}) on 1\n"
            + "from [Sales and Targets]";
        final TestContext context =
            getTestContext("", MONTHLY, AGGREGATE);
        String expected = null;
        for (boolean aggregates : new boolean[] {false, true}) {
            propSaver.set(propSaver.props.UseAggregates, aggregates);
            propSaver.set(propSaver.props.ReadAggregates, aggregates);
            context.flushSchemaCache();
            final List<String> sqls =
                Collections.synchronizedList(new ArrayList<String>());
            RolapUtil.setHook(
                new RolapUtil.ExecuteQueryHook() {
                    public void onExecuteQuery(String sql) {
                        if (sql.contains("agg_c_14_sales_fact_1997")) {
                            sqls.add(sql);
                        }
                    }
                });
            final StringBuilder buf = new StringBuilder();
            try {
                final Result result = context.executeQuery(mdx);
                for (int row = 0; row < 4; row++) {
                    for (int column = 0; column < 6; column++) {
                        final Cell cell =
                            result.getCell(new int[] {column, row});
                        buf.append(
                            cell.isUndefined() ? cell.getUndefined()
                                : cell.getFormattedValue()).append(' ');
                    }
                    buf.append('\n');
                }
            } finally {
                RolapUtil.setHook(null);
            }
            assertEquals(aggregates, !sqls.isEmpty());
            if (expected == null) {
                expected = buf.toString();
            }
            assertEquals(expected, buf.toString());
        }
        assertTrue(expected, expected.startsWith("21350 17314 4036 21"));
        assertTrue(expected, expected.contains("UNKNOWN UNKNOWN"));
        assertTrue(expected, expected.contains("NO_VALUE"));
    }

    public void testStoredAggregateOfNothing() {
        for (String measure : new String[] {
            "[Measures].[Average Units]",
            "[Measures].[Least Units]",
            "[Measures].[Most Units]"})
        {
            assertNoValue(at(measure, CLOSED_DAY));
            assertNoValue(at(measure, EMPTY_MONTH));
            assertNoValue("1 + " + at(measure, CLOSED_DAY));
            final Cell cell =
                getTestContext().executeExprRaw(at(measure, OTHER_DAY));
            assertFalse(cell.isUndefined());
            assertFalse(cell.isNull());
        }
        for (String measure : new String[] {
            SALES, "[Measures].[Sale Count]", "[Measures].[Buyers]"})
        {
            assertEmpty(at(measure, CLOSED_DAY));
        }
    }

    /** Any function is undefined if its result is not a number. */
    public void testFunctionsWithoutResult() {
        for (String expression : new String[] {
            "Log(0)", "Log(-1)", "Sqr(-1)", "Exp(1000)",
            "1.0E300 * 1.0E300", "- (1.0E300 * 1.0E300)", "Mod(4, 0)"})
        {
            assertNoValue(expression);
            assertNoValue("Iif(" + expression + " > 0, 1, 2)");
            assertNoValue("Iif(" + expression + " <= 0, 1, 2)");
        }
        assertValue("Log(1)", "0");
        assertValue("Sqr(4)", "2");
        assertValue("Mod(5, 3)", "2");
    }

    /**
     * A function of an empty argument is empty, unless it has no result for
     * zero.
     */
    public void testFunctionsOfEmpty() {
        final String empty = at(SALES, CLOSED_DAY);
        final String unknown = at(TARGET, DAY);
        for (String expression : new String[] {
            "Mod(4, " + empty + ")", "Mod(" + empty + ", " + empty + ")",
            "Mod(4, NULL)", "Mod(4, Abs(" + empty + "))",
            "Log(" + empty + ")", "Log(Abs(" + empty + "))",
            "Power(" + empty + ", -1)"})
        {
            assertNoValue(expression);
        }
        for (String expression : new String[] {
            "Mod(" + empty + ", " + unknown + ")",
            // NO_VALUE would be true too, but the function does not tell which
            // argument is the cause.
            "Mod(" + unknown + ", " + empty + ")",
            "Power(" + empty + ", " + unknown + ")",
            "Log(" + unknown + ")"})
        {
            assertUnknown(expression);
        }
        for (String expression : new String[] {
            "Mod(" + empty + ", 4)", "Abs(" + empty + ")",
            "Exp(" + empty + ")", "Exp(Abs(" + empty + "))",
            "Sqr(" + empty + ")", "Round(" + empty + ", 1)",
            "Power(" + empty + ", 2)"})
        {
            assertEmpty(expression);
        }
    }

    /** A ratio that is zero for want of data does not add rows. */
    public void testNonEmptyRatio() {
        final String[][] tests = {
            // The denominator is not a fact of the day.
            {"[Measures].[Progress]", "1", "24"},
            {"[Measures].[Monthly Share]", "1", "24"},
            // Something was sold: the rate is zero.
            {RATE, "1", "24"},
            {RATE + " * 2", "1", "24"},
            {"[Measures].[Progress] + 1", "1", "24"},
            {"Avg({[Customer].[Gender].Members}, " + SALES + ")", "1", "24"},
            {"Min({[Customer].[Gender].Members}, " + SALES + ") + 1",
                "1", "24"},
            {"Cache([Measures].[Progress])", "1", "24"},
            {"Cache(" + RATE + ")", "1", "24"},
            {"[Measures].[Average Units]", "1", "24"},
            {"1 / " + SALES, "1", "24"},
        };
        for (String[] test : tests) {
            final List<String> expected =
                Arrays.asList(test).subList(1, test.length);
            for (String rows : new String[] {
                THREE_DAYS,
                "Crossjoin(" + THREE_DAYS + ", {[Customer].[Gender].[M]})",
                "NonEmptyCrossJoin("
                + THREE_DAYS + ", {[Customer].[Gender].[M]})"})
            {
                final Result result = getTestContext().executeQuery(
                    "with member [Measures].[X] as " + test[0] + "\n"
                    + "select {[Measures].[X]} on 0,\n"
                    + " non empty " + rows + " on 1\n"
                    + "from [Sales and Targets]");
                final List<String> actual = new ArrayList<String>();
                for (Position p : result.getAxes()[1].getPositions()) {
                    actual.add(p.get(0).getName());
                }
                assertEquals(test[0] + " / " + rows, expected, actual);
            }
        }
        assertSame(
            at(SALES,
                "LastNonEmpty({" + OTHER_DAY + ", " + CLOSED_DAY
                + "}, [Measures].[Progress])"),
            "50");
    }

    /** A named set whose first use is to test whether there is data. */
    public void testNamedSetTestingData() {
        final Result result = getTestContext().executeQuery(
            "with set [S] as\n"
            + "  Filter(" + THREE_DAYS + ", [Measures].[Progress] = 0)\n"
            + "member [Measures].[X] as\n"
            + "  Iif([Measures].[Progress] = 0, 0, Count([S]))\n"
            + "member [Measures].[Y] as Count([S])\n"
            + "select {[Measures].[X], [Measures].[Y]} on 0,\n"
            + "  non empty {" + CLOSED_DAY + "} on 1\n"
            + "from [Sales and Targets]");
        assertEquals(
            1,
            ((Number) result.getCell(new int[] {1, 0}).getValue()).intValue());
    }

    // ~ Expressions ----------------------------------------------------------

    public void testArithmetic() {
        final String x = at(TARGET, DAY);
        final String s = at(SALES, DAY);
        assertUnknown(s + " + " + x);
        assertUnknown(s + " - " + x);
        assertUnknown(x + " - " + s);
        assertUnknown(s + " * " + x);
        assertUnknown(s + " / " + x);
        assertUnknown(x + " / " + s);
        assertUnknown("- " + x);
        assertUnknown("0 * " + x);
        assertUnknown("Abs(" + x + ")");
        assertUnknown("Int(" + x + ")");
        assertUnknown("Format(" + x + ", \"0\")");
        assertUnknown("\"a\" || Cast(" + x + " as String)");
        assertUnknown("(" + s + " - " + x + ") * 100 + 1");
        // calculated measure, defined in schema
        assertUnknown(at("[Measures].[Gap]", DAY));
        assertUnknown(at("[Measures].[Gap]", WOMEN));
        assertSame(
            at("[Measures].[Gap]", MONTH),
            at(SALES, MONTH) + " - " + at(TARGET, MONTH));
        // measure that is not known until the expression is evaluated
        assertUnknown(
            "(StrToMember(\"[Measures].[Tar\" || \"get]\"), " + DAY + ")");
        assertUnknown(
            "StrToTuple(\"" + x + "\", [Measures], [Time].[Calendar])");
    }

    public void testAggregates() {
        final String days = "{" + DAY + ", " + MONTH + ".[11]}";
        final String mixed = "{" + MONTH + ", " + DAY + "}";
        final String months =
            "{[Time].[Calendar].[1997].[Q2].Children}";
        for (String function : new String[] {
            "Sum", "Avg", "Min", "Max", "Aggregate", "Median", "Stdev", "Var"})
        {
            assertUnknown(function + "(" + days + ", " + TARGET + ")");
            assertUnknown(function + "(" + mixed + ", " + TARGET + ")");
        }
        assertSame(
            "Sum(" + months + ", " + TARGET + ")",
            at(TARGET, "[Time].[Calendar].[1997].[Q2]"));
        assertSame(
            "Aggregate(" + months + ", " + TARGET + ")",
            at(TARGET, "[Time].[Calendar].[1997].[Q2]"));
        // distinct count
        assertUnknown(
            "Aggregate(" + mixed + ", [Measures].[Target Products])");
        assertUnknown(
            "Aggregate({[Customer].[Gender].Members},"
            + " [Measures].[Target Products])");
        // all days of the month, but not the month
        for (String measure
            : new String[] {TARGET, "[Measures].[Target Products]"})
        {
            assertUnknown(
                "Aggregate(" + MONTH + ".Children, " + measure + ")");
        }
        // An aggregate of nothing has nothing undefined.
        assertEmpty("Sum(Filter(" + days + ", 1 = 0), " + TARGET + ")");
    }

    /** An expression may go up to where the measure is defined. */
    public void testAncestor() {
        assertSame(
            at(TARGET, "Ancestor(" + DAY + ", [Time].[Calendar].[Month])"),
            at(TARGET, MONTH));
        assertSame(
            at(SALES, DAY) + " / "
            + at(TARGET, "Ancestor(" + DAY + ", [Time].[Calendar].[Month])"),
            at(SALES, DAY) + " / " + at(TARGET, MONTH));
    }

    public void testConditions() {
        final String x = at(TARGET, DAY);
        for (String condition : new String[] {
            x + " > 0", x + " = 0", x + " <> 0", x + " <= 0",
            "NOT " + x + " > 0", "NOT " + x + " = " + x,
            x + " > 0 AND 1 = 1", "1 = 1 AND " + x + " > 0",
            x + " > 0 OR 1 = 0", "1 = 0 OR " + x + " > 0",
            x + " > 0 XOR 1 = 1"})
        {
            assertUnknown("Iif(" + condition + ", 1, 2)");
            assertUnknown("Case When " + condition + " Then 1 Else 2 End");
            assertSet("Filter({" + MONTH + "}, " + condition + ")");
        }
        // The other operand is sufficient.
        assertValue("Iif(" + x + " > 0 AND 1 = 0, 1, 2)", "2");
        assertValue("Iif(1 = 0 AND " + x + " > 0, 1, 2)", "2");
        assertValue("Iif(" + x + " > 0 OR 1 = 1, 1, 2)", "1");
        assertValue("Iif(1 = 1 OR " + x + " > 0, 1, 2)", "1");
        assertValue("Iif(NOT(" + x + " > 0 AND 1 = 0), 1, 2)", "1");
        // The operand that is not chosen does not matter.
        assertValue("Iif(1 = 1, 1, " + x + ")", "1");
        assertUnknown("Iif(1 = 0, 1, " + x + ")");
        assertUnknown("Case " + x + " + 0 When 0 Then 1 Else 2 End");
        assertValue("Iif(" + DAY + " IS NULL, 1, 2)", "2");
    }

    /** Without a condition, there is no choice between the branches. */
    public void testChoice() {
        final String unknown = at(TARGET, DAY) + " > 0";
        final String none =
            at("[Measures].[Average Units]", CLOSED_DAY) + " > 0";
        for (String format : new String[] {
            "Iif(%s, 1, 2)", "Iif(%s, \"a\", \"b\")",
            "Iif(Iif(%s, 1 = 1, 1 = 0), 1, 2)",
            "(Iif(%s, " + MONTH + ", " + DAY + "), " + SALES + ")",
            "Iif(%s, (" + MONTH + ", " + SALES + "), (" + DAY + ", " + SALES
            + "))",
            "Count(Iif(%s, {" + MONTH + "}, {" + DAY + "}))",
            "Sum(Iif(%s, {" + MONTH + "}, {" + DAY + "}), " + SALES + ")",
            "Iif(%s, " + MONTH + ", " + DAY + ").Name",
            "Case When %s Then 1 Else 2 End",
            "Case When 1 = 0 Then 1 When %s Then 1 Else 2 End"})
        {
            assertUnknown(String.format(format, unknown));
            assertNoValue(String.format(format, none));
        }
        // Whatever the branches are
        assertUnknown("Iif(" + unknown + ", 1 / 0, 1)");
        assertUnknown("Iif(" + unknown + ", 1, 1 / 0)");
        assertNoValue("Iif(" + none + ", " + at(TARGET, DAY) + ", 1)");
        assertNoValue("Iif(" + none + ", 1, " + at(TARGET, DAY) + ")");
        // and what precedes.
        assertNoValue(at(TARGET, DAY) + " + Iif(" + none + ", 1, 2)");
        assertUnknown(at(TARGET, DAY) + " + Iif(1 = 1, 1, 1 / 0)");
        assertNoValue(at(TARGET, DAY) + " + Iif(1 = 1, 1 / 0, 1)");
        assertValue(
            "Case When 1 = 1 Then 1 When " + unknown + " Then 2 End", "1");
        assertUnknown(
            "Case Sum({" + DAY + "}, " + TARGET + ")"
            + " When 1 Then 1 Else 1 / 0 End");
    }

    /**
     * Two conditions, one of which is unknown and the other of which has no
     * value.
     */
    public void testConditionsOfBoth() {
        final String unknown = at(TARGET, DAY) + " > 0";
        final String none =
            at("[Measures].[Average Units]", CLOSED_DAY) + " > 0";
        for (String[] pair
            : new String[][] {{unknown, none}, {none, unknown}})
        {
            // The unknown one might be false; or true, respectively.
            assertUnknown("Iif(" + pair[0] + " AND " + pair[1] + ", 1, 2)");
            assertUnknown("Iif(" + pair[0] + " OR " + pair[1] + ", 1, 2)");
            // It does not matter.
            assertNoValue("Iif(" + pair[0] + " XOR " + pair[1] + ", 1, 2)");
        }
        assertNoValue("Iif(" + none + " AND 1 = 1, 1, 2)");
        assertNoValue("Iif(1 = 0 OR " + none + ", 1, 2)");
        assertValue("Iif(" + none + " AND 1 = 0, 1, 2)", "2");
        assertValue("Iif(1 = 1 OR " + none + ", 1, 2)", "1");
    }

    /** An error in one cell does not make another cell undefined. */
    public void testError() {
        final String error = "Len(Dimensions(100).Name)";
        final Result result = getTestContext().executeQuery(
            "with member [Measures].[A] as Sum({" + DAY + "}, " + TARGET
            + " + " + error + ")\n"
            + "member [Measures].[B] as Iif(" + TARGET + " > 0 OR " + error
            + " > 0, 1, 2)\n"
            + "member [Measures].[C] as " + SALES + " + 1\n"
            + "select {[Measures].[A], [Measures].[B], [Measures].[C]} on 0,\n"
            + "  {" + DAY + ", " + CLOSED_DAY + "} on 1\n"
            + "from [Sales and Targets]");
        for (int row = 0; row < 2; row++) {
            for (int column = 0; column < 2; column++) {
                final Cell cell = result.getCell(new int[] {column, row});
                assertTrue(cell.isError());
                assertFalse(cell.isUndefined());
            }
            assertFalse(result.getCell(new int[] {2, row}).isUndefined());
        }
        assertEquals(
            1,
            ((Number) result.getCell(new int[] {2, 1}).getValue()).intValue());
    }

    /**
     * An unknown argument does not explain that the query has to stop, or that
     * the database has a problem, even if a function does not say so directly.
     */
    public void testErrorThatStops() {
        final String x = at(TARGET, DAY);
        for (String cause : new String[] {
            "canceled", "timeout", "limit", "database"})
        {
            final String fail = "Fail(" + x + ", \"" + cause + "\")";
            for (String expression : new String[] {
                fail, fail + " + 1", x + " + " + fail,
                "Sum({" + DAY + "}, " + fail + " + 1)"})
            {
                final Cell cell =
                    getFailTestContext().executeExprRaw(expression);
                assertTrue(expression, cell.isError());
                assertFalse(expression, cell.isUndefined());
            }
        }
        // Whereas any other failure might be due to the argument.
        final String expression = "Fail(" + x + ", \"error\") + 1";
        assertEquals(
            Undefined.UNKNOWN,
            getFailTestContext().executeExprRaw(expression).getUndefined());
    }

    public void testComparisonOfEmpty() {
        final String empty = at(SALES, CLOSED_DAY);
        final String zero = "(" + at(SALES, DAY) + " - " + at(SALES, DAY) + ")";
        final String[] operators = {"=", "<>", "<", "<=", ">", ">="};
        final String[][] outcomes = {
            // operands, then one letter per operator
            {empty, "0", "TFFTFT"},
            {"0", empty, "TFFTFT"},
            {empty, zero, "TFFTFT"},
            {empty, empty, "TFFTFT"},
            {empty, "5", "FTTTFF"},
            {"5", empty, "FTFFTT"},
            {empty, "-5", "FTFFTT"},
            {empty, "0.001", "FTTTFF"},
            {"NULL", "0", "TFFTFT"},
            {"Iif(1 = 0, \"a\", NULL)", "\"\"", "TFFTFT"},
            {"Iif(1 = 0, \"a\", NULL)", "\"a\"", "FTTTFF"},
            {"\"a\"", "Iif(1 = 0, \"a\", NULL)", "FTFFTT"},
            {
                "Iif(1 = 0, \"a\", NULL)", "Iif(1 = 0, \"b\", NULL)",
                "TFFTFT"
            },
        };
        for (String[] outcome : outcomes) {
            for (int i = 0; i < operators.length; i++) {
                final String condition =
                    outcome[0] + " " + operators[i] + " " + outcome[1];
                final boolean holds = outcome[2].charAt(i) == 'T';
                assertValue("Iif(" + condition + ", 1, 2)", holds ? "1" : "2");
                assertValue(
                    "Iif(NOT " + condition + ", 1, 2)", holds ? "2" : "1");
                assertValue(
                    "Iif(" + condition + " AND 1 = 1, 1, 2)",
                    holds ? "1" : "2");
                assertValue(
                    "Iif(" + condition + " OR 1 = 0, 1, 2)", holds ? "1" : "2");
                assertValue(
                    "Iif(" + condition + " XOR 1 = 1, 1, 2)",
                    holds ? "2" : "1");
            }
        }

        // An undefined operand still makes the comparison undefined.
        for (String operator : operators) {
            final String undefined = at(TARGET, DAY);
            for (String other : new String[] {"0", empty, undefined}) {
                assertUnknown(
                    "Iif(" + undefined + " " + operator + " " + other
                    + ", 1, 2)");
                assertUnknown(
                    "Iif(NOT " + other + " " + operator + " " + undefined
                    + ", 1, 2)");
            }
        }

        // The usual guard against a division by zero.
        assertValue(
            "Iif(" + empty + " = 0, 0, " + at("[Measures].[Baking]", CLOSED_DAY)
            + " / " + empty + ")",
            "0");
    }

    public void testCaseOfEmpty() {
        // CASE accepts a function call, but not a tuple.
        final String empty = "Sum({" + CLOSED_DAY + "}, " + SALES + ")";
        final String sales = "Sum({" + OTHER_DAY + "}, " + SALES + ")";
        final String undefined = "Sum({" + DAY + "}, " + TARGET + ")";
        final String noString = "Iif(1 = 0, \"a\", NULL)";
        assertEmpty(empty);
        assertUnknown(undefined);
        assertValue("CASE " + empty + " WHEN 1 THEN 1 WHEN 0 THEN 2 END", "2");
        assertValue("CASE 0 WHEN " + empty + " THEN 1 ELSE 2 END", "1");
        assertValue(
            "CASE " + empty + " WHEN " + empty + " THEN 1 ELSE 2 END", "1");
        assertValue("CASE " + empty + " WHEN 5 THEN 1 ELSE 2 END", "2");
        assertValue("CASE " + noString + " WHEN \"\" THEN 1 ELSE 2 END", "1");
        assertValue("CASE " + noString + " WHEN \"a\" THEN 1 ELSE 2 END", "2");
        // like the "=" operator, whatever the classes of the numbers
        assertValue("CASE " + sales + " WHEN 50 THEN 1 ELSE 2 END", "1");
        assertValue("CASE " + sales + " WHEN 50.5 THEN 1 ELSE 2 END", "2");
        assertUnknown("CASE " + undefined + " WHEN 0 THEN 1 ELSE 2 END");
        assertUnknown("CASE 0 WHEN " + undefined + " THEN 1 ELSE 2 END");
        assertValue("CASE WHEN " + empty + " = 0 THEN 1 ELSE 2 END", "1");
    }

    /**
     * A filter finds the members that have no facts, but does not add them to a
     * NON EMPTY axis.
     */
    public void testFilterOfEmpty() {
        final String june = "{[Time].[Calendar].[1997].[Q2].[6].Children}";
        final List<String> none =
            names("Filter(" + june + ", IsEmpty(" + SALES + "))");
        assertTrue(none.contains("8"));
        assertFalse(none.contains("1"));
        assertEquals(none, names("Filter(" + june + ", " + SALES + " = 0)"));
        assertEquals(none, names("Filter(" + june + ", 1 > " + SALES + ")"));
        assertEquals(
            30 - none.size(),
            names("Filter(" + june + ", " + SALES + " <> 0)").size());
        assertEquals(
            30, names("Filter(" + june + ", " + SALES + " >= 0)").size());
        assertSet("Filter(" + june + ", " + TARGET + " = 0)");
        assertSet("Filter(" + june + ", " + TARGET + " <> 0)");

        for (String condition : new String[] {" = 0", " < 60"}) {
            final String set = "Filter(" + june + ", " + SALES + condition + ")";
            for (String nonEmpty : new String[] {
                "NON EMPTY " + set,
                "NON EMPTY CrossJoin(" + set + ", {[Product].[Products]})"})
            {
                final List<String> kept = new ArrayList<String>();
                for (String name : names(set)) {
                    if (!none.contains(name)) {
                        kept.add(name);
                    }
                }
                assertEquals(
                    nonEmpty,
                    kept.size(),
                    getTestContext().executeQuery(
                        "select {" + SALES + ", [Measures].[Progress],"
                        + " [Measures].[Baking Rate]} on 0,\n"
                        + nonEmpty + " on 1 from [Sales and Targets]")
                        .getAxes()[1].getPositions().size());
            }
        }
    }

    public void testFilter() {
        final String set = "{" + MONTH + ", " + DAY + "}";
        assertSet("Filter(" + set + ", " + TARGET + " > 0)", "6");
        assertSet("Filter(" + set + ", " + TARGET + " < 0)");
        assertSet("Filter(" + set + ", NOT " + TARGET + " > 0)");
        assertSet("Filter(" + set + ", NOT " + TARGET + " < 0)", "6");
        assertSet("Filter(" + set + ", IsEmpty(" + TARGET + "))");
        // a number as a condition
        assertSet(
            "Filter(" + set + ", Count([Time].[Calendar].CurrentMember"
            + ".Children))",
            "6");
        // The day might be there too.
        assertUnknown("Count(Filter(" + set + ", " + TARGET + " > 0))");
        assertUnknown(
            "Sum(Filter(" + set + ", " + TARGET + " > 0), " + SALES + ")");
        // Whereas a day that has no value is not.
        final String average = "[Measures].[Average Units] > 0";
        assertValue("Count(Filter(" + THREE_DAYS + ", " + average + "))", "2");
        assertValue(
            "Count(Filter(" + THREE_DAYS + ", NOT " + average + "))", "0");
        assertValue(
            "Sum(Filter(" + THREE_DAYS + ", " + average + "), " + SALES + ")",
            "429");
    }

    public void testEmptiness() {
        final String x = at(TARGET, DAY);
        final String set = "{" + MONTH + ", " + DAY + "}";
        // It might be empty where it is not known.
        for (String expression : new String[] {
            "Iif(IsEmpty(" + x + "), 1, 2)",
            "Iif(" + x + " IS EMPTY, 1, 2)",
            "Iif(NOT IsEmpty(" + x + "), 1, 2)",
            "Iif(IsEmpty(" + x + " + 1), 1, 2)",
            "CoalesceEmpty(" + x + ", 5)",
            "CoalesceEmpty(" + x + ", 5) + 1",
            "CoalesceEmpty(" + x + ")",
            "CoalesceEmpty(" + x + ", " + at(SALES, EMPTY_MONTH) + ")",
            "Count(Crossjoin({" + TARGET + "}, " + set + "), EXCLUDEEMPTY)",
            at(SALES, "LastNonEmpty(" + set + ", " + TARGET + ")")})
        {
            assertUnknown(expression);
        }
        assertValue(
            "Count(Crossjoin({" + TARGET + "}, " + set + "), INCLUDEEMPTY)",
            "2");
        // What follows a known value does not matter.
        assertValue("CoalesceEmpty(5, " + x + ")", "5");
        assertValue(
            at(SALES,
                "LastNonEmpty({" + DAY + ", " + MONTH + "}, " + TARGET + ")"),
            "21350");

        // It is empty where there is no value.
        final String average = at("[Measures].[Average Units]", CLOSED_DAY);
        assertValue("Iif(IsEmpty(" + average + "), 1, 2)", "1");
        assertValue("Iif(NOT IsEmpty(" + average + "), 1, 2)", "2");
        assertValue("CoalesceEmpty(" + average + ", 5) + 1", "6");
        assertNoValue("CoalesceEmpty(" + average + ")");
        assertEmpty(
            "CoalesceEmpty(" + average + ", " + at(SALES, EMPTY_MONTH) + ")");
        assertUnknown("CoalesceEmpty(" + average + ", " + x + ")");
        // A value elsewhere in the expression still counts.
        assertNoValue(average + " + CoalesceEmpty(" + average + ", 5)");
        assertNoValue("Iif(IsEmpty(" + average + "), " + average + ", 5)");
        assertValue(
            "Count(Crossjoin({[Measures].[Average Units]}, " + THREE_DAYS
            + "), EXCLUDEEMPTY)",
            "2");
    }

    public void testNonEmpty() {
        final TestContext context = getTestContext();
        final String[] measures = {TARGET, SALES + ", " + TARGET};
        final int[] rowCounts = {1, 2};
        for (int i = 0; i < measures.length; i++) {
            final Result result = context.executeQuery(
                "select {" + measures[i] + "} on 0,\n"
                + " non empty {" + DAY + ", " + MONTH + "} on 1\n"
                + "from [Sales and Targets]");
            assertEquals(
                rowCounts[i], result.getAxes()[1].getPositions().size());
        }
    }

    // ~ Order ----------------------------------------------------------------

    public void testOrder() {
        // June and July have targets, December 1998 is empty.
        final String set =
            "{" + DAY + ", " + EMPTY_MONTH + ", " + MONTH
            + ", [Time].[Calendar].[1997].[Q3].[7]}";
        final String big =
            "Iif(" + TARGET + " > 0,"
            + " Iif([Time].[Calendar].CurrentMember.Name = \"7\", 2, 1), "
            + TARGET + ")";
        assertSet("Order(" + set + ", " + big + ", BDESC)",
            "7", "6", "12", "4");
        assertSet("Order(" + set + ", " + big + ", BASC)",
            "12", "6", "7", "4");
        // The day might be the first or the last one.
        assertSet("TopCount(" + set + ", 3, " + big + ")", "7", "6");
        assertSet("BottomCount(" + set + ", 3, " + big + ")", "12", "6");
        assertSet("TopCount(" + set + ", 1, " + big + ")");
        assertSet(
            "TopCount(" + set + ", 4, " + big + ")", "7", "6", "12", "4");
        for (String function : new String[] {
            "TopSum", "TopPercent", "BottomSum", "BottomPercent"})
        {
            assertSet(function + "(" + set + ", 3, " + big + ")");
        }
        // Whereas a day that has no value is not among the first ones.
        final String average = ", [Measures].[Average Units])";
        assertSet(
            "TopCount(" + THREE_DAYS + ", 3" + average, "1", "24", "8");
        assertSet("TopCount(" + THREE_DAYS + ", 2" + average, "1", "24");
        assertSet("BottomCount(" + THREE_DAYS + ", 2" + average, "24", "1");
        assertSet("TopSum(" + THREE_DAYS + ", 100" + average, "1", "24", "8");
        // tuples
        final String tuples =
            "Crossjoin({[Product].[Products].[All Products]}, " + set + ")";
        assertSet("Order(" + tuples + ", " + big + ", BDESC)",
            "All Products,7", "All Products,6", "All Products,12",
            "All Products,4");
        assertSet("Order(" + tuples + ", " + big + ", BASC)",
            "All Products,12", "All Products,6", "All Products,7",
            "All Products,4");
        assertSet("BottomCount(" + tuples + ", 3, " + big + ")",
            "All Products,12", "All Products,6");
        // hierarchical order: members of the same parent
        final String genders = "{[Customer].[Gender].[Gender].Members}";
        assertSet("Order(" + genders + ", " + TARGET + ", ASC)", "F", "M");
        assertSet("Order(" + genders + ", " + TARGET + ", DESC)", "F", "M");
    }

    public void testRank() {
        final String set = "{" + DAY + ", " + MONTH + "}";
        assertUnknown("Rank(" + MONTH + ", " + set + ", " + TARGET + ")");
        assertUnknown("Rank(" + DAY + ", " + set + ", " + TARGET + ")");
        assertValue("Rank(" + DAY + ", " + set + ", " + SALES + ")", "2");
    }

    /**
     * An empty value comes after negative values and before positive ones, and
     * ties with zero.
     */
    public void testSortOfEmpty() {
        // -43, empty, 31, -9, empty
        final String days =
            "{" + day(24) + ", " + day(8) + ", " + day(1) + ", " + day(21)
            + ", " + day(9) + "}";
        final String[] ascending = {"24", "21", "8", "9", "1"};
        final String[] descending = {"1", "8", "9", "21", "24"};
        final String args = "(" + days + ", " + BALANCE;
        assertSet("Order" + args + ", BASC)", ascending);
        assertSet("Order" + args + ", ASC)", ascending);
        assertSet("Order" + args + ", BDESC)", descending);
        assertSet("Order" + args + ", DESC)", descending);
        assertSet("TopCount(" + days + ", 3, " + BALANCE + ")", "1", "8", "9");
        assertSet(
            "BottomCount(" + days + ", 3, " + BALANCE + ")", "24", "21", "8");
        assertSet("TopSum(" + days + ", 31, " + BALANCE + ")", "1");
        assertSet("TopSum(" + days + ", 32, " + BALANCE + ")", descending);
        assertSet(
            "BottomSum({" + day(1) + ", " + day(8) + ", " + day(9) + "}, 1, "
            + BALANCE + ")",
            "8", "9", "1");
        // units sold: 50, none, 379, 1665, none
        assertSet(
            "TopPercent(" + days + ", 100, " + SALES + ")", "21", "1", "24");
        assertSet(
            "BottomPercent(" + days + ", 1, " + SALES + ")", "8", "9", "24");

        // a tie with zero: in the order of the set
        for (String[] pair : new String[][] {{"8", "9"}, {"9", "8"}}) {
            final String set =
                "{" + day(1) + ", " + MONTH + ".[" + pair[0] + "], "
                + MONTH + ".[" + pair[1] + "], " + day(24) + "}";
            final String key =
                "Iif([Time].[Calendar].CurrentMember.Name = \"9\", 0, "
                + BALANCE + ")";
            assertSet(
                "Order(" + set + ", " + key + ", BASC)",
                "24", pair[0], pair[1], "1");
            assertSet(
                "Order(" + set + ", " + key + ", BDESC)",
                "1", pair[0], pair[1], "24");
            for (int day : new int[] {8, 9}) {
                assertValue(
                    "Rank(" + day(day) + ", " + set + ", " + key + ")", "2");
            }
            assertValue("Rank(" + day(24) + ", " + set + ", " + key + ")", "4");
        }

        // an undefined value comes last
        final String partly =
            "Iif([Time].[Calendar].CurrentMember.Name = \"21\", " + TARGET
            + ", " + BALANCE + ")";
        assertSet(
            "Order(" + days + ", " + partly + ", BASC)",
            "24", "8", "9", "1", "21");
        assertSet(
            "Order(" + days + ", " + partly + ", BDESC)",
            "1", "8", "9", "24", "21");

        // the second key breaks the tie of an empty first key and zero
        assertSet(
            "Order(" + days + ", Iif(" + SALES + " > 0, 0, " + SALES
            + "), BDESC, " + BALANCE + ", BDESC)",
            descending);

        // strings: "b", empty, ""
        final String strings =
            "Iif([Time].[Calendar].CurrentMember.Name = \"24\", \"b\","
            + " Iif([Time].[Calendar].CurrentMember.Name = \"1\", \"\", NULL))";
        final String three =
            "{" + day(24) + ", " + day(8) + ", " + day(1) + "}";
        assertSet(
            "Order(" + three + ", " + strings + ", BASC)", "8", "1", "24");
        assertSet(
            "Order(" + three + ", " + strings + ", BDESC)", "24", "8", "1");

        // tuples
        final String tuples =
            "(Crossjoin({[Product].[Products].[All Products]}, " + days + "), ";
        final String all = "All Products,";
        assertSet(
            "Order" + tuples + BALANCE + ", BASC)",
            all + "24", all + "21", all + "8", all + "9", all + "1");
        assertSet(
            "Order" + tuples + BALANCE + ", BDESC)",
            all + "1", all + "8", all + "9", all + "21", all + "24");
        // DESC reverses siblings that tie, whatever their value
        assertSet(
            "Order" + tuples + BALANCE + ", DESC)",
            all + "1", all + "9", all + "8", all + "21", all + "24");
        assertSet(
            "TopCount" + tuples + "2, " + BALANCE + ")", all + "1", all + "8");

        assertEquals(
            join(
                Arrays.asList("6"), POSITIVE_BALANCE, EMPTY_BALANCE,
                NEGATIVE_BALANCE),
            names("DrilldownLevelTop({" + MONTH + "}, 30, , " + BALANCE + ")"));
        assertEquals(
            join(Arrays.asList("6"), ASCENDING_BALANCE.subList(0, 8)),
            names(
                "DrilldownLevelBottom({" + MONTH + "}, 8, , " + BALANCE + ")"));
    }

    public void testRankOfEmpty() {
        final String days =
            "{" + day(24) + ", " + day(8) + ", " + day(1) + ", " + day(21)
            + ", " + day(9) + "}";
        final int[][] ranks = {
            {1, 1}, {8, 2}, {9, 2}, {21, 4}, {24, 5},
            // not in the set: 84, empty, -17
            {11, 1}, {13, 2}, {10, 5}};
        for (int[] rank : ranks) {
            assertValue(
                "Rank(" + day(rank[0]) + ", " + days + ", " + BALANCE + ")",
                String.valueOf(rank[1]));
            assertValue(
                "Rank(([Product].[Products].[All Products], " + day(rank[0])
                + "), Crossjoin({[Product].[Products].[All Products]}, "
                + days + "), " + BALANCE + ")",
                String.valueOf(rank[1]));
        }
        // below all
        assertValue(
            "Rank(" + day(24) + ", {" + day(1) + ", " + day(8) + "}, "
            + BALANCE + ")",
            "3");
        // a day that is there twice
        assertValue(
            "Rank(" + day(24) + ", {" + day(8) + ", " + day(8) + ", "
            + day(24) + "}, " + BALANCE + ")",
            "3");
    }

    /** SQL does not see the days without facts, which come before others. */
    public void testNativeSortOfEmpty() {
        final List<String> descending =
            join(POSITIVE_BALANCE, EMPTY_BALANCE, NEGATIVE_BALANCE);
        assertEquals(30, descending.size());
        assertEquals(30, ASCENDING_BALANCE.size());
        for (int count : new int[] {3, 19, 20, 25, 30}) {
            assertNative(
                "TopCount(" + JUNE + ", " + count + ", " + BALANCE + ")",
                true,
                descending.subList(0, count));
            assertNative(
                "BottomCount(" + JUNE + ", " + count + ", " + BALANCE + ")",
                false,
                ASCENDING_BALANCE.subList(0, count));
        }
        // no sort key: the first days, even if they have no facts
        assertNative(
            "TopCount(" + JUNE + ", 9)",
            false,
            Arrays.asList("1", "2", "3", "4", "5", "6", "7", "8", "9"));
        // an enumerated set that is not in the order of the hierarchy: 31, 31
        assertNative(
            "TopCount({" + day(3) + ", " + day(1) + "}, 1, " + BALANCE + ")",
            false,
            Arrays.asList("3"));
        // 12, 6, 6, 6, then only empty values
        final String large = "TopCount(" + JUNE + ", %d, " + LARGE + ")";
        assertNative(
            String.format(large, 4), true,
            Arrays.asList("22", "20", "21", "27"));
        assertNative(
            String.format(large, 6), true,
            Arrays.asList("22", "20", "21", "27", "1", "2"));
    }

    /**
     * A condition on two measures, one of which is empty on most days while the
     * other is not.
     */
    public void testNativeFilterOnTwoMeasures() {
        final String filter = "Filter(" + JUNE + ", ";
        // more than 1500 units: 3, 21, 22; large units: 20, 21, 22, 27
        assertNative(
            filter + SALES + " > 1500 OR " + LARGE + " > 5)",
            true, Arrays.asList("3", "20", "21", "22", "27"));
        assertNative(
            filter + SALES + " > 1500 AND " + LARGE + " > 5)",
            true, Arrays.asList("21", "22"));
        // at least 1200 units: 3, 15, 18, 21, 22; 10 large units: 22
        assertNative(
            filter + "NOT (" + SALES + " < 1200 AND " + LARGE + " < 10))",
            true, Arrays.asList("3", "15", "18", "21", "22"));
        assertNative(
            filter + "NOT (" + SALES + " < 1200 OR " + LARGE + " < 10))",
            true, Arrays.asList("22"));
        assertNative(
            filter + SALES + " > 1500 OR NOT IsEmpty(" + LARGE + "))",
            true, Arrays.asList("3", "20", "21", "22", "27"));
        // true if there are no large units, contrary to SQL
        assertNative(
            filter + SALES + " > 1500 AND NOT " + LARGE + " > 5)",
            false, Arrays.asList("3"));
        assertNative(
            filter + SALES + " > 1500 AND " + LARGE + " = 0)",
            false, Arrays.asList("3"));
        assertNative(
            filter + SALES + " < 100 OR " + LARGE + " > 5)",
            false,
            Arrays.asList(
                "8", "9", "13", "20", "21", "22", "24", "25", "26", "27"));
    }

    /** There is no SQL for a pattern that has no value. */
    public void testNativeFilterWithoutPattern() {
        dialect = MatchingDialect.class;
        final String matches =
            "Filter([Product].[Products].[Product Department].Members, "
            + "[Product].[Products].CurrentMember.Name MATCHES ";
        assertNative(
            matches + "\"D.*\")", true,
            Arrays.asList("Dairy", "Dairy", "Deli"));
        for (String pattern : new String[] {
            // unknown
            "Iif(" + at(TARGET, DAY) + " > 0, \"D.*\", \"F.*\")",
            // undefined
            "Iif(" + at("[Measures].[Average Units]", CLOSED_DAY)
            + " > 0, \"D.*\", \"F.*\")"})
        {
            assertNative(
                matches + pattern + ")", false,
                Collections.<String>emptyList());
        }
        // The function fails if there is no pattern, in SQL or not.
        for (boolean enable : new boolean[] {false, true}) {
            setNative(enable);
            try {
                final List<String> names =
                    names(matches + "Iif(1 = 0, \"D.*\", NULL))");
                fail("expected error, got " + names);
            } catch (MondrianException e) {
                assertTrue(
                    Util.getErrorMessage(e),
                    Util.getErrorMessage(e).contains("MATCHES"));
            }
        }
    }

    // ~ Caches ---------------------------------------------------------------

    /** An expression that is not evaluated again is still undefined. */
    public void testCaches() {
        final Result result = getTestContext().executeQuery(
            "with member [Measures].[C] as\n"
            + "  Cache(Sum({" + DAY + "}, " + TARGET + "))\n"
            + " set [S] as Head({[Time].[Calendar].[Month].Members},\n"
            + "  " + at(TARGET, DAY) + " * 0 + 1)\n"
            + " member [Measures].[D] as Count([S])\n"
            + " member [Measures].[E] as\n"
            + "  Count(Filter({" + DAY + "}, " + TARGET + " > 0))\n"
            + "select {[Measures].[C], [Measures].[D], [Measures].[E],\n"
            + "  " + SALES + "} on 0,\n"
            + " Head([Product].[Products].[Product Family].Members, 3) on 1\n"
            + "from [Sales and Targets]");
        for (int i = 0; i < 3; i++) {
            assertTrue(result.getCell(new int[] {0, i}).isUndefined());
            assertTrue(result.getCell(new int[] {1, i}).isUndefined());
            assertTrue(result.getCell(new int[] {2, i}).isUndefined());
            assertFalse(result.getCell(new int[] {3, i}).isUndefined());
        }
    }

    // ~ Slicer ---------------------------------------------------------------

    public void testSlicer() {
        for (String slicer : new String[] {
            DAY,
            "{" + DAY + ", " + MONTH + ".[11]}",
            "{" + DAY + ", [Time].[Calendar].[1997].[Q3].[7]}",
            // all days of the month, but not the month
            MONTH + ".Children",
            "{[Customer].[Gender].[F]}"})
        {
            final Result result = getTestContext().executeQuery(
                "select {" + SALES + ", " + TARGET + ", [Measures].[Gap],\n"
                + "  [Measures].[Target Products]} on 0\n"
                + "from [Sales and Targets] where " + slicer);
            assertFalse(slicer, result.getCell(new int[] {0}).isNull());
            for (int i = 1; i < 4; i++) {
                assertTrue(
                    slicer + i, result.getCell(new int[] {i}).isUndefined());
            }
        }
    }

    /** An aggregate over the slicer does not depend on what was read before. */
    public void testReasonInSlicer() {
        final Result result = getTestContext().executeQuery(
            "with member [Measures].[Before] as\n"
            + "  [Measures].[Least Units] - " + TARGET + "\n"
            + "member [Measures].[After] as\n"
            + "  " + TARGET + " - [Measures].[Least Units]\n"
            + "select {" + TARGET + ", [Measures].[Before], [Measures].[After]} on 0\n"
            + "from [Sales and Targets] where " + EMPTY_MONTH + ".Children");
        assertEquals(
            Undefined.UNKNOWN,
            result.getCell(new int[] {0}).getUndefined());
        for (int i = 1; i < 3; i++) {
            assertEquals(
                Undefined.NO_VALUE,
                result.getCell(new int[] {i}).getUndefined());
        }
    }

    /** Contains June for certain, and may contain the days. */
    private static final String UNCERTAIN_SLICER =
        "Filter({" + BAKING_DAY + ", " + OTHER_DAY + ", " + MONTH + "}, "
        + TARGET + " > 5)";

    /**
     * If it is not known which members the slicer contains, then nothing is
     * evaluated: neither what reads a measure, nor what reads the context in
     * another way, nor what does not depend on it.
     */
    public void testUncertainSlicer() {
        final String families = "[Product].[Products].[Product Family].Members";
        final String members =
            "with member [Measures].[One] as 1\n"
            + "member [Measures].[None] as 1 / 0\n"
            + "member [Measures].[Name] as"
            + " [Time].[Calendar].CurrentMember.Name\n"
            + "member [Measures].[Days] as"
            + " Count([Time].[Calendar].CurrentMember.Children)\n"
            + "set [S] as Order({" + families + "}, " + SALES + ", BDESC)\n"
            + "set [T] as Filter({" + families + "},"
            + " [Time].[Calendar].CurrentMember.Name = \"6\")\n"
            + "member [Measures].[Size] as Count([S])\n";
        final String[] axes = {
            "{" + SALES + ", [Measures].[Progress], [Measures].[One],\n"
            + " [Measures].[None], [Measures].[Size], [Measures].[Name],\n"
            + " [Measures].[Days]}",
            // does not depend on the slicer
            "{" + families + "}",
            "Filter({" + families + "},"
            + " [Time].[Calendar].CurrentMember.Name = \"6\")",
            "[S]", "[T]",
            "Crossjoin({" + families + "}, {[Measures].[Days]})"};
        for (String axis : axes) {
            for (String nonEmpty : new String[] {"", "non empty "}) {
                final String select =
                    members + "select " + nonEmpty + axis + " on 0,\n"
                    + " " + nonEmpty + "{[Customer].[Gender].Members} on 1\n"
                    + "from [Sales and Targets] where ";
                Result result = getTestContext().executeQuery(
                    select + UNCERTAIN_SLICER);
                assertUncertainSlicer(select, result, "6");
                assertUncertain(select, result.getAxes(), 2);
                // Whereas nothing changes if the slicer is certain.
                result = getTestContext().executeQuery(
                    select + "Filter({" + MONTH + "}, " + TARGET + " > 5)");
                assertFalse(select, result.getSlicerAxis().isUncertain());
                for (Axis a : result.getAxes()) {
                    assertFalse(select, a.isUncertain());
                    assertFalse(select, a.getPositions().isEmpty());
                }
            }
        }

        // none, one or two members for certain
        final String select = "select " + axes[0] + " on 0\n"
            + "from [Sales and Targets] where ";
        final String july = "[Time].[Calendar].[1997].[Q3].[7]";
        final String[][] slicers = {
            {"{" + BAKING_DAY + "}"},
            {"{" + BAKING_DAY + ", " + MONTH + "}", "6"},
            {"{" + MONTH + ", " + july + ", " + BAKING_DAY + "}", "6", "7"}};
        for (String[] slicer : slicers) {
            final Result result = getTestContext().executeQuery(
                members + select
                + "Filter(" + slicer[0] + ", " + TARGET + " > 5)");
            assertUncertainSlicer(
                slicer[0], result,
                Arrays.copyOfRange(slicer, 1, slicer.length));
            assertUncertain(slicer[0], result.getAxes(), 1);
        }

        // a measure in the slicer
        final Result measure = getTestContext().executeQuery(
            "with member [Measures].[M] as 1\n"
            + "select Filter({" + families + "},"
            + " [Measures].CurrentMember.Name = \"M\") on 0\n"
            + "from [Sales and Targets]\n"
            + "where " + UNCERTAIN_SLICER + " * {[Measures].[M]}");
        assertUncertainSlicer("measure", measure, "6,M");
        assertUncertain("measure", measure.getAxes(), 1);

        // Whereas it is known that a day that has no value is not there.
        final Result result = getTestContext().executeQuery(
            members + select + "Filter(" + THREE_DAYS
            + ", [Measures].[Average Units] > 0)");
        assertFalse(result.getSlicerAxis().isUncertain());
        assertEquals(
            429,
            ((Number) result.getCell(new int[] {0}).getValue()).intValue());
        assertEquals(
            Undefined.NO_VALUE, result.getCell(new int[] {3}).getUndefined());
        assertEquals(
            3, ((Number) result.getCell(new int[] {4}).getValue()).intValue());
    }

    private static void assertUncertainSlicer(
        String message, Result result, String... names)
    {
        assertTrue(message, result.getSlicerAxis().isUncertain());
        assertEquals(
            message, Arrays.asList(names), names(result.getSlicerAxis()));
    }

    private static void assertUncertain(
        String message, Axis[] axes, int count)
    {
        assertEquals(message, count, axes.length);
        for (Axis axis : axes) {
            assertTrue(message, axis.isUncertain());
            assertEquals(message, 0, axis.getPositions().size());
        }
    }

    /**
     * Without axes, there is a cell, which is unknown. So are its properties
     * and the rows that contribute to it.
     */
    public void testUncertainSlicerWithoutAxes() {
        final String query =
            "with member [Measures].[M] as " + SALES + ",\n"
            + "  FORMAT_STRING = Iif([Time].[Calendar].CurrentMember.Name"
            + " = \"6\", \"#\", \"0\"),\n"
            + "  BACK_COLOR = 255\n"
            + "select from [Sales and Targets] where ";
        for (String slicer : new String[] {
            UNCERTAIN_SLICER,
            UNCERTAIN_SLICER + " * {" + SALES + "}",
            UNCERTAIN_SLICER + " * {[Measures].[M]}",
            // two members for certain
            "Filter({" + BAKING_DAY + ", " + MONTH
            + ", [Time].[Calendar].[1997].[Q3].[7]}, " + TARGET + " > 5)",
            // none
            "Filter({" + BAKING_DAY + "}, " + TARGET + " > 5)"})
        {
            final Result result =
                getTestContext().executeQuery(query + slicer);
            assertTrue(slicer, result.getSlicerAxis().isUncertain());
            final Cell cell = result.getCell(new int[0]);
            assertEquals(slicer, Undefined.UNKNOWN, cell.getUndefined());
            assertNull(slicer, cell.getValue());
            assertEquals(slicer, "", cell.getFormattedValue());
            for (Property property : new Property[] {
                Property.FORMAT_STRING, Property.BACK_COLOR})
            {
                assertNull(slicer, cell.getPropertyValue(property.name));
            }
            assertFalse(slicer, cell.canDrillThrough());
            assertNull(slicer, cell.getDrillThroughSQL(false));
            assertEquals(slicer, -1, cell.getDrillThroughCount());
        }

        // Whereas nothing changes if the slicer is certain.
        final Cell cell = getTestContext().executeQuery(
            query + "Filter({" + MONTH + "}, " + TARGET + " > 5)"
            + " * {[Measures].[M]}").getCell(new int[0]);
        assertEquals("21350", cell.getFormattedValue());
        assertEquals("#", cell.getPropertyValue(Property.FORMAT_STRING.name));
        assertEquals(
            "255",
            String.valueOf(cell.getPropertyValue(Property.BACK_COLOR.name)));
        assertTrue(cell.canDrillThrough());
        assertTrue(cell.getDrillThroughCount() > 0);
    }


    // ~ Axes -----------------------------------------------------------------

    /**
     * An axis only has the members that belong there for certain, and tells if
     * there might be others.
     */
    public void testUncertainAxis() {
        final String set = "{" + MONTH + ", " + DAY + ", " + CLOSED_DAY + "}";
        final String positive = "Filter(" + set + ", " + TARGET + " > 0)";
        assertAxis(positive, true, "6");
        assertAxis("Filter(" + set + ", NOT " + TARGET + " > 0)", true);
        assertAxis(
            "Order(" + set + ", " + TARGET + ", BDESC)", true, "6", "4", "8");
        assertAxis(
            "TopCount(" + set + ", 3, " + TARGET + ")", true, "6", "4", "8");
        assertAxis("TopCount(" + set + ", 2, " + TARGET + ")", true);
        assertAxis("Head(" + positive + ")", true);
        assertAxis("Tail(" + positive + ")", true);
        assertAxis("Subset(" + positive + ", 0)", true);
        assertAxis("{" + positive + ".Item(0)}", true);
        assertAxis("Except(" + set + ", " + positive + ")", true);
        assertAxis("Except(" + positive + ", {" + DAY + "})", true, "6");
        assertAxis("Intersect(" + set + ", " + positive + ")", true, "6");
        assertAxis("{" + CLOSED_DAY + ", " + positive + "}", true, "8", "6");
        assertAxis(
            "Generate({" + MONTH + "}, " + positive + ")", true, "6");
        assertAxis(
            "Iif(" + at(TARGET, DAY) + " > 0, {" + MONTH + "}, {" + DAY + "})",
            true);
        assertAxis(
            "DrilldownLevelTop({" + MONTH + "}, 2, , " + TARGET + ")",
            true, "6");

        assertAxis("Filter(" + set + ", " + SALES + " > 0)", false, "6", "4");
        assertAxis(
            "Filter(" + set + ", [Measures].[Average Units] > 0)",
            false, "6", "4");
        assertAxis(
            "TopCount(" + set + ", 2, [Measures].[Average Units])",
            false, "4", "6");
        assertAxis("TopCount(" + set + ", 0, " + TARGET + ")", false);
        // The value of a cell says nothing about the positions.
        assertAxis(set, false, "6", "4", "8");
    }

    private void assertAxis(String set, boolean uncertain, String... names) {
        final List<String> nonEmpty =
            new ArrayList<String>(Arrays.asList(names));
        nonEmpty.remove("8"); // CLOSED_DAY
        for (String[] query : new String[][] {
            {"", set}, {"with set [S] as " + set, "[S]"}})
        {
            for (String prefix : new String[] {"", "non empty "}) {
                final String mdx =
                    query[0] + " select {" + SALES + "} on 0, " + prefix
                    + query[1] + " on 1 from [Sales and Targets]";
                final Axis axis =
                    getTestContext().executeQuery(mdx).getAxes()[1];
                assertEquals(
                    mdx,
                    prefix.isEmpty() ? Arrays.asList(names) : nonEmpty,
                    names(axis));
                assertEquals(mdx, uncertain, axis.isUncertain());
            }
        }
    }

    /**
     * A function that does not know that values may be undefined returns
     * nothing that depends on one.
     */
    public void testUncertainArguments() {
        final String x = at(TARGET, DAY) + " > 5";
        final String day1 = MONTH + ".[1]";
        final String day2 = MONTH + ".[2]";
        final String day3 = MONTH + ".[3]";
        final String days = "{" + day1 + ", " + day2 + ", " + day3 + "}";
        final String string =
            "Iif(" + x + ", \"" + day1 + "\", \"" + day2 + "\")";
        for (String set : new String[] {
            "{Iif(" + x + ", " + day1 + ", " + day2 + ")}",
            "{Iif(" + x + ", (" + day1 + ", " + WOMEN + "), ("
            + day2 + ", " + WOMEN + "))}",
            "{" + day1 + " : Iif(" + x + ", " + day2 + ", " + day3 + ")}",
            "LastPeriods(" + at(TARGET, day1) + ", " + day3 + ")",
            "Filter(Order(" + days + ", " + TARGET + ") as [A],"
            + " [A].CurrentOrdinal < 1)",
            "ToggleDrillState({" + MONTH + ", " + day1 + "}, Filter({" + MONTH
            + "}, " + at(TARGET, day1) + " > 1))",
            "VisualTotals({" + MONTH + ", Filter(" + days + ", " + TARGET
            + " > 5)})",
            "VisualTotals({" + MONTH + ", " + day1 + "}, Iif(" + x
            + ", \"a\", \"b\"))",
            "{StrToMember(" + string + ")}",
            "StrToSet(\"{\" || " + string + " || \"}\", [Time].[Calendar])",
            "Filter(" + days + ", \"a\" MATCHES Iif(" + x
            + ", \"a\", \"b\"))",
            "Filter(" + days + ", [Time].[Calendar].CurrentMember.Properties("
            + "Iif(" + x + ", \"Caption\", \"Name\")) = \"1\")"})
        {
            assertAxis(set, true);
            assertUnknown("Count(" + set + ")");
            assertUnknown("Sum(" + set + ", " + SALES + ")");
        }
        assertUnknown(
            at(SALES, "StrToMember(" + string + ")"));
        assertUnknown(
            "Aggregate(VisualTotals({" + MONTH + ", Filter(" + days + ", "
            + TARGET + " > 5)}), " + SALES + ")");

        // An exception that has another cause remains an error.
        final Cell cell = getTestContext().executeExprRaw(
            "Iif(" + x + " AND \"a\" MATCHES \"[\", 1, 2)");
        assertTrue(cell.isError());
    }

    /**
     * Whether a row is empty depends on whether there are facts, not on whether
     * its cells are defined.
     */
    public void testNonEmptyUndefined() {
        final String days =
            "{" + BAKING_DAY + ", " + CLOSED_DAY + ", " + OTHER_DAY + "}";
        final String[][] tests = {
            // reads sales, which are known by day
            {"[Measures].[Gap]", "6", "1", "24"},
            {"[Measures].[Average Units]", "6", "1", "24"},
            // No fact is attached to a day.
            {TARGET, "6"},
            {TARGET + ", " + SALES, "6", "1", "24"},
        };
        for (String[] test : tests) {
            final Axis axis = getTestContext().executeQuery(
                "select {" + test[0] + "} on 0,\n"
                + " non empty {" + MONTH + ", " + days + "} on 1\n"
                + "from [Sales and Targets]").getAxes()[1];
            assertEquals(
                test[0],
                Arrays.asList(test).subList(1, test.length),
                names(axis));
            assertFalse(test[0], axis.isUncertain());
        }
        assertValue(
            "Count(NonEmptyCrossJoin(" + days + ", {" + TARGET + "}))", "0");
        assertValue(
            "Count(NonEmptyCrossJoin(" + days + ", {[Measures].[Gap]}))", "2");

        // The formula reads other facts if the condition is false.
        final String choice =
            "with member [Measures].[Choice] as Iif(" + at(TARGET, DAY)
            + " > 5, " + SALES + ", " + at(SALES, EMPTY_MONTH) + ")\n";
        Axis axis = getTestContext().executeQuery(
            choice + "select {[Measures].[Choice]} on 0,\n"
            + " non empty " + days + " on 1\n"
            + "from [Sales and Targets]").getAxes()[1];
        assertEquals(Collections.emptyList(), names(axis));
        assertTrue(axis.isUncertain());

        // It is not known which facts belong to the slicer.
        for (String measure : new String[] {SALES, TARGET}) {
            axis = getTestContext().executeQuery(
                "select {" + measure + "} on 0,\n"
                + " non empty [Product].[Products].[Product Family].Members"
                + " on 1\n"
                + "from [Sales and Targets]\n"
                + "where Filter(" + days + ", " + TARGET + " > 5)")
                .getAxes()[1];
            assertEquals(measure, Collections.emptyList(), names(axis));
            assertTrue(measure, axis.isUncertain());
        }
    }

    /**
     * No fact of the target is attached to a gender, therefore SQL is not able
     * to restrict the children of a member to those that have facts.
     */
    public void testNonEmptyChildrenOfUnrelatedDimension() {
        for (String measures : new String[] {TARGET, TARGET + ", " + SALES}) {
            final Axis axis = getTestContext().executeQuery(
                "select {" + measures + "} on 0,\n"
                + " non empty [Customer].[Gender].[All Gender].Children on 1\n"
                + "from [Sales and Targets]").getAxes()[1];
            assertEquals(
                measures,
                measures.equals(TARGET)
                    ? Collections.emptyList()
                    : Arrays.asList("F", "M"),
                names(axis));
            assertFalse(measures, axis.isUncertain());
        }
    }

    /** An error says nothing about facts; so a row stays if there are any. */
    public void testNonEmptyError() {
        final Result result = getFailTestContext().executeQuery(
            "with member [Measures].[A] as Iif(" + SALES + " + "
            + at(SALES, CLOSED_DAY) + " / 100 < 0, 1, Fail(1, \"error\"))\n"
            + "select {[Measures].[A]} on 0,\n"
            + " non empty {" + BAKING_DAY + ", " + CLOSED_DAY + ", "
            + OTHER_DAY + "} on 1\n"
            + "from [Sales and Targets]");
        assertEquals(Arrays.asList("1", "24"), names(result.getAxes()[1]));
        for (int row = 0; row < 2; row++) {
            assertTrue(result.getCell(new int[] {0, row}).isError());
        }
    }

    /** Conditions have their values loaded together, as many as possible. */
    public void testLoading() {
        final int count = 12;
        final StringBuilder choice = new StringBuilder("case");
        final StringBuilder nested = new StringBuilder();
        for (int i = 1; i <= count; i++) {
            final String condition =
                at(SALES, day(i)) + " / " + at(SALES, day(i + 1)) + " > 1000";
            choice.append(" when ").append(condition).append(" then ")
                .append(i);
            nested.append("Iif(").append(condition).append(", ").append(i)
                .append(", ");
        }
        choice.append(" else 99 end");
        nested.append("99").append(String.join("", Collections.nCopies(
            count, ")")));
        for (String expression : new String[] {
            choice.toString(), nested.toString()})
        {
            for (String query : new String[] {
                "with member [Measures].[M] as " + expression
                + " select {[Measures].[M]} on 0",
                "with set [S] as Filter({" + DAY + "}, " + expression
                + " > 1) select [S] on 0"})
            {
                final int[] counts = new int[2];
                for (int i = 0; i < 2; i++) {
                    propSaver.set(
                        propSaver.props.DistinguishUndefinedCells, i == 1);
                    counts[i] = countSql(query + " from [Sales and Targets]");
                }
                assertEquals(query, counts[0], counts[1]);
            }
        }
    }

    /**
     * If the first condition is unknown, the second one is read, for all days
     * at once. The query would otherwise fail, because it takes too many passes.
     */
    public void testLoadingAfterUnknownCondition() {
        getTestContext().flushSchemaCache();
        assertUnknown(
            "Max(" + MONTH + ".Children, Iif([Measures].[Target] > 5 AND "
            + SALES + " > 5, 1, 0))");
    }

    /** Number of SQL queries that load cells, if there are none in cache. */
    private int countSql(String mdx) {
        final TestContext context = getTestContext();
        context.flushSchemaCache();
        final int[] count = {0};
        RolapUtil.setHook(
            new RolapUtil.ExecuteQueryHook() {
                public synchronized void onExecuteQuery(String sql) {
                    if (sql.contains("sales_fact_1997")) {
                        ++count[0];
                    }
                }
            });
        try {
            context.executeQuery(mdx);
        } finally {
            RolapUtil.setHook(null);
        }
        return count[0];
    }

    /**
     * NON EMPTY removes rows once they are ranked: the days without facts take
     * part in the ranking.
     */
    public void testNonEmptyRanking() {
        final List<String> descending =
            join(POSITIVE_BALANCE, EMPTY_BALANCE, NEGATIVE_BALANCE);
        final Object[][] tests = {
            {
                "TopCount(" + JUNE + ", 25, " + BALANCE + ")",
                descending.subList(0, 25)
            }, {
                "BottomCount(" + JUNE + ", 8, " + BALANCE + ")",
                ASCENDING_BALANCE.subList(0, 8)
            }, {
                "TopCount(" + JUNE + ", 9)",
                Arrays.asList("1", "2", "3", "4", "5", "6", "7", "8", "9")
            }, {
                "Generate({" + MONTH + "}, TopCount("
                + "[Time].[Calendar].CurrentMember.Children, 25, " + BALANCE
                + "))",
                descending.subList(0, 25)
            }};
        for (boolean enable : new boolean[] {false, true}) {
            setNative(enable);
            for (Object[] test : tests) {
                final List<String> expected = new ArrayList<String>();
                for (Object name : (List<?>) test[1]) {
                    if (!EMPTY_BALANCE.contains(name)) {
                        expected.add((String) name);
                    }
                }
                for (String query : new String[] {
                    "select {" + SALES + "} on 0, non empty " + test[0]
                    + " on 1",
                    "with set [S] as " + test[0]
                    + " select {" + SALES + "} on 0, non empty [S] on 1"})
                {
                    assertEquals(
                        query,
                        expected,
                        names(
                            getTestContext().executeQuery(
                                query + " from [Sales and Targets]")
                                .getAxes()[1]));
                }
            }
        }
    }

    /** All functions that rank a list do so before NON EMPTY removes rows. */
    public void testNonEmptyRankingFunctions() {
        for (String function : new String[] {
            "TopCount", "BottomCount", "TopSum", "BottomSum", "TopPercent",
            "BottomPercent"})
        {
            for (int n : new int[] {8, 25, 50}) {
                final String set =
                    function + "(" + JUNE + ", " + n + ", " + BALANCE + " + 1)";
                final List<List<String>> names = new ArrayList<List<String>>();
                for (String axis : new String[] {
                    "Filter(" + set + ", " + SALES + " > 0)",
                    "non empty " + set})
                {
                    names.add(
                        names(
                            getTestContext().executeQuery(
                                "select {" + SALES + "} on 0, " + axis
                                + " on 1 from [Sales and Targets] "
                                + "where [Product].[Products].[Drink].[Dairy]")
                                .getAxes()[1]));
                }
                assertEquals(set, names.get(0), names.get(1));
            }
        }
    }

    /**
     * If values add up to zero, there are no percentages: the highest or lowest
     * element is returned, whether it has facts or not.
     */
    public void testPercentOfZero() {
        final String days = "{" + day(1) + ", " + day(8) + ", " + day(24) + "}";
        final String closed =
            "{" + day(8) + ", " + day(9) + ", " + day(13) + "}";
        final String oneOpen =
            "{" + day(8) + ", " + day(24) + ", " + day(9) + "}";
        final String zero = SALES + " - " + SALES;
        // -1, 0, 1
        final String balanced =
            "Rank([Time].[Calendar].CurrentMember, " + days + ") - 2";
        // no value for day 8, zero for others
        final String noValue = SALES + " / " + SALES + " - 1";
        final String unknown =
            "Iif([Time].[Calendar].CurrentMember.Name = \"8\", " + TARGET
            + ", 0)";
        for (boolean inSql : new boolean[] {false, true}) {
            setNative(inSql);
            for (String percent : new String[] {"1", "50", "100"}) {
                assertPercent(closed, percent, SALES, "8", "8");
                assertPercent(closed, percent, zero, "8", "8");
                assertPercent(days, percent, zero, "1", "1");
                assertPercent(days, percent, balanced, "24", "1");
                assertPercent(closed, percent, noValue, "8", "8");
                assertPercent(
                    "{" + day(8) + ", " + day(24) + "}", percent, noValue,
                    "24", "24");
                // any day might be the one whose value is unknown
                for (String key : new String[] {unknown, TARGET}) {
                    assertAxis(
                        "TopPercent(" + days + ", " + percent + ", " + key
                        + ")",
                        true);
                    assertAxis(
                        "BottomPercent(" + days + ", " + percent + ", " + key
                        + ")",
                        true);
                }
            }
            // the total is not zero
            assertPercent(oneOpen, "1", SALES, "24", "8, 9, 24");
            assertPercent(closed, "0", SALES, "", "");
        }
        // As before if the property is not set: an empty value is a tiny
        // number, and 0 / 0 is less than any percentage.
        propSaver.set(propSaver.props.DistinguishUndefinedCells, false);
        assertPercent(closed, "1", SALES, "8", "8");
        assertPercent(closed, "50", SALES, "8, 9", "8, 9");
        assertPercent(
            "{" + day(1) + ", " + day(24) + "}", "1", zero, "1, 24", "1, 24");
    }

    /** Checks TopPercent and BottomPercent, with and without NON EMPTY. */
    private void assertPercent(
        String set, String percent, String key, String top, String bottom)
    {
        for (String function : new String[] {"TopPercent", "BottomPercent"}) {
            final String call =
                function + "(" + set + ", " + percent + ", " + key + ")";
            final String expected =
                function.equals("TopPercent") ? top : bottom;
            assertEquals(call, "[" + expected + "]", names(call).toString());
            final List<List<String>> names = new ArrayList<List<String>>();
            for (String axis : new String[] {
                "Filter(" + call + ", " + SALES + " > 0)", "non empty " + call})
            {
                final Axis rows = getTestContext().executeQuery(
                    "select {" + SALES + "} on 0, " + axis
                    + " on 1 from [Sales and Targets]").getAxes()[1];
                assertFalse(call, rows.isUncertain());
                names.add(names(rows));
            }
            assertEquals(call, names.get(0), names.get(1));
        }
    }

    /**
     * Whether a row has data depends on the facts of its members, wherever they
     * come from.
     */
    public void testNonEmptyRatioOfCalculatedMembers() {
        final String with =
            "with member [Customer].[Gender].[Both] as"
            + " Aggregate({[Customer].[Gender].[F], [Customer].[Gender].[M]})\n"
            + "member [Time].[Calendar].[Two] as"
            + " Aggregate({" + CLOSED_DAY + ", " + OTHER_DAY + "})\n"
            + "member [Time].[Calendar].[Closed] as"
            + " Aggregate({" + CLOSED_DAY + ", " + day(9) + "})\n";
        final String[] slicers = {
            "", " where [Customer].[Gender].[Both]",
            " where {[Customer].[Gender].[F], [Customer].[Gender].[M]}"};
        for (String measure
            : new String[] {RATE, "[Measures].[Progress]"})
        {
            for (String slicer : slicers) {
                assertEquals(
                    measure + slicer,
                    Arrays.asList("1", "24"),
                    names(
                        getTestContext().executeQuery(
                            with + "select {" + measure + "} on 0, non empty "
                            + THREE_DAYS + " on 1 from [Sales and Targets]"
                            + slicer).getAxes()[1]));
            }
            assertEquals(
                measure,
                Arrays.asList("Two", "24"),
                names(
                    getTestContext().executeQuery(
                        with + "select {" + measure + "} on 0, non empty\n"
                        + "  {[Time].[Calendar].[Two],"
                        + " [Time].[Calendar].[Closed], " + OTHER_DAY + "} on 1"
                        + " from [Sales and Targets]").getAxes()[1]));
        }
        // Each axis has its own rows: women bought nothing but on one day.
        final Result result = getTestContext().executeQuery(
            "with member [Measures].[Share] as " + SALES + " / (" + SALES
            + ", [Customer].[Gender].[All Gender], " + MONTH + ")\n"
            + "select non empty {[Customer].[Gender].[Gender].Members} on 0,\n"
            + "  non empty " + THREE_DAYS + " on 1\n"
            + "from [Sales and Targets] where [Measures].[Share]");
        assertEquals(Arrays.asList("F", "M"), names(result.getAxes()[0]));
        assertEquals(Arrays.asList("1", "24"), names(result.getAxes()[1]));
    }

    // ~ Unrelated dimensions -------------------------------------------------

    /** The author of the schema may say that unrelated dimensions do not
     * matter. This has the same effect as before. */
    public void testIgnoreUnrelatedDimensions() {
        final TestContext context =
            getTestContext("ignoreUnrelatedDimensions='true'", MONTHLY);
        for (boolean ignoreMeasure : new boolean[] {false, true}) {
            propSaver.set(
                propSaver.props.IgnoreMeasureForNonJoiningDimension,
                ignoreMeasure);
            for (String expression : new String[] {
                at(TARGET, WOMEN),
                "Aggregate({[Customer].[Gender].[Gender].Members}, "
                + TARGET + ")"})
            {
                // same as if undefined cells were not distinguished
                propSaver.set(
                    propSaver.props.DistinguishUndefinedCells, false);
                final Object expected =
                    context.executeExprRaw(expression).getValue();
                propSaver.set(
                    propSaver.props.DistinguishUndefinedCells, true);
                final Cell cell = context.executeExprRaw(expression);
                assertFalse(expression, cell.isUndefined());
                assertEquals(expression, expected, cell.getValue());
            }
            // The time dimension is related, but not at this level.
            assertTrue(
                context.executeExprRaw(at(TARGET, DAY)).isUndefined());
        }
    }

    public void testIgnoreMeasureForNonJoiningDimension() {
        propSaver.set(
            propSaver.props.IgnoreMeasureForNonJoiningDimension, true);
        assertUnknown(at(TARGET, WOMEN));
        assertUnknown("Aggregate({" + WOMEN + "}, " + TARGET + ")");
        assertUnknown("Sum({" + WOMEN + "}, " + TARGET + ")");
        assertUnknown(at(TARGET, DAY));

        // Where nothing is undefined, same as if undefined cells were not
        // distinguished.
        final String expression =
            "Aggregate({[Customer].[Gender].[All Gender]}, " + TARGET + ")";
        propSaver.set(propSaver.props.DistinguishUndefinedCells, false);
        final Object expected =
            getTestContext().executeExprRaw(expression).getValue();
        propSaver.set(propSaver.props.DistinguishUndefinedCells, true);
        final Cell cell = getTestContext().executeExprRaw(expression);
        assertFalse(cell.isUndefined());
        assertEquals(expected, cell.getValue());
    }

    /** ValidMeasure moves unrelated dimensions of the context, and no other, to
     * their 'all' member. */
    public void testValidMeasure() {
        final String validMeasure = "ValidMeasure(" + TARGET + ")";
        assertSame(
            "Sum({" + WOMEN + "}, " + validMeasure + ")",
            at(TARGET, "[Customer].[Gender].[All Gender]"));
        assertUnknown("Sum({" + DAY + "}, " + validMeasure + ")");
        assertUnknown("ValidMeasure((" + TARGET + ", " + WOMEN + "))");
    }

    // ~ Native evaluation ----------------------------------------------------

    public void testNative() {
        final String days =
            "{[Time].[Calendar].[1997].[Q2].[6].Children}";
        final String[] sets = {
            "Filter({[Time].[Calendar].[Day].Members}, " + TARGET + " > 0)",
            "Filter({[Time].[Calendar].[Day].Members}, NOT " + TARGET
            + " > 0)",
            "Filter({[Customer].[Gender].[Gender].Members}, " + TARGET
            + " > 0)",
            "TopCount(Filter({[Time].[Calendar].[Month].Members}, "
            + TARGET + " > 0), 3, " + TARGET + ")",
            "TopCount({[Time].[Calendar].[Day].Members}, 3, " + TARGET + ")",
            "BottomCount({[Time].[Calendar].[Day].Members}, 3, "
            + TARGET + ")",
            "NonEmptyCrossJoin(" + days
            + ", {[Product].[Products].[Product Family].Members})",
            "Filter(Crossjoin({" + TARGET + "}, " + days
            + "), NOT IsEmpty(" + TARGET + "))",
            "Filter(" + days + ", [Measures].[Progress] < 0.1)",
            "Filter(" + days + ", " + SALES + " / 1000 < 0.1)",
            "Filter(" + days + ", 100 / " + SALES + " > 1)",
            "Filter(" + days + ", NOT 100 / " + SALES + " > 1)",
            "BottomCount(" + days + ", 6, " + SALES + " / 1000)",
            "TopCount(" + days + ", 2, 100 / " + SALES + ")",
            "BottomCount(" + days + ", 30, 100 / " + SALES + ")",
            "Filter(" + days + ", [Measures].[Least Units] < 2)",
            "BottomCount(" + days + ", 2, [Measures].[Least Units])",
            "Filter(" + days + ", " + SALES + " = 0)",
            "Filter(" + days + ", 0 = " + SALES + ")",
            "Filter(" + days + ", " + SALES + " < 60)",
            "Filter(" + days + ", " + SALES + " <= 60)",
            "Filter(" + days + ", " + SALES + " <> 50)",
            "Filter(" + days + ", " + SALES + " >= 0)",
            "Filter(" + days + ", " + SALES + " > -1)",
            "Filter(" + days + ", " + SALES + " > 60)",
            "Filter(" + days + ", NOT " + SALES + " > 60)",
            "Filter(" + days + ", NOT " + SALES + " < 60)",
            "Filter(" + days + ", NOT (" + SALES + " < 60 OR " + SALES
            + " > 300))",
            "Filter(" + days + ", " + SALES + " > 60 AND " + SALES
            + " < 300)",
            "Filter(" + days + ", " + SALES + " > 300 OR " + SALES + " < 60)",
            "Filter(" + days + ", " + SALES + " > 300 OR 1 = 1)",
            "Filter(" + days + ", IsEmpty(" + SALES + "))",
            "Filter(" + days + ", NOT IsEmpty(" + SALES + "))",
            "Filter(" + days + ", " + SALES + " = [Measures].[Sale Count])",
            "Filter(" + days + ", " + SALES
            + " - [Measures].[Sale Count] < 60)",
            "Filter(" + days + ", Iif(" + SALES + " = 0, 1, 0) = 1)",
            "TopCount(" + days + ", 12, Iif(" + SALES + " = 0, 1000, "
            + SALES + "))",
            // the product category exists on no sale row of some days
            "Filter({[Product].[Products].[Product Category].Members}, "
            + SALES + " < 200)",
            "Filter(" + days + ", " + TARGET + " > 0)",
            "Filter(" + days + ", " + TARGET + " <> 0)",
            "TopCount(" + days + ", 3, " + TARGET + ")",
            "NonEmptyCrossJoin(" + days + ", {[Customer].[Gender].Members})",
        };
        // Whether SQL or memory computes the set, and whether the axis is NON
        // EMPTY or not, the elements are the same.
        final List<String> queries = new ArrayList<String>();
        for (String set : sets) {
            queries.add("select " + set + " on 0");
            if (set.contains("Crossjoin({" + TARGET)) {
                continue;
            }
            // SQL cannot join the facts of two measure groups.
            for (String measure : set.contains(TARGET)
                ? new String[] {TARGET, "[Measures].[Target Products]"}
                : new String[] {SALES, "[Measures].[Average Units]"})
            {
                for (String prefix : new String[] {"", "non empty "}) {
                    queries.add(
                        "select {" + measure + "} on 0, " + prefix + set
                        + " on 1");
                }
            }
        }
        final Map<String, String> expected = new HashMap<String, String>();
        for (boolean inSql : new boolean[] {false, true}) {
            setNative(inSql);
            for (String query : queries) {
                final Axis[] axes = getTestContext().executeQuery(
                    query + " from [Sales and Targets]").getAxes();
                final Axis axis = axes[axes.length - 1];
                final String actual = names(axis) + ", " + axis.isUncertain();
                if (inSql) {
                    assertEquals(query, expected.get(query), actual);
                } else {
                    expected.put(query, actual);
                }
            }
        }
        assertSet(sets[0]);
        assertSet(sets[1]);
        assertSet(sets[2]);
        assertEquals(3, names(sets[3]).size());
        assertSet(sets[7]);
        assertSet(sets[8], "8", "9", "13", "24", "25", "26");
        assertSet(sets[9], "8", "9", "13", "24", "25", "26");
        assertSet(sets[10], "24");
    }

    // ~ APIs -----------------------------------------------------------------

    private static final String MDX =
        "select {" + SALES + ", " + TARGET + "} on 0,\n"
        + " {" + EMPTY_MONTH + ", " + MONTH + ", " + DAY + "} on 1\n"
        + "from [Sales and Targets]";

    /** Two undefined cells, each for its reason. */
    private static final String UNDEFINED_MDX =
        "select {" + TARGET + ", [Measures].[Average Units]} on 0,\n"
        + " {" + CLOSED_DAY + "} on 1 from [Sales and Targets]";

    private static final String UNCERTAIN_MDX =
        "select {" + SALES + "} on 0,\n"
        + " Filter(" + JUNE + ", " + TARGET + " > 0) on 1\n"
        + "from [Sales and Targets]";

    public void testOlap4j() throws SQLException {
        final CellSet cellSet = getTestContext().executeOlap4jQuery(MDX);
        final org.olap4j.Cell empty = cellSet.getCell(Arrays.asList(1, 0));
        final org.olap4j.Cell undefined = cellSet.getCell(Arrays.asList(1, 2));
        for (org.olap4j.Cell cell : new org.olap4j.Cell[] {empty, undefined}) {
            assertTrue(cell.isNull());
            assertTrue(cell.isEmpty());
            assertFalse(cell.isError());
            assertNull(cell.getValue());
        }
        assertFalse(
            ((OlapWrapper) empty).unwrap(Cell.class).isUndefined());
        assertEquals(
            Undefined.UNKNOWN,
            ((OlapWrapper) undefined).unwrap(Cell.class).getUndefined());
        assertEquals(
            Undefined.NO_VALUE,
            ((OlapWrapper) getTestContext().executeOlap4jQuery(UNDEFINED_MDX)
                .getCell(1)).unwrap(Cell.class).getUndefined());
        final List<CellSetAxis> axes =
            getTestContext().executeOlap4jQuery(UNCERTAIN_MDX).getAxes();
        for (int i = 0; i < 2; i++) {
            assertEquals(
                i == 1,
                ((OlapWrapper) axes.get(i)).unwrap(Axis.class).isUncertain());
        }
    }

    public void testXmla() throws Exception {
        final String response = executeXmla("Multidimensional", MDX);
        // 0: empty, but the server always writes the first cell;
        // 1: empty; 5: unknown.
        assertEquals(
            "<CellData>\n"
            + "<Cell CellOrdinal=\"0\">\n"
            + "<FmtValue></FmtValue>\n"
            + "<FormatString>#</FormatString>\n"
            + "</Cell>\n"
            + "<Cell CellOrdinal=\"2\">\n"
            + "<Value xsi:type=\"xsd:double\">21350</Value>\n"
            + "<FmtValue>21350</FmtValue>\n"
            + "<FormatString>#</FormatString>\n"
            + "</Cell>\n"
            + "<Cell CellOrdinal=\"3\">\n"
            + "<Value xsi:type=\"xsd:int\">17314</Value>\n"
            + "<FmtValue>17314</FmtValue>\n"
            + "<FormatString>#;-#;0;\\n\\o\\n\\e</FormatString>\n"
            + "</Cell>\n"
            + "<Cell CellOrdinal=\"4\">\n"
            + "<Value xsi:type=\"xsd:double\">851</Value>\n"
            + "<FmtValue>851</FmtValue>\n"
            + "<FormatString>#</FormatString>\n"
            + "</Cell>\n"
            + "<Cell CellOrdinal=\"5\">\n"
            + "<FormatString>#;-#;0;\\n\\o\\n\\e</FormatString>\n"
            + "</Cell>\n"
            + "</CellData>",
            getCellData(response));
    }

    public void testXmlaTabular() throws Exception {
        final String response = executeXmla("Tabular", MDX);
        assertFalse(response, response.contains("Fault"));
        // Column [Target] is absent if empty, but has no value if undefined.
        final String tag =
            "_x005b_Measures_x005d_._x005b_Target_x005d_";
        final String[] rows = response.split("<row>");
        assertEquals(response, 4, rows.length);
        assertFalse(rows[1], rows[1].contains(tag));
        assertTrue(rows[2], rows[2].contains(">17314</" + tag + ">"));
        assertTrue(rows[3], rows[3].contains("></" + tag + ">"));
    }

    public void testOlap4jUncertainSlicer() throws SQLException {
        final String from = " from [Sales and Targets] where ";
        final CellSet cellSet = getTestContext().executeOlap4jQuery(
            "select {" + SALES + "} on 0, {[Customer].[Gender].Members} on 1"
            + from + UNCERTAIN_SLICER);
        final CellSetAxis slicer = cellSet.getFilterAxis();
        assertEquals(1, slicer.getPositionCount());
        assertTrue(((OlapWrapper) slicer).unwrap(Axis.class).isUncertain());
        assertEquals(2, cellSet.getAxes().size());
        for (CellSetAxis axis : cellSet.getAxes()) {
            assertEquals(0, axis.getPositionCount());
            assertTrue(((OlapWrapper) axis).unwrap(Axis.class).isUncertain());
        }
        final org.olap4j.Cell cell =
            getTestContext().executeOlap4jQuery(
                "select" + from + UNCERTAIN_SLICER).getCell(0);
        assertTrue(cell.isNull());
        assertEquals("", cell.getFormattedValue());
        assertEquals(
            Undefined.UNKNOWN,
            ((OlapWrapper) cell).unwrap(Cell.class).getUndefined());
        // as any cell that has no drill-through
        assertNull(cell.drillThrough());
        try {
            getTestContext().getOlap4jConnection().createStatement()
                .executeQuery("drillthrough select" + from + UNCERTAIN_SLICER);
            fail("expected error");
        } catch (SQLException e) {
            assertTrue(
                e.getMessage(),
                e.getMessage().contains("Cannot do DrillThrough"));
        }
    }

    public void testXmlaUncertainSlicer() throws Exception {
        final String from = " from [Sales and Targets] where ";
        final String mdx =
            "select {" + SALES + "} on 0, {[Customer].[Gender].Members} on 1"
            + from + UNCERTAIN_SLICER;
        final String response = executeXmla("Multidimensional", mdx);
        assertFalse(response, response.contains("Fault"));
        // both axes and the slicer
        assertEquals(response, 4, response.split("<UNCERTAIN ").length);
        assertFalse(response, response.contains("<Cell "));
        final String tabular = executeXmla("Tabular", mdx);
        assertFalse(tabular, tabular.contains("Fault"));
        assertFalse(tabular, tabular.contains("<row>"));

        final String cell =
            executeXmla("Multidimensional", "select" + from + UNCERTAIN_SLICER);
        assertEquals(
            "<CellData>\n"
            + "<Cell CellOrdinal=\"0\"/>\n"
            + "</CellData>",
            getCellData(cell));
    }

    public void testXmlaUndefined() throws Exception {
        final String cells = executeXmla("Multidimensional", UNDEFINED_MDX);
        assertEquals(
            "<CellData>\n"
            + "<Cell CellOrdinal=\"0\">\n"
            + "<FormatString>#;-#;0;\\n\\o\\n\\e</FormatString>\n"
            + "</Cell>\n"
            + "<Cell CellOrdinal=\"1\">\n"
            + "<Value xsi:type=\"xsd:double\">NaN</Value>\n"
            + "<FormatString></FormatString>\n"
            + "</Cell>\n"
            + "</CellData>",
            getCellData(cells));
        final String row = executeXmla("Tabular", UNDEFINED_MDX);
        assertTrue(
            row,
            row.contains("></_x005b_Measures_x005d_._x005b_Target_x005d_>"));
        assertTrue(
            row,
            row.contains(
                ">NaN</_x005b_Measures_x005d_._x005b_Average_x0020_Units_x005d_>"));
    }

    public void testXmlaUncertain() throws Exception {
        final String response = executeXmla("Multidimensional", UNCERTAIN_MDX);
        assertFalse(response, response.contains("Fault"));
        final int axis1 = response.indexOf("<AxisInfo name=\"Axis1\">");
        assertFalse(response.substring(0, axis1).contains("UNCERTAIN"));
        assertTrue(
            response,
            response.substring(axis1, response.indexOf("</AxesInfo>"))
                .contains("<UNCERTAIN "));
        // An axis that has a member.
        final String other = executeXmla(
            "Multidimensional",
            UNCERTAIN_MDX.replace(JUNE, "{" + MONTH + ", " + DAY + "}"));
        assertFalse(other, other.contains("Fault"));
        assertTrue(other, other.contains("<UNCERTAIN "));
        final String tabular = executeXmla("Tabular", UNCERTAIN_MDX);
        assertFalse(tabular, tabular.contains("Fault"));
    }

    private static String getCellData(String response) {
        return Util.replace(
            response.substring(
                response.indexOf("<CellData>"),
                response.indexOf("</CellData>") + "</CellData>".length()),
            Util.nl, "\n").replaceAll("\n +", "\n");
    }

    private String executeXmla(String format, String mdx) throws Exception {
        final TestContext context = getTestContext();
        final XmlaHandler.ConnectionFactory server =
            (XmlaHandler.ConnectionFactory) MondrianServer.forId(null);
        final XmlaHandler handler = new XmlaHandler(
            new XmlaHandler.ConnectionFactory() {
                public OlapConnection getConnection(
                    String catalog, String schema, String role,
                    Properties props)
                    throws SQLException
                {
                    return context.getOlap4jConnection();
                }

                public Map<String, Object>
                getPreConfiguredDiscoverDatasourcesResponse()
                {
                    return null;
                }

                public XmlaHandler.Request startRequest(
                    XmlaRequest request, OlapConnection connection)
                {
                    return server.startRequest(request, connection);
                }

                public void endRequest(XmlaHandler.Request request) {
                    server.endRequest(request);
                }

                public XmlaHandler.XmlaExtra getExtra() {
                    return server.getExtra();
                }
            },
            "xmla");
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        handler.process(
            new DefaultXmlaRequest(
                XmlUtil.parseString(
                    "<Execute xmlns='urn:schemas-microsoft-com:xml-analysis'>"
                    + "<Command><Statement><![CDATA[" + mdx
                    + "]]></Statement></Command>"
                    + "<Properties><PropertyList>"
                    + "<Catalog>FoodMart</Catalog>"
                    + "<Format>" + format + "</Format>"
                    + "<Content>Data</Content>"
                    + "</PropertyList></Properties></Execute>")
                    .getDocumentElement(),
                null, null, null, null),
            new DefaultXmlaResponse(
                out, "UTF-8", Enumeration.ResponseMimeType.SOAP));
        return out.toString("UTF-8");
    }

    // ~ Schema ---------------------------------------------------------------

    /** If the foreign key references an attribute that is not the key, this is
     * the granularity. */
    public void testAttributeIsGranularity() {
        final TestContext context = super.getTestContext().insertCube(
            "<Cube name='Customer Usage Level'>\n"
            + "  <Dimensions>\n"
            + "    <Dimension source='Store'/>\n"
            + "  </Dimensions>\n"
            + "  <MeasureGroups>\n"
            + "    <MeasureGroup name='Customers' table='customer'>\n"
            + "      <Measures>\n"
            + "        <Measure name='Cars' column='num_cars_owned' aggregator='sum'/>\n"
            + "      </Measures>\n"
            + "      <DimensionLinks>\n"
            + "        <ForeignKeyLink dimension='Store' attribute='Store State' foreignKeyColumn='state_province'/>\n"
            + "      </DimensionLinks>\n"
            + "    </MeasureGroup>\n"
            + "  </MeasureGroups>\n"
            + "</Cube>");
        final Result result = context.executeQuery(
            "select {[Store].[Stores].[USA],\n"
            + "  [Store].[Stores].[USA].[OR],\n"
            + "  [Store].[Stores].[USA].[OR].[Salem]} on 0\n"
            + "from [Customer Usage Level]");
        assertFalse(result.getCell(new int[] {0}).isNull());
        assertFalse(result.getCell(new int[] {1}).isNull());
        assertTrue(result.getCell(new int[] {2}).isUndefined());
    }

    /** The foreign key may reference an alternate key of the dimension: a link
     * to the date of a day is not coarser than a link to the day. */
    public void testAttributeIsAlternateKey() {
        final Result result = super.getTestContext().executeQuery(
            "select {[Measures].[Org Salary]} on 0,\n"
            + "  {[Time].[Time].[1997], [Time].[Time].[1997].[Q1].FirstChild} on 1\n"
            + "from [HR]");
        for (int i = 0; i < 2; i++) {
            final Cell cell = result.getCell(new int[] {0, i});
            assertFalse(cell.isUndefined());
            assertFalse(cell.isNull());
        }
    }

    public void testInvalidGranularity() {
        getTestContext("", "granularityAttribute='Fortnight'")
            .assertSchemaError(
                "Invalid granularityAttribute 'Fortnight' in ForeignKeyLink. "
                + "Dimension 'Time' has no such attribute. "
                + "\\(in ForeignKeyLink\\) \\(at ${pos}\\)",
                "<ForeignKeyLink dimension='Time' foreignKeyColumn='time_id' "
                + "granularityAttribute='Fortnight'/>");
    }

    /** Dialect that has regular expressions, by means of a Java function. */
    public static class MatchingDialect extends JdbcDialectImpl {
        public MatchingDialect(java.sql.Connection connection)
            throws SQLException
        {
            super(connection);
        }

        public boolean allowsRegularExpressionInWhereClause() {
            return true;
        }

        public String generateRegularExpression(
            String source, String javaRegex)
        {
            return "\"" + UndefinedCellTest.class.getName() + ".matches\"("
                + source + ", '" + javaRegex + "')";
        }
    }

    public static boolean matches(String value, String regex) {
        return value.matches(regex);
    }

    /**
     * Function that evaluates its first argument, then fails in the way that
     * the second one tells.
     */
    public static class FailUdf implements UserDefinedFunction {
        public String getName() {
            return "Fail";
        }

        public String getDescription() {
            return "Fails";
        }

        public Syntax getSyntax() {
            return Syntax.Function;
        }

        public Type getReturnType(Type[] parameterTypes) {
            return new NumericType();
        }

        public Type[] getParameterTypes() {
            return new Type[] {new NumericType(), new StringType()};
        }

        public Object execute(Evaluator evaluator, Argument[] arguments) {
            arguments[0].evaluateScalar(evaluator);
            throw new RuntimeException(
                "Failure",
                getCause((String) arguments[1].evaluateScalar(evaluator)));
        }

        private static Exception getCause(String name) {
            switch (name) {
            case "canceled":
                return new QueryCanceledException(name);
            case "timeout":
                return new QueryTimeoutException(name);
            case "limit":
                return new ResourceLimitExceededException(name);
            case "database":
                return new SQLException(name);
            default:
                return null;
            }
        }

        public String[] getReservedWords() {
            return null;
        }
    }
}

// End UndefinedCellTest.java
