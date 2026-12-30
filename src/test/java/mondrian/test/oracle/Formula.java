/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// All Rights Reserved.
*/
package mondrian.test.oracle;

import mondrian.test.oracle.Calculator.*;
import mondrian.test.oracle.SmallCube.*;

import java.util.*;

/**
 * Expression that can be written in MDX and computed by {@link Calculator}.
 */
abstract class Formula {
    abstract String toMdx();

    abstract Value evaluate(Calculator calculator, Context context);

    static Formula constant(final int number) {
        return new Formula() {
            String toMdx() {
                return number < 0 ? "(" + number + ")" : "" + number;
            }

            Value evaluate(Calculator calculator, Context context) {
                return Value.of(number);
            }
        };
    }

    static Formula measure(final Measure measure) {
        return new Formula() {
            String toMdx() {
                return measure.toMdx();
            }

            Value evaluate(Calculator calculator, Context context) {
                return calculator.read(measure, context);
            }
        };
    }

    /** Measure of all members of a dimension, whatever the current one is. */
    static Formula total(final Measure measure, final Dimension dimension) {
        return new Formula() {
            String toMdx() {
                return "(" + measure.toMdx() + ", " + dimension.allToMdx()
                    + ")";
            }

            Value evaluate(Calculator calculator, Context context) {
                return calculator.read(measure, context.withAll(dimension));
            }
        };
    }

    /** Arithmetic operation. */
    static Formula operation(
        final char operator, final Formula left, final Formula right)
    {
        return new Formula() {
            String toMdx() {
                // Between two members, "*" is a crossjoin.
                return (operator == '*' ? "(1 * " : "(") + left.toMdx() + " "
                    + operator + " " + right.toMdx() + ")";
            }

            Value evaluate(Calculator calculator, Context context) {
                Value value0 = left.evaluate(calculator, context);
                Value value1 = right.evaluate(calculator, context);
                if (calculator.makes(Mistake.UNDEFINED_IS_ZERO)) {
                    value0 = value0.isDefined() ? value0 : Value.of(0);
                    value1 = value1.isDefined() ? value1 : Value.of(0);
                }
                if (operator == '/' && value1.isDefined() && value1.number == 0)
                {
                    return Value.NO_VALUE;
                }
                final Value undefined = Value.undefinedOf(value0, value1);
                if (undefined != null) {
                    return undefined;
                }
                switch (operator) {
                case '+':
                    return Value.of(value0.number + value1.number);
                case '-':
                    return Value.of(value0.number - value1.number);
                case '*':
                    return Value.of(value0.number * value1.number);
                case '/':
                    return Value.of(value0.number / value1.number);
                default:
                    throw new AssertionError(operator);
                }
            }
        };
    }

    static Formula iif(
        final Condition condition, final Formula yes, final Formula no)
    {
        return new Formula() {
            String toMdx() {
                return "Iif(" + condition.toMdx() + ", " + yes.toMdx() + ", "
                    + no.toMdx() + ")";
            }

            Value evaluate(Calculator calculator, Context context) {
                final Truth truth = condition.evaluate(calculator, context);
                return truth.undefined != null
                    ? truth.undefined
                    : (truth == Truth.TRUE ? yes : no)
                        .evaluate(calculator, context);
            }
        };
    }

    /** Functions of the values of a set. */
    enum SetFunction { SUM, AVG, MIN, MAX }

    static Formula ofSet(
        final SetFunction function, final Level level, final Formula formula)
    {
        return new Formula() {
            String toMdx() {
                return function + "(" + level.toMdx() + ".Members, "
                    + formula.toMdx() + ")";
            }

            Value evaluate(Calculator calculator, Context context) {
                final List<Double> numbers = new ArrayList<Double>();
                for (Member member : calculator.members(level)) {
                    final Value value =
                        formula.evaluate(calculator, context.with(member));
                    if (value == Value.UNKNOWN) {
                        return value;
                    }
                    if (value.isDefined()
                        && !(value.isEmpty()
                             && calculator.makes(Mistake.NO_FACTS_SKIPPED)))
                    {
                        numbers.add(value.number);
                    }
                }
                if (numbers.isEmpty()) {
                    return function == SetFunction.SUM
                        ? Value.NO_FACTS
                        : Value.NO_VALUE;
                }
                switch (function) {
                case SUM:
                    return Value.of(Calculator.sum(numbers));
                case AVG:
                    return Value.of(
                        Calculator.sum(numbers) / numbers.size());
                case MIN:
                    return Value.of(Collections.min(numbers));
                case MAX:
                    return Value.of(Collections.max(numbers));
                default:
                    throw new AssertionError(function);
                }
            }
        };
    }

