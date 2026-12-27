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
import mondrian.olap.fun.BuiltinFunTable;
import mondrian.olap.fun.FunInfo;

import java.util.*;

/**
 * Checks that no function draws a wrong conclusion from an unknown argument,
 * nor from a set or member that depends on one.
 *
 * <p>The functions come from the function table, so that this test finds a new
 * one, or one that was forgotten. It calls each function with ordinary
 * arguments, then replaces each argument in turn by one that depends on the
 * unknown value. As in {@link UndefinedCellTableTest}, it evaluates the call
 * again with several known values in place of the unknown one: what is given as
 * certain has to be there, and to be the same, for all of them.
 *
 * @see UndefinedCellTest
 */
public class UndefinedFunctionTableTest extends FoodMartTestCase {
    private static final String SALES = "[Measures].[Unit Sales]";
    private static final String MONTH = "[Time].[Calendar].[1997].[Q2].[6]";
    private static final String DAY1 = MONTH + ".[1]";
    private static final String DAY2 = MONTH + ".[2]";
    private static final String DAY3 = MONTH + ".[3]";
    private static final String CURRENT = "[Time].[Calendar].CurrentMember";
    private static final String WOMEN = "[Customer].[Gender].[F]";
    private static final String MEN = "[Customer].[Gender].[M]";

    /** Placeholder for the unknown value. */
    private static final String X = "x";
    /**
     * Target of a day, where only that of a month is known. Added to zero, so
     * that it is a number rather than a tuple to functions that accept both.
     */
    private static final String UNKNOWN =
        "(([Measures].[Target], " + DAY2 + ") + 0)";
    /** Values that the unknown one might have; one of them is empty. */
    private static final String[] VALUES = {
        "0", "(" + SALES + ", " + MONTH + ".[8])", "1", "5", "-3"};

    private static final String BY_DAY1 = byDay(X, "5", "0");
    private static final String BY_DAY2 = byDay("7", X, "-3");

    /**
     * Arguments by category. The first element of each array does not depend on
     * the unknown value, the others do. A function gets those of the first
     * array that it accepts.
     */
    private static final Map<Integer, String[][]> ARGUMENTS =
        new HashMap<Integer, String[][]>();

