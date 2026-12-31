/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// All Rights Reserved.
*/
package mondrian.test.oracle;

import mondrian.olap.*;
import mondrian.rolap.RolapUtil;
import mondrian.test.PropertySaver;
import mondrian.test.TestPostgres;

import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Asks for the values of random groups of members or tuples, and compares the
 * engine with an SQL statement that this test writes for the group.
 *
 * <p>A group is a slicer, {@code Aggregate}, or a visual total. A single member
 * has the same values as the group of it. The facts are
 * random, too: some have no date or product, or one that is not in the table.
 * Some products have no brand, and one brand has no family, so they are not in
 * the hierarchy that has these levels. All products are in another hierarchy.
 * Two hierarchies of employees have the same closure table, the third has none.
 * Each question is asked again when the members of all levels have been read.
 * The questions are the same at each run. To ask others, set the system
 * properties {@code mondrian.test.questions.seed} and
 * {@code mondrian.test.groups.count}.
 */
public class RandomGroupTest {
    private static final int COUNT =
        Integer.getInteger("mondrian.test.groups.count", 150);
    private static final int FACT_COUNT = 160;
    private static final String[] MEASURES = {
        "Units", "Sales", "Average", "Smallest", "Largest", "Orders"};

    /**
     * Databases, which get different conditions for tuples. Each test creates
     * one of its own, because the engine keeps its connections.
     */
    private enum Database {
        /** Tries alternatives. */
        HSQLDB("sa") {
            String create() {
                RolapUtil.loadDrivers("org.hsqldb.jdbcDriver");
                return "jdbc:hsqldb:mem:groups" + System.nanoTime();
            }
        },
        /** Looks up keys in a table of values. */
        POSTGRESQL(TestPostgres.USER) {
            String create() throws SQLException {
                return TestPostgres.createDatabase();
            }
        };

        final String user;

        Database(String user) {
            this.user = user;
        }

        /** Creates an empty database, and returns its JDBC URL. */
        abstract String create() throws SQLException;
    }

    private Database database;
    private String jdbcUrl;
    private final PropertySaver propSaver = new PropertySaver();
    /** How often each case has been drawn. */
    private final Map<String, Integer> cases = new TreeMap<String, Integer>();
    private final List<String> differences = new ArrayList<String>();
    private Random random;
    private java.sql.Connection connection;
    /** Whether a value comes from an aggregate table. */
    private volatile boolean aggregateRead;
    /** Whether one statement has read the facts of several groups. */
    private volatile boolean groupsReadTogether;

    /** What a user may see of the products. */
    private enum Rights {
        /** Everything. */
        NONE(null, null),
        /** A total is that of the visible products. */
        PARTIAL("partial", null),
        /** A total is that of all products. */
        FULL("full", null),
        /** A total that has invisible products is not told. */
        HIDDEN("hidden", null),
        /** Products are invisible, the total of their brands is not. */
        BRANDS("full", "Brand");

        final String policy;
        final String bottomLevel;

        Rights(String policy, String bottomLevel) {
            this.policy = policy;
            this.bottomLevel = bottomLevel;
        }

        boolean hasInvisibleMembers() {
            return policy != null && bottomLevel == null;
        }

        String toXml() {
            return "<Role name='" + name() + "'><SchemaGrant access='none'>"
                + "<CubeGrant cube='Sales' access='all'>"
                + "<HierarchyGrant hierarchy='[Product].[Products]'"
                + " access='custom' rollupPolicy='" + policy + "'"
                + (bottomLevel == null
                    ? ">"
                    + "<MemberGrant member='[Product].[Products].[1]'"
                    + " access='all'/>"
                    + "<MemberGrant member='[Product].[Products].[1].[12]'"
                    + " access='none'/>"
                    + "<MemberGrant member='[Product].[Products].[2].[21]'"
                    + " access='all'/>"
                    : " bottomLevel='[Product].[Products].[" + bottomLevel
                    + "]'>")
                + "</HierarchyGrant></CubeGrant></SchemaGrant></Role>\n";
        }
    }

    /**
     * Products, each with its brand if it has one. Brand 41 has no family, and
     * the key of brand 32 is null.
     */
    private static final int[][] PRODUCTS = {
        {111, 11}, {112, 11}, {121, 12}, {122, 12}, {211, 21}, {212, 21},
        {221, 22}, {222, 22}, {311, 31}, {312, 31}, {321, 32}, {322, 32},
        {411, 41}, {412, 41}, {511}};

    /** Products that a user with limited rights sees. */
    private static final String VISIBLE =
        "\"product_id\" in (111, 112, 211, 212)";

    /** Member of a hierarchy, and which facts it has. */
    private static final class Element {
        final String name;
        /** Condition in SQL. */
        final String sql;
        final int depth;
        /** Whether it has products that some users do not see. */
        final boolean partlyVisible;
        final Element parent;
        final List<Element> children = new ArrayList<Element>();

        Element(Element parent, String name, String sql, boolean partlyVisible)
        {
            this.parent = parent;
            this.name = name;
            this.sql = sql;
            this.depth = parent == null ? 0 : parent.depth + 1;
            this.partlyVisible = partlyVisible;
            if (parent != null) {
                parent.children.add(this);
            }
        }
    }

    /** One of the hierarchies, with the members that a user can name. */
    private static final class Axis {
        final String name;
        final List<Element> elements = new ArrayList<Element>();

        Axis(String name) {
            this.name = name;
        }

        /** Returns the depth of the lowest level. */
        int getDepth() {
            int depth = 0;
            for (Element element : elements) {
                depth = Math.max(depth, element.depth);
            }
            return depth;
        }

