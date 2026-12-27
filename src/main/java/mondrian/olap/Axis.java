/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// Copyright (C) 2001-2005 Julian Hyde
// Copyright (C) 2005-2007 Pentaho and others
// All Rights Reserved.
*/
package mondrian.olap;

import java.util.List;

/**
 * A <code>Axis</code> is a component of a {@link Result}.
 * It contains a list of {@link Position}s.
 *
 * @author jhyde
 * @since 6 August, 2001
 */
public interface Axis {
    List<Position> getPositions();

    /**
     * Returns whether the expression of the axis depends on a value that is
     * {@link Undefined undefined}, so that it might have other positions than
     * those of this axis, or in another order. The positions that this axis has
     * are certain.
     *
     * <p>For example, if targets are known by month and sales by day, no day
     * fulfills <code>[Target] &gt; 5</code> for certain. So an axis that
     * filters the days is empty; but it is uncertain, because it does not tell
     * that there is no such day.
     *
     * <p>Always false unless
     * {@link MondrianProperties#DistinguishUndefinedCells} is set.
     */
    default boolean isUncertain() {
        return false;
    }
}
// End Axis.java
