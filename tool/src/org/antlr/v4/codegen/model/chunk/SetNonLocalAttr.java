/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model.chunk;

import org.antlr.v4.codegen.model.decl.StructDecl;

import java.util.List;

/**
 * Codegen AST node for an assignment to a non-local attribute
 * ({@code $rule::attr = ...}) inside a grammar action.
 */
public class SetNonLocalAttr extends SetAttr {
	/**
	 * Name of the rule that declares the attribute.
	 */
	public String ruleName;
	/**
	 * Index of {@link #ruleName} in the grammar.
	 */
	public int ruleIndex;

	/**
	 * Stores the enclosing context, the non-local attribute coordinates,
	 * and the translated right-hand side on {@link SetAttr}.
	 *
	 * @param ctx context of the action that contains the assignment
	 * @param ruleName rule that declares the attribute
	 * @param name attribute name
	 * @param ruleIndex index of {@code ruleName} in the grammar
	 * @param rhsChunks translated chunks of the assigned value
	 */
	public SetNonLocalAttr(StructDecl ctx,
						   String ruleName, String name, int ruleIndex,
						   List<ActionChunk> rhsChunks)
	{
		super(ctx, name, rhsChunks);
		this.ruleName = ruleName;
		this.ruleIndex = ruleIndex;
	}
}
