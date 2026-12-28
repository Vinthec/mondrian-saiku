/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// All Rights Reserved.
*/
package mondrian.test.oracle;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Cube over a few days and products, whose facts are drawn at random. It is
 * small enough for {@link Calculator} to read all facts for every value.
 */
final class SmallCube {
    static final String NAME = "Shop";
    /** Each cube is a schema and a database of its own. */
    private static final AtomicInteger COUNTER = new AtomicInteger();
    private static final int QUARTERS = 2;
    private static final int MONTHS = 4;
    private static final int DAYS = 12;
    private static final int CATEGORIES = 3;
    private static final int PRODUCTS = 7;

    /** Levels of the cube, from the coarsest to the finest of a dimension. */
    enum Level {
        QUARTER("[Time].[Calendar]", "Quarter"),
        MONTH("[Time].[Calendar]", "Month"),
        DAY("[Time].[Calendar]", "Day"),
        CATEGORY("[Product].[Catalog]", "Category"),
        PRODUCT("[Product].[Catalog]", "Product");

        private final String hierarchy;
        private final String caption;

        Level(String hierarchy, String caption) {
            this.hierarchy = hierarchy;
            this.caption = caption;
        }

        boolean isTime() {
            return compareTo(DAY) <= 0;
        }

        String toMdx() {
            return hierarchy + ".[" + caption + "]";
        }
    }

    /** Member of a level, and the days or the products that it stands for. */
    static final class Member {
        final Level level;
        final String uniqueName;
        /** Keys, at the finest level of the dimension. */
        final Set<Integer> leaves;

        private Member(Level level, String path, Set<Integer> leaves) {
            this.level = level;
            this.uniqueName = level.hierarchy + path;
            this.leaves = leaves;
        }
    }

    /** Row of the fact table. */
    static final class Fact {
        final int day;
        final int product;
        /** Null if the row has no amount. */
        final Double amount;

        Fact(int day, int product, Double amount) {
            this.day = day;
            this.product = product;
            this.amount = amount;
        }
    }

    final List<Fact> facts = new ArrayList<Fact>();
    private final Map<Level, List<Member>> members =
        new EnumMap<Level, List<Member>>(Level.class);
    private final boolean dense;
    private final String name;
    private final String jdbcUrl;
    /** Keeps the in-memory database open. */
    private final Connection connection;

    /**
     * Creates a cube and its database.
     *
     * @param random Where the facts come from
     * @param dense Whether each product has an amount other than zero every
     *     day; if not, days, products and amounts are missing
     */
    SmallCube(Random random, boolean dense) throws SQLException {
        this.dense = dense;
        for (Level level : Level.values()) {
            members.put(level, new ArrayList<Member>());
        }
        for (int day = 1; day <= DAYS; day++) {
            final String quarter = path("", quarterOf(day));
            final String month = path(quarter, monthOf(day));
            add(Level.QUARTER, quarter, day);
            add(Level.MONTH, month, day);
            add(Level.DAY, path(month, day), day);
        }
        for (int product = 1; product <= PRODUCTS; product++) {
            final String category = path("", categoryOf(product));
            add(Level.CATEGORY, category, product);
            add(Level.PRODUCT, path(category, product), product);
        }
        if (dense) {
            for (int day = 1; day <= DAYS; day++) {
                for (int product = 1; product <= PRODUCTS; product++) {
                    addFact(day, product, 1d + random.nextInt(9));
                }
            }
        } else {
            for (int i = 0; i < 16; i++) {
                addFact(
                    1 + random.nextInt(DAYS),
                    // The last category has no facts.
                    1 + random.nextInt(PRODUCTS - 1),
                    random.nextInt(8) == 0 ? null : random.nextInt(13) - 4d);
            }
        }
        name = "cube" + COUNTER.incrementAndGet();
        jdbcUrl = "jdbc:hsqldb:mem:" + name;
        final org.hsqldb.jdbc.jdbcDataSource dataSource =
            new org.hsqldb.jdbc.jdbcDataSource();
        dataSource.setDatabase(jdbcUrl);
        connection = dataSource.getConnection("sa", "");
        load();
    }

    private static int monthOf(int day) {
        return 1 + (day - 1) * MONTHS / DAYS;
    }

    private static int quarterOf(int day) {
        return 1 + (day - 1) * QUARTERS / DAYS;
    }

    private static int categoryOf(int product) {
        return Math.min(CATEGORIES, 1 + (product - 1) / 3);
    }

    private static String path(String parent, int key) {
        return parent + ".[" + key + "]";
    }

    private void add(Level level, String path, int leaf) {
        final List<Member> list = members.get(level);
        final Member last = list.isEmpty() ? null : list.get(list.size() - 1);
        if (last != null && last.uniqueName.equals(level.hierarchy + path)) {
            last.leaves.add(leaf);
        } else {
            list.add(
                new Member(
                    level, path,
                    new TreeSet<Integer>(Collections.singleton(leaf))));
        }
    }

    private void addFact(int day, int product, Double amount) {
        facts.add(new Fact(day, product, amount));
    }

    /** Members of a level, in their natural order. */
    List<Member> members(Level level) {
        return members.get(level);
    }

    /** Whether every stored measure is a positive number everywhere. */
    boolean isDense() {
        return dense;
    }

