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

import mondrian.olap.Cell;
import mondrian.olap.Connection;
import mondrian.olap.Result;
import mondrian.olap.Role;
import mondrian.rolap.RolapUtil;

import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.sql.SQLException;
import java.sql.Statement;
import java.util.Set;
import java.util.concurrent.ConcurrentSkipListSet;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Tests groups of many tuples that are not all combinations of their members,
 * on PostgreSQL, which looks up their keys in a table of values.
 *
 * <p>Of the first 50 days, each fifth has a sale of one unit for each of the
 * 50 shops, and one without a shop. The other days have none.
 *
 * <p>There are 10 bosses, each with an employee, who makes a visit each day.
 * On day n, the visit of the employee of boss b counts 2 if bit b - 1 of n is
 * set, and 1 otherwise. So no two days have the same bosses with a 2.
 */
public class ManyTuplesTest {
    private static final int SHOP_COUNT = 50;
    private static final int REGION_COUNT = 7;
    private static final int DAY_COUNT = 600;
    /** Columns of a shop, each with its type and the value of shop i. */
    private static final String[][] COLUMNS = {
        // Not known for the first shop.
        {"code", "text", "case when i > 1 then 'shop ' || i end"},
        // Ends with spaces.
        {"fixed", "char(8)", "'f' || i"},
        {"name", "varchar(20)", "'n' || i"},
        {"ident", "uuid", "md5('' || i)::uuid"},
        {"kind", "\"Kind\"", "('k' || i)::\"Kind\""},
        {"far_kind", "far.kind", "('k' || i)::far.kind"},
        {"label", "label", "'l' || i"},
        {"opened_on", "date", "date '2020-01-01' + i"},
        // The driver calls it 'serial', and its values are read as texts.
        {"counter", "serial", "i"}};

    private static java.sql.Connection database;
    private static Connection connection;
    /** Statements that read facts. */
    private static final Set<String> FACT_STATEMENTS =
        new ConcurrentSkipListSet<String>();

    @BeforeAll
    public static void setUp() throws SQLException {
        final String url = TestPostgres.createDatabase();
        database =
            java.sql.DriverManager.getConnection(url, TestPostgres.USER, "");
        final StringBuilder kinds = new StringBuilder();
        for (int i = 1; i <= SHOP_COUNT; i++) {
            kinds.append(i == 1 ? "'k" : ", 'k").append(i).append("'");
        }
        execute("create type \"Kind\" as enum (" + kinds + ")");
        execute("create schema far");
        execute("create type far.kind as enum (" + kinds + ")");
        execute("create domain label as char(9)");
        final StringBuilder types = new StringBuilder();
        final StringBuilder values = new StringBuilder();
        final StringBuilder attributes = new StringBuilder();
        for (String[] column : COLUMNS) {
            types.append(", ").append(column[0]).append(' ').append(column[1]);
            values.append(", ").append(column[2]);
            attributes.append("<Attribute name='").append(column[0])
                .append("' keyColumn='").append(column[0])
                .append("' nameColumn='shop_id'/>");
        }
        execute(
            "create table day as select date '2026-01-01' + i as day_on,"
            + " i as number from generate_series(1, " + DAY_COUNT + ") i");
        execute(
            "create table shop (shop_id int, region int, place text" + types
            + ")");
        execute(
            "insert into shop select i, i % " + REGION_COUNT
            + ", 'p' || i / 7" + values
            + " from generate_series(1, " + SHOP_COUNT + ") i");
        execute(
            "create table sales as select day_on, nullif(i, 0) as shop_id,"
            + " 1 as units from day, generate_series(0, " + SHOP_COUNT + ") i"
            + " where number <= 50 and number % 5 = 0");
        execute(
            "create table employee as select i as employee_id,"
            + " case when i > 10 then i - 10 end as boss_id"
            + " from generate_series(1, 20) i");
        execute(
            "create table closure as"
            + " select employee_id as boss_id, employee_id from employee"
            + " union all select boss_id, employee_id from employee"
            + " where boss_id is not null");
        execute(
            "create table visits as select day_on, employee_id,"
            + " 1 + (number >> (boss_id - 1) & 1) as units from day, employee"
            + " where boss_id is not null");
        connection =
            TestPostgres.connect(url, createSchema(attributes.toString()));
        RolapUtil.setHook(
            sql -> {
                if (sql.contains("SUM(") || sql.contains("COUNT(DISTINCT")) {
                    FACT_STATEMENTS.add(sql);
                }
            });
    }

