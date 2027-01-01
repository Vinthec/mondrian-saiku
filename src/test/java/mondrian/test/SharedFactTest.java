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
import mondrian.rolap.RolapConnection;

import org.junit.jupiter.api.*;

import java.sql.SQLException;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests sets of members, on PostgreSQL, if a fact belongs to several members or
 * several facts repeat a value.
 *
 * <p>The facts are accounts. Alice and Bob share account 1, and Alice and Carol
 * share account 3. Nobody owns account 5. Accounts 3 and 4 repeat the balance
 * of one contract, and all accounts repeat the fee of their city. Some accounts
 * have a note.
 *
 * <pre>
 * account  region  balance  contract  city  fee  note  owners
 *    1     North     1000       1     Aix    5   a    Alice, Bob
 *    2     South      500       2     Aix    5        Bob
 *    3     North      300       3     Bonn   7   b    Alice, Carol
 *    4     North      300       3     Bonn   7        Carol
 *    5     South       50       5     Aix    5   c
 * </pre>
 *
 * <p>In the cube Accounts, two owners have half of an account each. In the cube
 * Whole Accounts, each of them has all of it.
 *
 * <p>The goal is 100 in the north and 20 in the south. It has no owners.
 */
public class SharedFactTest {
    private static String url;
    private static java.sql.Connection database;
    private static Connection connection;

    @BeforeAll
    public static void setUp() throws SQLException {
        url = TestPostgres.createDatabase();
        database =
            java.sql.DriverManager.getConnection(url, TestPostgres.USER, "");
        execute(
            "create table region as select *"
            + " from (values ('North'), ('South')) v (region_id)");
        execute(
            "create table customer as select *"
            + " from (values ('Alice'), ('Bob'), ('Carol')) v (customer_id)");
        execute(
            "create table owner as select account_id, customer_id,"
            + " cast(weight as numeric(3, 2)) as weight from (values"
            + " (1, 'Alice', 0.5), (1, 'Bob', 0.5), (2, 'Bob', 1),"
            + " (3, 'Alice', 0.5), (3, 'Carol', 0.5), (4, 'Carol', 1))"
            + " v (account_id, customer_id, weight)");
        execute(
            "create table account as select * from (values"
            + " (1, 'North', 1000, 1, 'Aix', 5, 'a'),"
            + " (2, 'South', 500, 2, 'Aix', 5, null),"
            + " (3, 'North', 300, 3, 'Bonn', 7, 'b'),"
            + " (4, 'North', 300, 3, 'Bonn', 7, null),"
            + " (5, 'South', 50, 5, 'Aix', 5, 'c'))"
            + " v (account_id, region_id, balance, contract_id, city, fee,"
            + " note)");
        execute(
            "create table goal as select *"
            + " from (values ('North', 100), ('South', 20))"
            + " v (region_id, goal)");
        connection = TestPostgres.connect(url, createSchema());
    }

