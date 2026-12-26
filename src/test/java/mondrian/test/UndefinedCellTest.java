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
 * it has no meaning. See
 * {@link mondrian.olap.MondrianProperties#DistinguishUndefinedCells}.
 *
 * <p>In the cube of this test, [Unit Sales] is known by day and by customer,
 * whereas [Target] is known by month, and not by customer.
 */
public class UndefinedCellTest extends FoodMartTestCase {

    private static final String SALES = "[Measures].[Unit Sales]";
    private static final String TARGET = "[Measures].[Target]";

    /** The month that contains {@link #DAY}. */
    private static final String MONTH = "[Time].[Calendar].[1997].[Q2].[6]";
    private static final String DAY = MONTH + ".[4]";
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
            + "  </CalculatedMembers>\n"
            + "</Cube>\n";
    }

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
            "Iif([Time].[Calendar].CurrentMember.Name = \"7\", 2, 1) * "
            + TARGET + " / " + TARGET;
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
        };
        for (String set : sets) {
            propSaver.set(propSaver.props.EnableNativeFilter, false);
            propSaver.set(propSaver.props.EnableNativeTopCount, false);
            propSaver.set(propSaver.props.EnableNativeCrossJoin, false);
            propSaver.set(propSaver.props.EnableNativeNonEmpty, false);
            final List<String> expected = names(set);
            propSaver.set(propSaver.props.EnableNativeFilter, true);
            propSaver.set(propSaver.props.EnableNativeTopCount, true);
            propSaver.set(propSaver.props.EnableNativeCrossJoin, true);
            propSaver.set(propSaver.props.EnableNativeNonEmpty, true);
            assertEquals(set, expected, names(set));
        }
        assertSet(sets[0]);
        assertSet(sets[1]);
        assertSet(sets[2]);
        assertEquals(3, names(sets[3]).size());
        assertSet(sets[7]);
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
