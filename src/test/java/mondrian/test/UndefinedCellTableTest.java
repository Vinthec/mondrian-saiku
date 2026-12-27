/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// All Rights Reserved.
*/
package mondrian.test;

import mondrian.olap.*;

import java.util.*;

/**
 * Checks by enumeration the rules on {@link Undefined undefined} values.
 *
 * <p>An unknown value stands for a value that exists. So each expression that
 * reads one is evaluated again with several known values in its place. If the
 * results differ, the result is unknown. If they are the same, the result is
 * that one; to say that it is unknown is over-cautious but not false.
 *
 * @see UndefinedCellTest
 */
public class UndefinedCellTableTest extends FoodMartTestCase {
    private static final String SALES = "[Measures].[Unit Sales]";
    private static final String TARGET = "[Measures].[Target]";
    private static final String MONTH = "[Time].[Calendar].[1997].[Q2].[6]";
    private static final String CURRENT = "[Time].[Calendar].CurrentMember";

    /** Placeholder for the unknown value. */
    private static final String X = "x";
    /** Target of a day, where only that of a month is known. */
    private static final String UNKNOWN =
        "(" + TARGET + ", " + MONTH + ".[2])";
    /** Values that the unknown one might have; one of them is empty. */
    private static final String[] VALUES = {
        "0", "(" + SALES + ", " + MONTH + ".[8])", "1", "5", "-3", "7"};
    /** Expression that has no value. */
    private static final String NONE = "(1 / 0)";
    private static final String[] OPERANDS = {X, NONE, "5", "0"};

    /** Three days, whose sales are known. */
    private static final String DAYS =
        "{" + MONTH + ".[1], " + MONTH + ".[2], " + MONTH + ".[3]}";
    /** Placeholder for a value that depends on the day. */
    private static final String V = "v";

    private static final String[] ARITHMETIC = {"+", "-", "*", "/"};
    private static final String[] COMPARISONS = {">", "=", "<="};
    private static final String[] JUNCTIONS = {"AND", "OR", "XOR"};

    private final UndefinedCellTest cube = new UndefinedCellTest();

    protected void setUp() throws Exception {
        super.setUp();
        propSaver.set(propSaver.props.DistinguishUndefinedCells, true);
    }

    public TestContext getTestContext() {
        return cube.getTestContext();
    }

    /** Value of each of the three days. */
    private static String byDay(String value1, String value2, String value3) {
        return "Iif(" + CURRENT + " IS " + MONTH + ".[1], " + value1
            + ", Iif(" + CURRENT + " IS " + MONTH + ".[2], " + value2 + ", "
            + value3 + "))";
    }

    private static List<String> combine(
        Collection<String> left, String[] operators, String[] right)
    {
        final List<String> list = new ArrayList<String>();
        for (String operand0 : left) {
            for (String operator : operators) {
                for (String operand1 : right) {
                    list.add(
                        "(" + operand0 + " " + operator + " " + operand1 + ")");
                }
            }
        }
        return list;
    }

    private static List<String> computations() {
        final List<String> operands = Arrays.asList(OPERANDS);
        final List<String> simple = combine(operands, ARITHMETIC, OPERANDS);
        final List<String> list = new ArrayList<String>(simple);
        list.addAll(combine(simple, new String[] {"+", "*", "/"}, OPERANDS));
        list.addAll(
            combine(
                operands, new String[] {"+", "*", "/"},
                simple.toArray(new String[simple.size()])));
        simple.addAll(operands);
        for (String operand : simple) {
            list.add("Iif(IsEmpty(" + operand + "), 1, 2)");
            list.add("CoalesceEmpty(" + operand + ", 4)");
            list.add("CoalesceEmpty(" + X + ", " + operand + ")");
            list.add("Log(" + operand + ")");
            list.add("Sqr(" + operand + ")");
        }
        return list;
    }

    private static List<String> choices() {
        final List<String> list = new ArrayList<String>();
        for (String condition
            : combine(Arrays.asList(OPERANDS), COMPARISONS, OPERANDS))
        {
            list.add("Iif(NOT " + condition + ", 1, 2)");
            for (String branch : OPERANDS) {
                list.add("Iif(" + condition + ", " + branch + ", 1)");
                list.add("Iif(" + condition + ", 1, " + branch + ")");
            }
        }
        final String[] conditions = {
            "(" + X + " > 0)", "(" + X + " <= 5)", "(" + NONE + " > 0)",
            "(5 > 0)", "(0 > 0)"};
        for (String condition
            : combine(Arrays.asList(conditions), JUNCTIONS, conditions))
        {
            list.add("Iif(" + condition + ", 1, 2)");
            list.add("Iif(NOT " + condition + ", 1, 2)");
            list.add("Count(Filter(" + DAYS + ", " + condition + "))");
        }
        return list;
    }

