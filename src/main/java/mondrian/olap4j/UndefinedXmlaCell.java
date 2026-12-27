/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// All Rights Reserved.
*/
package mondrian.olap4j;

import mondrian.olap.Undefined;
import mondrian.rolap.RolapCell;

import org.olap4j.metadata.Property;

/**
 * Undefined cell, as presented to the XMLA server.
 *
 * <p>The XMLA server omits a null cell from its response. In order that XMLA
 * clients can tell an undefined cell from an empty one, this cell says that it
 * is not null, but it has no formatted value; so the response contains a
 * <code>Cell</code> element that has no <code>FmtValue</code> element. If the
 * value is {@link mondrian.olap.Undefined#UNKNOWN unknown}, there is no
 * <code>Value</code> element either; if there is
 * {@link mondrian.olap.Undefined#NO_VALUE none}, it is not a number:
 *
 * <blockquote><pre>
 * &lt;Cell CellOrdinal="3"&gt;
 *   &lt;FormatString&gt;Standard&lt;/FormatString&gt;
 * &lt;/Cell&gt;
 * &lt;Cell CellOrdinal="4"&gt;
 *   &lt;Value xsi:type="xsd:double"&gt;NaN&lt;/Value&gt;
 *   &lt;FormatString&gt;Standard&lt;/FormatString&gt;
 * &lt;/Cell&gt;</pre></blockquote>
 *
 * <p>The server always writes the first cell, even if it is null; if the cell
 * is merely empty, there is a <code>FmtValue</code> element.
 *
 * <p>Any other client of olap4j sees a {@link MondrianOlap4jCell}, which is
 * null.
 *
 * @see mondrian.olap.Cell#getUndefined()
 */
class UndefinedXmlaCell extends MondrianOlap4jCell {
    /**
     * Value of a cell that has none. A string, since JSON has no such number.
     */
    private static final String NOT_A_NUMBER = "NaN";

    /** Data type, whatever that of the measure. */
    private static final String NUMERIC = "Numeric";

    private final Undefined undefined;

    UndefinedXmlaCell(
        int[] coordinates,
        MondrianOlap4jCellSet olap4jCellSet,
        RolapCell cell)
    {
        super(coordinates, olap4jCellSet, cell);
        this.undefined = cell.getUndefined();
    }

    private boolean isUnknown() {
        return undefined == Undefined.UNKNOWN;
    }

    @Override
    public boolean isNull() {
        return false;
    }

    /**
     * {@inheritDoc}
     *
     * <p>In the tabular format, the server writes the value of each cell that
     * is not null, and requires that there is one.
     */
    @Override
    public Object getValue() {
        return isUnknown() ? "" : NOT_A_NUMBER;
    }

    @Override
    public Object getPropertyValue(Property property) {
        if (property == Property.StandardCellProperty.VALUE) {
            return isUnknown() ? null : NOT_A_NUMBER;
        }
        if (property == Property.StandardCellProperty.DATATYPE) {
            return isUnknown() ? null : NUMERIC;
        }
        if (property == Property.StandardCellProperty.FORMATTED_VALUE) {
            return null;
        }
        return super.getPropertyValue(property);
    }
}

// End UndefinedXmlaCell.java
