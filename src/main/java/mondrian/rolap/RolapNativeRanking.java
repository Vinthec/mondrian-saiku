/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
*/
package mondrian.rolap;

import mondrian.calc.TupleList;
import mondrian.mdx.*;
import mondrian.olap.*;
import mondrian.resource.MondrianResource;
import mondrian.rolap.RankingExpression.NotInSqlException;
import mondrian.rolap.sql.*;

import org.eigenbase.util.property.IntegerProperty;

import java.util.*;

/**
 * Computes <code>TopCount</code>, <code>BottomCount</code> and
 * <code>Filter</code> of the members of a level in SQL, if
 * {@link MondrianProperties#DistinguishUndefinedCells} is set.
 *
 * <p>Members that have no facts belong to the set, and their measures count as
 * zero. So the query does not join members to the fact table; it reads the
 * members, and outer joins the measures, already aggregated by member:
 *
 * <blockquote><pre>
 * select s.c0, s.c1
 * from (select ... from product group by ...) s
 * left join (select product_id c0, sum(...) m0 from sales ... group by ...) f0
 *   on f0.c0 = s.c0
 * order by COALESCE(f0.m0, 0) DESC, s.c1
 * limit 25</pre></blockquote>
 *
 * <p>There is one such join for each measure group. It is the query that would
 * read the cells of all members, therefore it reads an aggregate table if that
 * query would, and the context (slicer, other dimensions, access rights to
 * them) applies to it only.
 *
 * <p>What has no translation is evaluated in memory, unless the set is larger
 * than {@link MondrianProperties#RankingMemoryLimit}.
 *
 * <p>See <code>docs/ranking-in-sql.md</code>.
 */
public class RolapNativeRanking extends RolapNativeSet {
    /** Functions that this class evaluates. */
    static final List<String> FUNCTIONS =
        Arrays.asList("TOPCOUNT", "BOTTOMCOUNT", "FILTER");

    private static final String DISABLED = "native evaluation is disabled";

    private static boolean isEnabled(FunDef fun) {
        final MondrianProperties properties = MondrianProperties.instance();
        return isFilter(fun)
            ? properties.EnableNativeFilter.get()
            : properties.EnableNativeTopCount.get();
    }

    protected boolean restrictMemberTypes() {
        return true;
    }

    NativeEvaluator createEvaluator(
        RolapEvaluator evaluator, FunDef fun, Exp[] args)
    {
        try {
            if (!isEnabled(fun)) {
                throw new NotInSqlException(DISABLED);
            }
            final Ranking ranking = new Ranking(evaluator);
            ranking.parse(fun, args);
            final TupleConstraint constraint = ranking.createConstraint();
            final SetEvaluator setEvaluator =
                new SetEvaluator(
                    new CrossJoinArg[] {ranking.getArg()},
                    evaluator.getSchemaReader(), constraint)
                {
                    protected TupleList executeList(TupleReader reader) {
                        return super.executeList(
                            ranking.createReader(constraint));
                    }
                };
            setEvaluator.setMaxRows(ranking.getCount());
            return setEvaluator;
        } catch (NotInSqlException e) {
            if (!evaluator.isNonEmpty() || !isFilter(fun)) {
                final long size = getSize(evaluator, args[0]);
                if (exceedsLimit(size)) {
                    throw newLimitException(fun, args, size, e.getMessage());
                }
            }
            return null;
        }
    }

    private static boolean isFilter(FunDef fun) {
        return fun.getName().equalsIgnoreCase("Filter");
    }

    // ~ Limit ----------------------------------------------------------------

    /**
     * Notes that a function is about to be evaluated in memory: tells the log
     * why, and fails if the set exceeds
     * {@link MondrianProperties#RankingMemoryLimit}.
     *
     * @param evaluator Evaluation context
     * @param exp Call to the function
     * @param size Number of elements of its first argument, or 0 if they are
     *   about to be iterated over
     */
    public static void inMemory(Evaluator evaluator, Exp exp, int size) {
        checkLimit(evaluator, exp, size);
        final RolapEvaluator rolapEvaluator = (RolapEvaluator) evaluator;
        if (rolapEvaluator.root.distinguishUndefined) {
            final ResolvedFunCall call = (ResolvedFunCall) exp;
            if (rolapEvaluator.root.evaluatedInMemory.add(call.getArg(0))) {
                alert(
                    rolapEvaluator, call.getFunName(),
                    Collections.singletonList(call.getArg(0)), size,
                    getReason(rolapEvaluator, call));
            }
        }
    }

