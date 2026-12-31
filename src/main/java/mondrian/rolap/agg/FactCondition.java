/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// Copyright (C) 2026 Spicule
// All Rights Reserved.
*/
package mondrian.rolap.agg;

import mondrian.rolap.RolapStar;
import mondrian.rolap.RolapUtil;

import java.util.*;
import java.util.function.UnaryOperator;

/**
 * Condition that tells which rows of a fact table count.
 *
 * <p>It is all facts, no facts, a list of keys, all of several conditions, or
 * any of several conditions. A column belongs to a star, so it knows by which
 * relation the facts reach it: the date a task is due and the date it is done
 * are two columns, although they are the same column of one table.
 *
 * <p>Two conditions are equal if they are written alike, whatever the order of
 * their parts is.
 */
public abstract class FactCondition {
    /** All facts. */
    public static final FactCondition ALL = new Constant(true);

    /** No facts. */
    public static final FactCondition NONE = new Constant(false);

    /** Text of the condition, computed on first use. */
    private String text;

    private FactCondition() {
    }

    /**
     * Creates a condition that is met if columns have the values of a key.
     *
     * @param columns Columns
     * @param key Value of each column
     */
    public static FactCondition ofKey(
        List<RolapStar.Column> columns, List<Comparable> key)
    {
        return new Keys(columns, Collections.singleton(key));
    }

    /**
     * Creates a condition that is met if a table lists the fact's row of its
     * parent table under a value, such as an employee under a manager.
     *
     * @param column Column of the table
     * @param value Value
     */
    public static FactCondition ofListed(
        RolapStar.Column column, Comparable value)
    {
        return new Listed(column, Collections.singleton(value));
    }

    /** Creates a condition that is met if all of several ones are. */
    public static FactCondition and(Collection<FactCondition> conditions) {
        final Set<FactCondition> set = new LinkedHashSet<FactCondition>();
        for (FactCondition condition : conditions) {
            if (condition == NONE) {
                return NONE;
            } else if (condition instanceof And) {
                set.addAll(((And) condition).conditions);
            } else if (condition != ALL) {
                set.add(condition);
            }
        }
        switch (set.size()) {
        case 0:
            return ALL;
        case 1:
            return set.iterator().next();
        default:
            return new And(set);
        }
    }

    /** Creates a condition that is met if any of several ones is. */
    public static FactCondition or(Collection<FactCondition> conditions) {
        final Map<List<RolapStar.Column>, Set<List<Comparable>>> keys =
            new LinkedHashMap<List<RolapStar.Column>, Set<List<Comparable>>>();
        final Map<RolapStar.Column, Set<Comparable>> listed =
            new LinkedHashMap<RolapStar.Column, Set<Comparable>>();
        final Set<FactCondition> others = new LinkedHashSet<FactCondition>();
        final Deque<FactCondition> pending =
            new ArrayDeque<FactCondition>(conditions);
        while (!pending.isEmpty()) {
            final FactCondition condition = pending.poll();
            if (condition == ALL) {
                return ALL;
            } else if (condition instanceof Or) {
                pending.addAll(((Or) condition).conditions);
            } else if (condition instanceof Keys) {
                final Keys k = (Keys) condition;
                keys.computeIfAbsent(
                    k.columns, c -> new LinkedHashSet<List<Comparable>>())
                    .addAll(k.keys);
            } else if (condition instanceof Listed) {
                final Listed l = (Listed) condition;
                listed.computeIfAbsent(
                    l.column, c -> new LinkedHashSet<Comparable>())
                    .addAll(l.values);
            } else if (condition != NONE) {
                others.add(condition);
            }
        }
        final Set<FactCondition> set = new LinkedHashSet<FactCondition>();
        keys.forEach((columns, values) -> set.add(new Keys(columns, values)));
        listed.forEach((column, values) -> set.add(new Listed(column, values)));
        set.addAll(others);
        switch (set.size()) {
        case 0:
            return NONE;
        case 1:
            return set.iterator().next();
        default:
            return new Or(set);
        }
    }