    private static String createSchema(String attributes) {
        return "<Schema name='Many' metamodelVersion='4.0'><PhysicalSchema>"
            + "<Table name='day'><Key><Column name='day_on'/></Key></Table>"
            + "<Table name='shop'><Key><Column name='shop_id'/></Key>"
            + "<ColumnDefs><ColumnDef name='counter' internalType='String'/>"
            + "<CalculatedColumnDef name='expression'"
            + " type='String'><ExpressionView><SQL dialect='generic'>upper("
            + "<Column name='name'/>)</SQL></ExpressionView>"
            + "</CalculatedColumnDef></ColumnDefs></Table>"
            + "<Query alias='shop_view' keyColumn='shop_id'>"
            + "<ExpressionView>"
            + "<SQL dialect='generic'>select shop_id, fixed, far_kind"
            + " from shop</SQL></ExpressionView></Query>"
            + "<Table name='employee'><Key><Column name='employee_id'/></Key>"
            + "</Table>"
            + "<Table name='closure'><Key><Column name='employee_id'/></Key>"
            + "</Table>"
            + "<Link source='employee' target='closure'><ForeignKey>"
            + "<Column name='employee_id'/></ForeignKey></Link>"
            + "<Table name='sales'/><Table name='visits'/></PhysicalSchema>"
            + "<Dimension name='Day' table='day' key='Day'><Attributes>"
            + "<Attribute name='Day' keyColumn='day_on' nameColumn='number'"
            + " orderByColumn='day_on'/></Attributes></Dimension>"
            + "<Dimension name='Shop' table='shop' key='Id'><Attributes>"
            + "<Attribute name='Id' keyColumn='shop_id'/>"
            + "<Attribute name='two columns'><Key><Column name='region'/>"
            + "<Column name='place'/></Key><Name><Column name='shop_id'/>"
            + "</Name></Attribute>"
            + "<Attribute name='expression' keyColumn='expression'/>"
            + "<Attribute name='Region' keyColumn='region'"
            + " hasHierarchy='false'/>"
            + attributes + "</Attributes><Hierarchies>"
            + "<Hierarchy name='Regions' allMemberName='All'>"
            + "<Level attribute='Region'/><Level attribute='Id'/>"
            + "</Hierarchy></Hierarchies></Dimension>"
            + "<Dimension name='View' table='shop_view' key='Id'><Attributes>"
            + "<Attribute name='Id' keyColumn='shop_id'/>"
            + "<Attribute name='fixed' keyColumn='fixed'/>"
            + "<Attribute name='far_kind' keyColumn='far_kind'/>"
            + "</Attributes></Dimension>"
            + "<Cube name='Sales'><Dimensions><Dimension source='Day'/>"
            + "<Dimension source='Shop'/><Dimension source='View'/>"
            + "</Dimensions>"
            + "<MeasureGroups><MeasureGroup name='Sales' table='sales'>"
            + "<Measures><Measure name='Units' column='units'"
            + " aggregator='sum'/><Measure name='Shops' column='shop_id'"
            + " aggregator='distinct-count'/></Measures><DimensionLinks>"
            + "<ForeignKeyLink dimension='Day' foreignKeyColumn='day_on'/>"
            + "<ForeignKeyLink dimension='Shop' foreignKeyColumn='shop_id'/>"
            + "<ForeignKeyLink dimension='View' foreignKeyColumn='shop_id'/>"
            + "</DimensionLinks></MeasureGroup></MeasureGroups></Cube>"
            + "<Cube name='Visits'><Dimensions><Dimension source='Day'/>"
            + "<Dimension name='Employee' table='employee' key='Employee'>"
            + "<Attributes>"
            + "<Attribute name='Boss' keyColumn='boss_id'"
            + " hasHierarchy='false'/>"
            + "<Attribute name='Employee' keyColumn='employee_id'"
            + " hasHierarchy='false'/></Attributes><Hierarchies>"
            + "<Hierarchy name='Closure' allMemberName='All'>"
            + "<Level attribute='Employee' parentAttribute='Boss'>"
            + "<Closure table='closure' parentColumn='boss_id'"
            + " childColumn='employee_id'/></Level></Hierarchy>"
            + "<Hierarchy name='No closure' allMemberName='All'>"
            + "<Level attribute='Employee' parentAttribute='Boss'/>"
            + "</Hierarchy></Hierarchies></Dimension>"
            + "</Dimensions>"
            + "<MeasureGroups><MeasureGroup name='Visits' table='visits'>"
            + "<Measures><Measure name='Units' column='units'"
            + " aggregator='sum'/></Measures><DimensionLinks>"
            + "<ForeignKeyLink dimension='Day' foreignKeyColumn='day_on'/>"
            + "<ForeignKeyLink dimension='Employee'"
            + " foreignKeyColumn='employee_id'/>"
            + "</DimensionLinks></MeasureGroup></MeasureGroups></Cube>"
            + "<Role name='Later shops'><SchemaGrant access='all'>"
            + "<CubeGrant cube='Sales' access='all'>"
            + "<HierarchyGrant hierarchy='[Shop].[Regions]' access='custom'"
            + " rollupPolicy='partial'>"
            + "<MemberGrant member='[Shop].[Regions].[All]' access='all'/>"
            + hideFirstShops()
            + "</HierarchyGrant></CubeGrant></SchemaGrant></Role>"
            + "</Schema>";
    }