    /**
     * Checks that a set which is being iterated over does not exceed
     * {@link MondrianProperties#RankingMemoryLimit}.
     */
    public static void checkLimit(Evaluator evaluator, Exp exp, int size) {
        final RolapEvaluator rolapEvaluator = (RolapEvaluator) evaluator;
        if (rolapEvaluator.root.distinguishUndefined && exceedsLimit(size)) {
            final ResolvedFunCall call = (ResolvedFunCall) exp;
            throw newLimitException(
                call.getFunDef(), call.getArgs(), size,
                getReason(rolapEvaluator, call));
        }
    }

    private static String getReason(
        RolapEvaluator evaluator, ResolvedFunCall call)
    {
        if (isEnabled(call.getFunDef()) && evaluator.nativeEnabled()) {
            try {
                new Ranking(evaluator).parse(call.getFunDef(), call.getArgs());
            } catch (NotInSqlException e) {
                return e.getMessage();
            }
        }
        return DISABLED;
    }

    private static boolean exceedsLimit(long size) {
        final int limit =
            MondrianProperties.instance().RankingMemoryLimit.get();
        return limit > 0 && size > limit;
    }

    private static RuntimeException newLimitException(
        FunDef fun, Exp[] args, long size, String reason)
    {
        final IntegerProperty limit =
            MondrianProperties.instance().RankingMemoryLimit;
        return MondrianResource.instance().RankingLimitExceeded.ex(
            fun.getName(), Util.unparse(args[0]), size, limit.get(),
            limit.getPath(), reason);
    }

    /**
     * Tells the log that a crossjoin is evaluated in memory although it might
     * have been evaluated in SQL.
     */
    static void crossjoinInMemory(
        RolapEvaluator evaluator, FunDef fun, Exp[] args, String reason)
    {
        if (evaluator.root.evaluatedInMemory.add(args[0])) {
            alert(evaluator, fun.getName(), Arrays.asList(args), 0, reason);
        }
    }

    /**
     * Tells that a function is evaluated in memory. As opposed to
     * {@link RolapUtil#alertNonNative}, whose default is to do nothing, tells
     * the log in any case; but fails too if
     * {@link MondrianProperties#AlertNativeEvaluationUnsupported} says so.
     */
    private static void alert(
        RolapEvaluator evaluator, String function, List<Exp> sets, long size,
        String reason)
    {
        final StringBuilder buf = new StringBuilder(function)
            .append(" is evaluated in memory, not in SQL, because ")
            .append(reason);
        for (Exp set : sets) {
            final long n = size > 0 ? size : getSize(evaluator, set);
            buf.append("; ").append(Util.unparse(set)).append(" has ")
                .append(n > 0 ? n : "an unknown number of")
                .append(" elements");
        }
        LOGGER.warn(buf.toString());
        if (MondrianProperties.instance().AlertNativeEvaluationUnsupported
            .get().equalsIgnoreCase("ERROR"))
        {
            RolapUtil.alertNonNative(function, reason);
        }
    }

    /**
     * Returns the number of elements of a set, if it can be known without
     * loading them; otherwise 0.
     */
    private static long getSize(RolapEvaluator evaluator, Exp set) {
        if (set instanceof MemberExpr) {
            return 1;
        }
        if (set instanceof ResolvedFunCall) {
            final ResolvedFunCall call = (ResolvedFunCall) set;
            final String name = call.getFunName();
            if (name.equals("*") || name.equalsIgnoreCase("Crossjoin")) {
                return getSize(evaluator, call.getArg(0))
                    * getSize(evaluator, call.getArg(1));
            }
        }
        return new Ranking(evaluator).getSize(set);
    }
}

// End RolapNativeRanking.java
