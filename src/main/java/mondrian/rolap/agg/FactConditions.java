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

import java.util.*;
import java.util.stream.Collectors;

/**
 * Conditions of one statement, each of which tells the facts of other segments.
 *
 * <p>Several conditions have the same {@link Shape}: they only differ in the
 * keys that some columns may have, such as the days of the year until each day.
 * The statement totals the facts of each key once, looks up which conditions
 * have the key, and adds up the totals of each condition.
 */
public final class FactConditions {
    private final FactCondition any;
    private final List<KeyLists> keyLists;
    private final List<List<Integer>> ordinals;

    private FactConditions(
        FactCondition any,
        List<KeyLists> keyLists,
        List<List<Integer>> ordinals)
    {
        this.any = any;
        this.keyLists = keyLists;
        this.ordinals = ordinals;
    }

    /** Creates the conditions of a statement that only has one. */
    public static FactConditions of(FactCondition condition) {
        return new FactConditions(
            condition,
            Collections.<KeyLists>emptyList(),
            Collections.singletonList(Collections.<Integer>emptyList()));
    }

    /**
     * Creates the conditions of a statement.
     *
     * @param conditions Different conditions of the same shape
     */
    static FactConditions of(List<FactCondition> conditions) {
        if (conditions.size() == 1) {
            return of(conditions.get(0));
        }
        final Shape shape = Shape.of(conditions.get(0));
        final List<FactCondition> all =
            new ArrayList<FactCondition>(shape.others);
        final List<KeyLists> keyLists = new ArrayList<KeyLists>();
        final List<List<Integer>> ordinals = new ArrayList<List<Integer>>();
        for (FactCondition condition : conditions) {
            assert Shape.of(condition).equals(shape);
            ordinals.add(new ArrayList<Integer>());
        }
        for (List<RolapStar.Column> columns : shape.keyColumns) {
            final Map<FactCondition, Integer> lists =
                new LinkedHashMap<FactCondition, Integer>();
            final List<Integer> listOrdinals = new ArrayList<Integer>();
            for (FactCondition condition : conditions) {
                final FactCondition.Keys keys = condition.getKeys(columns);
                lists.putIfAbsent(keys, lists.size());
                listOrdinals.add(lists.get(keys));
            }
            all.add(FactCondition.or(lists.keySet()));
            if (lists.size() > 1) {
                keyLists.add(new KeyLists(columns, lists.keySet()));
                for (int i = 0; i < ordinals.size(); i++) {
                    ordinals.get(i).add(listOrdinals.get(i));
                }
            }
        }
        assert new HashSet<List<Integer>>(ordinals).size() == ordinals.size()
            : "conditions are not different";
        return new FactConditions(
            FactCondition.and(all), keyLists, ordinals);
    }

    /** Returns the number of conditions. */
    public int size() {
        return ordinals.size();
    }

    /**
     * Returns the condition that a fact meets if it meets any of these. (It may
     * meet others too.)
     */
    public FactCondition getAny() {
        return any;
    }

    /**
     * Returns the lists of keys that tell the conditions from each other: none
     * if there is only one condition.
     */
    public List<KeyLists> getKeyLists() {
        return keyLists;
    }

    /**
     * Returns the ordinal of the list of keys that each condition has, among
     * each of {@link #getKeyLists()}.
     */
    public List<List<Integer>> getOrdinals() {
        return ordinals;
    }

    /**
     * Different lists of keys of the same columns. If they are all that tells
     * the conditions from each other, each condition has the ordinal of its
     * list.
     */
    public static final class KeyLists {
        private final List<RolapStar.Column> columns;
        private final List<Collection<List<Comparable>>> lists;

        private KeyLists(
            List<RolapStar.Column> columns, Collection<FactCondition> keys)
        {
            this.columns = columns;
            this.lists =
                keys.stream().map(k -> ((FactCondition.Keys) k).keys)
                    .collect(Collectors.toList());
        }

        public List<RolapStar.Column> getColumns() {
            return columns;
        }

        /** Returns the lists of keys. No list has a key twice. */
        public List<Collection<List<Comparable>>> getLists() {
            return lists;
        }
    }

    /**
     * What conditions must have in common, so that one statement can tell the
     * facts of each: the columns whose keys the database looks up, and all
     * other parts of the condition.
     */
    static final class Shape {
        private final Set<List<RolapStar.Column>> keyColumns =
            new LinkedHashSet<List<RolapStar.Column>>();
        private final Set<FactCondition> others =
            new LinkedHashSet<FactCondition>();

        private Shape() {
        }

        static Shape of(FactCondition condition) {
            final Shape shape = new Shape();
            for (FactCondition factor : condition.getFactors()) {
                if (!(factor instanceof FactCondition.Keys)
                    || !((FactCondition.Keys) factor).canLookUp()
                    || !shape.keyColumns.add(
                        ((FactCondition.Keys) factor).columns))
                {
                    shape.others.add(factor);
                }
            }
            return shape;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Shape
                && keyColumns.equals(((Shape) o).keyColumns)
                && others.equals(((Shape) o).others);
        }

        @Override
        public int hashCode() {
            return Objects.hash(keyColumns, others);
        }
    }
}

// End FactConditions.java
