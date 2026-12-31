/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// Copyright (C) 2026 Spicule
// All Rights Reserved.
*/
package mondrian.rolap;

import mondrian.olap.Util;
import mondrian.rolap.sql.SqlQuery;
import mondrian.server.Execution;
import mondrian.server.Locus;
import mondrian.spi.Dialect;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;

/**
 * Link from the facts of a measure group to an attribute that several rows of a
 * dimension share, for instance from a forecast to the month of a calendar of
 * days.
 *
 * <p>A join to the calendar would count a forecast once for each day of its
 * month. The facts are therefore joined to {@link Relation relations} that have
 * one row for each value of the attribute. There is one for each relation of
 * the dimension that holds an attribute which the link attribute determines
 * (see {@link RolapMeasureGroup#deduceAttributes}); each is joined directly to
 * the facts, by the key of the link attribute.
 *
 * <p>The other attributes, such as the day, have no value for these facts, so
 * they have no path to them.
 *
 * <p>Such relations exist only if the link attribute really determines the
 * others. This is {@link #findConflict checked} when the schema is loaded, by
 * one query on the tables of the dimension.
 */
class AttributeLink {
    private final RolapSchema.PhysRelation fact;
    private final List<RolapSchema.PhysColumn> foreignKeyList;
    private final RolapAttribute attribute;
    private final Set<RolapAttribute> attributes;
    private final RolapSchema.PhysSchema physSchema;

    /** Columns read from each relation. */
    private final Map<RolapSchema.PhysRelation, Usage> usages =
        new LinkedHashMap<RolapSchema.PhysRelation, Usage>();

    /** Path from the fact table to what stands for each relation. */
    private final Map<RolapSchema.PhysRelation, RolapSchema.PhysPath> paths =
        new LinkedHashMap<RolapSchema.PhysRelation, RolapSchema.PhysPath>();

    /**
     * Creates an AttributeLink.
     *
     * @param fact Fact table
     * @param foreignKeyList Columns of the fact table that hold the key of the
     *     attribute
     * @param attribute Attribute that the facts are linked to
     * @param attributes Attributes that it determines, itself included
     */
    AttributeLink(
        RolapSchema.PhysRelation fact,
        List<RolapSchema.PhysColumn> foreignKeyList,
        RolapAttribute attribute,
        Set<RolapAttribute> attributes)
    {
        this.fact = fact;
        this.foreignKeyList = foreignKeyList;
        this.attribute = attribute;
        this.attributes = attributes;
        this.physSchema = fact.getSchema();
        for (RolapAttribute attribute1 : attributes) {
            for (RolapSchema.PhysColumn column : columns(attribute1)) {
                addUsage(column);
            }
        }
    }

    /** Returns the columns that hold a member of an attribute. */
    private static Set<RolapSchema.PhysColumn> columns(RolapAttribute attribute)
    {
        final Set<RolapSchema.PhysColumn> columns =
            new LinkedHashSet<RolapSchema.PhysColumn>(attribute.getKeyList());
        columns.add(attribute.getNameExp());
        columns.add(attribute.getCaptionExp());
        columns.addAll(attribute.getOrderByList());
        columns.remove(null);
        return columns;
    }

    private void addUsage(RolapSchema.PhysColumn column) {
        Usage usage = usages.get(column.relation);
        if (usage == null) {
            usage = new Usage();
            usages.put(column.relation, usage);
        }
        final Set<RolapSchema.PhysColumn> inputs = inputs(column);
        for (RolapSchema.PhysColumn input : inputs) {
            if (inputs.size() == 1 && input != column) {
                usage.representatives.add(input);
            } else {
                usage.determined.add(input);
            }
        }
    }

    /** Returns the columns of the database that a column is computed from. */
    private static Set<RolapSchema.PhysColumn> inputs(
        RolapSchema.PhysColumn column)
    {
        final Set<RolapSchema.PhysColumn> inputs =
            new LinkedHashSet<RolapSchema.PhysColumn>();
        column.foreachColumn(
            new Util.Function1<RolapSchema.PhysColumn, Void>() {
                public Void apply(RolapSchema.PhysColumn input) {
                    inputs.add(input);
                    return null;
                }
            });
        return inputs;
    }

    /**
     * Returns whether each value of an attribute belongs to one row, so that
     * facts can be joined to the attribute as they are to the key of the
     * dimension.
     */
    static boolean isUnique(RolapAttribute attribute) {
        final SqlQuery query = createKeyQuery(attribute.getKeyList());
        for (RolapSchema.PhysColumn column : attribute.getKeyList()) {
            query.addSelectGroupBy(column.toSql(), null);
        }
        query.addHaving("count(*) > 1");
        return firstRow(
            attribute.getKeyList().get(0).relation.getSchema(),
            query.toSql(),
            attribute.getKeyList().size()) == null;
    }

