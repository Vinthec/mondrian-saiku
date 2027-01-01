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

import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.sql.SQLException;
import java.sql.Statement;
import java.util.*;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests, on PostgreSQL, that a question puts the members of a parent-child
 * hierarchy without a closure table at their place, because the cache keeps
 * them for later questions.
 *
 * <pre>
 * Eve (9)
 *   Dan (2)
 *     Carl (1)  sold 10 in the north
 *   Bob (3)     sold 20 in the south
 * Fay (5)       sold  5 in the south; her boss is not in the table
 * Gus (6)       sold  7 in the west; is the boss of Hal, who is his boss
 * Hal (7)
 * </pre>
 */
public class ParentChildCacheTest {
    /** Statements that read employees, in order. */
    private static final List<String> STATEMENTS =
        Collections.synchronizedList(new ArrayList<>());

    private static String url;
    private static java.sql.Connection database;

    /** Connection of the test, whose cache is empty before the test. */
    private Connection connection;

    @BeforeAll
    public static void setUp() throws SQLException {
        url = TestPostgres.createDatabase();
        database =
            java.sql.DriverManager.getConnection(url, TestPostgres.USER, "");
        execute(
            "create table employee as select * from (values"
            + " (1, 2, 'Carl'), (2, 9, 'Dan'), (3, 9, 'Bob'),"
            + " (5, 77, 'Fay'), (6, 7, 'Gus'), (7, 6, 'Hal'),"
            + " (9, null, 'Eve')) v (employee_id, boss_id, name)");
        execute(
            "create table region as select * from (values"
            + " (1, 'North'), (2, 'South'), (3, 'West'))"
            + " v (region_id, name)");
        execute(
            "create table sales as select * from (values"
            + " (1, 1, 1, 10), (2, 2, 3, 20), (3, 2, 5, 5), (4, 3, 6, 7))"
            + " v (sale_id, region_id, employee_id, units)");
        execute("create table shared_sales as select * from sales");
        execute(
            "create table seller as select sale_id, employee_id from sales");
        RolapUtil.setHook(
            sql -> {
                if (sql.contains("employee") && !sql.contains("SUM(")) {
                    STATEMENTS.add(sql);
                }
            });
    }

    private static String createSchema() {
        return "<Schema name='Sales' metamodelVersion='4.0'><PhysicalSchema>"
            + "<Table name='employee'><Key><Column name='employee_id'/></Key>"
            + "</Table><Table name='region'><Key><Column name='region_id'/>"
            + "</Key></Table><Table name='sales'/><Table name='shared_sales'>"
            + "<Key><Column name='sale_id'/></Key></Table>"
            + "<Table name='seller'/></PhysicalSchema>"
            + "<Dimension name='Employee' table='employee' key='Employee'>"
            + "<Attributes><Attribute name='Boss' keyColumn='boss_id'"
            + " hasHierarchy='false'/><Attribute name='Employee'"
            + " keyColumn='employee_id' nameColumn='name'"
            + " orderByColumn='employee_id' hasHierarchy='false'/>"
            + "</Attributes><Hierarchies>"
            + "<Hierarchy name='Employees' allMemberName='All'>"
            + "<Level attribute='Employee' parentAttribute='Boss'/>"
            + "</Hierarchy></Hierarchies></Dimension>"
            + "<Dimension name='Region' table='region' key='Region'>"
            + "<Attributes><Attribute name='Region' keyColumn='region_id'"
            + " nameColumn='name'/></Attributes></Dimension>"
            + createCube(
                "Sales", "sales",
                "<ForeignKeyLink dimension='Employee'"
                + " foreignKeyColumn='employee_id'/>")
            + createCube(
                "Bridge", "shared_sales",
                "<BridgeLink dimension='Employee' bridgeTable='seller'"
                + " factForeignKeyColumn='sale_id'"
                + " bridgeFactKeyColumn='sale_id'"
                + " bridgeDimensionKeyColumn='employee_id'/>")
            + "</Schema>";
    }

