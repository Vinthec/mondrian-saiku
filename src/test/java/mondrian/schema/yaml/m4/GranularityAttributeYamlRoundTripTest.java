/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// All Rights Reserved.
*/
package mondrian.schema.yaml.m4;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The {@code granularityAttribute} attribute of a {@code <ForeignKeyLink>}
 * survives the {@code XML → YAML → XML} round-trip in both directions.
 */
public class GranularityAttributeYamlRoundTripTest {

    private static final String XML =
        "<Schema name='G' metamodelVersion='4.0'>\n"
        + "  <PhysicalSchema>\n"
        + "    <Table name='target'/>\n"
        + "    <Table name='day'/>\n"
        + "  </PhysicalSchema>\n"
        + "  <Dimension name='Time' table='day' key='Day'>\n"
        + "    <Attributes>\n"
        + "      <Attribute name='Month' keyColumn='month_id'/>\n"
        + "      <Attribute name='Day' keyColumn='day_id'/>\n"
        + "    </Attributes>\n"
        + "  </Dimension>\n"
        + "  <Cube name='Targets'>\n"
        + "    <Dimensions>\n"
        + "      <Dimension source='Time'/>\n"
        + "    </Dimensions>\n"
        + "    <MeasureGroups>\n"
        + "      <MeasureGroup name='T' table='target'>\n"
        + "        <Measures>\n"
        + "          <Measure name='Target' column='amount'"
        + " aggregator='sum'/>\n"
        + "        </Measures>\n"
        + "        <DimensionLinks>\n"
        + "          <ForeignKeyLink dimension='Time'"
        + " foreignKeyColumn='month_row_id' granularityAttribute='Month'/>\n"
        + "        </DimensionLinks>\n"
        + "      </MeasureGroup>\n"
        + "    </MeasureGroups>\n"
        + "  </Cube>\n"
        + "</Schema>\n";

    @Test
    public void yamlEmitsGranularityAttribute() {
        String yaml = M4XmlToYaml.toYaml(XML);
        assertTrue(yaml.contains("granularity_attribute: \"Month\""), yaml);
    }

    @Test
    public void xmlYamlXmlPreservesGranularityAttribute() {
        String roundTripped = M4YamlToXml.toXml(M4XmlToYaml.toYaml(XML));
        assertTrue(
            roundTripped.replace('"', '\'')
                .contains("granularityAttribute='Month'"),
            roundTripped);
    }
}