    static {
        final String[][] numbers = {
            {"2", X, "Iif(" + X + " > 1, 1, 2)", BY_DAY1, BY_DAY2},
            {"1", X, "Iif(" + X + " > 1, 1, 0)"}};
        ARGUMENTS.put(Category.Numeric, numbers);
        ARGUMENTS.put(Category.Integer, numbers);
        ARGUMENTS.put(
            Category.Value,
            new String[][] {numbers[0], strings("Jun 2, 1997", "Jun 3, 1997")});
        ARGUMENTS.put(
            Category.Logical,
            new String[][] {
                {"(1 = 1)", "(" + X + " > 1)", "(" + BY_DAY1 + " > 1)",
                    "(NOT " + BY_DAY2 + " > 1)"}});
        final String family =
            "{" + MONTH + ", " + DAY1 + ", " + DAY2 + ", " + DAY3 + "}";
        ARGUMENTS.put(
            Category.Set,
            new String[][] {
                {family,
                    "{" + MONTH + ", Filter({" + DAY1 + ", " + DAY2 + ", "
                    + DAY3 + "}, " + BY_DAY1 + " > 1)}",
                    "Filter(" + family + ", NOT " + BY_DAY2 + " > 1)",
                    "Order(" + family + ", " + BY_DAY1 + ", BDESC)",
                    iif("{" + MONTH + ", " + DAY1 + "}", "{" + DAY2 + "}")},
                {"{" + WOMEN + ", " + MEN + "}",
                    "Filter({" + WOMEN + ", " + MEN + "}, " + X + " > 1)",
                    iif("{" + WOMEN + "}", "{" + MEN + "}")},
                {"Crossjoin(" + family + ", {" + WOMEN + "})",
                    "Crossjoin(Filter(" + family + ", " + BY_DAY1 + " > 1), {"
                    + WOMEN + "})"}});
        ARGUMENTS.put(
            Category.Member,
            new String[][] {
                {DAY1, iif(DAY1, DAY3), iif(DAY2, MONTH)},
                {WOMEN, iif(WOMEN, MEN)},
                {MONTH, iif(MONTH, DAY1)}});
        ARGUMENTS.put(
            Category.Tuple,
            new String[][] {
                {"(" + DAY1 + ", " + WOMEN + ")",
                    iif("(" + DAY1 + ", " + WOMEN + ")",
                        "(" + DAY2 + ", " + WOMEN + ")")},
                {"(" + SALES + ", " + DAY1 + ")",
                    iif("(" + SALES + ", " + DAY1 + ")",
                        "(" + SALES + ", " + DAY2 + ")")}});
        ARGUMENTS.put(
            Category.Level,
            new String[][] {
                {"[Time].[Calendar].[Month]",
                    iif("[Time].[Calendar].[Month]",
                        "[Time].[Calendar].[Quarter]")},
                {"[Time].[Calendar].[Day]",
                    iif("[Time].[Calendar].[Day]",
                        "[Time].[Calendar].[Month]")}});
        ARGUMENTS.put(
            Category.Hierarchy,
            new String[][] {
                {"[Customer].[Gender]",
                    iif("[Customer].[Gender]", "[Time].[Calendar]")},
                {"[Time].[Calendar]",
                    iif("[Time].[Calendar]", "[Time].[Weekly]")}});
        ARGUMENTS.put(
            Category.Dimension,
            new String[][] {
                {"[Customer]", iif("[Customer]", "[Time]")},
                {"[Measures]", iif("[Measures]", "[Time]")}});
        ARGUMENTS.put(
            Category.String,
            new String[][] {
                strings("[Measures]", "[Time].[Calendar]"),
                strings("[Time].[Calendar].[Month]", "[Time].[Calendar].[Day]"),
                strings("Month", "Quarter"),
                strings("(" + DAY1 + ", " + WOMEN + ")",
                    "(" + DAY2 + ", " + MEN + ")"),
                strings(DAY1, DAY2),
                strings("{" + DAY1 + "}", "{" + DAY2 + "}"),
                strings("d", "m"),
                strings("12", "7")});
        ARGUMENTS.put(
            Category.DateTime,
            new String[][] {
                {"DateSerial(1997, 6, 2)", "DateSerial(1997, 6, " + X + " + 1)",
                    iif("1", "2").replace("Iif(", "DateSerial(1997, 6, Iif(")
                    + ")"}});
        final String[] symbols = {
            "ALL", "EXCLUDEEMPTY", "SELF", "LEAVES", "POST", "RECURSIVE"};
        final String[][] symbolArguments = new String[symbols.length][];
        for (int i = 0; i < symbols.length; i++) {
            symbolArguments[i] = new String[] {symbols[i]};
        }
        ARGUMENTS.put(Category.Symbol, symbolArguments);
        ARGUMENTS.put(Category.Empty, new String[][] {{""}});
    }

    /**
     * Calls to functions whose arguments are peculiar, or are not in the
     * function table, by name.
     */
    private static final Map<String, String[]> SPECIAL_CALLS =
        new HashMap<String, String[]>();

