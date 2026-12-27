/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.tool.ast.ActionAST;

/**
 * Codegen AST node for one {@code catch} clause on a rule. The constructor
 * stores the catch argument and body as {@link Action} nodes.
 */
public class ExceptionClause extends SrcOp {
	/**
	 * Translated catch parameter.
	 */
	@ModelElement public Action catchArg;
	/**
	 * Translated catch body.
	 */
	@ModelElement public Action catchAction;

	/**
	 * Stores the catch parameter and body as actions rooted at {@code catchArg}.
	 *
	 * @param factory output-model factory building this clause
	 * @param catchArg catch parameter action
	 * @param catchAction catch body action
	 */
	public ExceptionClause(OutputModelFactory factory,
						   ActionAST catchArg,
						   ActionAST catchAction)
	{
		super(factory, catchArg);
		this.catchArg = new Action(factory, catchArg);
		this.catchAction = new Action(factory, catchAction);
	}
}
