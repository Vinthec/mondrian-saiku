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
import mondrian.test.PropertySaver;
import mondrian.test.calcite.corpus.*;
import mondrian.test.calcite.corpus.SmokeCorpus.NamedMdx;
import mondrian.test.oracle.Calculator.Mistake;

import org.junit.jupiter.api.*;

import java.io.File;
import java.sql.Connection;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Asks the same questions to the engine and to {@link OriginalEngine}. Where
 * every cell has facts and no division is by zero, nothing may have changed.
 */
public class OriginalEngineTest {
    private static final int COUNT = 200;

    private static OriginalEngine original;
    private final PropertySaver propSaver = new PropertySaver();

    @BeforeAll
    public static void loadOriginal() throws Exception {
        original = new OriginalEngine();
    }

    @BeforeEach
    public void setUp() {
        propSaver.set(propSaver.props.DistinguishUndefinedCells, true);
    }

    @AfterEach
    public void tearDown() {
        propSaver.reset();
    }

    /** Random questions, about facts that leave no cell empty. */
    @Test
    public void testDenseCube() throws Exception {
        final Random random = new Random(RandomQuestionTest.SEED);
        final List<String> differences = new ArrayList<String>();
        final SmallCube cube = new SmallCube(random, true);
        try {
            for (int i = 0; i < COUNT; i++) {
                final Question question = Question.draw(cube, random);
                final String mdx = question.toMdx();
                final Answer before = original.ask(cube.connectProperties(), mdx);
                compare(
                    differences, "original, question " + i, mdx,
                    question.answer(new Calculator(cube, Mistake.NONE)),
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
