/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// All Rights Reserved.
*/
package mondrian.olap4j;

import mondrian.rolap.RolapCell;

import org.olap4j.metadata.Property;

/**
 * Undefined cell, as presented to the XMLA server.
 *
 * <p>The XMLA server omits a null cell from its response. In order that XMLA
 * clients can tell an undefined cell from an empty one, this cell says that it
 * is not null, but it has neither value nor formatted value; so the response
 * contains a <code>Cell</code> element that has neither a <code>Value</code>
 * nor a <code>FmtValue</code> element:
 *
 * <blockquote><pre>
 * &lt;Cell CellOrdinal="3"&gt;
 *   &lt;FormatString&gt;Standard&lt;/FormatString&gt;
 * &lt;/Cell&gt;</pre></blockquote>
 *
 * <p>The server always writes the first cell, even if it is null; if the cell
 * is merely empty, there is a <code>FmtValue</code> element.
 *
 * <p>Any other client of olap4j sees a {@link MondrianOlap4jCell}, which is
 * null.
 *
 * @see mondrian.olap.Cell#isUndefined()
 */
class UndefinedXmlaCell extends MondrianOlap4jCell {
    UndefinedXmlaCell(
        int[] coordinates,
        MondrianOlap4jCellSet olap4jCellSet,
        RolapCell cell)
    {
        super(coordinates, olap4jCellSet, cell);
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
        return "";
    }

    @Override
    public Object getPropertyValue(Property property) {
        if (property == Property.StandardCellProperty.VALUE
            || property == Property.StandardCellProperty.FORMATTED_VALUE
            || property == Property.StandardCellProperty.DATATYPE)
        {
            return null;
        }
        return super.getPropertyValue(property);
    }
}

// End UndefinedXmlaCell.java