    static {
        final String days = "{" + DAY1 + ", " + DAY2 + ", " + DAY3 + "}";
        final String positive = "Filter(" + days + ", " + BY_DAY1 + " > 1)";
        SPECIAL_CALLS.put(
            "()",
            new String[] {"{(" + iif(DAY1, DAY2) + ", " + WOMEN + ")}"});
        SPECIAL_CALLS.put(
            "{}",
            new String[] {"{" + DAY3 + ", " + iif(DAY1, DAY2) + "}"});
        SPECIAL_CALLS.put(
            "AS",
            new String[] {
                "Generate(" + positive + " as [A], {[A].Current})",
                "Filter(" + positive + " as [A], [A].CurrentOrdinal < 1)",
                "Filter(Order(" + days + ", " + BY_DAY1
                + ", BDESC) as [A], [A].CurrentOrdinal < 1)",
                "Generate({" + MONTH + "}, Head(" + positive + " as [A]))"});
        SPECIAL_CALLS.put(
            "Current",
            new String[] {
                "Generate(Head(Order(" + days + ", " + BY_DAY1
                + ")) as [A], {[A].Current})"});
        SPECIAL_CALLS.put(
            "CurrentOrdinal",
            new String[] {
                "Filter(" + positive + " as [A], [A].CurrentOrdinal > 0)"});
        SPECIAL_CALLS.put(
            "StrToSet",
            new String[] {
                "StrToSet(" + strings("{" + DAY1 + "}", "{" + DAY2 + "}")[1]
                + ", [Time].[Calendar])"});
        SPECIAL_CALLS.put(
            "StrToTuple",
            new String[] {
                "{StrToTuple("
                + strings(
                    "(" + DAY1 + ", " + WOMEN + ")",
                    "(" + DAY2 + ", " + WOMEN + ")")[1]
                + ", [Time].[Calendar], [Customer].[Gender])}"});
        SPECIAL_CALLS.put(
            "ToggleDrillState",
            new String[] {
                "ToggleDrillState({" + MONTH + ", " + DAY1 + "}, Filter({"
                + MONTH + "}, " + X + " > 1))"});
        SPECIAL_CALLS.put(
            "Cache", new String[] {"Cache(" + positive + ")"});
        SPECIAL_CALLS.put(
            "Cast",
            new String[] {
                "{" + DAY1 + ".Lead(Cast(" + X + " AS Integer))}"});
        SPECIAL_CALLS.put(
            "CoalesceEmpty",
            new String[] {
                "{" + DAY1 + ".Lead(CoalesceEmpty(" + X + ", 2))}"});
        SPECIAL_CALLS.put(
            "Extract",
            new String[] {
                "Extract(Crossjoin(" + positive + ", {" + WOMEN
                + "}), [Time].[Calendar])"});
        SPECIAL_CALLS.put(
            "Item",
            new String[] {
                "{" + days + ".Item(\"" + DAY2 + "\")}",
                "{" + positive + ".Item(\"" + DAY2 + "\")}",
                "{" + days + ".Item(" + strings(DAY1, DAY2)[1] + ")}"});
        SPECIAL_CALLS.put(
            "Order",
            new String[] {
                "Order(" + days + ", " + BY_DAY1 + ", BDESC)",
                "Order(" + positive + ", " + SALES + ", BDESC)",
                "Head(Order(" + days + ", " + BY_DAY1 + ", BASC))"});
        SPECIAL_CALLS.put(
            "Properties",
            new String[] {
                "{" + days + ".Item(Len(" + DAY1 + ".Properties("
                + iif("\"Caption\"", "\"MEMBER_UNIQUE_NAME\"") + ")) - 1)}",
                "{" + days + ".Item(Len(" + iif(DAY1, MONTH)
                + ".Properties(\"Caption\")) - 1)}"});
        SPECIAL_CALLS.put(
            "_CaseMatch",
            new String[] {
                "{" + days + ".Item(case " + X
                + " when 1 then 0 when 5 then 1 else 2 end)}",
                "{case " + X + " when 1 then " + DAY1 + " else " + DAY2
                + " end}"});
        SPECIAL_CALLS.put(
            "_CaseTest",
            new String[] {
                "{" + days + ".Item(case when " + X
                + " > 3 then 0 when " + X + " > 0 then 1 else 2 end)}",
                "{case when " + X + " > 1 then " + DAY1 + " else " + DAY2
                + " end}"});
    }

    /**
     * Functions that this test cannot call with the arguments above. If there
     * is a new function here, add an argument that suits it.
     */
    private static final Set<String> NOT_CALLED =
        new TreeSet<String>(
            Arrays.asList(
                // no expression has the type of the argument
                "IRR(array)", "IRR(array, numeric)",
                "MIRR(array, numeric, numeric)", "NPV(numeric, array)",
                // the arguments have to be constants
                "ParamRef(string)",
                "Parameter(string, hierarchy, member)",
                "Parameter(string, hierarchy, member, string)",
                "Parameter(string, hierarchy, set)",
                "Parameter(string, hierarchy, set, string)",
                "Parameter(string, symbol, numeric)",
                "Parameter(string, symbol, numeric, string)",
                "Parameter(string, symbol, string)",
                "Parameter(string, symbol, string, string)",
                // only for a parent-child hierarchy
                "$AggregateChildren(hierarchy)", "DataMember(member)",
                // fail whatever the argument is
                "IS NULL(level)", "LastPeriods(numeric)", "Members(string)",
                "Dimension(dimension) 0"));