    /** Hides one shop of each region. */
    private static String hideFirstShops() {
        final StringBuilder grants = new StringBuilder();
        for (int i = 1; i <= REGION_COUNT; i++) {
            grants.append("<MemberGrant member='[Shop].[Regions].[")
                .append(i % REGION_COUNT).append("].[").append(i)
                .append("]' access='none'/>");
        }
        return grants.toString();
    }

    @AfterAll
    public static void tearDown() throws SQLException {
        RolapUtil.setHook(null);
        connection.close();
        database.close();
    }

    private static void execute(String sql) throws SQLException {
        try (Statement statement = database.createStatement()) {
            statement.execute(sql);
        }
    }

    /**
     * 1,275 pairs of a day and a shop that is not later in its list than the
     * day is. Whatever the order of the shops is, day n has n of them.
     */
    @ParameterizedTest
    @ValueSource(strings = {
        "Id", "two columns", "expression", "code", "fixed", "name", "ident",
        "kind", "far_kind", "label", "opened_on", "counter"})
    public void pairs(String attribute) {
        checkPairs("Shop", attribute);
    }

    /** The columns of a view have types, too. */
    @ParameterizedTest
    @ValueSource(strings = {"fixed", "far_kind"})
    public void pairsOfView(String attribute) {
        checkPairs("View", attribute);
    }

    private static void checkPairs(String dimension, String attribute) {
        final String days = "Head([Day].[Day].[Day].Members, 50)";
        final String pairs =
            "Generate(" + days + " AS d, CrossJoin({d.Current},"
            + " Head([" + dimension + "].[" + attribute + "].[" + attribute
            + "].Members, Rank(d.Current, " + days + "))))";
        // Days 5, 10, ... 50.
        final String hierarchy = "[" + dimension + "].[Id]";
        assertValue(275, "Sales", "Units", hierarchy, pairs);
        // Day 50 has all of them.
        assertValue(SHOP_COUNT, "Sales", "Shops", hierarchy, pairs);
    }

    /**
     * A boss has no key of the facts, so each needs an alternative with a list
     * of days. An alternative for each day would be too many.
     */
    @ParameterizedTest
    @ValueSource(strings = {"Closure", "No closure"})
    public void bossesAndDays(String hierarchy) {
        int expected = 0;
        for (int day = 1; day <= DAY_COUNT; day++) {
            expected += 2 * Integer.bitCount(day);
        }
        final String name = "[Employee].[" + hierarchy + "]";
        assertValue(
            expected, "Visits", "Units", name,
            "Filter(CrossJoin(" + name + ".[All].Children,"
            + " [Day].[Day].[Day].Members), [Measures].[Units] = 2)");
    }

    /**
     * One statement adds up the days until each day. The first day has another,
     * because a set of one member is that member.
     */
    @Test
    public void untilEachDay() {
        final double[] values =
            ask(
                2,
                "WITH MEMBER [Employee].[Closure].[Until] AS Aggregate("
                + "{[Day].[Day].[Day].Members.Item(0)"
                + " : [Day].[Day].CurrentMember})"
                + " SELECT {[Measures].[Units]} ON 0,"
                + " [Day].[Day].[Day].Members ON 1 FROM [Visits]"
                + " WHERE [Employee].[Closure].[Until]");
        assertEquals(DAY_COUNT, values.length);
        int expected = 0;
        for (int day = 1; day <= DAY_COUNT; day++) {
            expected += 10 + Integer.bitCount(day);
            assertEquals(expected, values[day - 1], "until day " + day);
        }
    }

