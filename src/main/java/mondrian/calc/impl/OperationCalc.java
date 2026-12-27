/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
*/
package mondrian.calc.impl;

import mondrian.calc.*;
import mondrian.mdx.ResolvedFunCall;
import mondrian.olap.*;
import mondrian.olap.type.*;

import java.util.Date;
import java.util.List;
import java.util.function.Supplier;

/**
 * Calculation that evaluates a function call as an
 * {@link Evaluator#beginOperation() operation}, and makes sure that the call
 * returns nothing uncertain if one of its operands is
 * {@link Evaluator#setUndefined(Undefined) undefined}.
 *
 * <p>All function calls go through this class if
 * {@link MondrianProperties#DistinguishUndefinedCells} is set. So a function
 * does not need to know that values may be undefined. If the call is
 * undefined:<ul>
 *
 * <li>it returns no member, tuple or string, and an empty set, because those
 * that the function has computed might be wrong. The exception is a set
 * function that declares that
 * {@link FunDef#returnsOnlyCertainElements() its elements are certain}
 * nevertheless. (The value of a number or a condition does not matter: the
 * enclosing call is undefined too.)</li>
 *
 * <li>an exception does not count, because its cause might be the operand. See
 * {@link Evaluator#isDueToUndefined(Throwable)}.</li>
 *
 * </ul>
 *
 * <p>A call that returns NaN or infinity is undefined, hence functions do not
 * need to look for arguments that have no mathematical result, such as the
 * logarithm of zero.
 */
public class OperationCalc extends GenericCalc {
    private final Calc calc;
    /** Whether the value is of no use if the call is undefined. */
    private final boolean checked;

    private OperationCalc(Exp exp, Calc calc) {
        super(exp, new Calc[] {calc});
        this.calc = calc;
        this.checked =
            !(exp.getType() instanceof NumericType)
            && !(exp.getType() instanceof BooleanType);
    }

    /**
     * Wraps a compiled function call.
     *
     * @param call Function call
     * @param calc Compiled function call; may be null
     * @return Compiled function call that takes undefined operands into account
     */
    public static Calc wrap(ResolvedFunCall call, Calc calc) {
        if (calc == null
            || calc instanceof ConstantCalc
            || calc instanceof OperationCalc
            || calc instanceof IterOperationCalc)
        {
            return calc;
        }
        final boolean certain =
            call.getFunDef().returnsOnlyCertainElements();
        if (calc instanceof ListCalc) {
            return new ListOperationCalc(call, (ListCalc) calc, certain);
        }
        if (calc instanceof IterCalc) {
            return new IterOperationCalc(call, (IterCalc) calc, certain);
        }
        return new OperationCalc(call, calc);
    }

    /**
     * Returns the calculation inside one that {@link #wrap} has returned.
     *
     * @param calc Any calculation
     * @return Calculation that is not wrapped
     */
    public static Calc getOperation(Calc calc) {
        return calc instanceof OperationCalc
            ? ((OperationCalc) calc).calc
            : calc instanceof IterOperationCalc
            ? ((IterOperationCalc) calc).calc
            : calc;
    }

    /**
     * Evaluates an operation.
     *
     * @param evaluator Evaluator
     * @param operation Operation
     * @return Result, or null if there is an exception that does not count
     */
    private static <T> T operate(Evaluator evaluator, Supplier<T> operation) {
        final Undefined outer = evaluator.beginOperation();
        final int savepoint = evaluator.savepoint();
        try {
            final T result = operation.get();
            return result instanceof Throwable
                && evaluator.isDueToUndefined((Throwable) result)
                ? null
                : result;
        } catch (RuntimeException | AssertionError e) {
            if (!evaluator.isDueToUndefined(e)) {
                throw e;
            }
            evaluator.restore(savepoint);
            return null;
        } finally {
            evaluator.endOperation(outer);
        }
    }

