/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.tool.ast.GrammarAST;

/**
 * Codegen AST node for a complemented set match ({@code ~}).
 * {@link #varName} defaults to {@code _la}. The constructor passes
 * {@code ast} to {@link MatchSet}. This class does not write source text.
 */
public class MatchNotSet extends MatchSet {
	/**
	 * Lookahead variable name used by the complement test. Defaults to {@code _la}.
	 */
	public String varName = "_la";
	/**
	 * Builds the complemented set match from {@code ast}.
	 *
	 * @param factory output-model factory building this match
	 * @param ast grammar node of the complemented set
	 */
	public MatchNotSet(OutputModelFactory factory, GrammarAST ast) {
		super(factory, ast);
	}
}
