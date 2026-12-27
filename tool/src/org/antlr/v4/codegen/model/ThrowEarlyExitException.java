/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.ast.GrammarAST;

/** Output model statement throwing an {@link org.antlr.v4.runtime.FailedPredicateException} or early-exit error for zero iterations. */
public class ThrowEarlyExitException extends ThrowRecognitionException {
	/**
	 * Stores the early-exit source position through {@link ThrowRecognitionException}.
	 * {@code expecting} is not stored.
	 *
	 * @param factory output-model factory building this statement
	 * @param ast loop element that failed to match once
	 * @param expecting expected token set; not stored
	 */
	public ThrowEarlyExitException(OutputModelFactory factory, GrammarAST ast, IntervalSet expecting) {
		super(factory, ast, expecting);
	}
}
