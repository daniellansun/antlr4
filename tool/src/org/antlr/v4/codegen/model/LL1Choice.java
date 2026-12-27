/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.tool.ast.GrammarAST;

import java.util.List;

/**
 * Codegen AST node for an LL(1) choice. Subclasses supply the decision
 * shape. The constructor delegates alternative storage to {@link Choice}.
 */
public abstract class LL1Choice extends Choice {
	/**
	 * Token names for each alternative, in alternative order.
	 */
	public List<String[]> altLook;
	/**
	 * Exception operation used when no alternative matches.
	 */
	@ModelElement public ThrowNoViableAlt error;

	/**
	 * Stores the block AST and alternative code blocks.
	 *
	 * @param factory output-model factory building this choice
	 * @param blkAST block that owns the LL(1) decision
	 * @param alts code blocks for the alternatives
	 */
	public LL1Choice(OutputModelFactory factory, GrammarAST blkAST,
					 List<CodeBlockForAlt> alts)
	{
		super(factory, blkAST, alts);
	}
}