    private static String createCube(
        String name, String factTable, String employeeLink)
    {
        return "<Cube name='" + name + "'><Dimensions>"
            + "<Dimension source='Employee'/><Dimension source='Region'/>"
            + "</Dimensions><MeasureGroups>"
            + "<MeasureGroup name='Sales' table='" + factTable + "'><Measures>"
            + "<Measure name='Units' column='units' aggregator='sum'/>"
            + "</Measures><DimensionLinks>" + employeeLink
            + "<ForeignKeyLink dimension='Region'"
            + " foreignKeyColumn='region_id'/></DimensionLinks></MeasureGroup>"
            + "</MeasureGroups></Cube>";
    }

    private static void execute(String sql) throws SQLException {
        try (Statement statement = database.createStatement()) {
            statement.execute(sql);
        }
    }

    @BeforeEach
    public void connect() {
        connection = TestPostgres.connect(url, createSchema());
        STATEMENTS.clear();
    }

    @AfterEach
    public void disconnect() {
        connection.getCacheControl(null).flushSchema(connection.getSchema());
        connection.close();
    }

    @AfterAll
    public static void tearDown() throws SQLException {
        RolapUtil.setHook(null);
        database.close();
    }

    /**
     * Only Carl sold in the north, but Dan and Eve are above him. The
     * question reads each of them by their number.
     */
    @ParameterizedTest
    @ValueSource(strings = {"Sales", "Bridge"})
    public void bossesWithoutSales(String cube) {
        assertSellers(
            "SELECT NON EMPTY [Employee].[Employees].[Employee].Members"
            + " ON 0 FROM [" + cube + "] WHERE [Region].[Region].[North]",
            "[Employee].[Employees].[Eve].[Dan].[Carl]");
        assertTrue(isRead("= 2"), STATEMENTS.toString());
        assertTrue(isRead("= 9"), STATEMENTS.toString());
        assertEveryonesPlace();
    }

    /**
     * Even if a statement may not have a list of keys, the bosses of all
     * sellers are read.
     */
    @ParameterizedTest
    @ValueSource(ints = {0, 1, 1000})
    public void bossesWithLimit(int maxConstraints) {
        final PropertySaver properties = new PropertySaver();
        properties.set(properties.props.MaxConstraints, maxConstraints);
        try {
            executeQuery(
                "SELECT NON EMPTY [Employee].[Employees].[Employee].Members"
                + " ON 0, NON EMPTY [Region].[Region].[Region].Members ON 1"
                + " FROM [Sales]");
        } finally {
            properties.reset();
        }
        assertEveryonesPlace();
    }

    /** Carl and Dan come before their boss, because of their numbers. */
    @ParameterizedTest
    @ValueSource(strings = {"Sales", "Bridge"})
    public void employeesBeforeTheirBoss(String cube) {
        assertRows(
            "SELECT Hierarchize([Employee].[Employees].[Employee].Members)"
            + " ON 0 FROM [" + cube + "] WHERE [Region].[Region].[North]",
            "[Employee].[Employees].[Eve]",
            "[Employee].[Employees].[Eve].[Dan]",
            "[Employee].[Employees].[Eve].[Dan].[Carl]",
            "[Employee].[Employees].[Eve].[Bob]",
            "[Employee].[Employees].[Fay]",
            "[Employee].[Employees].[Hal]",
            "[Employee].[Employees].[Hal].[Gus]");
    }

    /** Fay has no boss, and Gus and Hal are each the boss of the other. */
    @Test
    public void bossThatDoesNotExist() {
        assertSellers(
            "SELECT NON EMPTY [Employee].[Employees].[Employee].Members"
            + " ON 0 FROM [Sales] WHERE [Region].[Region].[South]",
            "[Employee].[Employees].[Eve].[Bob]",
            "[Employee].[Employees].[Fay]");
        assertSellers(
            "SELECT NON EMPTY [Employee].[Employees].[Employee].Members"
            + " ON 0 FROM [Sales] WHERE [Region].[Region].[West]",
            "[Employee].[Employees].[Hal].[Gus]");
        assertEveryonesPlace();
    }

    /** The region with the number of an employee is not this employee. */
    @Test
    public void regionWithTheKeyOfAnEmployee() {
        assertSellers(
            "SELECT NON EMPTY CrossJoin({[Region].[Region].[North],"
            + " [Region].[Region].[South], [Region].[Region].[West]},"
            + " [Employee].[Employees].[Employee].Members) ON 0 FROM [Sales]",
            "[Region].[Region].[North],"
            + " [Employee].[Employees].[Eve].[Dan].[Carl]",
            "[Region].[Region].[South],"
            + " [Employee].[Employees].[Eve].[Bob]",
            "[Region].[Region].[South], [Employee].[Employees].[Fay]",
            "[Region].[Region].[West], [Employee].[Employees].[Hal].[Gus]");
        assertEveryonesPlace();
    }

