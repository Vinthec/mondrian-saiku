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
import mondrian.rolap.RolapUtil;
import mondrian.tui.XmlUtil;
import mondrian.xmla.Enumeration;
import mondrian.xmla.*;
import mondrian.xmla.impl.DefaultXmlaRequest;
import mondrian.xmla.impl.DefaultXmlaResponse;

import org.olap4j.CellSet;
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

    private static String cube(String targetGroup, String targetTimeLink) {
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

    protected void setUp() throws Exception {
        super.setUp();
        propSaver.set(propSaver.props.DistinguishUndefinedCells, true);
    }

    public TestContext getTestContext() {
        return getTestContext("", MONTHLY);
    }

    private TestContext getTestContext(String targetGroup, String timeLink) {
        return super.getTestContext()
            .insertCalculatedColumnDef("sales_fact_1997", COLUMNS)
            .insertCube(cube(targetGroup, timeLink))
            .withCube("Sales and Targets");
    }

    private static String at(String measure, String... members) {
        final StringBuilder buf = new StringBuilder("(").append(measure);
        for (String member : members) {
            buf.append(", ").append(member);
        }
        return buf.append(")").toString();
    }

    private void assertUndefined(String expression) {
        final Cell cell = getTestContext().executeExprRaw(expression);
        assertTrue(expression + ": " + cell.getValue(), cell.isUndefined());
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
            assertEquals(set, expected, names(set));
        } finally {
            RolapUtil.setHook(null);
        }
        assertEquals(set + having, inSql, !having.isEmpty());
    }

    private List<String> names(String set) {
        final Axis axis = getTestContext().executeAxis(set);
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
        assertUndefined(at(TARGET, DAY));
        assertUndefined(at(TARGET, WEEK));
        assertUndefined(at(TARGET, WEEK + ".FirstChild"));
        assertUndefined(at(TARGET, "[Time].[Day Name].[Monday]"));
        assertUndefined(at(TARGET, WOMEN));
        assertUndefined(at(TARGET, MONTH, WOMEN));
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
                    assertUndefined(numerator + " / " + denominator);
                }
            }
            assertUndefined("1 + 5 / " + zero);
            assertUndefined("Iif(5 / " + zero + " > 0, 1, 2)");
            assertUndefined("Iif(NOT 5 / " + zero + " > 0, 1, 2)");
            assertValue("CoalesceEmpty(5 / " + zero + ", 7)", "7");
            assertValue("Iif(" + zero + " = 0, 7, 5 / " + zero + ")", "7");

            // An empty numerator counts as zero.
            assertValue(empty + " / 1000", "0");
            assertValue(empty + " / " + at(SALES, DAY), "0");
            assertValue("Iif(IsEmpty(" + empty + " / 1000), 1, 2)", "2");
            assertValue(zero + " / 1000", "0");
            assertUndefined(at(TARGET, DAY) + " / 1000");
        }
    }

    public void testRateAndAverage() {
        assertSame(at(RATE, BAKING_DAY), "26 / 379");
        assertValue(at(RATE, OTHER_DAY), "0");
        assertUndefined(at(RATE, CLOSED_DAY));
        // The day without baking goods weighs in the average.
        assertSame(
            "Avg({" + BAKING_DAY + ", " + OTHER_DAY + "}, " + RATE + ")",
            "26 / 379 / 2");
        assertUndefined("Avg(" + THREE_DAYS + ", " + RATE + ")");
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
        }
        // The aggregate must be evaluated before the ratio.
        propSaver.set(
            propSaver.props.SolveOrderMode, SolveOrderMode.SCOPED.name());
        assertRate(visualTotals, null);
        assertRate(
            member + "Aggregate(" + THREE_DAYS + "), solve_order = 10 "
            + memberRow,
            null);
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
        final String day = "{" + CLOSED_DAY + "}";
        final String none = "Filter({" + DAY + "}, 1 = 0)";
        for (String set : new String[] {day, none}) {
            for (String function : new String[] {
                "Avg", "Min", "Max", "Median", "Stdev", "StdevP", "Var",
                "VarP", "LinRegSlope", "LinRegR2"})
            {
                assertUndefined(function + "(" + set + ", " + SALES + ")");
            }
            assertUndefined("Percentile(" + set + ", " + SALES + ", 25)");
            assertUndefined(
                "Correlation(" + set + ", " + SALES + ", " + SALES + ")");
            assertUndefined(
                "Covariance(" + set + ", " + SALES + ", " + SALES + ")");
            for (String measure : new String[] {"Average", "Least", "Most"}) {
                assertUndefined(
                    "Aggregate(" + set + ", [Measures].[" + measure
                    + " Units])");
            }
            assertEmpty("Sum(" + set + ", " + SALES + ")");
            assertEmpty("Aggregate(" + set + ", " + SALES + ")");
        }
        assertValue("Count(" + none + ")", "0");
        // too few values
        final String one = "{" + DAY + "}";
        assertUndefined("Stdev(" + one + ", " + SALES + ")");
        assertUndefined("LinRegVariance(" + one + ", " + SALES + ")");
        assertUndefined("LinRegR2(" + one + ", " + SALES + ")");
        assertValue("StdevP(" + one + ", " + SALES + ")", "0");
        // An empty value among others is ignored.
        assertValue("Min(" + THREE_DAYS + ", " + SALES + ")", "50");
        assertValue("Max(" + THREE_DAYS + ", " + SALES + ")", "379");
    }

    public void testStoredAggregateOfNothing() {
        for (String measure : new String[] {
            "[Measures].[Average Units]",
            "[Measures].[Least Units]",
            "[Measures].[Most Units]"})
        {
            assertUndefined(at(measure, CLOSED_DAY));
            assertUndefined(at(measure, EMPTY_MONTH));
            assertUndefined("1 + " + at(measure, CLOSED_DAY));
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
            assertUndefined(expression);
            assertUndefined("Iif(" + expression + " > 0, 1, 2)");
            assertUndefined("Iif(" + expression + " <= 0, 1, 2)");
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
        final String undefined = at(TARGET, DAY);
        for (String expression : new String[] {
            "Mod(4, " + empty + ")", "Mod(" + empty + ", " + empty + ")",
            "Mod(4, NULL)", "Mod(4, Abs(" + empty + "))",
            "Log(" + empty + ")", "Log(Abs(" + empty + "))",
            "Power(" + empty + ", -1)",
            // an undefined argument prevails, wherever it is
            "Mod(" + empty + ", " + undefined + ")",
            "Mod(" + undefined + ", " + empty + ")",
            "Power(" + empty + ", " + undefined + ")"})
        {
            assertUndefined(expression);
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
            // Same as when undefined cells are not distinguished.
            {"[Measures].[Progress] + 1", "1", "8", "24"},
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
                if (expected.size() == 3 && !rows.equals(THREE_DAYS)) {
                    // A crossjoin keeps only the tuples that have facts.
                    continue;
                }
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
        assertUndefined(s + " + " + x);
        assertUndefined(s + " - " + x);
        assertUndefined(x + " - " + s);
        assertUndefined(s + " * " + x);
        assertUndefined(s + " / " + x);
        assertUndefined(x + " / " + s);
        assertUndefined("- " + x);
        assertUndefined("0 * " + x);
        assertUndefined("Abs(" + x + ")");
        assertUndefined("Int(" + x + ")");
        assertUndefined("Format(" + x + ", \"0\")");
        assertUndefined("\"a\" || Cast(" + x + " as String)");
        assertUndefined("(" + s + " - " + x + ") * 100 + 1");
        // calculated measure, defined in schema
        assertUndefined(at("[Measures].[Gap]", DAY));
        assertUndefined(at("[Measures].[Gap]", WOMEN));
        assertSame(
            at("[Measures].[Gap]", MONTH),
            at(SALES, MONTH) + " - " + at(TARGET, MONTH));
        // measure that is not known until the expression is evaluated
        assertUndefined(
            "(StrToMember(\"[Measures].[Tar\" || \"get]\"), " + DAY + ")");
        assertUndefined(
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
            assertUndefined(function + "(" + days + ", " + TARGET + ")");
            assertUndefined(function + "(" + mixed + ", " + TARGET + ")");
        }
        assertSame(
            "Sum(" + months + ", " + TARGET + ")",
            at(TARGET, "[Time].[Calendar].[1997].[Q2]"));
        assertSame(
            "Aggregate(" + months + ", " + TARGET + ")",
            at(TARGET, "[Time].[Calendar].[1997].[Q2]"));
        // distinct count
        assertUndefined(
            "Aggregate(" + mixed + ", [Measures].[Target Products])");
        assertUndefined(
            "Aggregate({[Customer].[Gender].Members},"
            + " [Measures].[Target Products])");
        // all days of the month, but not the month
        for (String measure
            : new String[] {TARGET, "[Measures].[Target Products]"})
        {
            assertUndefined(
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
            assertUndefined("Iif(" + condition + ", 1, 2)");
            assertUndefined("Case When " + condition + " Then 1 Else 2 End");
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
        assertUndefined("Iif(1 = 0, 1, " + x + ")");
        assertUndefined("Case " + x + " + 0 When 0 Then 1 Else 2 End");
        assertValue("Iif(" + DAY + " IS NULL, 1, 2)", "2");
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
                assertUndefined(
                    "Iif(" + undefined + " " + operator + " " + other
                    + ", 1, 2)");
                assertUndefined(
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
        assertUndefined(undefined);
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
        assertUndefined("CASE " + undefined + " WHEN 0 THEN 1 ELSE 2 END");
        assertUndefined("CASE 0 WHEN " + undefined + " THEN 1 ELSE 2 END");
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
        assertSet("Filter(" + set + ", IsEmpty(" + TARGET + "))", "4");
        // Filtering on an undefined value does not make the result undefined.
        assertValue("Count(Filter(" + set + ", " + TARGET + " > 0))", "1");
        assertSame(
            "Sum(Filter(" + set + ", " + TARGET + " > 0), " + SALES + ")",
            at(SALES, MONTH));
    }

    public void testEmptiness() {
        final String x = at(TARGET, DAY);
        assertValue("Iif(IsEmpty(" + x + "), 1, 2)", "1");
        assertValue("Iif(" + x + " IS EMPTY, 1, 2)", "1");
        assertValue("Iif(NOT IsEmpty(" + x + "), 1, 2)", "2");
        assertValue("Iif(IsEmpty(" + x + " + 1), 1, 2)", "1");
        assertValue("CoalesceEmpty(" + x + ", 5)", "5");
        assertValue("CoalesceEmpty(" + x + ", 5) + 1", "6");
        assertUndefined("CoalesceEmpty(" + x + ")");
        assertUndefined("CoalesceEmpty(" + x + ", " + x + ")");
        assertEmpty("CoalesceEmpty(" + x + ", " + at(SALES, EMPTY_MONTH) + ")");
        // An undefined value elsewhere in the expression still counts.
        assertUndefined(x + " + CoalesceEmpty(" + x + ", 5)");
        assertUndefined("Iif(IsEmpty(" + x + "), " + x + ", 5)");
        final String set = "{" + MONTH + ", " + DAY + "}";
        assertValue(
            "Count(Crossjoin({" + TARGET + "}, " + set + "), EXCLUDEEMPTY)",
            "1");
        assertValue(
            "Count(Crossjoin({" + TARGET + "}, " + set + "), INCLUDEEMPTY)",
            "2");
        assertSame(
            at(SALES, "LastNonEmpty(" + set + ", " + TARGET + ")"),
            at(SALES, MONTH));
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
        assertSet("TopCount(" + set + ", 3, " + big + ")", "7", "6", "12");
        assertSet("BottomCount(" + set + ", 3, " + big + ")", "12", "6", "7");
        assertSet("TopSum(" + set + ", 3, " + big + ")", "7", "6");
        assertSet("TopPercent(" + set + ", 60, " + big + ")", "7");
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
            "All Products,12", "All Products,6", "All Products,7");
        // hierarchical order: members of the same parent
        final String genders = "{[Customer].[Gender].[Gender].Members}";
        assertSet("Order(" + genders + ", " + TARGET + ", ASC)", "F", "M");
        assertSet("Order(" + genders + ", " + TARGET + ", DESC)", "F", "M");
    }

    public void testRank() {
        final String set = "{" + DAY + ", " + MONTH + "}";
        assertValue("Rank(" + MONTH + ", " + set + ", " + TARGET + ")", "1");
        assertUndefined("Rank(" + DAY + ", " + set + ", " + TARGET + ")");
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
            assertFalse(result.getCell(new int[] {2, i}).isUndefined());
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
        assertUndefined(at(TARGET, WOMEN));
        assertUndefined("Aggregate({" + WOMEN + "}, " + TARGET + ")");
        assertUndefined("Sum({" + WOMEN + "}, " + TARGET + ")");
        assertUndefined(at(TARGET, DAY));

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
        assertUndefined("Sum({" + DAY + "}, " + validMeasure + ")");
        assertUndefined("ValidMeasure((" + TARGET + ", " + WOMEN + "))");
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
        for (String set : sets) {
            setNative(false);
            final List<String> expected = names(set);
            setNative(true);
            assertEquals(set, expected, names(set));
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
        assertTrue(
            ((OlapWrapper) undefined).unwrap(Cell.class).isUndefined());
    }

    public void testXmla() throws Exception {
        final String response = executeXmla("Multidimensional", MDX);
        // 0: empty, but the server always writes the first cell;
        // 1: empty; 5: undefined.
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
            Util.replace(
                response.substring(
                    response.indexOf("<CellData>"),
                    response.indexOf("</CellData>") + "</CellData>".length()),
                Util.nl, "\n").replaceAll("\n +", "\n"));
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
}

// End UndefinedCellTest.java