        Element add(Element parent, String key, String sql, boolean partly) {
            final Element element =
                new Element(
                    parent,
                    parent == null
                        ? name + ".[All]"
                        : parent.parent == null
                        ? name + ".[" + key + "]"
                        : parent.name + ".[" + key + "]",
                    sql, partly);
            elements.add(element);
            return element;
        }
    }

    /** Question, and the values that it must have. */
    private static final class Question {
        final Rights rights;
        final String mdx;
        /** Names of the rows; none if there is only a column axis. */
        final List<String> rows;
        /** Values of the measures for each row; null if they are not told. */
        final List<Double[]> expected = new ArrayList<Double[]>();
        Question(Rights rights, String mdx, List<String> rows) {
            this.rights = rights;
            this.mdx = mdx;
            this.rows = rows;
        }
    }

    private void setUp(Database database) throws SQLException {
        this.database = database;
        random = new Random(RandomQuestionTest.SEED);
        jdbcUrl = database.create();
        connection =
            java.sql.DriverManager.getConnection(jdbcUrl, database.user, "");
        load();
        propSaver.set(propSaver.props.DistinguishUndefinedCells, true);
        RolapUtil.setHook(
            new RolapUtil.ExecuteQueryHook() {
                public void onExecuteQuery(String sql) {
                    // The engine also counts the rows of each table.
                    if (sql.contains("sales_by_")
                        && !sql.startsWith("select count(*) from"))
                    {
                        aggregateRead = true;
                    }
                    if (sql.contains("\"l0\"")) {
                        groupsReadTogether = true;
                    }
                }
            });
    }

    @AfterEach
    public void tearDown() throws SQLException {
        RolapUtil.setHook(null);
        propSaver.reset();
        if (database == Database.HSQLDB) {
            execute("SHUTDOWN");
        }
        connection.close();
    }

    @ParameterizedTest
    @EnumSource(Database.class)
    public void testFromFacts(Database database) throws SQLException {
        setUp(database);
        checkGroups(false);
        assertFalse(aggregateRead);
    }

    @ParameterizedTest
    @EnumSource(Database.class)
    public void testFromAggregateTables(Database database)
        throws SQLException
    {
        setUp(database);
        checkGroups(true);
        assertTrue(aggregateRead, "no aggregate table has been read");
    }

    /** Asks for the values of several groups, each of which has other facts. */
    @ParameterizedTest
    @EnumSource(Database.class)
    public void testGroupOfEachRow(Database database) throws SQLException {
        setUp(database);
        for (boolean useAggregates : new boolean[] {false, true}) {
            propSaver.set(propSaver.props.UseAggregates, useAggregates);
            propSaver.set(propSaver.props.ReadAggregates, useAggregates);
            for (Rights rights : Rights.values()) {
                final Connection mondrian = connect(rights, useAggregates);
                try {
                    for (int i = 0; i < COUNT / 2; i++) {
                        check(mondrian, drawQuestionOfGroups(rights), "");
                    }
                } finally {
                    mondrian.close();
                }
            }
        }
        System.out.println("Random groups: " + cases);
        assertTrue(cases.containsKey("PARTIAL, groups until each member"));
        assertEquals(database == Database.POSTGRESQL, groupsReadTogether);
        assertNoDifferences();
    }

    /**
     * Draws several groups, together with some members of another hierarchy
     * each, and computes their values.
     */
    private Question drawQuestionOfGroups(Rights rights) throws SQLException {
        final List<Axis> axes = createAxes(rights);
        // One of the three hierarchies of employees, which have equal members.
        axes.remove(axes.size() - 1 - random.nextInt(3));
        axes.remove(axes.size() - 1 - random.nextInt(2));
        Collections.shuffle(axes, random);
        final int arity = 1 + random.nextInt(2);
        final List<Axis> groupAxes = axes.subList(0, arity);
        final Axis first = groupAxes.get(0);
        final Axis other = axes.get(arity);
        final boolean product =
            hasAxis(axes.subList(0, arity + 1), "[Products]");
        final List<Element> level = new ArrayList<Element>();
        final int depth = 1 + random.nextInt(first.getDepth());
        for (Element element : first.elements) {
            if (element.depth == depth
                && !element.name.endsWith(".DataMember"))
            {
                level.add(element);
            }
        }
        final boolean until = arity == 1 && random.nextBoolean();
        if (until) {
            count(rights, "groups until each member");
        }
        final StringBuilder members = new StringBuilder("WITH");
        final List<String> rows = new ArrayList<String>();
        final List<Double[]> expected = new ArrayList<Double[]>();
        final int groupCount = until ? level.size() : 2 + random.nextInt(6);
        for (int i = 0; i < groupCount; i++) {
            final List<List<Element>> tuples = new ArrayList<List<Element>>();
            String set;
            if (until) {
                final List<String> names = new ArrayList<String>();
                for (Element element : level.subList(0, i + 1)) {
                    names.add(element.name);
                    tuples.add(Collections.singletonList(element));
                }
                set = "{" + String.join(", ", names) + "}";
            } else {
                set = drawSet(rights, groupAxes, tuples);
            }
            final String group = first.name + ".[Group " + i + "]";
            members.append(" MEMBER ").append(group).append(" AS Aggregate(")
                .append(set).append(")\n");
            for (Element element : other.elements) {
                if (random.nextInt(3) == 0) {
                    rows.add("(" + group + ", " + element.name + ")");
                    expected.add(sum(tuples, element, rights, product));
                }
            }
        }
        if (rows.isEmpty()) {
            return drawQuestionOfGroups(rights);
        }
        final Question question =
            new Question(
                rights,
                members + "SELECT {[Measures].["
                + String.join("], [Measures].[", MEASURES) + "]} ON 0, {"
                + String.join(",\n", rows) + "} ON 1\nFROM [Sales]",
                rows);
        question.expected.addAll(expected);
        return question;
    }

