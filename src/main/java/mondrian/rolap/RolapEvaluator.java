/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// Copyright (C) 2001-2005 Julian Hyde
// Copyright (C) 2005-2013 Pentaho and others
// All Rights Reserved.
//
// jhyde, 10 August, 2001
*/
package mondrian.rolap;

import mondrian.calc.Calc;
import mondrian.calc.ParameterSlot;
import mondrian.olap.*;
import mondrian.olap.fun.FunUtil;
import mondrian.rolap.agg.CellRequestQuantumExceededException;
import mondrian.server.Statement;
import mondrian.spi.Dialect;
import mondrian.util.Format;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.SQLException;
import java.util.*;
import java.util.function.Supplier;

/**
 * <code>RolapEvaluator</code> evaluates expressions in a dimensional
 * environment.
 *
 * <p>The context contains a member (which may be the default member)
 * for every dimension in the current cube. Certain operations, such as
 * evaluating a calculated member or a tuple, change the current context.
 *
 * <p>There are two ways of preserving context.
 *
 * <p>First, the {@link #push}
 * method creates a verbatim copy of the evaluator. Use that copy for
 * computations, and any changes of state will be made only to the copy.
 *
 * <p>Second, the {@link #savepoint()} method tells the evaluator to create a
 * checkpoint of its state, and returns an {@code int} value that can later be
 * passed to {@link #restore(int)}.
 *
 * <p>The {@code savepoint} method is recommended for most purposes, because the
 * initial checkpoint is extremely cheap. Each call that modifies state (such as
 * {@link mondrian.olap.Evaluator#setContext(mondrian.olap.Member)}) creates, at
 * a modest cost, an entry on an internal command stack.
 *
 * <p>One occasion that you would use {@code push} is when creating an
 * iterator, and the iterator needs its own evaluator context, even if the
 * code that created the iterator later reverts the context. In this case,
 * the iterator's constructor should call {@code push}.
 *
 * <h3>Developers note</h3>
 *
 * <p>Many of the methods in this class are performance-critical. Where
 * possible they are declared 'final' so that the JVM can optimize calls to
 * these methods. If future functionality requires it, the 'final' modifier
 * can be removed and these methods can be overridden.
 *
 * @author jhyde
 * @since 10 August, 2001
 */
public class RolapEvaluator implements Evaluator {
    private static final Logger LOGGER = LoggerFactory.getLogger(RolapEvaluator.class);

    /**
     * Dummy value to represent null results in the expression cache.
     */
    private static final Object nullResult = new Object();

    /**
     * Result of evaluating an expression apart from the current one, including
     * the side effects of the evaluation.
     */
    static class Evaluation {
        final Object value;
        /** Why the expression is undefined, or null. */
        final Undefined undefined;
        /** See {@link mondrian.olap.Evaluator#setEmptyCounted()}. */
        final boolean emptyCounted;

        Evaluation(Object value, Undefined undefined, boolean emptyCounted) {
            this.value = value;
            // An error that counts matters more than an undefined operand.
            this.undefined = value instanceof Throwable ? null : undefined;
            this.emptyCounted = emptyCounted;
        }

        boolean hasSideEffect() {
            return undefined != null || emptyCounted;
        }
    }

    /**
     * Search for the rows that have a fact among those that an evaluation
     * reads.
     */
    static class FactSearch {
        private final List<List<Member>> rows;
        private final boolean[] found;
        /**
         * Whether the evaluation might have read other facts if it had not met
         * an unknown value, for example the condition of <code>Iif</code>.
         */
        private boolean partial;

        FactSearch(List<List<Member>> rows) {
            this.rows = rows;
            this.found = new boolean[rows.size()];
        }

        /** Called when a stored measure is not empty. */
        void onFact(RolapEvaluator evaluator) {
            for (int i = 0; i < found.length; i++) {
                found[i] = found[i] || evaluator.isWithin(rows.get(i));
            }
        }

        private boolean isAllFound() {
            for (boolean b : found) {
                if (!b) {
                    return false;
                }
            }
            return true;
        }
    }

    private final RolapMember[] currentMembers;
    private final RolapEvaluator parent;
    protected CellReader cellReader;
    private final int ancestorCommandCount;

    private Member expandingMember;
    private boolean firstExpanding;
    private boolean nonEmpty;
    protected final RolapEvaluatorRoot root;
    private int iterationLength;
    private boolean evalAxes;

    private final RolapCalculation[] calculations;
    private int calculationCount;

    /**
     * Groups of members or tuples. The value of a cell is that of the facts
     * that all of them and the current members have.
     */
    private final List<FactGroup> factGroups;

    private final List<RolapMember> slicerMembers;
    private boolean nativeEnabled;
    private RolapMember[] nonAllMembers;
    private int commandCount;
    private Object[] commands;

    /**
     * Set of expressions actively being expanded. Prevents infinite cycle of
     * expansions.
     *
     * @return Mutable set of expressions being expanded
     */
    public Set<Exp> getActiveNativeExpansions() {
        return root.activeNativeExpansions;
    }

    /**
     * States of the finite state machine for determining the max solve order
     * for the "scoped" behavior.
     */
    private enum ScopedMaxSolveOrderFinderState {
        START,
        AGG_SCOPE,
        CUBE_SCOPE,
        QUERY_SCOPE
    }

    /**
     * Creates a non-root evaluator.
     *
     * @param root Root context for stack of evaluators (contains information
     *   which does not change during the evaluation)
     * @param parent Parent evaluator, not null
     * @param factGroup Group that restricts the facts too, or null
     */
    protected RolapEvaluator(
        RolapEvaluatorRoot root,
        RolapEvaluator parent,
        FactGroup factGroup)
    {
        this.iterationLength = 1;
        this.root = root;
        assert parent != null;
        this.parent = parent;

        ancestorCommandCount =
            parent.ancestorCommandCount + parent.commandCount;
        nonEmpty = parent.nonEmpty;
        nativeEnabled = parent.nativeEnabled;
        evalAxes = parent.evalAxes;
        cellReader = parent.cellReader;
        currentMembers = parent.currentMembers.clone();
        calculations = parent.calculations.clone();
        calculationCount = parent.calculationCount;
        slicerMembers = new ArrayList<RolapMember>(parent.slicerMembers);

        commands = new Object[10];
        commands[0] = Command.SAVEPOINT; // sentinel
        commandCount = 1;

        if (factGroup == null) {
            factGroups = parent.factGroups;
        } else {
            factGroups = new ArrayList<FactGroup>(parent.factGroups);
            factGroups.add(factGroup);
            for (Member member : factGroup.getElements().get(0)) {
                setContext(member.getHierarchy().getAllMember());
            }
        }

        expandingMember = parent.expandingMember;
    }