    /**
     * Creates a condition that is met if all conditions of any of several rows
     * are. All rows have the same number of conditions.
     *
     * <p>It is as short as it can easily be. If the rows are all combinations
     * of some conditions, it tells these conditions of each column only once.
     * Otherwise, it does so for the column that has most of them.
     */
    public static FactCondition anyRow(Collection<List<FactCondition>> rows) {
        final Set<List<FactCondition>> distinctRows =
            new LinkedHashSet<List<FactCondition>>();
        final List<Set<FactCondition>> columns =
            new ArrayList<Set<FactCondition>>();
        for (List<FactCondition> row : rows) {
            if (row.contains(NONE) || !distinctRows.add(row)) {
                continue;
            }
            for (int i = 0; i < row.size(); i++) {
                if (columns.size() == i) {
                    columns.add(new LinkedHashSet<FactCondition>());
                }
                columns.get(i).add(row.get(i));
            }
        }
        if (distinctRows.isEmpty()) {
            return NONE;
        }
        long combinationCount = 1;
        int longest = 0;
        for (int i = 0; i < columns.size(); i++) {
            combinationCount *= columns.get(i).size();
            if (columns.get(i).size() > columns.get(longest).size()) {
                longest = i;
            }
        }
        if (combinationCount == distinctRows.size()) {
            final List<FactCondition> all = new ArrayList<FactCondition>();
            for (Set<FactCondition> column : columns) {
                all.add(or(column));
            }
            return and(all);
        }
        final Map<List<FactCondition>, List<FactCondition>> groups =
            new LinkedHashMap<List<FactCondition>, List<FactCondition>>();
        for (List<FactCondition> row : distinctRows) {
            final List<FactCondition> others =
                new ArrayList<FactCondition>(row);
            final FactCondition condition = others.remove(longest);
            groups.computeIfAbsent(
                others, o -> new ArrayList<FactCondition>()).add(condition);
        }
        final List<FactCondition> any = new ArrayList<FactCondition>();
        groups.forEach(
            (others, conditions) -> {
                final List<FactCondition> all =
                    new ArrayList<FactCondition>(others);
                all.add(or(conditions));
                any.add(and(all));
            });
        return or(any);
    }

    /** Calls the method of a visitor for this kind of condition. */
    public abstract <T> T accept(Visitor<T> visitor);

    /**
     * Returns the same condition on another fact table.
     *
     * @param converter Returns the column of the other star
     */
    public abstract FactCondition convert(
        UnaryOperator<RolapStar.Column> converter);

    /** Adds the columns of this condition to a set. */
    public abstract void collectColumns(Set<RolapStar.Column> columns);

    /**
     * Returns the tables that this condition looks at.
     *
     * @param required Whether to return only those of which a fact must have a
     *     row to meet this condition. Others are part of an alternative.
     */
    public abstract Set<RolapStar.Table> getTables(boolean required);

    /**
     * Returns how many comparisons a database makes for each fact, at most. A
     * list of values of one column is one, however long it is.
     */
    public abstract int getComparisonCount();

    /**
     * Returns the texts that tell the facts of a segment from others: none if
     * it has all facts.
     */
    public final List<String> toHeader() {
        return this == ALL
            ? Collections.<String>emptyList()
            : Collections.singletonList(toString());
    }

    abstract String computeText();

    @Override
    public final String toString() {
        if (text == null) {
            text = computeText();
        }
        return text;
    }

    @Override
    public final boolean equals(Object o) {
        return o == this
            || o instanceof FactCondition
            && toString().equals(o.toString());
    }

    @Override
    public final int hashCode() {
        return toString().hashCode();
    }

    private static String toText(RolapStar.Column column) {
        return column.getTable().getAlias() + "."
            + column.getExpression().toSql();
    }

    /** Writes a value so that no two lists of values have the same text. */
    private static void append(StringBuilder buf, Comparable value) {
        if (value == RolapUtil.sqlNullValue) {
            buf.append("null;");
        } else {
            final String s = String.valueOf(value);
            buf.append(s.length()).append(':').append(s).append(';');
        }
    }

    private static String toText(String operator, Collection<?> parts) {
        final List<String> texts = new ArrayList<String>(parts.size());
        for (Object part : parts) {
            texts.add(part.toString());
        }
        Collections.sort(texts);
        return operator + texts;
    }

    /**
     * What to do with each kind of condition.
     *
     * @param <T> Type of the result
     */
    public interface Visitor<T> {
        /** Visits all facts, or none. */
        T visitConstant(boolean value);

        /** Visits a condition that columns have the values of any key. */
        T visitKeys(
            List<RolapStar.Column> columns,
            Collection<List<Comparable>> keys);

        /**
         * Visits a condition that the column's table lists the row of its
         * parent table under any of several values. The table may have several
         * rows for a fact, so the facts must not be joined to it.
         */
        T visitListed(RolapStar.Column column, Collection<Comparable> values);

        /** Visits a condition that all of several conditions are met. */
        T visitAnd(Collection<FactCondition> conditions);

        /** Visits a condition that any of several conditions is met. */
        T visitOr(Collection<FactCondition> conditions);
    }

    private static final class Constant extends FactCondition {
        private final boolean value;

        Constant(boolean value) {
            this.value = value;
        }

        public <T> T accept(Visitor<T> visitor) {
            return visitor.visitConstant(value);
        }

        public FactCondition convert(
            UnaryOperator<RolapStar.Column> converter)
        {
            return this;
        }

        public void collectColumns(Set<RolapStar.Column> columns) {
        }

        public Set<RolapStar.Table> getTables(boolean required) {
            return Collections.emptySet();
        }

        public int getComparisonCount() {
            return 0;
        }

        String computeText() {
            return value ? "all" : "none";
        }
    }

    private static final class Keys extends FactCondition {
        final List<RolapStar.Column> columns;
        final Collection<List<Comparable>> keys;