    /** Values that depend on the day. */
    private static List<String> valuesByDay() {
        final List<String> list = new ArrayList<String>();
        for (String value1 : OPERANDS) {
            for (String value2 : OPERANDS) {
                for (String value3 : new String[] {X, NONE, "7"}) {
                    list.add(byDay(value1, value2, value3));
                }
            }
        }
        return list;
    }

    private static List<String> aggregates() {
        final List<String> functions = new ArrayList<String>();
        for (String function : new String[] {
            "Sum", "Avg", "Min", "Max", "Median", "StdevP", "Var"})
        {
            functions.add(function + "(" + DAYS + ", " + V + ")");
            functions.add("(1 + " + function + "(" + DAYS + ", " + V + "))");
        }
        functions.addAll(
            Arrays.asList(
                "Percentile(" + DAYS + ", " + V + ", 50)",
                "Covariance(" + DAYS + ", " + V + ", " + SALES + ")",
                "Correlation(" + DAYS + ", " + V + ", " + SALES + ")",
                "Rank(" + MONTH + ".[1], " + DAYS + ", " + V + ")",
                "Rank(" + MONTH + ".[3], " + DAYS + ", " + V + ")"));
        for (String set : SETS) {
            functions.add("Count(" + set + ")");
            functions.add("Sum(" + set + ", " + SALES + ")");
            functions.add("Avg(" + set + ", " + SALES + ")");
        }
        final List<String> list = new ArrayList<String>();
        for (String function : functions) {
            for (String value : valuesByDay()) {
                list.add(replace(function, V, value));
            }
        }
        return list;
    }

    private static final String POSITIVE =
        "Filter(" + DAYS + ", " + V + " > 1)";

    private static final String[] SETS = {
        POSITIVE,
        "Filter(" + DAYS + ", NOT " + V + " > 1)",
        "Order(" + DAYS + ", " + V + ", BDESC)",
        "TopCount(" + DAYS + ", 1, " + V + ")",
        "TopCount(" + DAYS + ", 2, " + V + ")",
        "TopCount(" + DAYS + ", 5, " + V + ")",
        "BottomCount(" + DAYS + ", 2, " + V + ")",
        "TopSum(" + DAYS + ", 6, " + V + ")",
        "BottomSum(" + DAYS + ", 6, " + V + ")",
        "TopPercent(" + DAYS + ", 50, " + V + ")",
        "BottomPercent(" + DAYS + ", 50, " + V + ")",
        "TopCount(" + POSITIVE + ", 2, " + V + ")",
        "Head(" + POSITIVE + ", 1)",
        "Tail(Order(" + DAYS + ", " + V + ", BASC), 1)",
        "Subset(" + POSITIVE + ", 1, 1)",
        "{" + POSITIVE + ".Item(0)}",
        "Except(" + DAYS + ", " + POSITIVE + ")",
        "Head(Except(" + DAYS + ", " + POSITIVE + "), 2)",
        "Intersect(" + DAYS + ", " + POSITIVE + ")",
        "Union(" + POSITIVE + ", {" + MONTH + ".[1]})",
        "Generate(" + DAYS + ", Filter({" + CURRENT + "}, " + V + " > 1))",
        "DrilldownLevelTop({" + MONTH + "}, 28, , " + V + ")",
        "Iif(" + X + " > 1, " + DAYS + ", {" + MONTH + "})",
    };

    private static String replace(String expression, String name, String value)
    {
        return expression.replaceAll(
            "\\b" + name + "\\b",
            java.util.regex.Matcher.quoteReplacement(value));
    }

    // ~ Cells ----------------------------------------------------------------

    public void testComputations() {
        checkCells(computations());
    }

    public void testChoices() {
        checkCells(choices());
    }

    public void testAggregates() {
        checkCells(aggregates());
    }