    private static String createSchema() {
        final String measures =
            "<Measure name='Balance' column='balance' aggregator='sum'/>"
            + "<Measure name='Contract Balance' column='balance'"
            + " aggregator='sum' distinctKeyColumn='contract_id'/>"
            + "<Measure name='Contract Average' column='balance'"
            + " aggregator='avg' distinctKeyColumn='contract_id'/>"
            + "<Measure name='City Fee' column='fee'"
            + " aggregator='sum' distinctKeyColumn='city'/>"
            + "<Measure name='Cities' column='city'"
            + " aggregator='distinct-count'/>"
            + "<Measure name='Balances' column='balance'"
            + " aggregator='distinct-count'/>"
            + "<Measure name='Count' aggregator='count'/>"
            + "<Measure name='Notes' column='note' aggregator='count'/>";
        final String links =
            "<ForeignKeyLink dimension='Region' foreignKeyColumn='region_id'/>"
            + "<BridgeLink dimension='Customer' bridgeTable='owner'"
            + " factForeignKeyColumn='account_id'"
            + " bridgeFactKeyColumn='account_id'"
            + " bridgeDimensionKeyColumn='customer_id'";
        final String dimensions =
            "<Dimensions><Dimension source='Customer'/>"
            + "<Dimension source='Region'/></Dimensions>";
        return "<Schema name='Bank' metamodelVersion='4.0'><PhysicalSchema>"
            + "<Table name='account'><Key><Column name='account_id'/></Key>"
            + "</Table><Table name='owner'/><Table name='customer'/>"
            + "<Table name='region'/><Table name='goal'/></PhysicalSchema>"
            + "<Dimension name='Customer' table='customer' key='Customer'>"
            + "<Attributes><Attribute name='Customer'"
            + " keyColumn='customer_id'/></Attributes></Dimension>"
            + "<Dimension name='Region' table='region' key='Region'>"
            + "<Attributes><Attribute name='Region' keyColumn='region_id'/>"
            + "</Attributes></Dimension>"
            + "<Cube name='Accounts'>" + dimensions + "<MeasureGroups>"
            + "<MeasureGroup name='Accounts' table='account'><Measures>"
            + measures + "</Measures><DimensionLinks>" + links
            + " aggregation='weighted' weightColumn='weight'/>"
            + "</DimensionLinks></MeasureGroup>"
            + "<MeasureGroup name='Goals' table='goal'><Measures>"
            + "<Measure name='Goal' column='goal' aggregator='sum'/>"
            + "</Measures><DimensionLinks>"
            + "<ForeignKeyLink dimension='Region'"
            + " foreignKeyColumn='region_id'/><NoLink dimension='Customer'/>"
            + "</DimensionLinks></MeasureGroup></MeasureGroups></Cube>"
            + "<Cube name='Whole Accounts'>" + dimensions + "<MeasureGroups>"
            + "<MeasureGroup name='Accounts' table='account'><Measures>"
            + measures + "</Measures><DimensionLinks>" + links
            + "/></DimensionLinks></MeasureGroup></MeasureGroups></Cube>"
            + "<Role name='Carol'><SchemaGrant access='all'>"
            + "<CubeGrant cube='Accounts' access='all'>"
            + "<HierarchyGrant hierarchy='[Customer].[Customer]'"
            + " access='custom' rollupPolicy='full'><MemberGrant"
            + " member='[Customer].[Customer].[Carol]' access='all'/>"
            + "</HierarchyGrant></CubeGrant></SchemaGrant></Role></Schema>";
    }

    private static void execute(String sql) throws SQLException {
        try (Statement statement = database.createStatement()) {
            statement.execute(sql);
        }
    }

    @AfterAll
    public static void tearDown() throws SQLException {
        connection.close();
        database.close();
    }

    /**
     * A question may have measures that count each value of a key once,
     * measures of another key, and measures of all facts.
     */
    @Test
    public void measuresOfDifferentKeys() {
        final String columns =
            "SELECT {[Measures].[Balance], [Measures].[Contract Balance],"
            + " [Measures].[Contract Average], [Measures].[City Fee]} ON 0";
        assertValues(
            columns + ", [Region].[Region].Members ON 1 FROM [Accounts]",
            2150, 1850, 462.5, 12,
            1600, 1300, 650, 12,
            550, 550, 275, 5);
        assertValues(
            columns + " FROM [Accounts] WHERE"
            + " {[Region].[Region].[North], [Region].[Region].[South]}",
            2150, 1850, 462.5, 12);
    }

    /**
     * Carol owns both accounts of contract 3, whose balance counts once, and
     * both accounts of Bob are in Aix, whose fee counts once.
     */
    @Test
    public void keysOfOwners() {
        final String columns =
            "SELECT {[Measures].[Contract Balance],"
            + " [Measures].[Contract Average], [Measures].[City Fee],"
            + " [Measures].[Balance]} ON 0";
        assertValues(
            columns + ", [Customer].[Customer].Members ON 1"
            + " FROM [Whole Accounts]",
            1850, 462.5, 12, 2150,
            1300, 650, 12, 1300,
            1500, 750, 5, 1500,
            300, 300, 7, 600);
        assertValues(
            columns + " FROM [Whole Accounts] WHERE"
            + " {[Customer].[Customer].[Alice], [Customer].[Customer].[Carol]}",
            1300, 650, 12, 1600);
    }

    /**
     * Carol has half of one account of contract 3, and all of the other. No
     * share of the contract follows from that.
     */
    @Test
    public void keysOfOwnersWithShares() {
        final String columns = "SELECT {[Measures].[Contract Balance]} ON 0";
        assertValues(
            columns + ", [Region].[Region].Members ON 1 FROM [Accounts]",
            1850, 1300, 550);
        assertNoShares(
            connection,
            columns + " FROM [Accounts] WHERE [Customer].[Customer].[Carol]");
        // A role that sees only Carol reads the accounts through the same
        // table.
        final RolapConnection ofCarol =
            (RolapConnection) TestPostgres.connect(url, createSchema());
        ofCarol.setRole(ofCarol.getSchema().lookupRole("Carol"));
        assertNoShares(ofCarol, columns + " FROM [Accounts]");
        ofCarol.close();
    }

