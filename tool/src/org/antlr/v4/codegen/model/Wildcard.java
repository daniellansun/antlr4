/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.tool.ast.GrammarAST;

/**
 * Codegen AST node for a wildcard element ({@code .}).
 * The constructor stores {@code ast} on {@link MatchToken} without resolving
 * a token type. This class does not write source text.
 */
public class Wildcard extends MatchToken {
	/**
	 * Stores the wildcard grammar node.
	 *
	 * @param factory output-model factory building this match
	 * @param ast wildcard element
	 */
	public Wildcard(OutputModelFactory factory, GrammarAST ast) {
		super(factory, ast);
	}
}
