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
import mondrian.olap.Connection;
import mondrian.rolap.RolapSchema;
import mondrian.rolap.RolapStar;
import mondrian.rolap.RolapUtil;
import mondrian.spi.Dialect;
import mondrian.spi.impl.*;
import mondrian.test.TestContext;
import mondrian.test.TestPostgres;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests how conditions on facts are put together.
 */
public class FactConditionTest {
    /** Star in HSQLDB, which does not look up keys in a table of values. */
    private static RolapStar star;
    /** Star in PostgreSQL, which does. */
    private static RolapStar postgresStar;
    private static Connection postgres;

    @BeforeAll
    public static void getStars() throws SQLException {
        star = getStar(TestContext.instance().getConnection());
        final String url = TestPostgres.createDatabase();
        try (java.sql.Connection connection =
                DriverManager.getConnection(url, TestPostgres.USER, "");
            Statement statement = connection.createStatement())
        {
            statement.execute(
                "create table customer (customer_id int, country varchar(30),"
                + " gender char(1));"
                + "create table store (store_id int, store_sqft int);"
                + "create table sales_fact_1997 (customer_id int,"
                + " store_id int, unit_sales int)");
        }
        postgres =
            TestPostgres.connect(
                url,
                "<Schema name='Keys' metamodelVersion='4.0'><PhysicalSchema>"
                + "<Table name='customer'><Key><Column name='customer_id'/>"
                + "</Key><ColumnDefs><CalculatedColumnDef name='initial'"
                + " type='String'><ExpressionView><SQL dialect='generic'>"
                + "left(<Column name='country'/>, 1)</SQL></ExpressionView>"
                + "</CalculatedColumnDef></ColumnDefs></Table>"
                + "<Table name='store'><Key><Column name='store_id'/></Key>"
                + "</Table><Table name='sales_fact_1997'/></PhysicalSchema>"
                + "<Cube name='Sales'><Dimensions>"
                + dimension("customer", "country", "gender", "initial")
                + dimension("store", "store_sqft")
                + "</Dimensions><MeasureGroups><MeasureGroup name='Sales'"
                + " table='sales_fact_1997'><Measures><Measure name='Units'"
                + " column='unit_sales' aggregator='sum'/></Measures>"
                + "<DimensionLinks><ForeignKeyLink dimension='customer'"
                + " foreignKeyColumn='customer_id'/><ForeignKeyLink"
                + " dimension='store' foreignKeyColumn='store_id'/>"
                + "</DimensionLinks></MeasureGroup></MeasureGroups></Cube>"
                + "</Schema>");
        postgresStar = getStar(postgres);
    }

    @AfterAll
    public static void closePostgres() {
        postgres.close();
    }

    private static RolapStar getStar(Connection connection) {
        return ((RolapSchema) connection.getSchema())
            .getStar("sales_fact_1997");
    }

    /** Dimension whose attributes have the names of columns. */
    private static String dimension(String table, String... columns) {
        final StringBuilder xml =
            new StringBuilder(
                "<Dimension name='" + table + "' table='" + table
                + "' key='id'><Attributes><Attribute name='id' keyColumn='"
                + table + "_id'/>");
        for (String column : columns) {
            xml.append("<Attribute name='").append(column)
                .append("' keyColumn='").append(column).append("'/>");
        }
        return xml.append("</Attributes></Dimension>").toString();
    }

    private static FactCondition key(
        String table, String column, Comparable value)
    {
        return key(star, table, column, value);
    }

    private static FactCondition key(
        RolapStar star, String table, String column, Comparable value)
    {
        return FactCondition.ofKey(
            Collections.singletonList(star.lookupColumn(table, column)),
            Collections.singletonList(value));
    }

