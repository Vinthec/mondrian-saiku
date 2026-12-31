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

/**
 * Tests formulas for several members at once: in {@code Aggregate}, a visual
 * total or a slicer. The formula is computed from the totals of its measures.
 */
public class AggregatedSetTest extends FoodMartTestCase {
    private static final String DRINK = "[Product].[Products].[Drink]";
    private static final String FOOD = "[Product].[Products].[Food]";
    private static final String ALL = "[Product].[Products].[All Products]";
    private static final String UNITS = "[Measures].[Unit Sales]";
    private static final String GROUP = "[Product].[Products].[Group]";
    private static final String USA = "[Store].[Stores].[USA]";
    private static final String CA = USA + ".[CA]";
    private static final String OR = USA + ".[OR]";
    private static final String WOMEN_DRINK_MEN_EAT =
        "{(" + DRINK + ", [Customer].[Gender].[F]),"
        + " (" + FOOD + ", [Customer].[Gender].[M])}";

    /** Sales divided by units. */
    private static final String PRICE = "[Measures].[Store Sales] / " + UNITS;
    /** Share of the units of all products. */
    private static final String SHARE =
        UNITS + " / (" + UNITS + ", " + ALL + ")";
    /** Half of the price. */
    private static final String FORMULA_OF_FORMULA =
        "[Measures].[Price] / 2";
    private static final String UNITS_OF_CLIENT =
        UNITS + " / [Measures].[Customer Count]";

    /**
     * The price of drinks and food is neither the sum of two prices, 4.12, nor
     * their average.
     */
    public void testRatio() {
        // (48,836.21 + 409,035.59) / (24,597 + 191,940)
        assertGroup(PRICE, "{" + DRINK + ", " + FOOD + "}", "2.1145");
    }

    /** The product that the formula names replaces the group. */
    public void testShare() {
        // (24,597 + 191,940) / 266,773
        assertGroup(SHARE, "{" + DRINK + ", " + FOOD + "}", "0.8117");
    }

    public void testFormulaOfFormula() {
        assertGroup(
            FORMULA_OF_FORMULA, "{" + DRINK + ", " + FOOD + "}", "1.0573");
    }

    /** A client who buys drinks and food is one client. */
    public void testDistinctCount() {
        // 216,537 / 5,549
        assertGroup(
            UNITS_OF_CLIENT, "{" + DRINK + ", " + FOOD + "}", "39.0227");
    }

    /**
     * In a list, a member that is given twice counts twice, except for a
     * distinct count. A slicer is a condition.
     */
    public void testMemberTwice() {
        final String set = "{" + DRINK + ", " + DRINK + ", " + FOOD + "}";
        assertAggregate(UNITS, set, "241,134.0000");
        assertSlicer(UNITS, set, "216,537.0000");
        assertGroup("[Measures].[Customer Count]", set, "5,549.0000");
        // (2 * 48,836.21 + 409,035.59) / (2 * 24,597 + 191,940)
        assertAggregate(PRICE, set, "2.1014");
        assertSlicer(PRICE, set, "2.1145");
        // The first member contains the second one.
        final String allAndDrink = "{" + ALL + ", " + DRINK + "}";
        assertAggregate(UNITS, allAndDrink, "291,370.0000");
        assertSlicer(UNITS, allAndDrink, "266,773.0000");
    }

    /** California is in the United States. */
    public void testSlicerWithMemberAndParent() {
        for (String set : new String[] {
            "{" + USA + ", " + CA + "}",
            "{" + CA + ", " + USA + ", " + OR + "}",
            "{(" + USA + ", [Customer].[Gender].[All Gender]),"
            + " (" + CA + ", [Customer].[Gender].[F])}"})
        {
            assertSlicer(UNITS, set, "266,773.0000");
            assertSlicer(PRICE, set, "2.1188");
            assertSlicer("[Measures].[Customer Count]", set, "5,581.0000");
        }
    }

    /** The women of California are in both tuples. */
    public void testSlicerWithTuplesThatHaveFactsInCommon() {
        final String set =
            "{(" + USA + ", [Customer].[Gender].[F]),"
            + " (" + CA + ", [Customer].[Gender].[All Gender])}";
        // women: 131,558; men of California: 37,989
        assertSlicer(UNITS, set, "169,547.0000");
        // (280,226.21 + 80,117.05) / 169,547
        assertSlicer(PRICE, set, "2.1253");
        assertSlicer("[Measures].[Customer Count]", set, "4,144.0000");
        // all genders: California is in the United States
        assertSlicer(
            "(" + UNITS + ", [Customer].[Gender].[All Gender])",
            set,
            "266,773.0000");
    }

