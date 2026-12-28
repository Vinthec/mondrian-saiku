/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// All Rights Reserved.
*/
package mondrian.test.oracle;

import mondrian.test.oracle.Calculator.*;
import mondrian.test.oracle.Formula.*;
import mondrian.test.oracle.SmallCube.*;

import java.util.*;

/**
 * Question about a {@link SmallCube}, drawn at random. It can be asked in MDX,
 * and answered by {@link Calculator}.
 */
final class Question {
    private static final String FORMULA = "[Measures].[Formula]";
    private static final String KEY = "[Measures].[Key]";

    /** One set of members, or sets of two dimensions, whose tuples are rows. */
    private final List<MemberSet> sets = new ArrayList<MemberSet>();
    /** Set of members that the measures are shown for; null if there is none. */
    private MemberSet columns;
    private final List<Member> slicer = new ArrayList<Member>();
    private final List<Measure> measures = new ArrayList<Measure>();
    private Formula formula;
    private Condition filter;
    private Formula key;
    private boolean top;
    private int limit;
    private boolean nonEmpty;

    private final SmallCube cube;
    private final Random random;

    private Question(SmallCube cube, Random random) {
        this.cube = cube;
        this.random = random;
    }

    static Question draw(SmallCube cube, Random random) {
        final Question question = new Question(cube, random);
        question.draw();
        return question;
    }

    private void draw() {
        final List<Dimension> dimensions = Arrays.asList(Dimension.values());
        Collections.shuffle(dimensions, random);
        final int axisSize = random.nextInt(2) == 0 ? 2 : 1;
        for (Dimension dimension : dimensions.subList(0, axisSize)) {
            sets.add(drawSet(drawLevel(dimension)));
        }
        if (axisSize == 2 && random.nextInt(2) == 0) {
            columns = sets.remove(1);
        }
        drawSlicer(drawLevel(dimensions.get(axisSize)));
        // A formula that somebody wrote may keep a row that has no facts, so
        // NON EMPTY is drawn with stored measures only.
        nonEmpty = random.nextInt(4) == 0;
        if (nonEmpty) {
            measures.add(pick(cube.measures()));
        } else {
            measures.addAll(Arrays.asList(cube.measures()));
            formula = drawFormula(3);
        }
        if (random.nextInt(3) == 0) {
            filter = drawCondition(2);
        }
        if (random.nextInt(2) == 0) {
            key = drawFormula(2);
            top = random.nextBoolean();
            limit = 1 + random.nextInt(8);
        }
    }

    private <T> T pick(T... values) {
        return values[random.nextInt(values.length)];
    }

    private Level drawLevel(Dimension dimension) {
        return pick(dimension.levels().toArray(new Level[0]));
    }

    /** All members of a level, or those below a member. */
    private MemberSet drawSet(Level level) {
        final List<Level> above = level.above();
        if (above.isEmpty() || random.nextBoolean()) {
            return new MemberSet(
                level.toMdx() + ".Members", cube.members(level));
        }
        final int distance = random.nextInt(above.size());
        final Member ancestor =
            pick(cube.members(above.get(distance)).toArray(new Member[0]));
        final List<Member> members = new ArrayList<Member>();
        for (Member member : cube.members(level)) {
            if (ancestor.leaves.containsAll(member.leaves)) {
                members.add(member);
            }
        }
        return new MemberSet(
            distance == 0
            ? ancestor.uniqueName + ".Children"
            : "Descendants(" + ancestor.uniqueName + ", " + level.toMdx() + ")",
            members);
    }

    /** Nothing, one member, or several. */
    private void drawSlicer(Level level) {
        final List<Member> members =
            new ArrayList<Member>(cube.members(level));
        Collections.shuffle(members, random);
        slicer.addAll(
            members.subList(0, Math.min(random.nextInt(4), members.size())));
    }

    private Formula drawFormula(int depth) {
        if (depth == 0 || random.nextInt(4) == 0) {
            return random.nextInt(4) == 0
                ? Formula.constant(pick(-3, 0, 1, 2, 5))
                : Formula.measure(pick(cube.measures()));
        }
        switch (random.nextInt(8)) {
        case 0:
            return Formula.iif(
                drawCondition(depth - 1),
                drawFormula(depth - 1),
                drawFormula(depth - 1));
        case 1:
            // Of the dimension that is on the axis: a set function changes the
            // current member, not the slicer.
            return Formula.ofSet(
                pick(SetFunction.values()),
                drawLevel(sets.get(0).members.get(0).level.dimension),
                drawFormula(depth - 1));
        default:
            final char operator = pick('+', '-', '*', '/');
            return Formula.operation(
                operator,
                drawFormula(depth - 1),
                // Without divisions by zero, no value of a dense cube is
                // undefined.
                operator == '/' && cube.isDense()
                    ? Formula.measure(pick(cube.measures()))
                    : drawFormula(depth - 1));
        }
    }

    private Condition drawCondition(int depth) {
        if (depth == 0 || random.nextInt(2) == 0) {
            return random.nextInt(5) == 0
                ? Condition.isEmpty(pick(cube.measures()))
                : Condition.compare(
                    pick("=", "<>", "<", "<=", ">", ">="),
                    drawFormula(1),
                    drawFormula(random.nextInt(2)));
        }
        return random.nextInt(4) == 0
            ? Condition.not(drawCondition(depth - 1))
            : Condition.junction(
                random.nextBoolean(),
                drawCondition(depth - 1),
                drawCondition(depth - 1));
    }

