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
                if (!value0.isDefined() || !value1.isDefined()) {
                    return Value.UNDEFINED;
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
                final Boolean holds = condition.evaluate(calculator, context);
                return holds == null
                    ? Value.UNDEFINED
                    : (holds ? yes : no).evaluate(calculator, context);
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
                        formula.evaluate(
                            calculator,
                            context.with(Collections.singletonList(member)));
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
                        : Value.UNDEFINED;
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

    /** Condition; its value is null if it is undefined. */
    abstract static class Condition {
        abstract String toMdx();

        abstract Boolean evaluate(Calculator calculator, Context context);

        static Condition compare(
            final String operator, final Formula left, final Formula right)
        {
            return new Condition() {
                String toMdx() {
                    return "(" + left.toMdx() + " " + operator + " "
                        + right.toMdx() + ")";
                }

                Boolean evaluate(Calculator calculator, Context context) {
                    final Value value0 = left.evaluate(calculator, context);
                    final Value value1 = right.evaluate(calculator, context);
                    if (!value0.isDefined() || !value1.isDefined()) {
                        return null;
                    }
                    final int c = Double.compare(
                        value0.number + 0d, value1.number + 0d);
                    return operator.equals("=") ? c == 0
                        : operator.equals("<>") ? c != 0
                        : operator.equals("<") ? c < 0
                        : operator.equals("<=") ? c <= 0
                        : operator.equals(">") ? c > 0
                        : c >= 0;
                }
            };
        }

        static Condition isEmpty(final Measure measure) {
            return new Condition() {
                String toMdx() {
                    return "IsEmpty(" + measure.toMdx() + ")";
                }

                Boolean evaluate(Calculator calculator, Context context) {
                    return calculator.read(measure, context).isEmpty();
                }
            };
        }

        static Condition not(final Condition condition) {
            return new Condition() {
                String toMdx() {
                    return "(NOT " + condition.toMdx() + ")";
                }

                Boolean evaluate(Calculator calculator, Context context) {
                    final Boolean b = condition.evaluate(calculator, context);
                    return b == null ? null : !b;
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

                Boolean evaluate(Calculator calculator, Context context) {
                    final Boolean b0 = left.evaluate(calculator, context);
                    final Boolean b1 = right.evaluate(calculator, context);
                    final Boolean decisive = !and;
                    return decisive.equals(b0) || decisive.equals(b1)
                        ? decisive
                        : b0 == null || b1 == null ? null : (Boolean) and;
                }
            };
        }
    }
}

// End Formula.java