    /** A visual total has the facts of the members that it is a total of. */
    public void testSlicerWithVisualTotal() {
        final String set = "VisualTotals({" + USA + ", " + CA + "})";
        assertSlicer(UNITS, set, "74,748.0000");
        assertSlicer("[Measures].[Customer Count]", set, "2,716.0000");
    }

    /** Each measure follows its rule: there are no units, and no price. */
    public void testNoMembers() {
        final String set = "Filter({" + DRINK + "}, 1 = 0)";
        for (int solveOrder : new int[] {-10, 0, 10}) {
            assertAggregate(UNITS, set, solveOrder, "");
            assertAggregate(UNITS + " + 1000", set, solveOrder, "1,000.0000");
            assertAggregate(PRICE, set, solveOrder, "");
        }
    }

    public void testTuples() {
        // (24,457.37 + 205,941.42) / (12,202 + 97,126)
        assertGroup(PRICE, WOMEN_DRINK_MEN_EAT, "2.1074");
    }

    /**
     * A calculated member is one product: another product replaces it with all
     * that it is about. A slicer is a product and a gender.
     */
    public void testFormulaThatNamesPartOfTuple() {
        final String allProducts = "(" + UNITS + ", " + ALL + ")";
        for (int solveOrder : new int[] {-10, 0, 10}) {
            assertAggregate(
                allProducts, WOMEN_DRINK_MEN_EAT, solveOrder, "266,773.0000");
        }
        assertSlicer(allProducts, WOMEN_DRINK_MEN_EAT, "266,773.0000");
        // each gender once
        assertSlicer(
            allProducts,
            "{(" + DRINK + ", [Customer].[Gender].[F]),"
            + " (" + FOOD + ", [Customer].[Gender].[F])}",
            "131,558.0000");
        // drinks and food, for all
        assertSlicer(
            "(" + UNITS + ", [Customer].[Gender].[All Gender])",
            WOMEN_DRINK_MEN_EAT,
            "216,537.0000");
    }

    /**
     * The set is that of the month that the formula chooses. January has 21,628
     * units, February 20,957.
     */
    public void testFormulaThatNamesAnotherMonth() {
        for (int solveOrder : new int[] {-10, 0, 10}) {
            assertCell(
                "WITH MEMBER [Measures].[Growth] AS " + UNITS + " / (" + UNITS
                + ", [Time].[Time].PrevMember), FORMAT_STRING = '0.0000'\n"
                + "MEMBER [Customer].[Gender].[To date] AS Aggregate("
                + "PeriodsToDate([Time].[Time].[Year],"
                + " [Time].[Time].CurrentMember)), SOLVE_ORDER = " + solveOrder
                + "\nSELECT {[Measures].[Growth]} ON 0 FROM [Sales]\n"
                + "WHERE ([Time].[Time].[1997].[Q1].[2],"
                + " [Customer].[Gender].[To date])",
                "1.9690");
        }
    }

    /** The set is that of each month for which it is asked. */
    public void testSetForEachMonth() {
        for (int solveOrder : new int[] {-10, 0, 10}) {
            // 21,628 + (21,628 + 20,957)
            assertCell(
                with(UNITS + " * 1") + "MEMBER [Time].[Time].[Group] AS Sum("
                + "{[Time].[Time].[1997].[Q1].[1],"
                + " [Time].[Time].[1997].[Q1].[2]},"
                + " Aggregate(PeriodsToDate([Time].[Time].[Year],"
                + " [Time].[Time].CurrentMember))), SOLVE_ORDER = "
                + solveOrder + "\n"
                + "SELECT {[Measures].[X]} ON 0 FROM [Sales]\n"
                + "WHERE [Time].[Time].[Group]",
                "64,213.0000");
        }
    }

    public void testVisualTotals() {
        final String set =
            "VisualTotals({" + ALL + ", " + DRINK + ", " + FOOD + "})";
        assertCell(PRICE, set, "2.1145");
        assertCell(SHARE, set, "0.8117");
        assertCell(UNITS_OF_CLIENT, set, "39.0227");
    }

