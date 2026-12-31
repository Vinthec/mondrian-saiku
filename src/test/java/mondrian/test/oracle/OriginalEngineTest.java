/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// All Rights Reserved.
*/
package mondrian.test.oracle;

import mondrian.olap4j.MondrianOlap4jDriver;
import mondrian.test.FoodMartHsqldbBootstrap;
import mondrian.test.calcite.corpus.*;
import mondrian.test.calcite.corpus.SmokeCorpus.NamedMdx;
import mondrian.test.oracle.Calculator.Change;
import mondrian.test.oracle.SmallCube.Kind;

import org.junit.jupiter.api.*;

import java.io.File;
import java.sql.Connection;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Asks the same questions to the engine and to {@link OriginalEngine}. Where
 * every cell has facts and no division is by zero, nothing may have changed.
 * Elsewhere, every difference has to come from a {@link Change}.
 */
public class OriginalEngineTest {
    private static final int COUNT =
        Integer.getInteger("mondrian.test.questions.count", 200);
    /** Number of questions about the same facts. */
    private static final int PER_CUBE = 50;

    private static OriginalEngine original;

    @BeforeAll
    public static void loadOriginal() throws Exception {
        original = new OriginalEngine();
    }

    /** Random questions, about facts that leave no cell empty. */
    @Test
    public void testDenseCube() throws Exception {
        final Random random = new Random(RandomQuestionTest.SEED);
        final List<String> differences = new ArrayList<String>();
        final SmallCube cube = new SmallCube(random, Kind.DENSE);
        try {
            for (int i = 0; i < COUNT; i++) {
                final Question question = Question.draw(cube, random);
                final String mdx = question.toMdx();
                final Answer before = original.ask(cube.connectProperties(), mdx);
                compare(
                    differences, "original, question " + i, mdx,
                    question.answer(new Calculator(cube)),
                    before);
                compare(
                    differences, "engine, question " + i, mdx,
                    before,
                    ask(cube.connectProperties(), mdx));
            }
        } finally {
            cube.close();
        }
        assertNoDifferences(differences);
    }

    /**
     * Random questions, about facts that leave cells empty. Each engine has to
     * answer as {@link Calculator} does with its rules, so the differences
     * between the engines are those between the rules, and no other.
     */
    @Test
    public void testSparseCube() throws Exception {
        final Random random = new Random(RandomQuestionTest.SEED);
        final List<String> differences = new ArrayList<String>();
        final Map<Change, Integer> counts =
            new EnumMap<Change, Integer>(Change.class);
        SmallCube cube = null;
        try {
            // Some changes make a difference to few questions.
            for (int i = 0; i < 5 * COUNT; i++) {
                if (i % PER_CUBE == 0) {
                    if (cube != null) {
                        cube.close();
                    }
                    cube = new SmallCube(random, Kind.SPARSE);
                }
                final Question question = Question.draw(cube, random);
                final String mdx = question.toMdx();
                final Answer before =
                    question.answer(
                        new Calculator(cube, EnumSet.noneOf(Change.class)));
                final Answer asked =
                    original.ask(cube.connectProperties(), mdx);
                compare(
                    differences, "original, question " + i, mdx,
                    question.ranksNonEmpty()
                        ? before.first(
                            sizeOfRanking(cube, question, before, asked))
                        : before,
                    asked);
                compare(
                    differences, "engine, question " + i, mdx,
                    question.answer(new Calculator(cube)),
                    ask(cube.connectProperties(), mdx));
                for (Change change : Change.values()) {
                    if (before.differenceWith(
                            question.answer(
                                new Calculator(cube, EnumSet.of(change))))
                        != null)
                    {
                        counts.merge(change, 1, Integer::sum);
                    }
                }
            }
        } finally {
            if (cube != null) {
                cube.close();
            }
        }
        assertNoDifferences(differences);
        // The questions are about each of the changes.
        assertEquals(EnumSet.allOf(Change.class), counts.keySet());
    }

    /**
     * Returns how many rows of a ranking of non-empty members the original
     * engine has to show. If it leaves out all members without facts before it
     * ranks, it shows as many rows as there may be. If it leaves out none, they
     * take the place of others. How many it leaves out depends on how it
     * computes the set, so anything between is right.
     */
    private static int sizeOfRanking(
        SmallCube cube, Question question, Answer before, Answer asked)
    {
        final int least =
            question.answer(
                new Calculator(
                    cube, EnumSet.of(Change.MEMBERS_WITHOUT_FACTS))).size();
        return Math.min(before.size(), Math.max(least, asked.size()));
    }

    @Test
    public void testFoodMart() throws Exception {
        FoodMartHsqldbBootstrap.ensureExtracted();
        final Properties properties = new Properties();
        properties.setProperty("Provider", "mondrian");
        properties.setProperty("Jdbc", FoodMartHsqldbBootstrap.JDBC_URL);
        properties.setProperty("JdbcUser", "sa");
        properties.setProperty("JdbcPassword", "");
        properties.setProperty(
            "Catalog", new File("demo/FoodMart.mondrian.xml").toURI().toString());

        final List<NamedMdx> queries = new ArrayList<NamedMdx>();
        queries.addAll(SmokeCorpus.queries());
        queries.addAll(AggregateCorpus.queries());
        queries.addAll(CalcCorpus.queries());
        final List<String> differences = new ArrayList<String>();
        for (NamedMdx query : queries) {
            compare(
                differences, query.name, query.mdx,
                original.ask(properties, query.mdx),
                ask(properties, query.mdx));
        }
        assertNoDifferences(differences);
    }

    private static Answer ask(Properties properties, String mdx)
        throws Exception
    {
        final Connection connection =
            new MondrianOlap4jDriver().connect("jdbc:mondrian:", properties);
        try {
            return OriginalEngine.ask(connection, mdx);
        } finally {
            connection.close();
        }
    }

    private static void compare(
        List<String> differences,
        String name,
        String mdx,
        Answer expected,
        Answer actual)
    {
        final String difference = expected.differenceWith(actual);
        if (difference != null) {
            differences.add(name + ": " + difference + "\n" + mdx);
        }
    }

    private static void assertNoDifferences(List<String> differences) {
        assertTrue(
            differences.isEmpty(),
            differences.size() + " differences:\n"
            + String.join("\n\n", differences));
    }
}

// End OriginalEngineTest.java
