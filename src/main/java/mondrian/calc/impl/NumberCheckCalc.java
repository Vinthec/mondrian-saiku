/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
*/
package mondrian.calc.impl;

import mondrian.calc.*;
import mondrian.olap.*;
import mondrian.olap.fun.FunUtil;
import mondrian.olap.type.ScalarType;

/**
 * Calculation that evaluates a function call as an
 * {@link Evaluator#beginOperation() operation}, which is
 * {@link Evaluator#setUndefined() undefined} if its result is not a number: NaN
 * or infinity.
 *
 * <p>All function calls go through this class if
 * {@link MondrianProperties#DistinguishUndefinedCells} is set, hence functions
 * do not need to look for arguments that have no mathematical result, such as
 * the logarithm of zero.
 */
public class NumberCheckCalc extends GenericCalc {
    private final Calc calc;
    private final DoubleCalc doubleCalc;

    private NumberCheckCalc(Exp exp, Calc calc) {
        super(exp, new Calc[] {calc});
        this.calc = calc;
        this.doubleCalc = (DoubleCalc) calc;
    }

    /**
     * Wraps a compiled function call, unless it cannot return NaN or infinity.
     *
     * @param exp Function call
     * @param calc Compiled function call
     * @return Compiled function call that checks its result
     */
    public static Calc wrap(Exp exp, Calc calc) {
        return exp.getType() instanceof ScalarType
            && calc instanceof DoubleCalc
            && !(calc instanceof ConstantCalc)
            ? new NumberCheckCalc(exp, calc)
            : calc;
    }

    public Object evaluate(Evaluator evaluator) {
        final Undefined outer = evaluator.beginOperation();
        try {
            final Object o = calc.evaluate(evaluator);
            if (o instanceof Double) {
                check((Double) o, evaluator);
            }
            return o;
        } finally {
            evaluator.endOperation(outer);
        }
    }

    public double evaluateDouble(Evaluator evaluator) {
        final Undefined outer = evaluator.beginOperation();
        try {
            final double d = doubleCalc.evaluateDouble(evaluator);
            check(d, evaluator);
            return d;
        } finally {
            evaluator.endOperation(outer);
        }
    }

    private static void check(double d, Evaluator evaluator) {
        if (Double.isNaN(d) || Double.isInfinite(d)) {
            evaluator.setUndefined();
        }
    }

    public ResultStyle getResultStyle() {
        return calc.getResultStyle();
    }

    public boolean isWrapperFor(Class<?> iface) {
        return iface.isInstance(this) || calc.isWrapperFor(iface);
    }

    public <T> T unwrap(Class<T> iface) {
        return iface.isInstance(this) ? iface.cast(this) : calc.unwrap(iface);
    }
}

// End NumberCheckCalc.java