    /**
     * Asks for the values of each member, and of the group of it, together with
     * a random member of each other hierarchy.
     */
    @ParameterizedTest
    @EnumSource(Database.class)
    public void testSingleMembers(Database database) throws SQLException {
        setUp(database);
        for (Rights rights : Rights.values()) {
            final Connection mondrian = connect(rights, false);
            try {
                final List<Axis> axes = createAxes(rights);
                for (Axis axis : axes) {
                    for (Axis other : axes) {
                        if (other == axis) {
                            continue;
                        }
                        check(
                            mondrian,
                            createQuestion(rights, axis, false, other), "");
                        check(
                            mondrian,
                            createQuestion(rights, axis, true, other),
                            "group, ");
                    }
                }
            } finally {
                mondrian.close();
            }
        }
        assertNoDifferences();
    }

    /**
     * Creates a question for the members of a hierarchy, or for the group of
     * each.
     */
    private Question createQuestion(
        Rights rights, Axis axis, boolean group, Axis slicerAxis)
        throws SQLException
    {
        final Element slicer = draw(slicerAxis.elements);
        final StringBuilder groups = new StringBuilder();
        final List<String> names = new ArrayList<String>();
        for (Element element : axis.elements) {
            final String name =
                axis.name + ".[Group " + names.size() + "]";
            groups.append(names.isEmpty() ? "WITH" : "").append(" MEMBER ")
                .append(name).append(" AS Aggregate({").append(element.name)
                .append("})\n");
            names.add(group ? name : element.name);
        }
        final List<String> measures = new ArrayList<String>();
        for (String measure : MEASURES) {
            measures.add("[Measures].[" + measure + "]");
        }
        final Question question =
            new Question(
                rights,
                (group ? groups : "") + "SELECT {" + String.join(", ", measures)
                + "} ON 0, {" + String.join(", ", names)
                + "} ON 1\nFROM [Sales]\nWHERE " + slicer.name,
                getNames(axis.elements));
        for (Element element : axis.elements) {
            question.expected.add(
                once(
                    Collections.singletonList(
                        Collections.singletonList(slicer)),
                    element, rights,
                    hasAxis(Arrays.asList(axis, slicerAxis), "[Products]")));
        }
        return question;
    }

    private void checkGroups(boolean useAggregates) throws SQLException {
        propSaver.set(propSaver.props.UseAggregates, useAggregates);
        propSaver.set(propSaver.props.ReadAggregates, useAggregates);
        for (Rights rights : Rights.values()) {
            final Connection mondrian = connect(rights, useAggregates);
            try {
                final List<Question> questions = new ArrayList<Question>();
                for (int i = 0; i < COUNT; i++) {
                    final Question question = drawQuestion(rights);
                    questions.add(question);
                    check(mondrian, question, "");
                }
                readMembers(mondrian, createAxes(rights));
                for (Question question : questions) {
                    check(mondrian, question, "asked again, ");
                }
            } finally {
                mondrian.close();
            }
        }
        System.out.println("Random groups: " + cases);
        for (Rights rights : Rights.values()) {
            for (String form : new String[] {
                "slicer", "Aggregate", "visual total", "tuples",
                "dates of two dimensions", "complete level", "data member",
                "member twice", "member and ancestor",
                "two hierarchies of a column", "products that exclude others",
                "level that some products lack"})
            {
                assertTrue(
                    cases.containsKey(rights + ", " + form),
                    "never drawn: " + rights + ", " + form);
            }
        }
        assertTrue(cases.containsKey("hidden total"));
        assertTrue(cases.containsKey("alternatives of different tables"));
        assertNoDifferences();
    }

    private void assertNoDifferences() {
        assertTrue(
            differences.isEmpty(),
            differences.size() + " values are wrong, seed "
            + RandomQuestionTest.SEED + ". The first ones:\n"
            + String.join(
                "\n\n",
                differences.subList(0, Math.min(8, differences.size()))));
    }

    /**
     * Reads all members of each level, and forgets the values of cells, so that
     * the next questions are answered with these lists.
     */
    private static void readMembers(Connection mondrian, List<Axis> axes) {
        for (Axis axis : axes) {
            execute(
                mondrian,
                "SELECT {" + axis.name + ".Members} ON 0 FROM [Sales]");
        }
        final CacheControl cacheControl = mondrian.getCacheControl(null);
        cacheControl.flush(
            cacheControl.createMeasuresRegion(
                mondrian.getSchema().lookupCube("Sales", true)));
    }

    private static Result execute(Connection mondrian, String mdx) {
        return mondrian.execute(mondrian.parseQuery(mdx));
    }

