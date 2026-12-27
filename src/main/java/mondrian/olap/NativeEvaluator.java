/*
// This software is subject to the terms of the Eclipse Public License v1.0
// Agreement, available at the following URL:
// http://www.eclipse.org/legal/epl-v10.html.
// You must accept the terms of that agreement to use this software.
//
// Copyright (C) 2005-2007 Pentaho and others
// All Rights Reserved.
*/
package mondrian.olap;

import mondrian.calc.ResultStyle;

/**
 * Allows expressions to be evaluated native, e.g. in SQL.
 *
 * @author av
 * @since Nov 11, 2005
 */

public interface NativeEvaluator {
    /**
     * Evaluates the expression.
     *
     * @param resultStyle Desired result style
     * @return Result, or null if it turns out that the native result might
     *   differ from that of an evaluation in memory. Only a function whose
     *   evaluator says so needs to deal with null.
     */
    Object execute(ResultStyle resultStyle);
}

// End NativeEvaluator.java
