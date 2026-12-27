/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.tool.ast.ActionAST;

/**
 * Codegen AST node for the argument list of a rule invocation.
 * The constructor translates {@code ast} through {@link Action} and stores
 * the invoked rule's context type.
 */
public class ArgAction extends Action {
	/**
	 * Context type of the invoked rule.
	 */
	public String ctxType;
	/**
	 * Translates the argument action and stores the invoked rule's context type.
	 *
	 * @param factory output-model factory building this action
	 * @param ast argument action from the grammar
	 * @param ctxType context type of the invoked rule
	 */
	public ArgAction(OutputModelFactory factory, ActionAST ast, String ctxType) {
		super(factory, ast);
		this.ctxType = ctxType;
	}
}