    /** Draws a group, and computes its values. */
    private Question drawQuestion(Rights rights) throws SQLException {
        final List<Axis> axes = createAxes(rights);
        // Two of the three hierarchies of employees, which have equal members.
        axes.remove(axes.size() - 1 - random.nextInt(3));
        Collections.shuffle(axes, random);
        final int arity = Math.max(1, random.nextInt(5) - 1);
        final List<Axis> groupAxes = axes.subList(0, arity);
        final List<List<Element>> tuples = new ArrayList<List<Element>>();
        String set;
        final Element total = drawTotal(groupAxes.get(0));
        if (arity == 1 && total != null && random.nextInt(3) == 0) {
            set = drawVisualTotal(total, tuples);
            count(rights, "visual total");
        } else {
            set = drawSet(rights, groupAxes, tuples);
        }
        final boolean slicer = random.nextBoolean();
        count(rights, slicer ? "slicer" : "Aggregate");
        final Axis rowAxis =
            axes.get(arity).name.contains("Employee") ? null : axes.get(arity);
        final List<Element> rows = new ArrayList<Element>();
        if (rowAxis != null) {
            for (Element element : rowAxis.elements) {
                if (element.depth == 1) {
                    rows.add(element);
                }
            }
        }
        countOverlaps(rights, tuples);

        final StringBuilder mdx = new StringBuilder();
        String where = set;
        if (!slicer) {
            mdx.append("WITH MEMBER ").append(groupAxes.get(0).name)
                .append(".[Group] AS Aggregate(").append(set).append(")\n");
            where = groupAxes.get(0).name + ".[Group]";
        }
        mdx.append("SELECT {");
        for (int i = 0; i < MEASURES.length; i++) {
            mdx.append(i == 0 ? "" : ", ")
                .append("[Measures].[").append(MEASURES[i]).append("]");
        }
        mdx.append("} ON 0");
        if (!rows.isEmpty()) {
            mdx.append(", {");
            for (int i = 0; i < rows.size(); i++) {
                mdx.append(i == 0 ? "" : ", ").append(rows.get(i).name);
            }
            mdx.append("} ON 1");
        }
        mdx.append("\nFROM [Sales]\nWHERE ").append(where);

        final Question question =
            new Question(rights, mdx.toString(), getNames(rows));
        final List<Axis> usedAxes = new ArrayList<Axis>(groupAxes);
        if (rowAxis != null) {
            usedAxes.add(rowAxis);
        }
        final boolean product = hasAxis(usedAxes, "[Products]");
        final boolean twoHierarchies =
            product && hasAxis(usedAxes, "[Flat]");
        if (twoHierarchies) {
            count(rights, "two hierarchies of a column");
        }
        for (int row = 0; row < Math.max(1, rows.size()); row++) {
            final Element rowElement = rows.isEmpty() ? null : rows.get(row);
            question.expected.add(
                !slicer
                    ? sum(tuples, rowElement, rights, product)
                    : once(tuples, rowElement, rights, product));
            if (twoHierarchies && excludesProducts(tuples, rowElement)) {
                count(rights, "products that exclude others");
            }
        }
        return question;
    }

    /** Returns whether no product is in both hierarchies of the question. */
    private boolean excludesProducts(List<List<Element>> tuples, Element row)
        throws SQLException
    {
        final List<String> any = new ArrayList<String>();
        for (List<Element> tuple : tuples) {
            any.add(toSql(tuple, "\"product_id\""));
        }
        String sql =
            "select count(*) from \"product\" where ("
            + String.join(" or ", any) + ")";
        if (row != null) {
            sql += " and "
                + toSql(Collections.singletonList(row), "\"product_id\"");
        }
        return queryCount(sql) == 0;
    }

    /** Returns the conditions of those elements that are about a column. */
    private static String toSql(List<Element> tuple, String column) {
        final List<String> all = new ArrayList<String>();
        all.add("1 = 1");
        for (Element element : tuple) {
            if (element.sql.startsWith(column)) {
                all.add(element.sql);
            }
        }
        return "(" + String.join(" and ", all) + ")";
    }

    private int queryCount(String sql) throws SQLException {
        final Statement statement = connection.createStatement();
        try {
            final ResultSet resultSet = statement.executeQuery(sql);
            resultSet.next();
            return resultSet.getInt(1);
        } finally {
            statement.close();
        }
    }

    /** Asks a question, and compares the values. */
    private void check(Connection mondrian, Question question, String when) {
        final String prefix = when + question.rights + ": ";
        final Result result;
        try {
            result = execute(mondrian, question.mdx);
        } catch (MondrianException e) {
            Throwable cause = e;
            while (cause.getCause() != null) {
                cause = cause.getCause();
            }
            differences.add(
                prefix + "it fails: " + cause + "\n" + question.mdx);
            return;
        }
        final List<String> rows = question.rows;
        for (int row = 0; row < question.expected.size(); row++) {
            final Double[] expected = question.expected.get(row);
            for (int i = 0; i < MEASURES.length; i++) {
                final Cell cell =
                    result.getCell(
                        rows.isEmpty() ? new int[] {i} : new int[] {i, row});
                final String actual = toString(cell);
                final String wanted = toString(expected, i);
                if (!actual.equals(wanted)) {
                    differences.add(
                        prefix + MEASURES[i]
                        + (rows.isEmpty() ? "" : " of " + rows.get(row))
                        + " is " + actual + ", not " + wanted + "\n"
                        + question.mdx);
                }
            }
        }
    }

    private static List<String> getNames(List<Element> elements) {
        final List<String> names = new ArrayList<String>();
        for (Element element : elements) {
            names.add(element.name);
        }
        return names;
    }

    private static boolean hasAxis(List<Axis> axes, String hierarchy) {
        for (Axis axis : axes) {
            if (axis.name.endsWith(hierarchy)) {
                return true;
            }
        }
        return false;
    }

    private static String toString(Cell cell) {
        if (cell.getUndefined() == Undefined.UNKNOWN) {
            return "unknown";
        }
        return cell.isNull()
            ? "null"
            : cell.isError()
            ? String.valueOf(cell.getValue())
            : toString(((Number) cell.getValue()).doubleValue());
    }

    private static String toString(Double[] values, int i) {
        return values == null ? "unknown"
            : values[i] == null ? "null"
            : toString(values[i]);
    }

    private static String toString(double value) {
        return String.format(Locale.ROOT, "%.6f", value);
    }

    private void count(Rights rights, String name) {
        count(rights + ", " + name);
    }

    private void count(String name) {
        cases.merge(name, 1, Integer::sum);
    }