    /**
     * One statement adds up the days until each day for the regions that each
     * day has. The first day has another.
     */
    @Test
    public void untilEachDayOfSomeRegions() {
        final double[] values =
            ask(
                2,
                "WITH MEMBER [View].[Id].[Until] AS Aggregate("
                + "{[Day].[Day].[Day].Members.Item(0)"
                + " : [Day].[Day].CurrentMember})"
                + " SELECT {[Measures].[Units]} ON 0,"
                + " Generate(Head([Day].[Day].[Day].Members, 50) AS d,"
                + " CrossJoin({d.Current}, {[Shop].[Regions].[Region].Members"
                + ".Item(Rank(d.Current, d) - Int(Rank(d.Current, d) / 7) * 7)"
                + "})) ON 1 FROM [Sales] WHERE [View].[Id].[Until]");
        assertEquals(50, values.length);
        for (int day = 1; day <= 50; day++) {
            // Region 1 has shops 1, 8, ... 50, and the others have 7 shops.
            assertEquals(
                day / 5 * (day % REGION_COUNT == 1 ? 8 : 7),
                values[day - 1],
                "until day " + day);
        }
    }

    /**
     * A distinct count can not be added up, so there is a statement for each
     * row. The other measures still have only one.
     */
    @Test
    public void untilEachDayWithDistinctCount() {
        final double[] values =
            ask(
                10,
                "WITH MEMBER [View].[Id].[Until] AS Aggregate("
                + "{[Day].[Day].[Day].Members.Item(0)"
                + " : [Day].[Day].CurrentMember})"
                + " SELECT {[Measures].[Units], [Measures].[Shops]} ON 0,"
                + " {[Day].[Day].[Day].Members.Item(1)"
                + " : [Day].[Day].[Day].Members.Item(9)} ON 1"
                + " FROM [Sales] WHERE [View].[Id].[Until]");
        for (int day = 2; day <= 10; day++) {
            assertEquals(day / 5 * 51, values[2 * day - 4]);
            assertEquals(day < 5 ? 0 : SHOP_COUNT, values[2 * day - 3]);
        }
    }

    /** The visible shops of all regions have one statement. */
    @Test
    public void regionsWithHiddenShops() {
        final Role role = connection.getRole();
        connection.setRole(
            connection.getSchema().lookupRole("Later shops"));
        try {
            final double[] values =
                ask(
                    1,
                    "SELECT {[Measures].[Units]} ON 0,"
                    + " [Shop].[Regions].[Region].Members ON 1 FROM [Sales]");
            assertEquals(REGION_COUNT, values.length);
            for (int region = 0; region < REGION_COUNT; region++) {
                assertEquals(10 * (region == 1 ? 7 : 6), values[region]);
            }
        } finally {
            connection.setRole(role);
        }
    }

    /**
     * Asks a question, and checks how many statements read facts.
     *
     * @return Value of each cell, 0 if it is empty
     */
    private static double[] ask(int statementCount, String query) {
        FACT_STATEMENTS.clear();
        final Result result = connection.execute(connection.parseQuery(query));
        final int columnCount = result.getAxes()[0].getPositions().size();
        final int rowCount = result.getAxes()[1].getPositions().size();
        final double[] values = new double[columnCount * rowCount];
        for (int i = 0; i < values.length; i++) {
            final Cell cell =
                result.getCell(new int[] {i % columnCount, i / columnCount});
            values[i] =
                cell.isNull()
                    ? 0
                    : ((Number) cell.getValue()).doubleValue();
        }
        assertEquals(
            statementCount, FACT_STATEMENTS.size(),
            () -> String.join("\n\n", FACT_STATEMENTS));
        return values;
    }

    /** Asks for the value of a set, as a slicer and as a calculated member. */
    private static void assertValue(
        int expected,
        String cube,
        String measure,
        String hierarchy,
        String set)
    {
        for (String query : new String[] {
            "WITH SET [S] AS " + set + " MEMBER " + hierarchy + ".[G] AS"
            + " Aggregate([S]) SELECT {[Measures].[" + measure + "]} ON 0"
            + " FROM [" + cube + "] WHERE " + hierarchy + ".[G]",
            "WITH SET [S] AS " + set + " SELECT {[Measures].[" + measure
            + "]} ON 0 FROM [" + cube + "] WHERE [S]"})
        {
            assertEquals(
                (double) expected,
                ((Number) connection.execute(connection.parseQuery(query))
                    .getCell(new int[] {0}).getValue()).doubleValue(),
                query);
        }
    }
}

// End ManyTuplesTest.java