    /** Returns the attribute that the facts are linked to. */
    RolapAttribute getAttribute() {
        return attribute;
    }

    /** Returns whether the facts have a value of an attribute. */
    boolean determines(RolapAttribute attribute) {
        return attributes.contains(attribute);
    }

    /**
     * Returns the path from the fact table to what stands for a relation of the
     * dimension, or null if the facts have no value of its attributes.
     */
    RolapSchema.PhysPath getPath(RolapSchema.PhysRelation relation) {
        return paths.get(relation);
    }

    /** Creates the relations that the facts are joined to. */
    void createRelations() {
        for (RolapSchema.PhysRelation relation : usages.keySet()) {
            paths.put(
                relation,
                new RolapSchema.PhysPathBuilder(fact)
                    .add(createRelation(relation), foreignKeyList)
                    .done());
        }
    }

    /**
     * Creates the relation that stands for a given relation of the dimension.
     *
     * @return Key by which the facts are joined to it
     */
    private RolapSchema.PhysKey createRelation(
        RolapSchema.PhysRelation relation)
    {
        final Usage usage = usages.get(relation);
        final Set<RolapSchema.PhysColumn> columns =
            new LinkedHashSet<RolapSchema.PhysColumn>(usage.determined);
        columns.addAll(attribute.getKeyList());
        final SqlQuery query = createQuery(columns);
        for (RolapSchema.PhysColumn column : usage.determined) {
            query.addGroupBy(
                column.toSql(),
                query.addSelect(column.toSql(), null, column.name));
        }
        for (RolapSchema.PhysColumn column : usage.representatives) {
            if (!usage.determined.contains(column)) {
                query.addSelect(
                    "min(" + column.toSql() + ")", null, column.name);
            }
        }

        // The key of the link attribute may be computed, or be in another
        // relation. If so, the relation holds a copy of it.
        final List<String> keyNames = new ArrayList<String>();
        for (RolapSchema.PhysColumn column : attribute.getKeyList()) {
            if (usage.determined.contains(column)) {
                keyNames.add(column.name);
            } else {
                final String name = "link_key_" + keyNames.size();
                query.addGroupBy(
                    column.toSql(),
                    query.addSelect(column.toSql(), null, name));
                keyNames.add(name);
            }
        }

        final Relation linked =
            new Relation(relation, query.toSql(), physSchema.newAlias());
        final List<RolapSchema.PhysColumn> keyList =
            new ArrayList<RolapSchema.PhysColumn>();
        for (int i = 0; i < keyNames.size(); i++) {
            final RolapSchema.PhysColumn column = attribute.getKeyList().get(i);
            keyList.add(
                new RolapSchema.PhysRealColumn(
                    linked,
                    keyNames.get(i),
                    column.getDatatype(),
                    column.getInternalType(),
                    column.getColumnSize(),
                    column.getDatabaseType()));
        }
        for (RolapSchema.PhysColumn column : keyList) {
            linked.addColumn(column);
        }
        physSchema.tablesByName.put(linked.getName(), linked);
        return linked.addKey("primary", keyList);
    }

    /**
     * Looks for a value of the link attribute that does not determine the value
     * of another attribute, for instance a month that is in two quarters.
     *
     * @return Description of the conflict, or null if there is none
     */
    String findConflict() {
        if (firstConflict(determinedColumns(attributes)) == null) {
            return null;
        }
        for (RolapAttribute other : attributes) {
            final List<Object> key =
                firstConflict(
                    determinedColumns(Collections.singleton(other)));
            if (key != null) {
                return "the member of '" + attribute.getName() + "' with key "
                    + key + " belongs to several members of '"
                    + other.getName() + "'";
            }
        }
        throw Util.newInternal("conflict on no attribute of " + attributes);
    }

    /**
     * Returns the columns that must have one value for each value of the link
     * attribute.
     */
    private static Set<RolapSchema.PhysColumn> determinedColumns(
        Collection<RolapAttribute> attributes)
    {
        final Set<RolapSchema.PhysColumn> columns =
            new LinkedHashSet<RolapSchema.PhysColumn>();
        for (RolapAttribute attribute : attributes) {
            for (RolapSchema.PhysColumn column : columns(attribute)) {
                columns.add(column);
                final Set<RolapSchema.PhysColumn> inputs = inputs(column);
                if (inputs.size() > 1) {
                    columns.addAll(inputs);
                }
            }
        }
        return columns;
    }