    /**
     * Creates a root evaluator.
     *
     * @param root Shared context between this evaluator and its children
     */
    public RolapEvaluator(RolapEvaluatorRoot root) {
        this.iterationLength = 1;
        this.root = root;
        this.parent = null;
        ancestorCommandCount = 0;
        nonEmpty = false;
        nativeEnabled =
            MondrianProperties.instance().EnableNativeNonEmpty.get()
            || MondrianProperties.instance().EnableNativeCrossJoin.get();
        evalAxes = false;
        cellReader = null;
        currentMembers = root.defaultMembers.clone();
        calculations = new RolapCalculation[currentMembers.length];
        calculationCount = 0;
        slicerMembers = new ArrayList<RolapMember>();
        factGroups = Collections.emptyList();

        commands = new Object[10];
        commands[0] = Command.SAVEPOINT; // sentinel
        commandCount = 1;

        for (RolapMember member : currentMembers) {
            if (member.isEvaluated()) {
                addCalculation(member, true);
            }
        }

        // we expect client to set CellReader
    }

    /**
     * Creates an evaluator.
     */
    public static Evaluator create(Statement statement) {
        final RolapEvaluatorRoot root = new RolapEvaluatorRoot(statement);
        return new RolapEvaluator(root);
    }

    public RolapMeasureGroup getMeasureGroup() {
        final RolapMember measure = currentMembers[0];
        if (measure instanceof RolapStoredMeasure) {
            return ((RolapStoredMeasure) measure).getMeasureGroup();
        }
        return null;
    }

    public boolean mightReturnNullForUnrelatedDimension() {
        if (!MondrianProperties.instance()
            .IgnoreMeasureForNonJoiningDimension.get())
        {
            return false;
        }

        final List<RolapMeasureGroup> measureGroups =
            getCube().getMeasureGroups();
        return  measureGroups != null && measureGroups.size() > 1;
    }

    public boolean needToReturnNullForUnrelatedDimension(Member[] members) {
        assert mightReturnNullForUnrelatedDimension()
            : "Should not even call this method if nulls are impossible";
        RolapMeasureGroup measureGroup = getMeasureGroup();
        if (measureGroup == null) {
            return false;
        }
        if (measureGroup.ignoreUnrelatedDimensions) {
            return false;
        }
        if (root.distinguishUndefined) {
            for (Member member : members) {
                if (!measureGroup.isDefinedAt((RolapMember) member)) {
                    setUndefined(Undefined.UNKNOWN);
                    return true;
                }
            }
        }
        return measureGroup
            .nonJoiningDimensions(Arrays.asList(members))
            .iterator()
            .hasNext();
    }

    public boolean nativeEnabled() {
        return nativeEnabled;
    }

    public final void setUndefined(Undefined reason) {
        if (root.distinguishUndefined) {
            root.undefined = Undefined.combine(root.undefined, reason);
        }
    }

    public final void setUndefined() {
        if (undefinedSoFar() == null) {
            setUndefined(Undefined.NO_VALUE);
        }
    }

    public final Undefined getUndefined() {
        final Undefined undefined = undefinedSoFar();
        noteUnread(undefined);
        return undefined;
    }

    /**
     * As {@link #getUndefined()}, for a caller that evaluates the whole
     * expression in any case.
     */
    private Undefined undefinedSoFar() {
        // If there are cells to load, the values are not the actual ones.
        return root.undefined != null && !cellReader.isDirty()
            ? root.undefined
            : null;
    }

    /**
     * Notes that a function gets to know that a value is unknown. It might not
     * evaluate the rest of the expression.
     */
    private void noteUnread(Object value) {
        if (value == Undefined.UNKNOWN && root.factSearch != null) {
            root.factSearch.partial = true;
        }
    }

