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
 * Cube over a few days, products and stores, whose facts are drawn at random.
 * It is small enough for {@link Calculator} to read all facts for every value.
 *
 * <p>There are two fact tables: sales of a product on a day in a store, and
 * goals, whose grain depends on the {@link Kind} of cube.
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
    private static final int CITIES = 2;
    private static final int STORES = 4;

    /** What the facts are like. */
    enum Kind {
        /**
         * Each product has an amount other than zero every day in each store.
         * So every measure is a positive number everywhere.
         */
        DENSE,

        /**
         * Days, products and amounts are missing. Goals are for a day and a
         * store, and not for a product.
         *
         * <p>The cube has nothing that the original engine gets wrong whether
         * or not cells are empty.
         */
        SPARSE,

        /**
         * As {@link #SPARSE}, with what the original engine gets wrong: goals
         * are for a month, a category and a city; and stores have no "all"
         * member, so a question that does not mention them is about the first
         * city.
         */
        IRREGULAR
    }

    /** Dimensions of the cube. Each of them has one hierarchy. */
    enum Dimension {
        TIME("Time", "Calendar", "All Days"),
        PRODUCT("Product", "Catalog", "All Products"),
        STORE("Store", "Stores", "All Stores");

        private final String caption;
        final String hierarchy;
        private final String allMember;

        Dimension(String caption, String hierarchy, String allMember) {
            this.caption = caption;
            this.hierarchy = "[" + caption + "].[" + hierarchy + "]";
            this.allMember = allMember;
        }

        String allToMdx() {
            return hierarchy + ".[" + allMember + "]";
        }

        /** Levels, from the coarsest to the finest. */
        List<Level> levels() {
            final List<Level> levels = new ArrayList<Level>();
            for (Level level : Level.values()) {
                if (level.dimension == this) {
                    levels.add(level);
                }
            }
            return levels;
        }
    }

    /** Levels of the cube, from the coarsest to the finest of a dimension. */
    enum Level {
        QUARTER(Dimension.TIME, "Quarter"),
        MONTH(Dimension.TIME, "Month"),
        DAY(Dimension.TIME, "Day"),
        CATEGORY(Dimension.PRODUCT, "Category"),
        PRODUCT(Dimension.PRODUCT, "Product"),
        CITY(Dimension.STORE, "City"),
        STORE(Dimension.STORE, "Store");

        final Dimension dimension;
        private final String caption;

        Level(Dimension dimension, String caption) {
            this.dimension = dimension;
            this.caption = caption;
        }

        /** Levels above this one, the nearest first. */
        List<Level> above() {
            final List<Level> above = dimension.levels();
            above.removeAll(EnumSet.range(this, Level.STORE));
            Collections.reverse(above);
            return above;
        }

        /** Key of the member of this level that a leaf is below. */
        int keyOf(int leaf) {
            switch (this) {
            case QUARTER:
                return 1 + (leaf - 1) * QUARTERS / DAYS;
            case MONTH:
                return 1 + (leaf - 1) * MONTHS / DAYS;
            case CATEGORY:
                return Math.min(CATEGORIES, 1 + (leaf - 1) / 3);
            case CITY:
                return 1 + (leaf - 1) * CITIES / STORES;
            default:
                return leaf;
            }
        }

        String toMdx() {
            return dimension.hierarchy + ".[" + caption + "]";
        }

        /** Name of the column that has the key, in every table. */
        private String column() {
            return caption.toLowerCase(Locale.ROOT);
        }
    }

    /** Member of a level, and the keys that it stands for. */
    static final class Member {
        final Level level;
        final String uniqueName;
        /** Keys, at the finest level of the dimension. */
        final Set<Integer> leaves;

        private Member(Level level, String path, Set<Integer> leaves) {
            this.level = level;
            this.uniqueName = level.dimension.hierarchy + path;
            this.leaves = leaves;
        }
    }

    /** Row of the fact table. */
    static final class Fact {
        final int day;
        final int product;
        final int store;
        /** Null if the row has no amount. */
        final Double amount;

        Fact(int day, int product, int store, Double amount) {
            this.day = day;
            this.product = product;
            this.store = store;
            this.amount = amount;
        }

        int key(Dimension dimension) {
            switch (dimension) {
            case TIME:
                return day;
            case PRODUCT:
                return product;
            default:
                return store;
            }
        }
    }

    /** Row of the table of goals. */
    static final class Goal {
        /** Key at the finest level that has goals, in each dimension. */
        private final Map<Dimension, Integer> keys;
        final double amount;

        Goal(Map<Dimension, Integer> keys, double amount) {
            this.keys = keys;
            this.amount = amount;
        }

        int key(Dimension dimension) {
            return keys.get(dimension);
        }
    }

    final List<Goal> goals = new ArrayList<Goal>();
    final List<Fact> facts = new ArrayList<Fact>();
    private final Map<Level, List<Member>> members =
        new EnumMap<Level, List<Member>>(Level.class);
    private final Kind kind;
    private final String name;
    private final String jdbcUrl;
    /** Keeps the in-memory database open. */
    private final Connection connection;

    /**
     * Creates a cube and its database.
     *
     * @param random Where the facts come from
     * @param kind What the facts are like
     */
    SmallCube(Random random, Kind kind) throws SQLException {
        this.kind = kind;
        for (Level level : Level.values()) {
            members.put(level, new ArrayList<Member>());
        }
        for (int day = 1; day <= DAYS; day++) {
            final String quarter = path("", Level.QUARTER.keyOf(day));
            final String month = path(quarter, Level.MONTH.keyOf(day));
            add(Level.QUARTER, quarter, day);
            add(Level.MONTH, month, day);
            add(Level.DAY, path(month, day), day);
        }
        for (int product = 1; product <= PRODUCTS; product++) {
            final String category = path("", Level.CATEGORY.keyOf(product));
            add(Level.CATEGORY, category, product);
            add(Level.PRODUCT, path(category, product), product);
        }
        for (int store = 1; store <= STORES; store++) {
            final String city = path("", Level.CITY.keyOf(store));
            add(Level.CITY, city, store);
            add(Level.STORE, path(city, store), store);
        }
        if (kind == Kind.DENSE) {
            for (int day = 1; day <= DAYS; day++) {
                for (int product = 1; product <= PRODUCTS; product++) {
                    for (int store = 1; store <= STORES; store++) {
                        facts.add(
                            new Fact(
                                day, product, store, 1d + random.nextInt(9)));
                    }
                }
            }
        } else {
            for (int i = 0; i < 32; i++) {
                facts.add(
                    new Fact(
                        1 + random.nextInt(DAYS),
                        // The last category has no facts.
                        1 + random.nextInt(PRODUCTS - 1),
                        1 + random.nextInt(STORES),
                        random.nextInt(8) == 0
                            ? null
                            : random.nextInt(13) - 4d));
            }
        }
        for (int i = 0; i < 12; i++) {
            final Map<Dimension, Integer> keys =
                new EnumMap<Dimension, Integer>(Dimension.class);
            for (Level level : goalLevels()) {
                keys.put(
                    level.dimension,
                    1 + random.nextInt(members.get(level).size()));
            }
            goals.add(new Goal(keys, random.nextInt(9)));
        }
        name = "cube" + COUNTER.incrementAndGet();
        jdbcUrl = "jdbc:hsqldb:mem:" + name;
        final org.hsqldb.jdbc.jdbcDataSource dataSource =
            new org.hsqldb.jdbc.jdbcDataSource();
        dataSource.setDatabase(jdbcUrl);
        connection = dataSource.getConnection("sa", "");
        load();
    }

    private static String path(String parent, int key) {
        return parent + ".[" + key + "]";
    }

    private void add(Level level, String path, int leaf) {
        final List<Member> list = members.get(level);
        final Member last = list.isEmpty() ? null : list.get(list.size() - 1);
        final Member member =
            new Member(
                level, path,
                new TreeSet<Integer>(Collections.singleton(leaf)));
        if (last != null && last.uniqueName.equals(member.uniqueName)) {
            last.leaves.add(leaf);
        } else {
            list.add(member);
        }
    }

    /** Members of a level, in their natural order. */
    List<Member> members(Level level) {
        return members.get(level);
    }

    /** The finest level that has goals, in each dimension that has any. */
    private List<Level> goalLevels() {
        return kind == Kind.SPARSE
            ? Arrays.asList(Level.DAY, Level.STORE)
            : Arrays.asList(Level.MONTH, Level.CATEGORY, Level.CITY);
    }

    /** Whether goals are known at a level. */
    boolean hasGoals(Level level) {
        final Level goalLevel = goalLevel(level.dimension);
        return goalLevel != null && level.compareTo(goalLevel) <= 0;
    }

    /** The finest level that has goals; null if there is none. */
    Level goalLevel(Dimension dimension) {
        for (Level level : goalLevels()) {
            if (level.dimension == dimension) {
                return level;
            }
        }
        return null;
    }

    /** Context of a question that mentions no member. */
    Calculator.Context defaultContext() {
        return hasAllStores()
            ? Calculator.Context.ALL
            : Calculator.Context.ALL.with(members(Level.CITY).get(0));
    }

    private boolean hasAllStores() {
        return kind != Kind.IRREGULAR;
    }

    Kind getKind() {
        return kind;
    }

    /** Measures to ask about. Goals may have no facts, or no value. */
    Measure[] measures() {
        return kind == Kind.DENSE
            ? EnumSet.complementOf(Measure.OF_GOALS).toArray(new Measure[0])
            : Measure.values();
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
                "CREATE TABLE \"store\" (\"store\" INTEGER PRIMARY KEY,"
                + " \"city\" INTEGER)");
            statement.execute(
                "CREATE TABLE \"sale\" (\"day\" INTEGER,"
                + " \"product\" INTEGER, \"store\" INTEGER,"
                + " \"amount\" DOUBLE)");
            statement.execute(
                "CREATE TABLE \"goal\" (" + goalColumns(" INTEGER")
                + ", \"amount\" DOUBLE)");
            for (Goal goal : goals) {
                statement.execute(
                    "INSERT INTO \"goal\" (" + goalColumns("")
                    + ", \"amount\") VALUES (" + goalKeys(goal) + ", "
                    + goal.amount + ")");
            }
            for (int day = 1; day <= DAYS; day++) {
                statement.execute(
                    "INSERT INTO \"calendar\" VALUES (" + day + ", "
                    + Level.MONTH.keyOf(day) + ", "
                    + Level.QUARTER.keyOf(day) + ")");
            }
            for (int product = 1; product <= PRODUCTS; product++) {
                statement.execute(
                    "INSERT INTO \"product\" VALUES (" + product + ", "
                    + Level.CATEGORY.keyOf(product) + ")");
            }
            for (int store = 1; store <= STORES; store++) {
                statement.execute(
                    "INSERT INTO \"store\" VALUES (" + store + ", "
                    + Level.CITY.keyOf(store) + ")");
            }
        } finally {
            statement.close();
        }
        final PreparedStatement insert =
            connection.prepareStatement(
                "INSERT INTO \"sale\" VALUES (?, ?, ?, ?)");
        try {
            for (Fact fact : facts) {
                insert.setInt(1, fact.day);
                insert.setInt(2, fact.product);
                insert.setInt(3, fact.store);
                insert.setObject(4, fact.amount, java.sql.Types.DOUBLE);
                insert.execute();
            }
        } finally {
            insert.close();
        }
    }

    private String goalColumns(String type) {
        final List<String> columns = new ArrayList<String>();
        for (Level level : goalLevels()) {
            columns.add("\"" + level.column() + "\"" + type);
        }
        return String.join(", ", columns);
    }

    private String goalKeys(Goal goal) {
        final List<String> keys = new ArrayList<String>();
        for (Level level : goalLevels()) {
            keys.add(String.valueOf(goal.key(level.dimension)));
        }
        return String.join(", ", keys);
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
        return "<?xml version='1.0'?>\n"
            + "<Schema name='" + name + "' metamodelVersion='4.0'>\n"
            + "  <PhysicalSchema>\n"
            + "    <Table name='calendar'><Key><Column name='day'/></Key></Table>\n"
            + "    <Table name='product'><Key><Column name='product'/></Key></Table>\n"
            + "    <Table name='store'><Key><Column name='store'/></Key></Table>\n"
            + "    <Table name='sale'/>\n"
            + "    <Table name='goal'/>\n"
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
            + "      <Dimension name='Store' table='store' key='Store'>\n"
            + "        <Attributes>\n"
            + "          <Attribute name='City' keyColumn='city' hasHierarchy='false'/>\n"
            + "          <Attribute name='Store' keyColumn='store' hasHierarchy='false'/>\n"
            + "        </Attributes>\n"
            + "        <Hierarchies>\n"
            + "          <Hierarchy name='Stores' hasAll='" + hasAllStores()
            + "' allMemberName='All Stores'>\n"
            + "            <Level attribute='City'/>\n"
            + "            <Level attribute='Store'/>\n"
            + "          </Hierarchy>\n"
            + "        </Hierarchies>\n"
            + "      </Dimension>\n"
            + "    </Dimensions>\n"
            + "    <MeasureGroups>\n"
            + "      <MeasureGroup name='Sales' table='sale'>\n"
            + "        <Measures>\n"
            + toXml(EnumSet.complementOf(Measure.OF_GOALS))
            + "        </Measures>\n"
            + "        <DimensionLinks>\n"
            + "          <ForeignKeyLink dimension='Time' foreignKeyColumn='day'/>\n"
            + "          <ForeignKeyLink dimension='Product' foreignKeyColumn='product'/>\n"
            + "          <ForeignKeyLink dimension='Store' foreignKeyColumn='store'/>\n"
            + "        </DimensionLinks>\n"
            + "      </MeasureGroup>\n"
            + "      <MeasureGroup name='Goals' table='goal'>\n"
            + "        <Measures>\n"
            + toXml(Measure.OF_GOALS)
            + "        </Measures>\n"
            + "        <DimensionLinks>\n"
            + goalLinks()
            + "        </DimensionLinks>\n"
            + "      </MeasureGroup>\n"
            + "    </MeasureGroups>\n"
            + "  </Cube>\n"
            + "</Schema>\n";
    }

    private String goalLinks() {
        final StringBuilder xml = new StringBuilder();
        for (Dimension dimension : Dimension.values()) {
            final Level level = goalLevel(dimension);
            xml.append(
                level == null
                    ? "          <NoLink dimension='" + dimension.caption
                    : "          <ForeignKeyLink dimension='"
                    + dimension.caption + "' attribute='" + level.caption
                    + "' foreignKeyColumn='" + level.column())
                .append("'/>\n");
        }
        return xml.toString();
    }

    private static String toXml(Set<Measure> measures) {
        final StringBuilder xml = new StringBuilder();
        for (Measure measure : measures) {
            xml.append("          ").append(measure.toXml()).append("\n");
        }
        return xml.toString();
    }

    /** Stored measures. */
    enum Measure {
        SALES("Sales", "sum", "amount"),
        ROWS("Rows", "count", null),
        AVERAGE("Average", "avg", "amount"),
        LOWEST("Lowest", "min", "amount"),
        HIGHEST("Highest", "max", "amount"),
        GOAL("Goal", "sum", "amount"),
        HIGHEST_GOAL("Highest Goal", "max", "amount");

        /** Measures of the table of goals; the others are of that of sales. */
        static final EnumSet<Measure> OF_GOALS =
            EnumSet.of(GOAL, HIGHEST_GOAL);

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