    /** Condition of the star in PostgreSQL. */
    private static FactCondition postgresKey(String column, Comparable value) {
        return key(
            postgresStar,
            column.startsWith("store") ? "store" : "customer", column, value);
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

    /** Each pair needs two comparisons, unless the database looks it up. */
    @Test
    public void comparisonsOfPairs() {
        final List<List<FactCondition>> rows = new ArrayList<>();
        final List<List<FactCondition>> postgresRows = new ArrayList<>();
        final List<List<FactCondition>> expressionRows = new ArrayList<>();
        for (int i = 0; i < 2000; i++) {
            rows.add(list(size(i), gender("g" + i)));
            postgresRows.add(
                list(
                    postgresKey("store_sqft", i),
                    postgresKey("gender", "g" + i)));
            expressionRows.add(
                list(
                    postgresKey("store_sqft", i),
                    postgresKey(
                        "left(\"customer\".\"country\", 1)", "g" + i)));
        }
        assertEquals(4000, FactCondition.anyRow(rows).getComparisonCount());
        assertEquals(
            1, FactCondition.anyRow(postgresRows).getComparisonCount());
        // The type of an expression is not known.
        assertEquals(
            4000, FactCondition.anyRow(expressionRows).getComparisonCount());
    }

    /** Databases that come from PostgreSQL have not been measured. */
    @Test
    public void databasesThatLookUpValues() {
        assertTrue(looksUpValues(PostgreSqlDialect.class));
        assertFalse(looksUpValues(RedshiftDialect.class));
        assertFalse(looksUpValues(GreenplumDialect.class));
        assertFalse(looksUpValues(NetezzaDialect.class));
        assertFalse(looksUpValues(JdbcDialectImpl.class));
    }

    private static boolean looksUpValues(Class<? extends Dialect> dialect) {
        return Mockito.mock(dialect, Mockito.CALLS_REAL_METHODS)
            .looksUpValues();
    }

    /** The order of the hierarchies in tuples does not matter. */
    @Test
    public void orderOfHierarchies() {
        assertEquals(
            FactCondition.anyRow(
                Arrays.asList(
                    list(
                        postgresKey("store_sqft", 1),
                        postgresKey("gender", "F")),
                    list(
                        postgresKey("store_sqft", 2),
                        postgresKey("gender", "M")))),
            FactCondition.anyRow(
                Arrays.asList(
                    list(
                        postgresKey("gender", "M"),
                        postgresKey("store_sqft", 2)),
                    list(
                        postgresKey("gender", "F"),
                        postgresKey("store_sqft", 1)))));
    }

    /** Two hierarchies may ask for two values of one column. */
    @Test
    public void impossibleRow() {
        final FactCondition one = postgresKey("store_sqft", 1);
        final FactCondition two = postgresKey("store_sqft", 2);
        final FactCondition three = postgresKey("store_sqft", 3);
        assertSame(
            FactCondition.NONE,
            FactCondition.anyRow(
                Arrays.asList(list(one, two), list(two, one))));
        assertEquals(
            FactCondition.or(list(one, three)),
            FactCondition.anyRow(
                Arrays.asList(
                    list(one, one), list(one, two), list(three, three))));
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

    /** Without a table of values, there is a list for each prefix of keys. */
    @Test
    public void sqlOfKeys() {
        final List<RolapStar.Column> columns =
            Arrays.asList(
                star.lookupColumn("store", "store_country"),
                star.lookupColumn("store", "store_sqft"));
        assertSql(
            "SELECT SUM(\"sales_fact_1997\".\"unit_sales\") AS \"m0\""
            + " FROM \"sales_fact_1997\""
            + " INNER JOIN (SELECT * FROM \"store\""
            + " WHERE \"store_country\" = 'USA'"
            + " AND \"store_sqft\" IN (20319, 21215)"
            + " OR \"store_country\" = 'Canada'"
            + " AND \"store_sqft\" = 23112) AS \"t\""
            + " ON \"sales_fact_1997\".\"store_id\" = \"t\".\"store_id\"",
            FactCondition.or(
                list(
                    FactCondition.ofKey(
                        columns, Arrays.<Comparable>asList("USA", 20319)),
                    FactCondition.ofKey(
                        columns, Arrays.<Comparable>asList("USA", 21215)),
                    FactCondition.ofKey(
                        columns,
                        Arrays.<Comparable>asList("Canada", 23112)))));
    }

    /**
     * Keys of several columns are rows of a table of values, where a text gets
     * the type of its column. A column that has the same value in all of them
     * is not, and neither is one whose value is not known.
     */
    @Test
    public void sqlOfKeyTable() {
        final String select =
            "SELECT SUM(\"sales_fact_1997\".\"unit_sales\") AS \"m0\""
            + " FROM \"sales_fact_1997\"";
        assertSql(
            postgresStar,
            select
            + " INNER JOIN (SELECT * FROM \"customer\""
            + " WHERE (\"country\", \"gender\") IN (SELECT"
            + " (CAST(\"k0\" AS \"varchar\")) AS \"k0\","
            + " (CAST(\"k1\" AS \"bpchar\")) AS \"k1\""
            + " FROM (VALUES ('USA', 'F'), ('Canada', 'M'))"
            + " AS \"t\" (\"k0\", \"k1\")"
            + " GROUP BY (CAST(\"k0\" AS \"varchar\")),"
            + " (CAST(\"k1\" AS \"bpchar\")))) AS \"t2\""
            + " ON \"sales_fact_1997\".\"customer_id\""
            + " = \"t2\".\"customer_id\""
            + " INNER JOIN (SELECT * FROM \"store\""
            + " WHERE \"store_sqft\" = 20319) AS \"t3\""
            + " ON \"sales_fact_1997\".\"store_id\" = \"t3\".\"store_id\"",
            FactCondition.anyRow(
                Arrays.asList(
                    list(
                        postgresKey("country", "USA"),
                        postgresKey("gender", "F"),
                        postgresKey("store_sqft", 20319)),
                    list(
                        postgresKey("country", "Canada"),
                        postgresKey("gender", "M"),
                        postgresKey("store_sqft", 20319)))));
        assertSql(
            postgresStar,
            select
            + " INNER JOIN \"customer\" ON \"sales_fact_1997\".\"customer_id\""
            + " = \"customer\".\"customer_id\""
            + " INNER JOIN \"store\" ON \"sales_fact_1997\".\"store_id\""
            + " = \"store\".\"store_id\""
            + " AND ((\"customer\".\"gender\", \"store\".\"store_sqft\")"
            + " IN (SELECT (CAST(\"k0\" AS \"bpchar\")) AS \"k0\", \"k1\""
            + " FROM (VALUES ('F', 20319), ('M', 21215))"
            + " AS \"t\" (\"k0\", \"k1\")"
            + " GROUP BY (CAST(\"k0\" AS \"bpchar\")), \"k1\")"
            + " OR \"customer\".\"gender\" = 'F'"
            + " AND \"store\".\"store_sqft\" IS NULL"
            + " AND \"store\".\"store_id\" IS NOT NULL)",
            FactCondition.anyRow(
                Arrays.asList(
                    list(
                        postgresKey("gender", "F"),
                        postgresKey("store_sqft", 20319)),
                    list(
                        postgresKey("gender", "M"),
                        postgresKey("store_sqft", 21215)),
                    list(
                        postgresKey("gender", "F"),
                        postgresKey("store_sqft", RolapUtil.sqlNullValue)))));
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
        assertSql(star, expected, condition);
    }

    private static void assertSql(
        RolapStar star, String expected, FactCondition condition)
    {
        final PlannerRequest.Builder builder =
            PlannerRequest.builder("sales_fact_1997")
                .addMeasure(
                    new PlannerRequest.Measure(
                        PlannerRequest.AggFn.SUM,
                        new PlannerRequest.Column(
                            "sales_fact_1997", "unit_sales"),
                        "m0"))
                .conditions(FactConditions.of(condition));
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