    String toMdx() {
        final StringBuilder with = new StringBuilder();
        final List<String> values = new ArrayList<String>();
        for (Measure measure : measures) {
            values.add(measure.toMdx());
        }
        if (formula != null) {
            values.add(FORMULA);
            with.append("  MEMBER ").append(FORMULA).append(" AS ")
                .append(formula.toMdx()).append("\n");
        }
        String set = sets.size() == 1
            ? sets.get(0).mdx
            : "Crossjoin(" + sets.get(0).mdx + ", " + sets.get(1).mdx + ")";
        if (filter != null) {
            set = "Filter(" + set + ", " + filter.toMdx() + ")";
        }
        if (key != null) {
            with.append("  MEMBER ").append(KEY).append(" AS ")
                .append(key.toMdx()).append("\n");
            set = (top ? "TopCount(" : "BottomCount(") + set + ", " + limit
                + ", " + KEY + ")";
        }
        final List<String> where = new ArrayList<String>();
        for (Member member : slicer) {
            where.add(member.uniqueName);
        }
        return (with.length() == 0 ? "" : "WITH\n" + with)
            + "SELECT "
            + (columns == null
                ? braces(values)
                : "Crossjoin(" + columns.mdx + ", " + braces(values) + ")")
            + " ON COLUMNS,\n  "
            + (nonEmpty ? "NON EMPTY " : "") + set + " ON ROWS\nFROM ["
            + SmallCube.NAME + "]"
            + (where.isEmpty() ? "" : "\nWHERE " + braces(where));
    }

    private static String braces(List<String> list) {
        final String s = list.toString();
        return "{" + s.substring(1, s.length() - 1) + "}";
    }

    Answer answer(final Calculator calculator) {
        final Context context =
            calculator.makes(Mistake.SLICER_IGNORED)
            ? cube.defaultContext()
            : cube.defaultContext().with(slicer);
        List<Row> rows = new ArrayList<Row>();
        for (Member member : sets.get(0).members) {
            final Row row = new Row(context).with(member);
            if (sets.size() == 1) {
                rows.add(row);
            } else {
                for (Member member1 : sets.get(1).members) {
                    rows.add(row.with(member1));
                }
            }
        }
        boolean certain = true;
        for (Iterator<Row> it = rows.iterator(); it.hasNext();) {
            final Row row = it.next();
            final Truth truth = filter == null
                ? Truth.TRUE
                : filter.evaluate(calculator, row.context);
            certain &= truth != Truth.UNKNOWN;
            if (truth != Truth.TRUE
                || calculator.makes(Mistake.MEMBERS_WITHOUT_FACTS_LEFT_OUT)
                && !calculator.hasFacts(row.context))
            {
                it.remove();
            }
        }
        if (key != null) {
            int count = certain ? limit : 0;
            if (count < rows.size()) {
                for (Iterator<Row> it = rows.iterator(); it.hasNext();) {
                    if (key.evaluate(calculator, it.next().context)
                        == Value.UNKNOWN)
                    {
                        it.remove();
                        count--;
                    }
                }
            }
            // The sort is stable: elements of the same key keep their order.
            Collections.sort(
                rows,
                new Comparator<Row>() {
                    public int compare(Row row0, Row row1) {
                        return compareKeys(
                            key.evaluate(calculator, row0.context),
                            key.evaluate(calculator, row1.context));
                    }
                });
            rows =
                rows.subList(0, Math.max(0, Math.min(count, rows.size())));
        }
        final Answer answer = new Answer();
        for (Row row : rows) {
            final List<Value> values = new ArrayList<Value>();
            boolean empty = true;
            for (Context cellContext : columnContexts(row.context)) {
                for (Measure measure : measures) {
                    final Value value = calculator.read(measure, cellContext);
                    empty &= value.isEmpty();
                    values.add(value);
                }
                if (formula != null) {
                    values.add(formula.evaluate(calculator, cellContext));
                }
            }
            if (!(nonEmpty && empty)) {
                answer.add(row.names, values);
            }
        }
        return answer;
    }

    /** Contexts of the columns that show measures, in a row. */
    private List<Context> columnContexts(Context context) {
        if (columns == null) {
            return Collections.singletonList(context);
        }
        final List<Context> contexts = new ArrayList<Context>();
        for (Member member : columns.members) {
            contexts.add(context.with(Collections.singletonList(member)));
        }
        return contexts;
    }

    private int compareKeys(Value value0, Value value1) {
        if (!value0.isDefined() || !value1.isDefined()) {
            return Boolean.compare(!value0.isDefined(), !value1.isDefined());
        }
        final int c = Double.compare(value0.number + 0d, value1.number + 0d);
        return top ? -c : c;
    }

    /** Position of the axis, and what its cells are about. */
    private static final class Row {
        private final List<String> names;
        private final Context context;

        Row(Context context) {
            this(Collections.<String>emptyList(), context);
        }

        private Row(List<String> names, Context context) {
            this.names = names;
            this.context = context;
        }

        Row with(Member member) {
            final List<String> list = new ArrayList<String>(names);
            list.add(member.uniqueName);
            return new Row(
                list, context.with(Collections.singletonList(member)));
        }
    }

    /** Members of a level. */
    private static final class MemberSet {
        final String mdx;
        final List<Member> members;

        MemberSet(String mdx, List<Member> members) {
            this.mdx = mdx;
            this.members = members;
        }
    }
}

// End Question.java