    private final UndefinedCellTest cube = new UndefinedCellTest();

    protected void setUp() throws Exception {
        super.setUp();
        propSaver.set(propSaver.props.DistinguishUndefinedCells, true);
    }

    public TestContext getTestContext() {
        return cube.getTestContext();
    }

    /** Value of each of the first three days of the month. */
    private static String byDay(String value1, String value2, String value3) {
        return "Iif(" + CURRENT + " IS " + DAY1 + ", " + value1
            + ", Iif(" + CURRENT + " IS " + DAY2 + ", " + value2 + ", "
            + value3 + "))";
    }

    private static String iif(String value1, String value2) {
        return "Iif(" + X + " > 1, " + value1 + ", " + value2 + ")";
    }

    private static String[] strings(String value1, String value2) {
        return new String[] {
            "\"" + value1 + "\"",
            iif("\"" + value1 + "\"", "\"" + value2 + "\"")};
    }

    public void testFunctions() {
        final List<String> wrong = new ArrayList<String>();
        final Set<String> notCalled = new TreeSet<String>();
        for (FunInfo function : BuiltinFunTable.instance().getFunInfoList()) {
            final String[] calls = SPECIAL_CALLS.get(function.getName());
            if (calls != null) {
                for (String call : calls) {
                    if (!check(call, Category.Set, wrong)) {
                        notCalled.add(function.getName() + ": " + call);
                    }
                }
            }
            if (function.getReturnCategories() == null) {
                if (calls == null) {
                    notCalled.add(function.getName());
                }
                continue;
            }
            for (int i = 0; i < function.getReturnCategories().length; i++) {
                checkFunction(
                    function,
                    function.getReturnCategories()[i],
                    function.getParameterCategories()[i],
                    wrong,
                    calls == null ? notCalled : new HashSet<String>());
            }
        }
        assertEquals(
            Collections.emptyList(), wrong);
        assertEquals(NOT_CALLED, notCalled);
    }

    private void checkFunction(
        FunInfo function,
        int category,
        int[] parameters,
        List<String> wrong,
        Set<String> notCalled)
    {
        if (parameters.length == 0) {
            // does not depend on anything
            return;
        }
        final StringBuilder signature =
            new StringBuilder(function.getName()).append('(');
        for (int i = 0; i < parameters.length; i++) {
            signature.append(i == 0 ? "" : ", ").append(
                Category.instance.getName(parameters[i] & Category.Mask));
        }
        signature.append(')');
        final String[][] arguments =
            chooseArguments(function, category, parameters);
        if (arguments == null) {
            notCalled.add(signature.toString());
            return;
        }
        for (int i = 0; i < parameters.length; i++) {
            boolean called = arguments[i].length == 1;
            for (int j = 1; j < arguments[i].length; j++) {
                final String[] operands = first(arguments);
                operands[i] = arguments[i][j];
                called |= check(call(function, operands), category, wrong);
            }
            if (!called) {
                notCalled.add(signature + " " + i);
            }
        }
    }

    private static String[] first(String[][] arguments) {
        final String[] operands = new String[arguments.length];
        for (int i = 0; i < operands.length; i++) {
            operands[i] = arguments[i][0];
        }
        return operands;
    }

    /** Finds arguments that a function accepts. Returns null if none. */
    private String[][] chooseArguments(
        FunInfo function, int category, int[] parameters)
    {
        int combinations = 1;
        final String[][][] choices = new String[parameters.length][][];
        for (int i = 0; i < parameters.length; i++) {
            choices[i] = ARGUMENTS.get(parameters[i] & Category.Mask);
            if (choices[i] == null) {
                return null;
            }
            combinations *= choices[i].length;
        }
        for (int combination = 0; combination < combinations; combination++) {
            final String[][] arguments = new String[parameters.length][];
            int n = combination;
            for (int i = 0; i < parameters.length; i++) {
                arguments[i] = choices[i][n % choices[i].length];
                n /= choices[i].length;
            }
            final Outcome outcome =
                evaluate(call(function, first(arguments)), category);
            if (outcome.isComplete()) {
                return arguments;
            }
        }
        return null;
    }

