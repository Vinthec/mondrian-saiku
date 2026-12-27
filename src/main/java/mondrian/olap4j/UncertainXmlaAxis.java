/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// All Rights Reserved.
*/
package mondrian.olap4j;

import mondrian.olap.QueryAxis;
import mondrian.rolap.RolapAxis;

import org.olap4j.CellSetAxisMetaData;
import org.olap4j.metadata.Property;

import java.util.ArrayList;
import java.util.List;

/**
 * Uncertain axis, as presented to the XMLA server.
 *
 * <p>In order that XMLA clients can tell it from any other axis, even if it has
 * no position, it declares one more member property, named
 * <code>UNCERTAIN</code>, which the response lists in the description of the
 * axis:
 *
 * <blockquote><pre>
 * &lt;AxisInfo name="Axis0"&gt;
 *   &lt;HierarchyInfo name="Time"&gt;
 *     ...
 *     &lt;UNCERTAIN name="[Time].[UNCERTAIN]" type="xsd:boolean"/&gt;
 *   &lt;/HierarchyInfo&gt;
 * &lt;/AxisInfo&gt;</pre></blockquote>
 *
 * <p>The members of the axis are certain, so they have no such property.
 *
 * @see mondrian.olap.Axis#isUncertain()
 */
class UncertainXmlaAxis extends MondrianOlap4jCellSetAxis {
    private static final Property UNCERTAIN =
        new MondrianOlap4jProperty(
            new mondrian.olap.Property(
                "UNCERTAIN",
                mondrian.olap.Property.Datatype.TYPE_BOOLEAN,
                -1,
                false,
                true,
                false,
                "Whether the axis might have other members.")
            {
            });

    private final CellSetAxisMetaData metaData;

    UncertainXmlaAxis(
        MondrianOlap4jCellSet olap4jCellSet,
        QueryAxis queryAxis,
        RolapAxis axis)
    {
        super(olap4jCellSet, queryAxis, axis);
        this.metaData =
            new MondrianOlap4jCellSetAxisMetaData(
                (MondrianOlap4jCellSetMetaData) olap4jCellSet.getMetaData(),
                queryAxis)
            {
                @Override
                public List<Property> getProperties() {
                    final List<Property> properties =
                        new ArrayList<Property>(super.getProperties());
                    properties.add(UNCERTAIN);
                    return properties;
                }
            };
    }

    @Override
    public CellSetAxisMetaData getAxisMetaData() {
        return metaData;
    }
}

// End UncertainXmlaAxis.java
