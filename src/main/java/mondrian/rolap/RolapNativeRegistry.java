/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// Copyright (C) 2004-2005 TONBELLER AG
// Copyright (C) 2006-2009 Pentaho and others
// All Rights Reserved.
*/
package mondrian.rolap;

import mondrian.mdx.*;
import mondrian.olap.*;
import mondrian.olap.type.*;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Composite of {@link RolapNative}s. Uses chain of responsibility
 * to select the appropriate {@link RolapNative} evaluator.
 */
public class RolapNativeRegistry extends RolapNative {

    private Map<String, RolapNative> nativeEvaluatorMap =
        new HashMap<String, RolapNative>();

    public RolapNativeRegistry() {
        super.setEnabled(true);

        /*
         * Mondrian functions which might be evaluated natively.
         */
        register("NonEmptyCrossJoin".toUpperCase(), new RolapNativeCrossJoin());
        register("CrossJoin".toUpperCase(), new RolapNativeCrossJoin());
        register("TopCount".toUpperCase(), new RolapNativeTopCount());
        register("Filter".toUpperCase(), new RolapNativeFilter());
    }

    /**
     * Returns the matching NativeEvaluator or null if <code>fun</code> can not
     * be executed in SQL for the given context and arguments.
     */
    public NativeEvaluator createEvaluator(
        RolapEvaluator evaluator, FunDef fun, Exp[] args)
    {
        if (!isEnabled()) {
            return null;
        }

        RolapNative rn = nativeEvaluatorMap.get(fun.getName().toUpperCase());

        if (rn == null) {
            return null;
        }

        // SQL has no notion of an undefined cell. If the function may encounter
        // one, evaluate it in memory.
        if (evaluator.root.distinguishUndefined
            && rn.dependsOnValues()
            && mightBeUndefinedOperation(args))
        {
            return null;
        }

        NativeEvaluator ne = rn.createEvaluator(evaluator, fun, args);

        if (ne != null
            && evaluator.root.distinguishUndefined
            && mightReadUndefinedCell(
                evaluator, args,
                ((RolapNativeSet.SetEvaluator) ne).getLevels()))
        {
            return null;
        }

        if (ne != null) {
            if (listener != null) {
                NativeEvent e = new NativeEvent(this, ne);
                listener.foundEvaluator(e);
            }
        }
        return ne;
    }

    /**
     * Returns whether evaluating a function might read a stored measure where
     * it is undefined.
     *
     * <p>Errs on the side of caution. Considers all measures used by the query
     * or by the arguments, at the levels of the current context, of the members
     * that the function returns, and at all levels that calculated members use.
     *
     * @param evaluator Evaluation context
     * @param args Arguments of the function
     * @param levels Levels of the members that the function returns
     * @return Whether an undefined cell might be read
     */
    private static boolean mightReadUndefinedCell(
        RolapEvaluator evaluator, Exp[] args, List<RolapCubeLevel> levels)
    {
        if (evaluator.root.slicerUnknown) {
            return true;
        }
        final MeasureAndLevelFinder finder = new MeasureAndLevelFinder();
        finder.levels.addAll(levels);
        finder.add(evaluator.getMembers()[0]);
        for (Member measure : evaluator.getQuery().getMeasuresMembers()) {
            finder.add(measure);
        }
        for (Exp arg : args) {
            finder.add(arg);
        }
        for (RolapMeasureGroup measureGroup : finder.measureGroups) {
            if (!measureGroup.hasUndefinedLevel()) {
                continue;
            }
            for (RolapCubeLevel level : finder.levels) {
                if (!measureGroup.isDefinedAt(level)) {
                    return true;
                }
            }
            for (RolapMember member : evaluator.getNonAllMembers()) {
                if (!measureGroup.isDefinedAt(member)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Returns whether an operation in the arguments of a function might have no
     * mathematical result, or give zero where SQL gives NULL: a division, or an
     * aggregate that needs at least one value. SQL generation supports no other
     * such operation.
     */
    private static boolean mightBeUndefinedOperation(Exp[] args) {
        final MeasureAndLevelFinder finder = new MeasureAndLevelFinder();
        for (Exp arg : args) {
            finder.add(arg);
        }
        return finder.undefinedOperation;
    }

    /**
     * Finds the measure groups and the levels that an expression uses,
     * including through calculated members and named sets.
     */
    private static class MeasureAndLevelFinder extends MdxVisitorImpl {
        final Set<RolapMeasureGroup> measureGroups =
            new LinkedHashSet<RolapMeasureGroup>();
        final Set<RolapCubeLevel> levels = new LinkedHashSet<RolapCubeLevel>();
        boolean undefinedOperation;
        private boolean inFormula;
        private final Set<OlapElement> expanded = new HashSet<OlapElement>();

        void add(Exp exp) {
            exp.accept(this);
        }

        void add(Member member) {
            if (member instanceof RolapStoredMeasure) {
                final RolapStoredMeasure measure = (RolapStoredMeasure) member;
                measureGroups.add(measure.getMeasureGroup());
                undefinedOperation |=
                    measure.getAggregator().isUndefinedIfNoValue();
            } else if (member.isCalculated()) {
                if (expanded.add(member) && member.getExpression() != null) {
                    final boolean outer = inFormula;
                    inFormula = true;
                    add(member.getExpression());
                    inFormula = outer;
                }
            } else {
                add(member.getLevel());
            }
        }

        private void add(Level level) {
            levels.add((RolapCubeLevel) level);
        }

        private void add(Hierarchy hierarchy) {
            for (Level level : hierarchy.getLevelList()) {
                add(level);
            }
        }

        /**
         * Adds the levels of the members that an expression may return: all
         * levels of the hierarchy, because the type of a function call is a
         * guess. For example, "[Month].Children" is said to return months.
         */
        private void addType(Type type) {
            if (type instanceof SetType) {
                addType(((SetType) type).getElementType());
            } else if (type instanceof TupleType) {
                for (Type elementType : ((TupleType) type).elementTypes) {
                    addType(elementType);
                }
            } else if (type instanceof MemberType) {
                if (type.getHierarchy() != null) {
                    add(type.getHierarchy());
                }
            }
        }

        public Object visit(ResolvedFunCall call) {
            if (inFormula) {
                addType(call.getType());
            }
            undefinedOperation |= call.getFunName().equals("/");
            return null;
        }

        public Object visit(MemberExpr memberExpr) {
            add(memberExpr.getMember());
            return null;
        }

        public Object visit(LevelExpr levelExpr) {
            add(levelExpr.getLevel());
            return null;
        }

        public Object visit(NamedSetExpr namedSetExpr) {
            final NamedSet namedSet = namedSetExpr.getNamedSet();
            if (expanded.add(namedSet)) {
                add(namedSet.getExp());
            }
            return null;
        }
    }

    public void register(String funName, RolapNative rn) {
        nativeEvaluatorMap.put(funName, rn);
    }

    /** for testing */
    void setListener(Listener listener) {
        super.setListener(listener);
        for (RolapNative rn : nativeEvaluatorMap.values()) {
            rn.setListener(listener);
        }
    }

    /** for testing */
    void useHardCache(boolean hard) {
        for (RolapNative rn : nativeEvaluatorMap.values()) {
            rn.useHardCache(hard);
        }
    }
}

// End RolapNativeRegistry.java