    private static String call(FunInfo function, String[] operands) {
        final String name = function.getName();
        switch (function.getSyntax()) {
        case Infix:
            return "(" + operands[0] + " " + name + " " + operands[1] + ")";
        case Prefix:
            return "(" + name + " " + operands[0] + ")";
        case Postfix:
            return "(" + operands[0] + " " + name + ")";
        case Property:
            return operands[0] + "." + name;
        case Method:
            return operands[0] + "." + name + "("
                + list(Arrays.asList(operands).subList(1, operands.length))
                + ")";
        default:
            return name + "(" + list(Arrays.asList(operands)) + ")";
        }
    }

    private static String list(List<String> operands) {
        final StringBuilder buf = new StringBuilder();
        for (String operand : operands) {
            buf.append(buf.length() == 0 ? "" : ", ").append(operand);
        }
        return buf.toString();
    }

    /**
     * Checks a call that depends on the unknown value.
     *
     * @return Whether the call has a result for a value at least
     */
    private boolean check(String call, int category, List<String> wrong) {
        final List<Outcome> outcomes = new ArrayList<Outcome>();
        boolean called = false;
        for (String value : VALUES) {
            final Outcome outcome = evaluate(replace(call, value), category);
            outcomes.add(outcome);
            called |= outcome.error == null;
        }
        if (called) {
            evaluate(replace(call, UNKNOWN), category)
                .check(call, outcomes, wrong);
        }
        return called;
    }

    private static String replace(String expression, String value) {
        return expression.replaceAll(
            "\\b" + X + "\\b",
            java.util.regex.Matcher.quoteReplacement(value));
    }

    /** Cells that depend on a call. */
    private static String[] cells(String call, int category) {
        switch (category) {
        case Category.Set:
            return new String[] {
                "Count(" + call + ")",
                "Sum(" + call + ", " + SALES + ")",
                "Count([S])",
                "Avg([S], " + SALES + ")",
                "Count(Filter([S], " + SALES + " > 360))",
                "SetToStr(" + call + ")"};
        case Category.Member:
            return new String[] {
                call + ".UniqueName", "(" + SALES + ", " + call + ")",
                "Iif(" + call + " IS " + DAY1 + ", 1, 2)"};
        case Category.Tuple:
            return new String[] {"TupleToStr(" + call + ")"};
        case Category.Level:
            return new String[] {
                call + ".UniqueName", "Count(" + call + ".Members)"};
        case Category.Hierarchy:
        case Category.Dimension:
            return new String[] {call + ".UniqueName"};
        case Category.Logical:
            return new String[] {"Iif(" + call + ", 1, 2)"};
        default:
            return new String[] {call};
        }
    }

    private Outcome evaluate(String call, int category) {
        final Outcome outcome = new Outcome();
        final String from = " from [Sales and Targets]";
        final String[] cells = cells(call, category);
        final boolean isSet = category == Category.Set;
        final StringBuilder with = new StringBuilder("with ");
        final StringBuilder names = new StringBuilder();
        if (isSet) {
            with.append("set [S] as ").append(call).append("\n");
        }
        for (int i = 0; i < cells.length; i++) {
            with.append("member [Measures].[M").append(i).append("] as ")
                .append(cells[i]).append("\n");
            names.append(i == 0 ? "" : ", ")
                .append("[Measures].[M").append(i).append("]");
        }
        try {
            final Result result = getTestContext().executeQuery(
                with + "select {" + names + "} on 0" + from);
            for (int i = 0; i < cells.length; i++) {
                outcome.cells.put(
                    cells[i], toString(result.getCell(new int[] {i})));
            }
            if (isSet
                || category == Category.Member
                || category == Category.Tuple)
            {
                final String set = isSet ? call : "{" + call + "}";
                final String select = "select {" + SALES + "} on 0";
                for (String axis : new String[] {
                    set, "non empty " + set, isSet ? "[S]" : "",
                    isSet ? "non empty [S]" : ""})
                {
                    if (!axis.isEmpty()) {
                        outcome.addAxis(
                            axis,
                            getTestContext().executeQuery(
                                with + select + ", " + axis + " on 1" + from));
                    }
                }
                final Cell cell = getTestContext().executeQuery(
                    select + from + " where " + set).getCell(new int[] {0});
                outcome.cells.put("where " + set, toString(cell));
            }
        } catch (RuntimeException | AssertionError e) {
            Throwable t = e;
            while (t.getCause() != null) {
                t = t.getCause();
            }
            outcome.error = String.valueOf(t);
        }
        return outcome;
    }