    private static void assertNoShares(Connection connection, String query) {
        Throwable e =
            assertThrows(
                MondrianException.class,
                () -> connection.execute(connection.parseQuery(query)));
        while (e.getCause() != null) {
            e = e.getCause();
        }
        assertTrue(
            e.getMessage().contains("each value of 'contract_id' once"),
            e.getMessage());
    }

    /** The share that an owner has does not make another value. */
    @Test
    public void distinctCountOfOwners() {
        final String columns =
            "SELECT {[Measures].[Cities], [Measures].[Balances],"
            + " [Measures].[Balance]} ON 0";
        assertValues(
            columns + ", [Customer].[Customer].[Customer].Members ON 1"
            + " FROM [Accounts]",
            2, 2, 650,
            1, 2, 1000,
            1, 1, 450);
        assertValues(
            columns + " FROM [Accounts] WHERE"
            + " {[Customer].[Customer].[Alice], [Customer].[Customer].[Carol]}",
            2, 2, 1100);
        assertValues(
            "WITH MEMBER [Customer].[Customer].[Both] AS"
            + " Aggregate({[Customer].[Customer].[Alice],"
            + " [Customer].[Customer].[Bob]}) " + columns
            + " FROM [Accounts] WHERE [Customer].[Customer].[Both]",
            2, 3, 1650);
    }

    /**
     * An account counts as one for each of its owners, and as one for both of
     * them, whatever their shares are.
     */
    @Test
    public void countOfOwners() {
        final String columns =
            "SELECT {[Measures].[Count], [Measures].[Notes],"
            + " [Measures].[Balance]} ON 0";
        assertValues(
            columns + ", [Customer].[Customer].Members ON 1 FROM [Accounts]",
            5, 3, 2150,
            2, 2, 650,
            2, 1, 1000,
            2, 1, 450);
        assertValues(
            columns + " FROM [Accounts] WHERE"
            + " {[Customer].[Customer].[Alice], [Customer].[Customer].[Carol]}",
            3, 2, 1100);
        assertValues(
            columns + ", [Region].[Region].[Region].Members ON 1"
            + " FROM [Accounts] WHERE"
            + " {[Customer].[Customer].[Alice], [Customer].[Customer].[Bob]}",
            2, 2, 1150,
            1, 0, 500);
    }

    /** An account that nobody owns counts in full if its region does. */
    @Test
    public void ownersOrRegion() {
        final String columns =
            "SELECT {[Measures].[Balance], [Measures].[Count],"
            + " [Measures].[Balances]} ON 0";
        final String tuples =
            "{([Customer].[Customer].[Alice], [Region].[Region].DefaultMember),"
            + " ([Customer].[Customer].DefaultMember,"
            + " [Region].[Region].[South])}";
        assertValues(
            columns + " FROM [Accounts] WHERE " + tuples,
            1200, 4, 4);
        assertValues(
            "WITH MEMBER [Customer].[Customer].[Group] AS"
            + " Aggregate(" + tuples + ") " + columns
            + " FROM [Accounts] WHERE [Customer].[Customer].[Group]",
            1200, 4, 4);
    }

    /**
     * ValidMeasure leaves out the owners, and keeps the regions of the same
     * set.
     */
    @Test
    public void validMeasureOfOwners() {
        final String question =
            "WITH MEMBER [Measures].[Valid] AS ValidMeasure([Measures].[Goal])"
            + " SELECT {[Measures].[Valid]} ON 0 FROM [Accounts] WHERE ";
        assertValues(
            question
            + "{[Customer].[Customer].[Alice], [Customer].[Customer].[Bob]}",
            120);
        assertValues(
            question
            + "{([Customer].[Customer].[Alice], [Region].[Region].[North]),"
            + " ([Customer].[Customer].[Bob], [Region].[Region].[North])}",
            100);
        assertValues(
            question
            + "{([Customer].[Customer].[Alice], [Region].[Region].[North]),"
            + " ([Customer].[Customer].[Bob], [Region].[Region].[South])}",
            120);
    }

    /** Checks the value of each cell, row by row. */
    private static void assertValues(String query, double... expected) {
        final Result result = connection.execute(connection.parseQuery(query));
        final int columnCount = result.getAxes()[0].getPositions().size();
        final int axisCount = result.getAxes().length;
        final double[] values = new double[expected.length];
        for (int i = 0; i < values.length; i++) {
            final int column = i % columnCount;
            final Cell cell =
                result.getCell(
                    axisCount == 1
                        ? new int[] {column}
                        : new int[] {column, i / columnCount});
            values[i] = ((Number) cell.getValue()).doubleValue();
        }
        assertArrayEquals(expected, values, 0.0001, query);
    }
}

// End SharedFactTest.java
