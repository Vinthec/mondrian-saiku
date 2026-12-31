/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// Copyright (C) 2005-2014 Pentaho
// All Rights Reserved.
*/
package mondrian.olap.fun;

import mondrian.calc.*;
import mondrian.calc.impl.*;
import mondrian.mdx.ResolvedFunCall;
import mondrian.olap.*;
import mondrian.olap.type.TypeUtil;
import mondrian.rolap.AggregatedSet;
import mondrian.rolap.RolapEvaluator;

/**
 * Definition of the <code>AGGREGATE</code> MDX function.
 *
 * @author jhyde
 * @since 2005/8/14
 */
public class AggregateFunDef extends AbstractAggregateFunDef {

    private static final String TIMING_NAME =
        AggregateFunDef.class.getSimpleName();
    static final ReflectiveMultiResolver resolver =
        new ReflectiveMultiResolver(
            "Aggregate", "Aggregate(<Set>[, <Numeric Expression>])",
            "Returns a calculated value using the appropriate aggregate function, based on the context of the query.",
            new String[]{"fnx", "fnxn"},
            AggregateFunDef.class);

    /**
     * Creates an AggregateFunDef.
     *
     * @param dummyFunDef Dummy function
     */
    public AggregateFunDef(FunDef dummyFunDef) {
        super(dummyFunDef);
    }

    public Calc compileCall(ResolvedFunCall call, ExpCompiler compiler) {
        final ListCalc listCalc = compiler.compileList(call.getArg(0));
        return call.getArgCount() > 1
            ? new AggregateCalc(
                call, listCalc, compiler.compileScalar(call.getArg(1), true))
            : new AggregateCalc(call, listCalc);
    }

    public static class AggregateCalc extends GenericCalc {
        private final ListCalc listCalc;
        private final Calc calc;

        /** Creates an AggregateCalc for the current measure. */
        public AggregateCalc(Exp exp, ListCalc listCalc) {
            this(exp, listCalc, new ValueCalc(new DummyExp(exp.getType())));
        }

        private AggregateCalc(Exp exp, ListCalc listCalc, Calc calc) {
            super(exp, new Calc[]{listCalc, calc});
            this.listCalc = listCalc;
            this.calc = calc;
        }

        public Object evaluate(Evaluator evaluator) {
            evaluator.getTiming().markStart(TIMING_NAME);
            final int savepoint = evaluator.savepoint();
            try {
                evaluator.setNonEmpty(false);
                final RolapEvaluator rolapEvaluator =
                    (RolapEvaluator) evaluator;
                if (calc instanceof ValueCalc && !rolapEvaluator.hasFormula()) {
                    return AggregatedSet.aggregate(
                        rolapEvaluator,
                        evaluateCurrentList(listCalc, evaluator),
                        false);
                }
                AggregatedSet.setContext(
                    rolapEvaluator,
                    listCalc,
                    calc instanceof ValueCalc
                        ? this
                        : new AggregateCalc(exp, listCalc),
                    TypeUtil.getHierarchies(listCalc.getType()));
                return calc.evaluate(evaluator);
            } finally {
                evaluator.restore(savepoint);
                evaluator.getTiming().markEnd(TIMING_NAME);
            }
        }

        public boolean dependsOn(Hierarchy hierarchy) {
            if (hierarchy.getDimension().isMeasures()) {
                return true;
            }
            return anyDependsButFirst(getCalcs(), hierarchy);
        }
    }
}

// End AggregateFunDef.java
