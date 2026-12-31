/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// Copyright (C) 2026 Spicule
// All Rights Reserved.
*/
package mondrian.rolap.agg;

import mondrian.calcite.CalciteDialectMap;
import mondrian.calcite.CalciteMondrianSchema;
import mondrian.calcite.CalciteSqlPlanner;
import mondrian.calcite.PlannerRequest;
import mondrian.rolap.RolapSchema;
import mondrian.rolap.RolapStar;
import mondrian.rolap.RolapUtil;
import mondrian.test.TestContext;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * Tests how conditions on facts are put together.
 */
public class FactConditionTest {
    private static RolapStar star;

    @BeforeAll
    public static void getStar() {
        star =
            ((RolapSchema) TestContext.instance().getConnection().getSchema())
                .getStar("sales_fact_1997");
    }

    private static FactCondition key(
        String table, String column, Comparable value)
    {
        return FactCondition.ofKey(
            Collections.singletonList(star.lookupColumn(table, column)),
            Collections.singletonList(value));
    }

    private static FactCondition year(int year) {
        return key("time_by_day", "the_year", year);
    }

    private static FactCondition gender(Comparable gender) {
        return key("customer", "gender", gender);
    }

    private static List<FactCondition> list(FactCondition... conditions) {
        return Arrays.asList(conditions);
    }

    @Test
    public void allAndNone() {
        assertSame(FactCondition.ALL, FactCondition.and(list()));
        assertSame(FactCondition.NONE, FactCondition.or(list()));
        assertSame(FactCondition.NONE, FactCondition.anyRow(
            Collections.<List<FactCondition>>emptyList()));
        assertSame(
            FactCondition.NONE,
            FactCondition.and(list(year(1997), FactCondition.NONE)));
        assertSame(
            FactCondition.ALL,
            FactCondition.or(list(year(1997), FactCondition.ALL)));
        assertEquals(
            year(1997), FactCondition.and(list(year(1997), FactCondition.ALL)));
        assertEquals(
            year(1997), FactCondition.or(list(year(1997), FactCondition.NONE)));
    }

    /** The order does not matter, and neither does a part that is repeated. */
    @Test
    public void equalWhateverTheOrder() {
        assertEquals(
            FactCondition.or(list(year(1997), gender("F"), year(1998))),
            FactCondition.or(
                list(year(1998), year(1997), gender("F"), gender("F"))));
        assertEquals(
            FactCondition.and(list(year(1997), gender("F"))),
            FactCondition.and(list(gender("F"), year(1997))));
        assertNotEquals(
            FactCondition.and(list(year(1997), gender("F"))),
            FactCondition.or(list(year(1997), gender("F"))));
    }

    /** No two keys have the same text. */
    @Test
    public void keysAreNotMistaken() {
        assertNotEquals(gender("null"), gender(RolapUtil.sqlNullValue));
        assertNotEquals(
            FactCondition.or(list(gender("a"), gender("b"))),
            gender("a;1:b"));
        assertNotEquals(
            FactCondition.or(list(gender("a"), gender("b"))),
            gender("a, b"));
    }

    /** All combinations tell the conditions of each column only once. */
    @Test
    public void combinations() {
        assertEquals(
            FactCondition.and(
                list(
                    FactCondition.or(list(year(1997), year(1998))),
                    FactCondition.or(list(gender("F"), gender("M"))))),
            FactCondition.anyRow(
                Arrays.asList(
                    list(year(1997), gender("F")),
                    list(year(1998), gender("M")),
                    list(year(1998), gender("F")),
                    list(year(1997), gender("M")))));
    }

    /**
     * Each year and each gender occurs once, but there are only two of the four
     * combinations; even if there are as many rows as combinations.
     */
    @Test
    public void someOfTheCombinations() {
        final FactCondition expected =
            FactCondition.or(
                list(
                    FactCondition.and(list(year(1997), gender("F"))),
                    FactCondition.and(list(year(1998), gender("M")))));
        assertEquals(
            expected,
            FactCondition.anyRow(
                Arrays.asList(
                    list(year(1997), gender("F")),
                    list(year(1998), gender("M")))));
        assertEquals(
            expected,
            FactCondition.anyRow(
                Arrays.asList(
                    list(year(1997), gender("F")),
                    list(year(1998), gender("M")),
                    list(year(1998), gender("M")),
                    list(year(1997), gender("F")))));
    }

    /** A list of values is one alternative, however long it is. */
    @Test
    public void alternatives() {
        assertEquals(1, year(1997).getComparisonCount());
        assertEquals(
            1,
            FactCondition.or(list(year(1997), year(1998)))
                .getComparisonCount());
        assertEquals(
            2,
            FactCondition.or(list(year(1997), gender("F")))
                .getComparisonCount());
    }

    /** A value that is not known is not in a list of values. */
    @Test
    public void sqlOfValues() {
        assertSql(
            "SELECT SUM(\"sales_fact_1997\".\"unit_sales\") AS \"m0\""
            + " FROM \"sales_fact_1997\""
            + " INNER JOIN (SELECT * FROM \"store\""
            + " WHERE \"store_sqft\" IS NULL"
            + " OR \"store_sqft\" IN (20319, 21215)) AS \"t\""
            + " ON \"sales_fact_1997\".\"store_id\" = \"t\".\"store_id\"",
            FactCondition.or(
                list(
                    size(20319), size(21215), size(RolapUtil.sqlNullValue))));
    }

    /**
     * A fact counts if it meets one alternative, even if it has no row of the
     * table of the other one.
     */
    @Test
    public void sqlOfAlternatives() {
        assertSql(
            "SELECT SUM(\"sales_fact_1997\".\"unit_sales\") AS \"m0\""
            + " FROM \"sales_fact_1997\""
            + " LEFT JOIN \"customer\" ON \"sales_fact_1997\".\"customer_id\""
            + " = \"customer\".\"customer_id\""
            + " LEFT JOIN \"store\" ON \"sales_fact_1997\".\"store_id\""
            + " = \"store\".\"store_id\""
            + " WHERE \"customer\".\"gender\" = 'F'"
            + " OR \"store\".\"store_country\" = 'USA'",
            FactCondition.or(
                list(gender("F"), key("store", "store_country", "USA"))));
    }

    private static FactCondition size(Comparable value) {
        return key("store", "store_sqft", value);
    }

    private static void assertSql(String expected, FactCondition condition) {
        final PlannerRequest.Builder builder =
            PlannerRequest.builder("sales_fact_1997")
                .addMeasure(
                    new PlannerRequest.Measure(
                        PlannerRequest.AggFn.SUM,
                        new PlannerRequest.Column(
                            "sales_fact_1997", "unit_sales"),
                        "m0"))
                .condition(condition);
        for (RolapStar.Table table : condition.getTables(false)) {
            final String key = table.getAlias() + "_id";
            builder.addJoin(
                new PlannerRequest.Join(
                    table.getAlias(), key, key,
                    condition.getTables(true).contains(table)
                        ? PlannerRequest.JoinKind.INNER
                        : PlannerRequest.JoinKind.LEFT));
        }
        assertEquals(
            expected,
            new CalciteSqlPlanner(
                new CalciteMondrianSchema(star.getDataSource(), "mondrian"),
                CalciteDialectMap.forDataSource(star.getDataSource()))
                .plan(builder.build()).replaceAll("\\s+", " "));
    }
}

// End FactConditionTest.java