    private void load() throws SQLException {
        final Statement statement = connection.createStatement();
        try {
            statement.execute(
                "CREATE TABLE \"calendar\" (\"day\" INTEGER PRIMARY KEY,"
                + " \"month\" INTEGER, \"quarter\" INTEGER)");
            statement.execute(
                "CREATE TABLE \"product\" (\"product\" INTEGER PRIMARY KEY,"
                + " \"category\" INTEGER)");
            statement.execute(
                "CREATE TABLE \"sale\" (\"day\" INTEGER,"
                + " \"product\" INTEGER, \"amount\" DOUBLE)");
            for (int day = 1; day <= DAYS; day++) {
                statement.execute(
                    "INSERT INTO \"calendar\" VALUES (" + day + ", "
                    + monthOf(day) + ", " + quarterOf(day) + ")");
            }
            for (int product = 1; product <= PRODUCTS; product++) {
                statement.execute(
                    "INSERT INTO \"product\" VALUES (" + product + ", "
                    + categoryOf(product) + ")");
            }
        } finally {
            statement.close();
        }
        final PreparedStatement insert =
            connection.prepareStatement("INSERT INTO \"sale\" VALUES (?, ?, ?)");
        try {
            for (Fact fact : facts) {
                insert.setInt(1, fact.day);
                insert.setInt(2, fact.product);
                insert.setObject(3, fact.amount, java.sql.Types.DOUBLE);
                insert.execute();
            }
        } finally {
            insert.close();
        }
    }

    void close() throws SQLException {
        final Statement statement = connection.createStatement();
        statement.execute("SHUTDOWN");
        statement.close();
        connection.close();
    }

    /** Properties of a connection to an engine that serves this cube. */
    Properties connectProperties() {
        final Properties properties = new Properties();
        properties.setProperty("Provider", "mondrian");
        properties.setProperty("Jdbc", jdbcUrl);
        properties.setProperty("JdbcUser", "sa");
        properties.setProperty("JdbcPassword", "");
        properties.setProperty("CatalogContent", schema());
        return properties;
    }

    private String schema() {
        final StringBuilder measures = new StringBuilder();
        for (Measure measure : Measure.values()) {
            measures.append("        ").append(measure.toXml()).append("\n");
        }
        return "<?xml version='1.0'?>\n"
            + "<Schema name='" + name + "' metamodelVersion='4.0'>\n"
            + "  <PhysicalSchema>\n"
            + "    <Table name='calendar'><Key><Column name='day'/></Key></Table>\n"
            + "    <Table name='product'><Key><Column name='product'/></Key></Table>\n"
            + "    <Table name='sale'/>\n"
            + "  </PhysicalSchema>\n"
            + "  <Cube name='" + NAME + "'>\n"
            + "    <Dimensions>\n"
            + "      <Dimension name='Time' table='calendar' key='Day'>\n"
            + "        <Attributes>\n"
            + "          <Attribute name='Quarter' keyColumn='quarter' hasHierarchy='false'/>\n"
            + "          <Attribute name='Month' keyColumn='month' hasHierarchy='false'/>\n"
            + "          <Attribute name='Day' keyColumn='day' hasHierarchy='false'/>\n"
            + "        </Attributes>\n"
            + "        <Hierarchies>\n"
            + "          <Hierarchy name='Calendar' allMemberName='All Days'>\n"
            + "            <Level attribute='Quarter'/>\n"
            + "            <Level attribute='Month'/>\n"
            + "            <Level attribute='Day'/>\n"
            + "          </Hierarchy>\n"
            + "        </Hierarchies>\n"
            + "      </Dimension>\n"
            + "      <Dimension name='Product' table='product' key='Product'>\n"
            + "        <Attributes>\n"
            + "          <Attribute name='Category' keyColumn='category' hasHierarchy='false'/>\n"
            + "          <Attribute name='Product' keyColumn='product' hasHierarchy='false'/>\n"
            + "        </Attributes>\n"
            + "        <Hierarchies>\n"
            + "          <Hierarchy name='Catalog' allMemberName='All Products'>\n"
            + "            <Level attribute='Category'/>\n"
            + "            <Level attribute='Product'/>\n"
            + "          </Hierarchy>\n"
            + "        </Hierarchies>\n"
            + "      </Dimension>\n"
            + "    </Dimensions>\n"
            + "    <MeasureGroups>\n"
            + "      <MeasureGroup name='Sales' table='sale'>\n"
            + "        <Measures>\n"
            + measures
            + "        </Measures>\n"
            + "        <DimensionLinks>\n"
            + "          <ForeignKeyLink dimension='Time' foreignKeyColumn='day'/>\n"
            + "          <ForeignKeyLink dimension='Product' foreignKeyColumn='product'/>\n"
            + "        </DimensionLinks>\n"
            + "      </MeasureGroup>\n"
            + "    </MeasureGroups>\n"
            + "  </Cube>\n"
            + "</Schema>\n";
    }

    /** Stored measures. */
    enum Measure {
        SALES("Sales", "sum", "amount"),
        ROWS("Rows", "count", null),
        AVERAGE("Average", "avg", "amount"),
        LOWEST("Lowest", "min", "amount"),
        HIGHEST("Highest", "max", "amount");

        private final String caption;
        private final String aggregator;
        private final String column;

        Measure(String caption, String aggregator, String column) {
            this.caption = caption;
            this.aggregator = aggregator;
            this.column = column;
        }

        String toMdx() {
            return "[Measures].[" + caption + "]";
        }

        private String toXml() {
            return "<Measure name='" + caption + "' aggregator='" + aggregator
                + "'" + (column == null ? "" : " column='" + column + "'")
                + "/>";
        }
    }
}

// End SmallCube.java