    public Object evaluate(Evaluator evaluator) {
        return operate(
            evaluator,
            () -> {
                final Object o = calc.evaluate(evaluator);
                if (o instanceof Double) {
                    checkNumber((Double) o, evaluator);
                }
                return checked ? ifDefined(o, evaluator) : o;
            });
    }

    public double evaluateDouble(Evaluator evaluator) {
        return calc instanceof DoubleCalc
            ? numberToDouble(
                operate(
                    evaluator,
                    () -> {
                        final double d =
                            ((DoubleCalc) calc).evaluateDouble(evaluator);
                        checkNumber(d, evaluator);
                        return d;
                    }))
            : super.evaluateDouble(evaluator);
    }

    public int evaluateInteger(Evaluator evaluator) {
        if (calc instanceof IntegerCalc) {
            final Integer i =
                operate(
                    evaluator,
                    () -> ((IntegerCalc) calc).evaluateInteger(evaluator));
            return i == null ? mondrian.olap.fun.FunUtil.IntegerNull : i;
        }
        return super.evaluateInteger(evaluator);
    }

    public boolean evaluateBoolean(Evaluator evaluator) {
        // Same conversions as AbstractExpCompiler.compileBoolean.
        if (calc instanceof BooleanCalc) {
            final Boolean b =
                operate(
                    evaluator,
                    () -> ((BooleanCalc) calc).evaluateBoolean(evaluator));
            return b != null && b;
        } else if (calc instanceof DoubleCalc) {
            return evaluateDouble(evaluator) != 0;
        } else {
            return evaluateInteger(evaluator) != 0;
        }
    }

    public Member[] evaluateTuple(Evaluator evaluator) {
        return operate(
            evaluator,
            () -> ifDefined(
                ((TupleCalc) calc).evaluateTuple(evaluator), evaluator));
    }

    public String evaluateString(Evaluator evaluator) {
        return operate(
            evaluator,
            () -> ifDefined(
                ((StringCalc) calc).evaluateString(evaluator), evaluator));
    }

    public Date evaluateDateTime(Evaluator evaluator) {
        return operate(
            evaluator,
            () -> ifDefined(
                ((DateTimeCalc) calc).evaluateDateTime(evaluator), evaluator));
    }

    public Member evaluateMember(Evaluator evaluator) {
        return operate(
            evaluator,
            () -> ifDefined(
                ((MemberCalc) calc).evaluateMember(evaluator), evaluator));
    }

    public Level evaluateLevel(Evaluator evaluator) {
        return operate(
            evaluator,
            () -> ifDefined(
                ((LevelCalc) calc).evaluateLevel(evaluator), evaluator));
    }

    public Hierarchy evaluateHierarchy(Evaluator evaluator) {
        return operate(
            evaluator,
            () -> ifDefined(
                ((HierarchyCalc) calc).evaluateHierarchy(evaluator),
                evaluator));
    }

    public Dimension evaluateDimension(Evaluator evaluator) {
        return operate(
            evaluator,
            () -> ifDefined(
                ((DimensionCalc) calc).evaluateDimension(evaluator),
                evaluator));
    }

    private static <T> T ifDefined(T value, Evaluator evaluator) {
        return evaluator.getUndefined() == null ? value : null;
    }

    private static void checkNumber(double d, Evaluator evaluator) {
        if (Double.isNaN(d) || Double.isInfinite(d)) {
            evaluator.setUndefined();
        }
    }

    // The query plan, the dependencies, the type and the kinds of value are
    // those of the function call that this object wraps.

    public Type getType() {
        return calc.getType();
    }

    public ResultStyle getResultStyle() {
        return calc.getResultStyle();
    }

    public Calc[] getCalcs() {
        return getCalcs(calc);
    }

    private static Calc[] getCalcs(Calc calc) {
        return calc instanceof AbstractCalc
            ? ((AbstractCalc) calc).getCalcs()
            : new Calc[] {calc};
    }

    public boolean dependsOn(Hierarchy hierarchy) {
        return calc.dependsOn(hierarchy);
    }

    public void accept(CalcWriter calcWriter) {
        calc.accept(calcWriter);
    }

