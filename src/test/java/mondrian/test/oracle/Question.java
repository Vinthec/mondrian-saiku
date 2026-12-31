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
    private static final String KEY = "[Measures].[Key]";

    /** One set of members, or sets of two dimensions, whose tuples are rows. */
    private final List<MemberSet> sets = new ArrayList<MemberSet>();
    /** What the measures are shown for; null if there is nothing. */
    private Columns columns;
    /** What the whole question is about; null if there is nothing. */
    private Group slicer;
    private final List<Measure> measures = new ArrayList<Measure>();
    /** What the measures and the formulas are drawn from. */
    private Measure[] usable;
    /** Calculated members: a deep formula, and a single operation. */
    private final List<Formula> formulas = new ArrayList<Formula>();
    private Condition filter;
    private Formula key;
    /** Whether the key is a calculated member, or written in the ranking. */
    private boolean keyIsMember;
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
        final List<Dimension> others =
            new ArrayList<Dimension>(
                dimensions.subList(axisSize, dimensions.size()));
        if (axisSize == 2 && random.nextInt(2) == 0) {
            final MemberSet set = sets.remove(1);
            columns = !isIrregular() || random.nextInt(3) == 0
                ? Columns.of(set)
                : drawGroupColumns(
                    Collections.singletonList(dimensions.get(1)));
        } else if (axisSize == 1 && isIrregular()
            && random.nextInt(3) == 0)
        {
            // for a group of tuples, or beside the slicer
            final List<Dimension> grouped =
                new ArrayList<Dimension>(
                    others.subList(0, 1 + random.nextInt(2)));
            columns = drawGroupColumns(grouped);
            others.removeAll(grouped);
        }
        drawSlicer(others);
        // A formula that somebody wrote may keep a row that has no facts, so
        // NON EMPTY is drawn with stored measures only.
        nonEmpty = random.nextInt(4) == 0;
        usable =
            nonEmpty && cube.getKind() == Kind.SPARSE
                // The original engine looks for non-empty members in one table,
                // and may lose those that only have facts in the other.
                ? EnumSet.complementOf(Measure.OF_GOALS).toArray(new Measure[0])
                : cube.measures();
        if (nonEmpty) {
            measures.add(pick(usable));
        } else {
            measures.addAll(Arrays.asList(usable));
            formulas.add(drawFormula(3));
            formulas.add(drawOperation(1));
        }
        if (random.nextInt(3) == 0) {
            filter = drawCondition(2);
        }
        if (random.nextInt(2) == 0) {
            key = drawFormula(random.nextInt(3));
            keyIsMember = random.nextBoolean();
            top = random.nextBoolean();
            limit = 1 + random.nextInt(8);
        }
    }

    /** Whether to ask what the original engine gets wrong. */
    private boolean isIrregular() {
        return cube.getKind() == Kind.IRREGULAR;
    }

    private <T> T pick(T... values) {
        return values[random.nextInt(values.length)];
    }

    private Level drawLevel(Dimension dimension) {
        return pick(dimension.levels().toArray(new Level[0]));
    }

    /** A member that contains a given one, is below it, or is the same. */
    private Member drawRelative(Member member) {
        final List<Member> relatives = new ArrayList<Member>();
        for (Level level : member.level.dimension.levels()) {
            for (Member other : cube.members(level)) {
                if (other.leaves.containsAll(member.leaves)
                    || member.leaves.containsAll(other.leaves))
                {
                    relatives.add(other);
                }
            }
        }
        return pick(relatives.toArray(new Member[0]));
    }

    private List<Level> drawLevels(List<Dimension> dimensions) {
        final List<Level> levels = new ArrayList<Level>();
        for (Dimension dimension : dimensions) {
            levels.add(drawLevel(dimension));
        }
        return levels;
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

    /** Nothing, one member or tuple, or several. */
    private void drawSlicer(List<Dimension> dimensions) {
        final int size = random.nextInt(4);
        if (size == 0 || dimensions.isEmpty()) {
            return;
        }
        slicer = drawGroup(
            null,
            dimensions.size() == 2 && isIrregular() && random.nextBoolean()
                ? dimensions
                : dimensions.subList(0, 1),
            size);
        if (!isIrregular() && slicer.isWholeDimension(cube)) {
            // For the original engine, it is the "all" member, where goals are
            // known.
            slicer = null;
        }
    }

    /**
     * Draws some members or tuples. In an irregular cube, they may have facts in
     * common: the first one may be there twice, or the others are made of
     * members that contain its members, or are below them. The original engine
     * counts such facts once or twice, depending on the others.
     */
    private Group drawGroup(
        Dimension owner, List<Dimension> dimensions, int size)
    {
        final List<Level> levels = drawLevels(dimensions);
        final boolean related = isIrregular() && random.nextBoolean();
        List<Member> first = null;
        final Set<List<Member>> tuples = new LinkedHashSet<List<Member>>();
        for (int i = 0; i < size; i++) {
            final List<Member> tuple = new ArrayList<Member>();
            for (int j = 0; j < levels.size(); j++) {
                tuple.add(
                    related && first != null
                        ? drawRelative(first.get(j))
                        : pick(
                            cube.members(levels.get(j)).toArray(
                                new Member[0])));
            }
            if (first == null) {
                first = tuple;
            }
            tuples.add(tuple);
        }
        final List<List<Member>> list = new ArrayList<List<Member>>(tuples);
        if (size > 1 && isIrregular() && random.nextInt(4) == 0) {
            list.add(list.get(0));
        }
        return new Group(owner, new ArrayList<Dimension>(dimensions), list);
    }

    /** A calculated member for a group, or members and their visual total. */
    private Columns drawGroupColumns(List<Dimension> dimensions) {
        final Dimension dimension = dimensions.get(0);
        // Stores have no "all" member that could have a visual total.
        if (dimensions.size() == 1 && dimension != Dimension.STORE
            && random.nextInt(3) == 0)
        {
            final Level level = drawLevel(dimension);
            final Set<Member> members = new LinkedHashSet<Member>();
            for (int i = 0; i < 3; i++) {
                members.add(pick(cube.members(level).toArray(new Member[0])));
            }
            return Columns.visualTotals(dimension, members);
        }
        return Columns.aggregate(
            random.nextInt(8) == 0
                ? new Group(
                    dimension,
                    dimensions,
                    Collections.<List<Member>>emptyList())
                : drawGroup(dimension, dimensions, 1 + random.nextInt(3)),
            // It makes no difference: the formula always comes first.
            pick(-10, 0, 10));
    }

    private Formula drawFormula(int depth) {
        if (depth == 0 || random.nextInt(4) == 0) {
            return random.nextInt(4) == 0
                ? Formula.constant(pick(-3, 0, 1, 2, 5))
                : Formula.measure(pick(usable));
        }
        switch (random.nextInt(9)) {
        case 8:
            return Formula.total(
                pick(usable), pick(Dimension.TIME, Dimension.PRODUCT));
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
            return drawOperation(depth);
        }
    }

    private Formula drawOperation(int depth) {
        final char operator = pick('+', '-', '*', '/');
        return Formula.operation(
            operator,
            drawFormula(depth - 1),
            // Without divisions by zero, no value of a dense cube is undefined.
            operator == '/' && cube.getKind() == Kind.DENSE
                ? Formula.measure(pick(usable))
                : drawFormula(depth - 1));
    }

    private Condition drawCondition(int depth) {
        if (depth == 0 || random.nextInt(2) == 0) {
            return random.nextInt(5) == 0
                ? Condition.isEmpty(pick(usable))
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
        for (Formula formula : formulas) {
            final String name =
                "[Measures].[Formula " + (formulas.indexOf(formula) + 1) + "]";
            values.add(name);
            with.append("  MEMBER ").append(name).append(" AS ")
                .append(formula.toMdx()).append("\n");
        }
        String set = sets.size() == 1
            ? sets.get(0).mdx
            : "Crossjoin(" + sets.get(0).mdx + ", " + sets.get(1).mdx + ")";
        if (filter != null) {
            set = "Filter(" + set + ", " + filter.toMdx() + ")";
        }
        if (key != null) {
            if (keyIsMember) {
                with.append("  MEMBER ").append(KEY).append(" AS ")
                    .append(key.toMdx()).append("\n");
            }
            set = (top ? "TopCount(" : "BottomCount(") + set + ", " + limit
                + ", " + (keyIsMember ? KEY : key.toMdx()) + ")";
        }
        if (columns != null) {
            with.append(columns.with);
        }
        return (with.length() == 0 ? "" : "WITH\n" + with)
            + "SELECT "
            + (columns == null
                ? braces(values)
                : "Crossjoin(" + columns.mdx + ", " + braces(values) + ")")
            + " ON COLUMNS,\n  "
            + (nonEmpty ? "NON EMPTY " : "") + set + " ON ROWS\nFROM ["
            + SmallCube.NAME + "]"
            + (slicer == null ? "" : "\nWHERE " + toMdx(slicer));
    }

    private static String toMdx(Group group) {
        if (group.tuples.isEmpty()) {
            String set = "";
            for (Dimension dimension : group.dimensions) {
                final String members =
                    dimension.levels().get(0).toMdx() + ".Members";
                set = set.isEmpty()
                    ? members
                    : "Crossjoin(" + set + ", " + members + ")";
            }
            return "Filter(" + set + ", 1 = 0)";
        }
        final List<String> elements = new ArrayList<String>();
        for (List<Member> tuple : group.tuples) {
            final List<String> names = new ArrayList<String>();
            for (Member member : tuple) {
                names.add(member.uniqueName);
            }
            elements.add(
                names.size() == 1
                    ? names.get(0)
                    : "(" + String.join(", ", names) + ")");
        }
        return braces(elements);
    }

    private static String braces(List<String> list) {
        final String s = list.toString();
        return "{" + s.substring(1, s.length() - 1) + "}";
    }

    Answer answer(final Calculator calculator) {
        final Context context =
            slicer == null || calculator.makes(Mistake.SLICER_IGNORED)
            ? cube.defaultContext()
            : with(calculator, cube.defaultContext(), slicer);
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
                && !calculator.hasFacts(row.context)
                || nonEmpty && key != null
                && !calculator.applies(Change.MEMBERS_WITHOUT_FACTS)
                && isEmpty(calculator, row))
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
                            calculator,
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
            for (Group group : columnGroups()) {
                final Context cellContext = group == null
                    ? row.context
                    : with(calculator, row.context, group);
                for (Measure measure : measures) {
                    values.add(calculator.read(measure, cellContext));
                }
                for (Formula formula : formulas) {
                    values.add(
                        group != null
                        && calculator.makes(Mistake.FORMULA_ADDED_UP)
                            ? addUp(calculator, formula, row.context, group)
                            : formula.evaluate(calculator, cellContext));
                }
            }
            if (!(nonEmpty && isEmpty(calculator, row))) {
                answer.add(row.names, values);
            }
        }
        return answer;
    }

    /** Whether no stored measure has facts in a row. */
    private boolean isEmpty(Calculator calculator, Row row) {
        for (Group group : columnGroups()) {
            final Context context = group == null
                ? row.context
                : with(calculator, row.context, group);
            for (Measure measure : measures) {
                if (calculator.hasFacts(measure, context)) {
                    return false;
                }
            }
        }
        return true;
    }

    private List<Group> columnGroups() {
        return columns == null
            ? Collections.<Group>singletonList(null)
            : columns.groups;
    }

    private static Context with(
        Calculator calculator, Context context, Group group)
    {
        return context.with(
            calculator.makes(Mistake.TUPLES_COMBINED)
                ? group.combined()
                : group);
    }

    /** Adds up a formula for each element of a group, which is wrong. */
    private Value addUp(
        Calculator calculator, Formula formula, Context context, Group group)
    {
        double sum = 0;
        for (List<Member> tuple : group.tuples) {
            final Value value =
                formula.evaluate(
                    calculator,
                    context.with(
                        new Group(
                            group.owner,
                            group.dimensions,
                            Collections.singletonList(tuple))));
            if (value.isDefined()) {
                sum += value.number;
            }
        }
        return Value.of(sum);
    }

    private int compareKeys(
        Calculator calculator, Value value0, Value value1)
    {
        if (!value0.isDefined() || !value1.isDefined()) {
            return Boolean.compare(!value0.isDefined(), !value1.isDefined());
        }
        int c = Integer.compare(
            placeOf(calculator, value0), placeOf(calculator, value1));
        if (c == 0) {
            c = Double.compare(value0.number + 0d, value1.number + 0d);
        }
        return top ? -c : c;
    }

    /** Where the original engine sorts a value that is no ordinary number. */
    private static int placeOf(Calculator calculator, Value value) {
        return value.isEmpty() && !calculator.applies(Change.EMPTY_IS_ZERO) ? 0
            : value.number == Double.NEGATIVE_INFINITY ? 1
            : Double.isNaN(value.number) ? 3
            : value.number == Double.POSITIVE_INFINITY ? 4
            : 2;
    }

    /** Whether the members that have facts are looked for in a ranking. */
    boolean ranksNonEmpty() {
        return nonEmpty && key != null;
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
            return new Row(list, context.with(member));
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

    /** Groups of members, for each of which all measures are shown. */
    private static final class Columns {
        /** Definition of the calculated member that the set has, if any. */
        final String with;
        final String mdx;
        final List<Group> groups;

        private Columns(String with, String mdx, List<Group> groups) {
            this.with = with;
            this.mdx = mdx;
            this.groups = groups;
        }

        static Columns of(MemberSet set) {
            final List<Group> groups = new ArrayList<Group>();
            for (Member member : set.members) {
                groups.add(single(member));
            }
            return new Columns("", set.mdx, groups);
        }

        static Columns aggregate(Group group, int solveOrder) {
            final String member =
                group.dimensions.get(0).hierarchy + ".[Group]";
            return new Columns(
                "  MEMBER " + member + " AS Aggregate(" + toMdx(group)
                + "), SOLVE_ORDER = " + solveOrder + "\n",
                "{" + member + "}",
                Collections.singletonList(group));
        }

        static Columns visualTotals(Dimension dimension, Set<Member> members) {
            final List<String> names = new ArrayList<String>();
            names.add(dimension.allToMdx());
            final List<Group> groups = new ArrayList<Group>();
            groups.add(Group.of(dimension, new ArrayList<Member>(members)));
            for (Member member : members) {
                names.add(member.uniqueName);
                groups.add(single(member));
            }
            return new Columns(
                "", "VisualTotals(" + braces(names) + ")", groups);
        }

        private static Group single(Member member) {
            return Group.of(
                member.level.dimension, Collections.singletonList(member));
        }
    }
}

// End Question.java
