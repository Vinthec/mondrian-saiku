/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// All Rights Reserved.
*/
package mondrian.test.oracle;

import mondrian.olap.Undefined;

import org.olap4j.*;

import java.util.*;

/**
 * What a query returns: the members of each row, and the value of its cells.
 * A query with columns only has one row, without members.
 */
final class Answer {
    private final List<List<String>> rows = new ArrayList<List<String>>();
    /** Values are {@link Value}s, or the text of an error. */
    private final List<List<Object>> cells = new ArrayList<List<Object>>();

    void add(List<String> row, List<?> values) {
        rows.add(row);
        cells.add(new ArrayList<Object>(values));
    }

    /** Stands for the answer of an engine that fails. It equals no other. */
    static Answer failure(Exception e) {
        Throwable cause = e;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        final Answer answer = new Answer();
        answer.add(
            Collections.singletonList("failure: " + cause),
            Collections.emptyList());
        return answer;
    }

    int size() {
        return rows.size();
    }

    /** Returns this answer without the rows after the first ones. */
    Answer first(int count) {
        final Answer answer = new Answer();
        for (int i = 0; i < count; i++) {
            answer.add(rows.get(i), cells.get(i));
        }
        return answer;
    }

    /** Reads the answer of an engine. */
    static Answer of(CellSet cellSet) {
        final Answer answer = new Answer();
        final List<Position> columns =
            cellSet.getAxes().get(0).getPositions();
        if (cellSet.getAxes().size() == 1) {
            final List<Object> values = new ArrayList<Object>();
            for (Position column : columns) {
                values.add(valueOf(cellSet.getCell(column)));
            }
            answer.add(Collections.<String>emptyList(), values);
            return answer;
        }
        for (Position row : cellSet.getAxes().get(1).getPositions()) {
            final List<String> names = new ArrayList<String>();
            for (org.olap4j.metadata.Member member : row.getMembers()) {
                names.add(member.getUniqueName());
            }
            final List<Object> values = new ArrayList<Object>();
            for (Position column : columns) {
                values.add(valueOf(cellSet.getCell(column, row)));
            }
            answer.add(names, values);
        }
        return answer;
    }

    private static Object valueOf(Cell cell) {
        final Object value = cell.getValue();
        if (cell.isError()) {
            return "error: " + value;
        }
        if (value instanceof Number) {
            return Value.of(((Number) value).doubleValue());
        }
        if (value != null) {
            return "not a number: " + value;
        }
        final Undefined undefined = undefinedOf(cell);
        return undefined == null
            ? Value.NO_FACTS
            : undefined == Undefined.UNKNOWN ? Value.UNKNOWN : Value.NO_VALUE;
    }

    /** Returns why a cell is undefined, or null. */
    private static Undefined undefinedOf(Cell cell) {
        if (!(cell instanceof OlapWrapper)) {
            // The original engine does not tell.
            return null;
        }
        final OlapWrapper wrapper = (OlapWrapper) cell;
        try {
            return wrapper.isWrapperFor(mondrian.olap.Cell.class)
                ? wrapper.unwrap(mondrian.olap.Cell.class).getUndefined()
                : null;
        } catch (java.sql.SQLException e) {
            throw new AssertionError(e);
        }
    }

    /**
     * Compares with the answer of an engine. An empty cell is not zero, even if
     * it counts as zero.
     *
     * @return First difference, or null if the engine is right
     */
    String differenceWith(Answer engine) {
        if (!rows.equals(engine.rows)) {
            return "rows are " + engine.rows + ", should be " + rows;
        }
        for (int i = 0; i < rows.size(); i++) {
            for (int j = 0; j < cells.get(i).size(); j++) {
                final Object expected = cells.get(i).get(j);
                final Object actual = engine.cells.get(i).get(j);
                if (!(expected instanceof Value && actual instanceof Value
                      ? ((Value) expected).isShownAs((Value) actual)
                      : expected.equals(actual)))
                {
                    return "cell " + j + " of " + rows.get(i) + " is " + actual
                        + ", should be " + expected;
                }
            }
        }
        return null;
    }

    @Override
    public String toString() {
        final StringBuilder buf = new StringBuilder();
        for (int i = 0; i < rows.size(); i++) {
            buf.append(rows.get(i)).append(": ").append(cells.get(i))
                .append("\n");
        }
        return buf.toString();
    }
}

// End Answer.java