        Keys(
            List<RolapStar.Column> columns, Collection<List<Comparable>> keys)
        {
            this.columns = columns;
            this.keys = keys;
        }

        public <T> T accept(Visitor<T> visitor) {
            return visitor.visitKeys(columns, keys);
        }

        public FactCondition convert(
            UnaryOperator<RolapStar.Column> converter)
        {
            final List<RolapStar.Column> list =
                new ArrayList<RolapStar.Column>(columns);
            list.replaceAll(converter);
            return new Keys(list, keys);
        }

        public void collectColumns(Set<RolapStar.Column> set) {
            set.addAll(columns);
        }

        public Set<RolapStar.Table> getTables(boolean required) {
            final Set<RolapStar.Table> tables =
                new LinkedHashSet<RolapStar.Table>();
            for (RolapStar.Column column : columns) {
                tables.add(column.getTable());
            }
            return tables;
        }

        public int getComparisonCount() {
            final Set<List<Comparable>> prefixes =
                new HashSet<List<Comparable>>();
            for (List<Comparable> key : keys) {
                prefixes.add(key.subList(0, key.size() - 1));
            }
            return prefixes.size();
        }

        String computeText() {
            final StringBuilder buf = new StringBuilder();
            for (RolapStar.Column column : columns) {
                buf.append(toText(column)).append(' ');
            }
            final List<String> list = new ArrayList<String>(keys.size());
            for (List<Comparable> key : keys) {
                final StringBuilder keyBuf = new StringBuilder();
                for (Comparable value : key) {
                    append(keyBuf, value);
                }
                list.add(keyBuf.toString());
            }
            return toText(buf.append("in ").toString(), list);
        }
    }

    private static final class Listed extends FactCondition {
        final RolapStar.Column column;
        final Collection<Comparable> values;

        Listed(RolapStar.Column column, Collection<Comparable> values) {
            this.column = column;
            this.values = values;
        }

        public <T> T accept(Visitor<T> visitor) {
            return visitor.visitListed(column, values);
        }

        public FactCondition convert(
            UnaryOperator<RolapStar.Column> converter)
        {
            return new Listed(converter.apply(column), values);
        }

        public void collectColumns(Set<RolapStar.Column> columns) {
            columns.add(column);
        }

        public Set<RolapStar.Table> getTables(boolean required) {
            return Collections.singleton(column.getTable().getParentTable());
        }

        public int getComparisonCount() {
            return 1;
        }

        String computeText() {
            final List<String> list = new ArrayList<String>(values.size());
            for (Comparable value : values) {
                final StringBuilder buf = new StringBuilder();
                append(buf, value);
                list.add(buf.toString());
            }
            return toText("listed under " + toText(column) + " ", list);
        }
    }

    /** Several conditions. */
    private abstract static class Junction extends FactCondition {
        final Set<FactCondition> conditions;

        Junction(Set<FactCondition> conditions) {
            this.conditions = conditions;
        }

        final Set<FactCondition> convertAll(
            UnaryOperator<RolapStar.Column> converter)
        {
            final Set<FactCondition> set = new LinkedHashSet<FactCondition>();
            for (FactCondition condition : conditions) {
                set.add(condition.convert(converter));
            }
            return set;
        }

        public void collectColumns(Set<RolapStar.Column> columns) {
            for (FactCondition condition : conditions) {
                condition.collectColumns(columns);
            }
        }

        final Set<RolapStar.Table> getAllTables(boolean required) {
            final Set<RolapStar.Table> tables =
                new LinkedHashSet<RolapStar.Table>();
            for (FactCondition condition : conditions) {
                tables.addAll(condition.getTables(required));
            }
            return tables;
        }

        public int getComparisonCount() {
            int count = 0;
            for (FactCondition condition : conditions) {
                count += condition.getComparisonCount();
            }
            return count;
        }
    }

    private static final class And extends Junction {
        And(Set<FactCondition> conditions) {
            super(conditions);
        }

        public <T> T accept(Visitor<T> visitor) {
            return visitor.visitAnd(conditions);
        }

        public FactCondition convert(
            UnaryOperator<RolapStar.Column> converter)
        {
            return and(convertAll(converter));
        }

        public Set<RolapStar.Table> getTables(boolean required) {
            return getAllTables(required);
        }

        String computeText() {
            return toText("and ", conditions);
        }
    }

    private static final class Or extends Junction {
        Or(Set<FactCondition> conditions) {
            super(conditions);
        }

        public <T> T accept(Visitor<T> visitor) {
            return visitor.visitOr(conditions);
        }

        public FactCondition convert(
            UnaryOperator<RolapStar.Column> converter)
        {
            return or(convertAll(converter));
        }

        public Set<RolapStar.Table> getTables(boolean required) {
            final Set<RolapStar.Table> tables = getAllTables(required);
            if (required) {
                for (FactCondition condition : conditions) {
                    tables.retainAll(condition.getTables(true));
                }
            }
            return tables;
        }

        String computeText() {
            return toText("or ", conditions);
        }
    }
}

// End FactCondition.java
