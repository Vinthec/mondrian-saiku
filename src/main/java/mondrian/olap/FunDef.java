/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// Copyright (C) 1999-2005 Julian Hyde
// Copyright (C) 2005-2006 Pentaho and others
// All Rights Reserved.
*/
package mondrian.olap;

import mondrian.calc.Calc;
import mondrian.calc.ExpCompiler;
import mondrian.mdx.ResolvedFunCall;

import java.io.PrintWriter;

/**
 * Definition of an MDX function. See also {@link FunTable}.
 *
 * @author jhyde, 21 April, 1999
 */
public interface FunDef {
    /**
     * Returns the syntactic type of the function.
     */
    Syntax getSyntax();

    /**
     * Returns the name of this function.
     */
    String getName();

    /**
     * Returns the description of this function.
     */
    String getDescription();

    /**
     * Returns the {@link Category} code of the value returned by this
     * function.
     */
    int getReturnCategory();

    /**
     * Returns the types of the arguments of this function. Values are the same
     * as those returned by {@link Exp#getCategory()}. The 0<sup>th</sup>
     * argument of methods and properties are the object they are applied
     * to. Infix operators have two arguments, and prefix operators have one
     * argument.
     */
    int[] getParameterCategories();

    /**
     * Creates an expression which represents a call to this function with
     * a given set of arguments. The result is usually a {@link ResolvedFunCall} but
     * not always.
     */
    Exp createCall(Validator validator, Exp[] args);

    /**
     * Returns whether this function, which returns a set, only returns elements
     * that are certain, even if an argument is
     * {@link Undefined undefined}: the set lacks the elements that are not
     * certain, or does not have them in order, but each element that it has
     * would be there whatever the unknown value is.
     *
     * <p>For example, <code>Filter</code> only returns the elements for which
     * the condition holds; if it is not known whether it holds for an element,
     * the others are certain nevertheless. Whereas <code>Head</code> does not
     * know which elements come first if one may be missing.
     *
     * <p>By default, returns false. Then the result is empty if an argument is
     * undefined. That is always right, although the set might have had elements
     * that are certain. In both cases, whatever is computed from the set is
     * undefined.
     *
     * <p>An argument that is a set has only elements that are certain. If an
     * argument is a member, a tuple or a string that is undefined, it is null.
     * If the elements are not certain because of only some of the arguments,
     * the function returns true, but no element if one of these arguments is
     * undefined; see {@link Evaluator#getUndefined()}.
     *
     * @return Whether the elements are certain even if an argument is undefined
     */
    default boolean returnsOnlyCertainElements() {
        return false;
    }

    /**
     * Returns an English description of the signature of the function, for
     * example "&lt;Numeric Expression&gt; / &lt;Numeric Expression&gt;".
     */
    String getSignature();

    /**
     * Converts a function call into MDX source code.
     */
    void unparse(Exp[] args, PrintWriter pw);

    /**
     * Converts a call to this function into executable objects.
     *
     * <p>The result must implement the appropriate interface for the result
     * type. For example, a function which returns an integer must return
     * an object which implements {@link mondrian.calc.IntegerCalc}.
     */
    Calc compileCall(ResolvedFunCall call, ExpCompiler compiler);

}

// End FunDef.java
