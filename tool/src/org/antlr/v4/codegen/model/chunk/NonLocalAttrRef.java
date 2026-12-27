/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model.chunk;

import org.antlr.v4.codegen.model.decl.StructDecl;

/**
 * Codegen AST node for a non-local attribute reference {@code $rule::attr}
 * inside a grammar action.
 */
public class NonLocalAttrRef extends ActionChunk {
	/**
	 * Name of the rule that declares the attribute.
	 */
	public String ruleName;
	/**
	 * Name of the attribute on {@link #ruleName}.
	 */
	public String name;
	/**
	 * Index of {@link #ruleName} in the grammar.
	 */
	public int ruleIndex;

	/**
	 * Stores the enclosing context and the non-local attribute coordinates.
	 *
	 * @param ctx context of the action that contains the reference
	 * @param ruleName rule that declares the attribute
	 * @param name attribute name
	 * @param ruleIndex index of {@code ruleName} in the grammar
	 */
	public NonLocalAttrRef(StructDecl ctx, String ruleName, String name, int ruleIndex) {
		super(ctx);
		this.name = name;
		this.ruleName = ruleName;
		this.ruleIndex = ruleIndex;
	}

}
