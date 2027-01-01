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

import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.*;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Tests, on PostgreSQL, when a measure is known although its facts do not have
 * a dimension. The expected values come from SQL that the test writes.
 *
 * <p>Sales have a customer and a region, goals only a region. So the goal of a
 * customer is not known, but that of all customers is. In the cube Ignoring,
 * the measure group of the goals ignores customers.
 */
public class UnrelatedDimensionTest {
    /** Measures of the goals, in the order of {@link #VALUES}. */
    private static final String MEASURES =
        "{[Measures].[Goal], [Measures].[Goals], [Measures].[Smallest],"
        + " [Measures].[Largest], [Measures].[Mean], [Measures].[Kinds]}";

    private static final String VALUES =
        "select sum(goal), count(*), min(goal), max(goal), avg(goal),"
        + " count(distinct kind) from goal";

    /** Whether each measure counts a fact once, even if a list has it twice. */
    private static final boolean[] COUNTS_ONCE =
        {false, false, true, true, true, true};

    private static final Object UNKNOWN = Undefined.UNKNOWN;

    private static java.sql.Connection database;
    private static Connection connection;

    private final PropertySaver properties = new PropertySaver();

    @BeforeAll
    public static void setUp() throws SQLException {
        final String url = TestPostgres.createDatabase();
        database = DriverManager.getConnection(url, TestPostgres.USER, "");
        execute(
            "create table customer as select * from (values"
            + " (1, 'Alice'), (2, 'Bob')) v (customer_id, name)");
        execute(
            "create table region as select * from (values"
            + " ('North'), ('South')) v (region_id)");
        execute(
            "create table sale as select * from (values"
            + " (1, 'North', 3), (2, 'South', 4))"
            + " v (customer_id, region_id, units)");
        execute(
            "create table goal as select * from (values"
            + " ('North', 100, 'a'), ('North', 50, 'b'), ('South', 30, 'a'))"
            + " v (region_id, goal, kind)");
        connection = TestPostgres.connect(url, createSchema());
    }

    private static String createSchema() {
        return "<Schema name='Goals' metamodelVersion='4.0'><PhysicalSchema>"
            + "<Table name='customer'><Key><Column name='customer_id'/></Key>"
            + "</Table><Table name='region'><Key><Column name='region_id'/>"
            + "</Key></Table><Table name='sale'/><Table name='goal'/>"
            + "</PhysicalSchema>"
            + "<Dimension name='Customer' table='customer' key='Customer'>"
            + "<Attributes><Attribute name='Customer' keyColumn='customer_id'"
            + " nameColumn='name'/></Attributes></Dimension>"
            + "<Dimension name='Region' table='region' key='Region'>"
            + "<Attributes><Attribute name='Region' keyColumn='region_id'/>"
            + "</Attributes></Dimension>"
            + createCube("Sales and Goals", false)
            + createCube("Ignoring", true)
            + "</Schema>";
    }

    private static String createCube(String name, boolean ignoresCustomers) {
        final String regionLink =
            "<ForeignKeyLink dimension='Region'"
            + " foreignKeyColumn='region_id'/>";
        return "<Cube name='" + name + "'><Dimensions>"
            + "<Dimension source='Customer'/><Dimension source='Region'/>"
            + "</Dimensions><MeasureGroups>"
            + "<MeasureGroup name='Sales' table='sale'><Measures>"
            + "<Measure name='Units' column='units' aggregator='sum'/>"
            + "</Measures><DimensionLinks>" + regionLink
            + "<ForeignKeyLink dimension='Customer'"
            + " foreignKeyColumn='customer_id'/></DimensionLinks>"
            + "</MeasureGroup><MeasureGroup name='Goals' table='goal'"
            + " ignoreUnrelatedDimensions='" + ignoresCustomers + "'><Measures>"
            + "<Measure name='Goal' column='goal' aggregator='sum'/>"
            + "<Measure name='Goals' aggregator='count'/>"
            + "<Measure name='Smallest' column='goal' aggregator='min'/>"
            + "<Measure name='Largest' column='goal' aggregator='max'/>"
            + "<Measure name='Mean' column='goal' aggregator='avg'/>"
            + "<Measure name='Kinds' column='kind'"
            + " aggregator='distinct-count'/>"
            + "</Measures><DimensionLinks>" + regionLink
            + "<NoLink dimension='Customer'/></DimensionLinks></MeasureGroup>"
            + "</MeasureGroups></Cube>";
    }

    private static void execute(String sql) throws SQLException {
        try (Statement statement = database.createStatement()) {
            statement.execute(sql);
        }
    }

    @AfterEach
    public void resetProperties() {
        properties.reset();
    }

    @AfterAll
    public static void tearDown() throws SQLException {
        connection.close();
        database.close();
    }

    private void setIgnoreMeasure(boolean value) {
        properties.set(
            properties.props.IgnoreMeasureForNonJoiningDimension, value);
    }