    /** The formula may be given with the set. */
    public void testFormulaAsArgument() {
        final String set = "{" + DRINK + ", " + FOOD + "}";
        for (String formula : new String[] {"[Measures].[Price]", PRICE}) {
            assertFormulaAsArgument(set, formula, "2.1145");
        }
        // It is a list still: drinks count twice.
        assertFormulaAsArgument(
            "{" + DRINK + ", " + DRINK + ", " + FOOD + "}", PRICE, "2.1014");
    }

    private void assertFormulaAsArgument(
        String set, String formula, String expected)
    {
        assertCell(
            "WITH MEMBER [Measures].[Price] AS " + PRICE + "\n"
            + "MEMBER [Measures].[X] AS Aggregate(" + set + ", " + formula
            + "), FORMAT_STRING = '0.0000'\n"
            + "SELECT {[Measures].[X]} ON 0 FROM [Sales]",
            expected);
    }

    /** A sum over calculated members is one of sums, of any formula. */
    public void testCalculatedMembers() {
        final String members =
            "MEMBER [Product].[Products].[A] AS Aggregate({" + DRINK + "})\n"
            + "MEMBER [Product].[Products].[B] AS Aggregate({" + FOOD + "})\n";
        final String set =
            "{[Product].[Products].[A], [Product].[Products].[B]}";
        for (int solveOrder : new int[] {-10, 0, 10}) {
            assertCell(
                withGroup(PRICE, set, solveOrder, members), "2.1145");
        }

        // There are no clients of a calculated member to be counted.
        final Cell cell =
            getTestContext().executeQuery(
                withGroup(UNITS_OF_CLIENT, set, 0, members))
                .getCell(new int[] {0});
        assertTrue(cell.isError());
        TestContext.checkThrowable(
            (Throwable) cell.getValue(),
            "Can not aggregate measure '[Measures].[Customer Count]' over"
            + " calculated member '[Product].[Products].[A]': its aggregator"
            + " 'distinct-count' needs the facts of each member");
    }

    /** All stores are those that the role sees. */
    public void testPartialRollup() {
        final TestContext context = withoutCalifornia("partial");
        for (int solveOrder : new int[] {-10, 0, 10}) {
            // Oregon has 142,277.07 of the sales, Washington 263,793.22
            context.assertQueryReturns(
                "WITH MEMBER [Measures].[Price] AS " + PRICE
                + ", FORMAT_STRING = '0.0000', SOLVE_ORDER = " + solveOrder
                + "\nMEMBER [Store].[Stores].[Group] AS Aggregate("
                + "{[Store].[Stores].[USA].[OR],"
                + " [Store].[Stores].[USA].[WA]})\n"
                + "SELECT {" + UNITS + ", [Measures].[Store Sales],"
                + " [Measures].[Price]} ON 0,\n"
                + "{[Store].[Stores].[USA], [Store].[Stores].[Group]} ON 1"
                + "\nFROM [Sales]",
                "Axis #0:\n"
                + "{}\n"
                + "Axis #1:\n"
                + "{[Measures].[Unit Sales]}\n"
                + "{[Measures].[Store Sales]}\n"
                + "{[Measures].[Price]}\n"
                + "Axis #2:\n"
                + "{[Store].[Stores].[USA]}\n"
                + "{[Store].[Stores].[Group]}\n"
                + "Row #0: 192,025\n"
                + "Row #0: 406,070.29\n"
                + "Row #0: 2.1147\n"
                + "Row #1: 192,025\n"
                + "Row #1: 406,070.29\n"
                + "Row #1: 2.1147\n");
        }
    }

    /**
     * A total that the role may not see is not known, alone or in a group. It
     * is not empty, which would mean that there are no facts.
     */
    public void testHiddenTotal() {
        for (boolean distinguish : new boolean[] {false, true}) {
            propSaver.set(
                propSaver.props.DistinguishUndefinedCells, distinguish);
            final Result result =
                withoutCalifornia("hidden").executeQuery(
                    "WITH MEMBER [Store].[Stores].[Group] AS Aggregate({" + USA
                    + "})\n"
                    + "SELECT {" + UNITS + ", [Measures].[Customer Count]}"
                    + " ON 0,\n"
                    + "{" + USA + ", [Store].[Stores].[Group], " + OR + "}"
                    + " ON 1\nFROM [Sales]");
            for (int measure = 0; measure < 2; measure++) {
                for (int row = 0; row < 2; row++) {
                    final Cell cell = result.getCell(new int[] {measure, row});
                    assertTrue(cell.isNull());
                    assertEquals(
                        distinguish ? Undefined.UNKNOWN : null,
                        cell.getUndefined());
                }
                assertFalse(result.getCell(new int[] {measure, 2}).isNull());
            }
        }
    }