    private void countOverlaps(Rights rights, List<List<Element>> tuples) {
        if (new HashSet<List<Element>>(tuples).size() < tuples.size()) {
            count(rights, "member twice");
        }
        for (List<Element> tuple : tuples) {
            if (tuple.get(0).name.endsWith(".DataMember")) {
                count(rights, "data member");
            }
            for (List<Element> other : tuples) {
                if (tuple != other && isBelow(tuple, other)) {
                    count(rights, "member and ancestor");
                }
                if (tuple.size() == 2
                    && tuple.get(0).depth == 0 && tuple.get(1).depth > 0
                    && other.get(1).depth == 0 && other.get(0).depth > 0)
                {
                    count("alternatives of different tables");
                }
            }
        }
    }

    private static boolean isBelow(List<Element> tuple, List<Element> other) {
        for (int i = 0; i < tuple.size(); i++) {
            Element element = tuple.get(i);
            while (element != null && element != other.get(i)) {
                element = element.parent;
            }
            if (element == null) {
                return false;
            }
        }
        return !tuple.equals(other);
    }

    /** Returns a member with children that are all seen as a whole, or null. */
    private Element drawTotal(Axis axis) {
        final List<Element> totals = new ArrayList<Element>();
        for (Element element : axis.elements) {
            if (element.depth == 1 && !element.children.isEmpty()) {
                totals.add(element);
            }
        }
        return totals.isEmpty() ? null : draw(totals);
    }

    /** Draws some children of a member, and the total of these. */
    private String drawVisualTotal(Element total, List<List<Element>> tuples) {
        final Set<Element> children = new LinkedHashSet<Element>();
        final List<String> sql = new ArrayList<String>();
        final StringBuilder set = new StringBuilder("VisualTotals({");
        set.append(total.name);
        for (int i = random.nextInt(3); i >= 0; i--) {
            children.add(draw(total.children));
        }
        for (Element child : children) {
            set.append(", ").append(child.name);
            sql.add(child.sql);
            // Once for the total, and once for itself.
            tuples.add(Collections.singletonList(child));
            tuples.add(Collections.singletonList(child));
        }
        return set.append("})").toString();
    }

    private String drawSet(
        Rights rights, List<Axis> axes, List<List<Element>> tuples)
    {
        if (axes.size() > 1) {
            count(rights, "tuples");
            int dates = 0;
            for (Axis axis : axes) {
                dates += axis.name.contains("Dates") ? 1 : 0;
            }
            if (dates == 2) {
                count(rights, "dates of two dimensions");
            }
        }
        final Axis first = axes.get(0);
        final int depth = 1 + random.nextInt(first.getDepth());
        final boolean employee = first.name.contains("Employee");
        if (!employee && axes.size() < 3 && random.nextInt(4) == 0) {
            count(rights, "complete level");
            if (first.name.endsWith("[Products]")) {
                count(rights, "level that some products lack");
            }
            final List<Element> level = new ArrayList<Element>();
            for (Element element : first.elements) {
                if (element.depth == depth) {
                    level.add(element);
                }
            }
            final String set = "{" + first.name + ".Levels(" + depth
                + ").Members}";
            if (axes.size() == 1) {
                for (Element element : level) {
                    tuples.add(Collections.singletonList(element));
                }
                return set;
            }
            final Element other = draw(axes.get(1).elements);
            final Element other2 = draw(axes.get(1).elements);
            for (Element element : level) {
                tuples.add(Arrays.asList(element, other));
                tuples.add(Arrays.asList(element, other2));
            }
            return "CrossJoin(" + set + ", {" + other.name + ", " + other2.name
                + "})";
        }
        final StringBuilder set = new StringBuilder("{");
        for (int i = random.nextInt(6); i >= 0; i--) {
            final List<Element> tuple = new ArrayList<Element>();
            for (Axis axis : axes) {
                tuple.add(draw(axis.elements));
            }
            tuples.add(tuple);
            set.append(set.length() == 1 ? "" : ", ")
                .append(axes.size() == 1 ? "" : "(");
            for (int j = 0; j < tuple.size(); j++) {
                set.append(j == 0 ? "" : ", ").append(tuple.get(j).name);
            }
            set.append(axes.size() == 1 ? "" : ")");
        }
        return set.append("}").toString();
    }

    private Element draw(List<Element> elements) {
        return elements.get(random.nextInt(elements.size()));
    }

    /** Values of the facts that any tuple has; null if they are not told. */
    private Double[] once(
        List<List<Element>> tuples, Element row, Rights rights,
        boolean hasProduct)
        throws SQLException
    {
        final List<String> any = new ArrayList<String>();
        for (List<Element> tuple : tuples) {
            final List<String> all = new ArrayList<String>();
            for (Element element : tuple) {
                if (isHidden(element, rights)) {
                    count("hidden total");
                    return null;
                }
                all.add(element.sql);
            }
            any.add("(" + String.join(" and ", all) + ")");
        }
        if (row != null && isHidden(row, rights)
            || rights == Rights.HIDDEN && !hasProduct)
        {
            count("hidden total");
            return null;
        }
        String sql =
            "select sum(\"units\"), count(*), avg(\"units\"), min(\"units\"),"
            + " max(\"units\"), count(distinct \"order_id\") from \"sales\""
            + " where (" + String.join(" or ", any) + ")";
        if (row != null) {
            sql += " and " + row.sql;
        }
        if (rights == Rights.PARTIAL) {
            sql += " and " + VISIBLE;
        }
        final Statement statement = connection.createStatement();
        try {
            final ResultSet resultSet = statement.executeQuery(sql);
            resultSet.next();
            final Double[] values = new Double[MEASURES.length];
            final boolean empty = resultSet.getInt(2) == 0;
            for (int i = 0; i < values.length; i++) {
                values[i] = empty ? null : resultSet.getDouble(i + 1);
            }
            return values;
        } finally {
            statement.close();
        }
    }

