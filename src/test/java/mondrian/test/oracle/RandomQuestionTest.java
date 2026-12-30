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
import mondrian.test.PropertySaver;
import mondrian.test.oracle.Calculator.Mistake;

import org.junit.jupiter.api.*;
import org.olap4j.OlapException;

import java.sql.Connection;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Asks random questions about random facts, and compares the engine with
 * {@link Calculator}, which reads all facts for every value.
 *
 * <p>The questions are the same at each run. To ask others, set the system
 * properties {@code mondrian.test.questions.seed} and
 * {@code mondrian.test.questions.count}.
 */
public class RandomQuestionTest {
    static final long SEED =
        Long.getLong("mondrian.test.questions.seed", 20261228);
    private static final int COUNT =
        Integer.getInteger("mondrian.test.questions.count", 400);
    /** Number of questions about the same facts. */
    private static final int PER_CUBE = 100;

    private final PropertySaver propSaver = new PropertySaver();

    @BeforeEach
    public void setUp() {
        System.out.println(
            "Random questions: seed " + SEED + ", count " + COUNT);
        propSaver.set(propSaver.props.DistinguishUndefinedCells, true);
        // A question may have more nested conditions than the default allows.
        propSaver.set(propSaver.props.MaxEvalDepth, 30);
    }

    @AfterEach
    public void tearDown() {
        propSaver.reset();
    }

    /** Sets are computed in SQL where the engine is able to. */
    @Test
    public void testInSql() throws Exception {
        setNative(true);
        checkEngine();
    }

    @Test
    public void testInMemory() throws Exception {
        setNative(false);
        checkEngine();
    }

    private void setNative(boolean enabled) {
        propSaver.set(propSaver.props.EnableNativeCrossJoin, enabled);
        propSaver.set(propSaver.props.EnableNativeFilter, enabled);
        propSaver.set(propSaver.props.EnableNativeNonEmpty, enabled);
        propSaver.set(propSaver.props.EnableNativeTopCount, enabled);
    }

    private interface Check {
        /** Returns what is wrong with a question, or null. */
        String check(SmallCube cube, String mdx, Question question)
            throws Exception;
    }

    private void checkEngine() throws Exception {
        final List<String> differences = differences(
            new Check() {
                public String check(
                    SmallCube cube, String mdx, Question question)
                    throws Exception
                {
                    final Connection connection =
                        new MondrianOlap4jDriver().connect(
                            "jdbc:mondrian:", cube.connectProperties());
                    try {
                        return question.answer(
                            new Calculator(cube, Mistake.NONE))
                            .differenceWith(
                                OriginalEngine.ask(connection, mdx));
                    } catch (OlapException e) {
                        return "it fails: " + e.getCause();
                    } finally {
                        connection.close();
                    }
                }
            });
        assertTrue(
            differences.isEmpty(),
            differences.size() + " of " + COUNT + " answers are wrong, seed "
            + SEED + ". The first ones:\n"
            + String.join(
                "\n\n",
                differences.subList(0, Math.min(5, differences.size()))));
    }

    /**
     * Checks that the questions notice mistakes: each of them changes the
     * answer to some.
     */
    @Test
    public void testMistakesAreNoticed() throws Exception {
        for (final Mistake mistake : Mistake.values()) {
            final List<String> differences = differences(
                new Check() {
                    public String check(
                        SmallCube cube, String mdx, Question question)
                    {
                        return question
                            .answer(new Calculator(cube, Mistake.NONE))
                            .differenceWith(
                                question.answer(
                                    new Calculator(cube, mistake)));
                    }
                });
            assertEquals(
                mistake == Mistake.NONE, differences.isEmpty(),
                mistake + ": " + differences.size() + " differences");
        }
    }

    private static List<String> differences(Check check) throws Exception {
        final Random random = new Random(SEED);
        final List<String> differences = new ArrayList<String>();
        SmallCube cube = null;
        try {
            for (int i = 0; i < COUNT; i++) {
                if (i % PER_CUBE == 0) {
                    if (cube != null) {
                        cube.close();
                    }
                    cube = new SmallCube(random, false);
                }
                final Question question = Question.draw(cube, random);
                final String mdx = question.toMdx();
                final String difference = check.check(cube, mdx, question);
                if (difference != null) {
                    differences.add(
                        "Question " + i + ": " + difference + "\n" + mdx);
                }
            }
        } finally {
            if (cube != null) {
                cube.close();
            }
        }
        return differences;
    }
}

// End RandomQuestionTest.java