    public final boolean isDueToUndefined(Throwable e) {
        if (undefinedSoFar() == null) {
            root.error = e;
            return false;
        }
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t == root.error || isStop(t)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Returns whether an exception tells that the query has to stop, or to load
     * cells, or that the database has a problem. No value explains that.
     */
    private static boolean isStop(Throwable e) {
        // The first one is the base class of cancellation, timeout and all
        // limits.
        return e instanceof ResultLimitExceededException
            || e instanceof CellRequestQuantumExceededException
            || e instanceof SQLException;
    }

    public final Undefined beginOperation() {
        final Undefined outer = root.undefined;
        root.undefined = null;
        return outer;
    }

    public final void endOperation(Undefined outer) {
        root.undefined = Undefined.combine(outer, root.undefined);
    }

    public final void setEmptyCounted() {
        root.emptyCounted = true;
    }

    /**
     * Evaluates an expression without any effect on the current one.
     *
     * <p>If the expression has all its cells, it may be undefined even though
     * others have cells to load. A function that then reads more, such as the
     * second operand of AND, does so at once for every element of a set.
     * Otherwise it would take one more pass over the query for each of them.
     *
     * @param expression Expression
     * @return Value and side effects
     */
    final Evaluation evaluate(Supplier<Object> expression) {
        final Undefined undefined = root.undefined;
        final boolean emptyCounted = root.emptyCounted;
        root.undefined = null;
        root.emptyCounted = false;
        final int missCount = cellReader.getMissCount();
        final int savepoint = savepoint();
        try {
            Object value = expression.get();
            if (value instanceof Throwable
                && isDueToUndefined((Throwable) value))
            {
                value = null;
            }
            return new Evaluation(
                value,
                cellReader.getMissCount() == missCount ? root.undefined : null,
                root.emptyCounted);
        } catch (RuntimeException | AssertionError e) {
            if (!isDueToUndefined(e)) {
                throw e;
            }
            restore(savepoint);
            return new Evaluation(null, undefinedSoFar(), root.emptyCounted);
        } finally {
            root.undefined = undefined;
            root.emptyCounted = emptyCounted;
        }
    }

    /**
     * Applies the side effects of an evaluation to the current expression.
     *
     * @param evaluation Evaluation of a part of the current expression
     * @return Value of that part
     */
    final Object include(Evaluation evaluation) {
        setUndefined(evaluation.undefined);
        root.emptyCounted |= evaluation.emptyCounted;
        return evaluation.value;
    }

    public final Object evaluateApart(Supplier<Object> expression) {
        final Object o = evaluateValue(expression);
        noteUnread(o);
        return o;
    }

    public final Object evaluateElement(Supplier<Object> expression) {
        final Object o = evaluateValue(expression);
        if (o == Undefined.UNKNOWN) {
            setUndefined(Undefined.UNKNOWN);
        }
        return o;
    }

    private Object evaluateValue(Supplier<Object> expression) {
        if (!root.distinguishUndefined) {
            return expression.get();
        }
        final Evaluation evaluation = evaluate(expression);
        root.emptyCounted |= evaluation.emptyCounted;
        return evaluation.undefined != null
            ? evaluation.undefined
            : evaluation.value;
    }

    public final boolean[] haveData(
        Supplier<Object> expression, List<List<Member>> rows)
    {
        return haveData(evaluate(expression), expression, rows);
    }

    /**
     * As {@link #haveData(Supplier, List)}, if the expression has been
     * evaluated already.
     */
    final boolean[] haveData(
        Evaluation evaluation,
        Supplier<Object> expression,
        List<List<Member>> rows)
    {
        final FactSearch search = new FactSearch(rows);
        if (evaluation.undefined == null) {
            if (Util.isNull(evaluation.value)) {
                return search.found;
            }
            if (!evaluation.emptyCounted) {
                Arrays.fill(search.found, true);
                return search.found;
            }
        }
        final FactSearch outer = root.factSearch;
        root.factSearch = search;
        try {
            evaluate(expression);
        } finally {
            root.factSearch = outer;
        }
        if (search.partial && !search.isAllFound()) {
            setUndefined(Undefined.UNKNOWN);
        }
        return search.found;
    }

    /**
     * Returns whether the current cell belongs to a row, that is, whether it is
     * at each member of the row or below, be it because the row's member, or an
     * aggregated one, is in the context, or because it is computed for a
     * calculated member of the row.
     */
    private boolean isWithin(List<Member> row) {
        for (Member member : row) {
            if (!member.isMeasure()
                && !member.isAll()
                && !getContext(member.getHierarchy()).isChildOrEqualTo(member)
                && !isAggregatedWithin(member)
                && !isExpanding(member))
            {
                return false;
            }
        }
        return true;
    }

    private boolean isAggregatedWithin(Member ancestor) {
        for (FactGroup factGroup : factGroups) {
            for (List<Member> tuple : factGroup.getElements()) {
                for (Member member : tuple) {
                    if (member.getHierarchy().equals(ancestor.getHierarchy())
                        && member.isChildOrEqualTo(ancestor))
                    {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** Returns whether a calculated member is being computed. */
    private boolean isExpanding(Member member) {
        if (!member.isCalculated()) {
            return false;
        }
        for (RolapEvaluator e = this; e != null; e = e.parent) {
            if (member.equals(e.expandingMember)) {
                return true;
            }
            for (int i = e.commandCount - 1; i > 0;) {
                final Command command = (Command) e.commands[i];
                if (command == Command.SET_EXPANDING
                    && member.equals(e.commands[i - 2]))
                {
                    return true;
                }
                i -= command.width;
            }
        }
        return false;
    }

    /**
     * Returns whether the current measure, which is stored, is not known in the
     * current context.
     */
    private boolean isStoredMeasureUnknown() {
        final RolapMeasureGroup measureGroup = getMeasureGroup();
        if (measureGroup == null || !measureGroup.hasUndefinedLevel()) {
            return false;
        }
        final RolapMember[] members = getNonAllMembers();
        for (int i = 1; i < members.length; i++) {
            if (!measureGroup.isDefinedAt(members[i])) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns whether the value of the current measure is not known because the
     * facts do not have the level of an element of a group. Other elements may
     * have facts nevertheless.
     */
    private boolean isGroupUnknown() {
        final RolapMeasureGroup measureGroup = getMeasureGroup();
        if (measureGroup == null || !measureGroup.hasUndefinedLevel()) {
            return false;
        }
        for (FactGroup factGroup : factGroups) {
            for (List<Member> tuple : factGroup.getElements()) {
                for (Member member : tuple) {
                    if (!measureGroup.isDefinedAt((RolapMember) member)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    public boolean currentIsEmpty() {
        final Object empty = evaluateApart(this::currentIsEmptyInternal);
        if (empty == Undefined.UNKNOWN) {
            setUndefined(Undefined.UNKNOWN);
        }
        return empty instanceof Undefined || (Boolean) empty;
    }

    private boolean currentIsEmptyInternal() {
        // If a cell evaluates to null, it is always deemed empty.
        Object o = evaluateCurrent();
        if (o == Util.nullValue || o == null) {
            return true;
        }
        final RolapMeasureGroup measureCube = getMeasureGroup();
        if (measureCube == null) {
            return false;
        }
        // For other cell values (e.g. zero), the cell is deemed empty if the
        // number of fact table rows is zero.
        final int savepoint = savepoint();
        try {
            setContext(measureCube.getFactCountMeasure());
            o = evaluateCurrent();
        } finally {
            restore(savepoint);
        }
        return o == null
           || (o instanceof Number && ((Number) o).intValue() == 0);
    }

    public Member getPreviousContext(Hierarchy hierarchy) {
        for (RolapEvaluator e = this; e != null; e = e.parent) {
            for (int i = commandCount - 1; i > 0;) {
                Command command = (Command) commands[i];
                if (command == Command.SET_CONTEXT) {
                    return (Member) commands[i - 2];
                }
                i -= command.width;
            }
        }
        return null;
    }

    public final QueryTiming getTiming() {
        return root.execution.getQueryTiming();
    }

    public final int savepoint() {
        final int commandCount1 = commandCount;
        if (commands[commandCount - 1] == Command.SAVEPOINT) {
            // Already at a save point; no need to create another.
            return commandCount1;
        }

        // enough room for CHECKSUM command, if asserts happen to be enabled
        ensureCommandCapacity(commandCount + 3);
        commands[commandCount++] = Command.SAVEPOINT;
        //noinspection AssertWithSideEffects
        assert !Util.DEBUG || addChecksumStateCommand();
        return commandCount1;
    }

    public final void setNativeEnabled(boolean nativeEnabled) {
        if (nativeEnabled != this.nativeEnabled) {
            ensureCommandCapacity(commandCount + 2);
            commands[commandCount++] = this.nativeEnabled;
            commands[commandCount++] = Command.SET_NATIVE_ENABLED;
            this.nativeEnabled = nativeEnabled;
        }
    }

    protected final Logger getLogger() {
        return LOGGER;
    }

    public final RolapMember[] getMembers() {
        return currentMembers;
    }

    public final RolapMember[] getNonAllMembers() {
        if (nonAllMembers == null) {
            nonAllMembers = new RolapMember[root.nonAllPositionCount];
            for (int i = 0; i < root.nonAllPositionCount; i++) {
                int nonAllPosition = root.nonAllPositions[i];
                nonAllMembers[i] = currentMembers[nonAllPosition];
            }
        }
        return nonAllMembers;
    }

    final List<FactGroup> getFactGroups() {
        return factGroups;
    }

    final void setCellReader(CellReader cellReader) {
        if (cellReader != this.cellReader) {
            ensureCommandCapacity(commandCount + 2);
            commands[commandCount++] = this.cellReader;
            commands[commandCount++] = Command.SET_CELL_READER;
            this.cellReader = cellReader;
        }
    }

    public final RolapCube getCube() {
        return root.cube;
    }

    public final Query getQuery() {
        return root.query;
    }

    public final int getDepth() {
        return 0;
    }

    public final RolapEvaluator getParent() {
        return parent;
    }

    public final SchemaReader getSchemaReader() {
        return root.schemaReader;
    }

    public Date getQueryStartTime() {
        return root.getQueryStartTime();
    }

    public Dialect getDialect() {
        return root.dialect;
    }

    public final RolapEvaluator push(Member[] members) {
        final RolapEvaluator evaluator = _push(null);
        evaluator.setContext(members);
        return evaluator;
    }

    public final RolapEvaluator push(Member member) {
        final RolapEvaluator evaluator = _push(null);
        evaluator.setContext(member);
        return evaluator;
    }

    public final Evaluator push(boolean nonEmpty) {
        final RolapEvaluator evaluator = _push(null);
        evaluator.setNonEmpty(nonEmpty);
        return evaluator;
    }

    public final Evaluator push(boolean nonEmpty, boolean nativeEnabled) {
        final RolapEvaluator evaluator = _push(null);
        evaluator.setNonEmpty(nonEmpty);
        evaluator.setNativeEnabled(nativeEnabled);
        return evaluator;
    }

    public final RolapEvaluator push() {
        return _push(null);
    }

    private void ensureCommandCapacity(int minCapacity) {
        if (minCapacity > commands.length) {
            int newCapacity = commands.length * 2;
            if (newCapacity < minCapacity) {
                newCapacity = minCapacity;
            }
            commands = Util.copyOf(commands, newCapacity);
        }
    }

    /**
     * Adds a command to the stack that ensures that the state after restoring
     * is the same as the current state.
     *
     * <p>Returns true so that can conveniently be called from 'assert'.
     *
     * @return true
     */
    private boolean addChecksumStateCommand() {
        // assume that caller has checked that command array is large enough
        commands[commandCount++] = checksumState();
        commands[commandCount++] = Command.CHECKSUM;
        return true;
    }

    /**
     * Creates a clone of the current validator.
     *
     * @param factGroup Group that restricts the facts too, or null
     */
    protected RolapEvaluator _push(FactGroup factGroup) {
        root.execution.checkCancelOrTimeout();
        return new RolapEvaluator(root, this, factGroup);
    }

    public final void restore(int savepoint) {
        while (commandCount > savepoint) {
            ((Command) commands[--commandCount]).execute(this);
        }
    }

    /**
     * Creates an evaluator with the same context, whose values are of the facts
     * that a group has too.
     *
     * @param factGroup Group
     */
    final RolapEvaluator pushAggregation(FactGroup factGroup) {
        return _push(factGroup);
    }

    /**
     * Returns true if the other object is a {@link RolapEvaluator} with
     * identical context.
     */
    public final boolean equals(Object obj) {
        if (!(obj instanceof RolapEvaluator)) {
            return false;
        }
        RolapEvaluator that = (RolapEvaluator) obj;
        return Arrays.equals(this.currentMembers, that.currentMembers);
    }

    public final int hashCode() {
        return Arrays.hashCode(this.currentMembers);
    }

    /**
     * Adds a slicer member to the evaluator context, and remember it as part
     * of the slicer. The slicer members are passed onto derived evaluators
     * so that functions using those evaluators can choose to ignore the
     * slicer members. One such function is CrossJoin emptiness check.
     *
     * @param member a member in the slicer
     */
    public final void setSlicerContext(Member member) {
        setContext(member);
        slicerMembers.add((RolapMember) member);
    }

    /**
     * Return the list of slicer members in the current evaluator context.
     * @return slicerMembers
     */
    public final List<RolapMember> getSlicerMembers() {
        return slicerMembers;
    }

    public final Member setContext(Member member) {
        // Note: the body of this function is identical to calling
        // 'setContext(member, true)'. We inline the logic for performance.

        final RolapMember m = (RolapMember) member;
        final int ordinal = m.getHierarchy().getOrdinalInCube();
        final RolapMember previous = currentMembers[ordinal];

        // If the context is unchanged, save ourselves some effort. It would be
        // a mistake to use equals here; we might treat the visual total member
        // 'Gender.All' the same as the true 'Gender.All' because they have the
        // same unique name, and that would be wrong.
        if (same(m, previous)) {
            return previous;
        }
        // We call 'exists' before 'removeCalcMember' for efficiency.
        // 'exists' has a smaller stack to search before 'removeCalcMember'
        // adds an 'ADD_CALCULATION' command.
        if (!exists(ordinal)) {
            ensureCommandCapacity(commandCount + 3);
            commands[commandCount++] = previous;
            commands[commandCount++] = ordinal;
            commands[commandCount++] = Command.SET_CONTEXT;
        }
        if (previous.isEvaluated()) {
            removeCalculation(previous, false);
        }
        currentMembers[ordinal] = m;
        if (previous.isAll() && !m.isAll() && isNewPosition(ordinal)) {
            root.nonAllPositions[root.nonAllPositionCount] = ordinal;
            root.nonAllPositionCount++;
        }
        if (m.isEvaluated()) {
            addCalculation(m, false);
        }
        nonAllMembers = null;
        return previous;
    }

    public final void setContext(Member member, boolean safe) {
        final RolapMember m = (RolapMember) member;
        final int ordinal = m.getHierarchy().getOrdinalInCube();
        final RolapMember previous = currentMembers[ordinal];

        // If the context is unchanged, save ourselves some effort. It would be
        // a mistake to use equals here; we might treat the visual total member
        // 'Gender.All' the same as the true 'Gender.All' because they have the
        // same unique name, and that would be wrong.
        if (m == previous) {
            return;
        }
        if (safe) {
            // We call 'exists' before 'removeCalcMember' for efficiency.
            // 'exists' has a smaller stack to search before 'removeCalcMember'
            // adds an 'ADD_CALCULATION' command.
            if (!exists(ordinal)) {
                ensureCommandCapacity(commandCount + 3);
                commands[commandCount++] = previous;
                commands[commandCount++] = ordinal;
                commands[commandCount++] = Command.SET_CONTEXT;
            }
        }
        if (previous.isEvaluated()) {
            removeCalculation(previous, false);
        }
        currentMembers[ordinal] = m;
        if (previous.isAll() && !m.isAll() && isNewPosition(ordinal)) {
            root.nonAllPositions[root.nonAllPositionCount] = ordinal;
            root.nonAllPositionCount++;
        }
        if (m.isEvaluated()) {
            addCalculation(m, false);
        }
        nonAllMembers = null;
    }

    /**
     * Whether this member is the same as another member.
     *
     * <p>Weaker than == but stronger than {@link #equals(Object)}. For
     * example:</p>
     *
     * <ul>
     *
     * <li>Returns false when comparing the member [Gender].[F] to the visual
     * total member [Gender].[F].</li>
     *
     * <li>Returns true when applied to the same object.</li>
     *
     * </ul>
     *
     * @param m0 First member
     * @param m1 Second member
     * @return Whether m0 and m1 represent the same MDX object
     */
    private static boolean same(RolapMember m0, RolapMember m1) {
        if (m0 == m1) {
            return true;
        }
        if (m0.getClass() != m1.getClass()) {
            return false;
        }
        return m0.equals(m1);
    }

    /**
     * Returns whether a member of the hierarchy with a given ordinal has been
     * preserved on the stack since the last savepoint.
     *
     * @param ordinal Hierarchy ordinal
     * @return Whether there is a member with the given hierarchy ordinal on
     *   the stack
     */
    private boolean exists(int ordinal) {
        for (int i = commandCount - 1;;) {
            final Command command = (Command) commands[i];
            switch (command) {
            case SAVEPOINT:
                return false;
            case SET_CONTEXT:
                final Integer memberOrdinal = (Integer) commands[i - 1];
                if (ordinal == memberOrdinal) {
                    return true;
                }
                break;
            }
            i -= command.width;
        }
    }

    private boolean isNewPosition(int ordinal) {
        for (int nonAllPosition : root.nonAllPositions) {
            if (ordinal == nonAllPosition) {
                return false;
            }
        }
        return true;
    }

    public final void setContext(List<Member> memberList) {
        for (int i = 0, n = memberList.size(); i < n; i++) {
            Member member = memberList.get(i);
            assert member != null : "null member in " + memberList;
            setContext(member);
        }
    }

    public final void setContext(List<Member> memberList, boolean safe) {
        for (int i = 0, n = memberList.size(); i < n; i++) {
            Member member = memberList.get(i);
            assert member != null : "null member in " + memberList;
            setContext(member, safe);
        }
    }

    public final void setContext(Member[] members) {
        for (int i = 0, length = members.length; i < length; i++) {
            Member member = members[i];
            assert member != null
                : "null member in " + Arrays.toString(members);
            setContext(member);
        }
    }

    public final void setContext(Member[] members, boolean safe) {
        for (int i = 0, length = members.length; i < length; i++) {
            Member member = members[i];
            assert member != null : Arrays.asList(members);
            setContext(member, safe);
        }
    }

    public final RolapMember getContext(Hierarchy _hierarchy) {
        final RolapCubeHierarchy hierarchy = (RolapCubeHierarchy) _hierarchy;
        return currentMembers[hierarchy.getOrdinalInCube()];
    }

    /**
     * More specific version of {@link #getContext(mondrian.olap.Hierarchy)},
     * for internal code.
     *
     * @param hierarchy Hierarchy
     * @return current member
     */
    public final RolapMember getContext(RolapCubeHierarchy hierarchy) {
        return currentMembers[hierarchy.getOrdinalInCube()];
    }

    public final Object evaluateCurrent() {
        // Get the member in the current context which is (a) calculated, and
        // (b) has the highest solve order. If there are no calculated members,
        // go ahead and compute the cell.
        RolapCalculation maxSolveMember;
        switch (calculationCount) {
        case 0:
            if (root.distinguishUndefined && isStoredMeasureUnknown()) {
                setUndefined(Undefined.UNKNOWN);
                return null;
            }
            final boolean groupUnknown =
                root.distinguishUndefined && isGroupUnknown();
            if (groupUnknown) {
                setUndefined(Undefined.UNKNOWN);
                if (root.factSearch == null) {
                    return null;
                }
            }
            final Object o = cellReader.get(this);
            if (o == null || o == Util.nullValue) {
                final RolapMember measure = currentMembers[0];
                if (measure instanceof RolapStoredMeasure
                    && ((RolapStoredMeasure) measure).getAggregator()
                    .isUndefinedIfNoValue())
                {
                    setUndefined(Undefined.NO_VALUE);
                }
                return null;
            }
            if (root.factSearch != null && !(o instanceof Throwable)) {
                root.factSearch.onFact(this);
            }
            return groupUnknown ? null : o;

        case 1:
            maxSolveMember = calculations[0];
            break;

        default:
            switch (root.solveOrderMode) {
            case ABSOLUTE:
                maxSolveMember = getAbsoluteMaxSolveOrder();
                break;
            case SCOPED:
                maxSolveMember = getScopedMaxSolveOrder();
                break;
            default:
                throw Util.unexpected(root.solveOrderMode);
            }
        }
        final int savepoint = savepoint();
        maxSolveMember.setContextIn(this);
        final Calc calc = maxSolveMember.getCompiledExpression(root);
        // What the enclosing expression has read so far does not matter to the
        // expression of the member.
        final Undefined outer = beginOperation();
        final Object o;
        try {
            o = calc.evaluate(this);
        } finally {
            endOperation(outer);
            restore(savepoint);
        }
        if (o == Util.nullValue) {
            return null;
        }
        return o;
    }

    void setExpanding(Member member) {
        assert member != null;
        ensureCommandCapacity(commandCount + 3);
        commands[commandCount++] = this.expandingMember;
        commands[commandCount++] = this.firstExpanding;
        commands[commandCount++] = Command.SET_EXPANDING;
        expandingMember = member;
        firstExpanding = true; // REVIEW: is firstExpanding used?

        final int totalCommandCount = commandCount + ancestorCommandCount;
        if (totalCommandCount > root.recursionCheckCommandCount) {
            checkRecursion(this, commandCount - 4);

            // Set the threshold where we will next check for infinite
            // recursion.
            root.recursionCheckCommandCount =
                totalCommandCount + (root.defaultMembers.length << 4);
        }
    }

    /**
     * Returns the calculated member being currently expanded.
     *
     * <p>This can be useful if many calculated members are generated with
     * essentially the same expression. The compiled expression can call this
     * method to find which instance of the member is current, and therefore the
     * calculated members can share the same {@link Calc} object.
     *
     * @return Calculated member currently being expanded
     */
    Member getExpanding() {
        return expandingMember;
    }

    /**
     * Makes sure that there is no evaluator with identical context on the
     * stack.
     *
     * @param eval Evaluator
     * @throws mondrian.olap.fun.MondrianEvaluationException if there is a loop
     */
    private static void checkRecursion(RolapEvaluator eval, int c) {
        RolapMember[] members = eval.currentMembers.clone();
        Member expanding = eval.expandingMember;

        // Find an ancestor evaluator that has identical context to this one:
        // same member context, and expanding the same calculation.
        while (true) {
            if (c < 0) {
                eval = eval.parent;
                if (eval == null) {
                    return;
                }
                c = eval.commandCount - 1;
            } else {
                Command command = (Command) eval.commands[c];
                switch (command) {
                case SET_CONTEXT:
                    int memberOrdinal = (Integer) eval.commands[c - 1];
                    RolapMember member = (RolapMember) eval.commands[c - 2];
                    members[memberOrdinal] = member;
                    break;
                case SET_EXPANDING:
                    expanding = (RolapMember) eval.commands[c - 2];
                    if (Arrays.equals(members, eval.currentMembers)
                        && expanding == eval.expandingMember)
                    {
                        throw FunUtil.newEvalException(
                            null,
                            "Infinite loop while evaluating calculated member '"
                            + eval.expandingMember + "'; context stack is "
                            + eval.getContextString());
                    }
                }
                c -= command.width;
            }
        }
    }

    private String getContextString() {
        RolapMember[] members = currentMembers.clone();
        final boolean skipDefaultMembers = true;
        final StringBuilder buf = new StringBuilder("{");
        int frameCount = 0;
        boolean changedSinceLastSavepoint = false;
        for (RolapEvaluator eval = this; eval != null; eval = eval.parent) {
            if (eval.expandingMember == null) {
                continue;
            }
            for (int c = eval.commandCount - 1; c > 0;) {
                Command command = (Command) eval.commands[c];
                switch (command) {
                case SAVEPOINT:
                    if (changedSinceLastSavepoint) {
                        if (frameCount++ > 0) {
                            buf.append(", ");
                        }
                        buf.append("(");
                        int memberCount = 0;
                        for (Member m : members) {
                            if (skipDefaultMembers
                                && m == m.getHierarchy().getDefaultMember())
                            {
                                continue;
                            }
                            if (memberCount++ > 0) {
                                buf.append(", ");
                            }
                            buf.append(m.getUniqueName());
                        }
                        buf.append(")");
                    }
                    changedSinceLastSavepoint = false;
                    break;
                case SET_CONTEXT:
                    changedSinceLastSavepoint = true;
                    int memberOrdinal = (Integer) eval.commands[c - 1];
                    RolapMember member = (RolapMember) eval.commands[c - 2];
                    members[memberOrdinal] = member;
                    break;
                }
                c -= command.width;
            }
        }
        buf.append("}");
        return buf.toString();
    }

    public final Object getProperty(Property property, Object defaultValue) {
        Object o = defaultValue;
        int maxSolve = Integer.MIN_VALUE;
        int i = -1;
        for (RolapMember member : getNonAllMembers()) {
            i++;
            // more than one usage
            if (member == null) {
                if (getLogger().isDebugEnabled()) {
                    getLogger().debug(
                        "RolapEvaluator.getProperty: member == null "
                        + " , count=" + i);
                }
                continue;
            }

            // Don't call member.getPropertyValue unless this member's
            // solve order is greater than one we've already seen.
            // The getSolveOrder call is cheap call compared to the
            // getPropertyValue call, and when we're evaluating millions
            // of members, this has proven to make a significant performance
            // difference.
            final int solve = member.getSolveOrder();
            if (solve > maxSolve) {
                final Object p = member.getPropertyValue(property);
                if (p != null) {
                    o = p;
                    maxSolve = solve;
                }
            }
        }
        return o;
    }

    /**
     * Returns the format string for this cell. This is computed by evaluating
     * the format expression in the current context, and therefore different
     * cells may have different format strings.
     *
     * @post return != null
     */
    public final String getFormatString() {
        final Exp formatExp =
            (Exp) getProperty(Property.FORMAT_EXP_PARSED, null);
        if (formatExp == null) {
            return "Standard";
        }
        final Calc formatCalc = root.getCompiled(formatExp, true, null);
        final Object o = formatCalc.evaluate(this);
        if (o == null) {
            return "Standard";
        }
        return o.toString();
    }

    private Format getFormat() {
        final String formatString = getFormatString();
        return getFormat(formatString);
    }

    private Format getFormat(String formatString) {
        return Format.get(formatString, root.connection.getLocale());
    }

    public final Locale getConnectionLocale() {
        return root.connection.getLocale();
    }

    public final String format(Object o) {
        if (o == Util.nullValue) {
            o = null;
        }
        if (o instanceof Throwable) {
            return "#ERR: " + o.toString();
        }
        Format format = getFormat();
        return format.format(o);
    }

    public final String format(Object o, String formatString) {
        if (o == Util.nullValue) {
            o = null;
        }
        if (o instanceof Throwable) {
            return "#ERR: " + o.toString();
        }
        Format format = getFormat(formatString);
        return format.format(o);
    }

    /**
     * Creates a key which uniquely identifes an expression and its
     * context. The context includes members of dimensions which the
     * expression is dependent upon.
     */
    private Object getExpResultCacheKey(ExpCacheDescriptor descriptor) {
        // in NON EMPTY mode the result depends on everything, e.g.
        // "NON EMPTY [Customer].[Name].members" may return different results
        // for 1997-01 and 1997-02
        final List<Object> key;
        if (nonEmpty) {
            key = new ArrayList<Object>(currentMembers.length + 1);
            key.add(descriptor.getExp());
            //noinspection ManualArrayToCollectionCopy
            for (RolapMember currentMember : currentMembers) {
                key.add(currentMember);
            }
        } else {
            final int[] hierarchyOrdinals =
                descriptor.getDependentHierarchyOrdinals();
            key = new ArrayList<Object>(hierarchyOrdinals.length + 1);
            key.add(descriptor.getExp());
            for (final int hierarchyOrdinal : hierarchyOrdinals) {
                final Member member = currentMembers[hierarchyOrdinal];
                assert member != null;
                key.add(member);
            }
        }
        return key;
    }

    public final Object getCachedResult(ExpCacheDescriptor cacheDescriptor) {
        // Look up a cached result, and if not present, compute one and add to
        // cache. Use a dummy value to represent nulls.
        if (root.factSearch != null) {
            // A cached result does not tell which facts were read.
            return cacheDescriptor.evaluate(this);
        }
        final Object key = getExpResultCacheKey(cacheDescriptor);
        Object result = root.getCacheResult(key);
        if (result == null) {
            boolean aggCacheDirty = cellReader.isDirty();
            int aggregateCacheMissCountBefore = cellReader.getMissCount();
            final Evaluation evaluation =
                evaluate(() -> cacheDescriptor.evaluate(this));
            result = include(evaluation);
            int aggregateCacheMissCountAfter = cellReader.getMissCount();

            boolean isValidResult;

            if (!aggCacheDirty
                && (aggregateCacheMissCountBefore
                    == aggregateCacheMissCountAfter))
            {
                // Cache the evaluation result as valid result if the
                // evaluation did not use any missing aggregates. Missing
                // aggregates could be used when aggregate cache is not fully
                // loaded, or if new missing aggregates are seen.
                isValidResult = true;
            } else {
                // Cache the evaluation result as invalid result if the
                // evaluation uses missing aggregates.
                isValidResult = false;
            }
            root.putCacheResult(
                key,
                evaluation.hasSideEffect() ? evaluation
                    : result == null ? nullResult
                    : result,
                isValidResult);
            return result;
        }
        if (result instanceof Evaluation) {
            result = include((Evaluation) result);
        }
        if (result == nullResult) {
            result = null;
        }

        return result;
    }

    public final void clearExpResultCache(boolean clearValidResult) {
        root.clearResultCache(clearValidResult);
    }

    public final boolean isNonEmpty() {
        return nonEmpty;
    }

    public final void setNonEmpty(boolean nonEmpty) {
        if (nonEmpty != this.nonEmpty) {
            ensureCommandCapacity(commandCount + 2);
            commands[commandCount++] = this.nonEmpty;
            commands[commandCount++] = Command.SET_NON_EMPTY;
            this.nonEmpty = nonEmpty;
        }
    }

    public final RuntimeException newEvalException(Object context, String s) {
        return FunUtil.newEvalException((FunDef) context, s);
    }

    public final NamedSetEvaluator getNamedSetEvaluator(
        NamedSet namedSet,
        boolean create)
    {
        return root.evaluateNamedSet(namedSet, create);
    }

    public final int getMissCount() {
        return cellReader.getMissCount();
    }

    public final Object getParameterValue(ParameterSlot slot) {
        return root.getParameterValue(slot);
    }

    final void addCalculation(
        RolapCalculation calculation,
        boolean reversible)
    {
        assert calculation != null;
        calculations[calculationCount++] = calculation;

        if (reversible && !(calculation instanceof RolapMember)) {
            // Add command to remove this calculation.
            ensureCommandCapacity(commandCount + 2);
            commands[commandCount++] = calculation;
            commands[commandCount++] = Command.REMOVE_CALCULATION;
        }
    }

    /**
     * Returns whether the current context has a calculation other than an
     * aggregation of stored measures.
     */
    public final boolean hasFormula() {
        for (int i = 0; i < calculationCount; i++) {
            if (!AggregatedSet.isAggregation(calculations[i])) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns the member with the highest solve order according to AS2000
     * rules. This was the behavior prior to solve order mode being
     * configurable.
     *
     * <p>The SOLVE_ORDER value is absolute regardless of where it is defined;
     * e.g. a query defined calculated member with a SOLVE_ORDER of 1 always
     * takes precedence over a cube defined value of 2.
     *
     * <p>No special consideration is given to the aggregate function.
     */
    private RolapCalculation getAbsoluteMaxSolveOrder() {
        // Find member with the highest solve order.
        RolapCalculation maxSolveMember = calculations[0];
        for (int i = 1; i < calculationCount; i++) {
            RolapCalculation member = calculations[i];
            if (expandsBefore(member, maxSolveMember)) {
                maxSolveMember = member;
            }
        }
        return maxSolveMember;
    }

    /**
     * Returns the member with the highest solve order according to AS2005
     * scoping rules.
     *
     * <p>By default, cube calculated members are resolved before any session
     * scope calculated members, and session scope members are resolved before
     * any query defined calculation.  The SOLVE_ORDER value only applies within
     * the scope in which it was defined.
     *
     * <p>The aggregate function is always applied to base members; i.e. as if
     * SOLVE_ORDER was defined to be the lowest value in a given evaluation in a
     * SSAS2000 sense.
     */
    private RolapCalculation getScopedMaxSolveOrder() {
        // Finite state machine that determines the member with the highest
        // solve order.
        RolapCalculation maxSolveMember = null;
        ScopedMaxSolveOrderFinderState state =
            ScopedMaxSolveOrderFinderState.START;
        for (int i = 0; i < calculationCount; i++) {
            RolapCalculation calculation = calculations[i];
            switch (state) {
            case START:
                maxSolveMember = calculation;
                if (maxSolveMember.containsAggregateFunction()) {
                    state = ScopedMaxSolveOrderFinderState.AGG_SCOPE;
                } else if (maxSolveMember.isCalculatedInQuery()) {
                    state = ScopedMaxSolveOrderFinderState.QUERY_SCOPE;
                } else {
                    state = ScopedMaxSolveOrderFinderState.CUBE_SCOPE;
                }
                break;

            case AGG_SCOPE:
                if (calculation.containsAggregateFunction()) {
                    if (expandsBefore(calculation, maxSolveMember)) {
                        maxSolveMember = calculation;
                    }
                } else if (calculation.isCalculatedInQuery()) {
                    maxSolveMember = calculation;
                    state = ScopedMaxSolveOrderFinderState.QUERY_SCOPE;
                } else {
                    maxSolveMember = calculation;
                    state = ScopedMaxSolveOrderFinderState.CUBE_SCOPE;
                }
                break;

            case CUBE_SCOPE:
                if (calculation.containsAggregateFunction()) {
                    continue;
                }

                if (calculation.isCalculatedInQuery()) {
                    maxSolveMember = calculation;
                    state = ScopedMaxSolveOrderFinderState.QUERY_SCOPE;
                } else if (expandsBefore(calculation, maxSolveMember)) {
                    maxSolveMember = calculation;
                }
                break;

            case QUERY_SCOPE:
                if (calculation.containsAggregateFunction()) {
                    continue;
                }

                if (calculation.isCalculatedInQuery()) {
                    if (expandsBefore(calculation, maxSolveMember)) {
                        maxSolveMember = calculation;
                    }
                }
                break;
            }
        }

        return maxSolveMember;
    }

    /**
     * Returns whether a given calculation expands before another.
     * A calculation expands before another if its solve order is higher,
     * or if its solve order is the same and its dimension ordinal is lower.
     *
     * @param calc1 First calculated member or tuple
     * @param calc2 Second calculated member or tuple
     * @return Whether calc1 expands before calc2
     */
    private boolean expandsBefore(
        RolapCalculation calc1,
        RolapCalculation calc2)
    {
        final int solveOrder1 = calc1.getSolveOrder();
        final int solveOrder2 = calc2.getSolveOrder();
        if (solveOrder1 > solveOrder2) {
            return true;
        } else {
            return solveOrder1 == solveOrder2
                && calc1.getHierarchyOrdinal()
                    < calc2.getHierarchyOrdinal();
        }
    }

    final void removeCalculation(
        RolapCalculation calculation,
        boolean reversible)
    {
        for (int i = 0; i < calculationCount; i++) {
            if (calculations[i] == calculation) {
                // overwrite this member with the end member
                --calculationCount;
                calculations[i] = calculations[calculationCount];
                assert calculations[i] != null;
                calculations[calculationCount] = null; // to allow gc

                if (reversible && !(calculation instanceof RolapMember)) {
                    // Add a command to re-add the calculation.
                    ensureCommandCapacity(commandCount + 2);
                    commands[commandCount++] = calculation;
                    commands[commandCount++] = Command.ADD_CALCULATION;
                }
                return;
            }
        }
        throw new AssertionError(
            "calculation " + calculation + " not on stack");
    }

    public final int getIterationLength() {
        return iterationLength;
    }

    public final void setIterationLength(int iterationLength) {
        ensureCommandCapacity(commandCount + 2);
        commands[commandCount++] = this.iterationLength;
        commands[commandCount++] = Command.SET_ITERATION_LENGTH;
        this.iterationLength = iterationLength;
    }

    public final boolean isEvalAxes() {
        return evalAxes;
    }

    public final void setEvalAxes(boolean evalAxes) {
        if (evalAxes != this.evalAxes) {
            ensureCommandCapacity(commandCount + 2);
            commands[commandCount++] = this.evalAxes;
            commands[commandCount++] = Command.SET_EVAL_AXES;
            this.evalAxes = evalAxes;
        }
    }

    private int checksumState() {
        int h = 0;
        h = h * 31 + Arrays.asList(currentMembers).hashCode();
        h = h * 31 + new HashSet<RolapCalculation>(
            Arrays.asList(calculations)
                .subList(0, calculationCount)).hashCode();
        h = h * 31 + slicerMembers.hashCode();
        h = h * 31 + (expandingMember == null ? 0 : expandingMember.hashCode());
        h = h * 31 + factGroups.hashCode();
        h = h * 31
            + (nonEmpty ? 0x1 : 0x2)
            + (nativeEnabled ? 0x4 : 0x8)
            + (firstExpanding ? 0x10 : 0x20)
            + (evalAxes ? 0x40 : 0x80);
        if (false) {
            // Enable this code block to debug checksum mismatches.
            System.err.println(
                "h=" + h + ": " + Arrays.asList(
                    Arrays.asList(currentMembers),
                    new HashSet<RolapCalculation>(
                        Arrays.asList(calculations).subList(
                            0, calculationCount)),
                    expandingMember,
                    factGroups,
                    nonEmpty,
                    nativeEnabled,
                    firstExpanding,
                    evalAxes));
        }
        return h;
    }

    public boolean shouldIgnoreUnrelatedDimensions() {
        return getMeasureGroup().ignoreUnrelatedDimensions;
    }

    private enum Command {
        SET_CONTEXT(2) {
            @Override
            void execute(RolapEvaluator evaluator) {
                final int memberOrdinal =
                    (Integer) evaluator.commands[--evaluator.commandCount];
                final RolapMember member =
                    (RolapMember) evaluator.commands[--evaluator.commandCount];
                evaluator.setContext(member, false);
            }
        },
        SET_NATIVE_ENABLED(1) {
            @Override
            void execute(RolapEvaluator evaluator) {
                evaluator.nativeEnabled =
                    (Boolean) evaluator.commands[--evaluator.commandCount];
            }
        },
        SET_NON_EMPTY(1) {
            @Override
            void execute(RolapEvaluator evaluator) {
                evaluator.nonEmpty =
                    (Boolean) evaluator.commands[--evaluator.commandCount];
            }
        },
        SET_EVAL_AXES(1) {
            @Override
            void execute(RolapEvaluator evaluator) {
                evaluator.evalAxes =
                    (Boolean) evaluator.commands[--evaluator.commandCount];
            }
        },
        SET_EXPANDING(2) {
            @Override
            void execute(RolapEvaluator evaluator) {
                evaluator.firstExpanding =
                    (Boolean) evaluator.commands[--evaluator.commandCount];
                evaluator.expandingMember =
                    (Member) evaluator.commands[--evaluator.commandCount];
            }
        },
        SET_ITERATION_LENGTH(1) {
            @Override
            void execute(RolapEvaluator evaluator) {
                evaluator.iterationLength =
                    (Integer) evaluator.commands[--evaluator.commandCount];
            }
        },
        SET_CELL_READER(1) {
            @Override
            void execute(RolapEvaluator evaluator) {
                evaluator.cellReader =
                    (CellReader) evaluator.commands[--evaluator.commandCount];
            }
        },
        CHECKSUM(1) {
            @Override
            void execute(RolapEvaluator evaluator) {
                final int value =
                    (Integer) evaluator.commands[--evaluator.commandCount];
                final int currentState = evaluator.checksumState();
                assert value == currentState
                    : "Current checksum " + currentState
                      + " != previous checksum " + value;
            }
        },
        ADD_CALCULATION(1) {
            @Override
            void execute(RolapEvaluator evaluator) {
                final RolapCalculation calculation =
                    (RolapCalculation)
                        evaluator.commands[--evaluator.commandCount];
                evaluator.calculations[evaluator.calculationCount++] =
                    calculation;
            }
        },
        REMOVE_CALCULATION(1) {
            @Override
            void execute(RolapEvaluator evaluator) {
                final RolapCalculation calculation =
                    (RolapCalculation)
                        evaluator.commands[--evaluator.commandCount];
                evaluator.removeCalculation(calculation, false);
            }
        },
        SAVEPOINT(0) {
            @Override
            void execute(RolapEvaluator evaluator) {
                // nothing to do; command is just a marker
            }
        };

        public final int width;

        Command(int argCount) {
            this.width = argCount + 1;
        }

        abstract void execute(RolapEvaluator evaluator);
    }
}

// End RolapEvaluator.java