    /** The same, but a sum and a count have a fact for each of the tuples. */
    private Double[] sum(
        List<List<Element>> tuples, Element row, Rights rights,
        boolean hasProduct)
        throws SQLException
    {
        final Double[] values = once(tuples, row, rights, hasProduct);
        if (values == null) {
            return null;
        }
        values[0] = null;
        values[1] = null;
        for (List<Element> tuple : tuples) {
            final Double[] part =
                once(
                    Collections.singletonList(tuple), row, rights, hasProduct);
            for (int i = 0; i < 2; i++) {
                if (part[i] != null) {
                    values[i] = (values[i] == null ? 0 : values[i]) + part[i];
                }
            }
        }
        return values;
    }

    private static boolean isHidden(Element element, Rights rights) {
        return rights == Rights.HIDDEN && element.partlyVisible;
    }

    private static List<Axis> createAxes(Rights rights) {
        final List<Axis> axes = new ArrayList<Axis>();
        final Axis product = new Axis("[Product].[Products]");
        final Element all = product.add(null, null, "1 = 1", true);
        for (int family = 1; family <= 3; family++) {
            if (rights.hasInvisibleMembers() && family == 3) {
                continue;
            }
            final Element familyElement =
                product.add(
                    all, "" + family,
                    inProducts("\"family\".\"family_id\" = " + family),
                    true);
            for (int brand = 1; brand <= 2; brand++) {
                if (rights.hasInvisibleMembers() && brand == 2) {
                    continue;
                }
                final int key = family * 10 + brand;
                final boolean noBrand = key == 32;
                final Element brandElement =
                    product.add(
                        familyElement, noBrand ? "#null" : "" + key,
                        inProducts(
                            noBrand
                                ? "\"brand_id\" is null"
                                : "\"brand_id\" = " + key),
                        false);
                for (int i = 1; i <= 2; i++) {
                    final int id = key * 10 + i;
                    if (rights.bottomLevel == null) {
                        product.add(
                            brandElement, "" + id, "\"product_id\" = " + id,
                            false);
                    }
                }
            }
        }
        axes.add(product);

        final Axis flat = new Axis("[Product].[Flat]");
        final Element allFlat = flat.add(null, null, "1 = 1", false);
        for (int[] ids : PRODUCTS) {
            flat.add(
                allFlat, "" + ids[0], "\"product_id\" = " + ids[0], false);
        }
        axes.add(flat);
        axes.add(createDates("[Ordered].[Dates]", "ordered_on"));
        axes.add(createDates("[Shipped].[Dates]", "shipped_on"));

        axes.add(createEmployees("[Employee].[Employees]"));
        axes.add(createEmployees("[Employee].[Teams]"));
        axes.add(createEmployees("[Employee].[Chiefs]"));
        return axes;
    }

    private static Axis createEmployees(String name) {
        final Axis employee = new Axis(name);
        final Element everyone = employee.add(null, null, "1 = 1", false);
        final Element ann = addEmployee(employee, everyone, 1);
        final Element bob = addEmployee(employee, ann, 2);
        addEmployee(employee, ann, 3);
        addEmployee(employee, bob, 4);
        addEmployee(employee, everyone, 5);
        return employee;
    }

    private static String inProducts(String condition) {
        return "\"product_id\" in (select \"product_id\" from \"product\""
            + " join \"brand\" on \"product\".\"brand_key\""
            + " = \"brand\".\"brand_key\""
            + " left join \"family\" on \"brand\".\"family_id\""
            + " = \"family\".\"family_id\" where " + condition + ")";
    }

    private static Element addEmployee(Axis axis, Element boss, int id) {
        final Element element =
            axis.add(
                boss, "" + id,
                "\"employee_id\" in (select \"employee_id\""
                + " from \"employee_closure\" where \"boss_id\" = " + id + ")",
                false);
        axis.elements.add(
            new Element(
                element, element.name + ".DataMember",
                "\"employee_id\" = " + id, false));
        return element;
    }

    private static Axis createDates(String name, String column) {
        final Axis axis = new Axis(name);
        final Element all = axis.add(null, null, "1 = 1", false);
        for (int year = 2024; year <= 2025; year++) {
            final Element yearElement =
                axis.add(
                    all, "" + year, inDates(column, "\"the_year\" = " + year),
                    false);
            for (int quarter = 1; quarter <= 2; quarter++) {
                final Element quarterElement =
                    axis.add(
                        yearElement, "" + quarter,
                        inDates(
                            column,
                            "\"the_year\" = " + year + " and \"quarter\" = "
                            + quarter),
                        false);
                for (int day = 1; day <= 2; day++) {
                    final String date = date(year, quarter, day);
                    axis.add(
                        quarterElement, date,
                        "\"" + column + "\" = '" + date + "'", false);
                }
            }
        }
        return axis;
    }

    private static String inDates(String column, String condition) {
        return "\"" + column + "\" in (select \"the_date\" from \"calendar\""
            + " where " + condition + ")";
    }

    private static String date(int year, int quarter, int day) {
        return year + "-0" + (quarter * 3) + "-0" + day;
    }

    private void execute(String sql) throws SQLException {
        final Statement statement = connection.createStatement();
        try {
            statement.execute(sql);
        } finally {
            statement.close();
        }
    }

