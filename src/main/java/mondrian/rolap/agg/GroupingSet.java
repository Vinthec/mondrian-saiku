/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// Copyright (C) 2004-2005 Julian Hyde
// Copyright (C) 2005-2013 Pentaho and others
// All Rights Reserved.
*/
package mondrian.rolap.agg;

import mondrian.rolap.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;

/**
 * <p>A collection
 * of {@link mondrian.rolap.agg.Segment}s that can be represented
 * as a GROUP BY GROUPING SET in a SQL query.</p>
 *
 * @author Thiyagu
 * @since 05-Jun-2007
 */
public class GroupingSet {
    private final int cellRequestCount;
    private final List<Segment> segments;
    final Segment segment0;
    private final BitKey levelBitKey;
    private final BitKey measureBitKey;
    private final StarColumnPredicate[] predicates;
    private final SegmentAxis[] axes;
    private final RolapStar.Column[] columns;
    private final FactCondition condition;
    private FactCondition fullCondition;

    /**
     * Creates a GroupingSet.
     *
     * @param cellRequestCount Number of missed cells that need the segments
     * @param segments Constituent segments
     * @param levelBitKey Levels
     * @param measureBitKey Measures
     * @param predicates Predicates
     * @param columns Columns
     * @param condition Which facts count, apart from the columns
     */
    public GroupingSet(
        int cellRequestCount,
        List<Segment> segments,
        BitKey levelBitKey,
        BitKey measureBitKey,
        StarColumnPredicate[] predicates,
        RolapStar.Column[] columns,
        FactCondition condition)
    {
        this.cellRequestCount = cellRequestCount;
        this.segments = segments;
        this.segment0 = segments.get(0);
        this.levelBitKey = levelBitKey;
        this.measureBitKey = measureBitKey;
        this.predicates = predicates;
        this.axes = new SegmentAxis[predicates.length];
        this.columns = columns;
        this.condition = condition;
    }

    /**
     * Returns the same grouping set with some of the segments, or null if there
     * is none.
     *
     * @param filter Tells which segments
     */
    GroupingSet select(Predicate<Segment> filter) {
        final List<Segment> list = new ArrayList<Segment>();
        final BitKey bitKey = measureBitKey.emptyCopy();
        for (Segment segment : segments) {
            if (filter.test(segment)) {
                list.add(segment);
                bitKey.set(segment.aggMeasure.getBitPosition());
            }
        }
        return list.isEmpty()
            ? null
            : new GroupingSet(
                cellRequestCount, list, levelBitKey, bitKey, predicates,
                columns, condition);
    }

    /** Returns the number of missed cells that need the segments. */
    public int getCellRequestCount() {
        return cellRequestCount;
    }

    /** Returns which facts count, apart from the columns. */
    public FactCondition getCondition() {
        return condition;
    }

    /**
     * Returns which facts count, those that the predicates of the columns leave
     * out excepted, or null if a predicate is not a list of values.
     */
    FactCondition getFullCondition() {
        if (fullCondition == null) {
            final List<FactCondition> all = new ArrayList<FactCondition>();
            for (int i = 0; i < columns.length; i++) {
                final FactCondition values =
                    toCondition(columns[i], predicates[i]);
                if (values == null) {
                    return null;
                }
                all.add(values);
            }
            all.add(condition);
            fullCondition = FactCondition.and(all);
        }
        return fullCondition;
    }

    private static FactCondition toCondition(
        RolapStar.Column column, StarColumnPredicate predicate)
    {
        if (predicate instanceof LiteralColumnPredicate) {
            return ((LiteralColumnPredicate) predicate).getValue()
                ? FactCondition.ALL
                : FactCondition.NONE;
        }
        final List<? extends StarColumnPredicate> predicates =
            predicate instanceof ListColumnPredicate
                ? ((ListColumnPredicate) predicate).getPredicates()
                : Collections.singletonList(predicate);
        final List<Comparable> values = new ArrayList<Comparable>();
        for (StarColumnPredicate value : predicates) {
            if (!(value instanceof ValueColumnPredicate)) {
                return null;
            }
            values.add(((ValueColumnPredicate) value).getValue());
        }
        return values.isEmpty()
            ? FactCondition.NONE
            : FactCondition.ofValues(column, values);
    }

    public List<Segment> getSegments() {
        return segments;
    }

    public BitKey getLevelBitKey() {
        return levelBitKey;
    }

    public BitKey getMeasureBitKey() {
        return measureBitKey;
    }

    public SegmentAxis[] getAxes() {
        return axes;
    }

    public StarColumnPredicate[] getPredicates() {
        return predicates;
    }

    public RolapStar.Column[] getColumns() {
        return columns;
    }

    /**
     * Sets all the segments which are in loading state as failed
     */
    public void setSegmentsFailed() {
        for (Segment segment : segments) {
            // TODO: segment.setFailIfStillLoading();
        }
    }
}

// End GroupingSet.java
