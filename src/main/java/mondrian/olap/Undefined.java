/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// All Rights Reserved.
*/
package mondrian.olap;

/**
 * Reason why an expression is undefined.
 *
 * <p>An undefined expression is not empty: where there are no fact rows, a
 * count is known, and it is zero.
 *
 * <p>If the operands of a computation have different reasons, the last one in
 * the order of declaration wins: if one of them has no value then there is no
 * result, whatever the value of the unknown one.
 *
 * @see Evaluator#setUndefined(Undefined)
 * @see MondrianProperties#DistinguishUndefinedCells
 */
public enum Undefined {
    /**
     * There is a value, but it is not known: the expression reads a measure
     * where the measure is not known, for instance a monthly target at a day.
     */
    UNKNOWN,

    /**
     * There is no value, because there is nothing to compute it from: the
     * average of no facts, or a division by zero.
     */
    NO_VALUE;

    /**
     * Combines the reasons of the operands of a computation.
     *
     * @param undefined0 Reason of the first operand, or null if it is defined
     * @param undefined1 Reason of the second operand, or null if it is defined
     * @return Reason of the result, or null if it is defined
     */
    public static Undefined combine(Undefined undefined0, Undefined undefined1)
    {
        if (undefined0 == null) {
            return undefined1;
        }
        if (undefined1 == null) {
            return undefined0;
        }
        return undefined0.compareTo(undefined1) > 0 ? undefined0 : undefined1;
    }
}

// End Undefined.java