    private void load() throws SQLException {
        execute(
            "create table \"calendar\" (\"the_date\" date primary key,"
            + " \"the_year\" integer, \"quarter\" integer)");
        final List<String> dates = new ArrayList<String>();
        for (int year = 2024; year <= 2025; year++) {
            for (int quarter = 1; quarter <= 2; quarter++) {
                for (int day = 1; day <= 2; day++) {
                    final String date = date(year, quarter, day);
                    dates.add("'" + date + "'");
                    execute(
                        "insert into \"calendar\" values ('" + date + "', "
                        + year + ", " + quarter + ")");
                }
            }
        }
        execute("create table \"family\" (\"family_id\" integer primary key)");
        for (int family = 1; family <= 3; family++) {
            execute("insert into \"family\" values (" + family + ")");
        }
        execute(
            "create table \"brand\" (\"brand_key\" integer primary key,"
            + " \"brand_id\" integer, \"family_id\" integer)");
        for (int brand : new int[] {11, 12, 21, 22, 31, 32, 41}) {
            execute(
                "insert into \"brand\" values (" + brand + ", "
                + (brand == 32 ? "null" : "" + brand) + ", "
                + (brand == 41 ? "null" : "" + brand / 10) + ")");
        }
        execute(
            "create table \"product\" (\"product_id\" integer primary key,"
            + " \"brand_key\" integer)");
        final List<String> products =
            new ArrayList<String>(Arrays.asList("null", "999"));
        for (int[] ids : PRODUCTS) {
            products.add("" + ids[0]);
            execute(
                "insert into \"product\" values (" + ids[0] + ", "
                + (ids.length == 1 ? "null" : "" + ids[1]) + ")");
        }
        execute(
            "create table \"employee\" (\"employee_id\" integer primary key,"
            + " \"boss_id\" integer)");
        execute(
            "create table \"employee_closure\" (\"boss_id\" integer,"
            + " \"employee_id\" integer, \"distance\" integer)");
        final int[][] bosses = {{1}, {2, 1}, {3, 1}, {4, 2, 1}, {5}};
        for (int[] ids : bosses) {
            execute(
                "insert into \"employee\" values (" + ids[0] + ", "
                + (ids.length == 1 ? "null" : "" + ids[1]) + ")");
            for (int i = 0; i < ids.length; i++) {
                execute(
                    "insert into \"employee_closure\" values (" + ids[i]
                    + ", " + ids[0] + ", " + i + ")");
            }
        }
        execute(
            "create table \"sales\" (\"order_id\" integer,"
            + " \"ordered_on\" date, \"shipped_on\" date,"
            + " \"product_id\" integer, \"employee_id\" integer,"
            + " \"units\" double precision)");
        for (int i = 0; i < FACT_COUNT; i++) {
            execute(
                "insert into \"sales\" values (" + random.nextInt(40) + ", "
                + drawDate(dates) + ", " + drawDate(dates) + ", "
                + products.get(random.nextInt(products.size())) + ", "
                + (1 + random.nextInt(5)) + ", " + (1 + random.nextInt(30))
                + ")");
        }
        for (String lacking : new String[] {
            "\"product_id\" is null", "\"product_id\" = 999",
            "\"product_id\" in (411, 412)", "\"product_id\" = 511",
            "\"ordered_on\" is null", "\"shipped_on\" is null"})
        {
            assertTrue(
                queryCount("select count(*) from \"sales\" where " + lacking)
                > 0,
                "never drawn: fact where " + lacking);
        }
        execute(
            "create table \"sales_by_quarter\" (\"the_year\" integer,"
            + " \"quarter\" integer, \"product_id\" integer, "
            + AGGREGATE_COLUMNS);
        execute(
            "insert into \"sales_by_quarter\" select \"the_year\","
            + " \"quarter\", \"product_id\", " + AGGREGATE_VALUES
            + " from \"sales\" left join \"calendar\""
            + " on \"ordered_on\" = \"the_date\""
            + " group by \"the_year\", \"quarter\", \"product_id\"");
        execute(
            "create table \"sales_by_employee\" (\"employee_id\" integer,"
            + " \"shipped_on\" date, " + AGGREGATE_COLUMNS);
        execute(
            "insert into \"sales_by_employee\" select \"employee_id\","
            + " \"shipped_on\", " + AGGREGATE_VALUES
            + " from \"sales\" group by \"employee_id\", \"shipped_on\"");
    }

    private String drawDate(List<String> dates) {
        return random.nextInt(8) == 0
            ? "null"
            : dates.get(random.nextInt(dates.size()));
    }

    private static final String AGGREGATE_COLUMNS =
        "\"fact_count\" integer, \"units\" double precision,"
        + " \"smallest\" double precision, \"largest\" double precision,"
        + " \"average\" double precision)";
    private static final String AGGREGATE_VALUES =
        "count(*), sum(\"units\"), min(\"units\"), max(\"units\"),"
        + " avg(\"units\")";

    private Connection connect(Rights rights, boolean useAggregates) {
        final Util.PropertyList properties = new Util.PropertyList();
        properties.put("Provider", "mondrian");
        properties.put("Jdbc", jdbcUrl);
        properties.put("JdbcUser", database.user);
        properties.put("JdbcPassword", "");
        properties.put("CatalogContent", createSchema(useAggregates));
        if (rights != Rights.NONE) {
            properties.put("Role", rights.name());
        }
        return DriverManager.getConnection(properties, null);
    }