    public boolean isWrapperFor(Class<?> iface) {
        return calc.isWrapperFor(iface);
    }

    public <T> T unwrap(Class<T> iface) {
        return iface.isInstance(this) ? iface.cast(this) : calc.unwrap(iface);
    }

    /**
     * Evaluates a call to a function that returns a set.
     */
    private static class IterOperationCalc
        extends AbstractCalc
        implements IterCalc
    {
        private final IterCalc calc;
        /** See {@link FunDef#returnsOnlyCertainElements()}. */
        private final boolean certain;

        IterOperationCalc(Exp exp, IterCalc calc, boolean certain) {
            super(exp, new Calc[] {calc});
            this.calc = calc;
            this.certain = certain;
        }

        <T> T operateOnSet(Evaluator evaluator, Supplier<T> operation) {
            return operate(
                evaluator,
                () -> {
                    final T set = operation.get();
                    return evaluator.getUndefined() == null || certain
                        ? set
                        : null;
                });
        }

        public Object evaluate(Evaluator evaluator) {
            return evaluateIterable(evaluator);
        }

        public TupleIterable evaluateIterable(Evaluator evaluator) {
            final TupleIterable iterable =
                operateOnSet(
                    evaluator, () -> calc.evaluateIterable(evaluator));
            if (iterable == null) {
                return TupleCollections.createList(getType().getArity());
            }
            return iterable instanceof TupleList
                ? iterable
                : new OperationIterable(iterable, evaluator);
        }

        public SetType getType() {
            return (SetType) calc.getType();
        }

        public ResultStyle getResultStyle() {
            return calc.getResultStyle();
        }

        public Calc[] getCalcs() {
            return OperationCalc.getCalcs(calc);
        }

        public boolean dependsOn(Hierarchy hierarchy) {
            return calc.dependsOn(hierarchy);
        }

        public void accept(CalcWriter calcWriter) {
            calc.accept(calcWriter);
        }

        public boolean isWrapperFor(Class<?> iface) {
            return calc.isWrapperFor(iface);
        }

        public <T> T unwrap(Class<T> iface) {
            return iface.isInstance(this)
                ? iface.cast(this)
                : calc.unwrap(iface);
        }

        /**
         * Set whose elements are computed one by one. Each step is an
         * operation. If a step is undefined, and the function does not declare
         * that its elements are certain, there are no more elements. Those
         * before are certain, because they do not depend on that step.
         */
        private class OperationIterable extends AbstractTupleIterable {
            private final TupleIterable iterable;
            private final Evaluator evaluator;

            OperationIterable(TupleIterable iterable, Evaluator evaluator) {
                super(iterable.getArity());
                this.iterable = iterable;
                this.evaluator = evaluator;
            }

            public TupleCursor tupleCursor() {
                final TupleCursor cursor = iterable.tupleCursor();
                return new AbstractTupleCursor(arity) {
                    public boolean forward() {
                        final Boolean more =
                            operateOnSet(evaluator, cursor::forward);
                        return more != null && more;
                    }

                    public List<Member> current() {
                        return cursor.current();
                    }

                    public void setContext(Evaluator evaluator) {
                        cursor.setContext(evaluator);
                    }

                    public Member member(int column) {
                        return cursor.member(column);
                    }

                    public void currentToArray(Member[] members, int offset) {
                        cursor.currentToArray(members, offset);
                    }
                };
            }
        }
    }

    /**
     * Evaluates a call to a function that returns a list.
     */
    private static class ListOperationCalc
        extends IterOperationCalc
        implements ListCalc
    {
        private final ListCalc calc;

        ListOperationCalc(Exp exp, ListCalc calc, boolean certain) {
            super(exp, calc, certain);
            this.calc = calc;
        }

        public TupleList evaluateList(Evaluator evaluator) {
            final TupleList list =
                operateOnSet(evaluator, () -> calc.evaluateList(evaluator));
            return list == null
                ? TupleCollections.createList(getType().getArity())
                : list;
        }
    }
}

// End OperationCalc.java