    /**
     * All customers contain Alice, so her facts make no difference to a measure
     * that counts each fact once. A sum has them twice.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    public void listWithAllMember(boolean ignoreMeasure) throws SQLException {
        setIgnoreMeasure(ignoreMeasure);
        final String select =
            " SELECT " + MEASURES + " ON 0 FROM [Sales and Goals] WHERE ";
        for (String customers
            : new String[] {
                "[Customer].[Customer].Members",
                "{[Customer].[Customer].[Alice],"
                + " [Customer].[Customer].[All Customer]}"})
        {
            assertEquals(
                unlessCountedTwice(read(VALUES)),
                ask(
                    "WITH MEMBER [Customer].[Customer].[List] AS Aggregate("
                    + customers + ")" + select
                    + "[Customer].[Customer].[List]"));
            assertEquals(
                unlessCountedTwice(
                    read(VALUES + " where region_id = 'North'")),
                ask(
                    "WITH MEMBER [Customer].[Customer].[List] AS Aggregate("
                    + "CrossJoin(" + customers
                    + ", {[Region].[Region].[North]}))" + select
                    + "[Customer].[Customer].[List]"));
            // In a slicer, each fact counts once for all measures.
            assertEquals(
                read(VALUES), ask(select + "{" + customers + "}"));
        }
        assertEquals(
            Collections.nCopies(COUNTS_ONCE.length, UNKNOWN),
            ask(
                "WITH MEMBER [Customer].[Customer].[List] AS"
                + " Aggregate([Customer].[Customer].[Customer].Members)"
                + select + "[Customer].[Customer].[List]"));
    }

    /** The goal of all customers is known, whatever the setting is. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    public void allMember(boolean ignoreMeasure) throws SQLException {
        setIgnoreMeasure(ignoreMeasure);
        for (String formula
            : new String[] {
                "Aggregate({[Customer].[Customer].[All Customer]})",
                "([Customer].[Customer].[All Customer],"
                + " [Region].[Region].[All Region])",
                "[Customer].[Customer].[All Customer]"})
        {
            assertEquals(
                read(VALUES),
                ask(
                    "WITH MEMBER [Customer].[Customer].[X] AS " + formula
                    + " SELECT " + MEASURES + " ON 0 FROM [Sales and Goals]"
                    + " WHERE [Customer].[Customer].[X]"));
        }
        assertEquals(
            Collections.nCopies(COUNTS_ONCE.length, UNKNOWN),
            ask(
                "SELECT " + MEASURES + " ON 0 FROM [Sales and Goals]"
                + " WHERE [Customer].[Customer].[Alice]"));
    }

    /**
     * If the goals ignore customers, those of Alice are not zero: they are not
     * known, or all goals if the setting says so.
     */
    @Test
    public void memberOfIgnoredDimension() throws SQLException {
        final String[] queries = {
            "SELECT " + MEASURES + " ON 0 FROM [Ignoring]"
            + " WHERE [Customer].[Customer].[Alice]",
            "WITH MEMBER [Customer].[Customer].[X] AS"
            + " ([Customer].[Customer].[Alice], [Region].[Region].[All Region])"
            + " SELECT " + MEASURES + " ON 0 FROM [Ignoring]"
            + " WHERE [Customer].[Customer].[X]"};
        for (String query : queries) {
            setIgnoreMeasure(false);
            assertEquals(
                Collections.nCopies(COUNTS_ONCE.length, UNKNOWN), ask(query));
            setIgnoreMeasure(true);
            assertEquals(read(VALUES), ask(query));
        }
        // An aggregate leaves out the customers, whatever the setting is.
        for (boolean ignoreMeasure : new boolean[] {false, true}) {
            setIgnoreMeasure(ignoreMeasure);
            assertEquals(
                read(VALUES),
                ask(
                    "SELECT " + MEASURES + " ON 0 FROM [Ignoring] WHERE"
                    + " {[Customer].[Customer].[Customer].Members}"));
        }
    }

    /** The cell of an ignored customer shows the facts that it is made of. */
    @Test
    public void drillThroughIgnoredDimension() throws SQLException {
        setIgnoreMeasure(true);
        final Cell cell =
            connection.execute(
                connection.parseQuery(
                    "SELECT {[Measures].[Goal]} ON 0 FROM [Ignoring]"
                    + " WHERE ([Customer].[Customer].[Alice],"
                    + " [Region].[Region].[North])")).getCell(new int[] {0});
        assertEquals(
            read("select sum(goal), count(*) from goal"
                 + " where region_id = 'North'"),
            Arrays.asList(
                ((Number) cell.getValue()).doubleValue(),
                (double) cell.getDrillThroughCount()));
    }

    private static List<Object> unlessCountedTwice(List<Object> values) {
        final List<Object> expected = new ArrayList<>();
        for (int i = 0; i < values.size(); i++) {
            expected.add(COUNTS_ONCE[i] ? values.get(i) : UNKNOWN);
        }
        return expected;
    }

    /** Returns the values of the only row of a statement. */
    private static List<Object> read(String sql) throws SQLException {
        try (Statement statement = database.createStatement();
            ResultSet resultSet = statement.executeQuery(sql))
        {
            resultSet.next();
            final List<Object> values = new ArrayList<>();
            for (int i = 1;
                i <= resultSet.getMetaData().getColumnCount();
                i++)
            {
                values.add(resultSet.getDouble(i));
            }
            return values;
        }
    }

    /** Returns the values of the cells of an axis, or why there is none. */
    private static List<Object> ask(String query) {
        final Result result = connection.execute(connection.parseQuery(query));
        final List<Object> values = new ArrayList<>();
        for (int i = 0; i < result.getAxes()[0].getPositions().size(); i++) {
            final Cell cell = result.getCell(new int[] {i});
            values.add(
                cell.getUndefined() != null ? cell.getUndefined()
                : cell.getValue() instanceof Number
                    ? (Object) ((Number) cell.getValue()).doubleValue()
                    : cell.getValue());
        }
        return values;
    }
}

// End UnrelatedDimensionTest.java