    private void checkCells(List<String> expressions) {
        final List<Set<String>> outcomes = new ArrayList<Set<String>>();
        for (String expression : expressions) {
            outcomes.add(new LinkedHashSet<String>());
        }
        for (String value : VALUES) {
            final List<String> results = evaluate(expressions, value);
            for (int i = 0; i < results.size(); i++) {
                outcomes.get(i).add(results.get(i));
            }
        }
        final List<String> results = evaluate(expressions, UNKNOWN);
        final List<String> wrong = new ArrayList<String>();
        int cautious = 0;
        for (int i = 0; i < results.size(); i++) {
            final String expected =
                outcomes.get(i).size() == 1
                ? outcomes.get(i).iterator().next()
                : Undefined.UNKNOWN.name();
            final String actual = results.get(i);
            if (actual.equals(expected)) {
                continue;
            }
            if (actual.equals(Undefined.UNKNOWN.name())) {
                ++cautious;
            } else {
                wrong.add(
                    expressions.get(i) + ": " + actual + ", might be "
                    + outcomes.get(i));
            }
        }
        assertEquals(Collections.emptyList(), wrong);
        assertTrue(
            cautious + " over-cautious results out of " + results.size(),
            cautious < results.size() * .2);
    }

    private List<String> evaluate(List<String> expressions, String value) {
        final int batchSize = 150;
        final List<String> results = new ArrayList<String>();
        for (int start = 0; start < expressions.size(); start += batchSize) {
            final List<String> batch =
                expressions.subList(
                    start, Math.min(start + batchSize, expressions.size()));
            final StringBuilder with = new StringBuilder("with ");
            final StringBuilder select = new StringBuilder();
            for (int i = 0; i < batch.size(); i++) {
                final String name = "[Measures].[M" + i + "]";
                with.append("member ").append(name).append(" as ")
                    .append(replace(batch.get(i), X, value)).append("\n");
                select.append(i == 0 ? "" : ", ").append(name);
            }
            final Result result = getTestContext().executeQuery(
                with + "select {" + select
                + "} on 0 from [Sales and Targets]");
            for (int i = 0; i < batch.size(); i++) {
                results.add(toString(result.getCell(new int[] {i})));
            }
        }
        return results;
    }

    /** An empty cell is the same as zero. */
    private static String toString(Cell cell) {
        if (cell.isUndefined()) {
            return cell.getUndefined().name();
        }
        final double value =
            cell.isNull() ? 0 : ((Number) cell.getValue()).doubleValue();
        return String.valueOf(Math.round(value * 1e6) / 1e6 + 0d);
    }

    // ~ Axes -----------------------------------------------------------------

    /**
     * Whatever the unknown value is, the elements of an axis belong there; and
     * the axis is uncertain if others might.
     */
    public void testAxes() {
        final List<String> wrong = new ArrayList<String>();
        for (String set : SETS) {
            for (String value1 : new String[] {X, "5"}) {
                for (String value2 : OPERANDS) {
                    for (String value3 : new String[] {X, "7"}) {
                        final String expression =
                            replace(set, V, byDay(value1, value2, value3));
                        if (!replace(expression, X, "").equals(expression)) {
                            checkAxis(expression, wrong);
                        }
                    }
                }
            }
        }
        assertEquals(Collections.emptyList(), wrong);
    }

    private void checkAxis(String set, List<String> wrong) {
        final Set<List<String>> outcomes = new LinkedHashSet<List<String>>();
        for (String value : VALUES) {
            final Axis axis = executeAxis(replace(set, X, value), "", false);
            assertFalse(set, axis.isUncertain());
            outcomes.add(names(axis));
        }
        final Axis axis = executeAxis(replace(set, X, UNKNOWN), "", false);
        for (List<String> outcome : outcomes) {
            if (!outcome.containsAll(names(axis))) {
                wrong.add(set + ": " + names(axis) + ", might be " + outcome);
            }
        }
        if (outcomes.size() > 1 && !axis.isUncertain()) {
            wrong.add(set + " is not uncertain, but might be " + outcomes);
        }
    }

    private Axis executeAxis(String set, String prefix, boolean named) {
        return getTestContext().executeQuery(
            (named ? "with set [S] as " + set + " " : "")
            + "select {" + SALES + "} on 0, " + prefix
            + (named ? "[S]" : set) + " on 1 from [Sales and Targets]")
            .getAxes()[1];
    }

    private static List<String> names(Axis axis) {
        final List<String> names = new ArrayList<String>();
        for (Position position : axis.getPositions()) {
            names.add(position.toString());
        }
        return names;
    }
}

// End UndefinedCellTableTest.java