    /** Value of a condition. */
    enum Truth {
        TRUE(null),
        FALSE(null),
        NO_VALUE(Value.NO_VALUE),
        UNKNOWN(Value.UNKNOWN);

        /** Why the condition is neither true nor false. */
        final Value undefined;

        Truth(Value undefined) {
            this.undefined = undefined;
        }

        static Truth of(boolean b) {
            return b ? TRUE : FALSE;
        }

        static Truth of(Value undefined) {
            return undefined == Value.UNKNOWN ? UNKNOWN : NO_VALUE;
        }
    }

    abstract static class Condition {
        abstract String toMdx();

        abstract Truth evaluate(Calculator calculator, Context context);

        static Condition compare(
            final String operator, final Formula left, final Formula right)
        {
            return new Condition() {
                String toMdx() {
                    return "(" + left.toMdx() + " " + operator + " "
                        + right.toMdx() + ")";
                }

                Truth evaluate(Calculator calculator, Context context) {
                    final Value value0 = left.evaluate(calculator, context);
                    final Value value1 = right.evaluate(calculator, context);
                    final Value undefined = Value.undefinedOf(value0, value1);
                    if (undefined != null) {
                        return Truth.of(undefined);
                    }
                    final int c = Double.compare(
                        value0.number + 0d, value1.number + 0d);
                    return Truth.of(
                        operator.equals("=") ? c == 0
                        : operator.equals("<>") ? c != 0
                        : operator.equals("<") ? c < 0
                        : operator.equals("<=") ? c <= 0
                        : operator.equals(">") ? c > 0
                        : c >= 0);
                }
            };
        }

        static Condition isEmpty(final Measure measure) {
            return new Condition() {
                String toMdx() {
                    return "IsEmpty(" + measure.toMdx() + ")";
                }

                Truth evaluate(Calculator calculator, Context context) {
                    final Value value = calculator.read(measure, context);
                    return value == Value.UNKNOWN
                        ? Truth.UNKNOWN
                        : Truth.of(value.isEmpty());
                }
            };
        }

        static Condition not(final Condition condition) {
            return new Condition() {
                String toMdx() {
                    return "(NOT " + condition.toMdx() + ")";
                }

                Truth evaluate(Calculator calculator, Context context) {
                    final Truth truth = condition.evaluate(calculator, context);
                    return truth.undefined != null
                        ? truth
                        : Truth.of(truth == Truth.FALSE);
                }
            };
        }

        /**
         * Conjunction or disjunction. One operand is enough if it decides the
         * result, even if the other is undefined.
         */
        static Condition junction(
            final boolean and, final Condition left, final Condition right)
        {
            return new Condition() {
                String toMdx() {
                    return "(" + left.toMdx() + (and ? " AND " : " OR ")
                        + right.toMdx() + ")";
                }

                Truth evaluate(Calculator calculator, Context context) {
                    final Truth truth0 = left.evaluate(calculator, context);
                    final Truth truth1 = right.evaluate(calculator, context);
                    final Truth decisive = Truth.of(!and);
                    return truth0 == decisive || truth1 == decisive
                        ? decisive
                        : truth0 == Truth.UNKNOWN || truth1 == Truth.UNKNOWN
                        ? Truth.UNKNOWN
                        : truth0 == Truth.NO_VALUE || truth1 == Truth.NO_VALUE
                        ? Truth.NO_VALUE
                        : Truth.of(and);
                }
            };
        }
    }
}

// End Formula.java