    /** An empty cell is the same as zero. */
    private static String toString(Cell cell) {
        if (cell.isUndefined()) {
            return cell.getUndefined().name();
        } else if (cell.isError()) {
            return "error";
        } else if (cell.isNull()) {
            return "0.0";
        } else if (cell.getValue() instanceof Number) {
            final double value = ((Number) cell.getValue()).doubleValue();
            return String.valueOf(Math.round(value * 1e6) / 1e6 + 0d);
        } else {
            return String.valueOf(cell.getValue());
        }
    }

    /** What a call returns, on an axis and in cells. */
    private static class Outcome {
        /** Error of a query, or null */
        String error;
        final Map<String, String> cells = new LinkedHashMap<String, String>();
        final Map<String, List<String>> axes =
            new LinkedHashMap<String, List<String>>();
        final Set<String> uncertainAxes = new HashSet<String>();

        void addAxis(String set, Result result) {
            final Axis axis = result.getAxes()[1];
            final List<String> names = new ArrayList<String>();
            for (Position position : axis.getPositions()) {
                names.add(position.toString());
            }
            axes.put(set, names);
            if (axis.isUncertain()) {
                uncertainAxes.add(set);
            }
        }

        boolean isComplete() {
            return error == null && !cells.containsValue("error");
        }

        /**
         * Checks this outcome, that of the unknown value.
         *
         * @param call Function call
         * @param outcomes Those of known values
         * @param wrong List to add mistakes to
         */
        void check(String call, List<Outcome> outcomes, List<String> wrong) {
            if (error != null) {
                wrong.add(call + ": " + error);
                return;
            }
            // Expressions contain the value; so go by position.
            int i = 0;
            for (String cell : cells.values()) {
                final Set<String> values = new LinkedHashSet<String>();
                for (Outcome outcome : outcomes) {
                    values.add(
                        outcome.error != null
                        ? "error"
                        : new ArrayList<String>(outcome.cells.values()).get(i));
                }
                if (!cell.equals(Undefined.UNKNOWN.name())
                    && !values.equals(Collections.singleton(cell)))
                {
                    wrong.add(
                        call + ", cell " + i + ": " + cell + ", might be "
                        + values);
                }
                ++i;
            }
            i = 0;
            for (Map.Entry<String, List<String>> axis : axes.entrySet()) {
                final Set<List<String>> values =
                    new LinkedHashSet<List<String>>();
                for (Outcome outcome : outcomes) {
                    if (outcome.error == null) {
                        values.add(
                            new ArrayList<List<String>>(
                                outcome.axes.values()).get(i));
                    }
                }
                for (List<String> value : values) {
                    final List<String> extra =
                        new ArrayList<String>(axis.getValue());
                    for (String name : value) {
                        extra.remove(name);
                    }
                    if (!extra.isEmpty()) {
                        wrong.add(
                            call + ", axis " + i + ": " + axis.getValue()
                            + ", might be " + value);
                    }
                }
                if (values.size() > 1
                    && !uncertainAxes.contains(axis.getKey()))
                {
                    wrong.add(
                        call + ", axis " + i
                        + " is not uncertain, but might be " + values);
                }
                ++i;
            }
        }
    }
}

// End UndefinedFunctionTableTest.java