    /**
     * Returns the first value of the link attribute that has several values of
     * given columns, or null.
     */
    private List<Object> firstConflict(Set<RolapSchema.PhysColumn> columns) {
        final Set<RolapSchema.PhysColumn> all =
            new LinkedHashSet<RolapSchema.PhysColumn>(attribute.getKeyList());
        final int keyCount = all.size();
        all.addAll(columns);
        final SqlQuery values = createQuery(all);
        values.setDistinct(true);
        final List<String> names = new ArrayList<String>();
        for (RolapSchema.PhysColumn column : all) {
            final String name = "v" + names.size();
            values.addSelect(column.toSql(), null, name);
            names.add(name);
        }
        final Dialect dialect = physSchema.dialect;
        final SqlQuery query = new SqlQuery(dialect);
        query.addFrom(values, "link_values", true);
        for (String name : names.subList(0, keyCount)) {
            query.addSelectGroupBy(
                dialect.quoteIdentifier("link_values", name), null);
        }
        query.addHaving("count(*) > 1");
        return firstRow(physSchema, query.toSql(), keyCount);
    }

    /**
     * Creates a query on the relations that hold given columns, restricted to
     * the rows that facts can be linked to.
     */
    private SqlQuery createQuery(Set<RolapSchema.PhysColumn> columns) {
        final SqlQuery query = createKeyQuery(attribute.getKeyList());
        final RolapSchema.PhysRelation start =
            attribute.getKeyList().get(0).relation;
        for (RolapSchema.PhysColumn column : columns) {
            for (RolapSchema.PhysColumn input : inputs(column)) {
                addFrom(query, start, input.relation);
            }
        }
        return query;
    }

    /** Creates a query on the relations that hold a key that is not null. */
    private static SqlQuery createKeyQuery(
        List<RolapSchema.PhysColumn> keyList)
    {
        final RolapSchema.PhysRelation start = keyList.get(0).relation;
        final SqlQuery query = new SqlQuery(start.getSchema().dialect);
        query.addFrom(start, start.getAlias(), true);
        for (RolapSchema.PhysColumn column : keyList) {
            addFrom(query, start, column.relation);
            query.addWhere(column.toSql() + " is not null");
        }
        return query;
    }

    /** Joins a relation of the dimension to a query, if it is not there. */
    private static void addFrom(
        SqlQuery query,
        RolapSchema.PhysRelation start,
        RolapSchema.PhysRelation relation)
    {
        final RolapSchema.PhysPath path;
        try {
            path = start.getSchema().getGraph().findPath(
                start, Collections.singleton(relation), false);
        } catch (RolapSchema.PhysSchemaException e) {
            throw Util.newInternal(
                e, "no path from " + start + " to " + relation);
        }
        RolapSchema.PhysRelation previous = start;
        for (RolapSchema.PhysHop hop : path.hopList) {
            if (hop.link != null) {
                query.addFrom(
                    hop.relation,
                    hop.relation.getAlias(),
                    previous.getAlias(),
                    hop.link.sql,
                    false);
            }
            previous = hop.relation;
        }
    }

    /** Executes a query, and returns the first values of its first row. */
    private static List<Object> firstRow(
        RolapSchema.PhysSchema physSchema,
        String sql,
        int columnCount)
    {
        final SqlStatement statement =
            RolapUtil.executeQuery(
                physSchema.jdbcSchema.getDataSource(),
                sql,
                null,
                1,
                0,
                new Locus(
                    new Execution(physSchema.internalStatement, 0),
                    "AttributeLink",
                    "while checking that an attribute can be linked to facts"),
                -1,
                -1,
                null);
        try {
            final ResultSet resultSet = statement.getResultSet();
            if (!resultSet.next()) {
                return null;
            }
            final List<Object> row = new ArrayList<Object>();
            for (int i = 1; i <= columnCount; i++) {
                row.add(resultSet.getObject(i));
            }
            return row;
        } catch (SQLException e) {
            throw statement.handle(e);
        } finally {
            statement.close();
        }
    }

    /** Columns that are read from a relation of the dimension. */
    private static class Usage {
        /**
         * Columns that the link attribute determines: those that hold an
         * attribute, and those that are combined to compute one.
         */
        final Set<RolapSchema.PhysColumn> determined =
            new LinkedHashSet<RolapSchema.PhysColumn>();

        /**
         * Columns from which an attribute is computed alone, such as the date
         * from which the year is computed. A month has many dates; as they all
         * have the same year, one of them is enough.
         */
        final Set<RolapSchema.PhysColumn> representatives =
            new LinkedHashSet<RolapSchema.PhysColumn>();
    }

    /**
     * Relation that stands for a relation of a dimension in the joins of facts
     * linked to an attribute. It has one row for each value of the attribute.
     *
     * <p>It has the same alias and the same column names as the relation it
     * stands for. An expression on a column of the dimension is thus the same
     * SQL whatever facts it is joined to, and a column has the same identity in
     * all the fact tables and aggregate tables of a cube.
     */
    static class Relation extends RolapSchema.PhysView {
        private final String name;

        Relation(RolapSchema.PhysRelation relation, String sql, String suffix) {
            super(relation.getSchema(), relation.getAlias(), sql);
            this.name = relation.getAlias() + suffix;
        }

        @Override
        public String getName() {
            return name;
        }
    }
}

// End AttributeLink.java