    private static String createSchema(boolean useAggregates) {
        final StringBuilder xml = new StringBuilder(
            "<Schema name='Groups" + useAggregates
            + "' metamodelVersion='4.0'>\n"
            + "<PhysicalSchema>"
            + table("calendar", "the_date") + table("product", "product_id")
            + table("brand", "brand_key") + table("family", "family_id")
            + "<Link source='brand' target='product'><ForeignKey>"
            + "<Column name='brand_key'/></ForeignKey></Link>"
            + "<Link source='family' target='brand'><ForeignKey>"
            + "<Column name='family_id'/></ForeignKey></Link>"
            + table("employee", "employee_id")
            + table("employee_closure", "employee_id")
            + "<Link source='employee' target='employee_closure'><ForeignKey>"
            + "<Column name='employee_id'/></ForeignKey></Link>"
            + "<Table name='sales'/><Table name='sales_by_quarter'/>"
            + "<Table name='sales_by_employee'/></PhysicalSchema>\n"
            + "<Dimension name='Date' table='calendar' key='Day'><Attributes>"
            + attribute("Year", "the_year")
            + "<Attribute name='Quarter' hasHierarchy='false'><Key>"
            + "<Column name='the_year'/><Column name='quarter'/></Key>"
            + "<Name><Column name='quarter'/></Name></Attribute>"
            + attribute("Day", "the_date") + "</Attributes>"
            + "<Hierarchies>" + hierarchy("Dates", "Year", "Quarter", "Day")
            + "</Hierarchies></Dimension>\n"
            + "<Cube name='Sales'><Dimensions>"
            + "<Dimension name='Ordered' source='Date'/>"
            + "<Dimension name='Shipped' source='Date'/>\n"
            + "<Dimension name='Product' table='product' key='Product'>"
            + "<Attributes>"
            + "<Attribute name='Family' table='family' keyColumn='family_id'"
            + " hasHierarchy='false'/>"
            + "<Attribute name='Brand' table='brand' keyColumn='brand_id'"
            + " hasHierarchy='false'/>"
            + attribute("Product", "product_id") + "</Attributes>"
            + "<Hierarchies>"
            + hierarchy("Products", "Family", "Brand", "Product")
            + hierarchy("Flat", "Product") + "</Hierarchies></Dimension>\n"
            + "<Dimension name='Employee' table='employee' key='Employee'>"
            + "<Attributes>" + attribute("Boss", "boss_id")
            + attribute("Employee", "employee_id") + "</Attributes>"
            + "<Hierarchies><Hierarchy name='Employees' allMemberName='All'>"
            + "<Level attribute='Employee' parentAttribute='Boss'>"
            + "<Closure table='employee_closure' parentColumn='boss_id'"
            + " childColumn='employee_id'/></Level></Hierarchy>"
            + "<Hierarchy name='Teams' allMemberName='All'>"
            + "<Level attribute='Employee' parentAttribute='Boss'/>"
            + "</Hierarchy>"
            + "<Hierarchy name='Chiefs' allMemberName='All'>"
            + "<Level attribute='Employee' parentAttribute='Boss'>"
            + "<Closure table='employee_closure' parentColumn='boss_id'"
            + " childColumn='employee_id'/></Level></Hierarchy></Hierarchies>"
            + "</Dimension></Dimensions>\n"
            + "<MeasureGroups><MeasureGroup name='Sales' table='sales'>"
            + "<Measures>"
            + "<Measure name='Units' aggregator='sum' column='units'/>"
            + "<Measure name='Sales' aggregator='count'/>"
            + "<Measure name='Average' aggregator='avg' column='units'/>"
            + "<Measure name='Smallest' aggregator='min' column='units'/>"
            + "<Measure name='Largest' aggregator='max' column='units'/>"
            + "<Measure name='Orders' aggregator='distinct-count'"
            + " column='order_id'/></Measures><DimensionLinks>"
            + link("Ordered", "ordered_on") + link("Shipped", "shipped_on")
            + link("Product", "product_id") + link("Employee", "employee_id")
            + "</DimensionLinks></MeasureGroup>\n");
        if (useAggregates) {
            xml.append(
                aggregate("sales_by_quarter")
                + "<CopyLink dimension='Ordered' attribute='Quarter'>"
                + "<Column aggColumn='the_year' table='calendar'"
                + " name='the_year'/>"
                + "<Column aggColumn='quarter' table='calendar'"
                + " name='quarter'/></CopyLink>"
                + "<NoLink dimension='Shipped'/>"
                + link("Product", "product_id")
                + "<NoLink dimension='Employee'/>"
                + "</DimensionLinks></MeasureGroup>\n"
                + aggregate("sales_by_employee")
                + "<NoLink dimension='Ordered'/>"
                + link("Shipped", "shipped_on")
                + "<NoLink dimension='Product'/>"
                + link("Employee", "employee_id")
                + "</DimensionLinks></MeasureGroup>\n");
        }
        xml.append("</MeasureGroups></Cube>\n");
        for (Rights rights : Rights.values()) {
            if (rights != Rights.NONE) {
                xml.append(rights.toXml());
            }
        }
        return xml.append("</Schema>").toString();
    }

    private static String table(String name, String key) {
        return "<Table name='" + name + "'><Key><Column name='" + key
            + "'/></Key></Table>";
    }

    private static String attribute(String name, String column) {
        return "<Attribute name='" + name + "' keyColumn='" + column
            + "' hasHierarchy='false'/>";
    }

    private static String hierarchy(String name, String... levels) {
        final StringBuilder xml =
            new StringBuilder(
                "<Hierarchy name='" + name
                + "' allMemberName='All'>");
        for (String level : levels) {
            xml.append("<Level attribute='").append(level).append("'/>");
        }
        return xml.append("</Hierarchy>").toString();
    }

    private static String link(String dimension, String column) {
        return "<ForeignKeyLink dimension='" + dimension
            + "' foreignKeyColumn='" + column + "'/>";
    }

    private static String aggregate(String table) {
        return "<MeasureGroup table='" + table + "' type='aggregate'>"
            + "<Measures>"
            + "<MeasureRef name='Fact Count' aggColumn='fact_count'/>"
            + "<MeasureRef name='Sales' aggColumn='fact_count'/>"
            + "<MeasureRef name='Units' aggColumn='units'/>"
            + "<MeasureRef name='Average' aggColumn='average'/>"
            + "<MeasureRef name='Smallest' aggColumn='smallest'/>"
            + "<MeasureRef name='Largest' aggColumn='largest'/></Measures>"
            + "<DimensionLinks>";
    }
}

// End RandomGroupTest.java