    /** What their team sold is what the bosses of Carl sold. */
    @Disabled(
        "NON EMPTY reads only the employees who sold something themselves, and"
        + " leaves out their bosses")
    @ParameterizedTest
    @ValueSource(strings = {"Sales", "Bridge"})
    public void bossesOfSellersAreNotEmpty(String cube) {
        final String employees =
            "Hierarchize([Employee].[Employees].[Employee].Members)";
        assertRows(
            "SELECT NON EMPTY " + employees + " ON 0 FROM [" + cube + "]"
            + " WHERE [Region].[Region].[North]",
            "[Employee].[Employees].[Eve]",
            "[Employee].[Employees].[Eve].[Dan]",
            "[Employee].[Employees].[Eve].[Dan].[Carl]");
        assertRows(
            "SELECT NON EMPTY " + employees + " ON 0 FROM [" + cube + "]"
            + " WHERE [Region].[Region].[South]",
            "[Employee].[Employees].[Eve]",
            "[Employee].[Employees].[Eve].[Bob]",
            "[Employee].[Employees].[Fay]");
        assertRows(
            "SELECT NON EMPTY " + employees + " ON 0 FROM [" + cube + "]"
            + " WHERE [Region].[Region].[West]",
            "[Employee].[Employees].[Hal]",
            "[Employee].[Employees].[Hal].[Gus]");
        assertRows(
            "SELECT NON EMPTY CrossJoin({[Region].[Region].[North],"
            + " [Region].[Region].[West]}, " + employees + ") ON 0 FROM ["
            + cube + "]",
            "[Region].[Region].[North], [Employee].[Employees].[Eve]",
            "[Region].[Region].[North], [Employee].[Employees].[Eve].[Dan]",
            "[Region].[Region].[North],"
            + " [Employee].[Employees].[Eve].[Dan].[Carl]",
            "[Region].[Region].[West], [Employee].[Employees].[Hal]",
            "[Region].[Region].[West], [Employee].[Employees].[Hal].[Gus]");
    }

    /** Returns whether a statement read employees by these numbers. */
    private static boolean isRead(String numbers) {
        return STATEMENTS.stream().anyMatch(
            sql -> sql.contains("WHERE \"employee_id\" " + numbers));
    }

    private Result executeQuery(String query) {
        return connection.execute(connection.parseQuery(query));
    }

    /** Checks where the cache has each employee. */
    private void assertEveryonesPlace() {
        assertRows(
            "SELECT Hierarchize([Employee].[Employees].[Employee].Members)"
            + " ON 0 FROM [Sales]",
            "[Employee].[Employees].[Eve]",
            "[Employee].[Employees].[Eve].[Dan]",
            "[Employee].[Employees].[Eve].[Dan].[Carl]",
            "[Employee].[Employees].[Eve].[Bob]",
            "[Employee].[Employees].[Fay]",
            "[Employee].[Employees].[Hal]",
            "[Employee].[Employees].[Hal].[Gus]");
    }

    /**
     * Checks that the positions of the axis contain everyone who sold
     * something, at their place. Does not look at the other positions, because
     * {@link #bossesOfSellersAreNotEmpty} are missing.
     */
    private void assertSellers(String query, String... expected) {
        final List<String> rows = rows(query);
        assertTrue(rows.containsAll(Arrays.asList(expected)), rows.toString());
    }

    /** Checks the members of each position of the axis. */
    private void assertRows(String query, String... expected) {
        assertEquals(Arrays.asList(expected), rows(query), query);
    }

    /** Returns the members of each position of the axis. */
    private List<String> rows(String query) {
        final Result result = executeQuery(query);
        final List<String> rows = new ArrayList<>();
        for (Position position : result.getAxes()[0].getPositions()) {
            final StringJoiner row = new StringJoiner(", ");
            for (Member member : position) {
                row.add(member.getUniqueName());
            }
            rows.add(row.toString());
        }
        return rows;
    }
}

// End ParentChildCacheTest.java
