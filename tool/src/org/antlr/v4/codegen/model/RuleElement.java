/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.tool.ast.GrammarAST;

/**
 * Codegen AST node for one element inside a rule alternative.
 */
public class RuleElement extends SrcOp {
	/**
	 * ATN state number of this element, or {@code 0} when {@code ast} has no ATN state.
	 */
	public int stateNumber;

	/**
	 * Stores {@code ast} and, when it has an ATN state, that state's number.
	 *
	 * @param factory output-model factory building this element
	 * @param ast grammar element, or {@code null}
	 */
	public RuleElement(OutputModelFactory factory, GrammarAST ast) {
		super(factory, ast);
		if ( ast != null && ast.atnState!=null ) stateNumber = ast.atnState.stateNumber;
	}

}
