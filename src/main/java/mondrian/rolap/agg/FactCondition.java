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
     * Creates a condition that is met if a column has any of several values.
     *
     * @param column Column
     * @param values Values, at least one
     */
    static FactCondition ofValues(
        RolapStar.Column column, Collection<Comparable> values)
    {
        final Set<List<Comparable>> keys =
            new LinkedHashSet<List<Comparable>>();
        for (Comparable value : values) {
            keys.add(Collections.singletonList(value));
        }
        return new Keys(Collections.singletonList(column), keys);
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
     * Otherwise, the values that a row gives to columns make one key if the
     * database looks up keys, and rows that only differ in their keys make one
     * list of keys. Other conditions are told only once for the column that
     * has most of them, unless this takes more comparisons.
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
        for (Set<FactCondition> column : columns) {
            combinationCount *= column.size();
        }
        if (combinationCount == distinctRows.size()) {
            final List<FactCondition> all = new ArrayList<FactCondition>();
            for (Set<FactCondition> column : columns) {
                all.add(or(column));
            }
            return and(all);
        }
        final FactCondition merged =
            anyKey(mergeLongest(distinctRows, columns));
        final FactCondition condition = anyKey(distinctRows);
        return condition.getComparisonCount() < merged.getComparisonCount()
            ? condition : merged;
    }

    /**
     * Shortens rows of conditions: if several only differ in the column that
     * has most conditions, among those with other conditions than a key to
     * look up, they become one row, which is met if any of these conditions
     * is.
     */
    private static Collection<List<FactCondition>> mergeLongest(
        Collection<List<FactCondition>> rows,
        List<Set<FactCondition>> columns)
    {
        int longest = -1;
        for (int i = 0; i < columns.size(); i++) {
            final Set<FactCondition> column = columns.get(i);
            if (!column.stream().allMatch(FactCondition::isKey)
                && (longest < 0
                    || column.size() > columns.get(longest).size()))
            {
                longest = i;
            }
        }
        if (longest < 0) {
            return rows;
        }
        final Map<List<FactCondition>, List<FactCondition>> groups =
            new LinkedHashMap<List<FactCondition>, List<FactCondition>>();
        for (List<FactCondition> row : rows) {
            final List<FactCondition> others =
                new ArrayList<FactCondition>(row);
            final FactCondition condition = others.remove(longest);
            groups.computeIfAbsent(
                others, o -> new ArrayList<FactCondition>()).add(condition);
        }
        final List<List<FactCondition>> result =
            new ArrayList<List<FactCondition>>(groups.size());
        groups.forEach(
            (others, conditions) -> {
                others.add(or(conditions));
                result.add(others);
            });
        return result;
    }

    /**
     * Creates a condition that is met if all conditions of any of several rows
     * are. Rows that only differ in their keys make one list of keys.
     */
    private static FactCondition anyKey(Collection<List<FactCondition>> rows) {
        final Map<FactCondition, List<FactCondition>> keys =
            new LinkedHashMap<FactCondition, List<FactCondition>>();
        for (List<FactCondition> row : rows) {
            // In the order of their texts, so that the order of the
            // hierarchies does not matter.
            final Map<RolapStar.Column, Comparable> values =
                new TreeMap<RolapStar.Column, Comparable>(
                    Comparator.comparing(
                        (RolapStar.Column column) -> toText(column)));
            final List<FactCondition> others = new ArrayList<FactCondition>();
            boolean possible = true;
            for (FactCondition condition : row) {
                if (condition == ALL || !condition.isKey()) {
                    others.add(condition);
                    continue;
                }
                final Keys k = (Keys) condition;
                final List<Comparable> key = k.keys.iterator().next();
                for (int i = 0; i < key.size(); i++) {
                    final Comparable value =
                        values.putIfAbsent(k.columns.get(i), key.get(i));
                    // Two hierarchies may ask for two values of one column.
                    possible &= value == null || value.equals(key.get(i));
                }
            }
            if (possible) {
                keys.computeIfAbsent(
                    and(others), o -> new ArrayList<FactCondition>())
                    .add(
                        values.isEmpty()
                            ? ALL
                            : ofKey(
                                new ArrayList<RolapStar.Column>(
                                    values.keySet()),
                                new ArrayList<Comparable>(values.values())));
            }
        }
        final List<FactCondition> any = new ArrayList<FactCondition>();
        keys.forEach(
            (others, list) -> any.add(and(Arrays.asList(others, or(list)))));
        return or(any);
    }

    /**
     * Returns whether this condition gives each of some columns one value, and
     * the database can look up a fact in a list of such keys.
     */
    private boolean isKey() {
        return this == ALL
            || this instanceof Keys
            && ((Keys) this).keys.size() == 1
            && ((Keys) this).canLookUp();
    }

    /** Returns conditions that are all met if, and only if, this one is. */
    final Collection<FactCondition> getFactors() {
        return this == ALL
            ? Collections.<FactCondition>emptySet()
            : this instanceof And
            ? ((And) this).conditions
            : Collections.singleton(this);
    }

    /**
     * Returns the first factor that gives some columns the values of any of
     * several keys, or null if there is none.
     */
    final Keys getKeys(List<RolapStar.Column> columns) {
        for (FactCondition factor : getFactors()) {
            if (factor instanceof Keys && ((Keys) factor).canLookUp()
                && ((Keys) factor).columns.equals(columns))
            {
                return (Keys) factor;
            }
        }
        return null;
    }

    /** Returns the number of keys that the database looks up, if any. */
    final int getKeyCount() {
        return this instanceof Keys && ((Keys) this).canLookUp()
            ? ((Keys) this).keys.size()
            : 0;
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
     * Returns how many comparisons the database makes for each fact, at most.
     * A list of values of one column is one, however long it is, and so is a
     * list of keys that the database looks up.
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
         * Visits a condition that several columns have the values of any of
         * several keys, which the database looks up in a table of values.
         */
        T visitKeyTable(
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

    /** Condition that columns have the values of any of several keys. */
    static final class Keys extends FactCondition {
        final List<RolapStar.Column> columns;
        final Collection<List<Comparable>> keys;

        Keys(
            List<RolapStar.Column> columns, Collection<List<Comparable>> keys)
        {
            this.columns = columns;
            this.keys = keys;
        }

        public <T> T accept(Visitor<T> visitor) {
            return keys.size() > 1 && columns.size() > 1 && canLookUp()
                ? visitor.visitKeyTable(columns, keys)
                : visitor.visitKeys(columns, keys);
        }

        /**
         * Returns whether the database can look up a fact in a table of these
         * keys. Others need an alternative for each. A text in such a table
         * must be converted to the type of the column, and the type of an
         * expression may not be known.
         */
        boolean canLookUp() {
            if (!columns.get(0).getStar().getSqlQueryDialect()
                .looksUpValues())
            {
                return false;
            }
            for (int i = 0; i < columns.size(); i++) {
                if (columns.get(i).getExpression().getDatabaseType() != null) {
                    continue;
                }
                for (List<Comparable> key : keys) {
                    final Comparable value = key.get(i);
                    if (value instanceof String || value instanceof UUID) {
                        return false;
                    }
                }
            }
            return true;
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
            if (canLookUp()) {
                return 1;
            }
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