    /** What two elements have in common is what the role sees of it. */
    public void testSlicerWithRole() {
        final String memberAndParent = "{" + USA + ", " + OR + "}";
        final String tuples =
            "{(" + USA + ", [Customer].[Gender].[F]),"
            + " (" + OR + ", [Customer].[Gender].[All Gender])}";
        final TestContext partial = withoutCalifornia("partial");
        assertUnits(partial, memberAndParent, "192,025");
        // women of Oregon and Washington, men of Oregon:
        // 33,036 + 61,763 + 34,623
        assertUnits(partial, tuples, "129,422");
        final TestContext full = withoutCalifornia("full");
        assertUnits(full, memberAndParent, "266,773");
        // 131,558 + 34,623
        assertUnits(full, tuples, "166,181");
    }

    private static void assertUnits(
        TestContext context, String slicer, String expected)
    {
        assertEquals(
            slicer,
            expected,
            context.executeQuery(
                "SELECT {" + UNITS + "} ON 0 FROM [Sales] WHERE " + slicer)
                .getCell(new int[] {0}).getFormattedValue());
    }

    /** Returns a context with a role that sees all states but one. */
    private TestContext withoutCalifornia(String rollupPolicy) {
        return getTestContext().create(
            null, null, null, null, null,
            "<Role name='Not California'>\n"
            + "  <SchemaGrant access='none'>\n"
            + "    <CubeGrant cube='Sales' access='all'>\n"
            + "      <HierarchyGrant hierarchy='[Store].[Stores]'"
            + " access='custom' rollupPolicy='" + rollupPolicy + "'>\n"
            + "        <MemberGrant member='[Store].[USA]' access='all'/>\n"
            + "        <MemberGrant member='[Store].[USA].[CA]'"
            + " access='none'/>\n"
            + "      </HierarchyGrant>\n"
            + "    </CubeGrant>\n"
            + "  </SchemaGrant>\n"
            + "</Role>")
            .withRole("Not California");
    }

    /** Asserts a value in all places where a set may be. */
    private void assertGroup(String formula, String set, String expected) {
        assertAggregate(formula, set, expected);
        assertSlicer(formula, set, expected);
    }

    private void assertAggregate(String formula, String set, String expected) {
        for (SolveOrderMode mode : SolveOrderMode.values()) {
            propSaver.set(propSaver.props.SolveOrderMode, mode.name());
            for (int solveOrder : new int[] {-10, 0, 10}) {
                assertAggregate(formula, set, solveOrder, expected);
            }
        }
    }

    private void assertAggregate(
        String formula, String set, int solveOrder, String expected)
    {
        assertCell(withGroup(formula, set, solveOrder, ""), expected);
    }

    private static String withGroup(
        String formula, String set, int solveOrder, String members)
    {
        return with(formula) + members + "MEMBER " + GROUP + " AS Aggregate("
            + set + "), SOLVE_ORDER = " + solveOrder + "\n"
            + "SELECT {[Measures].[X]} ON 0 FROM [Sales] WHERE " + GROUP;
    }

    private void assertSlicer(String formula, String set, String expected) {
        for (SolveOrderMode mode : SolveOrderMode.values()) {
            propSaver.set(propSaver.props.SolveOrderMode, mode.name());
            assertCell(
                with(formula)
                + "SELECT {[Measures].[X]} ON 0 FROM [Sales] WHERE " + set,
                expected);
        }
    }

    /** Asserts the value of a formula for the first member of a set. */
    private void assertCell(String formula, String set, String expected) {
        assertCell(
            with(formula) + "SELECT " + set + " ON 0 FROM [Sales]"
            + " WHERE [Measures].[X]",
            expected);
    }

    private static String with(String formula) {
        return "WITH MEMBER [Measures].[Price] AS " + PRICE + "\n"
            + "MEMBER [Measures].[X] AS " + formula
            + ", FORMAT_STRING = '#,##0.0000'\n";
    }

    private void assertCell(String mdx, String expected) {
        assertEquals(
            mdx,
            expected,
            getTestContext().executeQuery(mdx).getCell(new int[] {0})
                .getFormattedValue());
    }
}

// End AggregatedSetTest.java
